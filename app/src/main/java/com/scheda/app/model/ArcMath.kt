package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 圆弧图元的纯几何核心（无 Android / Compose 依赖，可纯 JVM 单测）。
 *
 * 全仓唯一参数口径（与 [DrawingPrimitive.CirclePrimitive] 一致，单测锁死）：
 *
 *     P(θ) = C + R(rotation) · (rx·cosθ, ry·sinθ)
 *     θ ∈ [startAngle, startAngle + sweepAngle]（按 sweepAngle 符号方向）
 *
 * 屏幕坐标 y 向下：θ=0 在 +x（右），θ 增大视觉上顺时针；正 sweep 屏幕顺时针、
 * 负 sweep 屏幕逆时针。`rotation` 是椭圆轴旋转（弧度），正圆弧规范 `rotation = 0`
 * 并把方位并入 `startAngle`。`sweepAngle` 保留有符号连续值、不取模；
 * 不变量 `0 < |sweepAngle| < 2π - [ARC_FULL_TURN_EPS]`（整圆由 CirclePrimitive 承担）。
 */
const val ARC_FULL_TURN_EPS = 1e-3f
const val ARC_MIN_SWEEP = 1e-4f
/** 渲染/命中时的最小半轴（与 Circle 双轴 < 0.5 不画一致）。 */
const val ARC_MIN_RADIUS = 0.5f
/** 弧中点手柄默认包含角上限（300°）。 */
const val ARC_MAX_HANDLE_SWEEP = 5.2359877f

internal const val ARC_TWO_PI = 6.2831855f
internal const val ARC_PI = 3.1415927f

private const val TWO_PI_D = 2.0 * PI
private const val PI_D = PI
private const val ANGLE_EPS = 1e-4f
private const val CIRCULAR_REL_EPS = 1e-4f
private const val HANDLE_DEFAULT_MAX_BULGE = 399f

/** 圆弧几何参数（与 ArcPrimitive 字段一一对应，不含样式）。 */
data class ArcSpec(
    val centerX: Float,
    val centerY: Float,
    val rx: Float,
    val ry: Float,
    val rotation: Float = 0f,
    val startAngle: Float = 0f,
    val sweepAngle: Float = 0f
)

/** DXF ARC 参数（DXF 世界坐标 y 向上；角度单位：度，[0,360)）。 */
data class DxfArcData(
    val centerX: Float,
    val centerY: Float,
    val radius: Float,
    val startAngleDeg: Float,
    val endAngleDeg: Float
)

/** DXF ELLIPSE 参数（DXF 世界坐标 y 向上；major 为长轴向量，41/42 为弧度参数）。 */
data class DxfEllipseData(
    val centerX: Float,
    val centerY: Float,
    val majorX: Float,
    val majorY: Float,
    val ratio: Float,
    val startParam: Float,
    val endParam: Float
)

object ArcMath {

    // ─── 基础角度 / 校验 ───────────────────────────────────

    /** 归一化到 [0, 2π)；非有限值原样返回。 */
    fun normalizedAngle(angle: Float): Float {
        if (!angle.isFinite()) return angle
        if (angle >= 0f && angle < ARC_TWO_PI) return angle
        var r = normalizeDouble(angle.toDouble())
        val f = r.toFloat()
        return if (f >= ARC_TWO_PI) 0f else f
    }

    /** 把任意角度差归一化为正向循环差 [0, 2π)。 */
    fun wrapPositive(delta: Float): Float = normalizedAngle(delta)

    private fun normalizeDouble(angle: Double): Double {
        var r = angle % TWO_PI_D
        if (r < 0.0) r += TWO_PI_D
        if (r >= TWO_PI_D) r -= TWO_PI_D
        return r
    }

    private fun wrapPositiveD(delta: Double): Double = normalizeDouble(delta)

    /** 圆/椭圆判定（正圆弧阈值：|rx-ry| ≤ 1e-4·max(1,rx,ry)）。 */
    fun isCircular(rx: Float, ry: Float): Boolean {
        val ax = abs(rx); val ay = abs(ry)
        return abs(ax - ay) <= CIRCULAR_REL_EPS * max(1f, max(ax, ay))
    }

    /** 导出 DXF 时正圆弧判定阈值（与 Python / Circle 导出 `abs(rx-ry)<0.001` 一致）。 */
    fun isCircularForDxf(rx: Float, ry: Float): Boolean =
        abs(abs(rx) - abs(ry)) < 0.001f

    fun isFullTurn(arc: ArcSpec): Boolean =
        abs(arc.sweepAngle) >= ARC_TWO_PI - ARC_FULL_TURN_EPS

    fun isFiniteArc(arc: ArcSpec): Boolean =
        arc.centerX.isFinite() && arc.centerY.isFinite() &&
            arc.rx.isFinite() && arc.ry.isFinite() &&
            arc.rotation.isFinite() && arc.startAngle.isFinite() && arc.sweepAngle.isFinite()

    /** 可绘制/可命中：有限、两轴 ≥ 0.5、扫角 ≥ 1e-4。 */
    fun isRenderable(arc: ArcSpec): Boolean =
        isFiniteArc(arc) &&
            abs(arc.rx) >= ARC_MIN_RADIUS && abs(arc.ry) >= ARC_MIN_RADIUS &&
            abs(arc.sweepAngle) >= ARC_MIN_SWEEP

    /** 角度是否落在扫角区间内（绕圈安全，端点含容差）。 */
    fun containsAngle(arc: ArcSpec, theta: Float, tolerance: Float = ANGLE_EPS): Boolean {
        if (!theta.isFinite() || !arc.sweepAngle.isFinite()) return false
        val sweep = arc.sweepAngle
        if (abs(sweep) < ARC_MIN_SWEEP) return false
        if (abs(sweep) >= ARC_TWO_PI - ARC_FULL_TURN_EPS) return true
        return inSweepD(theta.toDouble(), arc.startAngle.toDouble(), sweep.toDouble(), tolerance.toDouble())
    }

