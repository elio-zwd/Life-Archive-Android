package com.elio.jianyu.ui.screens.execution

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.elio.jianyu.domain.AdvanceIssueCommand
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.domain.StageAdvancementMeasure
import com.elio.jianyu.domain.advanceIssue
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AdvanceIssueViewModel internal constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: JianyuRepository,
    private val idProvider: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val _state = MutableStateFlow<AdvanceIssueUiState>(AdvanceIssueUiState.Idle)
    val state: StateFlow<AdvanceIssueUiState> = _state.asStateFlow()

    private val _workspace = MutableStateFlow<AdvanceIssueCandidates?>(null)
    val workspace: StateFlow<AdvanceIssueCandidates?> = _workspace.asStateFlow()

    private val _events = MutableSharedFlow<AdvanceIssueEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<AdvanceIssueEvent> = _events.asSharedFlow()

    private var loadedIssueId: String? = null
    private var viewedStageId: String? = null
    private var candidates: AdvanceIssueCandidates? = null
    private val loader = AdvanceIssueCandidateLoader(repository)
    private val drafts = AdvanceIssueDraftStore(savedStateHandle)

    fun load(issueId: String?, stageId: String?) {
        if (issueId.isNullOrBlank()) {
            clearFlow()
            return
        }
        loadedIssueId = issueId
        viewedStageId = stageId
        viewModelScope.launch {
            when (val loaded = loader.loadCandidates(issueId, stageId)) {
                is RepositoryResult.Success -> {
                    candidates = loaded.value
                    _workspace.value = loaded.value
                    if (_state.value is AdvanceIssueUiState.LoadingCandidates) {
                        openWithCandidates(loaded.value)
                    }
                }
                is RepositoryResult.Failure -> {
                    candidates = null
                    _workspace.value = null
                    _state.value = AdvanceIssueUiState.StorageFailure(
                        repositoryErrorMessage(loaded.error),
                    )
                }
            }
        }
    }

    fun open() {
        val issueId = loadedIssueId ?: return
        val available = candidates
        if (available != null) {
            openWithCandidates(available)
            return
        }
        _state.value = AdvanceIssueUiState.LoadingCandidates
        load(issueId, viewedStageId)
    }

    fun close() {
        _state.value = AdvanceIssueUiState.Idle
    }

    fun toggleDirection(direction: AdvanceIssueDirection) {
        updateDraft { draft ->
            when (direction) {
                AdvanceIssueDirection.REALITY_SUPPORT -> {
                    val enabled = !draft.realitySupport
                    draft.copy(
                        realitySupport = enabled,
                        measures = if (enabled) {
                            draft.measures
                        } else {
                            draft.measures - REALITY_MEASURES
                        },
                    )
                }
                AdvanceIssueDirection.THINKING_EXPANSION -> {
                    val enabled = !draft.thinkingExpansion
                    draft.copy(
                        thinkingExpansion = enabled,
                        measures = if (enabled) {
                            draft.measures
                        } else {
                            draft.measures - THINKING_MEASURES
                        },
                    )
                }
            }
        }
    }

    fun continueFromDirection() {
        val current = _state.value as? AdvanceIssueUiState.DirectionStep ?: return
        if (!current.draft.hasDirection) return
        val withDefaultMeasure = if (current.draft.measures.isEmpty()) {
            current.draft.edited { draft ->
                draft.copy(
                    measures = setOf(
                        if (draft.realitySupport) {
                            StageAdvancementMeasure.CLARIFY_NEXT_STEP
                        } else {
                            StageAdvancementMeasure.FIND_MISSING_PERSPECTIVES
                        },
                    ),
                )
            }
        } else {
            current.draft
        }
        drafts.persist(loadedIssueId, withDefaultMeasure)
        _state.value = AdvanceIssueUiState.MeasureStep(current.candidates, withDefaultMeasure)
    }

    fun backToDirection() {
        val pair = stateWithDraft() ?: return
        _state.value = AdvanceIssueUiState.DirectionStep(pair.first, pair.second)
    }

    fun toggleMeasure(measure: StageAdvancementMeasure) {
        updateDraft { draft ->
            val selected = measure in draft.measures
            draft.copy(
                measures = if (selected) draft.measures - measure else draft.measures + measure,
            )
        }
    }

    fun updateObjective(value: String) {
        updateDraft { it.copy(objective = value) }
    }

    fun updateExpectedOutput(value: String) {
        updateDraft { it.copy(expectedOutput = value) }
    }

    fun toggleRosterMember(officialSkillId: String) {
        val pair = stateWithDraft() ?: return
        if (pair.first.roster.none { it.officialSkillId == officialSkillId }) return
        updateDraft { draft ->
            val selectedIds = draft.roster
                .mapTo(linkedSetOf()) { it.officialSkillId }
            if (!selectedIds.add(officialSkillId)) {
                selectedIds.remove(officialSkillId)
            }
            draft.copy(
                roster = pair.first.roster
                    .filter { it.officialSkillId in selectedIds }
                    .mapIndexed { index, member -> member.copy(position = index) },
            )
        }
    }

    fun toggleMaterial(materialId: String) {
        updateDraft { draft ->
            draft.copy(selectedMaterialIds = draft.selectedMaterialIds.toggle(materialId))
        }
    }

    fun toggleArtifact(artifactId: String) {
        updateDraft { draft ->
            draft.copy(selectedArtifactIds = draft.selectedArtifactIds.toggle(artifactId))
        }
    }

    fun continueToSummary() {
        val current = _state.value as? AdvanceIssueUiState.MeasureStep ?: return
        if (!current.draft.canEnterSummary) return
        val confirmed = current.draft.copy(
            confirmedRevision = current.draft.summaryRevision,
        )
        drafts.persist(loadedIssueId, confirmed)
        _state.value = AdvanceIssueUiState.SummaryStep(current.candidates, confirmed)
    }

    fun backToMeasures() {
        val pair = stateWithDraft() ?: return
        _state.value = AdvanceIssueUiState.MeasureStep(pair.first, pair.second)
    }

    fun confirm() {
        val current = _state.value as? AdvanceIssueUiState.SummaryStep ?: return
        if (!current.draft.canEnterSummary || !current.draft.summaryIsCurrent) return
        if (
            current.candidates.viewedStageId != null &&
            current.candidates.viewedStageId != current.candidates.currentStage.id
        ) {
            _state.value = AdvanceIssueUiState.CreateFailure(
                current.candidates,
                current.draft,
                "当前正在查看历史阶段，请先回到最新阶段。",
            )
            return
        }
        if (current.candidates.hasBlockingRun) {
            _state.value = AdvanceIssueUiState.WaitingForRun(current.candidates, current.draft)
            return
        }
        createStage(current.candidates, current.draft)
    }

    fun waitForRun() {
        val current = _state.value as? AdvanceIssueUiState.WaitingForRun ?: return
        _state.value = AdvanceIssueUiState.SummaryStep(
            current.candidates,
            current.draft.copy(confirmedRevision = null),
        )
    }

    fun requestStopCurrentRun() {
        val current = _state.value as? AdvanceIssueUiState.WaitingForRun ?: return
        _state.value = AdvanceIssueUiState.StoppingCurrentRun(current.candidates, current.draft)
        _events.tryEmit(AdvanceIssueEvent.RequestStopCurrentRun)
    }

    fun onStopFinished() {
        val current = _state.value as? AdvanceIssueUiState.StoppingCurrentRun ?: return
        val issueId = loadedIssueId ?: return
        viewModelScope.launch {
            when (val loaded = loader.loadCandidates(issueId, viewedStageId)) {
                is RepositoryResult.Success -> {
                    candidates = loaded.value
                    _workspace.value = loaded.value
                    val invalidated = current.draft.edited { it }
                    drafts.persist(loadedIssueId, invalidated)
                    _state.value = AdvanceIssueUiState.SummaryStep(loaded.value, invalidated)
                }
                is RepositoryResult.Failure -> {
                    _state.value = AdvanceIssueUiState.CreateFailure(
                        current.candidates,
                        current.draft,
                        repositoryErrorMessage(loaded.error),
                    )
                }
            }
        }
    }

    fun requestUndo() {
        val current = candidates ?: return
        if (!current.undoAvailable) return
        _state.value = AdvanceIssueUiState.UndoAvailable(current)
    }

    fun dismissUndo() {
        _state.value = AdvanceIssueUiState.Idle
    }

    fun confirmUndo() {
        val current = (_state.value as? AdvanceIssueUiState.UndoAvailable)?.candidates ?: return
        _state.value = AdvanceIssueUiState.Undoing(current)
        viewModelScope.launch {
            when (
                val result = repository.undoLatestUnrunStage(
                    issueId = current.issueId,
                    stageId = current.currentStage.id,
                )
            ) {
                is RepositoryResult.Success -> {
                    drafts.clearPersistedDraft()
                    candidates = null
                    _workspace.value = null
                    _state.value = AdvanceIssueUiState.Idle
                    val previousStageId = current.stages
                        .filter { it.sequenceIndex < current.currentStage.sequenceIndex }
                        .maxByOrNull { it.sequenceIndex }
                        ?.id
                        ?: return@launch
                    _events.emit(
                        AdvanceIssueEvent.NavigateToStage(current.issueId, previousStageId),
                    )
                }
                is RepositoryResult.Failure -> {
                    _state.value = AdvanceIssueUiState.UndoFailure(
                        current,
                        repositoryErrorMessage(result.error),
                    )
                }
            }
        }
    }

    private fun createStage(
        candidates: AdvanceIssueCandidates,
        draft: AdvanceIssueDraft,
    ) {
        if (_state.value is AdvanceIssueUiState.CreatingStage) return
        _state.value = AdvanceIssueUiState.CreatingStage(candidates, draft)
        viewModelScope.launch {
            val command = AdvanceIssueCommand(
                operationId = draft.operationId,
                issueId = candidates.issueId,
                sourceStageId = candidates.currentStage.id,
                newStageId = draft.newStageId,
                newStageTitle = "阶段 ${candidates.currentStage.sequenceIndex + 2}",
                objective = draft.objective,
                realitySupport = draft.realitySupport,
                thinkingExpansion = draft.thinkingExpansion,
                measures = draft.measures.toList(),
                expectedOutput = draft.expectedOutput,
                roster = draft.roster,
                inheritedMaterialIds = draft.selectedMaterialIds.sorted(),
                inheritedArtifactIds = draft.selectedArtifactIds.sorted(),
                confirmedAt = clock(),
            )
            try {
                when (val result = repository.advanceIssue(command)) {
                    is RepositoryResult.Success -> {
                        drafts.clearPersistedDraft()
                        val stage = result.value.snapshot.stage
                        _state.value = AdvanceIssueUiState.Created(
                            issueId = stage.issueId,
                            stageId = stage.id,
                            idempotent = result.idempotent,
                        )
                        _events.emit(AdvanceIssueEvent.NavigateToStage(stage.issueId, stage.id))
                    }
                    is RepositoryResult.Failure -> {
                        _state.value = when (result.error) {
                            is RepositoryError.IdempotencyConflict -> {
                                AdvanceIssueUiState.IdempotencyConflict(candidates, draft)
                            }
                            else -> AdvanceIssueUiState.CreateFailure(
                                candidates,
                                draft,
                                repositoryErrorMessage(result.error),
                            )
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = AdvanceIssueUiState.CreateFailure(
                    candidates,
                    draft,
                    "创建新阶段失败，请重试。",
                )
            }
        }
    }

    private fun openWithCandidates(candidates: AdvanceIssueCandidates) {
        val restored = drafts.restoreDraft(candidates)
        val draft = restored ?: AdvanceIssueDraft(
            operationId = idProvider(),
            newStageId = idProvider(),
            selectedMaterialIds = candidates.defaultMaterialIds,
            selectedArtifactIds = candidates.defaultArtifactIds,
            roster = candidates.roster,
        )
        drafts.persist(loadedIssueId, draft)
        _state.value = AdvanceIssueUiState.DirectionStep(
            candidates = candidates,
            draft = draft,
            restored = restored != null,
        )
    }

    private fun updateDraft(transform: (AdvanceIssueDraft) -> AdvanceIssueDraft) {
        val pair = stateWithDraft() ?: return
        val updated = pair.second.edited(transform)
        drafts.persist(loadedIssueId, updated)
        _state.value = when (_state.value) {
            is AdvanceIssueUiState.DirectionStep -> {
                AdvanceIssueUiState.DirectionStep(pair.first, updated)
            }
            is AdvanceIssueUiState.MeasureStep -> {
                AdvanceIssueUiState.MeasureStep(pair.first, updated)
            }
            is AdvanceIssueUiState.SummaryStep,
            is AdvanceIssueUiState.CreateFailure,
            is AdvanceIssueUiState.IdempotencyConflict -> {
                AdvanceIssueUiState.MeasureStep(pair.first, updated)
            }
            else -> _state.value
        }
    }

    private fun stateWithDraft(): Pair<AdvanceIssueCandidates, AdvanceIssueDraft>? =
        when (val current = _state.value) {
            is AdvanceIssueUiState.DirectionStep -> current.candidates to current.draft
            is AdvanceIssueUiState.MeasureStep -> current.candidates to current.draft
            is AdvanceIssueUiState.SummaryStep -> current.candidates to current.draft
            is AdvanceIssueUiState.WaitingForRun -> current.candidates to current.draft
            is AdvanceIssueUiState.StoppingCurrentRun -> current.candidates to current.draft
            is AdvanceIssueUiState.CreatingStage -> current.candidates to current.draft
            is AdvanceIssueUiState.CreateFailure -> current.candidates to current.draft
            is AdvanceIssueUiState.IdempotencyConflict -> current.candidates to current.draft
            is AdvanceIssueUiState.RestoredDraft -> current.candidates to current.draft
            else -> null
        }

    private fun clearFlow() {
        candidates = null
        _workspace.value = null
        loadedIssueId = null
        viewedStageId = null
        _state.value = AdvanceIssueUiState.Idle
    }

    private fun repositoryErrorMessage(error: RepositoryError): String = when (error) {
        is RepositoryError.NotFound -> "推进所需的数据不存在。"
        is RepositoryError.AlreadyExists -> "目标阶段已存在，请重新加载。"
        is RepositoryError.IdempotencyConflict -> "本次推进与已提交内容冲突。"
        is RepositoryError.InvalidState -> "当前阶段状态已变化，请重新确认。"
        is RepositoryError.ConstraintViolation -> "推进内容不符合约束，请检查选择。"
        is RepositoryError.StorageFailure -> "存储暂时不可用，请稍后重试。"
        is RepositoryError.CompatibilityFailure -> "当前版本暂不支持推进议题。"
    }

    companion object {
        private val REALITY_MEASURES = setOf(
            StageAdvancementMeasure.CLARIFY_NEXT_STEP,
            StageAdvancementMeasure.FORM_EXECUTION_PLAN,
            StageAdvancementMeasure.ANALYZE_EXECUTION_OBSTACLES,
            StageAdvancementMeasure.GENERATE_DELIVERABLE,
            StageAdvancementMeasure.SET_CHECKPOINTS,
        )
        private val THINKING_MEASURES = setOf(
            StageAdvancementMeasure.INTRODUCE_COUNTERARGUMENT,
            StageAdvancementMeasure.FIND_MISSING_PERSPECTIVES,
            StageAdvancementMeasure.CHECK_KEY_ASSUMPTIONS,
            StageAdvancementMeasure.COMPARE_POSITIONS,
            StageAdvancementMeasure.DEEPEN_QUESTION,
        )

        fun factory(repository: JianyuRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AdvanceIssueViewModel(
                    savedStateHandle = createSavedStateHandle(),
                    repository = repository,
                )
            }
        }
    }
}

enum class AdvanceIssueDirection {
    REALITY_SUPPORT,
    THINKING_EXPANSION,
}

private fun Set<String>.toggle(value: String): Set<String> =
    if (value in this) this - value else this + value
