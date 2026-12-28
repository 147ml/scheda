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
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 多段线 OFFSET 单测（纯 JVM，直段 + 弧段）：
 *  - 门禁：全直段开放/闭合可偏移；含弧直弧混排开放/闭合可偏移；退化/超 512 段不可偏移；
 *  - 直段：tap 侧别、平行偏移、外侧 miter、超 miter limit 回退 round join、内侧求交裁剪、
 *    共线直通、U-turn null、闭合外扩/内缩/塌陷 null、凹形自交清理或 null；
 *  - 弧段：同心偏移 R'=R∓d（bulge/圆心/扫角不变、R' 塌陷 null）、线-弧与弧-弧求交 miter/裁剪/
 *    round join 插弧、闭合直弧混排锐角连接、U-turn null；
 *  - 失败与样式：非法 distance/tap/非有限顶点 null；copy() 保留全部样式字段与 isClosed。
 */
class PolylineOffsetTest {

    private val styleColor = Color(0xFF123456)
    private val styleLine = LineStyle(LineType.DASHED, 9f, 4f)

    private fun poly(
        pts: List<Pair<Float, Float>>,
        closed: Boolean = false,
        bulges: List<Float> = emptyList(),
        color: Color = styleColor,
        strokeWidth: Float = 3.5f,
        layerId: Int = 9,
        lineStyle: LineStyle = styleLine,
        lineScaleFactor: Float = 1.75f
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = pts.map { Point2D(it.first, it.second) },
        bulges = if (bulges.isEmpty()) List(pts.size) { 0f } else bulges,
        isClosed = closed,
        color = color,
        strokeWidth = strokeWidth,
        layerId = layerId,
        lineStyle = lineStyle,
        lineScaleFactor = lineScaleFactor
    )

    private fun square(
        size: Float = 100f,
        closed: Boolean = true,
        bulges: List<Float> = emptyList()
    ) = poly(
        listOf(0f to 0f, size to 0f, size to size, 0f to size),
        closed = closed,
        bulges = bulges
    )

    private fun assertPt(pt: Point2D, x: Float, y: Float, tol: Float = 1e-2f) {
        assertEquals("x", x, pt.x, tol)
        assertEquals("y", y, pt.y, tol)
    }

    /** 闭合直弧混排「胶囊」：上下两条水平线 + 左右两个半圆（半径 30，圆心 (100,30)/(0,30)）。 */
    private fun capsule() = poly(
        listOf(0f to 0f, 100f to 0f, 100f to 60f, 0f to 60f),
        closed = true,
        bulges = listOf(0f, 1f, 0f, 1f)
    )

    private fun arcOf(p: DrawingPrimitive.PolylinePrimitive, seg: Int): ArcSpec {
        val n = p.vertices.size
        val spec = PolylineMath.segmentArc(
            p.vertices[seg],
            p.vertices[(seg + 1) % n],
            p.bulgeAt(seg)
        )
        assertNotNull("段 $seg 应为圆弧", spec)
        return spec!!
    }

    private fun offsetOk(
        p: DrawingPrimitive.PolylinePrimitive,
        tap: Point2D,
        d: Float
    ): DrawingPrimitive.PolylinePrimitive {
        val r = PolylineOffset.offset(p, tap, d)
        assertNotNull("offset 应成功：$p", r)
        return r!!
    }

    // ─── 门禁 ───────────────────────────────────────────────

    @Test
    fun isOffsettableTrueForStraightOpenAndClosedPolyline() {
        val twoPoint = poly(listOf(0f to 0f, 100f to 0f))
        val openL = poly(listOf(0f to 0f, 100f to 0f, 100f to 60f))
        val closed4 = square(100f)
        val closed3 = poly(listOf(0f to 0f, 80f to 0f, 40f to 70f), closed = true)
        assertTrue(OffsetOps.isOffsettable(twoPoint))
        assertTrue(OffsetOps.isOffsettable(openL))
        assertTrue(OffsetOps.isOffsettable(closed4))
        assertTrue(OffsetOps.isOffsettable(closed3))
    }

