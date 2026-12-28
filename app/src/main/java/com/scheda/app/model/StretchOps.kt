package com.scheda.app.model

import kotlin.math.abs

/** S（拉伸）命令态：WINDOW = 画框选窗口；DRAG = 拖动框内顶点。 */
enum class StretchStage { WINDOW, DRAG }

/**
 * CAD 式 S（STRETCH / 拉伸）纯几何（无 Android 依赖，JVM 单测可验）。
 *
 * 规则（方案一）：
 *  - 框选窗口触碰到的「顶点」跟着拖动走，窗口外的顶点不动；
 *  - 全部顶点都在窗口内 = 等效于整体平移；
 *  - 一个顶点都不在窗口内（例如线段只是穿过窗口、两端在外）→ 不变。
 *
 * 顶点口径（按图元类型）：
 *  - 直线：两个端点（0=start，1=end）
 *  - 手绘路径：每个折线点
 *  - 矩形（未旋转）：四个角点（0=TL 1=TR 2=BR 3=BL）；旋转矩形不支持按顶点拉伸（返回 null）
 *  - 圆 / 椭圆：圆心（在窗口内 = 整圆平移，0）
 *  - 文字 / 数字 / 区间 / 块参照：锚点（0）
 *  - 填充区域：各环轮廓点（按环顺序拍平编号）
 *  - 圆弧：不支持按顶点拉伸（[isStretchable]=false、[vertices]=null、[shift]=null）
 */
object StretchOps {

    /** 框选结果：图元下标 + 被框到的顶点编号集合（编号 = [vertices] 的下标）。 */
    data class Target(val index: Int, val vertices: Set<Int>)

    /** 拉伸高亮几何：被框中的顶点（发光点）+ 两端都被框中的相邻局部边（发光边）。 */
    data class Highlight(
        val vertices: List<Point2D>,
        val edges: List<Pair<Point2D, Point2D>>
    )

    /** 该图元是否支持按顶点拉伸（旋转矩形除外——几何上不能保持矩形）。 */
    fun isStretchable(p: DrawingPrimitive): Boolean = when (p) {
        is DrawingPrimitive.LinePrimitive,
        is DrawingPrimitive.FreehandPath,
        is DrawingPrimitive.PolylinePrimitive,
        is DrawingPrimitive.CirclePrimitive,
        is DrawingPrimitive.TextPrimitive,
        is DrawingPrimitive.NumberLabelPrimitive,
        is DrawingPrimitive.RangeLabelPrimitive,
        is DrawingPrimitive.BlockRefPrimitive,
        is DrawingPrimitive.FillRegionPrimitive -> true
        is DrawingPrimitive.RectanglePrimitive -> abs(p.rotation) < 0.001f
        is DrawingPrimitive.ArcPrimitive -> false
    }

    /** 该图元的可拉伸顶点（世界坐标）；不支持按顶点拉伸的类型返回 null。 */
    fun vertices(p: DrawingPrimitive): List<Point2D>? = when (p) {
        is DrawingPrimitive.LinePrimitive ->
            listOf(Point2D(p.startX, p.startY), Point2D(p.endX, p.endY))
        is DrawingPrimitive.FreehandPath -> p.points
        is DrawingPrimitive.PolylinePrimitive -> p.vertices
        is DrawingPrimitive.RectanglePrimitive -> {
            if (abs(p.rotation) < 0.001f) {
                val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
                listOf(
                    Point2D(xs.min(), ys.min()), Point2D(xs.max(), ys.min()),
                    Point2D(xs.max(), ys.max()), Point2D(xs.min(), ys.max())
                )
            } else null
        }
        is DrawingPrimitive.CirclePrimitive -> listOf(Point2D(p.centerX, p.centerY))
        is DrawingPrimitive.TextPrimitive -> listOf(Point2D(p.x, p.y))
        is DrawingPrimitive.NumberLabelPrimitive -> listOf(Point2D(p.x, p.y))
        is DrawingPrimitive.RangeLabelPrimitive -> listOf(Point2D(p.x, p.y))
        is DrawingPrimitive.BlockRefPrimitive -> listOf(Point2D(p.x, p.y))
        is DrawingPrimitive.FillRegionPrimitive -> p.contours.flatten()
        is DrawingPrimitive.ArcPrimitive -> null
    }

    /** 顶点数（不支持拉伸返回 null）。 */
    fun vertexCount(p: DrawingPrimitive): Int? = vertices(p)?.size

