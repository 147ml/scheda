package com.scheda.app.model

import kotlin.math.abs
import kotlin.math.hypot

/** 「连成多段线」结果：成功携带拼好的多段线；失败给出可直接展示给用户的拒绝原因。 */
sealed interface JoinOutcome {
    data class Success(val polyline: DrawingPrimitive.PolylinePrimitive) : JoinOutcome
    data class Failure(val reason: String) : JoinOutcome
}

/**
 * 「连成多段线」（JOIN）纯算法层（纯 JVM，可单测）。
 *
 * 输入仅接受首尾相接的开放链图元：
 *  - 直线（[DrawingPrimitive.LinePrimitive]）→ 2 顶点、bulge 0；
 *  - 正圆弧（[DrawingPrimitive.ArcPrimitive] 且 [ArcMath.isCircular]）→ startPoint→endPoint 2 顶点，
 *    bulge = [ArcMath.bulgeOf]（sweep）；
 *  - 开放多段线（[DrawingPrimitive.PolylinePrimitive] 且 `!isClosed`）→ 规范化后的原 vertices/bulges。
 * 椭圆弧、闭合多段线、手绘/文字/数字/块/填充等一律拒绝。
 *
 * 约束与口径：
 *  - 端点两两距离 ≤ [endpointsTolerance] 配对，每个端点最多配对一次；
 *  - 某端点有 ≥2 个候选 → 分叉拒绝；
 *  - 配对后必须是恰好一条连通链（多个连通分量 → 拒绝）；
 *  - 从度为 1 的端点出发定向串联（无度为 1 端点时为闭合环，任取首图元）；
 *    反向接入的图元先翻转（顶点逆序，`newBulges[k] = -oldBulges[n-2-k]`）；
 *  - 连接点去重（保留首个图元的接点）；首尾接点距离 ≤ tol 时丢弃末重复点并置 `isClosed=true`；
 *  - 样式取输入列表最靠前图元；结果经 [PolylineMath.normalize] 规范化。
 */
object PolylineJoin {

    const val FAIL_UNSUPPORTED = "包含不可连接的图形"
    const val FAIL_BRANCH = "连接处有分叉，无法连成多段线"
    const val FAIL_DISCONNECTED = "选中的图形需要首尾相连成一条链"
    const val FAIL_INVALID_TOLERANCE = "连接容差无效"
    const val FAIL_RESULT_INVALID = "无法连成多段线"

    /** 输入链（开放）：`vertices` 与 `bulges` 等长，末位出段 bulge 恒 0。 */
    private data class Chain(
        val vertices: List<Point2D>,
        val bulges: List<Float>
    )

    /**
     * 选区是否满足「连成多段线」按钮显隐条件：
     * 至少选中 2 个，且全部是可连接类型——直线 / 正圆弧 / 开放多段线。
     */
    fun canJoinPolyline(
        primitives: List<DrawingPrimitive>,
        indices: Set<Int>
    ): Boolean {
        if (indices.size < 2) return false
        return indices.all { i ->
            val p = primitives.getOrNull(i) ?: return@all false
            when (p) {
                is DrawingPrimitive.LinePrimitive -> true
                is DrawingPrimitive.ArcPrimitive -> ArcMath.isCircular(p.rx, p.ry)
                is DrawingPrimitive.PolylinePrimitive -> !p.isClosed && p.vertices.size >= 2
                else -> false
            }
        }
    }

