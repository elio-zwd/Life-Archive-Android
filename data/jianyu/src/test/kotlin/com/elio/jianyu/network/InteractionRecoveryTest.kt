package com.elio.jianyu.network

import com.elio.jianyu.network.retry.ApiRetryDecision
import com.elio.jianyu.network.retry.ApiRetryPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractionRecoveryTest {
    @Test
    fun conversationRecoversCompletedResponseFromOriginalInteraction() = runTest {
        val original = StreamedInteraction("original", "原回答")
        val result = executeInteractionAttempt(
            stream = { onCreated ->
                onCreated(original.id)
                throw InteractionStreamStalledException(60_000)
            },
            retrieve = { id ->
                assertEquals(original.id, id)
                original
            },
            fallback = { error("恢复原结果时不能重新生成") },
            allowFallbackGeneration = false,
        )
        assertSame(original, result)
    }

    @Test
    fun conversationDoesNotResendWhenOriginalInteractionHasNoResultYet() = runTest {
        val streamError = InteractionStreamStalledException(60_000)
        val failure = runCatching {
            executeInteractionAttempt(
                stream = { onCreated ->
                    onCreated("original")
                    throw streamError
                },
                retrieve = { null },
                fallback = { error("查不到现成回答时不能重新生成") },
                allowFallbackGeneration = false,
            )
        }.exceptionOrNull() as InteractionResultUnconfirmedException
        assertSame(streamError, failure.cause)
        assertEquals(
            ApiRetryDecision.STOP_REQUEST,
            ApiRetryPolicy.getDecision(classifyInteractionFailure(failure), 0),
        )
    }

    @Test
    fun conversationDoesNotResendWhenTransportDropsBeforeInteractionIdArrives() = runTest {
        val streamError = InteractionStreamTransportException("连接断开")
        val failure = runCatching {
            executeInteractionAttempt(
                stream = { throw streamError },
                retrieve = { error("没有原请求 ID，无法查询") },
                fallback = { error("没有收到 ID 也不能断定服务器未收到请求") },
                allowFallbackGeneration = false,
            )
        }.exceptionOrNull()
        assertTrue(failure is InteractionResultUnconfirmedException)
        assertSame(streamError, failure?.cause)
    }

    @Test
    fun conversationDoesNotResendAfterOriginalInteractionLookupFails() = runTest {
        val lookupError = StreamingHttpException(code = 503, retryAfterMs = null)
        val failure = runCatching {
            executeInteractionAttempt(
                stream = { onCreated ->
                    onCreated("original")
                    throw InteractionStreamStalledException(60_000)
                },
                retrieve = { throw lookupError },
                fallback = { error("查询失败时不能重新生成") },
                allowFallbackGeneration = false,
            )
        }.exceptionOrNull() as InteractionResultUnconfirmedException
        assertSame(lookupError, failure.cause)
        assertEquals(
            ApiRetryDecision.STOP_REQUEST,
            ApiRetryPolicy.getDecision(classifyInteractionFailure(failure), 0),
        )
    }

    @Test
    fun conversationPropagatesCancellationDuringLookup() = runTest {
        val cancelled = CancellationException("用户停止")
        val failure = runCatching {
            executeInteractionAttempt(
                stream = { onCreated ->
                    onCreated("original")
                    throw InteractionStreamStalledException(60_000)
                },
                retrieve = { throw cancelled },
                fallback = { error("取消后不能重新生成") },
                allowFallbackGeneration = false,
            )
        }.exceptionOrNull()
        assertSame(cancelled, failure)
    }
}
