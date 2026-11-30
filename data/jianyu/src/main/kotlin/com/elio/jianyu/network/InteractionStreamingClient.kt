package com.elio.jianyu.network

import android.content.Context
import com.elio.lifearchive.data.jianyu.BuildConfig
import com.elio.jianyu.network.keys.ApiKeyLease
import com.elio.jianyu.network.retry.ApiCallFailure
import com.elio.jianyu.network.retry.ApiRetryPolicy
import com.elio.jianyu.roundtable.DefaultDelayProvider
import com.elio.jianyu.roundtable.DelayProvider
import com.elio.jianyu.roundtable.RequestBudgetTracker
import com.elio.jianyu.telemetry.CloudInteractionRequestPolicy
import com.elio.jianyu.telemetry.DiagnosticExchangeTag
import com.elio.jianyu.telemetry.PrivacySafeLogger
import com.elio.jianyu.telemetry.TelemetryEventFactory
import com.elio.jianyu.telemetry.TelemetryLevel
import com.elio.jianyu.telemetry.TelemetryRepository
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import retrofit2.HttpException

data class StreamedInteraction(
    val id: String,
    val outputText: String,
    val model: String? = null,
    val status: String = "completed",
    val usage: InteractionUsage? = null,
    val keyId: String? = null,
)

/**
 * Interactions API 的 SSE 客户端。
 *
 * 仅把 model_output 步骤中的 text delta 暴露给界面，thought 等内部步骤不会进入聊天记录。
 * 每次重试开始前都会通知调用方重置当前 Pending 文本，避免不同尝试的内容相互拼接。
 */
