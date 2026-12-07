package com.scheda.app.file

import java.io.File

/**
 * 分享选择的展开与命名（纯 JVM 逻辑，便于单测）。
 *
 * 首页的“分享”选中项里可能有文件夹，ShareUtil 只能读单个 .scheda 文件。
 * 这里把文件夹递归展开为图纸文件，并给出打包 ZIP 时的相对路径：
 * 选中文件夹时 ZIP 里保留文件夹层级，避免不同目录下的同名图纸互相覆盖。
 */
object ShareSelection {

    /** 把选中项展开为可分享的 .scheda 文件；文件夹递归，顺序稳定、按规范路径去重。 */
    fun expand(selected: List<File>): List<File> {
        val out = LinkedHashSet<File>()
        val visitedDirs = HashSet<String>()
        for (root in selected) {
            if (root.isDirectory) {
                collect(root, out, visitedDirs)
            } else if (root.isFile && !isIgnored(root)) {
                out.add(root.canonicalFile)
            }
        }
        return out.toList()
    }

    /** ZIP 内的相对路径基准：所有选中项父目录的最近公共祖先。 */
    fun commonBase(selected: List<File>): File {
        val parents = selected.mapNotNull { (if (it.isDirectory) it else it.parentFile)?.canonicalFile }
        if (parents.isEmpty()) return File(".")
        var base = parents.first()
        for (p in parents.drop(1)) {
            while (!isAncestorOrSelf(base, p)) {
                base = base.parentFile ?: return File(".")
            }
        }
        return base
    }

    /** 图纸在 ZIP 内的路径（正斜杠、无前导 ./）；异常时退化为文件名。 */
    fun entryName(base: File, file: File): String {
        val b = base.canonicalFile.path.trimEnd(File.separatorChar)
        val f = file.canonicalFile.path.trimEnd(File.separatorChar)
        val prefix = if (b.isEmpty() || b.endsWith(File.separator.toString())) b else b + File.separator
        val segments = if (f.startsWith(prefix)) {
            f.removePrefix(prefix).split(File.separatorChar).filter { it.isNotBlank() && it != "." && it != ".." }
        } else {
            listOf(file.name)
        }
        return segments.joinToString("/").ifEmpty { file.name }
    }

    /** .scheda → .dxf，保留中间目录层级（缓存里也存在对应子目录）。 */
    fun dxfEntryName(entry: String): String {
        val stem = if (entry.length > 7 && entry.takeLast(7).equals(".scheda", ignoreCase = true)) {
            entry.dropLast(7)
        } else {
            entry.substringBeforeLast('.', missingDelimiterValue = entry)
        }
        return "$stem.dxf"
    }

    /** 参考图片与 DXF 同目录（DXF 的 IMAGEDEF 用相对文件名引用）。 */
    fun imageEntryName(dxfEntry: String, imageFile: File): String {
        val parent = dxfEntry.substringBeforeLast('/', missingDelimiterValue = "")
        return if (parent.isEmpty()) imageFile.name else "$parent/${imageFile.name}"
    }

    private fun collect(dir: File, out: MutableSet<File>, visited: MutableSet<String>) {
        val canonical = dir.canonicalFile
        if (!visited.add(canonical.path)) return
        val children = canonical.listFiles()?.sortedBy { it.name.lowercase() } ?: return
        for (child in children) {
            if (isIgnored(child)) continue
            if (child.isDirectory) collect(child, out, visited)
            else if (child.name.endsWith(".scheda", ignoreCase = true)) out.add(child.canonicalFile)
        }
    }

    private fun isIgnored(f: File): Boolean =
        f.name.startsWith(".") || f.name == "blocks" || f.name.endsWith(".part")

    private fun isAncestorOrSelf(parent: File, child: File): Boolean {
        var cur: File? = child.canonicalFile
        while (cur != null) {
            if (cur == parent.canonicalFile) return true
            cur = cur.parentFile
        }
        return false
    }
}
