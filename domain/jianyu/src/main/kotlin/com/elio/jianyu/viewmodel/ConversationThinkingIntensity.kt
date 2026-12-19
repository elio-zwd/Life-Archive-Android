package com.elio.jianyu.viewmodel

import com.elio.lifearchive.domain.ai.AiThinkingLevel

/** 标签沿用旧设置，避免升级或模型切换重置用户已选择的档位。 */
enum class ConversationThinkingIntensity(val label: String, val level: AiThinkingLevel, val directive: String) {
    MINIMAL("极简", AiThinkingLevel.MINIMAL, "优先直接结论与必要依据，保持简洁，不展开次要分支。"),
    STANDARD("标准", AiThinkingLevel.MEDIUM, "给出清晰结论、核心依据、主要条件与可执行下一步。"),
    DEEP("深度", AiThinkingLevel.HIGH, "充分检查关键假设、证据、适用条件与风险，再给出结构化结论。"),
    ;

    fun next(): ConversationThinkingIntensity = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromLabel(value: String?): ConversationThinkingIntensity = entries.firstOrNull { it.label == value } ?: STANDARD
    }
}
