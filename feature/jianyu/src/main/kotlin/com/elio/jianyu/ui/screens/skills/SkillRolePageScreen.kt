package com.elio.jianyu.ui.screens.skills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.elio.jianyu.skill.role.SkillRoleDiscoveryCategory
import com.elio.jianyu.ui.components.JianyuStateCard
import com.elio.jianyu.ui.components.JianyuTopBar
import com.elio.jianyu.ui.components.JianyuTopBarLevel

/**
 * UI-02 专用 Screen。
 *
 * 视觉以选定 A/B 原图为基线；legacy OfficialSkillCatalogScreen 继续服务旧目录兼容路径，
 * 这里不承载旧组合编辑和旧详情 Dialog。
 */
@Composable
internal fun SkillRolePageScreen(
    uiState: OfficialSkillCatalogUiState,
    onEvent: (OfficialSkillCatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag(OfficialSkillCatalogTestTags.ROOT),
    ) {
        RolePageHeader(
            favoritesOnly = uiState.section == OfficialSkillCatalogSection.FAVORITES,
            activeFilterCount = uiState.discoveryFilters.activeCount(),
            onToggleFavorites = { onEvent(OfficialSkillCatalogEvent.NavigateToFavorites) },
            onOpenFilters = { onEvent(OfficialSkillCatalogEvent.DiscoveryFilterSheetChanged(true)) },
        )
        when {
            uiState.isLoading -> {
                Spacer(Modifier.weight(1f))
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .testTag(OfficialSkillCatalogTestTags.LOADING),
                )
                Spacer(Modifier.weight(1f))
            }
            uiState.catalogError != null -> {
                Spacer(Modifier.height(24.dp))
                JianyuStateCard(
                    title = "角色目录暂不可用",
                    message = uiState.catalogError,
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .testTag(OfficialSkillCatalogTestTags.ERROR),
                )
            }
            uiState.roleCatalog == null -> {
                Spacer(Modifier.height(24.dp))
                JianyuStateCard(
                    title = "角色目录暂不可用",
                    message = "角色展示数据尚未完成加载。",
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .testTag(OfficialSkillCatalogTestTags.ERROR),
                )
            }
            else -> SkillRolePageContent(
                uiState = uiState,
                roleCatalog = uiState.roleCatalog,
                onEvent = onEvent,
                modifier = Modifier.weight(1f),
            )
        }
    }

    val roleCatalog = uiState.roleCatalog
    if (uiState.discoveryFilterSheetVisible && roleCatalog != null) {
        SkillRoleFilterSheet(
            visible = true,
            appliedFilters = uiState.discoveryFilters,
            onDismiss = {
                onEvent(OfficialSkillCatalogEvent.DiscoveryFilterSheetChanged(false))
            },
            onApply = { filters ->
                onEvent(OfficialSkillCatalogEvent.DiscoveryFiltersApplied(filters))
            },
            matchCountProvider = { filters ->
                applyDiscoveryFilters(roleCatalog.allRoles, filters).size
            },
            showMyUsageFilters = true,
        )
    }

    uiState.message?.let { message ->
        OfficialSkillCatalogMessageDialog(
            message = message,
            onDismiss = { onEvent(OfficialSkillCatalogEvent.DismissMessage) },
        )
    }
}

