package com.elio.lifearchive.core.live2d

import android.opengl.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.live2d.sdk.cubism.framework.CubismFramework
import com.live2d.sdk.cubism.framework.ICubismLoadFileFunction
import com.live2d.sdk.cubism.framework.rendering.android.CubismOffscreenManagerAndroid
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** 真实 JNI/EGL 冒烟；电脑只编译，须在隔离测试包运行后才能报告渲染通过。 */
@RunWith(AndroidJUnit4::class)
class NativeRenderDeviceTest {
    @Test fun hiyoriRendersTransparentPixelsAndRebuildsNativeResources() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        assertTrue(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        assertTrue(EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, count, 0))
        assertTrue(count[0] > 0)
        val config = configs[0]
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 128, EGL14.EGL_HEIGHT, 256, EGL14.EGL_NONE), 0)
        try {
            assertTrue(EGL14.eglMakeCurrent(display, surface, surface, context))
            assertTrue(CubismFramework.startUp(CubismFramework.Option().apply {
                loadFileFunction = ICubismLoadFileFunction { path -> assets.open(path).use { it.readBytes() } }
            }))
            CubismFramework.initialize()
            repeat(2) {
                val model = NativeCubismModel.create(assets, 128, 256)
                try {
                    model.cue("HAPPY"); model.touch(0.2f, 0.1f, true)
                    model.react(if (it == 0) "HEAD" else "STROKE")
                    model.compactFraming(it == 1)
                    GLES20.glViewport(0, 0, 128, 256)
                    GLES20.glClearColor(0f, 0f, 0f, 0f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    val manager = CubismOffscreenManagerAndroid.getInstance()
                    manager.beginFrameProcess()
                    try { model.draw(1f / 30f) } finally { manager.endFrameProcess() }
                    val pixels = ByteBuffer.allocateDirect(128 * 256 * 4)
                    GLES20.glReadPixels(0, 0, 128, 256, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
                    assertEquals(GLES20.GL_NO_ERROR, GLES20.glGetError())
                    val alpha = (3 until pixels.capacity() step 4).map { pixels.get(it).toInt() and 255 }
                    assertTrue("应存在模型像素", alpha.any { it > 0 })
                    assertTrue("模型周围应透明", alpha.any { it == 0 })
                    if (it == 1) {
                        val rows = (0 until 256).filter { y -> (0 until 128).any { x -> (pixels.get((y * 128 + x) * 4 + 3).toInt() and 255) > 128 } }
                        assertTrue("桌面取景应让人物充分利用窗口高度", rows.last() - rows.first() > 200)
                        assertTrue("取景放大必须保留纵横比，头脚不能被窗口裁切", rows.first() > 0 && rows.last() < 255)
                    }
                    val coloredPixels = (0 until pixels.capacity() step 4).count { offset ->
                        val red = pixels.get(offset).toInt() and 255
                        val green = pixels.get(offset + 1).toInt() and 255
                        val blue = pixels.get(offset + 2).toInt() and 255
                        val opacity = pixels.get(offset + 3).toInt() and 255
                        opacity > 128 && maxOf(red, green, blue) - minOf(red, green, blue) > 20
                    }
                    assertTrue("Hiyori 应包含彩色纹理，不能只有黑色剪影：$coloredPixels", coloredPixels > 100)
                } finally { model.close() }
            }
            // 原生实际网格的分区只能在有 JNI 的环境验收；八个随包角色都必须有可触摸的头部和身体。
            Live2DModelCatalog.builtIn.forEach { spec ->
                val model = NativeCubismModel.create(spec, assets, 128, 256)
                try {
                    val manager = CubismOffscreenManagerAndroid.getInstance()
                    manager.beginFrameProcess()
                    try { model.draw(1f / 30f) } finally { manager.endFrameProcess() }
                    val regions = mutableSetOf<String>()
                    var firstHit: Pair<Float, Float>? = null
                    for (row in 1 until 40) for (column in 1 until 40) {
                        val x = column / 20f - 1f; val y = row / 20f - 1f
                        model.interact(x, y, false)?.let { regions += it; firstHit = firstHit ?: (x to y) }
                    }
                    assertTrue("${spec.id} 缺少可触摸的头部：$regions", "HEAD" in regions)
                    assertTrue("${spec.id} 缺少可触摸的身体：$regions", "BODY" in regions)
                    val hit = requireNotNull(firstHit)
                    assertEquals("STROKE", model.interact(hit.first, hit.second, true))
                    assertNull(model.interact(-2f, 2f, false))
                } finally { model.close() }
            }
        } finally {
            CubismOffscreenManagerAndroid.releaseInstance()
            if (CubismFramework.isInitialized()) CubismFramework.dispose()
            CubismFramework.cleanUp()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface); EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display); EGL14.eglReleaseThread()
        }
    }
}