object GeminiInteractionsTransport {
    private const val TAG = "InteractionStreaming"
    internal const val STREAMING_ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/interactions?alt=sse"
    private const val API_REVISION = "2026-05-20"
    private const val MIN_UI_UPDATE_INTERVAL_NS = 75_000_000L
    private const val MIN_UI_UPDATE_GROWTH = 64

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = false
    }

    suspend fun createInteraction(
        context: Context,
        request: CreateInteractionRequest,
        sessionId: Long,
        attemptPlan: List<ApiKeyLease>,
        tracker: RequestBudgetTracker,
        operationName: String,
        postBudget: InteractionPostBudget = InteractionPostBudget(),
        prepareRequestForKey: suspend (ApiKeyLease, CreateInteractionRequest) -> CreateInteractionRequest = { _, value -> value },
        delayProvider: DelayProvider = DefaultDelayProvider,
        isRequired: Boolean = true,
        reserveForRequired: Int = 0,
        onAttemptStarted: suspend () -> Unit = {},
        onTextUpdate: suspend (String) -> Unit = {},
        allowFallbackGeneration: Boolean = true,
        singleSubmission: Boolean = false,
    ): StreamedInteraction {
        TelemetryRepository.init(context)
        val telemetryPhase = when {
            operationName == "JianyuExecution" -> "execution_stream"
            else -> "answer_stream"
        }
        var streamingRequest = request
        var selectedKeyId: String? = null
        fun beforePost() {
            postBudget.consume()
            if (isRequired) tracker.tryConsumeRequired() else tracker.tryConsumeOptional()
        }
        return AiManager.requests(context, AiProvider.GEMINI).execute(
            sessionId = sessionId,
            attemptPlan = if (singleSubmission) attemptPlan.take(1) else attemptPlan,
            operationName = operationName,
            delayProvider = delayProvider,
            onKeySelected = { lease ->
                postBudget.ensureAvailable()
                val prepared = prepareRequestForKey(lease, request)
                val policy = CloudInteractionRequestPolicy.apply(prepared.store, prepared.previousInteractionId)
                streamingRequest = prepared.copy(store = policy.store, stream = true, previousInteractionId = policy.previousInteractionId)
                selectedKeyId = lease.keyId
            },
            onAttemptStarted = { onAttemptStarted(); beforePost() },
            retryJitterMs = { kotlin.random.Random.nextLong(0L, 501L) },
            canRetry = { !singleSubmission && postBudget.hasAvailable() },
            failureClassifier = ::classifyInteractionFailure,
        ) { secret ->
            executeInteractionAttempt(
                allowFallbackGeneration = allowFallbackGeneration && !singleSubmission,
                stream = { onCreated ->
                    try {
                        streamSingleAttempt(
                            apiKey = secret,
                            request = streamingRequest,
                            onTextUpdate = onTextUpdate,
                            onInteractionCreated = onCreated,
                            telemetryPhase = telemetryPhase,
                            singleSubmission = singleSubmission,
                        ).copy(keyId = selectedKeyId)
                    } catch (error: Exception) {
                        postBudget.recordFailure(error, selectedKeyId)
                        throw error
                    }
                },
                retrieve = { id ->
                    val startedAt = System.currentTimeMillis()
                    val recovered = try {
                        if (streamingRequest.store == true) retrieveInteractionResult {
                            val service = if (singleSubmission) GeminiRestTransport.singleConversationService
                                else GeminiRestTransport.conversationService
                            service.getInteraction(id, secret)
                        }?.copy(keyId = selectedKeyId) else null
                    } catch (error: Exception) {
                        postBudget.recordFailure(error, selectedKeyId)
                        recordConversationPhase("stream_recovery", System.currentTimeMillis() - startedAt, false, attempts = postBudget.used)
                        throw error
                    }
                    recordConversationPhase("stream_recovery", System.currentTimeMillis() - startedAt, recovered != null, recovered?.usage, postBudget.used)
                    if (recovered != null) onTextUpdate(recovered.outputText)
                    recovered
                },
                fallback = {
                    postBudget.ensureAvailable()
                    onAttemptStarted()
                    beforePost()
                    val startedAt = System.currentTimeMillis()
                    try {
                        val result = GeminiRestTransport.conversationService.createInteraction(
                            apiKey = secret, request = streamingRequest.copy(stream = false),
                        ).asStreamed().copy(keyId = selectedKeyId)
                        onTextUpdate(result.outputText)
                        recordConversationPhase("non_streaming_fallback", System.currentTimeMillis() - startedAt, true, result.usage, postBudget.used)
                        result
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        postBudget.recordFailure(error, selectedKeyId)
                        recordConversationPhase("non_streaming_fallback", System.currentTimeMillis() - startedAt, false, attempts = postBudget.used)
                        throw error
                    }
                },
            )
        }
    }

    private suspend fun streamSingleAttempt(
        apiKey: String,
        request: CreateInteractionRequest,
        onTextUpdate: suspend (String) -> Unit = {},
        onInteractionCreated: (String) -> Unit = {},
        telemetryPhase: String = "answer_stream",
        singleSubmission: Boolean = false,
    ): StreamedInteraction {
        val body = json.encodeToString(request)
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val exchange = DiagnosticExchangeTag()
        val httpRequest = Request.Builder()
            .tag(DiagnosticExchangeTag::class.java, exchange)
            .tag(com.elio.jianyu.telemetry.DiagnosticContext::class.java,
                (com.elio.jianyu.telemetry.DiagnosticContext.current() ?: com.elio.jianyu.telemetry.DiagnosticContext()).copy(model = request.model))
            .url(STREAMING_ENDPOINT)
            .header("x-goog-api-key", apiKey)
            .header("Api-Revision", API_REVISION)
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .post(body)
            .build()

        val accumulator = InteractionSseAccumulator()
        var streamFailure: Throwable? = null
        var lastDeliveredText = ""
        var lastDeliveryNanos = 0L

        try {
            streamFrames(httpRequest, singleSubmission).withInteractionEventTimeout().firstOrNull { data ->
                val progress = try {
                    accumulator.accept(data)
                } catch (error: SerializationException) {
                    throw InteractionStreamProtocolException(
                        "Interaction stream frame could not be parsed",
                        error,
                    )
                }
                accumulator.interactionId?.let(onInteractionCreated)
                if (
                    (progress.textChanged || progress.flushSuggested) &&
                    progress.text != lastDeliveredText
                ) {
                    val now = System.nanoTime()
                    val growth = progress.text.length - lastDeliveredText.length
                    val shouldDeliver = progress.flushSuggested ||
                        growth >= MIN_UI_UPDATE_GROWTH ||
                        now - lastDeliveryNanos >= MIN_UI_UPDATE_INTERVAL_NS
                    if (shouldDeliver) {
                        onTextUpdate(progress.text)
                        lastDeliveredText = progress.text
                        lastDeliveryNanos = now
                    }
                }
                accumulator.completed
            }

            if (!accumulator.completed) {
                throw InteractionStreamProtocolException("Interaction stream closed before completion")
            }
            val outputText = accumulator.outputText.trim()
            if (outputText.isBlank()) {
                throw InteractionStreamProtocolException("Interaction stream returned no model text")
            }
            if (outputText != lastDeliveredText) {
                onTextUpdate(outputText)
            }
            val interactionId = accumulator.interactionId
                ?.takeIf(String::isNotBlank)
                ?: throw InteractionStreamProtocolException("Interaction stream returned no interaction id")
            return StreamedInteraction(interactionId, outputText, accumulator.interactionModel, accumulator.status, accumulator.usage)
        } catch (error: CancellationException) {
            streamFailure = error
            throw error
        } catch (error: Exception) {
            streamFailure = error
            throw error
        } finally {
            if (singleSubmission && streamFailure != null && accumulator.outputText.length > lastDeliveredText.length) {
                // 断流时节流缓冲中的末尾内容也属于已收到的回复。
                withContext(NonCancellable) { runCatching { onTextUpdate(accumulator.outputText) } }
            }
            exchange.id?.let { id ->
                TelemetryRepository.update(id) { event ->
                    event.copy(model = request.model, hasThoughtStep = accumulator.hasThoughtStep,
                        inputTokens = accumulator.usage?.totalInputTokens,
                        outputTokens = accumulator.usage?.totalOutputTokens,
                        phase = telemetryPhase,
                        failureType = when {
                            streamFailure == null && accumulator.completed && event.statusCode?.let { it in 200..299 } == true -> null
                            streamFailure == null -> event.failureType
                            streamFailure is StreamingHttpException -> event.failureType
                            streamFailure is InteractionStreamStalledException -> "STREAM_STALLED"
                            streamFailure is kotlinx.coroutines.TimeoutCancellationException -> "TIMEOUT"
                            streamFailure is CancellationException -> "CANCELLED"
                            else -> "STREAM_FAILED"
                        },
                        errorMessage = streamFailure?.let { com.elio.jianyu.telemetry.DiagnosticCredentials.text(it.stackTraceToString(), listOf(apiKey)) },
                        recoveryResult = if (streamFailure == null && accumulator.completed) "SUCCESS" else "FAILED",
                    )
                }
            }
        }
    }

    private fun streamFrames(
        request: Request,
        singleSubmission: Boolean,
    ): Flow<String> = callbackFlow {
        var capturedId: String? = null
        val capturedGeneration = TelemetryRepository.currentGeneration()
        val client = if (singleSubmission) GeminiRestTransport.singleConversationClient else GeminiRestTransport.conversationClient
        val call = client.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                close(
                    InteractionStreamTransportException(
                        "Interaction stream transport failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                        error,
                    )
                )
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    capturedId = request.tag(DiagnosticExchangeTag::class.java)?.id
                    if (!response.isSuccessful) {
                        close(
                            streamingHttpFailure(
                                response = response,
                            )
                        )
                        return
                    }

                    val responseBody = response.body
                    if (responseBody == null) {
                        close(InteractionStreamProtocolException("Interaction stream response body is empty"))
                        return
                    }

                    try {
                        val source = responseBody.source()
                        val dataLines = mutableListOf<String>()

                        fun dispatchFrame() {
                            if (dataLines.isEmpty()) return
                            val data = dataLines.joinToString("\n")
                            dataLines.clear()
                            capturedId?.let { TelemetryRepository.streamEvent(it, capturedGeneration, data, listOfNotNull(request.header("x-goog-api-key"))) }
                            if (data != "[DONE]" && trySend(data).isFailure) {
                                throw InteractionStreamConsumerException("Interaction stream consumer is unavailable")
                            }
                        }

                        while (!source.exhausted()) {
                            val line = source.readUtf8Line() ?: break
                            when {
                                line.isEmpty() -> dispatchFrame()
                                line.startsWith("data:") -> {
                                    dataLines += line.removePrefix("data:").trimStart()
                                }
                            }
                        }
                        dispatchFrame()
                        close()
                    } catch (error: Exception) {
                        close(
                            when (error) {
                                is InteractionStreamConsumerException -> error
                                is IOException -> InteractionStreamTransportException(
                                    "Interaction stream body read failed: ${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                                    error,
                                )
                                else -> error
                            }
                        )
                    }
                }
            }
        })
        awaitClose { call.cancel() }
    }.buffer(Channel.UNLIMITED)


}

