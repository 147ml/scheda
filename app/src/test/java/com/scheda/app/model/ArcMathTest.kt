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
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/**
 * 圆弧纯几何 [ArcMath] 与 ArcPrimitive 几何口径单测。
 *
 * 口径：P(θ)=C+R(rotation)·(rx·cosθ, ry·sinθ)，屏幕 y 向下、θ 增大视觉顺时针；
 * 正圆弧规范 rotation=0；|sweep| ∈ (0, 2π-eps)。
 */
class ArcMathTest {

    private val pi = PI.toFloat()

    private fun arc(
        cx: Float, cy: Float, rx: Float, ry: Float = rx,
        rotation: Float = 0f, start: Float = 0f, sweep: Float = PI.toFloat() / 2f
    ) = ArcSpec(cx, cy, rx, ry, rotation, start, sweep)

    private fun dist(a: Point2D, b: Point2D): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    private fun assertPointNear(expectedX: Float, expectedY: Float, actual: Point2D, tol: Float = 1e-3f) {
        assertEquals("x", expectedX, actual.x, tol)
        assertEquals("y", expectedY, actual.y, tol)
    }

    /** 变换后的点集必须与逐点映射的点集一致（采样最近距离）。 */
    private fun assertPointSetsMatch(
        original: ArcSpec,
        transformed: ArcSpec,
        map: (Point2D) -> Point2D,
        tol: Float = 0.03f
    ) {
        val outPts = ArcMath.samplePolyline(transformed, 220)
        for (k in 0..12) {
            val src = ArcMath.pointAt(original, k / 12f)
            val exp = map(src)
            val minDist = (0 until outPts.size - 1).minOf { i ->
                DrawingPrimitive.distToSegment(exp, outPts[i], outPts[i + 1])
            }
            assertTrue("mapped point ($exp) not on transformed arc, minDist=$minDist", minDist <= tol)
        }
    }

    // ─── bulge 构造 ─────────────────────────────────────

    @Test
    fun arcFromEndsBulge_halfCircleAbove() {
        // A 左→B 右，b=+1：屏幕上方半圆，圆心原点、半径 1
        val a = ArcMath.arcFromEndsBulge(-1f, 0f, 1f, 0f, 1f)!!
        assertEquals(0f, a.centerX, 1e-4f)
        assertEquals(0f, a.centerY, 1e-4f)
        assertEquals(1f, a.rx, 1e-4f)
        assertEquals(1f, a.ry, 1e-4f)
        assertEquals(0f, a.rotation, 1e-4f)
        assertEquals(pi, a.sweepAngle, 1e-4f)
        assertEquals(pi, a.startAngle, 1e-4f)
        assertPointNear(-1f, 0f, ArcMath.startPoint(a))
        assertPointNear(1f, 0f, ArcMath.endPoint(a))
        assertPointNear(0f, -1f, ArcMath.midPoint(a))
        assertEquals(1f, ArcMath.bulgeOfArc(a), 1e-4f)
    }

    @Test
    fun arcFromEndsBulge_quarterAndNegativeAndWide() {
        // 四分之一圆：b=tan(π/8) -> sweep=π/2
        val q = ArcMath.arcFromEndsBulge(0f, 0f, 1f, 0f, tan(PI / 8.0).toFloat())!!
        assertEquals(pi / 2f, q.sweepAngle, 1e-4f)
        assertPointNear(0f, 0f, ArcMath.startPoint(q))
        assertPointNear(1f, 0f, ArcMath.endPoint(q))
        assertTrue(ArcMath.midPoint(q).y < 0f)

        // b<0：另一侧（下半圆）
        val neg = ArcMath.arcFromEndsBulge(-1f, 0f, 1f, 0f, -1f)!!
        assertEquals(-pi, neg.sweepAngle, 1e-4f)
        assertPointNear(0f, 1f, ArcMath.midPoint(neg))
        assertPointNear(-1f, 0f, ArcMath.startPoint(neg))
        assertPointNear(1f, 0f, ArcMath.endPoint(neg))

        // b>1：优弧（包含角 > π），端点与弧中点满足公式
        val wide = ArcMath.arcFromEndsBulge(-1f, 0f, 1f, 0f, 2f)!!
        assertTrue(wide.sweepAngle > pi)
        assertTrue(wide.sweepAngle < 2f * pi)
        val expectedSagitta = 2f
        assertPointNear(0f, -expectedSagitta, ArcMath.midPoint(wide), 2e-3f)
        assertPointNear(-1f, 0f, ArcMath.startPoint(wide), 2e-3f)
        assertPointNear(1f, 0f, ArcMath.endPoint(wide), 2e-3f)
        // c=2, b=2 => R = c·(1+b²)/(4|b|) = 2·5/8 = 1.25
        assertEquals(2f * (1f + 4f) / (4f * 2f), wide.rx, 1e-3f)
    }

