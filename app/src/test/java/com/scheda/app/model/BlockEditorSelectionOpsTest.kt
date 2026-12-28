package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 块编辑器选择纯逻辑单测：点选命中/容差、框选两种方向语义、开关式多选、
 * 多选包围盒并集（矩形含旋转/图块内容框）、文字数字中点隐藏判定。
 */
class BlockEditorSelectionOpsTest {

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
        DrawingPrimitive.LinePrimitive(x1, y1, x2, y2, Color.Black, 1f)

    private fun rect(minX: Float, minY: Float, maxX: Float, maxY: Float, rotation: Float = 0f) =
        DrawingPrimitive.RectanglePrimitive(
            corners = listOf(
                Point2D(minX, minY), Point2D(maxX, minY),
                Point2D(maxX, maxY), Point2D(minX, maxY)
            ),
            rotation = rotation, color = Color.Black, strokeWidth = 1f
        )

    private fun circle(cx: Float, cy: Float, r: Float) =
        DrawingPrimitive.CirclePrimitive(cx, cy, cx + r, cy + r, color = Color.Black, strokeWidth = 1f)

    private fun text(t: String) = DrawingPrimitive.TextPrimitive(t, 0f, 0f, color = Color.Black, strokeWidth = 1f)

    private fun number(n: Int) =
        DrawingPrimitive.NumberLabelPrimitive(n, 0f, 0f, color = Color.Black, strokeWidth = 1f)

    private fun fence(minX: Float, minY: Float, maxX: Float, maxY: Float) = Bounds(minX, minY, maxX, maxY)

    // ── 点选命中 ──

    @Test
    fun hitTest_picksNearestWithinScreenTolerance() {
        val prims = listOf(line(0f, 0f, 100f, 0f), line(0f, 30f, 100f, 30f))
        // 点在第一条线附近：选中 0
        assertEquals(0, BlockEditorSelectionOps.hitTestNearest(prims, Point2D(50f, 5f), 1f))
        // 点在第二条线附近：选中 1
        assertEquals(1, BlockEditorSelectionOps.hitTestNearest(prims, Point2D(50f, 26f), 1f))
        // 点离两条线都超过 40 屏幕 px：无命中
        assertNull(BlockEditorSelectionOps.hitTestNearest(prims, Point2D(50f, 80f), 1f))
    }

    @Test
    fun hitTest_toleranceIs40ScreenPxAtAnyViewScale() {
        val prims = listOf(line(0f, 0f, 100f, 0f))
        // scale=2：40 屏幕 px = 20 世界单位 → 距离 15 命中、25 不中
        assertEquals(0, BlockEditorSelectionOps.hitTestNearest(prims, Point2D(50f, 15f), 2f))
        assertNull(BlockEditorSelectionOps.hitTestNearest(prims, Point2D(50f, 25f), 2f))
        // scale=0.01：40 屏幕 px = 4000 世界单位 → 距离 3000 仍命中
        assertEquals(0, BlockEditorSelectionOps.hitTestNearest(prims, Point2D(50f, 3000f), 0.01f))
        // scale=50：40 屏幕 px = 0.8 世界单位 → 距离 2 不中
        assertNull(BlockEditorSelectionOps.hitTestNearest(prims, Point2D(50f, 2f), 50f))
    }

