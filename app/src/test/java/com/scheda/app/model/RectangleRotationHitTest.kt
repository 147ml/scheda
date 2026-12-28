package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * RectanglePrimitive.distanceTo / fenceHitsGeometry 含 rotation 单测。
 *
 * 口径（与 drawRectanglePrimitive / TrimGeometry.rectangleWorldCorners 一致）：
 * 世界四角 = corners 的 AABB 四角绕 AABB 中心旋转 rotation。
 * 基准矩形 corners=(0,0)-(100,20)：AABB 中心 (50,10)，半宽 50、半高 10。
 *  - rotation=PI/2 后世界四角为 (60,-40)、(60,60)、(40,60)、(40,-40)，
 *    即旋转后的世界范围 x∈[40,60]、y∈[-40,60]；
 *  - rotation=-PI/2 得到同一组世界四角（矩形关于中心对称）；
 *  - rotation=PI/4 后世界四角约为 (21.716,-32.426)、(92.426,38.284)、(78.284,52.426)、(7.574,-18.284)。
 */
class RectangleRotationHitTest {

    private val quarter = (PI / 2.0).toFloat()
    private val negQuarter = (-PI / 2.0).toFloat()
    private val eighthTurn = (PI / 4.0).toFloat()
    private val halfTurn = PI.toFloat()