internal data class InteractionStreamProgress(
    val text: String,
    val textChanged: Boolean,
    val flushSuggested: Boolean
)

internal class InteractionSseAccumulator {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }
    private val modelOutputStepIndexes = mutableSetOf<Int>()
    private val output = StringBuilder()

    var interactionId: String? = null
        private set
    var interactionModel: String? = null
        private set
    var completed: Boolean = false
        private set
    var hasThoughtStep: Boolean = false
        private set
    var status: String = "completed"
        private set
    var usage: InteractionUsage? = null
        private set
    val outputText: String
        get() = output.toString()

    fun accept(data: String): InteractionStreamProgress {
        val envelope = json.parseToJsonElement(data) as? JsonObject
            ?: throw SerializationException("Interaction stream event must be a JSON object")
        val eventType = envelope.string("event_type") ?: envelope.string("type")
        val interaction = envelope.objectValue("interaction")
        interactionId = interaction?.string("id")
            ?: envelope.string("interaction_id")
            ?: envelope.string("id")
            ?: interactionId
        interactionModel = interaction?.string("model") ?: interactionModel
        var textChanged = false
        var flushSuggested = false

        when (eventType) {
            "step.start" -> {
                val step = envelope.objectValue("step")
                val index = envelope.intValue("index")
                if (step?.string("type") == "thought") {
                    hasThoughtStep = true
                }
                if (step?.string("type") == "model_output" && index != null) {
                    modelOutputStepIndexes.add(index)
                    val initialText = step.arrayValue("content")
                        ?.mapNotNull { item ->
                            (item as? JsonObject)
                                ?.takeIf { it.string("type") == "text" }
                                ?.string("text")
                        }
                        .orEmpty()
                        .joinToString(separator = "")
                    if (initialText.isNotEmpty()) {
                        output.append(initialText)
                        textChanged = true
                    }
                }
            }

            "step.delta" -> {
                val index = envelope.intValue("index")
                val delta = envelope.objectValue("delta")
                if (
                    index != null &&
                    index in modelOutputStepIndexes &&
                    delta?.string("type") == "text"
                ) {
                    delta.string("text")?.takeIf(String::isNotEmpty)?.let { text ->
                        output.append(text)
                        textChanged = true
                    }
                }
            }

            "step.stop" -> flushSuggested = true
            "interaction.completed" -> {
                status = interaction?.string("status") ?: envelope.string("status") ?: "completed"
                if (status !in setOf("completed", "incomplete")) {
                    val error = interaction?.objectValue("error") ?: envelope.objectValue("error")
                    throw interactionTerminalFailure("Interaction terminated without completion", error)
                }
                (interaction?.objectValue("usage") ?: envelope.objectValue("usage"))?.let {
                    usage = json.decodeFromJsonElement(InteractionUsage.serializer(), it)
                }
                completed = true
                flushSuggested = true
            }

            "interaction.failed",
            "interaction.cancelled",
            "error" -> {
                val error = envelope.objectValue("error") ?: interaction?.objectValue("error")
                throw interactionTerminalFailure(
                    "Interaction stream reported terminal event: ${eventType ?: "unknown"}",
                    error,
                )
            }
        }

        return InteractionStreamProgress(
            text = output.toString(),
            textChanged = textChanged,
            flushSuggested = flushSuggested
        )
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)

    private fun JsonObject.intValue(name: String): Int? =
        (this[name] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.objectValue(name: String): JsonObject? =
        this[name] as? JsonObject

    private fun JsonObject.arrayValue(name: String): JsonArray? =
        this[name] as? JsonArray
}

