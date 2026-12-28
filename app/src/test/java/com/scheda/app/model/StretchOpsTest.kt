package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S（拉伸）纯几何单测：顶点口径、窗口内顶点筛选、按类型平移。
 * 覆盖：直线端点单动/两端整体动 / 线段穿框但无顶点不动 / 手绘点 / 矩形角点 / 旋转矩形不支持 /
 * 圆心 / 文字锚点 / 只对候选（选中）项生效 / 填充区域拍平编号。
 */
class StretchOpsTest {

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

    private fun win(minX: Float, minY: Float, maxX: Float, maxY: Float) = Bounds(minX, minY, maxX, maxY)

    @Test
    fun lineStartOnlyMoves() {
        val l = line(0f, 0f, 100f, 0f)
        val newP = StretchOps.shift(l, setOf(0), 10f, 20f) as DrawingPrimitive.LinePrimitive
        assertEquals(10f, newP.startX, 0.001f)
        assertEquals(20f, newP.startY, 0.001f)
        assertEquals(100f, newP.endX, 0.001f)
        assertEquals(0f, newP.endY, 0.001f)
    }

    @Test
    fun lineBothEndpointsWholeShift() {
        val l = line(0f, 0f, 100f, 0f)
        val newP = StretchOps.shift(l, setOf(0, 1), 10f, 20f) as DrawingPrimitive.LinePrimitive
        assertEquals(10f, newP.startX, 0.001f)
        assertEquals(110f, newP.endX, 0.001f)
    }

    @Test
    fun lineCrossingWindowWithoutVertexIsNotStretched() {
        // 线 (0,0)-(100,0) 与窗口 (40,-10)-(60,10) 相交，但两端点都不在窗口内 → 没有可拉的点
        val l = line(0f, 0f, 100f, 0f)
        val targets = StretchOps.selectTargets(listOf(l), setOf(0), win(40f, -10f, 60f, 10f))
        assertTrue(targets.isEmpty())
    }

    @Test
    fun selectTargetsFindsEndpointInWindow() {
        val l = line(0f, 0f, 100f, 0f)
        val targets = StretchOps.selectTargets(listOf(l), setOf(0), win(-10f, -10f, 10f, 10f))
        assertEquals(1, targets.size)
        assertEquals(setOf(0), targets[0].vertices)
    }

    @Test
    fun selectTargetsOnlyCandidates() {
        val l1 = line(0f, 0f, 100f, 0f)
        val l2 = line(0f, 0f, 100f, 50f)
        // 窗口罩住两条线的端点，但候选集合只有 0 号
        val targets = StretchOps.selectTargets(listOf(l1, l2), setOf(0), win(-10f, -10f, 10f, 60f))
        assertEquals(1, targets.size)
        assertEquals(0, targets[0].index)
    }

