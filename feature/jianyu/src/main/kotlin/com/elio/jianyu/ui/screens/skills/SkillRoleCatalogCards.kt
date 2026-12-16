package com.elio.jianyu.ui.screens.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elio.jianyu.skill.role.SkillRoleDiscoveryCategory
import com.elio.jianyu.ui.components.JianyuRoleAvatar

@Composable
internal fun SkillRoleFeaturedHero(
    role: SkillRoleCardUi,
    onOpenDetail: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Row(
            modifier = Modifier.padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JianyuRoleAvatar(
                name = role.name,
                assetPath = role.avatarAssetPath,
                fallbackContainerColor = roleFallbackContainerColor(role.primaryDiscoveryCategory),
                fallbackContentColor = roleFallbackContentColor(role.primaryDiscoveryCategory),
                modifier = Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(24.dp)),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = role.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (role.isPersonSimulation) {
                            Text(
                                text = "AI 模拟角色",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    FavoriteRoleButton(role, onToggleFavorite)
                }
                Text(
                    text = role.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    role.officialSkill.domainTags.take(3).forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = tag,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                Text(
                    text = "查看角色",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
internal fun SkillRoleFeaturedSecondaryRow(
    roles: List<SkillRoleCardUi>,
    onOpenDetail: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val singleColumn = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.15f
        if (singleColumn) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                roles.forEach { role ->
                    SkillRoleGridCard(
                        role = role,
                        onOpenDetail = { onOpenDetail(role.skillId) },
                        onToggleFavorite = { onToggleFavorite(role.skillId) },
                    )
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                roles.forEach { role ->
                    SkillRoleGridCard(
                        role = role,
                        onOpenDetail = { onOpenDetail(role.skillId) },
                        onToggleFavorite = { onToggleFavorite(role.skillId) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (roles.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun SkillRoleListRow(
    role: SkillRoleCardUi,
    onOpenDetail: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            JianyuRoleAvatar(
                name = role.name,
                assetPath = role.avatarAssetPath,
                fallbackContainerColor = roleFallbackContainerColor(role.primaryDiscoveryCategory),
                fallbackContentColor = roleFallbackContentColor(role.primaryDiscoveryCategory),
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(16.dp)),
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
            FavoriteRoleButton(role, onToggleFavorite)
            Text(
                text = "›",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SkillRoleCategoryGrid(
    roles: List<SkillRoleCardUi>,
    onOpenDetail: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val singleColumn = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.15f
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (singleColumn) {
                roles.forEach { role ->
                    SkillRoleGridCard(
                        role = role,
                        onOpenDetail = { onOpenDetail(role.skillId) },
                        onToggleFavorite = { onToggleFavorite(role.skillId) },
                    )
                }
            } else {
                roles.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { role ->
                            SkillRoleGridCard(
                                role = role,
                                onOpenDetail = { onOpenDetail(role.skillId) },
                                onToggleFavorite = { onToggleFavorite(role.skillId) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun SkillRoleGridCard(
    role: SkillRoleCardUi,
    onOpenDetail: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .clickable(onClick = onOpenDetail),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                JianyuRoleAvatar(
                    name = role.name,
                    assetPath = role.avatarAssetPath,
                    fallbackContainerColor = roleFallbackContainerColor(role.primaryDiscoveryCategory),
                    fallbackContentColor = roleFallbackContentColor(role.primaryDiscoveryCategory),
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(15.dp)),
                )
                Spacer(Modifier.weight(1f))
                FavoriteRoleButton(role, onToggleFavorite)
            }
            Text(
                text = role.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (role.isPersonSimulation) {
                Text(
                    text = "AI 模拟角色",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = role.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FavoriteRoleButton(
    role: SkillRoleCardUi,
    onToggleFavorite: () -> Unit,
) {
    IconButton(
        onClick = onToggleFavorite,
        modifier = Modifier
            .size(48.dp)
            .testTag(OfficialSkillCatalogTestTags.favorite(role.skillId)),
    ) {
        Icon(
            imageVector = if (role.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            contentDescription = if (role.isFavorite) "取消收藏 ${role.name}" else "收藏 ${role.name}",
            tint = if (role.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun roleFallbackContainerColor(category: SkillRoleDiscoveryCategory): Color = when (category) {
    SkillRoleDiscoveryCategory.THINKING -> MaterialTheme.colorScheme.primaryContainer
    SkillRoleDiscoveryCategory.CAREER -> MaterialTheme.colorScheme.secondaryContainer
    SkillRoleDiscoveryCategory.RESEARCH_LEARNING -> MaterialTheme.colorScheme.tertiaryContainer
    SkillRoleDiscoveryCategory.PRODUCT_CREATION -> MaterialTheme.colorScheme.primaryContainer
    SkillRoleDiscoveryCategory.COMMUNICATION -> MaterialTheme.colorScheme.secondaryContainer
    SkillRoleDiscoveryCategory.OFFICE_TASKS -> MaterialTheme.colorScheme.surfaceVariant
    SkillRoleDiscoveryCategory.LIFE_TOOLS -> MaterialTheme.colorScheme.tertiaryContainer
}

@Composable
private fun roleFallbackContentColor(category: SkillRoleDiscoveryCategory): Color = when (category) {
    SkillRoleDiscoveryCategory.THINKING -> MaterialTheme.colorScheme.onPrimaryContainer
    SkillRoleDiscoveryCategory.CAREER -> MaterialTheme.colorScheme.onSecondaryContainer
    SkillRoleDiscoveryCategory.RESEARCH_LEARNING -> MaterialTheme.colorScheme.onTertiaryContainer
    SkillRoleDiscoveryCategory.PRODUCT_CREATION -> MaterialTheme.colorScheme.onPrimaryContainer
    SkillRoleDiscoveryCategory.COMMUNICATION -> MaterialTheme.colorScheme.onSecondaryContainer
    SkillRoleDiscoveryCategory.OFFICE_TASKS -> MaterialTheme.colorScheme.onSurfaceVariant
    SkillRoleDiscoveryCategory.LIFE_TOOLS -> MaterialTheme.colorScheme.onTertiaryContainer
}
