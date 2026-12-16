package com.elio.lifearchive

import android.content.Context
import android.os.Looper
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.robolectric.Shadows.shadowOf

/** Robolectric 复用类加载器但更换 App 目录，关闭上一用例实例；不增加业务公开测试接口。 */
internal fun resetJianyuRuntimeForTest(context: Context) = runBlocking {
    // 宿主关闭时会在主线程异步释放租约。等待后台重置期间仍需处理 Robolectric 主线程队列。
    withTimeout(30_000) {
        val reset = async(Dispatchers.IO) { resetProvider(context) }
        while (!reset.isCompleted) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(5)
        }
        reset.await()
    }
}

private suspend fun resetProvider(context: Context) {
    val type = Class.forName("com.elio.jianyu.JianyuAppRuntimeProvider")
    val provider = type.getField("INSTANCE").get(null)
    val reset = type.declaredMethods.single { it.name.startsWith("resetForTests") }.apply { isAccessible = true }
    suspendCancellableCoroutine<Unit> { continuation ->
        try {
            val result = reset.invoke(provider, context, continuation)
            if (result !== COROUTINE_SUSPENDED) continuation.resume(Unit)
        } catch (error: java.lang.reflect.InvocationTargetException) {
            continuation.resumeWithException(error.targetException)
        }
    }
}