    /**
     * 把 [primitives] 按端点配对连成一条多段线。输入顺序即选区靠前顺序（首个图元提供样式）。
     * [endpointsTolerance] 为世界坐标端点连接容差。
     */
    fun join(
        primitives: List<DrawingPrimitive>,
        endpointsTolerance: Float
    ): JoinOutcome {
        if (!endpointsTolerance.isFinite() || endpointsTolerance < 0f) {
            return JoinOutcome.Failure(FAIL_INVALID_TOLERANCE)
        }
        if (primitives.isEmpty()) return JoinOutcome.Failure(FAIL_DISCONNECTED)

        val chains = ArrayList<Chain>(primitives.size)
        for (prim in primitives) {
            val chain = chainOf(prim) ?: return JoinOutcome.Failure(FAIL_UNSUPPORTED)
            chains.add(chain)
        }
        val n = chains.size
        val tol = endpointsTolerance.toDouble()

        // 端点编号：primitive i 的起点 = 2*i，终点 = 2*i+1。
        val endpointCount = n * 2
        fun endpointPoint(ep: Int): Point2D {
            val chain = chains[ep / 2]
            return if (ep % 2 == 0) chain.vertices.first() else chain.vertices.last()
        }
        fun endpointDist(a: Int, b: Int): Double {
            val pa = endpointPoint(a)
            val pb = endpointPoint(b)
            return hypot((pa.x - pb.x).toDouble(), (pa.y - pb.y).toDouble())
        }

        // 1) 候选配对：只在不同图元的端点之间求距离。
        val candidates = Array(endpointCount) { ArrayList<Int>(2) }
        for (a in 0 until endpointCount) {
            for (b in a + 1 until endpointCount) {
                if (a / 2 == b / 2) continue
                if (endpointDist(a, b) <= tol) {
                    candidates[a].add(b)
                    candidates[b].add(a)
                }
            }
        }
        // 任一端点出现 ≥2 个候选即分叉，直接拒绝（不做贪心消歧）。
        if (candidates.any { it.size >= 2 }) {
            return JoinOutcome.Failure(FAIL_BRANCH)
        }
        val mates = IntArray(endpointCount) { candidates[it].firstOrNull() ?: -1 }

        // 2) 选链首：有度为 1 的端点时从第一个未配对端点出发；否则为闭合环，任取首个图元起点。
        val startEp = mates.indexOfFirst { it < 0 }.let { if (it >= 0) it else 0 }

        // 3) 定向串联。
        val visited = BooleanArray(n)
        val outVertices = ArrayList<Point2D>()
        val outBulges = ArrayList<Float>()
        var entryEp = startEp
        var loopClosed = false
        var guard = 0
        while (guard <= n) {
            guard++
            val primIdx = entryEp / 2
            val side = entryEp % 2
            if (primIdx !in 0 until n || visited[primIdx]) {
                return JoinOutcome.Failure(FAIL_DISCONNECTED)
            }
            visited[primIdx] = true
            val chain = chains[primIdx]
            val oriented = if (side == 0) chain else flip(chain)
            if (outVertices.isEmpty()) {
                outVertices.addAll(oriented.vertices)
                outBulges.addAll(oriented.bulges)
            } else {
                // 连接点去重：保留链尾（首个图元的接点），丢弃新图元的入点；
                // 链尾顶点的出段 bulge 取新图元首段 bulge。
                if (dist(outVertices.last(), oriented.vertices.first()) > tol) {
                    return JoinOutcome.Failure(FAIL_DISCONNECTED)
                }
                outBulges[outBulges.lastIndex] = oriented.bulges[0]
                outVertices.addAll(oriented.vertices.subList(1, oriented.vertices.size))
                outBulges.addAll(oriented.bulges.subList(1, oriented.bulges.size))
            }
            val exitEp = primIdx * 2 + (1 - side)
            val next = mates[exitEp]
            if (next < 0) break
            if (next == startEp) {
                loopClosed = true
                break
            }
            entryEp = next
        }
        if (visited.any { !it }) return JoinOutcome.Failure(FAIL_DISCONNECTED)

        // 4) 首尾接点闭合判定。
        var isClosed = false
        if (outVertices.size >= 2 && dist(outVertices.first(), outVertices.last()) <= tol) {
            if (loopClosed && outVertices.size - 1 < 3) {
                // 闭合环只由 2 个图元构成时（如 1 直线 + 1 圆弧），闭合形态不足 3 个顶点，
                // 模型规范会降级为开放并丢掉闭合段；保留首尾重复点作为开放链可完整表达两段。
                isClosed = false
            } else if (outVertices.size - 1 >= 3) {
                outVertices.removeAt(outVertices.size - 1)
                outBulges.removeAt(outBulges.size - 1)
                isClosed = true
            }
        } else if (loopClosed) {
            // 理论上环闭合时首尾必在容差内；防御异常配对表。
            return JoinOutcome.Failure(FAIL_DISCONNECTED)
        }

        // 5) 规范化并组装样式（取选区最靠前图元）。
        val normalized = PolylineMath.normalize(outVertices, outBulges, isClosed)
            ?: return JoinOutcome.Failure(FAIL_RESULT_INVALID)
        if (normalized.vertices.size < 2) return JoinOutcome.Failure(FAIL_RESULT_INVALID)
        val style = primitives.first()
        val polyline = DrawingPrimitive.PolylinePrimitive(
            vertices = normalized.vertices,
            bulges = normalized.bulges,
            isClosed = normalized.isClosed,
            color = style.color,
            strokeWidth = style.strokeWidth,
            layerId = style.layerId,
            lineStyle = style.lineStyle,
            lineScaleFactor = style.lineScaleFactor
        )
        if (!PolylineMath.isValid(polyline)) return JoinOutcome.Failure(FAIL_RESULT_INVALID)
        return JoinOutcome.Success(polyline)
    }

