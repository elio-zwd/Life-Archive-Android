package com.elio.jianyu.viewmodel

import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.ConfirmedContextItem
import com.elio.jianyu.domain.ContextContentHasher
import com.elio.jianyu.domain.ContextSelectionDraft
import com.elio.jianyu.domain.ContextSourceLifecycle
import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.Material
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.PrepareExecutionContextCommand
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.domain.prepareAndRecordConversationContextUsage
import com.elio.jianyu.roundtable.TranscriptBuilder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 只属于一个对话 ViewModel。待发送草稿与当前轮次快照独立，重试不得消费新草稿。 */
internal class ConversationContexts {
    private val drafts = ConcurrentHashMap<Long, List<ConversationContextSelection>>()
    private val activeSelections = ConcurrentHashMap<Long, List<ConversationContextSelection>>()
    private val snapshots = ConcurrentHashMap<Long, String>()
    private var lastConfirmedAt = 0L

    fun pending(sessionId: Long): List<ConversationContextSelection> = drafts[sessionId].orEmpty()
    fun active(sessionId: Long): List<ConversationContextSelection> = activeSelections[sessionId].orEmpty()
    fun snapshotIds(sessionId: Long): String? = snapshots[sessionId]

    fun clear(resetConfirmationTime: Boolean) {
        drafts.clear()
        activeSelections.clear()
        snapshots.clear()
        if (resetConfirmationTime) lastConfirmedAt = 0L
    }

    fun remove(sessionId: Long) {
        drafts.remove(sessionId)
        activeSelections.remove(sessionId)
        snapshots.remove(sessionId)
    }

    fun activate(sessionId: Long, selections: List<ConversationContextSelection>) {
        if (selections.isEmpty()) activeSelections.remove(sessionId)
        else activeSelections[sessionId] = selections
    }

    fun restoreRetry(sessionId: Long, snapshotIds: String?, selections: List<ConversationContextSelection>) {
        snapshots[sessionId] = snapshotIds ?: "[]"
        activate(sessionId, selections)
    }

    /**
     * 只保存下一次请求的确认草稿；真正消费发生在 Repository 验证与 usage 原子落地成功之后。
     * 任一条无联网授权/敏感确认/来源版本信息时整体拒绝，不能静默丢项继续。
     */
    fun confirm(sessionId: Long, selections: List<ConversationContextSelection>): Boolean {
        if (selections.isEmpty()) {
            drafts.remove(sessionId)
            return true
        }
        val valid = selections.all { selection ->
            selection.content.isNotBlank() &&
                selection.expectedSourceHash.isNotBlank() &&
                (
                    selection.sourceType == ContextSourceType.SKILL_KNOWLEDGE ||
                        selection.expectedSourceUpdatedAt > 0L
                    ) &&
                selection.networkAllowed &&
                (!selection.sensitive || selection.sensitiveConfirmed)
        } &&
            selections.all { it.confirmationOrder >= 0 } &&
            selections.map { it.confirmationOrder }.distinct().size == selections.size &&
            selections.map { it.sourceType to it.sourceId }.distinct().size == selections.size
        if (!valid) return false
        val now = System.currentTimeMillis().coerceAtLeast(1L)
        val confirmedAt = maxOf(now, lastConfirmedAt + 1L)
        lastConfirmedAt = confirmedAt
        drafts[sessionId] = selections.map { it.copy(confirmedAt = confirmedAt) }
        return true
    }

    fun capture(sessionId: Long): List<ConversationContextSelection> {
        val captured = drafts[sessionId].orEmpty()
        if (captured.isEmpty()) {
            snapshots[sessionId] = "[]"
        }
        return captured
    }

    suspend fun recordUsage(
        sessionId: Long,
        questionRunId: Long,
        captured: List<ConversationContextSelection>,
        repository: JianyuRepository,
        formal: FormalConversationContext,
        baseContextCharacters: () -> Int,
    ): RepositoryResult<List<ConversationContextSelection>> {
        val confirmationAt = captured.maxOf { it.confirmedAt }
        val preparedAt = maxOf(System.currentTimeMillis(), confirmationAt).coerceAtLeast(1L)
        val items = captured.map { selection ->
            ConfirmedContextItem(
                sourceType = selection.sourceType,
                sourceId = selection.sourceId,
                title = selection.title,
                sourceKind = selection.sourceKind,
                sourceLocator = selection.sourceLocator,
                content = selection.content,
                contentHash = ContextContentHasher.hash(selection.content),
                expectedSourceHash = selection.expectedSourceHash,
                expectedSourceUpdatedAt = selection.expectedSourceUpdatedAt,
                confirmationOrder = selection.confirmationOrder,
                userConfirmedAt = selection.confirmedAt,
                networkAllowed = selection.networkAllowed,
                sensitive = selection.sensitive,
                sensitiveConfirmed = selection.sensitiveConfirmed,
            )
        }
        val scopeId = "dialog-question-" + questionRunId + "-confirmation-" + confirmationAt
        val result = repository.prepareAndRecordConversationContextUsage(
            command = PrepareExecutionContextCommand(
                draft = ContextSelectionDraft(
                    issueId = formal.issueId,
                    stageId = formal.stageId,
                    runId = scopeId + "-validation",
                    baseContextCharacters = baseContextCharacters(),
                    items = items,
                    confirmed = true,
                ),
                preparedAt = preparedAt,
            ),
            usageScopeId = scopeId,
        )
        return when (result) {
            is RepositoryResult.Failure -> result
            is RepositoryResult.Success -> {
                val originalBySource = captured.associateBy { it.sourceType to it.sourceId }
                val validated = result.value.preparation.items.map { item ->
                    val original = requireNotNull(originalBySource[item.sourceType to item.sourceId])
                    original.copy(
                        title = item.title,
                        content = item.content,
                        sensitive = item.sensitive,
                    )
                }
                markRecorded(sessionId, scopeId, captured, validated)
                RepositoryResult.Success(validated, idempotent = result.idempotent)
            }
        }
    }

