package com.elio.jianyu.viewmodel

import com.elio.jianyu.domain.ContextSourceType
import org.junit.Assert.*
import org.junit.Test

class ConversationContextsTest {
    private val contexts = ConversationContexts()
    private val item = ConversationContextSelection(
        sourceType = ContextSourceType.MATERIAL, sourceId = "a", title = "标题", content = "摘录",
        expectedSourceHash = "source", expectedSourceUpdatedAt = 1, confirmationOrder = 0,
        networkAllowed = true, sensitive = true, sensitiveConfirmed = true,
    )

    @Test fun invalidOrDuplicateSelectionDoesNotReplaceAnEarlierDraft() {
        assertTrue(contexts.confirm(1, listOf(item)))
        val before = contexts.pending(1)
        listOf(
            item.copy(networkAllowed = false), item.copy(sensitiveConfirmed = false),
            item.copy(expectedSourceHash = ""), item.copy(expectedSourceUpdatedAt = 0),
            item.copy(content = " "), item.copy(confirmationOrder = -1),
        ).forEach { assertFalse(contexts.confirm(1, listOf(it))) }
        assertFalse(contexts.confirm(1, listOf(item, item.copy(confirmationOrder = 1))))
        assertFalse(contexts.confirm(1, listOf(item, item.copy(sourceId = "b"))))
        assertEquals(before, contexts.pending(1))
        assertNull(contexts.snapshotIds(1))
    }

    @Test fun recordingAndRetryingOlderContextPreservesNewerConfirmation() {
        val skill = item.copy(sourceType = ContextSourceType.SKILL_KNOWLEDGE,
            expectedSourceUpdatedAt = 0, confirmationOrder = 1)
        assertTrue(contexts.confirm(1, listOf(item, skill)))
        val captured = contexts.capture(1)
        assertTrue(contexts.confirm(1, listOf(item, skill)))
        val next = contexts.pending(1)
        assertTrue(next.first().confirmedAt > captured.first().confirmedAt)
        contexts.markRecorded(1, "round", captured, captured)
        assertEquals("""["round:material:a","round:skill-knowledge:a"]""", contexts.snapshotIds(1))
        contexts.restoreRetry(1, null, emptyList())
        assertTrue(contexts.active(1).isEmpty())
        assertEquals("[]", contexts.snapshotIds(1))
        assertEquals(next, contexts.pending(1))
        contexts.markRecorded(1, "next", next, next)
        assertTrue(contexts.pending(1).isEmpty())
    }

    @Test fun removalIsSessionScopedAndClearRemovesAllReferences() {
        for (id in 1L..2L) {
            contexts.confirm(id, listOf(item))
            contexts.restoreRetry(id, "[]", listOf(item))
        }
        contexts.remove(1)
        assertNull(contexts.snapshotIds(1))
        assertTrue(contexts.active(1).isEmpty())
        assertTrue(contexts.pending(1).isEmpty())
        assertEquals(listOf(item), contexts.active(2))
        contexts.confirm(2, emptyList())
        assertTrue(contexts.capture(2).isEmpty())
        assertEquals("[]", contexts.snapshotIds(2))
        contexts.clear(resetConfirmationTime = true)
        assertNull(contexts.snapshotIds(2))
        assertTrue(contexts.active(2).isEmpty())
    }
}
