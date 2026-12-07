package com.scheda.app.model

import android.graphics.Paint

/**
 * 画布每帧的绘制准备：图层顺序 + 包围盒 + 视口剔除，带**增量缓存**。
 *
 * 为什么需要缓存（一张 7901 图元的建筑平面图实测）：
 *   · 全量排序 + 图层映射重建    每帧 3.6 ms
 *   · 逐图元 computeBounds      每帧 24 ms   ← 最大单项开销（文字要 measureText）
 *   · 每帧遍历图元算内容签名      每帧 166 ms  ← 比重算还贵，该方案已作废
 *
 * 关键观察：**编辑时只有极少数图元会变**。拖一个矩形，其余 7900 个纹丝不动。
 * 所以按「图元实例身份」做增量：
 *   · 平移/缩放视图 → 一个实例都没变 → 零重算，只做 4 次浮点比较
 *   · 拖动一个图元 → 只有它一个实例变了 → 只重算它自己的包围盒
 *   · 增删图元 / 图层可见性变化 / 图元换图层 → 才整体重建
 *
 * 身份比较用引用相等（`===` / `!==`），不碰 data class 的 hashCode——后者会把
 * freehand/fill 的几千个点全走一遍，实测 166ms；引用比较只是一遍线性扫描，微秒级。
 *
 * 只在 UI 线程使用（Canvas draw lambda 与 ViewModel 都在主线程），不加锁。
 */
internal class DrawPlanCache(private val measurePaint: Paint?) {

    /**
     * 上一帧的图元快照。用可写数组而非 List：patch 时只需改写变了的那几个下标，
     * 不必每帧 ArrayList(primitives) 整表复制（拖动一个图元时也是 7901 个引用 / ~63KB 每帧）。
     */
    private var cachedPrimitives: Array<DrawingPrimitive> = emptyArray()
    private var cachedLayerSig: Int = Int.MIN_VALUE
    private var entries: MutableList<DrawPlanEntry> = ArrayList()
    /** 原始下标 → 在 entries 中的位置；整体重建时算一次。 */
    private var slotOf: IntArray = IntArray(0)

    /** 上一次调用的统计（供调试/单测断言，不影响逻辑）。 */
    var lastRebuild = 0
    var lastPatched = 0

    /**
     * 取得当前绘制计划。[index] 是图元在 primitives 里的原始下标。
     * 返回的列表在下一次 [plan] 调用前有效，调用方不要长期持有。
     */
    fun plan(primitives: List<DrawingPrimitive>, layers: List<Layer>): List<DrawPlanEntry> {
        val layerSig = layerSignature(layers)

        val structural = cachedLayerSig != layerSig || cachedPrimitives.size != primitives.size
        if (structural) {
            rebuild(primitives, layers)
            return entries
        }

        var patched = 0
        for (i in primitives.indices) {
            val p = primitives[i]
            if (p === cachedPrimitives[i]) continue
            // 图层归属变了 → 绘制顺序与可见性都可能变，整体重建
            if (p.layerId != cachedPrimitives[i].layerId) {
                rebuild(primitives, layers)
                return entries
            }
            val slot = slotOf[i]
            // 不变量：slotOf 与 entries 必须一一对应。
            // 尺寸不变但顺序变了（例如将来加「上移/下移一层」）时 size/layerSig 都检测不到，
            // 这里的校验是唯一兜底——对不上就整体重建，宁可慢一帧也不能画错顺序。
            if (slot < 0 || slot >= entries.size || entries[slot].index != i) {
                rebuild(primitives, layers)
                return entries
            }
            patched++
            entries[slot] = DrawPlanEntry(i, p, p.computeBounds(measurePaint))
            cachedPrimitives[i] = p
        }
        lastPatched = patched
        return entries
    }

