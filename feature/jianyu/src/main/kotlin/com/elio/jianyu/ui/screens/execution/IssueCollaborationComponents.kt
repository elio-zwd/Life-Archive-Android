package com.elio.jianyu.ui.screens.execution

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.elio.jianyu.ui.automation.JianyuAutomationTags
import com.elio.jianyu.ui.components.JianyuStateCard

@Composable
internal fun IssueCollaborationSection(
    state: IssueCollaborationUiState,
    contextConfirmed: Boolean,
    onInputChanged: (String) -> Unit,
    onSubmitStandard: () -> Unit = {},
    onOpenDirected: () -> Unit,
    onOpenCross: () -> Unit,
    onDismissDialog: () -> Unit,
    onToggleParticipant: (String) -> Unit,
    onToggleMessage: (Long) -> Unit,
    onOpenContext: () -> Unit,
    onConfirmDirected: () -> Unit,
    onConfirmCross: () -> Unit,
    onRetryFailed: (String) -> Unit,
    onSynthesize: (String) -> Unit,
    onRetrySynthesis: (String) -> Unit,
    onStop: (String) -> Unit,
    showComposer: Boolean = true,
) {
    when (state) {
        IssueCollaborationUiState.Loading -> Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator()
                Text("正在从 Room 恢复正式阵容与协作状态")
            }
        }
        is IssueCollaborationUiState.Failure -> JianyuStateCard(
            title = if (state.catalogUnavailable) "协作入口不可用" else "协作状态读取失败",
            message = state.message,
        )
        is IssueCollaborationUiState.Content -> {
            if (showComposer) {
                CollaborationComposer(
                    state = state,
                    onInputChanged = onInputChanged,
                    onSubmitStandard = onSubmitStandard,
                    onOpenDirected = onOpenDirected,
                    onOpenCross = onOpenCross,
                )
            }
            state.sessions.forEach { session ->
                CrossDiscussionStatusCard(
                    session = session,
                    operationInProgress = state.operationInProgress,
                    onRetryFailed = onRetryFailed,
                    onSynthesize = onSynthesize,
                    onRetrySynthesis = onRetrySynthesis,
                    onStop = onStop,
                )
            }
            when (state.dialogMode) {
                CollaborationDialogMode.DIRECTED -> DirectedResponseDialog(
                    state = state,
                    contextConfirmed = contextConfirmed,
                    onDismiss = onDismissDialog,
                    onToggleParticipant = onToggleParticipant,
                    onToggleMessage = onToggleMessage,
                    onOpenContext = onOpenContext,
                    onConfirm = onConfirmDirected,
                )
                CollaborationDialogMode.CROSS -> CrossDiscussionDialog(
                    state = state,
                    contextConfirmed = contextConfirmed,
                    onDismiss = onDismissDialog,
                    onToggleParticipant = onToggleParticipant,
                    onToggleMessage = onToggleMessage,
                    onOpenContext = onOpenContext,
                    onConfirm = onConfirmCross,
                )
                null -> Unit
            }
        }
    }
}

