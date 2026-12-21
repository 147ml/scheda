package com.scheda.app.export

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * DXF HATCH → FillRegionPrimitive：
 * - SOLID 实心填充（2=SOLID 或 70=1）才导入，图案填充跳过
 * - polyline 边界（含 42 bulge）与 edge 边界（line / arc / ellipse）
 * - 多环奇偶规则、97 源对象数 + 330 handles 消费
 * - 颜色 420 > 62 ACI > 图层 62 > 默认 0xFF222222；图层统一 layerId=1
 * - 法向 ±Z 处理（-Z 翻转 X），倾斜法向跳过；INSERT 块内 HATCH 随块变换
 */
class DxfReaderHatchTest {

    private fun dxf(entities: String, tables: String = ""): String = buildString {
        append("0\nSECTION\n2\nTABLES\n")
        append(tables)
        append("0\nENDSEC\n")
        append("0\nSECTION\n2\nENTITIES\n")
        append(entities)
        append("0\nENDSEC\n0\nEOF\n")
    }

    private fun layerRecord(name: String, color62: Int, linetype: String = "Continuous", lineweight: Int = -3): String =
        "0\nLAYER\n2\n$name\n62\n$color62\n6\n$linetype\n370\n$lineweight\n"

    private fun hatch(
        layer: String = "0",
        color62: Int? = null,
        trueColor: Int? = null,
        pattern: String = "SOLID",
        solidFlag: Int = 1,
        normal: Triple<Double, Double, Double> = Triple(0.0, 0.0, 1.0),
        rings: List<String>
    ): String = buildString {
        append("0\nHATCH\n")
        append("8\n").append(layer).append('\n')
        if (color62 != null) append("62\n").append(color62).append('\n')
        if (trueColor != null) append("420\n").append(trueColor).append('\n')
        append("100\nAcDbEntity\n")
        append("100\nAcDbHatch\n")
        append("10\n0.0\n20\n0.0\n30\n0.0\n")
        append("210\n").append(normal.first)
        append("\n220\n").append(normal.second)
        append("\n230\n").append(normal.third).append('\n')
        append("2\n").append(pattern).append('\n')
        append("70\n").append(solidFlag).append("\n71\n0\n91\n").append(rings.size).append('\n')
        for (r in rings) append(r)
        append("75\n0\n76\n1\n98\n0\n")
    }

    private fun polylineRing(
        vertices: List<Pair<Double, Double>>,
        bulges: List<Double?>? = null,
        closed: Boolean = true,
        sourceHandles: List<String> = emptyList(),
        pathFlags: Int = 3
    ): String = buildString {
        append("92\n").append(pathFlags).append('\n')
        append("72\n").append(if (bulges != null) 1 else 0).append('\n')
        append("73\n").append(if (closed) 1 else 0).append('\n')
        append("93\n").append(vertices.size).append('\n')
        vertices.forEachIndexed { idx, (x, y) ->
            append("10\n").append(x).append("\n20\n").append(y).append('\n')
            val bulge = bulges?.getOrNull(idx)
            if (bulge != null) append("42\n").append(bulge).append('\n')
        }
        appendSourceObjects(sourceHandles)
    }

    private fun edgeRing(edges: List<String>, sourceHandles: List<String> = emptyList()): String = buildString {
        append("92\n1\n93\n").append(edges.size).append('\n')
        for (e in edges) append(e)
        appendSourceObjects(sourceHandles)
    }

    private fun StringBuilder.appendSourceObjects(sourceHandles: List<String>) {
        if (sourceHandles.isEmpty()) {
            append("97\n0\n")
        } else {
            append("97\n").append(sourceHandles.size).append('\n')
            for (h in sourceHandles) append("330\n").append(h).append('\n')
        }
    }

    private fun lineEdge(x1: Double, y1: Double, x2: Double, y2: Double): String =
        "72\n1\n10\n$x1\n20\n$y1\n11\n$x2\n21\n$y2\n"

