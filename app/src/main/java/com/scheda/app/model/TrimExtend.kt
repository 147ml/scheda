package com.scheda.app.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** TR/EX 命令态：TRIM 修剪 / EXTEND 延伸（AutoCAD 命令别名 TR / EX）。 */
enum class TrimExtendMode { TRIM, EXTEND }

/** 命令态的画布预览（世界坐标）：TR 画「要剪掉的那一段」，EX 画「从原端点到边界的延长线」。 */
data class TrimExtendPreview(
    val mode: TrimExtendMode,
    val x1: Float, val y1: Float,
    val x2: Float, val y2: Float
)

/**
 * CAD 式 TR（修剪）/ EX（延伸）的纯几何计算（无 Android 依赖，JVM 单测可验）。
 *
 * 口径（方案一）：
 *  - 边界 = 除目标线自己以外的所有图元几何（复用 [LineSnap.buildPool] 的线段/椭圆池）；
 *    边界按图元自身实际长度/周长算（CAD 的「边不延长」默认口径），不含目标线自己；
 *  - TR：把目标线与边界的内部交点（0<t<1）按参数排序当作切线，点击落点所在的那一段被剪掉；
 *    剪头段/尾段只改端点，剪中间段拆成两条；没有任何内部交点时不动；
 *  - EX：点击落在线的哪一半，就延伸那一端；沿延长方向取第一个碰到的边界交点
 *    （向后延伸 t>1 取最小、向前延伸 t<0 取最大）；没有边界就不动。
 */
object TrimExtend {

    /** 参数 t 的容差（t 是 0~1 的归一化长度参数）。 */
    private const val PARAM_EPS = 1e-3f
    /** 边界线段参数 u 的容差：交点允许落在边界端点上。 */
    private const val SEG_EPS = 1e-4f

    /** 一次修剪的结果：removedFrom→removedTo 是会被剪掉的那一段；replacements 是替换目标的新线段。 */
    data class TrimPlan(
        val removedFrom: Point2D,
        val removedTo: Point2D,
        val replacements: List<DrawingPrimitive.LinePrimitive>
    )

    /** 一次延伸的结果：from 是原端点，to 是延伸到达的边界点，replacement 是改完端点的线。 */
    data class ExtendPlan(
        val from: Point2D,
        val to: Point2D,
        val replacement: DrawingPrimitive.LinePrimitive
    )

    /** 批量延伸的一条结果：目标线在选区/图元列表中的索引 + 延伸方案。 */
    data class IndexedExtendPlan(
        val targetIndex: Int,
        val plan: ExtendPlan
    )

    /** 替换单个图元后的选区重映射结果：新选区 + 被替换出的新图元索引。 */
    data class SelectionRemap(
        val selectedIndices: Set<Int>,
        val targetIndices: Set<Int>
    )

    /**
     * 目标图元 [targetIndex] 被 [replacementCount] 个新图元原地替换后的选区索引重映射。
     *
     * 口径（连续 TR/EX 命令态）：
     *  - 被操作的图元保留在选区：端点裁剪/延伸（1 替 1）仍占原索引；中段拆分（1 拆 2）
     *    拆出的两段都进入选区（原索引与紧随其后的新索引各一段），后续可继续逐段修剪；
     *  - 选区里其余图元跟着 `_primitives` 重排：索引小于目标的不变，大于目标的平移
     *    `replacementCount - 1`；目标没被选中时不把替换物加进选区（只平移其余索引）。
     */
    fun remapSelectionAfterReplace(
        selectedIndices: Set<Int>,
        targetIndex: Int,
        replacementCount: Int
    ): SelectionRemap {
        if (targetIndex < 0 || replacementCount < 0) return SelectionRemap(selectedIndices, emptySet())
        val delta = replacementCount - 1
        val out = LinkedHashSet<Int>()
        var targetSelected = false
        for (i in selectedIndices) {
            when {
                i < targetIndex -> out += i
                i == targetIndex -> {
                    targetSelected = true
                    for (k in 0 until replacementCount) out += targetIndex + k
                }
                else -> out += i + delta
            }
        }
        val newTargets = if (targetSelected) (targetIndex until targetIndex + replacementCount).toSet() else emptySet()
        return SelectionRemap(out, newTargets)
    }

