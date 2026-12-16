package com.elio.jianyu.viewmodel

import com.elio.jianyu.storage.jianyuPreferences
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.elio.jianyu.JianyuAppRuntime
import com.elio.jianyu.domain.Character
import com.elio.jianyu.data.ConversationSessionPreferences
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.LifeKnowledge
import com.elio.jianyu.domain.LifeDialogueTurn
import com.elio.jianyu.domain.LifeQuestion
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.MessageAnswerStatus
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.network.AiModel
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.network.AiUseCase
import com.elio.jianyu.telemetry.PrivacySafeLogger
import com.elio.jianyu.roundtable.RoundtableOrchestrator
import com.elio.jianyu.roundtable.TranscriptBuilder
import com.elio.jianyu.execution.SearchMode
import com.elio.jianyu.preferences.AppPreferences
import com.elio.jianyu.skill.knowledge.ConversationSkillSources
import com.elio.jianyu.skill.knowledge.SkillKnowledgeSelection
import com.elio.jianyu.roundtable.RoundtableBudgetManager
import com.elio.jianyu.roundtable.DefaultDelayProvider
import com.elio.jianyu.roundtable.RoleAnswerOptions
import com.elio.lifearchive.data.ai.SharedAiRuntime
import com.elio.lifearchive.domain.ai.AiRequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 持有会话作用域和当前生成任务，向页面公开统一的对话契约。 */
class RoundtableViewModel(application: Application, internal val appRuntime: JianyuAppRuntime) : AndroidViewModel(application), ConversationSession {

    override suspend fun createNewSessionWithSkillRole(skillId: String, title: String, settleTimeoutMs: Long): Boolean =
        createNewSessionWithSkillRoleImpl(skillId, title, settleTimeoutMs)
    override suspend fun addSkillRoleToCurrentSessionAwait(skillId: String, settleTimeoutMs: Long): Boolean =
        addSkillRoleToCurrentSessionAwaitImpl(skillId, settleTimeoutMs)
    override suspend fun addSkillRolesToCurrentSessionAwait(skillIds: List<String>, settleTimeoutMs: Long): Boolean =
        addSkillRolesToCurrentSessionAwaitImpl(skillIds, settleTimeoutMs)

    private val prefs = application.jianyuPreferences("roundtable_settings", android.content.Context.MODE_PRIVATE)
    private val conversationPreferences = ConversationSessionPreferences(application)

    private var activeRoundtableJob: Job? = null

    private val database = appRuntime.database
    private val charRepo = com.elio.jianyu.data.CharacterRepository(database.characterDao())
    private val chatRepo = com.elio.jianyu.data.ChatRepository(database.chatDao(), application)
    private val lifeTurnDao = database.lifeKnowledgeTurnDao()
    private val lifeTurnRunner = LifeKnowledgeTurnRunner(lifeTurnDao, SharedAiRuntime.get(application))
    private val _skillSourcesByMessage = MutableStateFlow<Map<Long, ConversationSkillSources>>(emptyMap())
    override val skillSourcesByMessage = _skillSourcesByMessage.asStateFlow()

    private val formalRepository: JianyuRepository? = runCatching {
        appRuntime.repository
    }.getOrNull()

    private val contexts = ConversationContexts()
    private val startupPendingCleanupJob: Job = viewModelScope.launch(Dispatchers.IO) {
        try {
            chatRepo.markPendingInterrupted()
            lifeTurnDao.markInterrupted()
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Startup pending-message cleanup failed", error)
        }
    }

    private val runState = RoundtableRunState()
    override val isRoundtableRunning: StateFlow<Boolean> = runState.running.asStateFlow()

    override val retryableRoundtableState: StateFlow<RetryableRoundtableState?> = runState.retryable.asStateFlow()

    override fun dismissRetryableState() {
        runState.retryable.value = null
    }

    override val typingCharacterIds: StateFlow<Set<String>> = runState.typing.asStateFlow()

    override val errorMessage: StateFlow<String?> = runState.error.asStateFlow()

