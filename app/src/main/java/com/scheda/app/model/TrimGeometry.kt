package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * TR（修剪）/ EX（延伸）的纯几何内核（无 Android / Compose 依赖，可纯 JVM 单测）。
 *
 * 覆盖：直线、矩形、圆/椭圆、圆弧的 TR/EX，手绘中心线边界折线化 [freehandCutCurves]，
 * 以及手绘（开放/闭合）的 TR 分支（3b-2a）与开放手绘的 EX 分支（3b-2b）。口径与 [ArcMath] / [TrimExtend] 对齐：
 *  - 参数化：`P(θ) = C + R(rotation)·(rx cosθ, ry sinθ)`；圆弧 `θ = startAngle + sweepAngle·u`；
 *  - 矩形世界角点 = `normalizedCorners()` 绕 AABB 中心旋转 `rotation`；
 *  - 容差统一按世界长度 `epsLen`（切点去重、端点丢弃、推出最小片段）；
 *  - 退化：圆双轴 < 0.5 忽略（null/空），单轴 < 0.5 按线段处理（结果 `LinePrimitive`）；
 *  - 所有输出保留原图元样式字段（color/strokeWidth/layerId/lineStyle/lineScaleFactor）。
 */
object TrimGeometry {

    sealed interface CutCurve {
        val ownerIndex: Int
        data class Seg(val a: Point2D, val b: Point2D, override val ownerIndex: Int) : CutCurve
        data class EllipticArc(
            val cx: Float, val cy: Float, val rx: Float, val ry: Float,
            val rotation: Float, val start: Float, val sweep: Float,
            override val ownerIndex: Int
        ) : CutCurve   // 整圆/整椭圆 sweep = ±2π
    }

    data class TrimOutcome(val replacements: List<DrawingPrimitive>, val removedPreview: List<Point2D>)
    data class ExtendOutcome(val replacement: DrawingPrimitive, val addedPreview: List<Point2D>)

    private const val TWO_PI_D = 2.0 * PI
    private const val TWO_PI_F = 6.2831855f
    private const val FULL_TURN_EPS_D = 1e-3
    /** 多段线弧段近满圆弧拒绝阈值（与 [PolylineMath] 的 trimRange 同口径）。 */
    private const val POLYLINE_NEAR_FULL_EPS_D = 0.02
    private const val MIN_RADIUS_D = 0.5
    private const val MIN_SWEEP_D = 1e-4
    private const val DEG5 = PI / 36.0
    private const val EPS_FALLBACK = 1e-3
    /** `cutCurvesOf(FreehandPath)` 的默认折线容差（世界单位）。 */
    private const val FREEHAND_FLATTEN_TOL = 0.5f
    /** 三次段 de Casteljau 递归深度上限（每段最多 2^5 = 32 个子叶）。 */
    private const val FREEHAND_MAX_SUBDIV_DEPTH = 5
    private const val FREEHAND_MIN_SEG_LEN = 1e-6
    /** 手绘段内参数 t 距 0/1 小于该值时按落在源顶点处理。 */
    private const val FREEHAND_VERTEX_T_EPS = 1e-6

    fun epsLen(coordMag: Float): Float = maxOf(1e-3f, 1e-6f * maxOf(coordMag, 1f))

    /**
     * 可作为 TR 修剪目标的图元类型：直线/矩形/圆或椭圆/圆弧/手绘（开放或闭合）/多段线（含弧）。
     */
    fun isTrimTarget(target: DrawingPrimitive): Boolean = when (target) {
        is DrawingPrimitive.LinePrimitive,
        is DrawingPrimitive.RectanglePrimitive,
        is DrawingPrimitive.CirclePrimitive,
        is DrawingPrimitive.ArcPrimitive,
        is DrawingPrimitive.FreehandPath -> true
        is DrawingPrimitive.PolylinePrimitive -> PolylineMath.isValid(target)
        else -> false
    }

    /**
     * 可作为 EX 延伸目标的图元类型：直线/圆弧/开放手绘（显式闭合或首尾收口的闭合手绘不算）/
     * 开放多段线（含弧可延伸，只认显式 isClosed=false）。
     */
    fun isExtendableTarget(target: DrawingPrimitive): Boolean = when (target) {
        is DrawingPrimitive.LinePrimitive,
        is DrawingPrimitive.ArcPrimitive -> true
        is DrawingPrimitive.FreehandPath -> !target.isClosed && !isClosedFreehandPath(target)
        is DrawingPrimitive.PolylinePrimitive ->
            !target.isClosed && target.vertices.size >= 2 && PolylineMath.isValid(target)
        else -> false
    }

    /**
     * Line→1 Seg；Rect→4 Seg（世界角点，旋转后）；Circle→1 EllipticArc(±2π)；Arc→1 EllipticArc；
     * Freehand→[freehandCutCurves]（默认 flattenTol = 0.5 世界单位）；
     * Polyline→[polylineCutCurves]（逐段 Seg，含闭合段；有效弧段→EllipticArc）；其它→空。
     */
    fun cutCurvesOf(target: DrawingPrimitive, ownerIndex: Int): List<CutCurve> {
        return when (target) {
            is DrawingPrimitive.LinePrimitive -> {
                if (!lineFinite(target)) emptyList()
                else {
                    val a = Point2D(target.startX, target.startY)
                    val b = Point2D(target.endX, target.endY)
                    if (dist(a, b) <= 0.0) emptyList()
                    else listOf(CutCurve.Seg(a, b, ownerIndex))
                }
            }
            is DrawingPrimitive.RectanglePrimitive -> {
                val corners = rectangleWorldCorners(target) ?: return emptyList()
                (0 until 4).map { i ->
                    CutCurve.Seg(corners[i], corners[(i + 1) % 4], ownerIndex)
                }
            }
            is DrawingPrimitive.CirclePrimitive -> {
                if (!circleFinite(target)) emptyList()
                else {
                    val rx = target.radiusX.toDouble()
                    val ry = target.radiusY.toDouble()
                    when {
                        rx < MIN_RADIUS_D && ry < MIN_RADIUS_D -> emptyList()
                        rx < MIN_RADIUS_D || ry < MIN_RADIUS_D -> {
                            val seg = degenerateCircleSegment(target)
                            if (seg == null) emptyList()
                            else listOf(CutCurve.Seg(seg.first, seg.second, ownerIndex))
                        }
                        else -> listOf(
                            CutCurve.EllipticArc(
                                target.centerX, target.centerY,
                                rx.toFloat(), ry.toFloat(), target.rotation,
                                0f, TWO_PI_F, ownerIndex
                            )
                        )
                    }
                }
            }
            is DrawingPrimitive.ArcPrimitive -> {
                if (!arcFinite(target)) emptyList()
                else {
                    val rx = abs(target.rx.toDouble())
                    val ry = abs(target.ry.toDouble())
                    val sweep = target.sweepAngle.toDouble()
                    if (rx < MIN_RADIUS_D || ry < MIN_RADIUS_D ||
                        abs(sweep) < MIN_SWEEP_D || abs(sweep) > TWO_PI_D + 1e-3
                    ) emptyList()
                    else listOf(
                        CutCurve.EllipticArc(
                            target.centerX, target.centerY,
                            rx.toFloat(), ry.toFloat(), target.rotation,
                            target.startAngle, target.sweepAngle, ownerIndex
                        )
                    )
                }
            }
            is DrawingPrimitive.FreehandPath ->
                freehandCutCurves(target, ownerIndex, FREEHAND_FLATTEN_TOL)
            is DrawingPrimitive.PolylinePrimitive ->
                polylineCutCurves(target, ownerIndex)
            else -> emptyList()
        }
    }

    /**
     * 多段线边界 → CutCurve 列表（ownerIndex 全部=传入值，闭合含 last→first 段）：
     *  - 有效弧段（`PolylineMath.segmentArc` 非空且可渲染，`0<|sweep|≤2π+1e-3`）→ [CutCurve.EllipticArc]；
     *  - 否则弦长 > 1e-6 → [CutCurve.Seg]；
     *  - 零长/非有限段跳过。
     * 弧段即作为边界参与求交。
     */
    private fun polylineCutCurves(
        polyline: DrawingPrimitive.PolylinePrimitive,
        ownerIndex: Int
    ): List<CutCurve> {
        if (!polyline.vertices.all { isFinitePoint(it) }) return emptyList()
        if (!polyline.bulges.all { it.isFinite() }) return emptyList()
        val norm = PolylineMath.normalize(polyline.vertices, polyline.bulges, polyline.isClosed)
            ?: return emptyList()
        val verts = norm.vertices
        val n = verts.size
        val segCount = if (norm.isClosed) n else maxOf(0, n - 1)
        if (segCount <= 0) return emptyList()
        val out = ArrayList<CutCurve>()
        for (i in 0 until segCount) {
            val a = verts[i]
            val b = verts[(i + 1) % n]
            if (!isFinitePoint(a) || !isFinitePoint(b)) continue
            val bulge = norm.bulges.getOrElse(i) { 0f }
            val spec = PolylineMath.segmentArc(a, b, bulge)
            if (spec != null) {
                val rx = abs(spec.rx.toDouble())
                val ry = abs(spec.ry.toDouble())
                val sweep = spec.sweepAngle.toDouble()
                if (rx.isFinite() && ry.isFinite() && rx > 0.0 && ry > 0.0 &&
                    spec.centerX.isFinite() && spec.centerY.isFinite() &&
                    spec.rotation.isFinite() &&
                    spec.startAngle.isFinite() && sweep.isFinite() &&
                    abs(sweep) >= MIN_SWEEP_D && abs(sweep) <= TWO_PI_D + 1e-3
                ) {
                    out += CutCurve.EllipticArc(
                        spec.centerX, spec.centerY,
                        rx.toFloat(), ry.toFloat(), spec.rotation,
                        spec.startAngle, spec.sweepAngle, ownerIndex
                    )
                    continue
                }
            }
            if (dist(a, b) > 1e-6) out += CutCurve.Seg(a, b, ownerIndex)
        }
        return out
    }

    /**
     * 手绘中心线折线化 → Seg 列表（ownerIndex 全部=传入值，含闭合段）。
     *
     * 规则与渲染 `smoothPathFromPoints` 对齐：
     *  - 开放路径 points[0..n-1]：段 0（p0→p1）与末段（p[n-2]→p[n-1]）恒直线；中间段 i（1..n-3）
     *    在 i 或 (i+1) 命中 sharpCorners 时为直线，否则取 `catmullRomControlPoints(p[i-1], p[i],
     *    p[i+1], p[i+2])` 控制点做三次贝塞尔；
     *  - 闭合路径（isClosed 或 [isClosedFreehandPath]，点数 ≥ 3）：每段 i→(i+1)%n（含 last→first
     *    缝线），任一端在 sharpCorners 时为直线，否则取闭合邻点 `(i-1+n)%n, i, dest, (i+2)%n`
     *    生成三次贝塞尔；
     *  - 三次段用 de Casteljau 递归细分，flatness（两控制点到弦所在直线的最大距离）≤ flattenTol
     *    就收；递归深度上限 5，每段最多 32 个子叶；
     *  - 零长/重复点段跳过；非有限坐标不产出 Seg；flattenTol 非有限或 ≤ 0 时回退 0.5 世界单位。
     */
    fun freehandCutCurves(
        freehand: DrawingPrimitive.FreehandPath,
        ownerIndex: Int,
        flattenTol: Float
    ): List<CutCurve> {
        val pts = freehand.points
        val n = pts.size
        if (n < 2) return emptyList()
        val tol = if (flattenTol.isFinite() && flattenTol > 0f) flattenTol.toDouble()
        else FREEHAND_FLATTEN_TOL.toDouble()
        val sharp = freehand.sharpCorners
        val closed = n >= 3 && (freehand.isClosed || isClosedFreehandPath(freehand))
        val out = ArrayList<CutCurve>()
        val cp = FloatArray(4)

        fun emitStraight(a: Point2D, b: Point2D) {
            if (!isFinitePoint(a) || !isFinitePoint(b)) return
            if (dist(a, b) <= FREEHAND_MIN_SEG_LEN) return
            out += CutCurve.Seg(a, b, ownerIndex)
        }

        fun emitLeaf(x0: Double, y0: Double, x3: Double, y3: Double) {
            val a = pt(x0, y0) ?: return
            val b = pt(x3, y3) ?: return
            if (dist(a, b) <= FREEHAND_MIN_SEG_LEN) return
            out += CutCurve.Seg(a, b, ownerIndex)
        }

        fun flattenCubic(
            x0: Double, y0: Double, x1: Double, y1: Double,
            x2: Double, y2: Double, x3: Double, y3: Double,
            depth: Int
        ) {
            if (depth >= FREEHAND_MAX_SUBDIV_DEPTH ||
                cubicFlatness(x0, y0, x1, y1, x2, y2, x3, y3) <= tol
            ) {
                emitLeaf(x0, y0, x3, y3)
                return
            }
            val x01 = (x0 + x1) * 0.5; val y01 = (y0 + y1) * 0.5
            val x12 = (x1 + x2) * 0.5; val y12 = (y1 + y2) * 0.5
            val x23 = (x2 + x3) * 0.5; val y23 = (y2 + y3) * 0.5
            val x012 = (x01 + x12) * 0.5; val y012 = (y01 + y12) * 0.5
            val x123 = (x12 + x23) * 0.5; val y123 = (y12 + y23) * 0.5
            val xm = (x012 + x123) * 0.5; val ym = (y012 + y123) * 0.5
            flattenCubic(x0, y0, x01, y01, x012, y012, xm, ym, depth + 1)
            flattenCubic(xm, ym, x123, y123, x23, y23, x3, y3, depth + 1)
        }

        fun emitCubic(a: Point2D, b: Point2D, p0: Point2D, p3: Point2D) {
            if (!isFinitePoint(a) || !isFinitePoint(b)) return
            if (dist(a, b) <= FREEHAND_MIN_SEG_LEN) return
            if (!isFinitePoint(p0) || !isFinitePoint(p3)) {
                emitStraight(a, b)
                return
            }
            catmullRomControlPoints(p0.x, p0.y, a.x, a.y, b.x, b.y, p3.x, p3.y, cp)
            val c1x = cp[0].toDouble(); val c1y = cp[1].toDouble()
            val c2x = cp[2].toDouble(); val c2y = cp[3].toDouble()
            if (!c1x.isFinite() || !c1y.isFinite() || !c2x.isFinite() || !c2y.isFinite()) {
                emitStraight(a, b)
                return
            }
            flattenCubic(
                a.x.toDouble(), a.y.toDouble(), c1x, c1y, c2x, c2y,
                b.x.toDouble(), b.y.toDouble(), 0
            )
        }

        if (closed) {
            for (i in 0 until n) {
                val dest = (i + 1) % n
                val a = pts[i]
                val b = pts[dest]
                if (i in sharp || dest in sharp) {
                    emitStraight(a, b)
                } else {
                    emitCubic(a, b, pts[(i - 1 + n) % n], pts[(i + 2) % n])
                }
            }
        } else {
            for (i in 0 until n - 1) {
                val a = pts[i]
                val b = pts[i + 1]
                val smooth = i in 1 until n - 2 && i !in sharp && (i + 1) !in sharp
                if (smooth) {
                    emitCubic(a, b, pts[i - 1], pts[i + 2])
                } else {
                    emitStraight(a, b)
                }
            }
        }
        return out
    }

    /** tap → 路径参数 u（0..1，按长度归一）；tap 不在目标上返回最近点的 u */
    fun clickParam(target: DrawingPrimitive, tap: Point2D): Float? {
        if (!tap.x.isFinite() || !tap.y.isFinite()) return null
        val geom = buildGeom(target) ?: return null
        val u = geom.nearestParam(tap) ?: return null
        if (!u.isFinite()) return null
        return u.coerceIn(0.0, 1.0).toFloat()
    }

    /** 修剪：返回 null = 不可剪（没切点/无命中/退化） */
    fun trimAt(target: DrawingPrimitive, tap: Point2D, boundaries: List<CutCurve>, epsLen: Float): TrimOutcome? {
        if (!tap.x.isFinite() || !tap.y.isFinite()) return null
        val eps = sanitizeEps(epsLen)
        val geom = buildGeom(target) ?: return null
        val uClick = geom.hitParam(tap, eps) ?: return null
        val cuts = geom.collectCuts(boundaries, eps)
        // 恰在切点附近（世界距 ≤ epsLen）按切点处理，保证「恰在切点取左」
        var click = uClick
        if (cuts.isNotEmpty()) {
            val clickPoint = geom.pointAt(uClick)
            if (isFinitePoint(clickPoint)) {
                var bestDist = Double.POSITIVE_INFINITY
                var bestCut: Double? = null
                for (c in cuts) {
                    val cp = geom.pointAt(c)
                    val d = dist(clickPoint, cp)
                    if (d <= eps && d < bestDist) {
                        bestDist = d
                        bestCut = c
                    }
                }
                if (bestCut != null) click = bestCut
            }
        }
        val outcome = geom.trim(click, cuts, eps) ?: return null
        if (!outcomeFinite(outcome)) return null
        return outcome
    }

    /** 延伸：tap 落在 u>=0.5 的一半时延伸尾端，否则起端；返回 null = 无可延伸 */
    fun extendAt(target: DrawingPrimitive, tap: Point2D, boundaries: List<CutCurve>, epsLen: Float): ExtendOutcome? {
        if (!tap.x.isFinite() || !tap.y.isFinite()) return null
        val eps = sanitizeEps(epsLen)
        val geom = buildGeom(target) ?: return null
        if (geom.closed) return null
        val uClick = geom.nearestParam(tap) ?: return null
        val side = if (uClick >= 0.5) Side.END else Side.START
        val cand = geom.bestExtension(side, boundaries, eps) ?: return null
        if (!extendFinite(cand.replacement, cand.preview)) return null
        return ExtendOutcome(cand.replacement, cand.preview)
    }

