package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 轮廓采样点列整理后的结果：折线顶点 + 尖角下标（直接对应 FreehandPath.sharpCorners）。 */
data class SimplifiedContour(
    val points: List<Point2D>,
    val sharpCorners: Set<Int>
)

/** 椭圆/圆轮廓的一段三次贝塞尔：起点为上一段终点，本段给出两个控制点与终点。 */
data class CubicSegment(val c1: Point2D, val c2: Point2D, val end: Point2D)

/** 椭圆/圆轮廓：起点 + 四段顺时针三次贝塞尔（最后一段终点回到起点）。 */
data class EllipseOutline(val start: Point2D, val segments: List<CubicSegment>)

/**
 * 构造椭圆/圆的外轮廓三次贝塞尔（与画布 drawOval 同一几何与绕向）。
 * 用显式 cubic 而不是 addOval 的 conic + Matrix：Path.op 并集的输入路径统一为
 * moveTo / cubicTo / close，避免依赖 conic 路径实现与矩阵变换顺序。
 */
fun ellipseCubicOutline(
    cx: Float, cy: Float, rx: Float, ry: Float, rotation: Float = 0f
): EllipseOutline {
    val k = 0.5522848f
    val kx = rx * k
    val ky = ry * k
    val cr = cos(rotation.toDouble()).toFloat()
    val sr = sin(rotation.toDouble()).toFloat()
    fun map(lx: Float, ly: Float) = Point2D(cx + lx * cr - ly * sr, cy + lx * sr + ly * cr)
    val start = map(rx, 0f)
    val segments = listOf(
        CubicSegment(map(rx, ky), map(kx, ry), map(0f, ry)),
        CubicSegment(map(-kx, ry), map(-rx, ky), map(-rx, 0f)),
        CubicSegment(map(-rx, -ky), map(-kx, -ry), map(0f, -ry)),
        CubicSegment(map(kx, -ry), map(rx, -ky), map(rx, 0f))
    )
    return EllipseOutline(start, segments)
}

/**
 * FreehandPath 是否应按闭合图形对待：显式 isClosed，或首尾点已收口。
 * 手绘闭合环（应用里手绘工具不会置 isClosed）、DXF 重复首尾点的闭合折线/圆弧、
 * 满圆 ARC 等都靠几何收口判定；容差取包围盒对角线的 2.5%（至少 1 世界单位），
 * 普通开口手绘两端相距远不会被误判。合并/填充/转路径共用这一判定。
 */
fun isClosedFreehandPath(p: DrawingPrimitive.FreehandPath): Boolean {
    val pts = p.points
    if (pts.size < 3) return false
    if (p.isClosed) return true
    val first = pts.first()
    val last = pts.last()
    if (!first.x.isFinite() || !first.y.isFinite() || !last.x.isFinite() || !last.y.isFinite()) return false
    val dx = first.x - last.x
    val dy = first.y - last.y
    val gap = sqrt(dx * dx + dy * dy)
    if (!gap.isFinite()) return false
    var minX = Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    for (pt in pts) {
        if (!pt.x.isFinite() || !pt.y.isFinite()) continue
        if (pt.x < minX) minX = pt.x
        if (pt.x > maxX) maxX = pt.x
        if (pt.y < minY) minY = pt.y
        if (pt.y > maxY) maxY = pt.y
    }
    if (minX > maxX) return false
    val bw = maxX - minX
    val bh = maxY - minY
    val diag = sqrt(bw * bw + bh * bh)
    if (!diag.isFinite() || diag <= 1e-3f) return false
    return gap <= maxOf(1f, 0.025f * diag)
}

/**
 * 闭合图元的「点在内部」判定之外，点选/命中用的最近距离：FreehandPath 自带 distanceTo
 * 只遍历相邻折线段，漏掉闭合时 last→first 的闭合边；闭合并集产物/闭合手绘点闭合边会选不中。
 * 这里把闭合边也计入最近距离，保证合并结果按闭合图形被点选。
 */
fun closedFreehandHitDistance(p: DrawingPrimitive.FreehandPath, point: Point2D): Float {
    val pts = p.points
    if (pts.size < 2) return Float.MAX_VALUE
    var best = Float.MAX_VALUE
    for (i in 0 until pts.size - 1) {
        val d = DrawingPrimitive.distToSegment(point, pts[i], pts[i + 1])
        if (d < best) best = d
    }
    if (isClosedFreehandPath(p)) {
        val d = DrawingPrimitive.distToSegment(point, pts[pts.size - 1], pts[0])
        if (d < best) best = d
    }
    return best
}

/**
 * 图元是否可参与「合并」并集：按设计约定覆盖所有闭合图形——
 * 矩形、圆/椭圆、闭合手绘（含显式闭合与首尾收口的闭合环）、填充区域轮廓。
 * 主画布按钮显隐与 ViewModel 合并前校验共用同一判定，避免两边口径漂移。
 */
