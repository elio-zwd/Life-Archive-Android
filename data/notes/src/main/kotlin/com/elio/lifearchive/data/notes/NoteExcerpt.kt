package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.document.DocumentAnalyzer

private val excerptFences = Regex("(?m)^ {0,3}(`{3,}|~{3,})([^\\r\\n]*)").toPattern()
private val excerptInlineCode = Regex("(?<!`)(`+)(?!`)([^`]*?)\\1(?!`)").toPattern()
private val excerptBackticks = Regex("(?<!`)`+(?!`)").toPattern()
private val excerptIndented = Regex("(?m)^(?: {4}|\\t)[^\\r\\n]*").toPattern()
private val excerptWikiImage = Regex("!\\[\\[[^]\\r\\n]+]]")
private val excerptMarkdownImage = Regex("!\\[[^]\\r\\n]*]\\((?:[^()\\r\\n]|\\([^()\\r\\n]*\\))*\\)")
private val excerptWikiLink = Regex("\\[\\[([^]\\r\\n]+)]]")
private val excerptMarkdownLink = Regex("\\[([^]\\r\\n]+)]\\((?:[^()\\r\\n]|\\([^()\\r\\n]*\\))*\\)")
private val excerptHtml = Regex("<[^>]*>")
private val excerptQuote = Regex("(?m)^ {0,3}(?:>[ \\t]*)+")
private val excerptLinePrefix = Regex("(?m)^[ \\t]*(?:#{1,6}[ \\t]+|(?:[-+*]|\\d+[.)])[ \\t]+(?:\\[[ xX]](?:[ \\t]+|$))?)")
private val excerptFormatting = Regex("\\*\\*|__|~~|==|`|\\*")
private val excerptWhitespace = Regex("\\s+")

internal fun IndexedLibraryNote.excerpt(
    words: List<String> = emptyList(),
    focus: Int? = null,
): String {
    var bodyStart = contentStart
    val firstHeading = analysis.headings.firstOrNull()
    if (focus == null && firstHeading != null && firstHeading.start >= bodyStart && raw.substring(bodyStart, firstHeading.start).isBlank()) {
        bodyStart = firstHeading.end
    }
    while (bodyStart < raw.length) {
        val lineEnd = raw.indexOf('\n', bodyStart).let { if (it < 0) raw.length else it }
        if (raw.substring(bodyStart, lineEnd).isNotBlank()) break
        bodyStart = (lineEnd + 1).coerceAtMost(raw.length)
    }
    val hit = focus ?: words.firstNotNullOfOrNull { word -> raw.indexOf(word, bodyStart, ignoreCase = true).takeIf { it >= 0 } }
    var start = if (hit == null) bodyStart else (hit - 60).coerceAtLeast(bodyStart)
    var end = if (hit == null) (bodyStart + 320).coerceAtMost(raw.length) else (hit + 160).coerceAtMost(raw.length)
    // 子串边界不能拆开代理对，否则摘要中会出现损坏的字符。
    if (start > 0 && start < raw.length && raw[start].isLowSurrogate() && raw[start - 1].isHighSurrogate()) start--
    if (end > 0 && end < raw.length && raw[end].isLowSurrogate() && raw[end - 1].isHighSurrogate()) end++
    val (source, codeParts) = protectExcerptCode(raw, bodyStart, start, end, cached)
    var text = excerptWikiImage.replace(source, " ")
    text = excerptMarkdownImage.replace(text, " ")
    text = excerptWikiLink.replace(text) { it.groupValues[1].substringAfter('|', it.groupValues[1]) }
    text = excerptMarkdownLink.replace(text) { it.groupValues[1] }
    text = excerptHtml.replace(text, " ")
    text = excerptQuote.replace(text, "")
    text = excerptLinePrefix.replace(text, "")
    text = excerptFormatting.replace(text, "")
    codeParts.forEachIndexed { index, value -> text = text.replace("\uE000${index}\uE001", value) }
    text = excerptWhitespace.replace(text, " ").trim()
    val limited = text.take(160)
    return if (limited.lastOrNull()?.isHighSurrogate() == true) limited.dropLast(1) else limited
}

private data class ExcerptSegment(val start: Int, val end: Int, val code: Boolean)

private fun CachedAnalysis.isHidden(raw: String, position: Int): Boolean {
    val ranges = hiddenRanges ?: run {
        // 仅在缩进或跨行代码存在歧义时解析一次；区间随既有分析缓存按版本失效。
        val masked = DocumentAnalyzer.masked(raw)
        val found = mutableListOf<IntRange>()
        var first = -1
        var last = -1
        raw.indices.forEach { index ->
            if (raw[index] != masked[index]) {
                if (first < 0) first = index
                last = index
            } else if (!raw[index].isWhitespace() && first >= 0) {
                found += first..last
                first = -1
            }
        }
        if (first >= 0) found += first..last
        found.also { hiddenRanges = it }
    }
    var low = 0
    var high = ranges.lastIndex
    while (low <= high) {
        val middle = (low + high) ushr 1
        val range = ranges[middle]
        when {
            position < range.first -> high = middle - 1
            position > range.last -> low = middle + 1
            else -> return true
        }
    }
    return false
}

