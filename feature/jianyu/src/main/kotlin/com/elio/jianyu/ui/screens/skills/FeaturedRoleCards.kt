package com.elio.jianyu.ui.screens.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun RoleFeaturedHero(
    role: SkillRoleCardUi,
    onOpenDetail: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
            .testTag(OfficialSkillCatalogTestTags.skill(role.skillId)),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = roleVisualContainerColor(role.primaryDiscoveryCategory),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 176.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoleIdentityVisual(
                role = role,
                modifier = Modifier
                    .width(140.dp)
                    .height(176.dp),
                cornerRadius = 24.dp,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 14.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = role.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (role.isPersonSimulation) {
                            Text(
                                text = "AI 模拟角色",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    RoleFavoriteButton(role, onToggleFavorite, testTagPrefix = "featured_")
                }
                Text(
                    text = role.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RoleBadge(role.primaryDiscoveryCategory.displayName())
                    RoleBadge(role.visualTypeLabel())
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
internal fun RoleFeaturedSecondaryRow(
    roles: List<SkillRoleCardUi>,
    onOpenDetail: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val singleColumn = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.15f
        if (singleColumn) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                roles.forEach { role ->
                    RoleFeatureMiniCard(
                        role = role,
                        onOpenDetail = { onOpenDetail(role.skillId) },
                        onToggleFavorite = { onToggleFavorite(role.skillId) },
                        favoriteTestTagPrefix = "featured_",
                    )
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                roles.forEach { role ->
                    RoleFeatureMiniCard(
                        role = role,
                        onOpenDetail = { onOpenDetail(role.skillId) },
                        onToggleFavorite = { onToggleFavorite(role.skillId) },
                        modifier = Modifier.weight(1f),
                        favoriteTestTagPrefix = "featured_",
                    )
                }
                if (roles.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun RoleFeatureMiniCard(
    role: SkillRoleCardUi,
    onOpenDetail: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    favoriteTestTagPrefix: String = "",
) {
    Card(
        modifier = modifier
            .height(118.dp)
            .clickable(onClick = onOpenDetail)
            .testTag(OfficialSkillCatalogTestTags.skill(role.skillId)),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = roleVisualContainerColor(role.primaryDiscoveryCategory),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .width(72.dp)
                    .padding(top = 8.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                RoleIdentityVisual(
                    role = role,
                    modifier = Modifier.size(72.dp),
                    cornerRadius = 16.dp,
                )
                if (role.isPersonSimulation) {
                    Text(
                        text = "AI 模拟角色",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        text = role.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    RoleFavoriteButton(
                        role, onToggleFavorite,
                        size = 36.dp,
                        testTagPrefix = favoriteTestTagPrefix,
                    )
                }
                Text(
                    text = role.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun RoleRecentCards(
    roles: List<SkillRoleCardUi>,
    onEvent: (OfficialSkillCatalogEvent) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val singleColumn = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.15f
        if (singleColumn || roles.size == 1) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                roles.forEach { role -> RoleBrowserListRow(role, onEvent, favoriteTestTagPrefix = "recent_") }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                roles.forEach { role ->
                    RoleFeatureMiniCard(
                        role = role,
                        onOpenDetail = { onEvent(OfficialSkillCatalogEvent.OpenDetail(role.skillId)) },
                        onToggleFavorite = { onEvent(OfficialSkillCatalogEvent.ToggleFavorite(role.skillId)) },
                        modifier = Modifier.weight(1f),
                        favoriteTestTagPrefix = "recent_",
                    )
                }
            }
        }
    }
}
