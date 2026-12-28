package com.scheda.app.model

import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 块编辑器「选择」的纯逻辑：点选命中、框选（全包含 / 交叉）、多选合并与包围盒。
 *
 * 口径与主画布（DrawingViewModel.startSelection/updateSelection/endSelection）一致，
 * 但只读传入的图元列表、不依赖 ViewModel 状态，便于单测：
 * - 点选容差按屏幕像素（40px）折算世界单位；
 * - 框选左→右为完全包含、右→左为交叉选中（横屏模式改为上→下 / 下→上）；
 * - 点选为开关式累加（点未选中→加入、点已选中→移出、点空白→保留旧选区）；
 * - 包围盒并集：矩形含旋转用 worldBounds，图块按内容包围盒，其余走 computeBounds。
 */
object BlockEditorSelectionOps {

    /** 点选命中容差（屏幕 px） */
    const val TAP_TOLERANCE_PX = 40f
    /** 区分点按与拖框的最小位移阈值（屏幕 px） */
    const val DRAG_THRESHOLD_PX = 5f

    /** 点选最近图元；无命中返回 null。 */
    fun hitTestNearest(
        primitives: List<DrawingPrimitive>,
        point: Point2D,
        viewScale: Float,
        blockDefs: List<BlockDef> = emptyList(),
        measurePaint: Paint? = null
    ): Int? {
        val tol = screenLenToWorld(TAP_TOLERANCE_PX, viewScale)
        var bestIdx: Int? = null
        var bestDist = Float.MAX_VALUE
        for ((i, p) in primitives.withIndex()) {
            // 块编辑器只渲染默认图层（id=1）：不可见图元不参与点选（与主画布隐藏层口径一致）
            if (p.layerId != 1) continue
            val dist = when (p) {
                is DrawingPrimitive.BlockRefPrimitive -> {
                    val b = blockRefWorldBounds(p, blockDefs, measurePaint)
                    if (b == null) p.distanceTo(point) else distanceToBounds(point, b)
                }
                is DrawingPrimitive.FreehandPath -> closedFreehandHitDistance(p, point)
                is DrawingPrimitive.ArcPrimitive -> p.distanceTo(point)
                else -> p.distanceTo(point)
            }
            if (dist < bestDist) { bestDist = dist; bestIdx = i }
        }
        return if (bestIdx != null && bestDist < tol) bestIdx else null
    }

    /** 点选开关式多选：点中已选→移出，点中未选→加入，点空白→保留旧选区。 */
    fun toggleTapSelection(prev: Set<Int>, tappedIdx: Int?): Set<Int> {
        if (tappedIdx == null || tappedIdx < 0) return prev
        return if (tappedIdx in prev) prev - tappedIdx else prev + tappedIdx
    }

    /** 框选方向：左→右=完全包含，右→左=交叉；横屏模式改为上→下=完全包含。 */
    fun isFullyCoverDirection(start: Point2D, end: Point2D, landscape: Boolean): Boolean =
        if (landscape) start.y <= end.y else start.x <= end.x

    /** 拖框是否达到有效位移（区别于点按；minWorld 为主画布口径的屏幕阈值折算后的世界距离）。 */
    fun isMeaningfulDrag(start: Point2D, end: Point2D, minWorld: Float): Boolean =
        abs(end.x - start.x) > minWorld || abs(end.y - start.y) > minWorld

