package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 多段线纯几何核心单测。 */
class PolylineMathTest {

    private fun color(v: Long = 0xFF000000): Color = Color(v.toInt())

    private fun pl(
        verts: List<Pair<Float, Float>>,
        bulges: List<Float> = emptyList(),
        closed: Boolean = false,
        strokeWidth: Float = 2f,
        lineStyle: LineStyle = LineStyle(),
        lineScaleFactor: Float = 1f
    ): DrawingPrimitive.PolylinePrimitive = DrawingPrimitive.PolylinePrimitive(
        vertices = verts.map { Point2D(it.first, it.second) },
        bulges = bulges,
        isClosed = closed,
        color = color(),
        strokeWidth = strokeWidth,
        layerId = 1,
        lineStyle = lineStyle,
        lineScaleFactor = lineScaleFactor
    )

    private fun near(a: Float, b: Float, eps: Float = 1e-3f) =
        assertTrue("expected $a ≈ $b", abs(a - b) <= eps)

    // ─── 规范化 / 查询 ───────────────────────────────────────

    @Test
    fun normalizeDropsDuplicatePointsZeroSegmentsAndClosingRepeat() {
        val n = PolylineMath.normalize(
            listOf(Point2D(0f, 0f), Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f), Point2D(0f, 0f)),
            listOf(0f, 0.2f, 0.3f, 0f, 0f),
            true
        )!!
        assertEquals(3, n.vertices.size)
        assertTrue(n.isClosed)
        assertEquals(3, n.bulges.size)
        // 合并重复点后，合并点沿用的出段 bulge 来自被合并的后一个顶点
        assertEquals(0.2f, n.bulges[0], 0f)
        assertEquals(0.3f, n.bulges[1], 0f)
        assertEquals(0f, n.bulges[2], 0f)
    }

    @Test
    fun normalizeFillsMissingBulgesAndClearsTinyBulge() {
        val n = PolylineMath.normalize(
            listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f)),
            listOf(5e-5f, 0.5f),
            false
        )!!
        assertEquals(3, n.bulges.size)
        assertEquals(0f, n.bulges[0], 0f)
        assertEquals(0.5f, n.bulges[1], 0f)
        assertEquals(0f, n.bulges[2], 0f)
    }

    @Test
    fun normalizeRejectsFewerThanTwoVertices() {
        assertNull(PolylineMath.normalize(emptyList(), emptyList(), false))
        assertNull(PolylineMath.normalize(listOf(Point2D(0f, 0f)), listOf(0f), false))
    }

    @Test
    fun normalizeDowngradesTwoPointClosedToOpen() {
        val n = PolylineMath.normalize(listOf(Point2D(0f, 0f), Point2D(10f, 0f)), listOf(0.5f, 0.5f), true)!!
        assertFalse(n.isClosed)
        assertEquals(0f, n.bulges.last(), 0f)
    }

    @Test
    fun normalizeClampsNonFiniteBulgesToZero() {
        val n = PolylineMath.normalize(
            listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f)),
            listOf(Float.NaN, Float.POSITIVE_INFINITY, 1000f),
            true
        )!!
        assertEquals(0f, n.bulges[0], 0f)
        assertEquals(0f, n.bulges[1], 0f)
        assertEquals(399f, n.bulges[2], 0f)
        val n2 = PolylineMath.normalize(
            listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f)),
            listOf(-1000f, 0f, 0f),
            true
        )!!
        assertEquals(-399f, n2.bulges[0], 0f)
    }

    @Test
    fun normalizeRejectsNonFiniteVertices() {
        assertNull(PolylineMath.normalize(
            listOf(Point2D(0f, 0f), Point2D(Float.NaN, 0f)), emptyList(), false
        ))
    }

    @Test
    fun segmentArcMatchesArcMathForHalfQuarterAndMajorArc() {
        for (b in listOf(1f, 0.41421356f, -1.5f, 2f)) {
            val a = Point2D(0f, 0f)
            val c = Point2D(2f, 0f)
            val got = PolylineMath.segmentArc(a, c, b)!!
            val ref = ArcMath.arcFromEndsBulge(0f, 0f, 2f, 0f, b)!!
            near(got.centerX, ref.centerX)
            near(got.centerY, ref.centerY)
            near(got.rx, ref.rx)
            near(got.ry, ref.ry)
            near(got.startAngle, ref.startAngle)
            near(got.sweepAngle, ref.sweepAngle)
        }
    }

    @Test
    fun segmentArcReturnsNullForZeroBulgeOrTinyChord() {
        assertNull(PolylineMath.segmentArc(Point2D(0f, 0f), Point2D(10f, 0f), 0f))
        assertNull(PolylineMath.segmentArc(Point2D(0f, 0f), Point2D(10f, 0f), 5e-5f))
        assertNull(PolylineMath.segmentArc(Point2D(0f, 0f), Point2D(0.0005f, 0f), 1f))
    }

    @Test
    fun segmentCountOpenVsClosed() {
        assertEquals(2, pl(listOf(0f to 0f, 10f to 0f, 10f to 10f)).segmentCount)
        assertEquals(3, pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), closed = true).segmentCount)
        assertEquals(1, pl(listOf(0f to 0f, 10f to 0f)).segmentCount)
    }

    @Test
    fun isStraightTrueForStraightAndFalseForArc() {
        // 全直段（空 bulges 等价全 0）
        assertTrue(PolylineMath.isStraight(pl(listOf(0f to 0f, 10f to 0f, 10f to 10f))))
        assertTrue(PolylineMath.isStraight(pl(listOf(0f to 0f, 10f to 0f), listOf(0f, 0f), closed = true)))
        // 低于 MIN_BULGE 的微小 bulge 视为直线
        assertTrue(PolylineMath.isStraight(pl(listOf(0f to 0f, 10f to 0f), listOf(5e-5f, 0f))))
        // 任一有效 bulge（含闭合末段）即为含弧，顶点编辑门禁关闭
        assertFalse(PolylineMath.isStraight(pl(listOf(0f to 0f, 10f to 0f), listOf(0.5f, 0f))))
        assertFalse(PolylineMath.isStraight(pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), listOf(0f, -0.25f, 0f))))
        assertFalse(
            PolylineMath.isStraight(
                pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), listOf(0f, 0f, 0.5f), closed = true)
            )
        )
    }

    @Test
    fun bulgeAtOutOfRangeReturnsZero() {
        assertEquals(0f, PolylineMath.bulgeAt(listOf(0.5f), -1), 0f)
        assertEquals(0.5f, PolylineMath.bulgeAt(listOf(0.5f), 0), 0f)
        assertEquals(0f, PolylineMath.bulgeAt(listOf(0.5f), 1), 0f)
        assertEquals(0f, PolylineMath.bulgeAt(listOf(Float.NaN), 0), 0f)
    }

    // ─── 包围盒 / 命中 ───────────────────────────────────────

    @Test
    fun boundsIncludesArcExtremes() {
        // 半圆 A(0,0)→B(2,0) b=+1：圆心 (1,0) r=1，扫角 +π，弧中点 (1,-1)
        val p = pl(listOf(0f to 0f, 2f to 0f, 2f to 2f), listOf(1f, 0f, 0f))
        val b = PolylineMath.bounds(p)!!
        near(b[0], 0f)
        near(b[1], -1f)
        near(b[2], 2f)
        near(b[3], 2f)
    }

    @Test
    fun boundsForStraightOnlyMatchesVertexAabb() {
        val p = pl(listOf(1f to 2f, 5f to -3f, 7f to 4f))
        val b = PolylineMath.bounds(p)!!
        assertEquals(1f, b[0], 0f)
        assertEquals(-3f, b[1], 0f)
        assertEquals(7f, b[2], 0f)
        assertEquals(4f, b[3], 0f)
        // Primitive.computeBounds 统一 pad = strokeWidth
        val pb = p.computeBounds(null)!!
        assertEquals(-1f, pb[0], 0f)
        assertEquals(-5f, pb[1], 0f)
        assertEquals(9f, pb[2], 0f)
        assertEquals(6f, pb[3], 0f)
    }

    @Test
    fun distanceToIncludesClosingSegment() {
        val closed = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), closed = true)
        val open = closed.copy(isClosed = false)
        val q = Point2D(-0.1f, 5f)
        near(PolylineMath.distanceTo(closed, q), 0.1f, 1e-3f)
        assertTrue(PolylineMath.distanceTo(open, q) > 5f)
    }

    @Test
    fun distanceToArcSegmentMatchesArcMath() {
        val a = Point2D(0f, 0f)
        val c = Point2D(20f, 0f)
        val p = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        val spec = ArcMath.arcFromEndsBulge(0f, 0f, 20f, 0f, 1f)!!
        for (q in listOf(Point2D(10f, -15f), Point2D(10f, -5f), Point2D(-5f, -2f))) {
            near(PolylineMath.distanceTo(p, q), ArcMath.distanceTo(spec, q), 1e-3f)
        }
    }

    @Test
    fun distanceToDegenerateReturnsMaxValue() {
        val one = pl(listOf(0f to 0f))
        assertEquals(Float.MAX_VALUE, PolylineMath.distanceTo(one, Point2D(0f, 0f)), 0f)
        val empty = DrawingPrimitive.PolylinePrimitive(
            emptyList(), emptyList(), false, color(), 2f
        )
        assertEquals(Float.MAX_VALUE, PolylineMath.distanceTo(empty, Point2D(0f, 0f)), 0f)
    }

    @Test
    fun fenceHitsDetectsStraightCrossingRect() {
        val p = pl(listOf(-10f to 5f, 20f to 5f))
        assertTrue(PolylineMath.fenceHits(p, Bounds(0f, 0f, 10f, 10f)))
        assertFalse(PolylineMath.fenceHits(p, Bounds(0f, 6f, 10f, 10f)))
    }

    @Test
    fun fenceHitsDetectsArcCrossingRect() {
        val p = pl(listOf(0f to 0f, 2f to 0f), listOf(1f, 0f))
        // 半圆顶 (1,-1) 附近的框只可能碰到弧身，碰不到 y=0 弦
        assertTrue(PolylineMath.fenceHits(p, Bounds(0.9f, -1.1f, 1.1f, -0.9f)))
        assertFalse(PolylineMath.fenceHits(p, Bounds(0.9f, 0.1f, 1.1f, 0.2f)))
    }

    @Test
    fun fenceHitsClosedEdgeInsideFence() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), closed = true)
        assertTrue(PolylineMath.fenceHits(p, Bounds(-1f, 4f, 1f, 6f)))
        val open = p.copy(isClosed = false)
        assertFalse(PolylineMath.fenceHits(open, Bounds(-1f, 4f, 1f, 6f)))
    }

    @Test
    fun pointInPolygonEvenOddWithArcSamples() {
        val p = pl(
            listOf(-1f to 0f, 1f to 0f, 1f to 2f, -1f to 2f),
            listOf(1f, 0f, 0f, 0f),
            closed = true
        )
        assertTrue(PolylineMath.pointInPolygon(p, 0f, -0.5f))
        assertTrue(PolylineMath.pointInPolygon(p, 0f, 1f))
        assertFalse(PolylineMath.pointInPolygon(p, 0f, -1.5f))
        assertFalse(PolylineMath.pointInPolygon(p, 5f, 5f))
    }

    @Test
    fun pointInPolygonOpenReturnsFalse() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), closed = false)
        assertFalse(PolylineMath.pointInPolygon(p, 5f, 5f))
    }

    @Test
    fun pointInPolygonStraightClosedConcaveEvenOdd() {
        // L 形凹多边形（填充/合并源口径）：凹角缺口内为外、实体区内为内
        val l = pl(
            listOf(0f to 0f, 100f to 0f, 100f to 40f, 40f to 40f, 40f to 100f, 0f to 100f),
            closed = true
        )
        assertTrue(PolylineMath.pointInPolygon(l, 10f, 10f))
        assertTrue(PolylineMath.pointInPolygon(l, 20f, 70f))
        assertTrue(PolylineMath.pointInPolygon(l, 80f, 20f))
        assertFalse(PolylineMath.pointInPolygon(l, 70f, 70f))
        assertFalse(PolylineMath.pointInPolygon(l, -1f, 10f))
    }

    @Test
    fun eraserHitOpenPolylineUsesDistanceRadiusAndIncludesClosedEdge() {
        val open = pl(listOf(0f to 0f, 100f to 0f, 100f to 60f), closed = false)
        assertTrue(PolylineMath.eraserHit(open, Point2D(50f, 5f), 6f))
        assertFalse(PolylineMath.eraserHit(open, Point2D(50f, 7f), 6f))
        // 闭合边也算：闭合时最后一点→首点的边命中
        val closed = pl(listOf(0f to 0f, 100f to 0f, 100f to 60f), closed = true)
        assertTrue(PolylineMath.eraserHit(closed, Point2D(50f, 30f), 1f))
        // 开放路径内部不因 pointInPolygon 命中
        assertFalse(PolylineMath.eraserHit(open, Point2D(97f, 30f), 1f))
    }

    @Test
    fun eraserHitClosedPolylineIncludesInterior() {
        val sq = pl(listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f), closed = true)
        // 大橡皮落在内部中央（距边 50 > r=10）也整条删除
        assertTrue(PolylineMath.eraserHit(sq, Point2D(50f, 50f), 10f))
        // 外部远处不命中；边缘半径内命中
        assertFalse(PolylineMath.eraserHit(sq, Point2D(130f, 50f), 10f))
        assertTrue(PolylineMath.eraserHit(sq, Point2D(50f, -8f), 10f))
        // 非有限/负半径不命中
        assertFalse(PolylineMath.eraserHit(sq, Point2D(50f, 50f), Float.NaN))
        assertFalse(PolylineMath.eraserHit(sq, Point2D(50f, 50f), -1f))
        assertFalse(PolylineMath.eraserHit(sq, Point2D(Float.NaN, 50f), 10f))
    }

    @Test
    fun outlineSamplesStayWithinChordToleranceOfArc() {
        val p = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        val samples = PolylineMath.outlineSamples(p)
        assertTrue(samples.size > 10)
        near(samples.first().x, 0f)
        near(samples.last().x, 20f)
        for (pt in samples) {
            val d = hypot((pt.x - 10f).toDouble(), pt.y.toDouble()).toFloat()
            near(d, 10f, 1e-3f)
        }
        // 闭合轮廓不重复首点
        val closed = pl(
            listOf(0f to 0f, 20f to 0f, 20f to 20f, 0f to 20f),
            listOf(0.5f, 0f, 0f, 0f),
            closed = true
        )
        val cs = PolylineMath.outlineSamples(closed)
        assertFalse(hypot((cs.first().x - cs.last().x).toDouble(), (cs.first().y - cs.last().y).toDouble()) < 1e-4)
    }

    // ─── 长度参数 / 裁剪 ─────────────────────────────────────

    @Test
    fun segmentLengthsUseAnalyticArcLength() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 20f to 0f), listOf(0f, 1f, 0f))
        val lens = PolylineMath.segmentLengths(p)
        assertEquals(2, lens.size)
        near(lens[0], 10f)
        near(lens[1], (PI * 5.0).toFloat())
        near(PolylineMath.totalLength(p), (10f + PI.toFloat() * 5f))
    }

    @Test
    fun pointAtLengthCrossesStraightAndArcSegments() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 20f to 0f), listOf(0f, 1f, 0f))
        val total = PolylineMath.totalLength(p)
        assertNotNull(PolylineMath.pointAtLength(p, 0f))
        near(PolylineMath.pointAtLength(p, 0f)!!.x, 0f)
        near(PolylineMath.pointAtLength(p, 10f)!!.x, 10f)
        val mid = PolylineMath.pointAtLength(p, 10f + (PI * 5.0 / 2.0).toFloat())!!
        near(mid.x, 15f, 1e-2f)
        near(mid.y, -5f, 1e-2f)
        near(PolylineMath.pointAtLength(p, total)!!.x, 20f, 1e-2f)
    }

    @Test
    fun nearestProjectsOntoArcAndClampsEndpoints() {
        val p = pl(listOf(10f to 0f, 20f to 0f), listOf(1f, 0f))
        val top = PolylineMath.nearest(p, Point2D(15f, -10f))!!
        assertEquals(0, top.segIndex)
        near(top.t, 0.5f, 1e-3f)
        near(top.distance, 5f, 1e-2f)
        near(top.s, (PI * 5.0 / 2.0).toFloat(), 1e-2f)
        val start = PolylineMath.nearest(p, Point2D(0f, 0f))!!
        near(start.t, 0f, 1e-4f)
        near(start.distance, 10f, 1e-2f)
    }

    @Test
    fun trimRangeOpenSplitsAtArcMidpointAndRecomputesBulge() {
        val p = pl(listOf(10f to 0f, 20f to 0f), listOf(1f, 0f), strokeWidth = 3f)
        val spec = ArcMath.arcFromEndsBulge(10f, 0f, 20f, 0f, 1f)!!
        val total = PolylineMath.totalLength(p)
        val out = PolylineMath.trimRange(p, total * 0.25f, total * 0.75f, 0.01f)!!
        assertFalse(out.isClosed)
        assertEquals(2, out.vertices.size)
        assertEquals(2, out.bulges.size)
        near(out.bulges[0], kotlin.math.tan(PI.toFloat() / 8f), 1e-3f)
        assertEquals(0f, out.bulges[1], 0f)
        val s = ArcMath.pointAt(spec, 0.25f)
        val e = ArcMath.pointAt(spec, 0.75f)
        near(out.vertices[0].x, s.x, 1e-2f); near(out.vertices[0].y, s.y, 1e-2f)
        near(out.vertices[1].x, e.x, 1e-2f); near(out.vertices[1].y, e.y, 1e-2f)
        assertEquals(3f, out.strokeWidth, 0f)
    }

    @Test
    fun trimRangeClosedAcrossSeamKeepsWrappedPiece() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), closed = true)
        // 周长 40，从 s=35（左边中点 (0,5)）绕回 s=5（下边中点 (5,0)）
        val out = PolylineMath.trimRange(p, 35f, 5f, 0.01f)!!
        assertFalse(out.isClosed)
        assertEquals(3, out.vertices.size)
        near(out.vertices[0].x, 0f, 1e-4f); near(out.vertices[0].y, 5f, 1e-4f)
        near(out.vertices[1].x, 0f, 1e-4f); near(out.vertices[1].y, 0f, 1e-4f)
        near(out.vertices[2].x, 5f, 1e-4f); near(out.vertices[2].y, 0f, 1e-4f)
        assertEquals(0f, out.bulges[0], 0f)
        assertEquals(0f, out.bulges[1], 0f)
        assertEquals(0f, out.bulges[2], 0f)
    }

    @Test
    fun trimRangeRejectsNearFullCircleBulge() {
        // b=399 → sweep≈2π-0.01；整段保留时 |sweepPart| 落在拒绝区 (2π-0.02, 2π)
        val p = pl(listOf(0f to 0f, 2f to 0f), listOf(399f, 0f))
        val total = PolylineMath.totalLength(p)
        assertNull(PolylineMath.trimRange(p, 0f, total, 0.01f))
    }

    @Test
    fun trimRangeDropsTooShortPieces() {
        val p = pl(listOf(0f to 0f, 10f to 0f))
        assertNull(PolylineMath.trimRange(p, 4.9f, 4.95f, 0.5f))
        assertNull(PolylineMath.trimRange(p, 5f, 5f, 0.01f))
    }

    @Test
    fun splitAtCircleStraightAndArc() {
        val line = pl(listOf(0f to 0f, 100f to 0f))
        val parts = PolylineMath.splitAtCircle(line, Point2D(50f, 0f), 10f * 10f, 0.01f)
        assertEquals(2, parts.size)
        assertEquals(2, parts[0].vertices.size)
        near(parts[0].vertices[0].x, 0f)
        near(parts[0].vertices[1].x, 40f, 1e-2f)
        near(parts[1].vertices[0].x, 60f, 1e-2f)
        near(parts[1].vertices[1].x, 100f)
        assertTrue(parts.none { it.isClosed })

        val arc = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        // 擦除圆心恰在半圆顶 (10,-10)，半径 2
        val arcParts = PolylineMath.splitAtCircle(arc, Point2D(10f, -10f), 4f, 0.01f)
        assertEquals(2, arcParts.size)
        for (piece in arcParts) {
            assertFalse(piece.isClosed)
            assertTrue(piece.vertices.size >= 2)
            assertTrue(abs(piece.bulges[0]) > 1e-4f)
            // 残段仍贴在原圆上
            for (v in piece.vertices) {
                near(hypot((v.x - 10f).toDouble(), v.y.toDouble()).toFloat(), 10f, 0.2f)
            }
        }
    }

    @Test
    fun splitAtCircleClosedPolylineReturnsComplementaryOpenPiece() {
        // 闭合方形，擦除圆落在上边中点：去掉 (60,100)→(40,100)，剩余绕一圈的开放多段线
        val sq = pl(
            listOf(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f),
            closed = true
        )
        val parts = PolylineMath.splitAtCircle(sq, Point2D(50f, 100f), 10f * 10f, 0.01f)
        assertEquals(1, parts.size)
        val piece = parts[0]
        assertFalse(piece.isClosed)
        assertEquals(6, piece.vertices.size)
        near(piece.vertices[0].x, 40f, 0.05f)
        near(piece.vertices[0].y, 100f)
        near(piece.vertices[1].x, 0f)
        near(piece.vertices[1].y, 100f)
        near(piece.vertices[2].x, 0f)
        near(piece.vertices[2].y, 0f)
        near(piece.vertices[3].x, 100f)
        near(piece.vertices[3].y, 0f)
        near(piece.vertices[4].x, 100f)
        near(piece.vertices[4].y, 100f)
        near(piece.vertices[5].x, 60f, 0.05f)
        near(piece.vertices[5].y, 100f)
        assertTrue(piece.bulges.all { it == 0f })
        near(PolylineMath.totalLength(piece), 380f, 0.1f)
    }

    @Test
    fun splitAtCircleArcSegmentRecomputesBulgeAndKeepsCircle() {
        // 上半圆 R=50，圆心 (50,0)；擦除圆圆心 (50,-50)、半径 10 → 圆-圆求交切掉弧顶一小段
        val arc = pl(listOf(0f to 0f, 100f to 0f), listOf(1f, 0f))
        val parts = PolylineMath.splitAtCircle(arc, Point2D(50f, -50f), 10f * 10f, 0.01f)
        assertEquals(2, parts.size)
        // 交点：两圆心距 50，R=50，r=10 → a=49，h=√99 ≈ 9.9499，交点 y=-49，x=50±h
        val h = kotlin.math.sqrt(99.0).toFloat()
        val expectedBulge = kotlin.math.tan(
            (kotlin.math.PI / 2.0 - Math.atan2(h.toDouble(), 49.0)) / 4.0
        ).toFloat()
        for ((idx, piece) in parts.withIndex()) {
            assertFalse(piece.isClosed)
            assertEquals(2, piece.vertices.size)
            assertEquals(2, piece.bulges.size)
            assertTrue("残段应为弧段", abs(piece.bulges[0]) >= PolylineMath.MIN_BULGE)
            assertEquals(expectedBulge, abs(piece.bulges[0]), 0.05f)
            val spec = PolylineMath.segmentArc(piece.vertices[0], piece.vertices[1], piece.bulges[0])
            assertNotNull(spec)
            spec!!
            near(spec.centerX, 50f, 0.1f)
            near(spec.centerY, 0f, 0.1f)
            near(spec.rx, 50f, 0.1f)
            // 两端点都仍贴在原圆上
            for (v in piece.vertices) {
                near(hypot((v.x - 50f).toDouble(), v.y.toDouble()).toFloat(), 50f, 0.2f)
            }
            if (idx == 0) {
                near(piece.vertices[0].x, 0f)
                near(piece.vertices[1].x, 50f - h, 0.1f)
                near(piece.vertices[1].y, -49f, 0.1f)
            } else {
                near(piece.vertices[0].x, 50f + h, 0.1f)
                near(piece.vertices[0].y, -49f, 0.1f)
                near(piece.vertices[1].x, 100f)
            }
        }
    }

    @Test
    fun splitAtCircleMixedStraightArcKeepsVertexJoin() {
        // 直段 (0,0)→(100,0) 接上半圆 (100,0)→(200,0) 圆心 (150,0) R=50；擦除圆只切直段中点
        val p = pl(
            listOf(0f to 0f, 100f to 0f, 200f to 0f),
            bulges = listOf(0f, 1f, 0f)
        )
        val parts = PolylineMath.splitAtCircle(p, Point2D(50f, 0f), 10f * 10f, 0.01f)
        assertEquals(2, parts.size)
        // 左残段：纯直段 (0,0)→(40,0)
        assertEquals(2, parts[0].vertices.size)
        assertFalse(parts[0].isClosed)
        near(parts[0].vertices[0].x, 0f)
        near(parts[0].vertices[1].x, 40f, 0.05f)
        assertTrue(parts[0].bulges.all { it == 0f })
        // 右残段：直段 (60,0)→(100,0) + 完整弧段 (100,0)→(200,0) bulge=1（共用顶点不产生微缝）
        val right = parts[1]
        assertFalse(right.isClosed)
        assertEquals(3, right.vertices.size)
        assertEquals(3, right.bulges.size)
        near(right.vertices[0].x, 60f, 0.05f)
        near(right.vertices[0].y, 0f)
        near(right.vertices[1].x, 100f)
        near(right.vertices[1].y, 0f)
        near(right.vertices[2].x, 200f)
        near(right.vertices[2].y, 0f)
        near(right.bulges[0], 0f)
        near(right.bulges[1], 1f)
        near(right.bulges[2], 0f)
    }

    @Test
    fun splitAtCircleFiltersTooShortResidualPieces() {
        // 直线 (0,0)→(100,0)，擦除圆圆心 (89,0) r=10：交点 x=79 与 x=99；
        // 右侧残段 [99,100] 长 1 < minSegLen=max(8, 0.3·10)=8 → 过滤，只剩左侧长 79 的段
        val line = pl(listOf(0f to 0f, 100f to 0f))
        val parts = PolylineMath.splitAtCircle(line, Point2D(89f, 0f), 10f * 10f, 0.01f)
        assertEquals(1, parts.size)
        assertFalse(parts[0].isClosed)
        assertEquals(2, parts[0].vertices.size)
        near(parts[0].vertices[0].x, 0f)
        near(parts[0].vertices[1].x, 79f, 0.05f)
        // 只留下 2 长的圆外尾段（短于 minSegLen=8）→ 整个片段被过滤，返回空（整条擦掉）
        val tiny = pl(listOf(0f to 0f, 12f to 0f))
        val tinyParts = PolylineMath.splitAtCircle(tiny, Point2D(5f, 0f), 5f * 5f, 0.01f)
        assertTrue(tinyParts.isEmpty())
    }

    @Test
    fun splitAtCircleFullyInsideDeletesAndFullyOutsideKeepsOriginal() {
        val line = pl(listOf(0f to 0f, 100f to 0f))
        // 整条都在圆内：返回空（整条擦掉）
        assertTrue(PolylineMath.splitAtCircle(line, Point2D(50f, 0f), 100f * 100f, 0.01f).isEmpty())
        // 整条都在圆外：返回原对象（引用不变，外层可据此判定无改动）
        val outside = PolylineMath.splitAtCircle(line, Point2D(50f, 50f), 10f * 10f, 0.01f)
        assertEquals(1, outside.size)
        assertSame(line, outside[0])
    }

    // ─── 变换 ───────────────────────────────────────────────

    @Test
    fun mapAffinePreservesBulgeForRotationUniformScaleTranslation() {
        val theta = PI.toFloat() / 3f
        val a = cos(theta) * 2f
        val b = -sin(theta) * 2f
        val c = sin(theta) * 2f
        val d = cos(theta) * 2f
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), listOf(0.5f, -0.25f, 0f), closed = true)
        val out = PolylineMath.mapAffine(p, a, b, c, d, 5f, -7f)
        for (i in p.vertices.indices) {
            val x = p.vertices[i].x
            val y = p.vertices[i].y
            near(out.vertices[i].x, a * x + b * y + 5f, 1e-3f)
            near(out.vertices[i].y, c * x + d * y - 7f, 1e-3f)
        }
        assertEquals(p.bulges, out.bulges)
        assertTrue(out.isClosed)
    }

    @Test
    fun mapAffineNegatesBulgeWhenDetNegative() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), listOf(0.5f, -0.25f, 0f), closed = true)
        val out = PolylineMath.mapAffine(p, -1f, 0f, 0f, 1f, 20f, 0f)
        assertEquals(listOf(-0.5f, 0.25f, 0f), out.bulges)
        near(out.vertices[0].x, 20f)
        near(out.vertices[0].y, 0f)
    }

    @Test
    fun mapAffineFlattensArcsWhenNonUniformScale() {
        val p = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f), closed = false, strokeWidth = 4f)
        val out = PolylineMath.mapAffine(p, 2f, 0f, 0f, 1f, 0f, 0f)
        assertFalse(out.isClosed)
        assertTrue(out.vertices.size > 10)
        assertEquals(out.vertices.size, out.bulges.size)
        assertTrue(out.bulges.all { it == 0f })
        // 顶点仍精确落在变换后的椭圆上
        for (v in out.vertices) {
            // 原圆圆心 (10,0) 经 x×2 → 椭圆中心 (20,0)，半轴 (20,10)
            val ex = (v.x - 20f) / 20f
            val ey = v.y / 10f
            near(ex * ex + ey * ey, 1f, 2e-3f)
        }
        assertEquals(4f, out.strokeWidth, 0f)
    }

    @Test
    fun mapAffineStraightOnlyStaysExactUnderAnyAffine() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f))
        val out = PolylineMath.mapAffine(p, 1.5f, 0.5f, -0.25f, 2f, 3f, 4f)
        assertEquals(3, out.vertices.size)
        assertTrue(out.bulges.isEmpty())
        near(out.vertices[1].x, 1.5f * 10f + 0.5f * 0f + 3f, 1e-3f)
        near(out.vertices[1].y, -0.25f * 10f + 2f * 0f + 4f, 1e-3f)
    }

    @Test
    fun mirrorNegatesBulgeMatchesSampledReflection() {
        val p = pl(listOf(0f to 0f, 20f to 0f, 20f to 10f), listOf(1f, 0.4f, 0f), closed = false)
        val mirrored = PolylineMath.mirror(p, 10f, 0f, flipY = false)
        assertEquals(listOf(-1f, -0.4f, 0f), mirrored.bulges)
        val origSamples = PolylineMath.outlineSamples(p, PI.toFloat() / 64f)
        val mirSamples = PolylineMath.outlineSamples(mirrored, PI.toFloat() / 64f)
        assertEquals(origSamples.size, mirSamples.size)
        for (i in origSamples.indices) {
            near(mirSamples[i].x, 20f - origSamples[i].x, 1e-2f)
            near(mirSamples[i].y, origSamples[i].y, 1e-2f)
        }
    }

    @Test
    fun applyTransformIdentityReturnsSelf() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), listOf(0.5f, 0f, 0f), closed = true)
        val pe = PendingEdit(active = true, primitive = p, bounds = Bounds(0f, 0f, 10f, 10f), pivotX = 5f, pivotY = 5f)
        assertSame(p, p.applyTransform(pe))
    }

    @Test
    fun applyTransformUsesPivotWhenBoundsDiffer() {
        val p = pl(listOf(0f to 0f, 10f to 0f))
        val pe = PendingEdit(
            active = true, primitive = p,
            bounds = Bounds(100f, 200f, 300f, 400f),
            scaleX = 2f, scaleY = 2f, offsetX = 3f, offsetY = 4f,
            pivotX = 5f, pivotY = 7f
        )
        val out = p.applyTransform(pe) as DrawingPrimitive.PolylinePrimitive
        // x' = (x - 5)*2 + 5 + 3；y' = (y - 7)*2 + 7 + 4
        near(out.vertices[0].x, -10f + 8f, 1e-3f)
        near(out.vertices[0].y, -14f + 11f, 1e-3f)
        near(out.vertices[1].x, 10f + 8f, 1e-3f)
        near(out.vertices[1].y, -14f + 11f, 1e-3f)
        assertEquals(p.bulges, out.bulges)
    }

    @Test
    fun shiftPrimitiveKeepsBulge() {
        val p = pl(listOf(0f to 0f, 10f to 0f), listOf(0.5f, 0f))
        val out = p.shiftPrimitive(3f, 4f) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(0.5f, 0f), out.bulges)
        near(out.vertices[0].x, 3f); near(out.vertices[0].y, 4f)
        near(out.vertices[1].x, 13f); near(out.vertices[1].y, 4f)
    }

    @Test
    fun mirrorPrimitiveNegatesBulgeOnceAndKeepsStyle() {
        val p = pl(listOf(0f to 0f, 20f to 0f, 20f to 10f), listOf(1f, 0.4f, 0f), strokeWidth = 3f)
        val out = p.mirrorPrimitive(10f, 0f, flipY = false) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(-1f, -0.4f, 0f), out.bulges)
        near(out.vertices[0].x, 20f)
        near(out.vertices[0].y, 0f)
        assertEquals(3f, out.strokeWidth, 0f)
    }

    // ─── 编辑 ───────────────────────────────────────────────

    @Test
    fun insertVertexOnStraightMidpoint() {
        val p = pl(listOf(0f to 0f, 10f to 0f))
        val out = PolylineMath.insertVertex(p, 0, 0.5f)!!
        assertEquals(3, out.vertices.size)
        near(out.vertices[1].x, 5f); near(out.vertices[1].y, 0f)
        assertEquals(listOf(0f, 0f, 0f), out.bulges)
    }

    @Test
    fun insertVertexOnArcSplitsBulgeEqually() {
        val p = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        val out = PolylineMath.insertVertex(p, 0, 0.5f)!!
        assertEquals(3, out.vertices.size)
        near(out.vertices[1].x, 10f, 1e-2f)
        near(out.vertices[1].y, -10f, 1e-2f)
        val halfBulge = kotlin.math.tan(PI.toFloat() / 8f)
        near(out.bulges[0], halfBulge, 1e-3f)
        near(out.bulges[1], halfBulge, 1e-3f)
        assertEquals(0f, out.bulges[2], 0f)
    }

    @Test
    fun insertVertexOnArcAtNonMidTRecomputesBulgesAndPointOnArc() {
        // A(0,0)→B(20,0) b=+1：上半圆圆心 (10,0) R=10、start=π、sweep=+π
        val p = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        val out = PolylineMath.insertVertex(p, 0, 0.25f)!!
        assertEquals(3, out.vertices.size)
        // t=0.25 → θ=π+π/4=5π/4 → (10-10/√2, -10/√2) ≈ (2.929, -7.071)
        near(out.vertices[1].x, 10f - 10f / kotlin.math.sqrt(2f), 1e-2f)
        near(out.vertices[1].y, -10f / kotlin.math.sqrt(2f), 1e-2f)
        // b1=tan(π·0.25/4)=tan(π/16)，b2=tan(π·0.75/4)=tan(3π/16)
        near(out.bulges[0], kotlin.math.tan(PI.toFloat() / 16f), 1e-4f)
        near(out.bulges[1], kotlin.math.tan(3f * PI.toFloat() / 16f), 1e-4f)
        assertEquals(0f, out.bulges[2], 0f)
        // 两段各自仍重建同一圆（圆心/(R) 对拍）
        for (i in 0..1) {
            val spec = PolylineMath.segmentArc(out.vertices[i], out.vertices[i + 1], out.bulges[i])!!
            near(spec.centerX, 10f, 0.05f)
            near(spec.centerY, 0f, 0.05f)
            near(spec.rx, 10f, 0.05f)
        }
    }

    @Test
    fun insertVertexOnArcInMixedPolylineKeepsNeighborBulges() {
        val p = pl(
            listOf(0f to 0f, 10f to 0f, 20f to 0f, 30f to 10f),
            listOf(0f, 1f, 0f, 0f)
        )
        val out = PolylineMath.insertVertex(p, 1, 0.5f)!!
        assertEquals(5, out.vertices.size)
        near(out.vertices[2].x, 15f, 1e-2f)
        near(out.vertices[2].y, -5f, 1e-2f)
        assertEquals(5, out.bulges.size)
        val halfBulge = kotlin.math.tan(PI.toFloat() / 8f)
        near(out.bulges[0], 0f, 0f)
        near(out.bulges[1], halfBulge, 1e-3f)
        near(out.bulges[2], halfBulge, 1e-3f)
        near(out.bulges[3], 0f, 0f)
        near(out.bulges[4], 0f, 0f)
    }

    @Test
    fun insertVertexOnClosedArcClosingSegmentSplitsBulge() {
        // 闭合 3 点：seg0/seg1 直段，闭合段 seg2 (10,10)→(0,0) 为 b=+1 半圆（弧中点 (0,10)）
        val p = pl(
            listOf(0f to 0f, 10f to 0f, 10f to 10f),
            listOf(0f, 0f, 1f),
            closed = true
        )
        val out = PolylineMath.insertVertex(p, 2, 0.5f)!!
        assertEquals(4, out.vertices.size)
        assertTrue(out.isClosed)
        // 闭合末段插入到顶点表末尾，新下标 = 3
        near(out.vertices[3].x, 0f, 1e-2f)
        near(out.vertices[3].y, 10f, 1e-2f)
        assertEquals(4, out.bulges.size)
        near(out.bulges[0], 0f, 0f)
        near(out.bulges[1], 0f, 0f)
        val halfBulge = kotlin.math.tan(PI.toFloat() / 8f)
        near(out.bulges[2], halfBulge, 1e-3f)
        near(out.bulges[3], halfBulge, 1e-3f)
    }

    @Test
    fun insertVertexOnClosingSegmentAppendsAtEnd() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), closed = true)
        val out = PolylineMath.insertVertex(p, 3, 0.5f)!!
        assertEquals(5, out.vertices.size)
        near(out.vertices[4].x, 0f)
        near(out.vertices[4].y, 5f)
        assertEquals(5, out.bulges.size)
        assertEquals(0f, out.bulges[3], 0f)
        assertEquals(0f, out.bulges[4], 0f)
    }

    @Test
    fun deleteVertexMergesAdjacentSegmentsToStraight() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 20f to 0f), listOf(1f, 0.5f, 0f))
        val out = PolylineMath.deleteVertex(p, 1)!!
        assertEquals(2, out.vertices.size)
        assertEquals(listOf(0f, 0f), out.bulges)
        near(out.vertices[1].x, 20f)
        // 闭合：删中间顶点，前后合并段降直
        val closed = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f), listOf(0.5f, 0.5f, 0.5f, 0.5f), closed = true)
        val cOut = PolylineMath.deleteVertex(closed, 1)!!
        assertEquals(3, cOut.vertices.size)
        assertTrue(cOut.isClosed)
        // 顶点 0 到原顶点 2 的新段降直
        near(cOut.bulges[0], 0f, 0f)
    }

    @Test
    fun deleteVertexClosedWithArcsDegradesOnlyMergedSegment() {
        val p = pl(
            listOf(0f to 0f, 10f to 0f, 10f to 10f, 0f to 10f),
            listOf(0.5f, 0.5f, 0.5f, 0.5f),
            closed = true
        )
        // 删中间顶点 1：新段 v0→v2 合并降直，其余两段弧 bulge 保留
        val out = PolylineMath.deleteVertex(p, 1)!!
        assertTrue(out.isClosed)
        assertEquals(3, out.vertices.size)
        assertEquals(listOf(0f, 0.5f, 0.5f), out.bulges)
        near(out.vertices[0].x, 0f); near(out.vertices[0].y, 0f)
        near(out.vertices[1].x, 10f); near(out.vertices[1].y, 10f)
        near(out.vertices[2].x, 0f); near(out.vertices[2].y, 10f)

        // 删首顶点 0：闭合末段 v3→v1 合并降直（新末位=0），v1→v2/v2→v3 两段弧保留
        val out0 = PolylineMath.deleteVertex(p, 0)!!
        assertTrue(out0.isClosed)
        assertEquals(3, out0.vertices.size)
        assertEquals(listOf(0.5f, 0.5f, 0f), out0.bulges)
    }

    @Test
    fun deleteVertexRefusesBelowTwo() {
        val p = pl(listOf(0f to 0f, 10f to 0f))
        assertNull(PolylineMath.deleteVertex(p, 0))
        assertNull(PolylineMath.deleteVertex(p, 1))
        assertNull(PolylineMath.deleteVertex(p, 5))
    }

    @Test
    fun deleteVertexClosedBecomesOpenAtTwo() {
        val p = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), listOf(0.5f, 0.5f, 0.5f), closed = true)
        val out = PolylineMath.deleteVertex(p, 2)!!
        assertFalse(out.isClosed)
        assertEquals(2, out.vertices.size)
        assertEquals(0f, out.bulges.last(), 0f)
    }

    @Test
    fun deleteVertexClosedTriangleDowngradesToStraightForAnyIndex() {
        val p = pl(
            listOf(0f to 0f, 10f to 0f, 10f to 10f),
            listOf(0.5f, 0.5f, 0.5f),
            closed = true
        )
        for (index in 0..2) {
            val out = PolylineMath.deleteVertex(p, index)!!
            assertFalse("删 index=$index 后应降开放", out.isClosed)
            assertEquals(2, out.vertices.size)
            assertEquals("删 index=$index 后唯一剩余段应为合并直段", listOf(0f, 0f), out.bulges)
        }
    }

    @Test
    fun toggleClosedAddsAndRemovesTailBulge() {
        val closed = pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), listOf(0.5f, 0.5f, 0.25f), closed = true)
        val open = PolylineMath.toggleClosed(closed)
        assertFalse(open.isClosed)
        assertEquals(3, open.bulges.size)
        assertEquals(0f, open.bulges[2], 0f)
        val reclosed = PolylineMath.toggleClosed(open)
        assertTrue(reclosed.isClosed)
        assertEquals(3, reclosed.bulges.size)
        assertEquals(0f, reclosed.bulges[2], 0f)
        // 开放仅 2 点不可闭合
        val two = pl(listOf(0f to 0f, 10f to 0f))
        assertFalse(PolylineMath.toggleClosed(two).isClosed)
    }

    @Test
    fun moveVertexPreservesBulgeForArcSegment() {
        val p = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        val out = PolylineMath.moveVertex(p, 1, Point2D(30f, 0f))
        near(out.vertices[1].x, 30f)
        assertEquals(listOf(1f, 0f), out.bulges)
        // 新弦 30 + b=1 → 半圆圆心 (15,0) r=15，弧顶 (15,-15)
        val spec = PolylineMath.segmentArc(out.vertices[0], out.vertices[1], out.bulges[0])!!
        near(spec.centerX, 15f, 1e-2f)
        near(spec.centerY, 0f, 1e-2f)
        near(spec.rx, 15f, 1e-2f)
        near(ArcMath.midPoint(spec).y, -15f, 1e-2f)
    }

    @Test
    fun moveVertexOnMixedArcPolylineKeepsAllBulgesAndRecomputesBothArcs() {
        val p = pl(
            listOf(0f to 0f, 20f to 0f, 60f to 0f),
            listOf(1f, 0.5f, 0f)
        )
        val out = PolylineMath.moveVertex(p, 1, Point2D(30f, 0f))
        assertEquals(listOf(1f, 0.5f, 0f), out.bulges)
        near(out.vertices[1].x, 30f)
        // 前段新弦 30 + b=1 → 半圆圆心 (15,0)、R=15，弧顶 (15,-15)
        val s0 = PolylineMath.segmentArc(out.vertices[0], out.vertices[1], out.bulges[0])!!
        near(s0.centerX, 15f, 1e-2f)
        near(s0.centerY, 0f, 1e-2f)
        near(s0.rx, 15f, 1e-2f)
        near(ArcMath.midPoint(s0).y, -15f, 1e-2f)
        // 后段新弦 30 + b=0.5 → 与 arcFromEndsBulge(30,0,60,0,0.5) 同圆
        val s1 = PolylineMath.segmentArc(out.vertices[1], out.vertices[2], out.bulges[1])!!
        val ref = ArcMath.arcFromEndsBulge(30f, 0f, 60f, 0f, 0.5f)!!
        near(s1.centerX, ref.centerX, 1e-2f)
        near(s1.centerY, ref.centerY, 1e-2f)
        near(s1.rx, ref.rx, 1e-2f)
    }

    @Test
    fun segmentPointAtLocatesArcMidpointAndStraightMidpoint() {
        val arc = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        val mid = PolylineMath.segmentPointAt(arc, 0, 0.5f)!!
        near(mid.x, 10f, 1e-2f)
        near(mid.y, -10f, 1e-2f)
        near(PolylineMath.segmentPointAt(arc, 0, 0f)!!.x, 0f, 1e-3f)
        near(PolylineMath.segmentPointAt(arc, 0, 1f)!!.x, 20f, 1e-3f)
        assertNull(PolylineMath.segmentPointAt(arc, 1, 0.5f))
        assertNull(PolylineMath.segmentPointAt(arc, -1, 0.5f))
        val line = pl(listOf(0f to 0f, 20f to 10f))
        val lmid = PolylineMath.segmentPointAt(line, 0, 0.5f)!!
        near(lmid.x, 10f, 1e-3f)
        near(lmid.y, 5f, 1e-3f)
    }

    // ─── 渲染数学 ───────────────────────────────────────────

    @Test
    fun lightningXPositionsDistributedByArcLengthWithTangents() {
        val straight = pl(listOf(0f to 0f, 240f to 0f))
        val marks = PolylineMath.lightningXPositions(straight)
        assertEquals(2, marks.size)
        near(marks[0].x, 80f); near(marks[0].y, 0f)
        near(marks[1].x, 160f); near(marks[1].y, 0f)
        assertTrue(marks[0].tangentX > 0f)
        assertEquals(0f, marks[0].tangentY, 1e-4f)

        val arc = pl(listOf(0f to 0f, 20f to 0f), listOf(1f, 0f))
        val arcMarks = PolylineMath.lightningXPositions(arc)
        assertEquals(2, arcMarks.size)
        for (m in arcMarks) {
            near(hypot((m.x - 10f).toDouble(), m.y.toDouble()).toFloat(), 10f, 1e-2f)
            assertTrue(hypot(m.tangentX.toDouble(), m.tangentY.toDouble()) > 0.5)
        }
    }

    @Test
    fun lightningMarkCountMatchesTotalLengthRule() {
        assertEquals(5, PolylineMath.lightningXPositions(pl(listOf(0f to 0f, 600f to 0f))).size)
        assertEquals(10, PolylineMath.lightningXPositions(pl(listOf(0f to 0f, 1200f to 0f))).size)
        // 极短路径仍按 n=max(2, len/120) 至少 2 个
        assertEquals(2, PolylineMath.lightningXPositions(pl(listOf(0f to 0f, 30f to 0f))).size)
        assertTrue(PolylineMath.lightningXPositions(pl(listOf(0f to 0f, 0f to 0f))).isEmpty())
    }

    @Test
    fun isValidAcceptsRenderablePolylinesAndRejectsDegenerateOnes() {
        assertTrue(PolylineMath.isValid(pl(listOf(0f to 0f, 10f to 0f, 10f to 10f))))
        assertTrue(PolylineMath.isValid(pl(listOf(0f to 0f, 10f to 0f), listOf(1f, 0f))))
        assertTrue(
            PolylineMath.isValid(
                pl(listOf(0f to 0f, 10f to 0f, 10f to 10f), closed = true)
            )
        )
        assertFalse(PolylineMath.isValid(pl(listOf(0f to 0f))))
        assertFalse(PolylineMath.isValid(pl(listOf(0f to 0f, 0f to 0f))))
        assertFalse(PolylineMath.isValid(pl(listOf(0f to 0f, Float.NaN to 0f))))
        assertFalse(
            PolylineMath.isValid(
                pl(listOf(0f to 0f, 10f to 0f), listOf(Float.NaN, 0f))
            )
        )
    }
}