    @Test
    fun arcFromEndsBulge_degradesAndClamps() {
        assertNull("zero chord", ArcMath.arcFromEndsBulge(0f, 0f, 0f, 0f, 1f))
        assertNull("too short", ArcMath.arcFromEndsBulge(0f, 0f, 0.0001f, 0f, 1f, minChord = 0.01f))
        assertNull("NaN bulge", ArcMath.arcFromEndsBulge(0f, 0f, 10f, 0f, Float.NaN))
        assertNull("tiny bulge", ArcMath.arcFromEndsBulge(0f, 0f, 10f, 0f, 1e-6f))
        assertNull("non-finite end", ArcMath.arcFromEndsBulge(0f, 0f, Float.POSITIVE_INFINITY, 0f, 1f))
        // 超大 b 钳位，半径/圆心仍有限且仍是合法弧（<2π）
        val huge = ArcMath.arcFromEndsBulge(0f, 0f, 10f, 0f, 1e9f)
        assertNotNull(huge)
        assertTrue(huge!!.rx.isFinite())
        assertTrue(huge.centerX.isFinite() && huge.centerY.isFinite())
        assertTrue(abs(huge.sweepAngle) < 2f * pi - ARC_FULL_TURN_EPS)
    }

    @Test
    fun arcFromEndsMid_usesPerpendicularProjectionOnly() {
        val direct = ArcMath.arcFromEndsBulge(-1f, 0f, 1f, 0f, 1f)!!
        // 中点 (0,-1)；横向偏移不改变法向投影
        val fromMid = ArcMath.arcFromEndsMid(-1f, 0f, 1f, 0f, 0.3f, -1f)!!
        assertEquals(direct.centerX, fromMid.centerX, 1e-3f)
        assertEquals(direct.centerY, fromMid.centerY, 1e-3f)
        assertEquals(direct.rx, fromMid.rx, 1e-3f)
        assertEquals(direct.sweepAngle, fromMid.sweepAngle, 1e-3f)
        assertNull(ArcMath.arcFromEndsMid(-1f, 0f, 1f, 0f, 0f, 0f))
    }

    @Test
    fun bulgeAndSweepRoundTrip() {
        assertEquals(1f, ArcMath.bulgeOf(pi), 1e-5f)
        assertEquals(pi, ArcMath.sweepOf(1f), 1e-5f)
        assertEquals(0.5f, ArcMath.bulgeOf(ArcMath.sweepOf(0.5f)), 1e-5f)
        assertEquals(0.8f, ArcMath.sweepOf(ArcMath.bulgeOf(0.8f)), 1e-5f)
        assertEquals(-0.8f, ArcMath.sweepOf(ArcMath.bulgeOf(-0.8f)), 1e-5f)
        // 负 sweep -> 负 bulge
        assertTrue(ArcMath.bulgeOf(-pi / 2f) < 0f)
    }

    // ─── 中垂线手柄数学 ─────────────────────────────────

    @Test
    fun midHandleSagittaSignAndLateralIgnore() {
        // A(-1,0) B(1,0)，左法向朝屏幕上方：手指 (0,-0.5) => +0.5；横向 x 不影响
        assertEquals(0.5f, ArcMath.midHandleSagitta(-1f, 0f, 1f, 0f, 0f, -0.5f), 1e-5f)
        assertEquals(0.5f, ArcMath.midHandleSagitta(-1f, 0f, 1f, 0f, 0.8f, -0.5f), 1e-5f)
        assertEquals(-0.5f, ArcMath.midHandleSagitta(-1f, 0f, 1f, 0f, 0f, 0.5f), 1e-5f)
        assertTrue(ArcMath.midHandleSagitta(-1f, 0f, 1f, 0f, Float.NaN, 0f).isNaN())
        assertTrue(ArcMath.midHandleSagitta(0f, 0f, 0f, 0f, 1f, 1f).isNaN())
    }

    @Test
    fun midHandleBulgeClampsDeadZoneFlipsAndMaxSweep() {
        // 当前 b=+1（半圆）：|h| < hMin 夹回上方（正侧）
        val bKeep = ArcMath.midHandleBulge(-1f, 0f, 1f, 0f, 0f, 0.1f, currentBulge = 1f, minSagitta = 0.5f)!!
        assertTrue(bKeep > 0f)
        val keptArc = ArcMath.arcFromEndsBulge(-1f, 0f, 1f, 0f, bKeep, minBulge = 0f)!!
        assertTrue(ArcMath.midPoint(keptArc).y < 0f)
        // 越过另一侧死区 h=-0.6 => 翻面
        val bFlip = ArcMath.midHandleBulge(-1f, 0f, 1f, 0f, 0f, 0.6f, currentBulge = 1f, minSagitta = 0.5f)!!
        assertTrue(bFlip < 0f)
        // 上限：maxSweep=300° => |b| ≤ tan(75°)
        val bMaxExpected = tan(Math.toRadians(75.0)).toFloat()
        val bMax = ArcMath.midHandleBulge(-1f, 0f, 1f, 0f, 0f, -1e6f, currentBulge = 1f, maxSweep = ARC_MAX_HANDLE_SWEEP)!!
        assertEquals(bMaxExpected, bMax, 1e-4f)
        val rMax = ArcMath.arcFromEndsBulge(-1f, 0f, 1f, 0f, bMax, minBulge = 0f, maxBulge = bMaxExpected + 1f)!!
        assertTrue(rMax.rx.isFinite())
        assertTrue(abs(rMax.sweepAngle) < ARC_MAX_HANDLE_SWEEP + 1e-3f)
        // 非有限拒绝
        assertNull(ArcMath.midHandleBulge(-1f, 0f, 1f, 0f, Float.NaN, 0f, currentBulge = 1f))
        assertNull(ArcMath.midHandleBulge(-1f, 0f, 1f, 0f, 0f, -1f, currentBulge = Float.NaN))
    }

