package com.elio.jianyu.skill.knowledge

import kotlinx.serialization.Serializable

@Serializable
internal data class SkillKnowledgeManifest(
    val schemaVersion: Int,
    val model: String,
    val vectorDimension: Int,
    val vectorEncoding: String,
    val skills: List<SkillKnowledgeSkill>,
    val sourceManifestSha256: String? = null,
    val modelSha256: String? = null,
    val tokenizerSha256: String? = null,
    val vectorSha256: String? = null,
)
