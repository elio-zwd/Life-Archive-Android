package com.elio.jianyu.ui.screens.execution

import com.elio.jianyu.domain.ExecutionRunEntity
import com.elio.jianyu.domain.ExecutionRunStatus
import com.elio.jianyu.domain.ExecutionRuntimeSnapshot
import com.elio.jianyu.domain.IssueRecoverySnapshot
import com.elio.jianyu.domain.IssueThinkingPolicy
import com.elio.jianyu.execution.ExecutionErrorCode
import com.elio.jianyu.execution.SearchMode

private val ACTIVE_RUN_STATES = setOf(
    ExecutionRunStatus.NOT_STARTED,
    ExecutionRunStatus.RUNNING,
    ExecutionRunStatus.PARTIAL_SUCCESS,
)
private val RETRYABLE_RUN_STATES = setOf(
    ExecutionRunStatus.RETRYABLE,
    ExecutionRunStatus.STOPPED,
)

internal fun issueExecutionContent(
    recovery: IssueRecoverySnapshot,
    runtime: ExecutionRuntimeSnapshot?,
    selectedStageId: String?,
    executionAvailable: Boolean,
    selectedSearchMode: SearchMode,
    selectedThinkingOverride: IssueThinkingPolicy?,
): IssueExecutionUiState.Content {
    val stage = selectedStageId
        ?.let { id -> recovery.core.stages.firstOrNull { it.id == id } }
        ?: recovery.core.currentStage
    val participants = runtime?.let { current -> mapParticipants(current, recovery) }.orEmpty()
    val run = runtime?.run
    return IssueExecutionUiState.Content(
        issueId = recovery.core.issue.id,
        issueTitle = recovery.core.issue.title,
        stageId = stage?.id,
        stageTitle = stage?.title,
        phase = phaseFor(runtime),
        runId = run?.id,
        runStatus = run?.status,
        participants = participants,
        budget = runtime?.budget?.toUi(),
        failureCode = run?.failureCode,
        failureMessage = run?.failureMessage,
        executionAvailable = executionAvailable,
        canStop = executionAvailable && run?.status in ACTIVE_RUN_STATES,
        canRetry = executionAvailable && run?.status in RETRYABLE_RUN_STATES,
        canRecoverInterrupted = executionAvailable && run?.status in ACTIVE_RUN_STATES,
        issueDefaultThinkingPolicy = recovery.core.issue.defaultThinkingPolicy,
        thinkingOverride = selectedThinkingOverride,
        canChangeIssueDefaultThinkingPolicy = recovery.core.runs.none { existing ->
            existing.status in ACTIVE_RUN_STATES
        },
        actualModelId = run?.actualModelId,
        actualThinkingLevel = run?.actualThinkingLevel,
        thinkingLevelSource = run?.thinkingLevelSource,
        searchMode = selectedSearchMode,
        runHistory = stage?.let { selected ->
            recovery.core.runs
                .filter { candidate -> candidate.stageId == selected.id }
                .sortedWith(
                    compareByDescending<ExecutionRunEntity> { candidate -> candidate.createdAt }
                        .thenByDescending { candidate -> candidate.id },
                )
                .map { candidate ->
                    candidate.toRunHistoryUi(isCurrent = candidate.id == run?.id)
                }
        }.orEmpty(),
    )
}

internal fun mapParticipants(
    runtime: ExecutionRuntimeSnapshot,
    recovery: IssueRecoverySnapshot,
): List<IssueExecutionParticipantUi> {
    val messagesByParticipant = recovery.core.messages
        .asSequence()
        .filter { message -> message.executionRunId == runtime.run.id }
        .groupBy { message -> message.participantSnapshotId }
    return runtime.participants
        .sortedBy { it.position }
        .map { snapshot ->
            val runtimeState = runtime.participantStates.firstOrNull {
                it.participantSnapshotId == snapshot.id
            }
            val message = messagesByParticipant[snapshot.id]
                ?.maxWithOrNull(compareBy({ it.timestamp }, { it.id }))
            IssueExecutionParticipantUi(
                snapshotId = snapshot.id,
                displayName = snapshot.displayName,
                position = snapshot.position,
                status = runtimeState?.status
                    ?: com.elio.jianyu.domain.ExecutionParticipantStatus.QUEUED,
                attemptCount = runtimeState?.attemptCount ?: 0,
                text = message?.text,
                isPending = message?.isPending == true,
                hasIncompleteOutput = runtimeState?.hasIncompleteOutput == true,
                errorCode = runtimeState?.lastErrorCode,
                errorMessage = runtimeState?.lastErrorMessage,
            )
        }
}

internal fun com.elio.jianyu.domain.ExecutionRunBudgetEntity.toUi() =
    IssueExecutionBudgetUi(
        usedApiCalls = usedApiCalls,
        closed = closed,
    )

internal fun ExecutionRunEntity.toRunHistoryUi(
    isCurrent: Boolean,
) = IssueExecutionRunHistoryUi(
    runId = id,
    runKind = runKind,
    status = status,
    historyScope = historyScope,
    retryOfRunId = retryOfRunId,
    parentRunId = parentRunId,
    failureMessage = failureMessage,
    actualModelId = actualModelId,
    actualThinkingLevel = actualThinkingLevel,
    thinkingLevelSource = thinkingLevelSource,
    isCurrent = isCurrent,
)

private fun phaseFor(runtime: ExecutionRuntimeSnapshot?): IssueExecutionPhase {
    val run = runtime?.run ?: return IssueExecutionPhase.READY
    return when (run.failureCode) {
        ExecutionErrorCode.NO_API_KEY.storageValue -> IssueExecutionPhase.NO_API_KEY
        ExecutionErrorCode.OFFLINE.storageValue -> IssueExecutionPhase.OFFLINE
        ExecutionErrorCode.RATE_LIMITED.storageValue -> IssueExecutionPhase.RATE_LIMITED
        else -> when (run.status) {
            ExecutionRunStatus.NOT_STARTED -> IssueExecutionPhase.READY
            ExecutionRunStatus.RUNNING -> IssueExecutionPhase.RUNNING
            ExecutionRunStatus.PARTIAL_SUCCESS -> IssueExecutionPhase.PARTIAL_SUCCESS
            ExecutionRunStatus.SUCCEEDED,
            ExecutionRunStatus.COMPLETED -> IssueExecutionPhase.SUCCEEDED
            ExecutionRunStatus.RETRYABLE -> IssueExecutionPhase.RETRYABLE
            ExecutionRunStatus.STOPPED -> IssueExecutionPhase.STOPPED
            ExecutionRunStatus.FAILED -> IssueExecutionPhase.FAILED
        }
    }
}
