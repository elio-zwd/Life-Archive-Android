package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.backup.atomicWrite
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.domain.notes.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal suspend fun NoteStorageSession.relocateAll(mapping: Map<String, String>, folderMap: ((String) -> String)? = null, transform: (NoteId, String) -> String = { _, text -> text }, confirmedTimes: Set<NoteId> = emptySet(), topicRename: Pair<String, String>? = null): NoteResult<Unit> {
    val records = state.notes().all().filter { it.deleted == null }
    val attachmentNames = attachmentPaths()
    val paths = records.map { it.path } + attachmentNames
    records.forEach { record ->
        val file = draftFile(record.id)
        if (file.isFile) {
            val draft = json.decodeFromString<DraftRecord>(file.readText())
            if (digest(RawDocument(draft.text).utf8()) != record.hash && (record.path in mapping || DocumentAnalyzer.analyze(draft.text).links.any { link -> resolvePath(record.path, link.target, paths, link.syntax).any { it in mapping } })) error("${record.path} 有受影响的未解决草稿，请先恢复或另存")
        }
    }
    val resulting = paths.map { mapping[it] ?: it }
    validateNamespace(resulting, state.notes().folders().map { folderMap?.invoke(it.path) ?: it.path })
    resulting.forEachIndexed { i, path ->
        require(LibraryPath.isValid(path) && !LibraryPath.conflicts(path, resulting.take(i))) { "目标存在名称或目录大小写冲突：$path" }
    }
    val updates = records.mapNotNull { record ->
        val file = documentFile(record); val bytes = file.readBytes()
        check(digest(bytes) == record.hash) { "正文校验失败：${record.path}" }
        val source = RawDocument.fromUtf8(bytes).text
        val path = mapping[record.path] ?: record.path
        val rewritten = transform(NoteId(record.id), rewrite(source, record.path, path, paths, mapping))
        if (path == record.path && rewritten == source && !(record.timeUncertain && NoteId(record.id) in confirmedTimes)) null else {
            ensureNoDraft(record)
            record to Pair(path, RawDocument(rewritten))
        }
    }
    return batch {
        val staged = updates.map { (old, change) -> Triple(old, change, documentFile(old)) }
        staged.forEach { (old, change, _) ->
            atomicWrite(safeFile(documents, LibraryPath(change.first)), change.second.utf8())
            val updated = old.copy(path = change.first, pathKey = LibraryPath(change.first).collisionKey, version = UUID.randomUUID().toString(), hash = digest(change.second.utf8()), modified = System.currentTimeMillis(), indexPending = true, timeUncertain = if (NoteId(old.id) in confirmedTimes) false else old.timeUncertain)
            state.notes().put(updated)
            draftFile(old.id).takeIf { it.exists() }?.let { check(it.delete()) }
            fault("batch-note")
        }
        staged.forEach { (old, change, oldFile) ->
            if (old.path != change.first && old.path !in updates.map { it.second.first }) {
                val target = safeFile(documents, LibraryPath(change.first))
                if (oldFile.exists() && !Files.isSameFile(oldFile.toPath(), target.toPath())) check(oldFile.delete())
            }
        }
        attachmentNames.filter { it in mapping && it != mapping[it] }.forEach { old ->
            val file = safeFile(attachments, LibraryPath(old)); val target = safeFile(attachments, LibraryPath(mapping.getValue(old)))
            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
            Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        // 封面使用库内绝对路径；附件随文件夹移动时同步维护，包括回收站笔记。
        state.notes().all().forEach { record ->
            record.coverAttachment?.let { old -> mapping[old]?.let { state.notes().put(record.copy(coverAttachment = it)) } }
        }
        if (folderMap != null) {
            val folders = state.notes().folders(); state.notes().clearFolders()
            folders.forEach { state.notes().putFolder(FolderRecord(folderMap(it.path))) }
        }
        topicRename?.let { (from, to) ->
            val topics = state.notes().topics()
            val old = topics.find { it.name == from }
            state.notes().removeTopic(from)
            if (topics.none { it.name == to }) state.notes().putTopic(TopicRecord(to, old?.position ?: ((topics.maxOfOrNull { it.position } ?: -1) + 1)))
        }
        staged.mapNotNull { NoteOrganization.placement(it.second.first).topic }.distinct().forEach { ensureTopic(it) }
        state.notes().all().filter { it.indexPending }.forEach { project(it) }
    }
}
