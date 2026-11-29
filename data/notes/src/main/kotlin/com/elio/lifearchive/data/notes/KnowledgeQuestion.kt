package com.elio.lifearchive.data.notes

import java.util.Locale

/** 从问题中取有限的连续词组。用于本地筛选，也保留正文里的原始字符偏移。 */
internal class KnowledgeQuestion(question: String) {
    private data class Phrase(val text: String, val anchor: String, val wholeWord: Boolean)

    data class Match(val offset: Int, val length: Int, val wholeText: Boolean)

    private val parts = question.take(240).split(questionFillers).asSequence()
        .flatMap { phraseParts.findAll(it).map { match -> match.value } }.toList()
    private val shortTerms = parts.filter { part -> !part[0].isAsciiWordChar() &&
        part.codePointCount(0, part.length) in 2..3 && part !in generalTerms }.toSet()

    private val phrases = parts.asSequence()
        .flatMap { part ->
            if (part[0].isAsciiWordChar()) {
                val word = part.lowercase(Locale.ROOT)
                if (word in englishFillers || word.none(Char::isLetter)) emptySequence()
                else sequenceOf(Phrase(word, word, wholeWord = true))
            } else {
                val chars = part.codePoints().toArray()
                (0..chars.size - 4).asSequence().map { start ->
                    Phrase(String(chars, start, minOf(20, chars.size - start)),
                        String(chars, start, 4), wholeWord = false)
                }
            }
        }.distinct().take(48).toList()

    fun isEmpty(): Boolean = phrases.isEmpty() && shortTerms.isEmpty()

    fun shortTitle(title: String): Boolean = title.trim() in shortTerms

    fun shortTag(tag: String): Boolean = tag.split('/').any { it in shortTerms }

    fun match(text: String, from: Int = 0, accepts: (Int, Int) -> Boolean = { _, _ -> true }): Match? {
        var best: Match? = null
        for (phrase in phrases) {
            if (phrase.text.length < (best?.length ?: 0)) continue
            var offset = text.indexOf(phrase.anchor, from, ignoreCase = phrase.wholeWord)
            while (offset >= 0) {
                var length = phrase.anchor.length
                if (phrase.wholeWord) {
                    if (text.getOrNull(offset - 1)?.isAsciiWordChar() == true ||
                        text.getOrNull(offset + length)?.isAsciiWordChar() == true
                    ) {
                        offset = text.indexOf(phrase.anchor, offset + 1, ignoreCase = true)
                        continue
                    }
                } else {
                    while (length < phrase.text.length && text.getOrNull(offset + length) == phrase.text[length]) length++
                    if (text[offset + length - 1].isHighSurrogate()) length--
                }
                if (accepts(offset, offset + length)) {
                    val previous = best
                    if (previous == null || length > previous.length ||
                        (length == previous.length && offset < previous.offset)
                    ) best = Match(offset, length, length == text.length)
                    if (length == phrase.text.length) break
                }
                offset = text.indexOf(phrase.anchor, offset + 1, ignoreCase = phrase.wholeWord)
            }
        }
        return best
    }

    private companion object {
        val questionFillers = Regex("可以告诉我|能告诉我|想了解一下|帮我查一下|我想知道|要带什么|要准备什么|需要什么|怎么办|怎么样|请问|请帮我|能不能|有没有|如何|怎么|怎样|是什么|在哪里|有哪些|有什么|为什么|什么时候|应该|一下")
        val phraseParts = Regex("\\p{sc=Han}{2,}|[A-Za-z0-9]{4,}")
        val generalTerms = setOf("这个", "那个", "这里", "哪里", "什么", "哪个", "多少", "时间", "安排", "记录", "资料", "笔记", "事情", "问题", "最近", "可以")
        val englishFillers = setOf("what", "when", "where", "which", "about", "please", "could", "would", "should", "find", "tell", "with", "from", "does", "have", "this", "that")

        fun Char.isAsciiWordChar(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'
    }
}