fun isUnionMergeablePrimitive(p: DrawingPrimitive?): Boolean = when (p) {
    is DrawingPrimitive.RectanglePrimitive -> true
    is DrawingPrimitive.CirclePrimitive -> true
    is DrawingPrimitive.FreehandPath -> isClosedFreehandPath(p)
    is DrawingPrimitive.FillRegionPrimitive -> p.contours.any { it.size >= 3 }
    is DrawingPrimitive.ArcPrimitive -> false
    is DrawingPrimitive.PolylinePrimitive -> p.isClosed && p.vertices.size >= 3
    else -> false
}

// 采样点列来自 PathMeasure 等弧长重采样：直线段上会夹着大量共线中间点，拐角处还可能出现
// 跨在两条边上的采样点，所以不能直接当折线/曲线顶点用，必须按几何意义还原顶点与尖角。
private const val WINDOW = 2                        // 窗口转角取前后各 2 个采样点，跨过拐角才能看到方向变化
private const val SHARP_TURN_DEG = 20f              // 转角超过该阈值视为尖角（渲染走直线，不做样条平滑）
private const val COLLINEAR_TURN_DEG = 1f           // 低于该转角才考虑是直线段中间噪点（还需通过弦偏差校验）
private const val MAX_CORNER_RUN = 6                // 候选拐点连续段上限：更长的段是高曲率圆弧，不是单个拐角
private const val ABSORB_TURN_DEG = 6f              // 紧邻候选簇且自身仍明显转动的点并入同一拐角（跨边采样/浅拐角）
private const val MAX_CORNER_CENTROID_SPACING = 1.5f // 拐点还原结果应贴近候选簇中心（远离者多为平滑高曲率弧）
private const val MAX_OUTSIDE_TURN_DEG = 6.5f       // 簇外侧相邻采样点应接近直线/低曲率，排除椭圆尖端误判
private const val STRAIGHT_DEVIATION_FACTOR = 0.02f // 折叠低转角采样段可容忍的弦偏差（相对采样间距）
private const val MAX_ZONE_GAP = 2                  // 同一过渡区内两段候选簇之间最多隔几个非候选采样点
private const val MAX_ZONE_SIZE = 2 * MAX_CORNER_RUN + MAX_ZONE_GAP + 2 // 双拐角过渡区（含外扩）的采样点上限
private const val ZONE_GAP_TURN_DEG = 5f            // 间隔采样点窗口转角不低于该值才算仍在拐角影响范围内

/**
 * 把闭合轮廓的密集采样点列整理成 FreehandPath 可用的顶点序列。
 *
 * - 剔除近重复点；直线段中间采样点整段校验弦偏差后再剔除，避免把细长椭圆的平缓段误删成折线；
 * - 拐角处把跨两条边的采样点合并为一个顶点，并用拐角两侧采样点所在直线的交点还原真实顶点；
 *   仅当还原点贴近候选簇、且簇外两侧确实接近直线/低曲率弧时才认作尖角（圆/椭圆尖端保持平滑）；
 * - 两个拐角只隔一条很短的边（采样步长量级，常见于两个几乎贴边的图形）时，候选簇会跨住两个拐角，
 *   簇外两条直线可能平行/求交失败；此时按相邻采样点沿轮廓等弧长走完拐角+短边的约束分别还原两个拐角，
 *   避免它们落成平滑点后被 Catmull-Rom 样条过冲成尖刺；
 *   短边中段的采样点窗口转角常略低于候选阈值，会把两个拐角拆成两个各盖住半边过渡区的候选簇，
 *   单簇还原必然失败——还原前先把过渡区外扩到只隔着极少数「仍在转动」采样点的相邻候选簇；
 * - 直线段被折叠后，直边两端点必须保持尖角：渲染端样条切线取「前后点差/2」，平滑端点会拿整条直边的
 *   长度当切线幅度，把紧随其后的短采样段甩成细长尖刺（未还原成功的拐角也会因此长毛刺）；
 * - 剩下的真拐点记入 sharpCorners，圆/椭圆/圆弧的采样点不进 sharpCorners，由渲染端 Catmull-Rom 平滑。
 */