    /** 基准矩形：corners=(0,0)-(100,20)，可指定 rotation。 */
    private fun rect(rotation: Float = 0f) = DrawingPrimitive.RectanglePrimitive(
        corners = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 20f), Point2D(0f, 20f)
        ),
        rotation = rotation,
        color = Color.Black,
        strokeWidth = 2f
    )

    private fun assertDist(expected: Float, rotation: Float, x: Float, y: Float, delta: Float = 0.05f, label: String) {
        assertEquals(label, expected, rect(rotation).distanceTo(Point2D(x, y)), delta)
    }

    // ─── distanceTo ──────────────────────────────────────

    @Test
    fun distanceToAtZeroRotationKeepsLegacySemantics() {
        val r = rect(0f)
        // 四边上的点距离为 0
        assertEquals("底边中点", 0f, r.distanceTo(Point2D(50f, 0f)), 0.01f)
        assertEquals("右边中点", 0f, r.distanceTo(Point2D(100f, 10f)), 0.01f)
        assertEquals("左边中点", 0f, r.distanceTo(Point2D(0f, 10f)), 0.01f)
        assertEquals("上边中点", 0f, r.distanceTo(Point2D(50f, 20f)), 0.01f)
        // 矩形内部：到最近边（y=0 或 y=20）的垂距
        assertEquals("内部中心", 10f, r.distanceTo(Point2D(50f, 10f)), 0.01f)
        assertEquals("内部靠底边", 2f, r.distanceTo(Point2D(50f, 2f)), 0.01f)
        // 矩形外侧：到最近边的垂距
        assertEquals("下方外 5", 5f, r.distanceTo(Point2D(50f, -5f)), 0.01f)
        assertEquals("右方外 10", 10f, r.distanceTo(Point2D(110f, 10f)), 0.01f)
        // 角外：到最近角点的距离
        assertEquals("左下角外 3-4-5", 5f, r.distanceTo(Point2D(-3f, -4f)), 0.01f)
        assertEquals("右下角外", hypot(10f, 5f), r.distanceTo(Point2D(110f, 25f)), 0.05f)
    }

    @Test
    fun distanceToQuarterTurnMatchesRotatedWorldGeometry() {
        // 旋转后世界四角 (60,-40),(60,60),(40,60),(40,-40)；四角与四边中点都在旋转后矩形边上。
        val onRotatedBoundary = listOf(
            Point2D(40f, -40f), Point2D(60f, -40f), Point2D(60f, 60f), Point2D(40f, 60f),
            Point2D(40f, 10f), Point2D(60f, 10f),
            Point2D(50f, 60f), Point2D(50f, -40f)
        )
        for (p in onRotatedBoundary) {
            assertDist(0f, quarter, p.x, p.y, label = "旋转后边上点 $p")
        }

        // 旋转后内部：x∈[40,60], y∈[-40,60]，最近边为 x=40 或 x=60。
        assertDist(10f, quarter, 50f, 10f, label = "旋转后内部中心到竖边 10")
        assertDist(5f, quarter, 55f, 30f, label = "旋转后内部靠右边 5")
        assertDist(10f, quarter, 50f, 30f, label = "旋转后内部中轴 (50,30) 到竖边 10")

        // 旋转后外侧：到最近边/角点的垂距。
        assertDist(5f, quarter, 35f, 10f, label = "旋转后左侧外 5")
        assertDist(5f, quarter, 50f, 65f, label = "旋转后上方外 5")
        assertDist(30f, quarter, 90f, 10f, label = "旋转后右侧外 30")
        assertDist(40f, quarter, 0f, 0f, label = "原左下角 (0,0) 旋转后在矩形外 40")
        // (35,-45) 在左下角外，投影落在角外 → 到角点 (40,-40) 距离 √(5²+5²)=√50。
        assertDist(sqrt(50f), quarter, 35f, -45f, label = "旋转后左下角外到角点 √50")
    }

    @Test
    fun distanceToRotatedDiffersFromUnrotatedInterpretation() {
        val unrotated = rect(0f)
        val rotated = rect(quarter)

        // (50,0)：未旋转在底边上=0；旋转后在竖直矩形内部，到 x=40/60 边=10。
        assertEquals("未旋转 (50,0) 在底边上", 0f, unrotated.distanceTo(Point2D(50f, 0f)), 0.01f)
        assertEquals("旋转后 (50,0) 在内部到竖边 10", 10f, rotated.distanceTo(Point2D(50f, 0f)), 0.01f)

        // (55,30)：未旋转在矩形上方外侧=10；旋转后在内部靠右边=5。
        assertEquals("未旋转 (55,30) 上方外 10", 10f, unrotated.distanceTo(Point2D(55f, 30f)), 0.01f)
        assertEquals("旋转后 (55,30) 内部靠右边 5", 5f, rotated.distanceTo(Point2D(55f, 30f)), 0.01f)

        // (90,10)：未旋转在内部=10；旋转后在右侧外=30。
        assertEquals("未旋转 (90,10) 内部 10", 10f, unrotated.distanceTo(Point2D(90f, 10f)), 0.01f)
        assertEquals("旋转后 (90,10) 右侧外 30", 30f, rotated.distanceTo(Point2D(90f, 10f)), 0.01f)

        // (10,10)：未旋转在内部=10；旋转后在左侧外=30。
        assertEquals("未旋转 (10,10) 内部 10", 10f, unrotated.distanceTo(Point2D(10f, 10f)), 0.01f)
        assertEquals("旋转后 (10,10) 左侧外 30", 30f, rotated.distanceTo(Point2D(10f, 10f)), 0.01f)
    }

    @Test
    fun distanceToNegativeQuarterTurnAndDiagonalRotation() {
        // rotation=-PI/2：矩形集合与 +PI/2 相同（x∈[40,60], y∈[-40,60]）。
        assertDist(0f, negQuarter, 40f, 10f, label = "负 90° 左边中点")
        assertDist(0f, negQuarter, 60f, -40f, label = "负 90° 角点 (60,-40)")
        assertDist(10f, negQuarter, 50f, 10f, label = "负 90° 内部")
        assertDist(5f, negQuarter, 35f, 10f, label = "负 90° 左侧外 5")
        assertDist(10f, negQuarter, 50f, 0f, label = "负 90° (50,0) 到竖边 10")

        // rotation=PI/4：半宽 50、半高 10 绕中心 (50,10) 旋转 45°。
        val s = sqrt(0.5f) // cos45=sin45≈0.70710677
        // 原上边中点局部 (0,-10) → 世界 (50+10s, 10-10s)，在旋转后长边上。
        assertDist(0f, eighthTurn, 50f + 10f * s, 10f - 10f * s, delta = 0.02f, label = "45° 原上边中点落在旋转后边上")
        // 中心到最近长边 = 半高 10。
        assertDist(10f, eighthTurn, 50f, 10f, delta = 0.02f, label = "45° 中心到最近边 10")
        // 沿局部 +y 法向再外移 5：局部 (0,15) → 世界 (50-15s, 10+15s)。
        assertDist(5f, eighthTurn, 50f - 15f * s, 10f + 15f * s, label = "45° 外侧法向 5")
        // 45° 后世界四角应落在边上（旋转几何确实按 AABB 中心旋转）。
        assertDist(0f, eighthTurn, 21.7157f, -32.4264f, delta = 0.02f, label = "45° 角点 (21.716,-32.426)")
        assertDist(0f, eighthTurn, 92.4264f, 38.2843f, delta = 0.02f, label = "45° 角点 (92.426,38.284)")
    }

    // ─── fenceHitsGeometry ───────────────────────────────

    @Test
    fun fenceHitsGeometryRotatedQuarterTurnCrossesRotatedEdges() {
        val rotated = rect(quarter)
        val unrotated = rect(0f)

        // 跨旋转后左边 x=40（y∈[-30,-20] 落在 [-40,60] 内）
        val leftCross = Bounds(35f, -30f, 45f, -20f)
        assertTrue("旋转后跨左边 x=40 应命中", rotated.fenceHitsGeometry(leftCross))
        assertFalse("同 corners 未旋转时框在矩形下方，不命中", unrotated.fenceHitsGeometry(leftCross))

        // 跨旋转后右边 x=60
        val rightCross = Bounds(55f, 50f, 65f, 55f)
        assertTrue("旋转后跨右边 x=60 应命中", rotated.fenceHitsGeometry(rightCross))
        assertFalse("未旋转时框在矩形上方，不命中", unrotated.fenceHitsGeometry(rightCross))

        // 跨旋转后上边 y=60
        val topCross = Bounds(45f, 55f, 55f, 65f)
        assertTrue("旋转后跨上边 y=60 应命中", rotated.fenceHitsGeometry(topCross))
        assertFalse("未旋转时框在矩形上方，不命中", unrotated.fenceHitsGeometry(topCross))

        // 跨旋转后下边 y=-40
        val bottomCross = Bounds(45f, -45f, 55f, -35f)
        assertTrue("旋转后跨下边 y=-40 应命中", rotated.fenceHitsGeometry(bottomCross))
        assertFalse("未旋转时框在矩形下方，不命中", unrotated.fenceHitsGeometry(bottomCross))
    }

    @Test
    fun fenceHitsGeometryRotatedQuarterTurnMissesAndContrastsWithUnrotated() {
        val rotated = rect(quarter)
        val unrotated = rect(0f)

        // 未旋转命中 / 旋转后不命中：框在左侧 x∈[0,20]，旋转后矩形在 x∈[40,60]。
        val leftFence = Bounds(0f, -5f, 20f, 5f)
        assertTrue("未旋转时框穿底边/含左下角，应命中", unrotated.fenceHitsGeometry(leftFence))
        assertFalse("旋转后框落在矩形左侧外，不命中", rotated.fenceHitsGeometry(leftFence))

        // 未旋转命中 / 旋转后不命中：框在右侧 x∈[70,80]，旋转后矩形最右 x=60。
        val rightFence = Bounds(70f, -10f, 80f, 10f)
        assertTrue("未旋转时框穿底边 y=0，应命中", unrotated.fenceHitsGeometry(rightFence))
        assertFalse("旋转后框落在矩形右侧外，不命中", rotated.fenceHitsGeometry(rightFence))

        // 旋转后命中 / 未旋转不命中：框包含旋转后角点 (60,60)。
        val cornerFence = Bounds(55f, 55f, 65f, 65f)
        assertTrue("框包含旋转后角点 (60,60) 应命中", rotated.fenceHitsGeometry(cornerFence))
        assertFalse("未旋转时框在矩形上方，不命中", unrotated.fenceHitsGeometry(cornerFence))

        // 远处框：两种角度都不命中。
        val farFence = Bounds(200f, 200f, 210f, 210f)
        assertFalse("旋转后远处框不命中", rotated.fenceHitsGeometry(farFence))
        assertFalse("未旋转远处框不命中", unrotated.fenceHitsGeometry(farFence))
    }

    @Test
    fun fenceHitsGeometryOtherAndNegativeAngles() {
        // rotation=PI/4：原右短边旋转后从 (92.426,38.284) 到 (78.284,52.426)，中点约 (85.355,45.355)。
        val diag = rect(eighthTurn)
        val unrotated = rect(0f)
        val edgeFence = Bounds(84f, 44f, 87f, 47f)
        assertTrue("45° 旋转后框跨原右短边应命中", diag.fenceHitsGeometry(edgeFence))
        assertFalse("未旋转时 y∈[44,47] 在矩形上方，不命中", unrotated.fenceHitsGeometry(edgeFence))

        // 45° 旋转后最左 x≈7.574；框 x∈[0,5] 不命中（未旋转时框含左边缘 (0,0)-(0,10)）。
        val leftFence = Bounds(0f, 0f, 5f, 10f)
        assertTrue("未旋转时框含左边缘应命中", unrotated.fenceHitsGeometry(leftFence))
        assertFalse("45° 旋转后框在矩形左侧外，不命中", diag.fenceHitsGeometry(leftFence))

        // rotation=-PI/2：世界范围同 +PI/2，跨左边命中；上方远处不命中。
        val negQuarterRect = rect(negQuarter)
        assertTrue("负 90° 跨左边 x=40 应命中", negQuarterRect.fenceHitsGeometry(Bounds(35f, -30f, 45f, -20f)))
        assertFalse("负 90° 框在 y≥70>60 上方，不命中", negQuarterRect.fenceHitsGeometry(Bounds(35f, 70f, 45f, 80f)))

        // rotation=PI（180°）：矩形关于中心对称，世界范围与 0° 相同。
        val halfRect = rect(halfTurn)
        assertFalse("180° 同 0° 范围，左侧下方框不命中", halfRect.fenceHitsGeometry(Bounds(35f, -30f, 45f, -20f)))
        assertTrue("180° 同 0° 范围，右端框穿右边 x=100 应命中", halfRect.fenceHitsGeometry(Bounds(95f, -10f, 105f, 10f)))
    }
}
