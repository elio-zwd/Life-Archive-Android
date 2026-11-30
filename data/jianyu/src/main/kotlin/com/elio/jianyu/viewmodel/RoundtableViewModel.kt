package com.elio.jianyu.viewmodel
import com.elio.jianyu.storage.jianyuCacheDir
import com.elio.jianyu.storage.jianyuPreferences
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.elio.jianyu.JianyuAppRuntime
import com.elio.jianyu.storage.ownedAudioFile
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogRuntimeResult
import com.elio.jianyu.skill.role.OfficialSkillConversationRoleAdapter
import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.ChatSession
import com.elio.jianyu.domain.ArtifactMessageSourceEntity
import com.elio.jianyu.domain.ArtifactSources
import com.elio.jianyu.domain.ConfirmedArtifactEntity
import com.elio.jianyu.domain.ContextContentHasher
import com.elio.jianyu.domain.ConfirmedContextItem
import com.elio.jianyu.domain.ContextSelectionDraft
import com.elio.jianyu.domain.ContextSourceLifecycle
import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.CreateMaterialCommand
import com.elio.jianyu.data.ConversationSessionPreferences
import com.elio.jianyu.domain.JianyuRepository
import com.elio.jianyu.domain.LifeKnowledge
import com.elio.jianyu.domain.LifeDialogueTurn
import com.elio.jianyu.domain.LifeQuestion
import com.elio.jianyu.domain.Message
import com.elio.jianyu.domain.MessageAnswerStatus
import com.elio.jianyu.domain.MAX_EXECUTION_CONTEXT_CHARACTERS
import com.elio.jianyu.domain.Material
import com.elio.jianyu.domain.MaterialFilter
import com.elio.jianyu.domain.PersonalContextFilter
import com.elio.jianyu.domain.PrepareExecutionContextCommand
import com.elio.jianyu.domain.prepareAndRecordConversationContextUsage
import com.elio.jianyu.domain.RepositoryError
import com.elio.jianyu.domain.RepositoryResult
import com.elio.jianyu.data.RoundtableDatabase
import com.elio.jianyu.domain.SaveIssueCommand
import com.elio.jianyu.material.MaterialDocumentReadResult
import com.elio.jianyu.material.MaterialDocumentReader
import com.elio.jianyu.result.ArtifactType
import com.elio.jianyu.network.Content
import com.elio.jianyu.network.GenerateContentRequest
import com.elio.jianyu.network.Part
import com.elio.jianyu.network.GeminiRestTransport
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.network.AiModel
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.network.AiUseCase
import com.elio.jianyu.network.DeepSeekTransport
import com.elio.jianyu.network.GeminiInteractionsTransport
import com.elio.jianyu.network.InteractionGenerationConfig
import com.elio.jianyu.network.geminiInteractionThinkingLevel
import com.elio.jianyu.network.Tool
import com.elio.jianyu.network.CreateInteractionRequest
import com.elio.jianyu.network.outputText
import com.elio.jianyu.telemetry.PrivacySafeLogger
import com.elio.jianyu.network.keys.ApiKeyLease
import com.elio.jianyu.network.keys.ConversationKeyContext
import com.elio.jianyu.roundtable.RoundtableBudget
import com.elio.jianyu.roundtable.RequestBudgetTracker
import com.elio.jianyu.roundtable.RoundtableOrchestrator
import com.elio.jianyu.roundtable.TranscriptBuilder
import com.elio.jianyu.execution.SearchMode
import com.elio.jianyu.preferences.AppPreferences
import com.elio.jianyu.preferences.SkillRetrievalMode
import com.elio.jianyu.skill.knowledge.ConversationSkillSources
import com.elio.jianyu.skill.knowledge.PreparedSkillKnowledge
import com.elio.jianyu.skill.knowledge.conversationSkillQuery
import com.elio.jianyu.skill.knowledge.SkillKnowledgeSelection
import com.elio.jianyu.skill.knowledge.SKILL_KNOWLEDGE_CONTEXT_BUDGET_CHARACTERS
import com.elio.jianyu.roundtable.RoundtableDatabaseGateway
import com.elio.jianyu.roundtable.CharacterAnswerGateway
import com.elio.jianyu.roundtable.RoundtableBudgetManager
import com.elio.jianyu.roundtable.DefaultDelayProvider
import com.elio.jianyu.roundtable.OrchestrationResult
import com.elio.jianyu.roundtable.ConversationTimeouts
import com.elio.jianyu.roundtable.ConversationStageTimeoutException
import com.elio.jianyu.roundtable.RoleAnswer
import com.elio.jianyu.roundtable.RoleAnswerOptions
import com.elio.jianyu.roundtable.RoleConversationHistory
import com.elio.jianyu.network.recordConversationPhase
import com.elio.lifearchive.data.ai.SharedAiRuntime
import com.elio.lifearchive.domain.ai.AiRequestException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import android.widget.Toast
import com.elio.jianyu.audio.AudioPlaybackManager
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.workDataOf
import androidx.work.WorkManager
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

private const val DEFAULT_SESSION_ROLE_COUNT = 2
private val DEFAULT_SESSION_ROLE_IDS = listOf("naval_ravikant", "richard_feynman")
private const val DIALOG_ISSUE_ID_PREFIX = "dialog-session-"

internal fun resolveDefaultSessionRoleIds(availableIds: List<String>): List<String> {
    val available = availableIds.distinct()
    val preferred = DEFAULT_SESSION_ROLE_IDS.filter { it in available }
    return (preferred + available.filterNot { it in preferred })
        .take(DEFAULT_SESSION_ROLE_COUNT)
}
private const val DIALOG_STAGE_ID_PREFIX = "dialog-node-"

internal fun materialIsAvailableForConversation(
    material: Material,
    formal: FormalConversationContext,
): Boolean = material.lifecycle == ContextSourceLifecycle.ACTIVE &&
    material.issueId == formal.issueId &&
    (material.stageId == null || material.stageId == formal.stageId)

internal fun conversationBaseContextCharacters(
    messages: List<Message>,
    targetCharacters: List<Character>,
    responseMode: TranscriptBuilder.ResponseMode,
    skillPromptCharacters: Map<String, Int>,
): Int {
    return targetCharacters.maxOfOrNull { character ->
        TranscriptBuilder.build(
            messages = messages,
            currentCharacter = character,
            roundIndex = 0,
            responseMode = responseMode,
            includePriorUsers = false,
        ).length + skillPromptCharacters.getOrDefault(character.id, 0)
    }?.coerceAtLeast(0) ?: 0
}

internal fun buildRetryableCharacterIds(
    failedCharacters: List<String>,
    timedOutCharacters: List<String>
): List<String> {
    val combined = ArrayList<String>(failedCharacters.size + timedOutCharacters.size)
    for (id in failedCharacters) {
        if (id !in combined) combined.add(id)
    }
    for (id in timedOutCharacters) {
        if (id !in combined) combined.add(id)
    }
    return combined
}

internal fun remainingRetryableCharacterIds(
    initialTargetIds: List<String>,
    completedIds: Set<String>
): List<String> {
    return initialTargetIds.filter { id -> id !in completedIds }
}

