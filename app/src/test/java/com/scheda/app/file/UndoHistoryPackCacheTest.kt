package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import com.google.gson.Gson
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.NumberLabel
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.SerializableUndoHistory
import com.scheda.app.model.UndoHistoryMerge
import com.scheda.app.model.UndoSnapshot
import com.scheda.app.viewmodel.DrawingViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 撤销历史增量打包缓存测试（2026-12-21）。
 *
 * 核心契约：缓存增量打包的输出必须与无缓存全量重打包逐字段一致，且池中不留无人引用的废对象；
 * 未变快照（同一对象引用）复用上次 SerializableUndoSnapshotRef；缓存失效自动回退全量。
 */
class UndoHistoryPackCacheTest {

    private val gson = Gson()
    private val serializer: SchedaSerializer by lazy { makeSerializer() }

    /** 与 SavePipelineTest / FillRegionSerializationTest 相同：跳过构造函数，只调用纯内存转换方法。 */
    private fun makeSerializer(): SchedaSerializer {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val instance = allocate.invoke(theUnsafe, SchedaSerializer::class.java) as SchedaSerializer
        SchedaSerializer::class.java.getDeclaredField("gson")
            .apply { isAccessible = true }
            .set(instance, gson)
        return instance
    }

    private fun line(startX: Float, layerId: Int = 0) = DrawingPrimitive.LinePrimitive(
        startX = startX, startY = 2f, endX = 30f, endY = 40f,
        color = Color.Red, strokeWidth = 5f, layerId = layerId
    )

    private fun layer(id: Int, name: String = "图层$id") = Layer(id, name)

    private fun block(id: String, primitive: DrawingPrimitive = line(7f)) = BlockDef(
        id = id,
        name = "块$id",
        primitives = listOf(primitive),
        snapPoints = emptyList()
    )

    private fun image(id: String, data: String, centerX: Float = 0f) = ReferenceImage(
        id = id, data = data, centerX = centerX, centerY = 0f,
        width = 100f, height = 100f
    )

    private fun snapshot(
        primitives: List<DrawingPrimitive> = emptyList(),
        layers: List<Layer> = emptyList(),
        blockDefs: List<BlockDef> = emptyList(),
        images: List<ReferenceImage> = emptyList(),
        tag: Int = 0,
        selectedIndices: Set<Int> = emptySet(),
        selectionRotation: Float = 0f
    ): UndoSnapshot = UndoSnapshot(
        primitives = primitives,
        layers = layers,
        blockDefs = blockDefs,
        canvasOffsetX = tag * 1.5f,
        canvasOffsetY = tag * -2.5f,
        canvasScale = 1f + tag * 0.25f,
        activeLayerId = tag,
        lastTextFontSize = 40f + tag,
        lastNumberFontSize = 30f + tag,
        numberLabel = NumberLabel(),
        selectedIndices = selectedIndices,
        selectionRotation = selectionRotation,
        images = images
    )

    private fun capture(
        primitives: List<DrawingPrimitive> = emptyList(),
        layers: List<Layer> = listOf(layer(0)),
        blockDefs: List<BlockDef> = emptyList(),
        images: List<ReferenceImage> = emptyList()
    ): SaveCapture = SaveCapture.fromLive(
        primitives = primitives,
        layers = layers,
        blockDefs = blockDefs,
        images = images,
        undoHistory = emptyList(),
        name = "测试",
        activeLayerId = 0,
        canvasOffsetX = 0f,
        canvasOffsetY = 0f,
        canvasScale = 1f
    )

