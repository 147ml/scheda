package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

/** 路径轮廓上的一段，都从上一段的终点出发：到 [end] 的直线、控制点为 [control] 的二次贝塞尔、三次贝塞尔 [cubic]。 */
sealed class OutlinePiece {
    data class Line(val end: Point2D) : OutlinePiece()

    /** 本应用的并集输入只有直线与三次曲线，二次只是保险：路径迭代器会把 conic 细分成二次曲线。 */
    data class Quadratic(val control: Point2D, val end: Point2D) : OutlinePiece()

    data class Curve(val cubic: CubicSegment) : OutlinePiece()
}

/** 一条闭合轮廓：起点 + 依次相连的段（最后一段的终点回到起点）。 */
data class PathOutline(val start: Point2D, val pieces: List<OutlinePiece>)

/** 每条轮廓的采样点上限，与采样式管线的密度一致。 */
private const val OUTLINE_MAX_SAMPLES = 400f
private const val LINE_JOIN_COLLINEAR_DEG = 1f     // 两段直线转角不超过该值视为共线，中间顶点合并
private const val CURVE_JOIN_SHARP_DEG = 5f        // 两段曲线相接处转角超过该值才算真拐角
private const val CURVE_TABLE_STEPS = 32           // 每段三次贝塞尔的弧长查找表细分数

/** 相邻两段的接缝是否输出顶点：共线的直线、平滑相接的曲线不输出，其余都输出一个尖角顶点。 */
private const val JOIN_MERGED = 0
private const val JOIN_VERTEX = 1

/** 轮廓上一段已展开的几何：起止点、长度、两端单位切向；曲线段另带细分的弧长查找表。 */
private class OutlineStep {
    lateinit var start: Point2D
    lateinit var end: Point2D
    var cubic: CubicSegment? = null
    var length = 0f
    var inX = 0f
    var inY = 0f
    var outX = 0f
    var outY = 0f
    var tableX: FloatArray? = null
    var tableY: FloatArray? = null
    var tableLen: FloatArray? = null
}

/**
 * 二次曲线精确升阶为三次：c1 = p0 + 2/3·(q − p0)，c2 = p2 + 2/3·(q − p2)，两条曲线逐点重合。
 */
internal fun quadraticToCubic(p0: Point2D, control: Point2D, p2: Point2D): CubicSegment = CubicSegment(
    c1 = Point2D(p0.x + (control.x - p0.x) * 2f / 3f, p0.y + (control.y - p0.y) * 2f / 3f),
    c2 = Point2D(p2.x + (control.x - p2.x) * 2f / 3f, p2.y + (control.y - p2.y) * 2f / 3f),
    end = p2
)

private fun outlineDist(a: Point2D, b: Point2D): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}

/** 一段的「尺寸」：起止点与两个控制点张开的最大距离，用于判定零长段。 */
private fun outlineStepExtent(step: OutlineStep): Float {
    var e = outlineDist(step.start, step.end)
    step.cubic?.let {
        e = max(e, max(outlineDist(step.start, it.c1), outlineDist(step.end, it.c2)))
    }
    return e
}

private fun coordinateMagnitude(p: Point2D): Float = max(abs(p.x), abs(p.y))

private fun bez(t: Float, p0: Float, p1: Float, p2: Float, p3: Float): Float {
    val u = 1f - t
    return u * u * u * p0 + 3f * u * u * t * p1 + 3f * u * t * t * p2 + t * t * t * p3
}

/** 两个单位方向之间的夹角（度）。 */
private fun directionTurnDeg(ax: Float, ay: Float, bx: Float, by: Float): Float =
    (acos((ax * bx + ay * by).coerceIn(-1f, 1f)) * 180.0 / PI).toFloat()

/** 曲线段上距起点弧长 s 处的点：查细分表后线性插值。 */
private fun pointOnCurve(step: OutlineStep, s: Float): Point2D {
    val tx = step.tableX!!
    val ty = step.tableY!!
    val tl = step.tableLen!!
    var lo = 0
    var hi = CURVE_TABLE_STEPS
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (tl[mid] < s) lo = mid + 1 else hi = mid
    }
    val k = max(1, lo)
    val seg = tl[k] - tl[k - 1]
    val f = if (seg > 0f) ((s - tl[k - 1]) / seg).coerceIn(0f, 1f) else 0f
    return Point2D(tx[k - 1] + (tx[k] - tx[k - 1]) * f, ty[k - 1] + (ty[k] - ty[k - 1]) * f)
}

/** 连续若干曲线段上距首段起点弧长 s 处的点。 */
private fun pointOnRun(steps: List<OutlineStep>, run: List<Int>, s: Float): Point2D {
    var remaining = s
    for (k in run.indices) {
        val step = steps[run[k]]
        if (remaining <= step.length || k == run.size - 1) {
            return pointOnCurve(step, remaining.coerceIn(0f, step.length))
        }
        remaining -= step.length
    }
    return steps[run[run.size - 1]].end
}

