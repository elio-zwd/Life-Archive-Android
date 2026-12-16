package com.elio.jianyu.execution

import com.elio.jianyu.domain.ExecutionHistoryScope
import com.elio.jianyu.domain.ExecutionRuntimeSnapshot
import com.elio.jianyu.domain.IssueRecoverySnapshot
import com.elio.jianyu.domain.StageEntity

internal suspend fun ExecutionPersistenceGateway.historyFor(
    runtime: ExecutionRuntimeSnapshot,
    issueRecovery: IssueRecoverySnapshot,
    stage: StageEntity,
): List<ExecutionHistoryEntry> = when (runtime.run.historyScope) {
    ExecutionHistoryScope.FULL_STAGE -> issueRecovery.core.messages
        .asSequence()
        .filter { message ->
            message.stageId == stage.id &&
                message.id != runtime.run.triggerMessageId &&
                !message.isPending &&
                message.executionRunId != runtime.run.id
        }
        .sortedWith(compareBy({ it.timestamp }, { it.id }))
        .mapIndexed { index, message ->
            ExecutionHistoryEntry(
                sourceMessageId = message.id,
                senderName = message.senderName,
                content = message.text,
                usageOrder = index,
                sourceExecutionRunId = message.executionRunId,
                sourceParticipantSnapshotId = message.participantSnapshotId,
            )
        }
        .toList()
    ExecutionHistoryScope.EXPLICIT_MESSAGES -> listMessageUsage(runtime.run.id)
        .sortedWith(compareBy({ it.usageOrder }, { it.sourceMessageId }))
        .map { usage ->
            ExecutionHistoryEntry(
                sourceMessageId = usage.sourceMessageId,
                senderName = usage.senderNameSnapshot,
                content = usage.contentSnapshot,
                usageOrder = usage.usageOrder,
                sourceExecutionRunId = usage.sourceExecutionRunId,
                sourceParticipantSnapshotId = usage.sourceParticipantSnapshotId,
            )
        }
    ExecutionHistoryScope.NO_HISTORY -> {
        check(listMessageUsage(runtime.run.id).isEmpty()) {
            "NO_HISTORY Run 不得存在消息使用快照"
        }
        emptyList()
    }
}
