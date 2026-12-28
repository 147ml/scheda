package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

/**
 * TrimGeometry 多段线 TR/EX 单测（直段目标 + 弧段目标解锁；多段线作边界含弧段求交）。
 *
 * 覆盖：
 *  - 目标门禁：多段线（含弧段）可 TR/EX（EX 仅开放），去掉全直段门禁；
 *  - cutCurvesOf：直段 Seg（含闭合段）、弧段 EllipticArc、退化忽略；
 *  - TR：开放剪头/剪尾/剪中拆 2、顶点去重、闭合→一条开放多段线（含跨 seam）；
 *  - TR 弧段：剪在弧上按剩余扫角重算 bulge、切点落弧端点/顶点不重复、闭合含弧→开放、弧×弧边界、近满圆拒绝；
 *  - EX：端点替换为最近边界 Q（直段射线/弧扫角/环边界取近）、两端比短、退化拒绝；
 *  - 多段线作边界剪直线/圆弧（含弧多段线 EllipticArc 边界与 ellipseEllipseHits）；
 *  - 样式保留、原对象不变、退化/eps 过大返回 null。
 */
class PolylineTrimExtendTest {

    private val testStyle = LineStyle(LineType.DASHED, dashLength = 10f, gapLength = 4f)

    private fun eps(): Float = TrimGeometry.epsLen(100f)

    private fun poly(
        vertices: List<Pair<Float, Float>>,
        bulges: List<Float> = emptyList(),
        isClosed: Boolean = false,
        color: Color = Color.Red,
        strokeWidth: Float = 2.5f,
        layerId: Int = 3,
        lineStyle: LineStyle = testStyle,
        lineScaleFactor: Float = 1.7f
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = vertices.map { Point2D(it.first, it.second) },
        bulges = bulges,
        isClosed = isClosed,
        color = color,
        strokeWidth = strokeWidth,
        layerId = layerId,
        lineStyle = lineStyle,
        lineScaleFactor = lineScaleFactor
    )

    private fun seg(ax: Float, ay: Float, bx: Float, by: Float, owner: Int = 0) =
        TrimGeometry.CutCurve.Seg(Point2D(ax, ay), Point2D(bx, by), owner)

    private fun dist(a: Point2D, b: Point2D): Double =
        hypot(a.x.toDouble() - b.x.toDouble(), a.y.toDouble() - b.y.toDouble())

    private fun assertPoint(x: Float, y: Float, p: Point2D, delta: Float = 0.05f) {
        assertEquals("x", x, p.x, delta)
        assertEquals("y", y, p.y, delta)
    }

    private fun assertPoints(expected: List<Pair<Float, Float>>, actual: List<Point2D>, delta: Float = 0.05f) {
        assertEquals("点数", expected.size, actual.size)
        for (i in expected.indices) {
            assertPoint(expected[i].first, expected[i].second, actual[i], delta)
        }
    }

    private fun assertStyle(p: DrawingPrimitive) {
        assertEquals(Color.Red, p.color)
        assertEquals(2.5f, p.strokeWidth, 1e-4f)
        assertEquals(3, p.layerId)
        assertEquals(testStyle, p.lineStyle)
        assertEquals(1.7f, p.lineScaleFactor, 1e-4f)
    }

    private fun polyResult(p: DrawingPrimitive): DrawingPrimitive.PolylinePrimitive =
        p as DrawingPrimitive.PolylinePrimitive

    private fun openBent() = poly(
        listOf(0f to 0f, 100f to 0f, 100f to 60f)
    )