    /** 指定边界（点边界批量用）：两端各取该边界的最近交点，选世界延伸长度短的一侧 */
    fun extendToBoundary(target: DrawingPrimitive, boundary: List<CutCurve>, epsLen: Float): ExtendOutcome? {
        val eps = sanitizeEps(epsLen)
        val geom = buildGeom(target) ?: return null
        if (geom.closed) return null
        val outcome = geom.extendToBoundaryOutcome(boundary, eps) ?: return null
        if (!extendFinite(outcome.replacement, outcome.addedPreview)) return null
        return outcome
    }

    // ─── 内部抽象 ─────────────────────────────────────────

    private enum class Side { START, END }

    private data class CutPt(val u: Double, val p: Point2D)
    private data class Piece(val a: Double, val b: Double)
    private data class ExtCandidate(val length: Double, val replacement: DrawingPrimitive, val preview: List<Point2D>)

    private sealed interface Geom {
        val closed: Boolean
        val source: DrawingPrimitive
        fun pointAt(u: Double): Point2D
        fun nearestParam(p: Point2D): Double?
        /** 点击命中目标的参数（开放目标点落在范围外返回 null）；默认等于最近点参数（闭合目标全环可点） */
        fun hitParam(p: Point2D, eps: Double): Double? = nearestParam(p)
        fun collectCuts(boundaries: List<CutCurve>, eps: Double): List<Double>
        fun trim(uClick: Double, cuts: List<Double>, eps: Double): TrimOutcome?
        fun bestExtension(side: Side, boundaries: List<CutCurve>, eps: Double): ExtCandidate? = null
        fun extendToBoundaryOutcome(boundaries: List<CutCurve>, eps: Double): ExtendOutcome? {
            val endCand = bestExtension(Side.END, boundaries, eps)
            val startCand = bestExtension(Side.START, boundaries, eps)
            val chosen = when {
                endCand == null -> startCand
                startCand == null -> endCand
                endCand.length <= startCand.length -> endCand
                else -> startCand
            } ?: return null
            return ExtendOutcome(chosen.replacement, chosen.preview)
        }
    }

    private fun buildGeom(target: DrawingPrimitive): Geom? = when (target) {
        is DrawingPrimitive.LinePrimitive -> {
            if (!lineFinite(target)) null
            else {
                val ax = target.startX.toDouble(); val ay = target.startY.toDouble()
                val bx = target.endX.toDouble(); val by = target.endY.toDouble()
                if (hypot(bx - ax, by - ay) <= 0.0) null
                else LineGeom(target, ax, ay, bx, by) { x1, y1, x2, y2 ->
                    target.copy(
                        startX = x1.toFloat(), startY = y1.toFloat(),
                        endX = x2.toFloat(), endY = y2.toFloat()
                    )
                }
            }
        }
        is DrawingPrimitive.RectanglePrimitive -> {
            val corners = rectangleWorldCorners(target)
            if (corners == null) null else RectGeom(target, corners)
        }
        is DrawingPrimitive.CirclePrimitive -> buildCircleGeom(target)
        is DrawingPrimitive.ArcPrimitive -> buildArcGeom(target)
        is DrawingPrimitive.FreehandPath -> buildFreehandGeom(target)
        is DrawingPrimitive.PolylinePrimitive -> buildPolylineGeom(target)
        else -> null
    }

    private fun buildPolylineGeom(polyline: DrawingPrimitive.PolylinePrimitive): Geom? {
        if (polyline.vertices.size < 2) return null
        if (!polyline.vertices.all { isFinitePoint(it) }) return null
        if (!polyline.bulges.all { it.isFinite() }) return null
        val norm = PolylineMath.normalize(polyline.vertices, polyline.bulges, polyline.isClosed)
            ?: return null
        val geom = PolylineGeom(polyline, norm)
        return if (geom.isEmpty) null else geom
    }

    private fun buildFreehandGeom(freehand: DrawingPrimitive.FreehandPath): Geom? {
        if (freehand.points.size < 2) return null
        val geom = FreehandGeom(freehand, FREEHAND_FLATTEN_TOL)
        return if (geom.isEmpty) null else geom
    }

    private fun buildCircleGeom(circle: DrawingPrimitive.CirclePrimitive): Geom? {
        if (!circleFinite(circle)) return null
        val rx = circle.radiusX.toDouble()
        val ry = circle.radiusY.toDouble()
        if (rx < MIN_RADIUS_D && ry < MIN_RADIUS_D) return null
        if (rx < MIN_RADIUS_D || ry < MIN_RADIUS_D) {
            val seg = degenerateCircleSegment(circle) ?: return null
            val a = seg.first; val b = seg.second
            return LineGeom(circle, a.x.toDouble(), a.y.toDouble(), b.x.toDouble(), b.y.toDouble()) { x1, y1, x2, y2 ->
                DrawingPrimitive.LinePrimitive(
                    x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(),
                    circle.color, circle.strokeWidth, circle.layerId,
                    circle.lineStyle, circle.lineScaleFactor
                )
            }
        }
        val e = EllipseData(
            circle.centerX.toDouble(), circle.centerY.toDouble(),
            rx, ry, circle.rotation.toDouble(), 0.0, TWO_PI_D
        )
        return CircleGeom(circle, e)
    }

    private fun buildArcGeom(arc: DrawingPrimitive.ArcPrimitive): Geom? {
        if (!arcFinite(arc)) return null
        val rx = abs(arc.rx.toDouble())
        val ry = abs(arc.ry.toDouble())
        val sweep = arc.sweepAngle.toDouble()
        if (rx < MIN_RADIUS_D || ry < MIN_RADIUS_D) return null
        if (abs(sweep) < MIN_SWEEP_D || abs(sweep) > TWO_PI_D + 1e-3) return null
        val e = EllipseData(
            arc.centerX.toDouble(), arc.centerY.toDouble(),
            rx, ry, arc.rotation.toDouble(),
            arc.startAngle.toDouble(), sweep
        )
        return ArcGeom(arc, e)
    }

    // ─── 直线目标 ─────────────────────────────────────────

    private class LineGeom(
        override val source: DrawingPrimitive,
        private val ax: Double, private val ay: Double,
        private val bx: Double, private val by: Double,
        private val resultOf: (Double, Double, Double, Double) -> DrawingPrimitive
    ) : Geom {
        override val closed: Boolean get() = false
        private val dx = bx - ax
        private val dy = by - ay
        private val len = hypot(dx, dy)
        private val startP = Point2D(ax.toFloat(), ay.toFloat())
        private val endP = Point2D(bx.toFloat(), by.toFloat())

        override fun pointAt(u: Double): Point2D =
            Point2D((ax + dx * u).toFloat(), (ay + dy * u).toFloat())

        override fun nearestParam(p: Point2D): Double? {
            if (!p.x.isFinite() || !p.y.isFinite() || len <= 0.0) return null
            val px = p.x.toDouble() - ax
            val py = p.y.toDouble() - ay
            val t = (px * dx + py * dy) / (len * len)
            if (!t.isFinite()) return null
            return t.coerceIn(0.0, 1.0)
        }

        override fun hitParam(p: Point2D, eps: Double): Double? {
            if (!p.x.isFinite() || !p.y.isFinite() || len <= 0.0) return null
            val px = p.x.toDouble() - ax
            val py = p.y.toDouble() - ay
            val t = (px * dx + py * dy) / (len * len)
            if (!t.isFinite()) return null
            if (t < -1e-5 || t > 1.0 + 1e-5) return null
            return t.coerceIn(0.0, 1.0)
        }

        override fun collectCuts(boundaries: List<CutCurve>, eps: Double): List<Double> {
            if (len <= 0.0) return emptyList()
            val raw = ArrayList<CutPt>()
            val tolT = eps / len
            for (b in boundaries) when (b) {
                is CutCurve.Seg -> {
                    val hit = intersectLineWithSeg(
                        ax, ay, dx, dy,
                        b.a.x.toDouble(), b.a.y.toDouble(), b.b.x.toDouble(), b.b.y.toDouble()
                    ) ?: continue
                    val segLen = hypot(b.b.x.toDouble() - b.a.x.toDouble(), b.b.y.toDouble() - b.a.y.toDouble())
                    if (segLen <= 0.0) continue
                    val tolU = eps / segLen
                    if (hit.u < -tolU || hit.u > 1.0 + tolU) continue
                    if (hit.t < -tolT || hit.t > 1.0 + tolT) continue
                    val tc = hit.t.coerceIn(0.0, 1.0)
                    raw += CutPt(tc, pointAt(tc))
                }
                is CutCurve.EllipticArc -> {
                    val e = ellipseData(b) ?: continue
                    val hits = lineEllipseHits(ax, ay, dx, dy, e)
                    for (h in hits) {
                        if (h.t < -tolT || h.t > 1.0 + tolT) continue
                        val tol = angleTolAt(e, h.theta, eps)
                        if (arcRelU(h.theta, e.start, e.sweep, tol) == null) continue
                        val tc = h.t.coerceIn(0.0, 1.0)
                        raw += CutPt(tc, pointAt(tc))
                    }
                }
            }
            return dedupeOpen(raw, eps, startP, endP) { pointAt(it) }
        }

        override fun trim(uClick: Double, cuts: List<Double>, eps: Double): TrimOutcome? {
            if (cuts.isEmpty()) return null
            val params = ArrayList<Double>(cuts.size + 2)
            params += 0.0
            params += cuts.sorted()
            params += 1.0
            var k = -1
            for (i in 0 until params.size - 1) {
                if (uClick >= params[i] && uClick <= params[i + 1]) { k = i; break }
            }
            if (k < 0) return null
            val a = params[k]
            val b = params[k + 1]
            val removed = listOf(pointAt(a), pointAt(b))
            val pieces = ArrayList<Piece>()
            when {
                k == 0 -> pieces += Piece(b, 1.0)
                k == params.size - 2 -> pieces += Piece(0.0, a)
                else -> {
                    pieces += Piece(0.0, a)
                    pieces += Piece(b, 1.0)
                }
            }
            val reps = ArrayList<DrawingPrimitive>()
            for (pc in pieces) {
                val pieceLen = abs(pc.b - pc.a) * len
                if (pieceLen < eps) continue
                val p0 = pointAt(pc.a)
                val p1 = pointAt(pc.b)
                if (!isFinitePoint(p0) || !isFinitePoint(p1)) continue
                reps += resultOf(p0.x.toDouble(), p0.y.toDouble(), p1.x.toDouble(), p1.y.toDouble())
            }
            return TrimOutcome(reps, removed)
        }

        override fun bestExtension(side: Side, boundaries: List<CutCurve>, eps: Double): ExtCandidate? {
            if (len <= 0.0) return null
            var bestT = 0.0
            var bestLen = Double.POSITIVE_INFINITY
            fun consider(t: Double) {
                if (!t.isFinite()) return
                val ext = when (side) {
                    Side.END -> (t - 1.0) * len
                    Side.START -> (0.0 - t) * len
                }
                if (!ext.isFinite() || ext <= eps) return
                if (ext < bestLen) {
                    bestLen = ext
                    bestT = t
                }
            }
            for (b in boundaries) when (b) {
                is CutCurve.Seg -> {
                    val hit = intersectLineWithSeg(
                        ax, ay, dx, dy,
                        b.a.x.toDouble(), b.a.y.toDouble(), b.b.x.toDouble(), b.b.y.toDouble()
                    ) ?: continue
                    val segLen = hypot(b.b.x.toDouble() - b.a.x.toDouble(), b.b.y.toDouble() - b.a.y.toDouble())
                    if (segLen <= 0.0) continue
                    val tolU = eps / segLen
                    if (hit.u < -tolU || hit.u > 1.0 + tolU) continue
                    consider(hit.t)
                }
                is CutCurve.EllipticArc -> {
                    val e = ellipseData(b) ?: continue
                    val hits = lineEllipseHits(ax, ay, dx, dy, e)
                    for (h in hits) {
                        val tol = angleTolAt(e, h.theta, eps)
                        if (arcRelU(h.theta, e.start, e.sweep, tol) == null) continue
                        consider(h.t)
                    }
                }
            }
            if (!bestLen.isFinite()) return null
            val hitD = pt(ax + dx * bestT, ay + dy * bestT) ?: return null
            val oldEnd = if (side == Side.END) endP else startP
            val rep = if (side == Side.END) {
                resultOf(ax, ay, hitD.x.toDouble(), hitD.y.toDouble())
            } else {
                resultOf(hitD.x.toDouble(), hitD.y.toDouble(), bx, by)
            }
            return ExtCandidate(bestLen, rep, listOf(oldEnd, hitD))
        }
    }

    // ─── 矩形目标 ─────────────────────────────────────────

    private class RectGeom(
        private val rect: DrawingPrimitive.RectanglePrimitive,
        private val corners: List<Point2D>
    ) : Geom {
        override val source: DrawingPrimitive get() = rect
        override val closed: Boolean get() = true
        private val edgeLens = DoubleArray(4)
        private val cum = DoubleArray(5)
        private val total: Double
        private val cornerParams = DoubleArray(4)

        init {
            for (i in 0 until 4) {
                val a = corners[i]
                val b = corners[(i + 1) % 4]
                edgeLens[i] = dist(a, b)
                cum[i + 1] = cum[i] + edgeLens[i]
            }
            total = cum[4]
            for (i in 0 until 4) cornerParams[i] = if (total > 0.0) cum[i] / total else 0.0
        }

        private fun wrapS(s: Double): Double {
            var r = s % total
            if (r < 0.0) r += total
            if (r >= total) r -= total
            return r
        }

        private fun pointAtS(s: Double): Point2D {
            val r = wrapS(s)
            for (i in 0 until 4) {
                if (r <= cum[i + 1] || i == 3) {
                    val elen = edgeLens[i]
                    val t = if (elen > 0.0) ((r - cum[i]) / elen).coerceIn(0.0, 1.0) else 0.0
                    return edgePoint(i, t)
                }
            }
            return corners[0]
        }

        private fun edgePoint(i: Int, t: Double): Point2D {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val ax = a.x.toDouble(); val ay = a.y.toDouble()
            val bx = b.x.toDouble(); val by = b.y.toDouble()
            return Point2D((ax + (bx - ax) * t).toFloat(), (ay + (by - ay) * t).toFloat())
        }

        override fun pointAt(u: Double): Point2D = pointAtS(u * total)

        override fun nearestParam(p: Point2D): Double? {
            if (!p.x.isFinite() || !p.y.isFinite() || total <= 0.0) return null
            val px = p.x.toDouble(); val py = p.y.toDouble()
            var bestD2 = Double.POSITIVE_INFINITY
            var bestU = 0.0
            for (i in 0 until 4) {
                val a = corners[i]; val b = corners[(i + 1) % 4]
                val ax = a.x.toDouble(); val ay = a.y.toDouble()
                val ex = b.x.toDouble() - ax; val ey = b.y.toDouble() - ay
                val len2 = ex * ex + ey * ey
                if (len2 <= 0.0) continue
                var t = ((px - ax) * ex + (py - ay) * ey) / len2
                t = t.coerceIn(0.0, 1.0)
                val qx = ax + ex * t; val qy = ay + ey * t
                val d2 = (qx - px) * (qx - px) + (qy - py) * (qy - py)
                if (d2 < bestD2) {
                    bestD2 = d2
                    val s = cum[i] + t * edgeLens[i]
                    bestU = if (s >= total) 0.0 else s / total
                }
            }
            return if (bestU.isFinite()) bestU.coerceIn(0.0, 1.0 - 1e-12) else null
        }

        override fun collectCuts(boundaries: List<CutCurve>, eps: Double): List<Double> {
            if (total <= 0.0) return emptyList()
            val raw = ArrayList<CutPt>()
            for (i in 0 until 4) {
                val elen = edgeLens[i]
                if (elen <= 0.0) continue
                val a = corners[i]; val b = corners[(i + 1) % 4]
                val ax = a.x.toDouble(); val ay = a.y.toDouble()
                val dx = b.x.toDouble() - ax; val dy = b.y.toDouble() - ay
                val tolT = eps / elen
                val s0 = cum[i]
                for (bnd in boundaries) when (bnd) {
                    is CutCurve.Seg -> {
                        val hit = intersectLineWithSeg(
                            ax, ay, dx, dy,
                            bnd.a.x.toDouble(), bnd.a.y.toDouble(), bnd.b.x.toDouble(), bnd.b.y.toDouble()
                        ) ?: continue
                        val segLen = hypot(
                            bnd.b.x.toDouble() - bnd.a.x.toDouble(),
                            bnd.b.y.toDouble() - bnd.a.y.toDouble()
                        )
                        if (segLen <= 0.0) continue
                        val tolU = eps / segLen
                        if (hit.u < -tolU || hit.u > 1.0 + tolU) continue
                        if (hit.t < -tolT || hit.t > 1.0 + tolT) continue
                        val tc = hit.t.coerceIn(0.0, 1.0)
                        val p = edgePoint(i, tc)
                        val u = wrapUnit((s0 + tc * elen) / total)
                        raw += CutPt(u, p)
                    }
                    is CutCurve.EllipticArc -> {
                        val e = ellipseData(bnd) ?: continue
                        val hits = lineEllipseHits(ax, ay, dx, dy, e)
                        for (h in hits) {
                            if (h.t < -tolT || h.t > 1.0 + tolT) continue
                            val tol = angleTolAt(e, h.theta, eps)
                            if (arcRelU(h.theta, e.start, e.sweep, tol) == null) continue
                            val tc = h.t.coerceIn(0.0, 1.0)
                            val p = edgePoint(i, tc)
                            val u = wrapUnit((s0 + tc * elen) / total)
                            raw += CutPt(u, p)
                        }
                    }
                }
            }
            // 切点落在角点 epsLen 内合并到角点
            val snapped = ArrayList<CutPt>(raw.size)
            for (cp in raw) {
                var done = false
                for (j in 0 until 4) {
                    if (dist(cp.p, corners[j]) <= eps) {
                        snapped += CutPt(cornerParams[j], corners[j])
                        done = true
                        break
                    }
                }
                if (!done) snapped += cp
            }
            return dedupeClosed(snapped, eps) { pointAt(it) }
        }

        override fun trim(uClick: Double, cuts: List<Double>, eps: Double): TrimOutcome? {
            if (cuts.size < 2) return null
            val sorted = cuts.sorted()
            val idx = sorted.indexOfFirst { it >= uClick }
            val a: Double
            val b: Double
            when {
                idx < 0 -> { a = sorted.last(); b = sorted.first() + 1.0 }
                idx == 0 -> { a = sorted.last() - 1.0; b = sorted.first() }
                else -> { a = sorted[idx - 1]; b = sorted[idx] }
            }
            val removed = pathPointsBetween(a * total, b * total, eps)
            val compStart = b * total
            val compEnd = a * total + total
            val compLen = compEnd - compStart
            val reps = ArrayList<DrawingPrimitive>()
            if (compLen >= eps) {
                val pts = pathPointsBetween(compStart, compEnd, eps)
                if (pts.size >= 2) {
                    reps += DrawingPrimitive.FreehandPath(
                        points = pts,
                        isClosed = false,
                        color = rect.color,
                        strokeWidth = rect.strokeWidth,
                        layerId = rect.layerId,
                        lineStyle = rect.lineStyle,
                        lineScaleFactor = rect.lineScaleFactor,
                        sharpCorners = pts.indices.toSet()
                    )
                }
            }
            return TrimOutcome(reps, removed)
        }

        /** 沿矩形环从 fromS 走到 toS（世界弧长参数，可跨 0，fromS < toS，长度 ≤ total）的折线采样。 */
        private fun pathPointsBetween(fromS: Double, toS: Double, eps: Double): List<Point2D> {
            val out = ArrayList<Point2D>()
            fun add(p: Point2D) {
                if (out.isEmpty() || dist(out.last(), p) > eps) out += p
            }
            add(pointAtS(fromS))
            val k0 = kotlin.math.floor(fromS / total).toInt() - 1
            val k1 = kotlin.math.ceil(toS / total).toInt() + 1
            val mids = ArrayList<Double>()
            for (k in k0..k1) {
                for (j in 0 until 4) {
                    val pos = cum[j] + k * total
                    if (pos > fromS + eps && pos < toS - eps) mids += pos
                }
            }
            mids.sort()
            for (pos in mids) add(pointAtS(pos))
            val endP = pointAtS(toS)
            if (out.isEmpty() || dist(out.last(), endP) > eps) {
                out += endP
            } else if (out.size == 1) {
                out += endP
            }
            return out
        }
    }

