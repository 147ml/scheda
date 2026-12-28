package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 多段线纯几何辅助层（纯 JVM，无 Android 依赖）。
 *
 * 口径（全仓唯一，与 [ArcMath] 一致）：
 *  - `vertices[i]` 是世界坐标顶点；`bulges[i]` 是顶点 i 出发段 `i → (i+1) % n` 的 bulge；
 *  - 规范形态 `bulges.size == vertices.size`，开放路径末位恒 0，空列表等价全直线；
 *  - `bulge = tan(含角/4)`，正 bulge 在屏幕 y 向下坐标里视觉左凸（正 sweep）；
 *  - 段 i 为弧当且仅当 `|bulge| >= 1e-4` 且弦长 `>= 1e-3`（否则按直段退化处理）。
 */
object PolylineMath {

    const val MIN_BULGE = 1e-4f
    const val MIN_CHORD = 1e-3f
    const val MAX_BULGE = 399f
    const val DEFAULT_ARC_STEP_RAD = PI.toFloat() / 32f
    private const val TWO_PI = 6.2831855f
    private const val NEAR_FULL_EPS = 0.02f
    private const val DUP_EPS = 1e-5f
    private const val SPLIT_EPS = 1e-6f

    data class Normalized(
        val vertices: List<Point2D>,
        val bulges: List<Float>,
        val isClosed: Boolean
    )

    /** 最近点信息：距离、段下标、段内参数 t∈[0,1]、沿路径累计弧长 s。 */
    data class NearInfo(
        val distance: Float,
        val segIndex: Int,
        val t: Float,
        val s: Float
    )

    /** 闪电线型 X 标记：世界坐标位置 + 切向（方向向量，长度不参与绘制）。 */
    data class LightningMark(
        val x: Float,
        val y: Float,
        val tangentX: Float,
        val tangentY: Float
    )

    /**
     * 规范化为不变量：
     *  - 顶点须 >=2 且全部有限，否则返回 null；
     *  - 闭合路径去掉与首点重合的末点（连同其出段 bulge）；相邻重复点合并；
     *  - 闭合 <3 点降为开放；bulges 对齐到顶点数（缺补 0 / 超截断）；
     *  - 非有限 bulge 归 0，|b| < 1e-4 归 0，|b| > 399 钳到 ±399；开放末位恒 0。
     */
    fun normalize(
        vertices: List<Point2D>,
        bulges: List<Float>,
        isClosed: Boolean
    ): Normalized? {
        if (vertices.size < 2) return null
        if (vertices.any { !it.x.isFinite() || !it.y.isFinite() }) return null

        val aligned = FloatArray(vertices.size) { i ->
            val b = if (i < bulges.size) bulges[i] else 0f
            if (b.isFinite()) b else 0f
        }
        var verts: List<Point2D> = vertices
        var bs: FloatArray = aligned
        // 闭合重复末点：只去掉末点本身与其出段 bulge；前一点出段 bulge 成为新闭合段。
        if (isClosed && verts.size >= 3 && dist(verts.first(), verts.last()) <= DUP_EPS) {
            verts = verts.dropLast(1)
            bs = bs.copyOf(verts.size)
        }
        // 相邻重复点：合并到前一点，前一点出段 bulge 换成重复点的出段 bulge。
        val outV = ArrayList<Point2D>(verts.size)
        val outB = ArrayList<Float>(verts.size)
        for (i in verts.indices) {
            val v = verts[i]
            if (outV.isNotEmpty() && dist(outV.last(), v) <= DUP_EPS) {
                outB[outB.lastIndex] = bs[i]
            } else {
                outV.add(v)
                outB.add(bs[i])
            }
        }
        var closed = isClosed
        if (closed && outV.size < 3) closed = false
        if (outV.size < 2) return null
        val n = outV.size
        val outBulges = ArrayList<Float>(n)
        for (i in 0 until n) {
            var b = outB[i]
            if (!b.isFinite() || abs(b) < MIN_BULGE) b = 0f
            if (abs(b) > MAX_BULGE) b = if (b < 0f) -MAX_BULGE else MAX_BULGE
            if (!closed && i == n - 1) b = 0f
            outBulges.add(b)
        }
        return Normalized(outV.toList(), outBulges, closed)
    }

    fun bulgeAt(bulges: List<Float>, i: Int): Float =
        if (i in bulges.indices) bulges[i].let { if (it.isFinite()) it else 0f } else 0f

    /** 端点 + bulge → 正圆弧；|b|<1e-4、弦<1e-3、非有限或不可表达返回 null。 */
    fun segmentArc(v0: Point2D, v1: Point2D, bulge: Float): ArcSpec? {
        if (!v0.x.isFinite() || !v0.y.isFinite() || !v1.x.isFinite() || !v1.y.isFinite()) return null
        if (!bulge.isFinite() || abs(bulge) < MIN_BULGE) return null
        val chord = hypot((v1.x - v0.x).toDouble(), (v1.y - v0.y).toDouble())
        if (!chord.isFinite() || chord < MIN_CHORD) return null
        return ArcMath.arcFromEndsBulge(
            v0.x, v0.y, v1.x, v1.y, bulge,
            minChord = MIN_CHORD, minBulge = MIN_BULGE, maxBulge = MAX_BULGE
        )
    }

    fun segmentCount(p: DrawingPrimitive.PolylinePrimitive): Int {
        val n = p.vertices.size
        return if (p.isClosed) n else maxOf(0, n - 1)
    }

    /** 是否全部为直段（无有效 bulge）；TR/EX 与顶点编辑不再以它作门禁，OFFSET 也放开弧段。 */
    fun isStraight(p: DrawingPrimitive.PolylinePrimitive): Boolean =
        p.vertices.indices.none { abs(p.bulgeAt(it)) >= MIN_BULGE }

