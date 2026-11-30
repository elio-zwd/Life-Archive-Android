package com.elio.jianyu.roundtable

import com.elio.jianyu.network.InteractionAttemptLimitException
import com.elio.jianyu.network.InteractionResultUnconfirmedException
import com.elio.jianyu.network.DeepSeekEmptyResponseException
import com.elio.jianyu.network.isInteractionContextUnavailable
import com.elio.jianyu.network.retry.ApiCallFailure
import com.elio.jianyu.network.retry.ApiExecutionException

internal class ConversationStageTimeoutException(val stage: String) : Exception("对话阶段等待超时：$stage")
internal fun conversationFailureNotice(error: Throwable): String = when {
    error is ConversationStageTimeoutException -> "回答等待超时，可稍后重试。"
    isInteractionContextUnavailable(error) ->
        "会话上下文恢复失败，原消息已保留，可稍后重试。"
    error is ApiExecutionException -> when (val failure = error.failure) {
        is ApiCallFailure.Network -> "网络连接中断，可检查网络后重试。"
        is ApiCallFailure.Serialization -> if (failure.cause is DeepSeekEmptyResponseException) {
            "服务未返回可展示的回答，可稍后重试。"
        } else "服务响应未能正确解析，可稍后重试。"
        is ApiCallFailure.Http -> when (failure.code) {
            429 -> failure.retryAfterMs?.takeIf { it > 0 }?.let { wait ->
                val seconds = (wait - 1) / 1000 + 1
                "请求受到限流，请等待 $seconds 秒后重试。"
            } ?: "请求受到限流，请稍后重试或检查密钥配额。"
            401, 403 -> "服务鉴权或权限检查失败，请检查密钥配置。"
            400, 404 -> "服务未接受本次参数或上下文，请检查模型配置或缩短输入后重试。"
            503 -> "模型服务暂时不可用（HTTP 503），可稍后重试或在模型配置中选择其他模型。"
            in 500..599 -> "服务暂时不可用，可稍后重试。"
            else -> "服务拒绝了本次请求，可检查配置后重试。"
        }
        is ApiCallFailure.Unknown -> when (failure.cause) {
            is InteractionAttemptLimitException -> "本次生成已结束，可手动重试。"
            is InteractionResultUnconfirmedException -> "未能取回原请求的完整回答，可手动重试。"
            else -> "回答生成中断，可稍后重试。"
        }
    }
    else -> "回答生成中断，可稍后重试。"
}
