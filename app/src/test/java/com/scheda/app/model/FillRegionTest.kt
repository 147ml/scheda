package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 填充区域图元的几何回归：奇偶规则点测试（含孔洞）、包围盒、平移/镜像/变换。
 * 区域布尔运算本身走 android.graphics.Path，只能在设备上验证，这里只钉纯数学部分。
 */
class FillRegionTest {

    private fun ring(vararg pts: Pair<Float, Float>) = pts.map { Point2D(it.first, it.second) }

    private val square = ring(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)
    private val hole = ring(30f to 30f, 70f to 30f, 70f to 70f, 30f to 70f)

    private fun fill(vararg rings: List<Point2D>) = DrawingPrimitive.FillRegionPrimitive(
        contours = rings.toList(), color = Color.Red, layerId = 1
    )

    @Test
    fun pointInsideOuterRing() {
        val f = fill(square)
        assertTrue(f.containsPoint(10f, 10f))
        assertTrue(f.containsPoint(50f, 50f))
        assertFalse(f.containsPoint(-1f, 50f))
        assertFalse(f.containsPoint(101f, 50f))
    }

    @Test
    fun holeIsExcluded() {
        val f = fill(square, hole)
        assertTrue(f.containsPoint(10f, 40f))
        assertFalse("孔洞内部不属于填充区域", f.containsPoint(50f, 50f))
        assertTrue(f.containsPoint(20f, 50f))
    }

    @Test
    fun boundsCoverOuterRingOnly() {
        val b = fill(square, hole).computeBounds(null)!!
        assertEquals(0f, b[0], 0.01f)
        assertEquals(0f, b[1], 0.01f)
        assertEquals(100f, b[2], 0.01f)
        assertEquals(100f, b[3], 0.01f)
    }

    @Test
    fun distanceZeroInsideAndPositiveOutside() {
        val f = fill(square)
        assertEquals(0f, f.distanceTo(Point2D(50f, 50f)), 0.001f)
        assertEquals(10f, f.distanceTo(Point2D(-10f, 50f)), 0.01f)
    }

    @Test
    fun shiftMovesContours() {
        val s = fill(square).shiftPrimitive(5f, -5f) as DrawingPrimitive.FillRegionPrimitive
        assertEquals(5f, s.contours[0][0].x, 0.001f)
        assertEquals(-5f, s.contours[0][0].y, 0.001f)
    }

    @Test
    fun mirrorFlipsAroundAxis() {
        val m = fill(square).mirrorPrimitive(0f, 0f, false) as DrawingPrimitive.FillRegionPrimitive
        assertEquals(0f, m.contours[0][0].x, 0.001f)
        assertEquals(-100f, m.contours[0][2].x, 0.001f)
    }

    @Test
    fun applyTransformOffsetsContours() {
        val pe = PendingEdit(
            bounds = Bounds(0f, 0f, 100f, 100f),
            offsetX = 10f, offsetY = 20f, scaleX = 1f, scaleY = 1f, rotation = 0f
        )
        val t = fill(square).applyTransform(pe) as DrawingPrimitive.FillRegionPrimitive
        assertEquals(10f, t.contours[0][0].x, 0.01f)
        assertEquals(20f, t.contours[0][0].y, 0.01f)
    }

    @Test
    fun deepCopyIsIndependent() {
        val f = fill(square)
        val c = f.deepCopy()
        assertTrue(c is DrawingPrimitive.FillRegionPrimitive)
        assertEquals((f as DrawingPrimitive.FillRegionPrimitive).contours[0].size,
            (c as DrawingPrimitive.FillRegionPrimitive).contours[0].size)
    }
}
