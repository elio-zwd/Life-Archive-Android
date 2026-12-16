package com.elio.jianyu.viewmodel

import com.elio.jianyu.roundtable.OrchestrationResult
import com.elio.jianyu.roundtable.RoundtableBudget

private const val DEFAULT_SESSION_ROLE_COUNT = 2
private val DEFAULT_SESSION_ROLE_IDS = listOf("naval_ravikant", "richard_feynman")

internal fun resolveDefaultSessionRoleIds(availableIds: List<String>): List<String> {
    val available = availableIds.distinct()
    val preferred = DEFAULT_SESSION_ROLE_IDS.filter { it in available }
    return (preferred + available.filterNot { it in preferred })
        .take(DEFAULT_SESSION_ROLE_COUNT)
}

internal fun buildRetryableCharacterIds(
    failedCharacters: List<String>,
    timedOutCharacters: List<String>
): List<String> {
    val combined = ArrayList<String>(failedCharacters.size + timedOutCharacters.size)
    for (id in failedCharacters) {
        if (id !in combined) combined.add(id)
    }
    for (id in timedOutCharacters) {
        if (id !in combined) combined.add(id)
    }
    return combined
}

internal fun remainingRetryableCharacterIds(
    initialTargetIds: List<String>,
    completedIds: Set<String>
): List<String> {
    return initialTargetIds.filter { id -> id !in completedIds }
}

internal fun thinkingIntensityDirective(intensity: String): String = when (intensity) {
    "极简" -> "优先直接结论与必要依据，保持简洁，不展开次要分支。"
    "深度" -> "充分检查关键假设、证据、适用条件与风险，再给出结构化结论。"
    else -> "给出清晰结论、核心依据、主要条件与可执行下一步。"
}

internal fun roundtableThinkingLevel(intensity: String): String = when (intensity) {
    "极简" -> "minimal"
    "深度" -> "high"
    else -> "medium"
}

/** 点名回复只能落到当前会话阵容；未点名时保持阵容顺序并去重。 */
internal fun resolveRequestedSkillRoleIds(
    participantIds: List<String>,
    targetCharacterId: String?,
): List<String> {
    val distinctParticipantIds = participantIds.distinct()
    return if (targetCharacterId == null) {
        distinctParticipantIds
    } else {
        distinctParticipantIds.filter { it == targetCharacterId }
    }
}

internal fun buildRoundtableFeedback(
    result: OrchestrationResult,
    budget: RoundtableBudget
): String? {
    val notices = mutableListOf<String>()
    if (result.isLimitExceeded) {
        notices += "本次请求最多由 ${budget.maxCharactersPerQuestion} 位 Skill 角色回答。"
    }
    val completedCount = result.completedCharacters.size
    val failedCount = result.failedCharacters.size
    val timedOutCount = result.timedOutCharacters.size
    if (failedCount > 0) {
        notices += when {
            completedCount == 0 && timedOutCount == failedCount ->
                "本次请求的 Skill 角色均未能在规定时间内完成回答，请稍后重试。"
            completedCount == 0 ->
                "本次请求的 Skill 角色均未能完成回答，请检查网络或 API Key 后重试。"
            timedOutCount > 0 ->
                "已保留 ${completedCount} 位 Skill 角色的回复；另有 ${failedCount} 位未完成，其中 ${timedOutCount} 位超时。"
            else ->
                "已保留 ${completedCount} 位 Skill 角色的回复；另有 ${failedCount} 位未完成。"
        }
    }
    return notices.takeIf { it.isNotEmpty() }?.joinToString("\n")
}