    private val _isAutoNextEnabled = MutableStateFlow(true)
    override val isAutoNextEnabled: StateFlow<Boolean> = _isAutoNextEnabled.asStateFlow()

    override fun setAutoNextEnabled(enabled: Boolean) {
        _isAutoNextEnabled.value = enabled
        prefs.edit().putBoolean("is_auto_next_enabled", enabled).apply()
    }

    private val _isSemanticRoutingEnabled = MutableStateFlow(false)
    override val isSemanticRoutingEnabled: StateFlow<Boolean> = _isSemanticRoutingEnabled.asStateFlow()

    override fun setSemanticRoutingEnabled(enabled: Boolean) {
        _isSemanticRoutingEnabled.value = enabled
        prefs.edit().putBoolean("is_semantic_routing_enabled", enabled).apply()
    }

    private val _searchMode = MutableStateFlow(SearchMode.AUTO)
    override val searchMode: StateFlow<SearchMode> = _searchMode.asStateFlow()

    override fun setSearchMode(mode: SearchMode) {
        _searchMode.value = mode
        prefs.edit().putString("search_mode", mode.name).apply()
    }

    private val _thinkingIntensity = MutableStateFlow("标准")
    override val thinkingIntensity: StateFlow<String> = _thinkingIntensity.asStateFlow()

