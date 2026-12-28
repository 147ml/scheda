package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * 块内容形心/包围盒对填充图元的识别：
 * 块内只有填充（或填充与线条混排）时，插入锚定、包围盒与 DXF 导出都以同一形心为准。
 */
class BlockDefFillCentroidTest {

    private fun fillSquare(x0: Float, y0: Float, x1: Float, y1: Float): DrawingPrimitive.FillRegionPrimitive =
        DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(
                listOf(
                    Point2D(x0, y0), Point2D(x1, y0), Point2D(x1, y1), Point2D(x0, y1)
                )
            ),
            color = Color.Black
        )

    @Test
    fun `纯填充块形心取填充包围盒中心`() {
        val fill = fillSquare(100f, 200f, 110f, 220f)
        val centroid = blockContentCentroid(listOf(fill))
        assertEquals(105f, centroid!!.x, 1e-3f)
        assertEquals(210f, centroid.y, 1e-3f)
    }

    @Test
    fun `填充与其它图元混排时按各图元中心平均`() {
        val circle = DrawingPrimitive.CirclePrimitive(
            centerX = 0f, centerY = 0f, endX = 10f, endY = 0f,
            rx = 10f, ry = 10f, color = Color.Black, strokeWidth = 1f
        )
        val fill = fillSquare(100f, 100f, 110f, 110f)
        val centroid = blockContentCentroid(listOf(circle, fill))
        assertEquals(52.5f, centroid!!.x, 1e-3f)
        assertEquals(52.5f, centroid.y, 1e-3f)
    }

    @Test
    fun `空轮廓填充不贡献形心`() {
        val empty = DrawingPrimitive.FillRegionPrimitive(contours = emptyList(), color = Color.Black)
        assertNull(blockContentCentroid(listOf(empty)))
    }

    @Test
    fun `只含圆弧的块形心取圆弧包围盒中心非null`() {
        // 圆心 (100,100)、半径 20、θ∈[0,π/2]：从 (120,100) 扫到 (100,120)，AABB 中心 = (110,110)
        val arc = DrawingPrimitive.ArcPrimitive(
            centerX = 100f, centerY = 100f, rx = 20f, ry = 20f,
            rotation = 0f, startAngle = 0f, sweepAngle = PI.toFloat() / 2f,
            color = Color.Black, strokeWidth = 1f
        )
        val centroid = blockContentCentroid(listOf(arc))
        assertNotNull(centroid)
        assertEquals(110f, centroid!!.x, 1e-2f)
        assertEquals(110f, centroid.y, 1e-2f)
    }

    @Test
    fun `纯多段线块形心非null_含弧段取computeBounds极值而非顶点AABB`() {
        // 纯直线开放多段线 (10,20)→(30,40)：形心 = 包围盒中心 (20,30)
        val straight = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(10f, 20f), Point2D(30f, 40f)),
            color = Color.Black, strokeWidth = 2f
        )
        val straightCentroid = blockContentCentroid(listOf(straight))
        assertNotNull(straightCentroid)
        val sc = straightCentroid!!
        assertEquals(20f, sc.x, 1e-2f)
        assertEquals(30f, sc.y, 1e-2f)

        // (0,0)→(100,0)、bulge=+1（上半圆，圆心 (50,0)、r=50）：
        // 顶点 AABB x∈[0,100]、y∈[0,0]，仅顶点算中心 = (50,0)；
        // computeBounds 含弧极值 y=-50（再按 strokeWidth=2 对称 pad → y∈[-52,2]），中心 = (50,-25)。
        val arcPolyline = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(100f, 0f)),
            bulges = listOf(1f, 0f),
            isClosed = false,
            color = Color.Black, strokeWidth = 2f
        )
        val arcCentroid = blockContentCentroid(listOf(arcPolyline))
        assertNotNull(arcCentroid)
        val ac = arcCentroid!!
        assertEquals(50f, ac.x, 1e-2f)
        assertEquals(-25f, ac.y, 1e-2f)
        // 与仅顶点 AABB 中心 (50,0) 明确不同，证明形心走了含弧极值的 computeBounds
        assertTrue("含弧段形心 y 应偏离顶点 AABB 中心", ac.y < -10f)
    }
}