private fun protectExcerptCode(raw: String, bodyStart: Int, start: Int, end: Int, cached: CachedAnalysis): Pair<String, List<String>> {
    val segments = mutableListOf<ExcerptSegment>()
    fun overlaps(from: Int, to: Int) = segments.any { it.start < to && from < it.end }
    val fences = excerptFences.matcher(raw).region(bodyStart, end)
    var marker: String? = null
    var contentStart = 0
    while (fences.find()) {
        val found = requireNotNull(fences.group(1))
        val activeMarker = marker
        if (activeMarker == null) {
            marker = found
            val nextLine = raw.indexOf('\n', fences.end())
            contentStart = if (nextLine < 0 || nextLine >= end) end else nextLine + 1
            segments += ExcerptSegment(fences.start(), contentStart, false)
        } else if (found[0] == activeMarker[0] && found.length >= activeMarker.length && fences.group(2).orEmpty().isBlank()) {
            segments += ExcerptSegment(contentStart, fences.start(), true)
            segments += ExcerptSegment(fences.start(), fences.end(), false)
            marker = null
        }
    }
    if (marker != null) segments += ExcerptSegment(contentStart, end, true)

    val lineStart = (raw.lastIndexOf('\n', start - 1) + 1).coerceAtLeast(bodyStart)
    val indented = excerptIndented.matcher(raw).region(lineStart, end)
    while (indented.find()) {
        var firstContent = indented.start()
        while (firstContent < indented.end() && raw[firstContent].isWhitespace()) firstContent++
        if (firstContent < indented.end() && !overlaps(indented.start(), indented.end()) && cached.isHidden(raw, firstContent)) {
            segments += ExcerptSegment(indented.start(), indented.end(), true)
        }
    }

    // 行内代码可跨行；从当前段落起点而非摘要起点寻找包围标记。
    var paragraphStart = lineStart
    while (paragraphStart > bodyStart) {
        val previousEnd = paragraphStart - 1
        val previousStart = (raw.lastIndexOf('\n', previousEnd - 1) + 1).coerceAtLeast(bodyStart)
        if (raw.substring(previousStart, previousEnd).isBlank()) break
        paragraphStart = previousStart
    }
    val fixedSegments = segments.size
    val inline = excerptInlineCode.matcher(raw).region(paragraphStart, end)
    while (inline.find()) {
        if (overlaps(inline.start(), inline.end())) continue
        if (raw.substring(inline.start(2), inline.end(2)).contains('\n') && !cached.isHidden(raw, inline.start())) continue
        segments += ExcerptSegment(inline.start(), inline.start(2), false)
        segments += ExcerptSegment(inline.start(2), inline.end(2), true)
        segments += ExcerptSegment(inline.end(2), inline.end(), false)
    }

    // 摘要窗口可能截断行内代码，或代码内部含更短的反引号串。
    val backticks = excerptBackticks.matcher(raw).region(paragraphStart, end)
    var needsFallback = false
    while (backticks.find()) if (!overlaps(backticks.start(), backticks.end())) { needsFallback = true; break }
    if (needsFallback) {
        while (segments.size > fixedSegments) segments.removeAt(segments.lastIndex)
        backticks.reset().region(paragraphStart, end)
        var opening = -1
        var openingEnd = -1
        while (backticks.find()) {
            if (overlaps(backticks.start(), backticks.end()) || !cached.isHidden(raw, backticks.start())) continue
            if (opening < 0) {
                opening = backticks.start()
                openingEnd = backticks.end()
            } else if (backticks.end() - backticks.start() == openingEnd - opening) {
                segments += ExcerptSegment(opening, openingEnd, false)
                segments += ExcerptSegment(openingEnd, backticks.start(), true)
                segments += ExcerptSegment(backticks.start(), backticks.end(), false)
                opening = -1
            }
        }
        if (opening >= 0) {
            segments += ExcerptSegment(opening, openingEnd, false)
            segments += ExcerptSegment(openingEnd, end, true)
        }
    }

    val codeParts = mutableListOf<String>()
    val result = StringBuilder()
    var position = start
    segments.sortedBy { it.start }.forEach { segment ->
        val from = segment.start.coerceAtLeast(start)
        val to = segment.end.coerceAtMost(end)
        if (from >= to) return@forEach
        if (position < from) result.append(raw, position, from)
        if (segment.code) {
            val index = codeParts.size
            codeParts += raw.substring(from, to)
            result.append('\uE000').append(index).append('\uE001')
        }
        position = to
    }
    if (position < end) result.append(raw, position, end)
    return result.toString() to codeParts
}
