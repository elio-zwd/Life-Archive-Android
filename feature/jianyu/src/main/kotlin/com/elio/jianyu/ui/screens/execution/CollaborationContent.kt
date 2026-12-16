package com.elio.jianyu.ui.screens.execution

import com.elio.jianyu.collaboration.IssueCollaborationSnapshot
import com.elio.jianyu.domain.ExecutionRunEntity
import com.elio.jianyu.domain.ExecutionRunKind
import com.elio.jianyu.domain.Message
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

private const val MESSAGE_PREVIEW_LENGTH = 120

internal fun collaborationContent(
    recovered: IssueCollaborationSnapshot,
    stableStageId: String,
    selectedSkills: Set<String>,
    selectedMessages: Set<Long>,
    input: String,
    dialog: String?,
): IssueCollaborationUiState.Content {
    val messagesById = recovered.issue.core.messages.associateBy(Message::id)
    val allRuns = recovered.issue.core.runs.filter { it.stageId == stableStageId }
    val runsById = allRuns.associateBy(ExecutionRunEntity::id)
    val participantsByRun = recovered.issue.core.participants.groupBy { it.runId }
    val messagesByRun = recovered.issue.core.messages
        .filter { it.executionRunId != null }
        .groupBy { it.executionRunId }

    val latestDirectedRuns = allRuns
        .filter { it.runKind == ExecutionRunKind.DIRECTED_RESPONSE }
        .groupBy { rootRunId(it, runsById) }
        .values
        .mapNotNull { runs -> runs.maxWithOrNull(compareBy({ it.createdAt }, { it.id })) }
        .sortedWith(compareByDescending<ExecutionRunEntity> { it.createdAt }.thenByDescending { it.id })
    val directedRuns = latestDirectedRuns.mapNotNull { run ->
        val participant = participantsByRun[run.id]?.singleOrNull() ?: return@mapNotNull null
        val question = run.triggerMessageId?.let(messagesById::get)?.text.orEmpty()
        DirectedResponseRunUi(
            runId = run.id,
            skillId = participant.sourceId,
            displayName = participant.displayName,
            question = question,
            status = run.status,
            hasIncompleteOutput = messagesByRun[run.id].orEmpty().any { message ->
                message.text.isNotBlank() && message.isPending.not()
            },
        )
    }

    val runsByDiscussion = allRuns
        .filter { it.discussionId != null }
        .groupBy { it.discussionId }
    val sessions = recovered.collaboration.discussions.map { session ->
        val runs = runsByDiscussion[session.id].orEmpty()
        val latestResponse = runs
            .filter { it.runKind == ExecutionRunKind.CROSS_DISCUSSION_RESPONSE }
            .maxWithOrNull(compareBy({ it.createdAt }, { it.id }))
        val latestSynthesis = runs
            .filter { it.runKind == ExecutionRunKind.CROSS_DISCUSSION_SYNTHESIS }
            .maxWithOrNull(compareBy({ it.createdAt }, { it.id }))
        CrossDiscussionSessionUi(
            sessionId = session.id,
            status = session.status,
            focus = messagesById[session.triggerMessageId]?.text.orEmpty(),
            responseRunId = latestResponse?.id ?: session.responseRunId,
            synthesisRunId = latestSynthesis?.id ?: session.synthesisRunId,
            integratorSkillId = session.integratorSkillId,
            successfulSkillIds = decodeIds(session.successfulParticipantIdsJson),
            failedSkillIds = decodeIds(session.failedParticipantIdsJson),
        )
    }.sortedByDescending { mapped ->
        recovered.collaboration.discussions.first { it.id == mapped.sessionId }.updatedAt
    }
    return IssueCollaborationUiState.Content(
        issueId = recovered.issue.core.issue.id,
        stageId = stableStageId,
        isCurrentStage = recovered.issue.core.currentStage?.id == stableStageId,
        input = input,
        roster = recovered.roster?.participants.orEmpty().map { participant ->
            CollaborationParticipantUi(
                skillId = participant.sourceId,
                displayName = participant.displayName,
                avatar = participant.avatar,
                responsibility = participant.defaultResponsibility,
                position = participant.position,
                selected = participant.sourceId in selectedSkills,
            )
        },
        messages = recovered.issue.core.messages
            .asSequence()
            .filter { it.stageId == stableStageId && !it.isPending && it.text.isNotBlank() }
            .sortedWith(compareByDescending<Message> { it.timestamp }.thenByDescending { it.id })
            .map { message ->
                CollaborationMessageUi(
                    messageId = message.id,
                    senderName = message.senderName,
                    preview = message.text.replace('\n', ' ').take(MESSAGE_PREVIEW_LENGTH),
                    selected = message.id in selectedMessages,
                )
            }
            .toList(),
        dialogMode = dialog?.let { stored ->
            CollaborationDialogMode.entries.firstOrNull { it.name == stored }
        },
        directedRuns = directedRuns,
        sessions = sessions,
    )
}

private fun rootRunId(
    run: ExecutionRunEntity,
    runsById: Map<String, ExecutionRunEntity>,
): String {
    var current = run
    val visited = mutableSetOf<String>()
    while (current.retryOfRunId != null) {
        check(visited.add(current.id)) { "Directed retry chain contains a cycle" }
        current = runsById[requireNotNull(current.retryOfRunId)] ?: return current.id
    }
    return current.id
}

private fun decodeIds(value: String): List<String> = runCatching {
    Json.decodeFromString<List<String>>(value)
}.getOrDefault(emptyList())
