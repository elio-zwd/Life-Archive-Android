package com.elio.jianyu.ui.screens.execution

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.elio.jianyu.collaboration.IssueCollaborationCoordinator
import com.elio.jianyu.collaboration.StandardFollowUpRequest
import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.ExecutionRuntimeSnapshot
import com.elio.jianyu.domain.IssueRecoverySnapshot
import com.elio.jianyu.domain.IssueThinkingPolicy
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.PreparedExecutionContext
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.domain.UpdateIssueThinkingPolicyCommand
import com.elio.jianyu.domain.getExecutionRuntime
import com.elio.jianyu.execution.ExecutionRepositoryException
import com.elio.jianyu.execution.ExecutionRetryCommand
import com.elio.jianyu.execution.ExecutionRunCoordinator
import com.elio.jianyu.execution.ExecutionStartCommand
import com.elio.jianyu.execution.ExecutionStartException
import com.elio.jianyu.execution.SearchMode
import com.elio.jianyu.ui.screens.context.ContextConfirmationUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class IssueExecutionViewModel internal constructor(
    private val repository: JianyuRepository,
    private val coordinator: ExecutionRunCoordinator?,
    private val collaborationCoordinator: IssueCollaborationCoordinator? = null,
) : ViewModel() {
    private val _state = MutableStateFlow<IssueExecutionUiState>(IssueExecutionUiState.Loading)
    val state: StateFlow<IssueExecutionUiState> = _state.asStateFlow()

    private val _events = Channel<IssueExecutionEvent>(capacity = Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var currentIssueId: String? = null
    private var requestedStageId: String? = null
    private var latestRecovery: IssueRecoverySnapshot? = null
    private var latestRuntime: ExecutionRuntimeSnapshot? = null
    private var selectedSearchMode: SearchMode = SearchMode.AUTO
    private var selectedThinkingOverride: IssueThinkingPolicy? = null
    private val selection = IssueExecutionContextSelection(
        repository, viewModelScope, _state, { latestRecovery }, { latestRuntime }, ::retryWithPreparedContext,
    )

    fun setSearchMode(mode: SearchMode) {
        selectedSearchMode = mode
        val content = _state.value as? IssueExecutionUiState.Content ?: return
        _state.value = content.copy(searchMode = mode)
    }

    fun setThinkingOverride(policy: IssueThinkingPolicy?) {
        selectedThinkingOverride = policy
        val content = _state.value as? IssueExecutionUiState.Content ?: return
        _state.value = content.copy(thinkingOverride = policy)
    }

    fun setIssueDefaultThinkingPolicy(policy: IssueThinkingPolicy) {
        val content = _state.value as? IssueExecutionUiState.Content ?: return
        if (!content.canChangeIssueDefaultThinkingPolicy || content.operationInProgress) return
        viewModelScope.launch {
            _state.value = content.copy(operationInProgress = true)
            when (
                val result = repository.updateIssueThinkingPolicy(
                    UpdateIssueThinkingPolicyCommand(
                        issueId = content.issueId,
                        policy = policy,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            ) {
                is RepositoryResult.Success -> refreshInternal()
                is RepositoryResult.Failure -> _state.value = operationFailure(
                    "默认思考策略未保存，请刷新后重试。",
                    result.error is RepositoryError.StorageFailure,
                )
            }
        }
    }

    fun load(issueId: String?, stageId: String?) {
        viewModelScope.launch {
            currentIssueId = issueId
            requestedStageId = stageId
            _state.value = IssueExecutionUiState.Loading
            refreshInternal()
        }
    }

    /** PR09-06 在用户确认成员后可直接复用此入口，不需要改写执行状态机。 */
    fun start(command: ExecutionStartCommand) {
        runOperation {
            require(command.issueId == currentIssueId) { "启动命令与当前议题不一致" }
            requireNotNull(coordinator) { "官方 Skill 目录不可用，无法开始执行" }
                .start(command)
        }
    }

    fun startStandardFollowUp(request: StandardFollowUpRequest): Boolean {
        if ((_state.value as? IssueExecutionUiState.Content)?.operationInProgress == true) {
            return false
        }
        val target = collaborationCoordinator ?: return false
        runOperation(
            onFinished = { succeeded ->
                _events.trySend(IssueExecutionEvent.StandardFollowUpFinished(succeeded))
            },
        ) {
            target.startStandardFollowUp(request)
        }
        return true
    }

    /** 停止必须绕过普通操作的忙碌门禁，才能取消正在执行的 Run。 */
    fun stop() {
        val runId = latestRuntime?.run?.id ?: return
        viewModelScope.launch {
            try {
                requireNotNull(coordinator).stop(runId)
                refreshInternal()
            } catch (error: CancellationException) {
                throw error
            } catch (error: ExecutionRepositoryException) {
                _state.value = repositoryFailure(error.repositoryError)
            } catch (error: IllegalArgumentException) {
                _state.value = operationFailure(
                    error.message ?: "停止执行参数无效，请刷新后重试。",
                    false,
                )
            } catch (error: IllegalStateException) {
                _state.value = operationFailure(
                    error.message ?: "停止执行失败，请刷新后重试。",
                    false,
                )
            }
        }
    }

    fun recoverInterrupted() {
        val runId = latestRuntime?.run?.id ?: return
        runOperation { requireNotNull(coordinator).recoverInterrupted(runId) }
    }

    fun retryFailedParticipants() {
        openContextSelection(retryMode = true)
    }

    /** 详情只读取既有 Run；不会恢复、重试或改写历史快照。 */
    fun openRunHistoryDetail(runId: String) {
        val content = _state.value as? IssueExecutionUiState.Content ?: return
        if (content.runHistory.none { it.runId == runId }) return
        val recovery = latestRecovery ?: return
        viewModelScope.launch {
            _state.value = content.copy(
                runDetail = IssueExecutionRunDetailUiState.Loading(runId),
            )
            when (val result = repository.getExecutionRuntime(runId)) {
                is RepositoryResult.Success -> {
                    val runtime = result.value
                    replaceRunDetailIfLoading(
                        runId = runId,
                        detail = IssueExecutionRunDetailUiState.Content(
                            run = runtime.run.toRunHistoryUi(
                                isCurrent = runtime.run.id == latestRuntime?.run?.id,
                            ),
                            participants = mapParticipants(runtime, recovery),
                            budget = runtime.budget.toUi(),
                        ),
                    )
                }
                is RepositoryResult.Failure -> replaceRunDetailIfLoading(
                    runId = runId,
                    detail = IssueExecutionRunDetailUiState.Failure(
                        runId = runId,
                        message = "无法读取该 Run 的持久化详情，请刷新后重试。",
                    ),
                )
            }
        }
    }

    fun dismissRunHistoryDetail() {
        val content = _state.value as? IssueExecutionUiState.Content ?: return
        _state.value = content.copy(runDetail = null)
    }

    fun openContextSelection(retryMode: Boolean = false) =
        selection.openContextSelection(retryMode)
    fun dismissContextSelection() =
        selection.dismissContextSelection()
    fun toggleContextCandidate(sourceType: ContextSourceType, sourceId: String) =
        selection.toggleContextCandidate(sourceType, sourceId)
    fun setContextNetworkAllowed(
        sourceType: ContextSourceType,
        sourceId: String,
        allowed: Boolean,
    ) =
        selection.setContextNetworkAllowed(sourceType, sourceId, allowed)
    fun setSensitiveContextConfirmed(
        sourceType: ContextSourceType,
        sourceId: String,
        confirmed: Boolean,
    ) =
        selection.setSensitiveContextConfirmed(sourceType, sourceId, confirmed)
    fun updateContextExcerpt(sourceType: ContextSourceType, sourceId: String, content: String) =
        selection.updateContextExcerpt(sourceType, sourceId, content)
    fun confirmContextSelection() =
        selection.confirmContextSelection()

    /** PR09-06 可在同一 ViewModel 生命周期内读取用户已确认、尚未创建 Run 的上下文。 */
    fun peekPreparedContextForStart(): PreparedExecutionContext? = selection.peekPreparedContextForStart()

    private suspend fun retryWithPreparedContext(
        prepared: PreparedExecutionContext,
        confirmation: ContextConfirmationUiState,
    ) {
        val recovery = latestRecovery ?: return
        val runtime = latestRuntime ?: return
        val retryIdentity = "${runtime.run.id}-${runtime.run.updatedAt}"
        val nextRound = recovery.core.messages.maxOfOrNull { it.roundIndex }?.plus(1) ?: 0
        try {
            requireNotNull(coordinator).retry(
                ExecutionRetryCommand(
                    previousRunId = runtime.run.id,
                    newRunId = confirmation.runId,
                    idempotencyKey = "retry:$retryIdentity",
                    currentUserInput = confirmation.currentUserInput,
                    roundIndex = nextRound,
                    userConfirmedAt = System.currentTimeMillis(),
                    thinkingOverride = selectedThinkingOverride,
                    searchMode = selectedSearchMode,
                    contributions = prepared.preparation.contributions,
                    contextUsage = prepared.usage,
                ),
            )
            refreshInternal()
        } catch (error: ExecutionStartException) {
            val current = _state.value as? IssueExecutionUiState.Content ?: return
            _state.value = current.copy(
                contextConfirmation = confirmation.copy(
                    visible = true,
                    errorMessage = error.failure.safeMessage,
                ),
                operationInProgress = false,
            )
        } catch (error: ExecutionRepositoryException) {
            val current = _state.value as? IssueExecutionUiState.Content ?: return
            _state.value = current.copy(
                contextConfirmation = confirmation.copy(
                    visible = true,
                    errorMessage = repositoryErrorToContextMessage(error.repositoryError),
                ),
                operationInProgress = false,
            )
        }
    }

    private fun runOperation(
        onFinished: (Boolean) -> Unit = {},
        operation: suspend () -> Unit,
    ) {
        if ((_state.value as? IssueExecutionUiState.Content)?.operationInProgress == true) return
        viewModelScope.launch {
            val content = _state.value as? IssueExecutionUiState.Content
            if (content != null) {
                _state.value = content.copy(operationInProgress = true)
            }
            val refreshJob = launch {
                while (isActive) {
                    delay(STATE_REFRESH_INTERVAL_MILLIS)
                    refreshInternal(operationInProgress = true)
                }
            }
            var succeeded = false
            try {
                operation()
                refreshInternal()
                succeeded = true
            } catch (error: CancellationException) {
                throw error
            } catch (error: ExecutionStartException) {
                _state.value = operationFailure(error.failure.safeMessage, false)
            } catch (error: ExecutionRepositoryException) {
                _state.value = repositoryFailure(error.repositoryError)
            } catch (error: IllegalArgumentException) {
                _state.value = operationFailure(
                    error.message ?: "当前执行参数无效，请刷新后重试。",
                    false,
                )
            } catch (error: IllegalStateException) {
                _state.value = operationFailure(
                    error.message ?: "当前执行状态已经变化，请刷新后重试。",
                    false,
                )
            } finally {
                refreshJob.cancel()
                onFinished(succeeded)
            }
        }
    }

    private suspend fun refreshInternal(operationInProgress: Boolean = false) {
        val issueId = currentIssueId
        if (issueId.isNullOrBlank()) {
            _state.value = operationFailure("缺少稳定的 issueId，无法恢复工作区。", false)
            return
        }
        when (val recovered = repository.recoverIssue(issueId)) {
            is RepositoryResult.Failure -> {
                _state.value = repositoryFailure(recovered.error)
            }
            is RepositoryResult.Success -> {
                val recovery = recovered.value
                val selectedStage = requestedStageId
                    ?.let { id -> recovery.core.stages.firstOrNull { it.id == id } }
                    ?: recovery.core.currentStage
                if (requestedStageId != null && selectedStage == null) {
                    _state.value = operationFailure("指定阶段不存在或已被修改。", false)
                    return
                }
                val selectedRun = selectedStage?.let { stage ->
                    recovery.core.runs
                        .filter { it.stageId == stage.id }
                        .maxWithOrNull(compareBy({ it.createdAt }, { it.id }))
                }
                val runtime = when (selectedRun) {
                    null -> null
                    else -> when (val result = repository.getExecutionRuntime(selectedRun.id)) {
                        is RepositoryResult.Success -> result.value
                        is RepositoryResult.Failure -> {
                            _state.value = repositoryFailure(result.error)
                            return
                        }
                    }
                }
                latestRecovery = recovery
                latestRuntime = runtime
                val existingConfirmation =
                    (_state.value as? IssueExecutionUiState.Content)?.contextConfirmation
                _state.value = issueExecutionContent(
                    recovery, runtime, selectedStage?.id, coordinator != null, selectedSearchMode, selectedThinkingOverride,
                )
                    .copy(
                        contextConfirmation = existingConfirmation,
                        operationInProgress = operationInProgress,
                    )
            }
        }
    }

    private fun replaceRunDetailIfLoading(
        runId: String,
        detail: IssueExecutionRunDetailUiState,
    ) {
        val content = _state.value as? IssueExecutionUiState.Content ?: return
        if ((content.runDetail as? IssueExecutionRunDetailUiState.Loading)?.runId != runId) return
        _state.value = content.copy(runDetail = detail)
    }

    private fun repositoryFailure(error: RepositoryError): IssueExecutionUiState.Failure =
        when (error) {
            is RepositoryError.StorageFailure -> operationFailure(
                message = "本地存储暂时不可用，请重新打开工作区后重试。",
                storageFailure = true,
            )
            is RepositoryError.NotFound -> operationFailure("议题、阶段或运行不存在。", false)
            is RepositoryError.IdempotencyConflict -> operationFailure(
                "相同命令标识已用于不同执行，请刷新后重试。",
                false,
            )
            is RepositoryError.InvalidState -> operationFailure(
                "当前执行状态已经变化，请刷新后重试。",
                false,
            )
            is RepositoryError.AlreadyExists,
            is RepositoryError.ConstraintViolation,
            is RepositoryError.CompatibilityFailure -> operationFailure(
                "当前数据无法完成该操作，请刷新后重试。",
                false,
            )
        }

    private fun operationFailure(
        message: String,
        storageFailure: Boolean,
    ): IssueExecutionUiState.Failure = IssueExecutionUiState.Failure(
        title = if (storageFailure) "存储不可用" else "工作区操作失败",
        message = message,
        storageFailure = storageFailure,
    )

    companion object {
        private const val STATE_REFRESH_INTERVAL_MILLIS = 120L

        fun factory(
            repository: JianyuRepository,
            coordinator: ExecutionRunCoordinator?,
            collaborationCoordinator: IssueCollaborationCoordinator? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
                require(modelClass.isAssignableFrom(IssueExecutionViewModel::class.java)) {
                    "不支持的 ViewModel 类型：${modelClass.name}"
                }
                return IssueExecutionViewModel(
                    repository,
                    coordinator,
                    collaborationCoordinator,
                ) as VM
            }
        }
    }
}

sealed interface IssueExecutionEvent {
    data class StandardFollowUpFinished(val succeeded: Boolean) : IssueExecutionEvent
}
