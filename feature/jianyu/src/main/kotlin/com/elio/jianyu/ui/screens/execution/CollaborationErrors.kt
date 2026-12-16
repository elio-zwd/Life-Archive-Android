package com.elio.jianyu.ui.screens.execution

import com.elio.jianyu.collaboration.CollaborationRepositoryException

internal fun collaborationRepositoryMessage(error: CollaborationRepositoryException): String =
    when (error.error) {
        is com.elio.jianyu.domain.RepositoryError.StorageFailure ->
            "本地存储暂时不可用，请刷新后重试。"
        is com.elio.jianyu.domain.RepositoryError.IdempotencyConflict ->
            "相同确认操作已用于不同内容，请返回后重新确认。"
        is com.elio.jianyu.domain.RepositoryError.NotFound ->
            "议题、阶段、消息或协作运行不存在。"
        is com.elio.jianyu.domain.RepositoryError.InvalidState ->
            "协作状态已变化，请刷新后重试。"
        else -> "协作操作未通过数据约束，请检查选择。"
    }

internal fun collaborationStateMessage(code: String): String = when (code) {
    "no_roster" -> "当前阶段尚无正式 Skill 阵容。"
    "historical_stage_read_only" -> "历史阶段保持只读，请返回当前阶段继续追问。"
    "standard_replay_conflict" -> "这条自由追问的恢复数据不一致，请修改输入后重新发送。"
    "standard_replay_context_unavailable" -> "原追问使用的上下文已不可用，未自动降级执行。"
    "skill_not_executable" -> "所选 Skill 当前不可执行。"
    "integrator_not_executable",
    "integrator_not_eligible_for_synthesis" -> "会议行动助手当前不具备透明整合资格。"
    "context_too_large" -> "本次上下文超过 24,000 字符，请缩短后重试。"
    "partial_synthesis_confirmation_required" -> "需要明确确认仅整合当前成功内容。"
    else -> "协作配置或状态已变化，请重新确认。"
}
