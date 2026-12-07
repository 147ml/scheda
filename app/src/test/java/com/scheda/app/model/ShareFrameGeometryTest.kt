package com.scheda.app.model

import com.scheda.app.model.ShareFrameGeometry.HANDLE_BOTTOM
import com.scheda.app.model.ShareFrameGeometry.HANDLE_LEFT
import com.scheda.app.model.ShareFrameGeometry.HANDLE_RIGHT
import com.scheda.app.model.ShareFrameGeometry.HANDLE_TOP
import com.scheda.app.model.ShareFrameGeometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分享框选几何：对角锚点、对边不动、视口钳制、世界坐标换算与位图尺寸。
 */
class ShareFrameGeometryTest {

    private val view = Rect(0f, 0f, 1000f, 2000f)
    private val minSize = 30f
    private val base = Rect(200f, 400f, 800f, 1200f)

    // ── 角手柄：对角锚点不动 ─────────────────────────────

    @Test
    fun `拖左上角 右下角不动`() {
        val r = ShareFrameGeometry.dragCorner(base, 0, -50f, -100f, view, minSize)
        assertEquals(800f, r.right, 0f)
        assertEquals(1200f, r.bottom, 0f)
        assertEquals(150f, r.left, 0f)
        assertEquals(300f, r.top, 0f)
    }

    @Test
    fun `拖右下角 左上角不动`() {
        val r = ShareFrameGeometry.dragCorner(base, 3, 100f, 200f, view, minSize)
        assertEquals(200f, r.left, 0f)
        assertEquals(400f, r.top, 0f)
        assertEquals(900f, r.right, 0f)
        assertEquals(1400f, r.bottom, 0f)
    }

    @Test
    fun `拖右上角 左下角不动`() {
        val r = ShareFrameGeometry.dragCorner(base, 1, 50f, -50f, view, minSize)
        assertEquals(200f, r.left, 0f)
        assertEquals(1200f, r.bottom, 0f)
        assertEquals(850f, r.right, 0f)
        assertEquals(350f, r.top, 0f)
    }

    @Test
    fun `拖左下角 右上角不动`() {
        val r = ShareFrameGeometry.dragCorner(base, 2, -100f, 100f, view, minSize)
        assertEquals(800f, r.right, 0f)
        assertEquals(400f, r.top, 0f)
        assertEquals(100f, r.left, 0f)
        assertEquals(1300f, r.bottom, 0f)
    }

    @Test
    fun `角手柄拖过对角时停在最小尺寸 不翻转`() {
        // 左上角往右下狠拖，越过对角
        val r = ShareFrameGeometry.dragCorner(base, 0, 2000f, 2000f, view, minSize)
        assertTrue("宽必须为正", r.width >= minSize - 0.001f)
        assertTrue("高必须为正", r.height >= minSize - 0.001f)
        assertTrue("left<right", r.left < r.right)
        assertTrue("top<bottom", r.top < r.bottom)
    }

    // ── 中间手柄：对边不动 ───────────────────────────────

    @Test
    fun `拖上边 下边不动`() {
        val r = ShareFrameGeometry.dragMidpoint(base, HANDLE_TOP, -100f, view, minSize)
        assertEquals(1200f, r.bottom, 0f)
        assertEquals(300f, r.top, 0f)
        assertEquals(200f, r.left, 0f)
        assertEquals(800f, r.right, 0f)
    }

    @Test
    fun `拖下边 上边不动`() {
        val r = ShareFrameGeometry.dragMidpoint(base, HANDLE_BOTTOM, 300f, view, minSize)
        assertEquals(400f, r.top, 0f)
        assertEquals(1500f, r.bottom, 0f)
    }

    @Test
    fun `拖左边 右边不动`() {
        val r = ShareFrameGeometry.dragMidpoint(base, HANDLE_LEFT, 120f, view, minSize)
        assertEquals(800f, r.right, 0f)
        assertEquals(320f, r.left, 0f)
    }

    @Test
    fun `拖右边 左边不动`() {
        val r = ShareFrameGeometry.dragMidpoint(base, HANDLE_RIGHT, -250f, view, minSize)
        assertEquals(200f, r.left, 0f)
        assertEquals(550f, r.right, 0f)
    }

