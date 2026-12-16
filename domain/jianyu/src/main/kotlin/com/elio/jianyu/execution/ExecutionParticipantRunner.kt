package com.elio.jianyu.execution

import com.elio.jianyu.domain.AppendDomainMessageCommand
import com.elio.jianyu.domain.ExecutionParticipantSnapshotEntity
import com.elio.jianyu.domain.ExecutionRunKind
import com.elio.jianyu.domain.ExecutionRunStatus
import com.elio.jianyu.domain.ExecutionRuntimeSnapshot
import com.elio.jianyu.domain.IssueRecoverySnapshot
import com.elio.jianyu.domain.RecordExecutionApiCallCommand
import com.elio.jianyu.domain.StageEntity
import com.elio.jianyu.domain.TransitionExecutionParticipantCommand
import com.elio.jianyu.domain.UpdatePendingDomainMessageCommand
import com.elio.jianyu.skill.knowledge.SkillKnowledgeRetrievalGateway
import com.elio.jianyu.skill.knowledge.SkillKnowledgeRetrievalResult
import kotlinx.coroutines.CancellationException

internal val ACTIVE_PARTICIPANT_STATES = setOf(
    ExecutionParticipantStatus.QUEUED,
    ExecutionParticipantStatus.RUNNING,
    ExecutionParticipantStatus.STREAMING,
)

