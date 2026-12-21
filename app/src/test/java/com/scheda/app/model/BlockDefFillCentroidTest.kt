package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
