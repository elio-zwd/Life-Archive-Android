package com.elio.jianyu.viewmodel

import android.app.Application
import com.elio.jianyu.data.CharacterRepository
import com.elio.jianyu.data.ChatRepository
import com.elio.jianyu.data.RoundtableDatabase
import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.MessageAnswerStatus
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.roundtable.ConversationTimeouts
import com.elio.jianyu.roundtable.OrchestrationResult
import com.elio.jianyu.roundtable.RoleAnswerOptions
import com.elio.jianyu.roundtable.RoundtableBudgetManager
import com.elio.jianyu.roundtable.RoundtableOrchestrator
import com.elio.jianyu.roundtable.TranscriptBuilder
import com.elio.jianyu.telemetry.PrivacySafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal class RoundtableSequences(
    private val application: Application,
    private val database: RoundtableDatabase,
    private val charRepo: CharacterRepository,
    private val chatRepo: ChatRepository,
    private val contexts: ConversationContexts,
    private val materials: ConversationMaterials,
    private val sessions: RoundtableSessions,
    private val budgetManager: RoundtableBudgetManager,
    private val orchestrator: RoundtableOrchestrator,
    private val _isSemanticRoutingEnabled: StateFlow<Boolean>,
    private val runState: RoundtableRunState,
) {
    suspend fun runRetryRoundtableSequence(sessionId: Long, questionRunId: Long, targetCharacterIds: List<String>) {
        val context = application.applicationContext
        val provider = requireNotNull(currentCoroutineContext()[RoleAnswerOptions]).model.provider
        if (!AiManager.keys(context, provider).hasAvailableKeys()) {
            runState.error.value = "当前没有可用的 API 密钥，请稍后再试或在“我的配置”中填写密钥。"
            return
        }

        val messages = chatRepo.getMessages(sessionId)
        val questionMsgIndex = messages.indexOfFirst { it.id == questionRunId }
        if (questionMsgIndex == -1) {
            runState.retryable.value = null
            return
        }

        val availableIds = charRepo.allCharacters.first().map(Character::id).toSet()
        val executableTargetIds = targetCharacterIds.filter { it in availableIds }

        if (executableTargetIds.isEmpty()) {
            runState.error.value = "失败角色已不存在，无法继续重试。"
            return
        }

        val answersByCharacter = messages.filter {
            it.questionMessageId == questionRunId &&
                it.responseMode == TranscriptBuilder.ResponseMode.INDEPENDENT.name
        }.associateBy { it.senderId }
        val contextGroups = executableTargetIds.groupBy { answersByCharacter[it]?.conversationContextSnapshotIds }
        val snapshots = try {
            database.chatDao().getConversationContextSnapshots(
                issueId = "$DIALOG_ISSUE_ID_PREFIX$sessionId",
                stageId = "$DIALOG_STAGE_ID_PREFIX$sessionId",
                questionPrefix = "dialog-question-$questionRunId-confirmation-",
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Retry context loading failed", error)
            runState.error.value = "暂时无法读取原问题的参考记录，请稍后重试。"
            return
        }
        val restoredContexts = contextGroups.keys.associateWith { restoreConversationRetryContext(it, snapshots) }
        if (restoredContexts.values.any { it == null }) {
            runState.error.value = "无法恢复这次请求的参考资料，请重新发送问题。"
            return
        }

        runState.running.value = true
        runState.error.value = null

        try {
            val result = withTimeout(ConversationTimeouts.sequenceMs(targetCharacterIds.size)) {
                // 不同批次的失败角色可能使用不同资料，分别恢复，不能互相覆盖。
                val results = contextGroups.map { (snapshotIds, characterIds) ->
                    val requestContext = requireNotNull(restoredContexts[snapshotIds])
                    contexts.restoreRetry(sessionId, snapshotIds, requestContext)
                    orchestrator.runRoundtableSequence(
                        sessionId = sessionId,
                        questionRunId = questionRunId,
                        isSemanticRoutingEnabled = _isSemanticRoutingEnabled.value,
                        targetCharacterIds = characterIds,
                    )
                }
                OrchestrationResult(
                    completedCharacters = results.flatMap { it.completedCharacters },
                    failedCharacters = results.flatMap { it.failedCharacters },
                    apiCallsUsed = results.lastOrNull()?.apiCallsUsed ?: 0,
                    isLimitExceeded = results.any { it.isLimitExceeded },
                    timedOutCharacters = results.flatMap { it.timedOutCharacters },
                )
            }

            val completedSet = result.completedCharacters.toSet()
            val remainingIds = remainingRetryableCharacterIds(targetCharacterIds, completedSet)

            if (remainingIds.isEmpty()) {
                runState.retryable.value = null
                runState.error.value = "失败角色已全部完成回复。"
            } else {
                runState.retryable.value = RetryableRoundtableState(sessionId, questionRunId, remainingIds)
                if (result.completedCharacters.isNotEmpty()) {
                    runState.error.value = "部分角色已完成，仍有 ${remainingIds.size} 位 Skill 角色未完成，可再次重试。"
                } else {
                    runState.error.value = "仍有 ${remainingIds.size} 位 Skill 角色未完成，可再次重试。"
                }
            }
        } catch (error: TimeoutCancellationException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Retry sequence timed out")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            runState.error.value = "重试等待时间过长，已自动停止。已完成的回复会继续保留。"
        } catch (error: CancellationException) {
            PrivacySafeLogger.d("RoundtableViewModel", "Retry sequence cancelled by user")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            val latestMsgs = runCatching { chatRepo.getMessages(sessionId) }.getOrDefault(emptyList())
            val qIndex = latestMsgs.indexOfFirst { it.id == questionRunId }
            val answeredInRun = if (qIndex != -1) {
                latestMsgs.subList(qIndex + 1, latestMsgs.size)
                    .takeWhile { it.senderId != "user" }
                    .filter { !it.isPending && it.answerStatus in setOf(MessageAnswerStatus.COMPLETED, MessageAnswerStatus.TRUNCATED) }
                    .map { it.senderId }
                    .toSet()
            } else emptySet()

            val remainingIds = remainingRetryableCharacterIds(targetCharacterIds, answeredInRun)
            if (remainingIds.isNotEmpty()) {
                runState.retryable.value = RetryableRoundtableState(sessionId, questionRunId, remainingIds)
            } else {
                runState.retryable.value = null
            }
            runState.error.value = "已停止本轮生成，已完成的回复会继续保留。"
            throw error
        } catch (error: IllegalStateException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Duplicate roundtable execution blocked")
            runState.error.value = "对话回复正在生成，请稍候或先停止。"
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Retry generation failed", error)
            runState.error.value = "对话生成出错，请稍后重试。"
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
        } finally {
            // 保留最近一次真正执行所用的 active context，供“本次参考内容”在回复结束后查看。
            // 下一次请求准备成功时会用新的选择替换或清空；删除会话/删除全部数据时会彻底清除。
            runState.finish()
            sessions.updateRoundActionState(sessionId)
        }
    }

    suspend fun runRoundtableSequence(
        sessionId: Long,
        questionRunId: Long,
        targetCharacterIds: List<String>,
        responseMode: TranscriptBuilder.ResponseMode,
    ) {
        val context = application.applicationContext
        val provider = requireNotNull(currentCoroutineContext()[RoleAnswerOptions]).model.provider
        if (!AiManager.keys(context, provider).hasAvailableKeys()) {
            runState.error.value = "当前没有可用的 API 密钥，请稍后再试或在“我的配置”中填写密钥。"
            return
        }
        if (targetCharacterIds.isEmpty()) {
            runState.error.value = "当前会话没有可用的 Skill 角色，请先增加一个角色。"
            return
        }

        val contextResult = materials.preparePendingConversationContext(
            sessionId = sessionId,
            questionRunId = questionRunId,
            targetCharacterIds = targetCharacterIds,
            responseMode = responseMode,
        )
        val contextSelections = when (contextResult) {
            is RepositoryResult.Success -> contextResult.value
            is RepositoryResult.Failure -> {
                runState.error.value = conversationContextFailureMessage(contextResult.error)
                return
            }
        }

        // 快照 ID 随角色消息落库，重试不依赖 ViewModel 内存，也不消费后来选择的资料。
        runState.running.value = true
        runState.error.value = null
        contexts.activate(sessionId, contextSelections)
        try {
            val result = withTimeout(ConversationTimeouts.sequenceMs(targetCharacterIds.size)) {
                orchestrator.runRoundtableSequence(
                    sessionId = sessionId,
                    questionRunId = questionRunId,
                    isSemanticRoutingEnabled = _isSemanticRoutingEnabled.value,
                    targetCharacterIds = targetCharacterIds,
                    responseMode = responseMode,
                )
            }
            val retryableIds = buildRetryableCharacterIds(result.failedCharacters, result.timedOutCharacters)
            if (retryableIds.isNotEmpty()) {
                runState.retryable.value = RetryableRoundtableState(sessionId, questionRunId, retryableIds)
            } else {
                runState.retryable.value = null
            }
            runState.error.value = buildRoundtableFeedback(result, budgetManager.budget)
        } catch (error: TimeoutCancellationException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Roundtable sequence timed out")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            runState.error.value = "本轮生成等待时间过长，已自动停止。已完成的回复会继续保留。"
        } catch (error: CancellationException) {
            PrivacySafeLogger.d("RoundtableViewModel", "Roundtable sequence cancelled by user")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            runState.error.value = "已停止本轮生成，已完成的回复会继续保留。"
            throw error
        } catch (error: IllegalStateException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Duplicate roundtable execution blocked")
            runState.error.value = "对话回复正在生成，请稍候或先停止。"
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Roundtable generation failed", error)
            runState.error.value = "对话生成出错，请稍后重试。"
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
        } finally {
            // 保留最近一次真正执行所用的 active context，供“本次参考内容”在回复结束后查看。
            // 下一次请求准备成功时会用新的选择替换或清空；删除会话/删除全部数据时会彻底清除。
            runState.finish()
            sessions.updateRoundActionState(sessionId)
        }
    }
}
