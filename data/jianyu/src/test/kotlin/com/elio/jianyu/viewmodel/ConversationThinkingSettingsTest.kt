package com.elio.jianyu.viewmodel

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.elio.jianyu.network.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationThinkingSettingsTest {
    private fun preferences() = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("roundtable_settings", Context.MODE_PRIVATE)

    @Test fun allLegacyLabelsPersistAndReopenWithoutChangingThePreferenceKey() {
        val prefs = preferences()
        assertEquals("标准", ConversationThinkingSettings(prefs).state.value)
        for (value in ConversationThinkingIntensity.entries) {
            val settings = ConversationThinkingSettings(prefs)
            settings.select(value.label)
            assertEquals(value.label, prefs.getString("thinking_intensity", null))
            assertEquals(value.label, settings.state.value)
            assertEquals(value.label, ConversationThinkingSettings(prefs).state.value)
        }
    }

    @Test fun unknownAndWrongTypedOldValuesFallBackWithoutRewritingOtherSettings() {
        val prefs = preferences()
        prefs.edit().putString("thinking_intensity", "unknown-old-value").putBoolean("is_auto_next_enabled", false).commit()
        assertEquals("标准", ConversationThinkingSettings(prefs).state.value)
        assertEquals("unknown-old-value", prefs.getString("thinking_intensity", null))
        assertFalse(prefs.getBoolean("is_auto_next_enabled", true))
        prefs.edit().putInt("thinking_intensity", 7).commit()
        val settings = ConversationThinkingSettings(prefs)
        assertEquals("标准", settings.state.value)
        settings.select("深度")
        assertEquals("深度", settings.state.value)
        prefs.edit().clear().commit()
        settings.reload()
        assertEquals("标准", settings.state.value)
    }

    @Test fun roleAnswerPayloadUsesThreeNativeDeepSeekLevelsButKeepsFixedExecutionMappings() {
        val efforts = listOf("极简", "标准", "深度").map { label ->
            val level = roundtableThinkingLevel(label, AiModel.DEEPSEEK_V4_FLASH)
            val configuration = requireNotNull(deepSeekThinkingConfiguration(level))
            val json = Json.parseToJsonElement(Json.encodeToString(DeepSeekChatCompletionRequest(
                model = AiModel.DEEPSEEK_V4_FLASH.modelId,
                messages = listOf(DeepSeekMessage("user", "合成问题")),
                thinking = configuration.thinking,
                reasoningEffort = configuration.reasoningEffort,
            ))).jsonObject
            assertEquals("enabled", json.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content)
            json.getValue("reasoning_effort").jsonPrimitive.content
        }
        assertEquals(listOf("low", "high", "max"), efforts)
        assertEquals("high", requireNotNull(deepSeekThinkingConfiguration("high")).reasoningEffort)
        assertNull(deepSeekThinkingConfiguration(null))
    }
}
