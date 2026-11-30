package com.elio.lifearchive

import com.elio.jianyu.domain.*
import com.elio.lifearchive.core.markdown.MarkdownSelection
import com.elio.lifearchive.domain.notes.NoteId
import kotlinx.coroutines.CancellationException

/** 仅在一次资料操作需要时取得 Life；不可用只结束本次操作，不影响见域会话。 */
internal class LazyLifeKnowledge(
    private val life: LifeRuntimeAccess,
    private val openNote: (NoteDestination) -> Unit,
) : LifeKnowledge {
    private suspend fun <T> use(unavailable: T, operation: suspend (LifeKnowledgeAdapter) -> T): T = try {
        val runtime = life.openForKnowledge()
        if (runtime == null || runtime.backup.isRestoring || runtime.backup.needsRecovery) unavailable
        else operation(LifeKnowledgeAdapter(runtime.library, runtime.notes, openNote))
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { unavailable }

    override suspend fun search(query: LifeKnowledgeQuery): LifeKnowledgeResult =
        use(LifeKnowledgeResult.Unavailable) { it.search(query) }
    override suspend fun suggest(question: String, selected: List<LifeExcerpt>): LifeSuggestions =
        use(LifeSuggestions.Unavailable) { it.suggest(question, selected) }
    override suspend fun readReference(reference: LifeReadingReference): LifeExcerpt? = use(null) { it.readReference(reference) }
    override suspend fun noteOptions(): LifeNoteOptions? = use(null) { it.noteOptions() }
    override suspend fun saveNote(draft: LifeNoteDraft, expectedEpoch: Long): SaveLifeNote =
        use(SaveLifeNote.Failed("Life 笔记暂时不可用，请稍后重试")) { it.saveNote(draft, expectedEpoch) }
    override fun openSavedNote(noteId: String) = openNote(NoteDestination(noteId))
    override suspend fun open(hit: LifeKnowledgeHit): OpenLifeNote = use(OpenLifeNote.UNAVAILABLE) { it.open(hit) }
    override suspend fun excerpt(hit: LifeKnowledgeHit): LifeExcerpt? = use(null) { it.excerpt(hit) }
    override suspend fun validate(excerpts: List<LifeExcerpt>): Boolean =
        if (excerpts.isEmpty()) true else use(false) { it.validate(excerpts) }
    override suspend fun open(citation: LifeCitation): OpenLifeNote = use(OpenLifeNote.UNAVAILABLE) { it.open(citation) }

    suspend fun prepareReading(noteId: NoteId, digest: String, selection: MarkdownSelection?): LifeReadingReference? =
        use(null) { it.prepareReading(noteId, digest, selection) }
}
