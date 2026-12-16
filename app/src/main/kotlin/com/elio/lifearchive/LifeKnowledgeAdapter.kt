package com.elio.lifearchive

import com.elio.jianyu.domain.LifeKnowledge
import com.elio.jianyu.domain.LifeCitation
import com.elio.jianyu.domain.LifeExcerpt
import com.elio.jianyu.domain.LifeKnowledgeHit
import com.elio.jianyu.domain.LifeKnowledgeQuery
import com.elio.jianyu.domain.LifeKnowledgeResult
import com.elio.jianyu.domain.LifeNoteKind
import com.elio.jianyu.domain.LifeNoteDraft
import com.elio.jianyu.domain.LifeNoteOptions
import com.elio.jianyu.domain.LifeReadingReference
import com.elio.jianyu.domain.LifeSuggestions
import com.elio.jianyu.domain.OpenLifeNote
import com.elio.jianyu.domain.SaveLifeNote
import com.elio.jianyu.domain.withinLifeQuestionBudget
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.RawDocument
import com.elio.lifearchive.core.document.documentDigest
import com.elio.lifearchive.core.markdown.MarkdownSelection
import com.elio.lifearchive.domain.notes.KnowledgeHit
import com.elio.lifearchive.domain.notes.KnowledgeQuery
import com.elio.lifearchive.domain.notes.KnowledgeSearchMode
import com.elio.lifearchive.domain.notes.LibraryRepository
import com.elio.lifearchive.domain.notes.NoteId
import com.elio.lifearchive.domain.notes.NoteKind
import com.elio.lifearchive.domain.notes.NoteOrganization
import com.elio.lifearchive.domain.notes.NoteResult
import com.elio.lifearchive.domain.notes.NotesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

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

    override suspend fun noteOptions(): LifeNoteOptions? {
        val epoch = notes.knowledgeEpoch
        val topics = (library.availableTopics() as? NoteResult.Success)?.value ?: return null
        return LifeNoteOptions(epoch, topics).takeIf { notes.knowledgeEpoch == epoch }
    }

    override suspend fun saveNote(draft: LifeNoteDraft, expectedEpoch: Long): SaveLifeNote {
        val title = draft.title.trim()
        if (title.isEmpty() || title.any { it.isISOControl() } || draft.body.isBlank()) {
            return SaveLifeNote.Failed("请填写单行标题和正文")
        }
        val name = draft.fileName.trim()
        val file = if (name.endsWith(".md", ignoreCase = true)) name.dropLast(3) + ".md" else "$name.md"
        if ('/' in file || file == ".md" || !LibraryPath.isValid(file)) return SaveLifeNote.Failed("请输入合法的笔记文件名")
        val kind = when (draft.kind) {
            LifeNoteKind.PERSONAL -> NoteKind.PERSONAL
            LifeNoteKind.VIDEO -> NoteKind.VIDEO
        }
        val folder = NoteOrganization.folder(draft.topic, kind)
        val newline = if ("\r\n" in draft.body) "\r\n" else "\n"
        val document = RawDocument(listOf("---", "title: ${JsonPrimitive(title)}", "---", "", draft.body).joinToString(newline))
        return when (val result = notes.createManagedOnce(NoteId(draft.noteId), "$folder/$file", document, expectedEpoch)) {
            is NoteResult.Success -> SaveLifeNote.Saved(result.value.value)
            is NoteResult.Committed -> SaveLifeNote.Saved(result.value.value)
            NoteResult.PathConflict -> SaveLifeNote.Failed("已有同名笔记，请修改文件名后重试")
            NoteResult.NotFound -> SaveLifeNote.Failed("此前保存的笔记已移入回收站")
            is NoteResult.InvalidPath -> SaveLifeNote.Failed(result.reason)
            is NoteResult.StorageFailure -> SaveLifeNote.Failed(if (notes.knowledgeEpoch != expectedEpoch) {
                "Life 笔记库已恢复，请重新打开保存预览"
            } else "暂时无法保存 Life 笔记，可重试")
            else -> SaveLifeNote.Failed("暂时无法保存 Life 笔记，可重试")
        }
    }

    override fun openSavedNote(noteId: String) = openNote(NoteDestination(noteId))

    internal suspend fun prepareReading(noteId: NoteId, digest: String, selection: MarkdownSelection?): LifeReadingReference? =
        withContext(Dispatchers.Default) {
            val epoch = notes.knowledgeEpoch
            val snapshot = (notes.read(noteId) as? NoteResult.Success)?.value ?: return@withContext null
            val raw = snapshot.document.text
            if (documentDigest(raw) != digest || notes.knowledgeEpoch != epoch) return@withContext null
            LifeCitations.fromReading(snapshot, selection, epoch)
        }

    override suspend fun readReference(reference: LifeReadingReference): LifeExcerpt? = withContext(Dispatchers.Default) {
        val epoch = notes.knowledgeEpoch
        if (epoch != reference.libraryEpoch) return@withContext null
        val citation = reference.citation
        val snapshot = (notes.read(NoteId(citation.noteId)) as? NoteResult.Success)?.value ?: return@withContext null
        if (!LifeCitations.matchesVersion(snapshot, citation) || notes.knowledgeEpoch != epoch) {
            return@withContext null
        }
        LifeCitations.excerptText(snapshot, citation, reference.plainText).takeIf(String::isNotBlank)
            ?.let { LifeExcerpt(citation, it, epoch, reference.plainText) }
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
        LifeCitations.paragraphExcerpt(snapshot, hit.title, hit.offset, preferBody, epoch)
    }

    override suspend fun validate(excerpts: List<LifeExcerpt>): Boolean = withContext(Dispatchers.Default) {
        val epoch = notes.knowledgeEpoch
        if (excerpts.any { it.libraryEpoch != epoch }) return@withContext false
        val snapshots = notes.readKnowledgeNotes(excerpts.map { NoteId(it.citation.noteId) }.toSet())
        val verified = excerpts.all { excerpt ->
            val citation = excerpt.citation
            val note = snapshots[NoteId(citation.noteId)] ?: return@all false
            LifeCitations.matchesVersion(note, citation) &&
                excerpt.text == LifeCitations.excerptText(note, citation, excerpt.plainText)
        }
        verified && notes.knowledgeEpoch == epoch
    }

    override suspend fun open(citation: LifeCitation): OpenLifeNote {
        val snapshot = when (val read = notes.read(NoteId(citation.noteId))) {
            is NoteResult.Success -> read.value
            NoteResult.NotFound -> return OpenLifeNote.MISSING
            else -> return OpenLifeNote.UNAVAILABLE
        }
        val version = snapshot.summary.version.value
        val offset = withContext(Dispatchers.Default) { LifeCitations.readingOffset(snapshot, citation) }
        openNote(NoteDestination(citation.noteId, offset = offset, expectedVersion = if (offset == null) citation.version else version))
        return OpenLifeNote.OPENED
    }
}