fun simplifyContour(samples: List<Point2D>): SimplifiedContour {
    val finite = samples.filter { it.x.isFinite() && it.y.isFinite() }
    if (finite.size < 3) return SimplifiedContour(finite, emptySet())

    val spacing = estimateSpacing(finite)
    val dupTol = maxOf(1e-4f, 0.05f * spacing)
    // 相邻近重复点（含闭合环首尾）先去掉，避免零长度向量把转角计算搞坏
    val ring = ArrayList<Point2D>(finite.size)
    for (p in finite) {
        if (ring.isEmpty() || dist(ring[ring.size - 1], p) > dupTol) ring.add(p)
    }
    while (ring.size > 1 && dist(ring[0], ring[ring.size - 1]) <= dupTol) ring.removeAt(ring.size - 1)
    if (ring.size < 3) return SimplifiedContour(ring, emptySet())

    val n = ring.size
    // 采样过少时窗口会绕回自身，退回到逐点转角判定
    if (n < 6) return simplifyCoarse(ring)

    val simpleTurn = FloatArray(n) { i ->
        turnDeg(ring[(i - 1 + n) % n], ring[i], ring[(i + 1) % n])
    }

    // 1. 窗口转角找拐角候选：直线段为 0，圆弧上每点转角很小（400 点采样约 0.9°），
    //    只有真正拐弯的地方窗口前后方向差异才会明显。
    val windowTurn = FloatArray(n) { i ->
        turnDeg(ring[(i - WINDOW + n) % n], ring[i], ring[(i + WINDOW) % n])
    }
    val candidate = BooleanArray(n)
    var candidateCount = 0
    for (i in 0 until n) {
        if (windowTurn[i] >= SHARP_TURN_DEG) {
            candidate[i] = true
            candidateCount++
        }
    }

    // 2. 连续候选点聚成拐角簇；过长的候选段（小圆/高曲率圆弧）不合并，按平滑曲线处理。
    val rejected = BooleanArray(n)
    val runs = ArrayList<IntArray>()
    if (candidateCount in 1 until n) {
        // 选一个前后都远离候选点的样本作为扫描锚点，避免短边双拐角恰好跨过下标 0 时被拆成乱序的两段
        var anchor = -1
        for (i in 0 until n) {
            var safe = true
            for (k in -MAX_CORNER_RUN - 1..MAX_CORNER_RUN + 1) {
                if (candidate[((i + k) % n + n) % n]) {
                    safe = false
                    break
                }
            }
            if (safe) {
                anchor = i
                break
            }
        }
        if (anchor < 0) {
            anchor = 0
            while (candidate[anchor]) anchor++
        }
        var run = ArrayList<Int>()
        for (k in 1..n) {
            val idx = (anchor + k) % n
            if (candidate[idx]) {
                run.add(idx)
            } else if (run.isNotEmpty()) {
                if (run.size <= MAX_CORNER_RUN) {
                    runs.add(run.toIntArray())
                } else {
                    // 候选段太长说明是持续高曲率的圆弧，采样点原样保留且不标尖角
                    for (ri in run) rejected[ri] = true
                }
                run = ArrayList()
            }
        }
    }

    // 3. 判定拐角簇：可把紧邻且仍明显转动的点并入（跨采样点的浅拐角/拐角旁弧段采样点），
    //    再用簇外两侧采样点拟合邻边直线求交点。椭圆尖端这类平滑高曲率处：交点会明显偏离
    //    候选簇，或簇外相邻采样点仍在继续转动，据此拒绝为拐角，保持曲线圆滑。
    val clusterOf = IntArray(n) { -1 }
    val claimed = BooleanArray(n)
    val clusterPoints = ArrayList<Point2D>()
    // 双拐角（短边）还原时：handled 标记过渡采样点由 replacement 顶替（null 表示直接丢弃该点）
    val handled = BooleanArray(n)
    val replacement = arrayOfNulls<Point2D>(n)
    for (run in runs) {
        if (run.any { handled[it] || claimed[it] }) continue
        val expanded = ArrayList<Int>(run.size + 2)
        val absorbTol = maxOf(0.1f, 0.01f * spacing)
        val leftIdx = (run[0] - 1 + n) % n
        // 短边上的中间采样点自身转角不一定大（采样相位会让它看起来近共线），
        // 再按它是否偏离外侧两点连线判断是否属于拐角过渡区，避免被漏在簇外。
        // 外侧两点若已被前面的拐角簇认领/顶替，它们跨在别的拐角上，这个「弯曲」与本点无关，不作依据。
        val leftBend = !isClaimed((leftIdx - 1 + n) % n, claimed, handled) &&
            !isClaimed((leftIdx - 2 + n) % n, claimed, handled) &&
            lineDistance(
                ring[leftIdx],
                ring[(leftIdx - 2 + n) % n],
                ring[(leftIdx - 1 + n) % n]
            ) > absorbTol
        if (!claimed[leftIdx] && !handled[leftIdx] && (simpleTurn[leftIdx] >= ABSORB_TURN_DEG || leftBend)) {
            expanded.add(leftIdx)
        }
        for (ri in run) expanded.add(ri)
        val rightIdx = (run[run.size - 1] + 1) % n
        val rightBend = !isClaimed((rightIdx + 1) % n, claimed, handled) &&
            !isClaimed((rightIdx + 2) % n, claimed, handled) &&
            lineDistance(
                ring[rightIdx],
                ring[(rightIdx + 1) % n],
                ring[(rightIdx + 2) % n]
            ) > absorbTol
        if (rightIdx != leftIdx && !claimed[rightIdx] && !handled[rightIdx] &&
            (simpleTurn[rightIdx] >= ABSORB_TURN_DEG || rightBend)
        ) {
            expanded.add(rightIdx)
        }

        val s0 = expanded.first()
        val e = expanded.last()
        val a0 = ring[(s0 - 2 + n) % n]
        val a1 = ring[(s0 - 1 + n) % n]
        val b1 = ring[(e + 1) % n]
        val b2 = ring[(e + 2) % n]
        var cx = 0f
        var cy = 0f
        for (ri in expanded) {
            cx += ring[ri].x
            cy += ring[ri].y
        }
        cx /= expanded.size
        cy /= expanded.size
        val center = Point2D(cx, cy)
        val inter = intersectLines(a0, a1, b1, b2)
        // 两条拟合直线各由簇外两个采样点确定：再往外一个采样点也必须共线。只查紧邻点时，拐角被采样点
        // 擦边跨过（转角仅几度）的那条「直线」其实是斜弦，求出的交点会偏出真实顶点一两个像素。
        // 已被前面拐角簇认领/顶替的采样点在输出里会换成精确拐角，其原始转角反映的是前一个拐角，不计入。
        val outsideTurn = maxOf(
            rawTurn((s0 - 1 + n) % n, simpleTurn, claimed, handled),
            rawTurn((s0 - 2 + n) % n, simpleTurn, claimed, handled),
            rawTurn((e + 1) % n, simpleTurn, claimed, handled),
            rawTurn((e + 2) % n, simpleTurn, claimed, handled)
        )
        if (inter != null &&
            dist(inter, center) <= MAX_CORNER_CENTROID_SPACING * spacing &&
            outsideTurn <= MAX_OUTSIDE_TURN_DEG
        ) {
            val ci = clusterPoints.size
            for (ri in expanded) {
                clusterOf[ri] = ci
                claimed[ri] = true
            }
            clusterPoints.add(inter)
        } else {
            // 短边双拐角：簇跨住了两个拐角、或两条外侧边平行/求交失败，按等弧长约束分别还原两个拐角
            var zone: List<Int> = expanded
            var hit = resolveDoubleCorner(ring, n, zone, simpleTurn, spacing, claimed, handled)
            if (hit == null) {
                // 本簇只盖住过渡区的一半（另一头的拐角在相邻候选簇里）：外扩后重试
                zone = growCornerZone(expanded, n, candidate, windowTurn, claimed, handled)
                if (zone.size > expanded.size) hit = resolveDoubleCorner(ring, n, zone, simpleTurn, spacing, claimed, handled)
            }
            if (hit != null) {
                // 入边最后那个采样点（紧贴还原拐角）直接丢弃，避免输出级去重把它和还原拐角合并、
                // 反而留下偏一点的原始采样点；它位于拐角前的直边上，丢了不影响轮廓
                if (hit.dropIdx >= 0) handled[hit.dropIdx] = true
                // 过渡区（含外扩并进来的相邻候选簇）内的采样点全部由还原出的拐角顶替
                for (zi in zone) handled[zi] = true
                var idx = hit.firstIdx
                var guard = 0
                while (true) {
                    handled[idx] = true
                    replacement[idx] = when (idx) {
                        hit.firstIdx -> hit.firstPoint
                        hit.secondIdx -> hit.secondPoint
                        else -> null
                    }
                    if (idx == hit.secondIdx) break
                    idx = (idx + 1) % n
                    if (++guard > n) break
                }
                continue
            }
            // 不是真拐角：候选簇及其外扩点都按平滑曲线点渲染，不能标成尖角
            for (ri in expanded) rejected[ri] = true
        }
    }

    // 4. 按原始环序组装输出：拐角簇输出单个拐点并标尖角；其余点只有自身转角超过阈值
    //    （且未被判为平滑高曲率）时才标尖角；直线段中间点留到最终顶点环上统一折叠。
    val outPts = ArrayList<Point2D>()
    val outSharp = ArrayList<Boolean>()
    val emitted = BooleanArray(clusterPoints.size)
    for (i in 0 until n) {
        if (handled[i]) {
            replacement[i]?.let {
                outPts.add(it)
                outSharp.add(true)
            }
            continue
        }
        val ci = clusterOf[i]
        if (ci >= 0) {
            if (!emitted[ci]) {
                emitted[ci] = true
                outPts.add(clusterPoints[ci])
                outSharp.add(true)
            }
            continue
        }
        outPts.add(ring[i])
        outSharp.add(!rejected[i] && simpleTurn[i] >= SHARP_TURN_DEG)
    }

    // 5. 输出级去重：拐点与相邻曲线点可能落到同一位置，合并并保留尖角标记
    val outDupTol = maxOf(1e-4f, 0.05f * spacing)
    val pts = ArrayList<Point2D>(outPts.size)
    val sharp = ArrayList<Boolean>(outSharp.size)
    for (i in outPts.indices) {
        val p = outPts[i]
        val s = outSharp[i]
        if (pts.isNotEmpty() && dist(pts[pts.size - 1], p) <= outDupTol) {
            if (s) sharp[sharp.size - 1] = true
        } else {
            pts.add(p)
            sharp.add(s)
        }
    }
    if (pts.size > 1 && dist(pts[0], pts[pts.size - 1]) <= outDupTol) {
        if (sharp[sharp.size - 1]) sharp[0] = true
        pts.removeAt(pts.size - 1)
        sharp.removeAt(sharp.size - 1)
    }

    if (pts.size < 3) return simplifyCoarse(ring)
    // 6. 在最终顶点环上折叠直线段：此时拐角已经替换为精确交点，直线段两端的弦
    //    正好落在真实边上；浅拐角旁残留的共线采样点（与前后拐点共线）也会在这里清掉。
    return foldStraightRuns(pts, sharp, spacing)
}

