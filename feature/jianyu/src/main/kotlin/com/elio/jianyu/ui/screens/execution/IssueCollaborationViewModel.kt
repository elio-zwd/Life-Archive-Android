package com.elio.jianyu.ui.screens.execution

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.elio.jianyu.collaboration.CollaborationContextSelection
import com.elio.jianyu.collaboration.CollaborationRepositoryException
import com.elio.jianyu.collaboration.CollaborationRetryRequest
import com.elio.jianyu.collaboration.CollaborationStateException
import com.elio.jianyu.collaboration.CrossDiscussionRequest
import com.elio.jianyu.collaboration.CrossDiscussionSynthesisRequest
import com.elio.jianyu.collaboration.DirectedResponseRequest
import com.elio.jianyu.collaboration.IssueCollaborationCoordinator
import com.elio.jianyu.collaboration.IssueCollaborationSnapshot
import com.elio.jianyu.collaboration.StandardFollowUpRequest
import com.elio.jianyu.domain.CrossDiscussionStatus
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.IssueThinkingPolicy
import com.elio.jianyu.domain.PreparedExecutionContext
import com.elio.jianyu.execution.SearchMode
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 协作草稿只保存在 SavedStateHandle；已确认事实始终以 Room 为准。 */
class IssueCollaborationViewModel internal constructor(
    private val coordinator: IssueCollaborationCoordinator?,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val _state = MutableStateFlow<IssueCollaborationUiState>(IssueCollaborationUiState.Loading)
    val state: StateFlow<IssueCollaborationUiState> = _state.asStateFlow()

    private var issueId: String? = null
    private var stageId: String? = null
    private var snapshot: IssueCollaborationSnapshot? = null

    fun load(issueId: String?, stageId: String?) {
        this.issueId = issueId
        this.stageId = stageId
        if (issueId.isNullOrBlank() || stageId.isNullOrBlank()) {
            _state.value = IssueCollaborationUiState.Failure("缺少稳定的议题或阶段标识。")
            return
        }
        val target = coordinator
        if (target == null) {
            _state.value = IssueCollaborationUiState.Failure(
                message = "官方 Skill 目录不可用，协作入口保持只读。",
                catalogUnavailable = true,
            )
            return
        }
        viewModelScope.launch {
            _state.value = IssueCollaborationUiState.Loading
            refresh(target, issueId, stageId)
        }
    }

    fun updateInput(value: String) = updateContent { current ->
        if (value != current.input) {
            savedStateHandle.remove<String>(KEY_OPERATION_ID)
            savedStateHandle.remove<Long>(KEY_OPERATION_CONFIRMED_AT)
            savedStateHandle.remove<Int>(KEY_OPERATION_ROUND_INDEX)
        }
        savedStateHandle[KEY_INPUT] = value
        current.copy(input = value, errorMessage = null)
    }

    fun prepareStandardFollowUp(
        preparedContext: PreparedExecutionContext?,
        thinkingOverride: IssueThinkingPolicy?,
        searchMode: SearchMode,
    ): StandardFollowUpRequest? {
        val current = contentOrNull() ?: return null
        if (!current.canSubmitStandard || coordinator == null) return null
        val request = StandardFollowUpRequest(
            operationId = operationId(),
            issueId = current.issueId,
            stageId = current.stageId,
            question = current.input.trim(),
            roundIndex = operationRoundIndex(),
            userConfirmedAt = operationConfirmedAt(),
            context = contextSelection(
                current = current,
                prepared = preparedContext,
                includeSelectedMessages = false,
            ),
            thinkingOverride = thinkingOverride,
            searchMode = searchMode,
        )
        _state.value = current.copy(operationInProgress = true, errorMessage = null)
        return request
    }

    fun finishStandardFollowUp(succeeded: Boolean) {
        val current = contentOrNull() ?: return
        if (!succeeded) {
            _state.value = current.copy(
                operationInProgress = false,
                errorMessage = "自由追问未完成，输入内容已保留。",
            )
            return
        }
        clearDraft()
        val target = coordinator ?: return
        viewModelScope.launch {
            refresh(target, current.issueId, current.stageId)
        }
    }

    fun openDirected() = updateContent { current ->
        if (!current.canOpenDirected) return@updateContent current
        val selected = current.roster.singleOrNull()?.skillId?.let(::setOf).orEmpty()
        persistSelection(CollaborationDialogMode.DIRECTED, selected)
        current.copy(
            dialogMode = CollaborationDialogMode.DIRECTED,
            roster = current.roster.markSelected(selected),
            errorMessage = null,
        )
    }

    fun openCross() = updateContent { current ->
        if (!current.canOpenCross) return@updateContent current
        val selected = current.roster.take(2).mapTo(linkedSetOf()) { it.skillId }
        persistSelection(CollaborationDialogMode.CROSS, selected)
        current.copy(
            dialogMode = CollaborationDialogMode.CROSS,
            roster = current.roster.markSelected(selected),
            errorMessage = null,
        )
    }

    fun dismissDialog() = updateContent { current ->
        savedStateHandle.remove<String>(KEY_DIALOG)
        savedStateHandle.remove<String>(KEY_OPERATION_ID)
        savedStateHandle.remove<Long>(KEY_OPERATION_CONFIRMED_AT)
        savedStateHandle.remove<Int>(KEY_OPERATION_ROUND_INDEX)
        saveSkillIds(emptySet())
        current.copy(
            dialogMode = null,
            roster = current.roster.markSelected(emptySet()),
            errorMessage = null,
        )
    }

    fun toggleParticipant(skillId: String) = updateContent { current ->
        val mode = current.dialogMode ?: return@updateContent current
        if (current.operationInProgress || current.roster.none { it.skillId == skillId }) {
            return@updateContent current
        }
        val selected = current.selectedParticipants.mapTo(linkedSetOf()) { it.skillId }
        if (mode == CollaborationDialogMode.DIRECTED) {
            selected.clear()
            selected += skillId
        } else if (!selected.add(skillId)) {
            selected.remove(skillId)
        }
        saveSkillIds(selected)
        current.copy(roster = current.roster.markSelected(selected), errorMessage = null)
    }

    fun toggleMessage(messageId: Long) = updateContent { current ->
        if (current.operationInProgress || current.messages.none { it.messageId == messageId }) {
            return@updateContent current
        }
        val selected = current.selectedMessageIds.toMutableSet()
        if (!selected.add(messageId)) selected.remove(messageId)
        savedStateHandle[KEY_MESSAGE_IDS] = ArrayList(selected.sorted())
        current.copy(
            messages = current.messages.map { it.copy(selected = it.messageId in selected) },
            errorMessage = null,
        )
    }

    fun confirmDirected(
        preparedContext: PreparedExecutionContext?,
        thinkingOverride: IssueThinkingPolicy?,
        searchMode: SearchMode,
    ) {
        val current = contentOrNull() ?: return
        val participant = current.selectedParticipants.singleOrNull() ?: return
        if (!current.canConfirmDirected) return
        runOperation(clearDraft = true) { target ->
            target.startDirected(
                DirectedResponseRequest(
                    operationId = operationId(),
                    issueId = current.issueId,
                    stageId = current.stageId,
                    selectedSkillId = participant.skillId,
                    question = current.input,
                    roundIndex = nextRoundIndex(),
                    userConfirmedAt = System.currentTimeMillis(),
                    context = contextSelection(current, preparedContext),
                    thinkingOverride = thinkingOverride,
                    searchMode = searchMode,
                ),
            )
        }
    }

    fun confirmCross(
        preparedContext: PreparedExecutionContext?,
        thinkingOverride: IssueThinkingPolicy?,
        searchMode: SearchMode,
    ) {
        val current = contentOrNull() ?: return
        val selected = current.selectedParticipants.map { it.skillId }
        if (!current.canConfirmCross) return
        runOperation(clearDraft = true) { target ->
            target.startCrossDiscussion(
                CrossDiscussionRequest(
                    operationId = operationId(),
                    issueId = current.issueId,
                    stageId = current.stageId,
                    selectedSkillIds = selected,
                    focus = current.input,
                    roundIndex = nextRoundIndex(),
                    userConfirmedAt = System.currentTimeMillis(),
                    context = contextSelection(current, preparedContext),
                    thinkingOverride = thinkingOverride,
                    searchMode = searchMode,
                    autoStartSynthesisOnFullSuccess = true,
                ),
            )
        }
    }

    fun retryDirected(
        runId: String,
        thinkingOverride: IssueThinkingPolicy?,
        searchMode: SearchMode,
    ) {
        val current = contentOrNull() ?: return
        val directed = current.directedRuns.singleOrNull { it.runId == runId } ?: return
        if (directed.canRetry && !current.operationInProgress) {
            retryRun(directed.runId, directed.question, thinkingOverride, searchMode)
        }
    }

    fun synthesize(
        sessionId: String,
        preparedContext: PreparedExecutionContext?,
        searchMode: SearchMode,
    ) {
        val current = contentOrNull() ?: return
        val session = current.sessions.singleOrNull { it.sessionId == sessionId } ?: return
        if (!session.canSynthesize || current.operationInProgress) return
        runOperation(clearDraft = false) { target ->
            target.startSynthesis(
                CrossDiscussionSynthesisRequest(
                    operationId = newOperationId(),
                    issueId = current.issueId,
                    stageId = current.stageId,
                    sessionId = session.sessionId,
                    focus = session.focus,
                    roundIndex = nextRoundIndex(),
                    userConfirmedAt = System.currentTimeMillis(),
                    userAcceptedPartial = session.status == CrossDiscussionStatus.PARTIAL_SUCCESS,
                    context = contextSelection(current, preparedContext),
                    searchMode = searchMode,
                ),
            )
        }
    }

    fun retryFailed(
        sessionId: String,
        thinkingOverride: IssueThinkingPolicy?,
        searchMode: SearchMode,
    ) {
        val current = contentOrNull() ?: return
        val session = current.sessions.singleOrNull { it.sessionId == sessionId } ?: return
        if (session.canRetryFailed) {
            retryRun(session.responseRunId, session.focus, thinkingOverride, searchMode)
        }
    }

    fun retrySynthesis(
        sessionId: String,
        thinkingOverride: IssueThinkingPolicy?,
        searchMode: SearchMode,
    ) {
        val current = contentOrNull() ?: return
        val session = current.sessions.singleOrNull { it.sessionId == sessionId } ?: return
        val runId = session.synthesisRunId ?: return
        if (session.canRetrySynthesis) {
            retryRun(runId, session.focus, thinkingOverride, searchMode)
        }
    }

    fun stop(sessionId: String) {
        val current = contentOrNull() ?: return
        val session = current.sessions.singleOrNull { it.sessionId == sessionId } ?: return
        val runId = if (session.status == CrossDiscussionStatus.SYNTHESIZING) {
            session.synthesisRunId
        } else {
            session.responseRunId
        } ?: return
        runOperation(clearDraft = false) { it.stop(runId) }
    }

    private fun retryRun(
        previousRunId: String,
        input: String,
        thinkingOverride: IssueThinkingPolicy?,
        searchMode: SearchMode,
    ) {
        runOperation(clearDraft = false) { target ->
            target.retry(
                CollaborationRetryRequest(
                    operationId = newOperationId(),
                    previousRunId = previousRunId,
                    currentUserInput = input,
                    roundIndex = nextRoundIndex(),
                    userConfirmedAt = System.currentTimeMillis(),
                    thinkingOverride = thinkingOverride,
                    searchMode = searchMode,
                ),
            )
        }
    }

    private fun runOperation(
        clearDraft: Boolean,
        action: suspend (IssueCollaborationCoordinator) -> Unit,
    ) {
        val current = contentOrNull() ?: return
        val target = coordinator ?: return
        if (current.operationInProgress) return
        viewModelScope.launch {
            _state.value = current.copy(operationInProgress = true, errorMessage = null)
            try {
                action(target)
                if (clearDraft) clearDraft()
                refresh(target, current.issueId, current.stageId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: CollaborationRepositoryException) {
                _state.value = current.copy(
                    operationInProgress = false,
                    errorMessage = collaborationRepositoryMessage(error),
                )
            } catch (error: CollaborationStateException) {
                _state.value = current.copy(
                    operationInProgress = false,
                    errorMessage = collaborationStateMessage(error.code),
                )
            } catch (_: IllegalArgumentException) {
                _state.value = current.copy(
                    operationInProgress = false,
                    errorMessage = "当前协作配置无效，请重新选择。",
                )
            } catch (_: IllegalStateException) {
                _state.value = current.copy(
                    operationInProgress = false,
                    errorMessage = "协作状态已变化，请刷新后重试。",
                )
            }
        }
    }

    private suspend fun refresh(
        target: IssueCollaborationCoordinator,
        issueId: String,
        stageId: String,
    ) {
        try {
            val recovered = target.recover(issueId, stageId)
            snapshot = recovered
            _state.value = mapContent(recovered)
        } catch (error: CancellationException) {
            throw error
        } catch (error: CollaborationRepositoryException) {
            _state.value = IssueCollaborationUiState.Failure(
                message = collaborationRepositoryMessage(error),
                storageFailure = true,
            )
        } catch (_: IllegalStateException) {
            _state.value = IssueCollaborationUiState.Failure(
                "协作状态无法恢复，请重新打开工作区。",
            )
        }
    }

    private fun mapContent(recovered: IssueCollaborationSnapshot) = collaborationContent(
        recovered = recovered,
        stableStageId = stageId ?: error("stage_missing"),
        selectedSkills = savedStateHandle.get<ArrayList<String>>(KEY_SKILL_IDS).orEmpty().toSet(),
        selectedMessages = savedStateHandle.get<ArrayList<Long>>(KEY_MESSAGE_IDS).orEmpty().toSet(),
        input = savedStateHandle.get<String>(KEY_INPUT).orEmpty(),
        dialog = savedStateHandle.get<String>(KEY_DIALOG),
    )

    private fun contextSelection(
        current: IssueCollaborationUiState.Content,
        prepared: PreparedExecutionContext?,
        includeSelectedMessages: Boolean = true,
    ) = CollaborationContextSelection(
        selectedMessageIds = if (includeSelectedMessages) current.selectedMessageIds else emptyList(),
        contributions = prepared?.preparation?.contributions.orEmpty(),
        usage = prepared?.usage ?: com.elio.jianyu.domain.ContextUsageWriteSet(),
    )

    private fun nextRoundIndex(): Int = snapshot?.issue?.core?.messages
        ?.maxOfOrNull(Message::roundIndex)
        ?.plus(1)
        ?: 0

    private fun operationId(): String = savedStateHandle.get<String>(KEY_OPERATION_ID)
        ?: newOperationId().also { savedStateHandle[KEY_OPERATION_ID] = it }

    private fun operationConfirmedAt(): Long =
        savedStateHandle.get<Long>(KEY_OPERATION_CONFIRMED_AT)
            ?: System.currentTimeMillis().also {
                savedStateHandle[KEY_OPERATION_CONFIRMED_AT] = it
            }

    private fun operationRoundIndex(): Int =
        savedStateHandle.get<Int>(KEY_OPERATION_ROUND_INDEX)
            ?: nextRoundIndex().also {
                savedStateHandle[KEY_OPERATION_ROUND_INDEX] = it
            }

    private fun persistSelection(mode: CollaborationDialogMode, selected: Set<String>) {
        savedStateHandle[KEY_DIALOG] = mode.name
        savedStateHandle[KEY_OPERATION_ID] = newOperationId()
        savedStateHandle.remove<Long>(KEY_OPERATION_CONFIRMED_AT)
        savedStateHandle.remove<Int>(KEY_OPERATION_ROUND_INDEX)
        saveSkillIds(selected)
    }

    private fun saveSkillIds(selected: Set<String>) {
        savedStateHandle[KEY_SKILL_IDS] = ArrayList(selected.sorted())
    }

    private fun clearDraft() {
        savedStateHandle[KEY_INPUT] = ""
        savedStateHandle.remove<String>(KEY_DIALOG)
        savedStateHandle.remove<String>(KEY_OPERATION_ID)
        savedStateHandle.remove<Long>(KEY_OPERATION_CONFIRMED_AT)
        savedStateHandle.remove<Int>(KEY_OPERATION_ROUND_INDEX)
        savedStateHandle[KEY_SKILL_IDS] = arrayListOf<String>()
        savedStateHandle[KEY_MESSAGE_IDS] = arrayListOf<Long>()
    }

    private fun contentOrNull() = _state.value as? IssueCollaborationUiState.Content

    private fun updateContent(
        transform: (IssueCollaborationUiState.Content) -> IssueCollaborationUiState.Content,
    ) {
        contentOrNull()?.let { _state.value = transform(it) }
    }

    private fun List<CollaborationParticipantUi>.markSelected(selected: Set<String>) =
        map { it.copy(selected = it.skillId in selected) }

    private fun newOperationId(): String = UUID.randomUUID().toString()

    companion object {
        private const val KEY_INPUT = "issue_collaboration_input"
        private const val KEY_DIALOG = "issue_collaboration_dialog"
        private const val KEY_OPERATION_ID = "issue_collaboration_operation_id"
        private const val KEY_OPERATION_CONFIRMED_AT = "issue_collaboration_operation_confirmed_at"
        private const val KEY_OPERATION_ROUND_INDEX = "issue_collaboration_operation_round_index"
        private const val KEY_SKILL_IDS = "issue_collaboration_skill_ids"
        private const val KEY_MESSAGE_IDS = "issue_collaboration_message_ids"

        fun factory(coordinator: IssueCollaborationCoordinator?): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <VM : ViewModel> create(
                    modelClass: Class<VM>,
                    extras: CreationExtras,
                ): VM {
                    require(modelClass.isAssignableFrom(IssueCollaborationViewModel::class.java))
                    return IssueCollaborationViewModel(
                        coordinator = coordinator,
                        savedStateHandle = extras.createSavedStateHandle(),
                    ) as VM
                }
            }
    }
}
