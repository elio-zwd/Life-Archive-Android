package com.elio.jianyu.viewmodel

import com.elio.jianyu.data.ChatRepository
import com.elio.jianyu.domain.MessageAnswerStatus
import com.elio.jianyu.roundtable.TranscriptBuilder

internal class RoundtableFollowUps(
    private val chatRepo: ChatRepository,
    private val sessions: RoundtableSessions,
    private val sequences: RoundtableSequences,
    private val runState: RoundtableRunState,
    private val launchRoundtableJob: (suspend () -> Unit) -> Unit,
) {
    fun triggerNextCharacterManual() {
        val sessionId = sessions.currentSessionId.value ?: return
        launchRoundtableJob {
            val messages = chatRepo.getMessages(sessionId)
            val lastUserMsg = messages.lastOrNull { it.senderId == "user" }
            if (lastUserMsg != null) {
                sequences.runRoundtableSequence(
                    sessionId = sessionId,
                    questionRunId = lastUserMsg.id,
                    targetCharacterIds = sessions.currentParticipantIds.value,
                    responseMode = TranscriptBuilder.ResponseMode.INDEPENDENT,
                )
            }
            sessions.updateRoundActionState(sessionId)
        }
    }

    fun letSkillRoleAnswerCurrent(skillId: String) {
        val sessionId = sessions.currentSessionId.value ?: return
        if (skillId !in sessions.currentParticipantIds.value) return
        launchRoundtableJob {
            val lastUserMessage = chatRepo.getMessages(sessionId)
                .lastOrNull { it.senderId == "user" }
            if (lastUserMessage == null) {
                runState.error.value = "请先发送一条消息，再让该 Skill 角色回答。"
                return@launchRoundtableJob
            }
            sequences.runRoundtableSequence(
                sessionId = sessionId,
                questionRunId = lastUserMessage.id,
                targetCharacterIds = listOf(skillId),
                responseMode = TranscriptBuilder.ResponseMode.INDEPENDENT,
            )
        }
    }

    fun triggerCrossDiscussion() {
        val sessionId = sessions.currentSessionId.value ?: return
        val participantIds = sessions.currentParticipantIds.value
        if (participantIds.size < 2) {
            runState.error.value = "交叉讨论至少需要两个 Skill 角色。"
            return
        }
        launchRoundtableJob {
            val messages = chatRepo.getMessages(sessionId)
            val lastUserMessage = messages.lastOrNull { it.senderId == "user" }
            if (lastUserMessage == null) {
                runState.error.value = "请先开始对话，再发起交叉讨论。"
                return@launchRoundtableJob
            }
            val hasRoleViewpoint = messages
                .dropWhile { it.id != lastUserMessage.id }
                .drop(1)
                .any {
                    it.senderId != "user" && !it.isPending &&
                        it.answerStatus == MessageAnswerStatus.COMPLETED
                }
            if (!hasRoleViewpoint) {
                runState.error.value = "当前还没有可供交叉讨论的角色观点。"
                return@launchRoundtableJob
            }
            sequences.runRoundtableSequence(
                sessionId = sessionId,
                questionRunId = lastUserMessage.id,
                targetCharacterIds = participantIds,
                responseMode = TranscriptBuilder.ResponseMode.CROSS_DISCUSSION,
            )
        }
    }

    fun retryFailedCharacters() {
        val sessionId = sessions.currentSessionId.value ?: return
        val state = runState.retryable.value ?: return
        if (state.sessionId != sessionId || state.characterIds.isEmpty()) return

        launchRoundtableJob {
            sequences.runRetryRoundtableSequence(sessionId, state.questionRunId, state.characterIds)
        }
    }

    fun retryCharacterAnswer(questionRunId: Long, characterId: String) {
        val sessionId = sessions.currentSessionId.value ?: return
        launchRoundtableJob {
            val latestAnswer = chatRepo.getMessages(sessionId).lastOrNull { message ->
                message.questionMessageId == questionRunId &&
                    message.senderId == characterId &&
                    message.responseMode == TranscriptBuilder.ResponseMode.INDEPENDENT.name
            }
            if (latestAnswer?.answerStatus !in setOf(MessageAnswerStatus.FAILED, MessageAnswerStatus.STOPPED)) {
                runState.error.value = "这条角色回复当前无需重试。"
                return@launchRoundtableJob
            }
            sequences.runRetryRoundtableSequence(sessionId, questionRunId, listOf(characterId))
        }
    }
}
