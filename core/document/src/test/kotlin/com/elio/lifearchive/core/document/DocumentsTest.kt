package com.elio.lifearchive.core.document

import org.junit.Assert.*
import org.junit.Test

class DocumentsTest {
    @Test fun newWritesCountUtf8BytesWithoutInvalidatingHistoricalPathValues() {
        val historical = "中".repeat(100) + ".md"
        assertEquals(historical, LibraryPath(historical).value)
        assertTrue(LibraryPath.writeError(historical)!!.contains("255"))
        assertNull(LibraryPath.writeError("中".repeat(84) + ".md"))
        assertNotNull(LibraryPath.writeError("中".repeat(85) + ".md"))
        assertNotNull(LibraryPath.writeError("目录/\uD800.md"))
        assertNotNull(LibraryPath.writeError("\uDC00.md"))
    }

    @Test fun generatedNamesReserveExtensionAndEveryCollisionSuffixWithoutSplittingUnicode() {
        val folder = "甲".repeat(80) + "/" + "乙".repeat(60)
        for (name in listOf("中".repeat(100), "😀".repeat(100), "e\u0301界😀".repeat(80), "CON", "末尾. ")) {
            for (suffix in listOf("", " (1)", " (10)", " (1000)")) {
                val stem = LibraryPath.fitMarkdownStem(name, folder, suffix)
                val path = "$folder/$stem.md"
                assertNull(path, LibraryPath.writeError(path))
                assertTrue(stem.endsWith(suffix))
                assertTrue((stem + ".md").toByteArray(Charsets.UTF_8).size <= 255)
                RawDocument(stem).utf8()
            }
        }
    }
    @Test fun preservesBomNewlinesAndUnknownSyntax() {
        val bytes = "\uFEFF---\r\nunknown: [未识别, 42]\r\n---\r\n![[附件.pdf#page=2]]\n%% untouched %%".toByteArray()
        assertArrayEquals(bytes, RawDocument.fromUtf8(bytes).utf8())
    }

    @Test fun rejectsInvalidUtf8() {
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { RawDocument.fromUtf8(byteArrayOf(0xC0.toByte(), 0xAF.toByte())) }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { RawDocument("\uD800").utf8() }
    }

    @Test fun validatesWindowsAndAndroidPaths() {
        listOf("../a.md", "/a.md", "a//b.md", "a\\b.md", "CON.md", "folder/LPT1.txt", "a./b.md", "a /b.md", "a:b.md", "NUL", "COM¹.md").forEach {
            assertFalse(it, LibraryPath.isValid(it))
        }
        assertTrue(LibraryPath.isValid("笔记本/中文 Test.md"))
        assertEquals(LibraryPath("Folder/A.md").collisionKey, LibraryPath("folder/a.md").collisionKey)
        assertTrue(LibraryPath.conflicts("folder/b.md", listOf("Folder/a.md")))
        assertTrue(LibraryPath.conflicts("a.md/b.md", listOf("a.md")))
        assertFalse(LibraryPath.conflicts("Folder/b.md", listOf("Folder/a.md")))
    }
}
