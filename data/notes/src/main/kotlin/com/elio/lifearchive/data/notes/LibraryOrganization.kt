package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.DocumentVersion
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.NoteIdentity
import com.elio.lifearchive.core.document.NoteTimes
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.domain.notes.*
import kotlinx.coroutines.CancellationException

internal class LibraryOrganization(private val store: NoteStorageSession) {
    private suspend fun active() = store.state.notes().all().filter { it.deleted == null }
    private fun raw(record: NoteRecord): String {
        val bytes = store.documentFile(record).readBytes()
        check(store.digest(bytes) == record.hash) { "正文版本已变化：${record.path}" }
        return RawDocument.fromUtf8(bytes).text
    }
    private fun proposed(raw: String, change: OrganizationChange): String {
        NoteIdentity.read(raw)
        NoteTimes.read(raw)
        var result = raw
        change.tags?.let { tags ->
            require(tags.all(NoteOrganization::validTag)) { "新标签最多三级，不能包含空白或非法分隔符" }
            result = DocumentAnalyzer.withTags(result, tags)
        }
        change.times?.let { result = NoteTimes.withTimes(result, it) }
        return result
    }
    suspend fun organizationSuggestions(): NoteResult<List<OrganizationSuggestion>> = store.access {
        val records = active()
        val topics = state.notes().topics().map { it.name } + state.notes().folders().map { it.path.substringBefore('/') }.filter(NoteOrganization::validTopic)
        NoteResult.Success(records.map { record ->
            val note = analysisCache.project(record, index.projections().find(record.id)).asLibraryNote()
            val place = NoteOrganization.placement(record.path)
            val candidates = place.topic?.let { listOf(it) } ?: note.tags.map { it.substringBefore('/') }.filter { it in topics }.distinct()
            OrganizationSuggestion(note, candidates, place, if (place.topic != null) "标准目录" else if (candidates.isNotEmpty()) "已有标签与主题名称一致；类型仍需确认" else "无可靠分类依据，请人工选择")
        })
    }
    suspend fun previewOrganization(changes: List<OrganizationChange>): NoteResult<OrganizationPreview> = store.access {
        require(changes.map { it.id }.distinct().size == changes.size) { "重复的整理对象" }
        val records = active(); val paths = records.map { it.path } + attachmentPaths()
        val originals = records.associate { NoteId(it.id) to raw(it) }
        val analyses = originals.mapValues { DocumentAnalyzer.analyze(it.value) }
        val duplicateIds = originals.values.mapNotNull { runCatching { NoteIdentity.read(it) }.getOrNull() }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val versions = mutableMapOf<NoteId, com.elio.lifearchive.core.document.DocumentVersion>()
        val items = changes.map { change ->
            val record = records.find { it.id == change.id.value }
            val from = record?.path.orEmpty()
            val to = NoteOrganization.folder(change.topic, change.kind) + "/" + from.substringAfterLast('/')
            var affected = emptyList<String>()
            val beforeTags = analyses[change.id]?.propertyTags.orEmpty()
            val issue = runCatching {
                requireNotNull(record) { "笔记不存在" }
                require(record.version == change.expected.value) { "笔记版本已变化" }
                require(change.topic?.let(NoteOrganization::validTopic) != false) { "非法主题名称" }
                require(!LibraryPath.conflicts(to, paths.filter { it != from } + state.notes().folders().map { "${it.path}/.folder" })) { "目标位置已被占用" }
                ensureNoDraft(record)
                require(NoteIdentity.read(originals.getValue(change.id)) !in duplicateIds) { "同步 ID 重复，请先处理副本" }
                proposed(originals.getValue(change.id), change)
                val mapping = mapOf(from to to)
                affected = records.filter { other ->
                    val text = originals.getValue(NoteId(other.id))
                    val mayChange = other.id == record.id || analyses.getValue(NoteId(other.id)).links.any { link -> resolvePath(other.path, link.target, paths, link.syntax).contains(from) }
                    mayChange && rewrite(text, other.path, if (other.id == record.id) to else other.path, paths, mapping) != text
                }.map { it.path }
                records.filter { it.path in affected || it.id == record.id }.forEach {
                    ensureNoDraft(it); versions[NoteId(it.id)] = com.elio.lifearchive.core.document.DocumentVersion(it.version)
                }
            }.exceptionOrNull()?.message
            OrganizationPreviewItem(change, from, to, beforeTags, change.tags ?: beforeTags, affected, issue)
        }
        val duplicates = items.filter { it.issue == null }.groupBy { LibraryPath(it.to).collisionKey }.filterValues { it.size > 1 }.keys
        NoteResult.Success(OrganizationPreview(items.map { if (it.issue == null && LibraryPath(it.to).collisionKey in duplicates) it.copy(issue = "本批次目标重名") else it }, versions))
    }
    suspend fun applyOrganization(preview: OrganizationPreview): NoteResult<OrganizationResult> = store.access {
        val records = active(); val outcomes = mutableListOf<OrganizationOutcome>()
        val accepted = preview.items.filter { item ->
            val relevant = records.filter { it.id == item.change.id.value || it.path in item.affectedLinks }
            val issue = item.issue ?: runCatching {
                require(relevant.any { it.id == item.change.id.value && it.path == item.from }) { "笔记位置已变化" }
                relevant.forEach {
                    require(preview.versions[NoteId(it.id)]?.value == it.version) { "预览后版本已变化，请重新预览" }
                    ensureNoDraft(it); raw(it)
                }
                require(!LibraryPath.conflicts(item.to, (records.map { it.path } + attachmentPaths()).filter { it != item.from })) { "目标位置已被占用" }
            }.exceptionOrNull()?.message
            if (issue != null) outcomes += OrganizationOutcome(item.change.id, "SKIPPED", issue)
            issue == null
        }
        if (accepted.isNotEmpty()) {
            val mapping = accepted.associate { it.from to it.to }
            val edits = accepted.associateBy { it.change.id }
            try {
                val result = relocateAll(mapping, transform = { id, text -> edits[id]?.let { proposed(text, it.change) } ?: text }, confirmedTimes = accepted.filter { it.change.times?.updated != null }.map { it.change.id }.toSet())
                check(result is NoteResult.Success) { result.failureMessage() }
                accepted.forEach { outcomes += OrganizationOutcome(it.change.id, "COMPLETED", "已整理") }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { accepted.forEach { outcomes += OrganizationOutcome(it.change.id, "FAILED", "操作未确认，请刷新或恢复后检查：${e.message}") } }
        }
        NoteResult.Success(OrganizationResult(outcomes))
    }
    private fun taxonomyText(source: String, change: TaxonomyChange): String {
        fun mapped(tag: String): String {
            val value = if (NoteOrganization.matches(tag, change.from)) change.to + tag.substring(change.from.length) else tag
            require(value == tag || NoteOrganization.validTag(value)) { "调整后标签超过三级：$value" }
            return value
        }
        val analysis = DocumentAnalyzer.analyze(source)
        val property = analysis.propertyTags.map(::mapped).distinct()
        var text = if (property != analysis.propertyTags) DocumentAnalyzer.withTags(source, property) else source
        val start = DocumentAnalyzer.yaml(text)?.last?.plus(1) ?: 0
        val masked = DocumentAnalyzer.masked(text)
        Regex("(?:^|\\s)#([\\p{L}\\p{N}_/-]+)").findAll(masked).toList().asReversed().forEach { match ->
            val tag = match.groups[1]!!
            if (tag.range.first >= start && mapped(tag.value) != tag.value) text = text.replaceRange(tag.range, mapped(tag.value))
        }
        return text
    }
    private suspend fun taxonomyMapping(change: TaxonomyChange): Map<String, String> = if (!change.topic) emptyMap() else
        (active().map { it.path } + store.attachmentPaths()).filter { it.startsWith(change.from + "/") }.associateWith { change.to + it.removePrefix(change.from) }
    suspend fun previewTaxonomy(change: TaxonomyChange): NoteResult<TaxonomyPreview> = store.access {
        require(change.from != change.to)
        require(if (change.topic) NoteOrganization.validTopic(change.from) && NoteOrganization.validTopic(change.to) else NoteOrganization.validTag(change.from) && NoteOrganization.validTag(change.to)) { "无效分类名称" }
        val mapping = taxonomyMapping(change)
        val records = active(); val paths = records.map { it.path } + attachmentPaths()
        validateNamespace(paths.map { mapping[it] ?: it }, state.notes().folders().map { if (change.topic && (it.path == change.from || it.path.startsWith(change.from + "/"))) change.to + it.path.removePrefix(change.from) else it.path }.distinct())
        val notes = records.mapNotNull { record ->
            val text = raw(record)
            val changed = taxonomyText(rewrite(text, record.path, mapping[record.path] ?: record.path, paths, mapping), change)
            if (record.path in mapping || changed != text) {
                NoteIdentity.read(text); NoteTimes.read(text)
                ensureNoDraft(record)
                analysisCache.project(record, index.projections().find(record.id)).asLibraryNote()
            } else null
        }
        val folders = state.notes().folders().map { it.path }.filter { it == change.from || it.startsWith(change.from + "/") }
        NoteResult.Success(TaxonomyPreview(change, notes, folders))
    }
    suspend fun applyTaxonomy(preview: TaxonomyPreview): NoteResult<Unit> = store.access {
        val records = active()
        preview.notes.forEach { note ->
            val record = records.find { it.id == note.summary.id.value } ?: return@access NoteResult.NotFound
            if (record.version != note.summary.version.value) return@access NoteResult.Conflict(com.elio.lifearchive.core.document.DocumentVersion(record.version))
            ensureNoDraft(record); raw(record)
        }
        val change = preview.change
        // 新出现的受影响笔记必须重新预览，不能悄悄扩大本次写入范围。
        val expected = preview.notes.map { it.summary.id.value }.toSet()
        val mapping = taxonomyMapping(change)
        val paths = records.map { it.path } + attachmentPaths()
        require(records.none { record -> record.id !in expected && (record.path in mapping || taxonomyText(rewrite(raw(record), record.path, mapping[record.path] ?: record.path, paths, mapping), change) != raw(record)) }) { "分类涉及范围已变化，请重新预览" }
        relocateAll(mapping, if (change.topic) ({ path -> if (path == change.from || path.startsWith(change.from + "/")) change.to + path.removePrefix(change.from) else path }) else null, transform = { _, text -> taxonomyText(text, change) }, topicRename = if (change.topic) change.from to change.to else null)
    }
}