    @Test
    fun `中间手柄拖过对边停在最小尺寸`() {
        val r = ShareFrameGeometry.dragMidpoint(base, HANDLE_TOP, 2000f, view, minSize)
        assertTrue(r.height >= minSize - 0.001f)
        assertTrue(r.top < r.bottom)
        assertEquals(1200f, r.bottom, 0f)   // 对边仍然不动
    }

    /**
     * 边界态：框高已经等于最小尺寸并贴住视口底边时，
     * `bottom - minSize` 会小于 `bounds.top`，区间退化。
     * coerceIn(lo > hi) 会抛 IllegalArgumentException —— 必须不能抛。
     */
    @Test
    fun `框贴住视口底边时拖上边不抛异常`() {
        val tiny = Rect(0f, 2000f - minSize, 500f, 2000f)
        val r = ShareFrameGeometry.dragMidpoint(tiny, HANDLE_TOP, -100f, view, minSize)
        assertTrue(r.top < r.bottom)
        assertTrue(r.height >= minSize - 0.001f)
    }

    @Test
    fun `框贴住视口右边时拖左边不抛异常`() {
        val tiny = Rect(1000f - minSize, 0f, 1000f, 500f)
        val r = ShareFrameGeometry.dragMidpoint(tiny, HANDLE_LEFT, -100f, view, minSize)
        assertTrue(r.left < r.right)
        assertTrue(r.width >= minSize - 0.001f)
    }

    @Test
    fun `四个中手柄在退化的极端视口下都不抛异常`() {
        // 视口比最小尺寸还小：所有区间都会退化
        val tinyView = Rect(0f, 0f, 20f, 20f)
        for (edge in 0..3) {
            val r = ShareFrameGeometry.dragMidpoint(
                Rect(0f, 0f, 20f, 20f), edge, -50f, tinyView, minSize
            )
            assertTrue("edge=$edge 宽高不能为负", r.width >= 0f && r.height >= 0f)
        }
    }

    @Test
    fun `中间手柄不能拖出视口`() {
        val r = ShareFrameGeometry.dragMidpoint(base, HANDLE_LEFT, -1000f, view, minSize)
        assertEquals(0f, r.left, 0f)
    }

    // ── 框内拖动：宽高不变 ───────────────────────────────

    @Test
    fun `整体平移 宽高不变`() {
        val w = base.width; val h = base.height
        val r = ShareFrameGeometry.dragBody(base, 100f, -200f, view)
        assertEquals(w, r.width, 0f)
        assertEquals(h, r.height, 0f)
        assertEquals(300f, r.left, 0f)
        assertEquals(200f, r.top, 0f)
    }

    @Test
    fun `整体平移被视口夹住 宽高仍不变`() {
        val w = base.width; val h = base.height
        val r = ShareFrameGeometry.dragBody(base, -5000f, -5000f, view)
        assertEquals(w, r.width, 0f)
        assertEquals(h, r.height, 0f)
        assertEquals(0f, r.left, 0f)
        assertEquals(0f, r.top, 0f)
    }

    @Test
    fun `整体平移右下也不越界`() {
        val r = ShareFrameGeometry.dragBody(base, 5000f, 5000f, view)
        assertEquals(view.right, r.right, 0f)
        assertEquals(view.bottom, r.bottom, 0f)
    }

    // ── 钳制 ──────────────────────────────────────────

    @Test
    fun `钳制把框推回视口`() {
        val r = ShareFrameGeometry.clamp(Rect(-100f, -200f, 400f, 600f), view, minSize)
        assertEquals(0f, r.left, 0f)
        assertEquals(0f, r.top, 0f)
        assertEquals(500f, r.width, 0f)
        assertEquals(800f, r.height, 0f)
    }

    @Test
    fun `钳制放大过小的框`() {
        val r = ShareFrameGeometry.clamp(Rect(100f, 100f, 110f, 110f), view, minSize)
        assertEquals(minSize, r.width, 0.001f)
        assertEquals(minSize, r.height, 0.001f)
    }