private data class DoubleCornerHit(
    val firstIdx: Int,
    val firstPoint: Point2D,
    val secondIdx: Int,
    val secondPoint: Point2D,
    val dropIdx: Int
)

/**
 * 短边双拐角还原：候选簇跨住相隔一条短边的两个拐角时，簇外两条外侧直线可能平行或求交很远，
 * 单个交点模型会失败。这里利用相邻采样点沿轮廓等弧长（一个采样间距）的约束：
 *   入边拐角 = 外侧直线上的点，且「入边最后采样点→拐角」+「拐角→短边首采样点」= 采样间距；
 *   出边拐角对称。可解出两个拐角在各自外侧直线上的精确位置。
 * 若短边短于采样间距、中间没有采样点，则退化为把过渡的两个原始采样点强制标尖角（避免样条过冲成尖刺）。
 */
private fun resolveDoubleCorner(
    ring: List<Point2D>,
    n: Int,
    expanded: List<Int>,
    simpleTurn: FloatArray,
    spacing: Float,
    claimed: BooleanArray,
    handled: BooleanArray
): DoubleCornerHit? {
    val s0 = expanded.first()
    val e = expanded.last()
    // 外侧采样点必须确实落在直边上（多边形直边 simpleTurn≈0），平滑高曲率（椭圆尖端）外侧仍在转弯，不参与；
    // 已被前面拐角簇认领/顶替的采样点在输出里会换成精确拐角，按共线处理
    if (rawTurn((s0 - 1 + n) % n, simpleTurn, claimed, handled) > COLLINEAR_TURN_DEG) return null
    if (rawTurn((s0 - 2 + n) % n, simpleTurn, claimed, handled) > COLLINEAR_TURN_DEG) return null
    if (rawTurn((e + 2) % n, simpleTurn, claimed, handled) > COLLINEAR_TURN_DEG) return null
    if (rawTurn((e + 3) % n, simpleTurn, claimed, handled) > COLLINEAR_TURN_DEG) return null

    val a0 = ring[(s0 - 2 + n) % n]
    val a1 = ring[(s0 - 1 + n) % n]
    val b1 = ring[(e + 1) % n]
    val b2 = ring[(e + 2) % n]
    val lineTol = maxOf(0.05f, 0.002f * spacing)
    val windowLen = minOf(expanded.size + 4, n)
    var incomingEndIdx = -1
    var outgoingFirstSampleIdx = -1
    var directTransition = false
    var state = 0
    val offIdx = ArrayList<Int>()

    for (k in 0 until windowLen) {
        val idx = ((s0 - 2 + k) % n + n) % n
        val p = ring[idx]
        val onIn = lineDistance(p, a0, a1) <= lineTol
        val onOut = lineDistance(p, b1, b2) <= lineTol
        when (state) {
            0 -> {
                if (onIn) {
                    incomingEndIdx = idx
                } else if (onOut) {
                    // 外侧两条直线之间没有采样点（短边短于采样间距）
                    outgoingFirstSampleIdx = idx
                    directTransition = true
                    state = 2
                } else {
                    state = 1
                    offIdx.add(idx)
                }
            }
            1 -> {
                if (onOut && !onIn) {
                    outgoingFirstSampleIdx = idx
                    state = 2
                } else {
                    offIdx.add(idx)
                }
            }
            // 过渡区外扩后可能一路并进第三个拐角的采样点：出边首采样点之后必须都在出边直线上，否则不是双拐角
            2 -> if (!onOut) return null
        }
    }

    if (directTransition) {
        if (incomingEndIdx < 0 || outgoingFirstSampleIdx != (incomingEndIdx + 1) % n) return null
        // 没有短边采样点可用：保留过渡区两个原始采样点并强制标尖角，防止平滑样条在平行边之间过冲
        return DoubleCornerHit(
            firstIdx = incomingEndIdx,
            firstPoint = ring[incomingEndIdx],
            secondIdx = outgoingFirstSampleIdx,
            secondPoint = ring[outgoingFirstSampleIdx],
            dropIdx = -1
        )
    }
    if (state != 2 || offIdx.isEmpty() || incomingEndIdx < 0 || outgoingFirstSampleIdx < 0) return null
    val lastOffIdx = offIdx.last()
    if (outgoingFirstSampleIdx != (lastOffIdx + 1) % n) return null

    val s1 = dist(a1, a0)
    val s2 = dist(b2, b1)
    if (s1 < 1e-4f || s2 < 1e-4f) return null
    val u1x = (a1.x - a0.x) / s1
    val u1y = (a1.y - a0.y) / s1
    val u2x = (b2.x - b1.x) / s2
    val u2y = (b2.y - b1.y) / s2

    // 入边拐角：A（入边最后采样点）沿 u1 出发，拐角→P（短边首采样点）是直线短边，
    // 两段弧长之和等于采样间距 s1：t + |P - (A + t·u1)| = s1，解得 t。
    val pA = ring[incomingEndIdx]
    val pP = ring[offIdx.first()]
    val vx = pP.x - pA.x
    val vy = pP.y - pA.y
    val denIn = 2f * (s1 - (u1x * vx + u1y * vy))
    if (abs(denIn) < 1e-5f) return null
    val rawIn = (s1 * s1 - (vx * vx + vy * vy)) / denIn
    // 采样点恰落在拐角上时 |P−A| 与采样间距只差浮点累计误差，解会略小于 0：按 0 处理而不是整体拒绝
    if (rawIn < -0.05f * s1 || rawIn > s1 * 1.05f) return null
    val tIn = rawIn.coerceAtLeast(0f)

    // 出边拐角：Q（短边末采样点）→拐角→B（出边首采样点）沿 u2 走完一个采样间距 s2。
    val pQ = ring[lastOffIdx]
    val pB = ring[outgoingFirstSampleIdx]
    val wx = pQ.x - pB.x
    val wy = pQ.y - pB.y
    val denOut = 2f * (s2 + (u2x * wx + u2y * wy))
    if (abs(denOut) < 1e-5f) return null
    val rawOut = (s2 * s2 - (wx * wx + wy * wy)) / denOut
    if (rawOut < -0.05f * s2 || rawOut > s2 * 1.05f) return null
    val tOut = rawOut.coerceAtLeast(0f)

    val cornerIn = Point2D(pA.x + u1x * tIn, pA.y + u1y * tIn)
    val cornerOut = Point2D(pB.x - u2x * tOut, pB.y - u2y * tOut)
    if (!cornerIn.x.isFinite() || !cornerIn.y.isFinite() ||
        !cornerOut.x.isFinite() || !cornerOut.y.isFinite()
    ) return null

    // 两个拐角都应是明显转角；否则按原逻辑保持平滑（避免把低曲率弧/浅角误拆成两个尖角）
    val sx = cornerOut.x - cornerIn.x
    val sy = cornerOut.y - cornerIn.y
    val shortLen = sqrt(sx * sx + sy * sy)
    if (shortLen < 1e-3f) return null
    val shortUx = sx / shortLen
    val shortUy = sy / shortLen
    val angleIn = acos((u1x * shortUx + u1y * shortUy).coerceIn(-1f, 1f)) * 180.0 / PI
    val angleOut = acos((shortUx * u2x + shortUy * u2y).coerceIn(-1f, 1f)) * 180.0 / PI
    if (angleIn < SHARP_TURN_DEG || angleOut < SHARP_TURN_DEG) return null

    var cx = 0f
    var cy = 0f
    for (ri in expanded) {
        cx += ring[ri].x
        cy += ring[ri].y
    }
    cx /= expanded.size
    cy /= expanded.size
    val center = Point2D(cx, cy)
    val maxNear = (MAX_CORNER_CENTROID_SPACING + 2f) * spacing
    if (dist(cornerIn, center) > maxNear || dist(cornerOut, center) > maxNear) return null

    return DoubleCornerHit(
        firstIdx = (incomingEndIdx + 1) % n,
        firstPoint = cornerIn,
        secondIdx = outgoingFirstSampleIdx,
        secondPoint = cornerOut,
        dropIdx = incomingEndIdx
    )
}

