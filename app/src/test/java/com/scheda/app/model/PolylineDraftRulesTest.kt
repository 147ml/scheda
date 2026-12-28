package com.scheda.app.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多段线创建草稿纯 JVM 判定规则单测。
 *
 * 只构造 [PolylineDraftRules] 的阈值/输入与纯数据类，不触碰 Android Path/Paint 运行时。
 */
class PolylineDraftRulesTest {

    private fun p(x: Float, y: Float): Point2D = Point2D(x, y)

    private fun d1(): PolylineDraftRules.Thresholds = PolylineDraftRules.thresholds(1f, 1f)

    private fun snap(x: Float, y: Float): SnapResult =
        SnapResult(key = "v:$x:$y", x = x, y = y, kind = SnapKind.VERTEX)

    // ─── 10 条草稿落点判定 ───────────────────────────

    @Test
    fun firstTapSetsFirstVertex() {
        val t = d1()
        val down = p(12f, 34f)
        val d = PolylineDraftRules.decideStart(
            down = down,
            current = down,
            firstResolved = down,
            secondResolved = p(12f, 34f),
            thresholds = t
        )
        assertEquals(PolylineDraftRules.Action.StartFirst, d.action)
        assertEquals(down, d.firstPoint)
        assertNull("轻点不应产生第二点", d.secondPoint)
    }

    @Test
    fun firstDragAddsTwoVerticesWhenFarEnough() {
        val t = d1()
        val d = PolylineDraftRules.decideStart(
            down = p(0f, 0f),
            current = p(60f, 0f),
            firstResolved = p(0f, 0f),
            secondResolved = p(60f, 0f),
            thresholds = t
        )
        assertEquals(PolylineDraftRules.Action.StartFirst, d.action)
        assertEquals(p(0f, 0f), d.firstPoint)
        assertEquals("拖动足够远同手势确定第二点", p(60f, 0f), d.secondPoint)

        // 第二点采用解析后的（吸附）坐标，而非原始手指坐标
        val snapped = PolylineDraftRules.decideStart(
            down = p(0f, 0f),
            current = p(51f, 1f),
            firstResolved = p(0f, 0f),
            secondResolved = p(50f, 0f),
            thresholds = t
        )
        assertEquals(PolylineDraftRules.Action.StartFirst, snapped.action)
        assertEquals(p(0f, 0f), snapped.firstPoint)
        assertEquals(p(50f, 0f), snapped.secondPoint)
    }

    @Test
    fun firstDragTooShortKeepsSingleVertex() {
        val t = d1()
        // 位移已超过 tapSlop(3)，但首末距离 < minSeg(12)：只留首顶点
        val d = PolylineDraftRules.decideStart(
            down = p(0f, 0f),
            current = p(6f, 0f),
            firstResolved = p(0f, 0f),
            secondResolved = p(6f, 0f),
            thresholds = t
        )
        assertEquals(PolylineDraftRules.Action.StartFirst, d.action)
        assertEquals(p(0f, 0f), d.firstPoint)
        assertNull("不足 minSeg 不产生第二点", d.secondPoint)

        // 位移不足 tapSlop(3)：等同轻点，仍只留首顶点
        val tapLike = PolylineDraftRules.decideStart(
            down = p(0f, 0f),
            current = p(1f, 1f),
            firstResolved = p(0f, 0f),
            secondResolved = p(1f, 1f),
            thresholds = t
        )
        assertEquals(PolylineDraftRules.Action.StartFirst, tapLike.action)
        assertEquals(p(0f, 0f), tapLike.firstPoint)
        assertNull(tapLike.secondPoint)

        // 恰好 minSeg 边界可确定第二点
        val boundary = PolylineDraftRules.decideStart(
            down = p(0f, 0f),
            current = p(12f, 0f),
            firstResolved = p(0f, 0f),
            secondResolved = p(12f, 0f),
            thresholds = t
        )
        assertEquals(p(12f, 0f), boundary.secondPoint)
    }

