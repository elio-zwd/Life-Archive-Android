package com.elio.lifearchive

import com.elio.lifearchive.core.document.DocumentVersion
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.core.markdown.MarkdownSelection
import com.elio.lifearchive.domain.notes.NoteId
import com.elio.lifearchive.domain.notes.NoteSnapshot
import com.elio.lifearchive.domain.notes.NoteSummary
import org.junit.Assert.*
import org.junit.Test

class LifeCitationsTest {
    private fun snapshot(raw: String, version: String = "v1") = NoteSnapshot(
        NoteSummary(NoteId("id"), LibraryPath("文档.md"), DocumentVersion(version), false),
        RawDocument(raw),
    )

    @Test fun onlyReadingCanRelocateAnUnambiguousCitationAfterEditing() {
        val original = snapshot("引用段落")
        val citation = requireNotNull(LifeCitations.fromReading(original, null, 1)).citation
        assertTrue(LifeCitations.matchesVersion(original, citation))
        val moved = snapshot("前言\n\n引用段落", "v2")
        assertFalse(LifeCitations.matchesVersion(moved, citation))
        assertEquals(4, LifeCitations.readingOffset(moved, citation))
        assertNull(LifeCitations.readingOffset(snapshot("引用段落\n\n引用段落", "v2"), citation))
        assertFalse(LifeCitations.matchesVersion(snapshot("改动段落"), citation))
    }

    @Test fun selectionExcludesMetadataAndHiddenTextAndRejectsAmbiguity() {
        val header = "---\ntitle: 标题\n---\n"
        val text = header + "这是 **摘录** <!--隐藏--> 重复 重复"
        val note = snapshot(text)
        fun select(value: String, start: Int = header.length) =
            LifeCitations.fromReading(note, MarkdownSelection(value, start, text.length), 7)
        assertNull(select("标题", 0))
        assertNull(select("隐藏"))
        assertNull(select("重复"))
        val ref = requireNotNull(select("这是 摘录"))
        assertTrue(ref.plainText)
        assertEquals(7L, ref.libraryEpoch)
        assertEquals("这是 摘录", LifeCitations.excerptText(note, ref.citation, ref.plainText))
    }
}
