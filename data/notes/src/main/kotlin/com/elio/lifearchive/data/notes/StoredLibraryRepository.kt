package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.backup.atomicWrite
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.DocumentVersion
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.LinkSyntax
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.domain.notes.*
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow

private const val MAX_COVER_BYTES = 8L * 1024 * 1024

internal fun NoteStorageSession.libraryRepository(): LibraryRepository = object : LibraryRepository {
    private val organization = LibraryOrganization(this@libraryRepository)
    private val transfer = LibraryTransfer(this@libraryRepository)

    override suspend fun organizationSuggestions(): NoteResult<List<OrganizationSuggestion>> = organization.organizationSuggestions()
    override suspend fun previewOrganization(changes: List<OrganizationChange>): NoteResult<OrganizationPreview> = organization.previewOrganization(changes)
    override suspend fun applyOrganization(preview: OrganizationPreview): NoteResult<OrganizationResult> = organization.applyOrganization(preview)
    override suspend fun previewTaxonomy(change: TaxonomyChange): NoteResult<TaxonomyPreview> = organization.previewTaxonomy(change)
    override suspend fun applyTaxonomy(preview: TaxonomyPreview): NoteResult<Unit> = organization.applyTaxonomy(preview)

    override suspend fun prepareImport(entries: List<ImportEntry>, folder: String): NoteResult<PreparedImport> = transfer.prepareImport(entries, folder)
    override suspend fun commitImport(prepared: PreparedImport): NoteResult<Unit> = transfer.commitImport(prepared)
    override suspend fun discardImport(prepared: PreparedImport) = transfer.discardImport(prepared)
    override suspend fun export(output: OutputStream, ids: Set<NoteId>?): NoteResult<Unit> = transfer.export(output, ids)

    private fun KnowledgeMatch.originalOffset(): Int? {
        val match = offset ?: return null
        if (indexed.raw.startsWith('\uFEFF')) return match
        // SQLite 绑定文本时可能去掉开头的 BOM，阅读定位以 Markdown 原文的字符位置为准。
        return runCatching {
            documentFile(indexed.record).inputStream().use { stream ->
                if (stream.read() == 0xEF && stream.read() == 0xBB && stream.read() == 0xBF) match + 1 else match
            }
        }.getOrDefault(match)
    }

    override suspend fun setCover(id: NoteId, cover: NoteCover): NoteResult<Unit> = access {
        val record = state.notes().find(id.value)?.takeIf { it.deleted == null } ?: return@access NoteResult.NotFound
        if (cover is NoteCover.Attachment) {
            val file = safeFile(attachments, cover.path)
            require(file.isFile && file.length() in 1..MAX_COVER_BYTES) { "封面图片不存在或超过 8 MiB" }
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法解码这张封面图片" }
            var sample = 1
            while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
            val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            require(bitmap != null) { "无法解码这张封面图片" }
            bitmap.recycle()
        }
        fault("cover-write")
        state.notes().put(record.copy(
            coverPreset = (cover as? NoteCover.Preset)?.preset?.key ?: "mountain",
            coverAttachment = (cover as? NoteCover.Attachment)?.path?.value,
        ))
        publish()
        NoteResult.Success(Unit)
    }

    override suspend fun coverImages(id: NoteId): NoteResult<List<CoverImage>> = access {
        val record = state.notes().find(id.value)?.takeIf { it.deleted == null } ?: return@access NoteResult.NotFound
        val raw = RawDocument.fromUtf8(documentFile(record).readBytes()).text
        val yaml = DocumentAnalyzer.yaml(raw)
        val paths = attachmentPaths()
        val images = DocumentAnalyzer.analyze(raw).links.filter { link ->
            link.embed && (yaml == null || link.start !in yaml) && hasImageExtension(DocumentAnalyzer.decode(link.target.substringBefore('#')))
        }.mapNotNull { link ->
            val path = resolvePath(record.path, link.target, paths, link.syntax).singleOrNull() ?: return@mapNotNull null
            CoverImage(LibraryPath(path), path.substringAfterLast('/'))
        }.distinctBy { it.path }
        NoteResult.Success(images)
    }

    override val progress: Flow<LibraryProgress?> = activityProgress
    override suspend fun availableTopics(): NoteResult<List<String>> = access {
        NoteResult.Success(state.notes().topics().map { it.name })
    }
    override suspend fun searchKnowledge(query: KnowledgeQuery): NoteResult<KnowledgeListing> = access {
        val question = if (query.mode == KnowledgeSearchMode.QUESTION) KnowledgeQuestion(query.text) else null
        if (question?.isEmpty() == true) {
            return@access NoteResult.Success(KnowledgeListing(emptyList(), 0, emptyList(), emptyList(), 0))
        }
        val records = state.notes().all().filter { it.deleted == null }
        val projections = index.projections().all().associateBy { it.id }
        analysisCache.retain(records)
        val words = query.text.trim().split(Regex("\\s+"))
            .filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }
        val selectedTag = query.tag
        val tags = mutableSetOf<String>()
        val placedTopics = mutableSetOf<String>()
        val candidates = records.mapNotNull { record ->
            coroutineContext.ensureActive()
            val indexed = analysisCache.project(record, projections[record.id])
            val placement = NoteOrganization.placement(record.path)
            val topic = placement.topic ?: NoteOrganization.INBOX
            tags += indexed.analysis.tags
            placedTopics += topic
            if ((query.topic != null && query.topic != topic) ||
                (query.kind != null && query.kind != placement.kind) ||
                (selectedTag != null && indexed.analysis.tags.none { NoteOrganization.matches(it, selectedTag) })
            ) return@mapNotNull null
            if (question == null) indexed.knowledgeMatch(words)
            else if (!record.indexPending && projections[record.id]?.version == record.version) indexed.questionMatch(question)
            else null
        }.rankedCandidates(forQuestion = question != null)
        NoteResult.Success(KnowledgeListing(
            hits = candidates.take(if (question == null) 50 else 5).map { match ->
                val note = match.indexed
                KnowledgeHit(note.record.summary(), match.title,
                    note.excerpt(focus = match.offset), match.originalOffset())
            },
            total = candidates.size,
            topics = (state.notes().topics().map { it.name } + placedTopics.sorted()).distinct(),
            tags = NoteOrganization.tagTree(tags.toList()),
            pendingIndex = records.count { it.indexPending || projections[it.id]?.version != it.version },
        ))
    }

    override suspend fun query(query: NotesQuery): NoteResult<LibraryListing> = access {
        val projections = index.projections().all().associateBy { it.id }
        val records = state.notes().all()
        analysisCache.retain(records)
        val words = query.text.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val all = records.map { record ->
            coroutineContext.ensureActive()
            analysisCache.project(record, projections[record.id])
        }
        val matches = all.filter { it.matches(query, words) }.map { it.asLibraryNote(words) }
        val folders = (state.notes().folders().map { it.path } + records.filter { it.deleted == null }.flatMap { record ->
            val parts = record.path.split('/').dropLast(1); parts.indices.map { parts.take(it + 1).joinToString("/") }
        }).distinct().sorted()
        NoteResult.Success(LibraryListing(
            notes = matches.sortedWith(libraryOrder(query.sort)),
            folders = folders,
            tags = all.flatMap { it.analysis.tags }.distinct().sorted(),
            pendingIndex = records.count { it.indexPending },
            topics = (state.notes().topics().map { it.name } + records.mapNotNull { NoteOrganization.placement(it.path).topic }).distinct(),
        ))
    }
    override suspend fun metadata(id: NoteId): NoteResult<LibraryNote> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        NoteResult.Success(analysisCache.project(record, index.projections().find(id.value)).asLibraryNote())
    }
    override suspend fun createFolder(path: String): NoteResult<Unit> = access {
        if (!LibraryPath.isValid(path)) return@access NoteResult.InvalidPath("非法笔记本名称")
        val existingFolders = state.notes().folders().map { it.path }
        val existing = existingFolders.map { "$it/.folder" } + state.notes().all().filter { it.deleted == null }.map { it.path } + attachmentPaths()
        if (existingFolders.any { it.equals(path, true) } || LibraryPath.conflicts("$path/.folder", existing)) return@access NoteResult.PathConflict
        state.notes().putFolder(FolderRecord(path))
        val topic = path.substringBefore('/')
        ensureTopic(topic)
        publish(); NoteResult.Success(Unit)
    }
    override suspend fun relocateFolder(from: String, to: String): NoteResult<Unit> = access {
        require(LibraryPath.isValid(from) && LibraryPath.isValid(to) && !to.startsWith("$from/")) { "非法目标目录" }
        val paths = state.notes().all().filter { it.deleted == null }.map { it.path } + attachmentPaths()
        require(paths.any { it.startsWith("$from/") } || state.notes().folders().any { it.path == from || it.path.startsWith("$from/") }) { "笔记本不存在" }
        require(state.notes().folders().none { (it.path == to || it.path.startsWith("$to/")) && !it.path.startsWith("$from/") && it.path != from }) { "目标笔记本已存在" }
        fun moved(path: String) = if (path == from || path.startsWith("$from/")) to + path.removePrefix(from) else path
        relocateAll(paths.filter { it.startsWith("$from/") }.associateWith(::moved), ::moved)
    }
    override suspend fun trashFolder(path: String): NoteResult<Unit> = access {
        require(LibraryPath.isValid(path))
        val affected = state.notes().all().filter { it.deleted == null && it.path.startsWith("$path/") }
        affected.forEach { ensureNoDraft(it) }
        batch {
            affected.forEach { record ->
                val deleted = record.copy(deleted = System.currentTimeMillis(), pathKey = "trash:${record.id}", version = UUID.randomUUID().toString())
                val target = documentFile(deleted); check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                Files.move(documentFile(record).toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                state.notes().put(deleted); project(deleted)
            }
            val folders = state.notes().folders().filterNot { it.path == path || it.path.startsWith("$path/") }
            state.notes().clearFolders(); folders.forEach { state.notes().putFolder(it) }
        }
    }
    override suspend fun setPinned(id: NoteId, pinned: Boolean): NoteResult<Unit> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        state.notes().put(record.copy(pinned = pinned)); publish(); NoteResult.Success(Unit)
    }
    override suspend fun setTags(id: NoteId, expected: DocumentVersion, tags: List<String>): NoteResult<Unit> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        if (record.deleted != null) return@access NoteResult.NotFound
        if (record.version != expected.value) return@access NoteResult.Conflict(DocumentVersion(record.version))
        ensureNoDraft(record)
            val bytes = documentFile(record).readBytes(); check(digest(bytes) == record.hash) { "正文校验失败" }
            val raw = RawDocument.fromUtf8(bytes)
        val changed = RawDocument(DocumentAnalyzer.withTags(raw.text, tags))
        require(tags.filterNot { it in DocumentAnalyzer.analyze(raw.text).propertyTags }.all(NoteOrganization::validTag)) { "新标签最多三级" }
        val result = commit(record.copy(version = UUID.randomUUID().toString(), hash = digest(changed.utf8()), modified = System.currentTimeMillis()), changed, null)
        if (result is NoteResult.Committed) NoteResult.Success(Unit) else NoteResult.StorageFailure("标签保存失败")
    }
    override suspend fun relocate(id: NoteId, expected: DocumentVersion, path: String): NoteResult<Unit> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        if (record.deleted != null) return@access NoteResult.NotFound
        if (record.version != expected.value) return@access NoteResult.Conflict(DocumentVersion(record.version))
        if (!LibraryPath.isValid(path) || !path.endsWith(".md", true)) return@access NoteResult.InvalidPath("需要合法 .md 路径")
        relocateAll(mapOf(record.path to path))
    }
    override suspend fun trash(id: NoteId, expected: DocumentVersion): NoteResult<Unit> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        if (record.version != expected.value) return@access NoteResult.Conflict(DocumentVersion(record.version))
        ensureNoDraft(record)
        if (record.deleted != null) return@access NoteResult.Success(Unit)
        batch {
            val deleted = record.copy(deleted = System.currentTimeMillis(), pathKey = "trash:${record.id}", version = UUID.randomUUID().toString())
            val destination = documentFile(deleted); check(destination.parentFile!!.isDirectory || destination.parentFile!!.mkdirs())
            Files.move(documentFile(record).toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            state.notes().put(deleted); project(deleted)
        }
    }
    override suspend fun restore(id: NoteId, path: String?): NoteResult<Unit> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        require(record.deleted != null) { "笔记不在回收站" }
        val target = path ?: record.path
        if (!LibraryPath.isValid(target) || !target.endsWith(".md", true)) return@access NoteResult.InvalidPath("非法恢复路径")
        val activePaths = state.notes().all().filter { it.deleted == null }.map { it.path } + attachmentPaths()
        if (LibraryPath.conflicts(target, activePaths + state.notes().folders().map { "${it.path}/.folder" })) return@access NoteResult.PathConflict
        val source = RawDocument.fromUtf8(documentFile(record).readBytes())
        val occupied = activePaths.any { it.equals(record.path, true) }
        val rewritten = RawDocument(rewrite(source.text, record.path, target, if (occupied) activePaths else activePaths + record.path, if (occupied) emptyMap() else mapOf(record.path to target)))
        val incoming = if (target == record.path || occupied) emptyList() else state.notes().all().filter { it.deleted == null }.mapNotNull { referring ->
            val original = RawDocument.fromUtf8(documentFile(referring).readBytes())
            val changed = RawDocument(rewrite(original.text, referring.path, referring.path, activePaths + record.path, mapOf(record.path to target)))
            if (changed == original) null else { ensureNoDraft(referring); referring to changed }
        }
        batch {
            val restored = record.copy(deleted = null, path = target, pathKey = LibraryPath(target).collisionKey, version = UUID.randomUUID().toString(), hash = digest(rewritten.utf8()), indexPending = true)
            val destination = documentFile(restored); check(destination.parentFile!!.isDirectory || destination.parentFile!!.mkdirs())
            atomicWrite(destination, rewritten.utf8()); check(documentFile(record).delete())
            state.notes().put(restored); project(restored)
            incoming.forEach { (previous, document) ->
                atomicWrite(documentFile(previous), document.utf8())
                val changed = previous.copy(version = UUID.randomUUID().toString(), hash = digest(document.utf8()), modified = System.currentTimeMillis(), indexPending = true)
                state.notes().put(changed); project(changed)
            }
        }
    }
    override suspend fun purge(id: NoteId): NoteResult<Unit> = access {
        val record = state.notes().find(id.value) ?: return@access NoteResult.NotFound
        require(record.deleted != null) { "只能永久删除回收站内笔记" }
        batch { check(documentFile(record).delete()); draftFile(id.value).takeIf { it.exists() }?.let { check(it.delete()) }; state.notes().remove(id.value); index.projections().remove(id.value) }
    }
    override suspend fun resolve(from: NoteId, target: String, syntax: LinkSyntax): NoteResult<ResolvedLink> = access {
        val source = state.notes().find(from.value) ?: return@access NoteResult.NotFound
        val records = state.notes().all().filter { it.deleted == null }
        val found = resolvePath(source.path, target.substringBefore('|'), records.map { it.path } + attachmentPaths(), syntax)
        if (found.size != 1) return@access NoteResult.Success(ResolvedLink(missing = found.isEmpty(), ambiguous = if (found.size > 1) found else emptyList()))
        val path = found.single(); val record = records.find { it.path == path }
        val fragment = DocumentAnalyzer.decode(target.substringAfter('#', ""))
        var location = com.elio.lifearchive.core.document.DocumentLocation()
        if (record != null && fragment.isNotEmpty()) {
            val analysis = DocumentAnalyzer.analyze(RawDocument.fromUtf8(documentFile(record).readBytes()).text)
            val anchor = if (fragment.startsWith('^')) analysis.blocks.find { it.name == fragment.drop(1) } else DocumentAnalyzer.heading(analysis, fragment)
            location = com.elio.lifearchive.core.document.DocumentLocation(heading = if (!fragment.startsWith('^')) fragment else null, block = if (fragment.startsWith('^')) fragment.drop(1) else null, offset = anchor?.start)
            if (anchor == null) return@access NoteResult.Success(ResolvedLink(note = NoteId(record.id), location = location, missing = true))
        }
        NoteResult.Success(ResolvedLink(record?.let { NoteId(it.id) }, if (record == null) LibraryPath(path) else null, location))
    }
    override suspend fun openResource(path: LibraryPath, offset: Long, length: Long?): NoteResult<ResourceStream> = access {
        val file = safeFile(attachments, path)
        if (!file.isFile) return@access NoteResult.NotFound
        require(offset >= 0 && offset <= file.length() && (length == null || length >= 0))
        val input = file.inputStream(); try {
            var remaining = offset; while (remaining > 0) { val skipped = input.skip(remaining); check(skipped > 0); remaining -= skipped }
            val bounded = object : java.io.FilterInputStream(input) {
                var availableBytes = minOf(length ?: Long.MAX_VALUE, file.length() - offset)
                override fun read(): Int { if (availableBytes <= 0) return -1; val byte = super.read(); if (byte >= 0) availableBytes--; return byte }
                override fun read(b: ByteArray, off: Int, len: Int): Int { if (availableBytes <= 0) return -1; val n = `in`.read(b, off, minOf(len.toLong(), availableBytes).toInt()); if (n > 0) availableBytes -= n; return n }
            }
            val extension = file.extension.lowercase(Locale.ROOT)
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: if (extension == "svg") "image/svg+xml" else "application/octet-stream"
            NoteResult.Success(ResourceStream(ResourceInfo(path, file.length(), mime), bounded))
        } catch (e: Exception) { input.close(); throw e }
    }
}
