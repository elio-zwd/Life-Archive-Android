package com.elio.jianyu.domain

import com.elio.jianyu.network.AiModel
import kotlinx.serialization.Serializable

enum class LifeNoteKind { PERSONAL, VIDEO }

data class LifeKnowledgeQuery(
    val text: String = "",
    val topic: String? = null,
    val kind: LifeNoteKind? = null,
    val tag: String? = null,
)

data class LifeKnowledgeHit(
    val noteId: String,
    val version: String,
    val title: String,
    val path: String,
    val excerpt: String,
    val offset: Int?,
)

sealed interface LifeKnowledgeResult {
    data class Found(
        val hits: List<LifeKnowledgeHit>,
        val total: Int,
        val topics: List<String>,
        val tags: List<String>,
        val pendingIndex: Int,
    ) : LifeKnowledgeResult
    data object Unavailable : LifeKnowledgeResult
}

sealed interface LifeSuggestions {
    data class Found(val excerpts: List<LifeExcerpt>, val pendingIndex: Int) : LifeSuggestions
    data object Unavailable : LifeSuggestions
}

enum class OpenLifeNote { OPENED, MISSING, UNAVAILABLE }

/** 只随见域对话保存引用元数据，原片段在手机内按轮读取。 */
@Serializable
data class LifeCitation(
    val noteId: String,
    val version: String,
    val title: String,
    val start: Int,
    val end: Int,
    val hash: String,
)

data class LifeExcerpt(val citation: LifeCitation, val text: String, val libraryEpoch: Long, val plainText: Boolean = false)

data class LifeReadingReference(val citation: LifeCitation, val libraryEpoch: Long, val plainText: Boolean = false)

data class LifeNoteOptions(val libraryEpoch: Long, val topics: List<String>)

data class LifeNoteDraft(
    val noteId: String,
    val title: String,
    val fileName: String,
    val body: String,
    val topic: String? = null,
    val kind: LifeNoteKind = LifeNoteKind.PERSONAL,
)

sealed interface SaveLifeNote {
    data class Saved(val noteId: String) : SaveLifeNote
    data class Failed(val message: String) : SaveLifeNote
}

data class LifeDialogueTurn(val question: Message, val answer: Message, val citations: List<LifeCitation>)

data class LifeQuestion(
    val sessionId: Long,
    val characterId: String,
    val model: AiModel,
    val question: String,
    val excerpts: List<LifeExcerpt>,
) {
    fun withinBudget(): Boolean = excerpts.withinLifeQuestionBudget(question)
}

fun List<LifeExcerpt>.withinLifeQuestionBudget(question: String): Boolean =
    question.isNotBlank() && withinLifeExcerptBudget() &&
        question.length + sumOf { it.text.length + it.citation.title.length + 16 } <= 24_000

fun List<LifeExcerpt>.withinLifeExcerptBudget(): Boolean = size in 1..6 &&
    map { it.citation.noteId }.distinct().size <= 4 &&
    map { it.citation }.distinct().size == size &&
    all { it.text.isNotBlank() && it.text.length <= 500 } &&
    sumOf { it.text.length } <= 2400

/** Life 持有正文，见域通过此接口获取和复核本轮片段。 */
interface LifeKnowledge {
    suspend fun search(query: LifeKnowledgeQuery): LifeKnowledgeResult
    suspend fun suggest(question: String, selected: List<LifeExcerpt>): LifeSuggestions
    suspend fun readReference(reference: LifeReadingReference): LifeExcerpt?
    suspend fun noteOptions(): LifeNoteOptions?
    suspend fun saveNote(draft: LifeNoteDraft, expectedEpoch: Long): SaveLifeNote
    fun openSavedNote(noteId: String)
    suspend fun open(hit: LifeKnowledgeHit): OpenLifeNote
    suspend fun excerpt(hit: LifeKnowledgeHit): LifeExcerpt?
    suspend fun validate(excerpts: List<LifeExcerpt>): Boolean
    suspend fun open(citation: LifeCitation): OpenLifeNote
}
