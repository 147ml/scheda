package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * TrimGeometry.freehandCutCurves 单测：
 * 手绘中心线 → CutCurve.Seg 折线化（sharpCorners / 闭合 / Catmull-Rom 三次段自适应细分）。
 */
class TrimGeometryFreehandTest {

    private fun freehand(
        points: List<Point2D>,
        isClosed: Boolean = false,
        sharpCorners: Set<Int> = emptySet()
    ) = DrawingPrimitive.FreehandPath(
        points = points,
        isClosed = isClosed,
        color = Color.Black,
        strokeWidth = 1f,
        sharpCorners = sharpCorners
    )

    private fun segs(curves: List<TrimGeometry.CutCurve>): List<TrimGeometry.CutCurve.Seg> =
        curves.map { it as TrimGeometry.CutCurve.Seg }

    private fun dist(a: Point2D, b: Point2D): Double =
        hypot(a.x.toDouble() - b.x.toDouble(), a.y.toDouble() - b.y.toDouble())

    /** 三次贝塞尔参考曲线：控制点与渲染端 catmullRomControlPoints 相同，求值用 de Casteljau（Double）。 */
    private class RefCubic(
        val p0: Point2D, val c1: Point2D, val c2: Point2D, val p3: Point2D
    ) {
        fun eval(t: Double): Pair<Double, Double> {
            fun mix(ax: Double, ay: Double, bx: Double, by: Double): Pair<Double, Double> {
                val u = 1.0 - t
                return (u * ax + t * bx) to (u * ay + t * by)
            }
            val (x01, y01) = mix(p0.x.toDouble(), p0.y.toDouble(), c1.x.toDouble(), c1.y.toDouble())
            val (x12, y12) = mix(c1.x.toDouble(), c1.y.toDouble(), c2.x.toDouble(), c2.y.toDouble())
            val (x23, y23) = mix(c2.x.toDouble(), c2.y.toDouble(), p3.x.toDouble(), p3.y.toDouble())
            val (xa, ya) = mix(x01, y01, x12, y12)
            val (xb, yb) = mix(x12, y12, x23, y23)
            return mix(xa, ya, xb, yb)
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
            val (qx, qy) = c.eval(k.toDouble() / samples)
            val d = hypot(qx - p.x.toDouble(), qy - p.y.toDouble())
            if (d < best) best = d
        }
        return best
    }

    /**
     * 按规则推演开放路径的每段：直线段必须单 Seg 且端点精确等于顶点；
     * 三次段叶子（≤32）首尾衔接、两端精确落在顶点上，且所有折线顶点都落在真实三次曲线上（误差 ≤ tol）。
     */
    private fun assertOpenPieces(
        points: List<Point2D>,
        sharp: Set<Int>,
        curves: List<TrimGeometry.CutCurve>,
        tol: Float,
        ownerIndex: Int
    ) {
        val n = points.size
        val ss = segs(curves)
        var idx = 0
        for (i in 0 until n - 1) {
            val smooth = i in 1 until n - 2 && i !in sharp && (i + 1) !in sharp
            if (!smooth) {
                assertTrue("直线段 $i 缺少 Seg", idx < ss.size)
                val s = ss[idx++]
                assertEquals(ownerIndex, s.ownerIndex)
                assertEquals("直线段 $i 起点", points[i], s.a)
                assertEquals("直线段 $i 终点", points[i + 1], s.b)
            } else {
                val c = refCubic(points[i - 1], points[i], points[i + 1], points[i + 2])
                val group = ArrayList<TrimGeometry.CutCurve.Seg>()
                while (true) {
                    assertTrue("三次段 $i 叶子不足/越界", idx < ss.size)
                    val s = ss[idx++]
                    assertEquals(ownerIndex, s.ownerIndex)
                    group += s
                    if (s.b == points[i + 1]) break
                    assertTrue("三次段 $i 叶子超过 32", group.size < 32)
                }
                assertTrue("三次段 $i 叶子超过 32", group.size <= 32)
                assertEquals("三次段 $i 起点", points[i], group.first().a)
                assertEquals("三次段 $i 终点", points[i + 1], group.last().b)
                for (k in group.indices) {
                    val s = group[k]
                    assertTrue(
                        "三次段 $i 叶子 $k 起点偏离曲线 ${distanceToCubic(s.a, c)} > $tol",
                        distanceToCubic(s.a, c) <= tol
                    )
                    assertTrue(
                        "三次段 $i 叶子 $k 终点偏离曲线 ${distanceToCubic(s.b, c)} > $tol",
                        distanceToCubic(s.b, c) <= tol
                    )
                    if (k > 0) assertEquals("三次段 $i 叶子不连续", group[k - 1].b, s.a)
                    assertTrue("三次段 $i 出现零长叶子", dist(s.a, s.b) > 0.0)
                }
            }
        }
        assertEquals("存在多余 Seg", ss.size, idx)
    }

