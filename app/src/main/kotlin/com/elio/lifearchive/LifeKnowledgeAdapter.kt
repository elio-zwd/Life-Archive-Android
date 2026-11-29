package com.elio.lifearchive

import com.elio.jianyu.domain.LifeKnowledge
import com.elio.jianyu.domain.LifeCitation
import com.elio.jianyu.domain.LifeExcerpt
import com.elio.jianyu.domain.LifeKnowledgeHit
import com.elio.jianyu.domain.LifeKnowledgeQuery
import com.elio.jianyu.domain.LifeKnowledgeResult
import com.elio.jianyu.domain.LifeNoteKind
import com.elio.jianyu.domain.LifeSuggestions
import com.elio.jianyu.domain.OpenLifeNote
import com.elio.jianyu.domain.withinLifeQuestionBudget
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.domain.notes.KnowledgeHit
import com.elio.lifearchive.domain.notes.KnowledgeQuery
import com.elio.lifearchive.domain.notes.KnowledgeSearchMode
import com.elio.lifearchive.domain.notes.LibraryRepository
import com.elio.lifearchive.domain.notes.NoteId
import com.elio.lifearchive.domain.notes.NoteKind
import com.elio.lifearchive.domain.notes.NoteResult
import com.elio.lifearchive.domain.notes.NoteSnapshot
import com.elio.lifearchive.domain.notes.NotesRepository
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class LifeKnowledgeAdapter(
    private val library: LibraryRepository,
    private val notes: NotesRepository,
    private val openNote: (NoteDestination) -> Unit,
) : LifeKnowledge {
    override suspend fun search(query: LifeKnowledgeQuery): LifeKnowledgeResult {
        val kind = when (query.kind) {
            LifeNoteKind.PERSONAL -> NoteKind.PERSONAL
            LifeNoteKind.VIDEO -> NoteKind.VIDEO
            null -> null
        }
        val listing = library.searchKnowledge(KnowledgeQuery(query.text, query.topic, kind, query.tag))
        if (listing !is NoteResult.Success) return LifeKnowledgeResult.Unavailable
        return with(listing.value) {
            LifeKnowledgeResult.Found(hits.map { it.toLifeHit() }, total, topics, tags, pendingIndex)
        }
    }

    override suspend fun suggest(question: String, selected: List<LifeExcerpt>): LifeSuggestions {
        val epoch = notes.knowledgeEpoch
        val listing = library.searchKnowledge(KnowledgeQuery(question, mode = KnowledgeSearchMode.QUESTION))
        if (listing !is NoteResult.Success) return LifeSuggestions.Unavailable
        val usedNotes = selected.mapTo(mutableSetOf()) { it.citation.noteId }
        val suggestions = mutableListOf<LifeExcerpt>()
        for (candidate in listing.value.hits) {
            if (usedNotes.size >= 4 || selected.size + suggestions.size >= 6) break
            if (candidate.note.id.value in usedNotes) continue
            val suggestion = excerpt(candidate.toLifeHit(), preferBody = true) ?: continue
            if ((selected + suggestions + suggestion).withinLifeQuestionBudget(question)) {
                usedNotes += suggestion.citation.noteId
                suggestions += suggestion
            }
        }
        if (notes.knowledgeEpoch != epoch) return LifeSuggestions.Unavailable
        return LifeSuggestions.Found(suggestions, listing.value.pendingIndex)
    }

    private fun KnowledgeHit.toLifeHit() = LifeKnowledgeHit(note.id.value, note.version.value, title,
        note.path.value, excerpt, offset)

    override suspend fun open(hit: LifeKnowledgeHit): OpenLifeNote {
        val result = library.metadata(NoteId(hit.noteId))
        return when {
            result is NoteResult.Success && result.value.deleted == null -> {
                openNote(NoteDestination(hit.noteId, offset = hit.offset, expectedVersion = hit.version))
                OpenLifeNote.OPENED
            }
            result is NoteResult.Success || result is NoteResult.NotFound -> OpenLifeNote.MISSING
            else -> OpenLifeNote.UNAVAILABLE
        }
    }

    override suspend fun excerpt(hit: LifeKnowledgeHit): LifeExcerpt? = excerpt(hit, preferBody = false)

    private suspend fun excerpt(hit: LifeKnowledgeHit, preferBody: Boolean): LifeExcerpt? = withContext(Dispatchers.Default) {
        val epoch = notes.knowledgeEpoch
        val snapshot = (notes.read(NoteId(hit.noteId)) as? NoteResult.Success)?.value ?: return@withContext null
        if (snapshot.summary.version.value != hit.version || notes.knowledgeEpoch != epoch) return@withContext null
        paragraphExcerpt(snapshot, hit.title, hit.offset, preferBody, epoch)
    }

    private fun paragraphExcerpt(snapshot: NoteSnapshot, title: String, offset: Int?, preferBody: Boolean, epoch: Long): LifeExcerpt? {
        val raw = snapshot.document.text
        val body = bodyStart(raw)
        if (body >= raw.length) return null
        val initialFocus = (offset ?: body).coerceIn(body, raw.lastIndex)
        // 标题命中优先预览标题下的正文，正文命中仍使用原文中的匹配位置。
        val firstText = if (preferBody) raw.indexOfFirstContent(initialFocus) else initialFocus
        val focus = if (preferBody && raw[firstText] == '#') {
            val nextLine = raw.indexOf('\n', firstText).takeIf { it >= 0 && it < raw.lastIndex }
            val nextText = nextLine?.let { raw.indexOfFirstContent(it + 1) }
            nextText?.takeUnless { raw[it].isWhitespace() || raw[it] == '#' } ?: firstText
        } else firstText
        val separators = paragraphBreak.findAll(raw, body)
        val startOfParagraph = separators.takeWhile { it.range.last < focus }.lastOrNull()?.range?.last?.plus(1) ?: body
        val endOfParagraph = paragraphBreak.find(raw, focus + 1)?.range?.first ?: raw.length
        var start = (focus - 160).coerceAtLeast(startOfParagraph)
        if (raw[start].isLowSurrogate()) start++
        var end = (start + 500).coerceAtMost(endOfParagraph)
        if (end > start && raw[end - 1].isHighSurrogate()) end--
        return buildExcerpt(snapshot, title, start, end, epoch)
    }

    private fun buildExcerpt(snapshot: NoteSnapshot, title: String, start: Int, end: Int, epoch: Long): LifeExcerpt? {
        if (end - start !in 1..500) return null
        val raw = snapshot.document.text
        val label = title.replace(whitespace, " ").trim().take(120).trimEnd { it.isHighSurrogate() }.ifBlank { "Life 笔记" }
        val citation = LifeCitation(snapshot.summary.id.value, snapshot.summary.version.value, label, start, end, hash(raw.substring(start, end)))
        val bodyText = excerptText(raw, start, end)
        return if (bodyText.isBlank()) null else LifeExcerpt(citation, bodyText, epoch)
    }

    private fun String.indexOfFirstContent(from: Int): Int = (from..lastIndex).firstOrNull { !this[it].isWhitespace() } ?: from

    override suspend fun validate(excerpts: List<LifeExcerpt>): Boolean = withContext(Dispatchers.Default) {
        val epoch = notes.knowledgeEpoch
        if (excerpts.any { it.libraryEpoch != epoch }) return@withContext false
        val snapshots = notes.readKnowledgeNotes(excerpts.map { NoteId(it.citation.noteId) }.toSet())
        val verified = excerpts.all { excerpt ->
            val citation = excerpt.citation
            val note = snapshots[NoteId(citation.noteId)] ?: return@all false
            val raw = note.document.text
            note.summary.version.value == citation.version && matches(raw, citation, citation.start, bodyStart(raw)) &&
                excerpt.text == excerptText(raw, citation.start, citation.end)
        }
        verified && notes.knowledgeEpoch == epoch
    }

    override suspend fun open(citation: LifeCitation): OpenLifeNote {
        val snapshot = when (val read = notes.read(NoteId(citation.noteId))) {
            is NoteResult.Success -> read.value
            NoteResult.NotFound -> return OpenLifeNote.MISSING
            else -> return OpenLifeNote.UNAVAILABLE
        }
        val raw = snapshot.document.text
        val version = snapshot.summary.version.value
        val offset = withContext(Dispatchers.Default) {
            val body = bodyStart(raw)
            if (version == citation.version && matches(raw, citation, citation.start, body)) citation.start
            else {
                // 只在段落及原偏移处尝试复核，重复片段交给当前版本的普通阅读入口。
                val starts = sequenceOf(citation.start, body) +
                    paragraphBreak.findAll(raw, body).map { it.range.last + 1 }
                starts.distinct().filter { matches(raw, citation, it, body) }.take(2).toList().singleOrNull()
            }
        }
        openNote(NoteDestination(citation.noteId, offset = offset, expectedVersion = if (offset == null) citation.version else version))
        return OpenLifeNote.OPENED
    }

    private fun matches(raw: String, citation: LifeCitation, start: Int, body: Int): Boolean {
        val length = citation.end.toLong() - citation.start
        return length in 1..500 && start in body..raw.length &&
            length <= raw.length - start && hash(raw.substring(start, start + length.toInt())) == citation.hash
    }

    private fun excerptText(raw: String, start: Int, end: Int): String {
        // 在完整行上识别嵌入与链接，再按原文偏移截取，防止截断后留下附件或链接地址。
        val lineStart = raw.lastIndexOf('\n', start - 1) + 1
        val lineEnd = raw.indexOf('\n', end).takeIf { it >= 0 } ?: raw.length
        val lineText = raw.substring(lineStart, lineEnd)
        val masked = lineText.toCharArray()
        omittedContent.findAll(lineText).forEach { match ->
            for (i in match.range) masked[i] = ' '
        }
        DocumentAnalyzer.analyze(lineText).links.forEach { link ->
            for (i in link.start.coerceAtLeast(0) until link.end.coerceAtMost(masked.size)) masked[i] = ' '
        }
        return String(masked, start - lineStart, end - start).replace(whitespace, " ").trim()
    }

    private fun bodyStart(raw: String): Int =
        DocumentAnalyzer.yaml(raw)?.last?.plus(1) ?: if (raw.startsWith('\uFEFF')) 1 else 0

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private companion object {
        val paragraphBreak = Regex("""\r?\n[ \t]*\r?\n|(?m:(?=^#{1,6}[ \t]))""")
        val whitespace = Regex("""\s+""")
        val omittedContent = Regex(
            """(?i)!\[\[[^\]\r\n]*]]|!?\[[^\]\r\n]*]\((?:[^()\r\n]|\([^()\r\n]*\))*\)|!?\[[^\]\r\n]*]\[[^\]\r\n]*]|<[^>]*>|(?:https?|file|content)://[^\s<>]+""",
        )
    }
}
