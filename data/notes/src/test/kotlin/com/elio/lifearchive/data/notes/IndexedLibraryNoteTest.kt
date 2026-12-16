package com.elio.lifearchive.data.notes

import org.junit.Assert.*
import org.junit.Test

class IndexedLibraryNoteTest {
    private val cache = NoteAnalysisCache()
    private val note = NoteRecord("id", "资料.md", "资料.md", "v1", "hash", indexPending = false)
    private val projection = IndexRecord(note.id, note.version, "# 标题\n\n这是正文")

    @Test fun cacheIsScopedByLibraryAndVersionAndNeverMasksAMissingProjection() {
        val original = cache.project(note, projection)
        assertSame(original.cached, cache.project(note.copy(pinned = true), projection).cached)
        assertNotSame(original.cached, NoteAnalysisCache().project(note, projection).cached)
        assertEquals("", cache.project(note, null).excerpt())
        val updated = note.copy(version = "v2")
        assertEquals("", cache.project(updated, projection).excerpt())
        val next = projection.copy(version = "v2", rawText = "新内容")
        assertEquals("新内容", cache.project(updated, next).excerpt())
        cache.retain(listOf(updated))
        assertNotSame(original.cached, cache.project(note, projection).cached)
        cache.invalidate(updated)
        assertEquals("重建内容", cache.project(updated, next.copy(rawText = "重建内容")).excerpt())
    }

    @Test fun questionRankingKeepsExactShortTermsAndLimitsWeakMatchesOnlyWhenCrowded() {
        val indexed = cache.project(note, projection)
        fun hit(score: Int, short: Boolean = false) = KnowledgeMatch(indexed, "标题", score, null, short)
        val five = listOf(hit(40), hit(50), hit(48), hit(49), hit(32), hit(32, short = true), hit(31))
        assertEquals(listOf(50, 49, 48, 40, 32, 32), five.rankedCandidates(true).map { it.score })
        val crowded = five + hit(42)
        assertEquals(listOf(hit(50), hit(49), hit(48), hit(32, short = true)), crowded.rankedCandidates(true))
        assertEquals(crowded.size, crowded.rankedCandidates(false).size)
        assertTrue(emptyList<KnowledgeMatch>().rankedCandidates(true).isEmpty())
    }
}
