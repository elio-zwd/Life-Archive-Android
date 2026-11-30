package com.elio.jianyu.network

import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Test

class SingleSubmissionClientTest {
    @Test
    fun statusCodesAndRedirectsDoNotSubmitAgain() {
        val requestCount = AtomicInteger()
        val server = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
        val worker = Thread({
            try {
                while (!server.isClosed) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = BufferedInputStream(socket.getInputStream())
                        val status = input.readHttpLine().split(' ')[1].trim('/').toIntOrNull() ?: 200
                        var contentLength = 0
                        while (true) {
                            val line = input.readHttpLine()
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toInt()
                            }
                        }
                        repeat(contentLength) { check(input.read() >= 0) }
                        requestCount.incrementAndGet()
                        socket.getOutputStream().write(
                            ("HTTP/1.1 $status Synthetic\r\nRetry-After: 0\r\nLocation: /redirected\r\n" +
                                "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                        )
                    }
                }
            } catch (error: IOException) {
                if (!server.isClosed) throw error
            }
        }, "single-submission-test-server").apply {
            isDaemon = true
            start()
        }
        try {
            val client = OkHttpClient().singleSubmissionClient()
            listOf(429, 503, 307).forEachIndexed { index, status ->
                val request = Request.Builder().url("http://127.0.0.1:${server.localPort}/$status")
                    .post("一次角色回答".toRequestBody()).build()
                client.newCall(request).execute().use { assertEquals(status, it.code) }
                assertEquals(index + 1, requestCount.get())
            }
            val get = Request.Builder().url("http://127.0.0.1:${server.localPort}/503").build()
            runCatching { client.newCall(get).execute().close() }
            assertEquals(4, requestCount.get())
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    private fun BufferedInputStream.readHttpLine(): String = buildString {
        while (true) {
            val byte = read()
            if (byte < 0) throw IOException("请求头未结束")
            if (byte == '\n'.code) break
            if (byte != '\r'.code) append(byte.toChar())
        }
    }
}
