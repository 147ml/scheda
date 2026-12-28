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
import kotlin.math.max
import kotlin.math.min

/**
 * TrimGeometry 手绘 FreehandPath TR 分支单测：
 * 开放/闭合手绘的 trimAt / clickParam、按源段与 flattenTol 采样重建、sharpCorners 重映射、
 * 样式保留、removedPreview 与 null 口径。
 */
class TrimGeometryFreehandTrimTest {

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

    private fun dist(a: Point2D, b: Point2D): Double =
        hypot(a.x.toDouble() - b.x.toDouble(), a.y.toDouble() - b.y.toDouble())

    private fun assertPoint(x: Float, y: Float, p: Point2D, delta: Float = 0.02f) {
        assertEquals("x", x, p.x, delta)
        assertEquals("y", y, p.y, delta)
    }

    private fun assertStyle(p: DrawingPrimitive) {
        assertEquals(Color.Red, p.color)
        assertEquals(2.5f, p.strokeWidth, 1e-4f)
        assertEquals(3, p.layerId)
        assertEquals(testStyle, p.lineStyle)
        assertEquals(1.7f, p.lineScaleFactor, 1e-4f)
    }

    private class RefCubic(
        val p0: Point2D, val c1: Point2D, val c2: Point2D, val p3: Point2D
    ) {
        fun eval(t: Double): Point2D {
            fun mix(ax: Double, ay: Double, bx: Double, by: Double): Pair<Double, Double> {
                val u = 1.0 - t
                return (u * ax + t * bx) to (u * ay + t * by)
            }
            val (x01, y01) = mix(p0.x.toDouble(), p0.y.toDouble(), c1.x.toDouble(), c1.y.toDouble())
            val (x12, y12) = mix(c1.x.toDouble(), c1.y.toDouble(), c2.x.toDouble(), c2.y.toDouble())
            val (x23, y23) = mix(c2.x.toDouble(), c2.y.toDouble(), p3.x.toDouble(), p3.y.toDouble())
            val (xa, ya) = mix(x01, y01, x12, y12)
            val (xb, yb) = mix(x12, y12, x23, y23)
            val (x, y) = mix(xa, ya, xb, yb)
            return Point2D(x.toFloat(), y.toFloat())
        }
    }

    private fun refCubic(p0: Point2D, p1: Point2D, p2: Point2D, p3: Point2D): RefCubic {
        val cp = FloatArray(4)
        catmullRomControlPoints(p0.x, p0.y, p1.x, p1.y, p2.x, p2.y, p3.x, p3.y, cp)
        return RefCubic(p1, Point2D(cp[0], cp[1]), Point2D(cp[2], cp[3]), p2)
    }

    private fun distanceToCubic(p: Point2D, c: RefCubic, samples: Int = 1024): Double {
        var best = Double.MAX_VALUE
        for (k in 0..samples) {
            val q = c.eval(k.toDouble() / samples)
            val d = hypot(q.x.toDouble() - p.x.toDouble(), q.y.toDouble() - p.y.toDouble())
            if (d < best) best = d
        }
        return best
    }

