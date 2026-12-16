package com.elio.lifearchive.data.ai

import com.elio.jianyu.network.AiProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okio.BufferedSource

/** 每次尝试独立解析。Gemini 以 STOP 结束，DeepSeek 需要 stop 后收到 [DONE]。 */
internal suspend fun readProviderText(
    source: BufferedSource,
    provider: AiProvider,
    onText: suspend (String) -> Unit,
): String {
    val text = StringBuilder()
    var complete = false
    var completionReason: String? = null
    while (!source.exhausted()) {
        currentCoroutineContext().ensureActive()
        val line = source.readUtf8Line() ?: break
        if (!line.startsWith("data:")) continue
        val payload = line.removePrefix("data:").trim()
        if (payload == "[DONE]") { complete = completionReason == "stop"; break }
        if (payload.isEmpty()) continue
        val event = Json.parseToJsonElement(payload).jsonObject
        if (event["error"] != null) throw SerializationException("流式服务错误")
        if (provider == AiProvider.DEEPSEEK) {
            event["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("finish_reason")?.jsonPrimitive?.contentOrNull?.let {
                completionReason = it
            }
        }
        val delta = textDelta(provider, event)
        if (delta.isNotEmpty()) {
            text.append(delta)
            if (text.length > 64_000) throw SerializationException("回答超过限制")
            onText(text.toString())
        }
        if (provider == AiProvider.GEMINI && event["candidates"]?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("finishReason")?.jsonPrimitive?.contentOrNull == "STOP") { complete = true; break }
    }
    if (!complete || text.isBlank()) throw SerializationException("回答未完成")
    return text.toString()
}

internal fun textDelta(provider: AiProvider, event: JsonObject): String = when (provider) {
    AiProvider.GEMINI -> event["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")
        ?.jsonObject?.get("parts")?.jsonArray?.filter { it.jsonObject["thought"]?.jsonPrimitive?.booleanOrNull != true }
        ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }.orEmpty()
    AiProvider.DEEPSEEK -> event["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")
        ?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
}