    private fun rebuild(primitives: List<DrawingPrimitive>, layers: List<Layer>) {
        lastRebuild++
        val layerOrder = HashMap<Int, Int>(layers.size * 2)
        layers.forEachIndexed { i, l -> layerOrder[l.id] = i }
        val visibleLayers = HashSet<Int>(layers.size * 2)
        layers.forEach { if (it.isVisible) visibleLayers.add(it.id) }

        // 绘制顺序沿用原口径：列表末尾（图层 0 = 底层）最先画、列表首部（顶层）最后画在最上
        val ordered = primitives.withIndex()
            .filter { visibleLayers.contains(it.value.layerId) }
            .sortedByDescending { layerOrder[it.value.layerId] ?: -1 }

        val out = ArrayList<DrawPlanEntry>(ordered.size)
        val slots = IntArray(primitives.size) { -1 }
        for ((idx, p) in ordered) {
            slots[idx] = out.size
            out.add(DrawPlanEntry(idx, p, p.computeBounds(measurePaint)))
        }
        entries = out
        slotOf = slots
        cachedPrimitives = Array(primitives.size) { primitives[it] }
        cachedLayerSig = layerSignature(layers)
        lastPatched = 0
    }

    /** 图层签名：只关心 id 与可见性（名字/颜色不影响绘制顺序）。 */
    private fun layerSignature(layers: List<Layer>): Int {
        var h = layers.size
        for (l in layers) {
            h = h * 31 + l.id
            h = h * 31 + (if (l.isVisible) 1 else 0)
        }
        return h
    }
}

/** 一条绘制计划：原始下标（选区/变换判定要用）+ 图元 + 世界坐标 AABB。 */
internal data class DrawPlanEntry(
    val index: Int,
    val primitive: DrawingPrimitive,
    /** 世界坐标 AABB [minX, minY, maxX, maxY]；null 表示无法测量（如缺 Paint），按总是可见处理。 */
    val bounds: FloatArray?,
)

/**
 * 按图层顺序生成绘制计划（无缓存版本，供测试与一次性场景使用）。
 *
 * 图层顺序沿用原口径：列表末尾（图层 0 = 底层）最先画、列表首部（顶层）最后画在最上。
 * 图层不可见的图元直接不进入计划。
 */
internal fun buildDrawPlan(
    primitives: List<DrawingPrimitive>,
    layers: List<Layer>,
    measurePaint: Paint? = null,
    computeBounds: Boolean = true,
): List<DrawPlanEntry> {
    if (primitives.isEmpty()) return emptyList()
    val layerOrder = HashMap<Int, Int>(layers.size * 2)
    layers.forEachIndexed { i, l -> layerOrder[l.id] = i }
    val visibleLayers = HashSet<Int>(layers.size * 2)
    layers.forEach { if (it.isVisible) visibleLayers.add(it.id) }

    val ordered = primitives.withIndex()
        .filter { visibleLayers.contains(it.value.layerId) }
        .sortedByDescending { layerOrder[it.value.layerId] ?: -1 }

    return ArrayList<DrawPlanEntry>(ordered.size).also { out ->
        for ((idx, p) in ordered) {
            out.add(DrawPlanEntry(idx, p, if (computeBounds) p.computeBounds(measurePaint) else null))
        }
    }
}

/**
 * 视口剔除：返回**可能**与视口相交的条目（保持绘制顺序）。
 *
 * [viewLeft]/[viewTop]/[viewRight]/[viewBottom] 是世界坐标视口（已由画布 offset/scale 折算）。
 * bounds 为 null 的条目一律保留——宁可多画一个也不许丢图元。
 *
 * 判断用「包围盒与视口矩形是否相交」，是保守超集：旋转图元的 AABB 偏大、
 * freehand 的样条包络也偏大，因此不会剔掉真实可见的东西。
 * 包围盒已缓存，这里只是 4 次浮点比较——7901 个约 0.1~0.3ms。
 */
internal fun visibleEntries(
    plan: List<DrawPlanEntry>,
    viewLeft: Float,
    viewTop: Float,
    viewRight: Float,
    viewBottom: Float,
): List<DrawPlanEntry> {
    if (plan.isEmpty()) return emptyList()
    var culled = 0
    val out = ArrayList<DrawPlanEntry>(plan.size)
    for (e in plan) {
        val b = e.bounds
        if (b == null) { out.add(e); continue }   // 无包围盒：一律保留
        if (b[2] < viewLeft || b[0] > viewRight || b[3] < viewTop || b[1] > viewBottom) {
            culled++
            continue
        }
        out.add(e)
    }
    // 一个都没剔掉时直接返回原列表，省一次拷贝（全图查看是最常见的情形）
    return if (culled == 0) plan else out
}