    private fun inSweepD(theta: Double, start: Double, sweep: Double, tol: Double): Boolean {
        if (abs(sweep) >= TWO_PI_D - ARC_FULL_TURN_EPS) return true
        if (sweep > 0.0) {
            val rel = wrapPositiveD(theta - start)
            return rel <= sweep + tol || rel >= TWO_PI_D - tol
        }
        if (sweep < 0.0) {
            val rel = wrapPositiveD(start - theta)
            return rel <= -sweep + tol || rel >= TWO_PI_D - tol
        }
        return false
    }

    private fun shortestAngleD(delta: Double): Double {
        var d = delta % TWO_PI_D
        if (d > PI_D) d -= TWO_PI_D
        if (d <= -PI_D) d += TWO_PI_D
        return d
    }

    // ─── bulge ↔ sweep ───────────────────────────────────

    /** 带符号 bulge = tan(包含角/4)；b=1 半圆（π）。 */
    fun bulgeOf(sweep: Float): Float = tan(sweep.toDouble() / 4.0).toFloat()

    /** 带符号包含角 Δ = 4·atan(b)，范围 (-2π, 2π)。 */
    fun sweepOf(bulge: Float): Float = (4.0 * atan(bulge.toDouble())).toFloat()

    fun bulgeOfArc(arc: ArcSpec): Float = bulgeOf(arc.sweepAngle)

    // ─── 构造 ─────────────────────────────────────────────

    fun arcFromCenterRadiusStartSweep(
        centerX: Float,
        centerY: Float,
        radius: Float,
        startAngle: Float = 0f,
        sweepAngle: Float
    ): ArcSpec? = arcFromCenterRadiusStartSweep(
        centerX, centerY, radius, radius, 0f, startAngle, sweepAngle
    )

    fun arcFromCenterRadiusStartSweep(
        centerX: Float,
        centerY: Float,
        rx: Float,
        ry: Float,
        rotation: Float,
        startAngle: Float,
        sweepAngle: Float
    ): ArcSpec? {
        if (!centerX.isFinite() || !centerY.isFinite() || !rx.isFinite() || !ry.isFinite() ||
            !rotation.isFinite() || !startAngle.isFinite() || !sweepAngle.isFinite()
        ) return null
        val ax = abs(rx); val ay = abs(ry)
        if (ax <= 0f || ay <= 0f) return null
        val sw = abs(sweepAngle)
        if (sw < ARC_MIN_SWEEP || sw >= ARC_TWO_PI - ARC_FULL_TURN_EPS) return null
        return canonicalize(ArcSpec(centerX, centerY, ax, ay, rotation, normalizedAngle(startAngle), sweepAngle))
    }

    /**
     * 由两端点 A/B + 带符号 bulge 构造正圆弧（bulge 视图，仅用于创建与手柄）。
     *
     * 约定屏幕 y 向下：A 左→B 右时 b=+1 为屏幕上方半圆；b>0 弧向 A→B 视觉左侧凸，
     * b<0 另一侧/反向；|b|<1 劣弧，|b|>1 优弧。`c < minChord`、非有限或 |b| < minBulge → null；
     * |b| > maxBulge 钳到 ±maxBulge（避免退化整圆）。结果为正圆弧（rotation=0）。
     */
    fun arcFromEndsBulge(
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        bulge: Float,
        minChord: Float = 1e-3f,
        minBulge: Float = 1e-4f,
        maxBulge: Float = HANDLE_DEFAULT_MAX_BULGE
    ): ArcSpec? {
        if (!ax.isFinite() || !ay.isFinite() || !bx.isFinite() || !by.isFinite() ||
            !bulge.isFinite() || !minChord.isFinite() || !minBulge.isFinite() || !maxBulge.isFinite()
        ) return null
        if (minBulge < 0f || maxBulge <= 0f) return null
        val c = hypot((bx - ax).toDouble(), (by - ay).toDouble())
        if (!c.isFinite() || c < minChord) return null
        val ab = abs(bulge)
        if (ab < minBulge) return null
        val clamped = if (ab > maxBulge) (if (bulge < 0f) -maxBulge else maxBulge) else bulge
        val b = clamped.toDouble()
        val bAbs = abs(b)
        if (bAbs < 1e-12) return null
        val ux = (bx - ax).toDouble() / c
        val uy = (by - ay).toDouble() / c
        // A→B 视觉左侧法向（屏幕 y 向下）
        val nx = uy
        val ny = -ux
        val mx = (ax + bx).toDouble() / 2.0
        val my = (ay + by).toDouble() / 2.0
        val r = c * (1.0 + b * b) / (4.0 * bAbs)
        val off = c * (1.0 - b * b) / (4.0 * b)
        val cx = mx - nx * off
        val cy = my - ny * off
        val start = atan2(ay - cy, ax - cx)
        val sweep = 4.0 * atan(b)
        if (!r.isFinite() || !cx.isFinite() || !cy.isFinite() || !start.isFinite() || !sweep.isFinite()) return null
        if (abs(sweep) >= TWO_PI_D - ARC_FULL_TURN_EPS) return null
        return canonicalize(
            ArcSpec(
                centerX = cx.toFloat(), centerY = cy.toFloat(),
                rx = r.toFloat(), ry = r.toFloat(), rotation = 0f,
                startAngle = normalizedAngle(start.toFloat()), sweepAngle = sweep.toFloat()
            )
        )
    }

    /** 由两端点 + 弧上一点（只取到弦中垂线方向的垂足投影）构造正圆弧。 */
    fun arcFromEndsMid(
        ax: Float, ay: Float, bx: Float, by: Float, midX: Float, midY: Float,
        minChord: Float = 1e-3f, minBulge: Float = 1e-4f,
        maxBulge: Float = HANDLE_DEFAULT_MAX_BULGE
    ): ArcSpec? {
        if (!ax.isFinite() || !ay.isFinite() || !bx.isFinite() || !by.isFinite() ||
            !midX.isFinite() || !midY.isFinite()
        ) return null
        val c = hypot((bx - ax).toDouble(), (by - ay).toDouble())
        if (!c.isFinite() || c < minChord) return null
        val ux = (bx - ax).toDouble() / c
        val uy = (by - ay).toDouble() / c
        val nx = uy
        val ny = -ux
        val mx = (ax + bx).toDouble() / 2.0
        val my = (ay + by).toDouble() / 2.0
        val h = (midX - mx) * nx + (midY - my) * ny
        val b = 2.0 * h / c
        if (!b.isFinite() || abs(b) < minBulge) return null
        return arcFromEndsBulge(ax, ay, bx, by, b.toFloat(), minChord, minBulge, maxBulge)
    }