/**
 * 拐角簇还原失败后的过渡区外扩：沿环向两侧走过「窗口转角仍明显但未到候选阈值」的采样点，
 * 把只隔着极少数（≤ MAX_ZONE_GAP）这类采样点的相邻候选簇并进同一过渡区。
 * 短边中段的采样点窗口前后弦分别受两侧拐角牵引，转角常略低于候选阈值，于是短边两侧的两个拐角
 * 被拆成两个各盖住半边过渡区的候选簇——单簇还原时总有一侧「外侧直线」其实还在转弯，必然失败。
 * 已被接受簇认领或已被还原顶替的采样点不跨越；间隔点之后若没有候选簇则不保留。返回环序下标，至少含 expanded。
 */
private fun growCornerZone(
    expanded: List<Int>,
    n: Int,
    candidate: BooleanArray,
    windowTurn: FloatArray,
    claimed: BooleanArray,
    handled: BooleanArray
): List<Int> {
    var start = expanded.first()
    var end = expanded.last()
    var size = expanded.size
    for (dir in intArrayOf(1, -1)) {
        var gap = 0
        var pending = 0
        var j = if (dir > 0) (end + 1) % n else (start - 1 + n) % n
        while (size + pending < MAX_ZONE_SIZE && !claimed[j] && !handled[j]) {
            if (candidate[j]) {
                end = if (dir > 0) j else end
                start = if (dir > 0) start else j
                size += pending + 1
                gap = 0
                pending = 0
            } else {
                if (windowTurn[j] < ZONE_GAP_TURN_DEG || gap >= MAX_ZONE_GAP) break
                gap++
                pending++
            }
            j = if (dir > 0) (j + 1) % n else (j - 1 + n) % n
        }
    }
    if (size == expanded.size) return expanded
    return List(size) { k -> (start + k) % n }
}

