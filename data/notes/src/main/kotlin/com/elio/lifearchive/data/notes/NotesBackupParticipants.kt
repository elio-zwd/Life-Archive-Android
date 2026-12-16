package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.backup.BackupParticipant
import com.elio.lifearchive.core.backup.atomicWrite
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.core.document.isSyncPath
import com.elio.lifearchive.domain.notes.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable private data class SnapshotState(val format: Int = 1, val notes: List<NoteRecord>, val folders: List<FolderRecord> = emptyList(), val topics: List<TopicRecord> = emptyList())

internal fun NoteStorageSession.notesParticipant(): BackupParticipant = object : BackupParticipant {
    override val id = "notes"

    override suspend fun snapshot(directory: File) {
        recover()
        val records = state.notes().all()
        atomicWrite(File(directory, "state.json"), json.encodeToString(SnapshotState(format = 4, notes = records, folders = state.notes().folders(), topics = state.notes().topics())).toByteArray())
        val docDest = File(directory, "documents").also { check(it.mkdirs()) }
        val draftDest = File(directory, "drafts").also { check(it.mkdirs()) }
        // 只导出已登记正文和草稿；提交前退出遗留的暂存文件不是用户内容。
        records.forEach { record ->
            check(digest(documentFile(record).readBytes()) == record.hash) { "正文校验失败：${record.path}" }
            val path = LibraryPath(record.path)
            val destination = if (record.deleted == null) safeFile(docDest, path) else File(directory, "trash/${record.id}.md")
            check(destination.parentFile!!.isDirectory || destination.parentFile!!.mkdirs())
            documentFile(record).copyTo(destination)
            val draft = draftFile(record.id)
            if (draft.isFile) draft.copyTo(File(draftDest, draft.name))
        }
        val attachmentDest = File(directory, "attachments").also { check(it.mkdirs()) }
        if (attachments.exists()) attachments.copyRecursively(attachmentDest, overwrite = true)
        validate(directory)
    }

    override suspend fun validate(directory: File) {
        val stateFile = File(directory, "state.json")
        require(stateFile.length() in 1..(16 * 1024 * 1024))
        val content = json.decodeFromString<SnapshotState>(stateFile.readText())
        require(content.format in 1..4)
        require(content.topics.map { it.name }.distinct().size == content.topics.size && content.topics.all { NoteOrganization.validTopic(it.name) }) { "主题清单无效" }
        content.folders.forEach { require(LibraryPath.isValid(it.path)) }
        require(content.notes.map { it.id }.distinct().size == content.notes.size)
        require(content.notes.map { it.pathKey }.distinct().size == content.notes.size)
        val checkedPaths = mutableListOf<String>()
        content.notes.forEach { record ->
            require(CoverPreset.entries.any { it.key == record.coverPreset }) { "未知预设封面" }
            record.coverAttachment?.let { require(LibraryPath.isValid(it)) { "封面附件路径无效" } }
            require(UUID.fromString(record.id).toString() == record.id)
            require(UUID.fromString(record.version).toString() == record.version)
            val path = LibraryPath(record.path)
            if (record.deleted == null) { require(!LibraryPath.conflicts(path.value, checkedPaths)); checkedPaths.add(path.value) }
            require(path.value.endsWith(".md", true) && record.pathKey == if (record.deleted == null) path.collisionKey else "trash:${record.id}")
            val bytes = (if (record.deleted == null) safeFile(File(directory, "documents"), path) else File(directory, "trash/${record.id}.md")).readBytes()
            require(digest(bytes) == record.hash)
            RawDocument.fromUtf8(bytes)
        }
        val expectedDocuments = content.notes.filter { it.deleted == null }.map { it.path }.toSet()
        require(File(directory, "documents").walkTopDown().filter { it.isFile }.map { it.relativeTo(File(directory, "documents")).invariantSeparatorsPath }.toSet() == expectedDocuments)
        val ids = content.notes.map { it.id }.toSet()
        File(directory, "drafts").walkTopDown().filter { it.isFile }.forEach { file ->
            val draft = json.decodeFromString<DraftRecord>(file.readText())
            require(draft.id in ids && file.parentFile == File(directory, "drafts") && file.name == "${draft.id}.json" && draft.revision > 0)
            require(UUID.fromString(draft.base).toString() == draft.base)
        }
        val attachmentPaths = mutableListOf<String>()
        File(directory, "attachments").walkTopDown().filter { it.isFile }.forEach {
            val path = LibraryPath(it.relativeTo(File(directory, "attachments")).invariantSeparatorsPath).value
            require(!LibraryPath.conflicts(path, attachmentPaths))
            attachmentPaths.add(path)
        }
        validateNamespace(checkedPaths + attachmentPaths, content.folders.map { it.path })
        require(File(directory, "trash").walkTopDown().filter { it.isFile }.map { it.name }.toSet() == content.notes.filter { it.deleted != null }.map { "${it.id}.md" }.toSet())
        require(directory.list().orEmpty().all { it in setOf("state.json", "documents", "drafts", "attachments", "trash") })
    }

    override suspend fun restore(directory: File) {
        validate(directory)
        beginRestore()
        // 引擎已持久保存旧快照；中途退出后会重新完整恢复旧快照。
        for (name in listOf("documents", "attachments", "drafts", "trash")) {
            val target = File(root, name)
            check(!target.exists() || target.deleteRecursively())
            check(target.mkdirs())
            val source = File(directory, name)
            if (source.exists()) source.copyRecursively(target, overwrite = true)
        }
        val content = json.decodeFromString<SnapshotState>(File(directory, "state.json").readText())
        state.notes().replace(content.notes)
        state.notes().clearTopics()
        (content.topics.ifEmpty { NoteOrganization.initialTopics.mapIndexed { i, name -> TopicRecord(name, i) } }).forEach { state.notes().putTopic(it) }
        analysisCache.clear()
        state.notes().clearFolders()
        content.folders.forEach { state.notes().putFolder(it) }
        clearSaveJournal()
        try { index.projections().clear() } catch (e: CancellationException) { throw e } catch (_: Exception) { /* 状态已标记待重建。 */ }
        content.notes.forEach { project(it.copy(indexPending = true)) }
        publish()
    }
}

internal fun NoteStorageSession.syncTrashParticipant(): BackupParticipant = object : BackupParticipant {
    override val id = "notes-sync-trash"
    override val optionalInLegacy = true
    override suspend fun snapshot(directory: File) {
        val source = File(root, "sync-trash")
        if (source.exists()) source.copyRecursively(directory, overwrite = true)
        atomicWrite(File(directory, "format.json"), "1".toByteArray())
    }
    override suspend fun validate(directory: File) {
        require(File(directory, "format.json").readText() == "1")
        directory.listFiles().orEmpty().filterNot { it.name == "format.json" }.forEach { dir ->
            require(dir.isDirectory && UUID.fromString(dir.name).toString() == dir.name)
            val entry = json.decodeFromString<SyncEntry>(File(dir, "entry.json").readText())
            require(isSyncPath(entry.path) && entry.kind == "attachment")
            require(dir.list().orEmpty().all { it == "file" || it == "entry.json" })
            if (File(dir, "file").exists()) require(fileHash(File(dir, "file")) == entry.hash)
        }
    }
    override suspend fun restore(directory: File) {
        validate(directory); restoreMissing()
        directory.listFiles().orEmpty().filter { it.isDirectory }.forEach { it.copyRecursively(File(root, "sync-trash/${it.name}"), overwrite = true) }
    }
    override suspend fun restoreMissing() { File(root, "sync-trash").takeIf { it.exists() }?.let { check(it.deleteRecursively()) } }
}
