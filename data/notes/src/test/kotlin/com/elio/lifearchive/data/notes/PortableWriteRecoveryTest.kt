package com.elio.lifearchive.data.notes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.elio.lifearchive.core.backup.StorageGate
import com.elio.lifearchive.core.document.*
import com.elio.lifearchive.domain.notes.*
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PortableWriteRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun open(root: File) = NotesStorage.open(context, root, StorageGate())
    private class Crash : Error()

    @Test fun invalidNewNamesAreRejectedBeforeAnySaveOrBatchJournalAndOtherNotesStayReadable() = runBlocking {
        val root = temp.newFolder()
        val invalid = "中".repeat(100)
        open(root).use { storage ->
            val repo = storage.repository
            val original = (repo.create("原有.md", RawDocument("原有正文")) as NoteResult.Committed).value
            val body = RawDocument("---\ntitle: $invalid\n---\n未写入的原文")
            assertTrue(repo.create("$invalid.md", body) is NoteResult.InvalidPath)
            assertTrue(repo.createManaged("$invalid.md", body) is NoteResult.InvalidPath)
            assertTrue(repo.createManagedOnce(NoteId(UUID.randomUUID().toString()), "$invalid.md", body, repo.knowledgeEpoch) is NoteResult.InvalidPath)
            assertTrue(repo.importAttachment("$invalid.png", ByteArrayInputStream(byteArrayOf(1))) is NoteResult.InvalidPath)
            assertTrue(storage.library.createFolder(invalid) is NoteResult.InvalidPath)
            assertTrue(storage.library.relocate(original.summary.id, original.summary.version, "$invalid.md") is NoteResult.InvalidPath)
            var opened = false
            assertTrue(storage.library.prepareImport(listOf(ImportEntry("$invalid.md") { opened = true; body.utf8().inputStream() }), "导入") is NoteResult.InvalidPath)
            assertFalse(opened)
            assertFalse(File(root, "operations/save.json").exists())
            assertFalse(File(root, "operations/batch.json").exists())
            assertTrue(File(root, "documents").walkTopDown().none { it.name.endsWith(".pending") })
            assertEquals(original, (repo.read(original.summary.id) as NoteResult.Success).value)
        }
    }

    @Test fun consecutiveAutomaticNamesRespectBytesAndReadBackTheCompleteOriginalDocument() = runBlocking {
        val root = temp.newFolder()
        val title = "中😀e\u0301".repeat(50)
        val raw = RawDocument("\uFEFF---\r\ntitle: $title\r\nunknown: [保留, 原文]\r\n---\r\n# 原正文\r\n\r\n逐字保留。\r\n")
        val ids = mutableListOf<NoteId>()
        open(root).use { storage ->
            for (index in 0..15) {
                val name = LibraryPath.fitMarkdownStem(title, "待整理", if (index == 0) "" else " ($index)")
                val path = "待整理/$name.md"
                assertNull(LibraryPath.writeError(path))
                val result = storage.repository.create(path, raw)
                assertTrue("$path: $result", result is NoteResult.Committed)
                ids += (result as NoteResult.Committed).value.summary.id
                assertEquals(raw, (storage.repository.read(ids.last()) as NoteResult.Success).value.document)
            }
            assertEquals(ids.size, storage.repository.observeNotes().first().size)
        }
        open(root).use { storage ->
            for (id in ids) assertEquals(raw, (storage.repository.read(id) as NoteResult.Success).value.document)
        }
    }

    @Test fun aMaximumByteNameCanBeEditedMovedAndImportedWithItsBodyIntact() = runBlocking {
        val root = temp.newFolder()
        open(root).use { storage ->
            val name = "中".repeat(84) + ".md"
            assertEquals(255, name.toByteArray(Charsets.UTF_8).size)
            val original = RawDocument("---\ntitle: ${"中".repeat(100)}\nunknown: 原样\n---\n正文😀")
            val created = (storage.repository.create(name, original) as NoteResult.Committed).value
            val edited = RawDocument(original.text + "\n补充内容")
            val updated = (storage.repository.save(created.summary.id, created.summary.version, edited) as NoteResult.Committed).value
            assertTrue(storage.library.relocate(updated.summary.id, updated.summary.version, "另一个目录/$name") is NoteResult.Success)
            assertEquals(edited, (storage.repository.read(updated.summary.id) as NoteResult.Success).value.document)
            val preview = storage.library.prepareImport(listOf(ImportEntry(name) { original.utf8().inputStream() }), "导入目录") as NoteResult.Success
            assertTrue(storage.library.commitImport(preview.value) is NoteResult.Success)
            val imported = storage.repository.observeNotes().first().single { it.path.value == "导入目录/$name" }
            assertEquals(original, (storage.repository.read(imported.id) as NoteResult.Success).value.document)
        }
    }

    @Test fun legacyNewSaveCanChangeToASafeNameAndSurviveCrashesWithoutOverwritingAnyFile() = runBlocking {
        val root = temp.newFolder()
        val original = open(root).use { (it.repository.create("原有.md", RawDocument("原有数据")) as NoteResult.Committed).value }
        val id = UUID.randomUUID().toString()
        val folder = "待整理"
        val longName = "中".repeat(100)
        val body = RawDocument("---\ntitle: $longName\nlife_archive_id: $id\nunknown: 原样\n---\n\n待写正文😀")
        val record = NoteRecord(id, "$folder/$longName.md", LibraryPath("$folder/$longName.md").collisionKey, UUID.randomUUID().toString(), hash(body.utf8()))
        val pending = writeOldJournal(root, record, body)
        val firstCandidate = "$folder/${LibraryPath.fitMarkdownStem(longName, folder, " (恢复-${id.take(8)})")}.md"
        val occupied = File(root, "documents/$firstCandidate").apply { writeText("已有有效文件，不能覆盖") }
        var secondOccupied: File? = null
        open(root).use { storage ->
            storage.fault = { if (it == "recovery-path") throw Crash() }
            try { storage.repository.initialize(); fail("应模拟改名日志之后的中断") } catch (_: Crash) { }
            assertArrayEquals(body.utf8(), pending.readBytes())
            val savedPath = Json.parseToJsonElement(File(root, "operations/save.json").readText()).jsonObject
                .getValue("note").jsonObject.getValue("path").jsonPrimitive.content
            assertNull(LibraryPath.writeError(savedPath))
            secondOccupied = File(root, "documents/$savedPath").apply { writeText("中断期间新增的有效文件") }
        }
        open(root).use { storage ->
            storage.fault = { if (it == "recovery-file") throw Crash() }
            try { storage.repository.initialize(); fail("应模拟正文移动后状态提交前的中断") } catch (_: Crash) { }
            assertTrue(File(root, "operations/save.json").exists())
        }
        repeat(2) {
            open(root).use { storage ->
                assertTrue(storage.repository.initialize() is NoteResult.Success)
                val recovered = (storage.repository.read(NoteId(id)) as NoteResult.Success).value
                assertEquals(body, recovered.document)
                assertEquals(longName, DocumentAnalyzer.analyze(recovered.document.text).title)
                assertNull(LibraryPath.writeError(recovered.summary.path.value))
                assertTrue(recovered.summary.path.value.contains("恢复-"))
                assertEquals(original, (storage.repository.read(original.summary.id) as NoteResult.Success).value)
                assertEquals(1, storage.repository.observeNotes().first().count { it.id.value == id })
                assertFalse(File(root, "operations/save.json").exists())
            }
        }
        assertEquals("已有有效文件，不能覆盖", occupied.readText())
        assertEquals("中断期间新增的有效文件", requireNotNull(secondOccupied).readText())
        assertFalse(pending.exists())
    }

    @Test fun aJournalForAnExistingNoteIsNeverRenamedOrDiscardedByGuessing() = runBlocking {
        for (path in listOf("中".repeat(100) + ".md", "另一个合法路径.md")) {
            val root = temp.newFolder()
            val original = open(root).use { (it.repository.create("既有.md", RawDocument("已提交正文")) as NoteResult.Committed).value }
            val body = RawDocument("尚未提交的正文")
            val record = NoteRecord(original.summary.id.value, path, LibraryPath(path).collisionKey, UUID.randomUUID().toString(), hash(body.utf8()))
            val pending = writeOldJournal(root, record, body)
            val journal = File(root, "operations/save.json").readBytes()
            open(root).use { storage ->
                val result = storage.repository.initialize()
                assertTrue(result is NoteResult.StorageFailure && result.recoveryRequired)
                assertArrayEquals(journal, File(root, "operations/save.json").readBytes())
                assertArrayEquals(body.utf8(), pending.readBytes())
                assertArrayEquals(original.document.utf8(), File(root, "documents/既有.md").readBytes())
            }
        }
    }

    @Test fun anotherIdentityWithIdenticalBytesOrCaseEquivalentPathNeverReplacesTheRegisteredNote() = runBlocking {
        for ((targetPath, missingFile) in listOf("same.md" to false, "SAME.md" to false, "SAME.md" to true)) {
            val root = temp.newFolder()
            val body = RawDocument("相同字节😀")
            lateinit var original: NoteSnapshot
            lateinit var draft: Draft
            lateinit var metadata: LibraryNote
            open(root).use { storage ->
                original = (storage.repository.create("same.md", body) as NoteResult.Committed).value
                assertTrue(storage.library.setPinned(original.summary.id, true) is NoteResult.Success)
                assertTrue(storage.library.setCover(original.summary.id, NoteCover.Preset(CoverPreset.FOREST)) is NoteResult.Success)
                assertTrue(storage.repository.updateReadingOffset(original.summary.id, 3) is NoteResult.Success)
                draft = Draft(original.summary.id, original.summary.version, 8, RawDocument("独立草稿，不能丢失"))
                assertTrue(storage.repository.writeDraft(draft) is NoteResult.Success)
                metadata = (storage.library.metadata(original.summary.id) as NoteResult.Success).value
            }
            val id = UUID.randomUUID().toString()
            val record = NoteRecord(id, targetPath, LibraryPath(targetPath).collisionKey, UUID.randomUUID().toString(), hash(body.utf8()))
            val pending = writeOldJournal(root, record, body)
            val originalFile = File(root, "documents/same.md")
            // 同时覆盖区分大小写的设备上目标不存在，以及登记正文暂时缺失的情形。
            if (missingFile) check(originalFile.delete())
            open(root).use { storage ->
                storage.fault = { if (it == "recovery-path") throw Crash() }
                try { storage.repository.initialize(); fail("冲突身份应先持久化新路径") } catch (_: Crash) { }
                assertArrayEquals(body.utf8(), pending.readBytes())
                assertTrue(File(root, "operations/save.json").exists())
                if (missingFile) assertFalse(originalFile.exists()) else assertArrayEquals(body.utf8(), originalFile.readBytes())
            }
            repeat(2) {
                open(root).use { storage ->
                    assertTrue(storage.repository.initialize() is NoteResult.Success)
                    if (missingFile && !originalFile.exists()) {
                        assertFalse(File(root, "documents/SAME.md").exists())
                        originalFile.writeBytes(body.utf8())
                    }
                    assertEquals(original, (storage.repository.read(original.summary.id) as NoteResult.Success).value)
                    assertEquals(metadata, (storage.library.metadata(original.summary.id) as NoteResult.Success).value)
                    assertEquals(draft, (storage.repository.readDraft(original.summary.id) as NoteResult.Success).value)
                    val recovered = (storage.repository.read(NoteId(id)) as NoteResult.Success).value
                    assertEquals(body, recovered.document)
                    assertNotEquals(LibraryPath("same.md").collisionKey, recovered.summary.path.collisionKey)
                    assertEquals(2, storage.repository.observeNotes().first().size)
                    assertFalse(File(root, "operations/save.json").exists())
                }
            }
            assertFalse(pending.exists())
        }
    }

    @Test fun reusingATrashedNameRecoversBothSavePhasesAndKeepsTheTrashedNoteRestorable() = runBlocking {
        for (phase in listOf("journal", "file")) {
            val root = temp.newFolder()
            lateinit var original: NoteSnapshot
            val replacement = RawDocument("新笔记，沿用已释放的名称😀")
            open(root).use { storage ->
                original = (storage.repository.create("same.md", RawDocument("回收站中的旧正文")) as NoteResult.Committed).value
                assertTrue(storage.library.trash(original.summary.id, original.summary.version) is NoteResult.Success)
                storage.fault = { if (it == phase) throw Crash() }
                try { storage.repository.create("same.md", replacement); fail("应模拟新建中断") } catch (_: Crash) { }
            }
            open(root).use { storage ->
                assertTrue(storage.repository.initialize() is NoteResult.Success)
                val active = storage.repository.observeNotes().first().single()
                assertNotEquals(original.summary.id, active.id)
                assertEquals("same.md", active.path.value)
                assertEquals(replacement, (storage.repository.read(active.id) as NoteResult.Success).value.document)
                val trashed = (storage.library.query(NotesQuery(trash = true)) as NoteResult.Success).value.notes.single()
                assertEquals(original.summary.id, trashed.summary.id)
                assertTrue(storage.library.restore(original.summary.id, "旧笔记恢复.md") is NoteResult.Success)
                assertEquals(original.document, (storage.repository.read(original.summary.id) as NoteResult.Success).value.document)
                assertEquals(replacement, (storage.repository.read(active.id) as NoteResult.Success).value.document)
                assertFalse(File(root, "operations/save.json").exists())
            }
        }
    }

    @Test fun sameIdentityAndSamePathRecoverBeforeAndAfterTheFileMoveWithoutDuplicatingNotes() = runBlocking {
        for (phase in listOf("journal", "file")) {
            val root = temp.newFolder()
            val body = RawDocument("已更新的完整正文😀")
            lateinit var original: NoteSnapshot
            open(root).use { storage ->
                original = (storage.repository.create("正常.md", RawDocument("原文")) as NoteResult.Committed).value
                storage.fault = { if (it == phase) throw Crash() }
                try { storage.repository.save(original.summary.id, original.summary.version, body); fail("应模拟中断") } catch (_: Crash) { }
            }
            repeat(2) {
                open(root).use { storage ->
                    assertTrue(storage.repository.initialize() is NoteResult.Success)
                    val recovered = (storage.repository.read(original.summary.id) as NoteResult.Success).value
                    assertEquals(body, recovered.document)
                    assertEquals("正常.md", recovered.summary.path.value)
                    assertEquals(1, storage.repository.observeNotes().first().size)
                }
            }
        }
    }

    private fun writeOldJournal(root: File, record: NoteRecord, body: RawDocument): File {
        val parent = File(root, "documents").resolve(record.path).parentFile!!.apply { mkdirs() }
        val pending = File(parent, ".save-${record.id}.pending").apply { writeBytes(body.utf8()) }
        File(root, "operations/save.json").apply {
            parentFile!!.mkdirs()
            writeText(buildJsonObject { put("note", Json.encodeToJsonElement(record)) }.toString())
        }
        return pending
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