    // ─── 点 / 参数 / 长度 ──────────────────────────────────

    fun pointAtAngle(arc: ArcSpec, theta: Float): Point2D {
        val rx = abs(arc.rx).toDouble()
        val ry = abs(arc.ry).toDouble()
        val cr = cos(arc.rotation.toDouble())
        val sr = sin(arc.rotation.toDouble())
        val ct = cos(theta.toDouble())
        val st = sin(theta.toDouble())
        val lx = rx * ct
        val ly = ry * st
        return Point2D(
            (arc.centerX + lx * cr - ly * sr).toFloat(),
            (arc.centerY + lx * sr + ly * cr).toFloat()
        )
    }

    /** 归一化参数 u ∈ [0,1]（按扫角方向，u=0 起点、u=1 终点）。 */
    fun pointAt(arc: ArcSpec, u: Float): Point2D =
        pointAtAngle(arc, arc.startAngle + arc.sweepAngle * u)

    fun startPoint(arc: ArcSpec): Point2D = pointAtAngle(arc, arc.startAngle)

    fun endPoint(arc: ArcSpec): Point2D = pointAtAngle(arc, arc.startAngle + arc.sweepAngle)

    fun midPoint(arc: ArcSpec): Point2D = pointAt(arc, 0.5f)

    /**
     * 点到弧的参数投影（clamp 到 [0,1]）：弧内取参数角映射的 u；弧外取角距离更近的端点。
     * 椭圆弧使用参数角近似，足够点选/吸附精度。
     */
    fun paramOf(arc: ArcSpec, point: Point2D): Float {
        val rx = abs(arc.rx).toDouble()
        val ry = abs(arc.ry).toDouble()
        if (!point.x.isFinite() || !point.y.isFinite() || rx <= 0.0 || ry <= 0.0 ||
            !arc.sweepAngle.isFinite()
        ) return 0f
        val sweep = arc.sweepAngle.toDouble()
        if (abs(sweep) < ARC_MIN_SWEEP) return 0f
        val dx = (point.x - arc.centerX).toDouble()
        val dy = (point.y - arc.centerY).toDouble()
        val cr = cos(arc.rotation.toDouble())
        val sr = sin(arc.rotation.toDouble())
        val lx = dx * cr + dy * sr
        val ly = -dx * sr + dy * cr
        val theta = atan2(ly / ry, lx / rx)
        val start = arc.startAngle.toDouble()
        val inArc = inSweepD(theta, start, sweep, 1e-6)
        if (inArc) {
            val rel = if (sweep > 0.0) wrapPositiveD(theta - start) else wrapPositiveD(start - theta)
            // 角度恰在 start 一侧因浮点误差绕回 2π 时，应映射到 u=0 而不是 clamp 到终点。
            if (rel >= TWO_PI_D - ANGLE_EPS && rel > abs(sweep)) return 0f
            return (rel / abs(sweep)).toFloat().coerceIn(0f, 1f)
        }
        val dStart = abs(shortestAngleD(theta - start))
        val dEnd = abs(shortestAngleD(theta - (start + sweep)))
        return if (dStart <= dEnd) 0f else 1f
    }

    /** 弧上离 point 最近的点（按参数角投影 clamp；椭圆为参数近似）。 */
    fun closestPoint(arc: ArcSpec, point: Point2D): Point2D = pointAt(arc, paramOf(arc, point))

    /** 按扫角均匀采样（含首尾）。 */
    fun samplePolyline(arc: ArcSpec, steps: Int): List<Point2D> {
        val n = max(1, steps)
        return (0..n).map { pointAt(arc, it.toFloat() / n.toFloat()) }
    }

    /** 命中/框选采样折线：`max(2, ceil(|sweep|/(π/16)))` 段（与 Circle 16 段同级或更密）。 */
    fun fencePolyline(arc: ArcSpec): List<Point2D> {
        val sweep = arc.sweepAngle
        if (!isFiniteArc(arc) || abs(arc.rx) <= 0f || abs(arc.ry) <= 0f ||
            !sweep.isFinite() || abs(sweep) < ARC_MIN_SWEEP
        ) return emptyList()
        val rawSteps = abs(sweep) / (PI / 16.0)
        val steps = max(2, ceil(rawSteps - 1e-4).toInt())
        return samplePolyline(arc, steps)
    }

    /** 弧长（采样折线近似；椭圆弧用，圆弧解析亦可走这里）。 */
    fun arcLength(arc: ArcSpec, steps: Int = 0): Float {
        if (!isFiniteArc(arc) || abs(arc.rx) <= 0f || abs(arc.ry) <= 0f) return 0f
        val sweep = arc.sweepAngle
        if (!sweep.isFinite() || abs(sweep) < ARC_MIN_SWEEP) return 0f
        val n = if (steps > 0) steps else max(24, ceil(abs(sweep) / (PI / 64.0)).toInt())
        val pts = samplePolyline(arc, n)
        var len = 0.0
        for (i in 1 until pts.size) {
            val dx = (pts[i].x - pts[i - 1].x).toDouble()
            val dy = (pts[i].y - pts[i - 1].y).toDouble()
            len += hypot(dx, dy)
        }
        return len.toFloat()
    }

    // ─── 包围盒 / 距离 ────────────────────────────────────

