package com.elio.lifearchive.core.live2d

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.live2d.sdk.cubism.framework.math.CubismMatrix44

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TouchHitGeometryTest {
    @Test fun hitTestUsesTrianglesRatherThanWindowOrMeshBoundingBox() {
        val vertices = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f)
        val triangle = shortArrayOf(0, 1, 2)
        assertTrue(TouchHitGeometry.contains(vertices, triangle, -.5f, -.5f))
        assertFalse(TouchHitGeometry.contains(vertices, triangle, .8f, .8f))
        assertFalse(TouchHitGeometry.contains(vertices, triangle, 2f, 0f))
        assertTrue(TouchHitGeometry.contains(vertices, shortArrayOf(2, 1, 0), -.5f, -.5f))
        assertFalse(TouchHitGeometry.contains(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f), triangle, 0f, 0f))
    }

    @Test fun headFallbackFollowsCharacterBoundsAcrossTranslationAndScale() {
        assertEquals("HEAD", TouchHitGeometry.fallback(.8f, -1f, 1f))
        assertEquals("BODY", TouchHitGeometry.fallback(-.5f, -1f, 1f))
        assertEquals("HEAD", TouchHitGeometry.fallback(28f, 10f, 30f))
        assertEquals("BODY", TouchHitGeometry.fallback(15f, 10f, 30f))
        assertTrue(TouchHitGeometry.isHeadName("HitAreaHead"))
        assertTrue(TouchHitGeometry.isHeadName("Face"))
        assertFalse(TouchHitGeometry.isHeadName("Body"))
    }

    @Test fun inverseDrawMatrixKeepsSameTouchRegionAfterScaleTranslationAndMirror() {
        listOf(1f to 0f, .35f to -.6f, -.35f to .6f).forEach { (scale, offset) ->
            val matrix = CubismMatrix44.create().apply { scale(scale, .5f); translate(offset, .2f) }
            val headX = matrix.invertTransformX(matrix.transformX(.1f))
            val headY = matrix.invertTransformY(matrix.transformY(.8f))
            assertEquals(.1f, headX, .0001f)
            assertEquals("HEAD", TouchHitGeometry.fallback(headY, -1f, 1f))
            val bodyY = matrix.invertTransformY(matrix.transformY(-.5f))
            assertEquals("BODY", TouchHitGeometry.fallback(bodyY, -1f, 1f))
        }
    }

    @Test fun allEightPackagedModelsHaveVerifiedHitAreaPolicy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expected = linkedMapOf(
            "Hiyori" to listOf("Body"), "Mao" to listOf("Head", "Body"),
            "Ren" to listOf("Body", "Head"), "Haru" to listOf("Head", "Body"),
            "Rice" to listOf("Body"), "Mark" to emptyList(),
            "Wanko" to listOf("Body"), "Natori" to listOf("Head", "Body"),
        )
        assertEquals(expected.keys.toList(), Live2DModelCatalog.builtIn.map { it.id })
        Live2DModelCatalog.builtIn.forEach { spec ->
            val source = spec.source as Live2DModelSource.Asset
            val json = JSONObject(context.assets.open("${source.normalizedDirectory}/${source.modelJson}").bufferedReader().use { it.readText() })
            val areas = json.optJSONArray("HitAreas")
            val names = (0 until (areas?.length() ?: 0)).map { areas!!.getJSONObject(it).getString("Name") }
            assertEquals(spec.id, expected[spec.id], names)
            // 没有 Head 的 Hiyori/Rice/Wanko/Mark 必须走角色边界回退，不能退回窗口 y 比例。
            if (names.none(TouchHitGeometry::isHeadName)) {
                assertEquals(spec.id, "HEAD", TouchHitGeometry.fallback(.8f, -1f, 1f))
                assertEquals(spec.id, "BODY", TouchHitGeometry.fallback(-.5f, -1f, 1f))
            }
        }
    }
}
