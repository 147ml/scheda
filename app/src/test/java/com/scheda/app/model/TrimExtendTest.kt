package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TR（修剪）/ EX（延伸）纯几何单测：
 * 剪头段 / 剪尾段 / 剪中间拆两条 / 无交点不动 / 边界按自身长度（不延长）/ 椭圆边界 /
 * 延伸取最近边界 / 延伸方向 / 两侧都无边界 / 边界池排除目标自己。
 */
class TrimExtendTest {

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
        DrawingPrimitive.LinePrimitive(x1, y1, x2, y2, Color.Black, 1f)

    private fun seg(ax: Float, ay: Float, bx: Float, by: Float) = SnapSegment("B", ax, ay, bx, by)

    private fun circle(cx: Float, cy: Float, rx: Float, ry: Float, rotation: Float = 0f) =
        SnapCircle("C", cx, cy, rx, ry, rotation)

    // ─── TR ───

    @Test
    fun trimHeadSegmentShortensStart() {
        val l = line(0f, 0f, 100f, 0f)
        val plan = TrimExtend.trimAt(l, Point2D(20f, 0f), listOf(seg(40f, -10f, 40f, 10f)), emptyList())
        assertTrue(plan != null)
        plan!!
        assertEquals(1, plan.replacements.size)
        assertEquals(40f, plan.replacements[0].startX, 0.001f)
        assertEquals(100f, plan.replacements[0].endX, 0.001f)
        assertEquals(0f, plan.removedFrom.x, 0.01f)
        assertEquals(40f, plan.removedTo.x, 0.01f)
    }

    @Test
    fun trimTailSegmentShortensEnd() {
        val l = line(0f, 0f, 100f, 0f)
        val plan = TrimExtend.trimAt(l, Point2D(80f, 0f), listOf(seg(40f, -10f, 40f, 10f)), emptyList())!!
        assertEquals(1, plan.replacements.size)
        assertEquals(0f, plan.replacements[0].startX, 0.001f)
        assertEquals(40f, plan.replacements[0].endX, 0.001f)
    }

    @Test
    fun trimMiddleSplitsIntoTwo() {
        val l = line(0f, 0f, 100f, 0f)
        val segs = listOf(seg(30f, -10f, 30f, 10f), seg(70f, -10f, 70f, 10f))
        val plan = TrimExtend.trimAt(l, Point2D(50f, 0f), segs, emptyList())!!
        assertEquals(2, plan.replacements.size)
        // 左段 [0,30]
        assertEquals(0f, plan.replacements[0].startX, 0.001f)
        assertEquals(30f, plan.replacements[0].endX, 0.001f)
        // 右段 [70,100]
        assertEquals(70f, plan.replacements[1].startX, 0.001f)
        assertEquals(100f, plan.replacements[1].endX, 0.001f)
    }

    @Test
    fun trimOuterSegmentsWithTwoCuts() {
        // 两个切点都在中间时，点最左段和点最右段都要能把 Outer 段剪掉（不需要拆）
        val l = line(0f, 0f, 100f, 0f)
        val segs = listOf(seg(30f, -10f, 30f, 10f), seg(70f, -10f, 70f, 10f))
        val head = TrimExtend.trimAt(l, Point2D(10f, 0f), segs, emptyList())!!
        assertEquals(1, head.replacements.size)
        assertEquals(30f, head.replacements[0].startX, 0.001f)
        val tail = TrimExtend.trimAt(l, Point2D(90f, 0f), segs, emptyList())!!
        assertEquals(1, tail.replacements.size)
        assertEquals(70f, tail.replacements[0].endX, 0.001f)
    }

    @Test
    fun trimNoCutsReturnsNull() {
        val l = line(0f, 0f, 100f, 0f)
        assertNull(TrimExtend.trimAt(l, Point2D(50f, 0f), emptyList(), emptyList()))
    }

    @Test
    fun trimTapOutsideLineReturnsNull() {
        val l = line(0f, 0f, 100f, 0f)
        assertNull(TrimExtend.trimAt(l, Point2D(150f, 0f), listOf(seg(40f, -10f, 40f, 10f)), emptyList()))
    }

    @Test
    fun trimBoundaryUsesItsOwnExtentNotInfiniteLine() {
        // 边界线段在 x=40 但 y∈[10,20]，不与 y=0 的线相交 → 不能剪
        val l = line(0f, 0f, 100f, 0f)
        assertNull(TrimExtend.trimAt(l, Point2D(20f, 0f), listOf(seg(40f, 10f, 40f, 20f)), emptyList()))
    }

