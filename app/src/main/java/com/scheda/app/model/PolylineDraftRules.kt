package com.scheda.app.model

import kotlin.math.abs
import kotlin.math.hypot

/**
 * 多段线创建草稿的纯 JVM 判定规则。
 *
 * 所有阈值都以屏幕 dp 为单位、按当前画布缩放与屏幕密度折算成世界单位；
 * 判定本身只依赖传入值，便于 VM 直接执行与单测覆盖。
 */
data class PolylineDraftVisual(
    /** 已定草稿顶点（世界坐标）。 */
    val points: List<Point2D>,
    /** 当前候选点（仅按下期间非 null）。 */
    val cursor: Point2D?,
    /** 当前吸附命中（闭合/轴锁时强制 null）。 */
    val snap: SnapResult?,
    /** 候选点是否落在首点闭合半径内。 */
    val closeHot: Boolean
)

object PolylineDraftRules {

    const val DOUBLE_TAP_WINDOW_MS = 350L
    /** 超过该顶点数隐藏顶点/加点手柄，退回通用 PFO。 */
    const val HANDLE_MAX_VERTICES = 50

    /** 世界单位阈值（全部由屏幕 dp ÷ canvasScale 折算）。 */
    data class Thresholds(
        val tapSlop: Float,
        val closeSlop: Float,
        val minSeg: Float,
        val vertexEnter: Float,
        val vertexExit: Float,
        val edgeEnter: Float,
        val edgeExit: Float,
        val doubleTapMs: Long = DOUBLE_TAP_WINDOW_MS
    )

    /** 候选点解析结果：闭合优先于轴锁，轴锁优先于吸附，吸附优先于自由 raw。 */
    data class ResolvedCandidate(
        val point: Point2D,
        val closeHot: Boolean,
        val axisLocked: Boolean,
        val snap: SnapResult?
    )

    enum class Action {
        /** 首笔：至少确定首点；secondPoint 非空时同一次拖动确定第二点。 */
        StartFirst,
        /** 追加候选点为新顶点。 */
        AppendVertex,
        /** 点首点闭合（≥3 点）。 */
        CloseAndFinish,
        /** 点末点/双击/完成结束为开放多段线（≥2 点）。 */
        FinishOpen,
        /** 本次落点忽略（太近/不足点数等），不追加、不结束。 */
        Ignore
    }

    data class Decision(
        val action: Action,
        /** StartFirst：首顶点。 */
        val firstPoint: Point2D? = null,
        /** StartFirst：拖动足够远时同手势确定的第二顶点，否则 null。 */
        val secondPoint: Point2D? = null,
        /** AppendVertex / 结束落点。 */
        val point: Point2D? = null
    )

    fun distance(a: Point2D, b: Point2D): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    private fun dpWorld(dp: Float, canvasScale: Float, density: Float): Float {
        val cs = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
        val d = if (density.isFinite() && density > 0f) density else 0f
        return dp * d / cs
    }

    /**
     * 计算创建/编辑阈值（世界单位）：
     * tapSlop 3dp；closeSlop 18dp；minSeg=max(6dp, arcMinChordWorld=max(8,12dp/cs))；
     * 吸附顶点 18/26dp、边 14/20dp；双击窗口 350ms。
     */
    fun thresholds(canvasScale: Float, density: Float): Thresholds {
        val cs = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
        val d = if (density.isFinite() && density > 0f) density else 0f
        val tapSlop = if (d > 0f) arcTapSlopWorld(cs, d) else 0f
        return Thresholds(
            tapSlop = tapSlop,
            closeSlop = dpWorld(18f, cs, d),
            minSeg = maxOf(dpWorld(6f, cs, d), arcMinChordWorld(cs, d)),
            vertexEnter = dpWorld(18f, cs, d),
            vertexExit = dpWorld(26f, cs, d),
            edgeEnter = dpWorld(14f, cs, d),
            edgeExit = dpWorld(20f, cs, d),
            doubleTapMs = DOUBLE_TAP_WINDOW_MS
        )
    }

    /** 创建期端点级/边级吸附阈值（世界单位），供 VM 直接传 LineSnap.snap。 */
    fun snapThresholds(canvasScale: Float, density: Float): FloatArray {
        val t = thresholds(canvasScale, density)
        return floatArrayOf(t.vertexEnter, t.vertexExit, t.edgeEnter, t.edgeExit)
    }

    /** 顶点手柄热区半径（设计按 40dp 屏幕热区口径；用于 VM endSelection 事件穿透早退）。 */
    fun vertexHitRadiusWorld(canvasScale: Float, density: Float): Float =
        dpWorld(40f, canvasScale, density)

    /** 段中点「+」手柄热区半径（24dp 屏幕热区口径）。 */
    fun midpointHitRadiusWorld(canvasScale: Float, density: Float): Float =
        dpWorld(24f, canvasScale, density)

