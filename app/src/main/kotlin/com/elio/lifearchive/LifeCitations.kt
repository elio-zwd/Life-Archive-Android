package com.elio.lifearchive

import com.elio.jianyu.domain.LifeCitation
import com.elio.jianyu.domain.LifeExcerpt
import com.elio.jianyu.domain.LifeReadingReference
import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.markdown.MarkdownSelection
import com.elio.lifearchive.domain.notes.NoteSnapshot
import java.security.MessageDigest

/** 只处理已读取的快照。发送时严格校验版本，阅读跳转才允许尝试重新定位。 */
internal object LifeCitations {
    fun fromReading(snapshot: NoteSnapshot, selection: MarkdownSelection?, epoch: Long): LifeReadingReference? {
        val raw = snapshot.document.text
        val analysis = DocumentAnalyzer.analyze(raw)
        val title = analysis.title ?: analysis.headings.firstOrNull()?.name ?: snapshot.summary.path.value.substringAfterLast('/').dropLast(3)
        val excerpt = if (selection == null) paragraphExcerpt(snapshot, title, offset = null, preferBody = true, epoch = epoch)
        else {
            val range = selectionRange(raw, selection) ?: return null
            buildExcerpt(snapshot, title, range.first, range.last + 1, epoch, plainText = true)
        }
        return excerpt?.let { LifeReadingReference(it.citation, epoch, it.plainText) }
    }

    fun matchesVersion(snapshot: NoteSnapshot, citation: LifeCitation): Boolean {
        val raw = snapshot.document.text
        return snapshot.summary.version.value == citation.version && matches(raw, citation, citation.start, bodyStart(raw))
    }

    fun excerptText(snapshot: NoteSnapshot, citation: LifeCitation, plainText: Boolean): String =
        excerptText(snapshot.document.text, citation.start, citation.end, plainText)

    fun readingOffset(snapshot: NoteSnapshot, citation: LifeCitation): Int? {
        val raw = snapshot.document.text
        val version = snapshot.summary.version.value
        val body = bodyStart(raw)
        return if (version == citation.version && matches(raw, citation, citation.start, body)) citation.start
        else {
            // 只在段落及原偏移处尝试复核，重复片段交给当前版本的普通阅读入口。
            val starts = sequenceOf(citation.start, body) +
                paragraphBreak.findAll(raw, body).map { it.range.last + 1 }
            starts.distinct().filter { matches(raw, citation, it, body) }.take(2).toList().singleOrNull()
        }
    }

    fun paragraphExcerpt(snapshot: NoteSnapshot, title: String, offset: Int?, preferBody: Boolean, epoch: Long): LifeExcerpt? {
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

    private fun buildExcerpt(snapshot: NoteSnapshot, title: String, start: Int, end: Int, epoch: Long, plainText: Boolean = false): LifeExcerpt? {
        if (end - start !in 1..500) return null
        val raw = snapshot.document.text
        val label = title.replace(whitespace, " ").trim().take(120).trimEnd { it.isHighSurrogate() }.ifBlank { "Life 笔记" }
        val citation = LifeCitation(snapshot.summary.id.value, snapshot.summary.version.value, label, start, end, hash(raw.substring(start, end)))
        val bodyText = excerptText(raw, start, end, plainText)
        return if (bodyText.isBlank()) null else LifeExcerpt(citation, bodyText, epoch, plainText)
    }

    private fun selectionRange(raw: String, selection: MarkdownSelection): IntRange? {
        val start = selection.start
        val end = selection.end
        if (start !in bodyStart(raw) until raw.length || end !in start + 1..raw.length || selection.text.length !in 1..500) return null
        val source = maskedExcerpt(raw, start, end, plainText = true)
        val offsets = IntArray(source.length)
        fun normalized(value: String, map: IntArray? = null): String = buildString {
            value.forEachIndexed { index, char ->
                if (char == FORMAT_MARKER) return@forEachIndexed
                if (char.isWhitespace() && (isEmpty() || last() == ' ')) return@forEachIndexed
                map?.set(length, index)
                append(if (char.isWhitespace()) ' ' else char)
            }
        }.trimEnd()
        val key = normalized(selection.text)
        if (key.isEmpty()) return null
        val normalized = normalized(source, offsets)
        val at = normalized.indexOf(key)
        if (at < 0 || normalized.indexOf(key, at + 1) >= 0) return null
        return (start + offsets[at])..(start + offsets[at + key.lastIndex])
    }

    private fun String.indexOfFirstContent(from: Int): Int = (from..lastIndex).firstOrNull { !this[it].isWhitespace() } ?: from

    private fun matches(raw: String, citation: LifeCitation, start: Int, body: Int): Boolean {
        val length = citation.end.toLong() - citation.start
        return length in 1..500 && start in body..raw.length &&
            length <= raw.length - start && hash(raw.substring(start, start + length.toInt())) == citation.hash
    }

    private fun excerptText(raw: String, start: Int, end: Int, plainText: Boolean): String =
        maskedExcerpt(raw, start, end, plainText).replace(FORMAT_MARKER.toString(), "").replace(whitespace, " ").trim()

    private fun maskedExcerpt(raw: String, start: Int, end: Int, plainText: Boolean): String {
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
        if ("<!--" in raw || "%%" in raw) hiddenComments.findAll(raw).takeWhile { it.range.first < lineEnd }.forEach { match ->
            for (index in maxOf(lineStart, match.range.first)..minOf(lineEnd - 1, match.range.last)) masked[index - lineStart] = ' '
        }
        if (plainText) inlineFormatting.findAll(lineText).forEach { match ->
            val opener = requireNotNull(match.groups[1]).range
            val closer = match.range.last - opener.count() + 1..match.range.last
            for (index in opener + closer) if (masked[index] != ' ') masked[index] = FORMAT_MARKER
        }
        return String(masked, start - lineStart, end - start)
    }

    private fun bodyStart(raw: String): Int =
        DocumentAnalyzer.yaml(raw)?.last?.plus(1) ?: if (raw.startsWith('\uFEFF')) 1 else 0

    private fun hash(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private const val FORMAT_MARKER = '\u0000'
    private val paragraphBreak = Regex("""\r?\n[ \t]*\r?\n|(?m:(?=^#{1,6}[ \t]))""")
    private val whitespace = Regex("""\s+""")
    private val hiddenComments = Regex("""(?s)<!--.*?-->|%%.*?%%""")
    private val inlineFormatting = Regex("""(?<!\\)(\*\*|__|~~|`+|\*|_)(?=\S).+?(?<=\S)\1""")
    private val omittedContent = Regex(
        """(?i)!\[\[[^\]\r\n]*]]|!?\[[^\]\r\n]*]\((?:[^()\r\n]|\([^()\r\n]*\))*\)|!?\[[^\]\r\n]*]\[[^\]\r\n]*]|<[^>]*>|(?:https?|file|content)://[^\s<>]+""",
    )
}