    override fun setThinkingIntensity(intensity: String) {
        val normalized = intensity.takeIf { it in setOf("极简", "标准", "深度") } ?: "标准"
        _thinkingIntensity.value = normalized
        prefs.edit().putString("thinking_intensity", normalized).apply()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val aiKeySummaries = AiManager.configuration(application).configuration
        .flatMapLatest { configuration ->
            AiManager.keys(application, configuration.modelFor(AiUseCase.ROUNDTABLE_ANSWER).provider).summaries
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val budgetManager = RoundtableBudgetManager()

    private val records = ConversationRecords(
        chatRepo, charRepo, formalRepository, contexts,
    )
    private val characters = RoundtableCharacters(
        application, viewModelScope, appRuntime, charRepo,
    )
    private val sessions = RoundtableSessions(
        application, viewModelScope, appRuntime, chatRepo, charRepo, conversationPreferences,
        budgetManager, contexts, records, runState,
    )
    override val allCharacters = characters.allCharacters
    override val allGroups = characters.allGroups
    override val currentDetailSkillContent = characters.currentDetailSkillContent
    override val allSessions = sessions.allSessions
    override val currentSessionId = sessions.currentSessionId
    override val currentSession = sessions.currentSession
    override val currentParticipantIds = sessions.currentParticipantIds
    override val archivedSessionIds = sessions.archivedSessionIds
    override val currentMessages = sessions.currentMessages
    override val roundActionState = sessions.roundActionState

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val currentLifeTurns: StateFlow<List<LifeDialogueTurn>> = currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else lifeTurnDao.observe(id).map { rows -> rows.map { it.toDialogueTurn() } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val materials = ConversationMaterials(
        application, chatRepo, charRepo, formalRepository, records, contexts,
        currentSessionId, currentMessages, _thinkingIntensity, runState.error,
    )
    private val answerGateway = RoundtableAnswers(
        application, appRuntime, contexts, runState.typing, _skillSourcesByMessage,
    )
    private val orchestrator = RoundtableOrchestrator(
        context = application.applicationContext,
        dbGateway = records,
        answerGateway = answerGateway,
        budgetManager = budgetManager,
        delayProvider = DefaultDelayProvider,
        minIntervalMs = 1000L
    )
    private val sequences = RoundtableSequences(
        application, database, charRepo, chatRepo, contexts, materials, sessions,
        budgetManager, orchestrator, isSemanticRoutingEnabled, runState,
    )
    private val followUps = RoundtableFollowUps(chatRepo, sessions, sequences, runState, ::launchRoundtableJob)
    private val audio = ConversationAudio(
        application, viewModelScope, chatRepo, runState.error,
    )
    override val currentPlayingMessageId = audio.currentPlayingMessageId
    override val isAudioPlaying = audio.isAudioPlaying
    override val allAudioMessages = audio.allAudioMessages

    init {
        val context = getApplication<Application>().applicationContext
        AiManager.initialize(context)

        _isAutoNextEnabled.value = prefs.getBoolean("is_auto_next_enabled", true)
        _isSemanticRoutingEnabled.value = prefs.getBoolean("is_semantic_routing_enabled", false)
        val savedSearchModeStr = prefs.getString("search_mode", SearchMode.AUTO.name)
        _searchMode.value = try {
            SearchMode.valueOf(savedSearchModeStr ?: SearchMode.AUTO.name)
        } catch (_: Exception) {
            SearchMode.AUTO
        }
        _thinkingIntensity.value = prefs.getString("thinking_intensity", "标准")
            ?.takeIf { it in setOf("极简", "标准", "深度") }
            ?: "标准"

        characters.ensureCoreCharactersExist()
    }

    /** 删除开始前终止仍可能写入会话或消息的长任务。 */
    override suspend fun prepareForLocalDataDeletion() {
        activeRoundtableJob?.cancelAndJoin()
        activeRoundtableJob = null
        runState.running.value = false
        runState.typing.value = emptySet()
        runState.retryable.value = null
        contexts.clear(resetConfirmationTime = false)
        _skillSourcesByMessage.value = emptyMap()
    }

    /**
     * Repository 已清空后清除仍由旧对话层持有的偏好，并同步当前进程状态。
     * 返回 false 表示至少一个 SharedPreferences 提交失败，调用方不得报告整体清理成功。
     */
    override fun clearLocalPreferencesAfterDataDeletion(): Boolean {
        sessions.invalidateNavigation()

        val roundtableSettingsCleared = prefs.edit().clear().commit()
        val conversationPreferencesCleared = conversationPreferences.clearAll()

        _isAutoNextEnabled.value = true
        _isSemanticRoutingEnabled.value = false
        _searchMode.value = SearchMode.AUTO
        _thinkingIntensity.value = "标准"
        sessions.clearSelection()
        runState.retryable.value = null
        runState.typing.value = emptySet()
        runState.running.value = false
        runState.error.value = null
        characters.clearDetailSkill()
        sessions.resetRoundAction()
        records.clear()
        contexts.clear(resetConfirmationTime = true)
        _skillSourcesByMessage.value = emptyMap()

        return roundtableSettingsCleared && conversationPreferencesCleared
    }

    override fun clearError() {
        runState.error.value = null
    }

    override fun ensureConversationReady() =
        sessions.ensureConversationReady()
    override fun selectSession(sessionId: Long) =
        sessions.selectSession(sessionId)
    internal fun restoreSessionSelectionAfterRoleAction(
        expectedCurrentSessionId: Long,
        restoreSessionId: Long?,
    ) =
        sessions.restoreSessionSelectionAfterRoleAction(expectedCurrentSessionId, restoreSessionId)
    override fun createNewSession(title: String) =
        sessions.createNewSession(title)
    override fun deleteSession(sessionId: Long) =
        sessions.deleteSession(sessionId)
    override fun removeSkillRoleFromCurrentSession(skillId: String) =
        sessions.removeSkillRoleFromCurrentSession(skillId)
    override fun archiveSession(sessionId: Long) =
        sessions.archiveSession(sessionId)
    override fun restoreSession(sessionId: Long) =
        sessions.restoreSession(sessionId)
    override fun generateSessionTitle(sessionId: Long, questionRunId: Long, firstQuestion: String) =
        sessions.generateSessionTitle(sessionId, questionRunId, firstQuestion)
    override fun renameSession(sessionId: Long, newTitle: String) =
        sessions.renameSession(sessionId, newTitle)
    override fun updateRoundActionState(sessionId: Long) =
        sessions.updateRoundActionState(sessionId)

    override fun addOrUpdateCharacter(character: Character) =
        characters.addOrUpdateCharacter(character)
    override fun deleteCharacter(id: String) =
        characters.deleteCharacter(id)
    override fun applyCharacterGroup(group: com.elio.jianyu.domain.CharacterGroup) =
        characters.applyCharacterGroup(group)
    override fun saveCurrentActiveAsGroup(name: String, description: String) =
        characters.saveCurrentActiveAsGroup(name, description)
    override fun deleteGroup(id: String) =
        characters.deleteGroup(id)
    override fun loadDetailSkill(character: Character) =
        characters.loadDetailSkill(character)
    override fun clearDetailSkill() =
        characters.clearDetailSkill()

    override suspend fun ensureFormalConversation(sessionId: Long) =
        records.ensureFormalConversation(sessionId)
    override suspend fun exportConversation(sessionId: Long) =
        materials.exportConversation(sessionId)
    override suspend fun loadAvailableConversationContext() =
        materials.loadAvailableConversationContext()
    override fun confirmConversationContext(selections: List<ConversationContextSelection>) =
        materials.confirmConversationContext(selections)
    override fun currentConversationContextSelections() =
        materials.currentConversationContextSelections()
    override fun addSkillKnowledgeToCurrentConversation(
        selection: SkillKnowledgeSelection,
    ) =
        materials.addSkillKnowledgeToCurrentConversation(selection)
    override fun currentActiveConversationContextSelections() =
        materials.currentActiveConversationContextSelections()
    override suspend fun saveMessageAsArtifact(messageId: Long) =
        materials.saveMessageAsArtifact(messageId)
    override suspend fun saveConversationAsArtifact(sessionId: Long) =
        materials.saveConversationAsArtifact(sessionId)
    override suspend fun attachTextMaterial(uri: String) =
        materials.attachTextMaterial(uri)

    override fun playOrSynthesizeTts(message: Message, voiceName: String) =
        audio.playOrSynthesizeTts(message, voiceName)
    override fun deleteAudio(message: Message) =
        audio.deleteAudio(message)
    override fun triggerTranscode(messageId: Long, wavPath: String) =
        audio.triggerTranscode(messageId, wavPath)

    override fun askQuestion(text: String, targetCharacterId: String?): Boolean {
        val sessionId = currentSessionId.value ?: return false
        if (text.isBlank()) return false
        if (activeRoundtableJob?.isActive == true) {
            runState.error.value = "对话回复正在生成，请稍候或先停止。"
            return false
        }
        if (!AiManager.keysForUseCase(getApplication(), AiUseCase.ROUNDTABLE_ANSWER).hasAvailableKeys()) {
            runState.error.value = "当前没有可用的 API 密钥，请稍后再试或在“我的配置”中填写密钥。"
            return false
        }
        val participantIds = currentParticipantIds.value
        val targetCharacterIds = resolveRequestedSkillRoleIds(participantIds, targetCharacterId)
        if (targetCharacterId != null && targetCharacterIds.isEmpty()) {
            runState.error.value = "点名的 Skill 角色已不在当前会话，请重新选择。"
            return false
        }
        if (targetCharacterIds.isEmpty()) {
            runState.error.value = "当前会话没有可用的 Skill 角色，请先增加一个角色。"
            return false
        }

        launchRoundtableJob {
            runState.retryable.value = null

            val userMsg = Message(
                chatId = sessionId,
                senderId = "user",
                senderName = "你",
                avatar = "👤",
                text = text
            )
            val questionRunId = records.insertMessage(userMsg)
            budgetManager.setSelectedParticipants(questionRunId, targetCharacterIds)
            sequences.runRoundtableSequence(
                sessionId = sessionId,
                questionRunId = questionRunId,
                targetCharacterIds = targetCharacterIds,
                responseMode = TranscriptBuilder.ResponseMode.INDEPENDENT,
            )

            val allMsgs = chatRepo.getMessages(sessionId)
            if (allMsgs.count { it.senderId == "user" } == 1) {
                val completedRoleIds = allMsgs.asSequence()
                    .filter {
                        it.questionMessageId == questionRunId && !it.isPending &&
                            it.answerStatus == MessageAnswerStatus.COMPLETED
                    }
                    .map { it.senderId }
                    .toSet()
                if (completedRoleIds.containsAll(targetCharacterIds)) {
                    generateSessionTitle(sessionId, questionRunId, text)
                }
            }
            updateRoundActionState(sessionId)
        }
        return true
    }

    override fun lifeAnswerModel(): AiModel? = AiManager.configuration(getApplication())
        .configuration.value.modelFor(AiUseCase.ROUNDTABLE_ANSWER).takeIf { it.provider == AiProvider.GEMINI }

    override suspend fun askLifeQuestion(question: LifeQuestion, knowledge: LifeKnowledge): Boolean {
        fun stillCurrent(): Boolean = currentSessionId.value == question.sessionId &&
            question.characterId in currentParticipantIds.value && lifeAnswerModel() == question.model
        if (activeRoundtableJob?.isActive == true) {
            runState.error.value = "对话回复正在生成，请稍候或先停止。"
            return false
        }
        if (!question.withinBudget() || !stillCurrent()) {
            runState.error.value = "本轮问题、角色或模型已变化，或片段超出限制，请重新确认。"
            return false
        }
        startupPendingCleanupJob.join()
        val character = try {
            charRepo.allCharacters.first().firstOrNull { it.id == question.characterId }
                ?.takeIf { knowledge.validate(question.excerpts) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            runState.error.value = "暂时无法复核 Life 资料，请稍后重试。"
            return false
        }
        if (character == null || !stillCurrent()) {
            runState.error.value = "所选角色或 Life 资料已变化，请重新选择片段。"
            return false
        }
        if (activeRoundtableJob?.isActive == true) return false
        launchRoundtableJob {
            runState.running.value = true
            runState.retryable.value = null
            try {
                lifeTurnRunner.send(question, character)
            } catch (cancelled: CancellationException) {
                runState.error.value = "已停止本轮生成。"
                throw cancelled
            } catch (failure: AiRequestException) {
                runState.error.value = failure.message
            } catch (_: Exception) {
                runState.error.value = "本轮使用 Life 资料的回答未完成，可重新选取片段发送。"
            } finally {
                runState.running.value = false
            }
        }
        return true
    }

    override fun cancelRoundtable() {
        val job = activeRoundtableJob?.takeIf { it.isActive } ?: return
        runState.error.value = "正在停止本轮生成…"
        job.cancel(CancellationException("User requested roundtable cancellation"))
    }

    private fun launchRoundtableJob(block: suspend () -> Unit) {
        if (activeRoundtableJob?.isActive == true) {
            runState.error.value = "对话回复正在生成，请稍候或先停止。"
            return
        }

        val snapshot = RoleAnswerOptions(
            model = AiManager.configuration(getApplication()).configuration.value.modelFor(AiUseCase.ROUNDTABLE_ANSWER),
            thinking = _thinkingIntensity.value,
            search = _searchMode.value,
            retrieval = AppPreferences.state.value.skillRetrievalMode,
        )
        val job = viewModelScope.launch(snapshot, start = CoroutineStart.LAZY) {
            startupPendingCleanupJob.join()
            block()
        }
        activeRoundtableJob = job
        job.invokeOnCompletion {
            if (activeRoundtableJob === job) activeRoundtableJob = null
        }
        job.start()
    }

    override fun triggerNextCharacterManual() = followUps.triggerNextCharacterManual()
    override fun letSkillRoleAnswerCurrent(skillId: String) = followUps.letSkillRoleAnswerCurrent(skillId)
    override fun triggerCrossDiscussion() = followUps.triggerCrossDiscussion()
    override fun retryFailedCharacters() = followUps.retryFailedCharacters()
    override fun retryCharacterAnswer(questionRunId: Long, characterId: String) =
        followUps.retryCharacterAnswer(questionRunId, characterId)
}
