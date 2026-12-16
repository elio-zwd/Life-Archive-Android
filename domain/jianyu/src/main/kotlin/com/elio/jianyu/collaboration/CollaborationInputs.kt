package com.elio.jianyu.collaboration

import com.elio.jianyu.domain.AppendDomainMessageCommand
import com.elio.jianyu.domain.ContextUsageSnapshot
import com.elio.jianyu.domain.ContextUsageWriteSet
import com.elio.jianyu.domain.ExecutionHistoryScope
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.execution.ExecutionContextContribution
import com.elio.jianyu.execution.ExecutionContextGate

internal object CollaborationInputs {
    fun userMessage(
        messageId: Long,
        issueId: String,
        stageId: String,
        text: String,
        timestamp: Long,
        roundIndex: Int,
        sessionTitle: String,
    ) = AppendDomainMessageCommand(
        messageId = messageId,
        issueId = issueId,
        stageId = stageId,
        executionRunId = null,
        participantSnapshotId = null,
        senderId = "user",
        senderName = "你",
        avatar = "我",
        text = text,
        timestamp = timestamp,
        isPending = false,
        roundIndex = roundIndex,
        compatibilitySessionTitle = sessionTitle,
    )

    fun historyScope(messageIds: List<Long>): ExecutionHistoryScope =
        if (messageIds.isEmpty()) ExecutionHistoryScope.NO_HISTORY
        else ExecutionHistoryScope.EXPLICIT_MESSAGES

    fun rebindUsage(
        source: ContextUsageWriteSet,
        issueId: String,
        stageId: String,
        runId: String,
        createdAt: Long,
    ): ContextUsageWriteSet = ContextUsageWriteSet(
        materials = source.materials.mapIndexed { index, usage ->
            usage.copy(
                id = "$runId-material-usage-$index",
                issueId = issueId,
                stageId = stageId,
                runId = runId,
                createdAt = createdAt,
            )
        },
        personalContexts = source.personalContexts.mapIndexed { index, usage ->
            usage.copy(
                id = "$runId-personal-usage-$index",
                issueId = issueId,
                stageId = stageId,
                runId = runId,
                createdAt = createdAt,
            )
        },
        skillKnowledge = source.skillKnowledge.mapIndexed { index, usage ->
            usage.copy(
                id = "$runId-skill-knowledge-usage-$index",
                issueId = issueId,
                stageId = stageId,
                runId = runId,
                createdAt = createdAt,
            )
        },
        sourceExpectations = source.sourceExpectations,
    )

    fun requireContext(
        contributions: List<ExecutionContextContribution>,
        usage: ContextUsageWriteSet,
    ) {
        ExecutionContextGate.validate(contributions, usage)?.let { failure ->
            throw CollaborationStateException(failure.code.storageValue)
        }
    }

    fun requireValid(result: CollaborationValidationResult) {
        if (!result.valid) throw CollaborationStateException(result.code.name.lowercase())
    }

    fun toContribution(snapshot: ContextUsageSnapshot): ExecutionContextContribution? {
        val content = snapshot.content ?: return null
        val hash = snapshot.contentHash ?: return null
        return ExecutionContextContribution(
            sourceId = snapshot.sourceId ?: "snapshot-${hash.take(20)}",
            sourceType = snapshot.sourceType.storageValue,
            content = content,
            contentHash = hash,
            userConfirmedAt = snapshot.userConfirmedAt,
            networkAllowed = snapshot.networkAllowed,
            sensitive = snapshot.sensitive,
        )
    }
}

internal fun <T> RepositoryResult<T>.valueOrThrow(): T = when (this) {
    is RepositoryResult.Success -> value
    is RepositoryResult.Failure -> throw CollaborationRepositoryException(error)
}
