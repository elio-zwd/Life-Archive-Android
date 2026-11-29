package com.elio.jianyu.ui.screens.dialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.elio.jianyu.domain.LifeNoteDraft
import com.elio.jianyu.domain.LifeNoteKind
import com.elio.jianyu.domain.LifeNoteOptions
import java.util.UUID

internal fun DialogMessageItem.SkillMessage.lifeNoteDraft(contentEpoch: String): LifeNoteDraft {
    val noteId = UUID.nameUUIDFromBytes("life-note:${contentEpoch}:$id".toByteArray(Charsets.UTF_8)).toString()
    val title = text.lineSequence().map { it.trim().trimStart('#', '>', ' ') }
        .firstOrNull { line -> line.any(Char::isLetterOrDigit) }?.take(72)?.trimEnd { it.isHighSurrogate() } ?: "见域回复"
    val fileName = title.replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), " ").trim().trimEnd('.')
    return LifeNoteDraft(noteId, title, "见域 - $fileName", text)
}

internal val DialogMessageItem.SkillMessage.canSaveLifeNote: Boolean
    get() = !isStreaming && answerStatus == DialogAnswerStatus.COMPLETED && text.isNotBlank()

@Composable
internal fun LifeNoteSaveDialog(
    draft: LifeNoteDraft,
    options: LifeNoteOptions?,
    loading: Boolean,
    busy: Boolean,
    error: String?,
    onEdit: (LifeNoteDraft) -> Unit,
    onReload: () -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("保存为 Life 笔记") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(draft.title, { onEdit(draft.copy(title = it)) }, Modifier.fillMaxWidth().testTag("life_note_title"),
                    label = { Text("标题") }, singleLine = true, enabled = !busy)
                OutlinedTextField(draft.fileName, { onEdit(draft.copy(fileName = it)) }, Modifier.fillMaxWidth().testTag("life_note_filename"),
                    label = { Text("文件名") }, singleLine = true, enabled = !busy)
                if (loading) Text("正在读取 Life 分类…")
                else if (options == null) TextButton(onClick = onReload) { Text("重试读取分类") }
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LifeNoteChoice(draft.topic ?: "待整理", listOf<String?>(null) + options.topics,
                        { it ?: "待整理" }, !busy) { onEdit(draft.copy(topic = it)) }
                    val kindLabel: (LifeNoteKind) -> String = { if (it == LifeNoteKind.PERSONAL) "个人笔记" else "视频摘记" }
                    LifeNoteChoice(kindLabel(draft.kind), LifeNoteKind.entries, kindLabel, !busy) { onEdit(draft.copy(kind = it)) }
                }
                OutlinedTextField(draft.body, { onEdit(draft.copy(body = it)) }, Modifier.fillMaxWidth().testTag("life_note_body"),
                    label = { Text("正文（Markdown）") }, minLines = 4, maxLines = 9, enabled = !busy)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = !busy && options != null && draft.title.isNotBlank() && draft.fileName.isNotBlank() && draft.body.isNotBlank()) {
                Text(if (busy) "正在保存…" else "确认保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun <T> LifeNoteChoice(label: String, options: List<T>, display: (T) -> String, enabled: Boolean, onChoose: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, enabled = enabled) { Text(label) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(display(option)) }, onClick = { expanded = false; onChoose(option) })
            }
        }
    }
}