    private fun assertNoOrphans(h: SerializableUndoHistory, liveImageIds: Set<String> = emptySet()) {
        fun collect(used: MutableSet<Int>, refs: List<Int>, poolSize: Int, kind: String) {
            for (r in refs) {
                assertTrue("$kind 池下标越界: $r (size=$poolSize)", r in 0 until poolSize)
                used.add(r)
            }
        }
        fun assertDense(used: Set<Int>, poolSize: Int, kind: String) {
            assertEquals(
                "$kind 池中不应留有无人引用的废对象",
                (0 until poolSize).toSet(),
                used
            )
        }
        val primUsed = HashSet<Int>()
        val layerUsed = HashSet<Int>()
        val blockUsed = HashSet<Int>()
        val imageUsed = HashSet<Int>()
        for (s in h.snapshots) {
            collect(primUsed, s.primitiveRefs, h.primitivePool.size, "primitive")
            collect(layerUsed, s.layerRefs, h.layerPool.size, "layer")
            collect(blockUsed, s.blockDefRefs, h.blockDefPool.size, "blockDef")
            collect(imageUsed, s.imageRefs, h.imagePool.size, "image")
        }
        assertDense(primUsed, h.primitivePool.size, "primitive")
        assertDense(layerUsed, h.layerPool.size, "layer")
        assertDense(blockUsed, h.blockDefPool.size, "blockDef")
        assertDense(imageUsed, h.imagePool.size, "image")
        assertTrue("imagePool 条目必须只留元数据", h.imagePool.all { it.data.isEmpty() })
        val dataKeys = h.imageData?.keys ?: emptySet()
        assertTrue("imageData 不应包含文档现存图片的位图", dataKeys.none { it in liveImageIds })
        val poolIds = h.imagePool.map { it.id }.toSet()
        assertTrue("imageData 的 key 必须来自 imagePool", dataKeys.all { it in poolIds })
    }

    private fun assertMatchesFull(
        capture: SaveCapture,
        snapshots: List<UndoSnapshot>,
        actual: SerializableUndoHistory
    ): SerializableUndoHistory {
        val full = SaveDocumentBuilder.packUndoHistory(serializer, capture, snapshots)
        assertEquals("增量打包结果必须与全量重打包逐字段一致", full, actual)
        assertEquals("逐字段 JSON 也须一致", gson.toJson(full), gson.toJson(actual))
        assertNoOrphans(actual, capture.images.map { it.id }.toSet())
        return full
    }

    // ─── 用例：push / pop / redo / clear ───────────────────

    @Test
    fun `push 增量打包复用未变快照 ref 与旧池条目`() {
        val l0 = layer(0)
        val p1 = line(1f)
        val p2 = line(2f)
        val p3 = line(3f)
        val b1 = block("b1", line(9f))
        val liveImg = image("live", "LIVE-DATA", 1f)
        val goneImg = image("gone", "GONE-DATA", 2f)
        val s1 = snapshot(
            primitives = listOf(p1, p2),
            layers = listOf(l0),
            blockDefs = listOf(b1),
            images = listOf(liveImg, goneImg),
            tag = 1,
            selectedIndices = setOf(1),
            selectionRotation = 12f
        )
        val s2 = snapshot(
            primitives = listOf(p1, p2, p3),
            layers = listOf(l0),
            blockDefs = listOf(b1),
            images = listOf(goneImg, liveImg),
            tag = 2
        )
        val s3 = snapshot(primitives = listOf(p3, p1), layers = listOf(l0), tag = 3)
        val cap = capture(
            primitives = listOf(p1, p2, p3),
            layers = listOf(l0),
            blockDefs = listOf(b1),
            images = listOf(liveImg)
        )

        val cache = UndoHistoryPackCache()
        val first = cache.pack(serializer, cap, listOf(s1))
        assertMatchesFull(cap, listOf(s1), first)
        assertEquals(mapOf("gone" to "GONE-DATA"), first.imageData)
        assertNoOrphans(first, setOf("live"))

        val second = cache.pack(serializer, cap, listOf(s1, s2))
        assertMatchesFull(cap, listOf(s1, s2), second)
        assertSame("未变的 S1 直接复用上次 SerializableUndoSnapshotRef 实例", first.snapshots[0], second.snapshots[0])
        assertSame("旧图元池条目复用上次 serializable 实例", first.primitivePool[0], second.primitivePool[0])
        assertSame("旧图片池条目复用", first.imagePool[0], second.imagePool[0])
        assertSame("旧块定义池条目复用", first.blockDefPool[0], second.blockDefPool[0])
        assertEquals(mapOf("gone" to "GONE-DATA"), second.imageData)

        val secondPoolSizeBeforeThird = second.primitivePool.size
        val secondRefsBeforeThird = second.snapshots.size
        val third = cache.pack(serializer, cap, listOf(s1, s2, s3))
        assertMatchesFull(cap, listOf(s1, s2, s3), third)
        assertSame("S1 仍复用", second.snapshots[0], third.snapshots[0])
        assertSame("S2 仍复用", second.snapshots[1], third.snapshots[1])
        assertEquals("上上次返回的池列表不可被后续追加原地修改", secondPoolSizeBeforeThird, second.primitivePool.size)
        assertEquals("上上次返回的快照列表不可被后续追加原地修改", secondRefsBeforeThird, second.snapshots.size)
    }

