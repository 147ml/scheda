package com.scheda.app.update

import io.sigpipe.jbsdiff.Diff
import io.sigpipe.jbsdiff.Patch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 补丁容器解析 + 流式合成的 JVM 单测。
 *
 * 补丁体在测试里用 jbsdiff 现生成（与发布端同一引擎），因此不需要二进制夹具；
 * 流式合成结果与 jbsdiff 全内存路线逐字节对拍，任一路写错都会红。
 */
class UpdatePatchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val rnd = Random(20261119)

    /** 模拟旧 APK：300KB 随机字节 */
    private fun oldBytes(): ByteArray = ByteArray(300_000).also { rnd.nextBytes(it) }

    /** 模拟新 APK：大部分相同，中间插入 2KB、替换 5KB 的首字节——贴近真实改动的补丁形状 */
    private fun newBytes(old: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(old, 0, 100_000)
        out.write(ByteArray(2_000) { (it * 7).toByte() })
        out.write(old, 100_000, 150_000)
        val replaced = old.copyOfRange(250_000, 255_000).also { it[0] = (it[0].toInt() + 1).toByte() }
        out.write(replaced)
        out.write(old, 255_000, old.size - 255_000)
        return out.toByteArray()
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun patchOf(old: ByteArray, new: ByteArray): ByteArray =
        ByteArrayOutputStream().also { Diff.diff(old, new, it) }.toByteArray()

    private fun metaJson(
        fromSha: String,
        toSha: String,
        bodies: String = "",
    ): String = """
        {"package":"com.scheda.app","fromVersions":["3.7.2"],"fromSha256":["$fromSha"],
         "toVersion":"3.7.3","toSha256":"$toSha"${if (bodies.isEmpty()) "" else ",\"bodies\":[$bodies]"}}
    """.trimIndent()

    private fun zipOf(meta: String, vararg bodies: Pair<String, ByteArray>): File {
        val f = tmp.newFile("patch.schedaupd")
        ZipOutputStream(f.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("meta.json"))
            zip.write(meta.toByteArray())
            zip.closeEntry()
            for ((name, data) in bodies) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return f
    }

    /** 流式合成必须逐字节还原新包，且返回的 SHA-256 与目标一致 */
    @Test
    fun streamingApplyReproducesTarget() {
        val old = oldBytes()
        val new = newBytes(old)
        val patch = patchOf(old, new)

        val oldFile = tmp.newFile("old.apk").apply { writeBytes(old) }
        val outFile = File(tmp.root, "out/new.apk")

        val newSha = UpdatePatch.apply(oldFile, patch, outFile)

        assertArrayEquals(new, outFile.readBytes())
        assertEquals(sha(new), newSha)
    }

    /** 流式路线与 jbsdiff 全内存路线输出逐字节一致（客户端两套语义互证） */
    @Test
    fun streamingMatchesJbsdiffFullMemory() {
        val old = oldBytes()
        val new = newBytes(old)
        val patch = patchOf(old, new)

        val oldFile = tmp.newFile("old.apk").apply { writeBytes(old) }
        val outFile = File(tmp.root, "out/new.apk")
        UpdatePatch.apply(oldFile, patch, outFile)

        val fullMemory = ByteArrayOutputStream().also { Patch.patch(old, patch, it) }.toByteArray()
        assertArrayEquals(fullMemory, outFile.readBytes())
    }

    /** 容器解析：meta 字段、按 SHA 选补丁体、不匹配时返回 null */
    @Test
    fun containerSelectsBodyByCurrentSha() {
        val old = oldBytes()
        val new = newBytes(old)
        val patch = patchOf(old, new)
        val zip = zipOf(metaJson(sha(old), sha(new)), "body.bsdiff" to patch)

        val container = zip.inputStream().use { UpdatePatch.readContainer(it) }

        assertEquals("com.scheda.app", container.meta.pkg)
        assertEquals("3.7.3", container.meta.toVersion)
        assertEquals(sha(new), container.meta.toSha256)
        assertEquals(listOf("3.7.2"), container.sourceVersions)
        assertArrayEquals(patch, container.bodyFor(sha(old).uppercase()))
        assertNull(container.bodyFor("00".repeat(32)))
    }

    /** 综合补丁：bodies 精确命中优先于 legacy body.bsdiff，失败提示能列出可适用版本 */
    @Test
    fun multiBodyPrefersMatchingEntry() {
        val old = oldBytes()
        val new = newBytes(old)
        val patch = patchOf(old, new)
        val other = "11".repeat(32)
        val legacyFrom = "dd".repeat(32)
        val bodies = """{"fromVersion":"3.7.2","fromSha256":"${sha(old)}","entry":"body-3.7.2.bsdiff"}"""
        val zip = zipOf(
            metaJson(legacyFrom, sha(new), bodies),
            "body.bsdiff" to ByteArray(1),
            "body-3.7.2.bsdiff" to patch,
        )

        val container = zip.inputStream().use { UpdatePatch.readContainer(it) }

        assertEquals(listOf("3.7.2"), container.sourceVersions)
        assertArrayEquals(patch, container.bodyFor(sha(old)))
        assertNull(container.bodyFor(other)) // 两个入口都不匹配 → 视为版本不适用
    }

    /** 缺补丁体 / 坏补丁体一律抛 PatchException 或失败，不允许静默产出半成品 */
    @Test
    fun brokenContainerIsRejected() {
        val zip = zipOf(metaJson("aa".repeat(32), "bb".repeat(32)))
        var failed = false
        try {
            zip.inputStream().use { UpdatePatch.readContainer(it) }
        } catch (e: PatchException) {
            failed = true
        }
        assertTrue(failed)

        val oldFile = tmp.newFile("old.apk").apply { writeBytes(oldBytes()) }
        var applyFailed = false
        try {
            UpdatePatch.apply(oldFile, ByteArray(64), File(tmp.root, "out/bad.apk"))
        } catch (e: Exception) {
            applyFailed = true
        }
        assertTrue(applyFailed)
    }
}
