package com.scheda.app.model

import com.scheda.app.model.DrawingPrimitive.PolylinePrimitive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 多段线 OFFSET（整体偏移）纯几何（纯 JVM，无 Android 依赖，JVM 单测可验）。
 *
 * 口径：
 *  - 门禁：规范化有效、1..[MAX_OFFSET_SEGMENTS] 段的多段线均可偏移（直段 + 弧段混排）；
 *  - 侧别：tap 在规范化路径上最近段的切向 T，s = if (cross(T, tap-P) >= 0) +1 else -1；
 *    偏移方向 = s·d·n，n = (-T.y, T.x)（与 [OffsetOps.offsetLine] 同口径）；
 *  - 直段偏移：两端沿 s·d·n 平移；
 *  - 弧段同心偏移：R' = R − s·sign(sweep)·d，圆心/起始角/扫角不变，bulge 数值不变
 *    （同心保扫角）；R' ≤ [MIN_HALF_EXTENT] 或非有限 → 该弧塌陷 → 整体返回 null；
 *  - 相邻段连接：inside（turn 与 s 同号）求交裁剪/短段吃掉迭代；outside 先尝试
 *    miter（|I−V| ≤ MITER_LIMIT·d），超限回退 round join（以 V 为圆心、半径 d 的短弧）；
 *    线-线、线-弧、弧-弧相邻段均支持（弧延伸/裁剪按扫角重算 bulge）；共线/切线直通；
 *    180° 折返（U-turn）返回 null；
 *  - 自交清理：非相邻偏移段间检测交点（Line-Line / Line-Arc / Arc-Arc），
 *    闭环按交点切环并丢弃「被吃掉」一侧的环；开放路径自交或无法判定返回 null；
 *  - 输出校验：全有限、开放 ≥2 点 / 闭合 ≥3 点、bulges 有限且 |bulge| ≤ 399、圆弧扫角可表达；
 *    copy() 保留原样式字段与 isClosed。
 *
 * 所有内部几何用 Double 运算，输出转 Float；不修改源图元。
 */
object PolylineOffset {

    /** 外侧尖角 miter 长度上限（倍数 d）；超限回退 round join。 */
    const val MITER_LIMIT = 4f

    /** 单次偏移允许的输入段数上限（防 O(N²) 自交检测卡顿）。 */
    const val MAX_OFFSET_SEGMENTS = 512

    /** 最小可接受半宽/半径（世界单位；弧段同心偏移半径下限，与 OffsetOps 一致）。 */
    const val MIN_HALF_EXTENT = 0.5f

    private const val BULGE_LIMIT = 399.0
    private const val MIN_BULGE = 1e-4
    private const val MIN_CHORD = 1e-3
    private val MAX_ARC_SWEEP = 4.0 * atan(BULGE_LIMIT)
    private const val ANG_EPS = 1e-7
    private const val SUM_EPS = 1e-6
    private const val TWO_PI = 2.0 * PI
    private const val NEAR_FULL_EPS = 0.02
    private const val PARAM_EPS = 1e-7
    private const val ANG_TOL = 1e-6
    private const val MAX_CLEAN_ROUNDS = 64

    // ─── 公开入口 ───────────────────────────────────────────

    fun offset(
        p: PolylinePrimitive,
        tap: Point2D,
        distance: Float
    ): PolylinePrimitive? {
        if (!distance.isFinite() || distance <= 0f) return null
        if (!tap.x.isFinite() || !tap.y.isFinite()) return null
        val d = distance.toDouble()
        if (!d.isFinite() || d <= 0.0) return null
        if (!PolylineMath.isValid(p)) return null

        val norm = PolylineMath.normalize(p.vertices, p.bulges, p.isClosed) ?: return null
        val segCount = if (norm.isClosed) norm.vertices.size else norm.vertices.size - 1
        if (segCount < 1 || segCount > MAX_OFFSET_SEGMENTS) return null

        val origSegs = buildOriginalSegments(norm.vertices, norm.bulges, norm.isClosed)
        if (origSegs.isEmpty()) return null
        if (origSegs.size > MAX_OFFSET_SEGMENTS) return null

        val nearest = nearestSegment(origSegs, DPoint(tap.x.toDouble(), tap.y.toDouble()))
            ?: return null
        val side = if (cross(nearest.dir, DPoint(tap.x - nearest.point.x, tap.y - nearest.point.y)) >= 0.0) {
            1.0
        } else {
            -1.0
        }

        val lenEps = max(1e-9, d * 1e-9)
        val segs = ArrayList<Seg>(origSegs.size)
        for (s in origSegs) {
            val off = offsetSegment(s, side, d) ?: return null
            if (!off.start.isFinite() || !off.end.isFinite()) return null
            segs.add(off)
        }
        if (segs.isEmpty()) return null

        val snapEps = max(1e-5, d * 1e-5)
        if (!resolveJoins(segs, norm.isClosed, side, d, lenEps, snapEps)) return null

        val origPoly = p.copy(vertices = norm.vertices, bulges = norm.bulges, isClosed = norm.isClosed)
        val tapInsideOriginal = norm.isClosed && norm.vertices.size >= 3 &&
            PolylineMath.pointInPolygon(origPoly, tap.x, tap.y)
        if (!cleanSelfIntersections(segs, norm.isClosed, origPoly, tapInsideOriginal, d, snapEps)) {
            return null
        }

        return assemble(p, segs, norm.isClosed, d, snapEps)
    }

    // ─── 内部点/段模型 ──────────────────────────────────────

    private data class DPoint(val x: Double, val y: Double) {
        fun isFinite(): Boolean = x.isFinite() && y.isFinite()
    }

    private sealed class Seg {
        abstract val start: DPoint
        abstract val end: DPoint
        abstract fun pointAt(t: Double): DPoint
        abstract fun pointAtRaw(t: Double): DPoint
        abstract fun startTangent(): DPoint
        abstract fun endTangent(): DPoint
        abstract fun bulge(): Double
        abstract fun length(): Double
        abstract fun splitAt(t: Double): Pair<Seg?, Seg?>
        abstract fun kindName(): String

        /** 点在该段支撑几何上的参数（t=0 起点、t=1 终点，可超出 [0,1]），取最接近 target 的分支。 */
        abstract fun paramNear(pt: DPoint, target: Double): Double?

        /** 端点裁/延到参数 t 后的新段；长度 ≤ lenEps 或不可表达返回 null。 */
        abstract fun withEndParam(t: Double, lenEps: Double): Seg?

        /** 起点裁/延到参数 t 后的新段；长度 ≤ lenEps 或不可表达返回 null。 */
        abstract fun withStartParam(t: Double, lenEps: Double): Seg?

        fun normalAtStart(): DPoint {
            val t = startTangent()
            return DPoint(-t.y, t.x)
        }

        fun normalAtEnd(): DPoint {
            val t = endTangent()
            return DPoint(-t.y, t.x)
        }
    }

    private data class LineSeg(val a: DPoint, val b: DPoint) : Seg() {
        override val start: DPoint get() = a
        override val end: DPoint get() = b

        fun dir(): DPoint {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val l = hypot(dx, dy)
            if (!l.isFinite() || l <= 1e-15) return DPoint(0.0, 0.0)
            return DPoint(dx / l, dy / l)
        }

