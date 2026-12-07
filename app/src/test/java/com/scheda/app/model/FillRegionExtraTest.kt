package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 填充区域补充回归：退化输入、多孔洞、孔洞距离、镜像 flipY、超大坐标、
 * 属性 wither、DXF 计数、选框命中与深拷贝语义。
 *
 * 与 [FillRegionTest] 分工：那个文件钉基础几何，这里钉边界/异常路径。
 * 区域布尔运算本身走 android.graphics.Path，只能在设备上验证，这里只测纯数学部分。
 */
class FillRegionExtraTest {

    private fun ring(vararg pts: Pair<Float, Float>) = pts.map { Point2D(it.first, it.second) }
    private fun pt(x: Float, y: Float) = Point2D(x, y)

    /** 0..100 的外环 */
    private val square = ring(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)

    private fun fill(vararg rings: List<Point2D>) = DrawingPrimitive.FillRegionPrimitive(
        contours = rings.toList(), color = Color.Red, layerId = 1
    )

    // ── 1. 退化输入：不崩、不越界、不误判 ────────────────────────────────

    @Test
    fun emptyContoursNeverContainPoints() {
        val f = fill()
        assertFalse(f.containsPoint(0f, 0f))
        assertFalse(f.containsPoint(50f, 50f))
        assertNull("没有点时没有包围盒", f.computeBounds(null))
    }

    @Test
    fun emptyContoursDistanceIsSentinelNotCrash() {
        val f = fill()
        // 没有任何可测的边：返回哨兵值而不是抛异常/NaN（调用方按“无穷远”处理）
        val d = f.distanceTo(pt(10f, 10f))
        assertFalse("退化区域的距离不能是 NaN", d.isNaN())
        assertEquals(Float.MAX_VALUE, d, 0f)
    }

    @Test
    fun ringsWithLessThanThreePointsAreIgnoredByPointTest() {
        val f = fill(
            listOf(),                                   // 0 点
            ring(10f to 10f),                           // 1 点
            ring(20f to 20f, 80f to 80f)                // 2 点（退化成线段）
        )
        assertFalse(f.containsPoint(10f, 10f))
        assertFalse(f.containsPoint(50f, 50f))
        assertFalse(f.containsPoint(20f, 20f))
        // 距离计算对 2 点环仍按线段算，不抛异常
        val d = f.distanceTo(pt(50f, 50f))
        assertTrue("线段环的距离应为有限值", d.isFinite())
    }

    @Test
    fun allRingsDegenerateHasNoArea() {
        val f = fill(ring(0f to 0f), ring(50f to 50f))
        assertFalse(f.containsPoint(0f, 0f))
        assertFalse(f.containsPoint(50f, 50f))
        assertFalse("远处的选框不命中退化环", f.fenceHitsGeometry(Bounds(200f, 200f, 210f, 210f)))
    }

    @Test
    fun emptyRingYieldsNoBoundsAndNoFenceHit() {
        val f = fill(listOf())
        assertNull(f.computeBounds(null))
        // 空环在 fence 测试里被跳过，不能除零（containsPoint 兜底为 false）
        assertFalse(f.fenceHitsGeometry(Bounds(0f, 0f, 10f, 10f)))
    }

    /**
     * 记录现状（与“环不足 3 点就算空”的直觉不同）：computeBounds 只按点算，
     * 所以 1/2 点环仍会给出退化包围盒；只有“一个点都没有”才返回 null。
     * 这类环不参与面积判定，选中框只会退化成一个点/线段，无害。
     */
    @Test
    fun shortRingsStillProducePointBoundsNotNull() {
        val b = fill(ring(5f to 6f), ring(20f to 30f, 40f to 50f)).computeBounds(null)!!
        assertEquals(5f, b[0], 0.001f)
        assertEquals(6f, b[1], 0.001f)
        assertEquals(40f, b[2], 0.001f)
        assertEquals(50f, b[3], 0.001f)
    }

    // ── 2. 多孔洞（奇偶规则）────────────────────────────────────────────

