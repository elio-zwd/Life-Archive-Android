package com.elio.jianyu.data

import com.elio.jianyu.domain.*

internal object CollaborationValidation {
    fun validateContextUsage(
        run: ExecutionRunEntity,
        usage: ContextUsageWriteSet,
    ): RepositoryError? {
        val materialValid = usage.materials.all { item ->
            item.runId == run.id &&
                item.issueId == run.issueId &&
                item.stageId == run.stageId &&
                item.contentSnapshot?.isNotBlank() == true &&
                item.contentHash == ContextContentHasher.hash(requireNotNull(item.contentSnapshot)) &&
                item.networkAllowed &&
                item.userConfirmedAt > 0L
        }
        val personalValid = usage.personalContexts.all { item ->
            item.runId == run.id &&
                item.issueId == run.issueId &&
                item.stageId == run.stageId &&
                item.contentSnapshot?.isNotBlank() == true &&
                item.contentHash == ContextContentHasher.hash(requireNotNull(item.contentSnapshot)) &&
                item.networkAllowed &&
                item.userConfirmedAt > 0L
        }
        val skillKnowledgeValid = usage.skillKnowledge.all { item ->
            item.runId == run.id &&
                item.issueId == run.issueId &&
                item.stageId == run.stageId &&
                item.sourceSkillId.isNotBlank() &&
                item.documentId.isNotBlank() &&
                item.titleSnapshot.isNotBlank() &&
                item.relativePathSnapshot.isNotBlank() &&
                item.contentSnapshot.isNotBlank() &&
                item.contentHash == ContextContentHasher.hash(item.contentSnapshot) &&
                item.userConfirmedAt > 0L
        }
        return if (materialValid && personalValid && skillKnowledgeValid) null else {
            RepositoryError.ConstraintViolation(
                "create_collaboration_runtime",
                "context_usage_invalid",
            )
        }
    }

    fun validateUserMessage(
        command: AppendDomainMessageCommand,
        run: ExecutionRunEntity,
    ) {
        require(command.messageId > 0L)
        require(command.issueId == run.issueId)
        require(command.stageId == run.stageId)
        require(command.executionRunId == null)
        require(command.participantSnapshotId == null)
        require(command.senderId == "user")
        require(!command.isPending)
        require(command.text.isNotBlank())
    }

    fun historyScopeFor(selectedMessageIds: List<Long>): ExecutionHistoryScope =
        if (selectedMessageIds.isEmpty()) ExecutionHistoryScope.NO_HISTORY
        else ExecutionHistoryScope.EXPLICIT_MESSAGES

    fun sameRunCreationPayload(
        existing: ExecutionRunEntity,
        requested: ExecutionRunEntity,
    ): Boolean = existing.id == requested.id &&
        existing.issueId == requested.issueId &&
        existing.stageId == requested.stageId &&
        existing.triggerMessageId == requested.triggerMessageId &&
        existing.idempotencyKey == requested.idempotencyKey &&
        existing.retryOfRunId == requested.retryOfRunId &&
        existing.runKind == requested.runKind &&
        existing.parentRunId == requested.parentRunId &&
        existing.discussionId == requested.discussionId &&
        existing.historyScope == requested.historyScope &&
        existing.createdAt == requested.createdAt

    fun messageMatches(
        existing: Message,
        command: AppendDomainMessageCommand,
    ): Boolean = existing.id == command.messageId &&
        existing.issueId == command.issueId &&
        existing.stageId == command.stageId &&
        existing.executionRunId == null &&
        existing.participantSnapshotId == null &&
        existing.senderId == command.senderId &&
        existing.senderName == command.senderName &&
        existing.avatar == command.avatar &&
        existing.text == command.text &&
        existing.timestamp == command.timestamp &&
        !existing.isPending &&
        existing.roundIndex == command.roundIndex

    fun messageUsageMatches(
        existing: List<ExecutionMessageUsageSnapshotEntity>,
        run: ExecutionRunEntity,
        requestedMessageIds: List<Long>,
    ): Boolean = existing.map { it.sourceMessageId } == requestedMessageIds &&
        existing.all { it.runId == run.id }
}
