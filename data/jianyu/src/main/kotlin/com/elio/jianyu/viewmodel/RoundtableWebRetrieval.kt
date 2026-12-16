package com.elio.jianyu.viewmodel

import android.content.Context
import com.elio.jianyu.execution.SearchMode
import com.elio.jianyu.network.AiManager
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.network.AiRuntimeConfiguration
import com.elio.jianyu.network.AiUseCase
import com.elio.jianyu.network.CreateInteractionRequest
import com.elio.jianyu.network.DeepSeekTransport
import com.elio.jianyu.network.GeminiRestTransport
import com.elio.jianyu.network.Interaction
import com.elio.jianyu.network.Tool
import com.elio.jianyu.network.keys.ConversationKeyContext
import com.elio.jianyu.network.outputText
import com.elio.jianyu.network.recordConversationPhase
import com.elio.jianyu.roundtable.ConversationTimeouts
import com.elio.jianyu.roundtable.RequestBudgetTracker
import com.elio.jianyu.telemetry.PrivacySafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

@kotlinx.serialization.Serializable
data class BrokerDecision(
    val needSearch: Boolean = false,
    val searchQueries: List<String> = emptyList(),
)

private val brokerJson = Json { ignoreUnknownKeys = true }

internal fun parseBrokerDecision(brokerText: String): BrokerDecision {
    val cleanedReply = brokerText
        .replace("```json", "")
        .replace("```", "")
        .trim()

    return try {
        if (cleanedReply.isNotBlank()) {
            brokerJson.decodeFromString<BrokerDecision>(cleanedReply)
        } else {
            BrokerDecision()
        }
    } catch (_: Exception) {
        PrivacySafeLogger.w(
            "RoundtableViewModel",
            "Web decision response was not valid JSON; using bounded fallback parsing"
        )
        val needSearch = cleanedReply.contains("\"needSearch\"\\s*:\\s*true".toRegex())
        val searchQueries = runCatching {
            val pattern = "\"searchQueries\"\\s*:\\s*\\[([^\\]]+)\\]".toRegex()
            val arrayContent = pattern.find(cleanedReply)?.groupValues?.get(1).orEmpty()
            if (arrayContent.isBlank()) emptyList() else {
                "\"([^\"]+)\"".toRegex()
                    .findAll(arrayContent)
                    .map { it.groupValues[1] }
                    .toList()
            }
        }.getOrDefault(emptyList())
        BrokerDecision(needSearch = needSearch, searchQueries = searchQueries)
    }
}

internal fun BrokerDecision.forSearch(
    mode: SearchMode,
    retrievalQuery: String,
    limit: Int,
): BrokerDecision {
    var finalNeedSearch = needSearch
    val finalQueries = searchQueries
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .take(limit)
        .toMutableList()

    if (mode == SearchMode.ON) {
        finalNeedSearch = true
        if (finalQueries.isEmpty()) {
            finalQueries.add(retrievalQuery.ifBlank { "最新进展" })
        }
    }
    return BrokerDecision(finalNeedSearch, finalQueries)
}

// trimIndent 在插入多行上下文后执行，保留模板原缩进以兼容既有请求。
internal fun brokerPrompt(mode: SearchMode, promptWithContext: String): String = when (mode) {
    SearchMode.AUTO -> """
                            你是一个联网检索决策代理。
                            请判断当前问题是否依赖最新实时信息、新闻或外部可核验事实。
                            如果需要，将 needSearch 设为 true，并给出 1-3 个精准 searchQueries；
                            如果不需要，将 needSearch 设为 false 且 searchQueries 为空数组。

                            【对话上下文】
                            $promptWithContext

                            【输出规范】
                            只返回纯 JSON：
                            {
                              "needSearch": true,
                              "searchQueries": ["关键词1", "关键词2"]
                            }
                        """.trimIndent()

    SearchMode.ON -> """
                            你是一个联网检索决策代理。当前用户已强制开启联网搜索。
                            needSearch 必须为 true，并根据当前问题给出 1-3 个精准 searchQueries。

                            【对话上下文】
                            $promptWithContext

                            【输出规范】
                            只返回纯 JSON：
                            {
                              "needSearch": true,
                              "searchQueries": ["关键词1"]
                            }
                        """.trimIndent()

    SearchMode.OFF -> error("关闭联网时不得调用联网决策 Broker")
}

