package com.elio.jianyu.skill.catalog

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

internal const val EXPECTED_SKILL_COUNT = 44

object OfficialSkillCatalogParser {
    const val DEFAULT_ASSET_PATH = "official_skill_catalog_v1.json"
    const val V1_EXECUTION_PUBLICATION_ASSET_PATH = "official_skill_execution_batch_v1.json"
    const val V2_EXECUTION_PUBLICATION_ASSET_PATH = "official_skill_execution_manifest_v2.json"
    const val DEFAULT_EXECUTION_PUBLICATION_ASSET_PATH = V2_EXECUTION_PUBLICATION_ASSET_PATH

    private const val EXPECTED_CATALOG_SCHEMA_VERSION = 1
    private const val EXPECTED_CATALOG_ID = "jianyu-official-skill-catalog-v1"

    private val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        coerceInputValues = false
        explicitNulls = false
    }

    fun loadFromAssets(
        context: Context,
        assetPath: String = DEFAULT_ASSET_PATH,
        executionPublicationAssetPath: String = DEFAULT_EXECUTION_PUBLICATION_ASSET_PATH,
    ): OfficialSkillCatalogLoadResult = try {
        parse(
            source = readAssetText(context, assetPath),
            executionPublicationSource = readAssetText(context, executionPublicationAssetPath),
        )
    } catch (error: Exception) {
        OfficialSkillCatalogLoadResult.Failure(
            message = "无法读取官方 Skill Catalog 或执行发布 Manifest",
            cause = error,
        )
    }

    /** 只解析固定 44 项基础目录，不应用任何执行发布覆写。 */
    fun parse(source: String): OfficialSkillCatalogLoadResult {
        if (source.isBlank()) return OfficialSkillCatalogLoadResult.Failure("官方 Skill Catalog 为空")
        return try {
            catalogResult(json.decodeFromString<OfficialSkillCatalogManifest>(source))
        } catch (error: Exception) {
            OfficialSkillCatalogLoadResult.Failure(
                message = "官方 Skill Catalog JSON 解析失败",
                cause = error,
            )
        }
    }

    /**
     * 生产解析入口。v1 保留首批四项历史门禁，v2 必须完整发布固定 44 项；
     * 任一条目失败时返回整体失败，不静默跳过或回退通用 Prompt。
     */
    fun parse(
        source: String,
        executionPublicationSource: String,
    ): OfficialSkillCatalogLoadResult {
        if (source.isBlank()) return OfficialSkillCatalogLoadResult.Failure("官方 Skill Catalog 为空")
        if (executionPublicationSource.isBlank()) {
            return OfficialSkillCatalogLoadResult.Failure("官方 Skill 执行发布 Manifest 为空")
        }
        return try {
            val base = json.decodeFromString<OfficialSkillCatalogManifest>(source)
            val baseIssues = validate(base)
            if (baseIssues.isNotEmpty()) return failure(baseIssues)

            val publication = json.decodeFromString<OfficialSkillExecutionPublicationManifest>(
                executionPublicationSource,
            )
            val publicationIssues = validateExecutionPublication(base, publication)
            if (publicationIssues.isNotEmpty()) return failure(publicationIssues)

            val effective = applyExecutionPublication(base, publication)
            val effectiveIssues = validate(effective)
            if (effectiveIssues.isNotEmpty()) {
                failure(effectiveIssues)
            } else {
                OfficialSkillCatalogLoadResult.Success(
                    InMemoryOfficialSkillCatalog(effective.skills),
                )
            }
        } catch (error: Exception) {
            OfficialSkillCatalogLoadResult.Failure(
                message = "官方 Skill Catalog 或执行发布 Manifest JSON 解析失败",
                cause = error,
            )
        }
    }

    fun validate(manifest: OfficialSkillCatalogManifest): List<OfficialSkillCatalogValidationIssue> {
        val issues = mutableListOf<OfficialSkillCatalogValidationIssue>()
        if (manifest.schemaVersion != EXPECTED_CATALOG_SCHEMA_VERSION) {
            issues += catalogIssue(
                "invalid_schema_version",
                "仅支持 schemaVersion=$EXPECTED_CATALOG_SCHEMA_VERSION",
            )
        }
        if (manifest.catalogId != EXPECTED_CATALOG_ID) {
            issues += catalogIssue("invalid_catalog_id", "catalogId 不符合固定版本标识")
        }
        if (manifest.generatedFrom.isBlank()) {
            issues += catalogIssue("missing_generation_source", "必须记录规格来源")
        }
        if (manifest.skills.size != EXPECTED_SKILL_COUNT) {
            issues += catalogIssue("invalid_skill_count", "必须精确包含 $EXPECTED_SKILL_COUNT 项")
        }

        val ids = manifest.skills.map(OfficialSkillDefinition::id)
        if (ids.distinct().size != ids.size) {
            issues += catalogIssue("duplicate_skill_id", "官方 Skill ID 不得重复")
        }
        val orders = manifest.skills.map(OfficialSkillDefinition::defaultOrder)
        if (
            orders.distinct().size != orders.size ||
            orders.sorted() != (1..EXPECTED_SKILL_COUNT).toList()
        ) {
            issues += catalogIssue(
                "invalid_default_order",
                "defaultOrder 必须唯一且连续为 1..$EXPECTED_SKILL_COUNT",
            )
        }

        manifest.skills.forEach { skill ->
            validateDefinition(skill, issues)
        }

        if (manifest.skills.count { it.id == "zhang_xuefeng" } != 1) {
            issues += catalogIssue("invalid_zhang_xuefeng_mapping", "张雪峰只能保留一个正式 ID")
        }
        if ("zhangxuefeng-perspective" in ids || "academic-ai-evasion" in ids) {
            issues += catalogIssue("forbidden_research_id", "研究 ID 不得成为额外官方候选")
        }
        if ("office-document-productivity" !in ids || "original-expression-naturalizer" !in ids) {
            issues += catalogIssue("missing_special_skill", "两个固定特殊 Skill ID 必须存在")
        }
        return issues
    }

    private fun validateDefinition(
        skill: OfficialSkillDefinition,
        issues: MutableList<OfficialSkillCatalogValidationIssue>,
    ) {
        if (skill.id.isBlank()) issues += catalogIssue("blank_id", "ID 不得为空", skill.id)
        if (skill.id != skill.id.trim()) {
            issues += catalogIssue("untrimmed_id", "ID 不得包含首尾空白", skill.id)
        }
        if (skill.nameZh.isBlank()) issues += catalogIssue("blank_name", "中文名不得为空", skill.id)
        if (skill.summary.isBlank()) issues += catalogIssue("blank_summary", "简介不得为空", skill.id)
        if (skill.domainTags.isEmpty()) issues += catalogIssue("missing_domain", "至少需要一个领域标签", skill.id)
        if (skill.scenarioTags.isEmpty()) {
            issues += catalogIssue("missing_scenario", "至少需要一个场景标签", skill.id)
        }
        if (skill.inputTags.isEmpty()) issues += catalogIssue("missing_input", "至少需要一个输入标签", skill.id)
        if (skill.outputTags.isEmpty()) issues += catalogIssue("missing_output", "至少需要一个输出标签", skill.id)
        if (skill.materialRequirements.isEmpty()) {
            issues += catalogIssue("missing_material_requirement", "至少需要一个资料要求", skill.id)
        }
        if (!skill.availability.v1Target) {
            issues += catalogIssue("not_v1_target", "44 项均必须属于 V1 阶段目标", skill.id)
        }
        if (skill.availability.hasAsset && skill.assetPath.isNullOrBlank()) {
            issues += catalogIssue("missing_asset_path", "存在资产时必须记录路径", skill.id)
        }
        if (!skill.availability.hasAsset && !skill.assetPath.isNullOrBlank()) {
            issues += catalogIssue("unexpected_asset_path", "无资产项目不得伪造资产路径", skill.id)
        }
        if (skill.availability.executable && !skill.availability.hasAsset) {
            issues += catalogIssue("executable_without_asset", "当前可执行必须有真实资产", skill.id)
        }
        if (skill.availability.executable && skill.nonExecutableReason != null) {
            issues += catalogIssue(
                "executable_with_block_reason",
                "可执行项目不得保留不可执行原因",
                skill.id,
            )
        }
        if (!skill.availability.executable && skill.nonExecutableReason.isNullOrBlank()) {
            issues += catalogIssue(
                "missing_non_executable_reason",
                "不可执行项目必须说明原因",
                skill.id,
            )
        }
        if (
            skill.publicationStatus == OfficialSkillPublicationStatus.BLOCKED_REWORK &&
            skill.availability.executable
        ) {
            issues += catalogIssue("blocked_but_executable", "阻断重构项目不得标记可执行", skill.id)
        }
        if (
            skill.primaryType == OfficialSkillPrimaryType.PERSON_PERSPECTIVE &&
            skill.personDisclaimer.isNullOrBlank()
        ) {
            issues += catalogIssue("missing_person_disclaimer", "人物视角必须包含非本人声明", skill.id)
        }
        if (
            skill.id == "original-expression-naturalizer" &&
            skill.integrityBoundaries.size < 6
        ) {
            issues += catalogIssue(
                "missing_integrity_boundaries",
                "自然表达优化助手必须包含完整诚信边界",
                skill.id,
            )
        }
        if (skill.availability.executable) validateExecutableDefinition(skill, issues)
    }

    private fun validateExecutableDefinition(
        skill: OfficialSkillDefinition,
        issues: MutableList<OfficialSkillCatalogValidationIssue>,
    ) {
        if (!skill.availability.discoverable) {
            issues += catalogIssue("executable_not_discoverable", "可执行 Skill 必须可发现", skill.id)
        }
        if (!skill.availability.searchable) {
            issues += catalogIssue("executable_not_searchable", "可执行 Skill 必须可搜索", skill.id)
        }
        if (!skill.availability.recommendable) {
            issues += catalogIssue("executable_not_recommendable", "可执行 Skill 必须可推荐", skill.id)
        }
        if (skill.publicationStatus != OfficialSkillPublicationStatus.PUBLISHABLE) {
            issues += catalogIssue(
                "executable_publication_not_ready",
                "可执行 Skill 必须达到可发布状态",
                skill.id,
            )
        }
        if (skill.sourceStatus != OfficialSkillSourceStatus.VERIFIED_IMPLEMENTATION_SOURCE) {
            issues += catalogIssue(
                "executable_source_not_verified",
                "可执行 Skill 必须核验正式实现来源",
                skill.id,
            )
        }
        if (!OfficialSkillExecutionEligibility.isSafeSkillAssetPath(skill.assetPath.orEmpty())) {
            issues += catalogIssue(
                "invalid_executable_asset_path",
                "可执行 Skill 资产路径不合法",
                skill.id,
            )
        }
        if (skill.boundaries.isEmpty()) {
            issues += catalogIssue("executable_missing_boundaries", "可执行 Skill 必须记录能力边界", skill.id)
        }
        if (skill.inputRequirements.isEmpty()) {
            issues += catalogIssue(
                "executable_missing_input_requirements",
                "可执行 Skill 必须记录输入要求",
                skill.id,
            )
        }
        if (skill.outputForms.isEmpty()) {
            issues += catalogIssue(
                "executable_missing_output_forms",
                "可执行 Skill 必须记录输出形式",
                skill.id,
            )
        }
    }

    fun validateExecutionPublication(
        baseManifest: OfficialSkillCatalogManifest,
        publication: OfficialSkillExecutionPublicationManifest,
    ): List<OfficialSkillCatalogValidationIssue> =
        ExecutionPublicationValidator.validateExecutionPublication(baseManifest, publication)

    private fun applyExecutionPublication(
        baseManifest: OfficialSkillCatalogManifest,
        publication: OfficialSkillExecutionPublicationManifest,
    ): OfficialSkillCatalogManifest {
        val publicationsById = publication.skills.associateBy(OfficialSkillExecutionPublication::id)
        return baseManifest.copy(
            generatedFrom = baseManifest.generatedFrom + " + " + publication.generatedFrom,
            skills = baseManifest.skills.map { base ->
                val entry = publicationsById[base.id] ?: return@map base
                base.copy(
                    publicationStatus = entry.publicationStatus,
                    sourceStatus = entry.sourceStatus,
                    availability = base.availability.copy(
                        hasAsset = true,
                        recommendable = true,
                        executable = true,
                    ),
                    boundaries = entry.boundaries,
                    nonExecutableReason = null,
                    integrityBoundaries = entry.integrityBoundaries,
                    sourceSummary = entry.sourceSummary,
                    assetPath = entry.assetPath,
                )
            },
        )
    }

    private fun catalogResult(
        manifest: OfficialSkillCatalogManifest,
    ): OfficialSkillCatalogLoadResult {
        val issues = validate(manifest)
        return if (issues.isNotEmpty()) {
            failure(issues)
        } else {
            OfficialSkillCatalogLoadResult.Success(InMemoryOfficialSkillCatalog(manifest.skills))
        }
    }

    private fun failure(
        issues: List<OfficialSkillCatalogValidationIssue>,
    ): OfficialSkillCatalogLoadResult.Failure = OfficialSkillCatalogLoadResult.Failure(
        message = issues.joinToString(separator = "; ") { validationIssue ->
            buildString {
                append(validationIssue.code)
                validationIssue.skillId?.let { append("[").append(it).append("]") }
                append(": ").append(validationIssue.detail)
            }
        },
    )

    private fun readAssetText(
        context: Context,
        assetPath: String,
    ): String = context.assets.open(assetPath).use { stream ->
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            reader.readText()
        }
    }
}

internal fun catalogIssue(
    code: String,
    detail: String,
    skillId: String? = null,
) = OfficialSkillCatalogValidationIssue(
    code = code,
    skillId = skillId?.takeIf(String::isNotBlank),
    detail = detail,
)