    /**
     * 多段线是否可用于几何联动（TR/EX 等）：
     * 顶点 >=2 且全部有限、bulges 全部有限、规范化后至少有一条非零长度段。
     * 阶段门禁（如「仅全直段」）由调用方另行用 [isStraight] 判断。
     */
    fun isValid(p: DrawingPrimitive.PolylinePrimitive): Boolean {
        if (!finiteVerts(p)) return false
        if (p.bulges.any { !it.isFinite() }) return false
        val n = normalize(p.vertices, p.bulges, p.isClosed) ?: return false
        val normP = p.copy(vertices = n.vertices, bulges = n.bulges, isClosed = n.isClosed)
        val lens = segmentLengths(normP)
        var total = 0.0
        for (l in lens) total += l.toDouble()
        return total.isFinite() && total > SPLIT_EPS.toDouble()
    }

    private fun dist(a: Point2D, b: Point2D): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    private fun modPositive(v: Float, total: Float): Float {
        if (!(total > 0f)) return 0f
        var r = v % total
        if (r < 0f) r += total
        if (r >= total) r -= total
        return r
    }

    private fun finiteVerts(p: DrawingPrimitive.PolylinePrimitive): Boolean =
        p.vertices.size >= 2 && p.vertices.all { it.x.isFinite() && it.y.isFinite() }

    private fun segPoint(p: DrawingPrimitive.PolylinePrimitive, segIndex: Int, t: Float): Point2D {
        val verts = p.vertices
        val n = verts.size
        val a = verts[segIndex]
        val b = verts[(segIndex + 1) % n]
        val spec = segmentArc(a, b, p.bulgeAt(segIndex))
        if (spec != null) return ArcMath.pointAt(spec, t.coerceIn(0f, 1f))
        val u = t.coerceIn(0f, 1f)
        return Point2D(a.x + (b.x - a.x) * u, a.y + (b.y - a.y) * u)
    }

    /**
     * 段 [segIndex] 参数 t∈[0,1] 处的世界坐标点：直段 lerp，弧段按参数 t 取弧上点。
     * 用于顶点编辑「+」手柄定位（弧段中点手柄落在弧身上，与 t=0.5 插点一致）。
     */
    fun segmentPointAt(
        p: DrawingPrimitive.PolylinePrimitive,
        segIndex: Int,
        t: Float
    ): Point2D? {
        if (!finiteVerts(p) || segIndex !in 0 until p.segmentCount || !t.isFinite()) return null
        return segPoint(p, segIndex, t.coerceIn(0f, 1f))
    }

    // ─── 采样 / 命中 / 包围盒 ────────────────────────────────

    /** 直段端点 + 弧段采样；闭合路径末尾不重复首点。 */
    fun outlineSamples(
        p: DrawingPrimitive.PolylinePrimitive,
        arcStepRad: Float = DEFAULT_ARC_STEP_RAD
    ): List<Point2D> {
        if (!finiteVerts(p)) return emptyList()
        val verts = p.vertices
        val n = verts.size
        val sc = p.segmentCount
        if (sc <= 0) return emptyList()
        val step = if (arcStepRad.isFinite() && arcStepRad > 1e-4f) arcStepRad else DEFAULT_ARC_STEP_RAD
        val out = ArrayList<Point2D>()
        out.add(verts[0])
        for (s in 0 until sc) {
            val a = verts[s]
            val b = verts[(s + 1) % n]
            val lastClosed = p.isClosed && s == sc - 1
            val spec = segmentArc(a, b, p.bulgeAt(s))
            if (spec != null) {
                val steps = maxOf(2, ceil(abs(spec.sweepAngle) / step).toInt())
                for (k in 1 until steps) {
                    val pt = ArcMath.pointAt(spec, k.toFloat() / steps.toFloat())
                    if (dist(out.last(), pt) > DUP_EPS) out.add(pt)
                }
            }
            if (!lastClosed && dist(out.last(), b) > DUP_EPS) out.add(b)
        }
        return out
    }

