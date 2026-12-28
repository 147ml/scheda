package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.hypot

/**
 * TrimGeometry 开放手绘 FreehandPath EX 分支单测：
 * extendAt 末端追加 / 起端前插、sharp 标记与索引重映射、射线方向与最近交点、
 * extendToBoundary 两端世界延伸长度比较、addedPreview、闭合/退化 null 口径与样式保留。
 */
class TrimGeometryFreehandExtendTest {

    private val testStyle = LineStyle(LineType.DASHED, dashLength = 10f, gapLength = 4f)

    private fun eps(): Float = TrimGeometry.epsLen(100f)

    private fun freehand(
        points: List<Point2D>,
        isClosed: Boolean = false,
        sharpCorners: Set<Int> = emptySet(),
        color: Color = Color.Red,
        strokeWidth: Float = 2.5f,
        layerId: Int = 3,
        lineStyle: LineStyle = testStyle,
        lineScaleFactor: Float = 1.7f
    ) = DrawingPrimitive.FreehandPath(
        points = points,
        isClosed = isClosed,
        color = color,
        strokeWidth = strokeWidth,
        layerId = layerId,
        lineStyle = lineStyle,
        lineScaleFactor = lineScaleFactor,
        sharpCorners = sharpCorners
    )

    private fun seg(ax: Float, ay: Float, bx: Float, by: Float, owner: Int = 0) =
        TrimGeometry.CutCurve.Seg(Point2D(ax, ay), Point2D(bx, by), owner)

    private fun arc(
        cx: Float, cy: Float, rx: Float, ry: Float,
        start: Float = 0f, sweep: Float = (2.0 * PI).toFloat(),
        rotation: Float = 0f, owner: Int = 0
    ) = TrimGeometry.CutCurve.EllipticArc(cx, cy, rx, ry, rotation, start, sweep, owner)

    private fun circleCurves(cx: Float, cy: Float, rx: Float, ry: Float): List<TrimGeometry.CutCurve> =
        TrimGeometry.cutCurvesOf(
            DrawingPrimitive.CirclePrimitive(
                centerX = cx, centerY = cy,
                endX = cx + rx, endY = cy,
                rotation = 0f, rx = rx, ry = ry,
                color = Color.Blue, strokeWidth = 1f
            ),
            4
        )

    private fun dist(a: Point2D, b: Point2D): Double =
        hypot(a.x.toDouble() - b.x.toDouble(), a.y.toDouble() - b.y.toDouble())

    private fun assertPoint(x: Float, y: Float, p: Point2D, delta: Float = 0.02f) {
        assertEquals("x", x, p.x, delta)
        assertEquals("y", y, p.y, delta)
    }

