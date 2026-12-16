package com.elio.lifearchive.data.ai

import com.elio.jianyu.network.AiModel
import com.elio.jianyu.network.AiProvider
import com.elio.lifearchive.domain.ai.AiRequest
import com.elio.lifearchive.domain.ai.AiRole
import kotlinx.serialization.json.*
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

private fun AiProvider.authorizedRequest(url: String, secret: String): Request.Builder {
    val builder = Request.Builder().url(url)
    return when (this) {
        AiProvider.GEMINI -> builder.header("x-goog-api-key", secret)
        AiProvider.DEEPSEEK -> builder.header("Authorization", "Bearer $secret")
    }
}

internal fun createValidationRequest(provider: AiProvider, secret: String): Request {
    val url = when (provider) {
        AiProvider.GEMINI -> "https://generativelanguage.googleapis.com/v1beta/models"
        AiProvider.DEEPSEEK -> "https://api.deepseek.com/models"
    }
    return provider.authorizedRequest(url, secret).build()
}

internal fun createTextRequest(request: AiRequest, model: AiModel, secret: String): Request {
    val (url, body) = when (model.provider) {
        AiProvider.GEMINI ->
            "https://generativelanguage.googleapis.com/v1beta/models/${model.modelId}:streamGenerateContent?alt=sse" to
                geminiBody(request, model)
        AiProvider.DEEPSEEK -> "https://api.deepseek.com/chat/completions" to deepSeekBody(request, model)
    }
    return model.provider.authorizedRequest(url, secret)
        .post(body.toString().toRequestBody("application/json".toMediaType())).build()
}

private fun geminiBody(request: AiRequest, model: AiModel) = buildJsonObject {
    putJsonObject("systemInstruction") { putJsonArray("parts") { add(buildJsonObject { put("text", request.instruction) }) } }
    putJsonArray("contents") { request.messages.forEach { message -> add(buildJsonObject {
        put("role", if (message.role == AiRole.USER) "user" else "model")
        putJsonArray("parts") { add(buildJsonObject { put("text", message.text) }) }
    }) } }
    putJsonObject("generationConfig") {
        put("maxOutputTokens", 2048)
        if (model == AiModel.GEMINI_4_HYDROGEN) {
            // Hydrogen 默认使用高思考档。短答复的令牌预算也包含思考令牌。
            putJsonObject("thinkingConfig") { put("thinkingLevel", "LOW") }
        }
    }
}

private fun deepSeekBody(request: AiRequest, model: AiModel) = buildJsonObject {
    put("model", model.modelId); put("stream", true); put("max_tokens", 2048)
    putJsonObject("thinking") { put("type", "disabled") }
    putJsonArray("messages") {
        add(buildJsonObject { put("role", "system"); put("content", request.instruction) })
        request.messages.forEach { message -> add(buildJsonObject {
            put("role", if (message.role == AiRole.USER) "user" else "assistant"); put("content", message.text)
        }) }
    }
}