    // ─── 圆 / 椭圆目标 ─────────────────────────────────────

    private class CircleGeom(
        private val circle: DrawingPrimitive.CirclePrimitive,
        private val e: EllipseData
    ) : Geom {
        override val source: DrawingPrimitive get() = circle
        override val closed: Boolean get() = true

        override fun pointAt(u: Double): Point2D = ellipsePoint(e, u * TWO_PI_D)

        override fun nearestParam(p: Point2D): Double? {
            val theta = ellipseAngleOf(e, p) ?: return null
            val u = normalizeAngleD(theta) / TWO_PI_D
            if (!u.isFinite()) return null
            return u.coerceIn(0.0, 1.0 - 1e-12)
        }

        override fun collectCuts(boundaries: List<CutCurve>, eps: Double): List<Double> {
            val raw = collectEllipseRaw(e, boundaries, eps)
            return dedupeClosed(raw, eps) { pointAt(it) }
        }

        override fun trim(uClick: Double, cuts: List<Double>, eps: Double): TrimOutcome? {
            if (cuts.size < 2) return null
            val sorted = cuts.sorted()
            val idx = sorted.indexOfFirst { it >= uClick }
            val a: Double
            val b: Double
            when {
                idx < 0 -> { a = sorted.last(); b = sorted.first() + 1.0 }
                idx == 0 -> { a = sorted.last() - 1.0; b = sorted.first() }
                else -> { a = sorted[idx - 1]; b = sorted[idx] }
            }
            val removed = sampleEllipseRange(e, a * TWO_PI_D, b * TWO_PI_D)
            val compStart = normalizeAngleD(b * TWO_PI_D)
            val compSweep = (a + 1.0 - b) * TWO_PI_D
            val reps = ArrayList<DrawingPrimitive>()
            if (compSweep > 0.0 && compSweep < TWO_PI_D + 1e-9) {
                val arcLen = arcLengthBetween(e, compStart, compSweep)
                if (arcLen.isFinite() && arcLen >= eps) {
                    val result = arcFromCircle(circle, e, compStart, compSweep)
                    if (result != null) reps += result
                }
            }
            return TrimOutcome(reps, removed)
        }
    }

    // ─── 圆弧目标 ─────────────────────────────────────────

    private class ArcGeom(
        private val arc: DrawingPrimitive.ArcPrimitive,
        private val e: EllipseData
    ) : Geom {
        override val source: DrawingPrimitive get() = arc
        override val closed: Boolean get() = false
        private val startP = pointAt(0.0)
        private val endP = pointAt(1.0)

        override fun pointAt(u: Double): Point2D =
            ellipsePoint(e, e.start + e.sweep * u)

        override fun nearestParam(p: Point2D): Double? {
            val theta = ellipseAngleOf(e, p) ?: return null
            val absS = abs(e.sweep)
            if (absS <= 0.0) return 0.0
            val rel = if (e.sweep > 0.0) wrapPosD(theta - e.start) else wrapPosD(e.start - theta)
            if (rel <= absS + 1e-9) return (rel / absS).coerceIn(0.0, 1.0)
            if (rel >= TWO_PI_D - 1e-9) return 0.0
            val dStart = abs(shortestAngleD(theta - e.start))
            val dEnd = abs(shortestAngleD(theta - (e.start + e.sweep)))
            return if (dStart <= dEnd) 0.0 else 1.0
        }

        override fun hitParam(p: Point2D, eps: Double): Double? {
            val theta = ellipseAngleOf(e, p) ?: return null
            val absS = abs(e.sweep)
            if (absS <= 0.0) return 0.0
            val tol = max(1e-6, eps / max(1e-6, ellipseSpeed(e, theta)))
            val rel = if (e.sweep > 0.0) wrapPosD(theta - e.start) else wrapPosD(e.start - theta)
            if (!rel.isFinite()) return null
            if (rel <= absS + tol) return (rel / absS).coerceIn(0.0, 1.0)
            if (rel >= TWO_PI_D - tol) return 0.0
            return null
        }

        override fun collectCuts(boundaries: List<CutCurve>, eps: Double): List<Double> {
            val raw = collectEllipseRaw(e, boundaries, eps)
            return dedupeOpen(raw, eps, startP, endP) { pointAt(it) }
        }

        override fun trim(uClick: Double, cuts: List<Double>, eps: Double): TrimOutcome? {
            if (cuts.isEmpty()) return null
            val params = ArrayList<Double>(cuts.size + 2)
            params += 0.0
            params += cuts.sorted()
            params += 1.0
            var k = -1
            for (i in 0 until params.size - 1) {
                if (uClick >= params[i] && uClick <= params[i + 1]) { k = i; break }
            }
            if (k < 0) return null
            val a = params[k]
            val b = params[k + 1]
            val removed = sampleEllipseRange(
                e, e.start + e.sweep * a, e.start + e.sweep * b
            )
            val reps = ArrayList<DrawingPrimitive>()
            fun addPiece(fromU: Double, toU: Double) {
                val dTheta = e.sweep * (toU - fromU)
                if (!dTheta.isFinite() || abs(dTheta) <= 1e-12) return
                val len = arcLengthBetween(e, e.start + e.sweep * fromU, dTheta)
                if (!len.isFinite() || len < eps) return
                val piece = arcFromTemplate(arc, e, e.start + e.sweep * fromU, dTheta)
                if (piece != null) reps += piece
            }
            when {
                k == 0 -> addPiece(b, 1.0)
                k == params.size - 2 -> addPiece(0.0, a)
                else -> {
                    addPiece(0.0, a)
                    addPiece(b, 1.0)
                }
            }
            return TrimOutcome(reps, removed)
        }

        override fun bestExtension(side: Side, boundaries: List<CutCurve>, eps: Double): ExtCandidate? {
            val absSweep = abs(e.sweep)
            if (!absSweep.isFinite() || absSweep <= 0.0) return null
            if (absSweep >= TWO_PI_D - FULL_TURN_EPS_D) return null
            val sgn = if (e.sweep > 0.0) 1.0 else -1.0
            val anchor = if (side == Side.END) e.start + e.sweep else e.start
            val dirSign = if (side == Side.END) sgn else -sgn
            var bestDelta = 0.0
            var bestLen = Double.POSITIVE_INFINITY

            fun consider(theta: Double) {
                if (!theta.isFinite()) return
                val delta = wrapPosD(dirSign * (theta - anchor))
                if (!delta.isFinite() || delta <= 1e-12) return
                if (absSweep + delta >= TWO_PI_D - FULL_TURN_EPS_D) return
                val extLen = arcLengthBetween(e, anchor, dirSign * delta)
                if (!extLen.isFinite() || extLen <= eps) return
                if (extLen < bestLen) {
                    bestLen = extLen
                    bestDelta = delta
                }
            }

            for (b in boundaries) when (b) {
                is CutCurve.Seg -> {
                    val sx = b.a.x.toDouble(); val sy = b.a.y.toDouble()
                    val dx = b.b.x.toDouble() - sx; val dy = b.b.y.toDouble() - sy
                    val segLen = hypot(dx, dy)
                    if (segLen <= 0.0) continue
                    val hits = lineEllipseHits(sx, sy, dx, dy, e)
                    val tolU = eps / segLen
                    for (h in hits) {
                        if (h.t < -tolU || h.t > 1.0 + tolU) continue
                        consider(h.theta)
                    }
                }
                is CutCurve.EllipticArc -> {
                    val e2 = ellipseData(b) ?: continue
                    val hits = ellipseEllipseHits(e, e2, eps)
                    for (h in hits) {
                        val tol = angleTolAt(e2, h.theta2, eps)
                        if (arcRelU(h.theta2, e2.start, e2.sweep, tol) == null) continue
                        consider(h.theta1)
                    }
                }
            }
            if (!bestLen.isFinite()) return null
            val newStart = if (side == Side.START) e.start - sgn * bestDelta else e.start
            val newSweep = e.sweep + sgn * bestDelta
            if (!newStart.isFinite() || !newSweep.isFinite()) return null
            if (abs(newSweep) >= TWO_PI_D - FULL_TURN_EPS_D) return null
            val result = arcFromTemplate(arc, e, newStart, newSweep) ?: return null
            val added = sampleEllipseRange(e, anchor, anchor + dirSign * bestDelta)
            return ExtCandidate(bestLen, result, added)
        }
    }

    // ─── 手绘目标 ─────────────────────────────────────────

    /** 手绘源段：直线（cubic == null）或 Catmull-Rom 三次段（cubic = [p0,c1,c2,p3] 各 x/y）。 */
    private class FreehandSeg(
        val index: Int,
        val a: Point2D,
        val b: Point2D,
        val cubic: DoubleArray?
    ) {
        fun eval(t: Double): Point2D {
            val c = cubic
            if (c == null) {
                return Point2D(
                    (a.x.toDouble() + (b.x.toDouble() - a.x.toDouble()) * t).toFloat(),
                    (a.y.toDouble() + (b.y.toDouble() - a.y.toDouble()) * t).toFloat()
                )
            }
            val u = 1.0 - t
            val x01 = u * c[0] + t * c[2]; val y01 = u * c[1] + t * c[3]
            val x12 = u * c[2] + t * c[4]; val y12 = u * c[3] + t * c[5]
            val x23 = u * c[4] + t * c[6]; val y23 = u * c[5] + t * c[7]
            val x012 = u * x01 + t * x12; val y012 = u * y01 + t * y12
            val x123 = u * x12 + t * x23; val y123 = u * y12 + t * y23
            return Point2D(
                (u * x012 + t * x123).toFloat(),
                (u * y012 + t * y123).toFloat()
            )
        }
    }

    /** 手绘折线化叶子：折线 a→b 对应源段 segIdx 的 t0..t1（de Casteljau 细分参数范围）。 */
    private class FreehandLeaf(
        val a: Point2D,
        val b: Point2D,
        val segIdx: Int,
        val t0: Double,
        val t1: Double
    )

    private class FreehandPiece(
        val points: List<Point2D>,
        val sharp: Set<Int>
    )

    private class FreehandGeom(
        private val freehand: DrawingPrimitive.FreehandPath,
        private val flattenTol: Float
    ) : Geom {
        override val source: DrawingPrimitive get() = freehand
        private val pts: List<Point2D> = freehand.points
        private val n: Int = pts.size
        private val ring: Boolean = n >= 3 && (freehand.isClosed || isClosedFreehandPath(freehand))
        override val closed: Boolean get() = ring
        private val origSharp: Set<Int> = freehand.sharpCorners
        private val segByIndex: Array<FreehandSeg?> = arrayOfNulls(n)
        private val tolD: Double
        private val leaves: List<FreehandLeaf>
        private val cum: DoubleArray
        private val total: Double

        init {
            tolD = if (flattenTol.isFinite() && flattenTol > 0f) flattenTol.toDouble()
            else FREEHAND_FLATTEN_TOL.toDouble()
            val segs = buildSegs()
            for (s in segs) segByIndex[s.index] = s
            leaves = buildLeaves(segs)
            cum = DoubleArray(leaves.size + 1)
            for (i in leaves.indices) cum[i + 1] = cum[i] + dist(leaves[i].a, leaves[i].b)
            total = cum[leaves.size]
        }

        val isEmpty: Boolean get() = leaves.isEmpty() || total <= 0.0

        // ── 源段与折线化 ──

        private fun buildSegs(): List<FreehandSeg> {
            val out = ArrayList<FreehandSeg>()
            if (n < 2) return out
            if (ring) {
                for (i in 0 until n) {
                    val dest = (i + 1) % n
                    val a = pts[i]; val b = pts[dest]
                    if (!isFinitePoint(a) || !isFinitePoint(b) ||
                        dist(a, b) <= FREEHAND_MIN_SEG_LEN
                    ) continue
                    val straight = i in origSharp || dest in origSharp
                    val cubic = if (straight) null else cubicFor(
                        a, b, pts[(i - 1 + n) % n], pts[(i + 2) % n]
                    )
                    out += FreehandSeg(i, a, b, cubic)
                }
            } else {
                for (i in 0 until n - 1) {
                    val a = pts[i]; val b = pts[i + 1]
                    if (!isFinitePoint(a) || !isFinitePoint(b) ||
                        dist(a, b) <= FREEHAND_MIN_SEG_LEN
                    ) continue
                    val smooth = i in 1 until n - 2 && i !in origSharp && (i + 1) !in origSharp
                    val cubic = if (smooth) cubicFor(a, b, pts[i - 1], pts[i + 2]) else null
                    out += FreehandSeg(i, a, b, cubic)
                }
            }
            return out
        }

        private fun cubicFor(a: Point2D, b: Point2D, p0: Point2D, p3: Point2D): DoubleArray? {
            if (!isFinitePoint(p0) || !isFinitePoint(p3)) return null
            val cp = FloatArray(4)
            catmullRomControlPoints(p0.x, p0.y, a.x, a.y, b.x, b.y, p3.x, p3.y, cp)
            for (v in cp) if (!v.isFinite()) return null
            return doubleArrayOf(
                a.x.toDouble(), a.y.toDouble(),
                cp[0].toDouble(), cp[1].toDouble(),
                cp[2].toDouble(), cp[3].toDouble(),
                b.x.toDouble(), b.y.toDouble()
            )
        }

        private fun buildLeaves(segs: List<FreehandSeg>): List<FreehandLeaf> {
            val out = ArrayList<FreehandLeaf>()
            for (s in segs) {
                val c = s.cubic
                if (c == null) {
                    out += FreehandLeaf(s.a, s.b, s.index, 0.0, 1.0)
                    continue
                }
                fun emitLeaf(
                    x0: Double, y0: Double, x3: Double, y3: Double,
                    t0: Double, t1: Double
                ) {
                    val pa = pt(x0, y0) ?: return
                    val pb = pt(x3, y3) ?: return
                    if (dist(pa, pb) <= FREEHAND_MIN_SEG_LEN) return
                    out += FreehandLeaf(pa, pb, s.index, t0, t1)
                }
                fun flatten(
                    x0: Double, y0: Double, x1: Double, y1: Double,
                    x2: Double, y2: Double, x3: Double, y3: Double,
                    t0: Double, t1: Double, depth: Int
                ) {
                    if (depth >= FREEHAND_MAX_SUBDIV_DEPTH ||
                        cubicFlatness(x0, y0, x1, y1, x2, y2, x3, y3) <= tolD
                    ) {
                        emitLeaf(x0, y0, x3, y3, t0, t1)
                        return
                    }
                    val x01 = (x0 + x1) * 0.5; val y01 = (y0 + y1) * 0.5
                    val x12 = (x1 + x2) * 0.5; val y12 = (y1 + y2) * 0.5
                    val x23 = (x2 + x3) * 0.5; val y23 = (y2 + y3) * 0.5
                    val x012 = (x01 + x12) * 0.5; val y012 = (y01 + y12) * 0.5
                    val x123 = (x12 + x23) * 0.5; val y123 = (y12 + y23) * 0.5
                    val xm = (x012 + x123) * 0.5; val ym = (y012 + y123) * 0.5
                    val tm = (t0 + t1) * 0.5
                    flatten(x0, y0, x01, y01, x012, y012, xm, ym, t0, tm, depth + 1)
                    flatten(xm, ym, x123, y123, x23, y23, x3, y3, tm, t1, depth + 1)
                }
                flatten(c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], 0.0, 1.0, 0)
            }
            return out
        }

