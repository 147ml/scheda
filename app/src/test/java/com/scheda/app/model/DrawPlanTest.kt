package com.scheda.app.model

import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 绘制计划 / 视口剔除 / 增量缓存的口径测试。
 *
 * 这次性能优化必须**不改变渲染结果**：绘制顺序与原逐帧现算的口径完全一致，
 * 剔除只去掉确实在屏幕外的，增量缓存绝不能漏掉任何一次图元变化。
 */
class DrawPlanTest {

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, layer: Int = 0) =
        DrawingPrimitive.LinePrimitive(
            startX = x0, startY = y0, endX = x1, endY = y1,
            color = Color.Black, strokeWidth = 1f, layerId = layer
        )

    /**
     * 单测里 android.graphics.Paint 是未实现的 stub（setTypeface 直接抛 RuntimeException），
     * 而直线/矩形/圆的 computeBounds 不需要 Paint（只有文字类需要），所以用 null。
     * 文字类走 nullBoundsEntriesAreNeverCulled 单独覆盖。
     */
    private fun modelPaint(): Paint? = null

    private val layers = listOf(Layer(id = 0, name = "0"), Layer(id = 1, name = "1"))

    /** 旧实现：每帧现算的排序口径（列表末尾=底层先画）。 */
    private fun legacyOrder(prims: List<DrawingPrimitive>, ls: List<Layer>): List<Int> {
        val order = ls.withIndex().associate { it.value.id to it.index }
        val vis = ls.filter { it.isVisible }.map { it.id }.toSet()
        return prims.withIndex()
            .filter { it.value.layerId in vis }
            .sortedByDescending { order[it.value.layerId] ?: -1 }
            .map { it.index }
    }

    // ── 绘制顺序 ────────────────────────────────

    @Test
    fun drawOrderMatchesLegacyPerFrameSort() {
        val prims = listOf(
            line(0f, 0f, 1f, 1f, layer = 1),
            line(2f, 2f, 3f, 3f, layer = 0),
            line(4f, 4f, 5f, 5f, layer = 2),   // 不存在的图层 → 老口径 fallback -1
            line(6f, 6f, 7f, 7f, layer = 1),
        )
        val plan = buildDrawPlan(prims, layers)
        assertEquals(legacyOrder(prims, layers), plan.map { it.index })
    }

    @Test
    fun hiddenLayersAreExcluded() {
        val prims = listOf(line(0f, 0f, 1f, 1f, layer = 0), line(2f, 2f, 3f, 3f, layer = 1))
        val ls = listOf(Layer(id = 0, name = "0", isVisible = false), Layer(id = 1, name = "1"))
        val plan = buildDrawPlan(prims, ls)
        assertEquals(listOf(1), plan.map { it.index })
    }

    // ── 视口剔除 ────────────────────────────────

    @Test
    fun viewportCullKeepsAllWhenViewCoversEverything() {
        val prims = listOf(
            line(0f, 0f, 10f, 10f),
            line(100f, 100f, 200f, 200f),
            line(-500f, -500f, -400f, -400f),
        )
        val plan = buildDrawPlan(prims, layers)
        val vis = visibleEntries(plan, -1e6f, -1e6f, 1e6f, 1e6f)
        assertEquals("全图查看必须一个不丢（否则就是丢图元 bug）", prims.size, vis.size)
        assertTrue("没剔掉时应直接复用原列表", vis === plan)
    }

    @Test
    fun viewportCullDropsOnlyTrulyOutsideEntries() {
        val prims = listOf(
            line(0f, 0f, 10f, 10f),
            line(1000f, 1000f, 1100f, 1100f),
        )
        val plan = buildDrawPlan(prims, layers)
        val vis = visibleEntries(plan, -50f, -50f, 50f, 50f)
        assertEquals(1, vis.size)
        assertTrue("留下的必须是视口内那个", vis.single().primitive === prims[0])
    }

    @Test
    fun boundaryTouchIsKept() {
        val prims = listOf(line(0f, 0f, 100f, 100f))
        val plan = buildDrawPlan(prims, layers)
        assertEquals(1, visibleEntries(plan, 100f, 100f, 200f, 200f).size)
        assertEquals(1, visibleEntries(plan, -100f, -100f, 0f, 0f).size)
    }

    @Test
    fun nullBoundsEntriesAreNeverCulled() {
        // computeBounds 拿不到 Paint 时返回 null（文字类）：这类图元必须一律保留
        val prims = listOf(
            DrawingPrimitive.TextPrimitive(
                text = "A", x = 1e7f, y = 1e7f, color = Color.Black, layerId = 0
            )
        )
        val plan = buildDrawPlan(prims, layers, measurePaint = null)
        assertTrue("无包围盒必须保留", plan.single().bounds == null)
        assertEquals(1, visibleEntries(plan, -10f, -10f, 10f, 10f).size)
    }

    @Test
    fun cullKeepsRelativeDrawOrder() {
        val prims = listOf(
            line(0f, 0f, 5f, 5f, layer = 0),
            line(0f, 0f, 5f, 5f, layer = 1),
            line(0f, 0f, 5f, 5f, layer = 0),
            line(0f, 0f, 5f, 5f, layer = 1),
        )
        val plan = buildDrawPlan(prims, layers)
        val vis = visibleEntries(plan, -10f, -10f, 10f, 10f)
        assertEquals(plan.map { it.index }, vis.map { it.index })
    }

    @Test
    fun emptyInputsAreSafe() {
        assertTrue(buildDrawPlan(emptyList(), layers).isEmpty())
        assertTrue(visibleEntries(emptyList(), 0f, 0f, 1f, 1f).isEmpty())
        assertTrue(buildDrawPlan(emptyList(), emptyList()).isEmpty())
    }

    // ── 增量缓存 ────────────────────────────────

    @Test
    fun cacheRebuildsOnceThenReuses() {
        val cache = DrawPlanCache(modelPaint())
        val prims = listOf(line(0f, 0f, 10f, 10f), line(20f, 20f, 30f, 30f))
        val p1 = cache.plan(prims, layers).toList()
        val p2 = cache.plan(prims, layers).toList()
        assertEquals("内容没变就不能重建（否则每帧白算 24ms）", 1, cache.lastRebuild)
        assertEquals("没变化时不应有 patch", 0, cache.lastPatched)
        assertEquals(p1, p2)
    }

    @Test
    fun cachePatchesOnlyTheChangedPrimitive() {
        val cache = DrawPlanCache(modelPaint())
        val firstP = line(0f, 0f, 10f, 10f)
        val secondP = line(20f, 20f, 30f, 30f)
        val prims = mutableListOf(firstP, secondP)
        cache.plan(prims, layers)

        // 只替换 b（原地替换，模拟拖动单个图元）
        val bMoved = line(200f, 200f, 300f, 300f)
        prims[1] = bMoved
        val plan = cache.plan(prims, layers)

        assertEquals("只该重建一次（初次）", 1, cache.lastRebuild)
        assertEquals("只该重算一个图元的包围盒", 1, cache.lastPatched)
        val entry = plan.single { it.index == 1 }
        assertTrue("必须是替换后的新图元", entry.primitive === bMoved)
        // 包围盒必须跟着新坐标走，不能停在旧位置。
        // computeBounds 会按 strokeWidth 往外垫一圈，所以用「必须覆盖新端点」判定。
        val eb = entry.bounds!!
        assertTrue("包围盒左边界应覆盖新起点 200，实际 ${eb[0]}", eb[0] <= 200f)
        assertTrue("包围盒右边界应覆盖新终点 300，实际 ${eb[2]}", eb[2] >= 300f)
        assertTrue("包围盒不应再停留在旧位置 20~30", eb[0] > 100f)
    }

    @Test
    fun cacheDoesNotServeStaleBoundsAfterMove() {
        // 这是缓存最危险的失败模式：图元移走了，剔除仍按旧包围盒判断 → 图元闪没
        val cache = DrawPlanCache(modelPaint())
        val distant = line(10000f, 10000f, 10100f, 10100f)
        val prims = mutableListOf(distant)
        cache.plan(prims, layers)

        // 移到视口内
        prims[0] = line(0f, 0f, 10f, 10f)
        val vis = visibleEntries(cache.plan(prims, layers), -50f, -50f, 50f, 50f)
        assertEquals("移进视口后必须被绘制（旧包围盒会导致漏画）", 1, vis.size)
    }

    @Test
    fun cacheRebuildsWhenPrimitiveAddedOrRemoved() {
        val cache = DrawPlanCache(modelPaint())
        val prims = mutableListOf(line(0f, 0f, 1f, 1f))
        cache.plan(prims, layers)
        val afterFirst = cache.lastRebuild

        prims.add(line(2f, 2f, 3f, 3f))
        cache.plan(prims, layers)
        assertEquals("增删必须整体重建", afterFirst + 1, cache.lastRebuild)

        prims.removeAt(0)
        cache.plan(prims, layers)
        assertEquals(afterFirst + 2, cache.lastRebuild)
    }

    @Test
    fun cacheRebuildsWhenPrimitiveChangesLayer() {
        val cache = DrawPlanCache(modelPaint())
        val prims = mutableListOf(line(0f, 0f, 1f, 1f, layer = 0))
        cache.plan(prims, layers)
        val before = cache.lastRebuild

        prims[0] = line(0f, 0f, 1f, 1f, layer = 1)   // 换图层 → 绘制顺序变
        cache.plan(prims, layers)
        assertEquals("换图层必须整体重建（顺序会变）", before + 1, cache.lastRebuild)
    }

    @Test
    fun cacheRebuildsWhenLayerVisibilityToggles() {
        val cache = DrawPlanCache(modelPaint())
        val prims = listOf(line(0f, 0f, 1f, 1f, layer = 0))
        val shown = listOf(Layer(id = 0, name = "0", isVisible = true))
        val hidden = listOf(Layer(id = 0, name = "0", isVisible = false))

        assertEquals(1, cache.plan(prims, shown).size)
        val before = cache.lastRebuild
        assertEquals("隐藏图层后必须不画", 0, cache.plan(prims, hidden).size)
        assertEquals(before + 1, cache.lastRebuild)
    }

    @Test
    fun cacheMatchesUncachedPlanAfterManyEdits() {
        // 一致性对比：缓存版与无缓存版在任意编辑序列后结果必须完全一致
        val cache = DrawPlanCache(modelPaint())
        val prims = mutableListOf(
            line(0f, 0f, 10f, 10f, layer = 0),
            line(20f, 20f, 30f, 30f, layer = 1),
            line(40f, 40f, 50f, 50f, layer = 0),
        )
        fun keyOf(plan: List<DrawPlanEntry>) =
            plan.map { "${it.index}:${it.primitive.layerId}:${it.bounds?.joinToString()}" }

        for (round in 0..5) {
            if (round > 0) {
                // 轮流做：移动一个、改图层、增、删
                when (round % 4) {
                    1 -> prims[0] = line(1f * round, 1f * round, 5f, 5f, layer = 0)
                    2 -> prims[1] = line(2f, 2f, 3f, 3f, layer = 0)
                    3 -> prims.add(line(60f, 60f, 70f, 70f, layer = 1))
                    0 -> if (prims.size > 1) prims.removeAt(prims.lastIndex)
                }
            }
            assertEquals(
                "第 $round 轮：缓存版与无缓存版必须一致",
                keyOf(buildDrawPlan(prims, layers, modelPaint())),
                keyOf(cache.plan(prims, layers))
            )
        }
    }

    @Test
    fun cacheMustRebuildWhenSameSizeReordered() {
        // 尺寸与图层签名都不变的「同尺寸重排」是唯一靠 size/layerSig 检测不到的失效路径。
        // 靠 plan() 里的 entries[slot].index 校验兜底：必须整体重建，而不是画错顺序。
        val cache = DrawPlanCache(modelPaint())
        val a = line(0f, 0f, 1f, 1f, layer = 0)
        val b = line(2f, 2f, 3f, 3f, layer = 1)
        val prims = mutableListOf(a, b)
        cache.plan(prims, layers)
        val before = cache.lastRebuild

        // 交换两个不同图层的图元：size 不变，但绘制顺序必须变
        prims[0] = b
        prims[1] = a
        val plan = cache.plan(prims, layers)

        assertEquals("同尺寸重排必须整体重建", before + 1, cache.lastRebuild)
        // 图层 1 是顶层应最后画，顺序必须与无缓存版一致
        assertEquals(
            buildDrawPlan(prims, layers, modelPaint()).map { it.index },
            plan.map { it.index }
        )
    }

    @Test
    fun patchDoesNotCopyWholeTableEveryFrame() {
        // 性能回归：拖动一个图元时不应整表复制（曾用 ArrayList(primitives)，7901 个引用/帧）
        val cache = DrawPlanCache(modelPaint())
        val prims = mutableListOf<DrawingPrimitive>()
        repeat(50) { i -> prims.add(line(i.toFloat(), 0f, i + 1f, 1f, layer = 0)) }
        cache.plan(prims, layers)

        prims[10] = line(999f, 999f, 1000f, 1000f, layer = 0)
        cache.plan(prims, layers)
        assertEquals("只该 patch 一个", 1, cache.lastPatched)
        assertEquals("不该触发整体重建", 1, cache.lastRebuild)
    }
}
