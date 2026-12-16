package com.elio.jianyu.collaboration

import com.elio.jianyu.domain.CreateDirectedInteractionCommand
import com.elio.jianyu.domain.CreateStandardInteractionCommand
import com.elio.jianyu.domain.ExecutionHistoryScope
import com.elio.jianyu.domain.ExecutionRunEntity
import com.elio.jianyu.domain.ExecutionRunKind
import com.elio.jianyu.domain.ExecutionRuntimeSnapshot
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.domain.createDirectedInteraction
import com.elio.jianyu.domain.createStandardInteraction
import com.elio.jianyu.domain.getExecutionRuntime
import com.elio.jianyu.execution.ExecutionPreparedRunCommand
import com.elio.jianyu.execution.ExecutionRunCoordinator
import com.elio.jianyu.execution.ExecutionThinkingPolicyResolver

internal class CollaborationFollowUps(
    private val repository: JianyuRepository,
    private val executionCoordinator: ExecutionRunCoordinator,
    private val eligibility: OfficialCollaborationSkillEligibility,
    private val modelIdResolver: (String) -> String,
    private val recover: suspend (String, String) -> IssueCollaborationSnapshot,
) {
    suspend fun startStandardFollowUp(
        request: StandardFollowUpRequest,
    ): CollaborationExecutionResult {
        val snapshot = recover(request.issueId, request.stageId)
        if (snapshot.issue.core.currentStage?.id != request.stageId) {
            throw CollaborationStateException("historical_stage_read_only")
        }
        val ids = CollaborationOperationIds.standard(request.operationId)
        existingStandardRuntime(ids.runId)?.let { existing ->
            return resumeStandardFollowUp(
                request = request,
                snapshot = snapshot,
                runtime = existing,
                ids = ids,
            )
        }
        val roster = snapshot.roster
        val executable = roster?.participants.orEmpty()
            .map { it.sourceId }
            .filterTo(mutableSetOf(), eligibility::isExecutable)
        CollaborationInputs.requireValid(StandardFollowUpPolicy.validate(roster, executable))
        val currentRoster = requireNotNull(roster)
        val usage = CollaborationInputs.rebindUsage(
            request.context.usage,
            request.issueId,
            request.stageId,
            ids.runId,
            request.userConfirmedAt,
        )
        CollaborationInputs.requireContext(request.context.contributions, usage)
        val participants = currentRoster.participants
            .sortedBy { it.position }
            .mapIndexed { index, source ->
                source.copy(
                    id = "${ids.runId}-participant-$index",
                    runId = ids.runId,
                    position = index,
                    createdAt = request.userConfirmedAt,
                )
            }
        val run = ExecutionRunEntity(
            id = ids.runId,
            issueId = request.issueId,
            stageId = request.stageId,
            triggerMessageId = ids.userMessageId,
            idempotencyKey = ids.idempotencyKey,
            createdAt = request.userConfirmedAt,
            updatedAt = request.userConfirmedAt,
            runKind = ExecutionRunKind.STANDARD,
            historyScope = ExecutionHistoryScope.FULL_STAGE,
            actualModelId = modelIdResolver(request.model),
            actualThinkingLevel = ExecutionThinkingPolicyResolver.resolve(
                snapshot.issue.core.issue.defaultThinkingPolicy,
                request.thinkingOverride,
                ExecutionRunKind.STANDARD,
            ).level,
            thinkingLevelSource = ExecutionThinkingPolicyResolver.resolve(
                snapshot.issue.core.issue.defaultThinkingPolicy,
                request.thinkingOverride,
                ExecutionRunKind.STANDARD,
            ).source,
        )
        val created = repository.createStandardInteraction(
            CreateStandardInteractionCommand(
                userMessage = CollaborationInputs.userMessage(
                    messageId = ids.userMessageId,
                    issueId = request.issueId,
                    stageId = request.stageId,
                    text = request.question,
                    timestamp = request.userConfirmedAt,
                    roundIndex = request.roundIndex,
                    sessionTitle = snapshot.issue.core.issue.title,
                ),
                run = run,
                participants = participants,
                budget = request.budget,
                contextUsage = usage,
            ),
        ).valueOrThrow()
        val executed = executionCoordinator.startPrepared(
            ExecutionPreparedRunCommand(
                runId = created.runtime.run.id,
                issueId = request.issueId,
                stageId = request.stageId,
                currentUserInput = request.question,
                roundIndex = request.roundIndex,
                userConfirmedAt = request.userConfirmedAt,
                model = request.model,
                searchMode = request.searchMode,
                contributions = request.context.contributions,
            ),
        )
        return CollaborationExecutionResult(executed.runtime)
    }

    private suspend fun existingStandardRuntime(runId: String): ExecutionRuntimeSnapshot? =
        when (val result = repository.getExecutionRuntime(runId)) {
            is RepositoryResult.Success -> result.value
            is RepositoryResult.Failure -> when (result.error) {
                is RepositoryError.NotFound -> null
                else -> throw CollaborationRepositoryException(result.error)
            }
        }

    private suspend fun resumeStandardFollowUp(
        request: StandardFollowUpRequest,
        snapshot: IssueCollaborationSnapshot,
        runtime: ExecutionRuntimeSnapshot,
        ids: StandardOperationIds,
    ): CollaborationExecutionResult {
        val run = runtime.run
        val trigger = snapshot.issue.core.messages.singleOrNull { it.id == run.triggerMessageId }
        val replayMatches = run.id == ids.runId &&
            run.issueId == request.issueId &&
            run.stageId == request.stageId &&
            run.idempotencyKey == ids.idempotencyKey &&
            run.triggerMessageId == ids.userMessageId &&
            run.runKind == ExecutionRunKind.STANDARD &&
            run.historyScope == ExecutionHistoryScope.FULL_STAGE &&
            run.parentRunId == null &&
            run.retryOfRunId == null &&
            run.discussionId == null &&
            trigger != null &&
            trigger.issueId == request.issueId &&
            trigger.stageId == request.stageId &&
            trigger.senderId == "user" &&
            trigger.text == request.question
        if (!replayMatches) {
            throw CollaborationStateException("standard_replay_conflict")
        }
        val contributions = repository.listRunContextUsage(run.id)
            .valueOrThrow()
            .map { snapshot ->
                CollaborationInputs.toContribution(snapshot)
                    ?: throw CollaborationStateException("standard_replay_context_unavailable")
            }
        val executed = executionCoordinator.startPrepared(
            ExecutionPreparedRunCommand(
                runId = run.id,
                issueId = run.issueId,
                stageId = run.stageId,
                currentUserInput = requireNotNull(trigger).text,
                roundIndex = trigger.roundIndex,
                userConfirmedAt = run.createdAt,
                model = request.model,
                searchMode = request.searchMode,
                contributions = contributions,
            ),
        )
        return CollaborationExecutionResult(executed.runtime)
    }

    suspend fun startDirected(
        request: DirectedResponseRequest,
    ): CollaborationExecutionResult {
        val snapshot = recover(request.issueId, request.stageId)
        val validation = DirectedResponsePolicy.validate(
            roster = snapshot.roster,
            selectedSkillIds = listOf(request.selectedSkillId),
            executableSkillIds = setOfNotNull(
                request.selectedSkillId.takeIf(eligibility::isExecutable),
            ),
        )
        CollaborationInputs.requireValid(validation)
        val ids = CollaborationOperationIds.directed(request.operationId)
        val usage = CollaborationInputs.rebindUsage(
            request.context.usage,
            request.issueId,
            request.stageId,
            ids.runId,
            request.userConfirmedAt,
        )
        CollaborationInputs.requireContext(request.context.contributions, usage)
        val source = requireNotNull(snapshot.roster)
            .participants.single { it.sourceId == request.selectedSkillId }
        val participant = source.copy(
            id = "${ids.runId}-participant-0",
            runId = ids.runId,
            position = 0,
            createdAt = request.userConfirmedAt,
        )
        val run = ExecutionRunEntity(
            id = ids.runId,
            issueId = request.issueId,
            stageId = request.stageId,
            triggerMessageId = ids.userMessageId,
            idempotencyKey = ids.idempotencyKey,
            createdAt = request.userConfirmedAt,
            updatedAt = request.userConfirmedAt,
            runKind = ExecutionRunKind.DIRECTED_RESPONSE,
            historyScope = CollaborationInputs.historyScope(request.context.selectedMessageIds),
            actualModelId = modelIdResolver(request.model),
            actualThinkingLevel = ExecutionThinkingPolicyResolver.resolve(
                snapshot.issue.core.issue.defaultThinkingPolicy,
                request.thinkingOverride,
                ExecutionRunKind.DIRECTED_RESPONSE,
            ).level,
            thinkingLevelSource = ExecutionThinkingPolicyResolver.resolve(
                snapshot.issue.core.issue.defaultThinkingPolicy,
                request.thinkingOverride,
                ExecutionRunKind.DIRECTED_RESPONSE,
            ).source,
        )
        val created = repository.createDirectedInteraction(
            CreateDirectedInteractionCommand(
                userMessage = CollaborationInputs.userMessage(
                    messageId = ids.userMessageId,
                    issueId = request.issueId,
                    stageId = request.stageId,
                    text = request.question,
                    timestamp = request.userConfirmedAt,
                    roundIndex = request.roundIndex,
                    sessionTitle = snapshot.issue.core.issue.title,
                ),
                run = run,
                participant = participant,
                budget = request.budget,
                contextUsage = usage,
                selectedMessageIds = request.context.selectedMessageIds,
            ),
        ).valueOrThrow()
        val executed = executionCoordinator.startPrepared(
            ExecutionPreparedRunCommand(
                runId = created.runtime.run.id,
                issueId = request.issueId,
                stageId = request.stageId,
                currentUserInput = request.question,
                roundIndex = request.roundIndex,
                userConfirmedAt = request.userConfirmedAt,
                model = request.model,
                searchMode = request.searchMode,
                contributions = request.context.contributions,
            ),
        )
        return CollaborationExecutionResult(executed.runtime)
    }
}