    private val holeA = ring(10f to 10f, 30f to 10f, 30f to 30f, 10f to 30f)
    private val holeB = ring(70f to 70f, 90f to 70f, 90f to 90f, 70f to 90f)

    @Test
    fun twoDisjointHolesBothExcluded() {
        val f = fill(square, holeA, holeB)
        assertFalse("孔洞 A 内部", f.containsPoint(20f, 20f))
        assertFalse("孔洞 B 内部", f.containsPoint(80f, 80f))
        // 孔洞之间的“缝”——仍在外环内且不在任何孔内
        assertTrue("两孔之间的实心带", f.containsPoint(50f, 50f))
        assertTrue("孔 A 与左边界之间", f.containsPoint(5f, 20f))
        assertTrue("孔 A 与孔 B 的对角缝", f.containsPoint(50f, 20f))
        assertTrue("孔 B 与右边界之间", f.containsPoint(95f, 80f))
    }

    @Test
    fun twoHolesBoundsStillOuterRing() {
        val b = fill(square, holeA, holeB).computeBounds(null)!!
        assertEquals(0f, b[0], 0.001f)
        assertEquals(0f, b[1], 0.001f)
        assertEquals(100f, b[2], 0.001f)
        assertEquals(100f, b[3], 0.001f)
    }

    @Test
    fun outsideOuterRingIsFalseEvenBetweenHoles() {
        val f = fill(square, holeA, holeB)
        assertFalse(f.containsPoint(-5f, 50f))
        assertFalse(f.containsPoint(105f, 50f))
        assertFalse(f.containsPoint(50f, -5f))
        assertFalse(f.containsPoint(50f, 105f))
    }

    // ── 3. 孔洞内 distanceTo 必须是正距离，不能当区域返回 0 ─────────────

    @Test
    fun distanceInsideHoleIsPositiveToHoleBoundary() {
        val hole = ring(30f to 30f, 70f to 30f, 70f to 70f, 30f to 70f)
        val f = fill(square, hole)
        val d = f.distanceTo(pt(50f, 50f))
        assertTrue("孔洞内不算区域内部，距离必须 > 0", d > 0f)
        assertEquals("到孔边界（30/70）20 单位", 20f, d, 0.01f)
        // 对照：真正在实心区域的点距离是 0
        assertEquals(0f, f.distanceTo(pt(5f, 50f)), 0.001f)
    }

    @Test
    fun distanceFromPointInHoleUsesNearestHoleEdge() {
        // 靠右的孔洞：孔内点 (70,70) 到孔边 10，到外环边 30 → 必须取 10
        val hole = ring(60f to 60f, 80f to 60f, 80f to 80f, 60f to 80f)
        val f = fill(square, hole)
        assertEquals(10f, f.distanceTo(pt(70f, 70f)), 0.01f)
        // 贴着孔角外侧的实心点距离为 0（不算孔洞内）
        assertEquals(0f, f.distanceTo(pt(55f, 55f)), 0.001f)
    }

    // ── 4. mirrorPrimitive flipY=true（绕水平轴翻 y）─────────────────────

    @Test
    fun mirrorFlipYFlipsYAroundCenterKeepsX() {
        val m = fill(square).mirrorPrimitive(0f, 50f, flipY = true)
                as DrawingPrimitive.FillRegionPrimitive
        // 0..100 绕 y=50 翻 → 仍是 0..100，但顶点上下互换
        assertEquals(0f, m.contours[0][0].x, 0.001f)
        assertEquals(100f, m.contours[0][0].y, 0.001f)
        assertEquals(100f, m.contours[0][2].x, 0.001f)
        assertEquals(0f, m.contours[0][2].y, 0.001f)
    }

    @Test
    fun mirrorFlipYKeepsHoleRelativePosition() {
        val hole = ring(30f to 10f, 70f to 10f, 70f to 20f, 30f to 20f)
        val m = fill(square, hole).mirrorPrimitive(0f, 50f, flipY = true)
                as DrawingPrimitive.FillRegionPrimitive
        assertEquals(2, m.contours.size)
        assertEquals(0f, m.contours[0][0].x, 0.001f)    // 外环 (0,0) x 不变
        assertEquals(100f, m.contours[0][0].y, 0.001f)  // 外环 y: 100 - 0
        assertEquals(30f, m.contours[1][0].x, 0.001f)   // 孔洞 x 不变
        assertEquals(90f, m.contours[1][0].y, 0.001f)   // 孔洞 (30,10) → (30,90)
        assertEquals(80f, m.contours[1][2].y, 0.001f)   // 孔洞 (70,20) → (70,80)
    }

