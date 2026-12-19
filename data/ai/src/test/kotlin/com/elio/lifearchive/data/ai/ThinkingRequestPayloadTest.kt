package com.elio.lifearchive.data.ai

import com.elio.jianyu.network.AiModel
import com.elio.jianyu.network.AiProvider
import com.elio.jianyu.network.AiUseCase
import com.elio.jianyu.network.conversationThinkingLevel
import com.elio.lifearchive.domain.ai.*
import kotlinx.serialization.json.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ThinkingRequestPayloadTest {
    private fun request(level: AiThinkingLevel? = null) = AiRequest(
        AiRequestId("jianyu-life-reference", "synthetic", "one"), AiUseCase.ROUNDTABLE_ANSWER,
        "只使用本轮确认的资料", listOf(AiMessage(AiRole.USER, "合成问题")), thinkingLevel = level,
    )

    private fun payload(model: AiModel, level: AiThinkingLevel?): JsonObject {
        val sent = createTextRequest(request(level), model, "synthetic-test-key")
        val buffer = Buffer()
        requireNotNull(sent.body).writeTo(buffer)
        return Json.parseToJsonElement(buffer.readUtf8()).jsonObject
    }

    @Test fun everyGeminiModelUsesOnlyItsSupportedThinkingParameterForTheSelectedLevel() {
        for (model in AiModel.entries.filter { it.provider == AiProvider.GEMINI }) {
            for (level in AiThinkingLevel.entries) {
                val sent = payload(model, level)
                val generation = sent.getValue("generationConfig").jsonObject
                val thinking = generation.getValue("thinkingConfig").jsonObject
                assertEquals(8192, generation.getValue("maxOutputTokens").jsonPrimitive.int)
                if (model == AiModel.GEMINI_25_FLASH_LITE) {
                    val budget = listOf(512, 2048, 4096)[level.ordinal]
                    assertEquals(setOf("thinkingBudget"), thinking.keys)
                    assertEquals(budget, thinking.getValue("thinkingBudget").jsonPrimitive.int)
                    assertTrue(budget < generation.getValue("maxOutputTokens").jsonPrimitive.int)
                } else {
                    assertEquals(setOf("thinkingLevel"), thinking.keys)
                    val expected = if (level == AiThinkingLevel.MINIMAL && model in setOf(
                        AiModel.GEMINI_4_HYDROGEN, AiModel.GEMINI_38_FLASH, AiModel.GEMINI_37_FLASH, AiModel.GEMINI_25_FLASH,
                    )) "LOW" else listOf("MINIMAL", "MEDIUM", "HIGH")[level.ordinal]
                    assertEquals(expected, thinking.getValue("thinkingLevel").jsonPrimitive.content)
                }
                assertFalse(sent.containsKey("tools"))
            }
        }
    }

    @Test fun deepSeekThreeConversationLevelsAreDistinctInActualSerializedRequests() {
        for (model in AiModel.entries.filter { it.provider == AiProvider.DEEPSEEK }) {
            val efforts = AiThinkingLevel.entries.map { level ->
                val sent = payload(model, level)
                assertEquals("enabled", sent.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
                assertEquals(model.modelId, sent.getValue("model").jsonPrimitive.content)
                assertEquals(8192, sent.getValue("max_tokens").jsonPrimitive.int)
                sent.getValue("reasoning_effort").jsonPrimitive.content
            }
            assertEquals(listOf("low", "high", "max"), efforts)
        }
    }

    @Test fun callsWithoutAnExplicitLevelKeepTheExistingShortReplyPolicy() {
        val deepSeek = payload(AiModel.DEEPSEEK_V4_FLASH, null)
        assertEquals("disabled", deepSeek.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
        assertFalse(deepSeek.containsKey("reasoning_effort"))
        assertEquals(2048, deepSeek.getValue("max_tokens").jsonPrimitive.int)
        val hydrogen = payload(AiModel.GEMINI_4_HYDROGEN, null).getValue("generationConfig").jsonObject
        assertEquals(2048, hydrogen.getValue("maxOutputTokens").jsonPrimitive.int)
        assertEquals("LOW", hydrogen.getValue("thinkingConfig").jsonObject.getValue("thinkingLevel").jsonPrimitive.content)
        assertFalse(payload(AiModel.GEMINI_25_FLASH_LITE, null).getValue("generationConfig").jsonObject.containsKey("thinkingConfig"))
    }

    @Test fun switchingModelsReevaluatesTheSameSelectionWithoutResettingIt() {
        val selected = AiThinkingLevel.HIGH
        assertEquals("high", AiModel.GEMINI_38_FLASH.conversationThinkingLevel(selected))
        assertEquals("max", AiModel.DEEPSEEK_V4_PRO.conversationThinkingLevel(selected))
        assertEquals("high", AiModel.GEMINI_35_FLASH.conversationThinkingLevel(selected))
    }
}
