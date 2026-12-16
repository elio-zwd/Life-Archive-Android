package com.elio.lifearchive.data.notes

import com.elio.lifearchive.core.document.DocumentAnalyzer
import com.elio.lifearchive.core.document.LibraryPath
import com.elio.lifearchive.core.document.LinkSyntax

internal fun validateNamespace(files: List<String>, folders: List<String>) {
    val checked = mutableListOf<String>()
    files.forEach { require(LibraryPath.isValid(it) && !LibraryPath.conflicts(it, checked)) { "资料路径存在大小写或文件/目录冲突：$it" }; checked += it }
    folders.distinct().forEach { folder ->
        val marker = "$folder/.folder"
        require(LibraryPath.isValid(folder) && !LibraryPath.conflicts(marker, checked)) { "笔记本路径冲突：$folder" }
        checked += marker
    }
}

internal fun resolvePath(from: String, target: String, paths: List<String>, syntax: LinkSyntax = LinkSyntax.WIKI): List<String> {
    val path = DocumentAnalyzer.decode(target.substringBefore('#')).removePrefix("/")
    if (path.isEmpty()) return listOf(from)
    if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(path)) return emptyList()
    val parent = from.substringBeforeLast('/', "")
    val relative = DocumentAnalyzer.normalizedPath(if (parent.isEmpty()) path else "$parent/$path")
    val absolute = DocumentAnalyzer.normalizedPath(path)
    val candidates = when {
        target.startsWith('/') -> listOf(absolute)
        syntax != LinkSyntax.WIKI || path.startsWith("./") || path.startsWith("../") -> listOf(relative)
        '/' !in path -> return paths.filter { it.substringAfterLast('/').let { name -> name.equals(path, true) || name.removeSuffix(".md").equals(path, true) } }
        else -> listOf(absolute, relative)
    }
    for (candidate in candidates.filterNotNull().distinct()) {
        val matches = paths.filter { it.equals(candidate, true) || (!candidate.endsWith(".md", true) && it.equals("$candidate.md", true)) }
        if (matches.isNotEmpty()) return matches
    }
    return emptyList()
}

internal fun rewrite(source: String, from: String, newFrom: String, paths: List<String>, mapping: Map<String, String>): String {
    var result = source
    DocumentAnalyzer.analyze(source).links.asReversed().forEach { link ->
        val found = resolvePath(from, link.target, paths, link.syntax)
        require(found.size <= 1 || found.none { it in mapping }) { "存在歧义引用：${link.target}，请先明确路径" }
        if (found.size != 1) return@forEach
        val oldTarget = found.single()
        val newTarget = mapping[oldTarget] ?: oldTarget
        if (oldTarget == newTarget && from == newFrom) return@forEach
        val newPaths = paths.map { mapping[it] ?: it }
        if (oldTarget == newTarget && resolvePath(newFrom, link.target, newPaths, link.syntax) == listOf(newTarget)) return@forEach
        val original = source.substring(link.start, link.end)
        val fragment = (if ('#' in original) original.substringAfter('#') else link.target.substringAfter('#', "")).let { if (it.isEmpty()) "" else "#$it" }
        val originalPath = link.target.substringBefore('#')
        if (originalPath.isEmpty()) return@forEach
        if (link.mermaidNode != null) {
            val nodeTarget = if (originalPath.endsWith(".md", true)) newTarget else newTarget.removeSuffix(".md")
            val label = "\"" + (nodeTarget + fragment).replace("\"", "#quot;") + "\""
            result = result.replaceRange(link.start, link.end, if (link.implicitNode) "${link.mermaidNode}[$label]" else label)
            return@forEach
        }
        var destination = if (originalPath.startsWith('/')) "/$newTarget" else if (link.wiki && !originalPath.startsWith("./") && !originalPath.startsWith("../")) newTarget else {
            val parent = java.nio.file.Paths.get(newFrom).parent ?: java.nio.file.Paths.get("")
            parent.relativize(java.nio.file.Paths.get(newTarget)).toString().replace('\\', '/')
        }
        if (link.wiki && !DocumentAnalyzer.decode(originalPath).endsWith(".md", true)) destination = destination.removeSuffix(".md")
        if (DocumentAnalyzer.decode(originalPath) == destination) return@forEach
        if (!link.wiki) destination = DocumentAnalyzer.encode(destination)
        result = result.replaceRange(link.start, link.end, destination + fragment)
    }
    return result
}