    @Test
    fun `pop 裁剪池尾且不留无人引用废对象`() {
        val l0 = layer(0)
        val l1 = layer(1)
        val p1 = line(1f)
        val p2 = line(2f)
        val p3 = line(3f)
        val b1 = block("b1", line(11f))
        val b2 = block("b2", line(12f))
        val goneImg = image("gone", "GONE", 3f)
        val s1 = snapshot(primitives = listOf(p1), layers = listOf(l0), blockDefs = listOf(b1), tag = 1)
        val s2 = snapshot(primitives = listOf(p1, p2), layers = listOf(l0), blockDefs = listOf(b1), tag = 2)
        val s3 = snapshot(
            primitives = listOf(p1, p2, p3),
            layers = listOf(l0, l1),
            blockDefs = listOf(b1, b2),
            images = listOf(goneImg),
            tag = 3
        )
        val cap = capture(
            primitives = listOf(p1, p2, p3),
            layers = listOf(l0, l1),
            blockDefs = listOf(b1, b2)
        )

        val cache = UndoHistoryPackCache()
        val all = cache.pack(serializer, cap, listOf(s1, s2, s3))
        assertMatchesFull(cap, listOf(s1, s2, s3), all)
        assertEquals(3, all.primitivePool.size)
        assertEquals(2, all.layerPool.size)
        assertEquals(2, all.blockDefPool.size)
        assertEquals(1, all.imagePool.size)
        assertEquals(mapOf("gone" to "GONE"), all.imageData)

        val popped = cache.pack(serializer, cap, listOf(s1, s2))
        assertMatchesFull(cap, listOf(s1, s2), popped)
        assertSame("未变的前两条快照直接复用 ref", all.snapshots[0], popped.snapshots[0])
        assertSame("未变的前两条快照直接复用 ref", all.snapshots[1], popped.snapshots[1])
        assertEquals("被删快照独有的图元应从池中裁掉", 2, popped.primitivePool.size)
        assertEquals("被删快照独有的图层应从池中裁掉", 1, popped.layerPool.size)
        assertEquals("被删快照独有的块定义应从池中裁掉", 1, popped.blockDefPool.size)
        assertEquals("被删快照独有的图片应从池中裁掉", 0, popped.imagePool.size)
        assertNull("图片不再被任何快照引用时 imageData 必须清空", popped.imageData)
        assertNoOrphans(popped, emptySet())

        val poppedAgain = cache.pack(serializer, cap, listOf(s1))
        assertMatchesFull(cap, listOf(s1), poppedAgain)
        assertSame("只剩 S1 时继续复用 ref", popped.snapshots[0], poppedAgain.snapshots[0])
        assertEquals(1, poppedAgain.primitivePool.size)
        assertEquals(1, poppedAgain.blockDefPool.size)
        assertNoOrphans(poppedAgain, emptySet())

        // 重做恢复旧 s3：曾被裁掉的 p3/b2/layer1/goneImg 必须从身份表重新分配，不能引用已删除下标
        val redone = cache.pack(serializer, cap, listOf(s1, s2, s3))
        assertMatchesFull(cap, listOf(s1, s2, s3), redone)
        assertSame("追加 s2/s3 时前缀 s1 的 ref 复用", poppedAgain.snapshots[0], redone.snapshots[0])
        assertEquals(mapOf("gone" to "GONE"), redone.imageData)
        assertNoOrphans(redone, emptySet())
    }

