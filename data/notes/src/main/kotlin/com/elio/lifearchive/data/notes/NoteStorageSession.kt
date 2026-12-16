package com.elio.lifearchive.data.notes

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.elio.lifearchive.core.backup.StorageGate
import com.elio.lifearchive.core.backup.atomicWrite
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.domain.notes.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable internal data class DraftRecord(val id: String, val base: String, val revision: Long, val text: String)

/** 同一个活动库的读写、批处理和恢复共用此实例。普通操作从 access 进入，备份由外层协调器持锁。 */
internal class NoteStorageSession(
    private val context: Context,
    val root: File,
    val gate: StorageGate,
) : AutoCloseable {
    val json = Json
    val documents = File(root, "documents")
    val attachments = File(root, "attachments")
    private val drafts = File(root, "drafts")
    private val journal = File(root, "operations/save.json")
    private val batchJournal = File(root, "operations/batch.json")
    val changes = MutableStateFlow(0L)
    @Volatile var knowledgeEpoch = 0L
        private set
    val activityProgress = MutableStateFlow<LibraryProgress?>(null)
    val analysisCache = NoteAnalysisCache()
    val state = Room.databaseBuilder(context, StateDatabase::class.java, File(root, "state.db").absolutePath)
        .openHelperFactory(PreservingStateOpenHelperFactory()).addMigrations(object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN created INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notes ADD COLUMN modified INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notes ADD COLUMN deleted INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS folders (path TEXT NOT NULL PRIMARY KEY)")
            }
        }, object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN coverPreset TEXT NOT NULL DEFAULT 'mountain'")
                db.execSQL("ALTER TABLE notes ADD COLUMN coverAttachment TEXT")
            }
        }, object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE notes ADD COLUMN timeUncertain INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS organization_topics (name TEXT NOT NULL PRIMARY KEY, position INTEGER NOT NULL)")
            }
        }).build()
    var index = newIndex()
        private set
    internal var fault: (String) -> Unit = {}

    @Serializable private data class SaveRecord(val note: NoteRecord, val draftRevision: Long? = null, val inputHash: String? = null)
    @Serializable private data class BatchRecord(val token: String, val committed: Boolean = false, val rolledBack: Boolean = false)

    private fun newIndex(): IndexDatabase = Room.databaseBuilder(context, IndexDatabase::class.java, File(root, "index.db").absolutePath)
        .fallbackToDestructiveMigration(true).build()

    override fun close() { state.close(); index.close() }

    private val syncHashCache = mutableMapOf<String, Pair<String, String>>()
    fun fileHash(file: File): String {
        val attr = Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
        val signature = "${attr.size()}:${attr.lastModifiedTime()}:${attr.fileKey()}"
        syncHashCache[file.absolutePath]?.takeIf { it.first == signature }?.let { return it.second }
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) } }
        return hash.digest().joinToString("") { "%02x".format(it) }.also { syncHashCache[file.absolutePath] = signature to it }
    }

    fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun safeFile(base: File, path: LibraryPath): File = File(base, path.value).also {
        require(it.canonicalPath.startsWith(base.canonicalPath + File.separator)) { "路径超出库目录" }
    }
    fun draftFile(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(drafts, "$id.json")
    }
    private fun pending(record: NoteRecord): File = File(safeFile(documents, LibraryPath(record.path)).parentFile, ".save-${record.id}.pending")
    fun documentFile(record: NoteRecord): File = if (record.deleted == null) safeFile(documents, LibraryPath(record.path)) else File(root, "trash/${record.id}.md")

    suspend fun publish() { changes.value += 1 }
    suspend fun ensureTopic(name: String?) {
        if (name == null || !NoteOrganization.validTopic(name)) return
        val topics = state.notes().topics()
        if (topics.none { it.name == name }) state.notes().putTopic(TopicRecord(name, (topics.maxOfOrNull { it.position } ?: -1) + 1))
    }

    suspend fun recover() {
        if (batchJournal.exists()) {
            val batch = json.decodeFromString<BatchRecord>(batchJournal.readText())
            require(UUID.fromString(batch.token).toString() == batch.token)
            val rollback = File(root, "operations/rollback-${batch.token}")
            if (!batch.committed && !batch.rolledBack) {
                notesParticipant().restore(rollback)
                atomicWrite(batchJournal, json.encodeToString(batch.copy(rolledBack = true)).toByteArray())
                fault("batch-rollback-complete")
            }
            check(!rollback.exists() || rollback.deleteRecursively())
            fault("batch-cleanup")
            check(batchJournal.delete())
        }
        if (!journal.exists()) return
        val operation = json.decodeFromString<SaveRecord>(journal.readText())
        val record = operation.note
        val target = safeFile(documents, LibraryPath(record.path))
        val temp = pending(record)
        if (!target.isFile || digest(target.readBytes()) != record.hash) {
            check(temp.isFile && digest(temp.readBytes()) == record.hash) { "保存记录缺少完整正文，需恢复" }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        state.notes().put(record.copy(indexPending = true))
        ensureTopic(NoteOrganization.placement(record.path).topic)
        removeAcknowledgedDraft(operation)
        check(journal.delete())
        if (temp.exists()) check(temp.delete())
        project(record)
        publish()
    }

    private fun removeAcknowledgedDraft(operation: SaveRecord) {
        val file = draftFile(operation.note.id)
        if (file.exists() && operation.draftRevision != null) {
            val draft = json.decodeFromString<DraftRecord>(file.readText())
            if (draft.revision == operation.draftRevision && digest(RawDocument(draft.text).utf8()) == (operation.inputHash ?: operation.note.hash)) check(file.delete())
        }
    }

    suspend fun project(record: NoteRecord): Boolean = try {
        fault("index")
        val text = RawDocument.fromUtf8(documentFile(record).readBytes()).text
        index.projections().put(IndexRecord(record.id, record.version, text))
        analysisCache.invalidate(record)
        state.notes().put(record.copy(indexPending = false))
        true
    } catch (e: CancellationException) { throw e } catch (_: Exception) { false }

    suspend fun <T> access(block: suspend NoteStorageSession.() -> NoteResult<T>): NoteResult<T> = try {
        gate.access { recover(); block() }
    } catch (e: CancellationException) { activityProgress.value = null; throw e } catch (e: Exception) {
        activityProgress.value = null
        NoteResult.StorageFailure(e.message ?: "存储操作失败", journal.exists() || batchJournal.exists())
    }

    suspend fun commit(record: NoteRecord, document: RawDocument, draftRevision: Long?, inputHash: String? = null): NoteResult<NoteSnapshot> {
        val target = safeFile(documents, LibraryPath(record.path))
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        val temp = pending(record)
        fault("write")
        FileOutputStream(temp).use { it.write(document.utf8()); it.fd.sync() }
        val operation = SaveRecord(record, draftRevision, inputHash)
        atomicWrite(journal, json.encodeToString(operation).toByteArray())
        fault("journal")
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        fault("file")
        state.notes().put(record)
        ensureTopic(NoteOrganization.placement(record.path).topic)
        removeAcknowledgedDraft(operation)
        check(journal.delete())
        val indexed = project(record)
        publish()
        return NoteResult.Committed(NoteSnapshot(record.copy(indexPending = !indexed).summary(), document), !indexed)
    }

    /** 文件与 Room 不能共用事务；先保留逻辑旧快照，提交标记前一律回滚。 */
    suspend fun batch(action: suspend () -> Unit): NoteResult<Unit> {
        val token = UUID.randomUUID().toString()
        val rollback = File(root, "operations/rollback-$token")
        try {
            notesParticipant().snapshot(rollback.also { check(it.mkdirs()) })
            atomicWrite(batchJournal, json.encodeToString(BatchRecord(token)).toByteArray())
            fault("batch-journal")
            action()
            fault("batch-files")
            atomicWrite(batchJournal, json.encodeToString(BatchRecord(token, true)).toByteArray())
            fault("batch-committed")
            recover()
            publish()
            return NoteResult.Success(Unit)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val committed = batchJournal.takeIf { it.exists() }?.let { json.decodeFromString<BatchRecord>(it.readText()).committed } == true
            if (batchJournal.exists()) recover() else rollback.deleteRecursively()
            if (committed) { publish(); return NoteResult.Success(Unit) }
            throw e
        }
    }

    fun attachmentPaths(): List<String> = attachments.walkTopDown().filter { it.isFile }.map { it.relativeTo(attachments).invariantSeparatorsPath }.toList()
    suspend fun ensureNoDraft(record: NoteRecord) {
        val file = draftFile(record.id)
        if (file.exists()) {
            val draft = json.decodeFromString<DraftRecord>(file.readText())
            require(digest(RawDocument(draft.text).utf8()) == record.hash) { "${record.path} 有未解决草稿，请先恢复或另存" }
        }
    }

    suspend fun clearIndexForRebuild() {
        analysisCache.clear()
        state.notes().invalidateIndex()
        try { index.projections().clear() } catch (e: CancellationException) { throw e } catch (_: Exception) {
            index.close()
            check(context.deleteDatabase(File(root, "index.db").absolutePath)) { "无法清理损坏索引" }
            index = newIndex()
        }
    }

    fun beginRestore() { knowledgeEpoch++ }

    fun clearSaveJournal() {
        if (journal.exists()) check(journal.delete())
    }
}
