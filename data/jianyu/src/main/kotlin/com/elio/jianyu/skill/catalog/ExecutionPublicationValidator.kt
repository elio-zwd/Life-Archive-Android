package com.elio.jianyu.skill.catalog

internal object ExecutionPublicationValidator {
    private const val EXPECTED_V1_EXECUTION_SCHEMA_VERSION = 1
    private const val EXPECTED_V2_EXECUTION_SCHEMA_VERSION = 2
    private const val MIN_EXECUTION_BATCH_SIZE = 3
    private const val MAX_EXECUTION_BATCH_SIZE = 5
    private const val EXPECTED_V1_EXECUTION_BATCH_ID =
        "jianyu-official-skill-execution-batch-v1"
    private const val EXPECTED_V2_EXECUTION_MANIFEST_ID =
        "jianyu-official-skill-execution-manifest-v2"

    fun validateExecutionPublication(
        baseManifest: OfficialSkillCatalogManifest,
        publication: OfficialSkillExecutionPublicationManifest,
    ): List<OfficialSkillCatalogValidationIssue> = when (publication.batchId) {
        EXPECTED_V1_EXECUTION_BATCH_ID -> validateV1ExecutionPublication(baseManifest, publication)
        EXPECTED_V2_EXECUTION_MANIFEST_ID -> validateV2ExecutionPublication(baseManifest, publication)
        else -> listOf(
            catalogIssue(
                "invalid_execution_batch_id",
                "执行发布批次或全量 Manifest 标识不符合固定值",
            ),
        )
    }

    private fun validateV1ExecutionPublication(
        baseManifest: OfficialSkillCatalogManifest,
        publication: OfficialSkillExecutionPublicationManifest,
    ): List<OfficialSkillCatalogValidationIssue> = buildList {
        if (publication.schemaVersion != EXPECTED_V1_EXECUTION_SCHEMA_VERSION) {
            add(catalogIssue("invalid_execution_schema_version", "首批执行发布仅支持 schemaVersion=1"))
        }
        if (publication.generatedFrom.isBlank()) {
            add(catalogIssue("missing_execution_generation_source", "执行发布必须记录原创实现来源"))
        }
        if (publication.skills.size !in MIN_EXECUTION_BATCH_SIZE..MAX_EXECUTION_BATCH_SIZE) {
            add(
                catalogIssue(
                    "invalid_execution_batch_size",
                    "首批执行发布必须包含 $MIN_EXECUTION_BATCH_SIZE～$MAX_EXECUTION_BATCH_SIZE 项",
                ),
            )
        }
        addAll(
            validatePublicationEntries(
                baseManifest = baseManifest,
                publication = publication,
                forbidPeople = true,
                forbidHighStakes = true,
            ),
        )
    }

    private fun validateV2ExecutionPublication(
        baseManifest: OfficialSkillCatalogManifest,
        publication: OfficialSkillExecutionPublicationManifest,
    ): List<OfficialSkillCatalogValidationIssue> = buildList {
        if (publication.schemaVersion != EXPECTED_V2_EXECUTION_SCHEMA_VERSION) {
            add(catalogIssue("invalid_execution_schema_version", "全量执行 Manifest 仅支持 schemaVersion=2"))
        }
        if (publication.generatedFrom.isBlank()) {
            add(catalogIssue("missing_execution_generation_source", "执行发布必须记录原创实现来源"))
        }
        if (publication.skills.size != EXPECTED_SKILL_COUNT) {
            add(
                catalogIssue(
                    "invalid_execution_manifest_size",
                    "全量执行 Manifest 必须精确包含 $EXPECTED_SKILL_COUNT 项",
                ),
            )
        }

        val baseOrdered = baseManifest.skills.sortedBy(OfficialSkillDefinition::defaultOrder)
        val baseIds = baseOrdered.map(OfficialSkillDefinition::id)
        val publicationIds = publication.skills.map(OfficialSkillExecutionPublication::id)
        (baseIds.toSet() - publicationIds.toSet()).sorted().forEach { id ->
            add(catalogIssue("missing_execution_skill", "全量执行 Manifest 缺少固定目录 Skill", id))
        }
        if (publicationIds.size == baseIds.size && publicationIds != baseIds) {
            add(
                catalogIssue(
                    "execution_manifest_order_mismatch",
                    "全量执行 Manifest 必须按固定 defaultOrder 排列",
                ),
            )
        }
        val paths = publication.skills.map(OfficialSkillExecutionPublication::assetPath)
        if (paths.distinct().size != paths.size) {
            add(
                catalogIssue(
                    "duplicate_execution_asset_path",
                    "不同 Skill 不得静默共享同一正式执行资产路径",
                ),
            )
        }

        addAll(
            validatePublicationEntries(
                baseManifest = baseManifest,
                publication = publication,
                forbidPeople = false,
                forbidHighStakes = false,
            ),
        )
        addAll(validateV2SpecializedEntries(baseManifest, publication))
    }