    /** 紧致世界 AABB [minX,minY,maxX,maxY]（不含线宽 pad；整圆脏数据走椭圆公式）。 */
    fun bounds(arc: ArcSpec): FloatArray? {
        if (!isFiniteArc(arc)) return null
        val rx = abs(arc.rx).toDouble()
        val ry = abs(arc.ry).toDouble()
        if (rx <= 0.0 || ry <= 0.0 || abs(arc.sweepAngle) < ARC_MIN_SWEEP) return null
        val cx = arc.centerX.toDouble()
        val cy = arc.centerY.toDouble()
        val rot = arc.rotation.toDouble()
        val cr = cos(rot)
        val sr = sin(rot)
        if (isFullTurn(arc)) {
            val hw = sqrt(rx * rx * cr * cr + ry * ry * sr * sr)
            val hh = sqrt(rx * rx * sr * sr + ry * ry * cr * cr)
            return floatArrayOf((cx - hw).toFloat(), (cy - hh).toFloat(), (cx + hw).toFloat(), (cy + hh).toFloat())
        }
        val start = arc.startAngle.toDouble()
        val sweep = arc.sweepAngle.toDouble()
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        fun include(theta: Double) {
            if (!inSweepD(theta, start, sweep, 1e-5)) return
            val ct = cos(theta)
            val st = sin(theta)
            val lx = rx * ct
            val ly = ry * st
            val x = cx + lx * cr - ly * sr
            val y = cy + lx * sr + ly * cr
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        include(start)
        include(start + sweep)
        val tx = atan2(-ry * sr, rx * cr)
        include(tx); include(tx + PI_D)
        val ty = atan2(ry * cr, rx * sr)
        include(ty); include(ty + PI_D)
        if (!minX.isFinite() || !minY.isFinite() || !maxX.isFinite() || !maxY.isFinite()) return null
        return floatArrayOf(minX.toFloat(), minY.toFloat(), maxX.toFloat(), maxY.toFloat())
    }

    /** 点到弧的最短距离；圆弧解析、椭圆弧采样折线（≥48 段）。退化返回 MAX_VALUE。 */
    fun distanceTo(arc: ArcSpec, point: Point2D): Float {
        if (!isFiniteArc(arc) || !point.x.isFinite() || !point.y.isFinite()) return Float.MAX_VALUE
        val rx = abs(arc.rx).toDouble()
        val ry = abs(arc.ry).toDouble()
        if (rx <= 0.0 || ry <= 0.0) return Float.MAX_VALUE
        val sweep = arc.sweepAngle
        if (abs(sweep) < ARC_MIN_SWEEP) return Float.MAX_VALUE
        if (isCircular(rx.toFloat(), ry.toFloat())) {
            val r = (rx + ry) / 2.0
            val dx = point.x - arc.centerX
            val dy = point.y - arc.centerY
            val dc = hypot(dx.toDouble(), dy.toDouble())
            if (dc < 1e-6) return r.toFloat()
            if (isFullTurn(arc)) return abs(dc - r).toFloat()
            val cr = cos(arc.rotation.toDouble())
            val sr = sin(arc.rotation.toDouble())
            val lx = dx * cr + dy * sr
            val ly = -dx * sr + dy * cr
            val theta = atan2(ly, lx)
            if (inSweepD(theta, arc.startAngle.toDouble(), sweep.toDouble(), 1e-5)) {
                return abs(dc - r).toFloat()
            }
            val a = startPoint(arc); val b = endPoint(arc)
            return min(distance(point, a), distance(point, b))
        }
        val steps = max(48, ceil(abs(sweep) / (PI / 48.0)).toInt())
        val pts = samplePolyline(arc, steps)
        var best = Float.MAX_VALUE
        for (i in 0 until pts.size - 1) {
            val d = DrawingPrimitive.distToSegment(point, pts[i], pts[i + 1])
            if (d < best) best = d
        }
        val a = startPoint(arc); val b = endPoint(arc)
        best = min(best, distance(point, a))
        best = min(best, distance(point, b))
        return best
    }

    private fun distance(a: Point2D, b: Point2D): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    // ─── 规范化 / 分拆 / 镜像 ──────────────────────────────

    /**
     * 规范化：半轴取绝对值；正圆弧（rx≈ry）rotation 归 0 并把旋转并入 startAngle；
     * startAngle 归一 [0,2π)；sweepAngle 保留有符号连续值。
     */
    fun canonicalize(arc: ArcSpec): ArcSpec {
        val rx = abs(arc.rx)
        val ry = abs(arc.ry)
        var start = arc.startAngle
        var rot = arc.rotation
        if (isCircular(rx, ry)) {
            start += rot
            rot = 0f
        }
        return arc.copy(rx = rx, ry = ry, rotation = rot, startAngle = normalizedAngle(start))
    }

    /** 在参数角 theta 处拆成两段（扫角守恒，接点严格连续）；theta 不在弧内或片段过短返回 null。 */
    fun splitAt(arc: ArcSpec, theta: Float): Pair<ArcSpec, ArcSpec>? {
        val sweep = arc.sweepAngle
        if (!theta.isFinite() || !sweep.isFinite() || abs(sweep) < 2f * ARC_MIN_SWEEP) return null
        val start = arc.startAngle.toDouble()
        val sweepD = sweep.toDouble()
        val th = theta.toDouble()
        val delta1 = if (sweepD > 0.0) wrapPositiveD(th - start) else -wrapPositiveD(start - th)
        if (abs(delta1) <= ARC_MIN_SWEEP.toDouble() || abs(sweepD - delta1) <= ARC_MIN_SWEEP.toDouble()) return null
        if (abs(delta1) >= abs(sweepD)) return null
        val first = canonicalize(
            ArcSpec(
                arc.centerX, arc.centerY, arc.rx, arc.ry, arc.rotation,
                arc.startAngle, delta1.toFloat()
            )
        )
        val second = canonicalize(
            ArcSpec(
                arc.centerX, arc.centerY, arc.rx, arc.ry, arc.rotation,
                normalizedAngle(theta), (sweepD - delta1).toFloat()
            )
        )
        return first to second
    }

    /** 在归一化参数 u 处拆分。 */
    fun splitAtParam(arc: ArcSpec, u: Float): Pair<ArcSpec, ArcSpec>? =
        splitAt(arc, arc.startAngle + arc.sweepAngle * u)

    // ─── 镜像 / 仿射变换 ──────────────────────────────────

    /**
     * 通用 2×2 线性变换 + 平移作用在圆弧上（要求椭圆保持可表达；任意线性变换的椭圆
     * 仍可用 `R(rot')·diag(σ1,σ2)·unit(±θ+φ)` 精确表达，内部用 2×2 极分解/SVD 求新轴）。
     * 返回规范化后的 ArcSpec；退化/非有限返回 null。
     */
    fun transformAffine(
        arc: ArcSpec,
        a: Float, b: Float, c: Float, d: Float,
        tx: Float, ty: Float
    ): ArcSpec? {
        if (!isFiniteArc(arc) || !a.isFinite() || !b.isFinite() || !c.isFinite() ||
            !d.isFinite() || !tx.isFinite() || !ty.isFinite()
        ) return null
        val rx = abs(arc.rx).toDouble()
        val ry = abs(arc.ry).toDouble()
        if (rx <= 0.0 || ry <= 0.0 || abs(arc.sweepAngle) < ARC_MIN_SWEEP) return null
        val cx = arc.centerX.toDouble(); val cy = arc.centerY.toDouble()
        val ncx = (a.toDouble() * cx + b.toDouble() * cy + tx.toDouble()).toFloat()
        val ncy = (c.toDouble() * cx + d.toDouble() * cy + ty.toDouble()).toFloat()
        if (!ncx.isFinite() || !ncy.isFinite()) return null
        val src = canonicalize(arc)
        val aD = a.toDouble(); val bD = b.toDouble(); val cD = c.toDouble(); val dD = d.toDouble()

        // 相似变换（旋转/等比缩放/镜像）走解析分支，避免等奇异值时角度不唯一。
        val s1 = hypot(aD, cD)
        val s2 = hypot(bD, dD)
        val dot = aD * bD + cD * dD
        val maxS = max(1.0, max(s1, s2))
        val conformal = abs(s1 - s2) <= 1e-4 * maxS && abs(dot) <= 1e-4 * max(1.0, s1 * s2)
        val det = aD * dD - bD * cD
        if (conformal && s1 > 1e-9) {
            val delta = atan2(cD, aD)
            val srcCirc = isCircular(src.rx, src.ry)
            val absS = s1
            val nRx = src.rx * absS
            val nRy = src.ry * absS
            return if (det >= 0.0) {
                if (srcCirc) {
                    canonicalize(
                        ArcSpec(
                            ncx, ncy, nRx.toFloat(), nRy.toFloat(), 0f,
                            normalizedAngle((src.startAngle + delta).toFloat()),
                            src.sweepAngle
                        )
                    )
                } else {
                    canonicalize(
                        ArcSpec(
                            ncx, ncy, nRx.toFloat(), nRy.toFloat(),
                            (src.rotation + delta).toFloat(),
                            src.startAngle, src.sweepAngle
                        )
                    )
                }
            } else {
                // M = s·R(delta)·F_x（水平镜像）：
                if (srcCirc) {
                    canonicalize(
                        ArcSpec(
                            ncx, ncy, nRx.toFloat(), nRy.toFloat(), 0f,
                            normalizedAngle((-src.startAngle + delta).toFloat()),
                            -src.sweepAngle
                        )
                    )
                } else {
                    canonicalize(
                        ArcSpec(
                            ncx, ncy, nRx.toFloat(), nRy.toFloat(),
                            (-src.rotation + delta).toFloat(),
                            normalizedAngle((-src.startAngle).toFloat()),
                            -src.sweepAngle
                        )
                    )
                }
            }
        }

        // 一般线性变换：A = M · R(rot) · diag(rx,ry)；极分解 A = P·Q，P 对称正定 = R(rot')·diag(σ1,σ2)·R(-rot')。
        val rot = src.rotation.toDouble()
        val cr = cos(rot); val sr = sin(rot)
        // B = M · R(rot)
        val b00 = aD * cr + bD * sr
        val b01 = -aD * sr + bD * cr
        val b10 = cD * cr + dD * sr
        val b11 = -cD * sr + dD * cr
        val rxS = abs(src.rx).toDouble(); val ryS = abs(src.ry).toDouble()
        val a00 = b00 * rxS
        val a01 = b01 * ryS
        val a10 = b10 * rxS
        val a11 = b11 * ryS
        val detA = a00 * a11 - a01 * a10
        if (!detA.isFinite() || abs(detA) < 1e-12) return null
        val g11 = a00 * a00 + a01 * a01
        val g12 = a00 * a10 + a01 * a11
        val g22 = a10 * a10 + a11 * a11
        val tr = g11 + g22
        val diff = g11 - g22
        val disc = sqrt(max(0.0, diff * diff + 4.0 * g12 * g12))
        val lambda1 = (tr + disc) / 2.0
        val lambda2 = (tr - disc) / 2.0
        val sigma1 = sqrt(max(0.0, lambda1))
        val sigma2 = sqrt(max(0.0, lambda2))
        if (!sigma1.isFinite() || sigma1 <= 1e-9) return null
        val isotropic = disc <= 1e-12 * max(1.0, tr)
        val vx: Double
        val vy: Double
        if (isotropic) {
            vx = 1.0; vy = 0.0
        } else if (abs(g12) > 1e-12 * max(1.0, tr)) {
            val x1 = g12
            val y1 = lambda1 - g11
            val x2 = lambda1 - g22
            val y2 = g12
            if (hypot(x1, y1) >= hypot(x2, y2)) { vx = x1; vy = y1 } else { vx = x2; vy = y2 }
        } else {
            if (g11 >= g22) { vx = 1.0; vy = 0.0 } else { vx = 0.0; vy = 1.0 }
        }
        val vLen = hypot(vx, vy)
        if (vLen < 1e-12) return null
        val rotNew = atan2(vy / vLen, vx / vLen)
        val c0 = cos(rotNew); val s0 = sin(rotNew)
        // P^{-1}
        val pInv00 = c0 * c0 / sigma1 + s0 * s0 / sigma2
        val pInv01 = c0 * s0 * (1.0 / sigma1 - 1.0 / sigma2)
        val pInv11 = s0 * s0 / sigma1 + c0 * c0 / sigma2
        val q00 = pInv00 * a00 + pInv01 * a10
        val q10 = pInv01 * a00 + pInv11 * a10
        if (!q00.isFinite() || !q10.isFinite()) return null
        val phi = atan2(q10, q00)
        val detSign = if (detA >= 0.0) 1 else -1
        val startNew = if (detSign > 0) {
            src.startAngle.toDouble() + phi - rotNew
        } else {
            -src.startAngle.toDouble() + phi - rotNew
        }
        val sweepNew = if (detSign > 0) src.sweepAngle.toDouble() else -src.sweepAngle.toDouble()
        return canonicalize(
            ArcSpec(
                ncx, ncy,
                sigma1.toFloat(), sigma2.toFloat(),
                rotNew.toFloat(),
                normalizedAngle(startNew.toFloat()),
                sweepNew.toFloat()
            )
        )
    }

    /** 镜像：flipY=false 绕竖直轴 x=cx 翻转；flipY=true 绕水平轴 y=cy 翻转。 */
    fun mirror(arc: ArcSpec, cx: Float, cy: Float, flipY: Boolean): ArcSpec? =
        if (flipY) transformAffine(arc, 1f, 0f, 0f, -1f, 0f, 2f * cy)
        else transformAffine(arc, -1f, 0f, 0f, 1f, 2f * cx, 0f)

    /**
     * PendingEdit 变换（scale → rotate around pivot → offset，与画布预览/矩形/圆同口径）。
     * 均匀缩放与旋转精确；正圆弧/轴对齐椭圆弧的非等比缩放精确成轴对齐椭圆弧；
     * 已旋转椭圆弧遇非等比缩放走通用仿射极分解（数学上仍是椭圆，精确表达）。
     */
    fun applyPendingTransform(arc: ArcSpec, pe: PendingEdit): ArcSpec? {
        val dx = pe.offsetX; val dy = pe.offsetY
        val sx = pe.scaleX; val sy = pe.scaleY
        val rot = pe.rotation
        val px = pe.pivotX; val py = pe.pivotY
        if (!dx.isFinite() || !dy.isFinite() || !sx.isFinite() || !sy.isFinite() ||
            !rot.isFinite() || !px.isFinite() || !py.isFinite()
        ) return null
        if (dx == 0f && dy == 0f && rot == 0f && sx == 1f && sy == 1f) return arc
        if (!isFiniteArc(arc) || abs(arc.rx) <= 0f || abs(arc.ry) <= 0f) return null
        val cr = cos(rot.toDouble()); val sr = sin(rot.toDouble())
        val cxD = arc.centerX.toDouble(); val cyD = arc.centerY.toDouble()
        fun mapPoint(x: Double, y: Double): Point2D {
            val lx = (x - px) * sx
            val ly = (y - py) * sy
            return Point2D(
                (lx * cr - ly * sr + px + dx).toFloat(),
                (lx * sr + ly * cr + py + dy).toFloat()
            )
        }
        val nCenter = mapPoint(cxD, cyD)
        val src = canonicalize(arc)

        // 1) 等比缩放（sx == sy，含负缩放=旋转 π）
        if (abs(sx - sy) <= 1e-6f * max(1f, max(abs(sx), abs(sy)))) {
            val s = sx
            val delta = rot + (if (s < 0f) ARC_PI else 0f)
            val absS = abs(s)
            if (absS <= 0f) return null
            val nRx = abs(src.rx) * absS
            val nRy = abs(src.ry) * absS
            return if (isCircular(src.rx, src.ry)) {
                canonicalize(
                    ArcSpec(
                        nCenter.x, nCenter.y, nRx, nRy, 0f,
                        normalizedAngle(src.startAngle + delta), src.sweepAngle
                    )
                )
            } else {
                canonicalize(
                    ArcSpec(
                        nCenter.x, nCenter.y, nRx, nRy,
                        src.rotation + delta, src.startAngle, src.sweepAngle
                    )
                )
            }
        }

        // 2) 正圆弧（规范化 rotation=0）或轴对齐椭圆弧：非等比缩放仍为轴对齐椭圆弧
        if (isCircular(src.rx, src.ry) || abs(src.rotation) <= 1e-5f) {
            val sxNeg = sx < 0f
            val syNeg = sy < 0f
            var st = src.startAngle
            var sw = src.sweepAngle
            when {
                !sxNeg && !syNeg -> {}
                sxNeg && !syNeg -> { st = ARC_PI - st; sw = -sw }
                !sxNeg && syNeg -> { st = -st; sw = -sw }
                else -> { st += ARC_PI }
            }
            val nRx = abs(src.rx) * abs(sx)
            val nRy = abs(src.ry) * abs(sy)
            if (abs(sx) <= 0f || abs(sy) <= 0f) return null
            // 先局部轴缩放/符号翻转，再施加 pe.rotation 作为椭圆轴朝向
            return canonicalize(
                ArcSpec(
                    nCenter.x, nCenter.y, nRx, nRy,
                    rot, normalizedAngle(st), sw
                )
            )
        }

        // 3) 已旋转椭圆弧 + 非等比缩放：通用仿射精确变换
        val a = (cr * sx).toFloat()
        val b = (-sr * sy).toFloat()
        val c = (sr * sx).toFloat()
        val d = (cr * sy).toFloat()
        val tx = (px + dx - (a * px + b * py)).toFloat()
        val ty = (py + dy - (c * px + d * py)).toFloat()
        return transformAffine(arc, a, b, c, d, tx, ty)
    }

    // ─── 手柄纯几何（交互接线复用） ─────────────────

    /** 中垂线投影：h = (F − M)·n（n 为 A→B 视觉左侧法向）；只取法向、忽略横向位移。 */
    fun midHandleSagitta(ax: Float, ay: Float, bx: Float, by: Float, fx: Float, fy: Float): Float {
        if (!ax.isFinite() || !ay.isFinite() || !bx.isFinite() || !by.isFinite() ||
            !fx.isFinite() || !fy.isFinite()
        ) return Float.NaN
        val c = hypot((bx - ax).toDouble(), (by - ay).toDouble())
        if (!c.isFinite() || c <= 0.0) return Float.NaN
        val ux = (bx - ax).toDouble() / c
        val uy = (by - ay).toDouble() / c
        val nx = uy
        val ny = -ux
        val mx = (ax + bx).toDouble() / 2.0
        val my = (ay + by).toDouble() / 2.0
        return ((fx - mx) * nx + (fy - my) * ny).toFloat()
    }

    /**
     * 弧中点手柄：两端点固定，由手指点求带符号 bulge。
     * 含死区滞回（|h| < minSagitta 夹回当前侧，越过另一侧 minSagitta 才翻面）、
     * 幅度夹到 [bMin, tan(maxSweep/4)]，非有限/退化返回 null。
     */
    fun midHandleBulge(
        ax: Float, ay: Float, bx: Float, by: Float, fx: Float, fy: Float,
        currentBulge: Float = 0f,
        minSagitta: Float = 0f,
        maxSweep: Float = ARC_MAX_HANDLE_SWEEP,
        minChord: Float = 1e-3f
    ): Float? {
        if (!ax.isFinite() || !ay.isFinite() || !bx.isFinite() || !by.isFinite() ||
            !fx.isFinite() || !fy.isFinite() || !currentBulge.isFinite() ||
            !minSagitta.isFinite() || !maxSweep.isFinite() || !minChord.isFinite()
        ) return null
        if (minSagitta < 0f || maxSweep <= 0f) return null
        val cD = hypot((bx - ax).toDouble(), (by - ay).toDouble())
        if (!cD.isFinite() || cD < minChord) return null
        val hRaw = midHandleSagitta(ax, ay, bx, by, fx, fy)
        if (!hRaw.isFinite()) return null
        val hMinD = minSagitta.toDouble()
        val oldSign = if (currentBulge < 0f) -1 else 1
        val hD = hRaw.toDouble()
        val h = when {
            oldSign > 0 -> if (hD < -hMinD) hD else max(hD, hMinD)
            else -> if (hD > hMinD) hD else min(hD, -hMinD)
        }
        var b = 2.0 * h / cD
        if (!b.isFinite() || abs(b) < 1e-12) return null
        val maxSweepClamped = min(maxSweep.toDouble(), TWO_PI_D - 1e-3)
        val bMax = tan(maxSweepClamped / 4.0)
        val bMin = max(2.0 * hMinD / cD, 1e-4)
        if (!bMax.isFinite() || bMax <= 0.0) return null
        val lower = min(bMin, bMax)
        val mag = abs(b).coerceIn(lower, bMax)
        if (!mag.isFinite()) return null
        val sign = if (b < 0.0) -1.0 else 1.0
        b = sign * mag
        if (!b.isFinite()) return null
        return b.toFloat()
    }

    /**
     * 弧中点手柄拖动（仅正圆弧）：两端点不变，按中垂线投影改半径/曲率；
     * 返回新 ArcSpec（rotation=0），非法返回 null。
     */
    fun dragArcMidHandle(
        arc: ArcSpec,
        fingerX: Float,
        fingerY: Float,
        minSagitta: Float = 0f,
        maxSweep: Float = ARC_MAX_HANDLE_SWEEP,
        minChord: Float = 1e-3f
    ): ArcSpec? {
        if (!isFiniteArc(arc) || !isCircular(arc.rx, arc.ry)) return null
        val a = startPoint(arc)
        val b = endPoint(arc)
        val chord = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        if (!chord.isFinite() || chord < minChord) return null
        val bulge = midHandleBulge(
            a.x, a.y, b.x, b.y, fingerX, fingerY,
            currentBulge = bulgeOfArc(arc),
            minSagitta = minSagitta,
            maxSweep = maxSweep,
            minChord = minChord
        ) ?: return null
        val maxBulge = tan(min(maxSweep.toDouble(), TWO_PI_D - 1e-3) / 4.0).toFloat()
        return arcFromEndsBulge(
            a.x, a.y, b.x, b.y, bulge,
            minChord = minChord, minBulge = 0f, maxBulge = maxBulge
        )
    }

    /** 端点手柄拖动（仅正圆弧）：保持包含角 bulge（整弧自相似缩放/旋转），非法返回 null。 */
    fun dragArcEndpoint(
        arc: ArcSpec,
        isStart: Boolean,
        newX: Float,
        newY: Float,
        minChord: Float = 1e-3f
    ): ArcSpec? {
        if (!isFiniteArc(arc) || !isCircular(arc.rx, arc.ry) ||
            !newX.isFinite() || !newY.isFinite()
        ) return null
        val a = startPoint(arc); val b = endPoint(arc)
        val bulge = bulgeOfArc(arc)
        return if (isStart) {
            arcFromEndsBulge(newX, newY, b.x, b.y, bulge, minChord = minChord, minBulge = 0f)
        } else {
            arcFromEndsBulge(a.x, a.y, newX, newY, bulge, minChord = minChord, minBulge = 0f)
        }
    }

    // ─── DXF 互转 ─────────────────────────────────────────

    /**
     * 正圆弧 → DXF ARC（DXF 世界坐标 y 向上；角度度、[0,360)；DXF ARC 恒 CCW）。
     * 非正圆弧（|rx-ry| ≥ 0.001）或整圆脏数据返回 null。
     * 公式：DXF 角 φ = -(rotation + θ)；
     *  - sweep>0：start=-(rot+start+sweep)，end=-(rot+start)；
     *  - sweep<0：start=-(rot+start)，end=-(rot+start+sweep)。
     */
    fun toDxfArc(arc: ArcSpec): DxfArcData? {
        if (!isFiniteArc(arc) || !isCircularForDxf(arc.rx, arc.ry)) return null
        val r = (abs(arc.rx) + abs(arc.ry)) / 2f
        if (r <= 0f || !r.isFinite() || abs(arc.sweepAngle) < ARC_MIN_SWEEP || isFullTurn(arc)) return null
        val base = arc.rotation + arc.startAngle
        val sweep = arc.sweepAngle
        val (sRaw, eRaw) = if (sweep > 0f) {
            -(base + sweep) to -(base)
        } else {
            -(base) to -(base + sweep)
        }
        val sDeg = normalizeDegrees(Math.toDegrees(sRaw.toDouble()))
        val eDeg = normalizeDegrees(Math.toDegrees(eRaw.toDouble()))
        return DxfArcData(arc.centerX, -arc.centerY, r, sDeg, eDeg)
    }

    /**
     * DXF ARC → ArcSpec（入参为 DXF y 向上坐标与度；DXF 从 startDeg CCW 到 endDeg）。
     * 满圆（或缺失/相同角度导致 CCW 扫满 2π）返回 null（调用方转 CirclePrimitive）。
     * App：startAngle = -startRad，sweepAngle = -ccwSweep。
     */
    fun fromDxfArc(
        centerX: Float,
        centerY: Float,
        radius: Float,
        startDeg: Float,
        endDeg: Float
    ): ArcSpec? {
        if (!centerX.isFinite() || !centerY.isFinite() || !radius.isFinite() ||
            !startDeg.isFinite() || !endDeg.isFinite() || radius <= 0f
        ) return null
        val a1 = Math.toRadians(startDeg.toDouble())
        val a2 = Math.toRadians(endDeg.toDouble())
        var ccw = a2 - a1
        while (ccw <= 0.0) ccw += TWO_PI_D
        if (ccw >= TWO_PI_D - ARC_FULL_TURN_EPS || ccw < ARC_MIN_SWEEP.toDouble()) return null
        return canonicalize(
            ArcSpec(
                centerX = centerX, centerY = -centerY,
                rx = radius, ry = radius, rotation = 0f,
                startAngle = normalizedAngle((-a1).toFloat()),
                sweepAngle = (-ccw).toFloat()
            )
        )
    }

    /**
     * 椭圆弧 → DXF ELLIPSE（DXF 世界坐标 y 向上；major 为长轴向量、ratio=短/长∈(0,1]、
     * 41/42 为参数弧度）。若 rx<ry 自动改以局部 +y 为长轴；
     * App 参数 θ 对应 DXF 参数 t = φ0 − θ（rx≥ry 时 φ0=0，rx<ry 时 φ0=π/2）；
     * sweep>0 → start=φ0-(start+sweep), end=φ0-start；sweep<0 反之；start 归一 [0,2π)，
     * end 归一 [0,2π)（读端按正向循环差还原扫角）。
     */
    fun toDxfEllipse(arc: ArcSpec): DxfEllipseData? {
        if (!isFiniteArc(arc)) return null
        val rx = abs(arc.rx).toDouble()
        val ry = abs(arc.ry).toDouble()
        if (rx <= 0.0 || ry <= 0.0 || abs(arc.sweepAngle) < ARC_MIN_SWEEP) return null
        val rot = arc.rotation.toDouble()
        val cr = cos(rot); val sr = sin(rot)
        val majorX: Double
        val majorY: Double
        val ratio: Double
        val phi0: Double
        if (rx >= ry) {
            majorX = rx * cr
            majorY = -rx * sr
            ratio = ry / rx
            phi0 = 0.0
        } else {
            majorX = -ry * sr
            majorY = -ry * cr
            ratio = rx / ry
            phi0 = PI_D / 2.0
        }
        if (isFullTurn(arc)) {
            return DxfEllipseData(
                arc.centerX, -arc.centerY,
                majorX.toFloat(), majorY.toFloat(), ratio.toFloat(),
                0f, (TWO_PI_D).toFloat()
            )
        }
        val start = arc.startAngle.toDouble()
        val sweep = arc.sweepAngle.toDouble()
        val (sRaw, eRaw) = if (sweep > 0.0) {
            (phi0 - (start + sweep)) to (phi0 - start)
        } else {
            (phi0 - start) to (phi0 - (start + sweep))
        }
        val sp = normalizeDouble(sRaw)
        val ep = normalizeDouble(eRaw)
        return DxfEllipseData(
            arc.centerX, -arc.centerY,
            majorX.toFloat(), majorY.toFloat(), ratio.toFloat(),
            sp.toFloat(), ep.toFloat()
        )
    }

    /**
     * DXF ELLIPSE → ArcSpec（入参为 DXF y 向上中心/长轴向量/ratio/41/42 弧度参数）。
     * 整圈（或缺失/相同参数导致 2π）返回 null（调用方保留 CirclePrimitive）。
     * App：center=(cx,-cy)，rx=major，ry=major*ratio，rotation=-atan2(my,mx)，
     * startAngle=-startParam，sweepAngle=-normalizePositive(endParam-startParam)。
     */
    fun fromDxfEllipse(
        centerX: Float,
        centerY: Float,
        majorX: Float,
        majorY: Float,
        ratio: Float,
        startParam: Float,
        endParam: Float
    ): ArcSpec? {
        if (!centerX.isFinite() || !centerY.isFinite() || !majorX.isFinite() || !majorY.isFinite() ||
            !ratio.isFinite() || !startParam.isFinite() || !endParam.isFinite()
        ) return null
        val major = hypot(majorX.toDouble(), majorY.toDouble())
        if (major <= 0.0 || !major.isFinite() || ratio <= 0f) return null
        val rx = major.toFloat()
        val ry = (major * ratio.toDouble()).toFloat()
        if (!ry.isFinite() || ry <= 0f) return null
        var delta = endParam.toDouble() - startParam.toDouble()
        while (delta <= 0.0) delta += TWO_PI_D
        if (delta >= TWO_PI_D - ARC_FULL_TURN_EPS || delta < ARC_MIN_SWEEP.toDouble()) return null
        val rot = -atan2(majorY.toDouble(), majorX.toDouble()).toFloat()
        return canonicalize(
            ArcSpec(
                centerX = centerX, centerY = -centerY,
                rx = rx, ry = ry, rotation = rot,
                startAngle = normalizedAngle((-startParam).toFloat()),
                sweepAngle = (-delta).toFloat()
            )
        )
    }

    private fun normalizeDegrees(deg: Double): Float {
        var d = deg % 360.0
        if (d < 0.0) d += 360.0
        if (d >= 360.0) d -= 360.0
        return d.toFloat()
    }

    // ─── 同心偏移（偏移工具预留；椭圆严格等距留后） ─────────

    /** 正圆弧同心偏移：半径 + distance（正外扩/负内缩）；非正圆弧或半径耗尽返回 null。 */
    fun offsetConcentric(arc: ArcSpec, distance: Float): ArcSpec? {
        if (!isFiniteArc(arc) || !distance.isFinite() || !isCircular(arc.rx, arc.ry)) return null
        val newR = abs(arc.rx) + distance
        if (!newR.isFinite() || newR <= 0f) return null
        return canonicalize(arc.copy(rx = newR, ry = newR))
    }
}