/** 使用本轮捕获的模型配置和共享预算。联网决策及所有查询共用一次超时。 */
internal class RoundtableWebRetrieval(
    private val context: Context,
    private val sessionId: Long,
    private val configuration: AiRuntimeConfiguration,
    private val tracker: RequestBudgetTracker,
) {
    suspend fun retrieve(
        mode: SearchMode,
        question: String,
        promptWithContext: String,
        queryLimit: Int,
    ): String {
        if (mode == SearchMode.OFF) return ""
        var allSearchInfoText = ""
        val retrievalStarted = System.currentTimeMillis()
        val retrievalCompleted = withTimeoutOrNull(ConversationTimeouts.RETRIEVAL_MS) {
            withContext(ConversationKeyContext(null)) {
                val decision = decide(brokerPrompt(mode, promptWithContext))
                val plan = decision.forSearch(mode, question, queryLimit)
                if (plan.needSearch) {
                    val searchInfos = search(plan.searchQueries, promptWithContext)
                    if (searchInfos.isNotEmpty()) {
                        allSearchInfoText =
                            "\n\n=== 联网接地搜索资料 ===\n" + searchInfos.joinToString("\n")
                    }
                }
                true
            }
        } ?: false
        recordConversationPhase("web_retrieval", System.currentTimeMillis() - retrievalStarted, retrievalCompleted)
        return allSearchInfoText
    }

    private suspend fun decide(brokerPrompt: String): BrokerDecision {
        val brokerModel = configuration.modelFor(AiUseCase.MATERIAL_BROKER)
        val brokerPlan = AiManager.keys(context, brokerModel.provider).createAttemptPlan(sessionId)
        val brokerText = try {
            when (brokerModel.provider) {
                AiProvider.GEMINI -> GeminiRestTransport.createInteraction(
                    context = context,
                    request = CreateInteractionRequest(
                        model = brokerModel.modelId,
                        input = JsonPrimitive(brokerPrompt),
                        systemInstruction = "只负责联网检索决策；不要选择或请求任何本地 Skill 文件。",
                    ),
                    sessionId = sessionId,
                    attemptPlan = brokerPlan,
                    tracker = tracker,
                    operationName = "WebDecision",
                    isRequired = false,
                    reserveForRequired = 0,
                ).outputText
                AiProvider.DEEPSEEK -> DeepSeekTransport.createChatCompletion(
                    context = context,
                    sessionId = sessionId,
                    attemptPlan = brokerPlan,
                    model = brokerModel,
                    systemInstruction = "只负责联网检索决策；不要选择或请求任何本地 Skill 文件。",
                    userContent = brokerPrompt,
                    operationName = "WebDecision",
                    tracker = tracker,
                ).choices.firstOrNull()?.message?.content.orEmpty()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            PrivacySafeLogger.e("RoundtableViewModel", "Web decision request failed", error)
            ""
        }
        val decision = parseBrokerDecision(brokerText)
        PrivacySafeLogger.d(
            "RoundtableViewModel",
            "Web decision (search=${decision.needSearch}, queries=${decision.searchQueries.size})"
        )
        return decision
    }

    private suspend fun search(finalQueries: List<String>, promptWithContext: String): List<String> {
        val searchInfos = mutableListOf<String>()
        val searchModel = configuration.modelFor(AiUseCase.WEB_GROUNDING)
        val searchPlan = AiManager.keys(context, searchModel.provider).createAttemptPlan(sessionId)
        for ((index, query) in finalQueries.withIndex()) {
            PrivacySafeLogger.d(
                "RoundtableViewModel",
                "Starting web grounding request ${index + 1}/${finalQueries.size}"
            )
            val searchRequest = CreateInteractionRequest(
                model = searchModel.modelId,
                input = JsonPrimitive(
                    "请针对以下搜索任务进行联网搜索并给出详细总结：\n任务：$query\n对话背景：$promptWithContext"
                ),
                tools = listOf(Tool(type = "google_search"))
            )

            val searchResponse = try {
                GeminiRestTransport.createInteraction(
                    context = context,
                    request = searchRequest,
                    sessionId = sessionId,
                    attemptPlan = searchPlan,
                    tracker = tracker,
                    operationName = "GoogleSearch-${index + 1}",
                    isRequired = false,
                    reserveForRequired = 0
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                PrivacySafeLogger.e(
                    "RoundtableViewModel",
                    "Web grounding request ${index + 1} failed",
                    error
                )
                null
            }
            if (searchResponse != null) searchInfos.add(searchResponse.searchInfo(index, query))
        }
        return searchInfos
    }
}

private fun Interaction.searchInfo(index: Int, query: String): String {
    val searchReplyText = outputText
    val annotations = steps
        .filter { it.type == "model_output" }
        .flatMap { step -> step.content }
        .flatMap { item -> item.annotations.orEmpty() }

    val searchInfo = StringBuilder()
    searchInfo.append("\n【联网搜索结果 #${index + 1}】\n")
    searchInfo.append("搜索任务：$query\n")
    searchInfo.append("搜索总结：\n$searchReplyText\n")
    if (annotations.isNotEmpty()) {
        searchInfo.append("参考来源：\n")
        annotations.forEach { item ->
            val title = item.title ?: "未知来源"
            val uri = item.url
            if (!uri.isNullOrBlank()) searchInfo.append("- [$title]($uri)\n")
        }
    }
    return searchInfo.toString()
}