    /** 框选命中集合（与主画布 endSelection 同口径：完全包含 / 交叉 + fenceHitsGeometry）。 */
    fun marqueeSelectIndices(
        primitives: List<DrawingPrimitive>,
        fence: Bounds,
        fullyCover: Boolean,
        blockDefs: List<BlockDef> = emptyList(),
        measurePaint: Paint? = null
    ): Set<Int> {
        return primitives.indices.filter { i ->
            val p = primitives[i]
            if (p.layerId != 1) return@filter false
            val pb = if (p is DrawingPrimitive.BlockRefPrimitive)
                blockRefWorldBounds(p, blockDefs, measurePaint)?.let {
                    floatArrayOf(it.minX, it.minY, it.maxX, it.maxY)
                }
            else null
            // 矩形用含旋转的世界 AABB（与选择框/主画布 computeSelectionBounds 同口径），
            // 否则旋转矩形按未旋转 AABB 判框选会漏选/错选。
            val bb = pb ?: (if (p is DrawingPrimitive.RectanglePrimitive) p.worldBounds()
                else p.computeBounds(measurePaint) ?: return@filter false)
            if (fullyCover) {
                bb[0] >= fence.minX && bb[1] >= fence.minY &&
                    bb[2] <= fence.maxX && bb[3] <= fence.maxY
            } else {
                bb[0] <= fence.maxX && bb[2] >= fence.minX &&
                    bb[1] <= fence.maxY && bb[3] >= fence.minY &&
                    (pb != null || p.fenceHitsGeometry(fence))
            }
        }.toSet()
    }

    /** 多选/单选包围盒并集（口径同主画布 computeSelectionBounds）。 */
    fun selectionBounds(
        primitives: List<DrawingPrimitive>,
        indices: Set<Int>,
        blockDefs: List<BlockDef> = emptyList(),
        measurePaint: Paint? = null
    ): Bounds? {
        if (indices.isEmpty()) return null
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in indices) {
            val p = primitives.getOrNull(i) ?: continue
            val b = when (p) {
                is DrawingPrimitive.BlockRefPrimitive ->
                    blockRefWorldBounds(p, blockDefs, measurePaint)?.let {
                        floatArrayOf(it.minX, it.minY, it.maxX, it.maxY)
                    }
                // 矩形的 computeBounds 不含旋转；选框是不旋转的 AABB，必须用含旋转的世界范围
                is DrawingPrimitive.RectanglePrimitive -> p.worldBounds()
                is DrawingPrimitive.ArcPrimitive -> p.computeBounds(measurePaint)
                else -> p.computeBounds(measurePaint)
            } ?: continue
            minX = minOf(minX, b[0], b[2]); minY = minOf(minY, b[1], b[3])
            maxX = maxOf(maxX, b[0], b[2]); maxY = maxOf(maxY, b[1], b[3])
        }
        return if (minX != Float.MAX_VALUE) Bounds(minX, minY, maxX, maxY) else null
    }

    /** 文字/数字类选区不出中点手柄；含 Arc 的选区也隐藏（P0 禁非等比中点缩放，与主画布口径一致）。 */
    fun hideMidpointsFor(primitives: List<DrawingPrimitive>, indices: Set<Int>): Boolean =
        hideMidpointsForSelection(primitives, indices)

    /** 图块引用真实内容的世界包围盒（与 BlockRender 同一映射 blockMapPoint）。 */
    fun blockRefWorldBounds(
        p: DrawingPrimitive.BlockRefPrimitive,
        blockDefs: List<BlockDef>,
        measurePaint: Paint? = null
    ): Bounds? {
        val bd = blockDefs.find { it.id == p.blockDefId } ?: return null
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var any = false
        for (prim in bd.primitives) {
            val b = prim.computeBounds(measurePaint) ?: continue
            any = true
            minX = minOf(minX, b[0], b[2]); minY = minOf(minY, b[1], b[3])
            maxX = maxOf(maxX, b[0], b[2]); maxY = maxOf(maxY, b[1], b[3])
        }
        if (!any) return null
        val centroid = blockContentCentroid(bd.primitives) ?: return null
        val pts = listOf(
            blockMapPoint(minX, minY, p, centroid), blockMapPoint(maxX, minY, p, centroid),
            blockMapPoint(maxX, maxY, p, centroid), blockMapPoint(minX, maxY, p, centroid)
        )
        return Bounds(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }

    private fun distanceToBounds(point: Point2D, b: Bounds): Float {
        val dx = maxOf(b.minX - point.x, 0f, point.x - b.maxX)
        val dy = maxOf(b.minY - point.y, 0f, point.y - b.maxY)
        if (dx == 0f && dy == 0f) return 0f
        return sqrt(dx * dx + dy * dy)
    }
}