internal class ExecutionParticipantRunner(
    private val persistence: ExecutionPersistenceGateway,
    private val networkGateway: ExecutionNetworkGateway,
    private val skillKnowledgeRetriever: SkillKnowledgeRetrievalGateway,
    private val contextBuilder: ExecutionContextBuilder,
    private val clock: ExecutionClock,
    private val locallyStoppedRuns: Set<String>,
) {
    private val ACTIVE_RUN_STATES = setOf(
        ExecutionRunStatus.NOT_STARTED,
        ExecutionRunStatus.RUNNING,
        ExecutionRunStatus.PARTIAL_SUCCESS,
    )

    suspend fun executeParticipant(
        runtime: ExecutionRuntimeSnapshot,
        participant: ExecutionParticipantSnapshotEntity,
        issueRecovery: IssueRecoverySnapshot,
        stage: StageEntity,
        history: List<ExecutionHistoryEntry>,
        currentUserInput: String,
        roundIndex: Int,
        model: String,
        searchMode: SearchMode,
        contributions: List<ExecutionContextContribution>,
    ): ExecutionFailure? {
        val run = runtime.run
        val now = clock.nowMillis()
        persistence.transitionParticipant(
            TransitionExecutionParticipantCommand(
                participantSnapshotId = participant.id,
                runId = run.id,
                expectedStatuses = setOf(ExecutionParticipantStatus.QUEUED),
                newStatus = ExecutionParticipantStatus.RUNNING,
                startedAt = now,
                updatedAt = now,
            ),
        )
        var pendingMessageId: Long? = null
        var latestText = ""
        return try {
            val sessionId = StableExecutionIds.sessionId(run.issueId)
            val skillKnowledge = when (
                val retrieval = skillKnowledgeRetriever.retrieve(
                    ownerSkillId = participant.sourceId,
                    sessionId = sessionId,
                    currentUserInput = currentUserInput,
                    onAttemptStarted = {
                        persistence.recordApiCall(
                            RecordExecutionApiCallCommand(
                                rootRunId = runtime.budget.rootRunId,
                                count = 1,
                                updatedAt = clock.nowMillis(),
                            ),
                        )
                    },
                )
            ) {
                is SkillKnowledgeRetrievalResult.Available -> ExecutionSkillKnowledgeContext(
                    knowledgeMap = retrieval.knowledgeMap,
                    hits = retrieval.hits,
                )
                is SkillKnowledgeRetrievalResult.Unavailable -> null
            }
            val modelRequest = contextBuilder.build(
                ExecutionContextInput(
                    issue = issueRecovery.core.issue,
                    stage = stage,
                    participant = participant,
                    currentRunId = run.id,
                    currentUserInput = currentUserInput,
                    roundIndex = roundIndex,
                    history = history,
                    historyScope = run.historyScope,
                    contributions = contributions,
                    skillKnowledge = skillKnowledge,
                    promptMode = if (run.runKind == ExecutionRunKind.CROSS_DISCUSSION_SYNTHESIS) {
                        ExecutionPromptMode.CROSS_DISCUSSION_SYNTHESIS
                    } else {
                        ExecutionPromptMode.INDEPENDENT_RESPONSE
                    },
                ),
            )
            val preparedCall = networkGateway.prepare(
                ExecutionNetworkRequest(
                    sessionId = sessionId,
                    participant = participant,
                    modelRequest = modelRequest,
                    model = run.actualModelId ?: model,
                    thinkingLevel = requireNotNull(run.actualThinkingLevel) {
                        "新执行 Run 必须在发起请求前保存思考强度快照"
                    }.storageValue,
                    interactionChainKey = "${run.stageId}:${participant.sourceId}",
                    maxOutputTokens = runtime.budget.maxOutputTokensPerAnswer,
                    searchMode = searchMode,
                ),
            )
            pendingMessageId = StableExecutionIds.messageId(run.id, participant.id)
            persistence.appendMessage(
                AppendDomainMessageCommand(
                    messageId = requireNotNull(pendingMessageId),
                    issueId = run.issueId,
                    stageId = run.stageId,
                    executionRunId = run.id,
                    participantSnapshotId = participant.id,
                    senderId = participant.sourceId,
                    senderName = participant.displayName,
                    avatar = participant.avatar,
                    text = "",
                    timestamp = clock.nowMillis(),
                    isPending = true,
                    roundIndex = roundIndex,
                    compatibilitySessionTitle = issueRecovery.core.issue.title,
                ),
            )
            persistence.transitionParticipant(
                TransitionExecutionParticipantCommand(
                    participantSnapshotId = participant.id,
                    runId = run.id,
                    expectedStatuses = setOf(ExecutionParticipantStatus.RUNNING),
                    newStatus = ExecutionParticipantStatus.STREAMING,
                    outputMessageId = pendingMessageId,
                    startedAt = now,
                    updatedAt = clock.nowMillis(),
                ),
            )
            val networkResult = preparedCall.execute(
                onAttemptStarted = {
                    ensureAcceptsWrites(run.id, participant.id)
                    persistence.recordApiCall(
                        RecordExecutionApiCallCommand(
                            rootRunId = runtime.budget.rootRunId,
                            count = 1,
                            updatedAt = clock.nowMillis(),
                        ),
                    )
                    val currentState = persistence.getRuntime(run.id).participantStates
                        .first { it.participantSnapshotId == participant.id }
                    persistence.transitionParticipant(
                        TransitionExecutionParticipantCommand(
                            participantSnapshotId = participant.id,
                            runId = run.id,
                            expectedStatuses = setOf(
                                ExecutionParticipantStatus.RUNNING,
                                ExecutionParticipantStatus.STREAMING,
                            ),
                            newStatus = currentState.status,
                            attemptIncrement = 1,
                            outputMessageId = pendingMessageId,
                            startedAt = currentState.startedAt,
                            updatedAt = clock.nowMillis(),
                        ),
                    )
                },
                onTextUpdate = { accumulatedText ->
                    ensureAcceptsWrites(run.id, participant.id)
                    latestText = accumulatedText
                    persistence.updatePendingMessage(
                        UpdatePendingDomainMessageCommand(
                            messageId = requireNotNull(pendingMessageId),
                            issueId = run.issueId,
                            stageId = run.stageId,
                            executionRunId = run.id,
                            participantSnapshotId = participant.id,
                            text = accumulatedText,
                            keepPending = true,
                        ),
                    )
                },
            )
            if (networkResult.providerModel != null && networkResult.providerModel != run.actualModelId) {
                throw ExecutionModelMismatchException()
            }
            val finalText = networkResult.outputText.trim()
            if (finalText.isBlank()) throw ExecutionEmptyResponseException()
            ensureAcceptsWrites(run.id, participant.id)
            persistence.updatePendingMessage(
                UpdatePendingDomainMessageCommand(
                    messageId = requireNotNull(pendingMessageId),
                    issueId = run.issueId,
                    stageId = run.stageId,
                    executionRunId = run.id,
                    participantSnapshotId = participant.id,
                    text = finalText,
                    keepPending = false,
                ),
            )
            persistence.transitionParticipant(
                TransitionExecutionParticipantCommand(
                    participantSnapshotId = participant.id,
                    runId = run.id,
                    expectedStatuses = setOf(
                        ExecutionParticipantStatus.RUNNING,
                        ExecutionParticipantStatus.STREAMING,
                    ),
                    newStatus = ExecutionParticipantStatus.SUCCEEDED,
                    outputMessageId = pendingMessageId,
                    startedAt = now,
                    finishedAt = clock.nowMillis(),
                    updatedAt = clock.nowMillis(),
                ),
            )
            null
        } catch (error: CancellationException) {
            if (locallyStoppedRuns.contains(run.id) || isPersistedStopped(run.id)) {
                null
            } else {
                throw error
            }
        } catch (error: Throwable) {
            val failure = when (error) {
                is ExecutionRepositoryException ->
                    ExecutionErrorMapper.fromRepositoryError(error.repositoryError)
                is InvalidExecutionSkillException -> ExecutionFailure(
                    ExecutionErrorCode.INVALID_SKILL,
                    "所选 Skill 当前不可执行，请重新选择。",
                )
                else -> ExecutionErrorMapper.fromThrowable(error)
            }
            pendingMessageId?.let { messageId ->
                persistence.updatePendingMessage(
                    UpdatePendingDomainMessageCommand(
                        messageId = messageId,
                        issueId = run.issueId,
                        stageId = run.stageId,
                        executionRunId = run.id,
                        participantSnapshotId = participant.id,
                        text = latestText.ifBlank { failure.safeMessage },
                        keepPending = false,
                    ),
                )
            }
            val targetStatus = when {
                failure.code == ExecutionErrorCode.TIMEOUT -> ExecutionParticipantStatus.TIMED_OUT
                failure.code == ExecutionErrorCode.USER_STOPPED -> ExecutionParticipantStatus.STOPPED
                failure.retryable -> ExecutionParticipantStatus.RETRYABLE
                else -> ExecutionParticipantStatus.FAILED
            }
            persistence.transitionParticipant(
                TransitionExecutionParticipantCommand(
                    participantSnapshotId = participant.id,
                    runId = run.id,
                    expectedStatuses = ACTIVE_PARTICIPANT_STATES,
                    newStatus = targetStatus,
                    outputMessageId = pendingMessageId,
                    startedAt = now,
                    finishedAt = clock.nowMillis(),
                    lastErrorCode = failure.code.storageValue,
                    lastErrorMessage = failure.safeMessage,
                    hasIncompleteOutput = latestText.isNotBlank(),
                    updatedAt = clock.nowMillis(),
                ),
            )
            failure
        }
    }

    private suspend fun ensureAcceptsWrites(runId: String, participantId: String) {
        val runtime = persistence.getRuntime(runId)
        val participantState = runtime.participantStates.firstOrNull {
            it.participantSnapshotId == participantId
        }
        if (
            runtime.run.status !in ACTIVE_RUN_STATES ||
            participantState?.status !in setOf(
                ExecutionParticipantStatus.RUNNING,
                ExecutionParticipantStatus.STREAMING,
            )
        ) {
            throw CancellationException("execution_no_longer_accepts_writes")
        }
    }

    private suspend fun isPersistedStopped(runId: String): Boolean =
        persistence.getRuntime(runId).run.status == ExecutionRunStatus.STOPPED
}
