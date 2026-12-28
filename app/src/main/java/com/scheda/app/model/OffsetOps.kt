package com.scheda.app.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * CAD 式 OFFSET（偏移，命令别名 O）纯几何（无 Android 依赖，JVM 单测可验）。
 *
 * 首版精确支持五类图元：
 *  - 直线（[DrawingPrimitive.LinePrimitive]）：两端沿 tap 所指一侧的法向平移 distance；
 *  - 正圆（[DrawingPrimitive.CirclePrimitive]，rx≈ry）：tap 在圆外 → R+d，tap 在圆内 → R−d；
 *  - 正圆弧（[DrawingPrimitive.ArcPrimitive]，rx≈ry）：同上 R'=R±d，圆心/起始角/扫角不变；
 *  - 矩形（[DrawingPrimitive.RectanglePrimitive]）：中心/rotation 不变，局部半宽/半高 ±distance
 *    （tap 在旋转后的矩形内 → 收缩，否则 → 扩张），corners 仍存轴对齐 AABB；
 *  - 多段线（[DrawingPrimitive.PolylinePrimitive]，含直段/弧段混排、规范化段数
 *    1..MAX_OFFSET_SEGMENTS）：几何交给 [PolylineOffset.offset]；退化/超段数上限不支持。
 *
 * 不支持（[isOffsettable]=false）：椭圆、手绘、填充、文字/数字/区间、图块引用、退化或超段数的多段线。
 * 结果退化（半径/半宽 ≤ 0.5、非有限）或源图元退化/零长一律返回 null；
 * 源对象不改动，返回值通过 copy() 保留全部样式字段（color/strokeWidth/layerId/lineStyle/lineScaleFactor）。
 */
object OffsetOps {

    /** 最小可接受半径/半宽（世界单位，与渲染/命中口径一致）。 */
    private const val MIN_HALF_EXTENT = 0.5f

    /** 零长判定阈值。 */
    private const val MIN_LINE_LEN = 1e-6f

    /**
     * 可偏移判定：Line / 正圆 Circle(rx≈ry) / 正圆弧 Arc(rx≈ry) / Rectangle /
     * 多段线（规范化有效、直段/弧段混排均可、段数 1..PolylineOffset.MAX_OFFSET_SEGMENTS）。
     */
    fun isOffsettable(p: DrawingPrimitive): Boolean = when (p) {
        is DrawingPrimitive.LinePrimitive -> true
        is DrawingPrimitive.CirclePrimitive -> ArcMath.isCircular(p.radiusX, p.radiusY)
        is DrawingPrimitive.ArcPrimitive -> ArcMath.isCircular(p.rx, p.ry)
        is DrawingPrimitive.RectanglePrimitive -> true
        is DrawingPrimitive.PolylinePrimitive -> {
            if (!PolylineMath.isValid(p)) false
            else {
                val n = PolylineMath.normalize(p.vertices, p.bulges, p.isClosed)
                if (n == null) false
                else {
                    val segs = if (n.isClosed) n.vertices.size else n.vertices.size - 1
                    segs in 1..PolylineOffset.MAX_OFFSET_SEGMENTS
                }
            }
        }
        is DrawingPrimitive.FreehandPath,
        is DrawingPrimitive.NumberLabelPrimitive,
        is DrawingPrimitive.TextPrimitive,
        is DrawingPrimitive.RangeLabelPrimitive,
        is DrawingPrimitive.BlockRefPrimitive,
        is DrawingPrimitive.FillRegionPrimitive -> false
    }

    /** 以 tap 所指的一侧为方向，偏移 distance（世界单位>0）；不支持/无解返回 null */
    fun offsetBy(p: DrawingPrimitive, tap: Point2D, distance: Float): DrawingPrimitive? {
        if (!distance.isFinite() || distance <= 0f) return null
        if (!tap.x.isFinite() || !tap.y.isFinite()) return null
        if (!isOffsettable(p)) return null
        return when (p) {
            is DrawingPrimitive.LinePrimitive -> offsetLine(p, tap, distance)
            is DrawingPrimitive.CirclePrimitive -> offsetCircle(p, tap, distance)
            is DrawingPrimitive.ArcPrimitive -> offsetArc(p, tap, distance)
            is DrawingPrimitive.RectanglePrimitive -> offsetRectangle(p, tap, distance)
            is DrawingPrimitive.PolylinePrimitive -> PolylineOffset.offset(p, tap, distance)
            else -> null
        }
    }

    /** 直线：u=(B−A)/len，n=(−u.y, u.x)，s=sign((B−A)×(tap−A))，两端 + s·d·n。 */
    private fun offsetLine(
        p: DrawingPrimitive.LinePrimitive,
        tap: Point2D,
        d: Float
    ): DrawingPrimitive.LinePrimitive? {
        if (!p.startX.isFinite() || !p.startY.isFinite() || !p.endX.isFinite() || !p.endY.isFinite()) return null
        val dx = p.endX - p.startX
        val dy = p.endY - p.startY
        val len = sqrt(dx * dx + dy * dy)
        if (!len.isFinite() || len <= MIN_LINE_LEN) return null
        val ux = dx / len
        val uy = dy / len
        val nx = -uy
        val ny = ux
        val cross = dx * (tap.y - p.startY) - dy * (tap.x - p.startX)
        // tap 恰好落在线上（cross≈0）时侧别无定义：固定选 +n 侧，避免点按线本身无预览
        val s = if (cross >= 0f) 1f else -1f
        val ox = s * d * nx
        val oy = s * d * ny
        val sx = p.startX + ox
        val sy = p.startY + oy
        val ex = p.endX + ox
        val ey = p.endY + oy
        if (!sx.isFinite() || !sy.isFinite() || !ex.isFinite() || !ey.isFinite()) return null
        return p.copy(startX = sx, startY = sy, endX = ex, endY = ey)
    }

