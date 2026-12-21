package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.NumberLabel
import com.scheda.app.model.UndoSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 打开快照磁盘校验/失效/孤儿清理 + 内存最近一张缓存的身份校验。 */
class OpenCacheStoreTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("scheda-opencache-test").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun sampleData(x: Float = 1f): DocumentData = DocumentData(
        primitives = listOf(
            DrawingPrimitive.LinePrimitive(
                startX = x, startY = 2f, endX = 30f, endY = 40f,
                color = Color.Red, strokeWidth = 5f, layerId = 2
            )
        ),
        layers = listOf(Layer(0, "图层0"), Layer(2, "图层2", Color.Blue, true, false)),
        blockDefs = emptyList(),
        activeLayerId = 2,
        canvasOffsetX = 12f,
        canvasOffsetY = 34f,
        canvasScale = 1.5f,
        images = emptyList()
    )

    private fun snapshot(tag: Int): UndoSnapshot = UndoSnapshot(
        primitives = emptyList(),
        layers = emptyList(),
        blockDefs = emptyList(),
        canvasOffsetX = tag.toFloat(),
        canvasOffsetY = 0f,
        canvasScale = 1f,
        activeLayerId = tag,
        lastTextFontSize = 40f,
        lastNumberFontSize = 30f,
        numberLabel = NumberLabel()
    )

    private fun newSource(name: String = "big.scheda", body: String = "body-v1"): File {
        val dir = File(root, "drawings").apply { mkdirs() }
        return File(dir, name).apply { writeText(body, Charsets.UTF_8) }
    }

    private fun newStore(): OpenCacheStore {
        val dir = File(root, "opencache").apply { mkdirs() }
        return OpenCacheStore(dir)
    }

    @Test
    fun diskCacheRoundTripStaysInPrivateCacheDir() {
        val store = newStore()
        val source = newSource()
        val data = sampleData()
        assertTrue(store.writeDisk(source, data))
        val cache = store.cacheFileFor(source.absolutePath)
        assertTrue(cache.isFile)
        assertEquals(File(root, "opencache").canonicalPath, cache.parentFile!!.canonicalPath)
        assertTrue(cache.name.endsWith(".bin"))
        assertEquals(OpenCacheStore.cacheKey(source.absolutePath) + ".bin", cache.name)
        // 源目录里仍然只有 .scheda 一个文件
        assertEquals(listOf(source.name), source.parentFile!!.list()!!.toList())
        assertEquals(data, store.readDisk(source))
        assertNull(source.parentFile!!.list()!!.firstOrNull { it.endsWith(".bin") })
    }

    @Test
    fun diskCacheInvalidatesWhenMtimeOrSizeChanges() {
        val store = newStore()
        val source = newSource()
        val cache = store.cacheFileFor(source.absolutePath)

        assertTrue(store.writeDisk(source, sampleData()))
        assertTrue(store.readDisk(source) != null)
        val newMtime = source.lastModified() + 5_000L
        assertTrue(source.setLastModified(newMtime))
        assertNull(store.readDisk(source))
        // 2026-12-21：身份失配只作废本次读取，不立即删缓存（避免误删 cacheExecutor 刚发布的新缓存）
        assertTrue("身份失配的旧缓存不立即删除，交给清理/下次写入处理", cache.exists())
        store.cleanupOrphans()
        assertFalse("启动清理会删除身份失配的孤儿缓存", cache.exists())

        assertTrue(store.writeDisk(source, sampleData()))
        source.appendText("more-data")
        assertNull(store.readDisk(source))
        assertTrue(cache.exists())
        store.cleanupOrphans()
        assertFalse(cache.exists())
    }

    @Test
    fun diskCacheInvalidatesWhenSourceMissing() {
        val store = newStore()
        val source = newSource()
        val cache = store.cacheFileFor(source.absolutePath)
        assertTrue(store.writeDisk(source, sampleData()))
        assertTrue(source.delete())
        assertNull(store.readDisk(source))
        // 源文件不存在时同样不在 readDisk 内立即删磁盘缓存，交给启动清理
        assertTrue(cache.exists())
        store.cleanupOrphans()
        assertFalse(cache.exists())
    }

    @Test
    fun corruptedHeaderVersionCrcAndTruncationAllFallBack() {
        val store = newStore()
        val source = newSource()
        val cache = store.cacheFileFor(source.absolutePath)

        // header 版本号损坏
        assertTrue(store.writeDisk(source, sampleData()))
        val bytes = cache.readBytes()
        bytes[7] = (bytes[7].toInt() xor 0x55).toByte()
        cache.writeBytes(bytes)
        assertNull(store.readDisk(source))
        assertTrue(cache.exists())
        store.cleanupOrphans()
        assertFalse(cache.exists())

        // 载荷校验 CRC 损坏
        assertTrue(store.writeDisk(source, sampleData()))
        val payloadBytes = cache.readBytes()
        payloadBytes[payloadBytes.size - 1] = (payloadBytes[payloadBytes.size - 1].toInt() xor 0x01).toByte()
        cache.writeBytes(payloadBytes)
        assertNull(store.readDisk(source))
        assertTrue(cache.exists())

        // 截断文件
        assertTrue(store.writeDisk(source, sampleData()))
        val truncated = cache.readBytes()
        cache.writeBytes(truncated.copyOf(truncated.size - 5))
        assertNull(store.readDisk(source))
        assertTrue(cache.exists())

        // 把源 A 的缓存文件错放到源 B 的按路径 hash 名下：源身份路径不符 → 作废
        assertTrue(store.writeDisk(source, sampleData()))
        val other = newSource("other.scheda")
        val otherCache = store.cacheFileFor(other.absolutePath)
        otherCache.writeBytes(cache.readBytes())
        assertNull(store.readDisk(other))
        assertTrue(otherCache.exists())
        store.cleanupOrphans()
        assertFalse(otherCache.exists())
    }

    @Test
    fun cleanupRemovesOrphansMovedSourcesCorruptFilesAndParts() {
        val store = newStore()
        val sourceA = newSource("a.scheda")
        val sourceB = newSource("b.scheda")
        val sourceC = newSource("c.scheda")
        assertTrue(store.writeDisk(sourceA, sampleData()))
        assertTrue(store.writeDisk(sourceB, sampleData()))
        assertTrue(store.writeDisk(sourceC, sampleData()))
        val cacheA = store.cacheFileFor(sourceA.absolutePath)
        val cacheB = store.cacheFileFor(sourceB.absolutePath)
        val cacheC = store.cacheFileFor(sourceC.absolutePath)
        assertTrue(sourceA.delete())
        val movedB = File(sourceB.parentFile, "b-renamed.scheda")
        assertTrue(sourceB.renameTo(movedB))
        val junk = File(root, "opencache/junk.bin").apply { writeText("not a cache") }
        val part = File(root, "opencache/leftover.bin.part").apply { writeText("tmp") }
        part.setLastModified(System.currentTimeMillis() - 120_000L)
        val freshPart = File(root, "opencache/active.bin.part").apply { writeText("writing") }

        store.cleanupOrphans()

        assertFalse(cacheA.exists())
        assertFalse(cacheB.exists())
        assertTrue(cacheC.exists())
        assertFalse(junk.exists())
        assertFalse(part.exists())
        assertTrue("正在写的临时文件不应被启动清理误删", freshPart.exists())
        assertEquals(sampleData(), store.readDisk(sourceC))
    }

    @Test
    fun memoryCacheHitInvalidatesOnMtimeAndSizeChangeAndKeepsOnlyLatest() {
        val store = newStore()
        val sourceA = newSource("a.scheda")
        val sourceB = newSource("b.scheda")
        val identityA = FileIdentity.of(sourceA)!!
        store.putMemory(identityA, sampleData(1f), undoHistory = null, historyReady = false)
        val hit = store.readMemory(sourceA)
        assertNotNull(hit)
        assertEquals(sampleData(1f), hit!!.data)
        assertNull(hit.undoHistory)
        assertFalse(hit.historyReady)

        // mtime 变化 → 内存缓存失效
        assertTrue(sourceA.setLastModified(sourceA.lastModified() + 5_000L))
        assertNull(store.readMemory(sourceA))

        // 重新写入后 size 变化 → 失效
        store.putMemory(FileIdentity.of(sourceA)!!, sampleData(1f), null, false)
        sourceA.appendText("size-change")
        assertNull(store.readMemory(sourceA))

        // 只保留最近一张
        val identityNow = FileIdentity.of(sourceA)!!
        val identityB = FileIdentity.of(sourceB)!!
        store.putMemory(identityNow, sampleData(2f), null, false)
        store.putMemory(identityB, sampleData(3f), null, false)
        assertNull(store.readMemory(sourceA))
        assertEquals(sampleData(3f), store.readMemory(sourceB)!!.data)
    }

    @Test
    fun memoryHistoryUpgradeAndOlderSaveDoesNotReplaceNewerDocument() {
        val store = newStore()
        val sourceA = newSource("a.scheda")
        val sourceB = newSource("b.scheda")
        val identityA = FileIdentity.of(sourceA)!!
        val identityB = FileIdentity.of(sourceB)!!

        store.putMemory(identityA, sampleData(1f), undoHistory = null, historyReady = false)
        val history = listOf(snapshot(1), snapshot(2))
        store.updateMemoryHistory(sourceA, history)
        val upgraded = store.readMemory(sourceA)!!
        assertTrue(upgraded.historyReady)
        assertEquals(history, upgraded.undoHistory)

        // 打开另一张后，上一张的旧保存完成不能把“最近一张”覆盖回去
        store.putMemory(identityB, sampleData(3f), undoHistory = emptyList(), historyReady = true)
        store.putMemoryForSave(identityA, sampleData(1f), emptyList(), true)
        val hitB = store.readMemory(sourceB)
        assertNotNull(hitB)
        assertEquals(sampleData(3f), hitB!!.data)
        assertNull(store.readMemory(sourceA))

        // 内存里没有别的图纸时，保存仍可写入最近一张
        store.invalidateAllMemory()
        store.putMemoryForSave(identityA, sampleData(4f), emptyList(), true)
        assertEquals(sampleData(4f), store.readMemory(sourceA)!!.data)
    }

    @Test
    fun invalidateForRemovesDirectoryCachesAndMemory() {
        val store = newStore()
        val root = newSource("root.scheda")
        val subDir = File(root.parentFile, "子目录").apply { mkdirs() }
        val child = newSource("子目录/child.scheda")
        assertTrue(store.writeDisk(root, sampleData()))
        assertTrue(store.writeDisk(child, sampleData()))
        store.putMemory(FileIdentity.of(child)!!, sampleData(), null, false)
        val rootCache = store.cacheFileFor(root.absolutePath)
        val childCache = store.cacheFileFor(child.absolutePath)

        // 模拟整个目录被删除/移动：先 invalidateFor，再删除目录
        store.invalidateFor(subDir)
        assertFalse(childCache.exists())
        assertNull(store.readMemory(child))
        subDir.deleteRecursively()
        assertTrue(rootCache.exists())
        store.invalidateForPath(root.absolutePath)
        assertFalse(rootCache.exists())
    }

    @Test
    fun readDiskIdentityMismatchDoesNotDeleteNewlyPublishedCache() {
        val store = newStore()
        val source = newSource()
        val cache = store.cacheFileFor(source.absolutePath)
        assertTrue(store.writeDisk(source, sampleData(1f)))
        assertEquals(sampleData(1f), store.readDisk(source))

        // 源文件被改写（新身份）而磁盘缓存还是旧身份：readDisk 返回 null 但不得立即删除 target
        assertTrue(source.setLastModified(source.lastModified() + 2_000L))
        assertNull(store.readDisk(source))
        assertTrue("身份失配时不能立即删缓存，避免误删 cacheExecutor 刚发布的新缓存", cache.exists())

        // cacheExecutor 随后发布新缓存：readDisk 应命中最新缓存，文件仍存在
        assertTrue(store.writeDisk(source, sampleData(9f)))
        assertEquals(sampleData(9f), store.readDisk(source))
        assertTrue(cache.exists())
    }
}
