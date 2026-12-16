package com.elio.jianyu.viewmodel

import com.elio.jianyu.data.CharacterRepository
import com.elio.jianyu.data.ChatRepository
import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.domain.SaveIssueCommand
import com.elio.jianyu.roundtable.RoundtableDatabaseGateway
import com.elio.jianyu.telemetry.PrivacySafeLogger
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val DIALOG_ISSUE_ID_PREFIX = "dialog-session-"
internal const val DIALOG_STAGE_ID_PREFIX = "dialog-node-"

internal class ConversationRecords(
    private val chatRepo: ChatRepository,
    private val charRepo: CharacterRepository,
    private val formalRepository: JianyuRepository?,
    private val contexts: ConversationContexts,
) : RoundtableDatabaseGateway {
    private val formalizationMutex = Mutex()
    private val formalContexts = ConcurrentHashMap<Long, FormalConversationContext>()

    fun forget(sessionId: Long) { formalContexts.remove(sessionId) }

    fun clear() { formalContexts.clear() }

    override suspend fun getMessages(sessionId: Long): List<Message> = chatRepo.getMessages(sessionId)
    override suspend fun insertMessage(message: Message): Long {
        val formal = ensureFormalConversation(message.chatId)
        val contextualMessage = if (message.senderId == "user") message else message.copy(
            conversationContextSnapshotIds = contexts.snapshotIds(message.chatId),
        )
        return chatRepo.insertMessage(
            if (formal == null) contextualMessage else contextualMessage.copy(
                issueId = formal.issueId,
                stageId = formal.stageId,
            )
        )
    }
    override suspend fun deleteMessageById(id: Long) = chatRepo.deleteMessageById(id)
    override suspend fun updatePendingMessageText(id: Long, text: String) {
        chatRepo.updatePendingMessageText(id, text)
    }
    override suspend fun completePendingMessage(id: Long, text: String, answerStatus: String) {
        chatRepo.completePendingMessage(id, text, answerStatus)
    }
    override suspend fun removePendingMessages(sessionId: Long) = chatRepo.removePendingMessages(sessionId)
    override suspend fun getCharacters(): List<Character> = charRepo.allCharacters.first()

    /**
     * 首页旧聊天与正式议题共用同一消息表；首次使用或迁移时建立稳定的兼容议题和对话节点。
     * 该操作是幂等的，且不会把上一角色的回答拼接为下一角色的默认上下文。
     */
    suspend fun ensureFormalConversation(sessionId: Long): FormalConversationContext? {
        formalContexts[sessionId]?.let { return it }
        val repository = formalRepository ?: return null
        return formalizationMutex.withLock {
            formalContexts[sessionId]?.let { return@withLock it }
            val session = chatRepo.getSessionById(sessionId) ?: return@withLock null
            val now = System.currentTimeMillis()
            val context = FormalConversationContext(
                issueId = "$DIALOG_ISSUE_ID_PREFIX$sessionId",
                stageId = "$DIALOG_STAGE_ID_PREFIX$sessionId",
            )
            val result = repository.saveIssue(
                SaveIssueCommand(
                    issueId = context.issueId,
                    title = session.title.ifBlank { "对话" },
                    initialStageId = context.stageId,
                    initialStageTitle = "对话节点",
                    initialObjective = session.title.ifBlank { "持续对话" },
                    createdAt = session.createdAt.takeIf { it > 0L } ?: now,
                    legacyChatSessionId = sessionId,
                )
            )
            when (result) {
                is RepositoryResult.Success -> {
                    chatRepo.backfillDomainContext(sessionId, context.issueId, context.stageId)
                    formalContexts[sessionId] = context
                    context
                }
                is RepositoryResult.Failure -> {
                    if (result.error is RepositoryError.IdempotencyConflict) {
                        val recovered = repository.recoverIssue(context.issueId)
                        if (recovered is RepositoryResult.Success &&
                            recovered.value.core.issue.legacyChatSessionId == sessionId
                        ) {
                            chatRepo.backfillDomainContext(sessionId, context.issueId, context.stageId)
                            formalContexts[sessionId] = context
                            return@withLock context
                        }
                    }
                    PrivacySafeLogger.w(
                        "RoundtableViewModel",
                        "Formal conversation setup skipped: ${result.error}"
                    )
                    null
                }
            }
        }
    }
}