    /**
     * 批量延伸：对选区里所有能延伸到给定边界的直线逐条计算方案（不按距离挑一条）。
     * 返回顺序与 [targets] 一致；碰不到边界的条目不进结果。
     */
    fun extendAllToBoundary(
        targets: List<Pair<Int, DrawingPrimitive.LinePrimitive>>,
        segments: List<SnapSegment>,
        circles: List<SnapCircle>
    ): List<IndexedExtendPlan> {
        val out = ArrayList<IndexedExtendPlan>(targets.size)
        for ((index, line) in targets) {
            val plan = extendToBoundary(line, segments, circles) ?: continue
            out += IndexedExtendPlan(index, plan)
        }
        return out
    }

    /** 边界池：除 [excludeIndex]（目标线自己）以外所有图元的几何（线段 + 椭圆）。 */
    fun buildBoundaries(
        primitives: List<DrawingPrimitive>,
        excludeIndex: Int
    ): Pair<List<SnapSegment>, List<SnapCircle>> {
        val others = ArrayList<DrawingPrimitive>(primitives.size)
        for (i in primitives.indices) if (i != excludeIndex) others += primitives[i]
        return LineSnap.buildPool(others)
    }

    /**
     * 目标线在只有自己 + 边界的情况下，点击 [tap] 会剪掉哪一段。
     * 返回 null = 不可剪（没点到线上 / 没有内部交点）。
     */
    fun trimAt(
        line: DrawingPrimitive.LinePrimitive,
        tap: Point2D,
        segments: List<SnapSegment>,
        circles: List<SnapCircle>
    ): TrimPlan? {
        val tClick = projectT(line, tap)
        if (tClick < 0f || tClick > 1f) return null
        val cuts = cutParams(line, segments, circles)
        if (cuts.isEmpty()) return null
        val params = ArrayList<Float>(cuts.size + 2)
        params += 0f
        params += cuts
        params += 1f
        var k = -1
        for (i in 0 until params.size - 1) {
            if (tClick >= params[i] && tClick <= params[i + 1]) { k = i; break }
        }
        if (k < 0) return null
        val a = params[k]
        val b = params[k + 1]
        val removedFrom = pointAt(line, a)
        val removedTo = pointAt(line, b)
        val replacements: List<DrawingPrimitive.LinePrimitive> = when {
            // 剪掉开头 [0, cuts[0]]：保留 [cuts[0], 1]
            k == 0 -> listOf(line.copy(startX = removedTo.x, startY = removedTo.y))
            // 剪掉结尾 [cuts.last, 1]：保留 [0, cuts.last]
            k == params.size - 2 -> listOf(line.copy(endX = removedFrom.x, endY = removedFrom.y))
            // 剪掉中间：拆成 [0, a] 和 [b, 1] 两条
            else -> listOf(
                line.copy(endX = removedFrom.x, endY = removedFrom.y),
                line.copy(startX = removedTo.x, startY = removedTo.y)
            )
        }
        return TrimPlan(removedFrom, removedTo, replacements)
    }

    /**
     * 目标线点击 [tap] 后沿哪一端延伸到最近的边界。
     * 返回 null = 那一侧没有可延伸到的边界。
     */
    fun extendAt(
        line: DrawingPrimitive.LinePrimitive,
        tap: Point2D,
        segments: List<SnapSegment>,
        circles: List<SnapCircle>
    ): ExtendPlan? {
        val hits = hitParams(line, segments, circles)
        if (hits.isEmpty()) return null
        val extendEnd = projectT(line, tap) >= 0.5f
        return if (extendEnd) {
            val t = hits.firstOrNull { it > 1f + PARAM_EPS } ?: return null
            val to = pointAt(line, t)
            ExtendPlan(Point2D(line.endX, line.endY), to, line.copy(endX = to.x, endY = to.y))
        } else {
            val t = hits.lastOrNull { it < -PARAM_EPS } ?: return null
            val to = pointAt(line, t)
            ExtendPlan(Point2D(line.startX, line.startY), to, line.copy(startX = to.x, startY = to.y))
        }
    }