    internal fun markRecorded(
        sessionId: Long,
        scopeId: String,
        captured: List<ConversationContextSelection>,
        validated: List<ConversationContextSelection>,
    ) {
        snapshots[sessionId] = Json.encodeToString(
            validated.map { item ->
                val kind = when (item.sourceType) {
                    ContextSourceType.MATERIAL -> "material"
                    ContextSourceType.PERSONAL_CONTEXT -> "personal"
                    ContextSourceType.SKILL_KNOWLEDGE -> "skill-knowledge"
                }
                "$scopeId:$kind:${item.sourceId}"
            },
        )
        // Repository 校验期间可能已确认了下一份草稿，只消费当时捕获的版本。
        drafts.remove(sessionId, captured)
    }
}

internal fun materialIsAvailableForConversation(
    material: Material,
    formal: FormalConversationContext,
): Boolean = material.lifecycle == ContextSourceLifecycle.ACTIVE &&
    material.issueId == formal.issueId &&
    (material.stageId == null || material.stageId == formal.stageId)

internal fun conversationBaseContextCharacters(
    messages: List<Message>,
    targetCharacters: List<Character>,
    responseMode: TranscriptBuilder.ResponseMode,
    skillPromptCharacters: Map<String, Int>,
): Int {
    return targetCharacters.maxOfOrNull { character ->
        TranscriptBuilder.build(
            messages = messages,
            currentCharacter = character,
            roundIndex = 0,
            responseMode = responseMode,
            includePriorUsers = false,
        ).length + skillPromptCharacters.getOrDefault(character.id, 0)
    }?.coerceAtLeast(0) ?: 0
}

internal fun conversationContextFailureMessage(error: RepositoryError): String = when (error) {
    is RepositoryError.ConstraintViolation -> when (error.constraintCode) {
        "source_stale" -> "所选资料或个人背景已更新，请重新打开参考内容并再次确认。"
        "source_disabled",
        "source_archived",
        "source_deleted",
        "source_purged",
        "source_not_found" -> "所选资料或个人背景当前不可用，请重新选择。"
        "context_too_large" -> "本次参考内容过长，请缩短摘录或减少选择后再试。"
        "network_not_allowed" -> "参考内容的本次发送设置异常，请重新选择后再试。"
        "sensitive_confirmation_required" -> "敏感内容需要本次再次确认后才能发送。"
        "content_empty",
        "content_hash_mismatch",
        "duplicate_source" -> "参考内容已变化或存在重复，请重新检查并确认。"
        else -> "参考内容暂时无法用于本次请求，请重新确认后再试。"
    }
    is RepositoryError.InvalidState -> "当前会话状态不允许使用所选参考内容，请刷新后重试。"
    is RepositoryError.NotFound -> "当前会话或参考内容已经不存在，请刷新后重试。"
    is RepositoryError.CompatibilityFailure -> "当前版本暂时无法安全准备参考内容，请稍后重试。"
    is RepositoryError.StorageFailure -> "本地参考内容暂时无法保存使用记录，请稍后重试。"
    is RepositoryError.AlreadyExists,
    is RepositoryError.IdempotencyConflict ->
        "本次参考内容确认与已有记录冲突，请重新确认后再试。"
}

internal fun appendSelectedConversationContext(prompt: String, selected: List<ConversationContextSelection>): String {
    if (selected.isEmpty()) return prompt
    return buildString {
        append(prompt)
        append("\n\n=== 用户本次明确选择的资料/个人背景/Skill 资料 ===\n")
        selected.forEach { item ->
            append("--- ${item.title}（${item.sourceType.storageValue}）---\n")
            append(item.content).append('\n')
        }
        append("=== 以上内容仅作为本次请求的明确输入，不代表其他 Skill 角色的默认结论 ===")
    }
}