    @Test
    fun dragArcMidHandleKeepsEndpointsAndDragArcEndpointKeepsBulge() {
        val a = ArcMath.arcFromEndsBulge(-1f, 0f, 1f, 0f, 1f)!!
        val p0 = ArcMath.startPoint(a)
        val p1 = ArcMath.endPoint(a)
        // 拖弧中点：端点固定，sweep 改变
        val dragged = ArcMath.dragArcMidHandle(a, 0f, -0.5f, minSagitta = 0.1f)!!
        assertPointNear(p0.x, p0.y, ArcMath.startPoint(dragged), 1e-3f)
        assertPointNear(p1.x, p1.y, ArcMath.endPoint(dragged), 1e-3f)
        assertTrue(abs(dragged.sweepAngle - pi) > 0.1f)
        assertEquals(0f, dragged.rotation, 1e-5f)
        // 端点手柄：另一端点固定、bulge 保持
        val moved = ArcMath.dragArcEndpoint(a, isStart = false, newX = 2f, newY = 0f)!!
        assertPointNear(-1f, 0f, ArcMath.startPoint(moved), 1e-3f)
        assertPointNear(2f, 0f, ArcMath.endPoint(moved), 1e-3f)
        assertEquals(ArcMath.bulgeOfArc(a), ArcMath.bulgeOfArc(moved), 1e-3f)
        // 过短/非圆拒绝
        assertNull(ArcMath.dragArcEndpoint(a, true, 1f, 0f, minChord = 0.01f))
        val ellipse = arc(0f, 0f, 10f, 6f, 0f, 0f, pi)
        assertNull(ArcMath.dragArcMidHandle(ellipse, 0f, -5f))
        assertNull(ArcMath.dragArcEndpoint(ellipse, true, 1f, 2f))
    }

    // ─── 基础点 / 参数 / 角 ─────────────────────────────

    @Test
    fun pointAtAndParamOf() {
        val a = arc(10f, 20f, 30f, 10f, pi / 6f, 0.2f, 1.2f)
        assertPointNear(ArcMath.pointAtAngle(a, 0.2f).x, ArcMath.pointAtAngle(a, 0.2f).y,
            ArcMath.pointAt(a, 0f), 1e-3f)
        assertPointNear(ArcMath.pointAtAngle(a, 1.4f).x, ArcMath.pointAtAngle(a, 1.4f).y,
            ArcMath.pointAt(a, 1f), 1e-3f)
        // pointAt 在弧内点的参数投影
        for (u in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val p = ArcMath.pointAt(a, u)
            assertEquals(u, ArcMath.paramOf(a, p), 2e-2f)
        }
        // 弧外点 clamp 到较近端点
        val before = ArcMath.pointAtAngle(a, 0.2f - 0.3f)
        assertEquals(0f, ArcMath.paramOf(a, before), 1e-4f)
        val after = ArcMath.pointAtAngle(a, 1.4f + 0.3f)
        assertEquals(1f, ArcMath.paramOf(a, after), 1e-4f)
        // 圆形（rotation=0）跨 0 seam
        val crossing = arc(0f, 0f, 10f, 10f, 0f, 350f * pi / 180f, 30f * pi / 180f)
        assertPointNear(10f, 0f, ArcMath.pointAtAngle(crossing, 2f * pi), 1e-3f)
        assertEquals(0.5f, ArcMath.paramOf(crossing, ArcMath.pointAtAngle(crossing, 5f * pi / 180f)), 0.03f)
        assertTrue(ArcMath.containsAngle(crossing, 0.1f))
        assertFalse(ArcMath.containsAngle(crossing, 60f * pi / 180f))
    }