    private fun distanceToSegment(p: Point2D, a: Point2D, b: Point2D): Double {
        val abx = b.x.toDouble() - a.x.toDouble()
        val aby = b.y.toDouble() - a.y.toDouble()
        val len2 = abx * abx + aby * aby
        if (len2 <= 1e-12) return dist(p, a)
        val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / len2).coerceIn(0.0, 1.0)
        val qx = a.x.toDouble() + abx * t
        val qy = a.y.toDouble() + aby * t
        return hypot(qx - p.x.toDouble(), qy - p.y.toDouble())
    }

    private fun assertPoints(expected: List<Pair<Float, Float>>, actual: List<Point2D>, delta: Float = 0.02f) {
        assertEquals("点数", expected.size, actual.size)
        for (i in expected.indices) {
            assertPoint(expected[i].first, expected[i].second, actual[i], delta)
        }
    }

    // ─── 1. 全 sharp 开放折线：剪头 / 剪尾 / 剪中段 ───────

    @Test
    fun openAllSharpHeadTrimKeepsCutPointAndRemappedSharpCorners() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 60f), Point2D(200f, 60f)
        )
        val path = freehand(pts, sharpCorners = setOf(0, 1, 2, 3))
        val cuts = listOf(seg(40f, -10f, 40f, 10f))
        val out = TrimGeometry.trimAt(path, Point2D(20f, 0f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertPoints(
            listOf(40f to 0f, 100f to 0f, 100f to 60f, 200f to 60f),
            r.points
        )
        assertEquals(setOf(0, 1, 2, 3), r.sharpCorners)
        assertStyle(r)
        // 被剪掉的头部折线：起点 → 切线
        assertEquals(2, out.removedPreview.size)
        assertPoint(0f, 0f, out.removedPreview.first())
        assertPoint(40f, 0f, out.removedPreview.last())
    }

    @Test
    fun openAllSharpTailTrimKeepsHeadAndSharpensNewEnd() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 60f), Point2D(200f, 60f)
        )
        val path = freehand(pts, sharpCorners = setOf(0, 1, 2, 3))
        val cuts = listOf(seg(160f, 50f, 160f, 70f))
        val out = TrimGeometry.trimAt(path, Point2D(180f, 60f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertPoints(
            listOf(0f to 0f, 100f to 0f, 100f to 60f, 160f to 60f),
            r.points
        )
        assertEquals(setOf(0, 1, 2, 3), r.sharpCorners)
        assertStyle(r)
        assertEquals(2, out.removedPreview.size)
        assertPoint(160f, 60f, out.removedPreview.first())
        assertPoint(200f, 60f, out.removedPreview.last())
    }

    @Test
    fun openAllSharpMiddleTrimSplitsIntoTwoPiecesWithSharpCuts() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 60f), Point2D(200f, 60f)
        )
        val path = freehand(pts, sharpCorners = setOf(0, 1, 2, 3))
        val cuts = listOf(seg(40f, -10f, 40f, 10f), seg(160f, 50f, 160f, 70f))
        val out = TrimGeometry.trimAt(path, Point2D(100f, 30f), cuts, eps())!!
        assertEquals(2, out.replacements.size)
        val left = out.replacements[0] as DrawingPrimitive.FreehandPath
        val right = out.replacements[1] as DrawingPrimitive.FreehandPath
        assertFalse(left.isClosed)
        assertFalse(right.isClosed)
        assertPoints(listOf(0f to 0f, 40f to 0f), left.points)
        assertEquals(setOf(0, 1), left.sharpCorners)
        assertPoints(listOf(160f to 60f, 200f to 60f), right.points)
        assertEquals(setOf(0, 1), right.sharpCorners)
        assertStyle(left)
        assertStyle(right)
        // 中间被剪掉的折线：切线 a → 角点 → 切线 b
        assertTrue(out.removedPreview.size >= 4)
        assertPoint(40f, 0f, out.removedPreview.first())
        assertPoint(100f, 0f, out.removedPreview[1])
        assertPoint(100f, 60f, out.removedPreview[out.removedPreview.size - 2])
        assertPoint(160f, 60f, out.removedPreview.last())
    }

    @Test
    fun openMixedSharpRemapKeepsOriginalSharpIndexButDropsRemovedOnes() {
        // 原 sharp 只在索引 1,3；剪头切在段 1 中部：索引 1 被剪掉，索引 3 的 p3 重映射到新索引 2
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 60f), Point2D(200f, 60f)
        )
        val path = freehand(pts, sharpCorners = setOf(1, 3))
        val out = TrimGeometry.trimAt(
            path, Point2D(50f, 0f), listOf(seg(90f, 30f, 110f, 30f)), eps()
        )!!
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertPoints(
            listOf(100f to 30f, 100f to 60f, 200f to 60f),
            r.points
        )
        assertEquals(setOf(0, 2), r.sharpCorners)
    }

    @Test
    fun openCutExactlyAtSourceVertexInsertsPointOnceWithoutDuplicate() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 60f), Point2D(200f, 60f)
        )
        val path = freehand(pts, sharpCorners = pts.indices.toSet())
        // 斜边界恰好穿过源顶点 p1=(100,0)，且不碰其它段
        val cut = listOf(seg(99f, -10f, 101f, 10f))
        val head = TrimGeometry.trimAt(path, Point2D(20f, 0f), cut, eps())!!
        val hr = head.replacements[0] as DrawingPrimitive.FreehandPath
        assertPoints(listOf(100f to 0f, 100f to 60f, 200f to 60f), hr.points)
        assertEquals(setOf(0, 1, 2), hr.sharpCorners)

        val tail = TrimGeometry.trimAt(path, Point2D(150f, 60f), cut, eps())!!
        val tr = tail.replacements[0] as DrawingPrimitive.FreehandPath
        assertPoints(listOf(0f to 0f, 100f to 0f), tr.points)
        assertEquals(setOf(0, 1), tr.sharpCorners)
    }

    // ─── 2. 闭合全 sharp：剪出 1 条开放路径 ───────────────

    @Test
    fun closedAllSharpSquareTrimProducesSingleOpenPathAtCutPoints() {
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val path = freehand(square, isClosed = true, sharpCorners = setOf(0, 1, 2, 3))
        // 竖直边界过底边 y=0 与顶边 y=80；点击在右边中点（两切点之间的被剪区间）
        val cuts = listOf(seg(40f, -10f, 40f, 90f))
        val out = TrimGeometry.trimAt(path, Point2D(100f, 40f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        // 从顶边切点 (40,80) 沿环正向跨 seam 走到底边切点 (40,0)
        assertPoints(
            listOf(40f to 80f, 0f to 80f, 0f to 0f, 40f to 0f),
            r.points
        )
        assertEquals(setOf(0, 1, 2, 3), r.sharpCorners)
        assertStyle(r)
        // removedPreview 沿被剪掉的右半环：底切点 → 右下角 → 右上角 → 顶切点
        assertPoint(40f, 0f, out.removedPreview.first())
        assertPoint(40f, 80f, out.removedPreview.last())
        assertTrue(out.removedPreview.any { dist(it, Point2D(100f, 0f)) <= 0.02 })
        assertTrue(out.removedPreview.any { dist(it, Point2D(100f, 80f)) <= 0.02 })
    }

    @Test
    fun closedTrimAcrossSeamKeepsCorrectOpenPieceAndRemovesWrappedArc() {
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val path = freehand(square, isClosed = true, sharpCorners = setOf(0, 1, 2, 3))
        val cuts = listOf(seg(40f, -10f, 40f, 90f))
        // 点击在左边界 (0,40)，位于顶切点→底切点跨 seam 的区间
        val out = TrimGeometry.trimAt(path, Point2D(0f, 40f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertPoints(
            listOf(40f to 0f, 100f to 0f, 100f to 80f, 40f to 80f),
            r.points
        )
        assertEquals(setOf(0, 1, 2, 3), r.sharpCorners)
        // 被剪掉的跨 seam 区间：顶切点 → 左上角 → 左下角 → 底切点
        assertPoint(40f, 80f, out.removedPreview.first())
        assertPoint(40f, 0f, out.removedPreview.last())
        assertTrue(out.removedPreview.any { dist(it, Point2D(0f, 80f)) <= 0.02 })
    }

    @Test
    fun closedGeometricallyClosedPathWithoutFlagTrimsAsRing() {
        // isClosed=false，但首尾 gap=2 <= max(1, 0.025*diag) → 按闭合环处理
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 80f),
            Point2D(0f, 80f), Point2D(0f, 2f)
        )
        val path = freehand(pts, isClosed = false, sharpCorners = pts.indices.toSet())
        assertFalse(path.isClosed)
        assertTrue(isClosedFreehandPath(path))
        val cuts = listOf(seg(40f, -10f, 40f, 90f))
        val out = TrimGeometry.trimAt(path, Point2D(0f, 40f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertPoints(
            listOf(40f to 0f, 100f to 0f, 100f to 80f, 40f to 80f),
            r.points
        )
        assertEquals(setOf(0, 1, 2, 3), r.sharpCorners)
    }

    @Test
    fun closedRingRemapsOriginalSharpCornersAndMarksBothCutEnds() {
        // sharp={0,2} 让正方形每条边都走直线（边任一端 sharp），但只保留原 sharp 0/2
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val path = freehand(square, isClosed = true, sharpCorners = setOf(0, 2))
        val cuts = listOf(seg(40f, -10f, 40f, 90f))
        val out = TrimGeometry.trimAt(path, Point2D(100f, 40f), cuts, eps())!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertPoints(
            listOf(40f to 80f, 0f to 80f, 0f to 0f, 40f to 0f),
            r.points
        )
        // 新索引：0=顶切点，1=(0,80) 原非 sharp，2=(0,0) 原 sharp 0，3=底切点
        assertEquals(setOf(0, 2, 3), r.sharpCorners)
    }

    @Test
    fun closedTwoCutsOnSameEdgeKeepSmallArcOrWrappedArcCorrectly() {
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val path = freehand(square, isClosed = true, sharpCorners = setOf(0, 1, 2, 3))
        // 两条短边界都只穿底边：切点 (30,0) 与 (70,0)，同在源段 0
        val cuts = listOf(seg(30f, -10f, 30f, 10f), seg(70f, -10f, 70f, 10f))
        // 点击右边 (100,40)：不在两切点之间的小段内 → 保留底边小段 [(30,0),(70,0)]
        val keepSmall = TrimGeometry.trimAt(path, Point2D(100f, 40f), cuts, eps())!!
        assertEquals(1, keepSmall.replacements.size)
        val rSmall = keepSmall.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(rSmall.isClosed)
        assertPoints(listOf(30f to 0f, 70f to 0f), rSmall.points)
        assertEquals(setOf(0, 1), rSmall.sharpCorners)
        assertTrue(keepSmall.removedPreview.any { dist(it, Point2D(100f, 80f)) <= 0.02 })

        // 点击底边中点 (50,0)：两切点之间的小段被剪掉 → 保留跨 seam 大部分环
        val keepBig = TrimGeometry.trimAt(path, Point2D(50f, 0f), cuts, eps())!!
        assertEquals(1, keepBig.replacements.size)
        val rBig = keepBig.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(rBig.isClosed)
        assertPoints(
            listOf(70f to 0f, 100f to 0f, 100f to 80f, 0f to 80f, 0f to 0f, 30f to 0f),
            rBig.points
        )
        assertEquals(setOf(0, 1, 2, 3, 4, 5), rBig.sharpCorners)
        assertEquals(2, keepBig.removedPreview.size)
        assertPoint(30f, 0f, keepBig.removedPreview.first())
        assertPoint(70f, 0f, keepBig.removedPreview.last())
    }

    // ─── 3. 平滑 CR 手绘：边界只与真实曲线相交 ─────────────

    private val smoothPts = listOf(
        Point2D(0f, 0f), Point2D(60f, 10f),
        Point2D(130f, 70f), Point2D(180f, 30f)
    )

    /** 在段 1（p1→p2 三次）t=0.5 处放一条短竖直边界：只穿过真实曲线，不碰原始点弦 p1→p2。 */
    private fun smoothBoundary(): Pair<TrimGeometry.CutCurve.Seg, RefCubic> {
        val p0 = smoothPts[0]; val p1 = smoothPts[1]; val p2 = smoothPts[2]; val p3 = smoothPts[3]
        val ref = refCubic(p0, p1, p2, p3)
        val c = ref.eval(0.5)
        // 点弦 p1→p2 在 x=c.x 处的 y 明显低于短边界下端（证明边界不碰点弦）
        val chordY = p1.y + (p2.y - p1.y) * ((c.x - p1.x) / (p2.x - p1.x))
        assertTrue("短边界下端应高于点弦", chordY < c.y - 1f - 0.2f)
        val boundary = seg(c.x, c.y - 1f, c.x, c.y + 1f)
        return boundary to ref
    }

    @Test
    fun smoothOpenHeadTrimUsesFlattenedCubicNotPointChord() {
        val path = freehand(smoothPts)
        val (boundary, ref) = smoothBoundary()
        val cRef = ref.eval(0.5)
        val out = TrimGeometry.trimAt(path, Point2D(30f, 5f), listOf(boundary), eps())
        assertNotNull("边界与真实曲线相交，应能剪到", out)
        out!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        // 保留段：[Q] + 段 1 (t..1) 采样 + 原 p2,p3
        assertTrue("应包含曲线采样点", r.points.size >= 5)
        val q = r.points.first()
        assertEquals(smoothPts[2], r.points[r.points.size - 2])
        assertEquals(smoothPts[3], r.points.last())
        // 切口点 Q 落在真实三次曲线上，且贴近边界交点，不在原始点弦上
        assertTrue(
            "切口点应落在真实 CR 曲线上：偏差 ${distanceToCubic(q, ref)}",
            distanceToCubic(q, ref) <= 0.5f
        )
        assertTrue("切口点应靠近边界交点", dist(q, cRef) <= 2.0)
        assertTrue("切口点不应落回原始点弦", distanceToSegment(q, smoothPts[1], smoothPts[2]) > 0.8)
        // 新首点 sharp，采样点与保留原点不为 sharp
        assertEquals(setOf(0), r.sharpCorners)
        // 保留段采样点均落在 CR 曲线上（偏差 ≤ flattenTol）
        for (i in 1 until r.points.size - 2) {
            val d = distanceToCubic(r.points[i], ref)
            assertTrue("采样点 ${r.points[i]} 偏离 CR 曲线 $d > 0.5", d <= 0.5)
        }
        // 被剪区间提示折线：p0 → 段 0 → p1 → 部分三次曲线 → Q
        assertTrue(out.removedPreview.size > 3)
        assertPoint(0f, 0f, out.removedPreview.first())
        assertPoint(q.x, q.y, out.removedPreview.last())
        assertTrue(out.removedPreview.any { dist(it, smoothPts[1]) <= 0.02 })
        for (pt in out.removedPreview) {
            val d = min(distanceToSegment(pt, smoothPts[0], smoothPts[1]), distanceToCubic(pt, ref))
            assertTrue("removedPreview 点 $pt 偏离原路径 $d > 0.5", d <= 0.5)
        }
    }

    @Test
    fun smoothOpenTailTrimKeepsHeadSamplesAndCurveCutPoint() {
        val path = freehand(smoothPts)
        val (boundary, ref) = smoothBoundary()
        val cRef = ref.eval(0.5)
        // 点击在末段（p2→p3 直线）上：剪尾，保留 [0..Q]
        val out = TrimGeometry.trimAt(path, Point2D(155f, 50f), listOf(boundary), eps())
        assertNotNull(out)
        out!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertTrue("应包含曲线采样点", r.points.size >= 5)
        assertPoint(0f, 0f, r.points.first())
        assertPoint(60f, 10f, r.points[1])
        val q = r.points.last()
        assertTrue(
            "切口点应落在真实 CR 曲线上：偏差 ${distanceToCubic(q, ref)}",
            distanceToCubic(q, ref) <= 0.5f
        )
        assertTrue("切口点应靠近边界交点", dist(q, cRef) <= 2.0)
        assertEquals("新末点 sharp，其余采样/原点不 sharp", setOf(r.points.lastIndex), r.sharpCorners)
        for (i in 2 until r.points.size - 1) {
            val d = distanceToCubic(r.points[i], ref)
            assertTrue("采样点 ${r.points[i]} 偏离 CR 曲线 $d > 0.5", d <= 0.5)
        }
        assertTrue(out.removedPreview.size >= 2)
        assertPoint(q.x, q.y, out.removedPreview.first())
        assertPoint(180f, 30f, out.removedPreview.last())
        assertTrue(out.removedPreview.any { dist(it, smoothPts[2]) <= 0.02 })
    }

    @Test
    fun smoothOpenMiddleTrimSplitsCubicIntoSampledPieces() {
        val path = freehand(smoothPts)
        val ref = refCubic(smoothPts[0], smoothPts[1], smoothPts[2], smoothPts[3])
        fun shortBoundaryAt(t: Double): TrimGeometry.CutCurve.Seg {
            val c = ref.eval(t)
            return seg(c.x, c.y - 1f, c.x, c.y + 1f)
        }
        val b1 = shortBoundaryAt(0.3)
        val b2 = shortBoundaryAt(0.7)
        // 点击真实曲线 t≈0.5 附近；eps 取大些以允许点到扁平折线 ≤ flattenTol 的偏差
        val tap = ref.eval(0.5)
        val out = TrimGeometry.trimAt(path, tap, listOf(b1, b2), 2f)
        assertNotNull(out)
        out!!
        assertEquals(2, out.replacements.size)
        val left = out.replacements[0] as DrawingPrimitive.FreehandPath
        val right = out.replacements[1] as DrawingPrimitive.FreehandPath
        assertFalse(left.isClosed)
        assertFalse(right.isClosed)
        // 左段：原点 p0,p1 + 段 1 (0..t1) 采样 + 切口 Q1
        assertPoint(0f, 0f, left.points.first())
        assertPoint(60f, 10f, left.points[1])
        assertEquals(setOf(left.points.lastIndex), left.sharpCorners)
        // 右段：切口 Q2 + 段 1 (t2..1) 采样 + 原点 p2,p3
        assertEquals(smoothPts[2], right.points[right.points.size - 2])
        assertEquals(smoothPts[3], right.points.last())
        assertEquals(setOf(0), right.sharpCorners)
        assertTrue("两侧切口均应落在 CR 曲线上", distanceToCubic(left.points.last(), ref) <= 0.5f)
        assertTrue("两侧切口均应落在 CR 曲线上", distanceToCubic(right.points.first(), ref) <= 0.5f)
        for (i in 2 until left.points.size - 1) {
            assertTrue(distanceToCubic(left.points[i], ref) <= 0.5f)
        }
        for (i in 1 until right.points.size - 2) {
            assertTrue(distanceToCubic(right.points[i], ref) <= 0.5f)
        }
        // 被剪掉的中间段按曲线采样：首尾是两切口，且中间点落在 CR 曲线上
        assertTrue(out.removedPreview.size > 2)
        assertPoint(left.points.last().x, left.points.last().y, out.removedPreview.first())
        assertPoint(right.points.first().x, right.points.first().y, out.removedPreview.last())
        for (pt in out.removedPreview) {
            assertTrue("removedPreview 点 $pt 偏离 CR 曲线", distanceToCubic(pt, ref) <= 0.5f)
        }
    }

    // ─── 4. 闭合平滑手绘：跨 seam 保留弧 + 采样不标 sharp ──

    @Test
    fun closedSmoothLoopTrimRetainsArcAcrossSeamWithOnlyCutEndsSharp() {
        val loop = listOf(
            Point2D(100f, 0f), Point2D(50f, 86f), Point2D(-50f, 86f),
            Point2D(-100f, 0f), Point2D(-50f, -86f), Point2D(50f, -86f)
        )
        val path = freehand(loop, isClosed = true)
        // 竖直边界 x=0 只和真实平滑曲线在顶/底各交一次
        val boundary = seg(0f, -200f, 0f, 200f)
        val out = TrimGeometry.trimAt(path, Point2D(100f, 0f), listOf(boundary), eps())
        assertNotNull(out)
        out!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertFalse(r.isClosed)
        assertTrue("闭合保留弧应含采样点与原顶点", r.points.size > 4)
        // 保留路径从顶切点走到左半环到底切点，原顶点 p2,p3,p4 顺序保留
        val p2 = r.points.indexOfFirst { dist(it, loop[2]) <= 0.02 }
        val p3 = r.points.indexOfFirst { dist(it, loop[3]) <= 0.02 }
        val p4 = r.points.indexOfFirst { dist(it, loop[4]) <= 0.02 }
        assertTrue("应保留 p2", p2 > 0)
        assertTrue("应保留 p3", p3 > p2)
        assertTrue("应保留 p4", p4 > p3)
        // 没有原 sharp：只有首末切口 sharp，中间采样点不标 sharp
        assertEquals(setOf(0, r.points.lastIndex), r.sharpCorners)
        // removedPreview 是跨 seam 的右半环（经过 p5,p0,p1）
        assertTrue(out.removedPreview.size > 3)
        assertTrue(out.removedPreview.any { dist(it, loop[0]) <= 0.02 })
        assertTrue(out.removedPreview.any { dist(it, loop[5]) <= 0.02 })
        assertTrue(out.removedPreview.any { dist(it, loop[1]) <= 0.02 })
    }

    // ─── 5. 椭圆/圆弧边界 + clickParam ────────────────────

    @Test
    fun ellipticArcBoundaryTrimsFreehandWithTwoPieces() {
        val path = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))
        val circle = DrawingPrimitive.CirclePrimitive(
            centerX = 50f, centerY = 0f,
            endX = 80f, endY = 0f,
            rotation = 0f, rx = 30f, ry = 30f,
            color = Color.Blue, strokeWidth = 1f
        )
        val cuts = TrimGeometry.cutCurvesOf(circle, 7)
        assertTrue(cuts.single() is TrimGeometry.CutCurve.EllipticArc)
        val out = TrimGeometry.trimAt(path, Point2D(50f, 0f), cuts, eps())!!
        assertEquals(2, out.replacements.size)
        val left = out.replacements[0] as DrawingPrimitive.FreehandPath
        val right = out.replacements[1] as DrawingPrimitive.FreehandPath
        assertPoints(listOf(0f to 0f, 20f to 0f), left.points, 0.05f)
        assertEquals("原起点不 sharp，切口端 sharp", setOf(1), left.sharpCorners)
        assertPoints(listOf(80f to 0f, 100f to 0f), right.points, 0.05f)
        assertEquals("切口端 sharp，原末端不 sharp", setOf(0), right.sharpCorners)
        assertStyle(left)
        assertStyle(right)
        assertTrue(out.removedPreview.size >= 2)
        assertPoint(20f, 0f, out.removedPreview.first(), 0.05f)
        assertPoint(80f, 0f, out.removedPreview.last(), 0.05f)
    }

    @Test
    fun clickParamFreehandUsesNormalizedFlattenedLength() {
        val open = freehand(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)),
            sharpCorners = setOf(0, 1, 2)
        )
        assertEquals(50f / 160f, TrimGeometry.clickParam(open, Point2D(50f, 0f))!!, 1e-4f)
        assertEquals(130f / 160f, TrimGeometry.clickParam(open, Point2D(100f, 30f))!!, 1e-4f)
        assertEquals(1f, TrimGeometry.clickParam(open, Point2D(150f, 60f))!!, 1e-4f)
        assertEquals(0f, TrimGeometry.clickParam(open, Point2D(-20f, 0f))!!, 1e-4f)

        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val closed = freehand(square, isClosed = true, sharpCorners = square.indices.toSet())
        // 周长 360：左上角 (0,80) 距起点 100+80+100=280
        assertEquals(280f / 360f, TrimGeometry.clickParam(closed, Point2D(0f, 80f))!!, 1e-4f)
        // 右边中点 (100,40) 距起点 100+40=140
        assertEquals(140f / 360f, TrimGeometry.clickParam(closed, Point2D(100f, 40f))!!, 1e-4f)
    }

    // ─── 6. null 口径 / 样式不变 ──────────────────────────

    @Test
    fun trimReturnsNullWhenNoCutsOffTargetOrDegenerate() {
        val open = freehand(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))
        val cut = listOf(seg(40f, -10f, 40f, 10f))
        assertNull(TrimGeometry.trimAt(open, Point2D(20f, 0f), emptyList(), eps()))
        // 边界不碰目标
        assertNull(
            TrimGeometry.trimAt(open, Point2D(20f, 0f), listOf(seg(40f, 10f, 60f, 10f)), eps())
        )
        // tap 远离目标（距离 50 >> epsLen）
        assertNull(TrimGeometry.trimAt(open, Point2D(20f, 50f), cut, eps()))

        // 闭合目标 1 个切点 → null
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val closed = freehand(square, isClosed = true, sharpCorners = square.indices.toSet())
        // 短边界只穿过底边（顶边 y=80 超出 -10..10）→ 1 切点
        assertNull(
            TrimGeometry.trimAt(closed, Point2D(100f, 40f), listOf(seg(40f, -10f, 40f, 10f)), eps())
        )

        // 退化/空目标
        val empty = freehand(emptyList())
        assertNull(TrimGeometry.clickParam(empty, Point2D(0f, 0f)))
        assertNull(TrimGeometry.trimAt(empty, Point2D(0f, 0f), cut, eps()))
        val zero = freehand(listOf(Point2D(5f, 5f), Point2D(5f, 5f)))
        assertNull(TrimGeometry.clickParam(zero, Point2D(5f, 5f)))
        assertNull(TrimGeometry.trimAt(zero, Point2D(5f, 5f), cut, eps()))
        val single = freehand(listOf(Point2D(5f, 5f)))
        assertNull(TrimGeometry.trimAt(single, Point2D(5f, 5f), cut, eps()))
        val nan = freehand(listOf(Point2D(Float.NaN, 0f), Point2D(100f, 0f)))
        assertNull(TrimGeometry.trimAt(nan, Point2D(20f, 0f), cut, eps()))
        assertNull(TrimGeometry.clickParam(nan, Point2D(20f, 0f)))
    }

    @Test
    fun trimPreservesStyleAndDoesNotMutateOriginal() {
        val pts = listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f))
        val original = freehand(pts, sharpCorners = setOf(0, 1, 2))
        val snapshot = original.copy()
        val out = TrimGeometry.trimAt(
            original, Point2D(20f, 0f), listOf(seg(40f, -10f, 40f, 10f)), eps()
        )!!
        assertEquals(1, out.replacements.size)
        val r = out.replacements[0] as DrawingPrimitive.FreehandPath
        assertStyle(r)
        assertFalse(r.isClosed)
        assertPoints(listOf(40f to 0f, 100f to 0f, 100f to 60f), r.points)
        assertEquals(snapshot, original)
        assertEquals(listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)), original.points)
        assertEquals(setOf(0, 1, 2), original.sharpCorners)
        assertTrue(original.isClosed.not())
    }

    @Test
    fun trimWithEpsLargerThanTargetMergesCutsToNull() {
        // 闭合方环两个切点世界距离 80；eps=200 时相邻切点被去重合并成 1 个 → null
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val closed = freehand(square, isClosed = true, sharpCorners = square.indices.toSet())
        val cuts = listOf(seg(40f, -10f, 40f, 90f))
        assertNull(TrimGeometry.trimAt(closed, Point2D(100f, 40f), cuts, 200f))
    }
}