    @Test
    fun `钳制不超过视口`() {
        val r = ShareFrameGeometry.clamp(Rect(0f, 0f, 5000f, 9000f), view, minSize)
        assertEquals(view.width, r.width, 0f)
        assertEquals(view.height, r.height, 0f)
    }

    // ── 初始框 ────────────────────────────────────────

    @Test
    fun `初始框居中且占视口八成`() {
        val r = ShareFrameGeometry.initialRect(view, 0.8f, minSize)
        assertEquals(800f, r.width, 0.001f)
        assertEquals(1600f, r.height, 0.001f)
        assertEquals(100f, r.left, 0.001f)
        assertEquals(200f, r.top, 0.001f)
        assertEquals(900f, r.right, 0.001f)
        assertEquals(1800f, r.bottom, 0.001f)
    }

    @Test
    fun `视口为零时初始框为空`() {
        val r = ShareFrameGeometry.initialRect(Rect(0f, 0f, 0f, 0f), 0.8f, minSize)
        assertTrue(r.isEmpty)
    }

    // ── 拖动创建选区 ───────────────────────────────────

    @Test
    fun `反向拖动也归一成正序矩形`() {
        val r = ShareFrameGeometry.dragCreate(800f, 1200f, 200f, 400f, view)
        assertEquals(200f, r.left, 0f)
        assertEquals(400f, r.top, 0f)
        assertEquals(800f, r.right, 0f)
        assertEquals(1200f, r.bottom, 0f)
    }

    @Test
    fun `拖动创建不超出视口`() {
        val r = ShareFrameGeometry.dragCreate(-100f, -200f, 5000f, 9000f, view)
        assertEquals(0f, r.left, 0f)
        assertEquals(0f, r.top, 0f)
        assertEquals(view.right, r.right, 0f)
        assertEquals(view.bottom, r.bottom, 0f)
    }

    @Test
    fun `拖动中小框有效 松手过小才作废`() {
        val small = ShareFrameGeometry.dragCreate(100f, 100f, 120f, 110f, view)
        assertEquals(20f, small.width, 0f)
        assertEquals(10f, small.height, 0f)
        assertTrue("松手过小应作废", ShareFrameGeometry.finalizeDrag(small, minSize).isEmpty)

        val big = ShareFrameGeometry.dragCreate(100f, 100f, 400f, 500f, view)
        assertEquals(big, ShareFrameGeometry.finalizeDrag(big, minSize))
    }

    // ── 拖动手势命中：覆盖层复用同一套逻辑 ──────────────────

    @Test
    fun `空框内任意位置都是创建选区`() {
        val empty = Rect(0f, 0f, 0f, 0f)
        assertEquals(ShareFrameGeometry.DragTarget.CREATE,
            ShareFrameGeometry.dragTargetAt(empty, 100f, 200f, 20f))
    }

    @Test
    fun `角手柄优先于中手柄和框内`() {
        assertEquals(ShareFrameGeometry.DragTarget.CORNER_TL,
            ShareFrameGeometry.dragTargetAt(base, base.left, base.top, 20f))
        assertEquals(ShareFrameGeometry.DragTarget.CORNER_BR,
            ShareFrameGeometry.dragTargetAt(base, base.right, base.bottom, 20f))
    }

    @Test
    fun `中手柄和框内拖动分别命中`() {
        assertEquals(ShareFrameGeometry.DragTarget.MID_TOP,
            ShareFrameGeometry.dragTargetAt(base, (base.left + base.right) / 2f, base.top, 20f))
        assertEquals(ShareFrameGeometry.DragTarget.MID_LEFT,
            ShareFrameGeometry.dragTargetAt(base, base.left, (base.top + base.bottom) / 2f, 20f))
        assertEquals(ShareFrameGeometry.DragTarget.BODY,
            ShareFrameGeometry.dragTargetAt(base, 500f, 800f, 20f))
    }

    @Test
    fun `非空框外部不接管手势`() {
        assertNull(ShareFrameGeometry.dragTargetAt(base, 100f, 300f, 20f))
    }

    // ── 世界坐标换算 ───────────────────────────────────