    @Test
    fun freehandOnlyPointsInWindowMove() {
        val fh = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(50f, 0f), Point2D(100f, 0f)),
            color = Color.Black, strokeWidth = 1f
        )
        // 窗口只罩住中间点
        val targets = StretchOps.selectTargets(listOf(fh), setOf(0), win(40f, -5f, 60f, 5f))
        assertEquals(setOf(1), targets[0].vertices)
        val newP = StretchOps.shift(fh, setOf(1), 10f, 30f) as DrawingPrimitive.FreehandPath
        assertEquals(listOf(Point2D(0f, 0f), Point2D(60f, 30f), Point2D(100f, 0f)), newP.points)
    }

    @Test
    fun rectTopLeftCornerMoves() {
        val r = rect(0f, 0f, 100f, 50f)
        val targets = StretchOps.selectTargets(listOf(r), setOf(0), win(-5f, -5f, 5f, 5f))
        assertEquals(setOf(0), targets[0].vertices)
        val newP = StretchOps.shift(r, setOf(0), 10f, 20f) as DrawingPrimitive.RectanglePrimitive
        // 新矩形 TL=(10,20)，其余角不动 → (10,20)-(100,50)
        assertEquals(10f, newP.corners.minOf { it.x }, 0.001f)
        assertEquals(100f, newP.corners.maxOf { it.x }, 0.001f)
        assertEquals(20f, newP.corners.minOf { it.y }, 0.001f)
        assertEquals(50f, newP.corners.maxOf { it.y }, 0.001f)
    }

    @Test
    fun rectTopEdgeBothCornersMove() {
        val r = rect(0f, 0f, 100f, 50f)
        // 窗口罩住顶部两角
        val newP = StretchOps.shift(r, setOf(0, 1), 0f, -10f) as DrawingPrimitive.RectanglePrimitive
        assertEquals(-10f, newP.corners.minOf { it.y }, 0.001f)
        assertEquals(50f, newP.corners.maxOf { it.y }, 0.001f)
    }

    @Test
    fun rotatedRectNotStretchableByVertex() {
        val r = rect(0f, 0f, 100f, 50f, rotation = 0.5f)
        assertFalse(StretchOps.isStretchable(r))
        assertNull(StretchOps.vertices(r))
        assertTrue(StretchOps.selectTargets(listOf(r), setOf(0), win(-1000f, -1000f, 1000f, 1000f)).isEmpty())
    }

    @Test
    fun circleCenterMovesWhole() {
        val c = DrawingPrimitive.CirclePrimitive(
            centerX = 50f, centerY = 50f, endX = 60f, endY = 50f, color = Color.Black, strokeWidth = 1f
        )
        val targets = StretchOps.selectTargets(listOf(c), setOf(0), win(40f, 40f, 60f, 60f))
        assertEquals(setOf(0), targets[0].vertices)
        val newP = StretchOps.shift(c, setOf(0), 5f, 7f) as DrawingPrimitive.CirclePrimitive
        assertEquals(55f, newP.centerX, 0.001f)
        assertEquals(57f, newP.centerY, 0.001f)
        assertEquals(65f, newP.endX, 0.001f)
    }

    @Test
    fun textAnchorMoves() {
        val t = DrawingPrimitive.TextPrimitive(text = "A", x = 10f, y = 20f, color = Color.Black)
        assertEquals(setOf(0), StretchOps.selectTargets(listOf(t), setOf(0), win(0f, 0f, 30f, 30f))[0].vertices)
        val newP = StretchOps.shift(t, setOf(0), 3f, 4f) as DrawingPrimitive.TextPrimitive
        assertEquals(13f, newP.x, 0.001f)
        assertEquals(24f, newP.y, 0.001f)
    }

    @Test
    fun fillRegionRingPointsUseFlattenedIndex() {
        val fill = DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(
                listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f)),
                listOf(Point2D(50f, 50f), Point2D(60f, 50f), Point2D(60f, 60f))
            ),
            color = Color.Black, strokeWidth = 0f
        )
        // 拍平后第 4 个点 = 第二个环的第 1 个点 (50,50)
        val targets = StretchOps.selectTargets(listOf(fill), setOf(0), win(45f, 40f, 85f, 60f))
        assertEquals(setOf(3, 4, 5), targets[0].vertices)
        val newP = StretchOps.shift(fill, setOf(3), 1f, 2f) as DrawingPrimitive.FillRegionPrimitive
        assertEquals(Point2D(0f, 0f), newP.contours[0][0])
        assertEquals(Point2D(51f, 52f), newP.contours[1][0])
    }

    @Test
    fun shiftEmptySetReturnsNull() {
        val l = line(0f, 0f, 100f, 0f)
        assertNull(StretchOps.shift(l, emptySet(), 1f, 1f))
        assertNotNull(StretchOps.vertices(l))
    }

    @Test
    fun highlightLineSingleEndpointHasVertexNoEdge() {
        val l = line(0f, 0f, 100f, 0f)
        val hl = StretchOps.highlight(listOf(l), listOf(StretchOps.Target(0, setOf(0))))
        assertEquals(listOf(Point2D(0f, 0f)), hl.vertices)
        assertTrue(hl.edges.isEmpty())
    }

    @Test
    fun highlightLineBothEndpointsHasEdge() {
        val l = line(0f, 0f, 100f, 0f)
        val hl = StretchOps.highlight(listOf(l), listOf(StretchOps.Target(0, setOf(0, 1))))
        assertEquals(listOf(Point2D(0f, 0f), Point2D(100f, 0f)), hl.vertices)
        assertEquals(listOf(Point2D(0f, 0f) to Point2D(100f, 0f)), hl.edges)
    }

    @Test
    fun highlightFreehandConnectsOnlyAdjacentSelectedPoints() {
        val fh = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(20f, 0f), Point2D(30f, 0f)),
            color = Color.Black, strokeWidth = 1f
        )
        val middle = StretchOps.highlight(listOf(fh), listOf(StretchOps.Target(0, setOf(1, 2))))
        assertEquals(listOf(Point2D(10f, 0f), Point2D(20f, 0f)), middle.vertices)
        assertEquals(listOf(Point2D(10f, 0f) to Point2D(20f, 0f)), middle.edges)

        val single = StretchOps.highlight(listOf(fh), listOf(StretchOps.Target(0, setOf(1))))
        assertEquals(listOf(Point2D(10f, 0f)), single.vertices)
        assertTrue(single.edges.isEmpty())

        val closed = fh.copy(isClosed = true)
        val wrap = StretchOps.highlight(listOf(closed), listOf(StretchOps.Target(0, setOf(0, 3))))
        assertEquals(listOf(Point2D(30f, 0f) to Point2D(0f, 0f)), wrap.edges)
    }

    @Test
    fun highlightRectTopCornersIncludesTopEdge() {
        val r = rect(0f, 0f, 100f, 50f)
        val hl = StretchOps.highlight(listOf(r), listOf(StretchOps.Target(0, setOf(0, 1))))
        assertEquals(listOf(Point2D(0f, 0f), Point2D(100f, 0f)), hl.vertices)
        assertEquals(listOf(Point2D(0f, 0f) to Point2D(100f, 0f)), hl.edges)
        // 对角两点不相邻 → 只有发光点，没有局部边
        val diagonal = StretchOps.highlight(listOf(r), listOf(StretchOps.Target(0, setOf(0, 2))))
        assertEquals(listOf(Point2D(0f, 0f), Point2D(100f, 50f)), diagonal.vertices)
        assertTrue(diagonal.edges.isEmpty())
    }

    @Test
    fun highlightSingleVertexPrimitivesHavePointNoEdge() {
        val t = DrawingPrimitive.TextPrimitive(text = "A", x = 10f, y = 20f, color = Color.Black)
        val textHl = StretchOps.highlight(listOf(t), listOf(StretchOps.Target(0, setOf(0))))
        assertEquals(listOf(Point2D(10f, 20f)), textHl.vertices)
        assertTrue(textHl.edges.isEmpty())

        val c = DrawingPrimitive.CirclePrimitive(
            centerX = 50f, centerY = 60f, endX = 70f, endY = 60f, color = Color.Black, strokeWidth = 1f
        )
        val circleHl = StretchOps.highlight(listOf(c), listOf(StretchOps.Target(0, setOf(0))))
        assertEquals(listOf(Point2D(50f, 60f)), circleHl.vertices)
        assertTrue(circleHl.edges.isEmpty())
    }

    @Test
    fun highlightFillRegionEdgesStayWithinEachRing() {
        val fill = DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(
                listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f)),
                listOf(Point2D(50f, 50f), Point2D(60f, 50f), Point2D(60f, 60f))
            ),
            color = Color.Black, strokeWidth = 0f
        )
        // 2 号点（第一环末点）与 3 号点（第二环首点）不相邻 → 只有发光点，没有边
        val cross = StretchOps.highlight(listOf(fill), listOf(StretchOps.Target(0, setOf(2, 3))))
        assertEquals(listOf(Point2D(10f, 10f), Point2D(50f, 50f)), cross.vertices)
        assertTrue(cross.edges.isEmpty())
        // 同环首尾点都选中 → 补上闭环边
        val ring = StretchOps.highlight(listOf(fill), listOf(StretchOps.Target(0, setOf(0, 2))))
        assertEquals(listOf(Point2D(0f, 0f), Point2D(10f, 10f)), ring.vertices)
        assertEquals(listOf(Point2D(10f, 10f) to Point2D(0f, 0f)), ring.edges)
    }

    @Test
    fun highlightFollowsCurrentPrimitiveStateAndSkipsInvalidTargets() {
        val l = line(0f, 0f, 100f, 0f)
        val moved = StretchOps.shift(l, setOf(0), 10f, 20f)!!
        val hl = StretchOps.highlight(
            listOf(moved, rect(0f, 0f, 100f, 50f, rotation = 0.5f)),
            listOf(StretchOps.Target(0, setOf(0, 9)), StretchOps.Target(1, setOf(0)), StretchOps.Target(5, setOf(0)))
        )
        assertEquals(listOf(Point2D(10f, 20f)), hl.vertices)
        assertTrue(hl.edges.isEmpty())
    }

    @Test
    fun arcNotStretchableByVertex() {
        val a = DrawingPrimitive.ArcPrimitive(
            centerX = 10f, centerY = 20f, rx = 15f, ry = 10f,
            rotation = 0.3f, startAngle = 0.2f, sweepAngle = 1.4f,
            color = Color.Black, strokeWidth = 1f
        )
        assertFalse(StretchOps.isStretchable(a))
        assertNull(StretchOps.vertices(a))
        assertNull(StretchOps.vertexCount(a))
        assertNull(StretchOps.shift(a, setOf(0), 5f, 5f))
        assertTrue(StretchOps.selectTargets(listOf(a), setOf(0), win(-1000f, -1000f, 1000f, 1000f)).isEmpty())
        val hl = StretchOps.highlight(listOf(a), listOf(StretchOps.Target(0, setOf(0))))
        assertTrue(hl.vertices.isEmpty())
        assertTrue(hl.edges.isEmpty())
    }

    // ─── S 拖动正交累计（复用 orthoConstrain 的会话口径） ───

    @Test
    fun stretchOrthoDragLocksDominantAxisAndDropsCrossAxisDelta() {
        val drag = StretchOrthoDrag()
        drag.begin(0f, 0f)
        // 首帧超过 8px 阈值：主方向水平 → 锁水平轴，竖直分量被丢弃
        assertEquals(20f to 0f, drag.track(20f, 3f, true, 1f))
        // 锁轴后继续斜拖：只累计轴上位移，不再产生竖直分量
        assertEquals(25f to 0f, drag.track(25f, 40f, true, 1f))
        // 反向斜拖仍锁轴
        assertEquals(15f to 0f, drag.track(15f, 20f, true, 1f))
    }

    @Test
    fun stretchOrthoDragProjectsDominantAxisBelowThreshold() {
        val drag = StretchOrthoDrag()
        drag.begin(0f, 0f)
        // 未达 8px 阈值：不锁轴，但按当前主方向投影（不产生非正交残余）
        assertEquals(3f to 0f, drag.track(3f, 1f, true, 1f))
        // 累计超过阈值：定轴为水平并锁死
        assertEquals(10f to 0f, drag.track(10f, 2f, true, 1f))
        assertEquals(10f to 0f, drag.track(10f, 30f, true, 1f))
    }

    @Test
    fun stretchOrthoDragFreeWhenOrthoDisabled() {
        val drag = StretchOrthoDrag()
        drag.begin(10f, 10f)
        // 正交关闭：原样返回相对按下点的自由位移（不受画布缩放影响）
        assertEquals(5f to -3f, drag.track(15f, 7f, false, 2f))
        assertEquals(-4f to 12f, drag.track(6f, 22f, false, 2f))
    }

    @Test
    fun stretchOrthoDragBeginStartsNewSession() {
        val drag = StretchOrthoDrag()
        drag.begin(0f, 0f)
        assertEquals(30f to 0f, drag.track(30f, 2f, true, 1f))
        // 再次按下 = 新会话：主方向改判竖直，轴的旧锁定不延续
        drag.begin(0f, 0f)
        assertEquals(0f to 30f, drag.track(2f, 30f, true, 1f))
        // reset 后也重新起会话
        drag.reset()
        drag.begin(0f, 0f)
        assertEquals(0f to 12f, drag.track(1f, 12f, true, 1f))
    }

    // ─── 多段线 S 拉伸 ───────────────────────────────────────

    private fun polyline(
        verts: List<Pair<Float, Float>>,
        bulges: List<Float> = emptyList(),
        closed: Boolean = false
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = verts.map { Point2D(it.first, it.second) },
        bulges = bulges,
        isClosed = closed,
        color = Color.Red,
        strokeWidth = 3f,
        layerId = 2
    )

    @Test
    fun polylineIsStretchableAndVerticesEqualPoints() {
        val p = polyline(listOf(0f to 0f, 50f to 0f, 100f to 0f))
        assertTrue(StretchOps.isStretchable(p))
        assertEquals(p.vertices, StretchOps.vertices(p))
        assertEquals(3, StretchOps.vertexCount(p))
    }

    @Test
    fun polylineSelectTargetsInsideWindow() {
        val p = polyline(listOf(0f to 0f, 50f to 0f, 100f to 0f))
        val targets = StretchOps.selectTargets(listOf(p), setOf(0), win(40f, -5f, 60f, 5f))
        assertEquals(1, targets.size)
        assertEquals(setOf(1), targets[0].vertices)
    }

    @Test
    fun polylineShiftMovesOnlySelectedVerticesAndKeepsBulges() {
        val p = polyline(listOf(0f to 0f, 50f to 0f, 100f to 0f), listOf(0.5f, 0.25f, 0f))
        val out = StretchOps.shift(p, setOf(1), 10f, 30f) as DrawingPrimitive.PolylinePrimitive
        assertEquals(
            listOf(Point2D(0f, 0f), Point2D(60f, 30f), Point2D(100f, 0f)),
            out.vertices
        )
        assertEquals(listOf(0.5f, 0.25f, 0f), out.bulges)
        assertEquals(3f, out.strokeWidth, 0f)
        assertEquals(2, out.layerId)
        assertEquals(Color.Red, out.color)
    }

    @Test
    fun polylineHighlightAddsClosingEdgeWhenBothSelected() {
        val p = polyline(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), closed = true)
        val hl = StretchOps.highlight(listOf(p), listOf(StretchOps.Target(0, setOf(0, 3))))
        assertEquals(2, hl.vertices.size)
        assertTrue(hl.edges.any { it.first == Point2D(0f, 10f) && it.second == Point2D(0f, 0f) })
    }

    @Test
    fun polylineShiftEmptySetReturnsNull() {
        val p = polyline(listOf(0f to 0f, 10f to 0f))
        assertNull(StretchOps.shift(p, emptySet(), 5f, 5f))
    }
}
