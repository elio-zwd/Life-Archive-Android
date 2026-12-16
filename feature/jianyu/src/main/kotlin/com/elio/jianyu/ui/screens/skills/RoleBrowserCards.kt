package com.elio.jianyu.ui.screens.skills

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elio.jianyu.skill.catalog.OfficialSkillPrimaryType
import com.elio.jianyu.skill.role.SkillRoleDiscoveryCategory
import com.elio.jianyu.ui.components.JianyuRoleAvatar

@Composable
internal fun RoleCategoryInfoCard(category: SkillRoleDiscoveryCategory) {
    val lineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f),
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Canvas(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxWidth(0.45f)
                    .height(112.dp),
            ) {
                val p1 = Offset(size.width * 0.18f, size.height * 0.64f)
                val p2 = Offset(size.width * 0.48f, size.height * 0.34f)
                val p3 = Offset(size.width * 0.78f, size.height * 0.58f)
                val p4 = Offset(size.width * 0.62f, size.height * 0.82f)
                drawLine(lineColor, p1, p2, strokeWidth = 2f)
                drawLine(lineColor, p2, p3, strokeWidth = 2f)
                drawLine(lineColor, p2, p4, strokeWidth = 2f)
                listOf(p1, p2, p3, p4).forEachIndexed { index, point ->
                    drawCircle(
                        color = lineColor.copy(alpha = if (index == 1) 0.7f else 0.45f),
                        radius = if (index == 1) 10f else 6f,
                        center = point,
                    )
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = category.displayName(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = category.description(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(0.72f),
                )
            }
        }
    }
}

@Composable
internal fun RoleBrowserGrid(
    roles: List<SkillRoleCardUi>,
    onEvent: (OfficialSkillCatalogEvent) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val singleColumn = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.15f
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (singleColumn) {
                roles.forEach { role ->
                    RoleGridCard(role, onEvent)
                }
            } else {
                roles.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { role ->
                            RoleGridCard(role, onEvent, Modifier.weight(1f))
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleGridCard(
    role: SkillRoleCardUi,
    onEvent: (OfficialSkillCatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .clickable { onEvent(OfficialSkillCatalogEvent.OpenDetail(role.skillId)) }
            .testTag(OfficialSkillCatalogTestTags.skill(role.skillId)),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(118.dp),
            ) {
                RoleIdentityVisual(
                    role = role,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 20.dp,
                )
                RoleFavoriteButton(
                    role = role,
                    onToggleFavorite = {
                        onEvent(OfficialSkillCatalogEvent.ToggleFavorite(role.skillId))
                    },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = role.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = role.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (role.isPersonSimulation) RoleBadge("AI 模拟角色")
                    else RoleBadge(role.visualTypeLabel())
                }
            }
        }
    }
}

@Composable
internal fun RoleBrowserListRow(
    role: SkillRoleCardUi,
    onEvent: (OfficialSkillCatalogEvent) -> Unit,
    favoriteTestTagPrefix: String = "",
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onEvent(OfficialSkillCatalogEvent.OpenDetail(role.skillId)) }
            .testTag(OfficialSkillCatalogTestTags.skill(role.skillId)),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            RoleIdentityVisual(
                role = role,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp)),
                cornerRadius = 16.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = role.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (role.isPersonSimulation) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "AI 模拟角色",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    text = role.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RoleFavoriteButton(
                role = role,
                onToggleFavorite = {
                    onEvent(OfficialSkillCatalogEvent.ToggleFavorite(role.skillId))
                },
                testTagPrefix = favoriteTestTagPrefix,
            )
            Text(
                text = "›",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
    }
}

@Composable
internal fun RoleIdentityVisual(
    role: SkillRoleCardUi,
    modifier: Modifier,
    cornerRadius: androidx.compose.ui.unit.Dp,
) {
    JianyuRoleAvatar(
        name = role.name,
        assetPath = role.avatarAssetPath,
        modifier = modifier.clip(RoundedCornerShape(cornerRadius)),
        fallbackContainerColor = roleVisualContainerColor(role.primaryDiscoveryCategory),
        fallbackContentColor = roleVisualContentColor(role.primaryDiscoveryCategory),
    )
}

@Composable
internal fun RoleBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
            maxLines = 1,
        )
    }
}

@Composable
internal fun RoleFavoriteButton(
    role: SkillRoleCardUi,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 44.dp,
    /** 同一角色在推荐区和全部列表同时出现时，用前缀区分 testTag，避免重复节点。 */
    testTagPrefix: String = "",
) {
    IconButton(
        onClick = onToggleFavorite,
        modifier = modifier
            .size(size)
            .testTag(testTagPrefix + OfficialSkillCatalogTestTags.favorite(role.skillId)),
    ) {
        Icon(
            imageVector = if (role.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            contentDescription = if (role.isFavorite) "取消收藏 ${role.name}" else "收藏 ${role.name}",
            tint = if (role.isFavorite) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun SkillRoleCardUi.visualTypeLabel(): String = when (primaryType) {
    OfficialSkillPrimaryType.PERSON_PERSPECTIVE -> "人物视角"
    OfficialSkillPrimaryType.PROFESSIONAL_ADVISOR -> "专业顾问"
    OfficialSkillPrimaryType.TASK_ASSISTANT -> "任务助手"
    OfficialSkillPrimaryType.WORKFLOW_CAPABILITY -> "工作流"
}

@Composable
internal fun roleVisualContainerColor(category: SkillRoleDiscoveryCategory): Color = when (category) {
    SkillRoleDiscoveryCategory.THINKING -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    SkillRoleDiscoveryCategory.CAREER -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
    SkillRoleDiscoveryCategory.RESEARCH_LEARNING -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.48f)
    SkillRoleDiscoveryCategory.PRODUCT_CREATION -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
    SkillRoleDiscoveryCategory.COMMUNICATION -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f)
    SkillRoleDiscoveryCategory.OFFICE_TASKS -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.70f)
    SkillRoleDiscoveryCategory.LIFE_TOOLS -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.50f)
}

@Composable
private fun roleVisualContentColor(category: SkillRoleDiscoveryCategory): Color = when (category) {
    SkillRoleDiscoveryCategory.THINKING,
    SkillRoleDiscoveryCategory.PRODUCT_CREATION -> MaterialTheme.colorScheme.onPrimaryContainer
    SkillRoleDiscoveryCategory.CAREER,
    SkillRoleDiscoveryCategory.COMMUNICATION -> MaterialTheme.colorScheme.onSecondaryContainer
    SkillRoleDiscoveryCategory.RESEARCH_LEARNING,
    SkillRoleDiscoveryCategory.LIFE_TOOLS -> MaterialTheme.colorScheme.onTertiaryContainer
    SkillRoleDiscoveryCategory.OFFICE_TASKS -> MaterialTheme.colorScheme.onSurfaceVariant
}