    @Test
    fun `屏幕到世界 按缩放与位移换算`() {
        // scale=2、offset=(100, 200)：屏幕 (100,200)-(500,600) → 世界 (0,0)-(200,200)
        val r = ShareFrameGeometry.toWorld(Rect(100f, 200f, 500f, 600f), 2f, 100f, 200f)
        assertEquals(0f, r.left, 0.001f)
        assertEquals(0f, r.top, 0.001f)
        assertEquals(200f, r.right, 0.001f)
        assertEquals(200f, r.bottom, 0.001f)
    }

    @Test
    fun `屏幕到世界 缩放为零时按 1 处理`() {
        val r = ShareFrameGeometry.toWorld(Rect(10f, 20f, 30f, 40f), 0f, 0f, 0f)
        assertEquals(10f, r.left, 0.001f)
        assertEquals(30f, r.right, 0.001f)
    }

    // ── 位图尺寸 ──────────────────────────────────────

    @Test
    fun `位图尺寸按倍数放大`() {
        val size = ShareFrameGeometry.bitmapSize(Rect(0f, 0f, 300f, 200f), 2f, 8192)
        assertNotNull(size)
        assertEquals(600, size!!.first)
        assertEquals(400, size.second)
    }

    @Test
    fun `位图尺寸超上限时等比缩小`() {
        val size = ShareFrameGeometry.bitmapSize(Rect(0f, 0f, 6000f, 3000f), 2f, 8192)
        assertEquals(8192, size!!.first)
        assertEquals(4096, size.second)
    }

    @Test
    fun `位图尺寸 选区太小时返回空`() {
        assertNull(ShareFrameGeometry.bitmapSize(Rect(0f, 0f, 0f, 0f), 2f, 8192))
        assertNull(ShareFrameGeometry.bitmapSize(Rect(0f, 0f, 0.1f, 0.1f), 2f, 8192))
    }

    // ── 导出分辨率：只按世界尺寸，不看视角 ─────────────────

    @Test
    fun `导出尺寸按世界尺寸计算`() {
        val size = ShareFrameGeometry.bitmapSizeForWorld(
            Rect(0f, 0f, 1000f, 500f), pxPerWorldUnit = 4f, maxSide = 8192, minSide = 2400
        )
        assertEquals(4000, size!!.first)
        assertEquals(2000, size.second)
    }

    @Test
    fun `同一世界范围在不同缩放视角下导出尺寸相同`() {
        // 世界 (100,200)-(500,600)：scale=1 时屏幕范围 400×400，scale=4 时 1600×1600
        val near = ShareFrameGeometry.toWorld(Rect(100f, 200f, 500f, 600f), 1f, 0f, 0f)
        val far = ShareFrameGeometry.toWorld(Rect(400f, 800f, 2000f, 2400f), 4f, 0f, 0f)
        assertEquals(near, far)
        val a = ShareFrameGeometry.bitmapSizeForWorld(near, 4f, 8192, 1000)
        val b = ShareFrameGeometry.bitmapSizeForWorld(far, 4f, 8192, 1000)
        assertEquals(a, b)
        assertEquals(1600, a!!.first)
        assertEquals(1600, a.second)
    }

    @Test
    fun `小选区抬到最小边长且保持比例`() {
        val size = ShareFrameGeometry.bitmapSizeForWorld(
            Rect(0f, 0f, 30f, 15f), pxPerWorldUnit = 4f, maxSide = 8192, minSide = 2400
        )
        assertEquals(2400, size!!.first)
        assertEquals(1200, size.second)
    }

    @Test
    fun `超大选区压到最大边长且保持比例`() {
        val size = ShareFrameGeometry.bitmapSizeForWorld(
            Rect(0f, 0f, 4000f, 2000f), pxPerWorldUnit = 4f, maxSide = 8192, minSide = 2400
        )
        assertEquals(8192, size!!.first)
        assertEquals(4096, size.second)
    }

    @Test
    fun `退化世界选区不导出`() {
        assertNull(ShareFrameGeometry.bitmapSizeForWorld(Rect(0f, 0f, 0f, 0f), 4f, 8192, 2400))
        assertNull(ShareFrameGeometry.bitmapSizeForWorld(Rect(0f, 0f, 10f, 0f), 4f, 8192, 2400))
    }
}