    @Test
    fun `redo 在 undo 后追加新快照并复用前缀`() {
        val l0 = layer(0)
        val p1 = line(1f)
        val p2 = line(2f)
        val p3 = line(3f)
        val s1 = snapshot(primitives = listOf(p1), layers = listOf(l0), tag = 1)
        val s2 = snapshot(primitives = listOf(p1, p2), layers = listOf(l0), tag = 2)
        val sRedo = snapshot(primitives = listOf(p1, p2, p3), layers = listOf(l0), tag = 9)
        val cap = capture(primitives = listOf(p1, p2, p3), layers = listOf(l0))
        val cache = UndoHistoryPackCache()

        val initial = cache.pack(serializer, cap, listOf(s1, s2))
        assertMatchesFull(cap, listOf(s1, s2), initial)

        // undo：pop 掉最后一条
        val afterUndo = cache.pack(serializer, cap, listOf(s1))
        assertMatchesFull(cap, listOf(s1), afterUndo)
        assertSame(initial.snapshots[0], afterUndo.snapshots[0])
        assertNoOrphans(afterUndo)

        // redo：追加一条新的快照对象
        val afterRedo = cache.pack(serializer, cap, listOf(s1, sRedo))
        assertMatchesFull(cap, listOf(s1, sRedo), afterRedo)
        assertSame("redo 追加时前缀 s1 的 ref 复用", afterUndo.snapshots[0], afterRedo.snapshots[0])
        assertNoOrphans(afterRedo)

        // 再重做恢复原 s2：prefix + append，同样逐字段一致
        val restored = cache.pack(serializer, cap, listOf(s1, sRedo, s2))
        assertMatchesFull(cap, listOf(s1, sRedo, s2), restored)
        assertSame(afterRedo.snapshots[0], restored.snapshots[0])
        assertSame(afterRedo.snapshots[1], restored.snapshots[1])
        assertNoOrphans(restored)
    }

    @Test
    fun `clear 清空历史与缓存并可由全新历史重建`() {
        val l0 = layer(0)
        val p1 = line(1f)
        val p2 = line(2f)
        val s1 = snapshot(primitives = listOf(p1), layers = listOf(l0), tag = 1)
        val s2 = snapshot(primitives = listOf(p1, p2), layers = listOf(l0), tag = 2)
        val cap = capture(primitives = listOf(p1, p2), layers = listOf(l0))
        val cache = UndoHistoryPackCache()

        val before = cache.pack(serializer, cap, listOf(s1, s2))
        assertMatchesFull(cap, listOf(s1, s2), before)

        val cleared = cache.pack(serializer, cap, emptyList())
        assertEquals(SerializableUndoHistory(), cleared)
        assertNoOrphans(cleared)

        // 清空后再次压入同一 s1 必须走全新全量重打包，不能复用清空前缓存的 ref/池条目
        val rebuilt = cache.pack(serializer, cap, listOf(s1))
        assertMatchesFull(cap, listOf(s1), rebuilt)
        assertNotSame("clear 后不能复用旧 ref", before.snapshots[0], rebuilt.snapshots[0])
        assertNotSame("clear 后不能复用旧池条目", before.primitivePool[0], rebuilt.primitivePool[0])

        // buildDocument 的空历史路径也应重置缓存
        val doc = SaveDocumentBuilder.buildDocument(serializer, cap, emptyList(), cache)
        assertNull(doc.undoHistoryV2)
        val rebuiltAgain = cache.pack(serializer, cap, listOf(s1))
        assertMatchesFull(cap, listOf(s1), rebuiltAgain)
        assertNotSame("buildDocument(空历史) 后缓存应已失效", rebuilt.snapshots[0], rebuiltAgain.snapshots[0])
    }

    @Test
    fun `buildDocument 传入缓存时结果与无缓存一致`() {
        val l0 = layer(0)
        val p1 = line(1f)
        val p2 = line(2f)
        val s1 = snapshot(primitives = listOf(p1), layers = listOf(l0), tag = 1)
        val s2 = snapshot(primitives = listOf(p1, p2), layers = listOf(l0), tag = 2)
        val cap = capture(primitives = listOf(p1, p2), layers = listOf(l0))
        val cache = UndoHistoryPackCache()

        val cached1 = SaveDocumentBuilder.buildDocument(serializer, cap, listOf(s1), cache)
        val plain1 = SaveDocumentBuilder.buildDocument(serializer, cap, listOf(s1), null)
        assertEquals(plain1.undoHistoryV2, cached1.undoHistoryV2)
        assertNotNull(cached1.undoHistoryV2)

        val cached2 = SaveDocumentBuilder.buildDocument(serializer, cap, listOf(s1, s2), cache)
        val plain2 = SaveDocumentBuilder.buildDocument(serializer, cap, listOf(s1, s2), null)
        assertEquals(plain2.undoHistoryV2, cached2.undoHistoryV2)
        assertSame(cached1.undoHistoryV2!!.snapshots[0], cached2.undoHistoryV2!!.snapshots[0])

        val cachedEmpty = SaveDocumentBuilder.buildDocument(serializer, cap, emptyList(), cache)
        assertNull(cachedEmpty.undoHistoryV2)
    }

