package com.elio.jianyu.ui.screens.skills

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.elio.jianyu.domain.OfficialSkillCombinationSnapshot
import com.elio.jianyu.skill.catalog.OfficialSkillDefinition

@Composable
internal fun OfficialSkillCombinationList(
    combinations: List<OfficialSkillCombinationSnapshot>,
    catalogSkills: List<OfficialSkillDefinition>,
    isLoading: Boolean,
    error: String?,
    onCreate: () -> Unit,
    onEdit: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val catalogById = catalogSkills.associateBy(OfficialSkillDefinition::id)
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("官方组合", style = MaterialTheme.typography.titleLarge)
                Text(
                    "只允许官方 Skill；默认职责不会改写官方 Prompt 或安全边界。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = onCreate) { Text("新建组合") }
        }
        Spacer(Modifier.height(8.dp))
        when {
            isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            error != null -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(OfficialSkillCatalogTestTags.COMBINATION_ERROR),
                contentAlignment = Alignment.Center,
            ) {
                Text(error, color = MaterialTheme.colorScheme.error)
            }
            combinations.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("还没有官方 Skill 组合")
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(combinations, key = { it.combination.id }) { snapshot ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(
                                OfficialSkillCatalogTestTags.combination(snapshot.combination.id),
                            ),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                snapshot.combination.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            snapshot.members.sortedBy { it.position }.forEachIndexed { index, member ->
                                val skill = catalogById[member.officialSkillId]
                                Text(
                                    text = "${index + 1}. ${skill?.nameZh ?: "未知官方 ID"} · ${member.officialSkillId}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                member.defaultResponsibility?.takeIf(String::isNotBlank)?.let {
                                    Text(
                                        text = "职责：$it",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                skill?.listBoundaryHint()?.let { hint ->
                                    Text(
                                        text = hint,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = { onEdit(snapshot.combination.id) }) {
                                    Text("编辑")
                                }
                                TextButton(onClick = { onDelete(snapshot.combination.id) }) {
                                    Text("删除")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OfficialSkillCombinationEditorDialog(
    editor: OfficialSkillCombinationEditorState,
    catalogSkills: List<OfficialSkillDefinition>,
    onEvent: (OfficialSkillCatalogEvent) -> Unit,
) {
    val catalogById = catalogSkills.associateBy(OfficialSkillDefinition::id)
    val selectedIds = editor.members.mapTo(linkedSetOf()) { it.skillId }
    val orderedSkills = editor.members.mapNotNull { catalogById[it.skillId] } +
        catalogSkills.filterNot { it.id in selectedIds }

    Dialog(
        onDismissRequest = {
            if (!editor.isSaving) onEvent(OfficialSkillCatalogEvent.DismissCombinationEditor)
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.92f)
                .testTag(OfficialSkillCatalogTestTags.COMBINATION_EDITOR),
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(18.dp)) {
                Text("编辑官方 Skill 组合", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = editor.name,
                    onValueChange = {
                        onEvent(OfficialSkillCatalogEvent.CombinationNameChanged(it))
                    },
                    label = { Text("组合名称") },
                    singleLine = true,
                    enabled = !editor.isSaving,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "默认职责只描述成员在本组合中的关注点，不是 System Prompt。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                editor.validationMessage?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(orderedSkills, key = OfficialSkillDefinition::id) { skill ->
                        val memberIndex = editor.members.indexOfFirst { it.skillId == skill.id }
                        val selected = memberIndex >= 0
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                            ),
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Checkbox(
                                        checked = selected,
                                        onCheckedChange = {
                                            onEvent(
                                                OfficialSkillCatalogEvent.ToggleCombinationMember(
                                                    skill.id,
                                                ),
                                            )
                                        },
                                        enabled = !editor.isSaving,
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(skill.nameZh, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            skill.id,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                    if (selected) Text("顺序 ${memberIndex + 1}")
                                }
                                if (selected) {
                                    val member = editor.members[memberIndex]
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(
                                            onClick = {
                                                onEvent(
                                                    OfficialSkillCatalogEvent.MoveCombinationMember(
                                                        skill.id,
                                                        -1,
                                                    ),
                                                )
                                            },
                                            enabled = memberIndex > 0 && !editor.isSaving,
                                        ) { Text("上移") }
                                        TextButton(
                                            onClick = {
                                                onEvent(
                                                    OfficialSkillCatalogEvent.MoveCombinationMember(
                                                        skill.id,
                                                        1,
                                                    ),
                                                )
                                            },
                                            enabled = memberIndex < editor.members.lastIndex &&
                                                !editor.isSaving,
                                        ) { Text("下移") }
                                    }
                                    OutlinedTextField(
                                        value = member.defaultResponsibility,
                                        onValueChange = {
                                            onEvent(
                                                OfficialSkillCatalogEvent.CombinationResponsibilityChanged(
                                                    skill.id,
                                                    it,
                                                ),
                                            )
                                        },
                                        label = { Text("可选默认职责") },
                                        enabled = !editor.isSaving,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    skill.listBoundaryHint()?.let { hint ->
                                        Text(
                                            hint,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            onEvent(OfficialSkillCatalogEvent.DismissCombinationEditor)
                        },
                        enabled = !editor.isSaving,
                    ) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onEvent(OfficialSkillCatalogEvent.SaveCombination) },
                        enabled = !editor.isSaving,
                    ) {
                        if (editor.isSaving) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Text("保存")
                        }
                    }
                }
            }
        }
    }
}
