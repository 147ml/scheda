package com.scheda.app.model

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import com.scheda.app.model.PendingEdit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 2D 坐标点 */
data class Point2D(val x: Float, val y: Float) {
    companion object {
        /** Squared distance from this point to another */
        fun distSquared(a: Point2D, b: Point2D): Float {
            val dx = a.x - b.x; val dy = a.y - b.y
            return dx * dx + dy * dy
        }
    }
}

/**
 * 绘图基元 — 所有图形的基类。
 *
 * 不可变约定（保存浅捕获前提）：各子类都是 data class，属性全部 val、集合只读；
 * 编辑必须通过 copy() 替换实例，禁止原地修改。SaveCapture 只做浅拷贝引用，
 * 后台写盘线程直接读取已捕获对象，若引入原地修改会破坏保存快照一致性。
 */
sealed class DrawingPrimitive(
    open val color: Color,
    open val strokeWidth: Float,
    open val layerId: Int,
    open val lineStyle: LineStyle = LineStyle(),  // 新增线型
    open val lineScaleFactor: Float = 1f           // 每对象线宽倍率
) {
    companion object {
        /** Compute AABB of 4 corners rotated around center by angle. */
        fun rotAABB(cx: Float, cy: Float, hw: Float, hh: Float, angle: Float): FloatArray {
            val cosR = cos(angle); val sinR = sin(angle)
            val corners = listOf(
                cx + (-hw) * cosR - (-hh) * sinR to cy + (-hw) * sinR + (-hh) * cosR,
                cx + (+hw) * cosR - (-hh) * sinR to cy + (+hw) * sinR + (-hh) * cosR,
                cx + (+hw) * cosR - (+hh) * sinR to cy + (+hw) * sinR + (+hh) * cosR,
                cx + (-hw) * cosR - (+hh) * sinR to cy + (-hw) * sinR + (+hh) * cosR,
            )
            val xs = corners.map { it.first }; val ys = corners.map { it.second }
            return floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
        }

        fun dxfBoundsFor(primitive: DrawingPrimitive): FloatArray? {
            return primitive.computeBounds(null)
        }

        /** Distance from point to line segment AB */
        fun distToSegment(pt: Point2D, a: Point2D, b: Point2D): Float {
            val abx = b.x - a.x; val aby = b.y - a.y
            val lenSq = abx * abx + aby * aby
            if (lenSq < 0.0001f) return sqrt(Point2D.distSquared(pt, a))
            var t = ((pt.x - a.x) * abx + (pt.y - a.y) * aby) / lenSq
            t = t.coerceIn(0f, 1f)
            val px = a.x + t * abx; val py = a.y + t * aby
            return sqrt(Point2D.distSquared(pt, Point2D(px, py)))
        }
    }

    /** Compute axis-aligned bounding box. measurePaint needed for text types. */
    abstract fun computeBounds(measurePaint: Paint? = null): FloatArray?

    /** Check if any part of the primitive intersects the selection fence. */
    abstract fun fenceHitsGeometry(fence: Bounds): Boolean

    /** Minimum distance from point to this primitive's geometry. */
    abstract fun distanceTo(point: Point2D): Float

    /** Bake PendingEdit transforms (offset/rotation/scale) into a new primitive. */
    abstract fun applyTransform(pe: PendingEdit): DrawingPrimitive

    /** Intrinsic rotation of this primitive (radians). 0f for primitives without rotation. */
    open val intrinsicRotation: Float get() = 0f

    /** 中文类型名称 */
    abstract val typeName: String
    /** Shift all coordinates by (dx, dy). Returns new instance. */
    abstract fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive
    /** Deep copy. */
    abstract fun deepCopy(): DrawingPrimitive
    /** Mirror around centroid (cx, cy). flipY=false 绕竖直轴翻转 x；flipY=true 绕水平轴翻转 y（横屏模式） */
    abstract fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean = false): DrawingPrimitive
    /** DXF entity count. */
    abstract fun dxfEntityCount(): Int
    /** DXF handle count. */
    abstract fun dxfHandleCount(): Int

    /** Copy with new color. */
    abstract fun withColor(color: Color): DrawingPrimitive
    /** Copy with new layer ID. */
    abstract fun withLayerId(id: Int): DrawingPrimitive
    /** Copy with new line scale factor. */
    abstract fun withLineScaleFactor(factor: Float): DrawingPrimitive

    /** 自由手绘路径 */
    data class FreehandPath(
        val points: List<Point2D>,
        val isClosed: Boolean = false,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        override val lineScaleFactor: Float = 1f,
        val sharpCorners: Set<Int> = emptySet()
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            if (points.size < 2) return null
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            // 包络垫一整条线宽：绘制描边宽度会乘 globalLineScale/lineScaleFactor，
            // 只垫半宽时线型比例>1会导致 PFO 包围盒小于实际元素
            val pad = strokeWidth
            val n = points.size
            if (n >= 3) {
                val cp = FloatArray(4)
                for (i in 1 until n - 1) {
                    val p0 = points[i - 1]; val p1 = points[i]
                    val p2 = points[i + 1]
                    if (i + 2 < n) {
                        // 与渲染端同一套控制点：选中框必须包住实际画出来的曲线
                        catmullRomControlPoints(p0.x, p0.y, p1.x, p1.y, p2.x, p2.y, points[i + 2].x, points[i + 2].y, cp)
                    } else {
                        // 末段渲染端是直线，沿用末弦三分点作保守包络
                        cp[0] = p1.x + (p2.x - p0.x) / 6f
                        cp[1] = p1.y + (p2.y - p0.y) / 6f
                        cp[2] = p2.x - (p2.x - p1.x) / 3f
                        cp[3] = p2.y - (p2.y - p1.y) / 3f
                    }
                    for (pt in listOf(p0, p1, p2, Point2D(cp[0], cp[1]), Point2D(cp[2], cp[3]))) {
                        if (pt.x < minX) minX = pt.x; if (pt.y < minY) minY = pt.y
                        if (pt.x > maxX) maxX = pt.x; if (pt.y > maxY) maxY = pt.y
                    }
                }
                val last = points[n - 1]
                if (last.x < minX) minX = last.x; if (last.y < minY) minY = last.y
                if (last.x > maxX) maxX = last.x; if (last.y > maxY) maxY = last.y
            } else {
                for (pt in points) {
                    if (pt.x < minX) minX = pt.x; if (pt.y < minY) minY = pt.y
                    if (pt.x > maxX) maxX = pt.x; if (pt.y > maxY) maxY = pt.y
                }
            }
            return floatArrayOf(minX - pad, minY - pad, maxX + pad, maxY + pad)
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            fun segmentHitsRect(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
                if (ax >= fence.minX && ax <= fence.maxX && ay >= fence.minY && ay <= fence.maxY) return true
                if (bx >= fence.minX && bx <= fence.maxX && by >= fence.minY && by <= fence.maxY) return true
                val minX = minOf(ax, bx); val maxX = maxOf(ax, bx)
                val minY = minOf(ay, by); val maxY = maxOf(ay, by)
                if (maxX < fence.minX || minX > fence.maxX || maxY < fence.minY || minY > fence.maxY) return false
                fun ccw(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Int {
                    val cross = (qx - px) * (ry - py) - (qy - py) * (rx - px)
                    return if (cross > 0) 1 else if (cross < 0) -1 else 0
                }
                fun segSeg(p1x: Float, p1y: Float, p2x: Float, p2y: Float,
                           q1x: Float, q1y: Float, q2x: Float, q2y: Float): Boolean {
                    val o1 = ccw(p1x, p1y, p2x, p2y, q1x, q1y)
                    val o2 = ccw(p1x, p1y, p2x, p2y, q2x, q2y)
                    val o3 = ccw(q1x, q1y, q2x, q2y, p1x, p1y)
                    val o4 = ccw(q1x, q1y, q2x, q2y, p2x, p2y)
                    return o1 != o2 && o3 != o4
                }
                val l = fence.minX; val r = fence.maxX; val t = fence.minY; val b = fence.maxY
                return segSeg(ax, ay, bx, by, l, t, l, b) ||
                       segSeg(ax, ay, bx, by, r, t, r, b) ||
                       segSeg(ax, ay, bx, by, l, t, r, t) ||
                       segSeg(ax, ay, bx, by, l, b, r, b)
            }
            val pts = points
            for (i in 1 until pts.size) {
                if (segmentHitsRect(pts[i-1].x, pts[i-1].y, pts[i].x, pts[i].y)) return true
            }
            return if (isClosed && pts.size > 2)
                segmentHitsRect(pts.last().x, pts.last().y, pts[0].x, pts[0].y)
            else false
        }

        override fun distanceTo(point: Point2D): Float {
            if (points.size < 2) return Float.MAX_VALUE
            return points.zipWithNext().minOf { (a, b) -> distToSegment(point, a, b) }
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                val x = (wx - cx0) * sx; val y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            if (dx == 0f && dy == 0f && pe.rotation == 0f && sx == 1f && sy == 1f) return this
            return copy(points = points.map { transform(it.x, it.y) })
        }

        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)

        override val typeName: String get() = "手绘"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(points = points.map { Point2D(it.x + dx, it.y + dy) })
        override fun deepCopy(): DrawingPrimitive = copy()
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            copy(points = points.map { if (flipY) Point2D(it.x, cy * 2 - it.y) else Point2D(cx * 2 - it.x, it.y) })
        override fun dxfEntityCount(): Int { val segs = maxOf(0, points.size - 1); return if (lineStyle.type == LineType.LIGHTNING) { var extra = 0; for (i in 0 until points.size - 1) { val ddx = (points[i + 1].x - points[i].x).toDouble(); val ddy = (points[i + 1].y - points[i].y).toDouble(); val len = sqrt(ddx * ddx + ddy * ddy); if (len < 1.0) continue; val nn = maxOf(2, (len / 120.0).toInt()); extra += 2 * nn }; segs * 8 + extra } else 1 }
        override fun dxfHandleCount(): Int = dxfEntityCount()
    }

    /** 矩形 */
    data class RectanglePrimitive(
        val corners: List<Point2D>,
        val rotation: Float = 0f,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        /** 从旧格式两点+旋转构造（旧文件兼容） */
        constructor(
            startX: Float, startY: Float, endX: Float, endY: Float,
            rotation: Float, color: Color, strokeWidth: Float,
            layerId: Int, lineStyle: LineStyle, lineScaleFactor: Float
        ) : this(
            corners = run {
                val cx = (startX + endX) / 2f; val cy = (startY + endY) / 2f
                val hw = abs(endX - startX) / 2f; val hh = abs(endY - startY) / 2f
                val cr = kotlin.math.cos(rotation.toDouble()).toFloat()
                val sr = kotlin.math.sin(rotation.toDouble()).toFloat()
                listOf(
                    Point2D(cx - hw * cr + hh * sr, cy - hw * sr - hh * cr),
                    Point2D(cx + hw * cr + hh * sr, cy + hw * sr - hh * cr),
                    Point2D(cx + hw * cr - hh * sr, cy + hw * sr + hh * cr),
                    Point2D(cx - hw * cr - hh * sr, cy - hw * sr + hh * cr),
                )
            },
            rotation = rotation,
            color = color, strokeWidth = strokeWidth,
            layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
        )

        override val intrinsicRotation: Float get() = rotation
        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            // 返回轴对齐 AABB（不含旋转），旋转由 PFO 的 frameRotation 处理
            val xs = corners.map { it.x }; val ys = corners.map { it.y }
            return floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
        }

        /** 规范化四角存储顺序为 [TL,TR,BR,BL]（仅顺序变化、几何不变；中点拖拽锁定身份用） */
        fun normalizedCorners(): List<Point2D> {
            val xs = corners.map { it.x }; val ys = corners.map { it.y }
            val minX = xs.min(); val maxX = xs.max()
            val minY = ys.min(); val maxY = ys.max()
            return listOf(
                Point2D(minX, minY), Point2D(maxX, minY),
                Point2D(maxX, maxY), Point2D(minX, maxY)
            )
        }

        /** 世界坐标 AABB（含旋转）：多选合并包围盒等需要真实世界范围的场景用，
         *  旋转方式与 drawRectanglePrimitive 一致（绕 AABB 中心旋转 4 角） */
        fun worldBounds(): FloatArray {
            val xs = corners.map { it.x }; val ys = corners.map { it.y }
            val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
            if (abs(rotation) < 0.001f) return floatArrayOf(minX, minY, maxX, maxY)
            return rotAABB((minX + maxX) / 2f, (minY + maxY) / 2f,
                (maxX - minX) / 2f, (maxY - minY) / 2f, rotation)
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            fun segHit(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
                if (ax in fence.minX..fence.maxX && ay in fence.minY..fence.maxY) return true
                if (bx in fence.minX..fence.maxX && by in fence.minY..fence.maxY) return true
                val mx = minOf(ax, bx); val Mx = maxOf(ax, bx)
                val my = minOf(ay, by); val My = maxOf(ay, by)
                if (Mx < fence.minX || mx > fence.maxX || My < fence.minY || my > fence.maxY) return false
                fun ccw(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Int {
                    val cross = (qx - px) * (ry - py) - (qy - py) * (rx - px)
                    return if (cross > 0f) 1 else if (cross < 0f) -1 else 0
                }
                fun ss(p1x: Float, p1y: Float, p2x: Float, p2y: Float,
                       q1x: Float, q1y: Float, q2x: Float, q2y: Float) =
                    ccw(p1x, p1y, p2x, p2y, q1x, q1y) != ccw(p1x, p1y, p2x, p2y, q2x, q2y) &&
                    ccw(q1x, q1y, q2x, q2y, p1x, p1y) != ccw(q1x, q1y, q2x, q2y, p2x, p2y)
                val l = fence.minX; val r = fence.maxX; val t = fence.minY; val b = fence.maxY
                return ss(ax, ay, bx, by, l, t, l, b) || ss(ax, ay, bx, by, r, t, r, b) ||
                       ss(ax, ay, bx, by, l, t, r, t) || ss(ax, ay, bx, by, l, b, r, b)
            }
            val pts = rotatedWorldCorners()
            if (pts.isEmpty()) return false
            for (i in 0 until 4) {
                val j = (i + 1) % 4
                if (segHit(pts[i].x, pts[i].y, pts[j].x, pts[j].y)) return true
            }
            return false
        }

        override fun distanceTo(point: Point2D): Float {
            val pts = rotatedWorldCorners()
            if (pts.isEmpty()) return Float.MAX_VALUE
            var best = Float.MAX_VALUE
            for (i in 0 until 4) {
                val j = (i + 1) % 4
                val d = distToSegment(point, pts[i], pts[j])
                if (d < best) best = d
            }
            return best
        }

        /**
         * 世界坐标四角 [TL,TR,BR,BL]：与 drawRectanglePrimitive 同口径（AABB 中心旋转 rotation）。
         * 空/非有限/超大退化返回空列表。
         */
        private fun rotatedWorldCorners(): List<Point2D> {
            if (corners.isEmpty()) return emptyList()
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (p in corners) {
                if (!p.x.isFinite() || !p.y.isFinite()) return emptyList()
                if (p.x < minX) minX = p.x
                if (p.x > maxX) maxX = p.x
                if (p.y < minY) minY = p.y
                if (p.y > maxY) maxY = p.y
            }
            val w = maxX - minX; val h = maxY - minY
            if (!w.isFinite() || !h.isFinite() || w > 1e8f || h > 1e8f) return emptyList()
            val cx = (minX + maxX) / 2f; val cy = (minY + maxY) / 2f
            val rot = if (rotation.isFinite()) rotation else 0f
            val cr = cos(rot); val sr = sin(rot)
            fun corner(x: Float, y: Float): Point2D {
                val dx = x - cx; val dy = y - cy
                return Point2D(cx + dx * cr - dy * sr, cy + dx * sr + dy * cr)
            }
            return listOf(
                corner(minX, minY), corner(maxX, minY),
                corner(maxX, maxY), corner(minX, maxY)
            )
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val cx0 = pe.pivotX  // 固定旋转轴，不随 bounds 漂移
            val cy0 = pe.pivotY
            fun transform(wx: Float, wy: Float): Point2D {
                var x = (wx - cx0) * sx; var y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            if (dx == 0f && dy == 0f && pe.rotation == 0f && sx == 1f && sy == 1f) return this
            val newRotation = (rotation + pe.rotation) % (2f * kotlin.math.PI.toFloat())
            val t = corners.map { transform(it.x, it.y) }
            val w = sqrt(((t[1].x - t[0].x) * (t[1].x - t[0].x) +
                (t[1].y - t[0].y) * (t[1].y - t[0].y)).toDouble()).toFloat()
            val h = sqrt(((t[2].x - t[1].x) * (t[2].x - t[1].x) +
                (t[2].y - t[1].y) * (t[2].y - t[1].y)).toDouble()).toFloat()
            val newCx = (t.sumOf { it.x.toDouble() } / 4f).toFloat()
            val newCy = (t.sumOf { it.y.toDouble() } / 4f).toFloat()
            return copy(
                corners = listOf(
                    Point2D(newCx - w / 2f, newCy - h / 2f),
                    Point2D(newCx + w / 2f, newCy - h / 2f),
                    Point2D(newCx + w / 2f, newCy + h / 2f),
                    Point2D(newCx - w / 2f, newCy + h / 2f),
                ),
                rotation = newRotation
            )
        }

        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)

        /** 中间手柄拖拽：沿边的法向移动该边，对边固定不动。
         *  [amount] 为世界坐标位移（沿旋转后的边法向，正=向外）。
         *  [frameRotation] 为矩形自身 rotation 渲染时的旋转角（即内部旋转）。
         *  注意：待确认(pending)模式的旋转在 edit.rotation 里，由 worldToScreen 绕 pivot
         *  外部施加在存储角点上，存储层只需局部系移动，调用方应传默认的 rotation（通常 0）。
         *  已旋转矩形的存储角点必须保持轴对齐（旋转由 rotation 字段表达），
         *  因此已旋转时改为"半尺寸+中心平移"：边移动 amount ⇒ 该轴向半尺寸 ±amount/2，
         *  中心沿旋转后法向移 amount/2，保证对边在屏幕上固定不动。 */
        fun dragEdge(edgeIdx: Int, amount: Float, frameRotation: Float = rotation): RectanglePrimitive {
            // 角点顺序取决于当初绘制方向（可能不是 TL,TR,BR,BL），先按 AABB 规范化，
            // 保证 edgeIdx 语义固定（0=top,1=right,2=bottom,3=left）且外法向恒朝外
            val xs0 = corners.map { it.x }; val ys0 = corners.map { it.y }
            val minX0 = xs0.min(); val maxX0 = xs0.max(); val minY0 = ys0.min(); val maxY0 = ys0.max()
            val norm = listOf(
                Point2D(minX0, minY0), Point2D(maxX0, minY0),
                Point2D(maxX0, maxY0), Point2D(minX0, maxY0)
            )
            val a = norm[edgeIdx]; val b = norm[(edgeIdx + 1) % 4]
            val dx = b.x - a.x; val dy = b.y - a.y
            val len = sqrt(dx * dx + dy * dy)
            if (len < 0.001f) return this
            val lnx = dy / len; val lny = -dx / len  // 局部外法向
            if (abs(frameRotation) < 0.001f) {
                // 未旋转：直接沿法向移动该边两个角点
                val nc = norm.toMutableList().also {
                    it[edgeIdx] = Point2D(a.x + lnx * amount, a.y + lny * amount)
                    it[(edgeIdx + 1) % 4] = Point2D(b.x + lnx * amount, b.y + lny * amount)
                }
                return copy(corners = nc)
            }
            val cosP = cos(frameRotation); val sinP = sin(frameRotation)
            // 世界外法向 = R(frameRotation) · 局部法向
            val wnx = lnx * cosP - lny * sinP
            val wny = lnx * sinP + lny * cosP
            val cx = (minX0 + maxX0) / 2f; val cy = (minY0 + maxY0) / 2f
            val hw = (maxX0 - minX0) / 2f; val hh = (maxY0 - minY0) / 2f
            val half = amount / 2f
            val isHorizEdge = abs(lny) > abs(lnx)  // 顶/底边：法向沿局部 y，改 hh
            // 不钳制半尺寸：允许拖过对向边（负半尺寸=沿该轴翻转），
            // 与未旋转时直接移角点的"直接越过"行为一致
            val newHw = if (isHorizEdge) hw else hw + half
            val newHh = if (isHorizEdge) hh + half else hh
            val newCx = cx + wnx * half
            val newCy = cy + wny * half
            return copy(corners = listOf(
                Point2D(newCx - newHw, newCy - newHh),
                Point2D(newCx + newHw, newCy - newHh),
                Point2D(newCx + newHw, newCy + newHh),
                Point2D(newCx - newHw, newCy + newHh)
            ))
        }
        override val typeName: String get() = "矩形"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(corners = corners.map { Point2D(it.x + dx, it.y + dy) })
        override fun deepCopy(): DrawingPrimitive = copy()
        // 镜像 = 镜面反射：位置翻转的同时角度取反（θ→-θ），否则已旋转矩形只移位置、朝向不变
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            copy(
                corners = corners.map { if (flipY) Point2D(it.x, cy * 2 - it.y) else Point2D(cx * 2 - it.x, it.y) },
                rotation = -rotation
            )
        override fun dxfEntityCount(): Int = 4
        override fun dxfHandleCount(): Int = 4
    }

    /** 圆形（两点直径模式，支持椭圆） */
    data class CirclePrimitive(
        val centerX: Float, val centerY: Float,
        /** 直径终点X（两点画圆的第二个点） */
        val endX: Float, val endY: Float,
        val rotation: Float = 0f,
        /** 独立半径字段（避免旋转后从 endX/endY 推算的半径出错） */
        val rx: Float = 0f,
        val ry: Float = 0f,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        /** 横轴半径 — 优先用 rx，兼容旧文件回退到 endX/endY（取绝对值：dragEdge 允许拉过对侧变负） */
        val radiusX: Float get() = if (rx != 0f) abs(rx) else abs(endX - centerX)
        /** 纵轴半径 — 优先用 ry，兼容旧文件回退到 endX/endY（取绝对值，同上） */
        val radiusY: Float get() = if (ry != 0f) abs(ry) else abs(endY - centerY)
        /** 带符号半径（保留负号）：拖拽累积/过心穿越/手柄跟随用；渲染与包围盒仍用 abs 版 radiusX/radiusY */
        val rawRadiusX: Float get() = if (rx != 0f) rx else (endX - centerX)
        val rawRadiusY: Float get() = if (ry != 0f) ry else (endY - centerY)

        /** 中间手柄拖拽：沿手柄法向拉伸，对向顶点固定不动。
         *  [amount] 世界坐标位移（沿旋转后法向，正=向外）。index: PFO [top,bottom,left,right]。
         *  [frameRotation] 自身 rotation（pending 模式的外部旋转 edit.rotation 勿传入，
         *  它与矩形同理：外部旋转由渲染管线施加，存储层只需局部系移动）。
         *  半径允许变负（椭圆关于中心对称，负半径=同一椭圆，等价于拉过对侧）。 */
        fun dragEdge(index: Int, amount: Float, frameRotation: Float = rotation): CirclePrimitive {
            val i = index.coerceIn(0, 3)
            // 局部外法向
            val lnx = when (i) { 2 -> -1f; 3 -> 1f; else -> 0f }
            val lny = when (i) { 0 -> -1f; 1 -> 1f; else -> 0f }
            // 边外移 amount ⇒ 半径 +amount/2，中心沿法向移 amount/2（对向顶点固定）
            val half = amount / 2f
            val cosP = cos(frameRotation); val sinP = sin(frameRotation)
            val wnx = lnx * cosP - lny * sinP
            val wny = lnx * sinP + lny * cosP
            val newCx = centerX + wnx * half
            val newCy = centerY + wny * half
            // 用带符号半径累积：拉过对侧后负号跨帧保留（对向顶点严格固定、视觉半径从对侧连续增长）
            val newRx = if (i >= 2) rawRadiusX + half else rawRadiusX
            val newRy = if (i <= 1) rawRadiusY + half else rawRadiusY
            // endX/endY 兼容字段与 applyTransform 同约定
            val cosR = cos(rotation); val sinR = sin(rotation)
            return copy(
                centerX = newCx, centerY = newCy, rx = newRx, ry = newRy,
                endX = newCx + newRx * cosR - newRy * sinR,
                endY = newCy + newRx * sinR + newRy * cosR
            )
        }

        override val intrinsicRotation: Float get() = rotation
        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            val rxR = radiusX; val ryR = radiusY
            val cosR = cos(rotation); val sinR = sin(rotation)
            val hw = sqrt(rxR * rxR * cosR * cosR + ryR * ryR * sinR * sinR).toFloat()
            val hh = sqrt(rxR * rxR * sinR * sinR + ryR * ryR * cosR * cosR).toFloat()
            return floatArrayOf(centerX - hw, centerY - hh, centerX + hw, centerY + hh)
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            fun segmentHitsRect(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
                if (ax >= fence.minX && ax <= fence.maxX && ay >= fence.minY && ay <= fence.maxY) return true
                if (bx >= fence.minX && bx <= fence.maxX && by >= fence.minY && by <= fence.maxY) return true
                val minX = minOf(ax, bx); val maxX = maxOf(ax, bx)
                val minY = minOf(ay, by); val maxY = maxOf(ay, by)
                if (maxX < fence.minX || minX > fence.maxX || maxY < fence.minY || minY > fence.maxY) return false
                fun ccw(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Int {
                    val cross = (qx - px) * (ry - py) - (qy - py) * (rx - px)
                    return if (cross > 0) 1 else if (cross < 0) -1 else 0
                }
                fun segSeg(p1x: Float, p1y: Float, p2x: Float, p2y: Float,
                           q1x: Float, q1y: Float, q2x: Float, q2y: Float): Boolean {
                    val o1 = ccw(p1x, p1y, p2x, p2y, q1x, q1y)
                    val o2 = ccw(p1x, p1y, p2x, p2y, q2x, q2y)
                    val o3 = ccw(q1x, q1y, q2x, q2y, p1x, p1y)
                    val o4 = ccw(q1x, q1y, q2x, q2y, p2x, p2y)
                    return o1 != o2 && o3 != o4
                }
                val l = fence.minX; val r = fence.maxX; val t = fence.minY; val b = fence.maxY
                return segSeg(ax, ay, bx, by, l, t, l, b) ||
                       segSeg(ax, ay, bx, by, r, t, r, b) ||
                       segSeg(ax, ay, bx, by, l, t, r, t) ||
                       segSeg(ax, ay, bx, by, l, b, r, b)
            }
            val rx = radiusX; val ry = radiusY
            val cosR = cos(rotation); val sinR = sin(rotation)
            val segs = 16
            var prevX = centerX + rx * cosR
            var prevY = centerY + rx * sinR
            for (i in 1..segs) {
                val a = (i.toFloat() / segs) * 2f * kotlin.math.PI.toFloat()
                val lx = rx * cos(a.toDouble()).toFloat()
                val ly = ry * sin(a.toDouble()).toFloat()
                val cx = centerX + lx * cosR - ly * sinR
                val cy = centerY + lx * sinR + ly * cosR
                if (segmentHitsRect(prevX, prevY, cx, cy)) return true
                prevX = cx; prevY = cy
            }
            return false
        }

        override fun distanceTo(point: Point2D): Float {
            val rx = radiusX; val ry = radiusY
            if (abs(rotation) < 0.001f && abs(rx - ry) < 0.001f) {
                val dc = sqrt(Point2D.distSquared(point, Point2D(centerX, centerY)))
                return abs(dc - rx)
            } else {
                val cosR = cos(-rotation); val sinR = sin(-rotation)
                val dx = point.x - centerX; val dy = point.y - centerY
                val lx = dx * cosR - dy * sinR; val ly = dx * sinR + dy * cosR
                val angle = atan2(ly * rx, lx * ry)
                val ex = rx * cos(angle); val ey = ry * sin(angle)
                return sqrt(Point2D.distSquared(Point2D(lx, ly), Point2D(ex, ey)))
            }
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                var x = (wx - cx0) * sx; var y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            if (dx == 0f && dy == 0f && pe.rotation == 0f && sx == 1f && sy == 1f) return this
            // Rotate the center around the bounds center (position change for multi-select)
            val c = transform(centerX, centerY)
            // Preserve the radii independently of endX/endY — rotation is stored in `rotation`.
            val oldRx = if (rx != 0f) rx else abs(endX - centerX)
            val oldRy = if (ry != 0f) ry else abs(endY - centerY)
            val newRx = oldRx * sx
            val newRy = oldRy * sy
            val newRotation = (rotation + pe.rotation) % (2f * kotlin.math.PI.toFloat())
            // Recompute endX/endY from center + radii at new rotation angle (for file compat)
            val cosNR = cos(newRotation.toDouble()).toFloat(); val sinNR = sin(newRotation.toDouble()).toFloat()
            return copy(
                centerX = c.x, centerY = c.y,
                rx = newRx, ry = newRy,
                endX = c.x + newRx * cosNR - newRy * sinNR,
                endY = c.y + newRx * sinNR + newRy * cosNR,
                rotation = newRotation
            )
        }
        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)



        override val typeName: String get() = "圆形"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(centerX = centerX + dx, centerY = centerY + dy, endX = endX + dx, endY = endY + dy)
        override fun deepCopy(): DrawingPrimitive = copy()
        // 与矩形同理：椭圆镜像时角度取反（正圆无影响）
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            if (flipY) copy(centerY = cy * 2 - centerY, endY = cy * 2 - endY, rotation = -rotation)
            else copy(centerX = cx * 2 - centerX, centerY = centerY, endX = cx * 2 - endX, endY = endY, rotation = -rotation)
        override fun dxfEntityCount(): Int = if (lineStyle.type == LineType.LIGHTNING) {
            val r = maxOf(radiusX, radiusY).toDouble()
            val n = maxOf(4, ((2.0 * kotlin.math.PI * r) / 120.0).toInt())
            1 + 2 * n
        } else 1
        override fun dxfHandleCount(): Int = dxfEntityCount()
    }

    /**
     * 圆弧图元（正圆弧 / 椭圆弧统一；参数口径见 [ArcMath]）。
     *
     *     P(θ) = C + R(rotation) · (rx·cosθ, ry·sinθ)
     *
     * θ 从 [startAngle] 按 [sweepAngle] 符号方向扫到 startAngle + sweepAngle。
     * 屏幕 y 向下：θ 增大视觉顺时针、正 sweep 屏幕顺时针。正圆弧（rx≈ry）
     * 规范 [rotation]=0 并把方位并入 [startAngle]；不变量 `0 < |sweepAngle| < 2π - eps`
     * （整圆/整椭圆继续用 [CirclePrimitive]）。所有几何计算委托 [ArcMath]，不在字段缓存 Path。
     */
    data class ArcPrimitive(
        val centerX: Float, val centerY: Float,
        /** 半轴长（必须 > 0；rx≈ry 即正圆弧） */
        val rx: Float, val ry: Float,
        /** 椭圆轴旋转（弧度，屏幕顺时针为正）；正圆弧规范为 0 */
        val rotation: Float = 0f,
        /** 起始参数角（弧度，局部系，规范归一 [0,2π)） */
        val startAngle: Float = 0f,
        /** 有符号扫角（弧度）；正=θ 增大=屏幕顺时针；不取模 */
        val sweepAngle: Float = 0f,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        val radiusX: Float get() = abs(rx)
        val radiusY: Float get() = abs(ry)

        fun toArcSpec(): ArcSpec =
            ArcSpec(centerX, centerY, rx, ry, rotation, startAngle, sweepAngle)

        override val intrinsicRotation: Float get() = rotation
        override val typeName: String get() = "圆弧"

        override fun computeBounds(measurePaint: Paint?): FloatArray? =
            ArcMath.bounds(toArcSpec())

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            val spec = toArcSpec()
            if (!ArcMath.isRenderable(spec)) return false
            fun segmentHitsRect(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
                if (ax >= fence.minX && ax <= fence.maxX && ay >= fence.minY && ay <= fence.maxY) return true
                if (bx >= fence.minX && bx <= fence.maxX && by >= fence.minY && by <= fence.maxY) return true
                val minX = minOf(ax, bx); val maxX = maxOf(ax, bx)
                val minY = minOf(ay, by); val maxY = maxOf(ay, by)
                if (maxX < fence.minX || minX > fence.maxX || maxY < fence.minY || minY > fence.maxY) return false
                fun ccw(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Int {
                    val cross = (qx - px) * (ry - py) - (qy - py) * (rx - px)
                    return if (cross > 0) 1 else if (cross < 0) -1 else 0
                }
                fun segSeg(p1x: Float, p1y: Float, p2x: Float, p2y: Float,
                           q1x: Float, q1y: Float, q2x: Float, q2y: Float): Boolean {
                    val o1 = ccw(p1x, p1y, p2x, p2y, q1x, q1y)
                    val o2 = ccw(p1x, p1y, p2x, p2y, q2x, q2y)
                    val o3 = ccw(q1x, q1y, q2x, q2y, p1x, p1y)
                    val o4 = ccw(q1x, q1y, q2x, q2y, p2x, p2y)
                    return o1 != o2 && o3 != o4
                }
                val l = fence.minX; val r = fence.maxX; val t = fence.minY; val b = fence.maxY
                return segSeg(ax, ay, bx, by, l, t, l, b) ||
                       segSeg(ax, ay, bx, by, r, t, r, b) ||
                       segSeg(ax, ay, bx, by, l, t, r, t) ||
                       segSeg(ax, ay, bx, by, l, b, r, b)
            }
            val pts = ArcMath.fencePolyline(spec)
            if (pts.isEmpty()) return false
            if (pts.any { it.x >= fence.minX && it.x <= fence.maxX && it.y >= fence.minY && it.y <= fence.maxY }) {
                return true
            }
            for (i in 0 until pts.size - 1) {
                if (segmentHitsRect(pts[i].x, pts[i].y, pts[i + 1].x, pts[i + 1].y)) return true
            }
            return false
        }

        override fun distanceTo(point: Point2D): Float =
            ArcMath.distanceTo(toArcSpec(), point)

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val out = ArcMath.applyPendingTransform(toArcSpec(), pe) ?: return this
            return copy(
                centerX = out.centerX, centerY = out.centerY,
                rx = out.rx, ry = out.ry,
                rotation = out.rotation,
                startAngle = out.startAngle,
                sweepAngle = out.sweepAngle
            )
        }

        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive =
            copy(centerX = centerX + dx, centerY = centerY + dy)

        override fun deepCopy(): DrawingPrimitive = copy()

        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive {
            val out = ArcMath.mirror(toArcSpec(), cx, cy, flipY) ?: return copy()
            return copy(
                centerX = out.centerX, centerY = out.centerY,
                rx = out.rx, ry = out.ry,
                rotation = out.rotation,
                startAngle = out.startAngle,
                sweepAngle = out.sweepAngle
            )
        }

        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)

        /** 首版弧 LIGHTNING 在 DXF 退化为实线弧（单实体），与 Python 导出实际一致 */
        override fun dxfEntityCount(): Int = 1
        override fun dxfHandleCount(): Int = 1
    }

    /**
     * 多段线（CAD LWPOLYLINE 语义）：顶点点列 + 每顶点出段 bulge + 显式闭合。
     *
     * 不变量（规范形态由 [PolylineMath.normalize] 保证）：
     *  - `vertices.size >= 2`；闭合不含重复首尾点，闭合 <3 点降为开放；
     *  - `bulges.size == vertices.size`，`bulges[i]` 描述段 `i → (i+1)%n`；
     *    空列表等价全直线，开放路径末位恒 0；`|b| < 1e-4` 视为直线，读取时钳到 ±399；
     *  - 不可变契约：全 val、只读 List，禁止缓存 Path/采样等可变字段，编辑一律 copy()。
     */
    data class PolylinePrimitive(
        val vertices: List<Point2D>,
        val bulges: List<Float> = emptyList(),
        val isClosed: Boolean = false,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        /** 容错读取：越界/非有限返回 0；开放路径最后一位无出段，调用方按 [segmentCount] 遍历自然忽略。 */
        fun bulgeAt(i: Int): Float = PolylineMath.bulgeAt(bulges, i)

        val segmentCount: Int get() = PolylineMath.segmentCount(this)

        override val typeName: String get() = "多段线"
        override val intrinsicRotation: Float get() = 0f

        override fun computeBounds(measurePaint: Paint?): FloatArray? =
            PolylineMath.bounds(this)?.let { b ->
                val pad = if (strokeWidth.isFinite()) strokeWidth else 0f
                floatArrayOf(b[0] - pad, b[1] - pad, b[2] + pad, b[3] + pad)
            }

        override fun fenceHitsGeometry(fence: Bounds): Boolean = PolylineMath.fenceHits(this, fence)

        override fun distanceTo(point: Point2D): Float = PolylineMath.distanceTo(this, point)

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX
            val dy = pe.offsetY
            val sx = pe.scaleX
            val sy = pe.scaleY
            val rot = pe.rotation
            val px = pe.pivotX
            val py = pe.pivotY
            if (!dx.isFinite() || !dy.isFinite() || !sx.isFinite() || !sy.isFinite() ||
                !rot.isFinite() || !px.isFinite() || !py.isFinite()
            ) return this
            if (dx == 0f && dy == 0f && rot == 0f && sx == 1f && sy == 1f) return this
            val cosR = cos(rot.toDouble()).toFloat()
            val sinR = sin(rot.toDouble()).toFloat()
            val a = sx * cosR
            val b = -sy * sinR
            val c = sx * sinR
            val d = sy * cosR
            if (!a.isFinite() || !b.isFinite() || !c.isFinite() || !d.isFinite()) return this
            val det = a * d - b * c
            if (!det.isFinite() || abs(det) < 1e-12f) return this
            val tx = px + dx - (a * px + b * py)
            val ty = py + dy - (c * px + d * py)
            if (!tx.isFinite() || !ty.isFinite()) return this
            return PolylineMath.mapAffine(this, a, b, c, d, tx, ty)
        }

        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive =
            PolylineMath.shift(this, dx, dy)

        override fun deepCopy(): DrawingPrimitive = copy()

        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            PolylineMath.mirror(this, cx, cy, flipY)

        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)

        /** 单个 LWPOLYLINE；LIGHTNING 首版降级实线同 Arc 先例，仍记 1。 */
        override fun dxfEntityCount(): Int = 1
        override fun dxfHandleCount(): Int = 1
    }

    /** 直线 */
    data class LinePrimitive(
        val startX: Float, val startY: Float,
        val endX: Float, val endY: Float,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        override val intrinsicRotation: Float get() = atan2(endY - startY, endX - startX)

        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            val xs = listOf(startX, endX); val ys = listOf(startY, endY)
            val pad = strokeWidth / 2f + 10f
            return floatArrayOf(xs.min() - pad, ys.min() - pad, xs.max() + pad, ys.max() + pad)
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            fun segmentHitsRect(ax: Float, ay: Float, bx: Float, by: Float): Boolean {
                if (ax >= fence.minX && ax <= fence.maxX && ay >= fence.minY && ay <= fence.maxY) return true
                if (bx >= fence.minX && bx <= fence.maxX && by >= fence.minY && by <= fence.maxY) return true
                val minX = minOf(ax, bx); val maxX = maxOf(ax, bx)
                val minY = minOf(ay, by); val maxY = maxOf(ay, by)
                if (maxX < fence.minX || minX > fence.maxX || maxY < fence.minY || minY > fence.maxY) return false
                fun ccw(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float): Int {
                    val cross = (qx - px) * (ry - py) - (qy - py) * (rx - px)
                    return if (cross > 0) 1 else if (cross < 0) -1 else 0
                }
                fun segSeg(p1x: Float, p1y: Float, p2x: Float, p2y: Float,
                           q1x: Float, q1y: Float, q2x: Float, q2y: Float): Boolean {
                    val o1 = ccw(p1x, p1y, p2x, p2y, q1x, q1y)
                    val o2 = ccw(p1x, p1y, p2x, p2y, q2x, q2y)
                    val o3 = ccw(q1x, q1y, q2x, q2y, p1x, p1y)
                    val o4 = ccw(q1x, q1y, q2x, q2y, p2x, p2y)
                    return o1 != o2 && o3 != o4
                }
                val l = fence.minX; val r = fence.maxX; val t = fence.minY; val b = fence.maxY
                return segSeg(ax, ay, bx, by, l, t, l, b) ||
                       segSeg(ax, ay, bx, by, r, t, r, b) ||
                       segSeg(ax, ay, bx, by, l, t, r, t) ||
                       segSeg(ax, ay, bx, by, l, b, r, b)
            }
            return segmentHitsRect(startX, startY, endX, endY)
        }

        override fun distanceTo(point: Point2D): Float {
            return distToSegment(point, Point2D(startX, startY), Point2D(endX, endY))
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                val x = (wx - cx0) * sx; val y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            if (dx == 0f && dy == 0f && pe.rotation == 0f && sx == 1f && sy == 1f) return this
            val s = transform(startX, startY); val e = transform(endX, endY)
            val avgScale = sqrt(abs(sx * sy))
            return copy(startX = s.x, startY = s.y, endX = e.x, endY = e.y,
                strokeWidth = strokeWidth * avgScale)
        }

        override val typeName: String get() = "直线"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(startX = startX + dx, startY = startY + dy, endX = endX + dx, endY = endY + dy)
        override fun deepCopy(): DrawingPrimitive = copy()
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            if (flipY) copy(startY = cy * 2 - startY, endY = cy * 2 - endY)
            else copy(startX = cx * 2 - startX, endX = cx * 2 - endX, startY = startY, endY = endY)
        override fun dxfEntityCount(): Int { if (lineStyle.type == LineType.LIGHTNING) { val ddx = (endX - startX).toDouble(); val ddy = (endY - startY).toDouble(); val len = sqrt(ddx * ddx + ddy * ddy); val nn = maxOf(2, (len / 120.0).toInt()); return 1 + 2 * nn }; return 1 }
        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)


        override fun dxfHandleCount(): Int = dxfEntityCount()
    }

    /** 标注数字 */
    data class NumberLabelPrimitive(
        val value: Int,
        val x: Float, val y: Float,
        val rotation: Float = 0f,
        val fontSize: Float = 30f,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        val horizontalOnly: Boolean = false,
        val circled: Boolean = false,
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineScaleFactor = lineScaleFactor) {

        override val intrinsicRotation: Float get() = rotation

        /** 外圈半径（与渲染一致）：包住文本再留约 15% 余量 */
        fun circleRadius(measurePaint: Paint): Float {
            measurePaint.textSize = fontSize * 1.3f
            val tw = measurePaint.measureText(value.toString())
            return maxOf(tw / 2f, fontSize * 0.65f) * 1.15f
        }

        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            val mp = measurePaint ?: return null
            mp.textSize = fontSize * 1.3f
            val textWidth = mp.measureText(value.toString())
            val fm = mp.fontMetrics
            var hw = textWidth / 2f
            var hh = (fm.descent - fm.ascent) / 2f
            if (circled) {
                val r = circleRadius(mp)
                hw = maxOf(hw, r); hh = maxOf(hh, r)
            }
            if (abs(rotation) < 0.01f) {
                return floatArrayOf(x - hw, y - hh, x + hw, y + hh)
            } else {
                return rotAABB(x, y, hw, hh, rotation)
            }
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            if (circled) {
                // 包围盒到外圈圆心的距离不超过半径即命中
                val numChars0 = value.toString().length.coerceAtLeast(1)
                val r = maxOf(fontSize * 0.3f * numChars0, fontSize * 0.65f) * 1.15f
                val nx = x.coerceIn(fence.minX, fence.maxX)
                val ny = y.coerceIn(fence.minY, fence.maxY)
                if ((nx - x) * (nx - x) + (ny - y) * (ny - y) <= r * r) return true
            }
            if (x >= fence.minX && x <= fence.maxX && y >= fence.minY && y <= fence.maxY) return true
            if (abs(rotation) < 0.001f) return false
            val numChars = value.toString().length.coerceAtLeast(1)
            val hw = fontSize * 0.3f * numChars; val hh = fontSize * 0.4f
            val cosR = cos(rotation); val sinR = sin(rotation)
            val corners = listOf(
                x + (-hw) * cosR - (-hh) * sinR to y + (-hw) * sinR + (-hh) * cosR,
                x + (+hw) * cosR - (-hh) * sinR to y + (+hw) * sinR + (-hh) * cosR,
                x + (+hw) * cosR - (+hh) * sinR to y + (+hw) * sinR + (+hh) * cosR,
                x + (-hw) * cosR - (+hh) * sinR to y + (-hw) * sinR + (+hh) * cosR,
            )
            return corners.any { (cx, cy) ->
                cx >= fence.minX && cx <= fence.maxX && cy >= fence.minY && cy <= fence.maxY
            }
        }

        override fun distanceTo(point: Point2D): Float {
            val mp = Paint().apply { typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true; textAlign = Paint.Align.CENTER }
            mp.textSize = fontSize * 1.3f
            val hw = mp.measureText(value.toString()) / 2f
            val cosR = cos(rotation); val sinR = sin(rotation)
            val dText = distToSegment(point,
                Point2D(x - hw * cosR, y - hw * sinR),
                Point2D(x + hw * cosR, y + hw * sinR))
            if (!circled) return dText
            val dx = point.x - x; val dy = point.y - y
            val dCircle = abs(sqrt(dx * dx + dy * dy) - circleRadius(mp))
            return minOf(dText, dCircle)
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                var x = (wx - cx0) * sx; var y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            val t = transform(x, y)
            val newRotation = (rotation + pe.rotation) % (2f * kotlin.math.PI.toFloat())
            val avgScale = sqrt(abs(sx * sy))
            val newFontSize = (fontSize * avgScale).coerceIn(1f, FONT_WORLD_MAX_ABS)
            return copy(x = t.x, y = t.y, rotation = newRotation, fontSize = newFontSize)
        }
        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)



        override val typeName: String get() = "数字"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(x = x + dx, y = y + dy)
        override fun deepCopy(): DrawingPrimitive = copy()
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            if (flipY) copy(y = cy * 2 - y) else copy(x = cx * 2 - x, y = y)
        override fun dxfEntityCount(): Int = 1
        override fun dxfHandleCount(): Int = 1
    }

    /** 文本标注 */
    data class TextPrimitive(
        val text: String,
        val x: Float, val y: Float,
        val rotation: Float = 0f,
        val fontSize: Float = 40f,
        override val color: Color,
        override val strokeWidth: Float = 2f,
        override val layerId: Int = 1,
        val horizontalOnly: Boolean = false,
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineScaleFactor = lineScaleFactor) {

        override val intrinsicRotation: Float get() = rotation
        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            val mp = measurePaint ?: return null
            mp.textSize = fontSize * 1.3f
            val textWidth = mp.measureText(text)
            val fm = mp.fontMetrics
            val hw = textWidth / 2f
            val hh = (fm.descent - fm.ascent) / 2f
            if (abs(rotation) < 0.01f) {
                return floatArrayOf(x - hw, y - hh, x + hw, y + hh)
            } else {
                return rotAABB(x, y, hw, hh, rotation)
            }
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            if (x >= fence.minX && x <= fence.maxX && y >= fence.minY && y <= fence.maxY) return true
            // 未旋转：文字的 computeBounds 即紧贴文字的矩形，调用方（交叉模式）已判定
            // AABB 相交 —— 沾到文字即选中；不能只看锚点，否则擦着文字却选不中
            if (abs(rotation) < 0.001f) return true
            val numChars = text.length.coerceAtLeast(1)
            val hw = fontSize * 0.35f * numChars; val hh = fontSize * 0.5f
            val cosR = cos(rotation); val sinR = sin(rotation)
            val corners = listOf(
                x + (-hw) * cosR - (-hh) * sinR to y + (-hw) * sinR + (-hh) * cosR,
                x + (+hw) * cosR - (-hh) * sinR to y + (+hw) * sinR + (-hh) * cosR,
                x + (+hw) * cosR - (+hh) * sinR to y + (+hw) * sinR + (+hh) * cosR,
                x + (-hw) * cosR - (+hh) * sinR to y + (-hw) * sinR + (+hh) * cosR,
            )
            return corners.any { (cx, cy) ->
                cx >= fence.minX && cx <= fence.maxX && cy >= fence.minY && cy <= fence.maxY
            }
        }

        override fun distanceTo(point: Point2D): Float {
            val mp = Paint().apply { typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true; textAlign = Paint.Align.CENTER }
            mp.textSize = fontSize * 1.3f
            val hw = mp.measureText(text) / 2f
            val cosR = cos(rotation); val sinR = sin(rotation)
            return distToSegment(point,
                Point2D(x - hw * cosR, y - hw * sinR),
                Point2D(x + hw * cosR, y + hw * sinR))
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                var x = (wx - cx0) * sx; var y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            val t = transform(x, y)
            val newRotation = (rotation + pe.rotation) % (2f * kotlin.math.PI.toFloat())
            val avgScale = sqrt(abs(sx * sy))
            val newFontSize = (fontSize * avgScale).coerceIn(1f, FONT_WORLD_MAX_ABS)
            return copy(x = t.x, y = t.y, rotation = newRotation, fontSize = newFontSize)
        }
        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)



        override val typeName: String get() = "文字"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(x = x + dx, y = y + dy)
        override fun deepCopy(): DrawingPrimitive = copy()
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            if (flipY) copy(y = cy * 2 - y) else copy(x = cx * 2 - x, y = y)
        override fun dxfEntityCount(): Int = 1
        override fun dxfHandleCount(): Int = 1
    }

    /** 区间数字标注 首→尾 */
    data class RangeLabelPrimitive(
        val startValue: Int,
        val endValue: Int,
        val x: Float, val y: Float,
        val rotation: Float = 0f,
        val fontSize: Float = 30f,
        val arrowSpan: Float = 1f,
        val reversed: Boolean = false,
        /** 两端数字朝向：false = 朝下（正向），true = 朝左（数字下方朝屏幕左边，绘制角 +90°） */
        val numbersFaceLeft: Boolean = false,
        override val color: Color,
        override val strokeWidth: Float = 2f,
        override val layerId: Int = 1,
        val horizontalOnly: Boolean = true,
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineScaleFactor = lineScaleFactor) {

        override val intrinsicRotation: Float get() = rotation
        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            val mp = measurePaint ?: return null
            val arrowLen = maxOf(80f * arrowSpan, 20f)
            mp.textSize = fontSize
            val w1 = mp.measureText(startValue.toString())
            val w2 = mp.measureText(endValue.toString())
            val fm = mp.fontMetrics
            val textHh = (fm.descent - fm.ascent) / 2f
            // 两端数字锚点距中心 d = 箭头半长 + 字号；朝左（数字转 90°）时沿轴/垂直方向占用互换
            val d = arrowLen / 2f + fontSize * 1.0f
            val halfSpan: Float
            val halfH: Float
            if (numbersFaceLeft) {
                halfSpan = d + textHh
                halfH = maxOf(w1, w2) / 2f
            } else {
                halfSpan = d + maxOf(w1, w2) / 2f
                halfH = textHh
            }
            if (abs(rotation) < 0.01f) {
                return floatArrayOf(x - halfSpan, y - halfH, x + halfSpan, y + halfH)
            } else {
                return rotAABB(x, y, halfSpan, halfH, rotation)
            }
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            return x >= fence.minX && x <= fence.maxX && y >= fence.minY && y <= fence.maxY
        }

        override fun distanceTo(point: Point2D): Float {
            val arrowLen = maxOf(80f * arrowSpan, 20f)
            val reach = arrowLen / 2f + fontSize
            val cosR = cos(rotation); val sinR = sin(rotation)
            val hx = reach * cosR; val hy = reach * sinR
            return distToSegment(point, Point2D(x - hx, y - hy), Point2D(x + hx, y + hy))
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                var x = (wx - cx0) * sx; var y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            val t = transform(x, y)
            val newRotation = (rotation + pe.rotation) % (2f * kotlin.math.PI.toFloat())
            val avgScale = sqrt(abs(sx * sy))
            val isUniform = abs(sx - sy) < 0.01f
            val newFontSize = if (isUniform) (fontSize * avgScale).coerceIn(1f, FONT_WORLD_MAX_ABS) else fontSize
            val newArrowSpan = ((arrowSpan / fontSize) * newFontSize).coerceAtLeast(0.2f)
            return copy(x = t.x, y = t.y, rotation = newRotation, fontSize = newFontSize, arrowSpan = newArrowSpan)
        }
        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)



        override val typeName: String get() = "区间"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(x = x + dx, y = y + dy)
        override fun deepCopy(): DrawingPrimitive = copy()
        // 区间数字镜像：位置翻转 + 箭头朝向翻转（reversed 取反）；文字/数字只镜像位置
        // 横屏模式（绕水平轴翻转 y）不改变左右朝向，reversed 保持不变
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            if (flipY) copy(y = cy * 2 - y) else copy(x = cx * 2 - x, y = y, reversed = !reversed)
        override fun dxfEntityCount(): Int = 5
        override fun dxfHandleCount(): Int = 5
    }

    /** 图块引用 */
    data class BlockRefPrimitive(
        val blockDefId: String,
        val x: Float, val y: Float,
        val scale: Float = 1f,
        val rotation: Float = 0f,
        override val color: Color,
        override val strokeWidth: Float,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        val snapPointIndex: Int = -1,
        override val lineScaleFactor: Float = 1f,
        // 镜像翻转：flipX=绕竖直轴镜像（内容水平翻转），flipY=绕水平轴镜像（内容垂直翻转）。
        // 应用顺序在最内层——渲染 = anchor ∘ R(rotation) ∘ S(scale) ∘ F(flip) ∘ T(-形心)，
        // 包围盒/DXF 同公式（blockMapPoint），只翻内容不动锚点语义（形心仍落锚点）。
        val flipX: Boolean = false,
        val flipY: Boolean = false
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        override val intrinsicRotation: Float get() = rotation
        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            val h = 50f * scale
            return floatArrayOf(x - h, y - h, x + h, y + h)
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            return x >= fence.minX && x <= fence.maxX && y >= fence.minY && y <= fence.maxY
        }

        override fun distanceTo(point: Point2D): Float {
            return sqrt(Point2D.distSquared(point, Point2D(x, y)))
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                var x = (wx - cx0) * sx; var y = (wy - cy0) * sy
                val rx = x * cosR - y * sinR + cx0 + dx; val ry = x * sinR + y * cosR + cy0 + dy
                return Point2D(rx, ry)
            }
            val t = transform(x, y)
            val avgScale = sqrt(abs(sx * sy))
            val newRotation = (rotation + pe.rotation) % (2f * kotlin.math.PI.toFloat())
            // 块的 scale 是绝对系数（不像矩形把几何写回角点），绝不能在这里 clamp 固定上限：
            // 旧写法 coerceIn(0.1f, 10f) 会让块永久卡在 10 倍，反复拖拽也累积不上去（矩形无此上限）。
            // 只防数值退化（除零/非有限），上限交给浮点精度与画布 zoom。
            val rawScale = scale * avgScale
            val newScale = if (rawScale.isFinite()) rawScale.coerceIn(1e-4f, 1e6f) else scale
            return copy(x = t.x, y = t.y, rotation = newRotation, scale = newScale)
        }
        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)



        override val typeName: String get() = "图块"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive = copy(x = x + dx, y = y + dy)
        override fun deepCopy(): DrawingPrimitive = copy()
        // 块镜像 = 整体镜像的精确分解（J·R(θ) = R(-θ)·J，J=反射矩阵）：
        // 锚点绕镜像轴翻转 + 旋转取反 + 内容翻转位切换。内容翻转是必须的——
        // 只翻锚点时内容朝向不变，出来的是"平移"不是"镜像"；形心经翻转仍落锚点。
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            if (flipY) copy(y = cy * 2 - y, rotation = -rotation, flipY = !this.flipY)
            else copy(x = cx * 2 - x, rotation = -rotation, flipX = !this.flipX)
        override fun dxfEntityCount(): Int = 0
        override fun dxfHandleCount(): Int = 1
    }

    /**
     * 填充区域：点击空白处由「闭合图形布尔运算」算出的实心色块。
     *
     * 存展开后的轮廓点列（不引用源图形，源图形移动后填充不跟随），
     * [contours] 按奇偶规则解释——第一个通常是外环，后续是孔洞（如 A−B 挖空 B）。
     * 本身是普通图元：可选中、移动、复制、删除、改色、换图层。
     */
    data class FillRegionPrimitive(
        val contours: List<List<Point2D>>,
        override val color: Color,
        override val strokeWidth: Float = 0f,
        override val layerId: Int = 1,
        override val lineStyle: LineStyle = LineStyle(),
        override val lineScaleFactor: Float = 1f
    ) : DrawingPrimitive(color, strokeWidth, layerId, lineStyle, lineScaleFactor) {

        /** 奇偶规则判定点是否落在填充区域内（孔洞自动排除） */
        fun containsPoint(px: Float, py: Float): Boolean {
            var inside = false
            for (ring in contours) {
                if (ring.size < 3) continue
                var j = ring.size - 1
                for (i in ring.indices) {
                    val xi = ring[i].x; val yi = ring[i].y
                    val xj = ring[j].x; val yj = ring[j].y
                    if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) {
                        inside = !inside
                    }
                    j = i
                }
            }
            return inside
        }

        override fun computeBounds(measurePaint: Paint?): FloatArray? {
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var any = false
            for (ring in contours) for (pt in ring) {
                any = true
                if (pt.x < minX) minX = pt.x; if (pt.y < minY) minY = pt.y
                if (pt.x > maxX) maxX = pt.x; if (pt.y > maxY) maxY = pt.y
            }
            return if (any) floatArrayOf(minX, minY, maxX, maxY) else null
        }

        override fun fenceHitsGeometry(fence: Bounds): Boolean {
            // 任一环的边与选框相交，或选框落在区域内，或区域完全包住选框
            for (ring in contours) {
                if (ring.isEmpty()) continue
                for (i in ring.indices) {
                    val a = ring[i]; val b = ring[(i + 1) % ring.size]
                    if (a.x >= fence.minX && a.x <= fence.maxX && a.y >= fence.minY && a.y <= fence.maxY) return true
                    val minX = minOf(a.x, b.x); val maxX = maxOf(a.x, b.x)
                    val minY = minOf(a.y, b.y); val maxY = maxOf(a.y, b.y)
                    if (maxX >= fence.minX && minX <= fence.maxX && maxY >= fence.minY && minY <= fence.maxY) return true
                }
            }
            return containsPoint(fence.minX, fence.minY)
        }

        override fun distanceTo(point: Point2D): Float {
            // 区域内=0（点内部能直接选中），否则到轮廓边的最小距离
            if (containsPoint(point.x, point.y)) return 0f
            var best = Float.MAX_VALUE
            for (ring in contours) {
                if (ring.size < 2) continue
                for (i in ring.indices) {
                    val a = ring[i]; val b = ring[(i + 1) % ring.size]
                    val d = distToSegment(point, a, b)
                    if (d < best) best = d
                }
            }
            return best
        }

        override fun applyTransform(pe: PendingEdit): DrawingPrimitive {
            val dx = pe.offsetX; val dy = pe.offsetY
            val sx = pe.scaleX; val sy = pe.scaleY
            val cosR = cos(pe.rotation.toDouble()).toFloat(); val sinR = sin(pe.rotation.toDouble()).toFloat()
            val bounds = pe.bounds
            val cx0 = bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f
            val cy0 = bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
            fun transform(wx: Float, wy: Float): Point2D {
                val x = (wx - cx0) * sx; val y = (wy - cy0) * sy
                return Point2D(x * cosR - y * sinR + cx0 + dx, x * sinR + y * cosR + cy0 + dy)
            }
            if (dx == 0f && dy == 0f && pe.rotation == 0f && sx == 1f && sy == 1f) return this
            return copy(contours = contours.map { ring -> ring.map { transform(it.x, it.y) } })
        }

        override fun withColor(color: Color): DrawingPrimitive = copy(color = color)
        override fun withLayerId(id: Int): DrawingPrimitive = copy(layerId = id)
        override fun withLineScaleFactor(factor: Float): DrawingPrimitive = copy(lineScaleFactor = factor)

        override val typeName: String get() = "填充"
        override fun shiftPrimitive(dx: Float, dy: Float): DrawingPrimitive =
            copy(contours = contours.map { ring -> ring.map { Point2D(it.x + dx, it.y + dy) } })
        override fun deepCopy(): DrawingPrimitive = copy()
        override fun mirrorPrimitive(cx: Float, cy: Float, flipY: Boolean): DrawingPrimitive =
            copy(contours = contours.map { ring ->
                ring.map { if (flipY) Point2D(it.x, cy * 2 - it.y) else Point2D(cx * 2 - it.x, it.y) }
            })
        /** 一个 HATCH 实体装下全部环 */
        override fun dxfEntityCount(): Int = 1
        override fun dxfHandleCount(): Int = 1
    }
}