    // ─── 用例：restore/load 切文档、merge、上限截断 ─────────

    @Test
    fun `restore 或切换文档及顺序变化时自动回退且结果正确`() {
        val lA = layer(0, "A图层")
        val pA1 = line(1f)
        val pA2 = line(2f)
        val sA1 = snapshot(primitives = listOf(pA1), layers = listOf(lA), tag = 1)
        val sA2 = snapshot(primitives = listOf(pA1, pA2), layers = listOf(lA), tag = 2)
        val capA = capture(primitives = listOf(pA1, pA2), layers = listOf(lA))
        val cache = UndoHistoryPackCache()
        assertMatchesFull(capA, listOf(sA1, sA2), cache.pack(serializer, capA, listOf(sA1, sA2)))

        // 列表顺序对不上：同一批快照对象重排，输出仍须与全量逐字段一致
        val reordered = cache.pack(serializer, capA, listOf(sA2, sA1))
        assertMatchesFull(capA, listOf(sA2, sA1), reordered)
        assertNoOrphans(reordered)

        // 模拟重新打开/切到另一文档：反序列化得到全新快照对象与图元实例
        val lB = layer(0, "B图层")
        val pB1 = line(21f)
        val pB2 = line(22f)
        val bB = block("bB", line(23f))
        val imgB = image("imgB", "B-DATA", 4f)
        val sB1 = snapshot(primitives = listOf(pB1), layers = listOf(lB), blockDefs = listOf(bB), images = listOf(imgB), tag = 5)
        val sB2 = snapshot(primitives = listOf(pB2, pB1), layers = listOf(lB), tag = 6)
        val capB = capture(
            primitives = listOf(pB1, pB2),
            layers = listOf(lB),
            blockDefs = listOf(bB)
        )
        val docB1 = cache.pack(serializer, capB, listOf(sB1, sB2))
        assertMatchesFull(capB, listOf(sB1, sB2), docB1)
        assertEquals(mapOf("imgB" to "B-DATA"), docB1.imageData)
        assertNoOrphans(docB1, emptySet())

        // 回退全量后缓存已重建：继续追加应可复用新文档的 ref
        val sB3 = snapshot(primitives = listOf(pB1), layers = listOf(lB), tag = 7)
        val docB2 = cache.pack(serializer, capB, listOf(sB1, sB2, sB3))
        assertMatchesFull(capB, listOf(sB1, sB2, sB3), docB2)
        assertSame(docB1.snapshots[0], docB2.snapshots[0])
        assertSame(docB1.snapshots[1], docB2.snapshots[1])
        assertNoOrphans(docB2)

        // 切回 A 文档（全新实例、非旧缓存对象）：自动回退全量
        val pA1Fresh = line(1f)
        val pA2Fresh = line(2f)
        val sA1Fresh = snapshot(primitives = listOf(pA1Fresh), layers = listOf(layer(0, "A图层")), tag = 1)
        val sA2Fresh = snapshot(
            primitives = listOf(pA1Fresh, pA2Fresh),
            layers = listOf(layer(0, "A图层")),
            tag = 2
        )
        val capAFresh = capture(primitives = listOf(pA1Fresh, pA2Fresh), layers = listOf(layer(0, "A图层")))
        val docA = cache.pack(serializer, capAFresh, listOf(sA1Fresh, sA2Fresh))
        assertMatchesFull(capAFresh, listOf(sA1Fresh, sA2Fresh), docA)
        assertNoOrphans(docA)
    }