    /** 闭合路径：每段 i→(i+1)%n（含 last→first 缝线）按同一规则校验，末段终点必须是起点。 */
    private fun assertClosedPieces(
        points: List<Point2D>,
        sharp: Set<Int>,
        curves: List<TrimGeometry.CutCurve>,
        tol: Float,
        ownerIndex: Int
    ) {
        val n = points.size
        val ss = segs(curves)
        var idx = 0
        for (i in 0 until n) {
            val dest = (i + 1) % n
            val straight = i in sharp || dest in sharp
            if (straight) {
                assertTrue("闭合直线段 $i 缺少 Seg", idx < ss.size)
                val s = ss[idx++]
                assertEquals(ownerIndex, s.ownerIndex)
                assertEquals("闭合直线段 $i 起点", points[i], s.a)
                assertEquals("闭合直线段 $i 终点", points[dest], s.b)
            } else {
                val c = refCubic(points[(i - 1 + n) % n], points[i], points[dest], points[(i + 2) % n])
                val group = ArrayList<TrimGeometry.CutCurve.Seg>()
                while (true) {
                    assertTrue("闭合三次段 $i 叶子不足/越界", idx < ss.size)
                    val s = ss[idx++]
                    assertEquals(ownerIndex, s.ownerIndex)
                    group += s
                    if (s.b == points[dest]) break
                    assertTrue("闭合三次段 $i 叶子超过 32", group.size < 32)
                }
                assertTrue("闭合三次段 $i 叶子超过 32", group.size <= 32)
                assertEquals("闭合三次段 $i 起点", points[i], group.first().a)
                assertEquals("闭合三次段 $i 终点", points[dest], group.last().b)
                for (k in group.indices) {
                    val s = group[k]
                    assertTrue(
                        "闭合三次段 $i 叶子 $k 起点偏离曲线 ${distanceToCubic(s.a, c)} > $tol",
                        distanceToCubic(s.a, c) <= tol
                    )
                    assertTrue(
                        "闭合三次段 $i 叶子 $k 终点偏离曲线 ${distanceToCubic(s.b, c)} > $tol",
                        distanceToCubic(s.b, c) <= tol
                    )
                    if (k > 0) assertEquals("闭合三次段 $i 叶子不连续", group[k - 1].b, s.a)
                    assertTrue("闭合三次段 $i 出现零长叶子", dist(s.a, s.b) > 0.0)
                }
            }
        }
        assertEquals("闭合环存在多余 Seg", ss.size, idx)
        assertEquals(points[0], ss.first().a)
        assertEquals("闭合段末点必须回到起点", points[0], ss.last().b)
    }

    // ─── 1. 全 sharp 折线 ─────────────────────────────────

    @Test
    fun allSharpSquareProducesExactEdgesIncludingClosingSegment() {
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val path = freehand(square, isClosed = true, sharpCorners = setOf(0, 1, 2, 3))
        val ss = segs(TrimGeometry.freehandCutCurves(path, 7, 0.5f))
        assertEquals(4, ss.size)
        for (i in 0 until 4) {
            val s = ss[i]
            assertEquals(7, s.ownerIndex)
            assertEquals(square[i], s.a)
            assertEquals(square[(i + 1) % 4], s.b)
        }
    }

