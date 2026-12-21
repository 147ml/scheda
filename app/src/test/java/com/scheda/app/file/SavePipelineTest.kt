package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import com.google.gson.Gson
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.NumberLabel
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.SnapPoint
import com.scheda.app.model.UndoSnapshot
import com.scheda.app.viewmodel.DrawingViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 2026-12-21 保存管线纯逻辑测试：
 * - 主线程浅捕获后修改活状态不影响后台写盘快照；
 * - 撤销历史补读的独立结果与取消解耦、合并一次、失败禁止空历史覆盖；
 * - 同图热恢复判定（外部修改/在途保存/删除移动）。
 */
class SavePipelineTest {

    private val gson = Gson()

    /** 与 FillRegionSerializationTest 相同：跳过 SchedaSerializer 构造函数，只调用纯内存转换方法。 */
    private fun serializer(): SchedaSerializer {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val instance = allocate.invoke(theUnsafe, SchedaSerializer::class.java) as SchedaSerializer
        SchedaSerializer::class.java.getDeclaredField("gson")
            .apply { isAccessible = true }
            .set(instance, gson)
        return instance
    }

    private fun line(startX: Float = 1f, layerId: Int = 0) = DrawingPrimitive.LinePrimitive(
        startX = startX, startY = 2f, endX = 30f, endY = 40f,
        color = Color.Red, strokeWidth = 5f, layerId = layerId
    )

    private fun snapshot(tag: Int): UndoSnapshot = UndoSnapshot(
        primitives = listOf(line(startX = tag.toFloat())),
        layers = listOf(Layer(0, "图层0")),
        blockDefs = emptyList(),
        canvasOffsetX = 0f,
        canvasOffsetY = 0f,
        canvasScale = 1f,
        activeLayerId = tag,
        lastTextFontSize = 40f,
        lastNumberFontSize = 30f,
        numberLabel = NumberLabel()
    )

    @Test
    fun captureIsolatesLiveStateFromBackgroundDocumentAndCache() {
        val livePrimitives = mutableListOf<DrawingPrimitive>(line(startX = 1f, layerId = 1), line(startX = 2f, layerId = 1))
        val liveLayers = mutableListOf(Layer(0, "图层0"), Layer(1, "图层1"))
        val liveBlocks = mutableListOf(
            BlockDef(id = "b1", name = "块1", primitives = listOf(line(7f)), snapPoints = listOf(SnapPoint(1f, 2f)))
        )
        val liveImages = mutableListOf(
            ReferenceImage(id = "img1", data = "payload-1", centerX = 1f, centerY = 2f, width = 3f, height = 4f)
        )
        val liveUndo = mutableListOf(snapshot(1), snapshot(2))

        val capture = SaveCapture.fromLive(
            primitives = livePrimitives,
            layers = liveLayers,
            blockDefs = liveBlocks,
            images = liveImages,
            undoHistory = liveUndo,
            name = "原始",
            activeLayerId = 1,
            canvasOffsetX = 3f,
            canvasOffsetY = 4f,
            canvasScale = 1.5f,
            numberHorizontal = false,
            numberCircled = true,
            textHorizontal = false,
            rangeHorizontal = false,
            rangeReversed = true,
            rangeNumbersFaceLeft = true,
            defaultArrowSpan = 2.5f,
            strokeWidth = 7f,
            globalLineScale = 1.25f,
            numberStart = 5,
            rangeStart = 6,
            rangeEnd = 8,
            rangeLastEnd = 9
        )

        // 捕获后模拟主线程继续编辑活状态：修改/清空活列表与元素替换
        livePrimitives.clear()
        livePrimitives.add(line(startX = 99f))
        liveLayers[0] = Layer(0, "被改图层")
        liveBlocks.clear()
        liveImages.clear()
        liveUndo.clear()
        liveUndo.add(snapshot(99))

        val resolved = SaveHistoryResolver.resolve(capture, DrawingViewModel.MAX_UNDO_HISTORY, 1_000) as HistoryForSave.Ready
        val doc = SaveDocumentBuilder.buildDocument(serializer(), capture, resolved.snapshots)
        val cache = SaveDocumentBuilder.buildCacheData(capture)

        assertEquals("原始", doc.name)
        assertEquals(1, doc.activeLayerId)
        assertEquals(2, doc.primitives.size)
        assertEquals(1f, doc.primitives[0].startX!!, 0f)
        assertEquals(2f, doc.primitives[1].startX!!, 0f)
        assertEquals(listOf("图层0", "图层1"), doc.layers.map { it.name })
        assertEquals(listOf("b1"), doc.blockDefs.map { it.id })
        assertEquals(listOf("img1"), doc.images!!.map { it.id })
        assertEquals(3f, doc.canvasOffsetX, 0f)
        assertEquals(4f, doc.canvasOffsetY, 0f)
        assertEquals(1.5f, doc.canvasScale, 0f)
        assertEquals(false, doc.numberHorizontal)
        assertEquals(true, doc.numberCircled)
        assertEquals(false, doc.textHorizontal)
        assertEquals(false, doc.rangeHorizontal)
        assertEquals(true, doc.rangeReversed)
        assertEquals(true, doc.rangeNumbersFaceLeft)
        assertEquals(2.5f, doc.defaultArrowSpan, 0f)
        assertEquals(7f, doc.strokeWidth!!, 0f)
        assertEquals(1.25f, doc.globalLineScale!!, 0f)
        assertEquals(5, doc.numberStart)
        assertEquals(6, doc.rangeStart)
        assertEquals(8, doc.rangeEnd)
        assertEquals(9, doc.rangeLastEnd)
        assertEquals(2, doc.undoHistoryV2!!.snapshots.size)

        assertEquals(2, cache.primitives.size)
        assertEquals(1f, (cache.primitives[0] as DrawingPrimitive.LinePrimitive).startX, 0f)
        assertEquals(listOf("图层0", "图层1"), cache.layers.map { it.name })
        assertEquals(listOf("img1"), cache.images.map { it.id })
        assertEquals(1.5f, cache.canvasScale, 0f)
        assertEquals(7f, cache.strokeWidth!!, 0f)
        assertEquals(5, cache.numberStart)
    }