    @Test
    fun `merge 补读历史后打包与全量一致且无废对象`() {
        val l0 = layer(0)
        val p1 = line(1f)
        val p2 = line(2f)
        val s1 = snapshot(primitives = listOf(p1), layers = listOf(l0), tag = 1)
        val s2 = snapshot(primitives = listOf(p1, p2), layers = listOf(l0), tag = 2)
        val cap = capture(primitives = listOf(p1, p2), layers = listOf(l0))
        val cache = UndoHistoryPackCache()
        val before = cache.pack(serializer, cap, listOf(s1, s2))
        assertMatchesFull(cap, listOf(s1, s2), before)

        // 补读出来的旧历史：全新对象在前面，当前会话历史保留在后面
        val f1Prim = line(101f)
        val f2Prim = line(102f)
        val f1 = snapshot(primitives = listOf(f1Prim), layers = listOf(layer(1, "旧图层")), tag = 101)
        val f2 = snapshot(primitives = listOf(f1Prim, f2Prim), layers = listOf(layer(1, "旧图层")), tag = 102)
        val merged = UndoHistoryMerge.merge(
            listOf(f1, f2),
            listOf(s1, s2),
            DrawingViewModel.MAX_UNDO_HISTORY
        )
        assertEquals(4, merged.size)
        val afterMerge = cache.pack(serializer, cap, merged)
        assertMatchesFull(cap, merged, afterMerge)
        assertNoOrphans(afterMerge)

        // 合并后超过上限：旧历史前段被截掉，仅保留当前会话尾部 + 最近的新操作
        val max = DrawingViewModel.MAX_UNDO_HISTORY
        val fileHistory = (0 until max - 1).map { i ->
            snapshot(primitives = listOf(line(200f + i)), tag = 200 + i)
        }
        val current = listOf(
            snapshot(primitives = listOf(line(301f)), tag = 301),
            snapshot(primitives = listOf(line(302f)), tag = 302)
        )
        val mergedOverflow = UndoHistoryMerge.merge(fileHistory, current, max)
        assertEquals(max, mergedOverflow.size)
        val afterOverflow = cache.pack(serializer, cap, mergedOverflow)
        assertMatchesFull(cap, mergedOverflow, afterOverflow)
        assertNoOrphans(afterOverflow)
        assertEquals(
            "超上限 merge 后保留最新 max 条",
            mergedOverflow.map { it.activeLayerId },
            afterOverflow.snapshots.map { it.activeLayerId }
        )
    }

    @Test
    fun `超过上限截断时累计图元下标不变并复用对齐快照 ref`() {
        val max = DrawingViewModel.MAX_UNDO_HISTORY
        assertEquals(30, max)
        val l0 = layer(0)
        val prims = (0 until max + 5).map { line(it.toFloat() + 1f) }
        // 累计快照：后一条包含前一条的全部图元（同一对象引用、同顺序），截掉最旧一条时池顺序不变
        val snapshots = (0 until max + 5).map { i ->
            snapshot(primitives = prims.take(i + 1), layers = listOf(l0), tag = i + 1)
        }
        val cap = capture(primitives = prims, layers = listOf(l0))
        val cache = UndoHistoryPackCache()
        var previous: SerializableUndoHistory? = null
        var previousList: List<UndoSnapshot> = emptyList()

        for (count in 1..snapshots.size) {
            val list = snapshots.take(count).takeLast(max)
            val packed = cache.pack(serializer, cap, list)
            assertMatchesFull(cap, list, packed)
            assertEquals("历史最多保留 $max 条", minOf(count, max), packed.snapshots.size)
            if (previous != null && previousList.size == max && list.size == max && list[0] !== previousList[0]) {
                // 首次及后续超过上限：旧列表前段被截断，幸存快照仍对齐同一池下标 → 直接复用旧 ref
                for (j in 0 until max - 1) {
                    assertSame(
                        "超过上限截断后未移位快照应复用旧 ref",
                        previous.snapshots[j + 1],
                        packed.snapshots[j]
                    )
                }
            }
            previous = packed
            previousList = list
        }
    }

    @Test
    fun `超过上限截断淘汰唯一对象时池被压缩且结果与全量一致`() {
        val max = DrawingViewModel.MAX_UNDO_HISTORY
        val l0 = layer(0)
        val shared = line(0.5f)
        val uniques = (0 until max + 2).map { line(10f + it) }
        // 每条快照共享 shared，同时各自带一个只在本条出现的图元；截断最旧快照会真正淘汰对象
        val snapshots = uniques.mapIndexed { i, unique ->
            snapshot(primitives = listOf(shared, unique), layers = listOf(l0), tag = i + 1)
        }
        val cap = capture(primitives = listOf(shared), layers = listOf(l0))
        val cache = UndoHistoryPackCache()
        var lastPacked: SerializableUndoHistory? = null

        for (count in 1..snapshots.size) {
            val list = snapshots.take(count).takeLast(max)
            val packed = cache.pack(serializer, cap, list)
            assertMatchesFull(cap, list, packed)
            assertNoOrphans(packed)
            assertEquals("共享图元 + 最后 $max 条各自的唯一图元", 1 + minOf(count, max), packed.primitivePool.size)
            lastPacked = packed
        }
        val finalPacked = lastPacked ?: error("至少打包一次")
        assertEquals(1 + max, finalPacked.primitivePool.size)
        assertNoOrphans(finalPacked)
    }