    @Test
    fun allSharpOpenPolylineProducesExactVertexToVertexSegments() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(20f, 5f),
            Point2D(40f, -10f), Point2D(60f, 0f)
        )
        val path = freehand(pts, sharpCorners = setOf(0, 1, 2, 3))
        val ss = segs(TrimGeometry.freehandCutCurves(path, 3, 0.01f))
        assertEquals(3, ss.size)
        for (i in 0 until 3) {
            val s = ss[i]
            assertEquals(3, s.ownerIndex)
            assertEquals(pts[i], s.a)
            assertEquals(pts[i + 1], s.b)
        }
    }

    // ─── 2. 平滑开放手绘（3~5 点）────────────────────────

    @Test
    fun threePointOpenPathStaysStraight() {
        val pts = listOf(Point2D(0f, 0f), Point2D(50f, 30f), Point2D(120f, 10f))
        val ss = segs(TrimGeometry.freehandCutCurves(freehand(pts), 2, 0.1f))
        assertEquals(2, ss.size)
        assertEquals(pts[0], ss[0].a); assertEquals(pts[1], ss[0].b)
        assertEquals(pts[1], ss[1].a); assertEquals(pts[2], ss[1].b)
        assertEquals(2, ss[0].ownerIndex)
    }

    @Test
    fun smoothFourPointOpenPathFlattensMiddleCubicOntoCurve() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(60f, 10f),
            Point2D(130f, 70f), Point2D(180f, 30f)
        )
        val tol = 0.25f
        val curves = TrimGeometry.freehandCutCurves(freehand(pts), 3, tol)
        assertOpenPieces(pts, emptySet(), curves, tol, 3)
        assertTrue("中间三次段应被细分（应多于 3 段）", curves.size > 3)
    }

    @Test
    fun smoothFivePointOpenPathFlattensBothCubicsOntoCurve() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(50f, -15f),
            Point2D(105f, 40f), Point2D(160f, 10f),
            Point2D(220f, 60f)
        )
        val tol = 0.25f
        val curves = TrimGeometry.freehandCutCurves(freehand(pts), 6, tol)
        assertOpenPieces(pts, emptySet(), curves, tol, 6)
        assertTrue("两个三次段都应被细分（应多于 5 段）", curves.size > 5)
    }

    // ─── 3. 闭合手绘 ─────────────────────────────────────

    @Test
    fun explicitClosedHandDrawnLoopIncludesSeamBackToStart() {
        val pts = listOf(
            Point2D(100f, 0f), Point2D(50f, 86f), Point2D(-50f, 86f),
            Point2D(-100f, 0f), Point2D(-50f, -86f), Point2D(50f, -86f)
        )
        val tol = 0.5f
        val path = freehand(pts, isClosed = true)
        val curves = TrimGeometry.freehandCutCurves(path, 5, tol)
        assertClosedPieces(pts, emptySet(), curves, tol, 5)
        assertTrue("闭合曲线每段都应细分（应多于 6 段）", curves.size > pts.size)
    }

    @Test
    fun geometricallyClosedHandDrawnLoopDetectedWithoutIsClosedFlag() {
        val pts = listOf(
            Point2D(100f, 0f), Point2D(50f, 86.6f), Point2D(-50f, 86.6f),
            Point2D(-100f, 0f), Point2D(-50f, -86.6f), Point2D(98f, -2f)
        )
        val path = freehand(pts, isClosed = false)
        assertFalse(path.isClosed)
        assertTrue("首尾相近应被 isClosedFreehandPath 判为闭合", isClosedFreehandPath(path))
        val tol = 0.5f
        val curves = TrimGeometry.freehandCutCurves(path, 8, tol)
        assertClosedPieces(pts, emptySet(), curves, tol, 8)
        assertEquals("闭合段最后一点应回到起点", pts[0], segs(curves).last().b)
    }

    // ─── 4. sharpCorners 命中 → 直线不鼓弧 ──────────────

    @Test
    fun sharpCornersForceIncidentEdgesStraightAndNeverBulge() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(50f, -15f),
            Point2D(105f, 40f), Point2D(160f, 10f),
            Point2D(220f, 60f)
        )
        val tol = 0.25f
        val smooth = TrimGeometry.freehandCutCurves(freehand(pts), 1, tol)
        assertTrue("无尖角时中间两段为三次曲线，应细分成多段", smooth.size > 4)

        // sharp=1 命中段 1→2 的起点：该段单条直线，段 2→3 仍是平滑曲线
        val sharpAtStart = TrimGeometry.freehandCutCurves(freehand(pts, sharpCorners = setOf(1)), 1, tol)
        assertOpenPieces(pts, setOf(1), sharpAtStart, tol, 1)
        val ssStart = segs(sharpAtStart)
        assertEquals(pts[1], ssStart[1].a)
        assertEquals(pts[2], ssStart[1].b)
        assertTrue("sharp 只应让入边变直，另一段仍是曲线", sharpAtStart.size > 4)

        // sharp=2 命中段 1→2 终点与段 2→3 起点：两段都直 → 4 段，且少于平滑版
        val sharpAtMid = TrimGeometry.freehandCutCurves(freehand(pts, sharpCorners = setOf(2)), 1, tol)
        assertOpenPieces(pts, setOf(2), sharpAtMid, tol, 1)
        assertEquals(4, sharpAtMid.size)
        assertTrue(sharpAtMid.size < smooth.size)

        // 闭合手绘：sharp=0 让入边 3→0 与出边 0→1 为直线
        val square = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 80f), Point2D(0f, 80f)
        )
        val closedSharp = TrimGeometry.freehandCutCurves(
            freehand(square, isClosed = true, sharpCorners = setOf(0)), 2, 0.5f
        )
        val cs = segs(closedSharp)
        assertEquals(square[0], cs.first().a)
        assertEquals(square[1], cs.first().b)
        assertEquals(square[3], cs.last().a)
        assertEquals(square[0], cs.last().b)
        assertTrue("其余边仍为曲线，应多于 4 段", closedSharp.size > 4)
    }

    // ─── 5. 退化与重复点 ─────────────────────────────────

    @Test
    fun degeneratePointCountsDuplicatesAndRepeatedClosureTerminateCleanly() {
        assertTrue(TrimGeometry.freehandCutCurves(freehand(emptyList()), 0, 0.5f).isEmpty())
        assertTrue(
            TrimGeometry.freehandCutCurves(freehand(listOf(Point2D(5f, 5f))), 0, 0.5f).isEmpty()
        )

        // 两点：一条直线段
        val two = segs(TrimGeometry.freehandCutCurves(
            freehand(listOf(Point2D(0f, 0f), Point2D(10f, 0f))), 2, 0.5f
        ))
        assertEquals(1, two.size)
        assertEquals(Point2D(0f, 0f), two[0].a)
        assertEquals(Point2D(10f, 0f), two[0].b)
        assertEquals(2, two[0].ownerIndex)

        // 两点即使带闭合标志也只有一条线段（不足 3 点不走闭合环）
        val twoClosed = TrimGeometry.freehandCutCurves(
            freehand(listOf(Point2D(0f, 0f), Point2D(10f, 0f)), isClosed = true), 0, 0.5f
        )
        assertEquals(1, twoClosed.size)

        // 全部重复点：没有零长段
        assertTrue(
            TrimGeometry.freehandCutCurves(
                freehand(listOf(Point2D(3f, 3f), Point2D(3f, 3f), Point2D(3f, 3f))), 0, 0.5f
            ).isEmpty()
        )

        // 开放路径夹重复点：跳过零长段、不产出零长/非有限 Seg，链条仍连续且覆盖首尾
        val dupOpen = freehand(listOf(
            Point2D(0f, 0f), Point2D(0f, 0f),
            Point2D(60f, 10f), Point2D(60f, 10f),
            Point2D(120f, 80f), Point2D(180f, 0f)
        ))
        val dupSegs = segs(TrimGeometry.freehandCutCurves(dupOpen, 4, 0.25f))
        assertTrue(dupSegs.isNotEmpty())
        for (s in dupSegs) {
            assertEquals(4, s.ownerIndex)
            assertTrue(s.a.x.isFinite() && s.a.y.isFinite() && s.b.x.isFinite() && s.b.y.isFinite())
            assertTrue("不应产出零长 Seg", dist(s.a, s.b) > 0.0)
        }
        assertEquals(Point2D(0f, 0f), dupSegs.first().a)
        assertEquals(Point2D(180f, 0f), dupSegs.last().b)
        for (k in 1 until dupSegs.size) {
            assertTrue("链条应连续", dist(dupSegs[k - 1].b, dupSegs[k].a) <= 1e-4)
        }

        // 闭合路径首尾重复点：重合收口段跳过，末段仍回到起点
        val ring = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f),
            Point2D(0f, 100f), Point2D(0f, 0f)
        )
        val ringSegs = segs(TrimGeometry.freehandCutCurves(freehand(ring, isClosed = true), 1, 0.5f))
        assertTrue(ringSegs.isNotEmpty())
        assertEquals(Point2D(0f, 0f), ringSegs.first().a)
        assertEquals(Point2D(0f, 0f), ringSegs.last().b)
        for (s in ringSegs) assertTrue("不应产出零长 Seg", dist(s.a, s.b) > 0.0)
        for (k in 1 until ringSegs.size) {
            assertTrue("闭合链条应连续", dist(ringSegs[k - 1].b, ringSegs[k].a) <= 1e-4)
        }
    }

    // ─── 6. flattenTol 单调性与深度上限 ──────────────────

    @Test
    fun smallerFlattenToleranceNeverReducesSegmentCountAndCapsLeavesAt32() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(200f, 100f), Point2D(300f, 0f)
        )
        val tols = listOf(20f, 5f, 1f, 0.1f, 0.01f, 1e-6f)
        val counts = tols.map { tol ->
            val curves = TrimGeometry.freehandCutCurves(freehand(pts), 0, tol)
            // 4 点开放：首尾直段各 1，中间 1 段三次细分
            assertTrue("tol=$tol 至少有首尾两条直段", curves.size >= 3)
            curves.size
        }
        for (k in 1 until counts.size) {
            assertTrue(
                "tol=${tols[k]} 段数 ${counts[k]} 不应少于 tol=${tols[k - 1]} 的 ${counts[k - 1]}：$counts",
                counts[k] >= counts[k - 1]
            )
        }
        assertTrue("更小容差应产出更多折线段：$counts", counts.first() < counts.last())

        // 深度上限 5 → 每段最多 32 个子叶：极小球容差下中间三次段恰为 32 叶子，
        // 加首尾两条直线段 = 34
        assertEquals(34, counts.last())
        val fineSegs = segs(TrimGeometry.freehandCutCurves(freehand(pts), 0, 1e-6f))
        assertEquals(pts[0], fineSegs.first().a)
        assertEquals(pts[1], fineSegs[0].b)
        assertEquals(pts[3], fineSegs.last().b)
        for (k in 1 until fineSegs.size) {
            assertTrue("细分叶子应连续", dist(fineSegs[k - 1].b, fineSegs[k].a) <= 1e-4)
            assertTrue("细分叶子应非零长", dist(fineSegs[k].a, fineSegs[k].b) > 0.0)
        }
    }

    @Test
    fun collinearSmoothPointsNeedNoSubdivision() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(30f, 0f),
            Point2D(60f, 0f), Point2D(90f, 0f)
        )
        val ss = segs(TrimGeometry.freehandCutCurves(freehand(pts), 0, 0.01f))
        assertEquals("共线控制点 flatness=0，中间三次段应直接收成 1 段", 3, ss.size)
        assertEquals(pts[0], ss[0].a); assertEquals(pts[1], ss[0].b)
        assertEquals(pts[1], ss[1].a); assertEquals(pts[2], ss[1].b)
        assertEquals(pts[2], ss[2].a); assertEquals(pts[3], ss[2].b)
    }

    // ─── cutCurvesOf(freehand) 默认口径 ──────────────────

    @Test
    fun cutCurvesOfFreehandMatchesDefaultFlattenTolerance() {
        val pts = listOf(
            Point2D(0f, 0f), Point2D(50f, -15f),
            Point2D(105f, 40f), Point2D(160f, 10f),
            Point2D(220f, 60f)
        )
        val path = freehand(pts)
        val viaCut = TrimGeometry.cutCurvesOf(path, 11)
        val explicit = TrimGeometry.freehandCutCurves(path, 11, 0.5f)
        assertEquals(explicit, viaCut)
        assertTrue("平滑手绘默认应细分成多段", viaCut.size > 5)
        assertTrue(viaCut.all { it is TrimGeometry.CutCurve.Seg && it.ownerIndex == 11 })

        // 不匹配类型的图元仍然为空（NumberLabel 等非 cut 目标）
        val label = DrawingPrimitive.NumberLabelPrimitive(
            value = 1, x = 0f, y = 0f, color = Color.Black, strokeWidth = 1f
        )
        assertTrue(TrimGeometry.cutCurvesOf(label, 11).isEmpty())
        assertTrue(TrimGeometry.cutCurvesOf(freehand(emptyList()), 11).isEmpty())
    }
}
