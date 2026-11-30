package com.elio.jianyu.skill.knowledge

data class ConversationSkillSource(
    val title: String,
    val relativePath: String,
    val coverage: Coverage,
    val sections: List<String> = emptyList(),
) {
    enum class Coverage { FULL, SECTIONS, OMITTED }
}

data class ConversationSkillSources(
    val files: List<ConversationSkillSource> = emptyList(),
    val unavailable: Boolean = false,
)
