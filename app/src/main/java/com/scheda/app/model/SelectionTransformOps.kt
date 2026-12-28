package com.scheda.app.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 选择变换共享算法（主画布 / 块编辑器共用一份）。
 *
 * 这里只放纯函数与显式状态容器：不读 Compose 状态、不碰 ViewModel 字段、不落盘。
 * 两个编辑器各自 new 一套状态实例（[OrthoDragSession] / [RectDragLock] /
 * [RotationSnapState] / [NudgeUndoGate]），因此会话状态天然隔离，算法只有一份。
 * 2026-11-21：块编辑器补齐选择交互时从 DrawingViewModel 抽出（等价重构）。
 */

// ═══════════════════════════════════════════════════════════
//  正交移动约束
// ═══════════════════════════════════════════════════════════

/** 正交移动会话：累计位移后按主方向定轴（主画布选择/待确认、块编辑器各自一套）。 */
internal class OrthoDragSession {
    var last = 0L
    var accX = 0f
    var accY = 0f
    var axis = -1                    // -1=未定轴 0=水平 1=垂直
}

/**
 * 正交移动约束（会话级）：累计超过阈值后按主方向定轴、只放行该轴增量。
 * [forceNewSession]=手势首帧（重置累计与轴）；否则 2.5s 无操作兜底视为新会话。
 * 阈值按屏幕等效（8px）折算世界单位；未达阈值前也按当前主方向投影（不产生非正交残余）。
 */
internal fun orthoConstrain(
    session: OrthoDragSession,
    enabled: Boolean,
    canvasScale: Float,
    dx: Float,
    dy: Float,
    forceNewSession: Boolean = false,
    now: Long = System.currentTimeMillis()
): Pair<Float, Float> {
    if (!enabled) return dx to dy
    if (forceNewSession || now - session.last > 2500L) {
        session.accX = 0f; session.accY = 0f; session.axis = -1
    }
    session.last = now
    session.accX += dx; session.accY += dy
    if (session.axis == -1) {
        if (maxOf(abs(session.accX), abs(session.accY)) > 8f / maxOf(canvasScale, CANVAS_SCALE_MIN)) {
            session.axis = if (abs(session.accX) >= abs(session.accY)) 0 else 1
        } else {
            // 未达阈值：不锁轴，但已按当前主方向投影（消除非正交残余）
            return if (abs(session.accX) >= abs(session.accY)) dx to 0f else 0f to dy
        }
    }
    return if (session.axis == 0) dx to 0f else 0f to dy
}

// ═══════════════════════════════════════════════════════════
//  旋转：45° 吸附 / ±90° 点按步进
// ═══════════════════════════════════════════════════════════

/** 正交旋转余量（自由角），snap 后保留未吸附部分，连续微调不丢档。 */
internal class RotationSnapState {
    var freeRot: Float? = null
    fun reset() { freeRot = null }
}

/** 拖动旋转：正交时吸附 45° 档；非正交自由累加。 */
internal fun SelectionState.rotateBy(delta: Float, orthoEnabled: Boolean, snap: RotationSnapState): SelectionState {
    if (orthoEnabled) {
        // seed 校验：snap(free)≈当前角 → 连续微调保留自由余量；
        // 否则（选择切换/外部重置）对齐当前角，避免 22.5° 分界附近丢余量跳档。
        val cur = rotation
        val fr = snap.freeRot
        if (fr == null || Math.abs(Math.round(fr / 45f) * 45f - cur) > 1f) {
            snap.freeRot = cur
        }
        val free = (snap.freeRot ?: cur) + delta
        snap.freeRot = free
        return copy(isTransforming = true, rotation = Math.round(free / 45f) * 45f)
    }
    snap.freeRot = null
    return copy(isTransforming = true, rotation = rotation + delta)
}

/** 点按步进旋转：精确 ±90°，不走 45° 吸附余量（余量清零）。 */
internal fun SelectionState.stepRotate(delta: Float, snap: RotationSnapState): SelectionState {
    snap.reset()
    return copy(isTransforming = true, rotation = rotation + delta)
}

// ═══════════════════════════════════════════════════════════
//  选择变换会话（快照 + 起始参数）
// ═══════════════════════════════════════════════════════════

/** 一次变换会话的快照：图元原始几何 + 选择态起始参数（松手烘焙用）。 */
internal data class SelectionTransformSnapshot(
    val snapshot: Map<Int, DrawingPrimitive>,
    val startRotation: Float,
    val startScaleX: Float,
    val startScaleY: Float,
    val startOffsetX: Float,
    val startOffsetY: Float
)

/** 按当前选择态建立会话快照（是否压撤销由调用方决定）。 */
internal fun snapshotSelectionTransform(
    indices: Set<Int>,
    primitives: List<DrawingPrimitive>,
    sel: SelectionState
): SelectionTransformSnapshot = SelectionTransformSnapshot(
    snapshot = indices.mapNotNull { i -> primitives.getOrNull(i)?.let { i to it } }.toMap(),
    startRotation = sel.rotation,
    startScaleX = sel.selScaleX,
    startScaleY = sel.selScaleY,
    startOffsetX = sel.selOffsetX,
    startOffsetY = sel.selOffsetY
)