internal class StreamingHttpException(
    val code: Int,
    val retryAfterMs: Long?,
    val contextUnavailable: Boolean = false,
    val serverErrorCode: String? = null,
    val serverErrorStatus: String? = null,
) : IOException(buildString {
    append("Interaction streaming HTTP failure: $code")
    serverErrorCode?.let { append("; error.code=$it") }
    serverErrorStatus?.let { append("; error.status=$it") }
    retryAfterMs?.let { append("; retryAfterMs=$it") }
})

/** 完整响应由网络采集保存；业务分类只解析有界预览中的错误码与状态。 */
internal fun streamingHttpFailure(response: Response): StreamingHttpException {
    val errorBody = runCatching { response.peekBody(16_384).string() }.getOrNull()
    val error = runCatching {
        (Json.parseToJsonElement(errorBody.orEmpty()) as? JsonObject)?.get("error") as? JsonObject
    }.getOrNull()
    fun errorField(name: String): String? = (error?.get(name) as? JsonPrimitive)?.contentOrNull
        ?.takeIf { value ->
            value.length in 1..80 && value.all { it.isLetterOrDigit() || it == '_' || it == '-' }
        }
    return StreamingHttpException(
        code = response.code,
        retryAfterMs = ApiRetryPolicy.parseRetryAfterMs(response.header("Retry-After")),
        contextUnavailable = previousInteractionUnavailable(response.code, errorBody),
        serverErrorCode = errorField("code"),
        serverErrorStatus = errorField("status"),
    )
}