    /** 单图元转开放链；不可连接/退化返回 null。 */
    private fun chainOf(prim: DrawingPrimitive): Chain? {
        return when (prim) {
            is DrawingPrimitive.LinePrimitive -> {
                if (!fin(prim.startX, prim.startY) || !fin(prim.endX, prim.endY)) return null
                Chain(
                    vertices = listOf(Point2D(prim.startX, prim.startY), Point2D(prim.endX, prim.endY)),
                    bulges = listOf(0f, 0f)
                )
            }
            is DrawingPrimitive.ArcPrimitive -> {
                if (!ArcMath.isCircular(prim.rx, prim.ry)) return null
                val spec = prim.toArcSpec()
                if (!ArcMath.isRenderable(spec) || ArcMath.isFullTurn(spec)) return null
                val bulge = ArcMath.bulgeOf(spec.sweepAngle)
                if (!bulge.isFinite() || abs(bulge) > PolylineMath.MAX_BULGE) return null
                val start = ArcMath.startPoint(spec)
                val end = ArcMath.endPoint(spec)
                if (!fin(start.x, start.y) || !fin(end.x, end.y)) return null
                Chain(
                    vertices = listOf(start, end),
                    bulges = listOf(bulge, 0f)
                )
            }
            is DrawingPrimitive.PolylinePrimitive -> {
                if (prim.isClosed) return null
                val n = PolylineMath.normalize(prim.vertices, prim.bulges, false) ?: return null
                if (n.vertices.size < 2) return null
                Chain(vertices = n.vertices, bulges = n.bulges)
            }
            else -> null
        }
    }

    /** 开放链翻转：顶点逆序；`newBulges[k] = -oldBulges[n-2-k]`，末位出段 bulge 归 0。 */
    private fun flip(chain: Chain): Chain {
        val n = chain.vertices.size
        val vertices = ArrayList<Point2D>(n)
        for (i in n - 1 downTo 0) vertices.add(chain.vertices[i])
        val bulges = ArrayList<Float>(n)
        for (k in 0 until n) {
            val b = if (k < n - 1) -chain.bulges[n - 2 - k] else 0f
            bulges.add(if (b.isFinite()) b else 0f)
        }
        return Chain(vertices, bulges)
    }

    private fun fin(x: Float, y: Float): Boolean = x.isFinite() && y.isFinite()

    private fun dist(a: Point2D, b: Point2D): Double =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())
}
