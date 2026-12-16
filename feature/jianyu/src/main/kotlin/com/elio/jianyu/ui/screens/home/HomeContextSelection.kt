package com.elio.jianyu.ui.screens.home

import com.elio.jianyu.domain.ContextSourceLifecycle
import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.MaterialFilter
import com.elio.jianyu.domain.PersonalContextFilter
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.home.HomeContextItemSnapshot
import com.elio.jianyu.home.HomeContextSelectionSnapshot
import com.elio.jianyu.home.HomeWorkflow
import com.elio.jianyu.home.HomeWorkflowState
import com.elio.jianyu.ui.screens.context.ContextCandidateUi
import com.elio.jianyu.ui.screens.context.ContextConfirmationUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val HOME_CONTEXT_TEMPLATE_RESERVE_CHARACTERS = 512

internal class HomeContextSelection(
    private val repository: JianyuRepository,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val _uiState: MutableStateFlow<HomeUiState>,
    private val setWorkflow: (HomeWorkflowState, String?) -> Unit,
) {
    fun openContextConfirmation() {
        val workflow = _uiState.value.workflow
        if (!workflow.recommendationConfirmed) return
        val existing = _uiState.value.contextConfirmation
        if (existing != null) {
            _uiState.value = _uiState.value.copy(
                contextConfirmation = existing.copy(visible = true, errorMessage = null),
            )
            return
        }
        scope.launch {
            val materialResult = repository.listMaterials(
                MaterialFilter(
                    issueId = workflow.ids.issueId,
                    lifecycles = setOf(ContextSourceLifecycle.ACTIVE),
                ),
            )
            val personalResult = repository.listPersonalContexts(
                PersonalContextFilter(lifecycles = setOf(ContextSourceLifecycle.ACTIVE)),
            )
            val materialCandidates = (materialResult as? RepositoryResult.Success)
                ?.value.orEmpty()
                .filter { it.stageId == null || it.stageId == workflow.ids.stageId }
                .map { material ->
                    ContextCandidateUi(
                        sourceType = ContextSourceType.MATERIAL,
                        sourceId = material.id,
                        title = material.title,
                        sourceKind = material.sourceType,
                        sourceLocator = material.sourceLocator,
                        sourcePublishedAt = material.sourcePublishedAt,
                        sourceCapturedAt = material.sourceCapturedAt,
                        originalContent = material.content,
                        selectedContent = material.content,
                        sourceHash = material.contentHash,
                        sourceUpdatedAt = material.updatedAt,
                        sensitive = material.sensitive,
                    )
                }
            val personalCandidates = (personalResult as? RepositoryResult.Success)
                ?.value.orEmpty()
                .map { personal ->
                    ContextCandidateUi(
                        sourceType = ContextSourceType.PERSONAL_CONTEXT,
                        sourceId = personal.id,
                        title = personal.title,
                        sourceKind = "personal_context",
                        sourceLocator = null,
                        sourcePublishedAt = null,
                        sourceCapturedAt = null,
                        originalContent = personal.content,
                        selectedContent = personal.content,
                        sourceHash = personal.contentHash,
                        sourceUpdatedAt = personal.updatedAt,
                        sensitive = personal.sensitive,
                    )
                }
            val stored = workflow.contextSelection.items.associateBy {
                it.sourceType to it.sourceId
            }
            val candidates = (materialCandidates + personalCandidates).map { candidate ->
                stored[candidate.sourceType.storageValue to candidate.sourceId]
                    ?.toCandidateUi()
                    ?: candidate
            }
            val baseCharacters = calculateBaseContextCharacters(workflow)
            val message = buildList {
                if (materialResult is RepositoryResult.Failure) add("资料候选读取失败")
                if (personalResult is RepositoryResult.Failure) add("个人背景候选读取失败")
            }.joinToString("；").takeIf(String::isNotBlank)
            val selection = HomeContextSelectionSnapshot(
                baseContextCharacters = baseCharacters,
                items = candidates.map { candidate -> candidate.toSnapshot() },
                confirmed = false,
            )
            setWorkflow(HomeWorkflow.updateContextSelection(workflow, selection), message)
            _uiState.value = _uiState.value.copy(
                contextConfirmation = ContextConfirmationUiState(
                    visible = true,
                    runId = workflow.ids.runId,
                    issueId = workflow.ids.issueId,
                    stageId = workflow.ids.stageId,
                    currentUserInput = workflow.draft.question,
                    baseContextCharacters = baseCharacters,
                    candidates = candidates,
                    errorMessage = message,
                ),
            )
        }
    }

    fun dismissContextConfirmation() {
        _uiState.value = _uiState.value.copy(
            contextConfirmation = _uiState.value.contextConfirmation?.copy(visible = false),
        )
    }

    fun toggleContextCandidate(sourceType: ContextSourceType, sourceId: String) {
        updateContextCandidate(sourceType, sourceId) { candidate ->
            candidate.copy(
                selected = !candidate.selected,
                networkAllowed = if (candidate.selected) false else candidate.networkAllowed,
                sensitiveConfirmed = if (candidate.selected) {
                    false
                } else {
                    candidate.sensitiveConfirmed
                },
            )
        }
    }

    fun setContextNetworkAllowed(
        sourceType: ContextSourceType,
        sourceId: String,
        allowed: Boolean,
    ) {
        updateContextCandidate(sourceType, sourceId) { it.copy(networkAllowed = allowed) }
    }

    fun setContextSensitiveConfirmed(
        sourceType: ContextSourceType,
        sourceId: String,
        confirmed: Boolean,
    ) {
        updateContextCandidate(sourceType, sourceId) { it.copy(sensitiveConfirmed = confirmed) }
    }

    fun updateContextExcerpt(
        sourceType: ContextSourceType,
        sourceId: String,
        value: String,
    ) {
        updateContextCandidate(sourceType, sourceId) { it.copy(selectedContent = value) }
    }

    fun confirmContext() {
        val dialog = _uiState.value.contextConfirmation ?: return
        if (
            dialog.tooLarge ||
            dialog.networkPermissionMissing ||
            dialog.sensitiveConfirmationMissing
        ) {
            _uiState.value = _uiState.value.copy(
                contextConfirmation = dialog.copy(errorMessage = "请先修正上下文确认项。"),
            )
            return
        }
        val confirmedAt = clock()
        val confirmedItems = dialog.candidates.mapIndexed { index, candidate ->
            candidate.toSnapshot().copy(
                confirmationOrder = index,
                userConfirmedAt = if (candidate.selected) confirmedAt else 0L,
            )
        }
        val selection = HomeContextSelectionSnapshot(
            baseContextCharacters = dialog.baseContextCharacters,
            items = confirmedItems,
            confirmed = true,
        )
        val confirmed = HomeWorkflow.confirmContext(_uiState.value.workflow, selection)
        val finalReview = HomeWorkflow.enterFinalReview(confirmed)
        setWorkflow(finalReview, null)
        _uiState.value = _uiState.value.copy(
            contextConfirmation = dialog.copy(
                visible = false,
                confirmedForStart = true,
                candidates = confirmedItems.map { item -> item.toCandidateUi() },
                errorMessage = null,
            ),
        )
    }

    private fun updateContextCandidate(
        sourceType: ContextSourceType,
        sourceId: String,
        transform: (ContextCandidateUi) -> ContextCandidateUi,
    ) {
        val dialog = _uiState.value.contextConfirmation ?: return
        val updated = dialog.copy(
            candidates = dialog.candidates.map { candidate ->
                if (candidate.sourceType == sourceType && candidate.sourceId == sourceId) {
                    transform(candidate)
                } else {
                    candidate
                }
            },
            errorMessage = null,
            confirmedForStart = false,
        )
        val selection = HomeContextSelectionSnapshot(
            baseContextCharacters = updated.baseContextCharacters,
            items = updated.candidates.map { candidate -> candidate.toSnapshot() },
            confirmed = false,
        )
        setWorkflow(HomeWorkflow.updateContextSelection(_uiState.value.workflow, selection), null)
        _uiState.value = _uiState.value.copy(contextConfirmation = updated)
    }

    private fun calculateBaseContextCharacters(workflow: HomeWorkflowState): Int =
        workflow.draft.question.length +
            workflow.recommendation?.selectedSkills.orEmpty().sumOf { it.responsibility.length } +
            HOME_CONTEXT_TEMPLATE_RESERVE_CHARACTERS

    private fun ContextCandidateUi.toSnapshot(): HomeContextItemSnapshot = HomeContextItemSnapshot(
        sourceType = sourceType.storageValue,
        sourceId = sourceId,
        title = title,
        sourceKind = sourceKind,
        sourceLocator = sourceLocator,
        sourcePublishedAt = sourcePublishedAt,
        sourceCapturedAt = sourceCapturedAt,
        originalContent = originalContent,
        selectedContent = selectedContent,
        sourceHash = sourceHash,
        sourceUpdatedAt = sourceUpdatedAt,
        sensitive = sensitive,
        selected = selected,
        networkAllowed = networkAllowed,
        sensitiveConfirmed = sensitiveConfirmed,
    )

    private fun HomeContextItemSnapshot.toCandidateUi(): ContextCandidateUi = ContextCandidateUi(
        sourceType = ContextSourceType.entries.first { it.storageValue == sourceType },
        sourceId = sourceId,
        title = title,
        sourceKind = sourceKind,
        sourceLocator = sourceLocator,
        sourcePublishedAt = sourcePublishedAt,
        sourceCapturedAt = sourceCapturedAt,
        originalContent = originalContent,
        selectedContent = selectedContent,
        sourceHash = sourceHash,
        sourceUpdatedAt = sourceUpdatedAt,
        sensitive = sensitive,
        selected = selected,
        networkAllowed = networkAllowed,
        sensitiveConfirmed = sensitiveConfirmed,
    )
}