    @Test
    fun containsAngleNegativeAndFull() {
        val neg = arc(0f, 0f, 10f, 10f, 0f, 100f * pi / 180f, -200f * pi / 180f)
        assertTrue(ArcMath.containsAngle(neg, 0f))
        assertTrue(ArcMath.containsAngle(neg, 50f * pi / 180f))
        assertFalse(ArcMath.containsAngle(neg, 120f * pi / 180f))
        val full = ArcSpec(0f, 0f, 10f, 10f, 0f, 0f, 2f * pi - 0.0005f)
        assertTrue(ArcMath.isFullTurn(full))
        assertTrue(ArcMath.containsAngle(full, 0.123f))
    }

    // ─── bounds / distance / fence ──────────────────────

    @Test
    fun boundsQuarterFullAndRotated() {
        // 0..90° 圆：x∈[0,10], y∈[0,10]（屏幕下）
        val b = ArcMath.bounds(arc(0f, 0f, 10f, 10f, 0f, 0f, pi / 2f))!!
        assertEquals(0f, b[0], 1e-3f); assertEquals(0f, b[1], 1e-3f)
        assertEquals(10f, b[2], 1e-3f); assertEquals(10f, b[3], 1e-3f)
        // 30°..60° 小弧不经过任何轴极值 -> 仅端点包络
        val small = ArcMath.bounds(arc(0f, 0f, 10f, 10f, 0f, pi / 6f, pi / 6f))!!
        assertTrue(small[0] > 4f && small[2] < 9f)
        assertTrue(small[1] > 4f && small[3] < 9f)
        // 270° 大弧经过四个极值方向
        val big = ArcMath.bounds(arc(0f, 0f, 10f, 10f, 0f, 0f, 1.5f * pi))!!
        assertEquals(-10f, big[0], 1e-3f); assertEquals(-10f, big[1], 1e-3f)
        assertEquals(10f, big[2], 1e-3f); assertEquals(10f, big[3], 1e-3f)
        // 旋转椭圆半弧：包含旋转后的轴极值
        val rot = ArcMath.bounds(arc(0f, 0f, 20f, 10f, pi / 4f, 0f, pi))!!
        val hw = kotlin.math.sqrt((20f * 20f * 0.5f + 10f * 10f * 0.5f).toDouble()).toFloat()
        // 0..π 半弧包含 x 负向极值 θ=atan2(-ry sinR, rx cosR)+π
        assertTrue("bounds should cover rotated ellipse -hw: $hw, got ${rot[0]}", rot[0] <= -hw + 0.05f)
        // 整圆脏数据走椭圆公式
        val full = ArcSpec(0f, 0f, 20f, 10f, pi / 4f, 0f, 2f * pi)
        val fb = ArcMath.bounds(full)!!
        assertEquals(-hw, fb[0], 1e-3f)
        assertEquals(hw, fb[2], 1e-3f)
        assertNull(ArcMath.bounds(ArcSpec(0f, 0f, Float.NaN, 10f, 0f, 0f, 1f)))
    }

    @Test
    fun distanceToCircleAndEllipse() {
        val a = arc(0f, 0f, 10f, 10f, 0f, 0f, pi / 2f) // right -> down
        assertEquals(0f, ArcMath.distanceTo(a, Point2D(10f, 0f)), 1e-3f)
        assertEquals(0f, ArcMath.distanceTo(a, Point2D(0f, 10f)), 1e-3f)
        assertEquals(0f, ArcMath.distanceTo(a, Point2D(7.071f, 7.071f)), 1e-2f)
        // 弧内方向点的径向距离
        assertEquals(2f, ArcMath.distanceTo(a, Point2D(8.485f, 8.485f)), 1e-2f)
        // 弧外（左上方）取端点较近：(-5,0) 到 start (10,0)=15，到 end (0,10)=11.18
        assertEquals(hypot(5.0, 10.0).toFloat(), ArcMath.distanceTo(a, Point2D(-5f, 0f)), 1e-2f)
        // 圆心到弧上任意点都是 r
        assertEquals(10f, ArcMath.distanceTo(a, Point2D(0f, 0f)), 1e-3f)
        // 椭圆弧：采样点在弧上距离≈0
        val e = arc(0f, 0f, 20f, 10f, pi / 6f, 0.3f, 2.0f)
        val on = ArcMath.pointAt(e, 0.4f)
        assertEquals(0f, ArcMath.distanceTo(e, on), 1e-2f)
        val outside = ArcMath.pointAt(e, 0.4f)
        val far = Point2D(outside.x + 5f, outside.y)
        assertTrue(ArcMath.distanceTo(e, far) <= 5.2f)
        assertEquals(Float.MAX_VALUE, ArcMath.distanceTo(ArcSpec(0f, 0f, 0f, 0f, 0f, 0f, 1f), Point2D(0f, 0f)))
    }

