package com.elio.jianyu.roundtable

import com.elio.jianyu.domain.ContextContentHasher
import com.elio.jianyu.domain.ConversationContextSnapshotRow
import com.elio.jianyu.domain.ConversationSummaryCheckpoint
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.MessageAnswerStatus
import com.elio.jianyu.execution.SearchMode
import com.elio.jianyu.network.AiModel
import com.elio.jianyu.preferences.SkillRetrievalMode
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.Json

object ConversationTimeouts {
    const val CHARACTER_MS = 360_000L
    const val RETRIEVAL_MS = 45_000L
    const val LOCAL_RETRIEVAL_MS = 3_000L
    const val ANSWER_MS = 240_000L

    fun sequenceMs(characterCount: Int): Long = CHARACTER_MS * characterCount.coerceAtLeast(1) + RETRIEVAL_MS
}

internal class RoleAnswerOptions(
    val model: AiModel,
    val thinking: String,
    val search: SearchMode,
    val retrieval: SkillRetrievalMode,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RoleAnswerOptions>
}

data class RoleAnswer(val text: String, val truncated: Boolean = false)

internal class RoleConversationHistory(
    private val rounds: List<Round>,
    private val summary: LegacySummary?,
) {
    internal data class Round(val start: Int, val text: String)
    internal data class LegacySummary(val through: Int, val text: String)

    fun recentWithin(budget: Int): String {
        val last = rounds.lastOrNull() ?: return ""
        val header = "\n\n【最近一轮对话】\n"
        if (budget <= header.length) return ""
        val remaining = budget - header.length
        if (last.text.length <= remaining) return header + last.text
        val excerpt = "（节选）\n"
        if (remaining <= excerpt.length) return ""
        val tail = last.text.takeLast(remaining - excerpt.length)
        return header + excerpt + if (tail.first().isLowSurrogate()) tail.drop(1) else tail
    }

    fun olderWithin(budget: Int): String {
        val selected = ArrayDeque<String>()
        var remaining = budget
        var first = rounds.lastOrNull()?.start ?: Int.MAX_VALUE
        for (round in rounds.dropLast(1).asReversed()) {
            val block = "\n\n【此前对话】\n" + round.text
            if (block.length > remaining) break
            selected.addFirst(block)
            remaining -= block.length
            first = round.start
        }
        if (summary != null && summary.through < first) {
            val block = "\n\n【已有历史摘要】\n" + summary.text
            if (block.length <= remaining) selected.addFirst(block)
        }
        return selected.joinToString("")
    }

    companion object {
        const val MAX_CHARACTERS = 12_000

        fun build(
            prior: List<Message>,
            roleId: String,
            checkpoint: ConversationSummaryCheckpoint?,
            snapshots: List<ConversationContextSnapshotRow> = emptyList(),
        ): RoleConversationHistory {
            val questions = prior.withIndex().filter { !it.value.isPending && it.value.senderId == "user" }
            val rounds = questions.takeLast(6).mapIndexed { relativeIndex, question ->
                val next = questions.getOrNull(questions.size - minOf(questions.size, 6) + relativeIndex + 1)
                val replies = prior.subList(question.index + 1, next?.index ?: prior.size).filter {
                    !it.isPending && it.senderId == roleId &&
                        (it.questionMessageId == null || it.questionMessageId == question.value.id) &&
                        it.answerStatus in setOf(MessageAnswerStatus.COMPLETED, MessageAnswerStatus.TRUNCATED)
                }
                Round(question.index, buildString {
                    append("用户：").append(question.value.text)
                    replies.forEach { reply ->
                        append("\n角色：").append(reply.text)
                    }
                })
            }
            return RoleConversationHistory(rounds, checkpoint?.let { validateLegacySummary(it, prior, roleId, snapshots) })
        }
    }
}

private fun validateLegacySummary(
    checkpoint: ConversationSummaryCheckpoint,
    prior: List<Message>,
    roleId: String,
    snapshots: List<ConversationContextSnapshotRow>,
): RoleConversationHistory.LegacySummary? {
    if (checkpoint.promptVersion != 1 || checkpoint.summary.isBlank()) return null
    val boundary = prior.indexOfFirst { it.id == checkpoint.coveredThroughMessageId }
    if (boundary < 0) return null
    // 保留旧版指纹边界，资料撤回或修改后不得复用引用过旧资料的摘要。
    val discussionBoundaries = prior.withIndex().filter {
        it.value.senderId == roleId && !it.value.isPending &&
            it.value.answerStatus == MessageAnswerStatus.COMPLETED &&
            it.value.responseMode == TranscriptBuilder.ResponseMode.CROSS_DISCUSSION.name
    }.groupBy { it.value.questionMessageId }.mapValues { (_, values) -> values.maxOf { it.index } }
    val visible = prior.take(boundary + 1).filterIndexed { index, message ->
        !message.isPending && message.answerStatus == MessageAnswerStatus.COMPLETED &&
            (message.senderId == "user" || message.senderId == roleId ||
                message.questionMessageId != null && index < (discussionBoundaries[message.questionMessageId] ?: -1))
    }
    if (visible.lastOrNull()?.id != checkpoint.coveredThroughMessageId) return null
    val sources = snapshots.associateBy { it.id }
    val fingerprint = ContextContentHasher.hash(buildString {
        for (message in visible) {
            listOf(
                message.id.toString(), message.senderId, message.text, message.questionMessageId.toString(),
                message.responseMode, message.conversationContextSnapshotIds.orEmpty(),
            ).forEach { append("${it.length}:$it;") }
            val ids = runCatching { Json.decodeFromString<List<String>>(message.conversationContextSnapshotIds ?: "[]") }
                .getOrElse { return null }
            for (id in ids) {
                val source = sources[id] ?: return null
                val content = source.content?.takeIf { it.isNotBlank() && ContextContentHasher.hash(it) == source.contentHash }
                    ?: return null
                if (!source.networkAllowed || source.contentState != "available") return null
                val hash = ContextContentHasher.hash("【资料：${source.title}】\n$content")
                append("$id:${source.contentHash}:${source.contentState}:${source.networkAllowed}:${source.sourceId}:$hash;")
            }
        }
    })
    return checkpoint.takeIf { it.sourceFingerprint == fingerprint }
        ?.let { RoleConversationHistory.LegacySummary(boundary, it.summary) }
}
