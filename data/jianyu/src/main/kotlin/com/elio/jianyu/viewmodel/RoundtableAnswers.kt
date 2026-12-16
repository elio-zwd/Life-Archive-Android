package com.elio.jianyu.viewmodel

import android.app.Application
import com.elio.jianyu.JianyuAppRuntime
import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.MAX_EXECUTION_CONTEXT_CHARACTERS
import com.elio.jianyu.domain.Message
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.network.CreateInteractionRequest
import com.elio.jianyu.network.DeepSeekTransport
import com.elio.jianyu.network.GeminiInteractionsTransport
import com.elio.jianyu.network.GeminiRestTransport
import com.elio.jianyu.network.InteractionGenerationConfig
import com.elio.jianyu.network.geminiInteractionThinkingLevel
import com.elio.jianyu.network.keys.ApiKeyLease
import com.elio.jianyu.network.keys.ConversationKeyContext
import com.elio.jianyu.network.outputText
import com.elio.jianyu.network.recordConversationPhase
import com.elio.jianyu.preferences.SkillRetrievalMode
import com.elio.jianyu.roundtable.CharacterAnswerGateway
import com.elio.jianyu.roundtable.ConversationStageTimeoutException
import com.elio.jianyu.roundtable.ConversationTimeouts
import com.elio.jianyu.roundtable.RequestBudgetTracker
import com.elio.jianyu.roundtable.RoleAnswer
import com.elio.jianyu.roundtable.RoleAnswerOptions
import com.elio.jianyu.roundtable.RoleConversationHistory
import com.elio.jianyu.roundtable.RoundtableBudget
import com.elio.jianyu.skill.knowledge.ConversationSkillSources
import com.elio.jianyu.skill.knowledge.PreparedSkillKnowledge
import com.elio.jianyu.skill.knowledge.SKILL_KNOWLEDGE_CONTEXT_BUDGET_CHARACTERS
import com.elio.jianyu.skill.knowledge.conversationSkillQuery
import com.elio.jianyu.telemetry.PrivacySafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive

