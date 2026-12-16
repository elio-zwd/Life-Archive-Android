package com.elio.jianyu.ui.screens.skills

import androidx.compose.runtime.saveable.mapSaver
import com.elio.jianyu.skill.catalog.OfficialSkillCatalog
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogFilters
import com.elio.jianyu.skill.catalog.OfficialSkillCatalogQuery
import com.elio.jianyu.skill.catalog.OfficialSkillDefinition
import com.elio.jianyu.skill.catalog.OfficialSkillMaterialRequirement
import com.elio.jianyu.skill.catalog.OfficialSkillNetworkRequirement
import com.elio.jianyu.skill.catalog.OfficialSkillPrimaryType
import com.elio.jianyu.skill.catalog.OfficialSkillPrimaryValue
import com.elio.jianyu.skill.catalog.OfficialSkillPublicationStatus
import com.elio.jianyu.skill.catalog.OfficialSkillRiskLevel
import com.elio.jianyu.skill.catalog.OfficialSkillUseMode
import com.elio.jianyu.skill.catalog.RecentOfficialSkillUse

internal fun visibleCatalogSkills(
    catalog: OfficialSkillCatalog,
    query: String,
    section: OfficialSkillCatalogSection,
    filters: OfficialSkillCatalogFilters,
    favoriteIds: Set<String>,
    recentUses: List<RecentOfficialSkillUse>,
): List<OfficialSkillDefinition> {
    val recentIds = recentUses.mapTo(linkedSetOf()) { it.skillId }
    val effectiveFilters = when (section) {
        OfficialSkillCatalogSection.DISCOVER -> filters
        OfficialSkillCatalogSection.FAVORITES -> filters.copy(favoritesOnly = true)
        OfficialSkillCatalogSection.RECENT -> filters.copy(recentOnly = true)
        OfficialSkillCatalogSection.COMBINATIONS -> filters
    }
    val queriedSkills = OfficialSkillCatalogQuery.apply(
        catalog = catalog,
        query = query,
        filters = effectiveFilters,
        favoriteIds = favoriteIds,
        recentSkillIds = recentIds,
    )
    return if (section == OfficialSkillCatalogSection.RECENT) {
        val recentOrder = recentUses.mapIndexed { index, use -> use.skillId to index }.toMap()
        queriedSkills.sortedWith(
            compareBy<com.elio.jianyu.skill.catalog.OfficialSkillDefinition> {
                recentOrder[it.id] ?: Int.MAX_VALUE
            }.thenBy { it.defaultOrder },
        )
    } else {
        queriedSkills
    }
}

internal fun <T> Set<T>.toggleCatalogFilter(value: T): Set<T> = if (value in this) this - value else this + value

internal val officialSkillCatalogFiltersSaver = mapSaver(
    save = { filters ->
        mapOf(
            "primaryTypes" to filters.primaryTypes.joinToString(",") { it.name },
            "primaryValues" to filters.primaryValues.joinToString(",") { it.name },
            "useModes" to filters.useModes.joinToString(",") { it.name },
            "network" to filters.networkRequirements.joinToString(",") { it.name },
            "materials" to filters.materialRequirements.joinToString(",") { it.name },
            "risks" to filters.risks.joinToString(",") { it.name },
            "publication" to filters.publicationStatuses.joinToString(",") { it.name },
            "executable" to filters.executableOnly,
        )
    },
    restore = { values ->
        OfficialSkillCatalogFilters(
            primaryTypes = enumSet(values["primaryTypes"] as? String, OfficialSkillPrimaryType.entries),
            primaryValues = enumSet(values["primaryValues"] as? String, OfficialSkillPrimaryValue.entries),
            useModes = enumSet(values["useModes"] as? String, OfficialSkillUseMode.entries),
            networkRequirements = enumSet(
                values["network"] as? String,
                OfficialSkillNetworkRequirement.entries,
            ),
            materialRequirements = enumSet(
                values["materials"] as? String,
                OfficialSkillMaterialRequirement.entries,
            ),
            risks = enumSet(values["risks"] as? String, OfficialSkillRiskLevel.entries),
            publicationStatuses = enumSet(
                values["publication"] as? String,
                OfficialSkillPublicationStatus.entries,
            ),
            executableOnly = values["executable"] as? Boolean ?: false,
        )
    },
)

private fun <T : Enum<T>> enumSet(
    encoded: String?,
    values: List<T>,
): Set<T> {
    if (encoded.isNullOrBlank()) return emptySet()
    val byName = values.associateBy { it.name }
    return encoded.split(',').mapNotNullTo(linkedSetOf(), byName::get)
}