/** 建立会话时同步选择态起始值（预览 transformEdit 用 sel.start* 算增量）。 */
internal fun SelectionState.startingAt(s: SelectionTransformSnapshot): SelectionState = copy(
    initialBounds = bounds,
    startRotation = s.startRotation,
    startScaleX = s.startScaleX,
    startScaleY = s.startScaleY,
    startX = s.startOffsetX,
    startY = s.startOffsetY
)

/** 整体平移（选择变换参数累加，松手由 [bakeSelectionTransform] 折进图元）。 */
internal fun SelectionState.movedBy(dx: Float, dy: Float): SelectionState = copy(
    isTransforming = true,
    selOffsetX = selOffsetX + dx,
    selOffsetY = selOffsetY + dy
)

/** 缩放（0.1×~10× 钳制，与主画布同口径）。 */
internal fun SelectionState.scaledBy(sx: Float, sy: Float): SelectionState = copy(
    isTransforming = true,
    selScaleX = (selScaleX * sx).coerceIn(0.1f, 10f),
    selScaleY = (selScaleY * sy).coerceIn(0.1f, 10f)
)

// ═══════════════════════════════════════════════════════════
//  矩形中点拖拽锁定（越界翻转修复）
// ═══════════════════════════════════════════════════════════

/**
 * 矩形中点拖拽锁定状态。
 * 拖动首帧把矩形 corners 规范化为 [TL,TR,BR,BL] 固定顺序并锁定「被拖边的两点索引」，
 * 后续帧只移动锁定两点、不再每帧 min/max 重排（否则越过对边后语义换边、图形乱动）。
 * 旋转矩形：改用「带符号半宽+中心」持续累加（保持存储恒为轴对齐的不变量），负半宽=翻转。
 */
internal class RectDragLock {
    var cornerIdx: IntArray? = null
    var normalLockX = 0f
    var normalLockY = 0f
    var rotSigned: FloatArray? = null      // [cAx, cAy, hxSig, hySig]（带符号半宽）
    var rotLocalNx = 0f
    var rotLocalNy = 0f

    fun clear() {
        cornerIdx = null
        normalLockX = 0f; normalLockY = 0f
        rotSigned = null
        rotLocalNx = 0f; rotLocalNy = 0f
    }
}

/**
 * 首帧：规范化 corners 顺序 + 锁定「被拖边身份」（两点索引 / 旋转带符号状态）。
 * 返回规范化后的矩形（顺序变化、几何不变），由调用方写回图元；非矩形返回 null。
 * PFO midpoint index → rectangle edge index: PFO[top,bottom,left,right]=[edge0,edge2,edge3,edge1]
 */
internal fun lockRectDragTargets(
    lock: RectDragLock,
    p: DrawingPrimitive.RectanglePrimitive?,
    pfoEdgeIndex: Int
): DrawingPrimitive.RectanglePrimitive? {
    lock.cornerIdx = null; lock.rotSigned = null
    lock.normalLockX = 0f; lock.normalLockY = 0f
    if (p == null) return null
    val edgeIdx = intArrayOf(0, 2, 3, 1)[pfoEdgeIndex.coerceIn(0, 3)]
    // 规范化存储顺序为 [TL,TR,BR,BL]（仅顺序；几何不变）
    val normalized = p.normalizedCorners()
    val normP = if (normalized.size == 4) p.copy(corners = normalized) else p
    lock.cornerIdx = intArrayOf(edgeIdx, (edgeIdx + 1) % 4)
    val lnx: Float; val lny: Float
    when (edgeIdx) {
        0 -> { lnx = 0f; lny = -1f }
        1 -> { lnx = 1f; lny = 0f }
        2 -> { lnx = 0f; lny = 1f }
        else -> { lnx = -1f; lny = 0f }
    }
    val rot = p.rotation
    if (abs(rot) < 0.001f) {
        lock.normalLockX = lnx; lock.normalLockY = lny
    } else {
        // 世界外法向 = R(rot)·局部法向
        val cosP = cos(rot); val sinP = sin(rot)
        lock.normalLockX = lnx * cosP - lny * sinP
        lock.normalLockY = lnx * sinP + lny * cosP
        // 带符号状态：[cAx, cAy, hxSig, hySig]（hxSig/hySig 允许负=翻转）
        val xs = normalized.map { it.x }; val ys = normalized.map { it.y }
        val cAx = (xs.min() + xs.max()) / 2f; val cAy = (ys.min() + ys.max()) / 2f
        val hx0 = (xs.max() - xs.min()) / 2f; val hy0 = (ys.max() - ys.min()) / 2f
        val hxSig = if (edgeIdx == 3) -hx0 else hx0
        val hySig = if (edgeIdx == 0) -hy0 else hy0
        lock.rotSigned = floatArrayOf(cAx, cAy, hxSig, hySig)
        lock.rotLocalNx = lnx; lock.rotLocalNy = lny
    }
    return normP
}