    @Test
    fun trimWithEllipseBoundary() {
        // 椭圆中心 (50,0)，rx=30 → 与 y=0 的线交于 x=20 / x=80
        val l = line(0f, 0f, 100f, 0f)
        val plan = TrimExtend.trimAt(l, Point2D(50f, 0f), emptyList(), listOf(circle(50f, 0f, 30f, 10f)))!!
        assertEquals(2, plan.replacements.size)
        assertEquals(20f, plan.replacements[0].endX, 0.05f)
        assertEquals(80f, plan.replacements[1].startX, 0.05f)
    }

    @Test
    fun duplicateCutsAreMerged() {
        // 两条边界在同一 x=40 处 → 只产生一个切点
        val l = line(0f, 0f, 100f, 0f)
        val segs = listOf(seg(40f, -10f, 40f, 10f), seg(40f, -20f, 40f, 20f))
        val cuts = TrimExtend.cutParams(l, segs, emptyList())
        assertEquals(1, cuts.size)
        assertEquals(0.4f, cuts[0], 0.001f)
    }

    // ─── EX ───

    @Test
    fun extendEndToNearestBoundary() {
        val l = line(0f, 0f, 100f, 0f)
        val segs = listOf(seg(150f, -10f, 150f, 10f), seg(200f, -10f, 200f, 10f))
        val plan = TrimExtend.extendAt(l, Point2D(90f, 0f), segs, emptyList())!!
        assertEquals(150f, plan.replacement.endX, 0.001f)
        assertEquals(100f, plan.from.x, 0.001f)
        assertEquals(150f, plan.to.x, 0.001f)
    }

    @Test
    fun extendStartSide() {
        val l = line(0f, 0f, 100f, 0f)
        val segs = listOf(seg(-50f, -10f, -50f, 10f))
        val plan = TrimExtend.extendAt(l, Point2D(10f, 0f), segs, emptyList())!!
        assertEquals(-50f, plan.replacement.startX, 0.001f)
        assertEquals(100f, plan.replacement.endX, 0.001f)
    }

    @Test
    fun extendNoBoundaryOnThatSideReturnsNull() {
        val l = line(0f, 0f, 100f, 0f)
        // 只有背后的边界，点右半边 → 右侧没有可延伸的
        assertNull(TrimExtend.extendAt(l, Point2D(90f, 0f), listOf(seg(-50f, -10f, -50f, 10f)), emptyList()))
    }

    @Test
    fun extendBoundaryStillLimitedToItsExtent() {
        val l = line(0f, 0f, 100f, 0f)
        // 边界在 x=150 但 y 范围不碰到 y=0 → 不算
        assertNull(TrimExtend.extendAt(l, Point2D(90f, 0f), listOf(seg(150f, 5f, 150f, 20f)), emptyList()))
    }

    @Test
    fun extendWithEllipseBoundary() {
        val l = line(0f, 0f, 100f, 0f)
        // 椭圆中心 (150,0)，rx=30 → 右侧交点 x=120 最近
        val plan = TrimExtend.extendAt(l, Point2D(90f, 0f), emptyList(), listOf(circle(150f, 0f, 30f, 10f)))!!
        assertEquals(120f, plan.replacement.endX, 0.05f)
    }

    // ─── 边界池 ───

    @Test
    fun buildBoundariesExcludesTarget() {
        val l = line(0f, 0f, 100f, 0f)
        val boundary = line(40f, -10f, 40f, 10f)
        val (segs, circles) = TrimExtend.buildBoundaries(listOf(l, boundary), 0)
        assertEquals(1, segs.size)
        assertTrue(circles.isEmpty())
    }

    @Test
    fun rectangleBoundaryWorksViaBuildBoundaries() {
        // 矩形四条边进边界池：右边界 x=100 与线 (0,0)-(200,0) 交于 t=0.5
        val l = line(0f, 0f, 200f, 0f)
        val rect = DrawingPrimitive.RectanglePrimitive(
            corners = listOf(
                Point2D(0f, -50f), Point2D(100f, -50f),
                Point2D(100f, 50f), Point2D(0f, 50f)
            ),
            color = Color.Black, strokeWidth = 1f
        )
        val (segs, circles) = TrimExtend.buildBoundaries(listOf(l, rect), 0)
        assertTrue(circles.isEmpty())
        val cuts = TrimExtend.cutParams(l, segs, circles)
        assertEquals(listOf(0.5f), cuts.map { Math.round(it * 1000) / 1000f })
        val plan = TrimExtend.trimAt(l, Point2D(50f, 0f), segs, circles)!!
        assertEquals(100f, plan.replacements[0].startX, 0.05f)
        assertEquals(200f, plan.replacements[0].endX, 0.05f)
    }