    /**
     * 在窗口 [window] 内收集 [candidates]（通常是当前选中项的索引）的顶点。
     * 顶点落在窗口内（含边界）→ 该顶点参与拉伸。
     */
    fun selectTargets(
        primitives: List<DrawingPrimitive>,
        candidates: Set<Int>,
        window: Bounds
    ): List<Target> {
        val out = ArrayList<Target>()
        for (i in candidates) {
            val p = primitives.getOrNull(i) ?: continue
            val pts = vertices(p) ?: continue
            if (pts.isEmpty()) continue
            val hits = HashSet<Int>()
            for (vi in pts.indices) {
                val q = pts[vi]
                if (q.x >= window.minX && q.x <= window.maxX &&
                    q.y >= window.minY && q.y <= window.maxY) hits += vi
            }
            if (hits.isNotEmpty()) out += Target(i, hits)
        }
        return out
    }

    /**
     * 从当前图元状态派生拉伸高亮几何（只遍历 [targets] 涉及的图元，不扫描全画布）：
     *  - [Highlight.vertices]：被框中的顶点（世界坐标）
     *  - [Highlight.edges]：同一图元上相邻且两端顶点都在框内的局部边
     */
    fun highlight(primitives: List<DrawingPrimitive>, targets: List<Target>): Highlight {
        val outVertices = ArrayList<Point2D>()
        val outEdges = ArrayList<Pair<Point2D, Point2D>>()
        for (t in targets.sortedBy { it.index }) {
            val p = primitives.getOrNull(t.index) ?: continue
            val pts = vertices(p) ?: continue
            val selected = t.vertices.filter { it in pts.indices }.sorted()
            if (selected.isEmpty()) continue
            val selectedSet = selected.toSet()
            for (vi in selected) outVertices += pts[vi]
            fun addEdge(a: Int, b: Int) {
                if (a in selectedSet && b in selectedSet) outEdges += pts[a] to pts[b]
            }
            when (p) {
                is DrawingPrimitive.LinePrimitive -> addEdge(0, 1)
                is DrawingPrimitive.FreehandPath -> {
                    for (i in 0 until pts.size - 1) addEdge(i, i + 1)
                    if (p.isClosed && pts.size > 2) addEdge(pts.size - 1, 0)
                }
                is DrawingPrimitive.PolylinePrimitive -> {
                    for (i in 0 until pts.size - 1) addEdge(i, i + 1)
                    if (p.isClosed && pts.size > 2) addEdge(pts.size - 1, 0)
                }
                is DrawingPrimitive.RectanglePrimitive -> {
                    if (pts.size == 4) {
                        addEdge(0, 1); addEdge(1, 2); addEdge(2, 3); addEdge(3, 0)
                    }
                }
                is DrawingPrimitive.FillRegionPrimitive -> {
                    var base = 0
                    for (ring in p.contours) {
                        for (j in 0 until ring.size - 1) addEdge(base + j, base + j + 1)
                        if (ring.size > 2) addEdge(base + ring.size - 1, base)
                        base += ring.size
                    }
                }
                is DrawingPrimitive.ArcPrimitive -> {}
                else -> {}
            }
        }
        return Highlight(outVertices, outEdges)
    }