    @Test
    fun subsequentTapWithinMinSegIgnored() {
        // 默认阈值 closeSlop(18) > minSeg(12)：距末点 6 会先被「点末点完成」拦走，
        // 因此用 closeSlop < minSeg 的自定义阈值才能覆盖 Ignore 分支。
        val custom = d1().copy(closeSlop = 4f)
        assertEquals(12f, custom.minSeg, 0f)
        val draft = listOf(p(0f, 0f), p(100f, 0f))
        val candidate = p(106f, 0f)
        val decision = PolylineDraftRules.decide(
            draft = draft,
            candidate = candidate,
            now = 1000L,
            lastCommitAt = 900L,
            lastCommitPoint = p(100f, 0f),
            thresholds = custom
        )
        assertEquals(PolylineDraftRules.Action.Ignore, decision.action)
        assertEquals(candidate, decision.point)

        // 对照：默认阈值下同一落点命中「点末点完成」（closeSlop 优先于 minSeg）
        val defaultDecision = PolylineDraftRules.decide(
            draft = draft,
            candidate = candidate,
            now = 1000L,
            lastCommitAt = 900L,
            lastCommitPoint = p(100f, 0f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.FinishOpen, defaultDecision.action)

        // 空草稿返回 Ignore
        val empty = PolylineDraftRules.decide(
            draft = emptyList(),
            candidate = p(0f, 0f),
            now = 0L,
            lastCommitAt = 0L,
            lastCommitPoint = null,
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.Ignore, empty.action)
    }

    @Test
    fun tapAtFirstVertexWhenThreePointsCloses() {
        val draft = listOf(p(0f, 0f), p(100f, 0f), p(100f, 100f))
        val decision = PolylineDraftRules.decide(
            draft = draft,
            candidate = p(5f, 0f),
            now = 2000L,
            lastCommitAt = 1500L,
            lastCommitPoint = p(100f, 100f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.CloseAndFinish, decision.action)
        assertEquals("闭合落点归一为首点", p(0f, 0f), decision.point)

        // 恰好落在 closeSlop=18 边界也视为闭合（<=）
        val boundary = PolylineDraftRules.decide(
            draft = draft,
            candidate = p(18f, 0f),
            now = 2000L,
            lastCommitAt = 1500L,
            lastCommitPoint = p(100f, 100f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.CloseAndFinish, boundary.action)
        assertEquals(p(0f, 0f), boundary.point)
    }

    @Test
    fun tapAtFirstVertexWithTwoPointsDoesNotClose() {
        val draft = listOf(p(0f, 0f), p(100f, 0f))
        val candidate = p(5f, 0f)
        val decision = PolylineDraftRules.decide(
            draft = draft,
            candidate = candidate,
            now = 2000L,
            lastCommitAt = 1500L,
            lastCommitPoint = p(100f, 0f),
            thresholds = d1()
        )
        // 2 点草稿不闭合：按普通追加处理（距末点远 >= minSeg）
        assertEquals(PolylineDraftRules.Action.AppendVertex, decision.action)
        assertEquals(candidate, decision.point)
        assertFalse(decision.action == PolylineDraftRules.Action.CloseAndFinish)
    }

    @Test
    fun tapAtLastVertexFinishesOpen() {
        val draft = listOf(p(0f, 0f), p(100f, 0f), p(120f, 100f))
        val last = draft.last()
        val decision = PolylineDraftRules.decide(
            draft = draft,
            candidate = p(122f, 100f),
            now = 2000L,
            lastCommitAt = 1500L,
            lastCommitPoint = p(120f, 100f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.FinishOpen, decision.action)
        assertEquals("完成落点取末顶点", last, decision.point)

        // 2 点最小草稿：点末点即可结束开放多段线
        val two = listOf(p(0f, 0f), p(100f, 0f))
        val twoDecision = PolylineDraftRules.decide(
            draft = two,
            candidate = p(98f, 0f),
            now = 2000L,
            lastCommitAt = 1500L,
            lastCommitPoint = p(100f, 0f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.FinishOpen, twoDecision.action)
        assertEquals(p(100f, 0f), twoDecision.point)
    }

    @Test
    fun doubleTapWithinWindowFinishesOpen() {
        val draft = listOf(p(0f, 0f), p(100f, 0f))
        // 候选远离首/末点（不触发闭合/点末点），但与上次落点重合且在 350ms 内
        val decision = PolylineDraftRules.decide(
            draft = draft,
            candidate = p(205f, 0f),
            now = 1200L,
            lastCommitAt = 1000L,
            lastCommitPoint = p(200f, 0f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.FinishOpen, decision.action)
        assertEquals(p(205f, 0f), decision.point)

        // 恰好 350ms 仍算窗口内
        val boundary = PolylineDraftRules.decide(
            draft = draft,
            candidate = p(205f, 0f),
            now = 1350L,
            lastCommitAt = 1000L,
            lastCommitPoint = p(200f, 0f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.FinishOpen, boundary.action)
        assertEquals(p(205f, 0f), boundary.point)
    }

    @Test
    fun doubleTapOutsideWindowAddsVertex() {
        val draft = listOf(p(0f, 0f), p(100f, 0f))
        val candidate = p(205f, 0f)
        val decision = PolylineDraftRules.decide(
            draft = draft,
            candidate = candidate,
            now = 1400L,
            lastCommitAt = 1000L,
            lastCommitPoint = p(200f, 0f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.AppendVertex, decision.action)
        assertEquals(candidate, decision.point)

        // 超过 350ms 1ms 即不再算双击
        val justOutside = PolylineDraftRules.decide(
            draft = draft,
            candidate = candidate,
            now = 1351L,
            lastCommitAt = 1000L,
            lastCommitPoint = p(200f, 0f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.AppendVertex, justOutside.action)
        assertEquals(candidate, justOutside.point)

        // 时间倒退同样不算双击
        val backwards = PolylineDraftRules.decide(
            draft = draft,
            candidate = candidate,
            now = 999L,
            lastCommitAt = 1000L,
            lastCommitPoint = p(200f, 0f),
            thresholds = d1()
        )
        assertEquals(PolylineDraftRules.Action.AppendVertex, backwards.action)
        assertEquals(candidate, backwards.point)
    }

    @Test
    fun closeHotTakesPrecedenceOverSnap() {
        val t = d1()
        val first = p(0f, 0f)
        val snapHit = snap(50f, 50f)
        val resolved = PolylineDraftRules.resolveCandidate(
            raw = p(2f, 0f),
            draftFirst = first,
            draftSize = 3,
            lastDraft = p(100f, 100f),
            axisLock = true,
            snapHit = snapHit,
            thresholds = t
        )
        assertTrue(resolved.closeHot)
        assertEquals("闭合优先：候选归一为首点", first, resolved.point)
        assertNull("闭合时清除吸附命中", resolved.snap)
        assertFalse("闭合优先于轴锁", resolved.axisLocked)
    }

    // ─── 阈值折算 / 门禁判定 ─────────────────────────────────

    @Test
    fun thresholdsScaleByDensityAndCanvasScale() {
        val t1 = PolylineDraftRules.thresholds(canvasScale = 1f, density = 1f)
        assertEquals(3f, t1.tapSlop, 1e-4f)
        assertEquals(18f, t1.closeSlop, 1e-4f)
        assertEquals(12f, t1.minSeg, 1e-4f)
        assertEquals(18f, t1.vertexEnter, 1e-4f)
        assertEquals(26f, t1.vertexExit, 1e-4f)
        assertEquals(14f, t1.edgeEnter, 1e-4f)
        assertEquals(20f, t1.edgeExit, 1e-4f)
        assertEquals(350L, t1.doubleTapMs)

        // canvasScale=2：各 dp 阈值减半；minSeg=max(8, 12dp/cs=6)=8 保留 floor
        val t2 = PolylineDraftRules.thresholds(canvasScale = 2f, density = 1f)
        assertEquals(1.5f, t2.tapSlop, 1e-4f)
        assertEquals(9f, t2.closeSlop, 1e-4f)
        assertEquals(8f, t2.minSeg, 1e-4f)
        assertEquals(9f, t2.vertexEnter, 1e-4f)
        assertEquals(13f, t2.vertexExit, 1e-4f)
        assertEquals(7f, t2.edgeEnter, 1e-4f)
        assertEquals(10f, t2.edgeExit, 1e-4f)

        assertArrayEquals(
            floatArrayOf(18f, 26f, 14f, 20f),
            PolylineDraftRules.snapThresholds(1f, 1f),
            1e-4f
        )
        assertArrayEquals(
            floatArrayOf(9f, 13f, 7f, 10f),
            PolylineDraftRules.snapThresholds(2f, 1f),
            1e-4f
        )

        assertEquals(40f, PolylineDraftRules.vertexHitRadiusWorld(1f, 1f), 1e-4f)
        assertEquals(24f, PolylineDraftRules.midpointHitRadiusWorld(1f, 1f), 1e-4f)
        assertEquals(20f, PolylineDraftRules.vertexHitRadiusWorld(2f, 1f), 1e-4f)
        assertEquals(12f, PolylineDraftRules.midpointHitRadiusWorld(2f, 1f), 1e-4f)
    }

    @Test
    fun showsVertexHandlesOnlyBetweenTwoAndFiftyVertices() {
        assertTrue(PolylineDraftRules.showsVertexHandles(2))
        assertTrue(PolylineDraftRules.showsVertexHandles(50))
        assertFalse("超过 50 顶点退回通用 PFO", PolylineDraftRules.showsVertexHandles(51))
        assertFalse(PolylineDraftRules.showsVertexHandles(0))
        assertFalse(PolylineDraftRules.showsVertexHandles(1))
    }

    @Test
    fun resolveCandidateAxisLockLocksHorizontalAndVerticalWithoutSnap() {
        val t = d1()
        val snapHit = snap(50f, 50f)
        val horizontal = PolylineDraftRules.resolveCandidate(
            raw = p(30f, 10f),
            draftFirst = p(0f, 0f),
            draftSize = 2,
            lastDraft = p(0f, 0f),
            axisLock = true,
            snapHit = snapHit,
            thresholds = t
        )
        assertEquals(p(30f, 0f), horizontal.point)
        assertTrue(horizontal.axisLocked)
        assertFalse(horizontal.closeHot)
        assertNull("轴锁优先于吸附", horizontal.snap)

        val vertical = PolylineDraftRules.resolveCandidate(
            raw = p(10f, 30f),
            draftFirst = p(0f, 0f),
            draftSize = 2,
            lastDraft = p(0f, 0f),
            axisLock = true,
            snapHit = snapHit,
            thresholds = t
        )
        assertEquals(p(0f, 30f), vertical.point)
        assertTrue(vertical.axisLocked)
        assertNull(vertical.snap)

        // 非轴锁：吸附点生效
        val snapped = PolylineDraftRules.resolveCandidate(
            raw = p(30f, 10f),
            draftFirst = p(0f, 0f),
            draftSize = 2,
            lastDraft = p(0f, 0f),
            axisLock = false,
            snapHit = snapHit,
            thresholds = t
        )
        assertEquals(p(50f, 50f), snapped.point)
        assertEquals(snapHit, snapped.snap)
        assertFalse(snapped.axisLocked)
        assertFalse(snapped.closeHot)

        // 无轴锁无吸附：原始 raw
        val rawResolved = PolylineDraftRules.resolveCandidate(
            raw = p(30f, 10f),
            draftFirst = p(0f, 0f),
            draftSize = 2,
            lastDraft = p(0f, 0f),
            axisLock = false,
            snapHit = null,
            thresholds = t
        )
        assertEquals(p(30f, 10f), rawResolved.point)
        assertNull(rawResolved.snap)
    }

    @Test
    fun isDoubleTapBoundaryAndReverseTime() {
        val candidate = p(205f, 0f)
        val last = p(200f, 0f)
        val closeSlop = 18f
        // 恰好 350ms 内 true
        assertTrue(
            PolylineDraftRules.isDoubleTap(
                now = 1350L, lastCommitAt = 1000L,
                candidate = candidate, lastCommitPoint = last,
                closeSlop = closeSlop, doubleTapMs = 350L
            )
        )
        // 351ms false
        assertFalse(
            PolylineDraftRules.isDoubleTap(
                now = 1351L, lastCommitAt = 1000L,
                candidate = candidate, lastCommitPoint = last,
                closeSlop = closeSlop, doubleTapMs = 350L
            )
        )
        // 时间倒退 false
        assertFalse(
            PolylineDraftRules.isDoubleTap(
                now = 999L, lastCommitAt = 1000L,
                candidate = candidate, lastCommitPoint = last,
                closeSlop = closeSlop, doubleTapMs = 350L
            )
        )
        // 超出 closeSlop false
        assertFalse(
            PolylineDraftRules.isDoubleTap(
                now = 1100L, lastCommitAt = 1000L,
                candidate = p(230f, 0f), lastCommitPoint = last,
                closeSlop = closeSlop, doubleTapMs = 350L
            )
        )
    }

    @Test
    fun isCloseHotNeedsAtLeastThreePoints() {
        val three = listOf(p(0f, 0f), p(100f, 0f), p(100f, 100f))
        assertTrue(PolylineDraftRules.isCloseHot(three, p(5f, 0f), 18f))
        assertTrue("恰好 18 边界仍命中", PolylineDraftRules.isCloseHot(three, p(18f, 0f), 18f))
        assertFalse(PolylineDraftRules.isCloseHot(three, p(19f, 0f), 18f))

        val two = listOf(p(0f, 0f), p(100f, 0f))
        assertFalse("2 点草稿不可闭合", PolylineDraftRules.isCloseHot(two, p(1f, 0f), 18f))
        assertFalse(PolylineDraftRules.isCloseHot(emptyList(), p(0f, 0f), 18f))
    }

    @Test
    fun draftVisualCarriesDraftFields() {
        val pts = listOf(p(0f, 0f), p(10f, 0f))
        val cursor = p(20f, 0f)
        val hit = snap(20f, 5f)
        val visual = PolylineDraftVisual(points = pts, cursor = cursor, snap = hit, closeHot = false)
        assertEquals(pts, visual.points)
        assertEquals(cursor, visual.cursor)
        assertEquals(hit, visual.snap)
        assertFalse(visual.closeHot)
    }
}
