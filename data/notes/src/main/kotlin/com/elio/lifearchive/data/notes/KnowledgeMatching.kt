package com.elio.lifearchive.data.notes

import com.elio.lifearchive.domain.notes.*

internal data class KnowledgeMatch(
    val indexed: IndexedLibraryNote,
    val title: String,
    val score: Int,
    val offset: Int?,
    val exactShortTerm: Boolean = false,
)

private fun IndexedLibraryNote.fileName() = record.path.substringAfterLast('/').dropLast(3)
private fun IndexedLibraryNote.displayTitle(fileName: String) = analysis.title?.takeIf { it.isNotBlank() }
    ?: analysis.headings.firstOrNull()?.name?.takeIf { it.isNotBlank() }
    ?: fileName

internal fun IndexedLibraryNote.knowledgeMatch(words: List<String>): KnowledgeMatch? {
    val fileName = fileName()
    val title = displayTitle(fileName)
    val path = record.path
    val bodyStart = contentStart
    var score = 0
    var firstBodyMatch: Int? = null
    for (word in words) {
        val hasCase = word.any { it.isLowerCase() || it.isUpperCase() || it.isTitleCase() }
        var offset = raw.indexOf(word, bodyStart, ignoreCase = hasCase)
        while (offset >= 0 && analysis.links.any { it.start < offset + word.length && offset < it.end }) {
            offset = raw.indexOf(word, offset + word.length, ignoreCase = hasCase)
        }
        if (offset >= 0 && (firstBodyMatch == null || offset < firstBodyMatch)) firstBodyMatch = offset
        score += when {
            title.equals(word, ignoreCase = true) -> 12
            fileName.equals(word, ignoreCase = true) -> 10
            title.contains(word, ignoreCase = true) -> 8
            analysis.tags.any { it.contains(word, ignoreCase = true) } -> 6
            path.contains(word, ignoreCase = true) -> 4
            offset >= 0 -> 2
            else -> return null
        }
    }
    return KnowledgeMatch(this, title, score, firstBodyMatch)
}

internal fun IndexedLibraryNote.questionMatch(question: KnowledgeQuestion): KnowledgeMatch? {
    val fileName = fileName()
    val title = displayTitle(fileName)
    val bodyStart = contentStart
    val body = question.match(raw, bodyStart) { start, end ->
        analysis.links.none { it.start < end && start < it.end } &&
            analysis.headings.none { it.start < end && start < it.end }
    }
    // 同样长的连续命中优先按标题、文件名、标签及正文排序。
    val heading = analysis.headings.mapNotNull { anchor ->
        question.match(anchor.name)?.let { (it.length * 10 + 5) to anchor.start }
    }.maxByOrNull { it.first }
    val score = maxOf(
        question.match(title)?.let { it.length * 10 + if (it.wholeText) 18 else 8 } ?: 0,
        question.match(fileName)?.let { it.length * 10 + if (it.wholeText) 16 else 6 } ?: 0,
        analysis.tags.maxOfOrNull { tag -> question.match(tag)?.let { it.length * 10 + 4 } ?: 0 } ?: 0,
        heading?.first ?: 0,
        body?.let { it.length * 10 } ?: 0,
    )
    if (score == 0) {
        // 两三个字只认完整标题或某一级标签，正文和路径中的短词不足以触发推荐。
        val shortScore = when {
            question.shortTitle(title) -> 32
            analysis.tags.any(question::shortTag) -> 26
            else -> return null
        }
        return KnowledgeMatch(this, title, shortScore, null, exactShortTerm = true)
    }
    val offset = if (body != null && body.length * 10 + 10 >= score) body.offset else heading?.second
    return KnowledgeMatch(this, title, score, offset)
}

internal fun List<KnowledgeMatch>.rankedCandidates(forQuestion: Boolean): List<KnowledgeMatch> {
    val hits = sortedWith(compareByDescending<KnowledgeMatch> { it.score }.thenBy { it.indexed.record.pathKey })
    if (!forQuestion) return hits
    val closeMatches = hits.takeWhile { hits.first().score - it.score <= 18 }
    // 多篇只命中同一短词时，要求更长的命中或标题、文件名佐证。
    return if (closeMatches.count { !it.exactShortTerm } > 5) {
        closeMatches.filter { it.exactShortTerm || it.score >= 48 }
    } else closeMatches
}