    @Test
    fun fencePolylineSamplesTightly() {
        val a = arc(0f, 0f, 10f, 10f, 0f, 0f, pi)
        val pts = ArcMath.fencePolyline(a)
        // ceil(π/(π/16)) = 16 段 => 17 点
        assertEquals(17, pts.size)
        assertPointNear(10f, 0f, pts.first())
        assertPointNear(-10f, 0f, pts.last())
        assertEquals(32 + 1, ArcMath.fencePolyline(ArcSpec(0f, 0f, 10f, 10f, 0f, 0f, 2f * pi)).size)
        assertTrue(ArcMath.fencePolyline(ArcSpec(0f, 0f, 0f, 0f, 0f, 0f, 1f)).isEmpty())
    }

    // ─── 规范化 / 分拆 / 偏移 ────────────────────────────

    @Test
    fun canonicalizeFoldsCircularRotationOnly() {
        val circle = ArcSpec(0f, 0f, 10f, 10f, rotation = 0.5f, startAngle = 0.2f, sweepAngle = 1f)
        val c = ArcMath.canonicalize(circle)
        assertEquals(0f, c.rotation, 0f)
        assertEquals(0.7f, c.startAngle, 1e-6f)
        assertEquals(1f, c.sweepAngle, 0f)
        val ell = ArcSpec(0f, 0f, 20f, 10f, rotation = 0.5f, startAngle = -0.2f, sweepAngle = 1f)
        val e = ArcMath.canonicalize(ell)
        assertEquals(0.5f, e.rotation, 0f)
        assertEquals(ArcMath.normalizedAngle(-0.2f), e.startAngle, 0f)
    }

    @Test
    fun splitAtConservesSweepAndJoins() {
        val a = arc(5f, -3f, 20f, 8f, 0.3f, 0.4f, 2.0f)
        val theta = 1.1f
        val (first, second) = ArcMath.splitAt(a, theta)!!
        assertEquals(a.sweepAngle, first.sweepAngle + second.sweepAngle, 1e-4f)
        assertPointNear(ArcMath.pointAtAngle(a, theta).x, ArcMath.pointAtAngle(a, theta).y,
            ArcMath.endPoint(first), 1e-3f)
        assertPointNear(ArcMath.startPoint(second).x, ArcMath.startPoint(second).y,
            ArcMath.endPoint(first), 1e-3f)
        assertPointNear(ArcMath.startPoint(a).x, ArcMath.startPoint(a).y, ArcMath.startPoint(first), 1e-3f)
        assertPointNear(ArcMath.endPoint(a).x, ArcMath.endPoint(a).y, ArcMath.endPoint(second), 1e-3f)
        // 负 sweep 对称
        val neg = arc(0f, 0f, 10f, 10f, 0f, 2.0f, -1.5f)
        val splitNeg = ArcMath.splitAt(neg, 1.2f)!!
        assertEquals(neg.sweepAngle, splitNeg.first.sweepAngle + splitNeg.second.sweepAngle, 1e-4f)
        // 参数拆
        val sp = ArcMath.splitAtParam(a, 0.5f)!!
        assertPointNear(ArcMath.midPoint(a).x, ArcMath.midPoint(a).y, ArcMath.startPoint(sp.second), 1e-3f)
        // 端点/弧外/过短 -> null
        assertNull(ArcMath.splitAt(a, 0.4f))
        assertNull(ArcMath.splitAt(a, 0.4f + 1e-6f))
        assertNull(ArcMath.splitAt(a, 5.0f))
    }

    @Test
    fun offsetConcentricCircleOnly() {
        val a = arc(1f, 2f, 10f, 10f, 0f, 0.5f, 1f)
        val out = ArcMath.offsetConcentric(a, 3f)!!
        assertEquals(13f, out.rx, 1e-4f)
        assertEquals(0.5f, out.startAngle, 1e-6f)
        assertEquals(1f, out.sweepAngle, 1e-6f)
        val inner = ArcMath.offsetConcentric(a, -10f)
        assertNull(inner)
        assertNull(ArcMath.offsetConcentric(arc(0f, 0f, 20f, 10f), 1f))
    }

    // ─── 变换 / 镜像 ────────────────────────────────────