    @Test
    fun mirrorFlipXStillWorksOnAllRings() {
        val m = fill(square, holeA).mirrorPrimitive(50f, 0f, flipY = false)
                as DrawingPrimitive.FillRegionPrimitive
        assertEquals(100f, m.contours[0][0].x, 0.001f)  // 0 → 100
        assertEquals(0f, m.contours[0][2].x, 0.001f)    // 100 → 0
        assertEquals(90f, m.contours[1][0].x, 0.001f)   // 孔洞 10 → 90
        assertEquals(0f, m.contours[0][0].y, 0.001f)    // y 不变
    }

    // ── 5. 极大坐标：不溢出、包围盒有限 ─────────────────────────────────

    @Test
    fun hugeCoordinatesStayFinite() {
        val big = ring(
            -50000f to -50000f, 50000f to -50000f,
            50000f to 50000f, -50000f to 50000f
        )
        val f = fill(big)
        val b = f.computeBounds(null)!!
        assertTrue("包围盒不能溢出成 Infinity", b.all { it.isFinite() })
        assertEquals(-50000f, b[0], 0.01f)
        assertEquals(-50000f, b[1], 0.01f)
        assertEquals(50000f, b[2], 0.01f)
        assertEquals(50000f, b[3], 0.01f)
        assertTrue(f.containsPoint(0f, 0f))
        assertFalse(f.containsPoint(50001f, 0f))
        assertEquals(10000f, f.distanceTo(pt(60000f, 0f)), 0.1f)
    }

    @Test
    fun hugeCoordinatesWithHoleStillCorrect() {
        val bigHole = ring(-100f to -100f, 100f to -100f, 100f to 100f, -100f to 100f)
        val f = fill(
            ring(-50000f to -50000f, 50000f to -50000f, 50000f to 50000f, -50000f to 50000f),
            bigHole
        )
        assertFalse("±50000 外环里的大孔洞仍排除", f.containsPoint(0f, 0f))
        assertTrue(f.containsPoint(1000f, 1000f))
        assertEquals("孔洞中心到孔边 100", 100f, f.distanceTo(pt(0f, 0f)), 0.01f)
    }

    // ── 6. wither：返回新对象、contours 原样保留 ────────────────────────

    @Test
    fun withersReturnNewObjectsKeepingContours() {
        val f = fill(square, holeA)

        val recolored = f.withColor(Color.Blue) as DrawingPrimitive.FillRegionPrimitive
        assertNotSame(f, recolored)
        assertEquals(Color.Blue, recolored.color)
        assertEquals("改色不动轮廓", f.contours, recolored.contours)
        assertEquals(Color.Red, f.color)

        val relayered = f.withLayerId(7) as DrawingPrimitive.FillRegionPrimitive
        assertNotSame(f, relayered)
        assertEquals(7, relayered.layerId)
        assertEquals(f.contours, relayered.contours)
        assertEquals(1, f.layerId)

        val rescaled = f.withLineScaleFactor(2.5f) as DrawingPrimitive.FillRegionPrimitive
        assertNotSame(f, rescaled)
        assertEquals(2.5f, rescaled.lineScaleFactor, 0.0001f)
        assertEquals(f.contours, rescaled.contours)
        assertEquals(1f, f.lineScaleFactor, 0.0001f)
    }

    // ── 7. DXF 计数：一个 HATCH 装下全部环 ──────────────────────────────

    @Test
    fun dxfCountsAreOneForMultiRingFill() {
        val f = fill(square, holeA, holeB)
        assertEquals("一个 HATCH 实体装全部环", 1, f.dxfEntityCount())
        assertEquals(1, f.dxfHandleCount())
        assertEquals("填充", f.typeName)
    }