        override fun pointAt(t: Double): DPoint = pointAtRaw(t.coerceIn(0.0, 1.0))

        override fun pointAtRaw(t: Double): DPoint =
            DPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

        override fun startTangent(): DPoint = dir()
        override fun endTangent(): DPoint = dir()
        override fun bulge(): Double = 0.0
        override fun length(): Double = hypot(b.x - a.x, b.y - a.y)
        override fun kindName(): String = "L"

        override fun splitAt(t: Double): Pair<Seg?, Seg?> {
            val u = t.coerceIn(0.0, 1.0)
            val p = pointAt(u)
            val l = length()
            val aPart = if (u * l > 1e-9) LineSeg(a, p) else null
            val bPart = if ((1.0 - u) * l > 1e-9) LineSeg(p, b) else null
            return Pair(aPart, bPart)
        }

        override fun paramNear(pt: DPoint, target: Double): Double? {
            if (!pt.isFinite()) return null
            val dx = b.x - a.x
            val dy = b.y - a.y
            val lenSq = dx * dx + dy * dy
            if (lenSq <= 1e-20) return null
            val t = ((pt.x - a.x) * dx + (pt.y - a.y) * dy) / lenSq
            return if (t.isFinite()) t else null
        }

        override fun withEndParam(t: Double, lenEps: Double): Seg? {
            if (!t.isFinite() || t <= 0.0) return null
            val l = length()
            if (!l.isFinite() || l <= lenEps || t * l <= lenEps) return null
            val end = pointAtRaw(t)
            if (!end.isFinite()) return null
            return LineSeg(a, end)
        }

        override fun withStartParam(t: Double, lenEps: Double): Seg? {
            if (!t.isFinite() || t >= 1.0) return null
            val l = length()
            if (!l.isFinite() || l <= lenEps || (1.0 - t) * l <= lenEps) return null
            val st = pointAtRaw(t)
            if (!st.isFinite()) return null
            return LineSeg(st, b)
        }
    }

    private data class ArcSeg(
        val cx: Double,
        val cy: Double,
        val r: Double,
        val startAng: Double,
        val sweep: Double
    ) : Seg() {
        private val startPt: DPoint = pointAtAngle(startAng)
        private val endPt: DPoint = pointAtAngle(startAng + sweep)

        private fun pointAtAngle(theta: Double): DPoint =
            DPoint(cx + r * cos(theta), cy + r * sin(theta))

        override val start: DPoint get() = startPt
        override val end: DPoint get() = endPt

        override fun pointAt(t: Double): DPoint = pointAtRaw(t.coerceIn(0.0, 1.0))

        override fun pointAtRaw(t: Double): DPoint = pointAtAngle(startAng + sweep * t)

        override fun startTangent(): DPoint {
            val sgn = if (sweep >= 0.0) 1.0 else -1.0
            return DPoint(-sin(startAng) * sgn, cos(startAng) * sgn)
        }

        override fun endTangent(): DPoint {
            val sgn = if (sweep >= 0.0) 1.0 else -1.0
            val th = startAng + sweep
            return DPoint(-sin(th) * sgn, cos(th) * sgn)
        }

        override fun bulge(): Double = tan(sweep / 4.0)
        override fun length(): Double = abs(sweep) * r
        override fun kindName(): String = "A"

        override fun splitAt(t: Double): Pair<Seg?, Seg?> {
            val u = t.coerceIn(0.0, 1.0)
            val sw1 = sweep * u
            val sw2 = sweep * (1.0 - u)
            val aPart = if (abs(sw1) * r > 1e-9) ArcSeg(cx, cy, r, startAng, sw1) else null
            val bPart = if (abs(sw2) * r > 1e-9) ArcSeg(cx, cy, r, startAng + sw1, sw2) else null
            return Pair(aPart, bPart)
        }

        override fun paramNear(pt: DPoint, target: Double): Double? {
            if (!pt.isFinite() || !r.isFinite() || r <= 0.0) return null
            val sweepAbs = abs(sweep)
            if (sweepAbs <= 1e-12 || !sweepAbs.isFinite()) return null
            val theta = atan2(pt.y - cy, pt.x - cx)
            if (!theta.isFinite()) return null
            val rel = if (sweep >= 0.0) wrapPositive(theta - startAng) else wrapPositive(startAng - theta)
            val base = rel / sweepAbs
            val period = TWO_PI / sweepAbs
            val k = round((target - base) / period)
            val t = base + k * period
            return if (t.isFinite()) t else null
        }

        override fun withEndParam(t: Double, lenEps: Double): Seg? {
            if (!t.isFinite() || t <= 0.0) return null
            val newSweep = sweep * t
            if (!newSweep.isFinite() || abs(newSweep) < 1e-12) return null
            if (abs(newSweep) > MAX_ARC_SWEEP + 1e-9) return null
            if (abs(newSweep) * r <= lenEps) return null
            return ArcSeg(cx, cy, r, startAng, newSweep)
        }

        override fun withStartParam(t: Double, lenEps: Double): Seg? {
            if (!t.isFinite() || t >= 1.0) return null
            val newSweep = sweep * (1.0 - t)
            if (!newSweep.isFinite() || abs(newSweep) < 1e-12) return null
            if (abs(newSweep) > MAX_ARC_SWEEP + 1e-9) return null
            if (abs(newSweep) * r <= lenEps) return null
            return ArcSeg(cx, cy, r, startAng + sweep * t, newSweep)
        }
    }

    private data class NearestHit(val point: DPoint, val dir: DPoint, val distSq: Double)

    private fun buildArcSeg(a: DPoint, b: DPoint, bulge: Double): ArcSeg? {
        if (!bulge.isFinite() || abs(bulge) < MIN_BULGE) return null
        val c = dist(a, b)
        if (!c.isFinite() || c < MIN_CHORD) return null
        val ux = (b.x - a.x) / c
        val uy = (b.y - a.y) / c
        // A→B 视觉左侧法向（屏幕 y 向下，与 ArcMath.arcFromEndsBulge 同式，但全程 Double）
        val nx = uy
        val ny = -ux
        val mx = (a.x + b.x) / 2.0
        val my = (a.y + b.y) / 2.0
        val bAbs = abs(bulge)
        val r = c * (1.0 + bulge * bulge) / (4.0 * bAbs)
        val off = c * (1.0 - bulge * bulge) / (4.0 * bulge)
        val cx = mx - nx * off
        val cy = my - ny * off
        val start = atan2(a.y - cy, a.x - cx)
        val sweep = 4.0 * atan(bulge)
        if (!r.isFinite() || !cx.isFinite() || !cy.isFinite() || !start.isFinite() || !sweep.isFinite()) return null
        if (r <= 0.0 || abs(sweep) < 1e-12 || abs(sweep) > MAX_ARC_SWEEP + 1e-9) return null
        return ArcSeg(cx, cy, r, start, sweep)
    }