    // ─── 用例：随机序列对拍（增量 vs 全量） ────────────────

    @Test
    fun `随机 push pop redo clear restore merge 序列始终与全量一致`() {
        val rnd = Random(20261221)
        val sharedPrims = (0 until 12).map { line(it.toFloat() + 1f) }
        val freshPrims = (0 until 16).map { line(100f + it) }
        val sharedLayers = listOf(layer(0, "L0"), layer(1, "L1"), layer(2, "L2"))
        val sharedBlocks = listOf(block("b0"), block("b1"), block("b2"))
        val liveImg = image("live", "LIVE", 1f)
        val goneA = image("gone", "GONE-A", 2f)
        val goneB = image("gone", "GONE-B", 3f)
        val goneC = image("gone2", "GONE-C", 4f)
        var liveImages: List<ReferenceImage> = listOf(liveImg)
        var newCounter = 1000

        fun pickPrims(): List<DrawingPrimitive> {
            val pool = ArrayList<DrawingPrimitive>()
            if (rnd.nextBoolean()) {
                val count = rnd.nextInt(0, 5)
                repeat(count) { pool.add(sharedPrims[rnd.nextInt(sharedPrims.size)]) }
            }
            if (rnd.nextInt(3) == 0) pool.add(freshPrims[rnd.nextInt(freshPrims.size)])
            if (rnd.nextInt(5) == 0) pool.add(line((newCounter++).toFloat()))
            if (pool.isNotEmpty() && rnd.nextInt(6) == 0) pool.add(pool[0]) // 同一对象重复
            return pool
        }

        fun randomSnapshot(useFreshObjects: Boolean): UndoSnapshot {
            val layers = ArrayList<Layer>()
            repeat(rnd.nextInt(0, 3)) { layers.add(sharedLayers[rnd.nextInt(sharedLayers.size)]) }
            val blocks = ArrayList<BlockDef>()
            repeat(rnd.nextInt(0, 3)) { blocks.add(sharedBlocks[rnd.nextInt(sharedBlocks.size)]) }
            val images = ArrayList<ReferenceImage>()
            repeat(rnd.nextInt(0, 3)) {
                images.add(
                    when (rnd.nextInt(4)) {
                        0 -> liveImg
                        1 -> goneA
                        2 -> goneB
                        else -> goneC
                    }
                )
            }
            val prims = if (useFreshObjects) {
                (0 until rnd.nextInt(0, 4)).map { line(500f + newCounter++ + it) }
            } else {
                pickPrims()
            }
            return snapshot(
                primitives = prims,
                layers = layers,
                blockDefs = blocks,
                images = images,
                tag = newCounter++,
                selectedIndices = if (rnd.nextBoolean()) setOf(rnd.nextInt(0, 3)) else emptySet(),
                selectionRotation = rnd.nextInt(0, 360).toFloat()
            )
        }

        var current: List<UndoSnapshot> = emptyList()
        val cache = UndoHistoryPackCache()
        val max = DrawingViewModel.MAX_UNDO_HISTORY

        repeat(160) { step ->
            when (rnd.nextInt(10)) {
                0, 1, 2 -> { // push
                    val next = current + randomSnapshot(false)
                    current = next.takeLast(max)
                }
                3 -> { // pop tail
                    if (current.isNotEmpty()) {
                        current = current.dropLast(rnd.nextInt(1, minOf(4, current.size) + 1))
                    }
                }
                4 -> { // redo / 替换尾部
                    val keep = if (current.isEmpty()) 0 else rnd.nextInt(1, current.size + 1)
                    current = current.take(keep) + randomSnapshot(false)
                }
                5 -> { // tail 替换为全新快照
                    if (current.isNotEmpty()) {
                        current = current.dropLast(1) + randomSnapshot(false)
                    }
                }
                6 -> { // clear
                    current = emptyList()
                }
                7 -> { // restore / load：全部换成全新快照对象与图元实例
                    current = (0 until rnd.nextInt(0, 8)).map { randomSnapshot(true) }
                }
                8 -> { // merge：文件旧历史（全新）放在前面，再截断
                    val fileHistory = (0 until rnd.nextInt(0, 8)).map { randomSnapshot(true) }
                    current = UndoHistoryMerge.merge(fileHistory, current, max)
                }
                else -> { // 重排已有快照 / 改动现存图片集合（影响 imageData）
                    if (rnd.nextInt(2) == 0 && current.size >= 2) {
                        val idx = rnd.nextInt(0, current.size - 1)
                        current = current.toMutableList().also {
                            val tmp = it[idx]
                            it[idx] = it[idx + 1]
                            it[idx + 1] = tmp
                        }
                    } else {
                        liveImages = when (rnd.nextInt(4)) {
                            0 -> emptyList()
                            1 -> listOf(liveImg)
                            2 -> listOf(liveImg, goneA)
                            else -> listOf(goneB)
                        }
                    }
                }
            }

            val cap = capture(
                primitives = sharedPrims + freshPrims,
                layers = sharedLayers,
                blockDefs = sharedBlocks,
                images = liveImages
            )
            val packed = cache.pack(serializer, cap, current)
            assertMatchesFull(cap, current, packed)
        }
    }

