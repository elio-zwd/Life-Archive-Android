package com.elio.jianyu.skill.knowledge

import com.elio.jianyu.network.SKILL_KNOWLEDGE_EMBEDDING_DIMENSION
import com.elio.jianyu.preferences.SkillRetrievalMode
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ConversationSkillKnowledgeTest {
    @Test
    fun localAndCloudUseOnlyTheirOwnIndexAndSendShortFilesWhole() = runTest {
        val small = "# 定义\n\n第一段。\n\n## 限制\n\n第三段也需要保留。\n"
        val local = fakeRepository(small, "local.md", LOCAL_SKILL_VECTOR_DIMENSION, rangeOf(small, "第一段。"))
        val cloud = fakeRepository(small, "cloud.md", SKILL_KNOWLEDGE_EMBEDDING_DIMENSION, rangeOf(small, "第一段。"))
        var localCalls = 0
        var cloudCalls = 0
        val retrieval = ConversationSkillKnowledge(
            cloud, SkillKnowledgeQueryEmbedder { _, _, onAttemptStarted ->
                cloudCalls++
                onAttemptStarted()
                vector(SKILL_KNOWLEDGE_EMBEDDING_DIMENSION)
            },
            local, SkillKnowledgeQueryEmbedder { _, _, _ ->
                localCalls++
                vector(LOCAL_SKILL_VECTOR_DIMENSION)
            },
        )
        var networkStarts = 0
        val selected = retrieval.prepare(SkillRetrievalMode.LOCAL, "role", 1, "定义和限制", 200) { networkStarts++ }
        assertEquals(1, localCalls)
        assertEquals(0, cloudCalls)
        assertEquals(0, networkStarts)
        assertTrue(selected.text.endsWith(small))
        assertEquals(ConversationSkillSource.Coverage.FULL, selected.sources.files.single().coverage)
        assertEquals("local.md", selected.sources.files.single().relativePath)

        val switched = retrieval.prepare(SkillRetrievalMode.CLOUD, "role", 1, "定义和限制", 200) { networkStarts++ }
        assertEquals(1, localCalls)
        assertEquals(1, cloudCalls)
        assertEquals(1, networkStarts)
        assertEquals("cloud.md", switched.sources.files.single().relativePath)

        val alreadyIncluded = retrieval.prepare(SkillRetrievalMode.LOCAL, "role", 1, "定义和限制", 200, setOf("doc")) {
            error("手动带入同一文件时无需再次计算问题向量")
        }
        assertEquals(1, localCalls)
        assertTrue(alreadyIncluded.text.isEmpty())
        assertFalse(alreadyIncluded.sources.unavailable)
    }

    @Test
    fun longDocumentKeepsMatchedSectionAndMarksBudgetOmissions() = runTest {
        val body = "# 背景\n\n" + "长背景".repeat(80) + "\n\n## 命中\n\n关键结论在这里。\n\n" +
            "详述".repeat(90) + "\n\n## 邻节\n\n旁支背景。\n"
        val repo = fakeRepository(body, "long.md", LOCAL_SKILL_VECTOR_DIMENSION, rangeOf(body, "关键结论在这里。"))
        val cloud = SkillKnowledgeQueryEmbedder { _, _, _ -> error("本地模式不可调用云端") }
        val retrieval = ConversationSkillKnowledge(repo, cloud, repo, SkillKnowledgeQueryEmbedder { _, _, _ ->
            vector(LOCAL_SKILL_VECTOR_DIMENSION)
        })
        val selected = retrieval.prepare(SkillRetrievalMode.LOCAL, "role", 1, "关键结论", 70) {}
        assertTrue(selected.text.contains("关键结论在这里。"))
        assertFalse(selected.text.contains("长背景"))
        assertTrue(selected.text.length <= 70)
        assertEquals(listOf("命中"), selected.sources.files.single().sections)
        assertEquals(ConversationSkillSource.Coverage.SECTIONS, selected.sources.files.single().coverage)
        val omitted = retrieval.prepare(SkillRetrievalMode.LOCAL, "role", 1, "关键结论", 8) {}
        assertTrue(omitted.text.isEmpty())
        assertEquals(ConversationSkillSource.Coverage.OMITTED, omitted.sources.files.single().coverage)
    }

    @Test
    fun shortQuestionUsesPreviousQuestionAndTokenizerMatchesBuildTime() {
        assertTrue(conversationSkillQuery("独立复现怎么做？", "第二步呢？").contains("独立复现怎么做？"))
        val detailed = "请比较费曼对理解、实践和科学诚实的要求，分别给我对应的资料。"
        assertEquals(detailed, conversationSkillQuery("独立复现怎么做？", detailed))
        val root = listOf(File("src/main/assets"), File("data/jianyu/src/main/assets")).first(File::isDirectory)
        val tokenizer = SkillWordPieceTokenizer(root.resolve("$LOCAL_SKILL_ASSET_DIR/tokenizer.json").readText())
        assertArrayEquals(longArrayOf(101, 6589, 3294, 8038, 784, 720, 3221, 100, 123, 119, 121, 8043, 102),
            tokenizer.encode("费曼：什么是 Software 2.0？"))
        assertArrayEquals(longArrayOf(101, 6758, 6839, 100, 3844, 6407, 100, 100, 8043, 102),
            tokenizer.encode("轨迹🙃\u0000测试—Eureka？"))
        assertArrayEquals(longArrayOf(101, 100, 100, 103, 100, 102),
            tokenizer.encode("café\tEureka [MASK]𠀀"))
        val clipped = tokenizer.encode("测".repeat(800))
        assertEquals(512, clipped.size)
        assertEquals(102L, clipped.last())
    }

    private fun vector(dimension: Int) = FloatArray(dimension).apply { this[0] = 1f }

    private fun rangeOf(body: String, phrase: String): IntRange =
        body.indexOf(phrase).let { it until it + phrase.length }

    private fun fakeRepository(body: String, name: String, dimension: Int, range: IntRange): SkillKnowledgeRepository {
        val chunk = SkillKnowledgeChunk("chunk", "doc", "命中", range.first, range.last + 1, 0, dimension, "")
        val document = SkillKnowledgeDocument("doc", "role", name, name, name,
            SkillKnowledgeDocumentType.KNOWLEDGE, "", true, listOf(chunk))
        return object : SkillKnowledgeRepository {
            override fun listSkills() = emptyList<SkillKnowledgeSkill>()
            override fun listDocuments(skillId: String) = listOf(document)
            override fun loadDocumentContent(skillId: String, documentId: String) = body
            override fun loadChunkContent(skillId: String, document: SkillKnowledgeDocument, chunk: SkillKnowledgeChunk) =
                body.substring(chunk.startCharacter, chunk.endCharacter)
            override fun loadVector(chunk: SkillKnowledgeChunk) = vector(dimension)
        }
    }
}