    private fun buildOriginalSegments(
        verts: List<Point2D>,
        bulges: List<Float>,
        closed: Boolean
    ): List<Seg> {
        val n = verts.size
        if (n < 2) return emptyList()
        val sc = if (closed) n else n - 1
        val out = ArrayList<Seg>(sc)
        for (i in 0 until sc) {
            val ap = verts[i]
            val bp = verts[(i + 1) % n]
            val a = DPoint(ap.x.toDouble(), ap.y.toDouble())
            val b = DPoint(bp.x.toDouble(), bp.y.toDouble())
            if (!a.isFinite() || !b.isFinite()) return emptyList()
            val bulge = PolylineMath.bulgeAt(bulges, i).toDouble()
            if (abs(bulge) >= MIN_BULGE) {
                val arc = buildArcSeg(a, b, bulge)
                if (arc != null) {
                    out.add(arc)
                    continue
                }
            }
            val len = dist(a, b)
            if (!len.isFinite() || len <= 1e-9) continue
            out.add(LineSeg(a, b))
        }
        return out
    }

    private fun offsetSegment(seg: Seg, side: Double, d: Double): Seg? = when (seg) {
        is LineSeg -> {
            val dir = seg.dir()
            if (!dir.isFinite()) return null
            val n = DPoint(-dir.y, dir.x)
            val ox = side * d * n.x
            val oy = side * d * n.y
            val a = DPoint(seg.a.x + ox, seg.a.y + oy)
            val b = DPoint(seg.b.x + ox, seg.b.y + oy)
            if (!a.isFinite() || !b.isFinite()) null else LineSeg(a, b)
        }
        is ArcSeg -> {
            val sgn = if (seg.sweep >= 0.0) 1.0 else -1.0
            val rNew = seg.r - side * sgn * d
            if (!rNew.isFinite() || rNew <= MIN_HALF_EXTENT.toDouble()) null
            else ArcSeg(seg.cx, seg.cy, rNew, seg.startAng, seg.sweep)
        }
    }

    private fun nearestOnSeg(seg: Seg, q: DPoint): NearestHit? = when (seg) {
        is LineSeg -> {
            val dx = seg.b.x - seg.a.x
            val dy = seg.b.y - seg.a.y
            val lenSq = dx * dx + dy * dy
            if (!lenSq.isFinite() || lenSq <= 1e-20) null
            else {
                val t = (((q.x - seg.a.x) * dx + (q.y - seg.a.y) * dy) / lenSq).coerceIn(0.0, 1.0)
                val px = seg.a.x + t * dx
                val py = seg.a.y + t * dy
                val dxq = q.x - px
                val dyq = q.y - py
                NearestHit(DPoint(px, py), seg.dir(), dxq * dxq + dyq * dyq)
            }
        }
        is ArcSeg -> {
            if (!seg.r.isFinite() || seg.r <= 0.0) null
            else {
                val dx = q.x - seg.cx
                val dy = q.y - seg.cy
                val dCent = hypot(dx, dy)
                if (!dCent.isFinite()) null
                else if (dCent <= 1e-12) {
                    NearestHit(seg.start, seg.startTangent(), seg.r * seg.r)
                } else {
                    val theta = atan2(dy, dx)
                    val sweepAbs = abs(seg.sweep)
                    val rel = if (seg.sweep >= 0.0) wrapPositive(theta - seg.startAng)
                    else wrapPositive(seg.startAng - theta)
                    if (rel <= sweepAbs + ANG_TOL) {
                        val t = (rel / sweepAbs).coerceIn(0.0, 1.0)
                        val pt = seg.pointAtRaw(t)
                        val sgn = if (seg.sweep >= 0.0) 1.0 else -1.0
                        val th = seg.startAng + seg.sweep * t
                        val tangent = DPoint(-sin(th) * sgn, cos(th) * sgn)
                        val ddx = q.x - pt.x
                        val ddy = q.y - pt.y
                        NearestHit(pt, tangent, ddx * ddx + ddy * ddy)
                    } else {
                        val dsx = q.x - seg.start.x
                        val dsy = q.y - seg.start.y
                        val dex = q.x - seg.end.x
                        val dey = q.y - seg.end.y
                        val ds = dsx * dsx + dsy * dsy
                        val de = dex * dex + dey * dey
                        if (ds <= de) NearestHit(seg.start, seg.startTangent(), ds)
                        else NearestHit(seg.end, seg.endTangent(), de)
                    }
                }
            }
        }
    }

    private fun nearestSegment(segs: List<Seg>, q: DPoint): NearestHit? {
        var best: NearestHit? = null
        for (s in segs) {
            val hit = nearestOnSeg(s, q) ?: continue
            val cur = best
            if (cur == null || hit.distSq < cur.distSq) best = hit
        }
        return best
    }

    // ─── 基础向量工具 ──────────────────────────────────────

