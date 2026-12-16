package com.elio.jianyu.data

import com.elio.jianyu.domain.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class CollaborationRepositoryComponent(
    private val transactions: JianyuRepositoryTransactions,
) {
    private val json = Json

    suspend fun createStandardInteraction(
        command: CreateStandardInteractionCommand,
    ): RepositoryResult<CollaborationStartResult> = transactions.collaborationTransaction(
        "create_standard_interaction",
    ) {
        CollaborationValidation.validateUserMessage(command.userMessage, command.run)

        val existingRun = core.getExecutionRunByIdempotencyKey(command.run.idempotencyKey)
        if (existingRun != null) {
            val existing = loadIdempotentRuntime(
                command.run,
                command.participants,
                command.contextUsage,
            )
            val existingMessage = core.getMessage(command.userMessage.messageId)
            val usage = collaboration.getMessageUsageSnapshotsForRun(existingRun.id)
            if (
                existing != null &&
                existingMessage != null &&
                CollaborationValidation.messageMatches(existingMessage, command.userMessage) &&
                usage.isEmpty()
            ) {
                return@collaborationTransaction RepositoryResult.Success(
                    CollaborationStartResult(existing),
                    idempotent = true,
                )
            }
            return@collaborationTransaction idempotencyConflict(
                "create_standard_interaction",
                command.run.idempotencyKey,
            )
        }

        validateStageAndActiveRun(command.run)?.let {
            return@collaborationTransaction RepositoryResult.Failure(it)
        }
        CollaborationValidation.validateContextUsage(command.run, command.contextUsage)?.let {
            return@collaborationTransaction RepositoryResult.Failure(it)
        }

        insertUserMessage(command.userMessage)
        val runtime = insertRuntime(
            run = command.run,
            participants = command.participants,
            budgetRootRunId = command.run.id,
            budget = command.budget,
            contextUsage = command.contextUsage,
            messageUsage = emptyList(),
        )
        RepositoryResult.Success(CollaborationStartResult(runtime))
    }

    suspend fun createDirectedInteraction(
        command: CreateDirectedInteractionCommand,
    ): RepositoryResult<CollaborationStartResult> = transactions.collaborationTransaction(
        "create_directed_interaction",
    ) {
        CollaborationValidation.validateUserMessage(command.userMessage, command.run)
        require(command.run.discussionId == null)
        require(command.run.parentRunId == null)
        require(command.run.retryOfRunId == null)
        require(command.run.historyScope == CollaborationValidation.historyScopeFor(command.selectedMessageIds))

        loadIdempotentRuntime(command.run, listOf(command.participant), command.contextUsage)
            ?.let { existing ->
                val existingMessage = core.getMessage(command.userMessage.messageId)
                val usage = collaboration.getMessageUsageSnapshotsForRun(existing.run.id)
                if (
                    existingMessage != null &&
                    CollaborationValidation.messageMatches(existingMessage, command.userMessage) &&
                    CollaborationValidation.messageUsageMatches(usage, command.run, command.selectedMessageIds)
                ) {
                    return@collaborationTransaction RepositoryResult.Success(
                        CollaborationStartResult(existing, messageUsage = usage),
                        idempotent = true,
                    )
                }
                return@collaborationTransaction idempotencyConflict(
                    "create_directed_interaction",
                    command.run.idempotencyKey,
                )
            }

        validateStageAndActiveRun(command.run)?.let {
            return@collaborationTransaction RepositoryResult.Failure(it)
        }
        CollaborationValidation.validateContextUsage(command.run, command.contextUsage)?.let {
            return@collaborationTransaction RepositoryResult.Failure(it)
        }

        insertUserMessage(command.userMessage)
        val messageUsage = buildMessageUsage(
            run = command.run,
            selectedMessageIds = command.selectedMessageIds,
            usedAt = command.run.createdAt,
        ) ?: return@collaborationTransaction invalidState(
            "create_directed_interaction",
            "message_usage_invalid",
        )
        val runtime = insertRuntime(
            run = command.run,
            participants = listOf(command.participant),
            budgetRootRunId = command.run.id,
            budget = command.budget,
            contextUsage = command.contextUsage,
            messageUsage = messageUsage,
        )
        RepositoryResult.Success(
            CollaborationStartResult(runtime, messageUsage = messageUsage),
        )
    }

    suspend fun createCrossDiscussionResponse(
        command: CreateCrossDiscussionResponseCommand,
    ): RepositoryResult<CollaborationStartResult> = transactions.collaborationTransaction(
        "create_cross_discussion_response",
    ) {
        CollaborationValidation.validateUserMessage(command.userMessage, command.run)
        require(command.run.parentRunId == null)
        require(command.run.retryOfRunId == null)
        require(command.run.historyScope == CollaborationValidation.historyScopeFor(command.selectedMessageIds))
        require(command.session.status == CrossDiscussionStatus.RESPONDING)
        require(command.session.synthesisRunId == null)
        require(command.session.integratorSkillId == "meeting-to-action")

        val existingSession = collaboration.getCrossDiscussionSessionByIdempotencyKey(
            command.session.idempotencyKey,
        )
        if (existingSession != null) {
            val existingRuntime = loadIdempotentRuntime(
                command.run,
                command.participants,
                command.contextUsage,
            )
            val existingMessage = core.getMessage(command.userMessage.messageId)
            val usage = collaboration.getMessageUsageSnapshotsForRun(command.run.id)
            if (
                existingRuntime != null &&
                existingSession == command.session &&
                existingMessage != null &&
                CollaborationValidation.messageMatches(existingMessage, command.userMessage) &&
                CollaborationValidation.messageUsageMatches(usage, command.run, command.selectedMessageIds)
            ) {
                return@collaborationTransaction RepositoryResult.Success(
                    CollaborationStartResult(existingRuntime, existingSession, usage),
                    idempotent = true,
                )
            }
            return@collaborationTransaction idempotencyConflict(
                "create_cross_discussion_response",
                command.session.idempotencyKey,
            )
        }

        validateStageAndActiveRun(command.run)?.let {
            return@collaborationTransaction RepositoryResult.Failure(it)
        }
        CollaborationValidation.validateContextUsage(command.run, command.contextUsage)?.let {
            return@collaborationTransaction RepositoryResult.Failure(it)
        }

        insertUserMessage(command.userMessage)
        val messageUsage = buildMessageUsage(
            run = command.run,
            selectedMessageIds = command.selectedMessageIds,
            usedAt = command.run.createdAt,
        ) ?: return@collaborationTransaction invalidState(
            "create_cross_discussion_response",
            "message_usage_invalid",
        )
        val runtime = insertRuntime(
            run = command.run,
            participants = command.participants,
            budgetRootRunId = command.run.id,
            budget = command.budget,
            contextUsage = command.contextUsage,
            messageUsage = messageUsage,
        )
        collaboration.insertCrossDiscussionSession(command.session)
        RepositoryResult.Success(
            CollaborationStartResult(runtime, command.session, messageUsage),
        )
    }

    suspend fun transitionCrossDiscussion(
        command: TransitionCrossDiscussionCommand,
    ): RepositoryResult<CrossDiscussionSessionEntity> = transactions.collaborationTransaction(
        "transition_cross_discussion",
    ) {
        val current = collaboration.getCrossDiscussionSession(command.sessionId)
            ?: return@collaborationTransaction RepositoryResult.Failure(
                RepositoryError.NotFound("cross_discussion_session", command.sessionId),
            )
        val target = current.copy(
            synthesisRunId = command.synthesisRunId ?: current.synthesisRunId,
            status = command.newStatus,
            successfulParticipantIdsJson = json.encodeToString(command.successfulParticipantIds),
            failedParticipantIdsJson = json.encodeToString(command.failedParticipantIds),
            partialSynthesisConfirmedAt = command.partialSynthesisConfirmedAt
                ?: current.partialSynthesisConfirmedAt,
            updatedAt = command.updatedAt,
            failureCode = command.failureCode,
        )
        if (target == current) {
            return@collaborationTransaction RepositoryResult.Success(current, idempotent = true)
        }
        if (
            collaboration.compareAndSetCrossDiscussionSession(
                sessionId = command.sessionId,
                expectedStatuses = command.expectedStatuses.map { it.storageValue },
                synthesisRunId = target.synthesisRunId,
                newStatus = target.status.storageValue,
                successfulParticipantIdsJson = target.successfulParticipantIdsJson,
                failedParticipantIdsJson = target.failedParticipantIdsJson,
                partialSynthesisConfirmedAt = target.partialSynthesisConfirmedAt,
                updatedAt = target.updatedAt,
                failureCode = target.failureCode,
            ) != 1
        ) {
            return@collaborationTransaction invalidState(
                "transition_cross_discussion",
                "expected_state_mismatch",
            )
        }
        RepositoryResult.Success(requireNotNull(collaboration.getCrossDiscussionSession(command.sessionId)))
    }

    suspend fun getStageCollaboration(
        stageId: String,
    ): RepositoryResult<StageCollaborationSnapshot> = transactions.collaborationTransaction(
        "get_stage_collaboration",
    ) {
        if (core.getStage(stageId) == null) {
            return@collaborationTransaction RepositoryResult.Failure(
                RepositoryError.NotFound("stage", stageId),
            )
        }
        val discussions = collaboration.getCrossDiscussionSessionsForStage(stageId)
        val runIds = discussions.flatMap { session ->
            listOfNotNull(session.responseRunId, session.synthesisRunId)
        }.distinct()
        RepositoryResult.Success(
            StageCollaborationSnapshot(
                discussions = discussions,
                messageUsageByRun = runIds.associateWith {
                    collaboration.getMessageUsageSnapshotsForRun(it)
                },
            ),
        )
    }

    suspend fun listExecutionMessageUsage(
        runId: String,
    ): RepositoryResult<List<ExecutionMessageUsageSnapshotEntity>> =
        transactions.collaborationTransaction("list_execution_message_usage") {
            if (core.getExecutionRun(runId) == null) {
                return@collaborationTransaction RepositoryResult.Failure(
                    RepositoryError.NotFound("execution_run", runId),
                )
            }
            RepositoryResult.Success(collaboration.getMessageUsageSnapshotsForRun(runId))
        }

    private suspend fun CollaborationTransactionScope.loadIdempotentRuntime(
        requestedRun: ExecutionRunEntity,
        requestedParticipants: List<ExecutionParticipantSnapshotEntity>,
        contextUsage: ContextUsageWriteSet,
    ): ExecutionRuntimeSnapshot? {
        val existing = core.getExecutionRunByIdempotencyKey(requestedRun.idempotencyKey)
            ?: return null
        return if (
            CollaborationValidation.sameRunCreationPayload(existing, requestedRun) &&
            core.getParticipantSnapshots(existing.id) == requestedParticipants.sortedBy { it.position } &&
            contextUsageMatches(existing.id, contextUsage)
        ) {
            loadRuntime(existing, resolveBudgetRoot(existing))
        } else {
            null
        }
    }

    private suspend fun CollaborationTransactionScope.validateStageAndActiveRun(
        run: ExecutionRunEntity,
    ): RepositoryError? {
        val stage = core.getStage(run.stageId)
        if (stage == null || stage.issueId != run.issueId) {
            return RepositoryError.NotFound("stage", run.stageId)
        }
        val active = core.getExecutionRunsForIssue(run.issueId).firstOrNull { existing ->
            existing.stageId == run.stageId &&
                existing.status in setOf(
                    ExecutionRunStatus.NOT_STARTED,
                    ExecutionRunStatus.RUNNING,
                    ExecutionRunStatus.PARTIAL_SUCCESS,
                )
        }
        return active?.let {
            RepositoryError.InvalidState("create_collaboration_runtime", "stage_has_active_run")
        }
    }

    private suspend fun CollaborationTransactionScope.insertUserMessage(
        command: AppendDomainMessageCommand,
    ) {
        val issue = requireNotNull(core.getIssue(command.issueId))
        val existing = core.getMessage(command.messageId)
        if (existing != null) {
            check(CollaborationValidation.messageMatches(existing, command))
            return
        }
        val sessionId = ensureCompatibilitySession(issue, command)
        core.insertDomainMessage(
            Message(
                id = command.messageId,
                chatId = sessionId,
                senderId = command.senderId,
                senderName = command.senderName,
                avatar = command.avatar,
                text = command.text,
                timestamp = command.timestamp,
                isPending = false,
                roundIndex = command.roundIndex,
                issueId = command.issueId,
                stageId = command.stageId,
                executionRunId = null,
                participantSnapshotId = null,
            ),
        )
    }

    private suspend fun CollaborationTransactionScope.ensureCompatibilitySession(
        issue: IssueEntity,
        command: AppendDomainMessageCommand,
    ): Long {
        issue.legacyChatSessionId?.let { sessionId ->
            if (core.getCompatibilitySession(sessionId) == null) {
                throw RepositoryCompatibilityAbort("missing_legacy_chat_session")
            }
            return sessionId
        }
        val sessionId = core.insertCompatibilitySession(
            ChatSession(
                title = command.compatibilitySessionTitle.ifBlank { issue.title },
                createdAt = command.timestamp,
            ),
        )
        check(
            core.updateIssue(
                issue.copy(
                    updatedAt = maxOf(issue.updatedAt, command.timestamp),
                    legacyChatSessionId = sessionId,
                ),
            ) == 1,
        )
        return sessionId
    }

    private suspend fun CollaborationTransactionScope.buildMessageUsage(
        run: ExecutionRunEntity,
        selectedMessageIds: List<Long>,
        usedAt: Long,
    ): List<ExecutionMessageUsageSnapshotEntity>? {
        if (selectedMessageIds.isEmpty()) return emptyList()
        return selectedMessageIds.mapIndexed { index, messageId ->
            val message = core.getMessage(messageId) ?: return null
            if (
                message.issueId != run.issueId ||
                message.stageId != run.stageId ||
                message.isPending ||
                message.executionRunId == run.id ||
                message.text.isBlank()
            ) {
                return null
            }
            ExecutionMessageUsageSnapshotEntity(
                id = "${run.id}-message-usage-$index",
                runId = run.id,
                sourceMessageId = message.id,
                sourceExecutionRunId = message.executionRunId,
                sourceParticipantSnapshotId = message.participantSnapshotId,
                senderIdSnapshot = message.senderId,
                senderNameSnapshot = message.senderName,
                contentSnapshot = message.text,
                contentHash = ContextContentHasher.hash(message.text),
                usageOrder = index,
                usedAt = usedAt,
            )
        }
    }

    private suspend fun CollaborationTransactionScope.insertRuntime(
        run: ExecutionRunEntity,
        participants: List<ExecutionParticipantSnapshotEntity>,
        budgetRootRunId: String,
        budget: ExecutionRuntimeBudgetConfig,
        contextUsage: ContextUsageWriteSet,
        messageUsage: List<ExecutionMessageUsageSnapshotEntity>,
    ): ExecutionRuntimeSnapshot {
        require(participants.isNotEmpty())
        require(validateParticipantPayload(participants))
        core.insertExecutionRun(run)
        val sortedParticipants = participants.sortedBy { it.position }
        core.insertParticipantSnapshots(sortedParticipants)
        core.insertParticipantStates(
            sortedParticipants.map { participant ->
                ExecutionParticipantStateEntity(
                    participantSnapshotId = participant.id,
                    runId = run.id,
                    updatedAt = run.createdAt,
                )
            },
        )
        if (budgetRootRunId == run.id) {
            core.insertRunBudget(
                ExecutionRunBudgetEntity(
                    rootRunId = run.id,
                    maxCharacters = budget.maxCharacters,
                    maxSearchQueriesPerCharacter = budget.maxSearchQueriesPerCharacter,
                    maxOutputTokensPerAnswer = budget.maxOutputTokensPerAnswer,
                    updatedAt = run.createdAt,
                ),
            )
        } else {
            val root = core.getRunBudget(budgetRootRunId)
            require(root != null && !root.closed)
        }
        val sortedUsage = contextUsage.sorted()
        if (sortedUsage.materials.isNotEmpty()) core.insertMaterialUsages(sortedUsage.materials)
        if (sortedUsage.personalContexts.isNotEmpty()) {
            core.insertPersonalContextUsages(sortedUsage.personalContexts)
        }
        if (sortedUsage.skillKnowledge.isNotEmpty()) {
            core.insertSkillKnowledgeUsages(sortedUsage.skillKnowledge)
        }
        if (messageUsage.isNotEmpty()) collaboration.insertMessageUsageSnapshots(messageUsage)
        return loadRuntime(run, budgetRootRunId)
    }

    private suspend fun CollaborationTransactionScope.loadRuntime(
        run: ExecutionRunEntity,
        budgetRootRunId: String,
    ): ExecutionRuntimeSnapshot = ExecutionRuntimeSnapshot(
        run = run,
        participants = core.getParticipantSnapshots(run.id),
        participantStates = core.getParticipantStates(run.id),
        budget = requireNotNull(core.getRunBudget(budgetRootRunId)),
    )

    private suspend fun CollaborationTransactionScope.resolveBudgetRoot(
        run: ExecutionRunEntity,
    ): String {
        var current = run
        val visited = mutableSetOf<String>()
        while (true) {
            check(visited.add(current.id))
            val parentId = current.retryOfRunId ?: current.parentRunId ?: return current.id
            current = core.getExecutionRun(parentId)
                ?: throw RepositoryCompatibilityAbort("missing_execution_parent")
        }
    }

    private suspend fun CollaborationTransactionScope.contextUsageMatches(
        runId: String,
        requested: ContextUsageWriteSet,
    ): Boolean {
        val sorted = requested.sorted()
        return core.getMaterialUsagesForRun(runId) == sorted.materials &&
            core.getPersonalContextUsagesForRun(runId) == sorted.personalContexts &&
            core.getSkillKnowledgeUsagesForRun(runId) == sorted.skillKnowledge
    }

    private fun <T> idempotencyConflict(operation: String, key: String): RepositoryResult<T> =
        RepositoryResult.Failure(RepositoryError.IdempotencyConflict(operation, key))

    private fun <T> invalidState(operation: String, code: String): RepositoryResult<T> =
        RepositoryResult.Failure(RepositoryError.InvalidState(operation, code))
}
