package com.scheda.app.model

import kotlin.math.min
import kotlin.math.sqrt

// 相邻段长之比在此范围内沿用教科书式 Catmull-Rom（与历史渲染逐位一致）
private const val UNIFORM_LENGTH_RATIO = 2f
// 悬殊到这个倍数及以上完全改用只取决于本段的切线
private const val LOCAL_LENGTH_RATIO = 10f
private const val MIN_SEGMENT_LENGTH = 1e-12f

/** 相邻段与本段的长度比 → 改用本段切线的比重：比例适中为 0，悬殊为 1，之间线性过渡（长短两侧对称）。 */
private fun localTangentWeight(ratio: Float): Float {
    if (ratio >= UNIFORM_LENGTH_RATIO) {
        return min(1f, (ratio - UNIFORM_LENGTH_RATIO) / (LOCAL_LENGTH_RATIO - UNIFORM_LENGTH_RATIO))
    }
    val reciprocal = 1f / ratio
    if (reciprocal >= UNIFORM_LENGTH_RATIO) {
        return min(1f, (reciprocal - UNIFORM_LENGTH_RATIO) / (LOCAL_LENGTH_RATIO - UNIFORM_LENGTH_RATIO))
    }
    return 0f
}

/**
 * Catmull-Rom 样条段 p1→p2 的三次贝塞尔控制点，写入 out[0..3] = cp1.x, cp1.y, cp2.x, cp2.y。
 * 渲染（smoothPathFromPoints）与包围盒（FreehandPath.computeBounds）共用，保证两者沿同一条曲线。
 *
 * 等距采样时就是教科书式 Catmull-Rom：cp1 = p1 + (p2 − p0)/6。但这个式子的切线幅度取的是「前后两点间距」，
 * 相邻点距悬殊时会失真——折叠后的长直边紧挨曲线采样点时，切线幅度等于整条直边长度，在一步长的小段上
 * 过冲出直边长度约 7% 的细长尖刺（合并轮廓、直线接相切圆弧都会中招）。
 * 所以按「前一段 / 本段」「后一段 / 本段」的长度比分别判定：悬殊时该端切线只取决于本段长度，
 * 且垂直于本段的分量不超过最短邻段的一半，曲线偏离弦的幅度始终受局部采样密度约束；比例适中时结果不变。
 */
internal fun catmullRomControlPoints(
    p0x: Float, p0y: Float,
    p1x: Float, p1y: Float,
    p2x: Float, p2y: Float,
    p3x: Float, p3y: Float,
    out: FloatArray
) {
    val u1x = p1x + (p2x - p0x) / 6f
    val u1y = p1y + (p2y - p0y) / 6f
    val u2x = p2x - (p3x - p1x) / 6f
    val u2y = p2y - (p3y - p1y) / 6f
    val bx = p2x - p1x
    val by = p2y - p1y
    val d1 = sqrt(bx * bx + by * by)
    if (d1 < MIN_SEGMENT_LENGTH) {
        out[0] = u1x
        out[1] = u1y
        out[2] = u2x
        out[3] = u2y
        return
    }
    val ax = p1x - p0x
    val ay = p1y - p0y
    val cx = p3x - p2x
    val cy = p3y - p2y
    val d0 = sqrt(ax * ax + ay * ay)
    val d2 = sqrt(cx * cx + cy * cy)
    val w1 = localTangentWeight(d0 / d1)
    val w2 = localTangentWeight(d2 / d1)
    var cp1x = u1x
    var cp1y = u1y
    var cp2x = u2x
    var cp2y = u2y
    if (w1 > 0f || w2 > 0f) {
        val ux = bx / d1
        val uy = by / d1
        // 本段的左法向：把切线分解成沿弦 / 垂直弦两个分量
        val nx = -uy
        val ny = ux
        if (w1 > 0f) {
            var ux0 = ux
            var uy0 = uy
            if (d0 >= MIN_SEGMENT_LENGTH) {
                ux0 = ax / d0
                uy0 = ay / d0
            }
            val along = d1 * (1f + ux0 * ux + uy0 * uy) / 2f
            val across = -min(d0, d1) * (ux0 * uy - uy0 * ux) / 2f
            val lx = p1x + (along * ux + across * nx) / 3f
            val ly = p1y + (along * uy + across * ny) / 3f
            cp1x = u1x + w1 * (lx - u1x)
            cp1y = u1y + w1 * (ly - u1y)
        }
        if (w2 > 0f) {
            var ux2 = ux
            var uy2 = uy
            if (d2 >= MIN_SEGMENT_LENGTH) {
                ux2 = cx / d2
                uy2 = cy / d2
            }
            val along = d1 * (1f + ux * ux2 + uy * uy2) / 2f
            val across = min(d2, d1) * (ux * uy2 - uy * ux2) / 2f
            val lx = p2x - (along * ux + across * nx) / 3f
            val ly = p2y - (along * uy + across * ny) / 3f
            cp2x = u2x + w2 * (lx - u2x)
            cp2y = u2y + w2 * (ly - u2y)
        }
    }
    out[0] = cp1x
    out[1] = cp1y
    out[2] = cp2x
    out[3] = cp2y
}
