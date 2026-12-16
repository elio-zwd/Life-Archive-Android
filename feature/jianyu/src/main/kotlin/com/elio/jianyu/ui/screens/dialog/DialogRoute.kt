package com.elio.jianyu.ui.screens.dialog

import android.widget.Toast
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.elio.jianyu.ui.lifecycle.sessionCoroutineScope as rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import com.elio.jianyu.domain.LifeQuestion
import com.elio.jianyu.domain.LifeReadingReference
import com.elio.jianyu.domain.LifeSuggestions
import com.elio.jianyu.domain.OpenLifeNote
import com.elio.jianyu.profile.UserAvatarSnapshot
import com.elio.jianyu.execution.SearchMode
import com.elio.jianyu.skill.catalog.OfficialSkillCatalog
import com.elio.jianyu.ui.components.LocalUserAvatarImage
import com.elio.jianyu.ui.LocalLifeKnowledge
import com.elio.jianyu.viewmodel.ConversationSession as RoundtableViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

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
    val overlays = remember { DialogOverlays() }
    val selection = remember(currentSession?.id, contentEpoch) { DialogLifeSelection() }
    val savedLifeNote by overlays.savedLifeNote
    var saveOptionsBusy by overlays.saveOptionsBusy
    val saveOptionsRetry by overlays.saveOptionsRetry
    var showArchivedSessions by remember { mutableStateOf(false) }
    var renameTitle by overlays.renameTitle
    var contextConfirmation by overlays.contextConfirmation
    val lifeKnowledge = LocalLifeKnowledge.current
    var showLifeKnowledge by selection.showLifeKnowledge
    var lifeSelection by selection.lifeSelection
    var lifeAutoSearch by selection.lifeAutoSearch
    var lifeLookup by selection.lifeLookup
    var lifeConfirmation by selection.lifeConfirmation
    var showReferenceDialog by overlays.showReferenceDialog
    var messageActionId by overlays.messageActionId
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
                            contextConfirmation = dialogContextState(
                                materials, personalContexts, viewModel.currentConversationContextSelections(),
                            )
                        }
                    }
                    DialogEvent.ViewReferenceContent -> showReferenceDialog = true
                    else -> localState = reduceDialogLocalState(uiState, event)
                }
            },
            modifier = modifier,
        )
    }

    SessionRenameDialog(overlays, currentSession, viewModel)
    DialogLifePrompts(
        selection, overlays, viewModel, localModel, uiState, lifeKnowledge, lifeReadingReference,
        onLifeReadingDismiss, currentSession, isGenerating, appPreferences.confirmSensitiveContext,
        scope, ::sendOrdinary,
    )
    DialogMessageActions(overlays, viewModel, localModel, uiState, contentEpoch, lifeKnowledge, scope)
}

private fun materialAttachMessage(result: com.elio.jianyu.domain.RepositoryResult<*>) = when (result) {
    is com.elio.jianyu.domain.RepositoryResult.Success -> "资料已加入当前对话。"
    is com.elio.jianyu.domain.RepositoryResult.Failure ->
        "资料读取或保存失败；当前支持文本、Markdown、CSV、JSON、HTML 和 DOCX。"
}
