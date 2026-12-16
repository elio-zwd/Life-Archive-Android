package com.elio.jianyu.ui.screens.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogFilters
import com.elio.jianyu.skill.catalog.OfficialSkillDefinition
import com.elio.jianyu.skill.catalog.OfficialSkillPrimaryType

@Composable
internal fun OfficialSkillCatalogHeader(
    query: String,
    totalSkillCount: Int,
    filters: OfficialSkillCatalogFilters,
    onQueryChanged: (String) -> Unit,
    onSelectPrimaryType: (OfficialSkillPrimaryType?) -> Unit,
    onOpenFilters: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "能力目录",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "选一个帮手",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "先按类型筛选，再查看它能做什么和不能做什么。共 $totalSkillCount 项能力。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChanged,
                label = { Text("搜索 Skill") },
                placeholder = { Text("名称、领域或输出") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .testTag(OfficialSkillCatalogTestTags.SEARCH),
            )
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = onOpenFilters,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(OfficialSkillCatalogTestTags.FILTER_BUTTON),
            ) {
                Text("更多")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = filters.primaryTypes.isEmpty(),
                onClick = { onSelectPrimaryType(null) },
                label = { Text("全部") },
            )
            FilterChip(
                selected = filters.primaryTypes == setOf(OfficialSkillPrimaryType.PROFESSIONAL_ADVISOR),
                onClick = { onSelectPrimaryType(OfficialSkillPrimaryType.PROFESSIONAL_ADVISOR) },
                label = { Text("专业顾问") },
            )
            FilterChip(
                selected = filters.primaryTypes == setOf(OfficialSkillPrimaryType.PERSON_PERSPECTIVE),
                onClick = { onSelectPrimaryType(OfficialSkillPrimaryType.PERSON_PERSPECTIVE) },
                label = { Text("人物视角") },
            )
            FilterChip(
                selected = filters.primaryTypes == setOf(OfficialSkillPrimaryType.TASK_ASSISTANT),
                onClick = { onSelectPrimaryType(OfficialSkillPrimaryType.TASK_ASSISTANT) },
                label = { Text("任务助手") },
            )
        }
    }
}

@Composable
internal fun OfficialSkillCatalogSectionTabs(
    selected: OfficialSkillCatalogSection,
    favoriteCount: Int,
    recentCount: Int,
    combinationCount: Int,
    onSelected: (OfficialSkillCatalogSection) -> Unit,
) {
    val tabs = listOf(
        OfficialSkillCatalogSection.DISCOVER to "发现",
        OfficialSkillCatalogSection.FAVORITES to "收藏 $favoriteCount",
        OfficialSkillCatalogSection.RECENT to "最近 $recentCount",
        OfficialSkillCatalogSection.COMBINATIONS to "组合 $combinationCount",
    )
    ScrollableTabRow(
        selectedTabIndex = tabs.indexOfFirst { it.first == selected }.coerceAtLeast(0),
        edgePadding = 0.dp,
        containerColor = MaterialTheme.colorScheme.surface,
        divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) },
    ) {
        tabs.forEach { (section, label) ->
            Tab(
                selected = section == selected,
                onClick = { onSelected(section) },
                text = { Text(label) },
                modifier = when (section) {
                    OfficialSkillCatalogSection.FAVORITES -> Modifier.testTag(
                        OfficialSkillCatalogTestTags.FAVORITES_TAB,
                    )
                    OfficialSkillCatalogSection.RECENT -> Modifier.testTag(
                        OfficialSkillCatalogTestTags.RECENT_TAB,
                    )
                    OfficialSkillCatalogSection.COMBINATIONS -> Modifier.testTag(
                        OfficialSkillCatalogTestTags.COMBINATIONS_TAB,
                    )
                    else -> Modifier
                },
            )
        }
    }
}

@Composable
internal fun OfficialSkillCatalogList(
    skills: List<OfficialSkillDefinition>,
    favoriteIds: Set<String>,
    emptyMessage: String,
    onOpenDetail: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
) {
    if (skills.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag(OfficialSkillCatalogTestTags.EMPTY),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = emptyMessage,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag(OfficialSkillCatalogTestTags.LIST),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        items(skills, key = OfficialSkillDefinition::id) { skill ->
            OfficialSkillCard(
                skill = skill,
                isFavorite = skill.id in favoriteIds,
                onOpenDetail = { onOpenDetail(skill.id) },
                onToggleFavorite = { onToggleFavorite(skill.id) },
            )
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun OfficialSkillCard(
    skill: OfficialSkillDefinition,
    isFavorite: Boolean,
    onOpenDetail: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
            .semantics { contentDescription = "${skill.nameZh}，查看 Skill 详情" }
            .testTag(OfficialSkillCatalogTestTags.skill(skill.id))
            .padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = skill.nameZh,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = skill.id,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onToggleFavorite,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(OfficialSkillCatalogTestTags.favorite(skill.id)),
                ) {
                    Text(if (isFavorite) "取消收藏" else "收藏")
                }
            }
            Text(
                text = skill.summary,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = skill.statusLabels().joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OfficialSkillCatalogTestTags.skillStatus(skill.id)),
            )
            skill.listBoundaryHint()?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun OfficialSkillCatalogMessageDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("提示") },
        text = { Text(message) },
        confirmButton = {
            Button(onClick = onDismiss) { Text("知道了") }
        },
    )
}
