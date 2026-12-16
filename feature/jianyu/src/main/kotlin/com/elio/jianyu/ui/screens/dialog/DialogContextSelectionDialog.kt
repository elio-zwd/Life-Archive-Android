package com.elio.jianyu.ui.screens.dialog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.elio.jianyu.domain.ContextSourceType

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
