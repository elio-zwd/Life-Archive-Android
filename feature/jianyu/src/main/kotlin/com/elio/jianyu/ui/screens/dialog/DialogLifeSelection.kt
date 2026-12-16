package com.elio.jianyu.ui.screens.dialog

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.elio.jianyu.domain.ChatSession
import com.elio.jianyu.domain.LifeExcerpt
import com.elio.jianyu.domain.LifeKnowledge
import com.elio.jianyu.domain.LifeQuestion
import com.elio.jianyu.domain.LifeReadingReference
import com.elio.jianyu.domain.withinLifeExcerptBudget
import com.elio.jianyu.viewmodel.ConversationSession as RoundtableViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal data class LifePreview(val question: LifeQuestion, val automatic: Boolean = false, val notice: String? = null)

private data class LifeReadingPreview(val excerpt: LifeExcerpt?)

/** 会话或资料库代次变化时，丢弃上一轮的选择和发送确认。 */
internal class DialogLifeSelection {
    val showLifeKnowledge = mutableStateOf(false)
    val lifeSelection = mutableStateOf(emptyList<LifeExcerpt>())
    val lifeAutoSearch = mutableStateOf(false)
    val lifeLookup = mutableStateOf<LifeQuestion?>(null)
    val lifeConfirmation = mutableStateOf<LifePreview?>(null)
    val lifeSendBusy = mutableStateOf(false)

    /** 自动推荐只存在于预览中。手选时按预览总量校验，通过后才同时更新两处。 */
    fun addExcerpt(excerpt: LifeExcerpt): Boolean {
        val preview = lifeConfirmation.value
        val next = (preview?.question?.excerpts ?: lifeSelection.value) + excerpt
        if (!next.withinLifeExcerptBudget()) return false
        lifeSelection.value += excerpt
        if (preview != null) lifeConfirmation.value = preview.copy(question = preview.question.copy(excerpts = next))
        return true
    }

    fun changePreview(preview: LifePreview, next: LifeQuestion) {
        lifeConfirmation.value = preview.copy(question = next)
        lifeSelection.value = lifeSelection.value.filter { it in next.excerpts }
    }
}

@Composable
internal fun DialogLifePrompts(
    selection: DialogLifeSelection,
    overlays: DialogOverlays,
    viewModel: RoundtableViewModel,
    localModel: DialogStateViewModel,
    uiState: DialogUiState,
    lifeKnowledge: LifeKnowledge?,
    lifeReadingReference: LifeReadingReference?,
    onLifeReadingDismiss: (LifeReadingReference, Boolean) -> Unit,
    currentSession: ChatSession?,
    isGenerating: Boolean,
    showSensitiveReminder: Boolean,
    scope: CoroutineScope,
    sendOrdinary: (String) -> Boolean,
) {
    val context = LocalContext.current
    var localState by localModel.state
    var contextConfirmation by overlays.contextConfirmation
    var showLifeKnowledge by selection.showLifeKnowledge
    var lifeSelection by selection.lifeSelection
    var lifeAutoSearch by selection.lifeAutoSearch
    var lifeLookup by selection.lifeLookup
    var lifeConfirmation by selection.lifeConfirmation
    var lifeSendBusy by selection.lifeSendBusy

    contextConfirmation?.takeUnless { showLifeKnowledge }?.let { state ->
        DialogContextSelectionDialog(
            state = state,
            showSensitiveReminder = showSensitiveReminder,
            onDismiss = { contextConfirmation = null },
            onChange = { candidate ->
                contextConfirmation = updateDialogContextCandidate(state, candidate)
            },
            onOpenLifeKnowledge = if (lifeKnowledge != null) ({ showLifeKnowledge = true }) else null,
            lifeAutoSearch = lifeAutoSearch,
            onLifeAutoSearchChange = if (lifeKnowledge != null) ({ enabled -> lifeAutoSearch = enabled }) else null,
            onConfirm = {
                val selections = state.confirmedSelections()
                if (viewModel.confirmConversationContext(selections)) {
                    contextConfirmation = null
                    Toast.makeText(context, "已保存下一次请求的参考内容。", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    if (showLifeKnowledge && lifeKnowledge != null) {
        LifeKnowledgeDialog(lifeKnowledge, selectedCount = lifeConfirmation?.question?.excerpts?.size ?: lifeSelection.size,
            onSelected = selection::addExcerpt,
            onDismiss = {
                showLifeKnowledge = false
                if (lifeSelection.isNotEmpty()) contextConfirmation = null
            },
            onOpened = {
                showLifeKnowledge = false
                contextConfirmation = null
            },
        )
    }

    if (lifeLookup != null && lifeReadingReference == null) {
        AlertDialog(onDismissRequest = { lifeLookup = null }, title = { Text("正在查找 Life 资料") },
            confirmButton = { TextButton(onClick = { lifeLookup = null }) { Text("返回") } })
    }
    if (lifeKnowledge != null && !showLifeKnowledge && lifeReadingReference == null) lifeConfirmation?.let { preview ->
        val question = preview.question
        LifeSendConfirmation(question, uiState.activeRoles, lifeSendBusy, notice = preview.notice,
            onChange = { next -> selection.changePreview(preview, next) },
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
}