    /**
     * 把 [p] 的 [vertices] 号顶点平移 (dx, dy)，其余顶点不动。返回新对象；不支持 / 无命中返回 null。
     * [vertices] 的编号定义与 [vertices] 函数返回的列表下标一致。
     */
    fun shift(p: DrawingPrimitive, vertices: Set<Int>, dx: Float, dy: Float): DrawingPrimitive? {
        if (vertices.isEmpty()) return null
        return when (p) {
            is DrawingPrimitive.LinePrimitive -> {
                var sx = p.startX; var sy = p.startY; var ex = p.endX; var ey = p.endY
                if (0 in vertices) { sx += dx; sy += dy }
                if (1 in vertices) { ex += dx; ey += dy }
                p.copy(startX = sx, startY = sy, endX = ex, endY = ey)
            }
            is DrawingPrimitive.FreehandPath -> {
                if (p.points.isEmpty()) null
                else p.copy(points = p.points.mapIndexed { i, q ->
                    if (i in vertices) Point2D(q.x + dx, q.y + dy) else q
                })
            }
            is DrawingPrimitive.PolylinePrimitive -> {
                if (p.vertices.isEmpty()) null
                else p.copy(vertices = p.vertices.mapIndexed { i, q ->
                    if (i in vertices) Point2D(q.x + dx, q.y + dy) else q
                })
            }
            is DrawingPrimitive.RectanglePrimitive -> {
                if (abs(p.rotation) >= 0.001f) null
                else {
                    val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
                    val x1 = xs.min(); val x2 = xs.max(); val y1 = ys.min(); val y2 = ys.max()
                    // 0=TL(minX,minY) 1=TR(maxX,minY) 2=BR(maxX,maxY) 3=BL(minX,maxY)
                    // 角点坐标是「边坐标」：左右边 x1/x2，上下边 y1/y2；同一条边被两个角共用，
                    // 两个角同时命中时那条边只能移一次 dy（否则双倍）。同一角只动 x/y 两条边。
                    var nx1 = x1; var nx2 = x2; var ny1 = y1; var ny2 = y2
                    if (0 in vertices || 3 in vertices) nx1 += dx
                    if (1 in vertices || 2 in vertices) nx2 += dx
                    if (0 in vertices || 1 in vertices) ny1 += dy
                    if (2 in vertices || 3 in vertices) ny2 += dy
                    val mnx = minOf(nx1, nx2); val mxx = maxOf(nx1, nx2)
                    val mny = minOf(ny1, ny2); val mxy = maxOf(ny1, ny2)
                    p.copy(corners = listOf(
                        Point2D(mnx, mny), Point2D(mxx, mny),
                        Point2D(mxx, mxy), Point2D(mnx, mxy)
                    ))
                }
            }
            is DrawingPrimitive.CirclePrimitive ->
                if (0 in vertices) p.shiftPrimitive(dx, dy) else null
            is DrawingPrimitive.TextPrimitive ->
                if (0 in vertices) p.shiftPrimitive(dx, dy) else null
            is DrawingPrimitive.NumberLabelPrimitive ->
                if (0 in vertices) p.shiftPrimitive(dx, dy) else null
            is DrawingPrimitive.RangeLabelPrimitive ->
                if (0 in vertices) p.shiftPrimitive(dx, dy) else null
            is DrawingPrimitive.BlockRefPrimitive ->
                if (0 in vertices) p.shiftPrimitive(dx, dy) else null
            is DrawingPrimitive.FillRegionPrimitive -> {
                var idx = 0
                val newRings = p.contours.map { ring ->
                    ring.map { q ->
                        val moved = if (idx in vertices) Point2D(q.x + dx, q.y + dy) else q
                        idx++
                        moved
                    }
                }
                p.copy(contours = newRings)
            }
            is DrawingPrimitive.ArcPrimitive -> null
        }
    }
}

/**
 * S（拉伸）拖动的正交累计器：按「上一帧落点 → 当前落点」的增量复用 [orthoConstrain]，
 * 累计出相对按下点、经正交约束后的绝对位移 (dx, dy)。
 *
 * 绝对位移同时用于高亮跟随与实际顶点写回（两者都从当前图元派生），不会出现只约束显示不约束写回。
 * 每次按下调用 [begin] 开始新会话（首帧 forceNewSession）；正交关闭时原样返回自由位移。
 */
internal class StretchOrthoDrag {
    private val session = OrthoDragSession()
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var accX = 0f
    private var accY = 0f
    private var firstFrame = true

    /** 按下新起点：累计清零，首帧交给 [orthoConstrain] 的 forceNewSession 重置会话。 */
    fun begin(x: Float, y: Float) {
        startX = x; startY = y
        lastX = x; lastY = y
        accX = 0f; accY = 0f
        firstFrame = true
    }

    /** 结束/取消本次拖动会话（下一次拖动必须重新 [begin]）。 */
    fun reset() {
        startX = 0f; startY = 0f
        lastX = 0f; lastY = 0f
        accX = 0f; accY = 0f
        firstFrame = true
    }

    /**
     * 喂入当前落点 (x,y)，返回相对按下点的累计位移（世界坐标）。
     * [orthoEnabled]=false 时直接返回自由拖的绝对位移，与旧行为完全一致。
     */
    fun track(x: Float, y: Float, orthoEnabled: Boolean, canvasScale: Float): Pair<Float, Float> {
        if (!orthoEnabled) {
            lastX = x; lastY = y
            accX = x - startX; accY = y - startY
            firstFrame = true
            return (x - startX) to (y - startY)
        }
        val (mDx, mDy) = orthoConstrain(
            session = session,
            enabled = true,
            canvasScale = canvasScale,
            dx = x - lastX,
            dy = y - lastY,
            forceNewSession = firstFrame
        )
        firstFrame = false
        lastX = x; lastY = y
        accX += mDx; accY += mDy
        return accX to accY
    }
}
