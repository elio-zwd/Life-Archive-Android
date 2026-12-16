package com.elio.jianyu.ui.screens.execution

import com.elio.jianyu.collaboration.CurrentStageRosterPolicy
import com.elio.jianyu.collaboration.CurrentStageRosterSource
import com.elio.jianyu.domain.ConfirmedArtifactEntity
import com.elio.jianyu.domain.CrossDiscussionStatus
import com.elio.jianyu.domain.ExecutionRunStatus
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.MaterialFilter
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.domain.StageAdvancementSkillPlan
import com.elio.jianyu.domain.StageAdvancementSnapshot
import com.elio.jianyu.domain.getStageCollaboration
import com.elio.jianyu.domain.listStageAdvancements

internal class AdvanceIssueCandidateLoader(private val repository: JianyuRepository) {
    suspend fun loadCandidates(
        issueId: String,
        stageId: String?,
    ): RepositoryResult<AdvanceIssueCandidates> {
        val recovery = when (val result = repository.recoverIssue(issueId)) {
            is RepositoryResult.Success -> result.value
            is RepositoryResult.Failure -> return result
        }
        val currentStage = recovery.core.currentStage
            ?: return RepositoryResult.Failure(
                RepositoryError.InvalidState("load_advance_issue", "missing_current_stage"),
            )
        val advancements = when (val result = repository.listStageAdvancements(issueId)) {
            is RepositoryResult.Success -> result.value
            is RepositoryResult.Failure -> return result
        }
        val currentPlan = advancements
            .firstOrNull { it.stage.id == currentStage.id }
            ?.roster
            .orEmpty()
        val roster = resolveRoster(
            currentStageId = currentStage.id,
            recovery = recovery,
            currentPlan = currentPlan,
        )
        val materials = when (val result = repository.listMaterials(MaterialFilter(issueId = issueId))) {
            is RepositoryResult.Success -> result.value
            is RepositoryResult.Failure -> return result
        }
        val collaboration = when (val result = repository.getStageCollaboration(currentStage.id)) {
            is RepositoryResult.Success -> result.value
            is RepositoryResult.Failure -> return result
        }
        val blockingRun = recovery.core.runs.any { run ->
            run.stageId == currentStage.id && run.status in ACTIVE_RUN_STATUSES
        }
        val currentDrafts = recovery.resources.drafts.filter { it.stageId == currentStage.id }
        val defaultMaterialIds = recovery.resources.materialUsages
            .asSequence()
            .filter { it.stageId == currentStage.id }
            .mapNotNull { it.materialReferenceId }
            .filter { materialId -> materials.any { it.id == materialId } }
            .toSet()
            .ifEmpty { currentPlanMaterials(advancements, currentStage.id) }
        val defaultArtifactIds = recovery.resources.artifacts
            .asSequence()
            .filter { it.issueId == issueId }
            .map { it.id }
            .toSet()
            .ifEmpty { currentPlanArtifacts(advancements, currentStage.id) }
        val currentAdvancement = advancements.firstOrNull { it.stage.id == currentStage.id }
        val dependencyFree = currentAdvancement != null &&
            recovery.core.runs.none { it.stageId == currentStage.id } &&
            recovery.core.messages.none { it.stageId == currentStage.id } &&
            recovery.resources.drafts.none { it.stageId == currentStage.id } &&
            recovery.resources.draftRevisions.none { it.stageId == currentStage.id } &&
            recovery.resources.artifacts.none { it.stageId == currentStage.id } &&
            recovery.resources.materialUsages.none { it.stageId == currentStage.id } &&
            recovery.resources.personalContextUsages.none { it.stageId == currentStage.id } &&
            recovery.resources.audioAssets.none { it.stageId == currentStage.id } &&
            collaboration.discussions.isEmpty()

        return RepositoryResult.Success(
            AdvanceIssueCandidates(
                issueId = issueId,
                viewedStageId = stageId,
                currentStage = currentStage,
                stages = recovery.core.stages.sortedBy { it.sequenceIndex },
                roster = roster,
                materials = materials.sortedWith(compareBy({ it.title }, { it.id })),
                artifacts = recovery.resources.artifacts.sortedWith(
                    compareByDescending<ConfirmedArtifactEntity> { it.confirmedAt }
                        .thenBy { it.id },
                ),
                defaultMaterialIds = defaultMaterialIds,
                defaultArtifactIds = defaultArtifactIds,
                hasBlockingRun = blockingRun,
                hasUnfinishedDiscussion = collaboration.discussions.any {
                    it.status in UNFINISHED_DISCUSSION_STATUSES
                },
                currentStageHasDraft = currentDrafts.isNotEmpty(),
                undoAvailable = currentStage.sequenceIndex > 0 && dependencyFree,
            ),
        )
    }

    private fun resolveRoster(
        currentStageId: String,
        recovery: com.elio.jianyu.domain.IssueRecoverySnapshot,
        currentPlan: List<com.elio.jianyu.domain.StageAdvancementSkillMemberEntity>,
    ): List<StageAdvancementSkillPlan> {
        return when (
            val source = CurrentStageRosterPolicy.resolveSource(
                stageId = currentStageId,
                runs = recovery.core.runs,
                participants = recovery.core.participants,
                plannedMembers = currentPlan,
            )
        ) {
            is CurrentStageRosterSource.StandardRun -> source.members.map { member ->
                StageAdvancementSkillPlan(
                    officialSkillId = member.officialSkillId,
                    position = member.position,
                    responsibility = member.responsibility,
                    sourceRunId = member.sourceRunId,
                    sourceParticipantSnapshotId = member.sourceParticipantSnapshotId,
                )
            }
            is CurrentStageRosterSource.AdvancementPlan -> source.members.map { member ->
                StageAdvancementSkillPlan(
                    officialSkillId = member.officialSkillId,
                    position = member.position,
                    responsibility = member.responsibility,
                    sourceRunId = member.sourceRunId,
                    sourceParticipantSnapshotId = member.sourceParticipantSnapshotId,
                    catalogVersionBasis = currentPlan.firstOrNull {
                        it.officialSkillId == member.officialSkillId
                    }?.catalogVersionBasis,
                )
            }
            CurrentStageRosterSource.NoRoster -> emptyList()
        }
    }

    private fun currentPlanMaterials(
        advancements: List<StageAdvancementSnapshot>,
        stageId: String,
    ): Set<String> = advancements
        .firstOrNull { it.stage.id == stageId }
        ?.materials
        .orEmpty()
        .map { it.materialReferenceId }
        .toSet()

    private fun currentPlanArtifacts(
        advancements: List<StageAdvancementSnapshot>,
        stageId: String,
    ): Set<String> = advancements
        .firstOrNull { it.stage.id == stageId }
        ?.artifacts
        .orEmpty()
        .map { it.artifactId }
        .toSet()

    private companion object {
        private val ACTIVE_RUN_STATUSES = setOf(
            ExecutionRunStatus.NOT_STARTED,
            ExecutionRunStatus.RUNNING,
        )
        private val UNFINISHED_DISCUSSION_STATUSES = setOf(
            CrossDiscussionStatus.RESPONDING,
            CrossDiscussionStatus.SYNTHESIZING,
            CrossDiscussionStatus.AWAITING_SYNTHESIS,
            CrossDiscussionStatus.PARTIAL_SUCCESS,
        )
    }
}