    // ─── 用例：线程约束 + 上限常量 / resolve 默认值 ──────────

    @Test
    fun `缓存只能在同一写盘线程访问`() {
        val l0 = layer(0)
        val p1 = line(1f)
        val p2 = line(2f)
        val s1 = snapshot(primitives = listOf(p1), layers = listOf(l0), tag = 1)
        val s2 = snapshot(primitives = listOf(p1, p2), layers = listOf(l0), tag = 2)
        val cap = capture(primitives = listOf(p1, p2), layers = listOf(l0))
        val cache = UndoHistoryPackCache()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val first = executor.submit(Callable { cache.pack(serializer, cap, listOf(s1)) })
                .get(5, TimeUnit.SECONDS)
            assertMatchesFull(cap, listOf(s1), first)

            try {
                cache.pack(serializer, cap, listOf(s1))
                fail("非 owner 线程访问缓存必须抛 IllegalStateException")
            } catch (e: IllegalStateException) {
                assertTrue(e.message!!.contains("写盘线程"))
            }
            try {
                cache.reset()
                fail("非 owner 线程 reset 缓存必须抛 IllegalStateException")
            } catch (e: IllegalStateException) {
                assertTrue(e.message!!.contains("写盘线程"))
            }

            val second = executor.submit(Callable { cache.pack(serializer, cap, listOf(s1, s2)) })
                .get(5, TimeUnit.SECONDS)
            assertMatchesFull(cap, listOf(s1, s2), second)
            assertSame(first.snapshots[0], second.snapshots[0])
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `撤销上限改为 30 且 resolve 默认上限跟随常量`() {
        assertEquals(30, DrawingViewModel.MAX_UNDO_HISTORY)
        val snapshots = (1..40).map { tag ->
            snapshot(primitives = listOf(line(tag.toFloat())), tag = tag)
        }
        val cap = SaveCapture.fromLive(
            primitives = emptyList(),
            layers = listOf(layer(0)),
            blockDefs = emptyList(),
            images = emptyList(),
            undoHistory = snapshots,
            name = "上限",
            activeLayerId = 0,
            canvasOffsetX = 0f,
            canvasOffsetY = 0f,
            canvasScale = 1f
        )
        val defaultResolved = SaveHistoryResolver.resolve(cap) as HistoryForSave.Ready
        assertEquals(DrawingViewModel.MAX_UNDO_HISTORY, defaultResolved.snapshots.size)
        assertEquals((11..40).toList(), defaultResolved.snapshots.map { it.activeLayerId })
        val explicit = SaveHistoryResolver.resolve(
            cap,
            DrawingViewModel.MAX_UNDO_HISTORY,
            1_000
        ) as HistoryForSave.Ready
        assertEquals(defaultResolved.snapshots, explicit.snapshots)
        assertSame("默认上限解析的末条应与显式上限指向同一快照对象", explicit.snapshots.last(), snapshots.last())
    }
}