@Composable
internal fun WorkspaceComposer(
    state: IssueCollaborationUiState.Content,
    onInputChanged: (String) -> Unit,
    onSubmitStandard: () -> Unit,
    onOpenDirected: () -> Unit,
    onOpenCross: () -> Unit,
    executionInProgress: Boolean = false,
) {
    var actionsExpanded by remember { mutableStateOf(false) }
    val busy = state.operationInProgress || executionInProgress
    androidx.compose.material3.Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    text = "继续当前阶段",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = when {
                        !state.isCurrentStage -> "历史阶段只读"
                        state.hasRoster -> "默认发送给当前阵容"
                        else -> "当前没有可用 Skill"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Box {
                    OutlinedButton(
                        onClick = { actionsExpanded = true },
                        enabled = state.isCurrentStage && state.hasRoster && !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("方式")
                    }
                    DropdownMenu(
                        expanded = actionsExpanded,
                        onDismissRequest = { actionsExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("点名回应")
                                    Text(
                                        "仅由一位 Skill 回应这次问题",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            },
                            onClick = {
                                actionsExpanded = false
                                onOpenDirected()
                            },
                            enabled = state.canOpenDirected,
                            modifier = Modifier.testTag(
                                JianyuAutomationTags.Collaboration.DIRECTED_RESPONSE_BUTTON,
                            ),
                        )
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("发起交叉讨论")
                                    Text(
                                        "选择参与 Skill 后开展一轮讨论",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            },
                            onClick = {
                                actionsExpanded = false
                                onOpenCross()
                            },
                            enabled = state.canOpenCross,
                            modifier = Modifier.testTag(
                                JianyuAutomationTags.Collaboration.CROSS_DISCUSSION_BUTTON,
                            ),
                        )
                    }
                }
                OutlinedTextField(
                    value = state.input,
                    onValueChange = onInputChanged,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(JianyuAutomationTags.Collaboration.INPUT),
                    label = { Text("向当前阵容追问") },
                    placeholder = { Text("输入补充、质疑或深入问题") },
                    minLines = 1,
                    maxLines = 4,
                    enabled = state.isCurrentStage && !busy,
                )
                FilledIconButton(
                    onClick = onSubmitStandard,
                    enabled = state.canSubmitStandard && !executionInProgress,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(JianyuAutomationTags.Collaboration.STANDARD_SEND_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "发送给当前阵容",
                    )
                }
            }
            state.errorMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (busy) {
                Text(
                    text = "正在保存自由追问并执行当前阵容",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CollaborationComposer(
    state: IssueCollaborationUiState.Content,
    onInputChanged: (String) -> Unit,
    onSubmitStandard: () -> Unit,
    onOpenDirected: () -> Unit,
    onOpenCross: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("本次协作", style = MaterialTheme.typography.titleMedium)
            Text(
                "点名只影响本次请求；交叉讨论只进行一轮，并由透明的会议行动助手整合。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = state.input,
                onValueChange = onInputChanged,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(JianyuAutomationTags.Collaboration.INPUT),
                label = { Text("本次问题或讨论焦点") },
                minLines = 3,
                enabled = !state.operationInProgress,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(JianyuAutomationTags.Collaboration.ROSTER),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("当前正式阵容", style = MaterialTheme.typography.labelLarge)
                if (state.roster.isEmpty()) {
                    Text(
                        "当前阶段尚无 STANDARD 根 Run 的正式阵容，点名和交叉讨论不可用。",
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    state.roster.sortedBy { it.position }.forEach { participant ->
                        Text("${participant.position + 1}. ${participant.displayName} · ${participant.responsibility}")
                    }
                }
            }
            Button(
                onClick = onSubmitStandard,
                enabled = state.canSubmitStandard,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(JianyuAutomationTags.Collaboration.STANDARD_SEND_BUTTON),
            ) {
                Text("发送给当前阵容")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenDirected,
                    enabled = state.canOpenDirected,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(JianyuAutomationTags.Collaboration.DIRECTED_RESPONSE_BUTTON),
                ) {
                    Text("点名回应")
                }
                Button(
                    onClick = onOpenCross,
                    enabled = state.canOpenCross,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(JianyuAutomationTags.Collaboration.CROSS_DISCUSSION_BUTTON),
                ) {
                    Text("交叉讨论")
                }
            }
            state.errorMessage?.let { message ->
                Text(
                    message,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag(
                        if (state.dialogMode == CollaborationDialogMode.DIRECTED) {
                            JianyuAutomationTags.Collaboration.DIRECTED_FAILURE
                        } else {
                            JianyuAutomationTags.Collaboration.CROSS_FAILURE
                        },
                    ),
                )
            }
            if (state.operationInProgress) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("正在持久化协作事实并执行")
                }
            }
        }
    }
}