    private fun closedSquare() = poly(
        listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f),
        isClosed = true
    )

    // ─── 1. 目标/边界类型 ─────────────────────────────────

    @Test
    fun isTrimTargetAcceptsOpenClosedStraightAndArcPolylines() {
        assertTrue(TrimGeometry.isTrimTarget(openBent()))
        assertTrue(TrimGeometry.isTrimTarget(closedSquare()))
        assertTrue(TrimGeometry.isTrimTarget(poly(listOf(0f to 0f, 100f to 0f))))
        // 含非零 bulge 的多段线解锁为 TR 目标（开放/闭合均可）
        assertTrue(TrimGeometry.isTrimTarget(poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(1f, 0f))))
        assertTrue(
            TrimGeometry.isTrimTarget(
                poly(listOf(0f to 0f, 100f to 0f, 100f to 100f), bulges = listOf(0f, 0.5f, 0f), isClosed = true)
            )
        )
        // 退化/非法
        assertFalse(TrimGeometry.isTrimTarget(poly(listOf(0f to 0f))))
        assertFalse(TrimGeometry.isTrimTarget(poly(listOf(0f to 0f, 0f to 0f))))
        assertFalse(TrimGeometry.isTrimTarget(poly(listOf(0f to 0f, Float.NaN to 100f))))
        assertFalse(TrimGeometry.isTrimTarget(poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(Float.NaN, 0f))))
    }

    @Test
    fun isExtendableTargetAcceptsOpenStraightAndArcPolylines() {
        assertTrue(TrimGeometry.isExtendableTarget(poly(listOf(0f to 0f, 100f to 0f))))
        assertTrue(TrimGeometry.isExtendableTarget(openBent()))
        // 显式闭合（哪怕 2 点 normalize 会降开放）不算 EX 目标
        assertFalse(TrimGeometry.isExtendableTarget(closedSquare()))
        assertFalse(
            TrimGeometry.isExtendableTarget(
                poly(listOf(0f to 0f, 100f to 0f), isClosed = true)
            )
        )
        // 开放含弧多段线可 EX
        assertTrue(
            TrimGeometry.isExtendableTarget(
                poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(1f, 0f))
            )
        )
        // 闭合含弧仍不可 EX
        assertFalse(
            TrimGeometry.isExtendableTarget(
                poly(listOf(0f to 0f, 100f to 0f, 100f to 100f), bulges = listOf(0f, 0.5f, 0f), isClosed = true)
            )
        )
        assertFalse(TrimGeometry.isExtendableTarget(poly(listOf(0f to 0f))))
        assertFalse(TrimGeometry.isExtendableTarget(poly(listOf(0f to 0f, Float.POSITIVE_INFINITY to 1f))))
    }

    @Test
    fun cutCurvesOfStraightPolylineEmitsSegsIncludingClosingSegment() {
        val openCurves = TrimGeometry.cutCurvesOf(openBent(), 7)
        assertEquals(2, openCurves.size)
        val s0 = openCurves[0] as TrimGeometry.CutCurve.Seg
        val s1 = openCurves[1] as TrimGeometry.CutCurve.Seg
        assertEquals(7, s0.ownerIndex)
        assertPoint(0f, 0f, s0.a)
        assertPoint(100f, 0f, s0.b)
        assertPoint(100f, 0f, s1.a)
        assertPoint(100f, 60f, s1.b)

        val closedCurves = TrimGeometry.cutCurvesOf(closedSquare(), 9)
        assertEquals(4, closedCurves.size)
        assertTrue(closedCurves.all { it is TrimGeometry.CutCurve.Seg && it.ownerIndex == 9 })
        val closing = closedCurves[3] as TrimGeometry.CutCurve.Seg
        assertPoint(0f, 100f, closing.a)
        assertPoint(0f, 0f, closing.b)
    }

    @Test
    fun cutCurvesOfBulgePolylineEmitsEllipticArcAndSeg() {
        // A(0,0)→B(100,0) bulge=+1：半圆，圆心 (50,0)、R=50、start=π、sweep=+π
        val p = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 100f),
            bulges = listOf(1f, 0f, 0f)
        )
        val curves = TrimGeometry.cutCurvesOf(p, 5)
        assertEquals(2, curves.size)
        val arc = curves[0] as TrimGeometry.CutCurve.EllipticArc
        assertEquals(5, arc.ownerIndex)
        assertEquals(50f, arc.cx, 0.05f)
        assertEquals(0f, arc.cy, 0.05f)
        assertEquals(50f, arc.rx, 0.05f)
        assertEquals(50f, arc.ry, 0.05f)
        assertEquals(0f, arc.rotation, 1e-4f)
        assertEquals(PI.toFloat(), arc.start, 0.01f)
        assertEquals(PI.toFloat(), arc.sweep, 0.01f)
        val seg = curves[1] as TrimGeometry.CutCurve.Seg
        assertPoint(100f, 0f, seg.a)
        assertPoint(100f, 100f, seg.b)
    }

    @Test
    fun cutCurvesOfDegeneratePolylineReturnsEmpty() {
        assertEquals(0, TrimGeometry.cutCurvesOf(poly(listOf(0f to 0f)), 0).size)
        assertEquals(0, TrimGeometry.cutCurvesOf(poly(listOf(0f to 0f, 0f to 0f)), 0).size)
        assertEquals(
            0,
            TrimGeometry.cutCurvesOf(poly(listOf(0f to 0f, Float.NaN to 0f)), 0).size
        )
        assertEquals(
            0,
            TrimGeometry.cutCurvesOf(
                poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(Float.NaN, 0f)), 0
            ).size
        )
    }

    // ─── 2. TR 开放 ───────────────────────────────────────

    @Test
    fun openHeadTrimKeepsCutPointToEndAndPreservesStyle() {
        val target = openBent()
        val snapshot = target.copy()
        val out = TrimGeometry.trimAt(
            target, Point2D(20f, 0f), listOf(seg(40f, -10f, 40f, 10f)), eps()
        )!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(listOf(40f to 0f, 100f to 0f, 100f to 60f), r.vertices)
        assertTrue(r.bulges.all { abs(it) < 1e-4f })
        assertStyle(r)
        assertPoints(listOf(0f to 0f, 40f to 0f), out.removedPreview)
        assertEquals(snapshot, target)
    }

    @Test
    fun openTailTrimKeepsHeadAndCutPoint() {
        val target = openBent()
        val out = TrimGeometry.trimAt(
            target, Point2D(100f, 50f), listOf(seg(90f, 30f, 110f, 30f)), eps()
        )!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(listOf(0f to 0f, 100f to 0f, 100f to 30f), r.vertices)
        assertStyle(r)
        assertPoints(listOf(100f to 30f, 100f to 60f), out.removedPreview)
    }

    @Test
    fun openMiddleTrimSplitsIntoTwoPolylines() {
        val target = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 60f, 200f to 60f)
        )
        val cuts = listOf(seg(40f, -10f, 40f, 10f), seg(160f, 50f, 160f, 70f))
        val out = TrimGeometry.trimAt(target, Point2D(100f, 30f), cuts, eps())!!
        assertEquals(2, out.replacements.size)
        val left = polyResult(out.replacements[0])
        val right = polyResult(out.replacements[1])
        assertFalse(left.isClosed)
        assertFalse(right.isClosed)
        assertPoints(listOf(0f to 0f, 40f to 0f), left.vertices)
        assertPoints(listOf(160f to 60f, 200f to 60f), right.vertices)
        assertStyle(left)
        assertStyle(right)
        assertPoints(
            listOf(40f to 0f, 100f to 0f, 100f to 60f, 160f to 60f),
            out.removedPreview
        )
    }

    @Test
    fun cutAtVertexDoesNotDuplicate() {
        val target = openBent()
        // 斜线穿过顶点 (100,0)：相邻两段都报到同一点，吸附顶点并去重为单切点
        val diagonal = listOf(seg(50f, -50f, 150f, 50f))
        val headOut = TrimGeometry.trimAt(target, Point2D(50f, 0f), diagonal, eps())!!
        val keptTail = polyResult(headOut.replacements[0])
        assertEquals(1, headOut.replacements.size)
        assertPoints(listOf(100f to 0f, 100f to 60f), keptTail.vertices)

        val tailOut = TrimGeometry.trimAt(target, Point2D(100f, 40f), diagonal, eps())!!
        val keptHead = polyResult(tailOut.replacements[0])
        assertEquals(1, tailOut.replacements.size)
        assertPoints(listOf(0f to 0f, 100f to 0f), keptHead.vertices)
    }

    @Test
    fun singleCutHeadAndTailTrimPickSideByClick() {
        val target = poly(listOf(0f to 0f, 100f to 0f))
        val cuts = listOf(seg(40f, -10f, 40f, 10f))
        val headClick = TrimGeometry.trimAt(target, Point2D(20f, 0f), cuts, eps())!!
        assertPoints(
            listOf(40f to 0f, 100f to 0f),
            polyResult(headClick.replacements[0]).vertices
        )
        assertPoints(listOf(0f to 0f, 40f to 0f), headClick.removedPreview)

        val tailClick = TrimGeometry.trimAt(target, Point2D(60f, 0f), cuts, eps())!!
        assertPoints(
            listOf(0f to 0f, 40f to 0f),
            polyResult(tailClick.replacements[0]).vertices
        )
        assertPoints(listOf(40f to 0f, 100f to 0f), tailClick.removedPreview)
    }

    @Test
    fun noCutsReturnsNullAndDoesNotDeleteTarget() {
        val target = openBent()
        assertNull(
            TrimGeometry.trimAt(
                target, Point2D(20f, 0f), listOf(seg(60f, 50f, 60f, 70f)), eps()
            )
        )
        assertNull(TrimGeometry.trimAt(target, Point2D(20f, 0f), emptyList(), eps()))
        // 点击不在目标上
        assertNull(
            TrimGeometry.trimAt(
                target, Point2D(20f, 50f), listOf(seg(40f, -10f, 40f, 10f)), eps()
            )
        )
    }

    // ─── 3. TR 闭合 ───────────────────────────────────────

    @Test
    fun closedWithOneCutReturnsNull() {
        val square = closedSquare()
        val oneCut = listOf(seg(50f, -10f, 50f, 10f))
        assertNull(TrimGeometry.trimAt(square, Point2D(25f, 0f), oneCut, eps()))
    }

    @Test
    fun closedTrimProducesSingleOpenPolyline() {
        val square = closedSquare()
        // 一条竖直边界同时切底边 (50,0) 与顶边 (50,100)
        val cuts = listOf(seg(50f, -10f, 50f, 110f))
        val out = TrimGeometry.trimAt(square, Point2D(100f, 50f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(
            listOf(50f to 100f, 0f to 100f, 0f to 0f, 50f to 0f),
            r.vertices
        )
        assertStyle(r)
        assertPoints(
            listOf(50f to 0f, 100f to 0f, 100f to 100f, 50f to 100f),
            out.removedPreview
        )
    }

    @Test
    fun closedTrimAcrossSeamKeepsComplementaryPiece() {
        val square = closedSquare()
        val cuts = listOf(seg(50f, -10f, 50f, 110f))
        val out = TrimGeometry.trimAt(square, Point2D(25f, 0f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(
            listOf(50f to 0f, 100f to 0f, 100f to 100f, 50f to 100f),
            r.vertices
        )
        assertStyle(r)
        assertPoints(
            listOf(50f to 100f, 0f to 100f, 0f to 0f, 50f to 0f),
            out.removedPreview
        )
    }

    @Test
    fun closedTwoCutsOnSameEdgeKeepsWrappedArc() {
        val square = closedSquare()
        // 两条水平边界都只切左侧闭合边（last→first）：y=75 与 y=25
        val cuts = listOf(
            seg(-10f, 75f, 10f, 75f),
            seg(-10f, 25f, 10f, 25f)
        )
        val out = TrimGeometry.trimAt(square, Point2D(0f, 50f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(
            listOf(0f to 25f, 0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f, 0f to 75f),
            r.vertices
        )
        assertPoints(listOf(0f to 75f, 0f to 25f), out.removedPreview)
    }

    // ─── 4. 多段线作边界（直段 + 弧段） ────────────────────

    @Test
    fun straightPolylineAsBoundaryTrimsLine() {
        val boundaryPoly = poly(listOf(50f to -50f, 50f to 50f))
        val curves = TrimGeometry.cutCurvesOf(boundaryPoly, 9)
        assertEquals(1, curves.size)
        val target = DrawingPrimitive.LinePrimitive(
            startX = 0f, startY = 0f, endX = 100f, endY = 0f,
            color = Color.Black, strokeWidth = 2f
        )
        val out = TrimGeometry.trimAt(target, Point2D(10f, 0f), curves, eps())!!
        assertEquals(1, out.replacements.size)
        val line = out.replacements[0] as DrawingPrimitive.LinePrimitive
        assertEquals(50f, line.startX, 0.05f)
        assertEquals(0f, line.startY, 0.05f)
        assertEquals(100f, line.endX, 0.05f)
        assertEquals(0f, line.endY, 0.05f)
        assertPoints(listOf(0f to 0f, 50f to 0f), out.removedPreview)
    }

    @Test
    fun arcPolylineAsBoundaryTrimsLine() {
        // 含弧多段线：A(0,0)→B(100,0) bulge=+1（圆心上半圆），另一段直线 B→C
        val arcPoly = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 100f),
            bulges = listOf(1f, 0f, 0f)
        )
        val curves = TrimGeometry.cutCurvesOf(arcPoly, 3)
        val target = DrawingPrimitive.LinePrimitive(
            startX = 50f, startY = -100f, endX = 50f, endY = 100f,
            color = Color.Black, strokeWidth = 2f
        )
        // 竖线与半圆交于 (50,-50)，点击上半段（y=-90）剪头
        val out = TrimGeometry.trimAt(target, Point2D(50f, -90f), curves, eps())!!
        assertEquals(1, out.replacements.size)
        val line = out.replacements[0] as DrawingPrimitive.LinePrimitive
        assertEquals(50f, line.startX, 0.05f)
        assertEquals(-50f, line.startY, 0.05f)
        assertEquals(50f, line.endX, 0.05f)
        assertEquals(100f, line.endY, 0.05f)
        assertPoints(listOf(50f to -100f, 50f to -50f), out.removedPreview)
    }

    @Test
    fun arcPolylineAsBoundaryTrimsArcTargetViaEllipseEllipseHits() {
        val arcPoly = poly(
            listOf(0f to 0f, 100f to 0f),
            bulges = listOf(1f, 0f)
        )
        val curves = TrimGeometry.cutCurvesOf(arcPoly, 4)
        // 目标圆弧：圆心 (0,0)、R=50、右半圆（-90°→+90°）
        val target = DrawingPrimitive.ArcPrimitive(
            centerX = 0f, centerY = 0f, rx = 50f, ry = 50f,
            rotation = 0f,
            startAngle = (-PI / 2.0).toFloat(),
            sweepAngle = PI.toFloat(),
            color = Color.Black, strokeWidth = 2f
        )
        // 与边界上半圆 (x-50)^2+y^2=2500 交于 (25, -43.301)
        val out = TrimGeometry.trimAt(target, Point2D(50f, 0f), curves, eps())!!
        assertEquals(1, out.replacements.size)
        val arc = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        val spec = ArcSpec(arc.centerX, arc.centerY, arc.rx, arc.ry, arc.rotation, arc.startAngle, arc.sweepAngle)
        val end = ArcMath.endPoint(spec)
        assertPoint(25f, -43.301f, end, 0.1f)
        assertPoint(0f, -50f, ArcMath.startPoint(spec), 0.1f)
        assertEquals((PI / 6.0).toFloat(), arc.sweepAngle, 0.01f)
    }

    // ─── 5. EX：端点替换 ──────────────────────────────────

    @Test
    fun extendEndStraightMovesLastVertex() {
        val target = poly(listOf(0f to 0f, 100f to 0f))
        val snapshot = target.copy()
        val out = TrimGeometry.extendAt(
            target, Point2D(80f, 0f), listOf(seg(150f, -10f, 150f, 10f)), eps()
        )!!
        val r = polyResult(out.replacement)
        assertFalse(r.isClosed)
        assertPoints(listOf(0f to 0f, 150f to 0f), r.vertices)
        assertEquals(2, r.bulges.size)
        assertStyle(r)
        assertPoints(listOf(100f to 0f, 150f to 0f), out.addedPreview)
        assertEquals(snapshot, target)
    }

    @Test
    fun extendStartStraightMovesFirstVertex() {
        val target = openBent()
        val out = TrimGeometry.extendAt(
            target, Point2D(20f, 0f), listOf(seg(-40f, -10f, -40f, 10f)), eps()
        )!!
        val r = polyResult(out.replacement)
        assertFalse(r.isClosed)
        assertPoints(
            listOf(-40f to 0f, 100f to 0f, 100f to 60f),
            r.vertices
        )
        assertStyle(r)
        assertPoints(listOf(-40f to 0f, 0f to 0f), out.addedPreview)
    }

    @Test
    fun extendAtChoosesSideByTapAtHalf() {
        val target = poly(listOf(0f to 0f, 100f to 100f))
        val right = listOf(seg(140f, 130f, 140f, 150f))
        val left = listOf(seg(-40f, -50f, -40f, -30f))
        assertEquals(0.5f, TrimGeometry.clickParam(target, Point2D(50f, 50f))!!, 1e-4f)
        assertEquals(0.49f, TrimGeometry.clickParam(target, Point2D(49f, 49f))!!, 1e-4f)

        val endOut = TrimGeometry.extendAt(target, Point2D(50f, 50f), right, eps())!!
        assertPoints(
            listOf(0f to 0f, 140f to 140f),
            polyResult(endOut.replacement).vertices,
            0.1f
        )
        val startOut = TrimGeometry.extendAt(target, Point2D(49f, 49f), left, eps())!!
        assertPoints(
            listOf(-40f to -40f, 100f to 100f),
            polyResult(startOut.replacement).vertices,
            0.1f
        )
    }

    @Test
    fun extendSkipsZeroLengthSegments() {
        // 重复末点 normalize 去重后仍可正常延伸
        val trailingDup = poly(listOf(0f to 0f, 100f to 0f, 100f to 0f))
        val out = TrimGeometry.extendAt(
            trailingDup, Point2D(80f, 0f), listOf(seg(150f, -10f, 150f, 10f)), eps()
        )!!
        assertPoints(
            listOf(0f to 0f, 150f to 0f),
            polyResult(out.replacement).vertices
        )
        assertPoints(listOf(100f to 0f, 150f to 0f), out.addedPreview)

        val leadingDup = poly(listOf(0f to 0f, 0f to 0f, 100f to 0f))
        val startOut = TrimGeometry.extendAt(
            leadingDup, Point2D(20f, 0f), listOf(seg(-30f, -10f, -30f, 10f)), eps()
        )!!
        assertPoints(
            listOf(-30f to 0f, 100f to 0f),
            polyResult(startOut.replacement).vertices
        )
    }

    @Test
    fun extendRejectsClosedDegenerateAndNoBoundary() {
        val closed = closedSquare()
        val squareBoundary = listOf(seg(150f, 40f, 150f, 60f))
        assertNull(TrimGeometry.extendAt(closed, Point2D(100f, 50f), squareBoundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(closed, squareBoundary, eps()))

        assertNull(TrimGeometry.extendAt(poly(listOf(0f to 0f)), Point2D(0f, 0f), squareBoundary, eps()))
        assertNull(TrimGeometry.extendAt(poly(listOf(0f to 0f, 0f to 0f)), Point2D(0f, 0f), squareBoundary, eps()))
        assertNull(
            TrimGeometry.extendAt(
                poly(listOf(0f to 0f, Float.NaN to 0f)), Point2D(0f, 0f), squareBoundary, eps()
            )
        )

        val open = poly(listOf(0f to 0f, 100f to 0f))
        // 边界不与该方向射线相交 / 空边界
        assertNull(
            TrimGeometry.extendAt(
                open, Point2D(80f, 0f), listOf(seg(200f, 100f, 300f, 100f)), eps()
            )
        )
        assertNull(TrimGeometry.extendAt(open, Point2D(80f, 0f), emptyList(), eps()))
    }

    @Test
    fun extendEllipticArcBoundaryPicksNearestHit() {
        val target = poly(listOf(0f to 0f, 100f to 0f))
        val circle = DrawingPrimitive.CirclePrimitive(
            centerX = 150f, centerY = 0f, endX = 180f, endY = 0f,
            rotation = 0f, rx = 30f, ry = 30f,
            color = Color.Blue, strokeWidth = 1f
        )
        val curves = TrimGeometry.cutCurvesOf(circle, 2)
        val out = TrimGeometry.extendAt(target, Point2D(80f, 0f), curves, eps())!!
        // 圆与 x 轴交于 x=120 / 180，取最近 120
        assertPoints(
            listOf(0f to 0f, 120f to 0f),
            polyResult(out.replacement).vertices
        )
        assertPoints(listOf(100f to 0f, 120f to 0f), out.addedPreview)
    }

    @Test
    fun extendToBoundaryPicksShorterSide() {
        val target = poly(listOf(0f to 0f, 100f to 0f))
        val boundary = listOf(
            seg(140f, -10f, 140f, 10f),
            seg(-20f, -10f, -20f, 10f)
        )
        val out = TrimGeometry.extendToBoundary(target, boundary, eps())!!
        // END 延伸 40，START 延伸 20 → 选 START
        assertPoints(
            listOf(-20f to 0f, 100f to 0f),
            polyResult(out.replacement).vertices
        )
        assertPoints(listOf(-20f to 0f, 0f to 0f), out.addedPreview)
    }

    @Test
    fun extendEndArcIncreasesSweepAndRecomputesBulge() {
        // 单弧多段线：A(0,0)→B(100,0) bulge=+1 上半圆（圆心 (50,0)、R=50、sweep=π）
        val target = poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(1f, 0f))
        // 边界 y=50 与延长圆交于 (50,50)（相对圆心角 π/2，从末端角 2π 继续 +π/2）
        val boundary = listOf(seg(-50f, 50f, 200f, 50f))
        val out = TrimGeometry.extendAt(target, Point2D(90f, -10f), boundary, eps())!!
        val r = polyResult(out.replacement)
        assertFalse(r.isClosed)
        assertPoints(listOf(0f to 0f, 50f to 50f), r.vertices, 0.1f)
        assertEquals(2, r.bulges.size)
        assertEquals(kotlin.math.tan(3.0 * PI / 8.0).toFloat(), r.bulges[0], 0.01f)
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertStyle(r)
        assertTrue(out.addedPreview.size >= 2)
        assertPoint(100f, 0f, out.addedPreview.first(), 0.1f)
        assertPoint(50f, 50f, out.addedPreview.last(), 0.1f)
    }

    @Test
    fun extendStartArcBackwards() {
        val target = poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(1f, 0f))
        val boundary = listOf(seg(-50f, 50f, 200f, 50f))
        // tap (20,-40) 距首端更近（u≈0.295<0.5）→ START
        val out = TrimGeometry.extendAt(target, Point2D(20f, -40f), boundary, eps())!!
        val r = polyResult(out.replacement)
        assertPoints(listOf(50f to 50f, 100f to 0f), r.vertices, 0.1f)
        assertEquals(kotlin.math.tan(3.0 * PI / 8.0).toFloat(), r.bulges[0], 0.01f)
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertTrue(out.addedPreview.size >= 2)
        assertPoint(0f, 0f, out.addedPreview.first(), 0.1f)
        assertPoint(50f, 50f, out.addedPreview.last(), 0.1f)
    }

    @Test
    fun extendRejectsArcReachingFullTurn() {
        val target = poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(1f, 0f))
        // x=0 与圆交于起点 (0,0)：END 需再走 π 才到 → 累计 π+π=2π 满圆，拒绝
        val boundary = listOf(seg(0f, -10f, 0f, 10f))
        assertNull(TrimGeometry.extendAt(target, Point2D(90f, -10f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(target, boundary, eps()))
    }

    // ─── 5b. TR 弧段目标（解锁） ────────────────────

    /** 0→100 上半圆（bulge=+1，圆心 (50,0) R=50）+ 100→200 直段。 */
    private fun arcThenStraight() = poly(
        listOf(0f to 0f, 100f to 0f, 200f to 0f),
        bulges = listOf(1f, 0f, 0f)
    )

    private fun upperSemiSpec() =
        PolylineMath.segmentArc(Point2D(0f, 0f), Point2D(100f, 0f), 1f)!!

    @Test
    fun arcTargetHeadTrimOnArcKeepsRemainingArcWithRecomputedBulge() {
        val target = arcThenStraight()
        val spec = upperSemiSpec()
        // 竖直边界 x=25 与上半圆交于 t=1/3 处 (25,-43.301)，另一下半圆交点不在弧内
        val cuts = listOf(seg(25f, -100f, 25f, 100f))
        val tap = ArcMath.pointAt(spec, 1f / 6f)
        val out = TrimGeometry.trimAt(target, tap, cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        val cut = ArcMath.pointAt(spec, 1f / 3f)
        assertPoints(
            listOf(cut.x to cut.y, 100f to 0f, 200f to 0f),
            r.vertices,
            0.2f
        )
        // 剩余扫角 2π/3 → bulge = tan((2π/3)/4) = tan(π/6)
        assertEquals(kotlin.math.tan(PI.toFloat() / 6f), r.bulges[0], 1e-2f)
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertEquals(0f, r.bulges[2], 1e-5f)
        assertStyle(r)
        assertPoint(0f, 0f, out.removedPreview.first(), 0.1f)
        assertPoint(cut.x, cut.y, out.removedPreview.last(), 0.2f)
    }

    @Test
    fun arcTargetTailTrimOnStraightPartKeepsArcHeadBulge() {
        val target = arcThenStraight()
        val spec = upperSemiSpec()
        val cuts = listOf(seg(25f, -100f, 25f, 100f))
        // 点在直段 (150,0)：剪掉从弧上切点到尾部
        val out = TrimGeometry.trimAt(target, Point2D(150f, 0f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        val cut = ArcMath.pointAt(spec, 1f / 3f)
        assertPoints(listOf(0f to 0f, cut.x to cut.y), r.vertices, 0.2f)
        // 保留扫角 π/3 → bulge = tan(π/12)
        assertEquals(kotlin.math.tan(PI.toFloat() / 12f), r.bulges[0], 1e-2f)
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertStyle(r)
        assertPoint(cut.x, cut.y, out.removedPreview.first(), 0.2f)
        assertPoint(200f, 0f, out.removedPreview.last(), 0.1f)
    }

    @Test
    fun arcTargetMiddleTrimOnArcSplitsIntoTwoPiecesWithRecomputedBulges() {
        val target = arcThenStraight()
        val spec = upperSemiSpec()
        // 两条竖直边界 x=25 与 x=75 分别切弧于 t=1/3、t=2/3
        val cuts = listOf(
            seg(25f, -100f, 25f, 100f),
            seg(75f, -100f, 75f, 100f)
        )
        val tap = ArcMath.pointAt(spec, 0.5f) // 弧顶 (50,-50)
        val out = TrimGeometry.trimAt(target, tap, cuts, eps())!!
        assertEquals(2, out.replacements.size)
        val left = polyResult(out.replacements[0])
        val right = polyResult(out.replacements[1])
        assertFalse(left.isClosed)
        assertFalse(right.isClosed)
        val cut1 = ArcMath.pointAt(spec, 1f / 3f)
        val cut2 = ArcMath.pointAt(spec, 2f / 3f)
        assertPoints(listOf(0f to 0f, cut1.x to cut1.y), left.vertices, 0.2f)
        assertPoints(
            listOf(cut2.x to cut2.y, 100f to 0f, 200f to 0f),
            right.vertices,
            0.2f
        )
        val halfBulge = kotlin.math.tan(PI.toFloat() / 12f)
        assertEquals(halfBulge, left.bulges[0], 1e-2f)
        assertEquals(0f, left.bulges[1], 1e-5f)
        assertEquals(halfBulge, right.bulges[0], 1e-2f)
        assertEquals(0f, right.bulges[1], 1e-5f)
        assertEquals(0f, right.bulges[2], 1e-5f)
        assertStyle(left)
        assertStyle(right)
        assertPoint(cut1.x, cut1.y, out.removedPreview.first(), 0.2f)
        assertPoint(cut2.x, cut2.y, out.removedPreview.last(), 0.2f)
    }

    @Test
    fun arcAtVertexCutDeduplicatesAndKeepsBulgeExact() {
        // 弧 (0,0)→(100,0) 上半圆 + 竖直线 (100,0)→(100,100)
        val target = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 100f),
            bulges = listOf(1f, 0f, 0f)
        )
        // 斜边界穿过共享顶点 (100,0)：相邻两段各报一次切点，吸附顶点后去重为单切点
        val cuts = listOf(seg(80f, -20f, 120f, 20f))
        // 点在竖直线 (100,50)：剪掉尾部直段，保留整段弧（bulge 精确=1）
        val out = TrimGeometry.trimAt(target, Point2D(100f, 50f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(listOf(0f to 0f, 100f to 0f), r.vertices)
        assertEquals(2, r.bulges.size)
        assertEquals(1f, r.bulges[0], 1e-4f)
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertStyle(r)
        assertPoints(listOf(100f to 0f, 100f to 100f), out.removedPreview)
    }

    @Test
    fun closedPolylineWithArcTrimProducesSingleOpenPolylineKeepingArc() {
        // 闭合：底直 (0,0)→(100,0) + 右半圆 (100,0)→(100,100) bulge=+1 + 顶直 + 左直
        val target = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f),
            bulges = listOf(0f, 1f, 0f, 0f),
            isClosed = true
        )
        // 竖直边界 x=25 同时切底边 (25,0) 与顶边 (25,100)，不碰右半圆（x∈[100,150]）
        val cuts = listOf(seg(25f, -10f, 25f, 110f))
        // 点在左直边 (0,50)：剪掉左侧区间，保留底右段+整段半圆+顶右段
        val out = TrimGeometry.trimAt(target, Point2D(0f, 50f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(
            listOf(25f to 0f, 100f to 0f, 100f to 100f, 25f to 100f),
            r.vertices
        )
        assertEquals(4, r.bulges.size)
        assertEquals(0f, r.bulges[0], 1e-5f)
        assertEquals(1f, r.bulges[1], 1e-4f)
        assertEquals(0f, r.bulges[2], 1e-5f)
        assertEquals(0f, r.bulges[3], 1e-5f)
        assertStyle(r)
        assertPoints(
            listOf(25f to 100f, 0f to 100f, 0f to 0f, 25f to 0f),
            out.removedPreview
        )
    }

    @Test
    fun closedPolylineWithClosingArcTrimAcrossSeamSplitsArcIntoTwoPieces() {
        // 闭合：底/右/顶三直段 + 闭合段 seg3 (0,100)→(0,0) 为 bulge=+1 半圆（左凸，圆心 (0,50) R=50）
        val target = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f),
            bulges = listOf(0f, 0f, 0f, 1f),
            isClosed = true
        )
        val closingSpec = PolylineMath.segmentArc(
            Point2D(0f, 100f), Point2D(0f, 0f), 1f
        )!!
        // 竖直边界 x=-25 与闭合半圆交于 t=1/6 与 t=5/6 两点
        val cuts = listOf(seg(-25f, -10f, -25f, 110f))
        // 点在弧中点 (-50,50) 剪掉中间弧段；保留段跨 seam 拆成两段弧（各剩 sweep=π/6）
        val out = TrimGeometry.trimAt(target, Point2D(-50f, 50f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        val cutHead = ArcMath.pointAt(closingSpec, 1f / 6f)
        val cutTail = ArcMath.pointAt(closingSpec, 5f / 6f)
        assertPoints(
            listOf(
                cutTail.x to cutTail.y,
                0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f,
                cutHead.x to cutHead.y
            ),
            r.vertices,
            0.2f
        )
        assertEquals(6, r.bulges.size)
        val quarterArcBulge = kotlin.math.tan(PI.toFloat() / 24f)
        assertEquals(quarterArcBulge, r.bulges[0], 1e-2f)
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertEquals(0f, r.bulges[2], 1e-5f)
        assertEquals(0f, r.bulges[3], 1e-5f)
        assertEquals(quarterArcBulge, r.bulges[4], 1e-2f)
        assertEquals(0f, r.bulges[5], 1e-5f)
        assertStyle(r)
        assertPoint(cutHead.x, cutHead.y, out.removedPreview.first(), 0.2f)
        assertPoint(cutTail.x, cutTail.y, out.removedPreview.last(), 0.2f)
        assertTrue(
            "被剪弧段预览应经过弧中点 (-50,50)",
            out.removedPreview.any { dist(it, Point2D(-50f, 50f)) <= 0.5 }
        )
    }

    @Test
    fun trimArcTargetAgainstArcBoundaryUsesEllipseEllipseHits() {
        val target = poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(1f, 0f))
        val spec = upperSemiSpec()
        // 边界：圆心 (50,-50)、R=30 的整圆，与目标圆交于 (21.382,-41) 与 (78.618,-41)
        val circle = DrawingPrimitive.CirclePrimitive(
            centerX = 50f, centerY = -50f, endX = 80f, endY = -50f,
            rotation = 0f, rx = 30f, ry = 30f,
            color = Color.Blue, strokeWidth = 1f
        )
        val curves = TrimGeometry.cutCurvesOf(circle, 4)
        assertEquals(1, curves.size)
        assertTrue(curves[0] is TrimGeometry.CutCurve.EllipticArc)
        val tap = ArcMath.pointAt(spec, 0.1f)
        val out = TrimGeometry.trimAt(target, tap, curves, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertEquals(2, r.vertices.size)
        assertPoint(21.382f, -41f, r.vertices[0], 0.2f)
        assertPoint(100f, 0f, r.vertices[1], 0.1f)
        val cutTheta = kotlin.math.atan2(
            (r.vertices[0].y - spec.centerY).toDouble(),
            (r.vertices[0].x - spec.centerX).toDouble()
        ).toFloat()
        val cutRel = ArcMath.wrapPositive(cutTheta - spec.startAngle)
        val remainingSweep = abs(spec.sweepAngle) - cutRel
        assertEquals(
            kotlin.math.tan((remainingSweep / 4f).toDouble()).toFloat(),
            r.bulges[0],
            1e-2f
        )
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertStyle(r)
    }

    @Test
    fun trimRejectsNearFullCircleRemainingPiece() {
        // b=399 → sweep ≈ 2π-0.01 的近满圆弧段
        val target = poly(listOf(0f to 0f, 2f to 0f), bulges = listOf(399f, 0f))
        val spec = PolylineMath.segmentArc(target.vertices[0], target.vertices[1], 399f)!!
        // 边界竖线穿过弧上 t≈0.001 处；从头部点剪掉极小段后，保留段扫角仍 > 2π-0.02 → 整次拒绝
        val cutPoint = ArcMath.pointAt(spec, 0.001f)
        val boundary = listOf(seg(cutPoint.x, -1000f, cutPoint.x, 1000f))
        val tap = ArcMath.pointAt(spec, 0.0005f)
        assertNull(TrimGeometry.trimAt(target, tap, boundary, eps()))
    }

    @Test
    fun trimTinyRadiusArcTargetStillUsesArcGeometry() {
        // 半径 0.4（< ArcMath 可渲染阈值 0.5）：渲染/ PolylineMath 仍按弧处理，PolylineGeom 不得退成直弦
        val target = poly(listOf(0f to 0f, 0.8f to 0f), bulges = listOf(1f, 0f))
        val spec = PolylineMath.segmentArc(Point2D(0f, 0f), Point2D(0.8f, 0f), 1f)!!
        assertEquals(0.4f, spec.rx, 1e-4f)
        // x=0.2 与上半小圆交于 t=1/3 处 (0.2,-0.3464)
        val cuts = listOf(seg(0.2f, -1f, 0.2f, 1f))
        val tap = ArcMath.pointAt(spec, 1f / 6f)
        val out = TrimGeometry.trimAt(target, tap, cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(listOf(0.2f to -0.3464f, 0.8f to 0f), r.vertices, 0.02f)
        // 剩余扫角 2π/3 → bulge = tan(π/6)
        assertEquals(kotlin.math.tan(PI.toFloat() / 6f), r.bulges[0], 0.02f)
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertStyle(r)
    }

    @Test
    fun trimArcTargetAgainstConcentricEllipseBoundaryFindsIntersections() {
        // 目标：圆心 (0,0)、R=10 的上半圆；边界：同心椭圆 rx=20, ry=5
        // 圆 x²+y²=100 与椭圆 x²/400+y²/25=1 交于 (±8.944, -4.472)，两点都在上半圆弧内
        val target = poly(listOf(-10f to 0f, 10f to 0f), bulges = listOf(1f, 0f))
        val spec = PolylineMath.segmentArc(Point2D(-10f, 0f), Point2D(10f, 0f), 1f)!!
        val boundary = listOf(
            TrimGeometry.CutCurve.EllipticArc(0f, 0f, 20f, 5f, 0f, 0f, 2f * PI.toFloat(), 3)
        )
        val tap = ArcMath.pointAt(spec, 0.05f)
        val out = TrimGeometry.trimAt(target, tap, boundary, eps())!!
        assertEquals(1, out.replacements.size)
        val r = polyResult(out.replacements[0])
        assertFalse(r.isClosed)
        assertPoints(listOf(-8.944f to -4.472f, 10f to 0f), r.vertices, 0.15f)
        val cutTheta = kotlin.math.atan2(
            (r.vertices[0].y - spec.centerY).toDouble(),
            (r.vertices[0].x - spec.centerX).toDouble()
        ).toFloat()
        val rel = ArcMath.wrapPositive(cutTheta - spec.startAngle)
        val remainingSweep = abs(spec.sweepAngle) - rel
        assertEquals(
            kotlin.math.tan((remainingSweep / 4f).toDouble()).toFloat(),
            r.bulges[0],
            0.02f
        )
        assertEquals(0f, r.bulges[1], 1e-5f)
        assertStyle(r)
    }

    // ─── 5c. EX 混合多段线弧端 ──────────────────

    @Test
    fun extendArcEndOnMixedPolylineRecomputesBulgeOnlyForEndArc() {
        // 直段 (0,0)→(100,0) + 半圆 (100,0)→(200,0) bulge=+1（圆心 (150,0) R=50）
        val target = poly(
            listOf(0f to 0f, 100f to 0f, 200f to 0f),
            bulges = listOf(0f, 1f, 0f)
        )
        val boundary = listOf(seg(-50f, 50f, 250f, 50f))
        val out = TrimGeometry.extendAt(target, Point2D(200f, 0f), boundary, eps())!!
        val r = polyResult(out.replacement)
        assertFalse(r.isClosed)
        assertPoints(
            listOf(0f to 0f, 100f to 0f, 150f to 50f),
            r.vertices,
            0.1f
        )
        assertEquals(3, r.bulges.size)
        assertEquals(0f, r.bulges[0], 1e-5f)
        // 新扫角 π + π/2 = 3π/2 → bulge = tan(3π/8)
        assertEquals(kotlin.math.tan(3.0 * PI / 8.0).toFloat(), r.bulges[1], 0.01f)
        assertEquals(0f, r.bulges[2], 1e-5f)
        assertStyle(r)
        assertPoint(200f, 0f, out.addedPreview.first(), 0.1f)
        assertPoint(150f, 50f, out.addedPreview.last(), 0.1f)
    }

    @Test
    fun extendArcEndOnMixedPolylineRejectsReachingFullTurn() {
        val target = poly(
            listOf(0f to 0f, 100f to 0f, 200f to 0f),
            bulges = listOf(0f, 1f, 0f)
        )
        // x=100 与末弧的圆相切于弧起点 (100,0)：END 再走 π → π+π=2π 满圆，拒绝
        val boundary = listOf(seg(100f, -20f, 100f, 20f))
        assertNull(TrimGeometry.extendAt(target, Point2D(200f, 0f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(target, boundary, eps()))
    }

    @Test
    fun extendNearFullArcRejectsBeforeBulgeExceedsMax() {
        // b=399 的近满圆弧（sweep≈2π-0.01>2π-0.02）：任何再延长都会进入近满圆拒绝区，不得产出 >399 的 bulge
        val target = poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(399f, 0f))
        val boundary = listOf(seg(90f, -10f, 90f, 10f))
        assertNull(TrimGeometry.extendAt(target, Point2D(100f, 0f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(target, boundary, eps()))
    }

    // ─── 6. 退化/eps ──────────────────────────────────────

    @Test
    fun trimZeroLengthSegmentsIgnored() {
        val target = poly(listOf(0f to 0f, 0f to 0f, 100f to 0f, 100f to 0f))
        val out = TrimGeometry.trimAt(
            target, Point2D(20f, 0f), listOf(seg(40f, -10f, 40f, 10f)), eps()
        )!!
        assertPoints(
            listOf(40f to 0f, 100f to 0f),
            polyResult(out.replacements[0]).vertices
        )
    }

    @Test
    fun epsLargerThanTargetMergesCutsToNull() {
        val target = poly(listOf(0f to 0f, 10f to 0f))
        val cuts = listOf(seg(5f, -5f, 5f, 5f))
        assertNull(TrimGeometry.trimAt(target, Point2D(2f, 0f), cuts, 20f))
    }

    @Test
    fun nonFiniteTapReturnsNull() {
        val target = openBent()
        val cuts = listOf(seg(40f, -10f, 40f, 10f))
        assertNull(TrimGeometry.trimAt(target, Point2D(Float.NaN, 0f), cuts, eps()))
        assertNull(TrimGeometry.extendAt(target, Point2D(0f, Float.NaN), cuts, eps()))
    }
}