    @Test
    fun transformAffinePointSetsMatch() {
        val arcs = listOf(
            arc(10f, 20f, 30f, 30f, 0f, 0.3f, 2.2f),
            arc(10f, 20f, 30f, 12f, 0.4f, 0.3f, 2.2f),
            arc(-5f, 7f, 12f, 30f, -0.7f, 2.0f, -1.4f)
        )
        for (a in arcs) {
            // 平移
            val translated = ArcMath.transformAffine(a, 1f, 0f, 0f, 1f, 5f, -7f)!!
            assertPointSetsMatch(a, translated, { Point2D(it.x + 5f, it.y - 7f) })
            // 均匀缩放 2 + 旋转 0.6
            val cr = cos(0.6).toFloat(); val sr = sin(0.6).toFloat()
            val sim = ArcMath.transformAffine(a, 2f * cr, -2f * sr, 2f * sr, 2f * cr, 3f, 4f)!!
            assertPointSetsMatch(a, sim, {
                Point2D(2 * (it.x * cr - it.y * sr) + 3f, 2 * (it.x * sr + it.y * cr) + 4f)
            })
            // 水平镜像（det<0）
            val fx = ArcMath.transformAffine(a, 1f, 0f, 0f, -1f, 0f, 0f)!!
            assertPointSetsMatch(a, fx, { Point2D(it.x, -it.y) })
            // 竖直镜像（det<0，带旋转组合）
            val axisMirror = ArcMath.transformAffine(a, -1f, 0f, 0f, 1f, 0f, 0f)!!
            assertPointSetsMatch(a, axisMirror, { Point2D(-it.x, it.y) })
            // 非等比轴缩放
            val nonUniform = ArcMath.transformAffine(a, 2f, 0f, 0f, 0.5f, 1f, 2f)!!
            assertPointSetsMatch(a, nonUniform, { Point2D(2 * it.x + 1f, 0.5f * it.y + 2f) })
            // 一般仿射（非等比缩放 + 旋转 + 镜像组合）：极分解精确表达
            val m = floatArrayOf(1.7f, -0.4f, 0.9f, 0.6f) // det = 1.7*0.6 - (-0.4*0.9) = 1.38 > 0
            val gen = ArcMath.transformAffine(a, m[0], m[1], m[2], m[3], 4f, -1f)!!
            assertPointSetsMatch(a, gen, {
                Point2D(m[0] * it.x + m[1] * it.y + 4f, m[2] * it.x + m[3] * it.y - 1f)
            }, 0.08f)
            val mr = floatArrayOf(1.3f, 0.5f, 0.7f, -0.9f) // det < 0
            val genRev = ArcMath.transformAffine(a, mr[0], mr[1], mr[2], mr[3], -2f, 3f)!!
            assertPointSetsMatch(a, genRev, {
                Point2D(mr[0] * it.x + mr[1] * it.y - 2f, mr[2] * it.x + mr[3] * it.y + 3f)
            }, 0.08f)
        }
    }

    @Test
    fun mirrorHelperMatchesReflection() {
        val a = arc(10f, 20f, 30f, 12f, 0.4f, 0.3f, 2.2f)
        // flipY=false：绕 x=cx 竖直线镜像
        val mx = ArcMath.mirror(a, 5f, 0f, flipY = false)!!
        assertPointSetsMatch(a, mx, { Point2D(10f - it.x, it.y) })
        // flipY=true：绕 y=cy 水平线镜像
        val my = ArcMath.mirror(a, 0f, 7f, flipY = true)!!
        assertPointSetsMatch(a, my, { Point2D(it.x, 14f - it.y) })
    }

    @Test
    fun applyPendingTransformCases() {
        // 平移
        val a = arc(10f, 20f, 8f, 4f, 0.3f, 0.2f, 1.5f)
        val shifted = ArcMath.applyPendingTransform(a, PendingEdit(offsetX = 3f, offsetY = -4f))!!
        assertEquals(13f, shifted.centerX, 1e-4f)
        assertEquals(16f, shifted.centerY, 1e-4f)
        assertEquals(a.startAngle, shifted.startAngle, 1e-6f)
        // 绕 pivot (1,2) 旋转 90°
        val pe = PendingEdit(rotation = pi / 2f, pivotX = 1f, pivotY = 2f)
        val rot = ArcMath.applyPendingTransform(a, pe)!!
        assertPointSetsMatch(a, rot, {
            val dx = it.x - 1f; val dy = it.y - 2f
            Point2D(1f - dy, 2f + dx)
        })
        // 均匀缩放 2（pivot 原点）-> 半径×2、sweep 不变
        val scaled = ArcMath.applyPendingTransform(a, PendingEdit(scaleX = 2f, scaleY = 2f, pivotX = 0f, pivotY = 0f))!!
        assertEquals(16f, scaled.rx, 1e-3f)
        assertEquals(8f, scaled.ry, 1e-3f)
        assertEquals(a.sweepAngle, scaled.sweepAngle, 1e-5f)
        // 正圆弧非等比缩放 -> 轴对齐椭圆弧，rotation=pe.rotation、局部 start 不变
        val circ = arc(0f, 0f, 10f, 10f, 0f, 0.2f, 1.0f)
        val nonUni = ArcMath.applyPendingTransform(
            circ,
            PendingEdit(rotation = 0.5f, scaleX = 2f, scaleY = 0.5f, pivotX = 0f, pivotY = 0f)
        )!!
        assertEquals(20f, nonUni.rx, 1e-3f)
        assertEquals(5f, nonUni.ry, 1e-3f)
        assertEquals(0.5f, nonUni.rotation, 1e-5f)
        assertEquals(0.2f, nonUni.startAngle, 1e-5f)
        assertEquals(1.0f, nonUni.sweepAngle, 1e-5f)
        // 已旋转椭圆弧 + 非等比缩放：点集与 PendingEdit 逐点映射一致
        val pe2 = PendingEdit(rotation = 0.7f, scaleX = 1.6f, scaleY = 0.4f, pivotX = 2f, pivotY = -3f, offsetX = 5f, offsetY = 6f)
        val tor = ArcMath.applyPendingTransform(a, pe2)!!
        val c7 = cos(0.7).toFloat(); val s7 = sin(0.7).toFloat()
        assertPointSetsMatch(a, tor, {
            val lx = (it.x - 2f) * 1.6f; val ly = (it.y + 3f) * 0.4f
            Point2D(lx * c7 - ly * s7 + 2f + 5f, lx * s7 + ly * c7 - 3f + 6f)
        }, 0.08f)
        // 负等比缩放 = 旋转 π
        val negScale = ArcMath.applyPendingTransform(circ, PendingEdit(scaleX = -1f, scaleY = -1f))!!
        assertPointSetsMatch(circ, negScale, { Point2D(-it.x, -it.y) })
        // 恒等变换返回同一对象值
        val id = ArcMath.applyPendingTransform(a, PendingEdit())!!
        assertEquals(a, id)
    }