private fun outlineSamplingStep(totalLength: Float): Float = maxOf(1f, totalLength / OUTLINE_MAX_SAMPLES)

private fun isFinite(p: Point2D) = p.x.isFinite() && p.y.isFinite()

/**
 * 把并集路径的精确几何整理成 FreehandPath 顶点，供合并结果直接使用。
 *
 * 不经过「等距采样再还原」，顶点位置与尖角判定都不依赖采样相位：
 * - 二次曲线先精确升阶成三次，之后与三次曲线同样处理；
 * - 直线段的端点原样保留。两段直线相接：转角明显就是尖角顶点，共线的合并；
 * - 直线与曲线相接：直线到此为止，端点一律是尖角顶点（直边保持直线，接缝处只是把一步长的弧换成弦）；
 * - 两段曲线相接：转角很小视作同一条曲线连续取点，否则是尖角顶点；
 * - 曲线按整条轮廓周长自适应的步长等弧长取平滑采样点，每段连续曲线的步数取整，首尾恰好落在顶点上。
 *
 * 末段终点没有回到起点（路径未显式闭合）时补一条闭合直线；零长段剔除。
 * 不足 3 个点（退化轮廓）或坐标非有限时返回 null。
 */
fun outlineToContour(outline: PathOutline): SimplifiedContour? {
    if (!isFinite(outline.start)) return null
    val raw = ArrayList<OutlineStep>(outline.pieces.size)
    var cursor = outline.start
    var scale = 0f
    for (piece in outline.pieces) {
        val step = OutlineStep()
        step.start = cursor
        when (piece) {
            is OutlinePiece.Line -> step.end = piece.end
            is OutlinePiece.Quadratic -> {
                step.end = piece.end
                step.cubic = quadraticToCubic(cursor, piece.control, piece.end)
            }
            is OutlinePiece.Curve -> {
                step.end = piece.cubic.end
                step.cubic = piece.cubic
            }
        }
        raw.add(step)
        // 零长判定按坐标绝对值取浮点噪声量级（而不是按轮廓尺寸）：画布坐标很大时轮廓里仍可能有很小的真实台阶
        scale = max(scale, coordinateMagnitude(step.start))
        step.cubic?.let { scale = max(scale, max(coordinateMagnitude(it.c1), coordinateMagnitude(it.c2))) }
        cursor = step.end
    }
    val eps = max(scale, 1f) * 1e-6f
    val steps = ArrayList<OutlineStep>(raw.size)
    for (step in raw) if (outlineStepExtent(step) > eps) steps.add(step)
    if (steps.isEmpty()) return null
    if (outlineDist(cursor, outline.start) > eps) {
        val close = OutlineStep()
        close.start = cursor
        close.end = outline.start
        steps.add(close)
    }
    val m = steps.size

    // 1. 每段长度与两端单位切向；曲线段建细分弧长查找表
    var total = 0f
    for (step in steps) {
        val cubic = step.cubic
        if (cubic == null) {
            val dx = step.end.x - step.start.x
            val dy = step.end.y - step.start.y
            step.length = sqrt(dx * dx + dy * dy)
            step.inX = dx / step.length
            step.inY = dy / step.length
            step.outX = step.inX
            step.outY = step.inY
        } else {
            val tx = FloatArray(CURVE_TABLE_STEPS + 1)
            val ty = FloatArray(CURVE_TABLE_STEPS + 1)
            val tl = FloatArray(CURVE_TABLE_STEPS + 1)
            for (k in 0..CURVE_TABLE_STEPS) {
                val t = k.toFloat() / CURVE_TABLE_STEPS
                tx[k] = bez(t, step.start.x, cubic.c1.x, cubic.c2.x, step.end.x)
                ty[k] = bez(t, step.start.y, cubic.c1.y, cubic.c2.y, step.end.y)
                if (k > 0) {
                    val dx = tx[k] - tx[k - 1]
                    val dy = ty[k] - ty[k - 1]
                    tl[k] = tl[k - 1] + sqrt(dx * dx + dy * dy)
                }
            }
            step.tableX = tx
            step.tableY = ty
            step.tableLen = tl
            step.length = tl[CURVE_TABLE_STEPS]
            // 切向取控制点方向；控制点与端点重合时逐步退到弦方向
            var ix = cubic.c1.x - step.start.x
            var iy = cubic.c1.y - step.start.y
            if (ix * ix + iy * iy <= eps * eps) {
                ix = cubic.c2.x - step.start.x
                iy = cubic.c2.y - step.start.y
            }
            if (ix * ix + iy * iy <= eps * eps) {
                ix = step.end.x - step.start.x
                iy = step.end.y - step.start.y
            }
            var ox = step.end.x - cubic.c2.x
            var oy = step.end.y - cubic.c2.y
            if (ox * ox + oy * oy <= eps * eps) {
                ox = step.end.x - cubic.c1.x
                oy = step.end.y - cubic.c1.y
            }
            if (ox * ox + oy * oy <= eps * eps) {
                ox = step.end.x - step.start.x
                oy = step.end.y - step.start.y
            }
            val il = sqrt(ix * ix + iy * iy)
            val ol = sqrt(ox * ox + oy * oy)
            step.inX = ix / il
            step.inY = iy / il
            step.outX = ox / ol
            step.outY = oy / ol
        }
        total += step.length
    }
    if (!(total > 0f) || total.isNaN() || total.isInfinite()) return null

    // 2. 每个接缝是否输出顶点；join[i] 指第 i 段之后的接缝
    val join = IntArray(m)
    for (i in 0 until m) {
        val j = (i + 1) % m
        val turn = directionTurnDeg(steps[i].outX, steps[i].outY, steps[j].inX, steps[j].inY)
        val lineI = steps[i].cubic == null
        val lineJ = steps[j].cubic == null
        join[i] = when {
            lineI && lineJ -> if (turn > LINE_JOIN_COLLINEAR_DEG) JOIN_VERTEX else JOIN_MERGED
            lineI || lineJ -> JOIN_VERTEX
            else -> if (turn > CURVE_JOIN_SHARP_DEG) JOIN_VERTEX else JOIN_MERGED
        }
    }

    val pts = ArrayList<Point2D>()
    val vertex = ArrayList<Boolean>()
    val stepLen = outlineSamplingStep(total)

    if (join.all { it == JOIN_MERGED }) {
        // 3a. 整条轮廓都是平滑相接的曲线（如整圆）：按等弧长围成闭合环，没有顶点
        if (steps.any { it.cubic == null }) return null
        val n = max(3, round(total / stepLen).toInt())
        for (q in 0 until n) {
            pts.add(pointOnRun(steps, (0 until m).toList(), total * q / n))
            vertex.add(false)
        }
    } else {
        // 3b. 从某个顶点出发沿轮廓走一圈：直线只在端点出顶点，连续曲线在顶点之间等弧长取点
        val first = (0 until m).first { join[(it - 1 + m) % m] == JOIN_VERTEX }
        pts.add(steps[first].start)
        vertex.add(true)
        val run = ArrayList<Int>(4)
        var runLength = 0f
        for (k in 0 until m) {
            val i = (first + k) % m
            if (steps[i].cubic != null) {
                run.add(i)
                runLength += steps[i].length
            }
            if (join[i] == JOIN_VERTEX) {
                if (run.isNotEmpty()) {
                    val n = max(1, round(runLength / stepLen).toInt())
                    for (q in 1 until n) {
                        pts.add(pointOnRun(steps, run, runLength * q / n))
                        vertex.add(false)
                    }
                    run.clear()
                    runLength = 0f
                }
                pts.add(steps[i].end)
                vertex.add(true)
            }
        }
    }

    // 4. 去掉数值上重合的重复点，组装尖角下标
    val outPts = ArrayList<Point2D>(pts.size)
    val outVertex = ArrayList<Boolean>(pts.size)
    val dupTol = eps
    for (k in pts.indices) {
        if (outPts.isNotEmpty() && outlineDist(outPts[outPts.size - 1], pts[k]) <= dupTol) {
            if (vertex[k]) outVertex[outVertex.size - 1] = true
        } else {
            outPts.add(pts[k])
            outVertex.add(vertex[k])
        }
    }
    while (outPts.size > 1 && outlineDist(outPts[0], outPts[outPts.size - 1]) <= dupTol) {
        if (outVertex[outVertex.size - 1]) outVertex[0] = true
        outPts.removeAt(outPts.size - 1)
        outVertex.removeAt(outVertex.size - 1)
    }
    if (outPts.size < 3) return null
    val sharpIndices = HashSet<Int>()
    for (k in outVertex.indices) if (outVertex[k]) sharpIndices.add(k)
    return SimplifiedContour(outPts, sharpIndices)
}

/**
 * 精确提取结果的校验：各轮廓顶点的包围盒应与路径自身的精确包围盒重合（曲线极值可能落在采样点之间，
 * 允许尺度 0.1% 的误差）。逐段读取若有遗漏或误解，这里会暴露，调用方改走采样式兜底。
 */
fun contoursMatchBounds(contours: List<SimplifiedContour>, left: Float, top: Float, right: Float, bottom: Float): Boolean {
    if (contours.isEmpty()) return false
    if (!(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())) return false
    val tol = 1e-3f * max(right - left, bottom - top) + 1e-3f
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    for (c in contours) {
        for (p in c.points) {
            if (!isFinite(p)) return false
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
    }
    if (minX.isInfinite()) return false
    return abs(minX - left) <= tol && abs(minY - top) <= tol &&
        abs(maxX - right) <= tol && abs(maxY - bottom) <= tol
}