    private fun assertPoints(expected: List<Pair<Float, Float>>, actual: List<Point2D>, delta: Float = 0.02f) {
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

    private fun hasDirectSeg(
        curves: List<TrimGeometry.CutCurve>,
        ax: Float, ay: Float, bx: Float, by: Float
    ): Boolean = curves.any {
        it is TrimGeometry.CutCurve.Seg &&
            dist(it.a, Point2D(ax, ay)) <= 0.02 &&
            dist(it.b, Point2D(bx, by)) <= 0.02
    }

    // ─── 1. extendAt：末端追加 / 起端前插 ─────────────────

    @Test
    fun extendAtOpenEndAppendsPointAndSharpensLastTwoPlusNew() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(40f, 0f),
            Point2D(100f, 20f), Point2D(100f, 60f)
        )
        val path = freehand(pts, sharpCorners = setOf(1))
        val snapshot = path.copy()
        // 末端方向 = last - prev = (0, 40) → 向上；tap 在末段，u ≈ 0.93 ≥ 0.5 → END
        val out = TrimGeometry.extendAt(
            path, Point2D(100f, 50f), listOf(seg(50f, 100f, 150f, 100f)), eps()
        )!!
        val r = out.replacement as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertPoints(
            listOf(0f to 0f, 40f to 0f, 100f to 20f, 100f to 60f, 100f to 100f),
            r.points
        )
        // 原 sharp 1 保留；旧末两点 2,3 + 新点 4 标 sharp
        assertEquals(setOf(1, 2, 3, 4), r.sharpCorners)
        assertStyle(r)
        assertEquals(2, out.addedPreview.size)
        assertPoint(100f, 60f, out.addedPreview.first())
        assertPoint(100f, 100f, out.addedPreview.last())
        // 原对象不被修改
        assertEquals(snapshot, path)
        assertEquals(setOf(1), path.sharpCorners)
    }

    @Test
    fun extendAtOpenStartPrependsPointAndRemapsSharpByOne() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(0f, 50f), Point2D(100f, 50f)
        )
        val path = freehand(pts, sharpCorners = setOf(1, 2))
        // 起端方向 = first - second = (0, -50) → 向下；tap 在首段，u ≈ 0.17 < 0.5 → START
        val out = TrimGeometry.extendAt(
            path, Point2D(0f, 25f), listOf(seg(-50f, -40f, 50f, -40f)), eps()
        )!!
        val r = out.replacement as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertPoints(
            listOf(0f to -40f, 0f to 0f, 0f to 50f, 100f to 50f),
            r.points
        )
        // 原 sharp {1,2} → 前插偏移 {2,3}；旧首两点 1,2 + 新点 0 标 sharp → {0,1,2,3}
        assertEquals(setOf(0, 1, 2, 3), r.sharpCorners)
        assertStyle(r)
        assertEquals(2, out.addedPreview.size)
        assertPoint(0f, 0f, out.addedPreview.first())
        assertPoint(0f, -40f, out.addedPreview.last())
    }

    @Test
    fun extendAtChoosesSideByTapUAtHalf() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 100f)))
        // 斜向路径：末端射线 +45° 在 (140,140) 穿竖直边界，起端射线 -135° 在 (-40,-40) 穿竖直边界
        val right = listOf(seg(140f, 130f, 140f, 150f))
        val left = listOf(seg(-40f, -50f, -40f, -30f))
        assertEquals(0.5f, TrimGeometry.clickParam(path, Point2D(50f, 50f))!!, 1e-4f)
        assertEquals(0.49f, TrimGeometry.clickParam(path, Point2D(49f, 49f))!!, 1e-4f)

        // u = 0.5 ≥ 0.5 → END（追加）
        val endOut = TrimGeometry.extendAt(path, Point2D(50f, 50f), right, eps())!!
        val endRep = endOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(listOf(0f to 0f, 100f to 100f, 140f to 140f), endRep.points, 0.05f)
        assertEquals(setOf(0, 1, 2), endRep.sharpCorners)

        // u = 0.49 < 0.5 → START（前插）
        val startOut = TrimGeometry.extendAt(path, Point2D(49f, 49f), left, eps())!!
        val startRep = startOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(listOf(-40f to -40f, 0f to 0f, 100f to 100f), startRep.points, 0.05f)
        assertEquals(setOf(0, 1, 2), startRep.sharpCorners)
    }

    @Test
    fun extendAtTwoPointPathExtendsBothEnds() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))

        // END：u = 0.8 ≥ 0.5 → 追加 (140,0)
        val endOut = TrimGeometry.extendAt(path, Point2D(80f, 0f), listOf(seg(140f, -10f, 140f, 10f)), eps())!!
        val endRep = endOut.replacement as DrawingPrimitive.FreehandPath
        assertFalse(endRep.isClosed)
        assertPoints(listOf(0f to 0f, 100f to 0f, 140f to 0f), endRep.points)
        assertEquals(setOf(0, 1, 2), endRep.sharpCorners)
        assertPoint(100f, 0f, endOut.addedPreview.first())
        assertPoint(140f, 0f, endOut.addedPreview.last())
        assertStyle(endRep)

        // START：u = 0.2 < 0.5 → 前插 (-40,0)
        val startOut = TrimGeometry.extendAt(path, Point2D(20f, 0f), listOf(seg(-40f, -10f, -40f, 10f)), eps())!!
        val startRep = startOut.replacement as DrawingPrimitive.FreehandPath
        assertFalse(startRep.isClosed)
        assertPoints(listOf(-40f to 0f, 0f to 0f, 100f to 0f), startRep.points)
        assertEquals(setOf(0, 1, 2), startRep.sharpCorners)
        assertPoint(0f, 0f, startOut.addedPreview.first())
        assertPoint(-40f, 0f, startOut.addedPreview.last())
        assertStyle(startRep)
    }

    @Test
    fun extendAtRemapsOriginalSharpWithoutShiftOnEndAndWithShiftOnStart() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(40f, 0f),
            Point2D(100f, 20f), Point2D(100f, 60f)
        )
        val path = freehand(pts, sharpCorners = setOf(0, 2))

        // 末端前插？不：追加不改变原索引；原 {0,2} ∪ 旧末两点+新点 {2,3,4} = {0,2,3,4}
        val endOut = TrimGeometry.extendAt(
            path, Point2D(100f, 50f), listOf(seg(50f, 100f, 150f, 100f)), eps()
        )!!
        val endRep = endOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(
            listOf(0f to 0f, 40f to 0f, 100f to 20f, 100f to 60f, 100f to 100f),
            endRep.points
        )
        assertEquals(setOf(0, 2, 3, 4), endRep.sharpCorners)

        // 起端前插：原 {0,2} → {1,3}；旧首两点+新点 {0,1,2} → {0,1,2,3}
        val startOut = TrimGeometry.extendAt(
            path, Point2D(10f, 0f), listOf(seg(-50f, -10f, -50f, 10f)), eps()
        )!!
        val startRep = startOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(
            listOf(-50f to 0f, 0f to 0f, 40f to 0f, 100f to 20f, 100f to 60f),
            startRep.points
        )
        assertEquals(setOf(0, 1, 2, 3), startRep.sharpCorners)
    }

    @Test
    fun extendAtSkipsTrailingAndLeadingDuplicatePointsWhenFindingDirection() {
        // 末点重复：从后往前跳过重复点，方向取 (50,0)→(100,0) 的 +x
        val dupEnd = freehand(
            listOf(Point2D(0f, 0f), Point2D(50f, 0f), Point2D(100f, 0f), Point2D(100f, 0f))
        )
        val endOut = TrimGeometry.extendAt(
            dupEnd, Point2D(100f, 0f), listOf(seg(140f, -10f, 140f, 10f)), eps()
        )!!
        val endRep = endOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(
            listOf(0f to 0f, 50f to 0f, 100f to 0f, 100f to 0f, 140f to 0f),
            endRep.points
        )
        assertEquals(setOf(2, 3, 4), endRep.sharpCorners)

        // 首点重复：从前往后跳过重复点，方向取 (0,0)→(50,0) 的反向 -x
        val dupStart = freehand(
            listOf(Point2D(0f, 0f), Point2D(0f, 0f), Point2D(50f, 0f), Point2D(100f, 0f))
        )
        val startOut = TrimGeometry.extendAt(
            dupStart, Point2D(0f, 0f), listOf(seg(-40f, -10f, -40f, 10f)), eps()
        )!!
        val startRep = startOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(
            listOf(-40f to 0f, 0f to 0f, 0f to 0f, 50f to 0f, 100f to 0f),
            startRep.points
        )
        assertEquals(setOf(0, 1, 2), startRep.sharpCorners)
    }

    // ─── 2. 方向、最近交点、边界类型 ───────────────────────

    @Test
    fun extendAtIgnoresEndpointHitAndPicksNearestForwardIntersection() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))
        // 边界恰在端点 (100,0)：忽略；最近的向前交点为 140
        val boundaries = listOf(
            seg(100f, -10f, 100f, 10f),
            seg(180f, -10f, 180f, 10f),
            seg(140f, -10f, 140f, 10f)
        )
        val out = TrimGeometry.extendAt(path, Point2D(80f, 0f), boundaries, eps())!!
        val r = out.replacement as DrawingPrimitive.FreehandPath
        assertPoints(listOf(0f to 0f, 100f to 0f, 140f to 0f), r.points)
        assertPoint(140f, 0f, out.addedPreview.last())
    }

    @Test
    fun extendAtEllipticArcBoundaryPicksNearestHitOnArc() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))

        // 整圆 center=(160,0) r=40：射线 +x 与圆交于 x=120 (t=20) 与 x=200 (t=100)，取近者
        val full = circleCurves(160f, 0f, 40f, 40f)
        assertTrue(full.single() is TrimGeometry.CutCurve.EllipticArc)
        val fullOut = TrimGeometry.extendAt(path, Point2D(80f, 0f), full, eps())!!
        val fullRep = fullOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(listOf(0f to 0f, 100f to 0f, 120f to 0f), fullRep.points, 0.05f)
        assertPoint(100f, 0f, fullOut.addedPreview.first())
        assertPoint(120f, 0f, fullOut.addedPreview.last(), 0.05f)

        // 右半圆弧 θ∈[-π/2, π/2]：只含 x=200 的命中，x=120 (θ=π) 不在弧上
        val rightHalf = listOf(arc(160f, 0f, 40f, 40f, start = (-PI / 2.0).toFloat(), sweep = PI.toFloat()))
        val halfOut = TrimGeometry.extendAt(path, Point2D(80f, 0f), rightHalf, eps())!!
        val halfRep = halfOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(listOf(0f to 0f, 100f to 0f, 200f to 0f), halfRep.points, 0.05f)
        assertPoint(200f, 0f, halfOut.addedPreview.last(), 0.05f)
    }

    // ─── 3. 渲染直线保证：sharp 标记覆盖旧末/首两点 ────────

    @Test
    fun extendAtMarksOldBoundarySegmentsSharpSoFlattenedRenderingStaysStraight() {
        // END：原末段 p3→p4 (100,20)→(100,60) 追加后变中段；未标 sharp 会被 CR 平滑成曲线
        val endPath = freehand(
            listOf(
                Point2D(0f, 0f), Point2D(0f, 10f), Point2D(50f, 10f),
                Point2D(100f, 20f), Point2D(100f, 60f)
            )
        )
        val endOut = TrimGeometry.extendAt(
            endPath, Point2D(100f, 50f), listOf(seg(50f, 100f, 150f, 100f)), eps()
        )!!
        val endRep = endOut.replacement as DrawingPrimitive.FreehandPath
        assertEquals(setOf(3, 4, 5), endRep.sharpCorners)
        val endCurves = TrimGeometry.freehandCutCurves(endRep, 0, 0.5f)
        assertTrue("旧末两点应保持直线段", hasDirectSeg(endCurves, 100f, 20f, 100f, 60f))
        assertTrue("新增段应为直线段", hasDirectSeg(endCurves, 100f, 60f, 100f, 100f))

        // START：原首段 p0→p1 (0,0)→(40,0) 前插后变中段；未标 sharp 会被 CR 平滑成曲线
        val startPath = freehand(
            listOf(
                Point2D(0f, 0f), Point2D(40f, 0f), Point2D(100f, 20f),
                Point2D(80f, 60f), Point2D(120f, 80f)
            )
        )
        val startOut = TrimGeometry.extendAt(
            startPath, Point2D(10f, 0f), listOf(seg(-50f, -10f, -50f, 10f)), eps()
        )!!
        val startRep = startOut.replacement as DrawingPrimitive.FreehandPath
        assertEquals(setOf(0, 1, 2), startRep.sharpCorners)
        val startCurves = TrimGeometry.freehandCutCurves(startRep, 0, 0.5f)
        assertTrue("新增段应为直线段", hasDirectSeg(startCurves, -50f, 0f, 0f, 0f))
        assertTrue("旧首两点应保持直线段", hasDirectSeg(startCurves, 0f, 0f, 40f, 0f))
    }

    // ─── 4. null 口径 ─────────────────────────────────────

    @Test
    fun extendAtReturnsNullForNoBoundaryWrongDirectionOrEndpointOnly() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))
        val endTap = Point2D(80f, 0f)
        val startTap = Point2D(20f, 0f)

        // 无边界
        assertNull(TrimGeometry.extendAt(path, endTap, emptyList(), eps()))
        assertNull(TrimGeometry.extendAt(path, startTap, emptyList(), eps()))
        assertNull(TrimGeometry.extendToBoundary(path, emptyList(), eps()))

        // 方向无交点（边界与射线不相交）
        assertNull(
            TrimGeometry.extendAt(path, endTap, listOf(seg(140f, 10f, 140f, 20f)), eps())
        )
        // 边界在反方向
        assertNull(
            TrimGeometry.extendAt(path, endTap, listOf(seg(-40f, -10f, -40f, 10f)), eps())
        )
        assertNull(
            TrimGeometry.extendAt(path, startTap, listOf(seg(140f, -10f, 140f, 10f)), eps())
        )
        // 边界恰在端点：忽略 → 无其它交点 → null
        assertNull(
            TrimGeometry.extendAt(path, endTap, listOf(seg(100f, -10f, 100f, 10f)), eps())
        )
        assertNull(
            TrimGeometry.extendAt(path, startTap, listOf(seg(0f, -10f, 0f, 10f)), eps())
        )
        // 退化零长边界
        assertNull(
            TrimGeometry.extendAt(path, endTap, listOf(seg(140f, 0f, 140f, 0f)), eps())
        )
        // 非有限 tap
        assertNull(
            TrimGeometry.extendAt(path, Point2D(Float.NaN, 0f), listOf(seg(140f, -10f, 140f, 10f)), eps())
        )
        // extendToBoundary 两端都不可达
        assertNull(
            TrimGeometry.extendToBoundary(path, listOf(seg(50f, -10f, 50f, 10f)), eps())
        )
        assertNull(
            TrimGeometry.extendToBoundary(path, listOf(seg(140f, 10f, 140f, 20f)), eps())
        )
    }

    @Test
    fun extendRejectsClosedAndDegenerateFreehandPaths() {
        val boundary = listOf(seg(140f, -10f, 140f, 10f))

        // 显式闭合方环
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val closed = freehand(square, isClosed = true, sharpCorners = square.indices.toSet())
        assertNull(TrimGeometry.extendAt(closed, Point2D(100f, 40f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(closed, boundary, eps()))

        // isClosed=false 但首尾几何收口（gap=2 ≤ 2.5% 对角线）→ 按闭合处理
        val geoClosedPts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 80f),
            Point2D(0f, 80f), Point2D(0f, 2f)
        )
        val geoClosed = freehand(geoClosedPts, isClosed = false, sharpCorners = geoClosedPts.indices.toSet())
        assertTrue(isClosedFreehandPath(geoClosed))
        assertNull(TrimGeometry.extendAt(geoClosed, Point2D(0f, 40f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(geoClosed, boundary, eps()))

        // 退化：空 / 单点 / 重合两点 / 非有限坐标
        val empty = freehand(emptyList())
        assertNull(TrimGeometry.extendAt(empty, Point2D(0f, 0f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(empty, boundary, eps()))
        val single = freehand(listOf(Point2D(5f, 5f)))
        assertNull(TrimGeometry.extendAt(single, Point2D(5f, 5f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(single, boundary, eps()))
        val zero = freehand(listOf(Point2D(5f, 5f), Point2D(5f, 5f)))
        assertNull(TrimGeometry.extendAt(zero, Point2D(5f, 5f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(zero, boundary, eps()))
        val nan = freehand(listOf(Point2D(Float.NaN, 0f), Point2D(100f, 0f)))
        assertNull(TrimGeometry.extendAt(nan, Point2D(20f, 0f), boundary, eps()))
        assertNull(TrimGeometry.extendToBoundary(nan, boundary, eps()))
    }

    // ─── 5. extendToBoundary：两端世界长度比较 ─────────────

    @Test
    fun extendToBoundaryOpenFreehandPicksShorterWorldSide() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))

        // 圆 center=(45,0) r=80：起点侧命中 x=-35（延伸 35），末端侧 x=125（延伸 25）→ 选末端
        val pickEnd = TrimGeometry.extendToBoundary(path, circleCurves(45f, 0f, 80f, 80f), eps())!!
        val endRep = pickEnd.replacement as DrawingPrimitive.FreehandPath
        assertFalse(endRep.isClosed)
        assertPoints(listOf(0f to 0f, 100f to 0f, 125f to 0f), endRep.points, 0.05f)
        assertEquals(setOf(0, 1, 2), endRep.sharpCorners)
        assertPoint(100f, 0f, pickEnd.addedPreview.first())
        assertPoint(125f, 0f, pickEnd.addedPreview.last(), 0.05f)
        assertStyle(endRep)

        // 圆 center=(60,0) r=80：起点侧命中 x=-20（延伸 20），末端侧 x=140（延伸 40）→ 选起端
        val pickStart = TrimGeometry.extendToBoundary(path, circleCurves(60f, 0f, 80f, 80f), eps())!!
        val startRep = pickStart.replacement as DrawingPrimitive.FreehandPath
        assertFalse(startRep.isClosed)
        assertPoints(listOf(-20f to 0f, 0f to 0f, 100f to 0f), startRep.points, 0.05f)
        assertEquals(setOf(0, 1, 2), startRep.sharpCorners)
        assertPoint(0f, 0f, pickStart.addedPreview.first())
        assertPoint(-20f, 0f, pickStart.addedPreview.last(), 0.05f)
        assertStyle(startRep)
    }

    @Test
    fun extendToBoundaryUsesOnlyReachableSideWhenOtherSideMisses() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))

        // 只有末端可达：追加
        val onlyEnd = TrimGeometry.extendToBoundary(
            path, listOf(seg(150f, -10f, 150f, 10f)), eps()
        )!!
        val endRep = onlyEnd.replacement as DrawingPrimitive.FreehandPath
        assertPoints(listOf(0f to 0f, 100f to 0f, 150f to 0f), endRep.points)
        assertEquals(setOf(0, 1, 2), endRep.sharpCorners)
        assertPoint(100f, 0f, onlyEnd.addedPreview.first())
        assertPoint(150f, 0f, onlyEnd.addedPreview.last())

        // 只有起端可达：前插
        val onlyStart = TrimGeometry.extendToBoundary(
            path, listOf(seg(-60f, -10f, -60f, 10f)), eps()
        )!!
        val startRep = onlyStart.replacement as DrawingPrimitive.FreehandPath
        assertPoints(listOf(-60f to 0f, 0f to 0f, 100f to 0f), startRep.points)
        assertEquals(setOf(0, 1, 2), startRep.sharpCorners)
        assertPoint(0f, 0f, onlyStart.addedPreview.first())
        assertPoint(-60f, 0f, onlyStart.addedPreview.last())

        // 开放手绘两端都可达时也走世界长度比较（L 形路径）
        val lPath = freehand(listOf(Point2D(0f, 0f), Point2D(60f, 0f), Point2D(60f, 40f)))
        // 圆 center=(0,0) r=100：起端射线 -x 命中 (-100,0)（延伸 100），
        // 末端射线 +y（x=60）命中 (60,80)（延伸 40）→ 选末端
        val lOut = TrimGeometry.extendToBoundary(lPath, circleCurves(0f, 0f, 100f, 100f), eps())!!
        val lRep = lOut.replacement as DrawingPrimitive.FreehandPath
        assertPoints(
            listOf(0f to 0f, 60f to 0f, 60f to 40f, 60f to 80f),
            lRep.points,
            0.05f
        )
        assertEquals(setOf(1, 2, 3), lRep.sharpCorners)
        assertPoint(60f, 40f, lOut.addedPreview.first(), 0.05f)
        assertPoint(60f, 80f, lOut.addedPreview.last(), 0.05f)
    }
}
