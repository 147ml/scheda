package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * 「连成多段线」单测：
 *  - 直线/直线链：两直线、三直线共享顶点去重、需翻转的第二条直线；
 *  - 混合链：直线 + 正圆弧（半圆 bulge）、反向圆弧取反 bulge、开放多段线 + 直线、翻转开放多段线的 bulge 逆向；
 *  - 闭合环：四条直线闭环、含圆弧闭合段闭环；
 *  - 拒绝：分叉（端点 ≥2 候选）、不连通多分量、椭圆弧/闭合多段线/手绘/文字/块等不可连接类型；
 *  - 容差边界（≤ tol 配对、超过 tol 拒绝、0 容差仅精确重合）、样式取选区最前图元；
 *  - `canJoinPolyline` 按钮显隐条件。
 */
class PolylineJoinTest {

    private val styleColor = Color(0xFF123456)
    private val otherColor = Color(0xFFABCDEF)
    private val styleLine = LineStyle(LineType.DASHED, 9f, 4f)

    private fun line(
        x1: Float, y1: Float, x2: Float, y2: Float,
        color: Color = otherColor,
        strokeWidth: Float = 2f,
        layerId: Int = 1,
        lineStyle: LineStyle = LineStyle(),
        lineScaleFactor: Float = 1f
    ) = DrawingPrimitive.LinePrimitive(
        startX = x1, startY = y1, endX = x2, endY = y2,
        color = color, strokeWidth = strokeWidth, layerId = layerId,
        lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun arc(
        cx: Float, cy: Float, r: Float,
        startAngle: Float, sweepAngle: Float,
        rx: Float = r, ry: Float = r,
        color: Color = otherColor
    ) = DrawingPrimitive.ArcPrimitive(
        centerX = cx, centerY = cy, rx = rx, ry = ry, rotation = 0f,
        startAngle = startAngle, sweepAngle = sweepAngle,
        color = color, strokeWidth = 2f
    )

    private fun poly(
        pts: List<Pair<Float, Float>>,
        closed: Boolean = false,
        bulges: List<Float> = emptyList(),
        color: Color = otherColor
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = pts.map { Point2D(it.first, it.second) },
        bulges = if (bulges.isEmpty()) List(pts.size) { 0f } else bulges,
        isClosed = closed,
        color = color, strokeWidth = 2f
    )

    private fun assertPt(pt: Point2D, x: Float, y: Float, tol: Float = 1e-2f) {
        assertEquals("x", x, pt.x, tol)
        assertEquals("y", y, pt.y, tol)
    }

    private fun success(outcome: JoinOutcome): DrawingPrimitive.PolylinePrimitive {
        assertTrue("expected Success, got $outcome", outcome is JoinOutcome.Success)
        return (outcome as JoinOutcome.Success).polyline
    }

    private fun failureReason(outcome: JoinOutcome): String {
        assertTrue("expected Failure, got $outcome", outcome is JoinOutcome.Failure)
        return (outcome as JoinOutcome.Failure).reason
    }

    @Test
    fun twoConnectedLinesJoinOpen() {
        val out = success(PolylineJoin.join(listOf(
            line(0f, 0f, 10f, 0f),
            line(10f, 0f, 20f, 5f)
        ), 0.01f))
        assertFalse(out.isClosed)
        assertEquals(3, out.vertices.size)
        assertEquals(3, out.bulges.size)
        assertPt(out.vertices[0], 0f, 0f)
        assertPt(out.vertices[1], 10f, 0f)
        assertPt(out.vertices[2], 20f, 5f)
        assertEquals(listOf(0f, 0f, 0f), out.bulges)
    }

    @Test
    fun reversedSecondLineIsFlipped() {
        // 第二条直线方向反过来（起点在右、终点在接点），串联时必须翻转
        val out = success(PolylineJoin.join(listOf(
            line(0f, 0f, 10f, 0f),
            line(20f, 0f, 10f, 0f)
        ), 0.01f))
        assertFalse(out.isClosed)
        assertEquals(3, out.vertices.size)
        assertPt(out.vertices[0], 0f, 0f)
        assertPt(out.vertices[1], 10f, 0f)
        assertPt(out.vertices[2], 20f, 0f)
        assertEquals(listOf(0f, 0f, 0f), out.bulges)
    }

    @Test
    fun threeLinesWithSharedVertexDedupe() {
        val out = success(PolylineJoin.join(listOf(
            line(0f, 0f, 10f, 0f),
            line(10f, 0f, 10f, 10f),
            line(10f, 10f, 20f, 10f)
        ), 0.01f))
        assertFalse(out.isClosed)
        assertEquals(4, out.vertices.size)
        assertPt(out.vertices[0], 0f, 0f)
        assertPt(out.vertices[1], 10f, 0f)
        assertPt(out.vertices[2], 10f, 10f)
        assertPt(out.vertices[3], 20f, 10f)
        assertEquals(listOf(0f, 0f, 0f, 0f), out.bulges)
    }

    @Test
    fun openPolylineAndLineJoinPreservesBulges() {
        val p = poly(
            listOf(0f to 0f, 10f to 0f, 10f to 10f),
            closed = false,
            bulges = listOf(0f, 1f, 0f)
        )
        val out = success(PolylineJoin.join(listOf(p, line(10f, 10f, 20f, 10f)), 0.01f))
        assertFalse(out.isClosed)
        assertEquals(4, out.vertices.size)
        assertPt(out.vertices[0], 0f, 0f)
        assertPt(out.vertices[1], 10f, 0f)
        assertPt(out.vertices[2], 10f, 10f)
        assertPt(out.vertices[3], 20f, 10f)
        assertEquals(listOf(0f, 1f, 0f, 0f), out.bulges)
    }

    @Test
    fun flippedOpenPolylineNegatesAndReversesBulges() {
        val p = poly(
            listOf(0f to 0f, 10f to 0f, 10f to 10f),
            closed = false,
            bulges = listOf(0f, 1f, 0f)
        )
        val out = success(PolylineJoin.join(listOf(line(20f, 10f, 10f, 10f), p), 0.01f))
        assertFalse(out.isClosed)
        assertEquals(4, out.vertices.size)
        assertPt(out.vertices[0], 20f, 10f)
        assertPt(out.vertices[1], 10f, 10f)
        assertPt(out.vertices[2], 10f, 0f)
        assertPt(out.vertices[3], 0f, 0f)
        // 原段 (10,0)->(10,10) bulge=+1，翻转后 (10,10)->(10,0) 应为 -1
        assertEquals(listOf(0f, -1f, 0f, 0f), out.bulges)
    }

    @Test
    fun lineAndSemicircleArcJoinKeepsBulge() {
        // 圆心 (15,0) r=5：startAngle=π → (10,0)；sweep=+π → endAngle=2π → (20,0)，bulge=+1
        val out = success(PolylineJoin.join(listOf(
            line(0f, 0f, 10f, 0f),
            arc(15f, 0f, 5f, PI.toFloat(), PI.toFloat())
        ), 0.01f))
        assertFalse(out.isClosed)
        assertEquals(3, out.vertices.size)
        assertEquals(3, out.bulges.size)
        assertPt(out.vertices[0], 0f, 0f)
        assertPt(out.vertices[1], 10f, 0f)
        assertPt(out.vertices[2], 20f, 0f, 0.05f)
        assertEquals(0f, out.bulges[0], 1e-4f)
        assertEquals(1f, out.bulges[1], 1e-4f)
        assertEquals(0f, out.bulges[2], 1e-4f)
        val spec = PolylineMath.segmentArc(out.vertices[1], out.vertices[2], out.bulges[1])
        assertTrue("合并后的弧段应可重建", spec != null)
    }

    @Test
    fun reversedArcFlipsBulgeSign() {
        // 直线在右、圆弧在左；链从直线自由端出发反向接入圆弧，圆弧 bulge 取反
        val out = success(PolylineJoin.join(listOf(
            line(20f, 0f, 30f, 0f),
            arc(15f, 0f, 5f, PI.toFloat(), PI.toFloat())
        ), 0.01f))
        assertFalse(out.isClosed)
        assertEquals(3, out.vertices.size)
        assertPt(out.vertices[0], 30f, 0f)
        assertPt(out.vertices[1], 20f, 0f, 0.05f)
        assertPt(out.vertices[2], 10f, 0f, 0.05f)
        assertEquals(0f, out.bulges[0], 1e-4f)
        assertEquals(-1f, out.bulges[1], 1e-4f)
        assertEquals(0f, out.bulges[2], 1e-4f)
    }

    @Test
    fun closedLoopSetsIsClosed() {
        val out = success(PolylineJoin.join(listOf(
            line(0f, 0f, 10f, 0f),
            line(10f, 0f, 10f, 10f),
            line(10f, 10f, 0f, 10f),
            line(0f, 10f, 0f, 0f)
        ), 0.01f))
        assertTrue(out.isClosed)
        assertEquals(4, out.vertices.size)
        assertEquals(4, out.bulges.size)
        assertPt(out.vertices[0], 0f, 0f)
        assertPt(out.vertices[1], 10f, 0f)
        assertPt(out.vertices[2], 10f, 10f)
        assertPt(out.vertices[3], 0f, 10f)
        assertEquals(listOf(0f, 0f, 0f, 0f), out.bulges)
    }

    @Test
    fun closedLoopWithArcKeepsBulgeOnClosingSegment() {
        // (0,0)->(10,0)->(10,10)，圆弧 (10,10)->(0,0)：圆心 (10,0) r=10，start=π/2, sweep=+π/2
        val quarter = kotlin.math.tan(PI / 8.0).toFloat()
        val out = success(PolylineJoin.join(listOf(
            line(0f, 0f, 10f, 0f),
            line(10f, 0f, 10f, 10f),
            arc(10f, 0f, 10f, (PI / 2).toFloat(), (PI / 2).toFloat())
        ), 0.05f))
        assertTrue(out.isClosed)
        assertEquals(3, out.vertices.size)
        assertEquals(3, out.bulges.size)
        assertPt(out.vertices[0], 0f, 0f)
        assertPt(out.vertices[1], 10f, 0f)
        assertPt(out.vertices[2], 10f, 10f, 0.05f)
        assertEquals(0f, out.bulges[0], 1e-4f)
        assertEquals(0f, out.bulges[1], 1e-4f)
        assertEquals(quarter, out.bulges[2], 1e-3f)
    }

    @Test
    fun branchAtVertexFailsWithReason() {
        val outcome = PolylineJoin.join(listOf(
            line(0f, 0f, 5f, 5f),
            line(5f, 5f, 10f, 5f),
            line(5f, 5f, 5f, 10f)
        ), 0.01f)
        assertEquals(PolylineJoin.FAIL_BRANCH, failureReason(outcome))
    }

    @Test
    fun disconnectedComponentsFail() {
        // 两条互不相接的直线 → 两个连通分量
        assertEquals(
            PolylineJoin.FAIL_DISCONNECTED,
            failureReason(PolylineJoin.join(listOf(
                line(0f, 0f, 10f, 0f),
                line(0f, 10f, 10f, 10f)
            ), 0.01f))
        )
        // 一条已连好的两直线链 + 一条孤立直线 → 仍有未覆盖分量
        assertEquals(
            PolylineJoin.FAIL_DISCONNECTED,
            failureReason(PolylineJoin.join(listOf(
                line(0f, 0f, 10f, 0f),
                line(10f, 0f, 20f, 0f),
                line(0f, 10f, 10f, 10f)
            ), 0.01f))
        )
    }

    @Test
    fun toleranceBoundaryAndStyleFromFirstSelected() {
        val styledFirst = line(
            0f, 0f, 10f, 0f,
            color = styleColor, strokeWidth = 3.5f, layerId = 9,
            lineStyle = styleLine, lineScaleFactor = 1.75f
        )
        // 间隙 0.0625（1/16，float 精确可表示）
        val second = line(10.0625f, 0f, 20f, 0f, color = otherColor)
        val ok = success(PolylineJoin.join(listOf(styledFirst, second), 0.0625f))
        assertEquals(3, ok.vertices.size)
        assertPt(ok.vertices[1], 10f, 0f) // 保留首个图元的接点
        assertPt(ok.vertices[2], 20f, 0f)
        // 样式取选区最靠前图元
        assertEquals(styleColor, ok.color)
        assertEquals(3.5f, ok.strokeWidth, 0f)
        assertEquals(9, ok.layerId)
        assertEquals(styleLine, ok.lineStyle)
        assertEquals(1.75f, ok.lineScaleFactor, 0f)

        // 容差小一点：间隙超过 tol → 不连
        assertEquals(
            PolylineJoin.FAIL_DISCONNECTED,
            failureReason(PolylineJoin.join(listOf(styledFirst, second), 0.0624f))
        )

        // 零容差：精确重合可连，微小间隙不可连
        val exact = success(PolylineJoin.join(listOf(
            line(0f, 0f, 10f, 0f),
            line(10f, 0f, 20f, 0f)
        ), 0f))
        assertEquals(3, exact.vertices.size)
        assertEquals(
            PolylineJoin.FAIL_DISCONNECTED,
            failureReason(PolylineJoin.join(listOf(
                line(0f, 0f, 10f, 0f),
                line(10.001f, 0f, 20f, 0f)
            ), 0f))
        )
    }

    @Test
    fun nonJoinableTypesAreRejected() {
        val bad = listOf<DrawingPrimitive>(
            // 椭圆弧
            arc(0f, 0f, 10f, 0f, PI.toFloat(), rx = 10f, ry = 5f),
            // 闭合多段线
            poly(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), closed = true),
            // 手绘
            DrawingPrimitive.FreehandPath(
                points = listOf(Point2D(0f, 0f), Point2D(10f, 0f)),
                color = otherColor, strokeWidth = 2f
            ),
            // 文字
            DrawingPrimitive.TextPrimitive("T", 0f, 0f, color = otherColor, strokeWidth = 2f),
            // 块引用
            DrawingPrimitive.BlockRefPrimitive("block", 0f, 0f, color = otherColor, strokeWidth = 2f)
        )
        for (badPrim in bad) {
            // 单独输入与混在合法直线旁都应拒绝（不做静默跳过）
            assertEquals(
                PolylineJoin.FAIL_UNSUPPORTED,
                failureReason(PolylineJoin.join(listOf(badPrim), 0.01f))
            )
            assertEquals(
                PolylineJoin.FAIL_UNSUPPORTED,
                failureReason(PolylineJoin.join(listOf(line(0f, 0f, 10f, 0f), badPrim), 0.01f))
            )
        }
    }