    @Test
    fun pendingHistoryWaitsIndependentResultAfterCancelAndMergesOnce() {
        val tracker = HistoryBackfillTracker()
        val session = tracker.begin()
        val capture = SaveCapture.fromLive(
            primitives = listOf(line(1f)),
            layers = listOf(Layer(0, "图层0")),
            blockDefs = emptyList(),
            images = emptyList(),
            undoHistory = listOf(snapshot(3)),
            name = "x",
            activeLayerId = 0,
            canvasOffsetX = 0f,
            canvasOffsetY = 0f,
            canvasScale = 1f,
            pendingHistory = tracker.currentHandle()
        )

        // 切到其他图纸：取消旧文档的补读合并资格，但独立句柄不得提前完成
        tracker.cancel()
        assertNull(tracker.currentHandle())
        assertFalse(session.handle.isDone)

        val exec = Executors.newSingleThreadExecutor()
        try {
            val future = exec.submit(Callable { SaveHistoryResolver.resolve(capture, DrawingViewModel.MAX_UNDO_HISTORY, 5_000) })
            Thread.sleep(120)
            assertFalse("cancelHistoryBackfill 不得提前放行写盘等待", future.isDone)

            // 补读线程独立完成结果（不依赖主线程 post）
            session.handle.complete(HistoryBackfillOutcome.Loaded(listOf(snapshot(1), snapshot(2))))
            val resolved = future.get(2, TimeUnit.SECONDS)
            assertTrue(resolved is HistoryForSave.Ready)
            val ready = resolved as HistoryForSave.Ready
            assertEquals(
                "文件旧历史在前 + 捕获的会话历史在后，只合并一次",
                listOf(1, 2, 3),
                ready.snapshots.map { it.activeLayerId }
            )
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun backfillFailureAndWaitTimeoutNeverOverwriteWithEmptyHistory() {
        val tracker = HistoryBackfillTracker()
        val session = tracker.begin()
        val pendingCapture = SaveCapture.fromLive(
            primitives = emptyList(), layers = emptyList(), blockDefs = emptyList(), images = emptyList(),
            undoHistory = listOf(snapshot(1)), name = "x", activeLayerId = 0,
            canvasOffsetX = 0f, canvasOffsetY = 0f, canvasScale = 1f,
            pendingHistory = tracker.currentHandle()
        )
        // 补读失败：不得生成空历史覆盖旧文件
        session.handle.complete(HistoryBackfillOutcome.Failed)
        val failedResult = SaveHistoryResolver.resolve(pendingCapture, DrawingViewModel.MAX_UNDO_HISTORY, 1_000)
        assertTrue(failedResult is HistoryForSave.Unavailable)

        // 捕获时补读已失败且无在途重试：同样拒绝覆盖
        val unavailableCapture = SaveCapture.fromLive(
            primitives = emptyList(), layers = emptyList(), blockDefs = emptyList(), images = emptyList(),
            undoHistory = emptyList(), name = "x", activeLayerId = 0,
            canvasOffsetX = 0f, canvasOffsetY = 0f, canvasScale = 1f,
            historyUnavailable = true
        )
        assertTrue(SaveHistoryResolver.resolve(unavailableCapture, DrawingViewModel.MAX_UNDO_HISTORY, 1_000) is HistoryForSave.Unavailable)

        // 等待超时：同样不允许写盘
        val neverCompleted = HistoryBackfillHandle()
        val timeoutCapture = SaveCapture.fromLive(
            primitives = emptyList(), layers = emptyList(), blockDefs = emptyList(), images = emptyList(),
            undoHistory = emptyList(), name = "x", activeLayerId = 0,
            canvasOffsetX = 0f, canvasOffsetY = 0f, canvasScale = 1f,
            pendingHistory = neverCompleted
        )
        assertTrue(SaveHistoryResolver.resolve(timeoutCapture, DrawingViewModel.MAX_UNDO_HISTORY, 40) is HistoryForSave.Unavailable)

        // 补读成功但文件本身没有历史（Loaded(empty)）视为成功，可按空历史写盘
        val emptyHandle = HistoryBackfillHandle()
        val emptyCapture = SaveCapture.fromLive(
            primitives = emptyList(), layers = emptyList(), blockDefs = emptyList(), images = emptyList(),
            undoHistory = emptyList(), name = "x", activeLayerId = 0,
            canvasOffsetX = 0f, canvasOffsetY = 0f, canvasScale = 1f,
            pendingHistory = emptyHandle
        )
        emptyHandle.complete(HistoryBackfillOutcome.Loaded(emptyList()))
        val ready = SaveHistoryResolver.resolve(emptyCapture, DrawingViewModel.MAX_UNDO_HISTORY, 1_000)
        assertTrue(ready is HistoryForSave.Ready)
        assertTrue((ready as HistoryForSave.Ready).snapshots.isEmpty())
    }

    @Test
    fun historyTrackerGenerationIgnoresStaleMainResult() {
        val tracker = HistoryBackfillTracker()
        val first = tracker.begin()
        tracker.cancel()
        val second = tracker.begin()
        assertFalse("取消后的旧补读不得合并进当前文档", tracker.finishOnMain(first.generation, true))
        assertTrue("当前代补读结果生效", tracker.finishOnMain(second.generation, false))
        assertTrue(tracker.isFailed())
        assertNull(tracker.currentHandle())
        // 失败后重新开始补读会清除失败标记并换新句柄，旧句柄不受影响
        val third = tracker.begin()
        assertFalse(tracker.isFailed())
        assertFalse(first.handle.isDone)
        assertFalse(second.handle.isDone)
        assertEquals(third.handle, tracker.currentHandle())
    }

    @Test
    fun hotResumeDecisionCoversIdentityExternalChangeInFlightAndMissingFile() {
        val path = "/tmp/a.scheda"
        val expected = FileIdentity(path, 100L, 1_000L)
        val changed = FileIdentity(path, 101L, 1_000L)

        assertTrue(HotResumePolicy.canHotResume(path, path, expected, expected, saveInFlight = false))
        assertFalse(
            "文件被外部修改且无在途保存：回退正常流程",
            HotResumePolicy.canHotResume(path, path, expected, changed, saveInFlight = false)
        )
        assertTrue(
            "本应用在途保存尚未回报新身份：允许热恢复",
            HotResumePolicy.canHotResume(path, path, expected, changed, saveInFlight = true)
        )
        assertFalse(
            "文件被删除/移动（不存在）：即使有在途保存也回退",
            HotResumePolicy.canHotResume(path, path, expected, null, saveInFlight = true)
        )
        assertFalse(
            "不同文档路径不热恢复",
            HotResumePolicy.canHotResume(path, "/tmp/b.scheda", expected, expected, saveInFlight = true)
        )
        assertFalse(
            "目标路径被移动不热恢复",
            HotResumePolicy.canHotResume("/tmp/moved.scheda", path, expected, expected, saveInFlight = false)
        )
        assertFalse(
            "没有活文档不热恢复",
            HotResumePolicy.canHotResume(path, null, expected, expected, saveInFlight = true)
        )
    }
}
