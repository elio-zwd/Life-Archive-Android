package com.elio.jianyu.ui.screens.dialog

import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.elio.jianyu.ui.lifecycle.sessionCoroutineScope as rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import com.elio.jianyu.domain.ContextSourceType
import com.elio.jianyu.domain.LifeExcerpt
import com.elio.jianyu.domain.LifeQuestion
import com.elio.jianyu.domain.LifeReadingReference
import com.elio.jianyu.domain.LifeSuggestions
import com.elio.jianyu.domain.OpenLifeNote
import com.elio.jianyu.domain.SaveLifeNote
import com.elio.jianyu.domain.withinLifeExcerptBudget
import com.elio.jianyu.profile.UserAvatarSnapshot
import com.elio.jianyu.execution.SearchMode
import com.elio.jianyu.skill.catalog.OfficialSkillCatalog
import com.elio.jianyu.ui.components.LocalUserAvatarImage
import com.elio.jianyu.ui.LocalLifeKnowledge
import com.elio.jianyu.viewmodel.ConversationSession as RoundtableViewModel
import com.elio.jianyu.viewmodel.ConversationContextSelection
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

private data class LifePreview(val question: LifeQuestion, val automatic: Boolean = false, val notice: String? = null)
private data class LifeReadingPreview(val excerpt: LifeExcerpt?)