    @Test
    fun invalidToleranceAndEmptyInputFail() {
        assertEquals(
            PolylineJoin.FAIL_DISCONNECTED,
            failureReason(PolylineJoin.join(emptyList(), 0.1f))
        )
        val two = listOf(line(0f, 0f, 10f, 0f), line(10f, 0f, 20f, 0f))
        assertEquals(
            PolylineJoin.FAIL_INVALID_TOLERANCE,
            failureReason(PolylineJoin.join(two, -0.1f))
        )
        assertEquals(
            PolylineJoin.FAIL_INVALID_TOLERANCE,
            failureReason(PolylineJoin.join(two, Float.NaN))
        )
    }

    @Test
    fun canJoinPolylineConditions() {
        val line = line(0f, 0f, 10f, 0f)
        val circleArc = arc(0f, 0f, 5f, 0f, PI.toFloat())
        val ellipseArc = arc(0f, 0f, 10f, 0f, PI.toFloat(), rx = 10f, ry = 5f)
        val openPoly = poly(listOf(0f to 0f, 10f to 0f))
        val closedPoly = poly(listOf(0f to 0f, 10f to 0f, 10f to 10f), closed = true)
        val freehand = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(10f, 0f)),
            color = otherColor, strokeWidth = 2f
        )
        val text = DrawingPrimitive.TextPrimitive("T", 0f, 0f, color = otherColor, strokeWidth = 2f)
        val block = DrawingPrimitive.BlockRefPrimitive("block", 0f, 0f, color = otherColor, strokeWidth = 2f)
        val prims = listOf<DrawingPrimitive>(
            line, circleArc, ellipseArc, openPoly, closedPoly, freehand, text, block
        )

        assertFalse(PolylineJoin.canJoinPolyline(prims, emptySet()))
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0)))
        assertTrue(PolylineJoin.canJoinPolyline(prims, setOf(0, 1)))
        assertTrue(PolylineJoin.canJoinPolyline(prims, setOf(0, 3)))
        assertTrue(PolylineJoin.canJoinPolyline(prims, setOf(1, 3)))
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0, 2))) // 椭圆弧
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0, 4))) // 闭合多段线
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0, 5))) // 手绘
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0, 6))) // 文字
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0, 7))) // 块
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0, 1, 2))) // 混入一个不可连接
        assertFalse(PolylineJoin.canJoinPolyline(prims, setOf(0, 99))) // 下标越界
    }
}
