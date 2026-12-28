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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * TrimGeometry 内核单测（纯 JVM，无 Android / Compose 运行时依赖）。
 *
 * 覆盖：epsLen、cutCurvesOf、clickParam、直线/矩形/圆椭圆/圆弧 TR、Line/Arc EX、
 * extendToBoundary、椭圆×椭圆求交、退化输入与样式保留。
 */
class TrimGeometryTest {

    private val testStyle = LineStyle(LineType.DASHED, dashLength = 10f, gapLength = 4f)

    private fun epsFor(mag: Float = 100f): Float = TrimGeometry.epsLen(mag)

    // ─── 构造与断言辅助 ───────────────────────────────────

    private fun line(
        x1: Float, y1: Float, x2: Float, y2: Float,
        color: Color = Color.Red,
        strokeWidth: Float = 2.5f,
        layerId: Int = 3,
        lineStyle: LineStyle = testStyle,
        lineScaleFactor: Float = 1.7f
    ) = DrawingPrimitive.LinePrimitive(
        startX = x1, startY = y1, endX = x2, endY = y2,
        color = color, strokeWidth = strokeWidth, layerId = layerId,
        lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun rect(
        minX: Float, minY: Float, maxX: Float, maxY: Float,
        rotation: Float = 0f,
        color: Color = Color.Red,
        strokeWidth: Float = 2.5f,
        layerId: Int = 3,
        lineStyle: LineStyle = testStyle,
        lineScaleFactor: Float = 1.7f
    ) = DrawingPrimitive.RectanglePrimitive(
        corners = listOf(
            Point2D(minX, minY), Point2D(maxX, minY),
            Point2D(maxX, maxY), Point2D(minX, maxY)
        ),
        rotation = rotation, color = color, strokeWidth = strokeWidth,
        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun circle(
        cx: Float, cy: Float, rx: Float, ry: Float,
        rotation: Float = 0f,
        color: Color = Color.Red,
        strokeWidth: Float = 2.5f,
        layerId: Int = 3,
        lineStyle: LineStyle = testStyle,
        lineScaleFactor: Float = 1.7f
    ) = DrawingPrimitive.CirclePrimitive(
        centerX = cx, centerY = cy,
        endX = cx + rx, endY = cy + ry,
        rotation = rotation, rx = rx, ry = ry,
        color = color, strokeWidth = strokeWidth,
        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun arc(
        cx: Float, cy: Float, rx: Float, ry: Float,
        rotation: Float = 0f,
        startAngle: Float = 0f,
        sweepAngle: Float,
        color: Color = Color.Red,
        strokeWidth: Float = 2.5f,
        layerId: Int = 3,
        lineStyle: LineStyle = testStyle,
        lineScaleFactor: Float = 1.7f
    ) = DrawingPrimitive.ArcPrimitive(
        centerX = cx, centerY = cy, rx = rx, ry = ry,
        rotation = rotation, startAngle = startAngle, sweepAngle = sweepAngle,
        color = color, strokeWidth = strokeWidth,
        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun seg(ax: Float, ay: Float, bx: Float, by: Float, owner: Int = 0) =
        TrimGeometry.CutCurve.Seg(Point2D(ax, ay), Point2D(bx, by), owner)

    private fun fullEllipse(
        cx: Float, cy: Float, rx: Float, ry: Float,
        rotation: Float = 0f,
        owner: Int = 0
    ) = TrimGeometry.CutCurve.EllipticArc(
        cx = cx, cy = cy, rx = rx, ry = ry, rotation = rotation,
        start = 0f, sweep = (2.0 * PI).toFloat(), ownerIndex = owner
    )

    private fun assertPoint(expectedX: Float, expectedY: Float, actual: Point2D, delta: Float = 0.02f) {
        assertEquals("x", expectedX, actual.x, delta)
        assertEquals("y", expectedY, actual.y, delta)
    }

    private fun assertPoint(expected: Point2D, actual: Point2D, delta: Float = 0.02f) =
        assertPoint(expected.x, expected.y, actual, delta)

    private fun assertAngle(expected: Float, actual: Float, delta: Float = 1e-3f) {
        val twoPi = (2.0 * PI).toFloat()
        var d = (actual - expected) % twoPi
        if (d > PI.toFloat()) d -= twoPi
        if (d < -PI.toFloat()) d += twoPi
        assertEquals("angle", 0f, d, delta)
    }

    private fun assertStyle(
        p: DrawingPrimitive,
        color: Color = Color.Red,
        strokeWidth: Float = 2.5f,
        layerId: Int = 3,
        lineStyle: LineStyle = testStyle,
        scale: Float = 1.7f
    ) {
        assertEquals(color, p.color)
        assertEquals(strokeWidth, p.strokeWidth, 1e-4f)
        assertEquals(layerId, p.layerId)
        assertEquals(lineStyle, p.lineStyle)
        assertEquals(scale, p.lineScaleFactor, 1e-4f)
    }

    private fun polar(r: Float, theta: Float, cx: Float = 0f, cy: Float = 0f): Point2D =
        Point2D(cx + r * cos(theta), cy + r * sin(theta))

    private fun ellipsePoint(
        cx: Float, cy: Float, rx: Float, ry: Float, rotation: Float, theta: Float
    ): Point2D {
        val lx = rx * cos(theta)
        val ly = ry * sin(theta)
        val cr = cos(rotation)
        val sr = sin(rotation)
        return Point2D(cx + lx * cr - ly * sr, cy + lx * sr + ly * cr)
    }

    private fun arcStart(p: DrawingPrimitive.ArcPrimitive): Point2D =
        ArcMath.pointAtAngle(p.toArcSpec(), p.startAngle)

    private fun arcEnd(p: DrawingPrimitive.ArcPrimitive): Point2D =
        ArcMath.pointAtAngle(p.toArcSpec(), p.startAngle + p.sweepAngle)

    private fun arcMid(p: DrawingPrimitive.ArcPrimitive): Point2D =
        ArcMath.pointAt(p.toArcSpec(), 0.5f)

    private fun radialSeg(theta: Float, radius: Float = 60f, owner: Int = 0): TrimGeometry.CutCurve.Seg {
        val p = polar(radius, theta)
        return seg(0f, 0f, p.x, p.y, owner)
    }

    // ─── epsLen / cutCurvesOf / clickParam ─────────────────

    @Test
    fun epsLenScalesWithCoordinateMagnitude() {
        assertEquals(1e-3f, TrimGeometry.epsLen(0f), 1e-7f)
        assertEquals(1e-3f, TrimGeometry.epsLen(1f), 1e-7f)
        assertEquals(1e-3f, TrimGeometry.epsLen(500f), 1e-7f)
        assertEquals(1e-3f, TrimGeometry.epsLen(1000f), 1e-7f)
        assertEquals(0.01f, TrimGeometry.epsLen(10000f), 1e-7f)
    }

    @Test
    fun cutCurvesOfLineReturnsSingleSegWithOwnerIndex() {
        val l = line(10f, 20f, 110f, 20f)
        val curves = TrimGeometry.cutCurvesOf(l, 5)
        assertEquals(1, curves.size)
        val s = curves[0] as TrimGeometry.CutCurve.Seg
        assertEquals(5, s.ownerIndex)
        assertPoint(10f, 20f, s.a, 1e-4f)
        assertPoint(110f, 20f, s.b, 1e-4f)
    }

    @Test
    fun cutCurvesOfRectangleReturnsFourOrderedWorldSegs() {
        val r = rect(0f, 0f, 100f, 60f)
        val curves = TrimGeometry.cutCurvesOf(r, 4)
        assertEquals(4, curves.size)
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 60f), Point2D(0f, 60f)
        )
        for (i in 0 until 4) {
            val s = curves[i] as TrimGeometry.CutCurve.Seg
            assertEquals(4, s.ownerIndex)
            assertPoint(pts[i], s.a, 1e-3f)
            assertPoint(pts[(i + 1) % 4], s.b, 1e-3f)
        }
    }

    @Test
    fun cutCurvesOfRotatedRectangleBakesRotationIntoWorldCorners() {
        val angle = (PI / 6.0).toFloat()
        val r = rect(0f, 0f, 100f, 60f, rotation = angle)
        val curves = TrimGeometry.cutCurvesOf(r, 1)
        assertEquals(4, curves.size)
        val cx = 50f
        val cy = 30f
        val cosR = cos(angle)
        val sinR = sin(angle)
        val local = listOf(
            -50f to -30f, 50f to -30f,
            50f to 30f, -50f to 30f
        )
        val expected = local.map { (dx, dy) ->
            Point2D(cx + dx * cosR - dy * sinR, cy + dx * sinR + dy * cosR)
        }
        for (i in 0 until 4) {
            val s = curves[i] as TrimGeometry.CutCurve.Seg
            assertPoint(expected[i], s.a, 1e-3f)
            assertPoint(expected[(i + 1) % 4], s.b, 1e-3f)
        }
    }

    @Test
    fun cutCurvesOfCircleAndArcReturnEllipticArcs() {
        val c = circle(50f, 30f, 40f, 20f, rotation = 0.5f)
        val cc = TrimGeometry.cutCurvesOf(c, 7)
        assertEquals(1, cc.size)
        val ce = cc[0] as TrimGeometry.CutCurve.EllipticArc
        assertEquals(7, ce.ownerIndex)
        assertEquals(50f, ce.cx, 1e-4f)
        assertEquals(30f, ce.cy, 1e-4f)
        assertEquals(40f, ce.rx, 1e-4f)
        assertEquals(20f, ce.ry, 1e-4f)
        assertEquals(0.5f, ce.rotation, 1e-4f)
        assertEquals(2f * PI.toFloat(), abs(ce.sweep), 1e-3f)

        val a = arc(10f, 20f, 30f, 15f, rotation = 0.3f, startAngle = 0.5f, sweepAngle = 1.2f)
        val ac = TrimGeometry.cutCurvesOf(a, 9)
        assertEquals(1, ac.size)
        val ae = ac[0] as TrimGeometry.CutCurve.EllipticArc
        assertEquals(9, ae.ownerIndex)
        assertEquals(10f, ae.cx, 1e-4f)
        assertEquals(20f, ae.cy, 1e-4f)
        assertEquals(30f, ae.rx, 1e-4f)
        assertEquals(15f, ae.ry, 1e-4f)
        assertEquals(0.3f, ae.rotation, 1e-4f)
        assertEquals(0.5f, ae.start, 1e-4f)
        assertEquals(1.2f, ae.sweep, 1e-4f)
    }

    @Test
    fun cutCurvesOfUnsupportedLabelIsEmptyAndFreehandIsPolyline() {
        val fh = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f)),
            isClosed = false, color = Color.Black, strokeWidth = 1f
        )
        val fhCurves = TrimGeometry.cutCurvesOf(fh, 0)
        assertEquals(2, fhCurves.size)
        assertPoint(Point2D(0f, 0f), (fhCurves[0] as TrimGeometry.CutCurve.Seg).a, 1e-4f)
        assertPoint(Point2D(10f, 10f), (fhCurves[1] as TrimGeometry.CutCurve.Seg).b, 1e-4f)
        val label = DrawingPrimitive.NumberLabelPrimitive(
            value = 3, x = 0f, y = 0f, color = Color.Black, strokeWidth = 1f
        )
        assertTrue(TrimGeometry.cutCurvesOf(label, 0).isEmpty())
    }

    @Test
    fun clickParamLineProjectsToNormalizedLength() {
        val l = line(0f, 0f, 100f, 0f)
        assertEquals(0.25f, TrimGeometry.clickParam(l, Point2D(25f, 0f))!!, 1e-4f)
        assertEquals(0.5f, TrimGeometry.clickParam(l, Point2D(50f, 10f))!!, 1e-4f)
        assertEquals(1f, TrimGeometry.clickParam(l, Point2D(150f, 5f))!!, 1e-4f)
        assertEquals(0f, TrimGeometry.clickParam(l, Point2D(-20f, 0f))!!, 1e-4f)
    }

    @Test
    fun clickParamArcProjectsBySweepAndUnsupportedReturnsNull() {
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = (PI / 2.0).toFloat())
        assertEquals(0.5f, TrimGeometry.clickParam(a, polar(50f, (PI / 4.0).toFloat()))!!, 1e-3f)
        assertEquals(0f, TrimGeometry.clickParam(a, polar(50f, (-PI / 4.0).toFloat()))!!, 1e-3f)
        val label = DrawingPrimitive.NumberLabelPrimitive(
            value = 1, x = 0f, y = 0f, color = Color.Black, strokeWidth = 1f
        )
        assertNull(TrimGeometry.clickParam(label, Point2D(5f, 0f)))
    }

    // ─── 直线 TR ───────────────────────────────────────────

    @Test
    fun lineTrimHeadShortensStart() {
        val l = line(0f, 0f, 100f, 0f)
        val out = TrimGeometry.trimAt(l, Point2D(20f, 0f), listOf(seg(40f, -10f, 40f, 10f)), epsFor())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.LinePrimitive
        assertPoint(40f, 0f, Point2D(r.startX, r.startY), 0.02f)
        assertPoint(100f, 0f, Point2D(r.endX, r.endY), 0.02f)
        assertStyle(r)
        assertTrue(out.removedPreview.size >= 2)
        assertPoint(0f, 0f, out.removedPreview.first(), 0.02f)
        assertPoint(40f, 0f, out.removedPreview.last(), 0.02f)
    }

    @Test
    fun lineTrimTailShortensEnd() {
        val l = line(0f, 0f, 100f, 0f)
        val out = TrimGeometry.trimAt(l, Point2D(80f, 0f), listOf(seg(40f, -10f, 40f, 10f)), epsFor())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.LinePrimitive
        assertPoint(0f, 0f, Point2D(r.startX, r.startY), 0.02f)
        assertPoint(40f, 0f, Point2D(r.endX, r.endY), 0.02f)
        assertStyle(r)
    }

    @Test
    fun lineTrimMiddleSplitsIntoTwoPiecesStartThenEnd() {
        val l = line(0f, 0f, 100f, 0f)
        val cuts = listOf(seg(30f, -10f, 30f, 10f), seg(70f, -10f, 70f, 10f))
        val out = TrimGeometry.trimAt(l, Point2D(50f, 0f), cuts, epsFor())!!
        assertEquals(2, out.replacements.size)
        val left = out.replacements[0] as DrawingPrimitive.LinePrimitive
        val right = out.replacements[1] as DrawingPrimitive.LinePrimitive
        assertPoint(0f, 0f, Point2D(left.startX, left.startY), 0.02f)
        assertPoint(30f, 0f, Point2D(left.endX, left.endY), 0.02f)
        assertPoint(70f, 0f, Point2D(right.startX, right.startY), 0.02f)
        assertPoint(100f, 0f, Point2D(right.endX, right.endY), 0.02f)
        assertStyle(left)
        assertStyle(right)
    }

    @Test
    fun lineTrimWithoutUsableCutsReturnsNull() {
        val l = line(0f, 0f, 100f, 0f)
        assertNull(TrimGeometry.trimAt(l, Point2D(50f, 0f), emptyList(), epsFor()))
        // 边界不碰目标线
        assertNull(TrimGeometry.trimAt(l, Point2D(50f, 0f), listOf(seg(40f, 10f, 40f, 20f)), epsFor()))
        assertNull(TrimGeometry.trimAt(l, Point2D(50f, 0f), listOf(seg(40f, 5f, 60f, 5f)), epsFor()))
    }

    @Test
    fun trimWithEpsLenLargerThanTargetReturnsNullInsteadOfEmptyReplacements() {
        // 口径：去重/端点丢弃/片段丢弃共用同一个 epsLen。
        // 开放目标切点距端点 <= epsLen 被丢弃，闭合目标相邻切点世界距 <= epsLen 被环状合并，
        // 因此「有切点但结果片段全部 < epsLen → replacements 为空」只在防御性分支不可达；
        // 极端 epsLen 下应安全返回 null（非空 outcome / 不崩溃）。
        val l = line(0f, 0f, 100f, 0f)
        assertNull(TrimGeometry.trimAt(l, Point2D(50f, 0f), listOf(seg(40f, -10f, 40f, 10f)), 1000f))
        val r = rect(0f, 0f, 100f, 60f)
        val cuts = listOf(seg(40f, -10f, 40f, 10f), seg(70f, 50f, 70f, 70f))
        assertNull(TrimGeometry.trimAt(r, Point2D(100f, 30f), cuts, 1000f))
    }

    @Test
    fun lineTrimLongLineKeepsCutNearEndWhenFarEnoughFromEndpoint() {
        val l = line(0f, 0f, 10000f, 0f)
        val eps = TrimGeometry.epsLen(10000f)
        assertEquals(0.01f, eps, 1e-7f)
        // 切点 x=9990 距尾端 10 >> eps 0.01，必须有效
        val out = TrimGeometry.trimAt(l, Point2D(5000f, 0f), listOf(seg(9990f, -5f, 9990f, 5f)), eps)!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.LinePrimitive
        assertEquals(9990f, r.startX, 0.05f)
        assertEquals(10000f, r.endX, 0.05f)
        // 点尾段则保留 [0, 9990]
        val tail = TrimGeometry.trimAt(l, Point2D(9995f, 0f), listOf(seg(9990f, -5f, 9990f, 5f)), eps)!!
        assertEquals(1, tail.replacements.size)
        val r2 = tail.replacements[0] as DrawingPrimitive.LinePrimitive
        assertEquals(0f, r2.startX, 0.05f)
        assertEquals(9990f, r2.endX, 0.05f)
        // 切点 x=9999.995 距尾端约 0.005 <= eps → 丢弃，不可剪
        assertNull(TrimGeometry.trimAt(l, Point2D(5000f, 0f), listOf(seg(9999.995f, -5f, 9999.995f, 5f)), eps))
    }

    @Test
    fun lineTrimWithRotatedEllipseBoundary() {
        val l = line(0f, 0f, 100f, 0f)
        val boundaryCircle = circle(50f, 0f, 40f, 10f, rotation = (PI / 6.0).toFloat())
        val cutCurves = TrimGeometry.cutCurvesOf(boundaryCircle, 1)
        val out = TrimGeometry.trimAt(l, Point2D(50f, 0f), cutCurves, epsFor())!!
        assertEquals(2, out.replacements.size)
        val dx = 80.0 / sqrt(19.0)
        val x1 = (50.0 - dx).toFloat()
        val x2 = (50.0 + dx).toFloat()
        val left = out.replacements[0] as DrawingPrimitive.LinePrimitive
        val right = out.replacements[1] as DrawingPrimitive.LinePrimitive
        assertPoint(0f, 0f, Point2D(left.startX, left.startY), 0.02f)
        assertPoint(x1, 0f, Point2D(left.endX, left.endY), 0.02f)
        assertPoint(x2, 0f, Point2D(right.startX, right.startY), 0.02f)
        assertPoint(100f, 0f, Point2D(right.endX, right.endY), 0.02f)
    }

    @Test
    fun lineTrimRespectsArcBoundarySweepExtent() {
        val l = line(0f, 0f, 100f, 0f)
        // 下半圆弧 θ∈[π/2, 3π/2]：圆交点 x=20 (θ=π) 在弧内，x=80 (θ=0) 不在弧内
        val boundaryArc = arc(
            50f, 0f, 30f, 30f, rotation = 0f,
            startAngle = (PI / 2.0).toFloat(), sweepAngle = PI.toFloat()
        )
        val cuts = TrimGeometry.cutCurvesOf(boundaryArc, 1)
        assertEquals(1, cuts.size)
        val out = TrimGeometry.trimAt(l, Point2D(50f, 0f), cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.LinePrimitive
        assertPoint(0f, 0f, Point2D(r.startX, r.startY), 0.05f)
        assertPoint(20f, 0f, Point2D(r.endX, r.endY), 0.05f)
    }

    // ─── 直线 EX ───────────────────────────────────────────

    @Test
    fun lineExtendAtExtendsEndWhenTapOnSecondHalf() {
        val l = line(0f, 0f, 100f, 0f)
        val boundaries = listOf(seg(150f, -10f, 150f, 10f), seg(200f, -10f, 200f, 10f))
        val out = TrimGeometry.extendAt(l, Point2D(90f, 0f), boundaries, epsFor())!!
        val r = out.replacement as DrawingPrimitive.LinePrimitive
        assertPoint(0f, 0f, Point2D(r.startX, r.startY), 0.02f)
        assertPoint(150f, 0f, Point2D(r.endX, r.endY), 0.05f)
        assertStyle(r)
        assertTrue(out.addedPreview.size >= 2)
        assertPoint(100f, 0f, out.addedPreview.first(), 0.02f)
        assertPoint(150f, 0f, out.addedPreview.last(), 0.05f)
    }

    @Test
    fun lineExtendAtExtendsStartWhenTapOnFirstHalfAndNullWhenBlocked() {
        val l = line(0f, 0f, 100f, 0f)
        val boundaries = listOf(seg(-50f, -10f, -50f, 10f), seg(150f, -10f, 150f, 10f))
        val out = TrimGeometry.extendAt(l, Point2D(10f, 0f), boundaries, epsFor())!!
        val r = out.replacement as DrawingPrimitive.LinePrimitive
        assertPoint(-50f, 0f, Point2D(r.startX, r.startY), 0.05f)
        assertPoint(100f, 0f, Point2D(r.endX, r.endY), 0.02f)
        assertPoint(0f, 0f, out.addedPreview.first(), 0.02f)
        assertPoint(-50f, 0f, out.addedPreview.last(), 0.05f)
        // 点尾端半边，但尾端没有边界 → null（即使背后有边界）
        assertNull(TrimGeometry.extendAt(l, Point2D(90f, 0f), listOf(seg(-50f, -10f, -50f, 10f)), epsFor()))
        // 边界不碰延长线
        assertNull(TrimGeometry.extendAt(l, Point2D(90f, 0f), listOf(seg(150f, 5f, 150f, 20f)), epsFor()))
        // 无边界
        assertNull(TrimGeometry.extendAt(l, Point2D(90f, 0f), emptyList(), epsFor()))
    }

    // ─── 矩形 TR ───────────────────────────────────────────

    @Test
    fun rectTrimUnrotatedLeavesSingleOpenSharpFreehandPath() {
        val r = rect(0f, 0f, 100f, 60f)
        val cuts = listOf(seg(40f, -10f, 40f, 10f), seg(70f, 50f, 70f, 70f))
        val out = TrimGeometry.trimAt(r, Point2D(100f, 30f), cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val path = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(path.isClosed)
        assertEquals(4, path.points.size)
        assertPoint(70f, 60f, path.points[0], 0.02f)
        assertPoint(0f, 60f, path.points[1], 0.02f)
        assertPoint(0f, 0f, path.points[2], 0.02f)
        assertPoint(40f, 0f, path.points[3], 0.02f)
        assertEquals(path.points.indices.toSet(), path.sharpCorners)
        assertStyle(path)
        assertTrue(out.removedPreview.size >= 2)
        assertPoint(40f, 0f, out.removedPreview.first(), 0.02f)
        assertPoint(70f, 60f, out.removedPreview.last(), 0.02f)
    }

    @Test
    fun rectTrimRotatedBakesRotationIntoPointsAndKeepsStyle() {
        val angle = (PI / 6.0).toFloat()
        val r = rect(0f, 0f, 100f, 60f, rotation = angle)
        // 竖直边界 x=65 只与旋转后矩形的上边、下边相交（各 1 个切点）
        val cuts = listOf(seg(65f, -50f, 65f, 100f))
        // 右边中点（世界坐标）
        val tap = Point2D(93.30127f, 55f)
        val out = TrimGeometry.trimAt(r, tap, cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val path = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(path.isClosed)
        assertEquals(4, path.points.size)
        assertPoint(65f, 73.30117f, path.points[0], 0.03f)
        assertPoint(-8.30127f, 30.98076f, path.points[1], 0.03f)
        assertPoint(21.69873f, -20.98076f, path.points[2], 0.03f)
        assertPoint(65f, 4.01924f, path.points[3], 0.03f)
        assertEquals(path.points.indices.toSet(), path.sharpCorners)
        assertStyle(path)
    }

    @Test
    fun rectTrimAcceptsCutExactlyAtCornerAndDeduplicatesAdjacentEdges() {
        val r = rect(0f, 0f, 100f, 60f)
        // 过角点 (0,0) 的斜线同时穿过上边与左边，应去重成同一个角点切点
        val cuts = listOf(seg(-10f, -10f, 10f, 10f), seg(50f, -10f, 50f, 10f))
        val out = TrimGeometry.trimAt(r, Point2D(25f, 0f), cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val path = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(path.isClosed)
        assertEquals(5, path.points.size)
        assertPoint(50f, 0f, path.points[0], 0.02f)
        assertPoint(100f, 0f, path.points[1], 0.02f)
        assertPoint(100f, 60f, path.points[2], 0.02f)
        assertPoint(0f, 60f, path.points[3], 0.02f)
        assertPoint(0f, 0f, path.points[4], 0.02f)
        assertEquals(path.points.indices.toSet(), path.sharpCorners)
        assertStyle(path)
    }

    @Test
    fun rectTrimAcrossSeamNearFirstCorner() {
        val r = rect(0f, 0f, 100f, 60f)
        val cuts = listOf(seg(10f, -10f, 10f, 10f), seg(-10f, 10f, 10f, 10f))
        // 点击在靠近 c0 的缺口内（跨环首尾 seam）
        val out = TrimGeometry.trimAt(r, Point2D(5f, 0f), cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val path = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(path.isClosed)
        assertEquals(5, path.points.size)
        assertPoint(10f, 0f, path.points[0], 0.02f)
        assertPoint(100f, 0f, path.points[1], 0.02f)
        assertPoint(100f, 60f, path.points[2], 0.02f)
        assertPoint(0f, 60f, path.points[3], 0.02f)
        assertPoint(0f, 10f, path.points[4], 0.02f)
        assertEquals(path.points.indices.toSet(), path.sharpCorners)
    }

    @Test
    fun rectTrimWithLessThanTwoCutsReturnsNull() {
        val r = rect(0f, 0f, 100f, 60f)
        assertNull(TrimGeometry.trimAt(r, Point2D(50f, 0f), emptyList(), epsFor()))
        assertNull(TrimGeometry.trimAt(r, Point2D(50f, 0f), listOf(seg(50f, -10f, 50f, 10f)), epsFor()))
        // 边界完全不碰矩形
        assertNull(TrimGeometry.trimAt(r, Point2D(50f, 0f), listOf(seg(200f, -10f, 200f, 10f)), epsFor()))
    }

    // ─── 圆 / 椭圆 TR ──────────────────────────────────────

    @Test
    fun circleTrimTwoCutsProducesArcWithEndpointsAnglesAndStyle() {
        val c = circle(50f, 0f, 30f, 30f)
        // y=0 的弦在 x=20 (θ=π) 与 x=80 (θ=0/2π) 切圆
        val cuts = listOf(seg(10f, 0f, 90f, 0f))
        val tap = Point2D(50f, -30f) // 圆顶 θ=3π/2，落在 [π, 2π] 区间
        val out = TrimGeometry.trimAt(c, tap, cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val a = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertEquals(50f, a.centerX, 0.02f)
        assertEquals(0f, a.centerY, 0.02f)
        assertEquals(30f, a.rx, 0.02f)
        assertEquals(30f, a.ry, 0.02f)
        assertEquals(0f, a.rotation, 1e-4f) // 正圆规范化 rotation=0
        // 剩余弧：从点击区间终点 (80,0) 沿正 sweep 绕回 (20,0)
        assertPoint(80f, 0f, arcStart(a), 0.02f)
        assertPoint(20f, 0f, arcEnd(a), 0.02f)
        assertEquals(PI.toFloat(), a.sweepAngle, 1e-3f)
        assertAngle(0f, a.startAngle, 1e-3f)
        assertStyle(a)
        // removedPreview 采样点应落在被剪掉的顶部半圆上
        assertTrue(out.removedPreview.size >= 2)
        for (p in out.removedPreview) {
            val d = sqrt((p.x - 50f) * (p.x - 50f) + p.y * p.y)
            assertEquals(30f, d, 0.05f)
        }
        assertPoint(20f, 0f, out.removedPreview.first(), 0.05f)
        assertPoint(80f, 0f, out.removedPreview.last(), 0.05f)
    }

    @Test
    fun ellipseTrimTwoCutsProducesArcWithEndpoints() {
        val e = circle(50f, 0f, 40f, 20f)
        val cuts = listOf(seg(0f, 0f, 100f, 0f))
        val tap = Point2D(50f, -20f)
        val out = TrimGeometry.trimAt(e, tap, cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val a = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertEquals(50f, a.centerX, 0.02f)
        assertEquals(0f, a.centerY, 0.02f)
        assertEquals(40f, a.rx, 0.02f)
        assertEquals(20f, a.ry, 0.02f)
        assertEquals(0f, a.rotation, 1e-4f)
        assertPoint(90f, 0f, arcStart(a), 0.02f)
        assertPoint(10f, 0f, arcEnd(a), 0.02f)
        assertEquals(PI.toFloat(), a.sweepAngle, 1e-3f)
        assertStyle(a)
    }

    @Test
    fun circleTrimWithThreeCutsOnlyRemovesClickedInterval() {
        val c = circle(0f, 0f, 50f, 50f)
        val cuts = listOf(
            seg(-60f, 0f, 60f, 0f),   // 切点 θ=0 (50,0) 与 θ=π (-50,0)
            seg(0f, -70f, 0f, 0f)     // 切点 θ=3π/2 (0,-50)
        )
        val tap = Point2D(0f, 50f) // θ=π/2，落在 [0, π] 区间
        val out = TrimGeometry.trimAt(c, tap, cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val a = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertPoint(-50f, 0f, arcStart(a), 0.03f)
        assertPoint(50f, 0f, arcEnd(a), 0.03f)
        assertEquals(PI.toFloat(), a.sweepAngle, 1e-3f)
        assertAngle(PI.toFloat(), a.startAngle, 1e-3f)
        assertEquals(0f, a.rotation, 1e-4f)
        // 剩余弧跨过另一个切点 (0,-50)
        assertPoint(0f, -50f, arcMid(a), 0.03f)
    }

    @Test
    fun ellipseTrimWithThreeCutsOnlyRemovesClickedInterval() {
        val e = circle(0f, 0f, 80f, 50f)
        val cuts = listOf(
            seg(-100f, 0f, 100f, 0f), // θ=0 (80,0) 与 θ=π (-80,0)
            seg(0f, -70f, 0f, 0f)     // θ=3π/2 (0,-50)
        )
        val tap = Point2D(0f, 50f) // θ=π/2
        val out = TrimGeometry.trimAt(e, tap, cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val a = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertEquals(80f, a.rx, 0.03f)
        assertEquals(50f, a.ry, 0.03f)
        assertPoint(-80f, 0f, arcStart(a), 0.03f)
        assertPoint(80f, 0f, arcEnd(a), 0.03f)
        assertEquals(PI.toFloat(), a.sweepAngle, 1e-3f)
        assertPoint(0f, -50f, arcMid(a), 0.03f)
    }

    @Test
    fun circleTrimSingleCutAndTangentReturnNull() {
        val c = circle(0f, 0f, 50f, 50f)
        // 径向线段只在 (0,-50) 交圆一次
        assertNull(TrimGeometry.trimAt(c, Point2D(0f, 50f), listOf(radialSeg((-PI / 2.0).toFloat())), epsFor()))
        // 切线 x=50 只切 (50,0)
        assertNull(TrimGeometry.trimAt(c, Point2D(0f, 50f), listOf(seg(50f, -10f, 50f, 10f)), epsFor()))
    }

    @Test
    fun circleAndEllipseTrimWithConcentricBoundariesReturnNull() {
        val c = circle(0f, 0f, 50f, 50f)
        assertNull(TrimGeometry.trimAt(c, Point2D(50f, 0f), listOf(fullEllipse(0f, 0f, 30f, 30f)), epsFor()))
        val concentricFromCutCurves = TrimGeometry.cutCurvesOf(circle(0f, 0f, 30f, 30f), 1)
        assertNull(TrimGeometry.trimAt(c, Point2D(50f, 0f), concentricFromCutCurves, epsFor()))
        val e = circle(0f, 0f, 60f, 40f)
        assertNull(TrimGeometry.trimAt(e, Point2D(0f, -40f), listOf(fullEllipse(0f, 0f, 30f, 20f)), epsFor()))
    }

    @Test
    fun rotatedEllipseTrimPreservesRotationAndArcEndpoints() {
        val rot = (PI / 6.0).toFloat()
        val e = circle(50f, 30f, 40f, 20f, rotation = rot)
        val axisX = cos(rot)
        val axisY = sin(rot)
        val boundary = seg(
            50f - 60f * axisX, 30f - 60f * axisY,
            50f + 60f * axisX, 30f + 60f * axisY
        )
        val tap = ellipsePoint(50f, 30f, 40f, 20f, rot, (PI / 2.0).toFloat())
        val out = TrimGeometry.trimAt(e, tap, listOf(boundary), epsFor())!!
        assertEquals(1, out.replacements.size)
        val a = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertEquals(50f, a.centerX, 0.02f)
        assertEquals(30f, a.centerY, 0.02f)
        assertEquals(40f, a.rx, 0.02f)
        assertEquals(20f, a.ry, 0.02f)
        assertEquals(rot, a.rotation, 1e-3f)
        // 点击区间 [0, π]；剩余从 θ=π 起点，沿正 sweep 绕到 θ=2π(0)
        val pStart = ellipsePoint(50f, 30f, 40f, 20f, rot, PI.toFloat())
        val pEnd = ellipsePoint(50f, 30f, 40f, 20f, rot, 0f)
        assertPoint(pStart, arcStart(a), 0.03f)
        assertPoint(pEnd, arcEnd(a), 0.03f)
        assertEquals(PI.toFloat(), a.sweepAngle, 1e-3f)
        assertStyle(a)
    }

    // ─── 圆弧 TR ───────────────────────────────────────────

    @Test
    fun arcTrimHeadShortensStartAngle() {
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = (PI / 2.0).toFloat())
        val cut = radialSeg((PI / 6.0).toFloat()) // θ=30°
        val tap = polar(50f, (PI / 12.0).toFloat()) // θ=15°
        val out = TrimGeometry.trimAt(a, tap, listOf(cut), epsFor())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertEquals(0f, r.centerX, 0.02f)
        assertEquals(0f, r.centerY, 0.02f)
        assertEquals(50f, r.rx, 0.02f)
        assertEquals(50f, r.ry, 0.02f)
        assertEquals(0f, r.rotation, 1e-4f)
        assertEquals((PI / 6.0).toFloat(), r.startAngle, 1e-3f)
        assertEquals((PI / 3.0).toFloat(), r.sweepAngle, 1e-3f)
        assertPoint(43.30127f, 25f, arcStart(r), 0.03f)
        assertPoint(0f, 50f, arcEnd(r), 0.03f)
        assertStyle(r)
    }

    @Test
    fun arcTrimTailShortensEndAngle() {
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = (PI / 2.0).toFloat())
        val cut = radialSeg((PI / 3.0).toFloat()) // θ=60°
        val tap = polar(50f, (5.0 * PI / 12.0).toFloat()) // θ=75°
        val out = TrimGeometry.trimAt(a, tap, listOf(cut), epsFor())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertAngle(0f, r.startAngle, 1e-3f)
        assertEquals((PI / 3.0).toFloat(), r.sweepAngle, 1e-3f)
        assertPoint(50f, 0f, arcStart(r), 0.03f)
        assertPoint(25f, 43.30127f, arcEnd(r), 0.03f)
        assertStyle(r)
    }

    @Test
    fun arcTrimMiddleSplitsIntoTwoSweepsConservingTotal() {
        val originalSweep = PI.toFloat()
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = originalSweep)
        val cuts = listOf(
            radialSeg((PI / 4.0).toFloat()),        // θ=45°
            radialSeg((3.0 * PI / 4.0).toFloat())   // θ=135°
        )
        val tap = Point2D(0f, 50f) // θ=90° 在中间区间
        val out = TrimGeometry.trimAt(a, tap, cuts, epsFor())!!
        assertEquals(2, out.replacements.size)
        val first = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        val second = out.replacements[1] as DrawingPrimitive.ArcPrimitive
        // 先 start 侧 [0, 45°]
        assertAngle(0f, first.startAngle, 1e-3f)
        assertEquals((PI / 4.0).toFloat(), first.sweepAngle, 1e-3f)
        assertPoint(50f, 0f, arcStart(first), 0.03f)
        assertPoint(35.35534f, 35.35534f, arcEnd(first), 0.03f)
        // 后 end 侧 [135°, 180°]
        assertAngle((3.0 * PI / 4.0).toFloat(), second.startAngle, 1e-3f)
        assertEquals((PI / 4.0).toFloat(), second.sweepAngle, 1e-3f)
        assertPoint(-35.35534f, 35.35534f, arcStart(second), 0.03f)
        assertPoint(-50f, 0f, arcEnd(second), 0.03f)
        // 两片扫角 + 被剪区间扫角 = 原扫角
        val removedSweep = (PI / 2.0).toFloat()
        assertEquals(originalSweep, first.sweepAngle + second.sweepAngle + removedSweep, 1e-3f)
        assertStyle(first)
        assertStyle(second)
    }

    @Test
    fun arcTrimIgnoresBoundaryIntersectionOutsideSweep() {
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = (PI / 2.0).toFloat())
        val outside = radialSeg(PI.toFloat()) // θ=π，扫角外
        val inside = radialSeg((PI / 4.0).toFloat()) // θ=π/4，扫角内
        val tap = polar(50f, (PI / 8.0).toFloat()) // θ=22.5°
        // 只有扫角外边界 → 无切点
        assertNull(TrimGeometry.trimAt(a, tap, listOf(outside), epsFor()))
        // 加一条扫角内边界 → 只按 θ=π/4 切；点前半段剪头，剩 [π/4, π/2]
        val out = TrimGeometry.trimAt(a, tap, listOf(outside, inside), epsFor())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        assertEquals((PI / 4.0).toFloat(), r.startAngle, 1e-3f)
        assertEquals((PI / 4.0).toFloat(), r.sweepAngle, 1e-3f)
        assertPoint(35.35534f, 35.35534f, arcStart(r), 0.03f)
        assertPoint(0f, 50f, arcEnd(r), 0.03f)
    }

    @Test
    fun arcTrimAcrossZeroSeamSplitsCorrectly() {
        val start = (7.0 * PI / 4.0).toFloat() // 315°，跨 0
        val sweep = (PI / 2.0).toFloat()       // 到 45°
        val a = arc(0f, 0f, 50f, 50f, startAngle = start, sweepAngle = sweep)
        val cuts = listOf(
            radialSeg((-PI / 8.0).toFloat()), // 337.5°
            radialSeg((PI / 8.0).toFloat())   // 22.5°
        )
        val tap = Point2D(50f, 0f) // θ=0 在弧内，位于两切点之间
        val out = TrimGeometry.trimAt(a, tap, cuts, epsFor())!!
        assertEquals(2, out.replacements.size)
        val first = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        val second = out.replacements[1] as DrawingPrimitive.ArcPrimitive
        // 先 start 侧 [315°, 337.5°]
        assertAngle(start, first.startAngle, 1e-3f)
        assertEquals((PI / 8.0).toFloat(), first.sweepAngle, 1e-3f)
        assertPoint(35.35534f, -35.35534f, arcStart(first), 0.03f)
        assertPoint(46.19402f, -19.13400f, arcEnd(first), 0.03f)
        // 后 end 侧 [22.5°, 45°]
        assertAngle((PI / 8.0).toFloat(), second.startAngle, 1e-3f)
        assertEquals((PI / 8.0).toFloat(), second.sweepAngle, 1e-3f)
        assertPoint(46.19402f, 19.13400f, arcStart(second), 0.03f)
        assertPoint(35.35534f, 35.35534f, arcEnd(second), 0.03f)
        assertStyle(first)
        assertStyle(second)
    }

    // ─── 圆弧 EX ───────────────────────────────────────────

    @Test
    fun arcExtendEndAlongSweepToNearestBoundary() {
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = (PI / 2.0).toFloat())
        val boundaries = listOf(
            radialSeg((3.0 * PI / 4.0).toFloat()), // 135°
            radialSeg(PI.toFloat())                 // 180°
        )
        // tap 在 u = 2/3 >= 0.5 的半边 → 延伸尾端
        val tap = polar(50f, (PI / 3.0).toFloat())
        val out = TrimGeometry.extendAt(a, tap, boundaries, epsFor())!!
        val r = out.replacement as DrawingPrimitive.ArcPrimitive
        assertEquals(0f, r.centerX, 0.02f)
        assertEquals(0f, r.centerY, 0.02f)
        assertEquals(50f, r.rx, 0.02f)
        assertEquals(50f, r.ry, 0.02f)
        assertEquals(0f, r.rotation, 1e-4f)
        assertAngle(0f, r.startAngle, 1e-3f)
        assertEquals((3.0 * PI / 4.0).toFloat(), r.sweepAngle, 1e-3f)
        assertPoint(50f, 0f, arcStart(r), 0.03f)
        assertPoint(-35.35534f, 35.35534f, arcEnd(r), 0.03f)
        assertStyle(r)
        assertTrue(out.addedPreview.size >= 2)
        assertPoint(0f, 50f, out.addedPreview.first(), 0.03f)
        assertPoint(-35.35534f, 35.35534f, out.addedPreview.last(), 0.03f)
    }

    @Test
    fun arcExtendStartBackwardAlongSweepToNearestBoundary() {
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = (PI / 2.0).toFloat())
        val boundaries = listOf(
            radialSeg((-PI / 4.0).toFloat()), // -45°
            radialSeg((-PI / 2.0).toFloat())  // -90°
        )
        // tap 在 u = 1/3 < 0.5 的半边 → 延伸起端（反向扫）
        val tap = polar(50f, (PI / 6.0).toFloat())
        val out = TrimGeometry.extendAt(a, tap, boundaries, epsFor())!!
        val r = out.replacement as DrawingPrimitive.ArcPrimitive
        assertEquals(0f, r.centerX, 0.02f)
        assertEquals(0f, r.centerY, 0.02f)
        assertEquals(50f, r.rx, 0.02f)
        assertEquals(50f, r.ry, 0.02f)
        assertEquals(0f, r.rotation, 1e-4f)
        assertAngle((-PI / 4.0).toFloat(), r.startAngle, 1e-3f)
        assertEquals((3.0 * PI / 4.0).toFloat(), r.sweepAngle, 1e-3f)
        assertPoint(35.35534f, -35.35534f, arcStart(r), 0.03f)
        assertPoint(0f, 50f, arcEnd(r), 0.03f)
        assertStyle(r)
        assertTrue(out.addedPreview.size >= 2)
        assertPoint(50f, 0f, out.addedPreview.first(), 0.03f)
        assertPoint(35.35534f, -35.35534f, out.addedPreview.last(), 0.03f)
    }

    @Test
    fun arcExtendRejectsResultThatWouldCompleteFullCircle() {
        val full = (2.0 * PI).toFloat()
        val sweep = full - 0.1f
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = sweep)
        val tap = polar(50f, sweep * 0.75f) // u=0.75 在尾端半边
        // 距满圆 0.01 rad：允许
        val allowed = TrimGeometry.extendAt(a, tap, listOf(radialSeg(full - 0.01f)), epsFor())!!
        val r = allowed.replacement as DrawingPrimitive.ArcPrimitive
        assertEquals(full - 0.01f, r.sweepAngle, 0.02f)
        // 距满圆 0.0005 rad：|sweep| >= 2π - 1e-3 → 拒绝
        assertNull(TrimGeometry.extendAt(a, tap, listOf(radialSeg(full - 0.0005f)), epsFor()))
    }

    @Test
    fun arcExtendReturnsNullWhenSelectedSideCannotReachBoundary() {
        val a = arc(0f, 0f, 50f, 50f, startAngle = 0f, sweepAngle = (PI / 2.0).toFloat())
        // 边界只在起端 θ=0：点尾端半边沿正 sweep 绕回起端会凑满整圆（2π）→ 拒绝
        assertNull(TrimGeometry.extendAt(a, polar(50f, (PI / 3.0).toFloat()), listOf(radialSeg(0f)), epsFor()))
        // 边界只在尾端 θ=π/2：点起端半边反向绕到尾端同样凑满整圆 → 拒绝
        assertNull(
            TrimGeometry.extendAt(
                a, polar(50f, (PI / 6.0).toFloat()),
                listOf(radialSeg((PI / 2.0).toFloat())), epsFor()
            )
        )
        // 完全不与目标圆相交的边界 → 无延伸
        assertNull(
            TrimGeometry.extendAt(
                a, polar(50f, (PI / 3.0).toFloat()),
                listOf(seg(200f, -10f, 200f, 10f)), epsFor()
            )
        )
    }

    @Test
    fun extendAtAndExtendToBoundaryRejectClosedTargets() {
        val forward = listOf(seg(150f, -10f, 150f, 10f))
        val r = rect(0f, 0f, 100f, 60f)
        assertNull(TrimGeometry.extendAt(r, Point2D(50f, 60f), forward, epsFor()))
        assertNull(TrimGeometry.extendToBoundary(r, forward, epsFor()))
        val c = circle(0f, 0f, 50f, 50f)
        assertNull(TrimGeometry.extendAt(c, Point2D(50f, 0f), listOf(seg(80f, -10f, 80f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendToBoundary(c, listOf(seg(80f, -10f, 80f, 10f)), epsFor()))
    }

    // ─── 椭圆 × 椭圆 ───────────────────────────────────────

    @Test
    fun eccentricCirclesTwoCutsTrimTargetCircle() {
        val target = circle(0f, 0f, 50f, 50f)
        val boundary = circle(40f, 0f, 50f, 50f)
        val cuts = TrimGeometry.cutCurvesOf(boundary, 1)
        assertEquals(1, cuts.size)
        val out = TrimGeometry.trimAt(target, Point2D(0f, -50f), cuts, epsFor())!!
        assertEquals(1, out.replacements.size)
        val a = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        val y = sqrt(2500.0 - 400.0).toFloat() // 45.82576
        // 切点 (20, ±45.8258)；点击顶部 (0,-50) 落在 [θ1, 2π-θ1] 大区间
        assertPoint(20f, -y, arcStart(a), 0.05f)
        assertPoint(20f, y, arcEnd(a), 0.05f)
        val theta1 = atan2(y, 20f)
        assertEquals(2f * theta1, a.sweepAngle, 5e-3f)
        assertEquals(0f, a.rotation, 1e-4f)
        assertPoint(50f, 0f, arcMid(a), 0.05f) // 剩余弧经过右侧 (50,0)
    }

    @Test
    fun eccentricEllipsesTwoCutsTrimTargetEllipse() {
        val target = circle(0f, 0f, 60f, 40f)
        val boundary = fullEllipse(40f, 0f, 60f, 40f)
        val out = TrimGeometry.trimAt(target, Point2D(0f, -40f), listOf(boundary), epsFor())!!
        assertEquals(1, out.replacements.size)
        val a = out.replacements[0] as DrawingPrimitive.ArcPrimitive
        val y = (40.0 * sqrt(8.0 / 9.0)).toFloat() // 37.71234
        assertPoint(20f, -y, arcStart(a), 0.05f)
        assertPoint(20f, y, arcEnd(a), 0.05f)
        // 椭圆参数角：cosθ=20/60=1/3，sinθ=y/40；剩余弧扫角 = 2θ1
        val theta1 = atan2(y / 40f, 20f / 60f)
        assertEquals(2f * theta1, a.sweepAngle, 5e-3f)
        assertEquals(60f, a.rx, 0.03f)
        assertEquals(40f, a.ry, 0.03f)
        assertEquals(0f, a.rotation, 1e-4f)
        assertPoint(60f, 0f, arcMid(a), 0.05f)
    }

    @Test
    fun tangentCirclesSingleIntersectionReturnsNull() {
        val target = circle(0f, 0f, 50f, 50f)
        val boundary = circle(100f, 0f, 50f, 50f)
        val cuts = TrimGeometry.cutCurvesOf(boundary, 1)
        assertNull(TrimGeometry.trimAt(target, Point2D(0f, -50f), cuts, epsFor()))
    }

    @Test
    fun tangentEllipsesSingleIntersectionReturnsNull() {
        val target = circle(0f, 0f, 60f, 40f)
        val boundary = fullEllipse(120f, 0f, 60f, 40f)
        assertNull(TrimGeometry.trimAt(target, Point2D(0f, -40f), listOf(boundary), epsFor()))
    }

    // ─── extendToBoundary ──────────────────────────────────

    @Test
    fun extendToBoundaryPicksShorterEndWhenBothReachable() {
        // 边界椭圆中心 (0,0)、rx=150 包住线 (0,0)-(50,0)：交于 x=-150 / x=150
        // 末端延伸 100 < 起端延伸 150 → 挑末端
        val l = line(0f, 0f, 50f, 0f)
        val out = TrimGeometry.extendToBoundary(l, listOf(fullEllipse(0f, 0f, 150f, 10f)), epsFor())!!
        val r = out.replacement as DrawingPrimitive.LinePrimitive
        assertPoint(0f, 0f, Point2D(r.startX, r.startY), 0.02f)
        assertPoint(150f, 0f, Point2D(r.endX, r.endY), 0.05f)
        assertStyle(r)
        assertTrue(out.addedPreview.size >= 2)
        assertPoint(50f, 0f, out.addedPreview.first(), 0.02f)
        assertPoint(150f, 0f, out.addedPreview.last(), 0.05f)
    }

    @Test
    fun extendToBoundaryPicksShorterStartWhenBothReachable() {
        // 边界椭圆中心 (60,0)、rx=120 → 与 y=0 交于 x=-60 / x=180
        // 线 (0,0)-(100,0)：起端延伸 60 < 末端 80 → 选起端
        val l = line(0f, 0f, 100f, 0f)
        val out = TrimGeometry.extendToBoundary(l, listOf(fullEllipse(60f, 0f, 120f, 10f)), epsFor())!!
        val r = out.replacement as DrawingPrimitive.LinePrimitive
        assertPoint(-60f, 0f, Point2D(r.startX, r.startY), 0.05f)
        assertPoint(100f, 0f, Point2D(r.endX, r.endY), 0.02f)
        assertTrue(out.addedPreview.size >= 2)
        assertPoint(0f, 0f, out.addedPreview.first(), 0.02f)
        assertPoint(-60f, 0f, out.addedPreview.last(), 0.05f)
    }

    @Test
    fun extendToBoundaryExtendsOnlyReachableSide() {
        val l = line(0f, 0f, 100f, 0f)
        val forward = TrimGeometry.extendToBoundary(l, listOf(seg(150f, -10f, 150f, 10f)), epsFor())!!
        val rf = forward.replacement as DrawingPrimitive.LinePrimitive
        // replacement 是延伸后的完整目标：仅改 endX，start 保持 (0,0)
        assertPoint(0f, 0f, Point2D(rf.startX, rf.startY), 0.02f)
        assertPoint(150f, 0f, Point2D(rf.endX, rf.endY), 0.05f)
        assertPoint(100f, 0f, forward.addedPreview.first(), 0.02f)
        assertPoint(150f, 0f, forward.addedPreview.last(), 0.05f)

        val backward = TrimGeometry.extendToBoundary(l, listOf(seg(-60f, -10f, -60f, 10f)), epsFor())!!
        val rb = backward.replacement as DrawingPrimitive.LinePrimitive
        assertPoint(-60f, 0f, Point2D(rb.startX, rb.startY), 0.05f)
        assertPoint(100f, 0f, Point2D(rb.endX, rb.endY), 0.02f)
        assertPoint(0f, 0f, backward.addedPreview.first(), 0.02f)
        assertPoint(-60f, 0f, backward.addedPreview.last(), 0.05f)
    }

    @Test
    fun extendToBoundaryWithMultipleCurvesPicksNearestIntersection() {
        val l = line(0f, 0f, 100f, 0f)
        val boundaryRect = rect(150f, -40f, 250f, 40f)
        val boundary = TrimGeometry.cutCurvesOf(boundaryRect, 3)
        assertEquals(4, boundary.size)
        val out = TrimGeometry.extendToBoundary(l, boundary, epsFor())!!
        val r = out.replacement as DrawingPrimitive.LinePrimitive
        assertPoint(0f, 0f, Point2D(r.startX, r.startY), 0.02f)
        assertPoint(150f, 0f, Point2D(r.endX, r.endY), 0.05f)
        assertPoint(150f, 0f, out.addedPreview.last(), 0.05f)
    }

    @Test
    fun extendToBoundaryWithNoReachableSideReturnsNull() {
        val l = line(0f, 0f, 100f, 0f)
        // 边界只切目标本体内部
        assertNull(TrimGeometry.extendToBoundary(l, listOf(seg(50f, -10f, 50f, 10f)), epsFor()))
        // 边界平行于延长线
        assertNull(TrimGeometry.extendToBoundary(l, listOf(seg(0f, 10f, 100f, 10f)), epsFor()))
        // 边界在 x=150 但 y 范围不碰 y=0
        assertNull(TrimGeometry.extendToBoundary(l, listOf(seg(150f, 5f, 150f, 20f)), epsFor()))
        // 无边界
        assertNull(TrimGeometry.extendToBoundary(l, emptyList(), epsFor()))
    }

    // ─── 退化 ──────────────────────────────────────────────

    @Test
    fun degenerateCollinearAndZeroLengthAreSafe() {
        val l = line(0f, 0f, 100f, 0f)
        // 共线边界
        assertNull(TrimGeometry.trimAt(l, Point2D(30f, 0f), listOf(seg(20f, 0f, 40f, 0f)), epsFor()))
        assertNull(TrimGeometry.extendAt(l, Point2D(80f, 0f), listOf(seg(120f, 0f, 160f, 0f)), epsFor()))
        assertNull(TrimGeometry.extendToBoundary(l, listOf(seg(120f, 0f, 160f, 0f)), epsFor()))
        // 零长目标
        val zero = line(10f, 10f, 10f, 10f)
        assertNull(TrimGeometry.trimAt(zero, Point2D(10f, 10f), listOf(seg(0f, 10f, 20f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendAt(zero, Point2D(10f, 10f), listOf(seg(0f, 10f, 20f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendToBoundary(zero, listOf(seg(0f, 10f, 20f, 10f)), epsFor()))
        // 零长边界
        assertNull(TrimGeometry.trimAt(l, Point2D(50f, 0f), listOf(seg(40f, 0f, 40f, 0f)), epsFor()))
        assertNull(TrimGeometry.extendAt(l, Point2D(80f, 0f), listOf(seg(140f, 0f, 140f, 0f)), epsFor()))
        assertNull(TrimGeometry.extendToBoundary(l, listOf(seg(140f, 0f, 140f, 0f)), epsFor()))
    }

    @Test
    fun degenerateNonFiniteCoordinatesAreSafe() {
        val nan = Float.NaN
        val inf = Float.POSITIVE_INFINITY
        val badLine = line(nan, 0f, 100f, 0f)
        assertTrue(TrimGeometry.cutCurvesOf(badLine, 0).isEmpty())
        assertNull(TrimGeometry.trimAt(badLine, Point2D(50f, 0f), listOf(seg(40f, -10f, 40f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendAt(badLine, Point2D(80f, 0f), listOf(seg(140f, -10f, 140f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendToBoundary(badLine, listOf(seg(140f, -10f, 140f, 10f)), epsFor()))
        assertNull(TrimGeometry.clickParam(badLine, Point2D(50f, 0f)))

        val infLine = line(0f, 0f, inf, 0f)
        assertTrue(TrimGeometry.cutCurvesOf(infLine, 0).isEmpty())
        assertNull(TrimGeometry.trimAt(infLine, Point2D(50f, 0f), listOf(seg(40f, -10f, 40f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendAt(infLine, Point2D(80f, 0f), listOf(seg(140f, -10f, 140f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendToBoundary(infLine, listOf(seg(140f, -10f, 140f, 10f)), epsFor()))

        // 非有限边界曲线
        val l = line(0f, 0f, 100f, 0f)
        val badBoundary = listOf(
            TrimGeometry.CutCurve.Seg(Point2D(nan, -10f), Point2D(40f, 10f), 0),
            TrimGeometry.CutCurve.EllipticArc(nan, 0f, 30f, 30f, 0f, 0f, (2.0 * PI).toFloat(), 1)
        )
        assertNull(TrimGeometry.trimAt(l, Point2D(50f, 0f), badBoundary, epsFor()))
        assertNull(TrimGeometry.extendAt(l, Point2D(80f, 0f), badBoundary, epsFor()))
        assertNull(TrimGeometry.extendToBoundary(l, badBoundary, epsFor()))

        // 非有限的弧/圆目标
        val badArc = arc(0f, 0f, 50f, 50f, startAngle = nan, sweepAngle = 1f)
        assertTrue(TrimGeometry.cutCurvesOf(badArc, 0).isEmpty())
        assertNull(TrimGeometry.trimAt(badArc, Point2D(50f, 0f), listOf(seg(40f, -40f, 40f, 40f)), epsFor()))
        assertNull(TrimGeometry.extendAt(badArc, Point2D(0f, 50f), listOf(seg(0f, 40f, 0f, 60f)), epsFor()))
        val badCircle = circle(0f, 0f, 50f, 50f).copy(centerX = nan)
        assertTrue(TrimGeometry.cutCurvesOf(badCircle, 0).isEmpty())
        assertNull(TrimGeometry.trimAt(badCircle, Point2D(50f, 0f), listOf(seg(40f, -40f, 40f, 40f)), epsFor()))
    }

    @Test
    fun degenerateCircleWithBothAxesTooSmallIsIgnored() {
        val tiny = circle(0f, 0f, 0.2f, 0.3f)
        assertTrue(TrimGeometry.cutCurvesOf(tiny, 0).isEmpty())
        assertNull(TrimGeometry.trimAt(tiny, Point2D(0f, 0f), listOf(seg(-10f, -10f, 10f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendAt(tiny, Point2D(0f, 0f), listOf(seg(20f, -10f, 20f, 10f)), epsFor()))
    }

    @Test
    fun degenerateSingleAxisCircleIsHandledAsLineSegment() {
        val flat = circle(50f, 30f, 20f, 0.2f)
        val curves = TrimGeometry.cutCurvesOf(flat, 2)
        assertEquals(1, curves.size)
        val s = curves[0] as TrimGeometry.CutCurve.Seg
        assertEquals(2, s.ownerIndex)
        assertPoint(30f, 30f, s.a, 1e-3f)
        assertPoint(70f, 30f, s.b, 1e-3f)

        val out = TrimGeometry.trimAt(
            flat, Point2D(35f, 30f),
            listOf(seg(50f, 20f, 50f, 40f)), epsFor()
        )
        assertNotNull(out)
        out!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.LinePrimitive
        assertPoint(50f, 30f, Point2D(r.startX, r.startY), 0.02f)
        assertPoint(70f, 30f, Point2D(r.endX, r.endY), 0.02f)
        assertStyle(r)
    }

    @Test
    fun unsupportedPrimitiveTrimAndExtendReturnNull() {
        val fh = DrawingPrimitive.FreehandPath(
            points = listOf(
                Point2D(0f, 0f), Point2D(100f, 0f),
                Point2D(100f, 50f), Point2D(0f, 50f)
            ),
            isClosed = true, color = Color.Black, strokeWidth = 1f
        )
        val cuts = listOf(seg(40f, -10f, 40f, 10f))
        assertTrue(TrimGeometry.cutCurvesOf(fh, 0).isNotEmpty())
        assertNull(TrimGeometry.trimAt(fh, Point2D(20f, 0f), cuts, epsFor()))
        assertNull(TrimGeometry.extendAt(fh, Point2D(80f, 0f), listOf(seg(140f, -10f, 140f, 10f)), epsFor()))
        assertNull(TrimGeometry.extendToBoundary(fh, listOf(seg(140f, -10f, 140f, 10f)), epsFor()))
    }
}
