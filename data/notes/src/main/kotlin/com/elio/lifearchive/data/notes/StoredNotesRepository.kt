package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.backup.atomicWrite
import com.elio.lifearchive.core.document.ContentTimes
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.DocumentVersion
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.NoteIdentity
import com.elio.lifearchive.core.document.NoteTimes
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.domain.notes.*
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString

internal fun NoteStorageSession.notesRepository(): NotesRepository = object : NotesRepository {
    override fun observeNotes(): Flow<List<NoteSummary>> = flow {
        val result = initialize()
        check(result is NoteResult.Success) { "笔记库尚未就绪：$result" }
        // 恢复可能多步更新内部状态；对观察者只发布门锁释放后的有效快照。
        emitAll(changes.map { gate.access { state.notes().all().filter { it.deleted == null }.map { record -> record.summary() } } })
    }

    override suspend fun initialize(): NoteResult<Unit> = access {
        if (state.notes().topics().isEmpty()) NoteOrganization.initialTopics.forEachIndexed { i, name -> state.notes().putTopic(TopicRecord(name, i)) }
        state.notes().all().filter { it.created == 0L }.forEach { record ->
            val baseline = documentFile(record).lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
            state.notes().put(record.copy(created = baseline, modified = baseline))
        }
        val pendingRecords = state.notes().all().filter { it.indexPending }
        pendingRecords.forEachIndexed { index, record -> activityProgress.value = LibraryProgress("建立索引", index, pendingRecords.size); project(record) }
        activityProgress.value = null
        publish()
        NoteResult.Success(Unit)
    }

    override suspend fun create(path: String, document: RawDocument): NoteResult<NoteSnapshot> = access { createDocument(path, document) }
    override suspend fun createManaged(path: String, document: RawDocument, authored: Boolean): NoteResult<NoteSnapshot> = access {
        createManagedDocument(path, document, authored, UUID.randomUUID().toString())
    }

    override suspend fun createManagedOnce(id: NoteId, path: String, document: RawDocument, expectedEpoch: Long): NoteResult<NoteId> = access<NoteId> {
        if (expectedEpoch != knowledgeEpoch) return@access NoteResult.StorageFailure("Life 笔记库已恢复，请重新打开保存预览")
        require(NoteIdentity.valid(id.value)) { "无效的笔记身份" }
        require(NoteIdentity.read(document.text) == null) { "新笔记的同步身份由保存操作分配" }
        // 同一 ID 随正文提交日志恢复，重试命中已经提交的笔记，即使文件后来改过名。
        state.notes().find(id.value)?.let { return@access if (it.deleted == null) NoteResult.Success(id) else NoteResult.NotFound }
        val topic = NoteOrganization.placement(path).topic
        if (topic != null && state.notes().topics().none { it.name == topic }) {
            return@access NoteResult.InvalidPath("所选主题已变化，请重新打开保存预览")
        }
        when (val result = createManagedDocument(path, document, authored = true, id.value)) {
            is NoteResult.Committed -> NoteResult.Committed(id, result.indexPending)
            // 创建只返回提交或路径问题，存储异常由共享门锁统一处理。
            is NoteResult.InvalidPath -> result
            NoteResult.PathConflict -> NoteResult.PathConflict
            else -> error("新笔记创建返回了意外状态")
        }
    }

    private suspend fun createManagedDocument(path: String, document: RawDocument, authored: Boolean, id: String): NoteResult<NoteSnapshot> {
        val identity = NoteIdentity.ensure(document.text, id)
        val existingId = NoteIdentity.read(identity)!!
        // 新 UUID 不需要反复读全库；只有外来正文自带 ID 时才核对是否复用。
        if (NoteIdentity.read(document.text) != null) require(state.notes().all().none { record -> runCatching { NoteIdentity.read(RawDocument.fromUtf8(documentFile(record).readBytes()).text) == existingId }.getOrDefault(false) }) { "同步 ID 已存在；新副本请使用新 ID" }
        val now = java.time.OffsetDateTime.now().toString()
        val managed = if (authored) NoteTimes.withTimes(identity, ContentTimes(now, now)) else identity
        return createDocument(path, RawDocument(managed), id)
    }
    private suspend fun createDocument(path: String, document: RawDocument, id: String = UUID.randomUUID().toString()): NoteResult<NoteSnapshot> {
        if (!LibraryPath.isValid(path) || !path.endsWith(".md", true)) return NoteResult.InvalidPath("需要跨平台合法的 .md 相对路径")
        val valid = LibraryPath(path)
        if (LibraryPath.conflicts(path, state.notes().all().filter { it.deleted == null }.map { it.path } + attachmentPaths() + state.notes().folders().map { "${it.path}/.folder" }) || safeFile(documents, valid).exists()) return NoteResult.PathConflict
        val now = System.currentTimeMillis()
        val record = NoteRecord(id, path, valid.collisionKey, UUID.randomUUID().toString(), digest(document.utf8()), created = now, modified = now)
        return commit(record, document, null)
    }

    private suspend fun readActiveSnapshot(id: NoteId): NoteSnapshot? {
        val record = state.notes().find(id.value) ?: return null
        if (record.deleted != null) return null
        val bytes = safeFile(documents, LibraryPath(record.path)).readBytes()
        check(digest(bytes) == record.hash) { "正文与提交记录不一致，拒绝静默覆盖" }
        return NoteSnapshot(record.summary(), RawDocument.fromUtf8(bytes))
    }

    override suspend fun read(id: NoteId): NoteResult<NoteSnapshot> = access {
        readActiveSnapshot(id)?.let { NoteResult.Success(it) } ?: NoteResult.NotFound
    }

    override val knowledgeEpoch: Long get() = this@notesRepository.knowledgeEpoch

    override suspend fun readKnowledgeNotes(ids: Set<NoteId>): Map<NoteId, NoteSnapshot> {
        val result = access {
            NoteResult.Success(ids.mapNotNull { id -> readActiveSnapshot(id)?.let { id to it } }.toMap())
        }
        return (result as? NoteResult.Success)?.value.orEmpty()
    }

    override suspend fun save(id: NoteId, expected: DocumentVersion, document: RawDocument, acknowledgedDraftRevision: Long?): NoteResult<NoteSnapshot> = access {
        val old = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        if (old.deleted != null) return@access NoteResult.NotFound
        if (old.version != expected.value) return@access NoteResult.Conflict(DocumentVersion(old.version))
        check(digest(safeFile(documents, LibraryPath(old.path)).readBytes()) == old.hash) { "正文被存储层外修改" }
        commit(old.copy(version = UUID.randomUUID().toString(), hash = digest(document.utf8()), indexPending = true, modified = System.currentTimeMillis()), document, acknowledgedDraftRevision)
    }

    override suspend fun saveContent(id: NoteId, expected: DocumentVersion, document: RawDocument, acknowledgedDraftRevision: Long?): NoteResult<NoteSnapshot> = access {
        val old = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        if (old.deleted != null) return@access NoteResult.NotFound
        if (old.version != expected.value) return@access NoteResult.Conflict(DocumentVersion(old.version))
        val before = documentFile(old).readBytes()
        check(digest(before) == old.hash) { "正文被存储层外修改" }
        val previous = RawDocument.fromUtf8(before).text
        val previousTags = DocumentAnalyzer.analyze(previous).tags
        require(DocumentAnalyzer.analyze(document.text).tags.filterNot { it in previousTags }.all(NoteOrganization::validTag)) { "新标签最多三级，不能包含空白或非法分隔符" }
        val identity = NoteIdentity.read(previous)
        var text = NoteIdentity.ensure(document.text, identity ?: old.id)
        require(identity == null || NoteIdentity.read(text) == identity) { "编辑不能修改笔记 ID" }
        val contentChanged = NoteTimes.content(previous) != NoteTimes.content(text)
        val supplied = runCatching { NoteTimes.read(previous) }.getOrElse { NoteTimes.read(text) }
        text = NoteTimes.withTimes(text, supplied)
        if (contentChanged) text = NoteTimes.withTimes(text, supplied.copy(updated = java.time.OffsetDateTime.now().toString()))
        val changed = RawDocument(text)
        // 草稿仍对应用户输入；技术字段由保存层补齐后也必须按修订确认清理。
        commit(old.copy(version = UUID.randomUUID().toString(), hash = digest(changed.utf8()), indexPending = true, modified = System.currentTimeMillis(), timeUncertain = if (contentChanged) false else old.timeUncertain), changed, acknowledgedDraftRevision, digest(document.utf8()))
    }

    override suspend fun readDraft(id: NoteId): NoteResult<Draft?> = access {
        if (state.notes().find(id.value) == null) return@access NoteResult.NotFound
        val file = draftFile(id.value)
        val draft = if (file.exists()) json.decodeFromString<DraftRecord>(file.readText()) else null
        NoteResult.Success(draft?.let { Draft(id, DocumentVersion(it.base), it.revision, RawDocument(it.text)) })
    }

    override suspend fun readReadingOffset(id: NoteId): NoteResult<Int> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        NoteResult.Success(record.readingOffset)
    }

    override suspend fun updateReadingOffset(id: NoteId, offset: Int): NoteResult<Unit> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        if (offset < 0) return@access NoteResult.InvalidPosition("阅读偏移不能为负数")
        state.notes().put(record.copy(readingOffset = offset))
        NoteResult.Success(Unit)
    }

    override suspend fun writeDraft(draft: Draft): NoteResult<Unit> = access {
        if (state.notes().find(draft.noteId.value) == null) return@access NoteResult.NotFound
        val file = draftFile(draft.noteId.value)
        val previous = if (file.exists()) json.decodeFromString<DraftRecord>(file.readText()) else null
        if (draft.revision <= 0 || (previous != null && draft.revision <= previous.revision)) return@access NoteResult.DraftConflict
        atomicWrite(file, json.encodeToString(DraftRecord(draft.noteId.value, draft.baseVersion.value, draft.revision, draft.document.text)).toByteArray())
        NoteResult.Success(Unit)
    }

    override suspend fun rebuildIndex(): NoteResult<Unit> = access {
        clearIndexForRebuild()
        val records = state.notes().all()
        val ok = records.mapIndexed { index, record -> activityProgress.value = LibraryProgress("重建索引", index + 1, records.size); project(record) }.all { it }
        activityProgress.value = null
        publish()
        if (ok) NoteResult.Success(Unit) else NoteResult.StorageFailure("正文已保留，部分索引待重建")
    }

    override suspend fun importAttachment(path: String, input: InputStream): NoteResult<LibraryPath> = access {
        if (!LibraryPath.isValid(path) || path.endsWith(".md", true)) return@access NoteResult.InvalidPath("非法附件路径；Markdown 请使用笔记导入")
        val valid = LibraryPath(path)
        if (LibraryPath.conflicts(path, attachmentPaths() + state.notes().all().filter { it.deleted == null }.map { it.path } + state.notes().folders().map { "${it.path}/.folder" })) return@access NoteResult.PathConflict
        val target = safeFile(attachments, valid)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        val temp = File(root, "attachment-${UUID.randomUUID()}.pending")
        try {
            FileOutputStream(temp).use { out -> input.copyTo(out, 64 * 1024); out.fd.sync() }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally { if (temp.exists()) temp.delete() }
        // 附件集合变化也会改变已有引用的解析结果，通知订阅者刷新派生展示。
        publish()
        NoteResult.Success(valid)
    }

    override suspend fun copyAttachment(path: LibraryPath, output: OutputStream): NoteResult<Unit> = access {
        val file = safeFile(attachments, path)
        if (!file.isFile) return@access NoteResult.NotFound
        file.inputStream().use { it.copyTo(output, 64 * 1024) }
        NoteResult.Success(Unit)
    }
}