    // ── 8. fenceHitsGeometry ────────────────────────────────────────────

    @Test
    fun fenceInsideRegionHits() {
        assertTrue("选框完全落在实心区域内应命中", fill(square).fenceHitsGeometry(Bounds(10f, 10f, 20f, 20f)))
        assertTrue(
            "多孔洞时落在两孔之间的实心带",
            fill(square, holeA, holeB).fenceHitsGeometry(Bounds(40f, 40f, 60f, 60f))
        )
    }

    @Test
    fun fenceOutsideRegionMisses() {
        assertFalse("选框完全在区域外", fill(square).fenceHitsGeometry(Bounds(200f, 200f, 210f, 210f)))
        assertFalse(fill(square).fenceHitsGeometry(Bounds(-50f, -50f, -10f, -10f)))
    }

    @Test
    fun fenceCrossingOutlineHits() {
        assertTrue("跨过右边", fill(square).fenceHitsGeometry(Bounds(90f, 40f, 110f, 60f)))
        assertTrue("跨过左上角", fill(square).fenceHitsGeometry(Bounds(-10f, -10f, 10f, 10f)))
        assertTrue("细长条穿过整块", fill(square).fenceHitsGeometry(Bounds(-10f, 49f, 110f, 51f)))
    }

    @Test
    fun fenceInsideHoleMisses() {
        val hole = ring(30f to 30f, 70f to 30f, 70f to 70f, 30f to 70f)
        val f = fill(square, hole)
        assertFalse("选框落在孔洞里不算命中", f.fenceHitsGeometry(Bounds(40f, 40f, 60f, 60f)))
    }

    @Test
    fun fenceContainingWholeRegionHits() {
        assertTrue(fill(square).fenceHitsGeometry(Bounds(-10f, -10f, 110f, 110f)))
    }

    // ── 9. deepCopy 语义 ────────────────────────────────────────────────

    @Test
    fun deepCopyIsDistinctObjectWithEqualData() {
        val f = fill(square, holeA)
        val c = f.deepCopy() as DrawingPrimitive.FillRegionPrimitive
        assertNotSame(f, c)
        assertEquals(f.contours, c.contours)
        assertEquals(f.color, c.color)
        assertEquals(f.layerId, c.layerId)
        assertEquals(f.lineScaleFactor, c.lineScaleFactor)
    }

    @Test
    fun modifyingOriginalAfterDeepCopyLeavesCopyIntact() {
        val f = fill(square)
        val c = f.deepCopy() as DrawingPrimitive.FillRegionPrimitive

        // 通过公开 API“修改”原对象：全都返回新实例，不应影响副本
        val moved = f.shiftPrimitive(500f, 500f) as DrawingPrimitive.FillRegionPrimitive
        f.withColor(Color.Green)
        f.withLayerId(9)
        f.withLineScaleFactor(3f)

        assertEquals(0f, f.contours[0][0].x, 0.001f)      // 原对象本身没被 shift 改动
        assertEquals(0f, c.contours[0][0].x, 0.001f)
        assertEquals(500f, moved.contours[0][0].x, 0.001f)
        assertEquals(Color.Red, c.color)
        assertEquals(1, c.layerId)
        assertEquals(1f, c.lineScaleFactor, 0.0001f)
    }

    /**
     * 记录现状：deepCopy 走 data class copy()，环列表与源共享（浅拷贝）。
     * 生产路径的 contours 都是 map 出来的不可变 List，所以当前无实际风险；
     * 若将来有人塞 MutableList 进来并原地改点，副本会被带跑。
     */
    @Test
    fun deepCopySharesRingLists() {
        val source = mutableListOf(mutableListOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f)))
        val f = DrawingPrimitive.FillRegionPrimitive(contours = source, color = Color.Red)
        val c = f.deepCopy() as DrawingPrimitive.FillRegionPrimitive
        assertSame("copy() 不复制环列表", f.contours, c.contours)
        source[0].add(Point2D(0f, 100f))
        assertEquals("共享底层列表 → 副本看到新增点", 4, c.contours[0].size)
    }
}