    // ─── EX：点中指定边界对象 ───

    @Test
    fun extendToBoundaryForwardPicksFirstIntersection() {
        val l = line(0f, 0f, 100f, 0f)
        // 指定边界（如被点中的多边形两条边）在延长线正方向有两个交点：取最近的第一交点
        val segs = listOf(seg(150f, -10f, 150f, 10f), seg(220f, -10f, 220f, 10f))
        val plan = TrimExtend.extendToBoundary(l, segs, emptyList())!!
        assertEquals(100f, plan.from.x, 0.001f)
        assertEquals(150f, plan.to.x, 0.001f)
        assertEquals(150f, plan.replacement.endX, 0.001f)
        assertEquals(0f, plan.replacement.startX, 0.001f)
        assertEquals(0f, plan.replacement.startY, 0.001f) // 线 (0,0)-(150,0)，start 固定
    }

    @Test
    fun extendToBoundaryReverseDirectionExtendsStart() {
        val l = line(0f, 0f, 100f, 0f)
        val segs = listOf(seg(-60f, -10f, -60f, 10f))
        val plan = TrimExtend.extendToBoundary(l, segs, emptyList())!!
        assertEquals(0f, plan.from.x, 0.001f)
        assertEquals(-60f, plan.to.x, 0.001f)
        assertEquals(-60f, plan.replacement.startX, 0.001f)
        assertEquals(100f, plan.replacement.endX, 0.001f)
    }

    @Test
    fun extendToBoundaryBothDirectionsUnreachableReturnsNull() {
        val l = line(0f, 0f, 100f, 0f)
        // 边界只在延长线之外、与无限延长线不相交
        assertNull(TrimExtend.extendToBoundary(l, listOf(seg(150f, 10f, 150f, 20f)), emptyList()))
        // 边界只与目标线本体相交（0<t<1），延长线两侧都碰不到 → 不可延伸
        assertNull(TrimExtend.extendToBoundary(l, listOf(seg(50f, -10f, 50f, 10f)), emptyList()))
        // 平行于延长线 → 无交点
        assertNull(TrimExtend.extendToBoundary(l, listOf(seg(0f, 10f, 100f, 10f)), emptyList()))
    }

    @Test
    fun extendToBoundaryPicksCloserSideWhenBothReachable() {
        // 椭圆中心 (0,0)、rx=150 包住线 (0,0)-(50,0)：两向交点 x=-150 与 x=150，
        // 末端延伸 100、起端延伸 150 → 挑更近的末端
        val l = line(0f, 0f, 50f, 0f)
        val plan = TrimExtend.extendToBoundary(l, emptyList(), listOf(circle(0f, 0f, 150f, 10f)))!!
        assertEquals(150f, plan.replacement.endX, 0.05f)
        assertEquals(0f, plan.replacement.startX, 0.001f)
    }

    @Test
    fun extendToBoundaryClickedClosedPolygonObject() {
        // 用户场景：斜/水平线朝上方多边形轮廓延伸；把被点中的多边形自身几何当边界池
        val l = line(0f, 0f, 100f, 0f)
        val poly = DrawingPrimitive.FreehandPath(
            points = listOf(
                Point2D(150f, -40f), Point2D(220f, -40f), Point2D(180f, 40f)
            ),
            isClosed = true, color = Color.Black, strokeWidth = 1f
        )
        val (segs, circles) = LineSnap.buildPool(listOf(poly))
        val plan = TrimExtend.extendToBoundary(l, segs, circles)!!
        // 两条斜边与 y=0 交于 x=165 与 x=200 → 取最近的 x=165
        assertEquals(165f, plan.replacement.endX, 0.05f)
    }

    // ─── 连续 TR/EX：批量延伸与选区索引重映射 ───

    @Test
    fun extendAllToBoundaryReturnsEveryReachableLine() {
        val l0 = line(0f, 0f, 100f, 0f)
        val l1 = line(0f, 10f, 100f, 10f)
        val l2 = line(0f, 20f, 100f, 20f)
        val l3 = line(0f, 40f, 100f, 40f)   // 边界 y 范围到 30，碰不到
        val boundary = listOf(seg(150f, -10f, 150f, 30f))
        val plans = TrimExtend.extendAllToBoundary(
            listOf(0 to l0, 1 to l1, 2 to l2, 3 to l3),
            boundary,
            emptyList()
        )
        assertEquals(listOf(0, 1, 2), plans.map { it.targetIndex })
        for (item in plans) {
            assertEquals(150f, item.plan.replacement.endX, 0.001f)
        }
    }