    private fun cross(a: DPoint, b: DPoint): Double = a.x * b.y - a.y * b.x
    private fun dot(a: DPoint, b: DPoint): Double = a.x * b.x + a.y * b.y
    private fun dist(a: DPoint, b: DPoint): Double = hypot(a.x - b.x, a.y - b.y)
    private fun distSq(a: DPoint, b: DPoint): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return dx * dx + dy * dy
    }

    private fun pointsClose(a: DPoint, b: DPoint, eps: Double): Boolean = dist(a, b) <= eps

    private fun midpoint(a: DPoint, b: DPoint): DPoint =
        DPoint((a.x + b.x) / 2.0, (a.y + b.y) / 2.0)

    // ─── 支撑几何求交 ──────────────────────────────────────

    private sealed class OrigSupport {
        data class Lin(val p: DPoint, val dir: DPoint) : OrigSupport()
        data class Cir(val cx: Double, val cy: Double, val r: Double) : OrigSupport()
    }

    private fun originalSupportOf(seg: Seg, side: Double, d: Double): OrigSupport? = when (seg) {
        is LineSeg -> {
            val dir = seg.dir()
            if (!dir.isFinite()) return null
            val n = DPoint(-dir.y, dir.x)
            val p = DPoint(seg.a.x - side * d * n.x, seg.a.y - side * d * n.y)
            if (p.isFinite()) OrigSupport.Lin(p, dir) else null
        }
        is ArcSeg -> {
            val sgn = if (seg.sweep >= 0.0) 1.0 else -1.0
            val r0 = seg.r + side * sgn * d
            if (r0.isFinite() && r0 > 0.0) OrigSupport.Cir(seg.cx, seg.cy, r0) else null
        }
    }

    private fun lineLineSupport(p: DPoint, dirA: DPoint, q: DPoint, dirB: DPoint): List<DPoint> {
        val denom = cross(dirA, dirB)
        if (abs(denom) <= 1e-12) return emptyList()
        val diff = DPoint(q.x - p.x, q.y - p.y)
        val u = cross(diff, dirB) / denom
        if (!u.isFinite()) return emptyList()
        val pt = DPoint(p.x + u * dirA.x, p.y + u * dirA.y)
        return if (pt.isFinite()) listOf(pt) else emptyList()
    }

    private fun lineCircleSupport(p: DPoint, dir: DPoint, cx: Double, cy: Double, r: Double): List<DPoint> {
        if (!r.isFinite() || r <= 0.0) return emptyList()
        val fx = p.x - cx
        val fy = p.y - cy
        val qa = dir.x * dir.x + dir.y * dir.y
        if (!qa.isFinite() || qa <= 1e-18) return emptyList()
        val qb = 2.0 * (fx * dir.x + fy * dir.y)
        val qc = fx * fx + fy * fy - r * r
        val disc = qb * qb - 4.0 * qa * qc
        val tol = 1e-9 * max(1.0, qb * qb + abs(4.0 * qa * qc))
        if (disc < -tol) return emptyList()
        val sq = sqrt(max(0.0, disc))
        val t1 = (-qb - sq) / (2.0 * qa)
        val t2 = (-qb + sq) / (2.0 * qa)
        val out = ArrayList<DPoint>(2)
        fun add(t: Double) {
            if (!t.isFinite()) return
            val pt = DPoint(p.x + t * dir.x, p.y + t * dir.y)
            if (pt.isFinite()) out.add(pt)
        }
        add(t1)
        if (abs(t1 - t2) > 1e-9) add(t2)
        return out
    }

    private fun circleCircleSupport(
        cx1: Double, cy1: Double, r1: Double,
        cx2: Double, cy2: Double, r2: Double
    ): List<DPoint> {
        if (!r1.isFinite() || !r2.isFinite() || r1 <= 0.0 || r2 <= 0.0) return emptyList()
        val dx = cx2 - cx1
        val dy = cy2 - cy1
        val dCent = hypot(dx, dy)
        val geomTol = 1e-9 * max(1.0, max(r1, r2))
        if (!dCent.isFinite()) return emptyList()
        if (dCent <= geomTol) return emptyList() // 同心：无孤立交点
        val rSum = r1 + r2
        val rDiff = abs(r1 - r2)
        if (dCent > rSum + geomTol || dCent < rDiff - geomTol) return emptyList()
        val aDist = (r1 * r1 - r2 * r2 + dCent * dCent) / (2.0 * dCent)
        val hSq = r1 * r1 - aDist * aDist
        if (!hSq.isFinite()) return emptyList()
        if (hSq < -geomTol * max(1.0, r1)) return emptyList()
        val h = sqrt(max(0.0, hSq))
        val ex = dx / dCent
        val ey = dy / dCent
        val mx = cx1 + ex * aDist
        val my = cy1 + ey * aDist
        val p1 = DPoint(mx - ey * h, my + ex * h)
        val p2 = DPoint(mx + ey * h, my - ex * h)
        val out = ArrayList<DPoint>(2)
        if (p1.isFinite()) out.add(p1)
        if (h > 1e-9 && p2.isFinite() && dist(p1, p2) > 1e-9) out.add(p2)
        return out
    }

    private fun supportIntersections(a: Seg, b: Seg): List<DPoint> = when {
        a is LineSeg && b is LineSeg -> lineLineSupport(a.a, a.dir(), b.a, b.dir())
        a is LineSeg && b is ArcSeg -> lineCircleSupport(a.a, a.dir(), b.cx, b.cy, b.r)
        a is ArcSeg && b is LineSeg -> lineCircleSupport(b.a, b.dir(), a.cx, a.cy, a.r)
        a is ArcSeg && b is ArcSeg -> circleCircleSupport(a.cx, a.cy, a.r, b.cx, b.cy, b.r)
        else -> emptyList()
    }

    private fun supportIntersections(a: OrigSupport, b: OrigSupport): List<DPoint> = when (a) {
        is OrigSupport.Lin -> when (b) {
            is OrigSupport.Lin -> lineLineSupport(a.p, a.dir, b.p, b.dir)
            is OrigSupport.Cir -> lineCircleSupport(a.p, a.dir, b.cx, b.cy, b.r)
        }
        is OrigSupport.Cir -> when (b) {
            is OrigSupport.Lin -> lineCircleSupport(b.p, b.dir, a.cx, a.cy, a.r)
            is OrigSupport.Cir -> circleCircleSupport(a.cx, a.cy, a.r, b.cx, b.cy, b.r)
        }
    }

    private fun originalVertexOf(a: Seg, b: Seg, side: Double, d: Double): DPoint? {
        val sa = originalSupportOf(a, side, d) ?: return null
        val sb = originalSupportOf(b, side, d) ?: return null
        val hits = supportIntersections(sa, sb)
        if (hits.isEmpty()) return null
        val na = a.normalAtEnd()
        val nb = b.normalAtStart()
        val backA = DPoint(a.end.x - side * d * na.x, a.end.y - side * d * na.y)
        val backB = DPoint(b.start.x - side * d * nb.x, b.start.y - side * d * nb.y)
        val mid = midpoint(backA, backB)
        return hits.minByOrNull { dist(it, mid) }
    }

    private data class JoinCand(val tA: Double, val tB: Double, val point: DPoint)

    private fun joinCandidates(a: Seg, b: Seg): List<JoinCand> =
        supportIntersections(a, b).mapNotNull { pt ->
            val tA = a.paramNear(pt, 1.0) ?: return@mapNotNull null
            val tB = b.paramNear(pt, 0.0) ?: return@mapNotNull null
            if (!tA.isFinite() || !tB.isFinite() || !pt.isFinite()) null
            else JoinCand(tA, tB, pt)
        }

    private fun chooseCandidate(cands: List<JoinCand>, lenA: Double, lenB: Double): JoinCand? =
        cands.minByOrNull { abs(it.tA - 1.0) * lenA + abs(it.tB) * lenB }

    // ─── 相邻偏移段连接 ────────────────────────────────────

    private sealed class JoinOutcome {
        data class Replace(val a: Seg, val b: Seg) : JoinOutcome()
        data class InsertArc(val a: Seg, val b: Seg, val arc: ArcSeg) : JoinOutcome()
        object EatFirst : JoinOutcome()
        object EatSecond : JoinOutcome()
        object Fail : JoinOutcome()
    }

    /**
     * 迭代解决所有相邻偏移段的端点连接：每次扫描找到第一对端点不重合的相邻段，
     * 按 inside 裁剪 / outside miter / round join / 共线切线直通 / 吃段 处理；
     * 结构变化（吃段/插弧）后重新扫描，上限 4N+64 防死循环。
     */
    private fun resolveJoins(
        segs: MutableList<Seg>,
        isClosed: Boolean,
        side: Double,
        d: Double,
        lenEps: Double,
        snapEps: Double
    ): Boolean {
        val initial = max(1, segs.size)
        val maxIter = initial * 4 + 64
        var iter = 0
        while (iter++ < maxIter) {
            var changed = false
            val n = segs.size
            if (n == 0) return false
            if (isClosed && n < 3) return false
            for (i in 0 until n) {
                if (!isClosed && i == n - 1) break
                val j = (i + 1) % n
                val a = segs[i]
                val b = segs[j]
                if (pointsClose(a.end, b.start, snapEps)) {
                    // 端点已重合：对齐公共端点（直线段可微移端点），消除输出首尾微小缝隙。
                    when {
                        a is LineSeg && b is LineSeg -> {
                            val mid = midpoint(a.end, b.start)
                            if (a.end != mid || b.start != mid) {
                                segs[i] = a.copy(b = mid)
                                segs[j] = b.copy(a = mid)
                                changed = true
                                break
                            }
                        }
                        a is LineSeg && b is ArcSeg -> {
                            if (a.end != b.start) {
                                segs[i] = a.copy(b = b.start)
                                changed = true
                                break
                            }
                        }
                        a is ArcSeg && b is LineSeg -> {
                            if (b.a != a.end) {
                                segs[j] = b.copy(a = a.end)
                                changed = true
                                break
                            }
                        }
                        else -> Unit
                    }
                    continue
                }
                when (val out = resolvePair(a, b, side, d, lenEps, snapEps)) {
                    is JoinOutcome.Replace -> {
                        segs[i] = out.a
                        segs[j] = out.b
                        changed = true
                        break
                    }
                    is JoinOutcome.InsertArc -> {
                        segs[i] = out.a
                        if (j == 0) {
                            // 闭合接缝 (i=n-1 -> j=0)：[old0..oldN-1] 替换为 [arc, newB, ..., newA]
                            segs[j] = out.b
                            segs.add(0, out.arc)
                        } else {
                            segs[j] = out.b
                            segs.add(j, out.arc)
                        }
                        changed = true
                        break
                    }
                    JoinOutcome.EatFirst -> {
                        segs.removeAt(i)
                        changed = true
                        break
                    }
                    JoinOutcome.EatSecond -> {
                        segs.removeAt(j)
                        changed = true
                        break
                    }
                    JoinOutcome.Fail -> return false
                }
            }
            if (!changed) {
                // 最终再确认所有相邻端点重合（开放路径不约束首尾自由端）
                val m = segs.size
                if (m == 0) return false
                if (isClosed && m < 3) return false
                for (k in 0 until m) {
                    if (!isClosed && k == m - 1) break
                    val nx = (k + 1) % m
                    if (!pointsClose(segs[k].end, segs[nx].start, snapEps)) return false
                }
                return true
            }
        }
        return false
    }

    private fun resolvePair(
        a: Seg,
        b: Seg,
        side: Double,
        d: Double,
        lenEps: Double,
        snapEps: Double
    ): JoinOutcome {
        // 直段-直段保持的精确路径与判定口径不变。
        if (a is LineSeg && b is LineSeg) return resolveLineLinePair(a, b, side, d, lenEps, snapEps)
        return resolveCurvedPair(a, b, side, d, lenEps, snapEps)
    }

    private fun resolveLineLinePair(
        a: LineSeg,
        b: LineSeg,
        side: Double,
        d: Double,
        lenEps: Double,
        snapEps: Double
    ): JoinOutcome {
        val dirA = a.dir()
        val dirB = b.dir()
        val lenA = a.length()
        val lenB = b.length()
        if (!dirA.isFinite() || !dirB.isFinite()) return JoinOutcome.Fail
        if (lenA <= lenEps || lenB <= lenEps) return JoinOutcome.Fail

        val turn = cross(dirA, dirB)
        val dotVal = dot(dirA, dirB)
        val sumLen = hypot(dirA.x + dirB.x, dirA.y + dirB.y)
        if (sumLen <= SUM_EPS || (abs(turn) <= ANG_EPS && dotVal < 0.0)) return JoinOutcome.Fail

        if (abs(turn) <= ANG_EPS) {
            if (dotVal < 0.0) return JoinOutcome.Fail
            // 共线直通：检查两段确实共线（平行但异线无法连接）
            val delta = DPoint(b.start.x - a.start.x, b.start.y - a.start.y)
            val perp = abs(cross(dirA, delta))
            if (perp > snapEps) return JoinOutcome.Fail
            val mid = midpoint(a.end, b.start)
            val projA = dot(DPoint(mid.x - a.start.x, mid.y - a.start.y), dirA)
            val projB = dot(DPoint(b.end.x - mid.x, b.end.y - mid.y), dirB)
            if (projA <= lenEps || projB <= lenEps) return JoinOutcome.Fail
            return JoinOutcome.Replace(LineSeg(a.start, mid), LineSeg(mid, b.end))
        }

        // 支撑线交点：a.start + u·dirA = b.start + v·dirB
        val diff = DPoint(b.start.x - a.start.x, b.start.y - a.start.y)
        val u = cross(diff, dirB) / turn
        val v = cross(diff, dirA) / turn
        if (!u.isFinite() || !v.isFinite()) return JoinOutcome.Fail
        val ix = a.start.x + u * dirA.x
        val iy = a.start.y + u * dirA.y
        val inter = DPoint(ix, iy)
        if (!inter.isFinite()) return JoinOutcome.Fail

        val inside = turn * side > 0.0
        if (inside) {
            // 收敛侧：交点不在 a 的前向有效范围（在 a.start 之前）→ a 被吃掉
            if (u <= lenEps) return JoinOutcome.EatFirst
            // 交点在 b 的末端之后 → b 被吃掉
            if (v >= lenB - lenEps) return JoinOutcome.EatSecond
            if (v < -lenEps || u > lenA + lenEps) return JoinOutcome.Fail
            val projA = dot(DPoint(inter.x - a.start.x, inter.y - a.start.y), dirA)
            val projBEnd = dot(DPoint(b.end.x - inter.x, b.end.y - inter.y), dirB)
            if (projA <= lenEps) return JoinOutcome.EatFirst
            if (projBEnd <= lenEps) return JoinOutcome.EatSecond
            return JoinOutcome.Replace(LineSeg(a.start, inter), LineSeg(inter, b.end))
        }

        // 发散侧（outside）：先算原始折角 V（两条偏移线各回退 s·d·n 后的交点）
        val nA = DPoint(-dirA.y, dirA.x)
        val nB = DPoint(-dirB.y, dirB.x)
        val a0 = DPoint(a.start.x - side * d * nA.x, a.start.y - side * d * nA.y)
        val b0 = DPoint(b.start.x - side * d * nB.x, b.start.y - side * d * nB.y)
        val diff0 = DPoint(b0.x - a0.x, b0.y - a0.y)
        val u0 = cross(diff0, dirB) / turn
        if (!u0.isFinite()) return JoinOutcome.Fail
        val vx = a0.x + u0 * dirA.x
        val vy = a0.y + u0 * dirA.y
        val vertex = DPoint(vx, vy)
        if (!vertex.isFinite()) return JoinOutcome.Fail

        val miterDist = dist(inter, vertex)
        if (!miterDist.isFinite()) return JoinOutcome.Fail
        if (miterDist <= MITER_LIMIT.toDouble() * d + 1e-9) {
            val projA = dot(DPoint(inter.x - a.start.x, inter.y - a.start.y), dirA)
            val projBEnd = dot(DPoint(b.end.x - inter.x, b.end.y - inter.y), dirB)
            if (projA <= lenEps || projBEnd <= lenEps) return JoinOutcome.Fail
            return JoinOutcome.Replace(LineSeg(a.start, inter), LineSeg(inter, b.end))
        }

        // round join：以 V 为圆心、d 为半径的短弧连接两偏移线端点
        val uA = DPoint(side * nA.x, side * nA.y)
        val uB = DPoint(side * nB.x, side * nB.y)
        val arcStart = DPoint(vertex.x + d * uA.x, vertex.y + d * uA.y)
        val arcEnd = DPoint(vertex.x + d * uB.x, vertex.y + d * uB.y)
        if (!arcStart.isFinite() || !arcEnd.isFinite()) return JoinOutcome.Fail
        val projA = dot(DPoint(arcStart.x - a.start.x, arcStart.y - a.start.y), dirA)
        val projBEnd = dot(DPoint(b.end.x - arcEnd.x, b.end.y - arcEnd.y), dirB)
        if (projA <= lenEps || projBEnd <= lenEps) return JoinOutcome.Fail
        val startAng = atan2(uA.y, uA.x)
        val sweep = atan2(cross(uA, uB), dot(uA, uB))
        if (!sweep.isFinite() || abs(sweep) <= 1e-9 || abs(sweep) >= PI - 1e-9) {
            return JoinOutcome.Fail
        }
        if (abs(sweep) >= TWO_PI - NEAR_FULL_EPS) return JoinOutcome.Fail
        val arc = ArcSeg(vertex.x, vertex.y, d, startAng, sweep)
        val newA = LineSeg(a.start, arc.start)
        val newB = LineSeg(arc.end, b.end)
        if (newA.length() <= lenEps || newB.length() <= lenEps) return JoinOutcome.Fail
        return JoinOutcome.InsertArc(newA, newB, arc)
    }

    private fun resolveCurvedPair(
        a: Seg,
        b: Seg,
        side: Double,
        d: Double,
        lenEps: Double,
        snapEps: Double
    ): JoinOutcome {
        val dirA = a.endTangent()
        val dirB = b.startTangent()
        if (!dirA.isFinite() || !dirB.isFinite()) return JoinOutcome.Fail
        val lenA = a.length()
        val lenB = b.length()
        if (!lenA.isFinite() || !lenB.isFinite() || lenA <= lenEps || lenB <= lenEps) return JoinOutcome.Fail

        val turn = cross(dirA, dirB)
        val dotVal = dot(dirA, dirB)
        val sumLen = hypot(dirA.x + dirB.x, dirA.y + dirB.y)
        if (sumLen <= SUM_EPS || (abs(turn) <= ANG_EPS && dotVal < 0.0)) return JoinOutcome.Fail

        if (abs(turn) <= ANG_EPS) {
            if (dotVal < 0.0) return JoinOutcome.Fail
            // 切线连续（线-弧/弧-弧相切）：支撑几何在端点处相接，直接对齐到切点。
            val hits = supportIntersections(a, b)
            val best = hits.minByOrNull { dist(it, a.end) + dist(it, b.start) } ?: return JoinOutcome.Fail
            val tol = max(snapEps, 1e-4 * max(1.0, d))
            if (!pointsClose(best, a.end, tol) || !pointsClose(best, b.start, tol)) return JoinOutcome.Fail
            val tA = a.paramNear(best, 1.0) ?: return JoinOutcome.Fail
            val tB = b.paramNear(best, 0.0) ?: return JoinOutcome.Fail
            val newA = a.withEndParam(tA, lenEps) ?: return JoinOutcome.Fail
            val newB = b.withStartParam(tB, lenEps) ?: return JoinOutcome.Fail
            if (newA.length() <= lenEps || newB.length() <= lenEps) return JoinOutcome.Fail
            return JoinOutcome.Replace(newA, newB)
        }

        val inside = turn * side > 0.0
        val candidates = joinCandidates(a, b)
        val epsTA = lenEps / lenA
        val epsTB = lenEps / lenB
        val cand = chooseCandidate(candidates, lenA, lenB)

        if (inside) {
            if (cand == null) {
                // 无交点：较短段被吃掉，迭代后由前后段继续求交
                return if (lenA <= lenB) JoinOutcome.EatFirst else JoinOutcome.EatSecond
            }
            if (cand.tA <= epsTA) return JoinOutcome.EatFirst
            if (cand.tB >= 1.0 - epsTB) return JoinOutcome.EatSecond
            if (cand.tB < -epsTB || cand.tA > 1.0 + epsTA) return JoinOutcome.Fail
            val newA = a.withEndParam(cand.tA, lenEps) ?: return JoinOutcome.EatFirst
            val newB = b.withStartParam(cand.tB, lenEps) ?: return JoinOutcome.EatSecond
            if (newA.length() <= lenEps) return JoinOutcome.EatFirst
            if (newB.length() <= lenEps) return JoinOutcome.EatSecond
            return JoinOutcome.Replace(newA, newB)
        }

        val vertex = originalVertexOf(a, b, side, d)
        if (cand != null && vertex != null) {
            val miterDist = dist(cand.point, vertex)
            if (miterDist.isFinite() && miterDist <= MITER_LIMIT.toDouble() * d + 1e-9) {
                val newA = a.withEndParam(cand.tA, lenEps)
                val newB = b.withStartParam(cand.tB, lenEps)
                if (newA != null && newB != null &&
                    newA.length() > lenEps && newB.length() > lenEps
                ) {
                    return JoinOutcome.Replace(newA, newB)
                }
            }
        }
        if (vertex == null) return JoinOutcome.Fail

        // round join：以原折角 V 为圆心、半径 d 的短弧连接两偏移段端点
        val nA = DPoint(-dirA.y, dirA.x)
        val nB = DPoint(-dirB.y, dirB.x)
        val uA = DPoint(side * nA.x, side * nA.y)
        val uB = DPoint(side * nB.x, side * nB.y)
        val arcStart = DPoint(vertex.x + d * uA.x, vertex.y + d * uA.y)
        val arcEnd = DPoint(vertex.x + d * uB.x, vertex.y + d * uB.y)
        if (!arcStart.isFinite() || !arcEnd.isFinite()) return JoinOutcome.Fail
        val tA = a.paramNear(arcStart, 1.0) ?: return JoinOutcome.Fail
        val tB = b.paramNear(arcEnd, 0.0) ?: return JoinOutcome.Fail
        val newA = a.withEndParam(tA, lenEps) ?: return JoinOutcome.Fail
        val newB = b.withStartParam(tB, lenEps) ?: return JoinOutcome.Fail
        if (newA.length() <= lenEps || newB.length() <= lenEps) return JoinOutcome.Fail
        val startAng = atan2(uA.y, uA.x)
        val sweep = atan2(cross(uA, uB), dot(uA, uB))
        if (!sweep.isFinite() || abs(sweep) <= 1e-9 || abs(sweep) >= PI - 1e-9) {
            return JoinOutcome.Fail
        }
        if (abs(sweep) >= TWO_PI - NEAR_FULL_EPS || abs(sweep) > MAX_ARC_SWEEP) {
            return JoinOutcome.Fail
        }
        val arc = ArcSeg(vertex.x, vertex.y, d, startAng, sweep)
        if (!pointsClose(newA.end, arc.start, max(1e-6, snapEps)) ||
            !pointsClose(newB.start, arc.end, max(1e-6, snapEps))
        ) return JoinOutcome.Fail
        return JoinOutcome.InsertArc(newA, newB, arc)
    }

    // ─── 自交检测 / 环清理 ─────────────────────────────────

    private data class RawHit(val tA: Double, val tB: Double, val point: DPoint)
    private class PairHits(val hits: List<RawHit>, val overlap: Boolean)

    private sealed class ScanResult {
        object None : ScanResult()
        object Overlap : ScanResult()
        data class Cross(
            val i: Int,
            val j: Int,
            val ti: Double,
            val tj: Double,
            val point: DPoint
        ) : ScanResult()
    }

    private fun findSelfIntersection(segs: List<Seg>, isClosed: Boolean): ScanResult {
        val n = segs.size
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (j == i + 1) continue
                if (isClosed && i == 0 && j == n - 1) continue
                val res = intersectSegments(segs[i], segs[j])
                if (res.overlap) return ScanResult.Overlap
                if (res.hits.isNotEmpty()) {
                    // 取第一处交点；若参数落在端点且是相邻段之外的接触也按自交处理
                    val hit = res.hits.minByOrNull { it.tA + it.tB } ?: continue
                    val ti = hit.tA.coerceIn(0.0, 1.0)
                    val tj = hit.tB.coerceIn(0.0, 1.0)
                    return ScanResult.Cross(i, j, ti, tj, hit.point)
                }
            }
        }
        return ScanResult.None
    }

    private fun intersectSegments(a: Seg, b: Seg): PairHits = when {
        a is LineSeg && b is LineSeg -> intersectLineLine(a, b)
        a is LineSeg && b is ArcSeg -> intersectLineArc(a, b)
        a is ArcSeg && b is LineSeg -> intersectLineArc(b, a).let { swapHits(it) }
        a is ArcSeg && b is ArcSeg -> intersectArcArc(a, b)
        else -> PairHits(emptyList(), false)
    }

    private fun swapHits(p: PairHits): PairHits =
        PairHits(p.hits.map { RawHit(it.tB, it.tA, it.point) }, p.overlap)

    private fun intersectLineLine(a: LineSeg, b: LineSeg): PairHits {
        val r = DPoint(a.b.x - a.a.x, a.b.y - a.a.y)
        val s = DPoint(b.b.x - b.a.x, b.b.y - b.a.y)
        val denom = cross(r, s)
        val rLen = hypot(r.x, r.y)
        val sLen = hypot(s.x, s.y)
        if (rLen <= 1e-12 || sLen <= 1e-12) return PairHits(emptyList(), false)
        val qp = DPoint(b.a.x - a.a.x, b.a.y - a.a.y)
        val parallelEps = 1e-9 * rLen * sLen
        if (abs(denom) <= parallelEps) {
            // 平行：检查共线重叠（重叠长度 > 阈值 → 无法干净切环，返回 overlap）
            val perp = abs(cross(qp, r)) / rLen
            if (perp > 1e-7 * max(1.0, max(rLen, sLen))) return PairHits(emptyList(), false)
            val ux = r.x / rLen
            val uy = r.y / rLen
            val aMin = minOf(0.0, rLen)
            val aMax = maxOf(0.0, rLen)
            val bT0 = qp.x * ux + qp.y * uy
            val bT1 = bT0 + s.x * ux + s.y * uy
            val bMin = minOf(bT0, bT1)
            val bMax = maxOf(bT0, bT1)
            val lo = max(aMin, bMin)
            val hi = min(aMax, bMax)
            if (hi - lo > max(1e-6, 1e-7 * max(1.0, rLen))) {
                return PairHits(emptyList(), true)
            }
            return PairHits(emptyList(), false)
        }
        val t = cross(qp, s) / denom
        val u = cross(qp, r) / denom
        if (t < -PARAM_EPS || t > 1.0 + PARAM_EPS || u < -PARAM_EPS || u > 1.0 + PARAM_EPS) {
            return PairHits(emptyList(), false)
        }
        val tc = t.coerceIn(0.0, 1.0)
        val uc = u.coerceIn(0.0, 1.0)
        val pt = DPoint(a.a.x + tc * r.x, a.a.y + tc * r.y)
        return PairHits(listOf(RawHit(tc, uc, pt)), false)
    }

    private fun intersectLineArc(line: LineSeg, arc: ArcSeg): PairHits {
        val px = line.a.x
        val py = line.a.y
        val dx = line.b.x - line.a.x
        val dy = line.b.y - line.a.y
        val fx = px - arc.cx
        val fy = py - arc.cy
        val qa = dx * dx + dy * dy
        if (qa <= 1e-18) return PairHits(emptyList(), false)
        val qb = 2.0 * (fx * dx + fy * dy)
        val qc = fx * fx + fy * fy - arc.r * arc.r
        val disc = qb * qb - 4.0 * qa * qc
        val discTol = 1e-9 * max(1.0, qb * qb + abs(4.0 * qa * qc))
        if (disc < -discTol) return PairHits(emptyList(), false)
        val sqrtD = sqrt(max(0.0, disc))
        val t1 = (-qb - sqrtD) / (2.0 * qa)
        val t2 = (-qb + sqrtD) / (2.0 * qa)
        val roots = if (abs(t1 - t2) <= 1e-12) listOf(t1) else listOf(t1, t2)
        val out = ArrayList<RawHit>(2)
        for (tRaw in roots) {
            if (tRaw < -PARAM_EPS || tRaw > 1.0 + PARAM_EPS) continue
            val t = tRaw.coerceIn(0.0, 1.0)
            val ix = px + t * dx
            val iy = py + t * dy
            val pt = DPoint(ix, iy)
            val u = arcParamOf(arc, pt)
            if (u == null) continue
            out.add(RawHit(t, u.coerceIn(0.0, 1.0), pt))
        }
        return PairHits(out, false)
    }

    private fun intersectArcArc(a: ArcSeg, b: ArcSeg): PairHits {
        val dx = b.cx - a.cx
        val dy = b.cy - a.cy
        val dCent = hypot(dx, dy)
        val rSum = a.r + b.r
        val rDiff = abs(a.r - b.r)
        val geomTol = 1e-9 * max(1.0, max(a.r, b.r))
        if (dCent <= geomTol) {
            if (abs(a.r - b.r) <= geomTol) {
                // 同心同径：可能弧重叠（保守判为无法清理，交回 null）
                return PairHits(emptyList(), true)
            }
            return PairHits(emptyList(), false)
        }
        if (dCent > rSum + geomTol || dCent < rDiff - geomTol) return PairHits(emptyList(), false)
        val aDist = (a.r * a.r - b.r * b.r + dCent * dCent) / (2.0 * dCent)
        val hSq = a.r * a.r - aDist * aDist
        if (hSq < -geomTol * max(1.0, a.r)) return PairHits(emptyList(), false)
        val h = sqrt(max(0.0, hSq))
        val ex = dx / dCent
        val ey = dy / dCent
        val mx = a.cx + ex * aDist
        val my = a.cy + ey * aDist
        val p1 = DPoint(mx - ey * h, my + ex * h)
        val p2 = DPoint(mx + ey * h, my - ex * h)
        val points = if (h <= 1e-12) listOf(p1) else listOf(p1, p2)
        val out = ArrayList<RawHit>(2)
        for (pt in points) {
            val ua = arcParamOf(a, pt) ?: continue
            val ub = arcParamOf(b, pt) ?: continue
            out.add(RawHit(ua.coerceIn(0.0, 1.0), ub.coerceIn(0.0, 1.0), pt))
        }
        return PairHits(out, false)
    }

    /** 点是否落在弧段角度范围内；是则返回弧参数 u∈[0,1]，否则 null。 */
    private fun arcParamOf(arc: ArcSeg, pt: DPoint): Double? {
        if (!pt.isFinite()) return null
        val theta = atan2(pt.y - arc.cy, pt.x - arc.cx)
        val sweepAbs = abs(arc.sweep)
        if (!theta.isFinite() || sweepAbs <= 1e-12) return null
        val rel = if (arc.sweep >= 0.0) wrapPositive(theta - arc.startAng) else wrapPositive(arc.startAng - theta)
        if (rel > sweepAbs + ANG_TOL) return null
        return (rel / sweepAbs).coerceIn(0.0, 1.0)
    }

    private fun wrapPositive(v: Double): Double {
        val twoPi = TWO_PI
        var r = v % twoPi
        if (r < 0.0) r += twoPi
        if (r >= twoPi) r -= twoPi
        return r
    }

    private fun cleanSelfIntersections(
        segs: MutableList<Seg>,
        isClosed: Boolean,
        original: PolylinePrimitive,
        tapInsideOriginal: Boolean,
        d: Double,
        snapEps: Double
    ): Boolean {
        val totalSegs = max(3, segs.size)
        val maxRounds = minOf(MAX_CLEAN_ROUNDS, totalSegs * 2 + 16)
        var round = 0
        while (round++ < maxRounds) {
            when (val scan = findSelfIntersection(segs, isClosed)) {
                ScanResult.None -> return true
                ScanResult.Overlap -> return false
                is ScanResult.Cross -> {
                    if (!isClosed) return false
                    val built = buildLoops(segs, scan) ?: return false
                    val loopA = built.first
                    val loopB = built.second
                    if (loopA.isEmpty() || loopB.isEmpty()) return false
                    val eatenA = loopIsEaten(loopA, original, tapInsideOriginal, d)
                    val eatenB = loopIsEaten(loopB, original, tapInsideOriginal, d)
                    val keptList = when {
                        eatenA && !eatenB -> loopB
                        !eatenA && eatenB -> loopA
                        else -> return false
                    }
                    if (keptList.size < 3) return false
                    val kept = ArrayList<Seg>(keptList)
                    snapLoopAdjacent(kept, snapEps)
                    segs.clear()
                    segs.addAll(kept)
                }
            }
        }
        return false
    }

    private fun buildLoops(segs: List<Seg>, scan: ScanResult.Cross): Pair<List<Seg>, List<Seg>>? {
        val n = segs.size
        val i = scan.i
        val j = scan.j
        if (i !in 0 until n || j !in 0 until n || i == j) return null
        val si = segs[i]
        val sj = segs[j]
        val (prefixI, suffixI) = si.splitAt(scan.ti)
        val (prefixJ, suffixJ) = sj.splitAt(scan.tj)
        if (prefixI == null && suffixI == null) return null
        if (prefixJ == null && suffixJ == null) return null

        val loopA = ArrayList<Seg>()
        if (suffixI != null) loopA.add(suffixI)
        for (k in i + 1 until j) loopA.add(segs[k])
        if (prefixJ != null) loopA.add(prefixJ)

        val loopB = ArrayList<Seg>()
        if (suffixJ != null) loopB.add(suffixJ)
        for (k in j + 1 until n) loopB.add(segs[k])
        for (k in 0 until i) loopB.add(segs[k])
        if (prefixI != null) loopB.add(prefixI)

        return Pair(loopA, loopB)
    }

    /** 闭环相邻端点对齐：两直线取中点；线-弧把直线端点贴到弧端点。 */
    private fun snapLoopAdjacent(loop: MutableList<Seg>, eps: Double) {
        val n = loop.size
        if (n < 2) return
        for (idx in 0 until n) {
            val a = loop[idx]
            val b = loop[(idx + 1) % n]
            val gap = dist(a.end, b.start)
            if (gap <= 0.0 || gap > eps) continue
            when {
                a is LineSeg && b is LineSeg -> {
                    val mid = midpoint(a.end, b.start)
                    loop[idx] = a.copy(b = mid)
                    loop[(idx + 1) % n] = b.copy(a = mid)
                }
                a is LineSeg && b is ArcSeg -> {
                    loop[idx] = a.copy(b = b.start)
                }
                a is ArcSeg && b is LineSeg -> {
                    loop[(idx + 1) % n] = b.copy(a = a.end)
                }
                else -> Unit
            }
        }
    }

    private fun loopIsEaten(
        loop: List<Seg>,
        original: PolylinePrimitive,
        tapInsideOriginal: Boolean,
        d: Double
    ): Boolean {
        val eps = max(1e-4, 1e-5 * max(1.0, d))
        val closedOrig = original.isClosed && original.vertices.size >= 3
        for (seg in loop) {
            for (f in doubleArrayOf(0.25, 0.5, 0.75)) {
                val pt = seg.pointAt(f)
                if (!pt.isFinite()) return false
                val qp = Point2D(pt.x.toFloat(), pt.y.toFloat())
                val distOrig = PolylineMath.distanceTo(original, qp).toDouble()
                if (distOrig.isFinite() && distOrig < d - eps) return true
                // 外扩（tap 在原闭合路径外）时，落在原闭合路径内部的环也是被吃掉的一侧
                if (!tapInsideOriginal && closedOrig && PolylineMath.pointInPolygon(original, qp.x, qp.y)) {
                    return true
                }
            }
        }
        return false
    }

    // ─── 输出组装与校验 ────────────────────────────────────

    private fun assemble(
        p: PolylinePrimitive,
        segs: List<Seg>,
        isClosed: Boolean,
        d: Double,
        snapEps: Double
    ): PolylinePrimitive? {
        val n = segs.size
        if (n == 0) return null
        if (isClosed && n < 3) return null
        if (!isClosed && n < 1) return null

        val contTol = max(1e-3, d * 1e-5)
        // 校验相邻端点首尾连续
        for (k in 0 until n) {
            if (!isClosed && k == n - 1) break
            val nx = (k + 1) % n
            if (dist(segs[k].end, segs[nx].start) > max(contTol, snapEps)) return null
        }

        val outVerts = ArrayList<Point2D>(if (isClosed) n else n + 1)
        val outBulges = ArrayList<Float>(if (isClosed) n else n + 1)
        for (k in 0 until n) {
            val seg = segs[k]
            if (seg is ArcSeg && abs(seg.sweep) > MAX_ARC_SWEEP + 1e-9) return null
            val s = seg.start
            if (!s.isFinite()) return null
            val fx = s.x.toFloat()
            val fy = s.y.toFloat()
            if (!fx.isFinite() || !fy.isFinite()) return null
            outVerts.add(Point2D(fx, fy))
            val b = seg.bulge()
            if (!b.isFinite() || abs(b) > BULGE_LIMIT + 1e-6) return null
            val bf = b.toFloat()
            if (!bf.isFinite() || abs(bf) > BULGE_LIMIT) return null
            outBulges.add(bf)
        }
        if (!isClosed) {
            val e = segs[n - 1].end
            if (!e.isFinite()) return null
            val fx = e.x.toFloat()
            val fy = e.y.toFloat()
            if (!fx.isFinite() || !fy.isFinite()) return null
            outVerts.add(Point2D(fx, fy))
            outBulges.add(0f)
        }
        if (isClosed && outVerts.size < 3) return null
        if (!isClosed && outVerts.size < 2) return null

        val normalized = PolylineMath.normalize(outVerts, outBulges, isClosed) ?: return null
        if (isClosed && !normalized.isClosed) return null
        if (isClosed && normalized.vertices.size < 3) return null
        if (!isClosed && normalized.vertices.size < 2) return null
        if (normalized.bulges.any { !it.isFinite() || abs(it) > BULGE_LIMIT }) return null
        val result = p.copy(
            vertices = normalized.vertices,
            bulges = normalized.bulges,
            isClosed = normalized.isClosed
        )
        if (!PolylineMath.isValid(result)) return null
        return result
    }
}