/** 拖动帧：按锁定状态应用位移（未旋转=固定两点直移；旋转=带符号量累加，保轴对齐不变量）。 */
internal fun applyLockedRectDrag(
    lock: RectDragLock,
    p: DrawingPrimitive.RectanglePrimitive,
    pfoEdgeIndex: Int,
    amount: Float
): DrawingPrimitive.RectanglePrimitive {
    val pair = lock.cornerIdx
    if (pair == null) {
        // 锁定不可用（非单选/异常）：退回原路径保底
        val edgeIdx = intArrayOf(0, 2, 3, 1)[pfoEdgeIndex.coerceIn(0, 3)]
        return p.dragEdge(edgeIdx, amount)
    }
    val rotStat = lock.rotSigned
    if (rotStat == null) {
        // 未旋转：锁定两点沿首帧法向移动（允许交叉=负宽翻转，边身份持续）
        val nc = p.corners.toMutableList()
        if (nc.size == 4) {
            val nx = lock.normalLockX; val ny = lock.normalLockY
            for (k in pair) {
                val pt = nc[k]
                nc[k] = Point2D(pt.x + nx * amount, pt.y + ny * amount)
            }
        }
        return p.copy(corners = nc)
    }
    // 旋转：边沿世界法向移 amount ⇔ 局部系：中心 += nLocal·(amount/2)；带符号半宽 += amount/2
    val half = amount / 2f
    val cAx = rotStat[0] + lock.rotLocalNx * half
    val cAy = rotStat[1] + lock.rotLocalNy * half
    val hx = rotStat[2] + (if (lock.rotLocalNx != 0f) half else 0f)
    val hy = rotStat[3] + (if (lock.rotLocalNy != 0f) half else 0f)
    lock.rotSigned = floatArrayOf(cAx, cAy, hx, hy)
    return p.copy(corners = listOf(
        Point2D(cAx - hx, cAy - hy), Point2D(cAx + hx, cAy - hy),
        Point2D(cAx + hx, cAy + hy), Point2D(cAx - hx, cAy + hy)
    ))
}