/** 采样点是否已被前面接受/还原的拐角簇认领或顶替。 */
private fun isClaimed(idx: Int, claimed: BooleanArray, handled: BooleanArray): Boolean =
    claimed[idx] || handled[idx]

/** 采样点自身转角；已被前面拐角簇认领/顶替的采样点在输出里会换成精确拐角，按共线（0）处理。 */
private fun rawTurn(idx: Int, simpleTurn: FloatArray, claimed: BooleanArray, handled: BooleanArray): Float =
    if (isClaimed(idx, claimed, handled)) 0f else simpleTurn[idx]

/**
 * 在最终顶点环上折叠直线段：低转角且整段相对两端连线（弦）的最大偏差在容差内的非尖角点
 * 整段剔除。细长椭圆的平缓段转角虽小，但弦偏差大，必须保留采样点，否则会把椭圆压扁。
 *
 * 折叠后直边两端点直接相邻：渲染端 Catmull-Rom 在某点的切线取「后点 − 前点」的一半，端点若不是尖角，
 * 就会拿整条直边的长度当切线幅度，把紧随其后的一个采样步长的小段甩成细长尖刺（过冲约直边长度的 7%）。
 * 所以被折叠直边的两端点一律标尖角：拐角处本就该是直线；直边与曲线相切处只是把一步长的弧换成弦，看不出差别。
 */