    @Test
    fun isOffsettableTrueForArcPolylinesInPhaseThree() {
        val openArc = poly(
            listOf(0f to 0f, 100f to 0f, 180f to 0f),
            bulges = listOf(0f, 1f, 0f)
        )
        val closedArc = capsule()
        val negArc = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 60f),
            bulges = listOf(-0.5f, 0f, 0f)
        )
        for (p in listOf(openArc, closedArc, negArc)) {
            assertTrue("含弧多段线可偏移：$p", OffsetOps.isOffsettable(p))
        }
        val openOut = offsetOk(openArc, Point2D(50f, 20f), 10f)
        assertFalse(openOut.isClosed)
        val closedOut = offsetOk(closedArc, Point2D(50f, -20f), 10f)
        assertTrue(closedOut.isClosed)
    }

    @Test
    fun isOffsettableFalseForDegenerateAndTooManySegments() {
        val dup = poly(listOf(0f to 0f, 0f to 0f))
        val nan = poly(listOf(0f to 0f, Float.NaN to 0f, 100f to 0f))
        val empty = poly(emptyList())
        val tooMany = poly((0 until 514).map { it.toFloat() to 0f })
        for (p in listOf(dup, nan, empty, tooMany)) {
            assertFalse(OffsetOps.isOffsettable(p))
        }
    }

    @Test
    fun tooManySegmentsReturnsNull() {
        val tooMany = poly((0 until 514).map { it.toFloat() to 0f }) // 513 段 > 512
        assertNull(PolylineOffset.offset(tooMany, Point2D(10f, 20f), 10f))
        val limit = poly((0 until 513).map { it.toFloat() to 0f }) // 512 段合法
        assertNotNull(PolylineOffset.offset(limit, Point2D(10f, 20f), 10f))
    }

    // ─── 直段开放 ───────────────────────────────────────────

    @Test
    fun lineTapBelowMovesPlusNormalSide() {
        val p = poly(listOf(0f to 0f, 100f to 0f))
        val below = offsetOk(p, Point2D(50f, 20f), 10f)
        assertFalse(below.isClosed)
        assertEquals(2, below.vertices.size)
        assertPt(below.vertices[0], 0f, 10f)
        assertPt(below.vertices[1], 100f, 10f)
        val above = offsetOk(p, Point2D(50f, -20f), 10f)
        assertEquals(2, above.vertices.size)
        assertPt(above.vertices[0], 0f, -10f)
        assertPt(above.vertices[1], 100f, -10f)
    }

    @Test
    fun openParallelOffsetPreservesSegmentLengths() {
        val p = poly(listOf(0f to 0f, 100f to 0f))
        val r = offsetOk(p, Point2D(50f, 20f), 10f)
        assertEquals(2, r.vertices.size)
        val len = hypot(
            (r.vertices[1].x - r.vertices[0].x).toDouble(),
            (r.vertices[1].y - r.vertices[0].y).toDouble()
        ).toFloat()
        assertEquals(100f, len, 1e-3f)
    }

    @Test
    fun outsideCornerUsesMiterIntersection() {
        val p = poly(listOf(0f to 0f, 100f to 0f, 100f to 60f))
        val r = offsetOk(p, Point2D(50f, -20f), 10f)
        assertEquals(3, r.vertices.size)
        assertPt(r.vertices[0], 0f, -10f)
        assertPt(r.vertices[1], 110f, -10f)
        assertPt(r.vertices[2], 110f, 60f)
        assertTrue(r.bulges.all { it == 0f })
    }

    @Test
    fun outsideCornerBeyondMiterLimitFallsBackToRoundJoin() {
        // 160° 急转外侧：miter 长度 = d / cos(80°) ≈ 5.76d > 4d → round join
        val turn = 160.0 * PI / 180.0
        val t2x = cos(turn).toFloat()
        val t2y = sin(turn).toFloat()
        val p = poly(listOf(0f to 0f, 100f to 0f, 100f + 100f * t2x to 100f * t2y))
        val r = offsetOk(p, Point2D(50f, -20f), 10f)
        assertEquals(4, r.vertices.size)
        assertPt(r.vertices[0], 0f, -10f, 0.05f)
        assertPt(r.vertices[1], 100f, -10f, 0.05f)
        val nx = -t2y
        val ny = t2x
        // s=-1：uB = -n_out = -(nx, ny)，arcEnd = V + d·uB
        val arcEndX = 100f - 10f * nx
        val arcEndY = 0f - 10f * ny
        // s=-1：uA = -n_in = (0,-1)，uB = -n_out = (nx, ny)
        // 检查圆弧起点端点与 160° 圆心角对应 bulge = tan(160°/4) ≈ 0.8391
        assertPt(r.vertices[2], arcEndX, arcEndY, 0.05f)
        val expectedBulge = tan(turn / 4.0).toFloat()
        assertEquals(expectedBulge, r.bulges[1], 2e-2f)
        assertTrue("round join 输出应含圆弧段", r.bulges.any { kotlin.math.abs(it) > 0.1f })
        // 末点仍为第二段偏移终点
        val endX = 100f + 100f * t2x + 10f * t2y
        val endY = 100f * t2y - 10f * t2x
        assertPt(r.vertices[3], endX, endY, 0.05f)
        assertEquals(4, r.bulges.size)
        assertEquals(0f, r.bulges[0], 1e-5f)
        assertEquals(0f, r.bulges[2], 1e-5f)
        assertEquals(0f, r.bulges[3], 1e-5f)
    }

    @Test
    fun insideCornerTrimsToIntersection() {
        val p = poly(listOf(0f to 0f, 100f to 0f, 100f to 100f))
        val r = offsetOk(p, Point2D(50f, 20f), 10f)
        assertEquals(3, r.vertices.size)
        assertPt(r.vertices[0], 0f, 10f)
        assertPt(r.vertices[1], 90f, 10f)
        assertPt(r.vertices[2], 90f, 100f)
        assertTrue(r.bulges.all { it == 0f })
    }

    @Test
    fun collinearVertexPassesThrough() {
        val p = poly(listOf(0f to 0f, 40f to 0f, 100f to 0f))
        val r = offsetOk(p, Point2D(50f, 20f), 10f)
        assertEquals(3, r.vertices.size)
        assertPt(r.vertices[0], 0f, 10f)
        assertPt(r.vertices[1], 40f, 10f)
        assertPt(r.vertices[2], 100f, 10f)
        assertTrue(r.bulges.all { it == 0f })
    }

    @Test
    fun uturnReturnsNull() {
        val p = poly(listOf(0f to 0f, 100f to 0f, 0f to 0f))
        assertNull(PolylineOffset.offset(p, Point2D(50f, 20f), 10f))
    }

    // ─── 弧段同心 / 线弧连接 / 弧弧连接 ────────────────────

    @Test
    fun arcSegmentConcentricOffsetOutwardAndInwardKeepsCenterSweepBulge() {
        val arc = poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(1f, 0f))
        val base = arcOf(arc, 0)
        assertEquals(50f, base.centerX, 0.05f)
        assertEquals(0f, base.centerY, 0.05f)
        assertEquals(50f, base.rx, 0.05f)

        // 外侧（tap 在半圆外）：R' = R + d = 60，圆心/起始角/扫角不变，bulge 数值不变
        val out = offsetOk(arc, Point2D(50f, -90f), 10f)
        assertFalse(out.isClosed)
        assertEquals(2, out.vertices.size)
        assertPt(out.vertices[0], -10f, 0f, 0.05f)
        assertPt(out.vertices[1], 110f, 0f, 0.05f)
        assertEquals(1f, out.bulges[0], 1e-4f)
        assertEquals(0f, out.bulges[1], 1e-5f)
        val outSpec = arcOf(out, 0)
        assertEquals(50f, outSpec.centerX, 0.05f)
        assertEquals(0f, outSpec.centerY, 0.05f)
        assertEquals(60f, outSpec.rx, 0.05f)
        assertEquals(60f, outSpec.ry, 0.05f)
        assertEquals(base.startAngle, outSpec.startAngle, 0.01f)
        assertEquals(base.sweepAngle, outSpec.sweepAngle, 0.01f)

        // 内侧（R' = R - d = 40）
        val inside = offsetOk(arc, Point2D(50f, -20f), 10f)
        assertEquals(2, inside.vertices.size)
        assertPt(inside.vertices[0], 10f, 0f, 0.05f)
        assertPt(inside.vertices[1], 90f, 0f, 0.05f)
        assertEquals(1f, inside.bulges[0], 1e-4f)
        val inSpec = arcOf(inside, 0)
        assertEquals(50f, inSpec.centerX, 0.05f)
        assertEquals(0f, inSpec.centerY, 0.05f)
        assertEquals(40f, inSpec.rx, 0.05f)
        assertEquals(base.startAngle, inSpec.startAngle, 0.01f)
        assertEquals(base.sweepAngle, inSpec.sweepAngle, 0.01f)

        // 负 sweep（下半圆）：侧别公式须按 sweep 符号反转，向外仍增大半径
        val lower = poly(listOf(0f to 0f, 100f to 0f), bulges = listOf(-1f, 0f))
        val lowerBase = arcOf(lower, 0)
        val lowerOut = offsetOk(lower, Point2D(50f, 70f), 10f)
        val lowerSpec = arcOf(lowerOut, 0)
        assertEquals(50f, lowerSpec.centerX, 0.05f)
        assertEquals(0f, lowerSpec.centerY, 0.05f)
        assertEquals(60f, lowerSpec.rx, 0.05f)
        assertEquals(lowerBase.startAngle, lowerSpec.startAngle, 0.01f)
        assertEquals(lowerBase.sweepAngle, lowerSpec.sweepAngle, 0.01f)
        assertEquals(-1f, lowerOut.bulges[0], 1e-4f)
    }

    @Test
    fun arcOffsetRadiusBelowMinReturnsNull() {
        // 半圆 R = 20；向内偏移 d ≥ 19.5 时 R' ≤ 0.5 → 该弧塌陷 → 整体 null
        val small = poly(listOf(0f to 0f, 40f to 0f), bulges = listOf(1f, 0f))
        assertNull(PolylineOffset.offset(small, Point2D(20f, -5f), 20f))
        assertNull(PolylineOffset.offset(small, Point2D(20f, -5f), 19.6f))
        assertNotNull(PolylineOffset.offset(small, Point2D(20f, -5f), 19.4f))
        assertNull(OffsetOps.offsetBy(small, Point2D(20f, -5f), 20f))
        // 闭合直弧混排：任一弧塌陷 → 整体 null
        assertNull(PolylineOffset.offset(capsule(), Point2D(50f, 30f), 30f))
        assertNull(PolylineOffset.offset(capsule(), Point2D(50f, 30f), 29.6f))
        assertNotNull(PolylineOffset.offset(capsule(), Point2D(50f, 30f), 29.4f))
    }

    @Test
    fun arcLineJoinMiterTrimsAtIntersection() {
        // 直线 (0,0)→(100,0) + 上半圆 (100,0)→(180,0), 圆心 (140,0), R=40
        val p = poly(
            listOf(0f to 0f, 100f to 0f, 180f to 0f),
            bulges = listOf(0f, 1f, 0f)
        )
        // tap 在直线上方 → side=-1（外侧向内偏移线 y=-10、弧 R'=50），turn*side>0 → inside 求交裁剪
        val r = offsetOk(p, Point2D(50f, -20f), 10f)
        assertFalse(r.isClosed)
        val ix = 140f - sqrt(2400f)
        assertEquals(3, r.vertices.size)
        assertPt(r.vertices[0], 0f, -10f, 0.05f)
        assertPt(r.vertices[1], ix, -10f, 0.05f)
        assertPt(r.vertices[2], 190f, 0f, 0.05f)
        assertEquals(0f, r.bulges[0], 1e-5f)
        assertEquals(0f, r.bulges[2], 1e-5f)
        val spec = arcOf(r, 1)
        assertEquals(140f, spec.centerX, 0.05f)
        assertEquals(0f, spec.centerY, 0.05f)
        assertEquals(50f, spec.rx, 0.05f)
        val startAng = (PI + atan(10.0 / (140.0 - ix))).toFloat()
        val sweep = (2.0 * PI - startAng).toFloat()
        assertEquals(startAng, spec.startAngle, 0.02f)
        assertEquals(sweep, spec.sweepAngle, 0.02f)
        assertEquals(tan(sweep / 4.0).toFloat(), r.bulges[1], 0.02f)
        assertFalse(hasSelfIntersection(r))
    }

    @Test
    fun arcLineJoinOutsideMiterExtendsArcAndLine() {
        val p = poly(
            listOf(0f to 0f, 100f to 0f, 180f to 0f),
            bulges = listOf(0f, 1f, 0f)
        )
        // tap 在直线下方 → side=+1（偏移线 y=10、弧 R'=30），turn*side<0 → outside
        val r = offsetOk(p, Point2D(50f, 20f), 10f)
        assertFalse(r.isClosed)
        val ix = 140f - sqrt(800f)
        assertEquals(3, r.vertices.size)
        assertPt(r.vertices[0], 0f, 10f, 0.05f)
        assertPt(r.vertices[1], ix, 10f, 0.05f)
        assertPt(r.vertices[2], 170f, 0f, 0.05f)
        assertEquals(0f, r.bulges[0], 1e-5f)
        assertEquals(0f, r.bulges[2], 1e-5f)
        val spec = arcOf(r, 1)
        assertEquals(140f, spec.centerX, 0.05f)
        assertEquals(0f, spec.centerY, 0.05f)
        assertEquals(30f, spec.rx, 0.05f)
        // miter 把弧起点沿原圆向后延伸：新起始角 = 交点相对圆心角
        val startAng = Math.atan2(10.0, ix - 140.0).toFloat()
        val sweep = (2.0 * PI - Math.atan2(10.0, ix - 140.0)).toFloat()
        assertEquals(startAng, spec.startAngle, 0.02f)
        assertEquals(sweep, spec.sweepAngle, 0.02f)
        assertEquals(tan(sweep / 4.0).toFloat(), r.bulges[1], 0.03f)
        assertFalse(hasSelfIntersection(r))
    }

    @Test
    fun roundJoinInsertArcWithExpectedBulge() {
        // 直线切线 (1,0) 接半圆弧起始切线 -175°（R=50，圆心 (104.358,-49.810)）；
        // 外侧偏移线/弧支撑几何无交点 → 回退 round join 插入圆心 V=(100,0)、半径 d=10 的圆弧
        val c5 = cos(5.0 * PI / 180.0).toFloat()
        val s5 = sin(5.0 * PI / 180.0).toFloat()
        val cx = 100f + 50f * s5
        val cy = -50f * c5
        val endX = cx + 50f * s5
        val endY = cy - 50f * c5
        val p = poly(
            listOf(0f to 0f, 100f to 0f, endX to endY),
            bulges = listOf(0f, 1f, 0f)
        )
        val r = offsetOk(p, Point2D(50f, 20f), 10f)
        assertFalse(r.isClosed)
        assertEquals(4, r.vertices.size)
        assertPt(r.vertices[0], 0f, 10f, 0.05f)
        assertPt(r.vertices[1], 100f, 10f, 0.05f)
        // round join 圆弧端点：V + d·u，uA=(0,1) → (100,10)；uB=(sin5°, -cos5°) → (100.872,-9.962)
        assertPt(r.vertices[2], 100f + 10f * s5, -10f * c5, 0.05f)
        // 偏移弧（R'=40）终点：C + 40·(sin5°, -cos5°)
        val offEndX = cx + 40f * s5
        val offEndY = cy - 40f * c5
        assertPt(r.vertices[3], offEndX, offEndY, 0.08f)
        assertEquals(0f, r.bulges[0], 1e-5f)
        assertEquals(0f, r.bulges[3], 1e-5f)
        val expectedBulge = tan((-175.0 * PI / 180.0) / 4.0).toFloat()
        assertEquals(expectedBulge, r.bulges[1], 0.02f)
        assertEquals(1f, r.bulges[2], 0.02f)
        // 插入圆弧的两个端点都距 V=(100,0) 恰为 d
        assertEquals(10f, hypot((r.vertices[1].x - 100f).toDouble(), r.vertices[1].y.toDouble()).toFloat(), 0.05f)
        assertEquals(10f, hypot((r.vertices[2].x - 100f).toDouble(), r.vertices[2].y.toDouble()).toFloat(), 0.05f)
        val joinSpec = arcOf(r, 1)
        assertEquals(100f, joinSpec.centerX, 0.05f)
        assertEquals(0f, joinSpec.centerY, 0.05f)
        assertEquals(10f, joinSpec.rx, 0.05f)
        assertTrue("round join 应插入圆弧段", abs(r.bulges[1]) > 0.5f)
        assertFalse(hasSelfIntersection(r))
    }

    @Test
    fun arcArcJoinCircleCircleIntersection() {
        // 两段半圆：上 (0,0)→(100,0) 圆心 (50,0) R=50；右 (100,0)→(100,100) 圆心 (100,50) R=50；折角 V=(100,0)
        val p = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 100f),
            bulges = listOf(1f, 1f, 0f)
        )
        // side=+1（tap 在第一段半圆内侧）：两弧缩小 R'=40，outside → miter 延伸成优弧
        val outside = offsetOk(p, Point2D(50f, -20f), 10f)
        assertFalse(outside.isClosed)
        assertEquals(3, outside.vertices.size)
        val outIx = 75f + sqrt(350f) * 0.70710678f
        val outIy = 25f - sqrt(350f) * 0.70710678f
        assertPt(outside.vertices[0], 10f, 0f, 0.08f)
        assertPt(outside.vertices[1], outIx, outIy, 0.1f)
        assertPt(outside.vertices[2], 100f, 90f, 0.08f)
        assertEquals(0f, outside.bulges[2], 1e-5f)
        val outSpec1 = arcOf(outside, 0)
        assertEquals(50f, outSpec1.centerX, 0.08f)
        assertEquals(0f, outSpec1.centerY, 0.08f)
        assertEquals(40f, outSpec1.rx, 0.08f)
        assertTrue("outside 延伸后为优弧 sweep>π", outSpec1.sweepAngle > PI.toFloat())
        assertEquals(arcOf(outside, 0).sweepAngle, arcOf(outside, 1).sweepAngle, 0.02f)
        val outSpec2 = arcOf(outside, 1)
        assertEquals(100f, outSpec2.centerX, 0.08f)
        assertEquals(50f, outSpec2.centerY, 0.08f)
        assertEquals(40f, outSpec2.rx, 0.08f)
        val expectedOutSweep = arcOf(outside, 0).sweepAngle
        assertEquals(tan(expectedOutSweep / 4.0).toFloat(), outside.bulges[0], 0.02f)
        assertEquals(tan(outSpec2.sweepAngle / 4.0).toFloat(), outside.bulges[1], 0.03f)
        assertFalse(hasSelfIntersection(outside))

        // side=-1（tap 在第一段半圆外侧）：两弧放大 R'=60，inside → 求交裁剪
        val inside = offsetOk(p, Point2D(50f, -80f), 10f)
        assertFalse(inside.isClosed)
        assertEquals(3, inside.vertices.size)
        val inIx = 75f + sqrt(2350f) * 0.70710678f
        val inIy = 25f - sqrt(2350f) * 0.70710678f
        assertPt(inside.vertices[0], -10f, 0f, 0.08f)
        assertPt(inside.vertices[1], inIx, inIy, 0.12f)
        assertPt(inside.vertices[2], 100f, 110f, 0.08f)
        assertEquals(0f, inside.bulges[2], 1e-5f)
        val inSpec1 = arcOf(inside, 0)
        val inSpec2 = arcOf(inside, 1)
        assertEquals(50f, inSpec1.centerX, 0.08f)
        assertEquals(0f, inSpec1.centerY, 0.08f)
        assertEquals(60f, inSpec1.rx, 0.08f)
        assertEquals(100f, inSpec2.centerX, 0.08f)
        assertEquals(50f, inSpec2.centerY, 0.08f)
        assertEquals(60f, inSpec2.rx, 0.08f)
        assertTrue("inside 裁剪后 sweep<π", inSpec1.sweepAngle < PI.toFloat())
        assertEquals(inSpec1.sweepAngle, inSpec2.sweepAngle, 0.02f)
        assertFalse(hasSelfIntersection(inside))
    }

    @Test
    fun closedMixedArcPolylineOffsetOutwardAndInward() {
        val p = capsule()
        // 外侧（tap 在胶囊上方）：线外移 10，两半圆 R'=40，bulges 原样 [0,1,0,1]
        val out = offsetOk(p, Point2D(50f, -20f), 10f)
        assertTrue(out.isClosed)
        assertEquals(4, out.vertices.size)
        assertEquals(listOf(0f, 1f, 0f, 1f), out.bulges)
        assertPt(out.vertices[0], 0f, -10f, 0.05f)
        assertPt(out.vertices[1], 100f, -10f, 0.05f)
        assertPt(out.vertices[2], 100f, 70f, 0.05f)
        assertPt(out.vertices[3], 0f, 70f, 0.05f)
        val outArc1 = arcOf(out, 1)
        assertEquals(100f, outArc1.centerX, 0.05f)
        assertEquals(30f, outArc1.centerY, 0.05f)
        assertEquals(40f, outArc1.rx, 0.05f)
        val outArc3 = arcOf(out, 3)
        assertEquals(0f, outArc3.centerX, 0.05f)
        assertEquals(30f, outArc3.centerY, 0.05f)
        assertEquals(40f, outArc3.rx, 0.05f)
        assertEquals(styleColor, out.color)
        assertEquals(3.5f, out.strokeWidth, 1e-5f)
        assertEquals(9, out.layerId)
        assertEquals(styleLine, out.lineStyle)
        assertEquals(1.75f, out.lineScaleFactor, 1e-5f)
        assertFalse(hasSelfIntersection(out))

        // 内侧（tap 在胶囊内部）：线内移 10，两半圆 R'=20
        val inside = offsetOk(p, Point2D(50f, 30f), 10f)
        assertTrue(inside.isClosed)
        assertEquals(4, inside.vertices.size)
        assertEquals(listOf(0f, 1f, 0f, 1f), inside.bulges)
        assertPt(inside.vertices[0], 0f, 10f, 0.05f)
        assertPt(inside.vertices[1], 100f, 10f, 0.05f)
        assertPt(inside.vertices[2], 100f, 50f, 0.05f)
        assertPt(inside.vertices[3], 0f, 50f, 0.05f)
        assertEquals(20f, arcOf(inside, 1).rx, 0.05f)
        assertEquals(20f, arcOf(inside, 3).rx, 0.05f)
        assertFalse(hasSelfIntersection(inside))
    }

    @Test
    fun uturnArcJoinReturnsNull() {
        // 两个同向上半圆在 (100,0) 处相切返回（180° 折返）→ null
        val p = poly(
            listOf(0f to 0f, 100f to 0f, 200f to 0f),
            bulges = listOf(1f, 1f, 0f)
        )
        assertNull(PolylineOffset.offset(p, Point2D(50f, -80f), 10f))
    }

    @Test
    fun closedMixedArcPolylineWithSharpCornersOffsets() {
        // 闭合直弧混排：底边直线 + 右侧半圆（圆心 (100,50) R=50）+ 斜边闭合直线，两处锐角连接
        val p = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 100f),
            closed = true,
            bulges = listOf(0f, 1f, 0f)
        )
        assertTrue(OffsetOps.isOffsettable(p))

        // 内侧（tap 在闭合区域内部）：线内移、半圆 R'=40，弧段 bulge 按剩余扫角重算
        val inside = offsetOk(p, Point2D(60f, 50f), 10f)
        assertTrue(inside.isClosed)
        assertEquals(3, inside.vertices.size)
        assertEquals(0f, inside.bulges[0], 1e-5f)
        assertEquals(0f, inside.bulges[2], 1e-5f)
        assertTrue(abs(inside.bulges[1]) > 0.1f)
        val inArc = arcOf(inside, 1)
        assertEquals(100f, inArc.centerX, 0.1f)
        assertEquals(50f, inArc.centerY, 0.1f)
        assertEquals(40f, inArc.rx, 0.1f)
        assertTrue(inArc.sweepAngle > 0f && inArc.sweepAngle < PI.toFloat())
        assertEquals(tan((inArc.sweepAngle / 4f).toDouble()).toFloat(), inside.bulges[1], 0.03f)
        assertFalse(hasSelfIntersection(inside))

        // 外侧（tap 在底边外侧）：线外移、半圆 R'=60，外侧角 miter 延伸到交点
        val outside = offsetOk(p, Point2D(50f, -20f), 10f)
        assertTrue(outside.isClosed)
        assertEquals(3, outside.vertices.size)
        assertEquals(0f, outside.bulges[0], 1e-5f)
        assertEquals(0f, outside.bulges[2], 1e-5f)
        assertTrue(abs(outside.bulges[1]) > 0.1f)
        val outArc = arcOf(outside, 1)
        assertEquals(100f, outArc.centerX, 0.1f)
        assertEquals(50f, outArc.centerY, 0.1f)
        assertEquals(60f, outArc.rx, 0.1f)
        assertEquals(tan((outArc.sweepAngle / 4f).toDouble()).toFloat(), outside.bulges[1], 0.03f)
        assertFalse(hasSelfIntersection(outside))
        assertEquals(styleColor, outside.color)
        assertEquals(styleLine, outside.lineStyle)
    }

    // ─── 直段闭合 ───────────────────────────────────────────

    @Test
    fun closedSquareOutwardGrowsByDistance() {
        val p = square(100f)
        val r = offsetOk(p, Point2D(50f, 150f), 10f)
        assertTrue(r.isClosed)
        assertEquals(4, r.vertices.size)
        assertTrue(r.bulges.all { it == 0f })
        val xs = r.vertices.map { it.x }
        val ys = r.vertices.map { it.y }
        assertEquals(-10f, xs.min(), 1e-2f)
        assertEquals(110f, xs.max(), 1e-2f)
        assertEquals(-10f, ys.min(), 1e-2f)
        assertEquals(110f, ys.max(), 1e-2f)
        // 每边长度应增长 2d = 120
        val edge = hypot(
            (r.vertices[1].x - r.vertices[0].x).toDouble(),
            (r.vertices[1].y - r.vertices[0].y).toDouble()
        ).toFloat()
        assertEquals(120f, edge, 1e-2f)
    }

    @Test
    fun closedSquareInwardShrinks() {
        val p = square(100f)
        val r = offsetOk(p, Point2D(50f, 20f), 10f)
        assertTrue(r.isClosed)
        assertEquals(4, r.vertices.size)
        assertTrue(r.bulges.all { it == 0f })
        val xs = r.vertices.map { it.x }
        val ys = r.vertices.map { it.y }
        assertEquals(10f, xs.min(), 1e-2f)
        assertEquals(90f, xs.max(), 1e-2f)
        assertEquals(10f, ys.min(), 1e-2f)
        assertEquals(90f, ys.max(), 1e-2f)
    }

    @Test
    fun closedInwardCollapseReturnsNull() {
        val small = square(20f)
        assertNull(PolylineOffset.offset(small, Point2D(10f, 5f), 15f))
    }

    @Test
    fun closedConcaveSelfIntersectionIsCleanedOrNull() {
        // U 形凹多边形：窄臂/顶板内缩；d=8 合法，d=12 起相邻臂偏移线互换易产生自交
        val u = poly(
            listOf(
                0f to 0f, 100f to 0f, 100f to 110f, 80f to 110f,
                80f to 30f, 20f to 30f, 20f to 110f, 0f to 110f
            ),
            closed = true
        )
        val valid = PolylineOffset.offset(u, Point2D(50f, 15f), 8f)
        assertNotNull("d=8 的 U 形内缩应成功", valid)
        assertFalse(hasSelfIntersection(valid!!))
        for (d in listOf(10.5f, 12f, 20f)) {
            val r = PolylineOffset.offset(u, Point2D(50f, 15f), d)
            if (r != null) {
                assertTrue(r.isClosed)
                assertTrue("不应返回脏几何（自交）", !hasSelfIntersection(r))
            }
        }
    }

    // ─── 侧别 / 样式 / 失败 ────────────────────────────────

    @Test
    fun tapOnPathDefaultsPlusNormalSide() {
        val p = poly(listOf(0f to 0f, 100f to 0f))
        val r = offsetOk(p, Point2D(50f, 0f), 10f)
        assertEquals(2, r.vertices.size)
        assertPt(r.vertices[0], 0f, 10f)
        assertPt(r.vertices[1], 100f, 10f)
    }

    @Test
    fun preservesAllStyleFields() {
        val p = square(80f)
        val r = offsetOk(p, Point2D(40f, 15f), 6f)
        assertEquals(styleColor, r.color)
        assertEquals(3.5f, r.strokeWidth, 1e-5f)
        assertEquals(9, r.layerId)
        assertEquals(styleLine, r.lineStyle)
        assertEquals(1.75f, r.lineScaleFactor, 1e-5f)
        assertTrue(r.isClosed)
    }

    @Test
    fun rejectsInvalidDistanceTapNonFinite() {
        val p = poly(listOf(0f to 0f, 100f to 0f))
        assertNull(PolylineOffset.offset(p, Point2D(50f, 20f), 0f))
        assertNull(PolylineOffset.offset(p, Point2D(50f, 20f), -10f))
        assertNull(PolylineOffset.offset(p, Point2D(50f, 20f), Float.NaN))
        assertNull(PolylineOffset.offset(p, Point2D(50f, 20f), Float.POSITIVE_INFINITY))
        assertNull(PolylineOffset.offset(p, Point2D(Float.NaN, 20f), 10f))
        assertNull(PolylineOffset.offset(p, Point2D(50f, Float.POSITIVE_INFINITY), 10f))
        val badVertex = poly(listOf(0f to 0f, 100f to 0f, Float.NaN to 10f))
        assertNull(PolylineOffset.offset(badVertex, Point2D(50f, 20f), 10f))
        val badBulge = poly(
            listOf(0f to 0f, 100f to 0f, 100f to 40f),
            bulges = listOf(Float.NaN, 0f, 0f)
        )
        assertNull(PolylineOffset.offset(badBulge, Point2D(50f, 20f), 10f))
    }

    // ─── 自交检查辅助（采样折线严格相交） ─────────────────

    private fun hasSelfIntersection(p: DrawingPrimitive.PolylinePrimitive): Boolean {
        val pts = PolylineMath.outlineSamples(p)
        val n = pts.size
        if (n < 4) return false
        val edgeCount = if (p.isClosed) n else n - 1
        for (i in 0 until edgeCount) {
            val a1 = pts[i]
            val a2 = pts[(i + 1) % n]
            for (j in i + 2 until edgeCount) {
                if (p.isClosed && i == 0 && j == edgeCount - 1) continue
                val b1 = pts[j]
                val b2 = pts[(j + 1) % n]
                if (properCross(a1, a2, b1, b2)) return true
            }
        }
        return false
    }

    private fun orient(a: Point2D, b: Point2D, c: Point2D): Float =
        (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)

    private fun properCross(a1: Point2D, a2: Point2D, b1: Point2D, b2: Point2D): Boolean {
        val eps = 1e-3f
        val o1 = orient(a1, a2, b1)
        val o2 = orient(a1, a2, b2)
        val o3 = orient(b1, b2, a1)
        val o4 = orient(b1, b2, a2)
        val ab = (o1 > eps && o2 < -eps) || (o1 < -eps && o2 > eps)
        val cd = (o3 > eps && o4 < -eps) || (o3 < -eps && o4 > eps)
        return ab && cd
    }
}