    @Test
    fun hitTest_closedFreehandClosingEdgeIsHittable() {
        val closed = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f), Point2D(0f, 10f)),
            isClosed = true, color = Color.Black, strokeWidth = 1f
        )
        // 点靠近只有闭合边才覆盖的左侧边（last→first）：应命中
        assertEquals(0, BlockEditorSelectionOps.hitTestNearest(listOf(closed), Point2D(-2f, 5f), 1f))
    }

    @Test
    fun hitTest_fillRegionInteriorIsHittable() {
        val fill = DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(
                listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f), Point2D(0f, 100f))
            ),
            color = Color.Black
        )
        assertEquals(0, BlockEditorSelectionOps.hitTestNearest(listOf(fill), Point2D(50f, 50f), 1f))
    }

    @Test
    fun hiddenLayerPrimitives_areNotSelectable() {
        val hidden = DrawingPrimitive.LinePrimitive(
            0f, 0f, 100f, 0f, Color.Black, 1f, layerId = 2
        )
        assertNull(BlockEditorSelectionOps.hitTestNearest(listOf(hidden), Point2D(50f, 0f), 1f))
        assertEquals(emptySet<Int>(), BlockEditorSelectionOps.marqueeSelectIndices(
            listOf(hidden), fence(-10f, -10f, 110f, 10f), fullyCover = true
        ))
    }

    @Test
    fun hitTest_blockRefUsesRealContentBounds() {
        val block = BlockDef(
            id = "b1", name = "块",
            primitives = listOf(rect(-10f, -10f, 10f, 10f)),
            snapPoints = emptyList()
        )
        val ref = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "b1", x = 100f, y = 50f, scale = 2f,
            color = Color.Black, strokeWidth = 1f
        )
        // 内容框：锚点 (100,50) ± 20 → x 80..120，y 30..70
        assertEquals(0, BlockEditorSelectionOps.hitTestNearest(
            listOf(ref), Point2D(85f, 40f), 1f, blockDefs = listOf(block)
        ))
        // 离内容框超过 40px（y=120）不中
        assertNull(BlockEditorSelectionOps.hitTestNearest(
            listOf(ref), Point2D(100f, 120f), 1f, blockDefs = listOf(block)
        ))
    }

    // ── 点选开关式多选 ──

    @Test
    fun toggleTap_addsRemovesAndPreservesOnBlank() {
        assertEquals(setOf(0, 1, 2), BlockEditorSelectionOps.toggleTapSelection(setOf(0, 1), 2))
        assertEquals(setOf(1), BlockEditorSelectionOps.toggleTapSelection(setOf(0, 1), 0))
        // 点空白（null）：保留旧选区（与主画布口径一致）
        assertEquals(setOf(0, 1), BlockEditorSelectionOps.toggleTapSelection(setOf(0, 1), null))
        assertEquals(setOf(0), BlockEditorSelectionOps.toggleTapSelection(emptySet(), 0))
    }

    // ── 框选 ──

    @Test
    fun marquee_fullyCoverVsInsideTouch() {
        val r = rect(0f, 0f, 100f, 100f)
        val prims = listOf(r)
        // 完全包含：罩住整个矩形 → 命中
        assertEquals(setOf(0), BlockEditorSelectionOps.marqueeSelectIndices(
            prims, fence(-10f, -10f, 110f, 110f), fullyCover = true
        ))
        // 完全包含：只罩住一半 → 不命中
        assertEquals(emptySet<Int>(), BlockEditorSelectionOps.marqueeSelectIndices(
            prims, fence(50f, 50f, 150f, 150f), fullyCover = true
        ))
        // 交叉：与矩形边相交 → 命中
        assertEquals(setOf(0), BlockEditorSelectionOps.marqueeSelectIndices(
            prims, fence(50f, 50f, 150f, 150f), fullyCover = false
        ))
        // 交叉：框完全在矩形内部（未碰到边/图形）→ 不命中（与主画布 fenceHitsGeometry 口径一致）
        assertEquals(emptySet<Int>(), BlockEditorSelectionOps.marqueeSelectIndices(
            prims, fence(10f, 10f, 90f, 90f), fullyCover = false
        ))
    }

    @Test
    fun marquee_crossingLineAndCircle() {
        val l = line(0f, 50f, 100f, 50f)
        val c = circle(300f, 50f, 10f)
        val prims = listOf(l, c)
        // 竖框跨过线段 → 交叉命中线段 0，不碰圆
        assertEquals(setOf(0), BlockEditorSelectionOps.marqueeSelectIndices(
            prims, fence(40f, 0f, 60f, 100f), fullyCover = false
        ))
        // 框覆盖圆所在区域但不含圆轮廓 → 交叉不中；完全包含框罩住圆 → 命中 1
        assertEquals(setOf(1), BlockEditorSelectionOps.marqueeSelectIndices(
            prims, fence(280f, 30f, 320f, 70f), fullyCover = false
        ))
    }

    @Test
    fun marquee_rotatedRectangleFullyCoveredOnlyByWorldBounds() {
        // 100×20 矩形旋转 90° → 世界范围 20×100（computeBounds 不含旋转，不能拿它判全包含）
        val r = rect(0f, 40f, 100f, 60f, rotation = (Math.PI / 2).toFloat())
        val prims = listOf(r)
        // 罩住实际旋转后范围（x 40..60, y 0..100）但罩不住未旋转 AABB（x 0..100）→ 完全包含应命中
        assertEquals(setOf(0), BlockEditorSelectionOps.marqueeSelectIndices(
            prims, fence(30f, -10f, 70f, 110f), fullyCover = true
        ))
    }

    @Test
    fun selectionBounds_unionsAndUsesRotatedRectWorldBounds() {
        val r = rect(0f, 40f, 100f, 60f, rotation = (Math.PI / 2).toFloat())
        val c = circle(200f, 0f, 10f)
        val b = BlockEditorSelectionOps.selectionBounds(listOf(r, c), setOf(0, 1))
        // 旋转矩形 x 40..60,y 0..100；圆 x190..210,y-10..10 → 并集 (40,-10,210,100)
        assertEquals(40f, b!!.minX, 1e-3f)
        assertEquals(-10f, b.minY, 1e-3f)
        assertEquals(210f, b.maxX, 1e-3f)
        assertEquals(100f, b.maxY, 1e-3f)
        assertNull(BlockEditorSelectionOps.selectionBounds(listOf(r), emptySet()))
    }

    @Test
    fun selectionBounds_blockRefUsesContentBounds() {
        val block = BlockDef(
            id = "b1", name = "块",
            primitives = listOf(rect(-10f, -10f, 10f, 10f)),
            snapPoints = emptyList()
        )
        val ref = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "b1", x = 100f, y = 50f, scale = 2f,
            color = Color.Black, strokeWidth = 1f
        )
        val b = BlockEditorSelectionOps.selectionBounds(
            listOf(ref), setOf(0), blockDefs = listOf(block)
        )!!
        assertEquals(80f, b.minX, 1e-3f)
        assertEquals(30f, b.minY, 1e-3f)
        assertEquals(120f, b.maxX, 1e-3f)
        assertEquals(70f, b.maxY, 1e-3f)
    }

    // ── 方向 / 拖拽阈值 ──

    @Test
    fun direction_leftToRightFullyCover_reverseInsideTouch() {
        assertTrue(BlockEditorSelectionOps.isFullyCoverDirection(Point2D(0f, 0f), Point2D(10f, 0f), landscape = false))
        assertFalse(BlockEditorSelectionOps.isFullyCoverDirection(Point2D(10f, 0f), Point2D(0f, 0f), landscape = false))
        // 横屏：上→下=完全包含，下→上=交叉
        assertTrue(BlockEditorSelectionOps.isFullyCoverDirection(Point2D(0f, 0f), Point2D(0f, 10f), landscape = true))
        assertFalse(BlockEditorSelectionOps.isFullyCoverDirection(Point2D(0f, 10f), Point2D(0f, 0f), landscape = true))
    }

    @Test
    fun meaningfulDrag_distinguishesTapFromMarquee() {
        val start = Point2D(10f, 10f)
        assertFalse(BlockEditorSelectionOps.isMeaningfulDrag(start, Point2D(14f, 14f), 5f))
        assertFalse(BlockEditorSelectionOps.isMeaningfulDrag(start, Point2D(15f, 10f), 5f)) // 恰好 5 不算（严格大于）
        assertTrue(BlockEditorSelectionOps.isMeaningfulDrag(start, Point2D(16f, 10f), 5f))
        assertTrue(BlockEditorSelectionOps.isMeaningfulDrag(start, Point2D(10f, 16f), 5f))
    }

    // ── 中点手柄隐藏 ──

    @Test
    fun hideMidpoints_onlyWhenAllSelectedAreTextOrNumber() {
        val prims = listOf(text("a"), number(1), line(0f, 0f, 10f, 0f))
        assertTrue(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(0, 1)))
        assertTrue(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(0)))
        assertFalse(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(0, 2)))
        assertFalse(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(2)))
        assertFalse(BlockEditorSelectionOps.hideMidpointsFor(prims, emptySet()))
    }

    @Test
    fun hideMidpoints_whenSelectionContainsArc() {
        val arc = DrawingPrimitive.ArcPrimitive(
            centerX = 0f, centerY = 0f, rx = 10f, ry = 10f,
            rotation = 0f, startAngle = 0f, sweepAngle = (Math.PI / 2.0).toFloat(),
            color = Color.Black, strokeWidth = 1f
        )
        val prims = listOf(text("a"), number(1), line(0f, 0f, 10f, 0f), arc)
        assertTrue(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(3)))
        assertTrue(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(0, 2, 3)))
        assertTrue(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(1, 3)))
        assertFalse(BlockEditorSelectionOps.hideMidpointsFor(prims, setOf(2)))
    }
}