internal class InteractionStreamTransportException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal class InteractionStreamStalledException(timeoutMs: Long) : IOException(
    "流式响应连续 ${timeoutMs / 1000} 秒未收到数据事件（保活不计）",
)

internal class InteractionStreamProtocolException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

internal class InteractionStreamTerminalException(
    message: String,
    val code: String? = null,
    val contextUnavailable: Boolean = false,
) : Exception(message)

internal class InteractionStreamConsumerException(
    message: String,
) : Exception(message)

internal fun shouldFallbackToNonStreaming(error: Exception): Boolean =
    error is InteractionStreamTransportException ||
        error is InteractionStreamStalledException ||
        error is InteractionStreamProtocolException

internal fun classifyInteractionFailure(error: Exception): ApiCallFailure = when (error) {
    is StreamingHttpException -> if (error.contextUnavailable) {
        ApiCallFailure.Unknown(InteractionContextUnavailableException())
    } else ApiCallFailure.Http(error.code, error.retryAfterMs)
    is HttpException -> if (previousInteractionUnavailable(error.code(), runCatching { error.response()?.errorBody()?.string()?.take(16_384) }.getOrNull())) {
        ApiCallFailure.Unknown(InteractionContextUnavailableException())
    } else ApiCallFailure.Http(error.code(), ApiRetryPolicy.parseRetryAfterMs(error.response()?.headers()?.get("Retry-After")))
    is InteractionStreamTerminalException -> if (error.contextUnavailable) {
        ApiCallFailure.Unknown(InteractionContextUnavailableException())
    } else interactionErrorHttpCode(error.code)?.let { ApiCallFailure.Http(it) } ?: ApiCallFailure.Unknown(error)
    is InteractionStreamProtocolException,
    is SerializationException -> ApiCallFailure.Serialization(error)
    is IOException -> ApiCallFailure.Network(error)
    else -> ApiCallFailure.Unknown(error)
}
