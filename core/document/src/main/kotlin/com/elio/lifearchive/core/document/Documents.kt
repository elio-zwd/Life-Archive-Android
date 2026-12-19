package com.elio.lifearchive.core.document

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class LibraryPath(val value: String) {
    init { require(isValid(value)) { "非法库内路径" } }

    val collisionKey: String get() = value.lowercase(Locale.ROOT)

    companion object {
        const val MAX_COMPONENT_UTF8_BYTES = 255

        /** 历史路径仍按 isValid 读取；新写入另核对 Android 文件系统的字节上限。 */
        fun writeError(value: String): String? = when {
            !isValid(value) -> "需要跨平台合法的相对路径，单个名称最多 120 个字符，完整路径最多 240 个字符"
            value.split('/').any { part -> part.codePoints().anyMatch { it in 0xD800..0xDFFF } } -> "名称包含不完整的 Unicode 字符，请修改后重试"
            value.split('/').any { it.toByteArray(Charsets.UTF_8).size > MAX_COMPONENT_UTF8_BYTES } -> "单个文件或目录名不能超过 255 个 UTF-8 字节，请缩短名称"
            else -> null
        }

        /** 仅为新文件生成名称；扩展名及重名序号共同占用同一个文件名预算。 */
        fun fitMarkdownStem(name: String, folder: String?, suffix: String = ""): String {
            val prefix = folder?.takeIf { it.isNotEmpty() }?.let {
                require(writeError(it) == null) { writeError(it) ?: "非法笔记本路径" }
                "$it/"
            }.orEmpty()
            val charLimit = minOf(117, 240 - prefix.length - 3) - suffix.length
            val byteLimit = MAX_COMPONENT_UTF8_BYTES - (suffix + ".md").toByteArray(Charsets.UTF_8).size
            require(charLimit >= 1 && byteLimit >= 3) { "当前笔记本路径或重名后缀过长，无法创建笔记" }
            fun prefixOf(value: String): String {
                var end = 0
                var bytes = 0
                while (end < value.length) {
                    val point = value.codePointAt(end)
                    require(point !in 0xD800..0xDFFF) { "名称包含不完整的 Unicode 字符，请修改后重试" }
                    val units = Character.charCount(point)
                    val size = when { point <= 0x7f -> 1; point <= 0x7ff -> 2; point <= 0xffff -> 3; else -> 4 }
                    if (end + units > charLimit || bytes + size > byteLimit) break
                    end += units; bytes += size
                }
                return value.substring(0, end).trimEnd(' ', '.')
            }
            var base = prefixOf(name)
            if (!isValid(base + suffix + ".md")) base = prefixOf("笔记-$name")
            val result = base.ifBlank { "记" } + suffix
            require(writeError("$prefix$result.md") == null) { writeError("$prefix$result.md") ?: "非法笔记名" }
            return result
        }

        /** 同一目录的大小写拼写也保持一致，防止导出到 Windows 后合并目录。 */
        fun conflicts(candidate: String, existing: Collection<String>): Boolean {
            val parts = candidate.split('/')
            return existing.any { path ->
                val other = path.split('/')
                val common = minOf(parts.size, other.size)
                var conflict = false
                for (i in 0 until common) {
                    if (!parts[i].equals(other[i], ignoreCase = true)) break
                    if (parts[i] != other[i] || i == common - 1) { conflict = true; break }
                }
                conflict
            }
        }

        fun isValid(value: String): Boolean = value.isNotBlank() && value.length <= 240 &&
            !value.startsWith('/') && value.split('/').all { part ->
                part.isNotEmpty() && part != "." && part != ".." && part.length <= 120 &&
                    !part.endsWith(' ') && !part.endsWith('.') &&
                    part.none { it.code < 32 || it in "\\:*?\"<>|" } &&
                    !Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?$").matches(part)
            }
    }
}

@Serializable
@JvmInline
value class DocumentVersion(val value: String)

/** 原始文本包含原有 BOM 与换行，不通过渲染结果反向生成正文。 */
@Serializable
data class RawDocument(val text: String) {
    fun utf8(): ByteArray {
        val encoded = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
        return ByteArray(encoded.remaining()).also { encoded.get(it) }
    }

    companion object {
        fun fromUtf8(bytes: ByteArray): RawDocument = RawDocument(
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(),
        )
    }
}

@Serializable
data class DocumentLocation(val heading: String? = null, val block: String? = null, val offset: Int? = null)