private fun foldStraightRuns(
    ptsIn: List<Point2D>,
    sharpIn: List<Boolean>,
    spacing: Float
): SimplifiedContour {
    val n = ptsIn.size
    if (n < 4) return toSimplified(ptsIn, sharpIn)
    val turns = FloatArray(n) { i ->
        turnDeg(ptsIn[(i - 1 + n) % n], ptsIn[i], ptsIn[(i + 1) % n])
    }
    val low = BooleanArray(n) { i -> !sharpIn[i] && turns[i] < COLLINEAR_TURN_DEG }
    var lowCount = 0
    for (b in low) if (b) lowCount++
    val drop = BooleanArray(n)
    val edgeEnd = BooleanArray(n)
    if (lowCount in 1 until n) {
        var anchor = 0
        while (low[anchor]) anchor++
        val run = ArrayList<Int>()
        for (k in 1..n) {
            val idx = (anchor + k) % n
            if (low[idx]) {
                run.add(idx)
            } else if (run.isNotEmpty()) {
                val l = ptsIn[(run.first() - 1 + n) % n]
                val r = ptsIn[(run.last() + 1) % n]
                val tol = maxOf(0.005f, STRAIGHT_DEVIATION_FACTOR * spacing)
                var maxDev = 0f
                for (ri in run) {
                    val dv = lineDistance(ptsIn[ri], l, r)
                    if (dv > maxDev) maxDev = dv
                }
                if (maxDev <= tol) {
                    for (ri in run) drop[ri] = true
                    edgeEnd[(run.first() - 1 + n) % n] = true
                    edgeEnd[(run.last() + 1) % n] = true
                }
                run.clear()
            }
        }
    }
    val outPts = ArrayList<Point2D>(n)
    val outSharp = ArrayList<Boolean>(n)
    for (i in 0 until n) {
        if (!drop[i]) {
            outPts.add(ptsIn[i])
            outSharp.add(sharpIn[i] || edgeEnd[i])
        }
    }
    // 折叠后不足 3 点说明是退化轮廓，保留折叠前结果避免把闭合环削成开放线
    if (outPts.size < 3) return toSimplified(ptsIn, sharpIn)
    return toSimplified(outPts, outSharp)
}

