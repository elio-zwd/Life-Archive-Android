package com.elio.jianyu.network

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink

/** 一次角色生成只允许一次提交，包含 OkHttp 对可重发请求体的后续请求。 */
internal fun OkHttpClient.singleSubmissionClient(): OkHttpClient = newBuilder()
    .retryOnConnectionFailure(false)
    .followRedirects(false)
    .followSslRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        val builder = request.newBuilder().tag(SingleExchange::class.java, SingleExchange())
        val body = request.body
        if (body != null) builder.method(request.method, SingleSubmissionBody(body))
        chain.proceed(builder.build())
    }
    .addNetworkInterceptor { chain ->
        val request = chain.request()
        val exchange = requireNotNull(request.tag(SingleExchange::class.java))
        if (!exchange.started.compareAndSet(false, true)) throw IOException("本次请求已提交")
        chain.proceed(request)
    }
    .build()

private class SingleExchange(val started: AtomicBoolean = AtomicBoolean())

private class SingleSubmissionBody(private val body: RequestBody) : RequestBody() {
    override fun contentType() = body.contentType()
    override fun contentLength() = body.contentLength()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
}