    /** 正圆：tap 到圆心距离与 R 比较判内外；R'=R±d，圆心不变、rotation 保留，重算 endX/endY。 */
    private fun offsetCircle(
        p: DrawingPrimitive.CirclePrimitive,
        tap: Point2D,
        d: Float
    ): DrawingPrimitive.CirclePrimitive? {
        if (!p.centerX.isFinite() || !p.centerY.isFinite() || !p.rotation.isFinite()) return null
        val r = p.radiusX
        if (!r.isFinite() || !p.radiusY.isFinite() || r <= 0f) return null
        val dx = tap.x - p.centerX
        val dy = tap.y - p.centerY
        val tapDist = sqrt(dx * dx + dy * dy)
        if (!tapDist.isFinite()) return null
        val rNew = if (tapDist >= r) r + d else r - d
        if (!rNew.isFinite() || rNew <= MIN_HALF_EXTENT) return null
        // 重算 endX/endY 兼容字段：落在 +x 半径点（正圆 rx=ry=R，随 rotation 旋转；rotation=0 时即 (cx+R, cy)）。
        // 与 SchedaSerializer 满弧转圆 / ArcSerializationTest 的「落在 +x 半径点」口径一致。
        val cosR = cos(p.rotation)
        val sinR = sin(p.rotation)
        val endX = p.centerX + rNew * cosR
        val endY = p.centerY + rNew * sinR
        if (!endX.isFinite() || !endY.isFinite()) return null
        return p.copy(rx = rNew, ry = rNew, endX = endX, endY = endY)
    }

    /** 正圆弧：tap 到圆心距离与 R 比较判内外；R'=R±d，center/rotation/startAngle/sweepAngle 不变。 */
    private fun offsetArc(
        p: DrawingPrimitive.ArcPrimitive,
        tap: Point2D,
        d: Float
    ): DrawingPrimitive.ArcPrimitive? {
        if (!p.centerX.isFinite() || !p.centerY.isFinite() || !p.rotation.isFinite()) return null
        if (!p.startAngle.isFinite() || !p.sweepAngle.isFinite()) return null
        if (!p.rx.isFinite() || !p.ry.isFinite()) return null
        val r = p.radiusX
        if (r <= 0f) return null
        val dx = tap.x - p.centerX
        val dy = tap.y - p.centerY
        val tapDist = sqrt(dx * dx + dy * dy)
        if (!tapDist.isFinite()) return null
        val rNew = if (tapDist >= r) r + d else r - d
        if (!rNew.isFinite() || rNew <= MIN_HALF_EXTENT) return null
        return p.copy(rx = rNew, ry = rNew)
    }

    /**
     * 矩形：中心/rotation 不变，局部半宽/半高 ±d。
     * 存储 corners 为局部系下的轴对齐 AABB，判定内外时把 tap 逆旋转回局部系。
     */
    private fun offsetRectangle(
        p: DrawingPrimitive.RectanglePrimitive,
        tap: Point2D,
        d: Float
    ): DrawingPrimitive.RectanglePrimitive? {
        if (p.corners.isEmpty() || !p.rotation.isFinite()) return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (q in p.corners) {
            if (!q.x.isFinite() || !q.y.isFinite()) return null
            if (q.x < minX) minX = q.x
            if (q.x > maxX) maxX = q.x
            if (q.y < minY) minY = q.y
            if (q.y > maxY) maxY = q.y
        }
        val cx = minX + (maxX - minX) / 2f
        val cy = minY + (maxY - minY) / 2f
        val hw = (maxX - minX) / 2f
        val hh = (maxY - minY) / 2f
        if (!cx.isFinite() || !cy.isFinite() || !hw.isFinite() || !hh.isFinite()) return null
        if (hw <= 0f || hh <= 0f) return null
        val cr = cos(p.rotation)
        val sr = sin(p.rotation)
        val dx = tap.x - cx
        val dy = tap.y - cy
        // 世界 → 矩形局部系（逆旋转 rotation）
        val lx = dx * cr + dy * sr
        val ly = -dx * sr + dy * cr
        val inside = abs(lx) <= hw && abs(ly) <= hh
        val newHw = if (inside) hw - d else hw + d
        val newHh = if (inside) hh - d else hh + d
        if (!newHw.isFinite() || !newHh.isFinite()) return null
        if (newHw <= MIN_HALF_EXTENT || newHh <= MIN_HALF_EXTENT) return null
        val corners = listOf(
            Point2D(cx - newHw, cy - newHh),
            Point2D(cx + newHw, cy - newHh),
            Point2D(cx + newHw, cy + newHh),
            Point2D(cx - newHw, cy + newHh)
        )
        if (corners.any { !it.x.isFinite() || !it.y.isFinite() }) return null
        return p.copy(corners = corners)
    }
}