    @Test
    fun remapEndpointReplaceKeepsTargetAtSameIndex() {
        val r = TrimExtend.remapSelectionAfterReplace(setOf(0, 2, 5), targetIndex = 2, replacementCount = 1)
        assertEquals(setOf(0, 2, 5), r.selectedIndices)
        assertEquals(setOf(2), r.targetIndices)
    }

    @Test
    fun remapMiddleSplitAddsBothPiecesAndShiftsLaterSelections() {
        val r = TrimExtend.remapSelectionAfterReplace(setOf(1, 3, 6), targetIndex = 3, replacementCount = 2)
        assertEquals(setOf(1, 3, 4, 7), r.selectedIndices)
        assertEquals(setOf(3, 4), r.targetIndices)
    }

    @Test
    fun remapSplitWithUnselectedTargetOnlyShiftsOtherSelections() {
        val r = TrimExtend.remapSelectionAfterReplace(setOf(1, 5), targetIndex = 3, replacementCount = 2)
        assertEquals(setOf(1, 6), r.selectedIndices)
        assertTrue(r.targetIndices.isEmpty())
    }

    @Test
    fun remapMultipleSequentialOperationsKeepEachLineTracked() {
        // 初始选中 3 条线：0、2、4
        val first = TrimExtend.remapSelectionAfterReplace(setOf(0, 2, 4), targetIndex = 2, replacementCount = 2)
        assertEquals(setOf(0, 2, 3, 5), first.selectedIndices)
        assertEquals(setOf(2, 3), first.targetIndices)
        // 再拆刚拆出的右段（索引 3）：其余线继续跟着右移
        val second = TrimExtend.remapSelectionAfterReplace(first.selectedIndices, targetIndex = 3, replacementCount = 2)
        assertEquals(setOf(0, 2, 3, 4, 6), second.selectedIndices)
        assertEquals(setOf(3, 4), second.targetIndices)
        // 再对索引 0 做端点裁剪（1 替 1）：索引不变
        val third = TrimExtend.remapSelectionAfterReplace(second.selectedIndices, targetIndex = 0, replacementCount = 1)
        assertEquals(second.selectedIndices, third.selectedIndices)
        assertEquals(setOf(0), third.targetIndices)
    }

    @Test
    fun remapReplacementsActuallyPointToTheRightPrimitives() {
        val l0 = line(0f, 0f, 10f, 0f)
        val l1 = line(0f, 10f, 10f, 10f)
        val l2 = line(0f, 20f, 10f, 20f)
        val l3 = line(0f, 30f, 10f, 30f)
        val list = mutableListOf<DrawingPrimitive>(l0, l1, l2, l3)
        val selected = setOf(0, 2, 3)
        // 把索引 2 的线拆成两段（模拟 TR 剪中段）
        val left = line(0f, 20f, 4f, 20f)
        val right = line(6f, 20f, 10f, 20f)
        list.removeAt(2)
        list.addAll(2, listOf(left, right))
        val r = TrimExtend.remapSelectionAfterReplace(selected, targetIndex = 2, replacementCount = 2)
        assertEquals(setOf(0, 2, 3, 4), r.selectedIndices)
        assertTrue(list[r.selectedIndices.first { it == 0 }] === l0)
        assertTrue(list[r.selectedIndices.first { it == 2 }] === left)
        assertTrue(list[r.selectedIndices.first { it == 3 }] === right)
        assertTrue(list[r.selectedIndices.first { it == 4 }] === l3)
    }

    @Test
    fun remapZeroReplacementsRemovesTargetAndPullsLaterIndicesBack() {
        val removedRoot = TrimExtend.remapSelectionAfterReplace(setOf(0, 2), targetIndex = 0, replacementCount = 0)
        assertEquals(setOf(1), removedRoot.selectedIndices)
        assertTrue(removedRoot.targetIndices.isEmpty())
        val removedLast = TrimExtend.remapSelectionAfterReplace(setOf(0, 3), targetIndex = 3, replacementCount = 0)
        assertEquals(setOf(0), removedLast.selectedIndices)
    }
}