/** 被拖边中点（世界坐标），供 PFO 让被拖手柄跟随该边；非矩形/角点异常返回 null。 */
internal fun rectDragEdgeHandleWorld(lock: RectDragLock, prim: DrawingPrimitive?): Point2D? {
    val p = prim as? DrawingPrimitive.RectanglePrimitive
    if (p == null || p.corners.size != 4) return null
    val rot = p.rotation
    if (abs(rot) < 0.001f) {
        val pair = lock.cornerIdx ?: return null
        val a = p.corners[pair[0]]; val b = p.corners[pair[1]]
        return Point2D((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }
    val s = lock.rotSigned ?: return null
    // 被拖边中点（局部）：拖 x 轴边 → (cAx+hxSig, cAy)；拖 y 轴边 → (cAx, cAy+hySig)
    val mx = if (lock.rotLocalNx != 0f) s[0] + s[2] else s[0]
    val my = if (lock.rotLocalNy != 0f) s[1] + s[3] else s[1]
    val cosP = cos(rot); val sinP = sin(rot)
    val dx = mx - s[0]; val dy = my - s[1]
    return Point2D(s[0] + dx * cosP - dy * sinP, s[1] + dx * sinP + dy * cosP)
}

/** 圆/椭圆被拖顶点（带符号半径）：拉过圆心时手柄连续穿过、不跳对面。 */
internal fun circleDragHandleWorld(p: DrawingPrimitive.CirclePrimitive, pfoEdgeIndex: Int): Point2D {
    val ci = pfoEdgeIndex.coerceIn(0, 3)
    return when (ci) {
        0 -> Point2D(p.centerX, p.centerY - p.rawRadiusY)
        1 -> Point2D(p.centerX, p.centerY + p.rawRadiusY)
        2 -> Point2D(p.centerX - p.rawRadiusX, p.centerY)
        else -> Point2D(p.centerX + p.rawRadiusX, p.centerY)
    }
}

// ═══════════════════════════════════════════════════════════
//  直线端点拖拽（选择态）
// ═══════════════════════════════════════════════════════════

/**
 * 拖直线端点：另一端固定，零长保护（两端距离小于 [minLen] 不写回）。
 * 返回 null = 未触发改写（零长保护），调用方保持原图元不动。
 */
internal fun dragLineEndpoint(
    p: DrawingPrimitive.LinePrimitive,
    isStart: Boolean,
    x: Float,
    y: Float,
    minLen: Float
): DrawingPrimitive.LinePrimitive? {
    val fixedX = if (isStart) p.endX else p.startX
    val fixedY = if (isStart) p.endY else p.startY
    val ddx = x - fixedX; val ddy = y - fixedY
    if (ddx * ddx + ddy * ddy < minLen * minLen) return null
    return if (isStart) p.copy(startX = x, startY = y) else p.copy(endX = x, endY = y)
}

// ═══════════════════════════════════════════════════════════
//  圆弧手柄（主画布 / 块编辑器 / ArcEditOverlay 共用）
// ═══════════════════════════════════════════════════════════

/** 圆弧三个手柄的存储坐标（世界坐标，未含 pendingEdit offset）：端点 A/B + 弧上中点 M。 */
internal data class ArcHandlePoints(
    val start: Point2D,
    val mid: Point2D,
    val end: Point2D
)

/** 圆弧手柄世界点：端点 A=P(startAngle)、弧中点 M=P(start+sweep/2)、端点 B=P(start+sweep)。 */
internal fun arcHandlePoints(p: DrawingPrimitive.ArcPrimitive): ArcHandlePoints {
    val spec = p.toArcSpec()
    return ArcHandlePoints(
        start = ArcMath.startPoint(spec),
        mid = ArcMath.midPoint(spec),
        end = ArcMath.endPoint(spec)
    )
}

/**
 * 拖圆弧端点（正圆弧）：保持包含角（bulge）与另一端固定，返回新图元（保留样式字段）。
 * 弦长小于 [minChord] 或非正圆弧返回 null（保持上一有效帧）。
 */
internal fun dragSelectedArcEndpoint(
    p: DrawingPrimitive.ArcPrimitive,
    isStart: Boolean,
    x: Float,
    y: Float,
    minChord: Float
): DrawingPrimitive.ArcPrimitive? {
    val out = ArcMath.dragArcEndpoint(p.toArcSpec(), isStart, x, y, minChord) ?: return null
    return p.copy(
        centerX = out.centerX, centerY = out.centerY,
        rx = out.rx, ry = out.ry, rotation = out.rotation,
        startAngle = out.startAngle, sweepAngle = out.sweepAngle
    )
}

/**
 * 拖圆弧弧中点手柄（正圆弧）：两端点固定、中垂线投影改半径/曲率（含死区翻面与 Δ_max 限幅），
 * 返回新图元（保留样式字段）；非法/非正圆弧返回 null。
 */
internal fun dragSelectedArcMidHandle(
    p: DrawingPrimitive.ArcPrimitive,
    x: Float,
    y: Float,
    minSagitta: Float,
    maxSweep: Float = ARC_MAX_HANDLE_SWEEP,
    minChord: Float = 1e-3f
): DrawingPrimitive.ArcPrimitive? {
    val out = ArcMath.dragArcMidHandle(p.toArcSpec(), x, y, minSagitta, maxSweep, minChord) ?: return null
    return p.copy(
        centerX = out.centerX, centerY = out.centerY,
        rx = out.rx, ry = out.ry, rotation = out.rotation,
        startAngle = out.startAngle, sweepAngle = out.sweepAngle
    )
}

/**
 * 新建/端点拖拽共用最小弦长世界值：`max(8, 12dp/canvasScale)`。
 * [density] 为 Android displayMetrics.density（dp→px 倍数）；遮罩层与 VM 同口径。
 */
internal fun arcMinChordWorld(canvasScale: Float, density: Float): Float {
    val cs = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    val dpWorld = if (density.isFinite() && density > 0f) 12f * density / cs else 0f
    return maxOf(8f, dpWorld)
}

/** 创建期点按/拖拽判定阈值（屏幕 3dp 折算世界单位）。 */
internal fun arcTapSlopWorld(canvasScale: Float, density: Float): Float {
    val cs = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    return if (density.isFinite() && density > 0f) 3f * density / cs else 0f
}

/** 单选圆弧是否可走 ArcEditOverlay：仅正圆弧（非完整脏整圆）；椭圆弧/整圆走通用 PFO。 */
internal fun isArcHandleEditable(p: DrawingPrimitive?): Boolean {
    if (p !is DrawingPrimitive.ArcPrimitive) return false
    return ArcMath.isCircular(p.rx, p.ry) && !ArcMath.isFullTurn(p.toArcSpec())
}

/**
 * 选区中点手柄隐藏口径：修字/数字整组、选区包含任意 Arc（椭圆弧 P0 禁非等比中点缩放），
 * 或单选多段线。
 */
internal fun hideMidpointsForSelection(
    primitives: List<DrawingPrimitive>,
    indices: Set<Int>
): Boolean {
    if (indices.isEmpty()) return false
    if (indices.any { primitives.getOrNull(it) is DrawingPrimitive.ArcPrimitive }) return true
    val single = indices.singleOrNull()
    if (single != null && primitives.getOrNull(single) is DrawingPrimitive.PolylinePrimitive) return true
    return indices.all { i ->
        val p = primitives.getOrNull(i)
        p is DrawingPrimitive.TextPrimitive || p is DrawingPrimitive.NumberLabelPrimitive
    }
}

// ═══════════════════════════════════════════════════════════
//  松手烘焙
// ═══════════════════════════════════════════════════════════

/** 烘焙结果：[baked] 只含需要改写的索引；[rotation]=null 表示由调用方按新图元重算选框角。 */
internal data class SelectionBakeResult(
    val baked: Map<Int, DrawingPrimitive>,
    val bounds: Bounds?,
    val rotation: Float?
)

/**
 * 松手烘焙：把 selOffset/selScale/selRotation 折进图元（PendingEdit.applyTransform 口径），
 * 并把选框 bounds 同步折算（旋转仍由选框 rotation 承担，不动 bounds）。
 * [rectMidpointActive]=矩形中点拖已直接烘焙角点，跳过快照回烘焙（否则会把角点改动退回）。
 */
internal fun bakeSelectionTransform(
    session: SelectionTransformSnapshot?,
    sel: SelectionState,
    rectMidpointActive: Boolean
): SelectionBakeResult {
    val baked = LinkedHashMap<Int, DrawingPrimitive>()
    if (session != null && sel.isTransforming && !rectMidpointActive) {
        val bakeEdit = PendingEdit(
            active = true,
            rotation = sel.rotation - session.startRotation,
            scaleX = if (session.startScaleX != 0f) sel.selScaleX / session.startScaleX else 1f,
            scaleY = if (session.startScaleY != 0f) sel.selScaleY / session.startScaleY else 1f,
            offsetX = sel.selOffsetX - session.startOffsetX,
            offsetY = sel.selOffsetY - session.startOffsetY,
            bounds = sel.bounds,
            pivotX = sel.bounds?.let { (it.minX + it.maxX) / 2f } ?: 0f,
            pivotY = sel.bounds?.let { (it.minY + it.maxY) / 2f } ?: 0f
        )
        for (i in sel.selectedIndices) {
            val p = session.snapshot[i] ?: continue
            baked[i] = p.applyTransform(bakeEdit)
        }
    }
    // 平移/缩放已烘焙进基元，bounds 必须同步缩放+平移（旋转仍由选框 rotation 承担，不动 bounds），
    // 否则 selScale/selOffset 清零后选框停留在旧尺寸/旧位置，多次缩放后图形超出 PFO
    val bakedDx = if (session != null) sel.selOffsetX - session.startOffsetX else 0f
    val bakedDy = if (session != null) sel.selOffsetY - session.startOffsetY else 0f
    val bakedSx = if (session != null && session.startScaleX != 0f) sel.selScaleX / session.startScaleX else 1f
    val bakedSy = if (session != null && session.startScaleY != 0f) sel.selScaleY / session.startScaleY else 1f
    val shiftedBounds = sel.bounds?.let {
        if (bakedDx != 0f || bakedDy != 0f || bakedSx != 1f || bakedSy != 1f) {
            val pcx = (it.minX + it.maxX) / 2f; val pcy = (it.minY + it.maxY) / 2f
            val hx = (it.maxX - it.minX) / 2f * bakedSx
            val hy = (it.maxY - it.minY) / 2f * bakedSy
            Bounds(pcx - hx + bakedDx, pcy - hy + bakedDy, pcx + hx + bakedDx, pcy + hy + bakedDy)
        } else it
    }
    return SelectionBakeResult(
        baked = baked,
        bounds = shiftedBounds,
        // 松手后保留累积旋转让选框保持朝向；本次没有任何变换时退回按图元重算
        rotation = if (sel.isTransforming) sel.rotation else null
    )
}

// ═══════════════════════════════════════════════════════════
//  方向键微调：撤销合并窗口
// ═══════════════════════════════════════════════════════════

/** 连续微调合并为一条撤销：距上次微调超过 [windowMs] 才需要新压一条撤销快照。 */
internal class NudgeUndoGate(private val windowMs: Long = 700L) {
    private var lastTime = 0L

    /** 返回 true = 本次应压撤销快照。 */
    fun shouldPushUndo(now: Long = System.currentTimeMillis()): Boolean {
        val push = now - lastTime > windowMs
        lastTime = now
        return push
    }

    fun reset() { lastTime = 0L }
}

/** 选中框按位移整体平移（微调后 bounds 跟随，initialBounds 作废）。 */
internal fun Bounds?.shiftedBy(dx: Float, dy: Float): Bounds? =
    this?.let { Bounds(it.minX + dx, it.minY + dy, it.maxX + dx, it.maxY + dy) }

/** 两点包围盒（图元 computeBounds 输出 [minX,minY,maxX,maxY] 的并集用）。 */
internal fun boundsOf(points: FloatArray?): Bounds? {
    if (points == null || points.size < 4) return null
    val minX = minOf(points[0], points[2]); val maxX = maxOf(points[0], points[2])
    val minY = minOf(points[1], points[3]); val maxY = maxOf(points[1], points[3])
    return Bounds(minX, minY, maxX, maxY)
}

/** 一组索引的局部 AABB 并集（矩形中点拖后重算选框用，与主画布同口径）。 */
internal fun unionLocalBounds(primitives: List<DrawingPrimitive>, indices: Set<Int>): Bounds? {
    val allXs = mutableListOf<Float>(); val allYs = mutableListOf<Float>()
    for (idx in indices) {
        val p = primitives.getOrNull(idx) ?: continue
        val b = p.computeBounds(null) ?: continue
        allXs.add(b[0]); allXs.add(b[2]); allYs.add(b[1]); allYs.add(b[3])
    }
    if (allXs.isEmpty()) return null
    return Bounds(allXs.min(), allYs.min(), allXs.max(), allYs.max())
}

/** 屏幕等效长度（px）折算到世界单位：世界 = px / 画布缩放。 */
internal fun screenLenToWorld(px: Float, canvasScale: Float): Float =
    px / canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)

// ═══════════════════════════════════════════════════════════
//  字号范围（按视图缩放折算）
// ═══════════════════════════════════════════════════════════

/** 字号滑块 1 级对应的屏幕高度。 */
internal const val FONT_SCREEN_MIN_PX = 6f
/** 字号滑块 100 级对应的屏幕高度（px）。1:1 缩放时即 6~600 世界单位。 */
internal const val FONT_SCREEN_MAX_PX = 600f

/**
 * 世界字号绝对上限（仅防数值退化，不是交互范围）。
 *
 * 交互范围由 fontSizeRangeFor(缩放) 决定；这里必须 ≥ 滑块最大档对应的世界字号
 * （FONT_SCREEN_MAX_PX / CANVAS_SCALE_MIN = 600 / 0.0003 = 200 万），
 * 否则大画布下调到滑块 100 级再缩放，会被这层压回 5000。
 */
internal const val FONT_WORLD_MAX_ABS = 2_000_000f

/** 世界字号绝对下限（与 [FONT_WORLD_MAX_ABS] 成对，ViewModel 写入时同口径 clamp）。 */
internal const val FONT_WORLD_MIN_ABS = 1f

/**
 * 屏幕高度意义上的合理字号区间（世界单位），**只作新建图元的安全网**，不是滑块交互范围。
 *
 * 1 级≈屏幕 6px、100 级≈屏幕 600px——挡的是「大图里调出的超大字号被带到小缩放下新建」
 * 这类会让 Skia 按百万像素排版的场景。
 */
internal fun fontSizeRangeFor(canvasScale: Float): ClosedFloatingPointRange<Float> {
    val s = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    return (FONT_SCREEN_MIN_PX / s)..(FONT_SCREEN_MAX_PX / s)
}

/**
 * 字号滑块的取值范围：以 [anchor]（选中元素/工具默认的下次字号）为中心，上下各一个数量级。
 *
 * 为什么不用「按视图缩放折算绝对世界字号」：字号是**世界单位的持久属性**，而视图缩放是临时的。
 * 两者坐标系不同，一旦折算就会冲突——
 *   · DXF 导入的存量文字（世界 3.7k）会全部落在折算后的滑块范围（18.3k~183万）之外，
 *     拇指贴最左，轻点一下轨道直接把字号写成 18333，4.87 倍跳变且改不回来；
 *   · 在大图里把字号拖到 200 万（屏幕上确实是 600px，合理），切回 1:1 新建文字就直接生成
 *     200 万字号的图元，paint.textSize=260 万，Skia 必然 OOM。
 * 以「当前字号」为基准的相对区间既不受坐标系影响，也不会跨缩放泄漏：
 * 滑块永远表示「相对这个元素要放大/缩小多少」，1 级=1/10 倍、100 级=10 倍、中间恒定回弹。
 */
internal fun fontRangeAround(anchor: Float): ClosedFloatingPointRange<Float> {
    // 下限保护：字号为 0/极小（畸形文件）时不至于得到 0 宽区间
    val a = if (anchor.isFinite() && anchor > 1e-3f) anchor else 1f
    return (a / 10f)..(a * 10f)
}

/**
 * 世界字号收口到 [FONT_WORLD_MIN_ABS]..[FONT_WORLD_MAX_ABS]。
 *
 * 与 ViewModel 写入时的 `coerceIn(1f, FONT_WORLD_MAX_ABS)` 同口径，供纯逻辑层与 UI 共用：
 * NaN/过小归一到下限 1，超过上限（含 +Inf）归一到 2,000,000，其余原样返回。
 */
internal fun clampFontWorldSize(fontSize: Float): Float {
    if (fontSize.isNaN()) return FONT_WORLD_MIN_ABS
    return fontSize.coerceIn(FONT_WORLD_MIN_ABS, FONT_WORLD_MAX_ABS)
}

/**
 * 字号滑块的取值范围：与 [blockScaleRangeAround] 同口径——先收口锚点，再把相对区间收口到
 * 世界字号合法区间 [FONT_WORLD_MIN_ABS]..[FONT_WORLD_MAX_ABS]。
 *
 * [fontRangeAround] 本身不做绝对收口：锚点 > 20 万时上限（锚点×10）会超过 200 万，
 * 滑轨对应区间会被写入侧 clamp 压死（拖到死区、显示与写入值不一致）；锚点 < 10 时下限 < 1 同理。
 * 普通锚点（10..200000）收口后与原 [fontRangeAround] 完全一致。
 */
internal fun fontSliderRangeAround(anchor: Float): ClosedFloatingPointRange<Float> {
    val a = clampFontWorldSize(anchor)
    val raw = fontRangeAround(a)
    return maxOf(FONT_WORLD_MIN_ABS, raw.start)..minOf(FONT_WORLD_MAX_ABS, raw.endInclusive)
}

/**
 * 对数滑块：值 → 0..1 的位置（[CompactSlider] `logarithmic = true` 的 fraction 口径）。
 *
 * 公式 log10(value/lo) / log10(hi/lo)；范围非法（非有限、lo ≤ 0、hi ≤ lo）或值非法
 * （非有限，含 NaN）安全返回 0，结果再 coerce 到 0..1。
 */
internal fun logSliderFraction(value: Float, range: ClosedFloatingPointRange<Float>): Float {
    val lo = range.start
    val hi = range.endInclusive
    if (!lo.isFinite() || !hi.isFinite() || lo <= 0f || hi <= lo) return 0f
    if (!value.isFinite()) return 0f
    val span = kotlin.math.log10((hi / lo).toDouble())
    if (!span.isFinite() || span <= 0.0) return 0f
    val v = value.coerceIn(lo, hi)
    val num = kotlin.math.log10((v / lo).toDouble())
    val out = (num / span).toFloat()
    return if (out.isFinite()) out.coerceIn(0f, 1f) else 0f
}

/**
 * 对数滑块：[logSliderFraction] 的逆运算（fraction → 值）。
 *
 * 公式 lo × 10^(fraction × log10(hi/lo))，结果 coerceIn(lo, hi)；
 * 范围非法时返回 lo，fraction 非法（NaN/±Inf）按 0 处理。
 */
internal fun logSliderValue(fraction: Float, range: ClosedFloatingPointRange<Float>): Float {
    val lo = range.start
    val hi = range.endInclusive
    if (!lo.isFinite() || !hi.isFinite() || lo <= 0f || hi <= lo) return lo
    val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val span = kotlin.math.log10((hi / lo).toDouble())
    if (!span.isFinite() || span <= 0.0) return lo
    val v = (lo * Math.pow(10.0, f * span)).toFloat()
    return if (v.isFinite()) v.coerceIn(lo, hi) else hi
}

/** 把「基准字号 × 缩放比例」收进相对区间——待确认/选中元素的实时预览用。 */
internal fun clampToRelativeFontRange(baseFontSize: Float, factor: Float): Float {
    if (!baseFontSize.isFinite() || baseFontSize <= 0f) return baseFontSize
    val f = if (factor.isFinite()) factor else 1f
    val r = fontRangeAround(baseFontSize)
    return (baseFontSize * f).coerceIn(r.start, r.endInclusive)
}

/**
 * 滑块档位 1~100：对数刻度下 [fontSize] 在 [range] 中的位置。
 *
 * 区间是「基准字号 ±一个数量级」，用对数刻度才能让基准恰好落在 50：
 * 线性刻度在 1:10 区间里基准位于 9.1%，看起来像「已经很接近最小」，手感是错的。
 */
internal fun fontLevelInRange(
    fontSize: Float,
    range: ClosedFloatingPointRange<Float>,
): Int {
    val lo = range.start
    val hi = range.endInclusive
    if (!lo.isFinite() || !hi.isFinite() || lo <= 0f || hi <= lo) return 50
    val cur = if (fontSize.isFinite() && fontSize > 0f) fontSize else lo
    // 与 fontFromLevel 严格互逆：同样分两段，1 / 50 / 100 三点精确对应。
    val mid = kotlin.math.sqrt(lo.toDouble() * hi.toDouble()).toFloat()
    val v = cur.coerceIn(lo, hi)
    val level = if (v <= mid) {
        val t = kotlin.math.log10((v / lo).toDouble()) / kotlin.math.log10((mid / lo).toDouble())
        1.0 + t.coerceIn(0.0, 1.0) * 49.0
    } else {
        val t = kotlin.math.log10((v / mid).toDouble()) / kotlin.math.log10((hi / mid).toDouble())
        50.0 + t.coerceIn(0.0, 1.0) * 50.0
    }
    return level.toInt().coerceIn(1, 100)
}

/**
 * 档位 → 字号（[fontLevelInRange] 的逆运算，供滑块对数拖动使用）。
 *
 * 拖动时按档位换算回字号，保证「拖到 50 = 基准字号」「拖到 1 = 1/10」「拖到 100 = 10 倍」，
 * 且每档在对数尺度上等距（不会出现小字号区拖一格跳很多、大字号区拖一格没反应）。
 */
internal fun fontFromLevel(level: Int, range: ClosedFloatingPointRange<Float>): Float {
    val lo = range.start
    val hi = range.endInclusive
    if (!lo.isFinite() || !hi.isFinite() || lo <= 0f || hi <= lo) return lo
    // 两段各自线性（对数域），保证 1 / 50 / 100 三个点**精确**落位：
    //   1 = 下限（锚点的 1/10）、50 = 锚点本身、100 = 上限（锚点的 10 倍）。
    // 单段 (level-1)/99 会让 50 落在锚点的 0.977 倍——拖回中间回不到原字号；
    // (level-0.5)/99 则两端落不到边界。分两段是唯一同时满足三点的写法。
    val mid = kotlin.math.sqrt(lo.toDouble() * hi.toDouble()).toFloat()   // 锚点 = 几何中点
    val lv = level.coerceIn(1, 100)
    return if (lv <= 50) {
        val t = (lv - 1) / 49.0
        (lo * Math.pow((mid / lo).toDouble(), t)).toFloat()
    } else {
        val t = (lv - 50) / 50.0
        (mid * Math.pow((hi / mid).toDouble(), t)).toFloat()
    }
}

/**
 * 新建图元时的字号收口：把「上次用的字号」投影到当前缩放合理区间。
 *
 * [fontSizeRangeFor] 仍保留这个**单一用途**：防止在大图（0.0003 缩放）里调出的超大字号
 * 被带到小缩放下新建（世界单位不变但屏幕高度暴增 → OOM）。它不是交互范围，只是安全网。
 */
internal fun clampFontSizeForNewPrimitive(fontSize: Float, canvasScale: Float): Float {
    val r = fontSizeRangeFor(canvasScale)
    return if (fontSize.isFinite()) fontSize.coerceIn(r.start, r.endInclusive) else r.start
}


// ═══════════════════════════════════════════════════════════
//  画布缩放上下限（主画布 / 块编辑器 / DXF 导入共用一份）
// ═══════════════════════════════════════════════════════════

/**
 * 画布最小缩放。取值依据：CAD 原图跨度可达数百万图纸单位
 * （一张建筑平面图跨度约 305 万单位），1080 像素屏要装下全图需要约 0.00035；
 * 取 0.0003 留出余量。低于此值 Float 精度仍足够（世界坐标 × 缩放后仍在 1e3 量级）。
 */
internal const val CANVAS_SCALE_MIN = 0.0003f

/** 画布最大缩放。 */
internal const val CANVAS_SCALE_MAX = 50f

// ═══════════════════════════════════════════════════════════
//  图块插入缩放（按视口折算）
// ═══════════════════════════════════════════════════════════

/** 插入后块内容占视口短边的目标比例（横竖屏/平板自适应）。 */
internal const val BLOCK_INSERT_SCREEN_FRACTION = 0.12f

/** 块 scale 绝对下限（仅防数值退化，不是交互范围）。 */
internal const val BLOCK_SCALE_MIN_ABS = 1e-4f

/**
 * 块 scale 绝对上限（仅防数值退化）。
 * 必须覆盖最小缩放下按视口插入的极值：短边 1080px × 0.24 / 0.0003 ≈ 86.4 万世界单位，
 * 块内容仅 1 单位时需 scale ≈ 86 万，故取 1e6 留余量。
 */
internal const val BLOCK_SCALE_MAX_ABS = 1e6f

/**
 * 插入块时的初始缩放：让块内容在屏幕上恒占短边约 [BLOCK_INSERT_SCREEN_FRACTION]。
 *
 * 旧实现写死 5×，在 0.0003 缩放下 1000 单位的块只有 1.5px（看不见），
 * 在 1:1 下遇到大块又撑出屏幕。这里与字号新建安全网同口径：
 * 目标世界尺寸 = 目标屏幕像素 / canvasScale，再除以块内容世界尺寸。
 *
 * 空块/畸形输入回退到内容宽高 100（对应旧占位框 ±50）与 scale 5×。
 */
internal fun blockInsertScaleFor(
    contentW: Float,
    contentH: Float,
    screenW: Float,
    screenH: Float,
    canvasScale: Float,
): Float {
    val short = minOf(screenW, screenH).takeIf { it.isFinite() && it > 0f } ?: 1080f
    val targetWorld = screenLenToWorld(short * BLOCK_INSERT_SCREEN_FRACTION, canvasScale)
    val base = maxOf(contentW, contentH).takeIf { it.isFinite() && it > 0f } ?: 100f
    val s = targetWorld / base
    return if (s.isFinite()) s.coerceIn(BLOCK_SCALE_MIN_ABS, BLOCK_SCALE_MAX_ABS) else 5f
}

/**
 * 块 scale 滑块的取值范围：以当前 scale 为锚点，上下各一个数量级。
 *
 * 与字号滑块同口径——scale 是持久属性，按视图折算会跨缩放泄漏；
 * 以自身为中心的区间在任何缩放下都稳定，且不会出现「超过 500× 被压死」。
 */
internal fun blockScaleRangeAround(anchor: Float): ClosedFloatingPointRange<Float> {
    val a = if (anchor.isFinite() && anchor > 0f)
        anchor.coerceIn(BLOCK_SCALE_MIN_ABS, BLOCK_SCALE_MAX_ABS) else 1f
    return (a / 10f).coerceAtLeast(BLOCK_SCALE_MIN_ABS)..(a * 10f).coerceAtMost(BLOCK_SCALE_MAX_ABS)
}

/** 距离（供调用方判断小量位移），与主画布同式。 */
internal fun lenOf(dx: Float, dy: Float): Float {
    if (dx == 0f && dy == 0f) return 0f
    return sqrt(dx * dx + dy * dy)
}

/** 选中框旋转角：单选取图元自身旋转，多选/空选 0（主画布 computeSelectionRotation 口径）。 */
internal fun intrinsicRotationOf(primitives: List<DrawingPrimitive>, indices: Set<Int>): Float {
    if (indices.size != 1) return 0f
    return primitives.getOrNull(indices.first())?.intrinsicRotation ?: 0f
}
