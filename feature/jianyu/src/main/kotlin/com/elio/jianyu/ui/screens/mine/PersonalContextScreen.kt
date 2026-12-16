package com.elio.jianyu.ui.screens.mine

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elio.jianyu.domain.ContextSourceLifecycle
import com.elio.jianyu.domain.PersonalContext
import com.elio.jianyu.ui.components.JianyuBadge
import com.elio.jianyu.ui.components.JianyuMetadataRow
import com.elio.jianyu.ui.components.JianyuPageShell
import com.elio.jianyu.ui.components.JianyuStateCard
import com.elio.jianyu.ui.components.JianyuTopBarLevel

@Composable
internal fun PersonalContextScreen(
    items: List<PersonalContext>,
    query: String,
    listFilter: PersonalContextListFilter,
    loading: Boolean,
    operation: Boolean,
    errorMessage: String?,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onListFilterChange: (PersonalContextListFilter) -> Unit,
    onRetry: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (PersonalContext) -> Unit,
    onToggleLifecycle: (PersonalContext) -> Unit,
    onDelete: (PersonalContext) -> Unit,
) {
    JianyuPageShell(
        title = "个人背景",
        level = JianyuTopBarLevel.SECONDARY,
        subtitle = "由你决定何时使用",
        onBack = onBack,
        contentScrollable = true,
        modifier = Modifier.testTag(PersonalContextTestTags.SCREEN),
    ) {
        JianyuStateCard(
            title = "只在你确认后使用",
            message = "个人背景不会自动发送给 Skill 角色。打开对话的资料与背景选择后，明确勾选的内容才会进入本次执行。",
        )
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("搜索个人背景") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(PersonalContextTestTags.SEARCH),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = listFilter == PersonalContextListFilter.ALL,
                onClick = { onListFilterChange(PersonalContextListFilter.ALL) },
                label = { Text("全部") },
            )
            FilterChip(
                selected = listFilter == PersonalContextListFilter.SENSITIVE,
                onClick = { onListFilterChange(PersonalContextListFilter.SENSITIVE) },
                label = { Text("敏感") },
            )
            FilterChip(
                selected = listFilter == PersonalContextListFilter.DISABLED,
                onClick = { onListFilterChange(PersonalContextListFilter.DISABLED) },
                label = { Text("已停用") },
            )
        }
        Button(
            onClick = onAdd,
            enabled = !operation,
            modifier = Modifier.testTag(PersonalContextTestTags.ADD),
        ) { Text("+ 添加个人背景") }
        errorMessage?.let { message ->
            JianyuStateCard(
                title = "个人背景操作失败",
                message = message,
                actionLabel = "重试读取",
                onAction = onRetry,
            )
        }
        when {
            loading -> Text("正在读取个人背景…")
            items.isEmpty() -> JianyuStateCard(
                title = "还没有个人背景",
                message = "添加目标、时间、经验或表达偏好；保存后仍由你决定是否用于某次对话。",
                modifier = Modifier.testTag(PersonalContextTestTags.EMPTY),
            )
            else -> items.forEach { item ->
                PersonalContextCard(
                    item = item,
                    operation = operation,
                    onEdit = { onEdit(item) },
                    onToggleLifecycle = { onToggleLifecycle(item) },
                    onDelete = { onDelete(item) },
                )
            }
        }
    }
}

@Composable
private fun PersonalContextCard(
    item: PersonalContext,
    operation: Boolean,
    onEdit: () -> Unit,
    onToggleLifecycle: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(PersonalContextTestTags.item(item.id)),
        shape = MaterialTheme.shapes.large,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (item.sensitive) JianyuBadge("敏感", containerColor = MaterialTheme.colorScheme.tertiaryContainer)
            }
            Text(
                if (item.sensitive) {
                    "敏感内容已隐藏；进入编辑后查看。"
                } else {
                    item.content.replace("\n", " ")
                },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            JianyuMetadataRow("状态", personalContextLifecycleLabel(item.lifecycle))
            JianyuMetadataRow("最近更新", formatPersonalContextTime(item.updatedAt))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.lifecycle in setOf(
                        ContextSourceLifecycle.DELETED,
                        ContextSourceLifecycle.PURGE_REQUESTED,
                    )
                ) {
                    TextButton(onClick = onDelete, enabled = !operation) {
                        Text("继续删除")
                    }
                } else {
                    TextButton(onClick = onEdit, enabled = !operation) { Text("编辑") }
                    TextButton(onClick = onToggleLifecycle, enabled = !operation) {
                        Text(if (item.lifecycle == ContextSourceLifecycle.ACTIVE) "停用" else "重新启用")
                    }
                    TextButton(onClick = onDelete, enabled = !operation) { Text("删除") }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PersonalContextEditorSheet(
    editor: PersonalContextEditor,
    operation: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, Boolean) -> Unit,
) {
    var title by remember(editor) { mutableStateOf(editor.title) }
    var content by remember(editor) { mutableStateOf(editor.content) }
    var sensitive by remember(editor) { mutableStateOf(editor.sensitive) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(PersonalContextTestTags.EDITOR),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(if (editor.source == null) "添加个人背景" else "编辑个人背景", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("标题") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                label = { Text("内容") },
                minLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(checked = sensitive, onCheckedChange = { sensitive = it })
                Text("标记为敏感内容；下次使用时仍需再次确认")
            }
            Text(
                "保存不会自动把内容发送给任何 Skill 角色。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(onClick = onDismiss, enabled = !operation, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    onClick = { onSave(title.trim(), content.trim(), sensitive) },
                    enabled = title.isNotBlank() && content.isNotBlank() && !operation,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(PersonalContextTestTags.SAVE),
                ) { Text(if (operation) "保存中…" else "保存") }
            }
            androidx.compose.foundation.layout.Spacer(modifier = Modifier.heightIn(min = 24.dp))
        }
    }
}

private fun ContextSourceLifecycle.label(): String = when (this) {
    ContextSourceLifecycle.ACTIVE -> "可选择使用"
    ContextSourceLifecycle.DISABLED -> "已停用"
    ContextSourceLifecycle.ARCHIVED -> "已归档"
    ContextSourceLifecycle.DELETED -> "已删除"
    ContextSourceLifecycle.PURGE_REQUESTED -> "等待清除"
    ContextSourceLifecycle.PURGED -> "内容已清除"
}

private fun personalContextLifecycleLabel(lifecycle: ContextSourceLifecycle): String = lifecycle.label()

private fun formatPersonalContextTime(timestamp: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(timestamp))
