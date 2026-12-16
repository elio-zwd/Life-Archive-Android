package com.elio.jianyu.ui.screens.execution

import androidx.lifecycle.SavedStateHandle
import com.elio.jianyu.domain.StageAdvancementMeasure

internal class AdvanceIssueDraftStore(private val savedStateHandle: SavedStateHandle) {
    fun persist(loadedIssueId: String?, draft: AdvanceIssueDraft) {
        savedStateHandle[KEY_ISSUE_ID] = loadedIssueId
        savedStateHandle[KEY_OPERATION_ID] = draft.operationId
        savedStateHandle[KEY_STAGE_ID] = draft.newStageId
        savedStateHandle[KEY_REALITY] = draft.realitySupport
        savedStateHandle[KEY_THINKING] = draft.thinkingExpansion
        savedStateHandle[KEY_MEASURES] = draft.measures.map { it.storageValue }
        savedStateHandle[KEY_OBJECTIVE] = draft.objective
        savedStateHandle[KEY_EXPECTED_OUTPUT] = draft.expectedOutput
        savedStateHandle[KEY_ROSTER] = draft.roster.map { it.officialSkillId }
        savedStateHandle[KEY_MATERIALS] = draft.selectedMaterialIds.toList()
        savedStateHandle[KEY_ARTIFACTS] = draft.selectedArtifactIds.toList()
        savedStateHandle[KEY_SUMMARY_REVISION] = draft.summaryRevision
    }

    fun restoreDraft(candidates: AdvanceIssueCandidates): AdvanceIssueDraft? {
        if (savedStateHandle.get<String>(KEY_ISSUE_ID) != candidates.issueId) return null
        val operationId = savedStateHandle.get<String>(KEY_OPERATION_ID) ?: return null
        val stageId = savedStateHandle.get<String>(KEY_STAGE_ID) ?: return null
        val measures = savedStateHandle.get<List<String>>(KEY_MEASURES)
            .orEmpty()
            .mapNotNull { value ->
                StageAdvancementMeasure.entries.firstOrNull { it.storageValue == value }
            }
            .toSet()
        val restoredRosterIds = savedStateHandle.get<List<String>>(KEY_ROSTER)
        val restoredRoster = if (restoredRosterIds == null) {
            candidates.roster
        } else {
            candidates.roster
                .filter { it.officialSkillId in restoredRosterIds }
                .mapIndexed { index, member -> member.copy(position = index) }
        }
        return AdvanceIssueDraft(
            operationId = operationId,
            newStageId = stageId,
            realitySupport = savedStateHandle[KEY_REALITY] ?: false,
            thinkingExpansion = savedStateHandle[KEY_THINKING] ?: false,
            measures = measures,
            objective = savedStateHandle[KEY_OBJECTIVE] ?: "",
            expectedOutput = savedStateHandle[KEY_EXPECTED_OUTPUT] ?: "行动计划",
            selectedMaterialIds = savedStateHandle.get<List<String>>(KEY_MATERIALS).orEmpty().toSet(),
            selectedArtifactIds = savedStateHandle.get<List<String>>(KEY_ARTIFACTS).orEmpty().toSet(),
            roster = restoredRoster,
            summaryRevision = savedStateHandle[KEY_SUMMARY_REVISION] ?: 0L,
            confirmedRevision = null,
        )
    }

    fun clearPersistedDraft() {
        listOf(
            KEY_ISSUE_ID,
            KEY_OPERATION_ID,
            KEY_STAGE_ID,
            KEY_REALITY,
            KEY_THINKING,
            KEY_MEASURES,
            KEY_OBJECTIVE,
            KEY_EXPECTED_OUTPUT,
            KEY_ROSTER,
            KEY_MATERIALS,
            KEY_ARTIFACTS,
            KEY_SUMMARY_REVISION,
        ).forEach { key -> savedStateHandle.remove<Any?>(key) }
    }

    private companion object {
        private const val KEY_ISSUE_ID = "advance_issue.issue_id"
        private const val KEY_OPERATION_ID = "advance_issue.operation_id"
        private const val KEY_STAGE_ID = "advance_issue.stage_id"
        private const val KEY_REALITY = "advance_issue.reality"
        private const val KEY_THINKING = "advance_issue.thinking"
        private const val KEY_MEASURES = "advance_issue.measures"
        private const val KEY_OBJECTIVE = "advance_issue.objective"
        private const val KEY_EXPECTED_OUTPUT = "advance_issue.expected_output"
        private const val KEY_ROSTER = "advance_issue.roster"
        private const val KEY_MATERIALS = "advance_issue.materials"
        private const val KEY_ARTIFACTS = "advance_issue.artifacts"
        private const val KEY_SUMMARY_REVISION = "advance_issue.summary_revision"
    }
}
