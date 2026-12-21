package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 测试用：把顶点环按 DrawingCanvas.smoothPathFromPoints 闭合分支的同款方式离散成点列——
 * 尖角点的入边/出边为直线，其余段用渲染端同一个 catmullRomControlPoints 求控制点后取三次贝塞尔。
 * 只断言顶点/尖角还不够：平滑点一旦紧挨着折叠后的长直边，样条会在短段上过冲出尖刺，必须看画出来的曲线。
 */
internal fun renderClosedContour(points: List<Point2D>, sharp: Set<Int>, perSegment: Int = 24): List<Point2D> {
    val n = points.size
    val out = ArrayList<Point2D>(n * perSegment)
    val cp = FloatArray(4)
    for (i in 0 until n) {
        val dest = (i + 1) % n
        val straight = i in sharp || dest in sharp
        val p0 = points[(i - 1 + n) % n]
        val p1 = points[i]
        val p2 = points[dest]
        val p3 = points[(i + 2) % n]
        catmullRomControlPoints(p0.x, p0.y, p1.x, p1.y, p2.x, p2.y, p3.x, p3.y, cp)
        for (k in 0 until perSegment) {
            val t = k.toFloat() / perSegment
            val u = 1f - t
            out.add(
                if (straight) Point2D(p1.x + (p2.x - p1.x) * t, p1.y + (p2.y - p1.y) * t)
                else Point2D(
                    u * u * u * p1.x + 3f * u * u * t * cp[0] + 3f * u * t * t * cp[2] + t * t * t * p2.x,
                    u * u * u * p1.y + 3f * u * u * t * cp[1] + 3f * u * t * t * cp[3] + t * t * t * p2.y
                )
            )
        }
    }
    return out
}

/** 画出来的轮廓到参考折线（线段序列）的最大距离。 */
internal fun maxDistanceToPolyline(drawn: List<Point2D>, segments: List<List<Point2D>>): Float {
    var worst = 0f
    for (p in drawn) {
        var best = Float.MAX_VALUE
        for (seg in segments) {
            val a = seg[0]
            val b = seg[1]
            val vx = b.x - a.x
            val vy = b.y - a.y
            val l2 = vx * vx + vy * vy
            val t = if (l2 <= 0f) 0f else (((p.x - a.x) * vx + (p.y - a.y) * vy) / l2).coerceIn(0f, 1f)
            val dx = p.x - (a.x + t * vx)
            val dy = p.y - (a.y + t * vy)
            val dd = sqrt(dx * dx + dy * dy)
            if (dd < best) best = dd
        }
        if (best > worst) worst = best
    }
    return worst
}

/** 闭合多边形的各边。 */
internal fun polygonSegments(vertices: List<Point2D>): List<List<Point2D>> =
    vertices.indices.map { i -> listOf(vertices[i], vertices[(i + 1) % vertices.size]) }

/** 首尾相接的密集折线（末点回到起点）的各段。 */
internal fun denseSegments(dense: List<Point2D>): List<List<Point2D>> =
    (0 until dense.size - 1).map { i -> listOf(dense[i], dense[i + 1]) }

internal fun contourDistance(points: List<Point2D>, sharp: Set<Int>, polygon: List<Point2D>, perSegment: Int = 24): Float =
    maxDistanceToPolyline(renderClosedContour(points, sharp, perSegment), polygonSegments(polygon))

/** 胶囊轮廓（两条长 length 的直边 + 两端半径 radius 的半圆）的密集参考折线，首尾相接。 */
internal fun capsuleReference(length: Float, radius: Float): List<Point2D> {
    val dense = ArrayList<Point2D>()
    val h = length / 2
    for (k in 0..400) {
        val a = -PI / 2 + PI * k / 400
        dense.add(Point2D(h + radius * cos(a).toFloat(), radius * sin(a).toFloat()))
    }
    for (k in 0..400) {
        val a = PI / 2 + PI * k / 400
        dense.add(Point2D(-h + radius * cos(a).toFloat(), radius * sin(a).toFloat()))
    }
    dense.add(dense.first())
    return dense
}

internal fun testDist(a: Point2D, b: Point2D): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}