internal class RoundtableAnswers(
    private val application: Application,
    private val appRuntime: JianyuAppRuntime,
    private val contexts: ConversationContexts,
    private val _typingCharacterIds: MutableStateFlow<Set<String>>,
    private val _skillSourcesByMessage: MutableStateFlow<Map<Long, ConversationSkillSources>>,
) : CharacterAnswerGateway {
    private val database = appRuntime.database

    override suspend fun answer(
        character: Character,
        prompt: String,
        question: Message,
        priorMessages: List<Message>,
        pendingMessageId: Long,
        attemptPlan: List<ApiKeyLease>,
        tracker: RequestBudgetTracker,
        budget: RoundtableBudget,
        onAttemptStarted: suspend () -> Unit,
        onTextUpdate: suspend (String) -> Unit
    ): RoleAnswer {
        _typingCharacterIds.update { it + character.id }
        return try {
            runRoleAnswer(
                character = character,
                prompt = prompt,
                question = question,
                priorMessages = priorMessages,
                pendingMessageId = pendingMessageId,
                attemptPlan = attemptPlan,
                tracker = tracker,
                budget = budget,
                onAttemptStarted = {
                    _typingCharacterIds.update { it + character.id }
                    onAttemptStarted()
                },
                onTextUpdate = { partialText ->
                    _typingCharacterIds.update { it - character.id }
                    onTextUpdate(partialText)
                }
            )
        } finally {
            _typingCharacterIds.update { it - character.id }
        }
    }

    override suspend fun getEmbedding(
        context: android.content.Context,
        text: String,
        sessionId: Long,
        attemptPlan: List<ApiKeyLease>,
        tracker: RequestBudgetTracker,
        isRequired: Boolean,
        reserveForRequired: Int
    ): List<Float> {
        if (attemptPlan.firstOrNull()?.provider == AiProvider.DEEPSEEK) return emptyList()
        return GeminiRestTransport.embedContent(
            context = context,
            text = text,
            sessionId = sessionId,
            attemptPlan = attemptPlan,
            tracker = tracker,
            operationName = "EmbedQuestion",
            isRequired = isRequired,
            reserveForRequired = reserveForRequired
        )
    }

    private suspend fun runRoleAnswer(
        character: Character,
        prompt: String,
        question: Message,
        priorMessages: List<Message>,
        pendingMessageId: Long,
        attemptPlan: List<ApiKeyLease>,
        tracker: RequestBudgetTracker,
        budget: RoundtableBudget,
        onAttemptStarted: suspend () -> Unit,
        onTextUpdate: suspend (String) -> Unit,
    ): RoleAnswer = withContext(Dispatchers.IO) {
        val context = application.applicationContext
        val options = requireNotNull(currentCoroutineContext()[RoleAnswerOptions])
        val sessionId = question.chatId
        val selected = contexts.active(sessionId)
        val selectedSkillIds = selected.asSequence().filter {
            it.sourceType == ContextSourceType.SKILL_KNOWLEDGE && it.sourceKind == character.id
        }.map { it.sourceId }.toSet()
        val redundantCore = if (selectedSkillIds.isEmpty()) null else runCatching {
            appRuntime.skillKnowledgeRepository.listDocuments(character.id).firstOrNull {
                it.assetPath == character.skillAssetPath && it.documentId in selectedSkillIds
            }?.documentId
        }.getOrNull()
        val references = selected.filterNot {
            it.sourceType == ContextSourceType.SKILL_KNOWLEDGE && it.sourceId == redundantCore
        }
        val promptWithContext = appendSelectedConversationContext(prompt, references)
        val mainSkillPrompt = com.elio.jianyu.skill.SkillLoader.loadSkill(
            context,
            character.skillAssetPath
        )
        val configuration = AiManager.configuration(context).configuration.value
        val model = options.model
        check(attemptPlan.single().provider == model.provider) { "本轮没有与模型对应的 API Key" }
        val allSearchInfoText = RoundtableWebRetrieval(context, sessionId, configuration, tracker)
            .retrieve(options.search, question.text, promptWithContext, budget.maxSearchQueriesPerCharacter)

        val fixedInstruction = buildString {
            append(mainSkillPrompt)
            append("\n\n=== 本次回答深度 ===\n")
            append(thinkingIntensityDirective(options.thinking))
            append(allSearchInfoText)
        }
        val checkpoint = database.chatDao().getConversationSummary(sessionId, character.id)
        val snapshots = if (checkpoint != null) database.chatDao().getConversationContextSnapshots(
            "dialog-session-$sessionId", "dialog-node-$sessionId", "dialog-question-",
        ) else emptyList()
        val history = RoleConversationHistory.build(priorMessages, character.id, checkpoint, snapshots)
        val capacity = (MAX_EXECUTION_CONTEXT_CHARACTERS - promptWithContext.length - fixedInstruction.length - 2).coerceAtLeast(0)
        val recent = history.recentWithin(minOf(capacity, RoleConversationHistory.MAX_CHARACTERS))
        val skillBudget = minOf(SKILL_KNOWLEDGE_CONTEXT_BUDGET_CHARACTERS, capacity - recent.length)
        val knowledge = prepareRoleSkillKnowledge(
            options, character, question, priorMessages, skillBudget, selectedSkillIds, tracker,
        )
        val olderBudget = minOf(capacity - recent.length - knowledge.text.length, RoleConversationHistory.MAX_CHARACTERS - recent.length)
        val userContent = history.olderWithin(olderBudget) + recent + "\n\n" + promptWithContext
        val referencesText = fixedInstruction + knowledge.text
        val thinkingLevel = roundtableThinkingLevel(options.thinking)
        val started: suspend () -> Unit = {
            onAttemptStarted()
            _skillSourcesByMessage.update { existing ->
                (existing + (pendingMessageId to knowledge.sources)).toList().takeLast(100).toMap()
            }
        }
        val answerStarted = System.currentTimeMillis()
        var completed = false
        try {
            val answer = withTimeoutOrNull(ConversationTimeouts.ANSWER_MS) {
                if (model.provider == AiProvider.DEEPSEEK) {
                    val response = DeepSeekTransport.createChatCompletion(
                        context, sessionId, attemptPlan, model, referencesText, userContent,
                        maxOutputTokens = budget.maxOutputTokensPerAnswer,
                        thinkingLevel = thinkingLevel,
                        operationName = "MainAnswer-${character.id}",
                        tracker = tracker,
                        onAttemptStarted = started,
                        onTextUpdate = onTextUpdate,
                        singleSubmission = true,
                    )
                    val choice = response.choices.first()
                    RoleAnswer(requireNotNull(choice.message?.content), truncated = choice.finishReason == "length")
                } else {
                    val response = GeminiInteractionsTransport.createInteraction(
                        context = context,
                        request = CreateInteractionRequest(
                            model = model.modelId,
                            input = JsonPrimitive(userContent),
                            systemInstruction = referencesText,
                            store = true,
                            generationConfig = InteractionGenerationConfig(
                                maxOutputTokens = budget.maxOutputTokensPerAnswer,
                                thinkingLevel = model.geminiInteractionThinkingLevel(thinkingLevel),
                                thinkingSummaries = "auto",
                            ),
                        ),
                        sessionId = sessionId,
                        attemptPlan = attemptPlan,
                        tracker = tracker,
                        operationName = "MainAnswer-${character.id}",
                        onAttemptStarted = started,
                        onTextUpdate = onTextUpdate,
                        singleSubmission = true,
                    )
                    RoleAnswer(response.outputText, truncated = response.status == "incomplete")
                }
            } ?: throw ConversationStageTimeoutException("answer")
            completed = true
            answer
        } finally {
            recordConversationPhase("answer", System.currentTimeMillis() - answerStarted, completed)
        }
    }

    private suspend fun prepareRoleSkillKnowledge(
        options: RoleAnswerOptions,
        character: Character,
        question: Message,
        priorMessages: List<Message>,
        budget: Int,
        includedDocumentIds: Set<String>,
        tracker: RequestBudgetTracker,
    ): PreparedSkillKnowledge {
        val local = options.retrieval == SkillRetrievalMode.LOCAL
        val query = if (local) {
            conversationSkillQuery(priorMessages.lastOrNull { it.senderId == "user" }?.text, question.text)
        } else question.text
        val timeout = if (local) ConversationTimeouts.LOCAL_RETRIEVAL_MS else ConversationTimeouts.RETRIEVAL_MS
        val started = System.currentTimeMillis()
        val result = try {
            withTimeoutOrNull(timeout) {
                withContext(ConversationKeyContext(null)) {
                    appRuntime.conversationSkillKnowledge.prepare(
                        options.retrieval, character.id, question.chatId, query, budget,
                        includedDocumentIds = includedDocumentIds,
                        onAttemptStarted = { tracker.tryConsumeOptional() },
                    )
                }
            } ?: PreparedSkillKnowledge.Unavailable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Skill retrieval unavailable", error)
            PreparedSkillKnowledge.Unavailable
        }
        recordConversationPhase(if (local) "skill_local" else "skill_cloud", System.currentTimeMillis() - started,
            !result.sources.unavailable)
        return result
    }
}