    /** 顶点数是否允许显示顶点/「+」编辑手柄（>50 退回 PFO）。 */
    fun showsVertexHandles(vertexCount: Int): Boolean =
        vertexCount in 2..HANDLE_MAX_VERTICES

    /** 候选是否落入首点闭合半径（仅 ≥3 点时可闭合）。 */
    fun isCloseHot(draft: List<Point2D>, candidate: Point2D, closeSlop: Float): Boolean =
        draft.size >= 3 && distance(candidate, draft.first()) <= closeSlop

    /**
     * 候选点解析：
     * 1. 闭合优先：draftSize≥3 且 raw 距首点 ≤ closeSlop → 候选=首点，closeHot=true，snap=null；
     * 2. 轴锁：axisLock 且 lastDraft 非空 → 以 lastDraft 为起点锁水平/垂直，snap=null；
     * 3. 吸附：snapHit 非空 → 候选=吸附点；
     * 4. 否则 raw。
     */
    fun resolveCandidate(
        raw: Point2D,
        draftFirst: Point2D?,
        draftSize: Int,
        lastDraft: Point2D?,
        axisLock: Boolean,
        snapHit: SnapResult?,
        thresholds: Thresholds
    ): ResolvedCandidate {
        if (draftFirst != null && draftSize >= 3 &&
            distance(raw, draftFirst) <= thresholds.closeSlop
        ) {
            return ResolvedCandidate(draftFirst, closeHot = true, axisLocked = false, snap = null)
        }
        if (axisLock && lastDraft != null) {
            val dx = raw.x - lastDraft.x
            val dy = raw.y - lastDraft.y
            val point = if (abs(dx) >= abs(dy)) {
                Point2D(raw.x, lastDraft.y)
            } else {
                Point2D(lastDraft.x, raw.y)
            }
            return ResolvedCandidate(point, closeHot = false, axisLocked = true, snap = null)
        }
        if (snapHit != null) {
            return ResolvedCandidate(
                Point2D(snapHit.x, snapHit.y),
                closeHot = false,
                axisLocked = false,
                snap = snapHit
            )
        }
        return ResolvedCandidate(raw, closeHot = false, axisLocked = false, snap = null)
    }

    /**
     * 首笔判定：按下点=首顶点；若按下→抬起位移 ≥ tapSlop 且首末距离 ≥ minSeg，
     * 同一次手势再确定第二顶点；否则只留首顶点。
     */
    fun decideStart(
        down: Point2D,
        current: Point2D,
        firstResolved: Point2D,
        secondResolved: Point2D?,
        thresholds: Thresholds
    ): Decision {
        if (distance(down, current) < thresholds.tapSlop) {
            return Decision(Action.StartFirst, firstPoint = firstResolved, secondPoint = null)
        }
        val second = secondResolved?.takeIf {
            distance(firstResolved, it) >= thresholds.minSeg
        }
        return Decision(Action.StartFirst, firstPoint = firstResolved, secondPoint = second)
    }

    /** 双击判定：候选距上次落点 ≤ closeSlop 且时间差在 [0, doubleTapMs] 内。 */
    fun isDoubleTap(
        now: Long,
        lastCommitAt: Long,
        candidate: Point2D,
        lastCommitPoint: Point2D,
        closeSlop: Float,
        doubleTapMs: Long
    ): Boolean {
        if (now < lastCommitAt || now - lastCommitAt > doubleTapMs) return false
        return distance(candidate, lastCommitPoint) <= closeSlop
    }

    /**
     * 非空草稿的落点判定（优先级：闭合 > 点末点完成 > 双击完成 > 太近忽略 > 追加新顶点）。
     * 空草稿由 [decideStart] 处理；这里空草稿返回 Ignore。
     */
    fun decide(
        draft: List<Point2D>,
        candidate: Point2D,
        now: Long,
        lastCommitAt: Long,
        lastCommitPoint: Point2D?,
        thresholds: Thresholds
    ): Decision {
        if (draft.isEmpty()) return Decision(Action.Ignore, point = candidate)
        val first = draft.first()
        val last = draft.last()
        if (draft.size >= 3 && distance(candidate, first) <= thresholds.closeSlop) {
            return Decision(Action.CloseAndFinish, point = first)
        }
        if (draft.size >= 2 && distance(candidate, last) <= thresholds.closeSlop) {
            return Decision(Action.FinishOpen, point = last)
        }
        if (draft.size >= 2 && lastCommitPoint != null &&
            isDoubleTap(
                now = now,
                lastCommitAt = lastCommitAt,
                candidate = candidate,
                lastCommitPoint = lastCommitPoint,
                closeSlop = thresholds.closeSlop,
                doubleTapMs = thresholds.doubleTapMs
            )
        ) {
            return Decision(Action.FinishOpen, point = candidate)
        }
        if (distance(candidate, last) < thresholds.minSeg) {
            return Decision(Action.Ignore, point = candidate)
        }
        return Decision(Action.AppendVertex, point = candidate)
    }
}