    @Test
    fun arcPrimitiveAbstractMethodsAndGeometry() {
        val p = DrawingPrimitive.ArcPrimitive(
            centerX = 0f, centerY = 0f, rx = 10f, ry = 10f, rotation = 0f,
            startAngle = 0f, sweepAngle = pi / 2f,
            color = Color.Black, strokeWidth = 3f, layerId = 2,
            lineStyle = LineStyle(LineType.DASHED, 12f, 8f), lineScaleFactor = 1.5f
        )
        assertEquals("圆弧", p.typeName)
        assertEquals(0f, p.intrinsicRotation, 0f)
        assertEquals(1, p.dxfEntityCount())
        assertEquals(1, p.dxfHandleCount())
        val b = p.computeBounds(null)!!
        assertEquals(0f, b[0], 1e-3f)
        assertEquals(10f, b[2], 1e-3f)
        assertTrue(p.fenceHitsGeometry(Bounds(9f, -1f, 11f, 1f)))
        assertFalse(p.fenceHitsGeometry(Bounds(-1f, -1f, 1f, 1f)))
        assertFalse(p.fenceHitsGeometry(Bounds(20f, 20f, 30f, 30f)))
        assertEquals(0f, p.distanceTo(Point2D(10f, 0f)), 1e-3f)
        // shift / deepCopy / with*
        val sh = p.shiftPrimitive(5f, 6f) as DrawingPrimitive.ArcPrimitive
        assertEquals(5f, sh.centerX, 0f); assertEquals(6f, sh.centerY, 0f)
        assertEquals(p, p.deepCopy())
        assertEquals(Color.Red, p.withColor(Color.Red).color)
        assertEquals(4, p.withLayerId(4).layerId)
        assertEquals(2f, p.withLineScaleFactor(2f).lineScaleFactor)
        // mirrorPrimitive 点集 = 原弧镜像点集
        val mirrored = p.mirrorPrimitive(2f, 0f, flipY = false) as DrawingPrimitive.ArcPrimitive
        assertPointSetsMatch(p.toArcSpec(), mirrored.toArcSpec(), { Point2D(4f - it.x, it.y) })
        // applyTransform 点集正确
        val pe = PendingEdit(offsetX = 1f, offsetY = 2f, rotation = 0.3f, scaleX = 1f, scaleY = 1f,
            pivotX = 0f, pivotY = 0f)
        val transformed = p.applyTransform(pe) as DrawingPrimitive.ArcPrimitive
        val cr = cos(0.3).toFloat(); val sr = sin(0.3).toFloat()
        assertPointSetsMatch(p.toArcSpec(), transformed.toArcSpec(), {
            Point2D(it.x * cr - it.y * sr + 1f, it.x * sr + it.y * cr + 2f)
        })
    }

    // ─── DXF 互转 ───────────────────────────────────────

