package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin

/**
 * 渲染样条的切线（catmullRomControlPoints）：等距采样时与教科书式 Catmull-Rom 逐位一致（已有笔迹渲染不变）；
 * 点距悬殊时长直边旁的短段不再过冲成尖刺——这是合并轮廓的第二道防线，拐角检测全部失效时也成立。
 */
class CatmullRomSplineTest {

    private fun textbook(p0: Point2D, p1: Point2D, p2: Point2D, p3: Point2D): FloatArray = floatArrayOf(
        p1.x + (p2.x - p0.x) / 6f, p1.y + (p2.y - p0.y) / 6f,
        p2.x - (p3.x - p1.x) / 6f, p2.y - (p3.y - p1.y) / 6f
    )

    private fun controlPoints(p: List<Point2D>): FloatArray {
        val cp = FloatArray(4)
        catmullRomControlPoints(p[0].x, p[0].y, p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y, cp)
        return cp
    }

    @Test
    fun evenlySpacedPointsRenderExactlyLikeTextbookCatmullRom() {
        // 等距（只差浮点舍入）：控制点逐位相同，所有已有手绘笔迹、DXF 导入的渲染保持不变
        var seed = 7L
        fun nextTurn(): Double {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 11).toDouble() / (1L shl 53)) * 2.4 - 1.2
        }
        val cp = FloatArray(4)
        for (trial in 0 until 3000) {
            val p = ArrayList<Point2D>()
            p.add(Point2D(((trial * 37) % 900 - 450).toFloat(), ((trial * 53) % 700 - 350).toFloat()))
            var ang = 0.3
            for (k in 0 until 3) {
                ang += nextTurn()
                p.add(Point2D(p[p.size - 1].x + 7.3f * cos(ang).toFloat(), p[p.size - 1].y + 7.3f * sin(ang).toFloat()))
            }
            catmullRomControlPoints(p[0].x, p[0].y, p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y, cp)
            val t = textbook(p[0], p[1], p[2], p[3])
            for (k in 0 until 4) assertEquals("trial=$trial cp[$k]", t[k], cp[k], 0f)
        }
    }

    @Test
    fun moderatelyUnevenSpacingIsLeftUnchanged() {
        // 相邻段长之比在 2 倍以内（含恰好 2 倍）都沿用教科书式公式
        for (lens in listOf(floatArrayOf(10f, 5.3f, 9f), floatArrayOf(10f, 19.2f, 10f), floatArrayOf(5f, 10f, 5f), floatArrayOf(2f, 1f, 0.52f))) {
            val p = listOf(
                Point2D(3f, -4f),
                Point2D(3f + lens[0] * 0.6f, -4f + lens[0] * 0.8f),
                Point2D(3f + lens[0] * 0.6f - lens[1] * 0.8f, -4f + lens[0] * 0.8f + lens[1] * 0.6f),
                Point2D(3f + lens[0] * 0.6f - lens[1] * 0.8f + lens[2] * 0.1f, -4f + lens[0] * 0.8f + lens[1] * 0.6f + lens[2] * 0.995f)
            )
            val t = textbook(p[0], p[1], p[2], p[3])
            val c = controlPoints(p)
            // 恰好 2 倍的边界上坐标舍入会让比例略越过阈值，留一点浮点余量
            for (k in 0 until 4) assertEquals("lens=${lens.toList()} cp[$k]", t[k], c[k], 1e-4f)
        }
    }

    @Test
    fun duplicatedNeighbourPointsStayFinite() {
        // 首尾或连点处的重复点：相邻段长为 0。悬殊判定这时会完全改用本段切线，方向退化为沿弦，
        // 结果必须是有限数——出 NaN 的话整条路径都画不出来
        val p1 = Point2D(3f, -4f)
        val p2 = Point2D(13f, 8f)
        for (p in listOf(listOf(p1, p1, p2, p2), listOf(p1, p1, p2, Point2D(100f, 100f)), listOf(Point2D(-50f, 90f), p1, p2, p2))) {
            val c = controlPoints(p)
            for (k in 0 until 4) assertTrue("点列 $p 的控制点 cp[$k]=${c[k]} 应是有限数", c[k].isFinite())
            if (p[0] == p1) {
                assertEquals("前一点重合：出发切线沿弦、长度为弦长的 1/3", p1.x + (p2.x - p1.x) / 3f, c[0], 1e-4f)
                assertEquals(p1.y + (p2.y - p1.y) / 3f, c[1], 1e-4f)
            }
            if (p[3] == p2) {
                assertEquals("后一点重合：到达切线沿弦、长度为弦长的 1/3", p2.x - (p2.x - p1.x) / 3f, c[2], 1e-4f)
                assertEquals(p2.y - (p2.y - p1.y) / 3f, c[3], 1e-4f)
            }
        }
        // 本段两端重合：沿用教科书式公式，同样是有限数
        val same = controlPoints(listOf(p1, p1, p1, p2))
        for (k in 0 until 4) assertTrue("cp[$k]=${same[k]} 应是有限数", same[k].isFinite())
    }

    /** 胶囊形顶点环：两条直边的端点 + 两端半圆上的等弧长点，切点处不标尖角（渲染层的最坏情况）。 */
    private fun capsulePoints(length: Float, radius: Float): List<Point2D> {
        val step = maxOf(1f, (2 * length + 2 * PI * radius).toFloat() / 400f)
        val pts = ArrayList<Point2D>()
        fun arc(cx: Float, a0: Double, a1: Double) {
            val n = maxOf(1, round(abs(a1 - a0) * radius / step).toInt())
            for (k in 1 until n) {
                val a = a0 + (a1 - a0) * k / n
                pts.add(Point2D(cx + radius * cos(a).toFloat(), radius * sin(a).toFloat()))
            }
        }
        val h = length / 2
        pts.add(Point2D(h, -radius))
        arc(h, -PI / 2, PI / 2)
        pts.add(Point2D(-h, radius))
        arc(-h, PI / 2, 3 * PI / 2)
        return pts
    }

    @Test
    fun longStraightEdgeBesideDenseCurveSamplesDoesNotOvershoot() {
        // 直边端点紧挨一步长的曲线采样点：教科书式公式把整条直边的长度当成切线幅度，
        // 在切点处沿直边方向甩出直边长度约 7% 的尖刺（600 长的直边约 40）
        for ((length, radius) in listOf(600f to 15f, 300f to 40f, 150f to 80f)) {
            val pts = capsulePoints(length, radius)
            val deviation = maxDistanceToPolyline(renderClosedContour(pts, emptySet()), denseSegments(capsuleReference(length, radius)))
            assertTrue(
                "胶囊 ${length}×$radius：切点不标尖角时渲染也应贴合原曲线，最大偏差 $deviation",
                deviation <= 0.5f
            )
        }
    }

    @Test
    fun smoothPointBesideLongFoldedEdgeDoesNotGrowSpike() {
        // 拐角检测全部失效时的合并输出：台阶附近留 4 个平滑点，两条长直边已折叠成两端的远顶点
        val pts = listOf(
            Point2D(190f, 677f), Point2D(473f, 677f), Point2D(473f, 1056f), Point2D(428f, 1056f),
            Point2D(428f, 1393f), Point2D(175f, 1393f),
            Point2D(175f, 1020.7081f), Point2D(176.36182f, 1017f), Point2D(186.50171f, 1017f), Point2D(190f, 1015.42834f)
        )
        val sharp = setOf(0, 1, 2, 3, 4, 5)
        val polygon = listOf(
            Point2D(190f, 677f), Point2D(473f, 677f), Point2D(473f, 1056f), Point2D(428f, 1056f),
            Point2D(428f, 1393f), Point2D(175f, 1393f), Point2D(175f, 1017f), Point2D(190f, 1017f)
        )
        val deviation = maxDistanceToPolyline(renderClosedContour(pts, sharp), polygonSegments(polygon))
        assertTrue("渲染轮廓相对并集多边形的最大偏差 $deviation 应不超过一个采样步长", deviation <= 5f)
    }
}
