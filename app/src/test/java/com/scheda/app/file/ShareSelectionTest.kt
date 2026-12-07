package com.scheda.app.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 文件夹分享的选择展开测试。
 * 历史 bug：选中文件夹后直接把目录交给 ShareUtil.readText()，必然读取失败。
 */
class ShareSelectionTest {

    private fun tempDir(): File = File(Files.createTempDirectory("share-selection").toString()).also {
        it.deleteOnExit()
    }

    private fun touch(parent: File, name: String): File =
        File(parent, name).apply { parent.mkdirs(); writeText("{}") }

    @Test
    fun folderExpandsRecursivelyAndSkipsHiddenAndTempFiles() {
        val root = tempDir()
        val folder = File(root, "项目A").apply { mkdirs() }
        val a = touch(folder, "a.scheda")
        val b = touch(File(folder, "子目录"), "b.scheda")
        touch(folder, "temp.scheda.part")
        touch(folder, "readme.txt")
        touch(File(root, "blocks"), "defs.scheda")
        touch(File(root, ".scheda_recycle"), "deleted.scheda")

        assertEquals(listOf(a.canonicalFile, b.canonicalFile), ShareSelection.expand(listOf(folder)))
    }

    @Test
    fun selectedFilesAreKeptAndDeduplicatedAgainstFolder() {
        val root = tempDir()
        val folder = File(root, "项目A").apply { mkdirs() }
        val a = touch(folder, "a.scheda")
        val other = touch(root, "other.scheda")

        val files = ShareSelection.expand(listOf(folder, a, other))
        assertEquals(2, files.size)
        assertTrue(files.contains(a.canonicalFile))
        assertTrue(files.contains(other.canonicalFile))
    }

    @Test
    fun zipPathsKeepFolderHierarchy() {
        val root = tempDir()
        val folder = File(root, "项目A").apply { mkdirs() }
        val a = touch(folder, "a.scheda")
        val b = touch(File(folder, "子目录"), "b.scheda")
        val other = touch(root, "other.scheda")

        val selected = listOf(folder, other)
        val base = ShareSelection.commonBase(selected)
        assertEquals(root.canonicalFile, base)
        assertEquals("项目A/a.scheda", ShareSelection.entryName(base, a))
        assertEquals("项目A/子目录/b.scheda", ShareSelection.entryName(base, b))
        assertEquals("other.scheda", ShareSelection.entryName(base, other))
    }

    @Test
    fun dxfAndImagesLandInSameZipDirectory() {
        val entry = "项目A/子目录/b.scheda"
        val dxf = ShareSelection.dxfEntryName(entry)
        assertEquals("项目A/子目录/b.dxf", dxf)
        assertEquals("项目A/子目录/image_42.jpg", ShareSelection.imageEntryName(dxf, File("image_42.jpg")))
        assertEquals("a.dxf", ShareSelection.dxfEntryName("a.scheda"))
    }

    @Test
    fun emptyFolderHasNothingToShare() {
        val root = tempDir()
        val empty = File(root, "空文件夹").apply { mkdirs() }
        assertTrue(ShareSelection.expand(listOf(empty)).isEmpty())
    }
}