/**
 * 对话运行 ViewModel，负责管理会话、消息、Skill 角色状态以及触发 API 逻辑。
 */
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
    private var sessionNavigationVersion = 0L

    private val database = appRuntime.database
    private val charRepo = com.elio.jianyu.data.CharacterRepository(database.characterDao())
    private val chatRepo = com.elio.jianyu.data.ChatRepository(database.chatDao(), application)
    private val lifeTurnDao = database.lifeKnowledgeTurnDao()
    private val lifeTurnRunner = LifeKnowledgeTurnRunner(lifeTurnDao, SharedAiRuntime.get(application))
    private val _skillSourcesByMessage = MutableStateFlow<Map<Long, ConversationSkillSources>>(emptyMap())
    override val skillSourcesByMessage = _skillSourcesByMessage.asStateFlow()
    private val groupRepo = com.elio.jianyu.data.CharacterGroupRepository(database.characterGroupDao())
    private val formalRepository: JianyuRepository? = runCatching {
        appRuntime.repository
    }.getOrNull()
    private val formalizationMutex = Mutex()
    private val formalContexts = ConcurrentHashMap<Long, FormalConversationContext>()
    private val pendingConversationContexts = ConcurrentHashMap<Long, List<ConversationContextSelection>>()
    private val activeConversationContexts = ConcurrentHashMap<Long, List<ConversationContextSelection>>()
    private val activeConversationContextSnapshotIds = ConcurrentHashMap<Long, String>()
    private val explicitlyConfirmedConversationContextSessions = ConcurrentHashMap.newKeySet<Long>()
    private var lastConversationContextConfirmationAt = 0L
    private val startupPendingCleanupJob: Job = viewModelScope.launch(Dispatchers.IO) {
        try {
            chatRepo.markPendingInterrupted()
            lifeTurnDao.markInterrupted()
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Startup pending-message cleanup failed", error)
        }
    }

    override val allCharacters: StateFlow<List<Character>> = charRepo.allCharacters
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    override val allGroups: StateFlow<List<com.elio.jianyu.domain.CharacterGroup>> = groupRepo.allGroups
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentDetailSkillContent = MutableStateFlow<String?>(null)
    override val currentDetailSkillContent: StateFlow<String?> = _currentDetailSkillContent.asStateFlow()

    override val allSessions: StateFlow<List<ChatSession>> = chatRepo.allSessions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentSessionId = MutableStateFlow<Long?>(null)
    override val currentSessionId: StateFlow<Long?> = _currentSessionId.asStateFlow()

    private val _currentSession = MutableStateFlow<ChatSession?>(null)
    override val currentSession: StateFlow<ChatSession?> = _currentSession.asStateFlow()

    private val _currentParticipantIds = MutableStateFlow<List<String>>(emptyList())
    override val currentParticipantIds: StateFlow<List<String>> = _currentParticipantIds.asStateFlow()

    private val _archivedSessionIds = MutableStateFlow(conversationPreferences.getArchivedSessionIds())
    override val archivedSessionIds: StateFlow<Set<Long>> = _archivedSessionIds.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val currentMessages: StateFlow<List<Message>> = _currentSessionId
        .flatMapLatest { id ->
            if (id != null) {
                chatRepo.getMessagesFlow(id)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val currentLifeTurns: StateFlow<List<LifeDialogueTurn>> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else lifeTurnDao.observe(id).map { rows -> rows.map { it.toDialogueTurn() } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isRoundtableRunning = MutableStateFlow(false)
    override val isRoundtableRunning: StateFlow<Boolean> = _isRoundtableRunning.asStateFlow()

    private val _retryableRoundtableState = MutableStateFlow<RetryableRoundtableState?>(null)
    override val retryableRoundtableState: StateFlow<RetryableRoundtableState?> = _retryableRoundtableState.asStateFlow()

    override fun dismissRetryableState() {
        _retryableRoundtableState.value = null
    }

    private val _typingCharacterIds = MutableStateFlow<Set<String>>(emptySet())
    override val typingCharacterIds: StateFlow<Set<String>> = _typingCharacterIds.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    override val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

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

    /** 删除开始前终止仍可能写入会话或消息的长任务。 */
    override suspend fun prepareForLocalDataDeletion() {
        activeRoundtableJob?.cancelAndJoin()
        activeRoundtableJob = null
        _isRoundtableRunning.value = false
        _typingCharacterIds.value = emptySet()
        _retryableRoundtableState.value = null
        pendingConversationContexts.clear()
        activeConversationContexts.clear()
        activeConversationContextSnapshotIds.clear()
        _skillSourcesByMessage.value = emptyMap()
        explicitlyConfirmedConversationContextSessions.clear()
    }

    /**
     * Repository 已清空后清除仍由旧对话层持有的偏好，并同步当前进程状态。
     * 返回 false 表示至少一个 SharedPreferences 提交失败，调用方不得报告整体清理成功。
     */
    override fun clearLocalPreferencesAfterDataDeletion(): Boolean {
        sessionNavigationVersion += 1

        val roundtableSettingsCleared = prefs.edit().clear().commit()
        val conversationPreferencesCleared = conversationPreferences.clearAll()

        _isAutoNextEnabled.value = true
        _isSemanticRoutingEnabled.value = false
        _searchMode.value = SearchMode.AUTO
        _thinkingIntensity.value = "标准"
        _archivedSessionIds.value = emptySet()
        _currentSessionId.value = null
        _currentSession.value = null
        _currentParticipantIds.value = emptyList()
        _retryableRoundtableState.value = null
        _typingCharacterIds.value = emptySet()
        _isRoundtableRunning.value = false
        _errorMessage.value = null
        _currentDetailSkillContent.value = null
        _roundActionState.value = RoundActionState.CONTINUE_ROUND
        formalContexts.clear()
        pendingConversationContexts.clear()
        activeConversationContexts.clear()
        activeConversationContextSnapshotIds.clear()
        _skillSourcesByMessage.value = emptyMap()
        explicitlyConfirmedConversationContextSessions.clear()
        lastConversationContextConfirmationAt = 0L

        return roundtableSettingsCleared && conversationPreferencesCleared
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val aiKeySummaries = AiManager.configuration(application).configuration
        .flatMapLatest { configuration ->
            AiManager.keys(application, configuration.modelFor(AiUseCase.ROUNDTABLE_ANSWER).provider).summaries
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val budgetManager = RoundtableBudgetManager()

    private val dbGateway = object : RoundtableDatabaseGateway {
        override suspend fun getMessages(sessionId: Long): List<Message> = chatRepo.getMessages(sessionId)
        override suspend fun insertMessage(message: Message): Long {
            val formal = ensureFormalConversation(message.chatId)
            val contextualMessage = if (message.senderId == "user") message else message.copy(
                conversationContextSnapshotIds = activeConversationContextSnapshotIds[message.chatId],
            )
            return chatRepo.insertMessage(
                if (formal == null) contextualMessage else contextualMessage.copy(
                    issueId = formal.issueId,
                    stageId = formal.stageId,
                )
            )
        }
        override suspend fun deleteMessageById(id: Long) = chatRepo.deleteMessageById(id)
        override suspend fun updatePendingMessageText(id: Long, text: String) {
            chatRepo.updatePendingMessageText(id, text)
        }
        override suspend fun completePendingMessage(id: Long, text: String, answerStatus: String) {
            chatRepo.completePendingMessage(id, text, answerStatus)
        }
        override suspend fun removePendingMessages(sessionId: Long) = chatRepo.removePendingMessages(sessionId)
        override suspend fun getCharacters(): List<Character> = charRepo.allCharacters.first()
    }

    /**
     * 首页旧聊天与正式议题共用同一消息表；首次使用或迁移时建立稳定的兼容议题和对话节点。
     * 该操作是幂等的，且不会把上一角色的回答拼接为下一角色的默认上下文。
     */
    override suspend fun ensureFormalConversation(sessionId: Long): FormalConversationContext? {
        formalContexts[sessionId]?.let { return it }
        val repository = formalRepository ?: return null
        return formalizationMutex.withLock {
            formalContexts[sessionId]?.let { return@withLock it }
            val session = chatRepo.getSessionById(sessionId) ?: return@withLock null
            val now = System.currentTimeMillis()
            val context = FormalConversationContext(
                issueId = "$DIALOG_ISSUE_ID_PREFIX$sessionId",
                stageId = "$DIALOG_STAGE_ID_PREFIX$sessionId",
            )
            val result = repository.saveIssue(
                    SaveIssueCommand(
                        issueId = context.issueId,
                        title = session.title.ifBlank { "对话" },
                        initialStageId = context.stageId,
                        initialStageTitle = "对话节点",
                        initialObjective = session.title.ifBlank { "持续对话" },
                        createdAt = session.createdAt.takeIf { it > 0L } ?: now,
                        legacyChatSessionId = sessionId,
                    )
                )
            when (result) {
                is RepositoryResult.Success -> {
                    chatRepo.backfillDomainContext(sessionId, context.issueId, context.stageId)
                    formalContexts[sessionId] = context
                    context
                }
                is RepositoryResult.Failure -> {
                    if (result.error is RepositoryError.IdempotencyConflict) {
                        val recovered = repository.recoverIssue(context.issueId)
                        if (recovered is RepositoryResult.Success &&
                            recovered.value.core.issue.legacyChatSessionId == sessionId
                        ) {
                            chatRepo.backfillDomainContext(sessionId, context.issueId, context.stageId)
                            formalContexts[sessionId] = context
                            return@withLock context
                        }
                    }
                    PrivacySafeLogger.w(
                        "RoundtableViewModel",
                        "Formal conversation setup skipped: ${result.error}"
                    )
                    null
                }
            }
        }
    }

    private val answerGateway = object : CharacterAnswerGateway {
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
    }

    private val orchestrator = RoundtableOrchestrator(
        context = application.applicationContext,
        dbGateway = dbGateway,
        answerGateway = answerGateway,
        budgetManager = budgetManager,
        delayProvider = DefaultDelayProvider,
        minIntervalMs = 1000L
    )

    private val _roundActionState = MutableStateFlow(RoundActionState.CONTINUE_ROUND)
    override val roundActionState: StateFlow<RoundActionState> = _roundActionState.asStateFlow()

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

        ensureCoreCharactersExist()
    }

    private fun ensureCoreCharactersExist() {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>().applicationContext
            val skillConfigs = com.elio.jianyu.skill.SkillLoader.loadSkillsConfig(context)
            if (skillConfigs.isEmpty()) {
                PrivacySafeLogger.e("RoundtableViewModel", "No valid skill configuration found")
                return@launch
            }

            val catalogRuntime = runCatching {
                appRuntime.officialSkillCatalogRuntimeResult
            }.getOrNull() as? OfficialSkillCatalogRuntimeResult.Success
            val officialAdapter = OfficialSkillConversationRoleAdapter(context, charRepo)

            for (config in skillConfigs) {
                val vectorStr = config.descriptionVector.joinToString(",")
                val officialDefinition = catalogRuntime?.runtime?.catalog?.findById(config.id)
                    ?.takeIf { it.availability.executable }
                if (officialDefinition != null) {
                    val compatible = officialAdapter.ensureCompatibleCharacter(officialDefinition)
                    if (compatible != null) {
                        if (
                            compatible.skillDescriptionVector.isBlank() &&
                            vectorStr.isNotBlank()
                        ) {
                            charRepo.insert(
                                compatible.copy(skillDescriptionVector = vectorStr),
                            )
                        }
                        continue
                    }
                }

                val existing = charRepo.getCharacterById(config.id)
                val prompt = com.elio.jianyu.skill.SkillLoader.loadSkill(context, config.skillAssetPath)
                val character = Character(
                    id = config.id,
                    name = config.name,
                    avatar = config.avatar,
                    tagline = config.tagline,
                    systemPrompt = prompt,
                    skillAssetPath = config.skillAssetPath,
                    order = config.order,
                    isActive = config.isActive,
                    skillDescriptionVector = vectorStr
                )

                if (existing == null) {
                    charRepo.insert(character)
                } else {
                    charRepo.insert(
                        existing.copy(
                            name = config.name,
                            avatar = config.avatar,
                            tagline = config.tagline,
                            skillAssetPath = config.skillAssetPath,
                            systemPrompt = prompt,
                            order = config.order,
                            skillDescriptionVector = vectorStr
                        )
                    )
                }
            }

            val extraIds = listOf(
                "industry_analyst",
                "ai_visionary",
                "career_coach",
                "silver_spoon",
                "academic_dean",
                "freelance_nomad"
            )
            for (extraId in extraIds) charRepo.deleteById(extraId)
        }
    }

    override fun clearError() {
        _errorMessage.value = null
    }

    override fun ensureConversationReady() {
        if (_currentSessionId.value != null) return
        val navigationVersion = sessionNavigationVersion
        viewModelScope.launch {
            val firstSession = chatRepo.allSessions.first()
                .firstOrNull { it.id !in _archivedSessionIds.value }
            if (
                _currentSessionId.value != null ||
                navigationVersion != sessionNavigationVersion
            ) {
                return@launch
            }
            if (firstSession != null) {
                selectSession(firstSession.id)
            } else {
                createNewSession("新建对话")
            }
        }
    }

    override fun selectSession(sessionId: Long) {
        val navigationVersion = ++sessionNavigationVersion
        _currentSessionId.value = sessionId
        _currentSession.value = null
        _currentParticipantIds.value = emptyList()
        viewModelScope.launch {
            val session = chatRepo.getSessionById(sessionId)
            val participantIds = loadParticipantIds(sessionId)
            if (!isCurrentSessionNavigation(navigationVersion, sessionId)) return@launch
            _currentSession.value = session
            _currentParticipantIds.value = participantIds
            updateRoundActionState(sessionId)
        }
    }

    /**
     * 角色使用动作失败时只恢复它自己仍占用的会话选择；如果用户已经切换到其他会话，
     * 不允许较旧动作覆盖新的导航状态。
     */
    internal fun restoreSessionSelectionAfterRoleAction(
        expectedCurrentSessionId: Long,
        restoreSessionId: Long?,
    ) {
        if (_currentSessionId.value != expectedCurrentSessionId) return
        if (restoreSessionId == null) {
            sessionNavigationVersion += 1
            _currentSessionId.value = null
            _currentSession.value = null
            _currentParticipantIds.value = emptyList()
        } else {
            selectSession(restoreSessionId)
        }
    }

    override fun createNewSession(title: String) {
        val navigationVersion = ++sessionNavigationVersion
        viewModelScope.launch {
            val id = chatRepo.createSession(title)
            if (navigationVersion != sessionNavigationVersion) return@launch
            _currentSessionId.value = id
            _currentSession.value = null
            _currentParticipantIds.value = emptyList()
            val session = chatRepo.getSessionById(id)
            val participantIds = loadParticipantIds(id)
            if (!isCurrentSessionNavigation(navigationVersion, id)) return@launch
            _currentSession.value = session
            _currentParticipantIds.value = participantIds
        }
    }

    override fun deleteSession(sessionId: Long) {
        viewModelScope.launch {
            val messages = chatRepo.getMessages(sessionId)
            val userMsgIds = messages.filter { it.senderId == "user" }.map { it.id }
            userMsgIds.forEach { budgetManager.clearQuestion(it) }

            chatRepo.deleteSession(sessionId)
            pendingConversationContexts.remove(sessionId)
            activeConversationContexts.remove(sessionId)
            activeConversationContextSnapshotIds.remove(sessionId)
            explicitlyConfirmedConversationContextSessions.remove(sessionId)
            formalContexts.remove(sessionId)
            _archivedSessionIds.value = conversationPreferences.clearSession(sessionId)
            if (_retryableRoundtableState.value?.sessionId == sessionId) {
                _retryableRoundtableState.value = null
            }
            if (_currentSessionId.value == sessionId) {
                sessionNavigationVersion += 1
                _currentSessionId.value = null
                _currentSession.value = null
                _currentParticipantIds.value = emptyList()
                val nextSession = chatRepo.allSessions.first()
                    .firstOrNull { it.id !in _archivedSessionIds.value }
                if (nextSession != null) {
                    selectSession(nextSession.id)
                } else {
                    createNewSession("新建对话")
                }
            }
        }
    }

    override fun removeSkillRoleFromCurrentSession(skillId: String) {
        val sessionId = _currentSessionId.value ?: return
        val current = _currentParticipantIds.value
        if (skillId !in current) return
        if (current.size == 1) {
            _errorMessage.value = "会话至少需要保留一个 Skill 角色。"
            return
        }
        val updated = current.filterNot { it == skillId }
        conversationPreferences.setParticipantIds(sessionId, updated)
        _currentParticipantIds.value = updated
    }

    override fun archiveSession(sessionId: Long) {
        _archivedSessionIds.value = conversationPreferences.setArchived(sessionId, archived = true)
        if (_currentSessionId.value == sessionId) {
            sessionNavigationVersion += 1
            _currentSessionId.value = null
            _currentSession.value = null
            _currentParticipantIds.value = emptyList()
            ensureConversationReady()
        }
    }

    override fun restoreSession(sessionId: Long) {
        _archivedSessionIds.value = conversationPreferences.setArchived(sessionId, archived = false)
        selectSession(sessionId)
    }

    private suspend fun loadParticipantIds(sessionId: Long): List<String> {
        val immediatelyAvailable = charRepo.allCharacters.first()
        val initiallyAvailableIds = if (immediatelyAvailable.isNotEmpty()) {
            immediatelyAvailable.map(Character::id)
        } else {
            withTimeoutOrNull(5_000L) {
                charRepo.allCharacters
                    .first(List<Character>::isNotEmpty)
                    .map(Character::id)
            }.orEmpty()
        }
        val initialDefaults = resolveDefaultSessionRoleIds(initiallyAvailableIds)
        val stored = conversationPreferences.getParticipantIds(sessionId, initialDefaults)
            .distinct()
            .take(15)

        //  Room  Character  participant Official Catalog
        // Character
        ensureOfficialParticipantCharacters(stored)

        val availableIds = charRepo.allCharacters.first().map(Character::id)
        val defaults = resolveDefaultSessionRoleIds(availableIds)
        val resolved = stored.filter { it in availableIds }.ifEmpty { defaults }
        conversationPreferences.setParticipantIds(sessionId, resolved)
        return resolved
    }

    private suspend fun ensureOfficialParticipantCharacters(participantIds: List<String>) {
        if (participantIds.isEmpty()) return
        val application = getApplication<Application>()
        val runtime = runCatching { appRuntime }.getOrNull() ?: return
        val catalogRuntime = runtime.officialSkillCatalogRuntimeResult
            as? OfficialSkillCatalogRuntimeResult.Success
            ?: return
        val adapter = OfficialSkillConversationRoleAdapter(application, charRepo)

        participantIds.distinct().forEach { skillId ->
            val definition = catalogRuntime.runtime.catalog.findById(skillId)
                ?.takeIf { it.availability.executable }
                ?: return@forEach
            // 覆盖安装后的 legacy Character 也必须刷新正式 Role Core 路径；
            // 不能仅因为行已存在就继续沿用历史 assets 路径。
            adapter.ensureCompatibleCharacter(definition)
        }
    }

    override fun addOrUpdateCharacter(character: Character) {
        viewModelScope.launch { charRepo.insert(character) }
    }

    override fun deleteCharacter(id: String) {
        viewModelScope.launch { charRepo.deleteById(id) }
    }

    override fun askQuestion(text: String, targetCharacterId: String?): Boolean {
        val sessionId = _currentSessionId.value ?: return false
        if (text.isBlank()) return false
        if (activeRoundtableJob?.isActive == true) {
            _errorMessage.value = "对话回复正在生成，请稍候或先停止。"
            return false
        }
        if (!AiManager.keysForUseCase(getApplication(), AiUseCase.ROUNDTABLE_ANSWER).hasAvailableKeys()) {
            _errorMessage.value = "当前没有可用的 API 密钥，请稍后再试或在“我的配置”中填写密钥。"
            return false
        }
        val participantIds = _currentParticipantIds.value
        val targetCharacterIds = resolveRequestedSkillRoleIds(participantIds, targetCharacterId)
        if (targetCharacterId != null && targetCharacterIds.isEmpty()) {
            _errorMessage.value = "点名的 Skill 角色已不在当前会话，请重新选择。"
            return false
        }
        if (targetCharacterIds.isEmpty()) {
            _errorMessage.value = "当前会话没有可用的 Skill 角色，请先增加一个角色。"
            return false
        }

        launchRoundtableJob {
            _retryableRoundtableState.value = null

            val userMsg = Message(
                chatId = sessionId,
                senderId = "user",
                senderName = "你",
                avatar = "👤",
                text = text
            )
            val questionRunId = dbGateway.insertMessage(userMsg)
            budgetManager.setSelectedParticipants(questionRunId, targetCharacterIds)
            runRoundtableSequence(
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
        fun stillCurrent(): Boolean = _currentSessionId.value == question.sessionId &&
            question.characterId in _currentParticipantIds.value && lifeAnswerModel() == question.model
        if (activeRoundtableJob?.isActive == true) {
            _errorMessage.value = "对话回复正在生成，请稍候或先停止。"
            return false
        }
        if (!question.withinBudget() || !stillCurrent()) {
            _errorMessage.value = "本轮问题、角色或模型已变化，或片段超出限制，请重新确认。"
            return false
        }
        startupPendingCleanupJob.join()
        val character = try {
            charRepo.allCharacters.first().firstOrNull { it.id == question.characterId }
                ?.takeIf { knowledge.validate(question.excerpts) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _errorMessage.value = "暂时无法复核 Life 资料，请稍后重试。"
            return false
        }
        if (character == null || !stillCurrent()) {
            _errorMessage.value = "所选角色或 Life 资料已变化，请重新选择片段。"
            return false
        }
        if (activeRoundtableJob?.isActive == true) return false
        launchRoundtableJob {
            _isRoundtableRunning.value = true
            _retryableRoundtableState.value = null
            try {
                lifeTurnRunner.send(question, character)
            } catch (cancelled: CancellationException) {
                _errorMessage.value = "已停止本轮生成。"
                throw cancelled
            } catch (failure: AiRequestException) {
                _errorMessage.value = failure.message
            } catch (_: Exception) {
                _errorMessage.value = "本轮使用 Life 资料的回答未完成，可重新选取片段发送。"
            } finally {
                _isRoundtableRunning.value = false
            }
        }
        return true
    }

    override fun generateSessionTitle(sessionId: Long, questionRunId: Long, firstQuestion: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>().applicationContext
            val tracker = budgetManager.getTracker(questionRunId)

            val prompt = """
                你是一个对话标题提炼助手。
                请针对用户提问，提炼出一个简短、吸引人且能概括核心内容的对话标题。
                要求：
                1. 长度不超过 15 个字。
                2. 不要包含任何标点符号、引号或前缀。
                3. 直接输出标题内容，不要有多余解释。

                用户提问：$firstQuestion
            """.trimIndent()

            try {
                val model = AiManager.configuration(context).configuration.value
                    .modelFor(AiUseCase.SESSION_TITLE)
                val plan = AiManager.keys(context, model.provider).createAttemptPlan(sessionId)
                val reply = when (model.provider) {
                    AiProvider.GEMINI -> {
                        val response = GeminiRestTransport.generateContent(
                            context = context,
                            model = model.modelId,
                            request = GenerateContentRequest(
                                contents = listOf(Content(parts = listOf(Part(text = prompt))))
                            ),
                            sessionId = sessionId,
                            attemptPlan = plan,
                            tracker = tracker,
                            operationName = "GenerateTitle",
                            isRequired = false,
                            reserveForRequired = 0,
                        )
                        response.candidates.firstOrNull()?.content?.parts?.firstOrNull()?.text?.trim()
                    }
                    AiProvider.DEEPSEEK -> DeepSeekTransport.createChatCompletion(
                        context = context,
                        sessionId = sessionId,
                        attemptPlan = plan,
                        model = model,
                        systemInstruction = "你是一个对话标题提炼助手。只输出不超过 15 个字的标题，不要解释。",
                        userContent = firstQuestion,
                        maxOutputTokens = 40,
                        operationName = "GenerateTitle",
                        tracker = tracker,
                    ).choices.firstOrNull()?.message?.content?.trim()
                }
                if (!reply.isNullOrBlank()) {
                    val cleanTitle = reply.replace("\"", "").replace("'", "").trim()
                    chatRepo.updateSessionTitle(sessionId, cleanTitle)
                    chatRepo.getSessionById(sessionId)?.let { session ->
                        if (_currentSessionId.value == sessionId) {
                            _currentSession.value = session
                        }
                    }
                }
            } catch (error: Exception) {
                PrivacySafeLogger.e("RoundtableViewModel", "Title generation failed", error)
            }
        }
    }

    override fun renameSession(sessionId: Long, newTitle: String) {
        viewModelScope.launch(Dispatchers.IO) {
            chatRepo.updateSessionTitle(sessionId, newTitle)
            chatRepo.getSessionById(sessionId)?.let { session ->
                if (_currentSessionId.value == sessionId) {
                    _currentSession.value = session
                }
            }
        }
    }

    override suspend fun exportConversation(sessionId: Long): String = withContext(Dispatchers.IO) {
        val session = chatRepo.getSessionById(sessionId) ?: return@withContext ""
        val messages = chatRepo.getMessages(sessionId).filter { !it.isPending }
        if (messages.isEmpty()) return@withContext ""

        val sb = java.lang.StringBuilder()
        sb.append("# ${session.title}\n")
        val dateStr = android.text.format.DateFormat.format("yyyy-MM-dd HH:mm:ss", session.createdAt).toString()
        sb.append("**时间**：$dateStr\n\n")

        for (msg in messages) {
            if (msg.senderId == "user") {
                sb.append("## 👤 用户\n")
                sb.append("> ${msg.text}\n\n")
            } else {
                sb.append("### ${msg.avatar} ${msg.senderName}\n")
                sb.append("${msg.text}\n\n")
            }
        }
        sb.toString()
    }

    /** 读取当前 formal 会话可选资料与全局个人背景；跨会话资料不进入候选。 */
    override suspend fun loadAvailableConversationContext(): Pair<
        List<com.elio.jianyu.domain.Material>,
        List<com.elio.jianyu.domain.PersonalContext>
    > = withContext(Dispatchers.IO) {
        val repository = formalRepository
            ?: return@withContext emptyList<com.elio.jianyu.domain.Material>() to emptyList()
        val sessionId = _currentSessionId.value
            ?: return@withContext emptyList<com.elio.jianyu.domain.Material>() to emptyList()
        val formal = ensureFormalConversation(sessionId)
            ?: return@withContext emptyList<com.elio.jianyu.domain.Material>() to emptyList()
        val materials = (
            repository.listMaterials(
                MaterialFilter(
                    issueId = formal.issueId,
                    lifecycles = setOf(ContextSourceLifecycle.ACTIVE),
                ),
            ) as? RepositoryResult.Success
            )?.value.orEmpty()
            .filter { materialIsAvailableForConversation(it, formal) }
        val personal = (
            repository.listPersonalContexts(
                PersonalContextFilter(lifecycles = setOf(ContextSourceLifecycle.ACTIVE)),
            ) as? RepositoryResult.Success
            )?.value.orEmpty()
        materials to personal
    }

    /**
     * 只保存下一次请求的确认草稿；真正消费发生在 Repository 验证与 usage 原子落地成功之后。
     * 任一条无联网授权/敏感确认/来源版本信息时整体拒绝，不能静默丢项继续。
     */
    override fun confirmConversationContext(selections: List<ConversationContextSelection>): Boolean {
        val sessionId = _currentSessionId.value ?: return false
        if (selections.isEmpty()) {
            pendingConversationContexts.remove(sessionId)
            explicitlyConfirmedConversationContextSessions.add(sessionId)
            return true
        }
        val valid = selections.all { selection ->
            selection.content.isNotBlank() &&
                selection.expectedSourceHash.isNotBlank() &&
                (
                    selection.sourceType == ContextSourceType.SKILL_KNOWLEDGE ||
                        selection.expectedSourceUpdatedAt > 0L
                    ) &&
                selection.networkAllowed &&
                (!selection.sensitive || selection.sensitiveConfirmed)
        } &&
            selections.all { it.confirmationOrder >= 0 } &&
            selections.map { it.confirmationOrder }.distinct().size == selections.size &&
            selections.map { it.sourceType to it.sourceId }.distinct().size == selections.size
        if (!valid) {
            _errorMessage.value = "参考内容确认不完整，请检查正文和敏感内容确认。"
            return false
        }
        val now = System.currentTimeMillis().coerceAtLeast(1L)
        val confirmedAt = maxOf(now, lastConversationContextConfirmationAt + 1L)
        lastConversationContextConfirmationAt = confirmedAt
        pendingConversationContexts[sessionId] = selections.map { it.copy(confirmedAt = confirmedAt) }
        explicitlyConfirmedConversationContextSessions.add(sessionId)
        return true
    }

    override fun currentConversationContextSelections(): List<ConversationContextSelection> =
        _currentSessionId.value?.let(pendingConversationContexts::get).orEmpty()

    override fun addSkillKnowledgeToCurrentConversation(
        selection: SkillKnowledgeSelection,
    ): Boolean {
        val sessionId = _currentSessionId.value ?: return false
        if (
            selection.skillId.isBlank() ||
            selection.documentId.isBlank() ||
            selection.title.isBlank() ||
            selection.relativePath.isBlank() ||
            selection.content.isBlank() ||
            selection.contentHash != ContextContentHasher.hash(selection.content)
        ) {
            return false
        }
        val existing = pendingConversationContexts[sessionId].orEmpty()
            .filterNot {
                it.sourceType == ContextSourceType.SKILL_KNOWLEDGE &&
                    it.sourceId == selection.documentId
            }
        val order = (existing.maxOfOrNull { it.confirmationOrder } ?: -1) + 1
        return confirmConversationContext(
            existing + ConversationContextSelection(
                sourceType = ContextSourceType.SKILL_KNOWLEDGE,
                sourceId = selection.documentId,
                title = selection.title,
                content = selection.content,
                sourceKind = selection.skillId,
                sourceLocator = selection.relativePath,
                expectedSourceHash = selection.contentHash,
                expectedSourceUpdatedAt = 0L,
                confirmationOrder = order,
                networkAllowed = true,
                sensitive = false,
                sensitiveConfirmed = false,
            ),
        )
    }

    override fun currentActiveConversationContextSelections(): List<ConversationContextSelection> =
        _currentSessionId.value?.let(activeConversationContexts::get).orEmpty()

    private suspend fun preparePendingConversationContext(
        sessionId: Long,
        questionRunId: Long,
        targetCharacterIds: List<String>,
        responseMode: TranscriptBuilder.ResponseMode,
    ): RepositoryResult<List<ConversationContextSelection>> {
        val explicitlyConfirmed = sessionId in explicitlyConfirmedConversationContextSessions
        val captured = pendingConversationContexts[sessionId].orEmpty()
        if (captured.isEmpty()) {
            activeConversationContextSnapshotIds[sessionId] = "[]"
            if (explicitlyConfirmed) {
                explicitlyConfirmedConversationContextSessions.remove(sessionId)
            }
            return RepositoryResult.Success(emptyList())
        }

        val repository = formalRepository ?: return RepositoryResult.Failure(
            RepositoryError.CompatibilityFailure(
                "prepare_conversation_context_usage",
                "repository_unavailable",
            ),
        )
        val formal = ensureFormalConversation(sessionId) ?: return RepositoryResult.Failure(
            RepositoryError.CompatibilityFailure(
                "prepare_conversation_context_usage",
                "formal_conversation_unavailable",
            ),
        )
        val messages = chatRepo.getMessages(sessionId)
        val charactersById = charRepo.allCharacters.first().associateBy(Character::id)
        val targetCharacters = targetCharacterIds.mapNotNull(charactersById::get)
        val appContext = getApplication<Application>().applicationContext
        val thinking = currentCoroutineContext()[RoleAnswerOptions]?.thinking ?: _thinkingIntensity.value
        val thinkingDirectiveLength = thinkingIntensityDirective(thinking).length
        val skillPromptCharacters = targetCharacters.associate { character ->
            character.id to (
                com.elio.jianyu.skill.SkillLoader
                    .loadSkill(appContext, character.skillAssetPath)
                    .length + thinkingDirectiveLength
                )
        }
        val confirmationAt = captured.maxOf { it.confirmedAt }
        val preparedAt = maxOf(System.currentTimeMillis(), confirmationAt).coerceAtLeast(1L)
        val items = captured.map { selection ->
            ConfirmedContextItem(
                sourceType = selection.sourceType,
                sourceId = selection.sourceId,
                title = selection.title,
                sourceKind = selection.sourceKind,
                sourceLocator = selection.sourceLocator,
                content = selection.content,
                contentHash = ContextContentHasher.hash(selection.content),
                expectedSourceHash = selection.expectedSourceHash,
                expectedSourceUpdatedAt = selection.expectedSourceUpdatedAt,
                confirmationOrder = selection.confirmationOrder,
                userConfirmedAt = selection.confirmedAt,
                networkAllowed = selection.networkAllowed,
                sensitive = selection.sensitive,
                sensitiveConfirmed = selection.sensitiveConfirmed,
            )
        }
        val scopeId = "dialog-question-" + questionRunId + "-confirmation-" + confirmationAt
        val result = repository.prepareAndRecordConversationContextUsage(
            command = PrepareExecutionContextCommand(
                draft = ContextSelectionDraft(
                    issueId = formal.issueId,
                    stageId = formal.stageId,
                    runId = scopeId + "-validation",
                    baseContextCharacters = conversationBaseContextCharacters(
                        messages = messages,
                        targetCharacters = targetCharacters,
                        responseMode = responseMode,
                        skillPromptCharacters = skillPromptCharacters,
                    ),
                    items = items,
                    confirmed = true,
                ),
                preparedAt = preparedAt,
            ),
            usageScopeId = scopeId,
        )
        return when (result) {
            is RepositoryResult.Failure -> result
            is RepositoryResult.Success -> {
                val originalBySource = captured.associateBy { it.sourceType to it.sourceId }
                val validated = result.value.preparation.items.map { item ->
                    val original = requireNotNull(originalBySource[item.sourceType to item.sourceId])
                    original.copy(
                        title = item.title,
                        content = item.content,
                        sensitive = item.sensitive,
                    )
                }
                activeConversationContextSnapshotIds[sessionId] = Json.encodeToString(
                    validated.map { item ->
                        val kind = when (item.sourceType) {
                            ContextSourceType.MATERIAL -> "material"
                            ContextSourceType.PERSONAL_CONTEXT -> "personal"
                            ContextSourceType.SKILL_KNOWLEDGE -> "skill-knowledge"
                        }
                        "$scopeId:$kind:${item.sourceId}"
                    },
                )
                pendingConversationContexts.remove(sessionId, captured)
                explicitlyConfirmedConversationContextSessions.remove(sessionId)
                RepositoryResult.Success(validated, idempotent = result.idempotent)
            }
        }
    }

    private fun conversationContextFailureMessage(error: RepositoryError): String = when (error) {
        is RepositoryError.ConstraintViolation -> when (error.constraintCode) {
            "source_stale" -> "所选资料或个人背景已更新，请重新打开参考内容并再次确认。"
            "source_disabled",
            "source_archived",
            "source_deleted",
            "source_purged",
            "source_not_found" -> "所选资料或个人背景当前不可用，请重新选择。"
            "context_too_large" -> "本次参考内容过长，请缩短摘录或减少选择后再试。"
            "network_not_allowed" -> "参考内容的本次发送设置异常，请重新选择后再试。"
            "sensitive_confirmation_required" -> "敏感内容需要本次再次确认后才能发送。"
            "content_empty",
            "content_hash_mismatch",
            "duplicate_source" -> "参考内容已变化或存在重复，请重新检查并确认。"
            else -> "参考内容暂时无法用于本次请求，请重新确认后再试。"
        }
        is RepositoryError.InvalidState -> "当前会话状态不允许使用所选参考内容，请刷新后重试。"
        is RepositoryError.NotFound -> "当前会话或参考内容已经不存在，请刷新后重试。"
        is RepositoryError.CompatibilityFailure -> "当前版本暂时无法安全准备参考内容，请稍后重试。"
        is RepositoryError.StorageFailure -> "本地参考内容暂时无法保存使用记录，请稍后重试。"
        is RepositoryError.AlreadyExists,
        is RepositoryError.IdempotencyConflict ->
            "本次参考内容确认与已有记录冲突，请重新确认后再试。"
    }

    override suspend fun saveMessageAsArtifact(messageId: Long): RepositoryResult<ConfirmedArtifactEntity> =
        withContext(Dispatchers.IO) {
            val message = currentMessages.value.firstOrNull { it.id == messageId }
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.NotFound("message", messageId.toString())
                )
            if (message.isPending || message.text.isBlank()) {
                return@withContext RepositoryResult.Failure(
                    RepositoryError.InvalidState("confirm_artifact", "message_not_completed")
                )
            }
            val formal = ensureFormalConversation(message.chatId)
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.CompatibilityFailure("confirm_artifact", "formal_conversation_unavailable")
                )
            val confirmedAt = message.timestamp.coerceAtLeast(1L)
            val artifact = ConfirmedArtifactEntity(
                id = "artifact-dialog-message-$messageId",
                issueId = formal.issueId,
                stageId = formal.stageId,
                title = "${message.senderName}：${message.text.lineSequence().firstOrNull().orEmpty().take(40)}",
                content = message.text,
                artifactType = ArtifactType.KNOWLEDGE_NOTE.storageValue,
                contentFormat = "markdown",
                confirmedAt = confirmedAt,
                createdAt = confirmedAt,
                updatedAt = confirmedAt,
            )
            formalRepository?.confirmArtifact(
                com.elio.jianyu.domain.ConfirmArtifactCommand(
                    artifact = artifact,
                    sources = ArtifactSources(
                        messages = listOf(
                            ArtifactMessageSourceEntity(
                                artifactId = artifact.id,
                                issueId = formal.issueId,
                                messageId = message.id,
                                createdAt = confirmedAt,
                            )
                        )
                    ),
                )
            ) ?: RepositoryResult.Failure(
                RepositoryError.CompatibilityFailure("confirm_artifact", "repository_unavailable")
            )
        }

    override suspend fun saveConversationAsArtifact(sessionId: Long): RepositoryResult<ConfirmedArtifactEntity> =
        withContext(Dispatchers.IO) {
            val markdown = exportConversation(sessionId)
            val messages = chatRepo.getMessages(sessionId).filter { !it.isPending && it.text.isNotBlank() }
            if (markdown.isBlank() || messages.isEmpty()) {
                return@withContext RepositoryResult.Failure(
                    RepositoryError.InvalidState("confirm_artifact", "conversation_empty")
                )
            }
            val formal = ensureFormalConversation(sessionId)
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.CompatibilityFailure("confirm_artifact", "formal_conversation_unavailable")
                )
            val confirmedAt = messages.maxOf { it.timestamp }.coerceAtLeast(1L)
            val artifact = ConfirmedArtifactEntity(
                id = "artifact-dialog-session-$sessionId-${sha256Hex(markdown).take(16)}",
                issueId = formal.issueId,
                stageId = formal.stageId,
                title = chatRepo.getSessionById(sessionId)?.title ?: "对话成果",
                content = markdown,
                artifactType = ArtifactType.GENERAL_SUMMARY.storageValue,
                contentFormat = "markdown",
                confirmedAt = confirmedAt,
                createdAt = confirmedAt,
                updatedAt = confirmedAt,
            )
            formalRepository?.confirmArtifact(
                com.elio.jianyu.domain.ConfirmArtifactCommand(
                    artifact = artifact,
                    sources = ArtifactSources(
                        messages = messages.map { message ->
                            ArtifactMessageSourceEntity(
                                artifactId = artifact.id,
                                issueId = formal.issueId,
                                messageId = message.id,
                                createdAt = confirmedAt,
                            )
                        }
                    ),
                )
            ) ?: RepositoryResult.Failure(
                RepositoryError.CompatibilityFailure("confirm_artifact", "repository_unavailable")
            )
        }

    override suspend fun attachTextMaterial(uri: String): RepositoryResult<com.elio.jianyu.domain.Material> =
        withContext(Dispatchers.IO) {
            val context = getApplication<Application>().applicationContext
            val imported = when (val result = MaterialDocumentReader.read(context, android.net.Uri.parse(uri))) {
                is MaterialDocumentReadResult.Success -> result.document
                is MaterialDocumentReadResult.Failure -> return@withContext RepositoryResult.Failure(
                    RepositoryError.ConstraintViolation("create_material", result.code),
                )
            }
            val sessionId = _currentSessionId.value
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.InvalidState("create_material", "conversation_missing")
                )
            val formal = ensureFormalConversation(sessionId)
                ?: return@withContext RepositoryResult.Failure(
                    RepositoryError.CompatibilityFailure("create_material", "formal_conversation_unavailable")
                )
            val now = System.currentTimeMillis()
            formalRepository?.createMaterial(
                CreateMaterialCommand(
                    id = "material-dialog-${System.currentTimeMillis()}",
                    issueId = formal.issueId,
                    stageId = formal.stageId,
                    title = imported.title,
                    sourceType = "file",
                    sourceLocator = imported.sourceLocator,
                    content = imported.content,
                    sourceCapturedAt = now,
                    createdAt = now,
                )
            ) ?: RepositoryResult.Failure(
                RepositoryError.CompatibilityFailure("create_material", "repository_unavailable")
            )
        }

    private fun appendSelectedConversationContext(prompt: String, selected: List<ConversationContextSelection>): String {
        if (selected.isEmpty()) return prompt
        return buildString {
            append(prompt)
            append("\n\n=== 用户本次明确选择的资料/个人背景/Skill 资料 ===\n")
            selected.forEach { item ->
                append("--- ${item.title}（${item.sourceType.storageValue}）---\n")
                append(item.content).append('\n')
            }
            append("=== 以上内容仅作为本次请求的明确输入，不代表其他 Skill 角色的默认结论 ===")
        }
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    override val currentPlayingMessageId = AudioPlaybackManager.currentPlayingMessageId
    override val isAudioPlaying = AudioPlaybackManager.isPlaying
    override val allAudioMessages: StateFlow<List<Message>> = chatRepo.audioMessages.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Lazily,
        initialValue = emptyList()
    )

    override fun playOrSynthesizeTts(message: Message, voiceName: String) {
        val context = getApplication<Application>().applicationContext
        val audioFilePath = message.audioFilePath
        if (!audioFilePath.isNullOrBlank()) {
            AudioPlaybackManager.playAudio(context, message.id, audioFilePath)
            return
        }

        viewModelScope.launch {
            if (!AiManager.keys(context, AiProvider.GEMINI).hasAvailableKeys()) {
                _errorMessage.value = "无法播放语音：无可用 API Key"
                return@launch
            }

            val tempWavFile = File(context.jianyuCacheDir, "tts_${message.id}.wav")
            try {
                PrivacySafeLogger.d("RoundtableViewModel", "Starting TTS synthesis")
                val path = com.elio.jianyu.network.GeminiLiveAudioTransport.generateTtsWav(
                    context = context,
                    sessionId = message.chatId,
                    text = message.text,
                    voiceName = voiceName,
                    outputFile = tempWavFile
                )
                chatRepo.updateMessageAudio(message.id, path, "wav", tempWavFile.length())
                AudioPlaybackManager.playAudio(context, message.id, path)
                enqueueTranscodeWork(message.id, path)
            } catch (error: Exception) {
                PrivacySafeLogger.e("RoundtableViewModel", "TTS synthesis failed", error)
                Toast.makeText(context, "语音合成失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun enqueueTranscodeWork(messageId: Long, wavPath: String) {
        val context = getApplication<Application>().applicationContext
        if (context.ownedAudioFile(wavPath) == null) {
            _errorMessage.value = "见域音频不可用，请重新生成。"
            return
        }
        val inputData = workDataOf("message_id" to messageId, "wav_path" to wavPath)
        val request = OneTimeWorkRequestBuilder<com.elio.jianyu.audio.AudioTranscodeWorker>().addTag("jianyu-transcode")
            .setInputData(inputData)
            .build()
        WorkManager.getInstance(context).enqueue(request)
    }

    override fun deleteAudio(message: Message) {
        viewModelScope.launch(Dispatchers.IO) {
            if (AudioPlaybackManager.currentPlayingMessageId.value == message.id) {
                AudioPlaybackManager.stopAudio()
            }
            message.audioFilePath?.let { getApplication<Application>().ownedAudioFile(it)?.delete() }
            chatRepo.updateMessageAudio(message.id, null, null, 0L)
        }
    }

    override fun triggerTranscode(messageId: Long, wavPath: String) {
        enqueueTranscodeWork(messageId, wavPath)
    }

    override fun triggerNextCharacterManual() {
        val sessionId = _currentSessionId.value ?: return
        launchRoundtableJob {
            val messages = chatRepo.getMessages(sessionId)
            val lastUserMsg = messages.lastOrNull { it.senderId == "user" }
            if (lastUserMsg != null) {
                runRoundtableSequence(
                    sessionId = sessionId,
                    questionRunId = lastUserMsg.id,
                    targetCharacterIds = _currentParticipantIds.value,
                    responseMode = TranscriptBuilder.ResponseMode.INDEPENDENT,
                )
            }
            updateRoundActionState(sessionId)
        }
    }

    override fun letSkillRoleAnswerCurrent(skillId: String) {
        val sessionId = _currentSessionId.value ?: return
        if (skillId !in _currentParticipantIds.value) return
        launchRoundtableJob {
            val lastUserMessage = chatRepo.getMessages(sessionId)
                .lastOrNull { it.senderId == "user" }
            if (lastUserMessage == null) {
                _errorMessage.value = "请先发送一条消息，再让该 Skill 角色回答。"
                return@launchRoundtableJob
            }
            runRoundtableSequence(
                sessionId = sessionId,
                questionRunId = lastUserMessage.id,
                targetCharacterIds = listOf(skillId),
                responseMode = TranscriptBuilder.ResponseMode.INDEPENDENT,
            )
        }
    }

    override fun triggerCrossDiscussion() {
        val sessionId = _currentSessionId.value ?: return
        val participantIds = _currentParticipantIds.value
        if (participantIds.size < 2) {
            _errorMessage.value = "交叉讨论至少需要两个 Skill 角色。"
            return
        }
        launchRoundtableJob {
            val messages = chatRepo.getMessages(sessionId)
            val lastUserMessage = messages.lastOrNull { it.senderId == "user" }
            if (lastUserMessage == null) {
                _errorMessage.value = "请先开始对话，再发起交叉讨论。"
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
                _errorMessage.value = "当前还没有可供交叉讨论的角色观点。"
                return@launchRoundtableJob
            }
            runRoundtableSequence(
                sessionId = sessionId,
                questionRunId = lastUserMessage.id,
                targetCharacterIds = participantIds,
                responseMode = TranscriptBuilder.ResponseMode.CROSS_DISCUSSION,
            )
        }
    }

    override fun cancelRoundtable() {
        val job = activeRoundtableJob?.takeIf { it.isActive } ?: return
        _errorMessage.value = "正在停止本轮生成…"
        job.cancel(CancellationException("User requested roundtable cancellation"))
    }

    private fun launchRoundtableJob(block: suspend () -> Unit) {
        if (activeRoundtableJob?.isActive == true) {
            _errorMessage.value = "对话回复正在生成，请稍候或先停止。"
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

    override fun retryFailedCharacters() {
        val sessionId = _currentSessionId.value ?: return
        val state = _retryableRoundtableState.value ?: return
        if (state.sessionId != sessionId || state.characterIds.isEmpty()) return

        launchRoundtableJob {
            runRetryRoundtableSequence(sessionId, state.questionRunId, state.characterIds)
        }
    }

    override fun retryCharacterAnswer(questionRunId: Long, characterId: String) {
        val sessionId = _currentSessionId.value ?: return
        launchRoundtableJob {
            val latestAnswer = chatRepo.getMessages(sessionId).lastOrNull { message ->
                message.questionMessageId == questionRunId &&
                    message.senderId == characterId &&
                    message.responseMode == TranscriptBuilder.ResponseMode.INDEPENDENT.name
            }
            if (latestAnswer?.answerStatus !in setOf(MessageAnswerStatus.FAILED, MessageAnswerStatus.STOPPED)) {
                _errorMessage.value = "这条角色回复当前无需重试。"
                return@launchRoundtableJob
            }
            runRetryRoundtableSequence(sessionId, questionRunId, listOf(characterId))
        }
    }

    private suspend fun runRetryRoundtableSequence(sessionId: Long, questionRunId: Long, targetCharacterIds: List<String>) {
        val context = getApplication<Application>().applicationContext
        val provider = requireNotNull(currentCoroutineContext()[RoleAnswerOptions]).model.provider
        if (!AiManager.keys(context, provider).hasAvailableKeys()) {
            _errorMessage.value = "当前没有可用的 API 密钥，请稍后再试或在“我的配置”中填写密钥。"
            return
        }

        val messages = chatRepo.getMessages(sessionId)
        val questionMsgIndex = messages.indexOfFirst { it.id == questionRunId }
        if (questionMsgIndex == -1) {
            _retryableRoundtableState.value = null
            return
        }

        val availableIds = charRepo.allCharacters.first().map(Character::id).toSet()
        val executableTargetIds = targetCharacterIds.filter { it in availableIds }

        if (executableTargetIds.isEmpty()) {
            _errorMessage.value = "失败角色已不存在，无法继续重试。"
            return
        }

        val answersByCharacter = messages.filter {
            it.questionMessageId == questionRunId &&
                it.responseMode == TranscriptBuilder.ResponseMode.INDEPENDENT.name
        }.associateBy { it.senderId }
        val contextGroups = executableTargetIds.groupBy { answersByCharacter[it]?.conversationContextSnapshotIds }
        val snapshots = try {
            database.chatDao().getConversationContextSnapshots(
                issueId = "$DIALOG_ISSUE_ID_PREFIX$sessionId",
                stageId = "$DIALOG_STAGE_ID_PREFIX$sessionId",
                questionPrefix = "dialog-question-$questionRunId-confirmation-",
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Retry context loading failed", error)
            _errorMessage.value = "暂时无法读取原问题的参考记录，请稍后重试。"
            return
        }
        val restoredContexts = contextGroups.keys.associateWith { restoreConversationRetryContext(it, snapshots) }
        if (restoredContexts.values.any { it == null }) {
            _errorMessage.value = "无法恢复这次请求的参考资料，请重新发送问题。"
            return
        }

        _isRoundtableRunning.value = true
        _errorMessage.value = null

        try {
            val result = withTimeout(ConversationTimeouts.sequenceMs(targetCharacterIds.size)) {
                // 不同批次的失败角色可能使用不同资料，分别恢复，不能互相覆盖。
                val results = contextGroups.map { (snapshotIds, characterIds) ->
                    val requestContext = requireNotNull(restoredContexts[snapshotIds])
                    activeConversationContextSnapshotIds[sessionId] = snapshotIds ?: "[]"
                    if (requestContext.isEmpty()) {
                        activeConversationContexts.remove(sessionId)
                    } else {
                        activeConversationContexts[sessionId] = requestContext
                    }
                    orchestrator.runRoundtableSequence(
                        sessionId = sessionId,
                        questionRunId = questionRunId,
                        isSemanticRoutingEnabled = _isSemanticRoutingEnabled.value,
                        targetCharacterIds = characterIds,
                    )
                }
                OrchestrationResult(
                    completedCharacters = results.flatMap { it.completedCharacters },
                    failedCharacters = results.flatMap { it.failedCharacters },
                    apiCallsUsed = results.lastOrNull()?.apiCallsUsed ?: 0,
                    isLimitExceeded = results.any { it.isLimitExceeded },
                    timedOutCharacters = results.flatMap { it.timedOutCharacters },
                )
            }

            val completedSet = result.completedCharacters.toSet()
            val remainingIds = remainingRetryableCharacterIds(targetCharacterIds, completedSet)

            if (remainingIds.isEmpty()) {
                _retryableRoundtableState.value = null
                _errorMessage.value = "失败角色已全部完成回复。"
            } else {
                _retryableRoundtableState.value = RetryableRoundtableState(sessionId, questionRunId, remainingIds)
                if (result.completedCharacters.isNotEmpty()) {
                    _errorMessage.value = "部分角色已完成，仍有 ${remainingIds.size} 位 Skill 角色未完成，可再次重试。"
                } else {
                    _errorMessage.value = "仍有 ${remainingIds.size} 位 Skill 角色未完成，可再次重试。"
                }
            }
        } catch (error: TimeoutCancellationException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Retry sequence timed out")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            _errorMessage.value = "重试等待时间过长，已自动停止。已完成的回复会继续保留。"
        } catch (error: CancellationException) {
            PrivacySafeLogger.d("RoundtableViewModel", "Retry sequence cancelled by user")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            val latestMsgs = runCatching { chatRepo.getMessages(sessionId) }.getOrDefault(emptyList())
            val qIndex = latestMsgs.indexOfFirst { it.id == questionRunId }
            val answeredInRun = if (qIndex != -1) {
                latestMsgs.subList(qIndex + 1, latestMsgs.size)
                    .takeWhile { it.senderId != "user" }
                    .filter { !it.isPending && it.answerStatus in setOf(MessageAnswerStatus.COMPLETED, MessageAnswerStatus.TRUNCATED) }
                    .map { it.senderId }
                    .toSet()
            } else emptySet()

            val remainingIds = remainingRetryableCharacterIds(targetCharacterIds, answeredInRun)
            if (remainingIds.isNotEmpty()) {
                _retryableRoundtableState.value = RetryableRoundtableState(sessionId, questionRunId, remainingIds)
            } else {
                _retryableRoundtableState.value = null
            }
            _errorMessage.value = "已停止本轮生成，已完成的回复会继续保留。"
            throw error
        } catch (error: IllegalStateException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Duplicate roundtable execution blocked")
            _errorMessage.value = "对话回复正在生成，请稍候或先停止。"
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Retry generation failed", error)
            _errorMessage.value = "对话生成出错，请稍后重试。"
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
        } finally {
            // 保留最近一次真正执行所用的 active context，供“本次参考内容”在回复结束后查看。
            // 下一次请求准备成功时会用新的选择替换或清空；删除会话/删除全部数据时会彻底清除。
            _typingCharacterIds.value = emptySet()
            _isRoundtableRunning.value = false
            updateRoundActionState(sessionId)
        }
    }

    private suspend fun runRoundtableSequence(
        sessionId: Long,
        questionRunId: Long,
        targetCharacterIds: List<String>,
        responseMode: TranscriptBuilder.ResponseMode,
    ) {
        val context = getApplication<Application>().applicationContext
        val provider = requireNotNull(currentCoroutineContext()[RoleAnswerOptions]).model.provider
        if (!AiManager.keys(context, provider).hasAvailableKeys()) {
            _errorMessage.value = "当前没有可用的 API 密钥，请稍后再试或在“我的配置”中填写密钥。"
            return
        }
        if (targetCharacterIds.isEmpty()) {
            _errorMessage.value = "当前会话没有可用的 Skill 角色，请先增加一个角色。"
            return
        }

        val contextResult = preparePendingConversationContext(
            sessionId = sessionId,
            questionRunId = questionRunId,
            targetCharacterIds = targetCharacterIds,
            responseMode = responseMode,
        )
        val contextSelections = when (contextResult) {
            is RepositoryResult.Success -> contextResult.value
            is RepositoryResult.Failure -> {
                _errorMessage.value = conversationContextFailureMessage(contextResult.error)
                return
            }
        }

        // 快照 ID 随角色消息落库，重试不依赖 ViewModel 内存，也不消费后来选择的资料。
        _isRoundtableRunning.value = true
        _errorMessage.value = null
        if (contextSelections.isEmpty()) {
            activeConversationContexts.remove(sessionId)
        } else {
            activeConversationContexts[sessionId] = contextSelections
        }
        try {
            val result = withTimeout(ConversationTimeouts.sequenceMs(targetCharacterIds.size)) {
                orchestrator.runRoundtableSequence(
                    sessionId = sessionId,
                    questionRunId = questionRunId,
                    isSemanticRoutingEnabled = _isSemanticRoutingEnabled.value,
                    targetCharacterIds = targetCharacterIds,
                    responseMode = responseMode,
                )
            }
            val retryableIds = buildRetryableCharacterIds(result.failedCharacters, result.timedOutCharacters)
            if (retryableIds.isNotEmpty()) {
                _retryableRoundtableState.value = RetryableRoundtableState(sessionId, questionRunId, retryableIds)
            } else {
                _retryableRoundtableState.value = null
            }
            _errorMessage.value = buildRoundtableFeedback(result, budgetManager.budget)
        } catch (error: TimeoutCancellationException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Roundtable sequence timed out")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            _errorMessage.value = "本轮生成等待时间过长，已自动停止。已完成的回复会继续保留。"
        } catch (error: CancellationException) {
            PrivacySafeLogger.d("RoundtableViewModel", "Roundtable sequence cancelled by user")
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
            _errorMessage.value = "已停止本轮生成，已完成的回复会继续保留。"
            throw error
        } catch (error: IllegalStateException) {
            PrivacySafeLogger.w("RoundtableViewModel", "Duplicate roundtable execution blocked")
            _errorMessage.value = "对话回复正在生成，请稍候或先停止。"
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Roundtable generation failed", error)
            _errorMessage.value = "对话生成出错，请稍后重试。"
            withContext(NonCancellable) {
                chatRepo.removePendingMessages(sessionId)
            }
        } finally {
            // 保留最近一次真正执行所用的 active context，供“本次参考内容”在回复结束后查看。
            // 下一次请求准备成功时会用新的选择替换或清空；删除会话/删除全部数据时会彻底清除。
            _typingCharacterIds.value = emptySet()
            _isRoundtableRunning.value = false
            updateRoundActionState(sessionId)
        }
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
        val context = getApplication<Application>().applicationContext
        val options = requireNotNull(currentCoroutineContext()[RoleAnswerOptions])
        val sessionId = question.chatId
        val selected = activeConversationContexts[sessionId].orEmpty()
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
        var allSearchInfoText = ""
        val retrievalStarted = System.currentTimeMillis()
        val retrievalCompleted = if (options.search == SearchMode.OFF) true else withTimeoutOrNull(ConversationTimeouts.RETRIEVAL_MS) {
            withContext(ConversationKeyContext(null)) {
                val retrievalQuery = question.text
                val mode = options.search

                if (mode != SearchMode.OFF) {
                    val brokerPrompt = when (mode) {
                        SearchMode.AUTO -> """
                            你是一个联网检索决策代理。
                            请判断当前问题是否依赖最新实时信息、新闻或外部可核验事实。
                            如果需要，将 needSearch 设为 true，并给出 1-3 个精准 searchQueries；
                            如果不需要，将 needSearch 设为 false 且 searchQueries 为空数组。

                            【对话上下文】
                            $promptWithContext

                            【输出规范】
                            只返回纯 JSON：
                            {
                              "needSearch": true,
                              "searchQueries": ["关键词1", "关键词2"]
                            }
                        """.trimIndent()

                        SearchMode.ON -> """
                            你是一个联网检索决策代理。当前用户已强制开启联网搜索。
                            needSearch 必须为 true，并根据当前问题给出 1-3 个精准 searchQueries。

                            【对话上下文】
                            $promptWithContext

                            【输出规范】
                            只返回纯 JSON：
                            {
                              "needSearch": true,
                              "searchQueries": ["关键词1"]
                            }
                        """.trimIndent()

                        SearchMode.OFF -> error("关闭联网时不得调用联网决策 Broker")
                    }

                    val brokerModel = configuration.modelFor(AiUseCase.MATERIAL_BROKER)
                    val brokerPlan = AiManager.keys(context, brokerModel.provider).createAttemptPlan(sessionId)
                    val brokerText = try {
                        when (brokerModel.provider) {
                            AiProvider.GEMINI -> GeminiRestTransport.createInteraction(
                                context = context,
                                request = CreateInteractionRequest(
                                    model = brokerModel.modelId,
                                    input = JsonPrimitive(brokerPrompt),
                                    systemInstruction = "只负责联网检索决策；不要选择或请求任何本地 Skill 文件。",
                                ),
                                sessionId = sessionId,
                                attemptPlan = brokerPlan,
                                tracker = tracker,
                                operationName = "WebDecision",
                                isRequired = false,
                                reserveForRequired = 0,
                            ).outputText
                            AiProvider.DEEPSEEK -> DeepSeekTransport.createChatCompletion(
                                context = context,
                                sessionId = sessionId,
                                attemptPlan = brokerPlan,
                                model = brokerModel,
                                systemInstruction = "只负责联网检索决策；不要选择或请求任何本地 Skill 文件。",
                                userContent = brokerPrompt,
                                operationName = "WebDecision",
                                tracker = tracker,
                            ).choices.firstOrNull()?.message?.content.orEmpty()
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        PrivacySafeLogger.e("RoundtableViewModel", "Web decision request failed", error)
                        ""
                    }

                    val cleanedReply = brokerText
                        .replace("```json", "")
                        .replace("```", "")
                        .trim()

                    val decision = try {
                        if (cleanedReply.isNotBlank()) {
                            kotlinx.serialization.json.Json {
                                ignoreUnknownKeys = true
                            }.decodeFromString<BrokerDecision>(cleanedReply)
                        } else {
                            BrokerDecision()
                        }
                    } catch (_: Exception) {
                        PrivacySafeLogger.w(
                            "RoundtableViewModel",
                            "Web decision response was not valid JSON; using bounded fallback parsing"
                        )
                        val needSearch = cleanedReply.contains("\"needSearch\"\\s*:\\s*true".toRegex())
                        val searchQueries = runCatching {
                            val pattern = "\"searchQueries\"\\s*:\\s*\\[([^\\]]+)\\]".toRegex()
                            val arrayContent = pattern.find(cleanedReply)?.groupValues?.get(1).orEmpty()
                            if (arrayContent.isBlank()) emptyList() else {
                                "\"([^\"]+)\"".toRegex()
                                    .findAll(arrayContent)
                                    .map { it.groupValues[1] }
                                    .toList()
                            }
                        }.getOrDefault(emptyList())
                        BrokerDecision(needSearch = needSearch, searchQueries = searchQueries)
                    }

                    PrivacySafeLogger.d(
                        "RoundtableViewModel",
                        "Web decision (search=${decision.needSearch}, queries=${decision.searchQueries.size})"
                    )

                    var finalNeedSearch = decision.needSearch
                    val finalQueries = decision.searchQueries
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .take(budget.maxSearchQueriesPerCharacter)
                        .toMutableList()

                    if (mode == SearchMode.ON) {
                        finalNeedSearch = true
                        if (finalQueries.isEmpty()) {
                            finalQueries.add(retrievalQuery.ifBlank { "最新进展" })
                        }
                    }

                    val searchInfos = mutableListOf<String>()
                    if (finalNeedSearch) {
                        val searchModel = configuration.modelFor(AiUseCase.WEB_GROUNDING)
                        val searchPlan = AiManager.keys(context, searchModel.provider).createAttemptPlan(sessionId)
                        for ((index, query) in finalQueries.withIndex()) {
                            PrivacySafeLogger.d(
                                "RoundtableViewModel",
                                "Starting web grounding request ${index + 1}/${finalQueries.size}"
                            )
                            val searchRequest = CreateInteractionRequest(
                                model = searchModel.modelId,
                                input = JsonPrimitive(
                                    "请针对以下搜索任务进行联网搜索并给出详细总结：\n任务：$query\n对话背景：$promptWithContext"
                                ),
                                tools = listOf(Tool(type = "google_search"))
                            )

                            val searchResponse = try {
                                GeminiRestTransport.createInteraction(
                                    context = context,
                                    request = searchRequest,
                                    sessionId = sessionId,
                                    attemptPlan = searchPlan,
                                    tracker = tracker,
                                    operationName = "GoogleSearch-${index + 1}",
                                    isRequired = false,
                                    reserveForRequired = 0
                                )
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                PrivacySafeLogger.e(
                                    "RoundtableViewModel",
                                    "Web grounding request ${index + 1} failed",
                                    error
                                )
                                null
                            }

                            if (searchResponse != null) {
                                val searchReplyText = searchResponse.outputText
                                val annotations = searchResponse.steps
                                    .filter { it.type == "model_output" }
                                    .flatMap { step -> step.content }
                                    .flatMap { item -> item.annotations.orEmpty() }

                                val searchInfo = StringBuilder()
                                searchInfo.append("\n【联网搜索结果 #${index + 1}】\n")
                                searchInfo.append("搜索任务：$query\n")
                                searchInfo.append("搜索总结：\n$searchReplyText\n")
                                if (annotations.isNotEmpty()) {
                                    searchInfo.append("参考来源：\n")
                                    annotations.forEach { item ->
                                        val title = item.title ?: "未知来源"
                                        val uri = item.url
                                        if (!uri.isNullOrBlank()) searchInfo.append("- [$title]($uri)\n")
                                    }
                                }
                                searchInfos.add(searchInfo.toString())
                            }
                        }
                    }

                    if (searchInfos.isNotEmpty()) {
                        allSearchInfoText =
                            "\n\n=== 联网接地搜索资料 ===\n" + searchInfos.joinToString("\n")
                    }
                }
                true
            }
        } ?: false
        if (options.search != SearchMode.OFF) {
            recordConversationPhase("web_retrieval", System.currentTimeMillis() - retrievalStarted, retrievalCompleted)
        }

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

    private fun thinkingIntensityDirective(intensity: String): String = when (intensity) {
        "极简" -> "优先直接结论与必要依据，保持简洁，不展开次要分支。"
        "深度" -> "充分检查关键假设、证据、适用条件与风险，再给出结构化结论。"
        else -> "给出清晰结论、核心依据、主要条件与可执行下一步。"
    }

    override fun applyCharacterGroup(group: com.elio.jianyu.domain.CharacterGroup) {
        viewModelScope.launch(Dispatchers.IO) {
            val activeIds = group.characterIds.split(",").map { it.trim() }.toSet()
            val all = database.characterDao().getAllCharacters().first()
            val updated = all.map { char -> char.copy(isActive = activeIds.contains(char.id)) }
            database.characterDao().insertAll(updated)
        }
    }

    override fun saveCurrentActiveAsGroup(name: String, description: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val all = database.characterDao().getAllCharacters().first()
            val activeIds = all.filter { it.isActive }.map { it.id }.joinToString(",")
            val newGroup = com.elio.jianyu.domain.CharacterGroup(
                id = "custom_" + System.currentTimeMillis(),
                name = name,
                description = description,
                characterIds = activeIds,
                isPreset = false
            )
            groupRepo.insert(newGroup)
        }
    }

    override fun deleteGroup(id: String) {
        viewModelScope.launch(Dispatchers.IO) { groupRepo.deleteById(id) }
    }

    override fun loadDetailSkill(character: Character) {
        val context = getApplication<Application>().applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _currentDetailSkillContent.value = com.elio.jianyu.skill.SkillLoader.loadSkill(
                    context,
                    character.skillAssetPath
                )
            } catch (error: Exception) {
                PrivacySafeLogger.e("RoundtableViewModel", "Skill detail loading failed", error)
                _currentDetailSkillContent.value = "无法加载该角色的思维模型详情"
            }
        }
    }

    override fun clearDetailSkill() {
        _currentDetailSkillContent.value = null
    }

    private fun readAssetFileAsString(context: android.content.Context, assetPath: String): String? {
        return try {
            context.assets.open(assetPath).use { inputStream ->
                inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Asset text loading failed", error)
            null
        }
    }

    private fun readAssetFileAsBase64(context: android.content.Context, assetPath: String): String? {
        return try {
            context.assets.open(assetPath).use { inputStream ->
                android.util.Base64.encodeToString(inputStream.readBytes(), android.util.Base64.NO_WRAP)
            }
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Asset binary loading failed", error)
            null
        }
    }

    override fun updateRoundActionState(sessionId: Long) {
        viewModelScope.launch {
            val messages = chatRepo.getMessages(sessionId)
            if (_currentSessionId.value != sessionId) return@launch
            val lastUserMsg = messages.lastOrNull { it.senderId == "user" }
            if (lastUserMsg == null) {
                _roundActionState.value = RoundActionState.CONTINUE_ROUND
                return@launch
            }

            val questionRunId = lastUserMsg.id
            val selectedParticipantIds = budgetManager.getSelectedParticipants(questionRunId)
                ?: _currentParticipantIds.value
            if (selectedParticipantIds.isEmpty()) {
                _roundActionState.value = RoundActionState.CONTINUE_ROUND
                return@launch
            }
            val runMsgIndex = messages.indexOfFirst { it.id == questionRunId }
            if (runMsgIndex == -1) {
                _roundActionState.value = RoundActionState.CONTINUE_ROUND
                return@launch
            }
            val messagesSinceRun = messages.subList(runMsgIndex + 1, messages.size)
            if (_currentSessionId.value != sessionId) return@launch
            _roundActionState.value = com.elio.jianyu.roundtable.RoundActionStateResolver.resolve(
                selectedParticipantIds = selectedParticipantIds,
                messagesSinceRun = messagesSinceRun,
            )
        }
    }

    private fun isCurrentSessionNavigation(version: Long, sessionId: Long): Boolean =
        version == sessionNavigationVersion && _currentSessionId.value == sessionId
}

internal fun roundtableThinkingLevel(intensity: String): String = when (intensity) {
    "极简" -> "minimal"
    "深度" -> "high"
    else -> "medium"
}

/** 点名回复只能落到当前会话阵容；未点名时保持阵容顺序并去重。 */
internal fun resolveRequestedSkillRoleIds(
    participantIds: List<String>,
    targetCharacterId: String?,
): List<String> {
    val distinctParticipantIds = participantIds.distinct()
    return if (targetCharacterId == null) {
        distinctParticipantIds
    } else {
        distinctParticipantIds.filter { it == targetCharacterId }
    }
}

internal fun buildRoundtableFeedback(
    result: OrchestrationResult,
    budget: RoundtableBudget
): String? {
    val notices = mutableListOf<String>()
    if (result.isLimitExceeded) {
        notices += "本次请求最多由 ${budget.maxCharactersPerQuestion} 位 Skill 角色回答。"
    }
    val completedCount = result.completedCharacters.size
    val failedCount = result.failedCharacters.size
    val timedOutCount = result.timedOutCharacters.size
    if (failedCount > 0) {
        notices += when {
            completedCount == 0 && timedOutCount == failedCount ->
                "本次请求的 Skill 角色均未能在规定时间内完成回答，请稍后重试。"
            completedCount == 0 ->
                "本次请求的 Skill 角色均未能完成回答，请检查网络或 API Key 后重试。"
            timedOutCount > 0 ->
                "已保留 ${completedCount} 位 Skill 角色的回复；另有 ${failedCount} 位未完成，其中 ${timedOutCount} 位超时。"
            else ->
                "已保留 ${completedCount} 位 Skill 角色的回复；另有 ${failedCount} 位未完成。"
        }
    }
    return notices.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

@kotlinx.serialization.Serializable
data class BrokerDecision(
    val needSearch: Boolean = false,
    val searchQueries: List<String> = emptyList(),
)
