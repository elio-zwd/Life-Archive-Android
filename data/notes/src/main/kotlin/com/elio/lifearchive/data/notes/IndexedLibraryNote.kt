package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.document.ContentTimes
import com.elio.lifearchive.core.document.DocumentAnalysis
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.DocumentVersion
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.NoteTimes
import com.elio.lifearchive.domain.notes.*
import java.util.Locale

internal data class CachedAnalysis(
    val analysis: DocumentAnalysis,
    val lowercase: String,
    var hiddenRanges: List<IntRange>? = null,
)

internal data class IndexedLibraryNote(
    val record: NoteRecord,
    val raw: String,
    val cached: CachedAnalysis,
) {
    val analysis get() = cached.analysis
    val lowercase get() = cached.lowercase
    val contentStart get() = DocumentAnalyzer.yaml(raw)?.last?.plus(1) ?: if (raw.startsWith('\uFEFF')) 1 else 0
}

/** 每个活动库单独持有。过期或缺失的索引不能命中缓存，也不能把空分析写入缓存。 */
internal class NoteAnalysisCache {
    private val entries = mutableMapOf<String, CachedAnalysis>()

    private fun key(record: NoteRecord) = "${record.id}:${record.version}"

    fun invalidate(record: NoteRecord) { entries.remove(key(record)) }
    fun retain(records: List<NoteRecord>) { entries.keys.retainAll(records.map(::key).toSet()) }
    fun clear() = entries.clear()

    fun project(record: NoteRecord, projection: IndexRecord?): IndexedLibraryNote {
        val current = projection?.takeIf { it.version == record.version }
        val raw = current?.rawText.orEmpty()
        val cached = if (current != null) {
            entries.getOrPut(key(record)) { CachedAnalysis(DocumentAnalyzer.analyze(raw), raw.lowercase(Locale.ROOT)) }
        } else {
            CachedAnalysis(DocumentAnalyzer.analyze(""), "")
        }
        return IndexedLibraryNote(record, raw, cached)
    }
}

internal fun NoteRecord.summary() = NoteSummary(NoteId(id), LibraryPath(path), DocumentVersion(version), indexPending)

internal fun IndexedLibraryNote.asLibraryNote(words: List<String> = emptyList()): LibraryNote {
    val times = runCatching { NoteTimes.read(raw) }
    return LibraryNote(
        summary = record.summary(),
        pinned = record.pinned,
        created = record.created,
        modified = record.modified,
        deleted = record.deleted,
        tags = analysis.tags,
        title = analysis.title,
        matchOffset = words.firstOrNull()?.let { lowercase.indexOf(it).coerceAtLeast(0) } ?: 0,
        propertyTags = analysis.propertyTags,
        excerpt = excerpt(words),
        thumbnail = thumbnail(raw, analysis),
        cover = record.coverAttachment?.let { NoteCover.Attachment(LibraryPath(it)) }
            ?: NoteCover.Preset(CoverPreset.entries.firstOrNull { it.key == record.coverPreset } ?: CoverPreset.MOUNTAIN),
        contentTimes = times.getOrDefault(ContentTimes()),
        timeUncertain = record.timeUncertain || times.isFailure,
    )
}

private val imageExtension = Regex("(?i)\\.(?:png|jpe?g|gif|webp|bmp|heic|heif|avif|svg)$")
private val linkScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

internal fun hasImageExtension(path: String): Boolean = imageExtension.containsMatchIn(path)

private fun thumbnail(raw: String, analysis: DocumentAnalysis): ThumbnailReference? {
    val yaml = DocumentAnalyzer.yaml(raw)
    return analysis.links.firstOrNull { link ->
        val path = DocumentAnalyzer.decode(link.target.substringBefore('#'))
        link.embed && (yaml == null || link.start !in yaml) &&
            !path.startsWith("//") && !path.startsWith("\\\\") && !linkScheme.containsMatchIn(path) && hasImageExtension(path)
    }?.let { ThumbnailReference(it.target, it.syntax) }
}

internal fun IndexedLibraryNote.matches(query: NotesQuery, words: List<String>): Boolean {
    if ((record.deleted != null) != query.trash) return false
    if (query.folder != null && !record.path.startsWith(query.folder + "/")) return false
    if (query.topic != null && (NoteOrganization.placement(record.path).topic ?: NoteOrganization.INBOX) != query.topic) return false
    if (query.kind != null && NoteOrganization.placement(record.path).kind != query.kind) return false
    if (query.selectedTags.isNotEmpty()) {
        fun matchesTag(selected: String) = analysis.tags.any { NoteOrganization.matches(it, selected) }
        val matched = if (query.tagMatch == TagMatch.ALL) query.selectedTags.all(::matchesTag) else query.selectedTags.any(::matchesTag)
        if (!matched) return false
    }
    if (query.tag != null && analysis.tags.none { it.equals(query.tag, true) || it.startsWith(query.tag + "/", true) }) return false
    if (words.isEmpty()) return true
    // 列表刷新／排序不拼接全文；搜索时也不再复制大正文构造 haystack。
    val metadata = (record.path + "\n" + analysis.title.orEmpty() + "\n" + analysis.aliases.joinToString(" ")).lowercase(Locale.ROOT)
    return words.all { it in metadata || it in lowercase }
}

internal fun libraryOrder(sort: NoteSort): Comparator<LibraryNote> {
    val order = when (sort) {
        NoteSort.MODIFIED_DESC -> compareBy<LibraryNote> { it.contentTimes.updated == null || it.timeUncertain }.thenByDescending { NoteTimes.epoch(it.contentTimes.updated) }
        NoteSort.MODIFIED_ASC -> compareBy<LibraryNote> { it.contentTimes.updated == null || it.timeUncertain }.thenBy { NoteTimes.epoch(it.contentTimes.updated) }
        NoteSort.CREATED_DESC -> compareBy<LibraryNote> { it.contentTimes.created == null }.thenByDescending { NoteTimes.epoch(it.contentTimes.created) }
        NoteSort.CREATED_ASC -> compareBy<LibraryNote> { it.contentTimes.created == null }.thenBy { NoteTimes.epoch(it.contentTimes.created) }
        NoteSort.NAME -> compareBy { it.summary.path.collisionKey }
    }
    return compareByDescending<LibraryNote> { it.pinned }.then(order).thenBy { it.summary.path.collisionKey }
}