    /** 闭合采样轮廓 even-odd 点内判定；开放或 <3 点返回 false。 */
    fun pointInPolygon(p: DrawingPrimitive.PolylinePrimitive, x: Float, y: Float): Boolean {
        if (!p.isClosed || p.vertices.size < 3) return false
        if (!x.isFinite() || !y.isFinite()) return false
        val poly = outlineSamples(p)
        if (poly.size < 3) return false
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val xi = poly[i].x
            val yi = poly[i].y
            val xj = poly[j].x
            val yj = poly[j].y
            val crosses = (yi > y) != (yj > y)
            if (crosses) {
                val xCross = (xj - xi) * (y - yi) / (yj - yi) + xi
                if (x < xCross) inside = !inside
            }
            j = i
        }
        return inside
    }

    /** 紧致世界 AABB（含弧极值，不含线宽 pad）；无有限坐标返回 null。 */
    fun bounds(p: DrawingPrimitive.PolylinePrimitive): FloatArray? {
        if (!finiteVerts(p)) return null
        val verts = p.vertices
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (v in verts) {
            if (v.x < minX) minX = v.x
            if (v.y < minY) minY = v.y
            if (v.x > maxX) maxX = v.x
            if (v.y > maxY) maxY = v.y
        }
        val sc = p.segmentCount
        val n = verts.size
        for (s in 0 until sc) {
            val spec = segmentArc(verts[s], verts[(s + 1) % n], p.bulgeAt(s)) ?: continue
            val b = ArcMath.bounds(spec) ?: continue
            if (b[0] < minX) minX = b[0]
            if (b[1] < minY) minY = b[1]
            if (b[2] > maxX) maxX = b[2]
            if (b[3] > maxY) maxY = b[3]
        }
        if (!minX.isFinite() || !minY.isFinite() || !maxX.isFinite() || !maxY.isFinite()) return null
        return floatArrayOf(minX, minY, maxX, maxY)
    }

    fun distanceTo(p: DrawingPrimitive.PolylinePrimitive, q: Point2D): Float {
        if (!finiteVerts(p)) return Float.MAX_VALUE
        if (!q.x.isFinite() || !q.y.isFinite()) return Float.MAX_VALUE
        val verts = p.vertices
        val n = verts.size
        val sc = p.segmentCount
        if (sc <= 0) return Float.MAX_VALUE
        var best = Float.MAX_VALUE
        for (s in 0 until sc) {
            val a = verts[s]
            val b = verts[(s + 1) % n]
            val spec = segmentArc(a, b, p.bulgeAt(s))
            val d = if (spec != null) ArcMath.distanceTo(spec, q)
            else DrawingPrimitive.distToSegment(q, a, b)
            if (d < best) best = d
        }
        return best
    }

    /**
     * 橡皮命中：笔触中心到路径距离 ≤ radius（含闭环边），
     * 或闭合路径内部命中（大橡皮落在闭合多段线内部也整条删除）。
     * 粗擦直接整条删除；细擦（见 [splitAtCircle]）先经本函数判定命中再切段。
     */
    fun eraserHit(p: DrawingPrimitive.PolylinePrimitive, q: Point2D, radius: Float): Boolean {
        if (!radius.isFinite() || radius < 0f) return false
        if (!q.x.isFinite() || !q.y.isFinite()) return false
        if (distanceTo(p, q) <= radius) return true
        return p.isClosed && p.vertices.size >= 3 && pointInPolygon(p, q.x, q.y)
    }

    private fun segmentHitsRect(
        ax: Float, ay: Float, bx: Float, by: Float,
        fence: Bounds
    ): Boolean {
        if (ax >= fence.minX && ax <= fence.maxX && ay >= fence.minY && ay <= fence.maxY) return true
        if (bx >= fence.minX && bx <= fence.maxX && by >= fence.minY && by <= fence.maxY) return true
        val minX = minOf(ax, bx)
        val maxX = maxOf(ax, bx)
        val minY = minOf(ay, by)
        val maxY = maxOf(ay, by)
        if (maxX < fence.minX || minX > fence.maxX || maxY < fence.minY || minY > fence.maxY) return false
        fun ccw(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Int {
            val cross = (qx - px) * (ry - py) - (qy - py) * (rx - px)
            return if (cross > 0) 1 else if (cross < 0) -1 else 0
        }
        fun segSeg(
            p1x: Float, p1y: Float, p2x: Float, p2y: Float,
            q1x: Float, q1y: Float, q2x: Float, q2y: Float
        ): Boolean {
            val o1 = ccw(p1x, p1y, p2x, p2y, q1x, q1y)
            val o2 = ccw(p1x, p1y, p2x, p2y, q2x, q2y)
            val o3 = ccw(q1x, q1y, q2x, q2y, p1x, p1y)
            val o4 = ccw(q1x, q1y, q2x, q2y, p2x, p2y)
            return o1 != o2 && o3 != o4
        }
        val l = fence.minX
        val r = fence.maxX
        val t = fence.minY
        val b = fence.maxY
        return segSeg(ax, ay, bx, by, l, t, l, b) ||
            segSeg(ax, ay, bx, by, r, t, r, b) ||
            segSeg(ax, ay, bx, by, l, t, r, t) ||
            segSeg(ax, ay, bx, by, l, b, r, b)
    }

    fun fenceHits(p: DrawingPrimitive.PolylinePrimitive, fence: Bounds): Boolean {
        if (!finiteVerts(p)) return false
        if (!fence.minX.isFinite() || !fence.minY.isFinite() ||
            !fence.maxX.isFinite() || !fence.maxY.isFinite()
        ) return false
        val verts = p.vertices
        val n = verts.size
        val sc = p.segmentCount
        if (sc <= 0) return false
        for (s in 0 until sc) {
            val a = verts[s]
            val b = verts[(s + 1) % n]
            val spec = segmentArc(a, b, p.bulgeAt(s))
            if (spec != null) {
                val pts = ArcMath.fencePolyline(spec)
                if (pts.isNotEmpty()) {
                    for (pt in pts) {
                        if (pt.x >= fence.minX && pt.x <= fence.maxX &&
                            pt.y >= fence.minY && pt.y <= fence.maxY
                        ) return true
                    }
                    for (i in 0 until pts.size - 1) {
                        if (segmentHitsRect(pts[i].x, pts[i].y, pts[i + 1].x, pts[i + 1].y, fence)) return true
                    }
                }
            } else {
                if (dist(a, b) <= SPLIT_EPS) {
                    if (a.x >= fence.minX && a.x <= fence.maxX &&
                        a.y >= fence.minY && a.y <= fence.maxY
                    ) return true
                    continue
                }
                if (segmentHitsRect(a.x, a.y, b.x, b.y, fence)) return true
            }
        }
        return false
    }

    // ─── 弧长参数 ───────────────────────────────────────────

    /** 各段长度：直段 hypot；弧段解析 R·|sweep|。 */
    fun segmentLengths(p: DrawingPrimitive.PolylinePrimitive): FloatArray {
        val n = p.vertices.size
        val sc = p.segmentCount
        val out = FloatArray(maxOf(0, sc))
        if (n < 2 || sc <= 0) return out
        val verts = p.vertices
        for (s in 0 until sc) {
            val a = verts[s]
            val b = verts[(s + 1) % n]
            val spec = segmentArc(a, b, p.bulgeAt(s))
            val len = if (spec != null) abs(spec.rx).toDouble() * abs(spec.sweepAngle).toDouble()
            else hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
            out[s] = if (len.isFinite()) len.toFloat() else 0f
        }
        return out
    }

    fun totalLength(p: DrawingPrimitive.PolylinePrimitive): Float {
        var sum = 0.0
        for (l in segmentLengths(p)) sum += l
        return if (sum.isFinite()) sum.toFloat() else 0f
    }

    fun pointAtLength(p: DrawingPrimitive.PolylinePrimitive, s: Float): Point2D? {
        if (!finiteVerts(p) || !s.isFinite()) return null
        val sc = p.segmentCount
        if (sc <= 0) return null
        val lens = segmentLengths(p)
        var total = 0f
        for (l in lens) total += l
        if (!total.isFinite() || total <= SPLIT_EPS) return null
        val target = s.coerceIn(0f, total)
        var cum = 0f
        for (i in 0 until sc) {
            val len = lens[i]
            val isLastUseful = i == sc - 1
            if (target < cum + len - 1e-7f || (isLastUseful && target <= cum + len + 1e-5f)) {
                val t = if (len > SPLIT_EPS) ((target - cum) / len).coerceIn(0f, 1f) else 0f
                return segPoint(p, i, t)
            }
            cum += len
        }
        return segPoint(p, sc - 1, 1f)
    }

    fun nearest(p: DrawingPrimitive.PolylinePrimitive, q: Point2D): NearInfo? {
        if (!finiteVerts(p) || !q.x.isFinite() || !q.y.isFinite()) return null
        val verts = p.vertices
        val n = verts.size
        val sc = p.segmentCount
        if (sc <= 0) return null
        val lens = segmentLengths(p)
        var best: NearInfo? = null
        var cum = 0f
        for (s in 0 until sc) {
            val a = verts[s]
            val b = verts[(s + 1) % n]
            val len = lens[s]
            val spec = segmentArc(a, b, p.bulgeAt(s))
            val t: Float
            val d: Float
            if (spec != null) {
                val dx = q.x - spec.centerX
                val dy = q.y - spec.centerY
                val dc = hypot(dx.toDouble(), dy.toDouble())
                val theta = atan2(dy, dx)
                if (dc > 1e-9 && ArcMath.containsAngle(spec, theta, 1e-5f)) {
                    val sweepAbs = abs(spec.sweepAngle)
                    val rel = if (spec.sweepAngle >= 0f) ArcMath.wrapPositive(theta - spec.startAngle)
                    else ArcMath.wrapPositive(spec.startAngle - theta)
                    t = if (sweepAbs > 1e-9f) (rel / sweepAbs).coerceIn(0f, 1f) else 0f
                    val pt = ArcMath.pointAt(spec, t)
                    d = hypot((pt.x - q.x).toDouble(), (pt.y - q.y).toDouble()).toFloat()
                } else {
                    val sp = ArcMath.startPoint(spec)
                    val ep = ArcMath.endPoint(spec)
                    val ds = hypot((q.x - sp.x).toDouble(), (q.y - sp.y).toDouble()).toFloat()
                    val de = hypot((q.x - ep.x).toDouble(), (q.y - ep.y).toDouble()).toFloat()
                    if (ds <= de) {
                        t = 0f
                        d = ds
                    } else {
                        t = 1f
                        d = de
                    }
                }
            } else {
                val abx = b.x - a.x
                val aby = b.y - a.y
                val lenSq = abx * abx + aby * aby
                t = if (lenSq > 1e-12f) (((q.x - a.x) * abx + (q.y - a.y) * aby) / lenSq).coerceIn(0f, 1f) else 0f
                val px = a.x + t * abx
                val py = a.y + t * aby
                d = hypot((q.x - px).toDouble(), (q.y - py).toDouble()).toFloat()
            }
            val info = NearInfo(distance = d, segIndex = s, t = t, s = cum + len * t)
            val curBest = best
            if (curBest == null || d < curBest.distance) best = info
            cum += len
        }
        return best
    }

    fun closestSegment(p: DrawingPrimitive.PolylinePrimitive, q: Point2D): NearInfo? = nearest(p, q)

    // ─── 裁剪 / 细擦 ────────────────────────────────────────

    private fun appendPart(
        outV: ArrayList<Point2D>,
        outB: ArrayList<Float>,
        start: Point2D,
        end: Point2D,
        bulge: Float,
        joinEps: Float
    ) {
        if (dist(start, end) <= SPLIT_EPS) return
        if (outV.isEmpty()) {
            outV.add(start)
            outB.add(bulge)
            outV.add(end)
            outB.add(0f)
            return
        }
        if (dist(outV.last(), start) <= joinEps) {
            outB[outB.lastIndex] = bulge
            outV.add(end)
            outB.add(0f)
        } else {
            outV.add(start)
            outB.add(bulge)
            outV.add(end)
            outB.add(0f)
        }
    }

    /**
     * 保留弧长区间 [sA, sB]（闭合可跨圈）→ 开放多段线；弧段部分按剩余扫角重算 bulge，
     * 近满圆弧拒绝（返回 null），过短/退化返回 null；样式 copy 保留。
     */
    fun trimRange(
        p: DrawingPrimitive.PolylinePrimitive,
        sA: Float,
        sB: Float,
        eps: Float
    ): DrawingPrimitive.PolylinePrimitive? {
        if (!finiteVerts(p)) return null
        if (!sA.isFinite() || !sB.isFinite()) return null
        val lens = segmentLengths(p)
        var total = 0f
        for (l in lens) total += l
        if (!total.isFinite() || total <= 0f) return null
        val sc = p.segmentCount
        if (sc <= 0) return null
        val safeEps = if (eps.isFinite() && eps >= 0f) eps else 0f

        val start: Float
        val span: Float
        if (p.isClosed) {
            start = modPositive(sA, total)
            val raw = sB - sA
            val sp = if (raw > 0f) raw else raw + total
            if (sp <= 0f) return null
            span = minOf(sp, total)
        } else {
            val a = sA.coerceIn(0f, total)
            val b = sB.coerceIn(0f, total)
            if (b <= a) return null
            start = a
            span = b - a
        }
        if (span <= safeEps || total <= safeEps) return null

        val nz = (0 until sc).filter { lens[it] > SPLIT_EPS }
        if (nz.isEmpty()) return null
        fun locate(u: Float): Pair<Int, Float>? {
            var cum = 0f
            for ((k, idx) in nz.withIndex()) {
                val len = lens[idx]
                val last = k == nz.lastIndex
                if (u < cum + len - 1e-6f || (last && u <= cum + len + 1e-5f)) {
                    return idx to (u - cum).coerceIn(0f, len)
                }
                cum += len
            }
            return null
        }

        val outV = ArrayList<Point2D>()
        val outB = ArrayList<Float>()
        val joinEps = maxOf(1e-3f, safeEps)
        var remaining = span
        var pos = start
        var guard = 0
        val maxIter = sc * 3 + 6
        while (remaining > 1e-7f && guard++ < maxIter) {
            var u = if (p.isClosed) modPositive(pos, total) else pos
            if (!p.isClosed && u >= total - 1e-6f) break
            if (p.isClosed && u >= total) u = 0f
            val loc = locate(u) ?: break
            val idx = loc.first
            val localS = loc.second
            val len = lens[idx]
            val take = minOf(len - localS, remaining)
            if (take <= 1e-7f) {
                // 位置恰在段末：推进到下一点，防止零长循环
                val advance = maxOf(1e-6f, len - localS)
                pos += advance
                remaining -= advance
                continue
            }
            val t0 = (localS / len).coerceIn(0f, 1f)
            val t1 = ((localS + take) / len).coerceIn(0f, 1f)
            if (take > safeEps) {
                val a = p.vertices[idx]
                val b = p.vertices[(idx + 1) % p.vertices.size]
                val spec = segmentArc(a, b, p.bulgeAt(idx))
                if (spec != null) {
                    val sweepPart = spec.sweepAngle * (t1 - t0)
                    val absPart = abs(sweepPart)
                    if (absPart >= TWO_PI - NEAR_FULL_EPS) return null
                    val startPt = ArcMath.pointAt(spec, t0)
                    val endPt = ArcMath.pointAt(spec, t1)
                    val partBulge = if (absPart < MIN_BULGE) 0f else ArcMath.bulgeOf(sweepPart)
                    appendPart(outV, outB, startPt, endPt, partBulge, joinEps)
                } else {
                    val startPt = Point2D(a.x + (b.x - a.x) * t0, a.y + (b.y - a.y) * t0)
                    val endPt = Point2D(a.x + (b.x - a.x) * t1, a.y + (b.y - a.y) * t1)
                    appendPart(outV, outB, startPt, endPt, 0f, joinEps)
                }
            }
            pos += take
            remaining -= take
        }
        if (outV.size < 2) return null
        val result = p.copy(vertices = outV, bulges = outB, isClosed = false)
        if (totalLength(result) < safeEps) return null
        return result
    }

    private fun segmentCircleParams(
        p: DrawingPrimitive.PolylinePrimitive,
        segIndex: Int,
        center: Point2D,
        rSq: Float
    ): List<Float> {
        val verts = p.vertices
        val a = verts[segIndex]
        val b = verts[(segIndex + 1) % verts.size]
        val spec = segmentArc(a, b, p.bulgeAt(segIndex))
        val roots = ArrayList<Float>()
        if (spec != null) {
            val r = sqrt(rSq.toDouble())
            val R = abs(spec.rx).toDouble()
            val ox = spec.centerX.toDouble()
            val oy = spec.centerY.toDouble()
            val cx = center.x.toDouble()
            val cy = center.y.toDouble()
            val dx = cx - ox
            val dy = cy - oy
            val d = hypot(dx, dy)
            if (d < 1e-9) return emptyList()
            if (d > R + r + 1e-3 || d < abs(R - r) - 1e-3) return emptyList()
            val aa = (R * R - r * r + d * d) / (2.0 * d)
            val h2 = R * R - aa * aa
            if (h2 < -1e-2) return emptyList()
            val h = sqrt(maxOf(0.0, h2))
            val ux = dx / d
            val uy = dy / d
            val px = ox + aa * ux
            val py = oy + aa * uy
            val points = if (h <= 1e-7) listOf(Point2D(px.toFloat(), py.toFloat()))
            else listOf(
                Point2D((px - h * uy).toFloat(), (py + h * ux).toFloat()),
                Point2D((px + h * uy).toFloat(), (py - h * ux).toFloat())
            )
            val sweep = spec.sweepAngle
            for (pt in points) {
                val theta = atan2((pt.y - spec.centerY).toDouble(), (pt.x - spec.centerX).toDouble()).toFloat()
                if (!ArcMath.containsAngle(spec, theta, 2e-3f)) continue
                val rel = if (sweep >= 0f) ArcMath.wrapPositive(theta - spec.startAngle)
                else ArcMath.wrapPositive(spec.startAngle - theta)
                val t = (rel / abs(sweep)).coerceIn(0f, 1f)
                if (t > 1e-4f && t < 1f - 1e-4f) roots.add(t)
            }
        } else {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val fx = a.x - center.x
            val fy = a.y - center.y
            val A = dx * dx + dy * dy
            if (A > 1e-12f) {
                val B = 2f * (fx * dx + fy * dy)
                val C = fx * fx + fy * fy - rSq
                val disc = B * B - 4f * A * C
                if (disc >= -1e-6f) {
                    val sd = sqrt(maxOf(0f, disc))
                    val t1 = (-B - sd) / (2f * A)
                    val t2 = (-B + sd) / (2f * A)
                    if (t1 > 1e-4f && t1 < 1f - 1e-4f) roots.add(t1)
                    if (abs(t2 - t1) > 1e-5f && t2 > 1e-4f && t2 < 1f - 1e-4f) roots.add(t2)
                }
            }
        }
        return roots.sorted()
    }

    private fun atomicPiece(
        p: DrawingPrimitive.PolylinePrimitive,
        segIndex: Int,
        t0: Float,
        t1: Float
    ): Triple<Point2D, Point2D, Float>? {
        val verts = p.vertices
        val a = verts[segIndex]
        val b = verts[(segIndex + 1) % verts.size]
        val bulge = p.bulgeAt(segIndex)
        val spec = segmentArc(a, b, bulge)
        if (spec != null) {
            // 整段端点直接取原顶点（避免 Float 圆弧重建误差在相邻段接缝处留下微缝）；
            // 整段保留时沿用原 bulge，保证未切割弧段几何原样。
            val atStart = t0 <= 1e-6f
            val atEnd = t1 >= 1f - 1e-6f
            val startPt = if (atStart) a else ArcMath.pointAt(spec, t0)
            val endPt = if (atEnd) b else ArcMath.pointAt(spec, t1)
            val sweepPart = spec.sweepAngle * (t1 - t0)
            if (abs(sweepPart) >= TWO_PI - NEAR_FULL_EPS) return null
            val partBulge = when {
                atStart && atEnd -> bulge
                abs(sweepPart) < MIN_BULGE -> 0f
                else -> ArcMath.bulgeOf(sweepPart)
            }
            return Triple(startPt, endPt, partBulge)
        }
        val startPt = Point2D(a.x + (b.x - a.x) * t0, a.y + (b.y - a.y) * t0)
        val endPt = Point2D(a.x + (b.x - a.x) * t1, a.y + (b.y - a.y) * t1)
        return Triple(startPt, endPt, 0f)
    }

    /**
     * 橡皮细擦：删除擦除圆内的路径区间，返回剩余片段（open，弧段重算 bulge）。
     * 直段线段-圆求交；弧段圆-圆求交 + 角度范围过滤；闭合路径跨首尾缝正确旋转起始原子。
     * 最短残段过滤同 splitFreehand：max(8, 0.3·r)。整条在圆外返回原对象；全在圆内返回空。
     * [eps] 为相邻原子端点合并容差下界（实际取 max(1e-3, eps)，世界单位）。
     */
    fun splitAtCircle(
        p: DrawingPrimitive.PolylinePrimitive,
        center: Point2D,
        rSq: Float,
        eps: Float
    ): List<DrawingPrimitive.PolylinePrimitive> {
        if (!finiteVerts(p) || !center.x.isFinite() || !center.y.isFinite()) return emptyList()
        if (!rSq.isFinite() || rSq <= 0f) return if (p.vertices.isNotEmpty()) listOf(p) else emptyList()
        val safeEps = if (eps.isFinite() && eps >= 0f) eps else 0f
        val sc = p.segmentCount
        if (sc <= 0) return emptyList()
        val minSegLen = maxOf(8f, sqrt(rSq) * 0.3f)

        data class Atom(val segIndex: Int, val t0: Float, val t1: Float, val inside: Boolean)
        val atoms = ArrayList<Atom>()
        for (s in 0 until sc) {
            val cuts = ArrayList<Float>()
            cuts.add(0f); cuts.add(1f)
            cuts.addAll(segmentCircleParams(p, s, center, rSq))
            cuts.sort()
            val unique = ArrayList<Float>()
            for (c in cuts) {
                if (unique.isEmpty() || c - unique.last() > 1e-4f) unique.add(c)
            }
            for (k in 0 until unique.size - 1) {
                val t0 = unique[k]
                val t1 = unique[k + 1]
                if (t1 - t0 <= 1e-5f) continue
                val mid = segPoint(p, s, (t0 + t1) * 0.5f)
                val dx = mid.x - center.x
                val dy = mid.y - center.y
                val inside = dx * dx + dy * dy <= rSq * (1f + 1e-4f) + 1e-6f
                atoms.add(Atom(s, t0, t1, inside))
            }
        }
        if (atoms.isEmpty()) return emptyList()
        if (atoms.none { it.inside }) return listOf(p)
        if (atoms.all { it.inside }) return emptyList()

        val ordered: List<Atom> = if (p.isClosed) {
            val startIdx = atoms.indices.firstOrNull { !atoms[it].inside && atoms[(it - 1 + atoms.size) % atoms.size].inside }
                ?: 0
            (0 until atoms.size).map { atoms[(startIdx + it) % atoms.size] }
        } else atoms

        val pieces = ArrayList<DrawingPrimitive.PolylinePrimitive>()
        var i = 0
        while (i < ordered.size) {
            if (ordered[i].inside) { i++; continue }
            val outV = ArrayList<Point2D>()
            val outB = ArrayList<Float>()
            val joinEps = maxOf(1e-3f, safeEps)
            while (i < ordered.size && !ordered[i].inside) {
                val atom = ordered[i]
                val piece = atomicPiece(p, atom.segIndex, atom.t0, atom.t1)
                if (piece != null) appendPart(outV, outB, piece.first, piece.second, piece.third, joinEps)
                i++
            }
            if (outV.size >= 2) {
                val candidate = p.copy(vertices = outV, bulges = outB, isClosed = false)
                if (totalLength(candidate) >= minSegLen) pieces.add(candidate)
            }
        }
        return pieces
    }

    // ─── 变换 ───────────────────────────────────────────────

    /**
     * 一般仿射 `x' = a·x + b·y + tx, y' = c·x + d·y + ty`：
     *  - 相似变换（含旋转/等比/负等比）与反射（det<0）：顶点映射，bulge 为负时取反；
     *  - 非等比且含弧段：弧段按 π/32 采样拍平成直线顶点（bulges 置 0，保留类型/isClosed/样式）；
     *  - 全直段任意仿射精确只映射顶点。
     */
    fun mapAffine(
        p: DrawingPrimitive.PolylinePrimitive,
        a: Float,
        b: Float,
        c: Float,
        d: Float,
        tx: Float,
        ty: Float
    ): DrawingPrimitive.PolylinePrimitive {
        if (!a.isFinite() || !b.isFinite() || !c.isFinite() || !d.isFinite() ||
            !tx.isFinite() || !ty.isFinite() || p.vertices.size < 2
        ) return p
        val det = a * d - b * c
        if (!det.isFinite()) return p
        val s1 = hypot(a.toDouble(), c.toDouble())
        val s2 = hypot(b.toDouble(), d.toDouble())
        val dot = a.toDouble() * b.toDouble() + c.toDouble() * d.toDouble()
        val maxS = maxOf(1.0, maxOf(s1, s2))
        val conformal = abs(s1 - s2) <= 1e-4 * maxS &&
            abs(dot) <= 1e-4 * maxOf(1.0, s1 * s2)

        fun mapPoint(pt: Point2D): Point2D =
            Point2D(
                (a.toDouble() * pt.x + b.toDouble() * pt.y + tx.toDouble()).toFloat(),
                (c.toDouble() * pt.x + d.toDouble() * pt.y + ty.toDouble()).toFloat()
            )

        val hasArc = p.bulges.any { abs(it) >= MIN_BULGE && it.isFinite() }
        if (!conformal && hasArc && det != 0f) {
            val verts = p.vertices
            val n = verts.size
            val sc = p.segmentCount
            val outV = ArrayList<Point2D>()
            outV.add(mapPoint(verts[0]))
            for (s in 0 until sc) {
                val v0 = verts[s]
                val v1 = verts[(s + 1) % n]
                val spec = segmentArc(v0, v1, p.bulgeAt(s))
                val lastClosed = p.isClosed && s == sc - 1
                if (spec != null) {
                    val steps = maxOf(2, ceil(abs(spec.sweepAngle) / DEFAULT_ARC_STEP_RAD).toInt())
                    for (k in 1..steps) {
                        if (lastClosed && k == steps) continue
                        outV.add(mapPoint(ArcMath.pointAt(spec, k.toFloat() / steps.toFloat())))
                    }
                } else {
                    if (!lastClosed) outV.add(mapPoint(v1))
                }
            }
            if (outV.size < 2) return p
            return p.copy(
                vertices = outV,
                bulges = List(outV.size) { 0f },
                isClosed = p.isClosed
            )
        }

        val mappedVerts = p.vertices.map { mapPoint(it) }
        val mappedBulges = if (det < 0f) p.bulges.map { if (it == 0f) 0f else -it } else p.bulges
        return p.copy(vertices = mappedVerts, bulges = mappedBulges)
    }

    fun shift(p: DrawingPrimitive.PolylinePrimitive, dx: Float, dy: Float): DrawingPrimitive.PolylinePrimitive =
        p.copy(vertices = p.vertices.map { Point2D(it.x + dx, it.y + dy) })

    fun mirror(
        p: DrawingPrimitive.PolylinePrimitive,
        cx: Float,
        cy: Float,
        flipY: Boolean
    ): DrawingPrimitive.PolylinePrimitive =
        if (flipY) mapAffine(p, 1f, 0f, 0f, -1f, 0f, 2f * cy)
        else mapAffine(p, -1f, 0f, 0f, 1f, 2f * cx, 0f)

    // ─── 编辑 ───────────────────────────────────────────────

    private fun alignedBulges(p: DrawingPrimitive.PolylinePrimitive): ArrayList<Float> {
        val n = p.vertices.size
        val out = ArrayList<Float>(n)
        for (i in 0 until n) out.add(p.bulgeAt(i))
        return out
    }

    /**
     * 在段 [segIndex] 的参数 t（[0,1]）处插入顶点：
     * 直段线性插值；弧段在弧上取点并拆成两段（bulge=tan(sweep·t/4)、tan(sweep·(1-t)/4)）。
     * 闭合末段（segIndex=n-1）插入到顶点表末尾；非法段号/t 返回 null。
     */
    fun insertVertex(
        p: DrawingPrimitive.PolylinePrimitive,
        segIndex: Int,
        t: Float
    ): DrawingPrimitive.PolylinePrimitive? {
        val n = p.vertices.size
        val sc = p.segmentCount
        if (n < 2 || segIndex !in 0 until sc) return null
        if (!t.isFinite() || t <= 0f || t >= 1f) return null
        val verts = p.vertices
        val a = verts[segIndex]
        val b = verts[(segIndex + 1) % n]
        if (!a.x.isFinite() || !a.y.isFinite() || !b.x.isFinite() || !b.y.isFinite()) return null
        val bulge = p.bulgeAt(segIndex)
        val spec = segmentArc(a, b, bulge)
        val point: Point2D
        val b1: Float
        val b2: Float
        if (spec != null) {
            point = ArcMath.pointAt(spec, t)
            b1 = ArcMath.bulgeOf(spec.sweepAngle * t)
            b2 = ArcMath.bulgeOf(spec.sweepAngle * (1f - t))
        } else {
            point = Point2D(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
            b1 = 0f
            b2 = 0f
        }
        val newVerts = ArrayList<Point2D>(n + 1)
        newVerts.addAll(verts)
        val newBulges = alignedBulges(p)
        val insertAt = if (p.isClosed && segIndex == n - 1) n else segIndex + 1
        if (insertAt == n) {
            newVerts.add(point)
            newBulges[segIndex] = b1
            newBulges.add(b2)
        } else {
            newVerts.add(insertAt, point)
            newBulges[segIndex] = b1
            newBulges.add(insertAt, b2)
        }
        return p.copy(vertices = newVerts, bulges = newBulges)
    }

    /**
     * 删除顶点：前后两段合并为一条直段（bulge=0，相邻含弧亦降直）。
     * 删除后 <2 点返回 null；闭合剩 2 点自动降为开放。
     */
    fun deleteVertex(
        p: DrawingPrimitive.PolylinePrimitive,
        index: Int
    ): DrawingPrimitive.PolylinePrimitive? {
        val n = p.vertices.size
        if (index !in 0 until n) return null
        val newN = n - 1
        if (newN < 2) return null
        var closed = p.isClosed
        if (closed && newN < 3) closed = false
        val newVerts = ArrayList<Point2D>(newN)
        val oldBulges = alignedBulges(p)
        val newBulges = ArrayList<Float>(newN)
        for (i in 0 until n) {
            if (i == index) continue
            newVerts.add(p.vertices[i])
            newBulges.add(if (i < oldBulges.size) oldBulges[i] else 0f)
        }
        if (p.isClosed) {
            val prevOld = (index - 1 + n) % n
            if (prevOld != index) {
                val prevNew = if (prevOld < index) prevOld else prevOld - 1
                if (prevNew in newBulges.indices) newBulges[prevNew] = 0f
            }
        } else if (index > 0) {
            // 前一段被合并成直段
            val prevNew = index - 1
            if (prevNew in newBulges.indices) newBulges[prevNew] = 0f
        }
        if (!closed) {
            newBulges[newBulges.lastIndex] = 0f
            // 闭合 3 点删点降开放 2 点：唯一剩余段视为被删顶点前后两段的合并直段
            if (p.isClosed && newN == 2) {
                for (k in newBulges.indices) newBulges[k] = 0f
            }
        }
        val result = p.copy(vertices = newVerts, bulges = newBulges, isClosed = closed)
        return normalize(result.vertices, result.bulges, result.isClosed)?.let {
            p.copy(vertices = it.vertices, bulges = it.bulges, isClosed = it.isClosed)
        }
    }

    /** 开→闭补末位（末位 0）；闭→开清除末段 bulge（末位归 0）。 */
    fun toggleClosed(p: DrawingPrimitive.PolylinePrimitive): DrawingPrimitive.PolylinePrimitive {
        val n = p.vertices.size
        if (n < 2) return p
        val bulges = alignedBulges(p)
        if (p.isClosed) {
            bulges[bulges.lastIndex] = 0f
            return p.copy(bulges = bulges, isClosed = false)
        }
        if (n < 3) return p
        return p.copy(bulges = bulges, isClosed = true)
    }

    /** 只替换顶点坐标，bulges 原样（弧按新弦 + 原 bulge 重算）。 */
    fun moveVertex(
        p: DrawingPrimitive.PolylinePrimitive,
        index: Int,
        pos: Point2D
    ): DrawingPrimitive.PolylinePrimitive {
        if (index !in p.vertices.indices) return p
        if (!pos.x.isFinite() || !pos.y.isFinite()) return p
        val verts = p.vertices.toMutableList()
        verts[index] = pos
        return p.copy(vertices = verts)
    }

    // ─── 渲染数学 ───────────────────────────────────────────

    /**
     * 闪电线型 X 标记：按总弧长均分 n = max(2, totalLen/120)，位置取 k/(n+1)，带切向。
     */
    fun lightningXPositions(p: DrawingPrimitive.PolylinePrimitive): List<LightningMark> {
        if (!finiteVerts(p)) return emptyList()
        val sc = p.segmentCount
        if (sc <= 0) return emptyList()
        val lens = segmentLengths(p)
        var total = 0f
        for (l in lens) total += l
        if (!total.isFinite() || total < 1e-3f) return emptyList()
        val n = maxOf(2, (total / 120f).toInt())
        val verts = p.vertices
        val out = ArrayList<LightningMark>(n)
        for (k in 1..n) {
            val target = total * (k.toFloat() / (n + 1).toFloat())
            var cum = 0f
            var placed = false
            for (s in 0 until sc) {
                val len = lens[s]
                if (len <= SPLIT_EPS) continue
                val isLastUseful = s == sc - 1
                if (target <= cum + len + 1e-5f || isLastUseful) {
                    val t = ((target - cum) / len).coerceIn(0f, 1f)
                    val a = verts[s]
                    val b = verts[(s + 1) % verts.size]
                    val spec = segmentArc(a, b, p.bulgeAt(s))
                    if (spec != null) {
                        val pt = ArcMath.pointAt(spec, t)
                        val theta = spec.startAngle + spec.sweepAngle * t
                        val radius = abs(spec.rx)
                        val sign = if (spec.sweepAngle >= 0f) 1f else -1f
                        val tx = -sin(theta.toDouble()).toFloat() * radius * sign
                        val ty = cos(theta.toDouble()).toFloat() * radius * sign
                        out.add(LightningMark(pt.x, pt.y, tx, ty))
                    } else {
                        val px = a.x + (b.x - a.x) * t
                        val py = a.y + (b.y - a.y) * t
                        out.add(LightningMark(px, py, b.x - a.x, b.y - a.y))
                    }
                    placed = true
                    break
                }
                cum += len
            }
            if (!placed) break
        }
        return out
    }
}