/**
 * 见域「对话」页面 Route 桥接层。
 *
 * 页面临时交互留在 Compose；会话、消息、Skill 角色阵容和生成状态全部来自真实 ViewModel。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DialogRoute(
    preferencesStore: com.elio.jianyu.preferences.JianyuPreferences,
    avatarRepository: com.elio.jianyu.profile.AvatarRepository,
    readingRepository: com.elio.jianyu.conversation.ConversationReadingRepository,
    onDetailChanged: (Boolean) -> Unit = {},
    viewModel: RoundtableViewModel,
    officialSkillCatalog: OfficialSkillCatalog? = null,
    modifier: Modifier = Modifier,
    initialUiState: DialogUiState = DialogUiState(),
    lifeReadingReference: LifeReadingReference? = null,
    onLifeReadingDismiss: (LifeReadingReference, Boolean) -> Unit = { _, _ -> },
    dialogStateOwner: ViewModelStoreOwner? = null,
) {
    val sessions by viewModel.allSessions.collectAsStateWithLifecycle()
    val currentSession by viewModel.currentSession.collectAsStateWithLifecycle()
    val normalMessages by viewModel.currentMessages.collectAsStateWithLifecycle()
    val lifeTurns by viewModel.currentLifeTurns.collectAsStateWithLifecycle()
    val skillSources by viewModel.skillSourcesByMessage.collectAsStateWithLifecycle()
    val characters by viewModel.allCharacters.collectAsStateWithLifecycle()
    val characterGroups by viewModel.allGroups.collectAsStateWithLifecycle()
    val participantIds by viewModel.currentParticipantIds.collectAsStateWithLifecycle()
    val archivedSessionIds by viewModel.archivedSessionIds.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isRoundtableRunning.collectAsStateWithLifecycle()
    val searchMode by viewModel.searchMode.collectAsStateWithLifecycle()
    val thinkingIntensity by viewModel.thinkingIntensity.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val appPreferences by preferencesStore.state.collectAsStateWithLifecycle()

    val contentEpoch = com.elio.jianyu.ui.LocalJianyuContentEpoch.current
    val localModel = com.elio.jianyu.ui.lifecycle.sessionViewModel<DialogStateViewModel>(
        viewModelStoreOwner = dialogStateOwner ?: checkNotNull(LocalViewModelStoreOwner.current),
        factory = remember(contentEpoch) { DialogStateViewModel.Factory(initialUiState, contentEpoch) })
    var localState by localModel.state
    var lifeNoteDraft by localModel.lifeNoteDraft
    var lifeNoteOptions by localModel.lifeNoteOptions
    var saveNoteError by remember { mutableStateOf<String?>(null) }
    var savedLifeNote by remember { mutableStateOf<String?>(null) }
    var saveNoteBusy by remember { mutableStateOf(false) }
    var saveOptionsBusy by remember { mutableStateOf(false) }
    var saveOptionsRetry by remember { mutableStateOf(0) }
    var showArchivedSessions by remember { mutableStateOf(false) }
    var renameTitle by remember { mutableStateOf<String?>(null) }
    var contextConfirmation by remember { mutableStateOf<DialogContextState?>(null) }
    val lifeKnowledge = LocalLifeKnowledge.current
    var showLifeKnowledge by remember(currentSession?.id, contentEpoch) { mutableStateOf(false) }
    var lifeSelection by remember(currentSession?.id, contentEpoch) { mutableStateOf(emptyList<LifeExcerpt>()) }
    var lifeAutoSearch by remember(currentSession?.id, contentEpoch) { mutableStateOf(false) }
    var lifeLookup by remember(currentSession?.id, contentEpoch) { mutableStateOf<LifeQuestion?>(null) }
    var lifeConfirmation by remember(currentSession?.id, contentEpoch) { mutableStateOf<LifePreview?>(null) }
    var lifeSendBusy by remember(currentSession?.id, contentEpoch) { mutableStateOf(false) }
    var showReferenceDialog by remember { mutableStateOf(false) }
    var messageActionId by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.SideEffect {
        DialogDraftMemory.save(contentEpoch, localState.composerState)
        onDetailChanged(localState.activeOverlay != DialogOverlayType.NONE || localState.expandedAnswerIds.isNotEmpty() ||
            localState.isMoreMenuOpen || renameTitle != null || contextConfirmation != null || showLifeKnowledge ||
            showReferenceDialog || messageActionId != null || lifeConfirmation != null || lifeLookup != null ||
            lifeReadingReference != null || lifeNoteDraft != null || savedLifeNote != null)
    }
    LaunchedEffect(lifeKnowledge, lifeNoteDraft?.noteId, saveOptionsRetry) {
        val knowledge = lifeKnowledge ?: return@LaunchedEffect
        if (lifeNoteDraft == null || lifeNoteOptions != null) return@LaunchedEffect
        saveOptionsBusy = true
        try { lifeNoteOptions = knowledge.noteOptions() }
        finally { saveOptionsBusy = false }
    }
    LaunchedEffect(lifeKnowledge, lifeLookup) {
        val request = lifeLookup ?: return@LaunchedEffect
        val knowledge = lifeKnowledge ?: return@LaunchedEffect
        val result = try {
            knowledge.suggest(request.question, request.excerpts)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LifeSuggestions.Unavailable
        }
        if (viewModel.currentSessionId.value == request.sessionId &&
            localState.composerState.inputText.trim() == request.question && lifeLookup === request
        ) {
            lifeConfirmation = when (result) {
                is LifeSuggestions.Found -> {
                    val notice = when {
                        result.pendingIndex > 0 -> "有 ${result.pendingIndex} 篇 Life 笔记的索引待更新。"
                        result.excerpts.isEmpty() -> "没有找到可自动引用的 Life 片段。"
                        else -> null
                    }
                    LifePreview(request.copy(excerpts = request.excerpts + result.excerpts), automatic = true, notice = notice)
                }
                LifeSuggestions.Unavailable -> LifePreview(request, automatic = true, notice = "暂时无法查找 Life 资料。")
            }
        }
        if (lifeLookup === request) lifeLookup = null
    }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val avatarFlow = remember(avatarRepository) { avatarRepository.observeAvatar() }
    val avatarSnapshot by avatarFlow.collectAsStateWithLifecycle(
        initialValue = UserAvatarSnapshot(encodedImage = null, revision = 0L),
    )
    val avatarImage = remember(avatarSnapshot.encodedImage, avatarSnapshot.revision) {
        avatarSnapshot.encodedImage?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }
    val attachmentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = viewModel.attachTextMaterial(uri.toString())
                Toast.makeText(context, materialAttachMessage(result), Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.ensureConversationReady()
    }
    LaunchedEffect(currentSession?.id) {
        val sessionId = currentSession?.id ?: return@LaunchedEffect
        val readingState = readingRepository.load(sessionId)
        localState = localState.copy(
            roleStripExpanded = readingState.roleStripExpanded,
            selectedRoleIds = readingState.selectedRoleIds,
            expandedAnswerIds = readingState.expandedAnswerIds,
            readAnswerIds = readingState.readAnswerIds,
            answerScrollOffsets = readingState.answerScrollOffsets,
            answerScrollProgress = readingState.answerScrollProgress,
            conversationScrollKey = readingState.conversationScrollKey,
            conversationScrollOffset = readingState.conversationScrollOffset,
            conversationScrollProgress = readingState.conversationScrollProgress,
            restoredSessionId = sessionId.toString(),
        )
    }
    LaunchedEffect(errorMessage) {
        errorMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.clearError()
        }
    }

    val visibleLifeTurns = remember(lifeTurns, currentSession?.id) { lifeTurns.filter { it.question.chatId == currentSession?.id } }
    val messages = remember(normalMessages, visibleLifeTurns) {
        (normalMessages + visibleLifeTurns.flatMap { listOf(it.question, it.answer) }).sortedBy { it.timestamp }
    }
    val uiState = mapDialogUiState(
        localState = localState,
        sessions = sessions,
        currentSession = currentSession,
        messages = messages,
        characters = characters,
        officialSkills = officialSkillCatalog?.skills.orEmpty(),
        participantIds = participantIds,
        archivedSessionIds = archivedSessionIds,
        showArchivedSessions = showArchivedSessions,
        isGenerating = isGenerating,
        searchEnabled = searchMode != SearchMode.OFF,
        thinkingIntensity = thinkingIntensity,
        showMessageTimestamps = appPreferences.showMessageTimestamps,
        characterGroups = characterGroups,
        lifeCitations = visibleLifeTurns.associate { it.answer.id to it.citations },
        skillSources = skillSources,
    ).copy(lifeSelectionCount = lifeSelection.size, lifeAutoSearch = lifeAutoSearch)

    fun sendOrdinary(text: String): Boolean {
        if (!viewModel.askQuestion(text, uiState.composerState.targetRole?.id)) return false
        localState = uiState.copy(composerState = clearComposerAfterSubmission(uiState.composerState))
        return true
    }

    fun resolveSessionId(rawId: String): Long? =
        rawId.toLongOrNull() ?: currentSession?.id

    fun exportSession(sessionId: Long, successMessage: String) {
        scope.launch {
            val markdown = viewModel.exportConversation(sessionId)
            if (markdown.isBlank()) {
                Toast.makeText(context, "当前会话还没有可导出的内容。", Toast.LENGTH_SHORT).show()
            } else {
                clipboard.setText(AnnotatedString(markdown))
                Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
            }
        }
    }

    CompositionLocalProvider(LocalUserAvatarImage provides avatarImage) {
        DialogScreen(
            uiState = uiState,
            onEvent = { event ->
                when (event) {
                    DialogEvent.SendMessage -> {
                        if (isGenerating) {
                            viewModel.cancelRoundtable()
                        } else {
                            val text = uiState.composerState.inputText.trim()
                            if (text.isNotEmpty() && lifeKnowledge != null && (lifeSelection.isNotEmpty() || lifeAutoSearch)) {
                                val sessionId = currentSession?.id
                                val model = viewModel.lifeAnswerModel()
                                val role = uiState.composerState.targetRole?.takeIf { target ->
                                    uiState.activeRoles.any { it.id == target.id }
                                } ?: uiState.activeRoles.firstOrNull()
                                when {
                                    model == null -> {
                                        if (lifeSelection.isEmpty()) sendOrdinary(text)
                                        Toast.makeText(context, "Life 资料目前支持 Gemini 单角色回答。", Toast.LENGTH_SHORT).show()
                                    }
                                    sessionId == null || role == null -> Toast.makeText(context, "请先选择会话和答复角色。", Toast.LENGTH_SHORT).show()
                                    else -> {
                                        val request = LifeQuestion(sessionId, role.id, model, text, lifeSelection)
                                        if (lifeAutoSearch) lifeLookup = request
                                        else lifeConfirmation = LifePreview(request)
                                    }
                                }
                            } else if (text.isNotEmpty()) {
                                sendOrdinary(text)
                            }
                        }
                    }
                    DialogEvent.ClearLifeSelection -> lifeSelection = emptyList()
                    DialogEvent.DisableLifeAutoSearch -> lifeAutoSearch = false
                    is DialogEvent.OpenLifeCitation -> if (lifeKnowledge != null) {
                        scope.launch {
                            val result = try {
                                lifeKnowledge.open(event.citation)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                OpenLifeNote.UNAVAILABLE
                            }
                            when (result) {
                                OpenLifeNote.OPENED -> Unit
                                OpenLifeNote.MISSING -> Toast.makeText(context, "原笔记已移入回收站或不存在。", Toast.LENGTH_SHORT).show()
                                OpenLifeNote.UNAVAILABLE -> Toast.makeText(context, "暂时无法打开 Life 原文。", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    DialogEvent.CreateNewSession -> {
                        viewModel.createNewSession("新建对话")
                        showArchivedSessions = false
                        localState = uiState.copy(
                            activeOverlay = DialogOverlayType.NONE,
                            composerState = clearComposerReplySelection(uiState.composerState),
                        )
                    }
                    is DialogEvent.SelectSession -> {
                        event.sessionId.toLongOrNull()?.let { sessionId ->
                            if (sessionId in archivedSessionIds) {
                                viewModel.restoreSession(sessionId)
                                showArchivedSessions = false
                            } else {
                                viewModel.selectSession(sessionId)
                            }
                        }
                        localState = uiState.copy(
                            activeOverlay = DialogOverlayType.NONE,
                            composerState = clearComposerReplySelection(uiState.composerState),
                        )
                    }
                    is DialogEvent.AddSkillToSession -> {
                        scope.launch {
                            val success = viewModel.addSkillRoleToCurrentSessionAwait(event.skillId)
                            if (!success) {
                                Toast.makeText(
                                    context,
                                    "增加 Skill 角色失败，请稍后重试。",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                            // 成功后保持 Sheet 打开，用户可继续增加角色，点关闭才收起。
                        }
                    }
                    is DialogEvent.AddSkillGroupToSession -> {
                        scope.launch {
                            val success = viewModel.addSkillRolesToCurrentSessionAwait(event.skillIds)
                            Toast.makeText(
                                context,
                                if (success) {
                                    "已增加分组中的全部可用 Skill 角色。"
                                } else {
                                    "增加角色分组失败，请检查会话人数上限后重试。"
                                },
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                    is DialogEvent.RemoveSkillFromSession -> {
                        viewModel.removeSkillRoleFromCurrentSession(event.skillId)
                        localState = uiState.copy(
                            activeOverlay = DialogOverlayType.NONE,
                            selectedSkillDetail = null,
                            composerState = if (uiState.composerState.targetRole?.id == event.skillId) {
                                clearComposerReplySelection(uiState.composerState)
                            } else {
                                uiState.composerState
                            },
                        )
                    }
                    is DialogEvent.LetSkillAnswerCurrent -> {
                        viewModel.letSkillRoleAnswerCurrent(event.skillId)
                        localState = uiState.copy(activeOverlay = DialogOverlayType.NONE)
                    }
                    DialogEvent.ToggleSearchMode -> viewModel.setSearchMode(
                        if (searchMode == SearchMode.OFF) SearchMode.AUTO else SearchMode.OFF,
                    )
                    is DialogEvent.SelectThinkingIntensity -> viewModel.setThinkingIntensity(event.intensity)
                    DialogEvent.TriggerCrossDiscussion -> viewModel.triggerCrossDiscussion()
                    DialogEvent.ContinueDeeper -> viewModel.askQuestion(
                        "请基于当前对话继续深入，补充尚未展开的关键判断、适用条件和下一步。",
                    )
                    is DialogEvent.CopyMessage -> {
                        clipboard.setText(AnnotatedString(event.content))
                        Toast.makeText(context, "已复制消息。", Toast.LENGTH_SHORT).show()
                    }
                    is DialogEvent.SaveMessageAsArtifact -> {
                        scope.launch {
                            val result = viewModel.saveMessageAsArtifact(event.messageId.toLongOrNull() ?: 0L)
                            Toast.makeText(context, artifactSaveMessage(result), Toast.LENGTH_SHORT).show()
                        }
                    }
                    is DialogEvent.ClickMessageMore -> messageActionId = event.messageId
                    DialogEvent.ToggleRoleStrip -> {
                        val expanded = !localState.roleStripExpanded
                        localState = localState.copy(roleStripExpanded = expanded)
                        currentSession?.id?.let { readingRepository.saveRoleStripExpanded(it, expanded) }
                    }
                    is DialogEvent.SelectAnswer -> {
                        val group = uiState.visibleMessages
                            .filterIsInstance<DialogTimelineItem.Answers>()
                            .firstOrNull { it.questionId == event.questionId }
                        val currentRoleId = localState.selectedRoleIds[event.questionId]
                        val currentAnswerId = group?.replies?.firstOrNull { it.role.id == currentRoleId }?.id
                            ?: group?.replies?.firstOrNull()?.id
                        val targetAnswerId = group?.replies?.firstOrNull { it.role.id == event.roleId }?.id
                        val read = localState.readAnswerIds + listOfNotNull(currentAnswerId, targetAnswerId)
                        localState = localState.copy(
                            selectedRoleIds = localState.selectedRoleIds + (event.questionId to event.roleId),
                            readAnswerIds = read,
                        )
                        currentSession?.id?.let {
                            readingRepository.saveSelectedRole(it, event.questionId, event.roleId, read)
                        }
                    }
                    is DialogEvent.RetryAnswer -> {
                        event.questionId.toLongOrNull()?.let { questionId ->
                            viewModel.retryCharacterAnswer(questionId, event.roleId)
                        }
                    }
                    is DialogEvent.ToggleAnswerExpanded -> {
                        val expanded = if (event.answerId in localState.expandedAnswerIds) {
                            localState.expandedAnswerIds - event.answerId
                        } else {
                            localState.expandedAnswerIds + event.answerId
                        }
                        localState = localState.copy(expandedAnswerIds = expanded)
                        if (event.answerId !in expanded) {
                            localState = localState.copy(
                                answerScrollOffsets = localState.answerScrollOffsets + (event.answerId to 0),
                                answerScrollProgress = localState.answerScrollProgress + (event.answerId to 0f),
                            )
                        }
                        currentSession?.id?.let {
                            readingRepository.saveExpandedAnswers(
                                it,
                                expanded,
                                event.answerId.takeIf { answerId -> answerId !in expanded },
                            )
                        }
                    }
                    is DialogEvent.SaveAnswerOffset -> {
                        localState = localState.copy(
                            answerScrollOffsets = localState.answerScrollOffsets + (event.answerId to event.offset),
                            answerScrollProgress = localState.answerScrollProgress + (event.answerId to event.progress),
                        )
                        currentSession?.id?.let {
                            readingRepository.saveAnswerOffset(it, event.answerId, event.offset, event.progress)
                        }
                    }
                    is DialogEvent.SaveConversationOffset -> {
                        localState = localState.copy(
                            conversationScrollKey = event.itemId,
                            conversationScrollOffset = event.offset,
                            conversationScrollProgress = event.progress,
                        )
                        currentSession?.id?.let {
                            readingRepository.saveConversationOffset(it, event.itemId, event.offset, event.progress)
                        }
                    }
                    is DialogEvent.RenameSession -> {
                        if (resolveSessionId(event.sessionId) != null) {
                            renameTitle = currentSession?.title.orEmpty()
                        }
                    }
                    is DialogEvent.ExportSession -> resolveSessionId(event.sessionId)?.let { sessionId ->
                        exportSession(sessionId, "会话已整理为 Markdown 并复制。")
                    }
                    is DialogEvent.ArchiveSession -> {
                        resolveSessionId(event.sessionId)?.let(viewModel::archiveSession)
                        localState = uiState.copy(isMoreMenuOpen = false)
                    }
                    is DialogEvent.DeleteSession -> {
                        resolveSessionId(event.sessionId)?.let { sessionId ->
                            viewModel.deleteSession(sessionId)
                            readingRepository.deleteSession(sessionId)
                        }
                        localState = uiState.copy(isMoreMenuOpen = false)
                    }
                    DialogEvent.OpenArchivedSessions -> {
                        showArchivedSessions = !showArchivedSessions
                        localState = uiState.copy(activeOverlay = DialogOverlayType.DRAWER_SESSIONS)
                    }
                    DialogEvent.SaveOrOrganizeArtifacts -> currentSession?.id?.let { sessionId ->
                        scope.launch {
                            val result = viewModel.saveConversationAsArtifact(sessionId)
                            Toast.makeText(context, artifactSaveMessage(result), Toast.LENGTH_SHORT).show()
                        }
                    }
                    DialogEvent.AddFileAttachment -> attachmentLauncher.launch(
                        arrayOf(
                            "text/*",
                            "application/json",
                            "application/pdf",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        ),
                    )
                    DialogEvent.SelectMaterials -> {
                        scope.launch {
                            val (materials, personalContexts) = viewModel.loadAvailableConversationContext()
                            val selected = viewModel.currentConversationContextSelections()
                                .associateBy { it.sourceType to it.sourceId }
                            val materialCandidates = materials.map { material ->
                                val key = ContextSourceType.MATERIAL to material.id
                                val previous = selected[key]?.takeIf {
                                    it.expectedSourceHash == material.contentHash &&
                                        it.expectedSourceUpdatedAt == material.updatedAt
                                }
                                DialogContextCandidate(
                                    sourceType = ContextSourceType.MATERIAL,
                                    sourceId = material.id,
                                    title = material.title,
                                    content = previous?.content ?: material.content,
                                    sourceKind = material.sourceType,
                                    sourceLocator = material.sourceLocator,
                                    expectedSourceHash = material.contentHash,
                                    expectedSourceUpdatedAt = material.updatedAt,
                                    sensitive = material.sensitive,
                                    selected = previous != null,
                                    selectionOrder = previous?.confirmationOrder,
                                    sensitiveConfirmed = previous?.sensitiveConfirmed == true,
                                )
                            }
                            val personalCandidates = personalContexts.map { personal ->
                                val key = ContextSourceType.PERSONAL_CONTEXT to personal.id
                                val previous = selected[key]?.takeIf {
                                    it.expectedSourceHash == personal.contentHash &&
                                        it.expectedSourceUpdatedAt == personal.updatedAt
                                }
                                DialogContextCandidate(
                                    sourceType = ContextSourceType.PERSONAL_CONTEXT,
                                    sourceId = personal.id,
                                    title = personal.title,
                                    content = previous?.content ?: personal.content,
                                    sourceKind = "personal_context",
                                    expectedSourceHash = personal.contentHash,
                                    expectedSourceUpdatedAt = personal.updatedAt,
                                    sensitive = personal.sensitive,
                                    selected = previous != null,
                                    selectionOrder = previous?.confirmationOrder,
                                    sensitiveConfirmed = previous?.sensitiveConfirmed == true,
                                )
                            }
                            val skillKnowledgeCandidates = selected.values
                                .filter { it.sourceType == ContextSourceType.SKILL_KNOWLEDGE }
                                .sortedBy { it.confirmationOrder }
                                .map { previous ->
                                    DialogContextCandidate(
                                        sourceType = ContextSourceType.SKILL_KNOWLEDGE,
                                        sourceId = previous.sourceId,
                                        title = previous.title,
                                        content = previous.content,
                                        sourceKind = previous.sourceKind,
                                        sourceLocator = previous.sourceLocator,
                                        expectedSourceHash = previous.expectedSourceHash,
                                        expectedSourceUpdatedAt = 0L,
                                        sensitive = false,
                                        selected = true,
                                        selectionOrder = previous.confirmationOrder,
                                        sensitiveConfirmed = false,
                                    )
                                }
                            val candidates =
                                materialCandidates + personalCandidates + skillKnowledgeCandidates
                            contextConfirmation = DialogContextState(candidates)
                        }
                    }
                    DialogEvent.ViewReferenceContent -> showReferenceDialog = true
                    else -> localState = reduceDialogLocalState(uiState, event)
                }
            },
            modifier = modifier,
        )
    }

    renameTitle?.let { currentTitle ->
        AlertDialog(
            onDismissRequest = { renameTitle = null },
            title = { Text("重命名会话") },
            text = {
                TextField(
                    value = currentTitle,
                    onValueChange = { renameTitle = it },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = currentTitle.isNotBlank(),
                    onClick = {
                        currentSession?.id?.let { sessionId ->
                            viewModel.renameSession(sessionId, currentTitle.trim())
                        }
                        renameTitle = null
                    },
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTitle = null }) {
                    Text("取消")
                }
            },
        )
    }

    contextConfirmation?.takeUnless { showLifeKnowledge }?.let { state ->
        DialogContextSelectionDialog(
            state = state,
            showSensitiveReminder = appPreferences.confirmSensitiveContext,
            onDismiss = { contextConfirmation = null },
            onChange = { candidate ->
                contextConfirmation = updateDialogContextCandidate(state, candidate)
            },
            onOpenLifeKnowledge = if (lifeKnowledge != null) ({ showLifeKnowledge = true }) else null,
            lifeAutoSearch = lifeAutoSearch,
            onLifeAutoSearchChange = if (lifeKnowledge != null) ({ enabled -> lifeAutoSearch = enabled }) else null,
            onConfirm = {
                val selections = state.selectedItems.map { candidate ->
                    ConversationContextSelection(
                        sourceType = candidate.sourceType,
                        sourceId = candidate.sourceId,
                        title = candidate.title,
                        content = candidate.content,
                        sourceKind = candidate.sourceKind,
                        sourceLocator = candidate.sourceLocator,
                        expectedSourceHash = candidate.expectedSourceHash,
                        expectedSourceUpdatedAt = candidate.expectedSourceUpdatedAt,
                        confirmationOrder = requireNotNull(candidate.selectionOrder),
                        // 勾选某项资料本身就是用户对“本次发送”的明确授权，不再二次打钩。
                        networkAllowed = true,
                        sensitive = candidate.sensitive,
                        sensitiveConfirmed = candidate.sensitiveConfirmed,
                    )
                }
                if (viewModel.confirmConversationContext(selections)) {
                    contextConfirmation = null
                    Toast.makeText(context, "已保存下一次请求的参考内容。", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    if (showLifeKnowledge && lifeKnowledge != null) {
        LifeKnowledgeDialog(lifeKnowledge, selectedCount = lifeConfirmation?.question?.excerpts?.size ?: lifeSelection.size,
            onSelected = { excerpt ->
                val preview = lifeConfirmation
                val next = (preview?.question?.excerpts ?: lifeSelection) + excerpt
                next.withinLifeExcerptBudget().also { accepted ->
                    if (accepted) {
                        lifeSelection += excerpt
                        if (preview != null) lifeConfirmation = preview.copy(question = preview.question.copy(excerpts = next))
                    }
                }
            }, onDismiss = {
                showLifeKnowledge = false
                if (lifeSelection.isNotEmpty()) contextConfirmation = null
            }, onOpened = {
            showLifeKnowledge = false
            contextConfirmation = null
        })
    }

    if (lifeLookup != null && lifeReadingReference == null) {
        AlertDialog(onDismissRequest = { lifeLookup = null }, title = { Text("正在查找 Life 资料") },
            confirmButton = { TextButton(onClick = { lifeLookup = null }) { Text("返回") } })
    }
    if (lifeKnowledge != null && !showLifeKnowledge && lifeReadingReference == null) lifeConfirmation?.let { preview ->
        val question = preview.question
        LifeSendConfirmation(question, uiState.activeRoles, lifeSendBusy, notice = preview.notice,
            onChange = { next ->
                lifeConfirmation = preview.copy(question = next)
                lifeSelection = lifeSelection.filter { it in next.excerpts }
            },
            onDismiss = { lifeConfirmation = null },
            onAdd = { showLifeKnowledge = true },
            onSendNormally = if (preview.automatic) ({
                if (viewModel.currentSessionId.value == question.sessionId &&
                    localState.composerState.inputText.trim() == question.question && sendOrdinary(question.question)
                ) {
                    lifeSelection = emptyList()
                    lifeConfirmation = null
                }
            }) else null,
            onConfirm = {
                if (!lifeSendBusy && uiState.composerState.inputText.trim() == question.question) {
                    lifeSendBusy = true
                    scope.launch {
                        try {
                            if (viewModel.askLifeQuestion(question, lifeKnowledge)) {
                                lifeSelection = emptyList()
                                lifeConfirmation = null
                                if (localState.composerState.inputText.trim() == question.question) {
                                    localState = localState.copy(composerState = clearComposerAfterSubmission(localState.composerState))
                                }
                            }
                        } finally {
                            lifeSendBusy = false
                        }
                    }
                }
            })
    }

    if (lifeReadingReference != null) key(lifeReadingReference) {
        val reference = lifeReadingReference
        val loaded by produceState<LifeReadingPreview?>(null, lifeKnowledge) {
            value = LifeReadingPreview(lifeKnowledge?.readReference(reference))
        }
        var readingError by remember { mutableStateOf<String?>(null) }
        val readingExcerpt = loaded?.excerpt
        AlertDialog(
            onDismissRequest = { onLifeReadingDismiss(reference, true) },
            title = { Text("用见域提问") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val excerpt = readingExcerpt
                    when {
                        loaded == null -> Text("正在复核 Life 片段…")
                        excerpt == null -> Text("笔记已变化或暂时无法读取，请返回 Life 重新选取。")
                        else -> {
                            Text(excerpt.citation.title, style = MaterialTheme.typography.titleSmall)
                            Text(excerpt.text)
                        }
                    }
                    readingError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(onClick = { onLifeReadingDismiss(reference, true) }) { Text("返回 Life") } },
            confirmButton = {
                TextButton(enabled = readingExcerpt != null && currentSession != null && !isGenerating, onClick = {
                    val excerpt = readingExcerpt ?: return@TextButton
                    val next = lifeSelection + excerpt
                    when {
                        lifeSelection.any { it.citation == excerpt.citation } -> onLifeReadingDismiss(reference, false)
                        !next.withinLifeExcerptBudget() -> readingError = "当前对话的 Life 片段已达本轮上限。"
                        else -> {
                            lifeSelection = next
                            onLifeReadingDismiss(reference, false)
                        }
                    }
                }) { Text("选入本轮") }
            },
        )
    }

    if (lifeKnowledge != null) lifeNoteDraft?.let { draft ->
        LifeNoteSaveDialog(draft, lifeNoteOptions, saveOptionsBusy, saveNoteBusy, saveNoteError,
            onEdit = { lifeNoteDraft = it; saveNoteError = null }, onReload = { saveOptionsRetry++ },
            onDismiss = { lifeNoteDraft = null; lifeNoteOptions = null; saveNoteError = null },
            onSave = save@{
                if (saveNoteBusy) return@save
                val options = lifeNoteOptions ?: return@save
                saveNoteBusy = true
                scope.launch {
                    try {
                        when (val result = lifeKnowledge.saveNote(draft, options.libraryEpoch)) {
                            is SaveLifeNote.Saved -> {
                                lifeNoteDraft = null
                                lifeNoteOptions = null
                                savedLifeNote = result.noteId
                            }
                            is SaveLifeNote.Failed -> saveNoteError = result.message
                        }
                    } finally { saveNoteBusy = false }
                }
            },
        )
    }
    if (lifeKnowledge != null) savedLifeNote?.let { noteId ->
        AlertDialog(onDismissRequest = { savedLifeNote = null }, title = { Text("已保存到 Life") },
            dismissButton = { TextButton(onClick = { savedLifeNote = null }) { Text("完成") } },
            confirmButton = { TextButton(onClick = { savedLifeNote = null; lifeKnowledge.openSavedNote(noteId) }) { Text("查看笔记") } })
    }

    if (showReferenceDialog) {
        val selected = viewModel.currentActiveConversationContextSelections()
        AlertDialog(
            onDismissRequest = { showReferenceDialog = false },
            title = { Text("本次参考内容") },
            text = {
                Text(
                    if (selected.isEmpty()) "当前没有选择资料、个人背景或 Skill 资料。"
                    else selected.joinToString("\n\n") { "${it.title}\n${it.content.take(300)}" },
                )
            },
            confirmButton = { TextButton(onClick = { showReferenceDialog = false }) { Text("关闭") } },
        )
    }

    messageActionId?.let { messageId ->
        val item = uiState.messages.firstOrNull { it.id == messageId }
        val reply = (item as? DialogMessageItem.SkillMessage)?.takeIf { it.canSaveLifeNote && lifeKnowledge != null }
        val content = when (item) {
            is DialogMessageItem.UserMessage -> item.text
            is DialogMessageItem.SkillMessage -> item.text
            null -> null
        }
        AlertDialog(
            onDismissRequest = { messageActionId = null },
            title = { Text("消息操作") },
            text = reply?.let { answer -> {
                TextButton(onClick = {
                    lifeNoteDraft = answer.lifeNoteDraft(contentEpoch)
                    lifeNoteOptions = null
                    saveNoteError = null
                    messageActionId = null
                }) { Text("保存为 Life 笔记") }
            } },
            confirmButton = {
                TextButton(onClick = {
                    if (content != null) clipboard.setText(AnnotatedString(content))
                    messageActionId = null
                }) { Text("复制") }
            },
            dismissButton = if (messageId.toLongOrNull()?.let { it > 0 } == true) ({
                TextButton(onClick = {
                    scope.launch {
                        val result = viewModel.saveMessageAsArtifact(messageId.toLongOrNull() ?: 0L)
                        Toast.makeText(context, artifactSaveMessage(result), Toast.LENGTH_SHORT).show()
                    }
                    messageActionId = null
                }) { Text("保存为成果") }
            }) else null,
        )
    }
}

internal data class DialogContextCandidate(
    val sourceType: ContextSourceType,
    val sourceId: String,
    val title: String,
    val content: String,
    val sourceKind: String = "",
    val sourceLocator: String? = null,
    val expectedSourceHash: String,
    val expectedSourceUpdatedAt: Long,
    val sensitive: Boolean,
    val selected: Boolean = false,
    val selectionOrder: Int? = null,
    val sensitiveConfirmed: Boolean = false,
    val expanded: Boolean = false,
)

internal data class DialogContextState(
    val candidates: List<DialogContextCandidate>,
) {
    val selectedItems: List<DialogContextCandidate>
        get() = candidates
            .filter { it.selected }
            .sortedBy { it.selectionOrder ?: Int.MAX_VALUE }
}

internal fun updateDialogContextCandidate(
    state: DialogContextState,
    candidate: DialogContextCandidate,
): DialogContextState {
    val current = state.candidates.firstOrNull {
        it.sourceType == candidate.sourceType && it.sourceId == candidate.sourceId
    } ?: return state
    val normalized = when {
        candidate.selected && !current.selected -> candidate.copy(
            selectionOrder = (state.candidates.mapNotNull { it.selectionOrder }.maxOrNull() ?: -1) + 1,
        )
        !candidate.selected -> candidate.copy(selectionOrder = null)
        else -> candidate.copy(selectionOrder = current.selectionOrder)
    }
    return state.copy(
        candidates = state.candidates.map {
            if (it.sourceType == normalized.sourceType && it.sourceId == normalized.sourceId) {
                normalized
            } else {
                it
            }
        },
    )
}

@Composable
internal fun DialogContextSelectionDialog(
    state: DialogContextState,
    showSensitiveReminder: Boolean,
    onDismiss: () -> Unit,
    onChange: (DialogContextCandidate) -> Unit,
    onOpenLifeKnowledge: (() -> Unit)? = null,
    lifeAutoSearch: Boolean = false,
    onLifeAutoSearchChange: ((Boolean) -> Unit)? = null,
    onConfirm: () -> Unit,
) {
    val hasIncompleteSelection = state.selectedItems.any { candidate ->
        candidate.content.isBlank() ||
            (candidate.sensitive && !candidate.sensitiveConfirmed)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择本次参考内容") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (onOpenLifeKnowledge != null) {
                    TextButton(onClick = onOpenLifeKnowledge) { Text("Life 笔记") }
                }
                if (onLifeAutoSearchChange != null) {
                    Row(Modifier.fillMaxWidth().toggleable(lifeAutoSearch, role = Role.Checkbox,
                        onValueChange = onLifeAutoSearchChange).padding(vertical = 8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Checkbox(lifeAutoSearch, onCheckedChange = null)
                        Text("自动找 Life 资料")
                    }
                }
                Text(
                    "资料和个人背景沿用现有确认规则；Skill 资料只会在你主动“带入当前会话”后出现在这里。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.candidates.isEmpty()) {
                    Text("当前没有可选的活跃资料、个人背景或已带入的 Skill 资料。")
                }
                state.candidates.forEach { candidate ->
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Checkbox(
                                checked = candidate.selected,
                                onCheckedChange = {
                                    onChange(
                                        candidate.copy(
                                            selected = !candidate.selected,
                                            sensitiveConfirmed = if (candidate.selected) {
                                                false
                                            } else {
                                                candidate.sensitiveConfirmed
                                            },
                                        )
                                    )
                                },
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onChange(candidate.copy(expanded = !candidate.expanded))
                                    }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(candidate.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    when (candidate.sourceType) {
                                        ContextSourceType.MATERIAL -> "资料"
                                        ContextSourceType.PERSONAL_CONTEXT -> "个人背景"
                                        ContextSourceType.SKILL_KNOWLEDGE -> "Skill 资料"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                Text(
                                    if (candidate.expanded) "点击收起内容" else "点击展开内容",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        if (candidate.expanded) {
                            if (candidate.sensitive && !candidate.selected) {
                                Text(
                                    "敏感内容已隐藏；选中后可以查看并确认。",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (candidate.sourceType == ContextSourceType.SKILL_KNOWLEDGE) {
                                Text(
                                    candidate.content,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                OutlinedTextField(
                                    value = candidate.content,
                                    onValueChange = { onChange(candidate.copy(content = it)) },
                                    label = { Text("本次发送的正文或摘录") },
                                    minLines = 3,
                                )
                            }
                        } else {
                            Text(
                                if (candidate.sensitive) {
                                    "敏感内容已隐藏；选中后查看并确认。"
                                } else {
                                    candidate.content.lineSequence().firstOrNull().orEmpty().take(120)
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        if (candidate.selected && candidate.sensitive) {
                            if (showSensitiveReminder) {
                                Text(
                                    "这项内容标记为敏感；请确认本次确实需要发送。",
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            Row {
                                Checkbox(
                                    checked = candidate.sensitiveConfirmed,
                                    onCheckedChange = {
                                        onChange(candidate.copy(sensitiveConfirmed = it))
                                    },
                                )
                                Text(
                                    "我已查看并确认发送敏感内容",
                                    modifier = Modifier.padding(top = 12.dp),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !hasIncompleteSelection) { Text("确认选择") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun artifactSaveMessage(result: com.elio.jianyu.domain.RepositoryResult<*>) = when (result) {
    is com.elio.jianyu.domain.RepositoryResult.Success -> if (result.idempotent) "该内容已保存为成果。" else "已保存为正式成果。"
    is com.elio.jianyu.domain.RepositoryResult.Failure -> "成果保存失败，请稍后重试。"
}

private fun materialAttachMessage(result: com.elio.jianyu.domain.RepositoryResult<*>) = when (result) {
    is com.elio.jianyu.domain.RepositoryResult.Success -> "资料已加入当前对话。"
    is com.elio.jianyu.domain.RepositoryResult.Failure ->
        "资料读取或保存失败；当前支持文本、Markdown、CSV、JSON、HTML 和 DOCX。"
}

/** 仅处理页面局部交互，不伪造或修改真实业务数据。 */
internal fun reduceDialogLocalState(
    currentState: DialogUiState,
    event: DialogEvent,
): DialogUiState = when (event) {
    is DialogEvent.SetDrawerOpen -> currentState.copy(
        activeOverlay = if (event.open) DialogOverlayType.DRAWER_SESSIONS else DialogOverlayType.NONE,
    )
    is DialogEvent.SetOverlay -> currentState.copy(activeOverlay = event.overlay)
    DialogEvent.DismissOverlay -> currentState.copy(activeOverlay = DialogOverlayType.NONE)
    DialogEvent.ToggleMoreMenu -> currentState.copy(isMoreMenuOpen = !currentState.isMoreMenuOpen)
    DialogEvent.DismissMoreMenu -> currentState.copy(isMoreMenuOpen = false)
    is DialogEvent.InputTextChanged -> currentState.copy(
        composerState = currentState.composerState.copy(inputText = event.text),
    )
    DialogEvent.ClickPlusButton -> currentState.copy(
        activeOverlay = DialogOverlayType.SHEET_COMPOSER_PLUS_MENU,
    )
    DialogEvent.ClickAtButton -> currentState.copy(
        activeOverlay = DialogOverlayType.SHEET_TARGET_ROLE_SELECT,
    )
    is DialogEvent.SelectReplyTargetRole -> currentState.copy(
        composerState = currentState.composerState.copy(
            targetRole = event.role,
            isMultiRoleAnswer = false,
        ),
        activeOverlay = DialogOverlayType.NONE,
    )
    DialogEvent.SelectMultiRoleAnswer -> currentState.copy(
        composerState = currentState.composerState.copy(
            targetRole = null,
            isMultiRoleAnswer = true,
        ),
        activeOverlay = DialogOverlayType.NONE,
    )
    DialogEvent.ClearReplyTargetRole -> currentState.copy(
        composerState = currentState.composerState.copy(
            targetRole = null,
            isMultiRoleAnswer = false,
        ),
    )
    is DialogEvent.ClickSkillCard -> {
        val role = currentState.activeRoles.firstOrNull { it.id == event.skillId }
        if (role == null) {
            currentState
        } else {
            currentState.copy(
                activeOverlay = DialogOverlayType.SHEET_SKILL_DETAIL,
                selectedSkillDetail = SkillRoleDetailUiModel(
                    role = role,
                    isInCurrentSession = true,
                    fullDescription = role.shortDescription,
                    capabilities = emptyList(),
                ),
            )
        }
    }
    DialogEvent.ClickAddSkillCard -> currentState.copy(
        activeOverlay = DialogOverlayType.SHEET_ADD_SKILL,
    )
    is DialogEvent.SearchSessions -> currentState.copy(
        drawerData = currentState.drawerData.copy(searchQuery = event.query),
    )
    is DialogEvent.SearchSkillsToAdd -> currentState.copy(
        addSkillCatalog = currentState.addSkillCatalog.copy(searchQuery = event.query),
    )
    else -> currentState
}

/** @ 点名与多角色选择只作用于当前一次请求，发送后必须复位。 */
internal fun clearComposerAfterSubmission(state: DialogComposerState): DialogComposerState =
    clearComposerReplySelection(state).copy(inputText = "")

/** 切换会话或移除被点名角色时保留草稿，只清除本次回复范围。 */
internal fun clearComposerReplySelection(state: DialogComposerState): DialogComposerState =
    state.copy(
        targetRole = null,
        isMultiRoleAnswer = false,
    )