private fun toSimplified(pts: List<Point2D>, sharp: List<Boolean>): SimplifiedContour {
    val sharpIndices = HashSet<Int>()
    for (i in sharp.indices) if (sharp[i]) sharpIndices.add(i)
    return SimplifiedContour(pts, sharpIndices)
}

/** 相邻点距离中位数作为采样间距估计，忽略近重复点造成的极小距离。 */
private fun estimateSpacing(points: List<Point2D>): Float {
    val n = points.size
    var maxDist = 0f
    for (i in 0 until n) {
        val d = dist(points[i], points[(i + 1) % n])
        if (d.isFinite() && d > maxDist) maxDist = d
    }
    val floor = maxOf(1e-6f, maxDist * 1e-3f)
    val ds = ArrayList<Float>(n)
    for (i in 0 until n) {
        val d = dist(points[i], points[(i + 1) % n])
        if (d.isFinite() && d > floor) ds.add(d)
    }
    if (ds.isEmpty()) return 1f
    ds.sort()
    return ds[ds.size / 2]
}

/** 采样过少/退化环的逐点转角简化：剔共线点，并按自身转角标尖角。 */
private fun simplifyCoarse(ring: List<Point2D>): SimplifiedContour {
    val n = ring.size
    if (n < 3) return SimplifiedContour(ring, emptySet())
    val pts = ArrayList<Point2D>()
    val sharp = ArrayList<Boolean>()
    for (i in 0 until n) {
        val turn = turnDeg(ring[(i - 1 + n) % n], ring[i], ring[(i + 1) % n])
        if (n > 3 && turn < COLLINEAR_TURN_DEG) continue
        pts.add(ring[i])
        sharp.add(turn >= SHARP_TURN_DEG)
    }
    if (pts.size < 3) {
        // 退化输入（如全部共线）不强行削成开放线：保留去重后的点，避免崩溃/空轮廓
        val sharpSet = HashSet<Int>()
        for (i in 0 until n) {
            if (turnDeg(ring[(i - 1 + n) % n], ring[i], ring[(i + 1) % n]) >= SHARP_TURN_DEG) sharpSet.add(i)
        }
        return SimplifiedContour(ring, sharpSet)
    }
    val sharpSet = HashSet<Int>()
    for (i in sharp.indices) if (sharp[i]) sharpSet.add(i)
    return SimplifiedContour(pts, sharpSet)
}

/** 以 b 为顶点，向量 a→b 与 b→c 的夹角（度）；退化零向量返回 0。 */
private fun turnDeg(a: Point2D, b: Point2D, c: Point2D): Float {
    val ux = b.x - a.x
    val uy = b.y - a.y
    val vx = c.x - b.x
    val vy = c.y - b.y
    val ul = sqrt(ux * ux + uy * uy)
    val vl = sqrt(vx * vx + vy * vy)
    if (ul < 1e-6f || vl < 1e-6f) return 0f
    val cosValue = ((ux * vx + uy * vy) / (ul * vl)).coerceIn(-1f, 1f)
    return (acos(cosValue) * 180.0 / PI).toFloat()
}

/** 两条直线（各由两点确定）的交点；近似平行或退化时返回 null。 */
private fun intersectLines(p1: Point2D, p2: Point2D, q1: Point2D, q2: Point2D): Point2D? {
    val d1x = p2.x - p1.x
    val d1y = p2.y - p1.y
    val d2x = q2.x - q1.x
    val d2y = q2.y - q1.y
    val l1 = sqrt(d1x * d1x + d1y * d1y)
    val l2 = sqrt(d2x * d2x + d2y * d2y)
    if (l1 < 1e-6f || l2 < 1e-6f) return null
    val denom = d1x * d2y - d1y * d2x
    // 夹角小于约 3° 时交点对噪声极敏感，可能飞到很远，交给调用方回退
    if (abs(denom) < 0.05f * l1 * l2) return null
    val t = ((q1.x - p1.x) * d2y - (q1.y - p1.y) * d2x) / denom
    return Point2D(p1.x + t * d1x, p1.y + t * d1y)
}

/** 点到直线（a、b 确定）的垂直距离；a==b 时退化为点到点距离。 */
private fun lineDistance(p: Point2D, a: Point2D, b: Point2D): Float {
    val vx = b.x - a.x
    val vy = b.y - a.y
    val len = sqrt(vx * vx + vy * vy)
    if (len < 1e-6f) return dist(p, a)
    return abs((p.x - a.x) * vy - (p.y - a.y) * vx) / len
}

private fun dist(a: Point2D, b: Point2D): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}
