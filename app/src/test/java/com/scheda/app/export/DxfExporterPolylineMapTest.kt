package com.scheda.app.export

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DxfExporter 多段线纯 Kotlin 映射：
 * primitiveToMap 产出 type=polyline / points / isClosed / bulges(app 口径)；
 * hasFiniteGeometry 拒绝非有限顶点或 bulge；
 * applyAffine 走 PolylineMath.mapAffine（相似变换顶点映射、镜像 det<0 翻 bulge）；
 * dxfEntityCount 恒为 1。
 */
class DxfExporterPolylineMapTest {

    private fun samplePolyline(
        isClosed: Boolean = false,
        lineType: LineType = LineType.SOLID
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, -10f)),
        bulges = listOf(0.5f, 0f, -0.25f),
        isClosed = isClosed,
        color = Color(0xFF112233),
        strokeWidth = 2.5f,
        layerId = 3,
        lineStyle = LineStyle(lineType)
    )

    private fun assertPoint(expected: Point2D, actual: Point2D, tol: Float = 1e-3f) {
        assertEquals("x", expected.x, actual.x, tol)
        assertEquals("y", expected.y, actual.y, tol)
    }

    @Test
    fun `primitiveToMapEmitsPolylinePointsBulgesClosed`() {
        val closed = samplePolyline(isClosed = true, lineType = LineType.DASHED)
        val map = DxfExporter.primitiveToMap(closed)
        assertEquals("polyline", map["type"])
        assertEquals(
            listOf(listOf(0f, 0f), listOf(10f, 0f), listOf(10f, -10f)),
            map["points"]
        )
        assertEquals(true, map["isClosed"])
        assertEquals(listOf(0.5f, 0f, -0.25f), map["bulges"])
        assertEquals(3, map["layerId"])
        assertEquals(Color(0xFF112233).toArgb(), map["color"])
        assertEquals(2.5f, map["strokeWidth"] as Float, 1e-6f)
        assertEquals("DASHED", map["lineType"])

        // 开放路径同样显式输出 isClosed=false，points/bulges 原样（app 口径，Python 端取反写 42）
        val open = samplePolyline(isClosed = false)
        val openMap = DxfExporter.primitiveToMap(open)
        assertEquals(false, openMap["isClosed"])
        assertEquals(listOf(0.5f, 0f, -0.25f), openMap["bulges"])
        assertEquals("SOLID", openMap["lineType"])
    }

    @Test
    fun `hasFiniteGeometryRejectsNonFiniteVertexOrBulge`() {
        val ok = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(10f, 0f)),
            bulges = listOf(0.5f, 0f),
            color = Color.Black,
            strokeWidth = 2f
        )
        assertTrue(DxfExporter.hasFiniteGeometry(ok))

        val nanVertex = ok.copy(vertices = listOf(Point2D(0f, 0f), Point2D(Float.NaN, 0f)))
        assertFalse(DxfExporter.hasFiniteGeometry(nanVertex))
        val infVertex = ok.copy(vertices = listOf(Point2D(Float.POSITIVE_INFINITY, 0f), Point2D(10f, 0f)))
        assertFalse(DxfExporter.hasFiniteGeometry(infVertex))
        val nanBulge = ok.copy(bulges = listOf(Float.NaN, 0f))
        assertFalse(DxfExporter.hasFiniteGeometry(nanBulge))
        val infBulge = ok.copy(bulges = listOf(0f, Float.NEGATIVE_INFINITY))
        assertFalse(DxfExporter.hasFiniteGeometry(infBulge))
        // 空 bulges 等价全直段，合法
        assertTrue(DxfExporter.hasFiniteGeometry(ok.copy(bulges = emptyList())))
    }

    @Test
    fun `applyAffineTransformsVertices`() {
        val p = samplePolyline()
        // 旋转 90°（a=0,b=-1,c=1,d=0）+ 平移 (10,20)：x'=10-y, y'=x+20
        val m = DxfExporter.Affine(a = 0f, b = -1f, c = 1f, d = 0f, tx = 10f, ty = 20f)
        val out = DxfExporter.applyAffine(p, m) as DrawingPrimitive.PolylinePrimitive
        assertEquals(3, out.vertices.size)
        assertPoint(Point2D(10f, 20f), out.vertices[0])
        assertPoint(Point2D(10f, 30f), out.vertices[1])
        assertPoint(Point2D(20f, 30f), out.vertices[2])
        // 相似变换（det=1>0）bulge 不变
        assertEquals(0.5f, out.bulges[0], 1e-6f)
        assertEquals(0f, out.bulges[1], 1e-6f)
        assertEquals(-0.25f, out.bulges[2], 1e-6f)
        assertFalse(out.isClosed)
        // 样式保留
        assertEquals(2.5f, out.strokeWidth, 1e-6f)
        assertEquals(3, out.layerId)
        assertEquals(Color(0xFF112233), out.color)
    }

    @Test
    fun `applyAffineMirrorNegatesBulges`() {
        val p = samplePolyline()
        // 绕 y 轴镜像（x' = -x, y' = y，det = -1）
        val m = DxfExporter.Affine(a = -1f, b = 0f, c = 0f, d = 1f, tx = 0f, ty = 0f)
        val out = DxfExporter.applyAffine(p, m) as DrawingPrimitive.PolylinePrimitive
        assertEquals(3, out.vertices.size)
        assertPoint(Point2D(0f, 0f), out.vertices[0])
        assertPoint(Point2D(-10f, 0f), out.vertices[1])
        assertPoint(Point2D(-10f, -10f), out.vertices[2])
        // det<0：bulge 全部取反
        assertEquals(-0.5f, out.bulges[0], 1e-6f)
        assertEquals(0f, out.bulges[1], 1e-6f)
        assertEquals(0.25f, out.bulges[2], 1e-6f)
        assertEquals(2.5f, out.strokeWidth, 1e-6f)
        assertEquals(3, out.layerId)
    }

    @Test
    fun `dxfEntityCountIsOne`() {
        val solid = samplePolyline()
        assertEquals(1, solid.dxfEntityCount())
        assertEquals(1, solid.dxfHandleCount())
        // LIGHTNING 首版降级实线，仍记单个 LWPOLYLINE
        val lightning = samplePolyline(lineType = LineType.LIGHTNING)
        assertEquals(1, lightning.dxfEntityCount())
        assertEquals(1, lightning.dxfHandleCount())
    }
}
