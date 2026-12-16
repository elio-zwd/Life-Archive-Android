package com.elio.jianyu.viewmodel

import android.app.Application
import com.elio.jianyu.JianyuAppRuntime
import com.elio.jianyu.data.CharacterRepository
import com.elio.jianyu.data.ChatRepository
import com.elio.jianyu.data.ConversationSessionPreferences
import com.elio.jianyu.domain.Character
import com.elio.jianyu.domain.ChatSession
import com.elio.jianyu.domain.Message
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.network.AiUseCase
import com.elio.jianyu.network.Content
import com.elio.jianyu.network.DeepSeekTransport
import com.elio.jianyu.network.GeminiRestTransport
import com.elio.jianyu.network.GenerateContentRequest
import com.elio.jianyu.network.Part
import com.elio.jianyu.roundtable.RoundtableBudgetManager
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogRuntimeResult
import com.elio.jianyu.skill.role.OfficialSkillConversationRoleAdapter
import com.elio.jianyu.telemetry.PrivacySafeLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class RoundtableSessions(
    private val application: Application,
    private val scope: CoroutineScope,
    private val appRuntime: JianyuAppRuntime,
    private val chatRepo: ChatRepository,
    private val charRepo: CharacterRepository,
    private val conversationPreferences: ConversationSessionPreferences,
    private val budgetManager: RoundtableBudgetManager,
    private val contexts: ConversationContexts,
    private val records: ConversationRecords,
    private val runState: RoundtableRunState,
) {
    private var sessionNavigationVersion = 0L

    val allSessions: StateFlow<List<ChatSession>> = chatRepo.allSessions
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentSessionId = MutableStateFlow<Long?>(null)
    val currentSessionId: StateFlow<Long?> = _currentSessionId.asStateFlow()

    private val _currentSession = MutableStateFlow<ChatSession?>(null)
    val currentSession: StateFlow<ChatSession?> = _currentSession.asStateFlow()

    private val _currentParticipantIds = MutableStateFlow<List<String>>(emptyList())
    val currentParticipantIds: StateFlow<List<String>> = _currentParticipantIds.asStateFlow()

    private val _archivedSessionIds = MutableStateFlow(conversationPreferences.getArchivedSessionIds())
    val archivedSessionIds: StateFlow<Set<Long>> = _archivedSessionIds.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val currentMessages: StateFlow<List<Message>> = _currentSessionId
        .flatMapLatest { id ->
            if (id != null) {
                chatRepo.getMessagesFlow(id)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _roundActionState = MutableStateFlow(RoundActionState.CONTINUE_ROUND)
    val roundActionState: StateFlow<RoundActionState> = _roundActionState.asStateFlow()

    fun invalidateNavigation() { sessionNavigationVersion += 1 }

    fun clearSelection() {
        _archivedSessionIds.value = emptySet()
        _currentSessionId.value = null
        _currentSession.value = null
        _currentParticipantIds.value = emptyList()
    }

    fun resetRoundAction() { _roundActionState.value = RoundActionState.CONTINUE_ROUND }

    fun ensureConversationReady() {
        if (_currentSessionId.value != null) return
        val navigationVersion = sessionNavigationVersion
        scope.launch {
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

    fun selectSession(sessionId: Long) {
        val navigationVersion = ++sessionNavigationVersion
        _currentSessionId.value = sessionId
        _currentSession.value = null
        _currentParticipantIds.value = emptyList()
        scope.launch {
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

    fun createNewSession(title: String) {
        val navigationVersion = ++sessionNavigationVersion
        scope.launch {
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

    fun deleteSession(sessionId: Long) {
        scope.launch {
            val messages = chatRepo.getMessages(sessionId)
            val userMsgIds = messages.filter { it.senderId == "user" }.map { it.id }
            userMsgIds.forEach { budgetManager.clearQuestion(it) }

            chatRepo.deleteSession(sessionId)
            contexts.remove(sessionId)
            records.forget(sessionId)
            _archivedSessionIds.value = conversationPreferences.clearSession(sessionId)
            if (runState.retryable.value?.sessionId == sessionId) {
                runState.retryable.value = null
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

    fun removeSkillRoleFromCurrentSession(skillId: String) {
        val sessionId = _currentSessionId.value ?: return
        val current = _currentParticipantIds.value
        if (skillId !in current) return
        if (current.size == 1) {
            runState.error.value = "会话至少需要保留一个 Skill 角色。"
            return
        }
        val updated = current.filterNot { it == skillId }
        conversationPreferences.setParticipantIds(sessionId, updated)
        _currentParticipantIds.value = updated
    }

    fun archiveSession(sessionId: Long) {
        _archivedSessionIds.value = conversationPreferences.setArchived(sessionId, archived = true)
        if (_currentSessionId.value == sessionId) {
            sessionNavigationVersion += 1
            _currentSessionId.value = null
            _currentSession.value = null
            _currentParticipantIds.value = emptyList()
            ensureConversationReady()
        }
    }

    fun restoreSession(sessionId: Long) {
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

    fun generateSessionTitle(sessionId: Long, questionRunId: Long, firstQuestion: String) {
        scope.launch(Dispatchers.IO) {
            val context = application.applicationContext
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

    fun renameSession(sessionId: Long, newTitle: String) {
        scope.launch(Dispatchers.IO) {
            chatRepo.updateSessionTitle(sessionId, newTitle)
            chatRepo.getSessionById(sessionId)?.let { session ->
                if (_currentSessionId.value == sessionId) {
                    _currentSession.value = session
                }
            }
        }
    }

    fun updateRoundActionState(sessionId: Long) {
        scope.launch {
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