        // ── 路径参数（扁平折线按长度归一 u∈[0,1]）──

        private fun wrapLength(s: Double, totalLen: Double): Double {
            if (!s.isFinite() || totalLen <= 0.0) return 0.0
            var r = s % totalLen
            if (r < 0.0) r += totalLen
            if (r >= totalLen) r -= totalLen
            return r
        }

        private fun locate(sIn: Double): Pair<Int, Double> {
            if (leaves.isEmpty() || total <= 0.0) return -1 to 0.0
            val s = if (ring) wrapLength(sIn, total) else sIn.coerceIn(0.0, total)
            var lo = 0
            var hi = leaves.size - 1
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (s <= cum[mid + 1]) hi = mid else lo = mid + 1
            }
            val len = cum[lo + 1] - cum[lo]
            val frac = if (len > 0.0) ((s - cum[lo]) / len).coerceIn(0.0, 1.0) else 0.0
            return lo to frac
        }

        override fun pointAt(u: Double): Point2D {
            val (li, frac) = locate(u * total)
            if (li < 0) return Point2D(Float.NaN, Float.NaN)
            val l = leaves[li]
            val ax = l.a.x.toDouble(); val ay = l.a.y.toDouble()
            val bx = l.b.x.toDouble(); val by = l.b.y.toDouble()
            return Point2D(
                (ax + (bx - ax) * frac).toFloat(),
                (ay + (by - ay) * frac).toFloat()
            )
        }

        private fun nearestInfo(p: Point2D): Pair<Double, Double>? {
            if (leaves.isEmpty() || total <= 0.0 || !isFinitePoint(p)) return null
            val px = p.x.toDouble(); val py = p.y.toDouble()
            var bestD2 = Double.POSITIVE_INFINITY
            var bestLi = -1
            var bestFrac = 0.0
            for (i in leaves.indices) {
                val l = leaves[i]
                val ax = l.a.x.toDouble(); val ay = l.a.y.toDouble()
                val dx = l.b.x.toDouble() - ax; val dy = l.b.y.toDouble() - ay
                val len2 = dx * dx + dy * dy
                if (len2 <= 0.0) continue
                val raw = ((px - ax) * dx + (py - ay) * dy) / len2
                val t = if (!raw.isFinite()) 0.0 else raw.coerceIn(0.0, 1.0)
                val qx = ax + dx * t; val qy = ay + dy * t
                val ex = qx - px; val ey = qy - py
                val d2 = ex * ex + ey * ey
                if (d2 < bestD2) {
                    bestD2 = d2
                    bestLi = i
                    bestFrac = t
                }
            }
            if (bestLi < 0) return null
            val len = cum[bestLi + 1] - cum[bestLi]
            val s = cum[bestLi] + bestFrac * len
            val uRaw = s / total
            val u = if (ring) wrapUnit(uRaw) else uRaw.coerceIn(0.0, 1.0)
            if (!u.isFinite()) return null
            return u to sqrt(bestD2)
        }

        override fun nearestParam(p: Point2D): Double? = nearestInfo(p)?.first

        override fun hitParam(p: Point2D, eps: Double): Double? {
            val info = nearestInfo(p) ?: return null
            if (info.second > eps) return null
            return info.first
        }

        // ── 切点收集（叶子折线 × 边界 Seg / EllipticArc，与 3b-1 折线化一致）──

        override fun collectCuts(boundaries: List<CutCurve>, eps: Double): List<Double> {
            if (leaves.isEmpty() || total <= 0.0) return emptyList()
            val raw = ArrayList<CutPt>()
            val startP = pointAt(0.0)
            val endP = pointAt(1.0)
            for (i in leaves.indices) {
                val leaf = leaves[i]
                val len = cum[i + 1] - cum[i]
                if (len <= 0.0) continue
                val ax = leaf.a.x.toDouble(); val ay = leaf.a.y.toDouble()
                val dx = leaf.b.x.toDouble() - ax; val dy = leaf.b.y.toDouble() - ay
                val tolT = eps / len
                for (b in boundaries) when (b) {
                    is CutCurve.Seg -> {
                        val hit = intersectLineWithSeg(
                            ax, ay, dx, dy,
                            b.a.x.toDouble(), b.a.y.toDouble(),
                            b.b.x.toDouble(), b.b.y.toDouble()
                        ) ?: continue
                        val segLen = hypot(
                            b.b.x.toDouble() - b.a.x.toDouble(),
                            b.b.y.toDouble() - b.a.y.toDouble()
                        )
                        if (segLen <= 0.0) continue
                        val tolU = eps / segLen
                        if (hit.u < -tolU || hit.u > 1.0 + tolU) continue
                        if (hit.t < -tolT || hit.t > 1.0 + tolT) continue
                        val tc = hit.t.coerceIn(0.0, 1.0)
                        val s = cum[i] + tc * len
                        val u = if (ring) wrapUnit(s / total) else (s / total).coerceIn(0.0, 1.0)
                        raw += CutPt(u, pointAt(u))
                    }
                    is CutCurve.EllipticArc -> {
                        val e = ellipseData(b) ?: continue
                        val hits = lineEllipseHits(ax, ay, dx, dy, e)
                        for (h in hits) {
                            if (h.t < -tolT || h.t > 1.0 + tolT) continue
                            val tol = angleTolAt(e, h.theta, eps)
                            if (arcRelU(h.theta, e.start, e.sweep, tol) == null) continue
                            val tc = h.t.coerceIn(0.0, 1.0)
                            val s = cum[i] + tc * len
                            val u = if (ring) wrapUnit(s / total) else (s / total).coerceIn(0.0, 1.0)
                            raw += CutPt(u, pointAt(u))
                        }
                    }
                }
            }
            return if (ring) {
                dedupeClosedUnit(raw, eps) { pointAt(it) }
            } else {
                dedupeOpen(raw, eps, startP, endP) { pointAt(it) }
            }
        }

        // ── 源段坐标 p（段号 + 段内参数 t）与重建 ──

        private fun isVertexP(p: Double): Boolean = abs(p - round(p)) <= 1e-9

        private fun modIndex(v: Int): Int {
            if (!ring) return v
            var r = v % n
            if (r < 0) r += n
            return r
        }

        private fun locAtP(u: Double): Double {
            val (li, frac) = locate(u * total)
            if (li < 0) return 0.0
            val leaf = leaves[li]
            val t = leaf.t0 + frac * (leaf.t1 - leaf.t0)
            return when {
                t <= FREEHAND_VERTEX_T_EPS -> leaf.segIdx.toDouble()
                t >= 1.0 - FREEHAND_VERTEX_T_EPS -> (leaf.segIdx + 1).toDouble()
                else -> leaf.segIdx + t
            }
        }

        private fun fallbackSegPoint(unwrappedSeg: Int, t: Double): Point2D {
            val v0 = modIndex(unwrappedSeg)
            val v1 = modIndex(unwrappedSeg + 1)
            val a = pts.getOrNull(v0)
            val b = pts.getOrNull(v1)
            if (a == null || b == null) return Point2D(Float.NaN, Float.NaN)
            val x = a.x.toDouble() + (b.x.toDouble() - a.x.toDouble()) * t
            val y = a.y.toDouble() + (b.y.toDouble() - a.y.toDouble()) * t
            return Point2D(x.toFloat(), y.toFloat())
        }

        private fun evalSegAt(unwrappedSeg: Int, t: Double): Point2D {
            val segIdx = modIndex(unwrappedSeg)
            val seg = segByIndex.getOrNull(segIdx)
            return seg?.eval(t) ?: fallbackSegPoint(unwrappedSeg, t)
        }

        private fun pointAtP(p: Double): Point2D {
            if (isVertexP(p)) {
                val v = modIndex(round(p).toInt())
                return pts.getOrNull(v) ?: Point2D(Float.NaN, Float.NaN)
            }
            val k = floor(p).toInt()
            return evalSegAt(k, p - k)
        }

        private fun cubicLeft(c: DoubleArray, t: Double): DoubleArray {
            val u = 1.0 - t
            val x01 = u * c[0] + t * c[2]; val y01 = u * c[1] + t * c[3]
            val x12 = u * c[2] + t * c[4]; val y12 = u * c[3] + t * c[5]
            val x23 = u * c[4] + t * c[6]; val y23 = u * c[5] + t * c[7]
            val x012 = u * x01 + t * x12; val y012 = u * y01 + t * y12
            val x123 = u * x12 + t * x23; val y123 = u * y12 + t * y23
            val xm = u * x012 + t * x123; val ym = u * y012 + t * y123
            return doubleArrayOf(c[0], c[1], x01, y01, x012, y012, xm, ym)
        }

        private fun cubicRight(c: DoubleArray, t: Double): DoubleArray {
            val u = 1.0 - t
            val x01 = u * c[0] + t * c[2]; val y01 = u * c[1] + t * c[3]
            val x12 = u * c[2] + t * c[4]; val y12 = u * c[3] + t * c[5]
            val x23 = u * c[4] + t * c[6]; val y23 = u * c[5] + t * c[7]
            val x012 = u * x01 + t * x12; val y012 = u * y01 + t * y12
            val x123 = u * x12 + t * x23; val y123 = u * y12 + t * y23
            val xm = u * x012 + t * x123; val ym = u * y012 + t * y123
            return doubleArrayOf(xm, ym, x123, y123, x23, y23, c[6], c[7])
        }

        private fun cubicSubRange(c: DoubleArray, t0In: Double, t1In: Double): DoubleArray? {
            val t0 = t0In.coerceIn(0.0, 1.0)
            val t1 = t1In.coerceIn(0.0, 1.0)
            if (t1 <= t0 + 1e-12) return null
            var sub = c
            if (t0 > 0.0) sub = cubicRight(sub, t0)
            if (t1 < 1.0) {
                val denom = 1.0 - t0
                if (denom <= 0.0) return null
                val local = ((t1 - t0) / denom).coerceIn(0.0, 1.0)
                sub = cubicLeft(sub, local)
            }
            return sub
        }

        private fun sampleCubicInterior(sub: DoubleArray, tol: Double): List<Point2D> {
            val out = ArrayList<Point2D>()
            fun rec(c: DoubleArray, depth: Int) {
                if (depth >= FREEHAND_MAX_SUBDIV_DEPTH ||
                    cubicFlatness(c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7]) <= tol
                ) return
                val left = cubicLeft(c, 0.5)
                val right = cubicRight(c, 0.5)
                rec(left, depth + 1)
                val mid = pt(left[6], left[7])
                if (mid != null) out += mid
                rec(right, depth + 1)
            }
            rec(sub, 0)
            return out
        }

        /** 被剪区间 [pA,pB] 按 flattenTol 采样的折线（世界坐标，含首尾）。 */
        private fun sampleRangePreview(pA: Double, pB: Double): List<Point2D> {
            val out = ArrayList<Point2D>()
            fun add(p: Point2D?) {
                if (p == null || !isFinitePoint(p)) return
                if (out.isNotEmpty() && dist(out.last(), p) <= FREEHAND_MIN_SEG_LEN) return
                out += p
            }
            if (!pA.isFinite() || !pB.isFinite()) return out
            if (pB <= pA + 1e-12) {
                add(pointAtP(pA))
                return out
            }
            val startSeg: Int
            val startT: Double
            if (isVertexP(pA)) {
                startSeg = round(pA).toInt(); startT = 0.0
            } else {
                val k = floor(pA).toInt()
                startSeg = k; startT = pA - k
            }
            val endSeg: Int
            val endT: Double
            if (isVertexP(pB)) {
                endSeg = round(pB).toInt() - 1; endT = 1.0
            } else {
                val k = floor(pB).toInt()
                endSeg = k; endT = pB - k
            }
            for (k in startSeg..endSeg) {
                val t0 = if (k == startSeg) startT else 0.0
                val t1 = if (k == endSeg) endT else 1.0
                if (t1 <= t0 + 1e-12) continue
                add(evalSegAt(k, t0))
                val segIdx = modIndex(k)
                val cubic = segByIndex.getOrNull(segIdx)?.cubic
                if (cubic != null) {
                    val sub = cubicSubRange(cubic, t0, t1)
                    if (sub != null) {
                        for (q in sampleCubicInterior(sub, tolD)) add(q)
                    }
                }
                add(evalSegAt(k, t1))
            }
            return out
        }

        private fun rangeLength(pA: Double, pB: Double): Double {
            val sampled = sampleRangePreview(pA, pB)
            if (sampled.size < 2) return 0.0
            var len = 0.0
            for (i in 1 until sampled.size) len += dist(sampled[i - 1], sampled[i])
            return len
        }

        /**
         * 保留区间 [pA,pB]（闭合可跨段号 n wrap）→ 新点列 + sharp 重映射。
         * 原始顶点保留其原 sharp 标记；新切口端点由 markStartSharp / markEndSharp 标 sharp。
         */
        private fun traceKeptRange(
            pA: Double,
            pB: Double,
            markStartSharp: Boolean,
            markEndSharp: Boolean
        ): FreehandPiece {
            val out = ArrayList<Point2D>()
            val sharpSet = HashSet<Int>()
            fun addPoint(p: Point2D, sharpFlag: Boolean) {
                if (!isFinitePoint(p)) return
                if (out.isNotEmpty() && dist(out.last(), p) <= FREEHAND_MIN_SEG_LEN) {
                    if (sharpFlag) sharpSet += out.lastIndex
                    return
                }
                out += p
                if (sharpFlag) sharpSet += out.lastIndex
            }
            fun addOriginal(unwrappedVertex: Int, extraSharp: Boolean = false) {
                val idx = modIndex(unwrappedVertex)
                val v = pts.getOrNull(idx) ?: return
                addPoint(v, idx in origSharp || extraSharp)
            }
            fun addSamples(unwrappedSeg: Int, t0: Double, t1: Double) {
                if (t1 <= t0 + 1e-12) return
                val segIdx = modIndex(unwrappedSeg)
                val cubic = segByIndex.getOrNull(segIdx)?.cubic ?: return
                val sub = cubicSubRange(cubic, t0, t1) ?: return
                for (q in sampleCubicInterior(sub, tolD)) addPoint(q, false)
            }
            if (!pA.isFinite() || !pB.isFinite() || pB < pA) {
                return FreehandPiece(emptyList(), emptySet())
            }
            if (pB <= pA + 1e-12) {
                addPoint(pointAtP(pA), markStartSharp || markEndSharp)
                return FreehandPiece(out, sharpSet)
            }
            val startVertex: Int? = if (isVertexP(pA)) round(pA).toInt() else null
            val endVertex: Int? = if (isVertexP(pB)) round(pB).toInt() else null
            val kA = floor(pA).toInt()
            val tA = pA - kA
            val kB = floor(pB).toInt()
            val tB = pB - kB
            var cv: Int
            if (startVertex != null) {
                val idx = modIndex(startVertex)
                val v = pts.getOrNull(idx)
                if (v == null) return FreehandPiece(emptyList(), emptySet())
                addPoint(v, idx in origSharp || markStartSharp)
                cv = startVertex
            } else {
                addPoint(evalSegAt(kA, tA), markStartSharp)
                if (endVertex == null && kB == kA) {
                    if (tB > tA + 1e-12) {
                        addSamples(kA, tA, tB)
                        addPoint(evalSegAt(kA, tB), markEndSharp)
                    }
                    return FreehandPiece(out, sharpSet)
                }
                addSamples(kA, tA, 1.0)
                cv = kA + 1
                addOriginal(cv)
            }
            if (endVertex != null) {
                var v = cv + 1
                while (v <= endVertex) {
                    addOriginal(v)
                    v++
                }
                if (markEndSharp && out.isNotEmpty()) sharpSet += out.lastIndex
            } else {
                if (kB < cv) return FreehandPiece(out, sharpSet)
                var v = cv + 1
                while (v <= kB) {
                    addOriginal(v)
                    v++
                }
                addSamples(kB, 0.0, tB)
                addPoint(evalSegAt(kB, tB), markEndSharp)
            }
            return FreehandPiece(out, sharpSet)
        }

        private fun makeResult(piece: FreehandPiece): DrawingPrimitive.FreehandPath =
            DrawingPrimitive.FreehandPath(
                points = piece.points,
                isClosed = false,
                color = freehand.color,
                strokeWidth = freehand.strokeWidth,
                layerId = freehand.layerId,
                lineStyle = freehand.lineStyle,
                lineScaleFactor = freehand.lineScaleFactor,
                sharpCorners = piece.sharp
            )

        // ── EX：开放手绘从端点沿末/首非零段方向出射线，与边界求最近交点 ──

        private fun unitDirection(from: Point2D, awayFrom: Point2D): DoubleArray? {
            val dx = from.x.toDouble() - awayFrom.x.toDouble()
            val dy = from.y.toDouble() - awayFrom.y.toDouble()
            val len = hypot(dx, dy)
            if (!len.isFinite() || len <= 0.0) return null
            return doubleArrayOf(dx / len, dy / len)
        }

        /** 末端方向 = last - prev：从后往前找第一个与末点不同的点，返回单位方向。 */
        private fun endDirection(): DoubleArray? {
            if (n < 2) return null
            val last = pts[n - 1]
            if (!isFinitePoint(last)) return null
            for (j in n - 2 downTo 0) {
                val p = pts[j]
                if (isFinitePoint(p) && dist(p, last) > FREEHAND_MIN_SEG_LEN) {
                    return unitDirection(last, p)
                }
            }
            return null
        }

        /** 起端方向 = first - second：从前往后找第一个与首点不同的点，返回单位方向。 */
        private fun startDirection(): DoubleArray? {
            if (n < 2) return null
            val first = pts[0]
            if (!isFinitePoint(first)) return null
            for (j in 1 until n) {
                val p = pts[j]
                if (isFinitePoint(p) && dist(first, p) > FREEHAND_MIN_SEG_LEN) {
                    return unitDirection(first, p)
                }
            }
            return null
        }

        override fun bestExtension(side: Side, boundaries: List<CutCurve>, eps: Double): ExtCandidate? {
            if (ring || leaves.isEmpty() || total <= 0.0) return null
            val origin = if (side == Side.END) pts[n - 1] else pts[0]
            if (!isFinitePoint(origin)) return null
            val dir = if (side == Side.END) endDirection() else startDirection()
            if (dir == null) return null
            val ax = origin.x.toDouble(); val ay = origin.y.toDouble()
            val ux = dir[0]; val uy = dir[1]
            var bestLen = Double.POSITIVE_INFINITY
            var bestQ: Point2D? = null

            fun consider(t: Double) {
                if (!t.isFinite() || t <= eps) return
                if (t < bestLen) {
                    val q = pt(ax + ux * t, ay + uy * t) ?: return
                    bestLen = t
                    bestQ = q
                }
            }
            for (b in boundaries) when (b) {
                is CutCurve.Seg -> {
                    val hit = intersectLineWithSeg(
                        ax, ay, ux, uy,
                        b.a.x.toDouble(), b.a.y.toDouble(),
                        b.b.x.toDouble(), b.b.y.toDouble()
                    ) ?: continue
                    val segLen = hypot(
                        b.b.x.toDouble() - b.a.x.toDouble(),
                        b.b.y.toDouble() - b.a.y.toDouble()
                    )
                    if (segLen <= 0.0) continue
                    val tolU = eps / segLen
                    if (hit.u < -tolU || hit.u > 1.0 + tolU) continue
                    consider(hit.t)
                }
                is CutCurve.EllipticArc -> {
                    val e = ellipseData(b) ?: continue
                    val hits = lineEllipseHits(ax, ay, ux, uy, e)
                    for (h in hits) {
                        val tol = angleTolAt(e, h.theta, eps)
                        if (arcRelU(h.theta, e.start, e.sweep, tol) == null) continue
                        consider(h.t)
                    }
                }
            }
            val q = bestQ ?: return null
            if (!bestLen.isFinite()) return null

            val oldEnd: Point2D
            val newPoints: List<Point2D>
            val newSharp: Set<Int>
            if (side == Side.END) {
                oldEnd = pts[n - 1]
                newPoints = pts + q
                newSharp = HashSet<Int>(origSharp).apply {
                    add(n - 2)
                    add(n - 1)
                    add(n)
                }
            } else {
                oldEnd = pts[0]
                newPoints = listOf(q) + pts
                newSharp = HashSet<Int>().apply {
                    for (i in origSharp) add(i + 1)
                    add(0)
                    add(1)
                    add(2)
                }
            }
            val replacement = DrawingPrimitive.FreehandPath(
                points = newPoints,
                isClosed = false,
                color = freehand.color,
                strokeWidth = freehand.strokeWidth,
                layerId = freehand.layerId,
                lineStyle = freehand.lineStyle,
                lineScaleFactor = freehand.lineScaleFactor,
                sharpCorners = newSharp
            )
            return ExtCandidate(bestLen, replacement, listOf(oldEnd, q))
        }

        override fun trim(uClick: Double, cuts: List<Double>, eps: Double): TrimOutcome? {
            if (!uClick.isFinite()) return null
            val sortedCuts = cuts.filter { it.isFinite() }.sorted()
            if (sortedCuts.isEmpty()) return null
            if (!ring) {
                if (n < 2) return null
                val endP = (n - 1).toDouble()
                val params = ArrayList<Double>(sortedCuts.size + 2)
                params += 0.0
                params += sortedCuts
                params += 1.0
                var k = -1
                for (i in 0 until params.size - 1) {
                    if (uClick >= params[i] && uClick <= params[i + 1]) { k = i; break }
                }
                if (k < 0) return null
                val cutsP = sortedCuts.map { locAtP(it) }
                fun pAtParam(idx: Int): Double = when {
                    idx <= 0 -> 0.0
                    idx >= params.size - 1 -> endP
                    else -> cutsP[idx - 1]
                }
                val aP = pAtParam(k)
                val bP = pAtParam(k + 1)
                val removed = sampleRangePreview(aP, bP)
                val reps = ArrayList<DrawingPrimitive>()
                fun emit(piece: FreehandPiece, p0: Double, p1: Double) {
                    if (piece.points.size < 2) return
                    if (rangeLength(p0, p1) < eps) return
                    reps += makeResult(piece)
                }
                when {
                    k == 0 -> {
                        val piece = traceKeptRange(bP, endP, markStartSharp = true, markEndSharp = false)
                        emit(piece, bP, endP)
                    }
                    k == params.size - 2 -> {
                        val piece = traceKeptRange(0.0, aP, markStartSharp = false, markEndSharp = true)
                        emit(piece, 0.0, aP)
                    }
                    else -> {
                        val left = traceKeptRange(0.0, aP, markStartSharp = false, markEndSharp = true)
                        emit(left, 0.0, aP)
                        val right = traceKeptRange(bP, endP, markStartSharp = true, markEndSharp = false)
                        emit(right, bP, endP)
                    }
                }
                if (reps.isEmpty()) return null
                return TrimOutcome(reps, removed)
            }
            // 闭合路径：切点 ≥ 2，按环状参数取包含点击的区间，保留从 c_{i+1} 到 c_i 的 1 条开放路径
            if (sortedCuts.size < 2) return null
            val cutsP = sortedCuts.map { locAtP(it) }
            val idx = sortedCuts.indexOfFirst { it >= uClick }
            val nD = n.toDouble()
            val pFirst = cutsP.first()
            val pLast = cutsP.last()
            val keptStartP: Double
            val keptEndP: Double
            val remStartP: Double
            val remEndP: Double
            if (idx <= 0) {
                keptStartP = pFirst
                keptEndP = pLast
                remStartP = pLast
                remEndP = pFirst + nD
            } else {
                keptStartP = cutsP[idx]
                keptEndP = cutsP[idx - 1] + nD
                remStartP = cutsP[idx - 1]
                remEndP = cutsP[idx]
            }
            val removed = sampleRangePreview(remStartP, remEndP)
            val kept = traceKeptRange(keptStartP, keptEndP, markStartSharp = true, markEndSharp = true)
            val reps = ArrayList<DrawingPrimitive>()
            if (kept.points.size >= 2 && rangeLength(keptStartP, keptEndP) >= eps) {
                reps += makeResult(kept)
            }
            if (reps.isEmpty()) return null
            return TrimOutcome(reps, removed)
        }
    }

    // ─── 多段线目标（全直段精确 TR/EX；弧段按同一口径支持求交/边界/延伸） ───

    /**
     * 多段线目标几何：长度为归一参数 `u = s / total`（闭合环 wrap 到 [0,1)）。
     * 段表逐段缓存弧段 spec/椭圆数据与解析弧长（直段 hypot，弧段 R·|sweep|），
     * `cum[0..segCount]` 为累积弧长。TR 结果由 [PolylineMath.trimRange] 重建（保留原样式，
     * 弧段按剩余扫角重算 bulge、近满圆弧片段拒绝）；EX 端点替换为最近边界命中点（不追加共线点）。
     */
    private class PolylineGeom(
        private val polyline: DrawingPrimitive.PolylinePrimitive,
        private val norm: PolylineMath.Normalized
    ) : Geom {
        override val source: DrawingPrimitive get() = polyline
        override val closed: Boolean get() = norm.isClosed

        private val verts: List<Point2D> = norm.vertices
        private val bulges: List<Float> = norm.bulges
        private val vertexCount: Int = verts.size
        private val segCount: Int = if (norm.isClosed) verts.size else maxOf(0, verts.size - 1)
        private val specs: Array<ArcSpec?> = arrayOfNulls(segCount)
        private val ellipses: Array<EllipseData?> = arrayOfNulls(segCount)
        private val lens: DoubleArray = DoubleArray(segCount)
        private val cum: DoubleArray = DoubleArray(segCount + 1)
        private val total: Double
        private val normPrimitive: DrawingPrimitive.PolylinePrimitive

        init {
            for (i in 0 until segCount) {
                val a = verts[i]
                val b = verts[(i + 1) % vertexCount]
                val bulge = bulges.getOrElse(i) { 0f }
                val spec = PolylineMath.segmentArc(a, b, bulge)
                var len = 0.0
                if (spec != null) {
                    val e = EllipseData(
                        spec.centerX.toDouble(), spec.centerY.toDouble(),
                        abs(spec.rx).toDouble(), abs(spec.ry).toDouble(),
                        spec.rotation.toDouble(),
                        spec.startAngle.toDouble(), spec.sweepAngle.toDouble()
                    )
                    val analytic = abs(spec.rx).toDouble() * abs(spec.sweepAngle).toDouble()
                    val l = if (abs(e.rx - e.ry) <= 1e-4 * maxOf(1.0, maxOf(e.rx, e.ry))) {
                        analytic
                    } else {
                        arcLengthBetween(e, e.start, e.sweep)
                    }
                    if (spec.centerX.isFinite() && spec.centerY.isFinite() &&
                        e.rx.isFinite() && e.ry.isFinite() && e.rx > 0.0 && e.ry > 0.0 &&
                        e.start.isFinite() && e.sweep.isFinite() &&
                        l.isFinite() && l >= 0.0
                    ) {
                        specs[i] = spec
                        ellipses[i] = e
                        len = l
                    }
                }
                if (specs[i] == null) {
                    len = hypot(b.x.toDouble() - a.x.toDouble(), b.y.toDouble() - a.y.toDouble())
                }
                lens[i] = if (len.isFinite()) len else 0.0
                cum[i + 1] = cum[i] + lens[i]
            }
            total = cum[segCount]
            normPrimitive = polyline.copy(
                vertices = verts,
                bulges = bulges,
                isClosed = norm.isClosed
            )
        }

        val isEmpty: Boolean get() = total <= 0.0 || segCount <= 0 || lens.all { it <= 0.0 }

        // ── 路径参数（u = s / total；闭合环 wrap）──

        private fun wrapLength(s: Double): Double {
            if (!s.isFinite() || total <= 0.0) return 0.0
            var r = s % total
            if (r < 0.0) r += total
            if (r >= total) r -= total
            return r
        }

        private fun toU(s: Double): Double {
            if (!s.isFinite() || total <= 0.0) return 0.0
            val raw = s / total
            return if (norm.isClosed) wrapUnit(raw) else raw.coerceIn(0.0, 1.0)
        }

        private fun segPoint(segIndex: Int, tIn: Double): Point2D {
            val t = if (tIn.isFinite()) tIn.coerceIn(0.0, 1.0) else 0.0
            val e = ellipses[segIndex]
            if (e != null) return ellipsePoint(e, e.start + e.sweep * t)
            val a = verts[segIndex]
            val b = verts[(segIndex + 1) % vertexCount]
            return pt(
                a.x.toDouble() + (b.x.toDouble() - a.x.toDouble()) * t,
                a.y.toDouble() + (b.y.toDouble() - a.y.toDouble()) * t
            ) ?: Point2D(Float.NaN, Float.NaN)
        }

        /** 把未环绕/越界弧长 s 定位到段号与段内局部弧长 [0, len]；跳过零长段。 */
        private fun locateS(sIn: Double): Pair<Int, Double>? {
            if (segCount <= 0 || total <= 0.0 || !sIn.isFinite()) return null
            val s = if (norm.isClosed) wrapLength(sIn) else sIn.coerceIn(0.0, total)
            var acc = 0.0
            var lastPositive = -1
            for (i in 0 until segCount) {
                val l = lens[i]
                if (l <= 0.0) continue
                lastPositive = i
                if (s < acc + l - 1e-9) return i to (s - acc).coerceIn(0.0, l)
                acc += l
            }
            if (lastPositive >= 0) return lastPositive to lens[lastPositive]
            return null
        }

        private fun pointAtS(sIn: Double): Point2D {
            if (total <= 0.0) return Point2D(Float.NaN, Float.NaN)
            val loc = locateS(sIn) ?: return Point2D(Float.NaN, Float.NaN)
            val len = lens[loc.first]
            val t = if (len > 0.0) (loc.second / len).coerceIn(0.0, 1.0) else 0.0
            return segPoint(loc.first, t)
        }

        override fun pointAt(u: Double): Point2D =
            if (total <= 0.0 || !u.isFinite()) Point2D(Float.NaN, Float.NaN)
            else pointAtS((if (norm.isClosed) wrapUnit(u) else u.coerceIn(0.0, 1.0)) * total)

        private class NearResult(val distance: Double, val s: Double)

        private fun nearestInfo(q: Point2D): NearResult? {
            if (!isFinitePoint(q) || total <= 0.0 || segCount <= 0) return null
            val qx = q.x.toDouble()
            val qy = q.y.toDouble()
            var bestD2 = Double.POSITIVE_INFINITY
            var bestS = 0.0
            for (i in 0 until segCount) {
                val len = lens[i]
                if (len <= 0.0) continue
                val spec = specs[i]
                val t: Double
                val px: Double
                val py: Double
                if (spec != null && ellipses[i] != null) {
                    val e = ellipses[i]!!
                    val theta = ellipseAngleOf(e, q)
                    val rel = if (theta != null) arcRelU(theta, e.start, e.sweep, 1e-6) else null
                    if (rel != null) {
                        t = rel
                        val qp = ellipsePoint(e, e.start + e.sweep * t)
                        px = qp.x.toDouble()
                        py = qp.y.toDouble()
                    } else {
                        val sp = ellipsePoint(e, e.start)
                        val ep = ellipsePoint(e, e.start + e.sweep)
                        val ds = hypot(sp.x - qx, sp.y - qy)
                        val de = hypot(ep.x - qx, ep.y - qy)
                        if (ds <= de) {
                            t = 0.0
                            px = sp.x.toDouble()
                            py = sp.y.toDouble()
                        } else {
                            t = 1.0
                            px = ep.x.toDouble()
                            py = ep.y.toDouble()
                        }
                    }
                } else {
                    val a = verts[i]
                    val b = verts[(i + 1) % vertexCount]
                    val ax = a.x.toDouble()
                    val ay = a.y.toDouble()
                    val dx = b.x.toDouble() - ax
                    val dy = b.y.toDouble() - ay
                    val len2 = dx * dx + dy * dy
                    val raw = if (len2 > 0.0) ((qx - ax) * dx + (qy - ay) * dy) / len2 else 0.0
                    t = if (raw.isFinite()) raw.coerceIn(0.0, 1.0) else 0.0
                    px = ax + dx * t
                    py = ay + dy * t
                }
                val ex = px - qx
                val ey = py - qy
                val d2 = ex * ex + ey * ey
                if (d2 < bestD2) {
                    bestD2 = d2
                    bestS = cum[i] + t * len
                }
            }
            if (!bestD2.isFinite() || !bestS.isFinite()) return null
            return NearResult(sqrt(bestD2), bestS)
        }

        override fun nearestParam(p: Point2D): Double? {
            val info = nearestInfo(p) ?: return null
            val u = toU(info.s)
            return if (u.isFinite()) u else null
        }

        override fun hitParam(p: Point2D, eps: Double): Double? {
            val info = nearestInfo(p) ?: return null
            if (info.distance > eps) return null
            val u = toU(info.s)
            return if (u.isFinite()) u else null
        }

        // ── 切点收集：逐段 × 逐边界求交，吸附顶点后按闭合/开放去重 ──

        override fun collectCuts(boundaries: List<CutCurve>, eps: Double): List<Double> {
            if (segCount <= 0 || total <= 0.0 || boundaries.isEmpty()) return emptyList()
            val raw = ArrayList<CutPt>()
            for (i in 0 until segCount) {
                val len = lens[i]
                if (len <= 0.0) continue
                val spec = specs[i]
                if (spec != null && ellipses[i] != null) {
                    val e = ellipses[i]!!
                    for (bnd in boundaries) when (bnd) {
                        is CutCurve.Seg -> {
                            val sx = bnd.a.x.toDouble()
                            val sy = bnd.a.y.toDouble()
                            val dx = bnd.b.x.toDouble() - sx
                            val dy = bnd.b.y.toDouble() - sy
                            val segLen = hypot(dx, dy)
                            if (!segLen.isFinite() || segLen <= 0.0) continue
                            val hits = lineEllipseHits(sx, sy, dx, dy, e)
                            val tolU = eps / segLen
                            for (h in hits) {
                                if (!h.t.isFinite() || h.t < -tolU || h.t > 1.0 + tolU) continue
                                val tol = angleTolAt(e, h.theta, eps)
                                val rel = arcRelU(h.theta, e.start, e.sweep, tol) ?: continue
                                val s = cum[i] + rel * len
                                if (!s.isFinite()) continue
                                raw += CutPt(toU(s), ellipsePoint(e, h.theta))
                            }
                        }
                        is CutCurve.EllipticArc -> {
                            val e2 = ellipseData(bnd) ?: continue
                            val hits = ellipseEllipseHits(e, e2, eps)
                            for (h in hits) {
                                val tol2 = angleTolAt(e2, h.theta2, eps)
                                if (arcRelU(h.theta2, e2.start, e2.sweep, tol2) == null) continue
                                val tol = angleTolAt(e, h.theta1, eps)
                                val rel = arcRelU(h.theta1, e.start, e.sweep, tol) ?: continue
                                val s = cum[i] + rel * len
                                if (!s.isFinite()) continue
                                raw += CutPt(toU(s), h.point)
                            }
                        }
                    }
                } else {
                    val a = verts[i]
                    val b = verts[(i + 1) % vertexCount]
                    val ax = a.x.toDouble()
                    val ay = a.y.toDouble()
                    val dx = b.x.toDouble() - ax
                    val dy = b.y.toDouble() - ay
                    val tolT = eps / len
                    for (bnd in boundaries) when (bnd) {
                        is CutCurve.Seg -> {
                            val hit = intersectLineWithSeg(
                                ax, ay, dx, dy,
                                bnd.a.x.toDouble(), bnd.a.y.toDouble(),
                                bnd.b.x.toDouble(), bnd.b.y.toDouble()
                            ) ?: continue
                            val segLen = hypot(
                                bnd.b.x.toDouble() - bnd.a.x.toDouble(),
                                bnd.b.y.toDouble() - bnd.a.y.toDouble()
                            )
                            if (!segLen.isFinite() || segLen <= 0.0) continue
                            val tolU = eps / segLen
                            if (!hit.u.isFinite() || !hit.t.isFinite()) continue
                            if (hit.u < -tolU || hit.u > 1.0 + tolU) continue
                            if (hit.t < -tolT || hit.t > 1.0 + tolT) continue
                            val tc = hit.t.coerceIn(0.0, 1.0)
                            val s = cum[i] + tc * len
                            val p = segPoint(i, tc)
                            if (isFinitePoint(p)) raw += CutPt(toU(s), p)
                        }
                        is CutCurve.EllipticArc -> {
                            val e = ellipseData(bnd) ?: continue
                            val hits = lineEllipseHits(ax, ay, dx, dy, e)
                            for (h in hits) {
                                if (!h.t.isFinite() || h.t < -tolT || h.t > 1.0 + tolT) continue
                                val tol = angleTolAt(e, h.theta, eps)
                                if (arcRelU(h.theta, e.start, e.sweep, tol) == null) continue
                                val tc = h.t.coerceIn(0.0, 1.0)
                                val s = cum[i] + tc * len
                                val p = segPoint(i, tc)
                                if (isFinitePoint(p)) raw += CutPt(toU(s), p)
                            }
                        }
                    }
                }
            }
            if (raw.isEmpty()) return emptyList()
            // 切点落在顶点 eps 内吸附到该顶点累积弧长（共享顶点相邻两段不重复切）
            val snapped = ArrayList<CutPt>(raw.size)
            for (cp in raw) {
                if (!isFinitePoint(cp.p)) continue
                var done = false
                for (k in 0 until vertexCount) {
                    if (dist(cp.p, verts[k]) <= eps) {
                        snapped += CutPt(toU(cum[k]), verts[k])
                        done = true
                        break
                    }
                }
                if (!done) snapped += cp
            }
            if (snapped.isEmpty()) return emptyList()
            return if (norm.isClosed) {
                dedupeClosedUnit(snapped, eps) { pointAt(it) }
            } else {
                dedupeOpen(snapped, eps, pointAt(0.0), pointAt(1.0)) { pointAt(it) }
            }
        }

        // ── 被剪区间/[a,b] 折线预览：直段端点 + 弧段 ≤5° 采样 ──

        private fun samplePathRange(sFromIn: Double, sToIn: Double): List<Point2D> {
            val out = ArrayList<Point2D>()
            if (!sFromIn.isFinite() || !sToIn.isFinite() || total <= 0.0) return out
            fun add(p: Point2D) {
                if (!isFinitePoint(p)) return
                if (out.isNotEmpty() && dist(out.last(), p) <= 1e-6) return
                out += p
            }
            val sFrom = if (norm.isClosed) sFromIn else sFromIn.coerceIn(0.0, total)
            val sTo = if (norm.isClosed) sToIn else sToIn.coerceIn(0.0, total)
            var span = sTo - sFrom
            if (norm.isClosed) {
                if (span <= 0.0) span += total
                if (span > total) span = total
            }
            add(pointAtS(sFrom))
            if (span <= 1e-12) return out
            var curS = if (norm.isClosed) wrapLength(sFrom) else sFrom
            var remaining = span
            var guard = 0
            val maxIter = segCount * 3 + 8
            while (remaining > 1e-9 && guard++ < maxIter) {
                val loc = locateS(curS) ?: break
                val segIdx = loc.first
                val segLen = lens[segIdx]
                if (segLen <= 0.0) break
                val localS = loc.second
                val take = min(segLen - localS, remaining)
                if (take <= 1e-12) {
                    // 恰在段末：前进极小量避免空转
                    val advance = min(remaining, maxOf(1e-9, segLen - localS))
                    curS = if (norm.isClosed) wrapLength(curS + advance) else curS + advance
                    remaining -= advance
                    continue
                }
                val t0 = (localS / segLen).coerceIn(0.0, 1.0)
                val t1 = ((localS + take) / segLen).coerceIn(0.0, 1.0)
                val e = ellipses[segIdx]
                if (e != null) {
                    val theta0 = e.start + e.sweep * t0
                    val theta1 = e.start + e.sweep * t1
                    val delta = theta1 - theta0
                    val steps = maxOf(1, ceil(abs(delta) / DEG5).toInt())
                    for (k in 1..steps) {
                        val th = theta0 + delta * k.toDouble() / steps.toDouble()
                        add(ellipsePoint(e, th))
                    }
                } else {
                    add(segPoint(segIdx, t1))
                }
                curS = curS + take
                if (norm.isClosed) curS = wrapLength(curS)
                remaining -= take
            }
            add(pointAtS(sFrom + span))
            return out
        }

        // ── TR：开放剪头/尾/中拆 2；闭合保留互补区间为 1 条开放多段线 ──

        override fun trim(uClick: Double, cuts: List<Double>, eps: Double): TrimOutcome? {
            if (!uClick.isFinite() || total <= 0.0 || segCount <= 0) return null
            val sortedCuts = cuts.filter { it.isFinite() }.sorted()
            if (sortedCuts.isEmpty()) return null
            if (!norm.isClosed) {
                if (sortedCuts.isEmpty()) return null
                val params = ArrayList<Double>(sortedCuts.size + 2)
                params += 0.0
                params += sortedCuts
                params += 1.0
                var k = -1
                for (i in 0 until params.size - 1) {
                    if (uClick >= params[i] && uClick <= params[i + 1]) {
                        k = i
                        break
                    }
                }
                if (k < 0) return null
                val aS = params[k] * total
                val bS = params[k + 1] * total
                val removed = samplePathRange(aS, bS)
                val reps = ArrayList<DrawingPrimitive>()
                fun addPiece(fromS: Double, toS: Double) {
                    val piece = PolylineMath.trimRange(
                        normPrimitive, fromS.toFloat(), toS.toFloat(), eps.toFloat()
                    ) ?: return
                    if (piece.vertices.size < 2) return
                    if (PolylineMath.totalLength(piece).toDouble() < eps) return
                    reps += piece
                }
                when {
                    k == 0 -> addPiece(bS, total)
                    k == params.size - 2 -> addPiece(0.0, aS)
                    else -> {
                        addPiece(0.0, aS)
                        addPiece(bS, total)
                    }
                }
                if (reps.isEmpty()) return null
                return TrimOutcome(reps, removed)
            }
            // 闭合：至少 2 切点；剪掉点击所在环区间，保留互补区间为 1 条开放多段线
            if (sortedCuts.size < 2) return null
            val idx = sortedCuts.indexOfFirst { it >= uClick }
            val aU: Double
            val bU: Double
            when {
                idx < 0 -> {
                    aU = sortedCuts.last()
                    bU = sortedCuts.first() + 1.0
                }
                idx == 0 -> {
                    aU = sortedCuts.last() - 1.0
                    bU = sortedCuts.first()
                }
                else -> {
                    aU = sortedCuts[idx - 1]
                    bU = sortedCuts[idx]
                }
            }
            val aS = aU * total
            val bS = bU * total
            val removed = samplePathRange(aS, bS)
            val compStartS = bS
            val compEndS = aS + total
            val kept = PolylineMath.trimRange(
                normPrimitive, compStartS.toFloat(), compEndS.toFloat(), eps.toFloat()
            )
            val reps = ArrayList<DrawingPrimitive>()
            if (kept != null && kept.vertices.size >= 2 &&
                PolylineMath.totalLength(kept).toDouble() >= eps
            ) {
                reps += kept
            }
            if (reps.isEmpty()) return null
            return TrimOutcome(reps, removed)
        }

        // ── EX：端点替换为沿端段射线/弧扫角方向最近的边界命中点 ──

        override fun bestExtension(side: Side, boundaries: List<CutCurve>, eps: Double): ExtCandidate? {
            if (norm.isClosed || total <= 0.0 || segCount <= 0) return null
            val segIdx = when (side) {
                Side.END -> (segCount - 1 downTo 0).firstOrNull { lens[it] > 0.0 } ?: return null
                Side.START -> (0 until segCount).firstOrNull { lens[it] > 0.0 } ?: return null
            }
            val spec = specs[segIdx]
            val e = ellipses[segIdx]
            return if (spec != null && e != null) {
                bestArcExtension(side, segIdx, e, boundaries, eps)
            } else {
                bestStraightExtension(side, segIdx, boundaries, eps)
            }
        }

        private fun bestStraightExtension(
            side: Side,
            segIdx: Int,
            boundaries: List<CutCurve>,
            eps: Double
        ): ExtCandidate? {
            val a = verts[segIdx]
            val b = verts[(segIdx + 1) % vertexCount]
            val origin = if (side == Side.END) b else a
            val other = if (side == Side.END) a else b
            val dx = origin.x.toDouble() - other.x.toDouble()
            val dy = origin.y.toDouble() - other.y.toDouble()
            val len = hypot(dx, dy)
            if (!len.isFinite() || len <= 0.0) return null
            val ox = origin.x.toDouble()
            val oy = origin.y.toDouble()
            val ux = dx / len
            val uy = dy / len
            var bestLen = Double.POSITIVE_INFINITY
            var bestQ: Point2D? = null

            fun consider(t: Double) {
                if (!t.isFinite() || t <= eps) return
                if (t < bestLen) {
                    val q = pt(ox + ux * t, oy + uy * t) ?: return
                    bestLen = t
                    bestQ = q
                }
            }
            for (bnd in boundaries) when (bnd) {
                is CutCurve.Seg -> {
                    val hit = intersectLineWithSeg(
                        ox, oy, ux, uy,
                        bnd.a.x.toDouble(), bnd.a.y.toDouble(),
                        bnd.b.x.toDouble(), bnd.b.y.toDouble()
                    ) ?: continue
                    val segLen = hypot(
                        bnd.b.x.toDouble() - bnd.a.x.toDouble(),
                        bnd.b.y.toDouble() - bnd.a.y.toDouble()
                    )
                    if (!segLen.isFinite() || segLen <= 0.0) continue
                    val tolU = eps / segLen
                    if (!hit.u.isFinite()) continue
                    if (hit.u < -tolU || hit.u > 1.0 + tolU) continue
                    consider(hit.t)
                }
                is CutCurve.EllipticArc -> {
                    val be = ellipseData(bnd) ?: continue
                    val hits = lineEllipseHits(ox, oy, ux, uy, be)
                    for (h in hits) {
                        val tol = angleTolAt(be, h.theta, eps)
                        if (arcRelU(h.theta, be.start, be.sweep, tol) == null) continue
                        consider(h.t)
                    }
                }
            }
            val q = bestQ ?: return null
            if (!bestLen.isFinite()) return null
            val oldEnd = if (side == Side.END) b else a
            val newVerts = verts.toMutableList()
            if (side == Side.END) newVerts[newVerts.lastIndex] = q else newVerts[0] = q
            val replacement = polyline.copy(
                vertices = newVerts.toList(),
                bulges = bulges,
                isClosed = false
            )
            val preview = if (side == Side.END) listOf(oldEnd, q) else listOf(q, oldEnd)
            return ExtCandidate(bestLen, replacement, preview)
        }

        private fun bestArcExtension(
            side: Side,
            segIdx: Int,
            e: EllipseData,
            boundaries: List<CutCurve>,
            eps: Double
        ): ExtCandidate? {
            val absSweep = abs(e.sweep)
            if (!absSweep.isFinite() || absSweep <= 0.0) return null
            if (absSweep >= TWO_PI_D - POLYLINE_NEAR_FULL_EPS_D) return null
            val sgn = if (e.sweep > 0.0) 1.0 else -1.0
            val anchor = if (side == Side.END) e.start + e.sweep else e.start
            val dirSign = if (side == Side.END) sgn else -sgn
            var bestDelta = 0.0
            var bestLen = Double.POSITIVE_INFINITY

            fun consider(theta: Double) {
                if (!theta.isFinite()) return
                val delta = wrapPosD(dirSign * (theta - anchor))
                if (!delta.isFinite() || delta <= 1e-12) return
                // 弧延伸不允许累计到近满圆（与 PolylineMath 同阈值，防 bulge 溢出/被钳制）
                if (absSweep + delta >= TWO_PI_D - POLYLINE_NEAR_FULL_EPS_D) return
                val extLen = arcLengthBetween(e, anchor, dirSign * delta)
                if (!extLen.isFinite() || extLen <= eps) return
                if (extLen < bestLen) {
                    bestLen = extLen
                    bestDelta = delta
                }
            }

            for (bnd in boundaries) when (bnd) {
                is CutCurve.Seg -> {
                    val sx = bnd.a.x.toDouble()
                    val sy = bnd.a.y.toDouble()
                    val dx = bnd.b.x.toDouble() - sx
                    val dy = bnd.b.y.toDouble() - sy
                    val segLen = hypot(dx, dy)
                    if (!segLen.isFinite() || segLen <= 0.0) continue
                    val hits = lineEllipseHits(sx, sy, dx, dy, e)
                    val tolU = eps / segLen
                    for (h in hits) {
                        if (!h.t.isFinite() || h.t < -tolU || h.t > 1.0 + tolU) continue
                        consider(h.theta)
                    }
                }
                is CutCurve.EllipticArc -> {
                    val e2 = ellipseData(bnd) ?: continue
                    val hits = ellipseEllipseHits(e, e2, eps)
                    for (h in hits) {
                        val tol2 = angleTolAt(e2, h.theta2, eps)
                        if (arcRelU(h.theta2, e2.start, e2.sweep, tol2) == null) continue
                        consider(h.theta1)
                    }
                }
            }
            if (!bestLen.isFinite() || bestDelta <= 1e-12) return null
            val newSweep = e.sweep + sgn * bestDelta
            if (!newSweep.isFinite() || abs(newSweep) >= TWO_PI_D - POLYLINE_NEAR_FULL_EPS_D) return null
            val q = ellipsePoint(e, anchor + dirSign * bestDelta)
            if (!isFinitePoint(q)) return null
            val newBulge = ArcMath.bulgeOf(newSweep.toFloat())
            if (!newBulge.isFinite() || abs(newBulge) > PolylineMath.MAX_BULGE) return null
            val newVerts = verts.toMutableList()
            val newBulges = bulges.toMutableList()
            if (side == Side.END) {
                val endVertexIdx = (segIdx + 1) % vertexCount
                newVerts[endVertexIdx] = q
                newBulges[segIdx] = newBulge
            } else {
                newVerts[segIdx] = q
                newBulges[segIdx] = newBulge
            }
            val replacement = polyline.copy(
                vertices = newVerts.toList(),
                bulges = newBulges.toList(),
                isClosed = false
            )
            // 采样沿延长扫角：END=旧端点→新端点；START=旧端点→新端点（反向）
            val preview = sampleEllipseRange(e, anchor, anchor + dirSign * bestDelta)
            return ExtCandidate(bestLen, replacement, preview)
        }
    }

    // ─── 通用几何辅助 ─────────────────────────────────────

    private data class EllipseData(
        val cx: Double, val cy: Double,
        val rx: Double, val ry: Double,
        val rotation: Double,
        val start: Double = 0.0,
        val sweep: Double = TWO_PI_D
    )

    private data class LineSegHit(val t: Double, val u: Double)
    private data class LineEllHit(val t: Double, val theta: Double)
    private data class EllEllHit(val theta1: Double, val theta2: Double, val point: Point2D)

    private fun sanitizeEps(epsLen: Float): Double {
        val v = epsLen.toDouble()
        return if (v.isFinite() && v > 0.0) v else EPS_FALLBACK
    }

    private fun pt(x: Double, y: Double): Point2D? {
        if (!x.isFinite() || !y.isFinite()) return null
        val fx = x.toFloat(); val fy = y.toFloat()
        if (!fx.isFinite() || !fy.isFinite()) return null
        return Point2D(fx, fy)
    }

    private fun isFinitePoint(p: Point2D): Boolean = p.x.isFinite() && p.y.isFinite()

    private fun dist(a: Point2D, b: Point2D): Double =
        hypot(a.x.toDouble() - b.x.toDouble(), a.y.toDouble() - b.y.toDouble())

    /** 三次贝塞尔 flatness：两控制点到弦所在直线的最大距离（弦退化为点时退化为到起点的距离）。 */
    private fun cubicFlatness(
        x0: Double, y0: Double, x1: Double, y1: Double,
        x2: Double, y2: Double, x3: Double, y3: Double
    ): Double {
        val dx = x3 - x0
        val dy = y3 - y0
        val chord = hypot(dx, dy)
        if (chord <= 1e-12) {
            return max(hypot(x1 - x0, y1 - y0), hypot(x2 - x0, y2 - y0))
        }
        val d1 = abs((x1 - x0) * dy - (y1 - y0) * dx) / chord
        val d2 = abs((x2 - x0) * dy - (y2 - y0) * dx) / chord
        return max(d1, d2)
    }

    private fun lineFinite(l: DrawingPrimitive.LinePrimitive): Boolean =
        l.startX.isFinite() && l.startY.isFinite() && l.endX.isFinite() && l.endY.isFinite()

    private fun arcFinite(a: DrawingPrimitive.ArcPrimitive): Boolean =
        a.centerX.isFinite() && a.centerY.isFinite() && a.rx.isFinite() && a.ry.isFinite() &&
            a.rotation.isFinite() && a.startAngle.isFinite() && a.sweepAngle.isFinite()

    private fun circleFinite(c: DrawingPrimitive.CirclePrimitive): Boolean =
        c.centerX.isFinite() && c.centerY.isFinite() && c.rotation.isFinite() &&
            c.radiusX.isFinite() && c.radiusY.isFinite()

    private fun outcomeFinite(o: TrimOutcome): Boolean {
        if (o.removedPreview.any { !isFinitePoint(it) }) return false
        return o.replacements.all { primitiveGeometryFinite(it) }
    }

    private fun extendFinite(rep: DrawingPrimitive, preview: List<Point2D>): Boolean {
        if (preview.any { !isFinitePoint(it) }) return false
        return primitiveGeometryFinite(rep)
    }

    private fun primitiveGeometryFinite(p: DrawingPrimitive): Boolean = when (p) {
        is DrawingPrimitive.LinePrimitive -> lineFinite(p)
        is DrawingPrimitive.ArcPrimitive -> arcFinite(p)
        is DrawingPrimitive.CirclePrimitive -> circleFinite(p)
        is DrawingPrimitive.RectanglePrimitive -> p.corners.isNotEmpty() &&
            p.corners.all { isFinitePoint(it) } && p.rotation.isFinite()
        is DrawingPrimitive.FreehandPath -> p.points.all { isFinitePoint(it) }
        is DrawingPrimitive.PolylinePrimitive ->
            p.vertices.size >= 2 && p.vertices.all { isFinitePoint(it) } && p.bulges.all { it.isFinite() }
        else -> true
    }

    /** 矩形世界角点：[TL,TR,BR,BL]（AABB 中心旋转 rotation）；退化/非有限返回 null。 */
    private fun rectangleWorldCorners(rect: DrawingPrimitive.RectanglePrimitive): List<Point2D>? {
        if (rect.corners.isEmpty() || !rect.rotation.isFinite()) return null
        if (rect.corners.any { !isFinitePoint(it) }) return null
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (p in rect.corners) {
            val x = p.x.toDouble(); val y = p.y.toDouble()
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val w = maxX - minX
        val h = maxY - minY
        if (!(w > 0.0) || !(h > 0.0)) return null
        val cx = (minX + maxX) / 2.0
        val cy = (minY + maxY) / 2.0
        val rot = rect.rotation.toDouble()
        val cr = cos(rot); val sr = sin(rot)
        val norm = listOf(
            minX to minY, maxX to minY, maxX to maxY, minX to maxY
        )
        val out = ArrayList<Point2D>(4)
        for ((x, y) in norm) {
            val dx = x - cx; val dy = y - cy
            val p = pt(cx + dx * cr - dy * sr, cy + dx * sr + dy * cr) ?: return null
            out += p
        }
        return out
    }

    /** 单轴退化的圆 → 线段端点（与 LineSnap.buildSnapPool 一致）。 */
    private fun degenerateCircleSegment(circle: DrawingPrimitive.CirclePrimitive): Pair<Point2D, Point2D>? {
        val rx = circle.radiusX.toDouble()
        val ry = circle.radiusY.toDouble()
        if (rx < MIN_RADIUS_D && ry < MIN_RADIUS_D) return null
        val cr = cos(circle.rotation.toDouble())
        val sr = sin(circle.rotation.toDouble())
        val cx = circle.centerX.toDouble()
        val cy = circle.centerY.toDouble()
        fun rotPoint(lx: Double, ly: Double): Point2D? =
            pt(cx + lx * cr - ly * sr, cy + lx * sr + ly * cr)
        return if (rx < MIN_RADIUS_D) {
            val a = rotPoint(0.0, -ry) ?: return null
            val b = rotPoint(0.0, ry) ?: return null
            a to b
        } else if (ry < MIN_RADIUS_D) {
            val a = rotPoint(-rx, 0.0) ?: return null
            val b = rotPoint(rx, 0.0) ?: return null
            a to b
        } else null
    }

    private fun wrapUnit(u: Double): Double {
        var r = u % 1.0
        if (r < 0.0) r += 1.0
        if (r >= 1.0) r -= 1.0
        return r
    }

    private fun wrapPosD(delta: Double): Double {
        if (!delta.isFinite()) return Double.NaN
        var r = delta % TWO_PI_D
        if (r < 0.0) r += TWO_PI_D
        if (r >= TWO_PI_D) r -= TWO_PI_D
        return r
    }

    private fun normalizeAngleD(angle: Double): Double = wrapPosD(angle)

    private fun shortestAngleD(delta: Double): Double {
        var d = delta % TWO_PI_D
        if (d > PI) d -= TWO_PI_D
        if (d <= -PI) d += TWO_PI_D
        return d
    }

    private fun ellipseData(c: CutCurve.EllipticArc): EllipseData? {
        if (!c.cx.isFinite() || !c.cy.isFinite() || !c.rx.isFinite() || !c.ry.isFinite() ||
            !c.rotation.isFinite() || !c.start.isFinite() || !c.sweep.isFinite()
        ) return null
        val rx = abs(c.rx.toDouble())
        val ry = abs(c.ry.toDouble())
        if (rx <= 1e-6 || ry <= 1e-6) return null
        val sweep = c.sweep.toDouble()
        if (abs(sweep) < 1e-7 || abs(sweep) > TWO_PI_D + 1e-3) return null
        return EllipseData(
            c.cx.toDouble(), c.cy.toDouble(), rx, ry,
            c.rotation.toDouble(), c.start.toDouble(), sweep
        )
    }

    private fun ellipsePoint(e: EllipseData, theta: Double): Point2D {
        val ct = cos(theta); val st = sin(theta)
        val lx = e.rx * ct; val ly = e.ry * st
        val cr = cos(e.rotation); val sr = sin(e.rotation)
        return Point2D(
            (e.cx + lx * cr - ly * sr).toFloat(),
            (e.cy + lx * sr + ly * cr).toFloat()
        )
    }

    private fun ellipseAngleOf(e: EllipseData, p: Point2D): Double? {
        if (!isFinitePoint(p)) return null
        val dx = p.x.toDouble() - e.cx
        val dy = p.y.toDouble() - e.cy
        val cr = cos(e.rotation); val sr = sin(e.rotation)
        val lx = dx * cr + dy * sr
        val ly = -dx * sr + dy * cr
        if (lx == 0.0 && ly == 0.0) return 0.0
        val theta = atan2(ly / e.ry, lx / e.rx)
        return if (theta.isFinite()) theta else null
    }

    private fun ellipseSpeed(e: EllipseData, theta: Double): Double {
        val s = sin(theta); val c = cos(theta)
        return sqrt(e.rx * e.rx * s * s + e.ry * e.ry * c * c)
    }

    private fun angleTolAt(e: EllipseData, theta: Double, eps: Double): Double {
        val sp = ellipseSpeed(e, theta)
        return max(1e-6, eps / max(1e-6, sp))
    }

    /** θ 是否在 [start, start+sweep] 内（按 sweep 符号方向，带角度容差 tol）；在则返回归一化 u∈[0,1]。 */
    private fun arcRelU(theta: Double, start: Double, sweep: Double, tol: Double): Double? {
        if (!theta.isFinite() || !start.isFinite() || !sweep.isFinite() || sweep == 0.0) return null
        val absS = abs(sweep)
        if (absS < 1e-9) return null
        val rel = if (sweep > 0.0) wrapPosD(theta - start) else wrapPosD(start - theta)
        if (!rel.isFinite()) return null
        if (rel <= absS + tol) return (rel / absS).coerceIn(0.0, 1.0)
        if (rel >= TWO_PI_D - tol) return 0.0
        return null
    }

    /** 椭圆弧长（Simpson 数值积分；正圆解析）。 */
    private fun arcLengthBetween(e: EllipseData, fromTheta: Double, signedDelta: Double): Double {
        if (!fromTheta.isFinite() || !signedDelta.isFinite()) return Double.NaN
        val ad = abs(signedDelta)
        if (ad < 1e-12) return 0.0
        if (abs(e.rx - e.ry) <= 1e-4 * max(1.0, max(e.rx, e.ry))) {
            return ad * (e.rx + e.ry) / 2.0
        }
        val n = 64
        val h = signedDelta / n
        var sum = ellipseSpeed(e, fromTheta) + ellipseSpeed(e, fromTheta + signedDelta)
        for (i in 1 until n) {
            val t = fromTheta + h * i
            sum += if (i % 2 == 0) 2.0 * ellipseSpeed(e, t) else 4.0 * ellipseSpeed(e, t)
        }
        return abs(sum * h / 3.0)
    }

    /** 按 ≤5° 步长采样椭圆参数区间（含首尾）。 */
    private fun sampleEllipseRange(e: EllipseData, fromTheta: Double, toTheta: Double): List<Point2D> {
        val delta = toTheta - fromTheta
        val n = if (delta.isFinite()) max(1, ceil(abs(delta) / DEG5).toInt()) else 1
        val out = ArrayList<Point2D>(n + 1)
        for (i in 0..n) {
            val th = if (n == 0) fromTheta else fromTheta + delta * i / n
            out += ellipsePoint(e, th)
        }
        return out
    }

    private fun dedupeOpen(
        raw: List<CutPt>,
        eps: Double,
        startP: Point2D,
        endP: Point2D,
        pointAt: (Double) -> Point2D
    ): List<Double> {
        val filtered = raw.filter {
            it.u > 0.0 && it.u < 1.0 &&
                dist(it.p, startP) > eps && dist(it.p, endP) > eps
        }
        val sorted = filtered.sortedBy { it.u }
        val merged = ArrayList<CutPt>()
        for (cp in sorted) {
            if (merged.isNotEmpty() && dist(merged.last().p, cp.p) <= eps) continue
            merged += cp
        }
        return merged.map { it.u }.sorted()
    }

    private fun dedupeClosed(
        raw: List<CutPt>,
        eps: Double,
        pointAt: (Double) -> Point2D
    ): List<Double> {
        if (raw.isEmpty()) return emptyList()
        val sorted = raw.sortedBy { it.u }
        val merged = ArrayList<CutPt>()
        for (cp in sorted) {
            if (merged.isNotEmpty() && dist(merged.last().p, cp.p) <= eps) continue
            merged += cp
        }
        if (merged.size >= 2 && dist(merged.first().p, merged.last().p) <= eps) {
            val first = merged.first()
            val last = merged.last()
            val d = wrapPosD(first.u - last.u)
            val avg = wrapUnit(last.u + d / 2.0)
            merged[0] = CutPt(avg, pointAt(avg))
            merged.removeAt(merged.size - 1)
            merged.sortBy { it.u }
        }
        return merged.map { it.u }
    }

    /** 参数域为单位环 [0,1) 的闭合去重（首尾跨 seam 合并取环上中点，u 不按 2π 回绕）。 */
    private fun dedupeClosedUnit(
        raw: List<CutPt>,
        eps: Double,
        pointAt: (Double) -> Point2D
    ): List<Double> {
        if (raw.isEmpty()) return emptyList()
        val sorted = raw.sortedBy { it.u }
        val merged = ArrayList<CutPt>()
        for (cp in sorted) {
            if (merged.isNotEmpty() && dist(merged.last().p, cp.p) <= eps) continue
            merged += cp
        }
        if (merged.size >= 2 && dist(merged.first().p, merged.last().p) <= eps) {
            val first = merged.first()
            val last = merged.last()
            var d = first.u - last.u
            if (d < 0.0) d += 1.0
            val avg = wrapUnit(last.u + d / 2.0)
            merged[0] = CutPt(avg, pointAt(avg))
            merged.removeAt(merged.size - 1)
            merged.sortBy { it.u }
        }
        return merged.map { it.u }
    }

    private fun arcFromCircle(
        circle: DrawingPrimitive.CirclePrimitive,
        e: EllipseData,
        startAngle: Double,
        sweepAngle: Double
    ): DrawingPrimitive.ArcPrimitive? {
        if (!startAngle.isFinite() || !sweepAngle.isFinite() || abs(sweepAngle) <= 1e-12) return null
        val raw = ArcSpec(
            e.cx.toFloat(), e.cy.toFloat(), e.rx.toFloat(), e.ry.toFloat(),
            e.rotation.toFloat(), normalizeAngleD(startAngle).toFloat(), sweepAngle.toFloat()
        )
        val spec = ArcMath.canonicalize(raw)
        if (!spec.centerX.isFinite() || !spec.centerY.isFinite() || !spec.rx.isFinite() ||
            !spec.ry.isFinite() || !spec.rotation.isFinite() || !spec.startAngle.isFinite() ||
            !spec.sweepAngle.isFinite()
        ) return null
        return DrawingPrimitive.ArcPrimitive(
            centerX = spec.centerX, centerY = spec.centerY,
            rx = spec.rx, ry = spec.ry,
            rotation = spec.rotation, startAngle = spec.startAngle, sweepAngle = spec.sweepAngle,
            color = circle.color, strokeWidth = circle.strokeWidth, layerId = circle.layerId,
            lineStyle = circle.lineStyle, lineScaleFactor = circle.lineScaleFactor
        )
    }

    private fun arcFromTemplate(
        template: DrawingPrimitive.ArcPrimitive,
        e: EllipseData,
        startAngle: Double,
        sweepAngle: Double
    ): DrawingPrimitive.ArcPrimitive? {
        if (!startAngle.isFinite() || !sweepAngle.isFinite() || abs(sweepAngle) <= 1e-12) return null
        val raw = ArcSpec(
            e.cx.toFloat(), e.cy.toFloat(), e.rx.toFloat(), e.ry.toFloat(),
            e.rotation.toFloat(), normalizeAngleD(startAngle).toFloat(), sweepAngle.toFloat()
        )
        val spec = ArcMath.canonicalize(raw)
        if (!spec.centerX.isFinite() || !spec.centerY.isFinite() || !spec.rx.isFinite() ||
            !spec.ry.isFinite() || !spec.rotation.isFinite() || !spec.startAngle.isFinite() ||
            !spec.sweepAngle.isFinite()
        ) return null
        return template.copy(
            centerX = spec.centerX, centerY = spec.centerY,
            rx = spec.rx, ry = spec.ry,
            rotation = spec.rotation, startAngle = spec.startAngle, sweepAngle = spec.sweepAngle
        )
    }

    // ─── 求交：直线 × 线段 ─────────────────────────────────

    /** 无限直线 P=A+t·d 与线段 C+u·(E-C) 的交点；平行/共线/非有限返回 null。 */
    private fun intersectLineWithSeg(
        ax: Double, ay: Double, dx: Double, dy: Double,
        cx: Double, cy: Double, ex: Double, ey: Double
    ): LineSegHit? {
        if (!ax.isFinite() || !ay.isFinite() || !dx.isFinite() || !dy.isFinite() ||
            !cx.isFinite() || !cy.isFinite() || !ex.isFinite() || !ey.isFinite()
        ) return null
        val rx = ex - cx; val ry = ey - cy
        val l1 = hypot(dx, dy); val l2 = hypot(rx, ry)
        if (l1 <= 1e-12 || l2 <= 1e-12) return null
        val den = dx * ry - dy * rx
        if (abs(den) <= 1e-9 * l1 * l2) return null
        val qx = cx - ax; val qy = cy - ay
        val t = (qx * ry - qy * rx) / den
        val u = (qx * dy - qy * dx) / den
        if (!t.isFinite() || !u.isFinite()) return null
        return LineSegHit(t, u)
    }

    // ─── 求交：直线 × 椭圆 ─────────────────────────────────

    /** 无限直线 A+t·d 与完整椭圆的所有交点（t 沿直线，theta 为椭圆参数角）。 */
    private fun lineEllipseHits(ax: Double, ay: Double, dx: Double, dy: Double, e: EllipseData): List<LineEllHit> {
        if (!ax.isFinite() || !ay.isFinite() || !dx.isFinite() || !dy.isFinite()) return emptyList()
        if (!e.cx.isFinite() || !e.cy.isFinite() || !e.rx.isFinite() || !e.ry.isFinite() ||
            !e.rotation.isFinite() || e.rx <= 1e-9 || e.ry <= 1e-9
        ) return emptyList()
        val cr = cos(e.rotation); val sr = sin(e.rotation)
        val px = ax - e.cx; val py = ay - e.cy
        val ux = (px * cr + py * sr) / e.rx
        val uy = (-px * sr + py * cr) / e.ry
        val vx = (dx * cr + dy * sr) / e.rx
        val vy = (-dx * sr + dy * cr) / e.ry
        val A = vx * vx + vy * vy
        if (!A.isFinite() || A <= 1e-18) return emptyList()
        val B = 2.0 * (ux * vx + uy * vy)
        val C0 = ux * ux + uy * uy - 1.0
        if (!B.isFinite() || !C0.isFinite()) return emptyList()
        val disc = B * B - 4.0 * A * C0
        if (!disc.isFinite()) return emptyList()
        val tol = 1e-6 * max(1e-12, B * B + 4.0 * A * abs(C0))
        if (disc < -tol) return emptyList()
        val roots = ArrayList<Double>(2)
        if (disc <= tol) {
            roots += -B / (2.0 * A)
        } else {
            val sq = sqrt(disc)
            roots += (-B - sq) / (2.0 * A)
            roots += (-B + sq) / (2.0 * A)
        }
        val out = ArrayList<LineEllHit>(roots.size)
        for (t in roots) {
            if (!t.isFinite()) continue
            val qx = ux + t * vx
            val qy = uy + t * vy
            val theta = atan2(qy, qx)
            if (theta.isFinite()) out += LineEllHit(t, theta)
        }
        return out
    }

    // ─── 目标椭圆 / 圆弧的切点收集 ─────────────────────────

    private fun collectEllipseRaw(e: EllipseData, boundaries: List<CutCurve>, eps: Double): List<CutPt> {
        val raw = ArrayList<CutPt>()
        for (b in boundaries) when (b) {
            is CutCurve.Seg -> {
                val sx = b.a.x.toDouble(); val sy = b.a.y.toDouble()
                val dx = b.b.x.toDouble() - sx; val dy = b.b.y.toDouble() - sy
                val segLen = hypot(dx, dy)
                if (segLen <= 0.0) continue
                val hits = lineEllipseHits(sx, sy, dx, dy, e)
                val tolU = eps / segLen
                for (h in hits) {
                    if (h.t < -tolU || h.t > 1.0 + tolU) continue
                    val tol = angleTolAt(e, h.theta, eps)
                    val u = arcRelU(h.theta, e.start, e.sweep, tol) ?: continue
                    raw += CutPt(u.coerceIn(0.0, 1.0), ellipsePoint(e, h.theta))
                }
            }
            is CutCurve.EllipticArc -> {
                val e2 = ellipseData(b) ?: continue
                val hits = ellipseEllipseHits(e, e2, eps)
                for (h in hits) {
                    val tol2 = angleTolAt(e2, h.theta2, eps)
                    if (arcRelU(h.theta2, e2.start, e2.sweep, tol2) == null) continue
                    val tol = angleTolAt(e, h.theta1, eps)
                    val u = arcRelU(h.theta1, e.start, e.sweep, tol) ?: continue
                    raw += CutPt(u.coerceIn(0.0, 1.0), h.point)
                }
            }
        }
        return raw
    }

    // ─── 求交：椭圆 × 椭圆（四次方程，Double） ─────────────

    /** 两椭圆是否表示同一几何轨迹（中心/轴长/朝向一致，允许轴向互换与整圆旋转无关）。 */
    private fun sameEllipseLocus(e1: EllipseData, e2: EllipseData, eps: Double): Boolean {
        val dc = hypot(e1.cx - e2.cx, e1.cy - e2.cy)
        if (!dc.isFinite()) return false
        val maxR = maxOf(1.0, abs(e1.rx), abs(e1.ry), abs(e2.rx), abs(e2.ry))
        if (dc > maxOf(eps, 1e-4 * maxR)) return false
        val tolR = maxOf(1e-4 * maxR, 1e-6)
        val sameAxis = abs(e1.rx - e2.rx) <= tolR && abs(e1.ry - e2.ry) <= tolR
        val swapped = abs(e1.rx - e2.ry) <= tolR && abs(e1.ry - e2.rx) <= tolR
        if (!sameAxis && !swapped) return false
        val circ1 = abs(e1.rx - e1.ry) <= 1e-4 * maxR
        val circ2 = abs(e2.rx - e2.ry) <= 1e-4 * maxR
        if (circ1 && circ2 && abs(e1.rx - e2.rx) <= tolR) return true
        val angTol = 1e-4
        val dr = wrapPosD(e1.rotation - e2.rotation)
        if (sameAxis && minOf(abs(dr), abs(dr - PI), abs(dr - TWO_PI_D)) <= angTol) return true
        if (swapped) {
            val drSw = wrapPosD(e1.rotation - e2.rotation - PI / 2.0)
            if (minOf(abs(drSw), abs(drSw - PI), abs(drSw - TWO_PI_D)) <= angTol) return true
        }
        return false
    }

    private fun ellipseEllipseHits(e1: EllipseData, e2: EllipseData, eps: Double): List<EllEllHit> {
        if (!e1.rx.isFinite() || !e1.ry.isFinite() || !e2.rx.isFinite() || !e2.ry.isFinite() ||
            e1.rx <= 1e-9 || e1.ry <= 1e-9 || e2.rx <= 1e-9 || e2.ry <= 1e-9
        ) return emptyList()
        val dcx = e1.cx - e2.cx
        val dcy = e1.cy - e2.cy
        // 仅真正重合（同中心且同形同向）记 0 切点；同心不同形（如圆 × 同心椭圆）仍照常求交
        if (hypot(dcx, dcy) <= eps && sameEllipseLocus(e1, e2, eps)) return emptyList()
        val c1 = cos(e1.rotation); val s1 = sin(e1.rotation)
        val c2 = cos(e2.rotation); val s2 = sin(e2.rotation)
        fun locX(wx: Double, wy: Double) = (wx * c2 + wy * s2) / e2.rx
        fun locY(wx: Double, wy: Double) = (-wx * s2 + wy * c2) / e2.ry
        val q0x = locX(dcx, dcy); val q0y = locY(dcx, dcy)
        val ux = e1.rx * c1; val uy = e1.rx * s1
        val vx = -e1.ry * s1; val vy = e1.ry * c1
        val qcx = locX(ux, uy); val qcy = locY(ux, uy)
        val qsx = locX(vx, vy); val qsy = locY(vx, vy)
        val A0 = q0x * q0x + q0y * q0y - 1.0
        val A1 = 2.0 * (q0x * qcx + q0y * qcy)
        val A2 = 2.0 * (q0x * qsx + q0y * qsy)
        val A3 = qcx * qcx + qcy * qcy
        val A4 = 2.0 * (qcx * qsx + qcy * qsy)
        val A5 = qsx * qsx + qsy * qsy
        val scale = q0x * q0x + q0y * q0y + qcx * qcx + qcy * qcy + qsx * qsx + qsy * qsy + 1.0
        if (maxOf(abs(A0), abs(A1), abs(A2), abs(A3), abs(A4), abs(A5)) <= 1e-10 * scale) {
            return emptyList() // 重合/近似同一椭圆
        }

        fun polyCoeffs(a1: Double, a2: Double): DoubleArray {
            val c0 = A0 + a1 + A3
            val c1 = 2.0 * (a2 + A4)
            val c2 = 2.0 * A0 - 2.0 * A3 + 4.0 * A5
            val c3 = 2.0 * (a2 - A4)
            val c4 = A0 - a1 + A3
            return doubleArrayOf(c0, c1, c2, c3, c4)
        }

        val candidates = ArrayList<Double>()
        // 图 1：t = tan(θ/2)，取 |t| ≤ 1 的根
        for (t in realRootsPolynomial(polyCoeffs(A1, A2))) {
            if (abs(t) <= 1.0 + 1e-3) {
                val th = normalizeAngleD(2.0 * atan(t))
                if (th.isFinite()) candidates += th
            }
        }
        // 图 2：φ = θ - π，u = tan(φ/2)，取 |u| ≤ 1 的根（覆盖 θ 靠近 π 的根，数值稳定）
        for (t in realRootsPolynomial(polyCoeffs(-A1, -A2))) {
            if (abs(t) <= 1.0 + 1e-3) {
                val th = normalizeAngleD(2.0 * atan(t) + PI)
                if (th.isFinite()) candidates += th
            }
        }

        fun evalF(th: Double): Pair<Double, Double> {
            val cc = cos(th); val ss = sin(th)
            val f = A0 + A1 * cc + A2 * ss + A3 * cc * cc + A4 * cc * ss + A5 * ss * ss
            val fp = -A1 * ss + A2 * cc - 2.0 * A3 * cc * ss + A4 * (cc * cc - ss * ss) + 2.0 * A5 * ss * cc
            return f to fp
        }

        val tolRes = max(1e-6, 2.5 * eps / max(MIN_RADIUS_D, min(e2.rx, e2.ry)))

        // 数值兜底/补漏：Float 输入下相切常变成「判别式差一点为负」的近相切；
        // 采样符号变化补简单根，采样 F' 符号变化找极值点补相切（|F| ≤ tolRes 视为单切点）。
        run {
            val nScan = 360
            var pt = 0.0
            var pf = evalF(0.0).first
            var pd = evalF(0.0).second
            if (abs(pf) <= tolRes) candidates += 0.0
            for (i in 1..nScan) {
                val t = TWO_PI_D * i / nScan
                val ev = evalF(t)
                val f = ev.first
                val df = ev.second
                if (pf * f < 0.0) {
                    var lo = pt
                    var hi = t
                    var flo = pf
                    for (k in 0 until 80) {
                        val mid = (lo + hi) / 2.0
                        if (mid == lo || mid == hi) break
                        val fm = evalF(mid).first
                        if (fm == 0.0) {
                            lo = mid; hi = mid; break
                        }
                        if ((flo < 0.0) != (fm < 0.0)) hi = mid else {
                            lo = mid; flo = fm
                        }
                    }
                    candidates += (lo + hi) / 2.0
                }
                if (pd * df < 0.0) {
                    var lo = pt
                    var hi = t
                    var dlo = pd
                    for (k in 0 until 80) {
                        val mid = (lo + hi) / 2.0
                        if (mid == lo || mid == hi) break
                        val dm = evalF(mid).second
                        if (dm == 0.0) {
                            lo = mid; hi = mid; break
                        }
                        if ((dlo < 0.0) != (dm < 0.0)) hi = mid else {
                            lo = mid; dlo = dm
                        }
                    }
                    val tc = (lo + hi) / 2.0
                    if (abs(evalF(tc).first) <= tolRes) candidates += tc
                }
                pt = t
                pf = f
                pd = df
            }
        }
        if (candidates.isEmpty()) return emptyList()

        val hits = ArrayList<EllEllHit>()
        for (thRaw in candidates) {
            var th = thRaw
            var bestTh = th
            var bestAbs = abs(evalF(th).first)
            if (!bestAbs.isFinite()) continue
            for (iter in 0 until 8) {
                val (f, fp) = evalF(th)
                if (!f.isFinite() || !fp.isFinite()) break
                if (abs(fp) <= 1e-10) break
                val step = f / fp
                if (!step.isFinite()) break
                th -= step
                val fa = abs(evalF(th).first)
                if (fa.isFinite() && fa < bestAbs) {
                    bestAbs = fa
                    bestTh = th
                }
                if (abs(step) <= 1e-13) break
            }
            th = bestTh
            val (f, _) = evalF(th)
            if (!f.isFinite() || abs(f) > tolRes) continue
            val thN = normalizeAngleD(th)
            if (!thN.isFinite()) continue
            val ct = cos(thN); val st = sin(thN)
            val ex = e1.cx + (e1.rx * ct) * c1 - (e1.ry * st) * s1
            val ey = e1.cy + (e1.rx * ct) * s1 + (e1.ry * st) * c1
            val p = pt(ex, ey) ?: continue
            val dx2 = ex - e2.cx; val dy2 = ey - e2.cy
            val lx2 = (dx2 * c2 + dy2 * s2) / e2.rx
            val ly2 = (-dx2 * s2 + dy2 * c2) / e2.ry
            val th2 = atan2(ly2, lx2)
            if (!th2.isFinite()) continue
            hits += EllEllHit(thN, th2, p)
        }
        if (hits.isEmpty()) return emptyList()
        hits.sortBy { it.theta1 }
        val dedup = ArrayList<EllEllHit>()
        for (h in hits) {
            if (dedup.any { dist(it.point, h.point) <= eps }) continue
            dedup += h
        }
        return dedup
    }

    /** 多项式实根（升幂系数 c0..cn），Double 解析解：1/2 次公式、3 次 Cardano、4 次 Ferrari。 */
    private fun realRootsPolynomial(coeffsIn: DoubleArray): List<Double> {
        for (x in coeffsIn) if (!x.isFinite()) return emptyList()
        var maxAbs = 0.0
        for (x in coeffsIn) if (abs(x) > maxAbs) maxAbs = abs(x)
        if (maxAbs == 0.0) return emptyList()
        var deg = coeffsIn.size - 1
        while (deg > 0 && abs(coeffsIn[deg]) <= 1e-3 * maxAbs) deg--
        if (deg <= 0) return emptyList()
        val c = DoubleArray(deg + 1) { coeffsIn[it] / maxAbs }
        return when (deg) {
            1 -> listOf(-c[0] / c[1])
            2 -> solveQuadraticTol(c[2], c[1], c[0], 1e-12)
            3 -> solveCubic(c[3], c[2], c[1], c[0])
            else -> solveQuartic(c[4], c[3], c[2], c[1], c[0])
        }.filter { it.isFinite() }
    }

    private fun solveQuadraticTol(a: Double, b: Double, c: Double, relTol: Double): List<Double> {
        if (!a.isFinite() || !b.isFinite() || !c.isFinite()) return emptyList()
        if (abs(a) <= 1e-300) {
            return if (abs(b) <= 1e-300) emptyList() else listOf((-c / b))
        }
        val disc = b * b - 4.0 * a * c
        val tol = relTol * max(1e-300, b * b + 4.0 * abs(a * c))
        if (disc < -tol) return emptyList()
        if (disc <= tol) return listOf(-b / (2.0 * a))
        val sq = sqrt(disc)
        val q = -0.5 * (b + if (b >= 0.0) sq else -sq)
        if (q == 0.0) {
            val r1 = (-b - sq) / (2.0 * a)
            val r2 = (-b + sq) / (2.0 * a)
            return listOf(r1, r2)
        }
        val r1 = q / a
        val r2 = c / q
        val scale = max(1.0, max(abs(r1), abs(r2)))
        return if (abs(r1 - r2) <= 1e-11 * scale) listOf((r1 + r2) / 2.0) else listOf(r1, r2)
    }

    private fun solveCubic(a: Double, b: Double, c: Double, d: Double): List<Double> {
        if (!a.isFinite() || !b.isFinite() || !c.isFinite() || !d.isFinite()) return emptyList()
        if (abs(a) <= 1e-3 * maxOf(abs(b), abs(c), abs(d), 1e-300)) {
            return solveQuadraticTol(b, c, d, 1e-12)
        }
        val A = b / a; val B = c / a; val C = d / a
        val p = B - A * A / 3.0
        val q = 2.0 * A * A * A / 27.0 - A * B / 3.0 + C
        val halfQ = q / 2.0
        val thirdP = p / 3.0
        val disc = halfQ * halfQ + thirdP * thirdP * thirdP
        val tol = 1e-12 * max(1e-300, abs(halfQ * halfQ) + abs(thirdP * thirdP * thirdP))
        val shift = -A / 3.0
        val roots = ArrayList<Double>(3)
        when {
            disc > tol -> {
                val sd = sqrt(disc)
                val u = cbrt(-halfQ + sd)
                val v = cbrt(-halfQ - sd)
                roots += u + v + shift
            }
            disc < -tol -> {
                if (p >= 0.0) return emptyList()
                val r = sqrt(-thirdP)
                val arg = (-halfQ / (r * r * r)).coerceIn(-1.0, 1.0)
                val ang = acos(arg) / 3.0
                for (k in 0..2) {
                    roots += 2.0 * r * cos(ang - TWO_PI_D * k / 3.0) + shift
                }
            }
            else -> {
                if (abs(p) <= 1e-14 && abs(q) <= 1e-14) {
                    roots += shift
                } else {
                    val u = cbrt(-halfQ)
                    val r1 = 2.0 * u + shift
                    val r2 = -u + shift
                    roots += r1
                    if (abs(r1 - r2) > 1e-9 * max(1.0, abs(r1))) roots += r2
                }
            }
        }
        return distinctRoots(roots)
    }

    private fun solveQuartic(a: Double, b: Double, c: Double, d: Double, e: Double): List<Double> {
        if (!a.isFinite() || !b.isFinite() || !c.isFinite() || !d.isFinite() || !e.isFinite()) return emptyList()
        if (abs(a) <= 1e-3 * maxOf(abs(b), abs(c), abs(d), abs(e), 1e-300)) {
            return solveCubic(b, c, d, e)
        }
        val p = b / a; val q = c / a; val r = d / a; val s = e / a
        val aa = q - 3.0 * p * p / 8.0
        val bb = r - p * q / 2.0 + p * p * p / 8.0
        val cc = s - p * r / 4.0 + p * p * q / 16.0 - 3.0 * p * p * p * p / 256.0
        val scale = max(1.0, max(abs(aa), max(abs(bb), abs(cc))))
        if (!aa.isFinite() || !bb.isFinite() || !cc.isFinite()) return emptyList()
        val ys = ArrayList<Double>(4)
        if (abs(bb) <= 1e-12 * scale) {
            // y^4 + aa y^2 + cc = 0，解 z = y^2
            val zs = solveQuadraticTol(1.0, aa, cc, 1e-12)
            val zTol = 1e-10 * max(1.0, max(abs(aa), abs(cc)))
            for (z in zs) {
                if (z < -zTol) continue
                val zz = max(0.0, z)
                val y = sqrt(zz)
                if (y <= 1e-12) ys += 0.0
                else {
                    ys += y
                    ys += -y
                }
            }
        } else {
            // 分解 (y² + aa/2 + m)² = (sq·y - bb/(2·sq))²；m>0 为预解式方程
            // 8m((aa/2+m)² - cc) - bb² = 0 的正根（m=0 处为 -bb² < 0，m→∞ 为正）
            fun f(m: Double): Double {
                val t = aa / 2.0 + m
                return 8.0 * m * (t * t - cc) - bb * bb
            }
            var lo = 0.0
            var hi = max(1.0, max(abs(aa), max(sqrt(abs(cc)), abs(bb)))) * 2.0
            var guard = 0
            while (hi.isFinite() && f(hi) < 0.0 && guard < 200) {
                hi *= 2.0
                guard++
            }
            if (!hi.isFinite() || f(hi) < 0.0) return emptyList()
            for (i in 0 until 120) {
                val mid = (lo + hi) / 2.0
                if (f(mid) > 0.0) hi = mid else lo = mid
                if (hi - lo <= 1e-15 * max(1.0, hi)) break
            }
            val m = (lo + hi) / 2.0
            if (!m.isFinite() || m <= 0.0) return emptyList()
            val sq = sqrt(2.0 * m)
            val c1 = aa / 2.0 + m + bb / (2.0 * sq)
            val c2 = aa / 2.0 + m - bb / (2.0 * sq)
            ys += solveQuadraticTol(1.0, -sq, c1, 1e-8)
            ys += solveQuadraticTol(1.0, sq, c2, 1e-8)
        }
        val xs = ys.map { it - p / 4.0 }
        return distinctRoots(xs)
    }

    private fun distinctRoots(roots: List<Double>): List<Double> {
        val out = ArrayList<Double>(roots.size)
        for (r in roots.sorted()) {
            if (!r.isFinite()) continue
            if (out.isNotEmpty()) {
                val last = out.last()
                if (abs(r - last) <= 1e-9 * max(1.0, max(abs(r), abs(last)))) continue
            }
            out += r
        }
        return out
    }
}