    /**
     * 目标线延伸到「指定边界」：在延长线两侧（t>1 与 t<0）各取最近交点，挑延伸距离更短的一侧；
     * 两向都碰不到该边界（或线零长）返回 null。
     *
     * 与 [extendAt] 的区别：不看点击落在哪半边，而是按指定边界本身（例如 EX 里被点中的那个对象）
     * 自行判断能撞到的最近一端；边界口径相同（线段按自身长度，椭圆/圆整条参与）。
     */
    fun extendToBoundary(
        line: DrawingPrimitive.LinePrimitive,
        segments: List<SnapSegment>,
        circles: List<SnapCircle>
    ): ExtendPlan? {
        val hits = hitParams(line, segments, circles)
        if (hits.isEmpty()) return null
        val endT = hits.firstOrNull { it > 1f + PARAM_EPS }
        val startT = hits.lastOrNull { it < -PARAM_EPS }
        if (endT == null && startT == null) return null
        // 延伸距离 = |t 距离端点的差| × 线长；同一根线线长相同，直接比较参数距离即可
        if (endT != null && (startT == null || endT - 1f <= -startT)) {
            val to = pointAt(line, endT)
            return ExtendPlan(Point2D(line.endX, line.endY), to, line.copy(endX = to.x, endY = to.y))
        }
        val t = startT ?: return null
        val to = pointAt(line, t)
        return ExtendPlan(Point2D(line.startX, line.startY), to, line.copy(startX = to.x, startY = to.y))
    }

    /** 把点投影到线的参数 t（0=start，1=end，可以超出）。 */
    private fun projectT(line: DrawingPrimitive.LinePrimitive, p: Point2D): Float {
        val dx = line.endX - line.startX
        val dy = line.endY - line.startY
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-8f) return -1f
        return ((p.x - line.startX) * dx + (p.y - line.startY) * dy) / len2
    }

    private fun pointAt(line: DrawingPrimitive.LinePrimitive, t: Float): Point2D =
        Point2D(line.startX + (line.endX - line.startX) * t, line.startY + (line.endY - line.startY) * t)

    /** 线内部（0<t<1，去掉贴端点的 t）被边界切出的交点参数，升序去重。 */
    fun cutParams(
        line: DrawingPrimitive.LinePrimitive,
        segments: List<SnapSegment>,
        circles: List<SnapCircle>
    ): List<Float> {
        val all = hitParams(line, segments, circles)
        val out = ArrayList<Float>()
        for (t in all) {
            if (t <= PARAM_EPS || t >= 1f - PARAM_EPS) continue
            if (out.isNotEmpty() && t - out.last() < PARAM_EPS) continue
            out += t
        }
        return out
    }

    /**
     * 目标线（按无限延长线）与边界所有交点的参数 t，升序。
     * 边界按图元自身实际范围参与：线段 u∈[0,1]（端点算），椭圆整条（无端点）。
     */
    fun hitParams(
        line: DrawingPrimitive.LinePrimitive,
        segments: List<SnapSegment>,
        circles: List<SnapCircle>
    ): List<Float> {
        val ax = line.startX; val ay = line.startY
        val dx = line.endX - ax; val dy = line.endY - ay
        if (dx == 0f && dy == 0f) return emptyList()
        val hits = ArrayList<Float>()
        for (s in segments) {
            val sx = s.bx - s.ax; val sy = s.by - s.ay
            val den = dx * sy - dy * sx
            if (abs(den) < 1e-9f) continue   // 平行/共线：不产生切割交点
            val qx = s.ax - ax; val qy = s.ay - ay
            val t = (qx * sy - qy * sx) / den
            val u = (qx * dy - qy * dx) / den
            if (u >= -SEG_EPS && u <= 1f + SEG_EPS) hits += t
        }
        for (c in circles) {
            val rx = abs(c.rx); val ry = abs(c.ry)
            if (rx < 1e-4f || ry < 1e-4f) continue
            val cosR = cos(c.rotation); val sinR = sin(c.rotation)
            // 线变换进椭圆局部坐标系（先平移，再逆旋转，再按 rx/ry 归一化成单位圆）
            val lx = (ax - c.cx) * cosR + (ay - c.cy) * sinR
            val ly = -(ax - c.cx) * sinR + (ay - c.cy) * cosR
            val ldx = dx * cosR + dy * sinR
            val ldy = -dx * sinR + dy * cosR
            val ux = lx / rx; val uy = ly / ry
            val vx = ldx / rx; val vy = ldy / ry
            val a = vx * vx + vy * vy
            if (a < 1e-12f) continue
            val b = 2f * (ux * vx + uy * vy)
            val cc = ux * ux + uy * uy - 1f
            val disc = b * b - 4f * a * cc
            if (disc < 0f) continue
            val sq = sqrt(disc)
            hits += (-b - sq) / (2f * a)
            if (sq > 1e-5f) hits += (-b + sq) / (2f * a)
        }
        hits.sort()
        return hits
    }
}