@Composable
private fun SkillRolePageContent(
    uiState: OfficialSkillCatalogUiState,
    roleCatalog: SkillRoleCatalogUiState,
    onEvent: (OfficialSkillCatalogEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedCategoryName by rememberSaveable(roleCatalog.selectedCategory) {
        mutableStateOf(roleCatalog.selectedCategory?.name.orEmpty())
    }
    val selectedCategory = selectedCategoryName
        .takeIf(String::isNotBlank)
        ?.let { encoded -> runCatching { SkillRoleDiscoveryCategory.valueOf(encoded) }.getOrNull() }
    val favoritesOnly = uiState.section == OfficialSkillCatalogSection.FAVORITES
    val categoryRoles = roleCatalog.visibleRoles.filter { role ->
        selectedCategory == null || role.primaryDiscoveryCategory == selectedCategory
    }
    val displayedRoles = if (favoritesOnly) {
        categoryRoles.filter(SkillRoleCardUi::isFavorite)
    } else {
        categoryRoles
    }
    val displayedIds = displayedRoles.mapTo(linkedSetOf(), SkillRoleCardUi::skillId)
    val featuredRoles = roleCatalog.featuredRoles.filter { it.skillId in displayedIds }
    val recentRoles = roleCatalog.recentRoles.filter { it.skillId in displayedIds }.take(2)

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .testTag(OfficialSkillCatalogTestTags.LIST),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "search_and_categories") {
            RoleSearchAndCategories(
                query = uiState.query,
                selectedCategory = selectedCategory,
                onQueryChanged = { onEvent(OfficialSkillCatalogEvent.SearchChanged(it)) },
                onCategorySelected = { category -> selectedCategoryName = category?.name.orEmpty() },
                onSearchClicked = { onEvent(OfficialSkillCatalogEvent.NavigateToSearch) },
            )
        }

        if (favoritesOnly) {
            item(key = "favorites_title") { RoleSectionTitle("收藏角色") }
            if (displayedRoles.isEmpty()) {
                item(key = "favorites_empty") {
                    SkillRoleEmptyState(
                        title = "还没有符合条件的收藏角色",
                        message = "可回到全部角色收藏常用角色，或调整当前搜索与筛选。",
                    )
                }
            } else if (selectedCategory == null) {
                items(displayedRoles, key = { "favorite_${it.skillId}" }) { role ->
                    RoleBrowserListRow(role, onEvent)
                }
            } else {
                item(key = "favorites_grid") { RoleBrowserGrid(displayedRoles, onEvent) }
            }
        } else if (uiState.query.isNotBlank()) {
            item(key = "search_title") { RoleSectionTitle("搜索结果") }
            if (displayedRoles.isEmpty()) {
                item(key = "search_empty") {
                    SkillRoleEmptyState(
                        title = "没有找到匹配角色",
                        message = "可缩短关键词、切换分类或清除筛选条件。",
                    )
                }
            } else if (selectedCategory == null) {
                items(displayedRoles, key = { "search_${it.skillId}" }) { role ->
                    RoleBrowserListRow(role, onEvent)
                }
            } else {
                item(key = "search_grid") { RoleBrowserGrid(displayedRoles, onEvent) }
            }
        } else if (selectedCategory == null) {
            if (featuredRoles.isNotEmpty()) {
                item(key = "featured_title") { RoleSectionTitle("推荐角色") }
                item(key = "featured_hero") {
                    RoleFeaturedHero(
                        role = featuredRoles.first(),
                        onOpenDetail = {
                            onEvent(OfficialSkillCatalogEvent.OpenDetail(featuredRoles.first().skillId))
                        },
                        onToggleFavorite = {
                            onEvent(OfficialSkillCatalogEvent.ToggleFavorite(featuredRoles.first().skillId))
                        },
                    )
                }
                if (featuredRoles.size > 1) {
                    item(key = "featured_secondary") {
                        RoleFeaturedSecondaryRow(
                            roles = featuredRoles.drop(1).take(2),
                            onOpenDetail = { onEvent(OfficialSkillCatalogEvent.OpenDetail(it)) },
                            onToggleFavorite = { onEvent(OfficialSkillCatalogEvent.ToggleFavorite(it)) },
                        )
                    }
                }
            }

            if (recentRoles.isNotEmpty()) {
                item(key = "recent_title") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RoleSectionTitle("最近使用")
                        TextButton(
                            onClick = { onEvent(OfficialSkillCatalogEvent.NavigateToRecent) },
                            modifier = Modifier.testTag("role_page_recent_more_button"),
                        ) {
                            Text("查看全部")
                        }
                    }
                }
                item(key = "recent_cards") {
                    RoleRecentCards(recentRoles, onEvent)
                }
            }

            item(key = "all_title") {
                RoleSectionTitle("全部角色", Modifier.padding(top = 8.dp))
            }
            if (displayedRoles.isEmpty()) {
                item(key = "all_empty") {
                    SkillRoleEmptyState(
                        title = "没有符合筛选条件的角色",
                        message = "可清除筛选后查看完整角色目录。",
                    )
                }
            } else {
                items(displayedRoles, key = { "all_${it.skillId}" }) { role ->
                    RoleBrowserListRow(role, onEvent)
                }
            }
        } else {
            item(key = "category_info") { RoleCategoryInfoCard(selectedCategory) }
            if (displayedRoles.isEmpty()) {
                item(key = "category_empty") {
                    SkillRoleEmptyState(
                        title = "这个分类下暂无匹配角色",
                        message = "当前搜索或筛选条件没有结果；不会自动切回全部。",
                    )
                }
            } else {
                item(key = "category_grid") { RoleBrowserGrid(displayedRoles, onEvent) }
            }
        }

        item(key = "bottom_space") { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun RolePageHeader(
    favoritesOnly: Boolean,
    activeFilterCount: Int,
    onToggleFavorites: () -> Unit,
    onOpenFilters: () -> Unit,
) {
    JianyuTopBar(
        title = "Skill 角色",
        subtitle = "和不同的思考方式对话",
        level = JianyuTopBarLevel.PRIMARY,
        actions = {
            IconButton(
                onClick = onToggleFavorites,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (favoritesOnly) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = if (favoritesOnly) "查看全部角色" else "查看收藏角色",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            BadgedBox(
                badge = {
                    if (activeFilterCount > 0) {
                        Badge { Text(activeFilterCount.toString()) }
                    }
                },
            ) {
                TextButton(
                    onClick = onOpenFilters,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(OfficialSkillCatalogTestTags.FILTER_BUTTON),
                ) {
                    Text("筛选")
                }
            }
        },
    )
}

@Composable
private fun RoleSearchAndCategories(
    query: String,
    selectedCategory: SkillRoleDiscoveryCategory?,
    onQueryChanged: (String) -> Unit,
    onCategorySelected: (SkillRoleDiscoveryCategory?) -> Unit,
    onSearchClicked: () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .clickable(onClick = onSearchClicked),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChanged,
                singleLine = true,
                readOnly = true,
                placeholder = { Text("搜索角色、能力或问题") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surface,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag(OfficialSkillCatalogTestTags.SEARCH),
            )
            // 覆盖透明层捕获所有点击，触发打开搜索二级页
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(onClick = onSearchClicked),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            skillRoleDiscoveryCategories.forEach { category ->
                FilterChip(
                    selected = category == selectedCategory,
                    onClick = { onCategorySelected(category) },
                    label = { Text(category.displayName()) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                    modifier = Modifier.heightIn(min = 40.dp),
                )
            }
        }
        Text(
            text = "按角色最稳定的思考方式分类",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RoleSectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier,
    )
}
