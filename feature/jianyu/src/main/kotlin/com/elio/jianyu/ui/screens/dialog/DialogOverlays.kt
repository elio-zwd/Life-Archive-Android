package com.elio.jianyu.ui.screens.dialog

import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import com.elio.jianyu.domain.ChatSession
import com.elio.jianyu.domain.LifeKnowledge
import com.elio.jianyu.domain.SaveLifeNote
import com.elio.jianyu.viewmodel.ConversationSession as RoundtableViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class DialogOverlays {
    val saveNoteError = mutableStateOf<String?>(null)
    val savedLifeNote = mutableStateOf<String?>(null)
    val saveNoteBusy = mutableStateOf(false)
    val saveOptionsBusy = mutableStateOf(false)
    val saveOptionsRetry = mutableStateOf(0)

    val renameTitle = mutableStateOf<String?>(null)
    val contextConfirmation = mutableStateOf<DialogContextState?>(null)

    val showReferenceDialog = mutableStateOf(false)
    val messageActionId = mutableStateOf<String?>(null)
}

@Composable
internal fun SessionRenameDialog(overlays: DialogOverlays, currentSession: ChatSession?, viewModel: RoundtableViewModel) {
    var renameTitle by overlays.renameTitle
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
}

@Composable
internal fun DialogMessageActions(
    overlays: DialogOverlays,
    viewModel: RoundtableViewModel,
    localModel: DialogStateViewModel,
    uiState: DialogUiState,
    contentEpoch: String,
    lifeKnowledge: LifeKnowledge?,
    scope: CoroutineScope,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var lifeNoteDraft by localModel.lifeNoteDraft
    var lifeNoteOptions by localModel.lifeNoteOptions
    var saveNoteError by overlays.saveNoteError
    var savedLifeNote by overlays.savedLifeNote
    var saveNoteBusy by overlays.saveNoteBusy
    var saveOptionsBusy by overlays.saveOptionsBusy
    var saveOptionsRetry by overlays.saveOptionsRetry
    var showReferenceDialog by overlays.showReferenceDialog
    var messageActionId by overlays.messageActionId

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

internal fun artifactSaveMessage(result: com.elio.jianyu.domain.RepositoryResult<*>) = when (result) {
    is com.elio.jianyu.domain.RepositoryResult.Success -> if (result.idempotent) "该内容已保存为成果。" else "已保存为正式成果。"
    is com.elio.jianyu.domain.RepositoryResult.Failure -> "成果保存失败，请稍后重试。"
}
