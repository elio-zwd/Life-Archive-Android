package com.elio.jianyu.skill.knowledge

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elio.jianyu.preferences.SkillRetrievalMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSkillRetrievalDeviceTest {
    @Test
    fun bundledModelFindsAndPacksSourceOffline() = runBlocking<Unit> {
        val assets = AndroidSkillKnowledgeAssetReader(InstrumentationRegistry.getInstrumentation().targetContext)
        val repository = SkillKnowledgeAssetRepository(assets, localIndex = true)
        val embedder = LocalSkillQueryEmbedder(assets)
        val retrieval = ConversationSkillKnowledge(
            repository, SkillKnowledgeQueryEmbedder { _, _, _ -> error("离线检索不应启用云端") },
            repository, embedder,
        )
        val times = List(21) {
            val started = SystemClock.elapsedRealtime()
            val result = retrieval.prepare(
                SkillRetrievalMode.LOCAL, "richard_feynman", 1,
                "费曼为什么差点拒绝诺贝尔奖？", SKILL_KNOWLEDGE_CONTEXT_BUDGET_CHARACTERS,
            ) { error("离线检索不应产生网络请求") }
            assertTrue(result.text.contains("诺贝尔奖"))
            assertTrue(result.sources.files.any {
                it.relativePath.contains("重大决策") && it.coverage != ConversationSkillSource.Coverage.OMITTED
            })
            SystemClock.elapsedRealtime() - started
        }
        Log.i("JianyuLocalSkillTest", "冷检索 ${times.first()} ms，20 次热检索 P95 ${times.drop(1).sorted()[18]} ms")
    }
}
