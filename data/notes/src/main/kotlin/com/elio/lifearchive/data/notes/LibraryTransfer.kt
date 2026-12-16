package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.backup.atomicWrite
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.core.document.mapDocumentTags
import com.elio.lifearchive.domain.notes.*
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable private data class ImportManifest(val folder: String, val paths: List<String>, val unresolved: List<String>)

internal class LibraryTransfer(private val store: NoteStorageSession) {
    private fun importDirectory(token: String): File { require(UUID.fromString(token).toString() == token); return File(store.root, "imports/$token") }

    suspend fun prepareImport(entries: List<ImportEntry>, folder: String): NoteResult<PreparedImport> = store.access {
        require(entries.isNotEmpty() && entries.size <= 20000 && LibraryPath.isValid(folder)) { "请选择有效资料与目标笔记本" }
        val token = UUID.randomUUID().toString(); val directory = importDirectory(token).also { check(it.mkdirs()) }
        try {
            val paths = mutableListOf<String>(); var bytes = 0L
            entries.forEach { entry ->
                require(LibraryPath.isValid(entry.path) && !LibraryPath.conflicts(entry.path, paths)) { "导入路径冲突：${entry.path}" }; paths += entry.path
                val file = safeFile(directory, LibraryPath("files/${entry.path}")); check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                entry.open().use { input -> file.outputStream().use { output -> val buffer = ByteArray(65536); while (true) { val n = input.read(buffer); if (n < 0) break; bytes += n; require(bytes <= 2L * 1024 * 1024 * 1024) { "导入超过 2 GiB" }; output.write(buffer, 0, n) } } }
                if (entry.path.endsWith(".md", true)) RawDocument.fromUtf8(file.readBytes())
            }
            val unresolved = paths.filter { it.endsWith(".md", true) }.flatMap { path -> DocumentAnalyzer.analyze(RawDocument.fromUtf8(safeFile(directory, LibraryPath("files/$path")).readBytes()).text).links.filter { resolvePath(path, it.target, paths, it.syntax).isEmpty() && !Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(it.target) }.map { it.target } }.distinct()
            atomicWrite(File(directory, "manifest.json"), json.encodeToString(ImportManifest(folder, paths, unresolved)).toByteArray())
            val knownTags = index.projections().all().flatMap { DocumentAnalyzer.analyze(it.rawText).tags }.toSet()
            val foreign = paths.filter { it.endsWith(".md", true) }.flatMap { path -> DocumentAnalyzer.analyze(RawDocument.fromUtf8(safeFile(directory, LibraryPath("files/$path")).readBytes()).text).tags }.distinct().filter { it !in knownTags }
            NoteResult.Success(PreparedImport(token, folder, paths.count { it.endsWith(".md", true) }, paths.count { !it.endsWith(".md", true) }, unresolved, foreign, foreign.associateWith { if (NoteOrganization.validTag(it)) it else null }))
        } catch (e: Exception) { directory.deleteRecursively(); throw e }
    }
    suspend fun commitImport(prepared: PreparedImport): NoteResult<Unit> = store.access {
        require(prepared.foreignTags.all { prepared.tagDecisions.containsKey(it) } && prepared.tagDecisions.values.filterNotNull().all(NoteOrganization::validTag)) { "请确认新标签（最多三级）" }
        val directory = importDirectory(prepared.token)
        val manifest = json.decodeFromString<ImportManifest>(File(directory, "manifest.json").readText())
        require(manifest.folder == prepared.folder && LibraryPath.isValid(manifest.folder))
        val existing = store.state.notes().all().filter { it.deleted == null }.map { it.path } + attachmentPaths() + state.notes().folders().map { it.path }
        require(existing.none { it.equals(manifest.folder, true) || it.startsWith(manifest.folder + "/", true) }) { "目标目录已存在，请换一个导入目录" }
        val mapping = manifest.paths.associateWith { "${manifest.folder}/$it" }
        validateNamespace(state.notes().all().filter { it.deleted == null }.map { it.path } + attachmentPaths() + mapping.values, state.notes().folders().map { it.path } + manifest.folder)
        val result = batch {
            manifest.paths.forEachIndexed { index, path ->
                activityProgress.value = LibraryProgress("导入资料", index, manifest.paths.size)
                val target = mapping.getValue(path)
                if (path.endsWith(".md", true)) {
                    val bytes = safeFile(directory, LibraryPath("files/$path")).readBytes()
                    val document = RawDocument(mapDocumentTags(rewrite(RawDocument.fromUtf8(bytes).text, path, target, manifest.paths, mapping), prepared.tagDecisions))
                    val now = System.currentTimeMillis()
                    val record = NoteRecord(UUID.randomUUID().toString(), target, LibraryPath(target).collisionKey, UUID.randomUUID().toString(), digest(document.utf8()), created = now, modified = now)
                    atomicWrite(documentFile(record), document.utf8()); state.notes().put(record); project(record)
                } else {
                    val targetFile = safeFile(attachments, LibraryPath(target)); check(targetFile.parentFile!!.isDirectory || targetFile.parentFile!!.mkdirs())
                    safeFile(directory, LibraryPath("files/$path")).inputStream().use { input -> FileOutputStream(targetFile).use { output -> input.copyTo(output, 65536); output.fd.sync() } }
                }
                fault("batch-import")
            }
            state.notes().putFolder(FolderRecord(manifest.folder))
        }
        activityProgress.value = null
        directory.deleteRecursively(); result
    }
    suspend fun discardImport(prepared: PreparedImport) { store.gate.access { importDirectory(prepared.token).deleteRecursively() } }
    suspend fun export(output: OutputStream, ids: Set<NoteId>?): NoteResult<Unit> = store.access {
        val records = store.state.notes().all().filter { it.deleted == null }; val resources = attachmentPaths(); val paths = records.map { it.path } + resources
        validateNamespace(paths, state.notes().folders().map { it.path })
        require(ids == null || (ids.isNotEmpty() && ids.all { id -> records.any { it.id == id.value } })) { "导出的笔记已变化或不存在" }
        val selected = records.filter { ids == null || NoteId(it.id) in ids }.map { it.path }.toMutableSet()
        val attached = if (ids == null) resources.toMutableSet() else mutableSetOf()
        val visited = mutableSetOf<String>()
        while (true) {
            val path = selected.firstOrNull { it !in visited } ?: break; visited += path
            val record = records.first { it.path == path }
            DocumentAnalyzer.analyze(RawDocument.fromUtf8(documentFile(record).readBytes()).text).links.forEach { link ->
                val resolved = resolvePath(path, link.target, paths, link.syntax)
                if (resolved.size == 1) { if (records.any { it.path == resolved[0] }) selected += resolved[0] else attached += resolved[0] }
            }
        }
        ZipOutputStream(output).use { zip ->
            state.notes().folders().filter { folder -> ids == null || selected.any { it.startsWith(folder.path + "/") } }.forEach { zip.putNextEntry(ZipEntry(it.path + "/")); zip.closeEntry() }
            selected.forEach { path -> zip.putNextEntry(ZipEntry(path)); documentFile(records.first { it.path == path }).inputStream().use { it.copyTo(zip, 65536) }; zip.closeEntry() }
            attached.forEach { path -> zip.putNextEntry(ZipEntry(path)); safeFile(attachments, LibraryPath(path)).inputStream().use { it.copyTo(zip, 65536) }; zip.closeEntry() }
        }
        NoteResult.Success(Unit)
    }
}