    private fun validatePublicationEntries(
        baseManifest: OfficialSkillCatalogManifest,
        publication: OfficialSkillExecutionPublicationManifest,
        forbidPeople: Boolean,
        forbidHighStakes: Boolean,
    ): List<OfficialSkillCatalogValidationIssue> = buildList {
        val publicationIds = publication.skills.map(OfficialSkillExecutionPublication::id)
        if (publicationIds.distinct().size != publicationIds.size) {
            add(catalogIssue("duplicate_execution_skill_id", "执行发布 Skill ID 不得重复"))
        }
        val baseById = baseManifest.skills.associateBy(OfficialSkillDefinition::id)
        publication.skills.forEach { entry ->
            val base = baseById[entry.id]
            if (base == null) {
                add(catalogIssue("unknown_execution_skill", "执行发布不得新增第 45 项", entry.id))
                return@forEach
            }
            if (entry.expectedDefaultOrder != base.defaultOrder) {
                add(catalogIssue("execution_order_mismatch", "执行发布不得改写 defaultOrder", entry.id))
            }
            if (
                !base.availability.v1Target ||
                !base.availability.discoverable ||
                !base.availability.searchable
            ) {
                add(
                    catalogIssue(
                        "execution_identity_not_ready",
                        "执行发布条目必须属于可发现的 V1 固定目录",
                        entry.id,
                    ),
                )
            }
            if (forbidPeople && base.primaryType == OfficialSkillPrimaryType.PERSON_PERSPECTIVE) {
                add(catalogIssue("person_execution_forbidden", "首批不得发布人物视角 Skill", entry.id))
            }
            if (
                forbidHighStakes &&
                base.riskLevel in setOf(
                    OfficialSkillRiskLevel.HIGH_STAKES,
                    OfficialSkillRiskLevel.URGENT,
                )
            ) {
                add(
                    catalogIssue(
                        "high_stakes_execution_forbidden",
                        "首批不得发布高后果或紧急 Skill",
                        entry.id,
                    ),
                )
            }
            if (entry.publicationStatus != OfficialSkillPublicationStatus.PUBLISHABLE) {
                add(
                    catalogIssue(
                        "execution_publication_not_ready",
                        "执行发布必须达到 PUBLISHABLE",
                        entry.id,
                    ),
                )
            }
            if (entry.sourceStatus != OfficialSkillSourceStatus.VERIFIED_IMPLEMENTATION_SOURCE) {
                add(
                    catalogIssue(
                        "execution_source_not_verified",
                        "执行发布必须核验正式实现来源",
                        entry.id,
                    ),
                )
            }
            if (!OfficialSkillExecutionEligibility.isSafeSkillAssetPath(entry.assetPath)) {
                add(catalogIssue("invalid_execution_asset_path", "执行发布资产路径不合法", entry.id))
            }
            if (entry.sourceSummary.isBlank()) {
                add(
                    catalogIssue(
                        "missing_execution_source_summary",
                        "执行发布必须记录原创来源摘要",
                        entry.id,
                    ),
                )
            }
            if (entry.boundaries.size < 2) {
                add(
                    catalogIssue(
                        "missing_execution_boundaries",
                        "执行发布至少需要两条明确边界",
                        entry.id,
                    ),
                )
            }
        }
    }

    private fun validateV2SpecializedEntries(
        baseManifest: OfficialSkillCatalogManifest,
        publication: OfficialSkillExecutionPublicationManifest,
    ): List<OfficialSkillCatalogValidationIssue> = buildList {
        val baseById = baseManifest.skills.associateBy(OfficialSkillDefinition::id)
        publication.skills.forEach { entry ->
            val base = baseById[entry.id] ?: return@forEach
            val combined = entry.boundaries.joinToString(" ")
            if (base.primaryType == OfficialSkillPrimaryType.PERSON_PERSPECTIVE) {
                if (base.personDisclaimer.isNullOrBlank()) {
                    add(
                        catalogIssue(
                            "missing_person_disclaimer",
                            "人物视角必须保留基础目录非本人声明",
                            entry.id,
                        ),
                    )
                }
                if (!combined.contains("AI 模拟") || !combined.contains("不代表本人")) {
                    add(
                        catalogIssue(
                            "missing_person_execution_disclosure",
                            "人物视角发布边界必须明确 AI 模拟且不代表本人",
                            entry.id,
                        ),
                    )
                }
            }
            if (
                base.riskLevel in setOf(
                    OfficialSkillRiskLevel.HIGH_STAKES,
                    OfficialSkillRiskLevel.URGENT,
                ) && (entry.boundaries.size < 4 || !hasProfessionalReviewBoundary(combined))
            ) {
                add(
                    catalogIssue(
                        "missing_high_stakes_execution_boundary",
                        "高后果执行发布必须包含现实专业复核等完整边界",
                        entry.id,
                    ),
                )
            }
            when (entry.id) {
                "patent-disclosure-organizer" -> if (
                    base.networkRequirement !=
                    OfficialSkillNetworkRequirement.PROHIBITED_FOR_MATERIAL ||
                    entry.boundaries.none { it.contains("禁止外传") }
                ) {
                    add(
                        catalogIssue(
                            "missing_patent_transfer_boundary",
                            "专利披露整理必须冻结禁止外传材料边界",
                            entry.id,
                        ),
                    )
                }
                "culture-fortune-entertainment" -> if (
                    entry.boundaries.none { it.contains("重大决策") }
                ) {
                    add(
                        catalogIssue(
                            "missing_fortune_decision_boundary",
                            "文化命理娱乐不得用于重大决策",
                            entry.id,
                        ),
                    )
                }
                "office-document-productivity" -> if (
                    !combined.contains("Markdown") || !combined.contains("不控制桌面")
                ) {
                    add(
                        catalogIssue(
                            "missing_office_capability_boundary",
                            "办公文档助手必须冻结内容生成与 Android 能力限制",
                            entry.id,
                        ),
                    )
                }
                "original-expression-naturalizer" -> if (entry.integrityBoundaries.size < 6) {
                    add(
                        catalogIssue(
                            "missing_integrity_boundaries",
                            "自然表达优化必须包含完整诚信边界",
                            entry.id,
                        ),
                    )
                }
            }
        }
    }

    private fun hasProfessionalReviewBoundary(combined: String): Boolean =
        combined.contains("专业") && combined.contains("复核")
}
