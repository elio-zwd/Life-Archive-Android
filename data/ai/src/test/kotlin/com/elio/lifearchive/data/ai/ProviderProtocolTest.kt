package com.elio.lifearchive.data.ai

import com.elio.jianyu.network.AiProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ProviderProtocolTest {
    @Test fun validationUsesOnlyTheExpectedProviderHeader() {
        val gemini = createValidationRequest(AiProvider.GEMINI, "fake")
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models", gemini.url.toString())
        assertEquals("fake", gemini.header("x-goog-api-key"))
        assertNull(gemini.header("Authorization"))
        val deepSeek = createValidationRequest(AiProvider.DEEPSEEK, "fake")
        assertEquals("https://api.deepseek.com/models", deepSeek.url.toString())
        assertEquals("Bearer fake", deepSeek.header("Authorization"))
        assertNull(deepSeek.header("x-goog-api-key"))
    }

    @Test fun stopWithoutDoneOrDoneWithoutStopCannotCompleteDeepSeek() = runBlocking {
        val text = """data: {"choices":[{"delta":{"content":"正文"}}]}""" + "\n"
        val stop = """data: {"choices":[{"finish_reason":"stop"}]}""" + "\n"
        for (suffix in listOf(stop, "data: [DONE]\n", "data: {\"error\":{}}\n")) {
            val updates = mutableListOf<String>()
            try {
                readProviderText(Buffer().writeUtf8(text + suffix), AiProvider.DEEPSEEK) { updates += it }
                fail("缺失完整结束标志")
            } catch (_: SerializationException) {
                assertEquals(listOf("正文"), updates)
            }
        }
    }
}