    private fun arcEdge(cx: Double, cy: Double, r: Double, a1: Double, a2: Double, ccw: Int = 1): String =
        "72\n2\n10\n$cx\n20\n$cy\n40\n$r\n50\n$a1\n51\n$a2\n73\n$ccw\n"

    private fun ellipseEdge(
        cx: Double, cy: Double, mx: Double, my: Double, ratio: Double,
        a1: Double, a2: Double, ccw: Int = 1
    ): String =
        "72\n3\n10\n$cx\n20\n$cy\n11\n$mx\n21\n$my\n40\n$ratio\n50\n$a1\n51\n$a2\n73\n$ccw\n"

    private fun singleFill(prims: List<DrawingPrimitive>): DrawingPrimitive.FillRegionPrimitive {
        assertEquals("应只生成一个填充图元", 1, prims.size)
        assertTrue("图元应为 FillRegionPrimitive", prims[0] is DrawingPrimitive.FillRegionPrimitive)
        return prims[0] as DrawingPrimitive.FillRegionPrimitive
    }

    private fun assertPoint(expectedX: Float, expectedY: Float, actual: Point2D) {
        assertEquals(expectedX, actual.x, 1e-3f)
        assertEquals(expectedY, actual.y, 1e-3f)
    }

    @Test
    fun `polyline 单环转填充且 Y 翻转准确`() {
        val square = listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to 5.0, 0.0 to 5.0)
        val text = dxf(
            hatch(
                pattern = "SOLID",
                solidFlag = 0, // 2=SOLID 即使 70=0 也按实心处理
                rings = listOf(polylineRing(square))
            )
        )
        val p = singleFill(DxfReader.parse(text))
        assertEquals(1, p.contours.size)
        val ring = p.contours[0]
        assertEquals(4, ring.size)
        assertPoint(0f, 0f, ring[0])
        assertPoint(10f, 0f, ring[1])
        assertPoint(10f, -5f, ring[2])
        assertPoint(0f, -5f, ring[3])
        assertEquals(0f, p.strokeWidth, 0f)
        assertEquals(1, p.layerId)
        assertEquals(Color(0xFF222222), p.color)
    }

    @Test
    fun `多环按奇偶规则生成孔洞并消费 97 与 330 handles`() {
        val outer = listOf(0.0 to 0.0, 20.0 to 0.0, 20.0 to 20.0, 0.0 to 20.0)
        val hole = listOf(5.0 to 5.0, 15.0 to 5.0, 15.0 to 15.0, 5.0 to 15.0)
        val text = dxf(
            hatch(
                rings = listOf(
                    polylineRing(outer, sourceHandles = listOf("1F", "20")),
                    polylineRing(hole)
                )
            )
        )
        val p = singleFill(DxfReader.parse(text))
        assertEquals(2, p.contours.size)
        assertEquals(4, p.contours[0].size)
        assertEquals(4, p.contours[1].size)
        // 奇偶规则：外环内、孔洞外 → 填充；孔洞内 → 挖空
        assertTrue(p.containsPoint(2f, -2f))
        assertFalse(p.containsPoint(10f, -10f))
    }

    @Test
    fun `polyline 带 bulge 圆弧离散成更多点`() {
        val text = dxf(
            hatch(
                rings = listOf(
                    polylineRing(
                        listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to 10.0, 0.0 to 10.0),
                        bulges = listOf(1.0, 0.0, 0.0, 0.0)
                    )
                )
            )
        )
        val p = singleFill(DxfReader.parse(text))
        val ring = p.contours[0]
        assertTrue("bulge 圆弧应离散出更多点，实际 ${ring.size}", ring.size > 4)
        // bulge=1 是逆时针半圆：DXF 圆心 (5,0)，圆弧过 (5,-5) → app (5, 5)
        assertTrue("应在 app (5, 5) 附近有圆弧点", ring.any { abs(it.x - 5f) < 1e-2f && abs(it.y - 5f) < 1e-2f })
        val arcPts = ring.filter { it.y > 1e-2f }
        assertTrue(arcPts.isNotEmpty())
        for (pt in arcPts) {
            val d = hypot((pt.x - 5f).toDouble(), pt.y.toDouble())
            assertEquals("圆弧点到圆心距离应为 5", 5.0, d, 1e-2)
        }
    }

    @Test
    fun `polyline 部分顶点省略 42 时 bulge 不错位`() {
        // 4 个顶点里只有第 2 个顶点 (10,0) 后写了 42=1.0（半圆），其余顶点省略 42：
        // 旧实现只按遇到的 42 追加，会把 bulges[0]=1.0 错配到第 1 个顶点 (0,0)。
        val text = dxf(
            hatch(
                rings = listOf(
                    polylineRing(
                        listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to 10.0, 0.0 to 10.0),
                        bulges = listOf(null, 1.0, null, null)
                    )
                )
            )
        )
        val p = singleFill(DxfReader.parse(text))
        assertEquals(1, p.contours.size)
        val ring = p.contours[0]
        assertTrue("bulge 圆弧应离散出更多点，实际 ${ring.size}", ring.size > 4)
        // 圆弧从 DXF (10,0) 到 (10,10)，圆心 (10,5)、经过 (15,5) → app 圆心 (10,-5)、经过 (15,-5)
        assertTrue("圆弧应在 app (15,-5) 附近", ring.any { abs(it.x - 15f) < 1e-2f && abs(it.y + 5f) < 1e-2f })
        assertFalse("错位时圆弧中点会落到 app (5,5)", ring.any { abs(it.x - 5f) < 1e-2f && abs(it.y - 5f) < 1e-2f })
        // 圆弧上的点都应落在以 app (10,-5) 为圆心半径 5 的圆上；直线段端点不歪
        val arcPts = ring.filter { it.x >= 10f - 1e-2f }
        assertTrue("圆弧点应不止端点，实际 ${arcPts.size}", arcPts.size > 4)
        for (pt in arcPts) {
            val d = hypot((pt.x - 10f).toDouble(), (pt.y + 5f).toDouble())
            assertEquals("圆弧点到圆心距离应为 5", 5.0, d, 1e-2)
        }
        // 三个直线段端点应原样保留（直线段没有被 bulge 扭曲）
        val vertices = listOf(0f to 0f, 10f to 0f, 10f to -10f, 0f to -10f)
        for ((vx, vy) in vertices) {
            assertTrue("缺少顶点 ($vx,$vy)", ring.any { abs(it.x - vx) < 1e-3f && abs(it.y - vy) < 1e-3f })
        }
    }

    @Test
    fun `edge 边界多段直线乱序反向也能闭合`() {
        val edges = listOf(
            lineEdge(10.0, 0.0, 10.0, 10.0),
            lineEdge(0.0, 10.0, 10.0, 10.0),
            lineEdge(0.0, 0.0, 10.0, 0.0),
            lineEdge(0.0, 10.0, 0.0, 0.0)
        )
        val p = singleFill(DxfReader.parse(dxf(hatch(rings = listOf(edgeRing(edges))))))
        assertEquals(1, p.contours.size)
        val ring = p.contours[0]
        assertEquals(4, ring.size)
        val corners = listOf(0f to 0f, 10f to 0f, 10f to -10f, 0f to -10f)
        for ((ex, ey) in corners) {
            assertTrue("缺少角点 ($ex,$ey)", ring.any { abs(it.x - ex) < 1e-3f && abs(it.y - ey) < 1e-3f })
        }
        assertTrue(p.containsPoint(5f, -5f))
        assertFalse(p.containsPoint(15f, -5f))
    }

    @Test
    fun `edge 边界直线加圆弧组成半圆填充`() {
        val edges = listOf(
            lineEdge(0.0, 0.0, 10.0, 0.0),
            arcEdge(5.0, 0.0, 5.0, 0.0, 180.0, ccw = 1)
        )
        val p = singleFill(DxfReader.parse(dxf(hatch(rings = listOf(edgeRing(edges))))))
        val ring = p.contours[0]
        assertTrue("圆弧应离散成多个点，实际 ${ring.size}", ring.size > 10)
        // 圆弧过 DXF (5,5) → app (5,-5)
        assertTrue("应在 app (5,-5) 附近有圆弧点", ring.any { abs(it.x - 5f) < 1e-2f && abs(it.y + 5f) < 1e-2f })
        for (pt in ring) {
            assertTrue("x 越界: ${pt.x}", pt.x in -1e-2f..10.01f)
            assertTrue("y 越界: ${pt.y}", pt.y in -5.01f..0.01f)
        }
        assertTrue(p.containsPoint(5f, -2f))
        assertFalse(p.containsPoint(5f, 2f))
    }

    @Test
    fun `edge 边界椭圆弧生成填充`() {
        val edges = listOf(
            ellipseEdge(0.0, 0.0, 6.0, 8.0, 0.5, 0.0, 360.0, ccw = 1)
        )
        val p = singleFill(DxfReader.parse(dxf(hatch(rings = listOf(edgeRing(edges))))))
        val ring = p.contours[0]
        assertTrue("椭圆应离散成多个点，实际 ${ring.size}", ring.size > 16)
        // 参数 t=0° → 长轴端点 (6,8) DXF → app (6,-8)
        assertPoint(6f, -8f, ring[0])
        // 参数 t=90° → 短轴端点 (-4,3) DXF → app (-4,-3)
        assertPoint(-4f, -3f, ring[8])
        // 参数 t=180° → -长轴 (-6,-8) DXF → app (-6,8)
        assertPoint(-6f, 8f, ring[16])
        assertTrue(p.containsPoint(0f, 0f))
        assertFalse(p.containsPoint(11f, 0f))
    }

    @Test
    fun `HATCH 颜色优先级 420 大于 62 大于图层 大于默认`() {
        val table = layerRecord("0", 7) + layerRecord("RED", 1)
        val square = listOf(0.0 to 0.0, 4.0 to 0.0, 4.0 to 4.0, 0.0 to 4.0)
        val entities = buildString {
            // 420 true color 优先于 62
            append(hatch(color62 = 1, trueColor = 0x123456, rings = listOf(polylineRing(square))))
            // 62 ACI 1 = 红
            append(hatch(color62 = 1, rings = listOf(polylineRing(square))))
            // 62=256 BYLAYER → 图层 RED 的 62=1
            append(hatch(layer = "RED", color62 = 256, rings = listOf(polylineRing(square))))
            // 62=0 BYBLOCK → 回退图层 RED 的 62=1
            append(hatch(layer = "RED", color62 = 0, rings = listOf(polylineRing(square))))
            // 无 62/420，图层 0 的 62=7 → 默认 0xFF222222
            append(hatch(layer = "0", rings = listOf(polylineRing(square))))
            // 缺失图层 → 回退图层 0，仍按默认
            append(hatch(layer = "NOT_EXIST", rings = listOf(polylineRing(square))))
        }
        val prims = DxfReader.parse(dxf(entities, tables = table))
        assertEquals(6, prims.size)
        val fills = prims.map { it as DrawingPrimitive.FillRegionPrimitive }
        assertEquals(Color(0xFF123456), fills[0].color)
        assertEquals(Color(0xFFE53935), fills[1].color)
        assertEquals(Color(0xFFE53935), fills[2].color)
        assertEquals(Color(0xFFE53935), fills[3].color)
        assertEquals(Color(0xFF222222), fills[4].color)
        assertEquals(Color(0xFF222222), fills[5].color)
    }

    @Test
    fun `INSERT 块内 HATCH 随块偏移缩放旋转`() {
        val blockHatch = hatch(
            rings = listOf(
                polylineRing(listOf(5.0 to 5.0, 15.0 to 5.0, 15.0 to 15.0, 5.0 to 15.0))
            )
        )
        val blocks = buildString {
            append("0\nSECTION\n2\nBLOCKS\n")
            append("0\nBLOCK\n")
            append("8\n0\n2\nFILLBLK\n70\n0\n10\n5.0\n20\n5.0\n30\n0.0\n")
            append(blockHatch)
            append("0\nENDBLK\n8\n0\n")
            append("0\nENDSEC\n")
        }
        val entities = buildString {
            append("0\nINSERT\n8\n0\n2\nFILLBLK\n")
            append("10\n100.0\n20\n50.0\n30\n0.0\n")
            append("41\n2.0\n42\n2.0\n43\n1.0\n50\n90.0\n")
        }
        val text = buildString {
            append("0\nSECTION\n2\nTABLES\n0\nENDSEC\n")
            append(blocks)
            append("0\nSECTION\n2\nENTITIES\n")
            append(entities)
            append("0\nENDSEC\n0\nEOF\n")
        }
        val p = singleFill(DxfReader.parse(text))
        assertEquals(1, p.contours.size)
        val ring = p.contours[0]
        assertEquals(4, ring.size)
        // 块基点 DXF (5,5)：局部正方形相对基点 0..10；缩放 2、DXF 旋转 +90°（app 旋转 -90°）、
        // 插入点 DXF (100,50) → app (100,-50)。局部 app 点 (0,0),(10,0),(10,-10),(0,-10) 变换后：
        assertPoint(100f, -50f, ring[0])
        assertPoint(100f, -70f, ring[1])
        assertPoint(80f, -70f, ring[2])
        assertPoint(80f, -50f, ring[3])
        assertEquals(0f, p.strokeWidth, 0f)
        assertEquals(1, p.layerId)
    }

    @Test
    fun `法向 -Z 按 OCS 翻转 X 倾斜法向跳过`() {
        val square = listOf(0.0 to 0.0, 10.0 to 0.0, 10.0 to 5.0, 0.0 to 5.0)
        val entities = buildString {
            append(hatch(normal = Triple(0.0, 0.0, -1.0), rings = listOf(polylineRing(square))))
            // 倾斜法向：跳过
            append(hatch(normal = Triple(0.0, 0.70710678, 0.70710678), rings = listOf(polylineRing(square))))
        }
        val p = singleFill(DxfReader.parse(dxf(entities)))
        val ring = p.contours[0]
        assertEquals(4, ring.size)
        assertPoint(0f, 0f, ring[0])
        assertPoint(-10f, 0f, ring[1])
        assertPoint(-10f, -5f, ring[2])
        assertPoint(0f, -5f, ring[3])
    }

    @Test
    fun `非 SOLID 图案与退化环与 SPLINE 边跳过`() {
        val good = listOf(0.0 to 0.0, 8.0 to 0.0, 8.0 to 8.0, 0.0 to 8.0)
        val entities = buildString {
            // 有效：70=1 实心（pattern 名不是 SOLID）
            append(hatch(pattern = "USER", solidFlag = 1, rings = listOf(polylineRing(good))))
            // 非 SOLID 图案填充：跳过
            append(hatch(pattern = "ANSI31", solidFlag = 0, rings = listOf(polylineRing(good))))
            // 少于 3 点：退化跳过
            append(hatch(rings = listOf(polylineRing(listOf(0.0 to 0.0, 5.0 to 0.0)))))
            // 共线零面积：退化跳过
            append(hatch(rings = listOf(polylineRing(listOf(0.0 to 0.0, 5.0 to 0.0, 10.0 to 0.0)))))
            // SPLINE 边暂不支持：跳过
            append(hatch(rings = listOf(edgeRing(listOf("72\n4\n94\n3\n")))))
        }
        val p = singleFill(DxfReader.parse(dxf(entities)))
        assertEquals(1, p.contours.size)
        assertEquals(4, p.contours[0].size)
        assertTrue(p.containsPoint(4f, -4f))
    }
}