    @Test
    fun toDxfArcAngleRulesAndRoundTripGeometry() {
        // app start 0, sweep +90°, center (10,20)：DXF start=270°, end=0°, center y=-20
        val a = arc(10f, 20f, 5f, 5f, 0f, 0f, pi / 2f)
        val d = ArcMath.toDxfArc(a)!!
        assertEquals(10f, d.centerX, 1e-4f)
        assertEquals(-20f, d.centerY, 1e-4f)
        assertEquals(5f, d.radius, 1e-4f)
        assertEquals(270f, d.startAngleDeg, 1e-2f)
        assertEquals(0f, d.endAngleDeg, 1e-2f)
        // 负扫角：app start 0, sweep -90° -> DXF start 0, end 90
        val neg = ArcMath.toDxfArc(arc(0f, 0f, 5f, 5f, 0f, 0f, -pi / 2f))!!
        assertEquals(0f, neg.startAngleDeg, 1e-2f)
        assertEquals(90f, neg.endAngleDeg, 1e-2f)
        // 跨 0°：app start 350°, sweep 30° -> DXF start 340°, end 10°
        val cross = ArcMath.toDxfArc(arc(0f, 0f, 5f, 5f, 0f, 350f * pi / 180f, 30f * pi / 180f))!!
        assertEquals(340f, cross.startAngleDeg, 1e-2f)
        assertEquals(10f, cross.endAngleDeg, 1e-2f)

        // 往返点集一致
        for (orig in listOf(
            arc(10f, 20f, 5f, 5f, 0f, 0f, pi / 2f),
            arc(-3f, 4f, 8f, 8f, 0f, 350f * pi / 180f, 30f * pi / 180f),
            arc(0f, 0f, 6f, 6f, 0f, 2f, -1.2f)
        )) {
            val dxf = ArcMath.toDxfArc(orig)!!
            val back = ArcMath.fromDxfArc(dxf.centerX, dxf.centerY, dxf.radius, dxf.startAngleDeg, dxf.endAngleDeg)!!
            assertPointSetsMatch(orig, back, { it })
        }
        // 整圆不可表示 -> null
        assertNull(ArcMath.fromDxfArc(0f, 0f, 5f, 0f, 360f))
        assertNull(ArcMath.fromDxfArc(0f, 0f, 5f, 0f, 0f))
        assertNull(ArcMath.fromDxfArc(0f, 0f, 0f, 0f, 90f))
        assertNull(ArcMath.toDxfArc(ArcSpec(0f, 0f, 5f, 5f, 0f, 0f, 2f * pi - 0.0002f)))
        assertNull(ArcMath.toDxfArc(arc(0f, 0f, 10f, 5f)))
    }

    @Test
    fun ellipseDxfConversionPointSetMatches() {
        fun dxfPoint(d: DxfEllipseData, t: Float): Point2D {
            // DXF 椭圆参数方程：P = C + major·cos t + rot90CCW(major)·ratio·sin t（DXF y 向上）
            val cr = cos(t.toDouble()); val sr = sin(t.toDouble())
            val rot90x = -d.majorY.toDouble(); val rot90y = d.majorX.toDouble()
            val x = d.centerX + d.majorX * cr + rot90x * d.ratio * sr
            val y = d.centerY + d.majorY * cr + rot90y * d.ratio * sr
            return Point2D(x.toFloat(), (-y).toFloat()) // app y 向下
        }
        val cases = listOf(
            arc(2f, -3f, 20f, 8f, 0f, 0.4f, 1.8f),
            arc(2f, -3f, 20f, 8f, 0.6f, 0.4f, 1.8f),
            arc(2f, -3f, 20f, 8f, -0.5f, 2.0f, -1.1f),
            arc(0f, 0f, 8f, 20f, 0.3f, 0.2f, 1.4f), // rx<ry：换长轴
            arc(0f, 0f, 8f, 20f, 0.3f, 0.2f, -1.4f)
        )
        for (orig in cases) {
            val d = ArcMath.toDxfEllipse(orig)!!
            assertTrue(d.majorX.isFinite() && d.majorY.isFinite())
            assertTrue(d.ratio > 0f && d.ratio <= 1f)
            // 导出参数区间（startParam 归一 + |sweep|）点集 = app 弧点集
            val delta = abs(orig.sweepAngle)
            val ptsDxf = (0..40).map { k -> dxfPoint(d, d.startParam + delta * k / 40f) }
            for (k in 0..10) {
                val src = ArcMath.pointAt(orig, k / 10f)
                assertTrue(ptsDxf.minOf { dist(src, it) } <= 0.08f)
            }
            // 往返
            val back = ArcMath.fromDxfEllipse(d.centerX, d.centerY, d.majorX, d.majorY, d.ratio, d.startParam, d.endParam)!!
            assertPointSetsMatch(orig, back, { it }, 0.08f)
        }
        // 整圈 -> null；无效 guard
        assertNull(ArcMath.fromDxfEllipse(0f, 0f, 10f, 0f, 1f, 0f, 2f * pi))
        assertNull(ArcMath.fromDxfEllipse(0f, 0f, 10f, 0f, 1f, 0f, 0f))
        assertNull(ArcMath.fromDxfEllipse(0f, 0f, 10f, 0f, 0f, 0f, 1f))
        assertNull(ArcMath.fromDxfEllipse(0f, 0f, 0f, 0f, 0.5f, 0f, 1f))
        // 完整椭圆脏数据导出为 0..2π
        val full = ArcMath.toDxfEllipse(ArcSpec(1f, 2f, 10f, 5f, 0.4f, 0f, 2f * pi))!!
        assertEquals(0f, full.startParam, 1e-5f)
        assertEquals(2f * pi, full.endParam, 1e-4f)
    }
}
