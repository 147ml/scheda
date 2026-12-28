package com.scheda.app.export

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DXF 多段线导入：
 * - LWPOLYLINE 顺序扫描 10/20/42，42 bulge 符号取反（dxf_bulge = -app_bulge）、70&1 闭合、
 *   首尾重复末点规范化去重并置闭合；
 * - 顶层 POLYLINE + VERTEX…SEQEND（3D 标志 8/16/64 跳过但仍消费 VERTEX）；
 * - 宽度组码 40/41/43 忽略；SPLINE 仍 FreehandPath；HATCH 不受影响；
 * - INSERT：非等比 + 含弧拍平为直段多段线（保留类型/闭合/样式），线宽保持不被缩放乘。
 */
class DxfReaderPolylineTest {

    private fun dxf(body: String, blocks: String = ""): String = buildString {
        append("0\nSECTION\n2\nHEADER\n9\n${'$'}LTSCALE\n40\n1.0\n0\nENDSEC\n")
        append(
            "0\nSECTION\n2\nTABLES\n0\nLTYPE\n2\nDASHED\n49\n0.6\n49\n-0.3\n" +
                "0\nLAYER\n2\n0\n6\nContinuous\n370\n25\n0\nENDSEC\n"
        )
        if (blocks.isNotBlank()) {
            append("0\nSECTION\n2\nBLOCKS\n").append(blocks.trim()).append('\n')
            append("0\nENDSEC\n")
        }
        append("0\nSECTION\n2\nENTITIES\n").append(body.trim()).append('\n')
        append("0\nENDSEC\n0\nEOF\n")
    }

    private fun block(name: String, entities: String): String = """
        0
        BLOCK
        2
        $name
        10
        0
        20
        0
        $entities
        0
        ENDBLK
    """.trimIndent()

    private fun assertPoint(expected: Point2D, actual: Point2D, tol: Float = 1e-3f) {
        assertEquals("x", expected.x, actual.x, tol)
        assertEquals("y", expected.y, actual.y, tol)
    }

    private fun assertBulges(expected: List<Float>, actual: List<Float>, tol: Float = 1e-5f) {
        assertEquals("bulge count", expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("bulge[$i]", expected[i], actual[i], tol)
        }
    }

    // ─── LWPOLYLINE ───────────────────────────────────────

    @Test
    fun `lwpolylineStraightImportsAsPolyline`() {
        val text = dxf(
            """
            0
            LWPOLYLINE
            8
            0
            90
            3
            70
            0
            10
            0
            20
            0
            10
            10
            20
            0
            10
            10
            20
            10
            """.trimIndent()
        )
        val prims = DxfReader.parse(text)
        assertEquals(1, prims.size)
        val p = prims[0] as DrawingPrimitive.PolylinePrimitive
        assertEquals(3, p.vertices.size)
        assertPoint(Point2D(0f, 0f), p.vertices[0])
        assertPoint(Point2D(10f, 0f), p.vertices[1])
        assertPoint(Point2D(10f, -10f), p.vertices[2])
        assertFalse(p.isClosed)
        assertBulges(listOf(0f, 0f, 0f), p.bulges)
        // 样式仍走 styleOf：层 0 的 370=25 → 0.25mm，Continuous → SOLID
        assertEquals(LineType.SOLID, p.lineStyle.type)
        assertEquals(0.25f, p.strokeWidth, 1e-4f)
        assertEquals(1, p.layerId)
        assertEquals(1f, p.lineScaleFactor, 1e-6f)
        assertEquals(Color(0xFF222222), p.color)
    }

    @Test
    fun `lwpolylineBulgeSignNegated`() {
        // 开放路径：DXF 正/负 bulge（0.5、-0.25）→ app 取反（-0.5、0.25）；开放末位归 0
        val open = dxf(
            """
            0
            LWPOLYLINE
            8
            0
            70
            0
            10
            0
            20
            0
            42
            0.5
            10
            10
            20
            0
            42
            -0.25
            10
            10
            20
            10
            42
            0.75
            """.trimIndent()
        )
        val pOpen = DxfReader.parse(open).single() as DrawingPrimitive.PolylinePrimitive
        assertFalse(pOpen.isClosed)
        assertEquals(3, pOpen.vertices.size)
        assertBulges(listOf(-0.5f, 0.25f, 0f), pOpen.bulges)

        // 闭合路径：各段含闭合段（末顶点 42）都取反并保留
        val closed = dxf(
            """
            0
            LWPOLYLINE
            8
            0
            70
            1
            10
            0
            20
            0
            42
            0.5
            10
            10
            20
            0
            42
            -0.25
            10
            10
            20
            10
            42
            0.75
            """.trimIndent()
        )
        val pClosed = DxfReader.parse(closed).single() as DrawingPrimitive.PolylinePrimitive
        assertTrue(pClosed.isClosed)
        assertEquals(3, pClosed.vertices.size)
        assertBulges(listOf(-0.5f, 0.25f, -0.75f), pClosed.bulges)
    }

    @Test
    fun `lwpolylineClosedFlagAndTailBulge`() {
        // 70=1 闭合：末顶点 42=-0.5 描述「末点 → 首点」闭合段，取反为 +0.5
        val text = dxf(
            """
            0
            LWPOLYLINE
            8
            0
            70
            1
            10
            0
            20
            0
            10
            10
            20
            0
            10
            10
            20
            10
            10
            0
            20
            10
            42
            -0.5
            """.trimIndent()
        )
        val p = DxfReader.parse(text).single() as DrawingPrimitive.PolylinePrimitive
        assertTrue(p.isClosed)
        assertEquals(4, p.vertices.size)
        assertBulges(listOf(0f, 0f, 0f, 0.5f), p.bulges)
    }

    @Test
    fun `lwpolylineDuplicateEndNormalizedToClosed`() {
        fun entity(closedFlag: Int): String = dxf(
            """
            0
            LWPOLYLINE
            8
            0
            70
            $closedFlag
            10
            0
            20
            0
            10
            10
            20
            0
            10
            10
            20
            10
            10
            0
            20
            10
            42
            0.2
            10
            0
            20
            0
            42
            0.5
            """.trimIndent()
        )
        // 70=0 首尾重复末点 → 去末点 + 置 closed=true；前一点 0.2 成为闭合段 bulge（app -0.2）
        val pOpenFlag = DxfReader.parse(entity(0)).single() as DrawingPrimitive.PolylinePrimitive
        assertTrue("首尾重复应规范化为闭合", pOpenFlag.isClosed)
        assertEquals(4, pOpenFlag.vertices.size)
        assertBulges(listOf(0f, 0f, 0f, -0.2f), pOpenFlag.bulges)

        // 70=1 且首尾重复末点：同样去重，保持 closed=true，顶点 4 个
        val pClosedFlag = DxfReader.parse(entity(1)).single() as DrawingPrimitive.PolylinePrimitive
        assertTrue(pClosedFlag.isClosed)
        assertEquals(4, pClosedFlag.vertices.size)
        // 重复末点对应的 42=0.5（dxf）已被丢弃，前一点 42=0.2 → app -0.2
        assertBulges(listOf(0f, 0f, 0f, -0.2f), pClosedFlag.bulges)
    }

    @Test
    fun `lwpolylineOutOfOrderBulgeAttachment`() {
        // 10/20 不紧邻：42 出现在 20 前（顶点 0）与 20 后（顶点 1）都能挂到当前顶点
        val text = dxf(
            """
            0
            LWPOLYLINE
            8
            0
            70
            0
            10
            0
            42
            0.5
            20
            0
            10
            10
            20
            0
            42
            -0.25
            10
            10
            20
            10
            """.trimIndent()
        )
        val p = DxfReader.parse(text).single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(3, p.vertices.size)
        assertPoint(Point2D(0f, 0f), p.vertices[0])
        assertPoint(Point2D(10f, 0f), p.vertices[1])
        assertPoint(Point2D(10f, -10f), p.vertices[2])
        assertBulges(listOf(-0.5f, 0.25f, 0f), p.bulges)
    }

    // ─── POLYLINE + VERTEX…SEQEND ─────────────────────────

    @Test
    fun `polylineVertexBulgeRead`() {
        val text = dxf(
            """
            0
            POLYLINE
            8
            0
            70
            0
            0
            VERTEX
            10
            0
            20
            0
            42
            0.5
            0
            VERTEX
            10
            10
            20
            0
            42
            -0.25
            0
            VERTEX
            10
            10
            20
            10
            0
            SEQEND
            """.trimIndent()
        )
        val p = DxfReader.parse(text).single() as DrawingPrimitive.PolylinePrimitive
        assertFalse(p.isClosed)
        assertEquals(3, p.vertices.size)
        assertPoint(Point2D(0f, 0f), p.vertices[0])
        assertPoint(Point2D(10f, 0f), p.vertices[1])
        assertPoint(Point2D(10f, -10f), p.vertices[2])
        assertBulges(listOf(-0.5f, 0.25f, 0f), p.bulges)
    }

    @Test
    fun `polylineSeqendClosedFlag`() {
        // 70=1 闭合 + 末 VERTEX 42=-0.5（闭合段）；SEQEND 之后紧跟的 LINE 仍要正常解析
        val text = dxf(
            """
            0
            POLYLINE
            8
            0
            70
            1
            0
            VERTEX
            10
            0
            20
            0
            0
            VERTEX
            10
            10
            20
            0
            0
            VERTEX
            10
            10
            20
            10
            42
            -0.5
            0
            SEQEND
            0
            LINE
            8
            0
            10
            0
            20
            0
            11
            0
            21
            5
            """.trimIndent()
        )
        val prims = DxfReader.parse(text)
        assertEquals(2, prims.size)
        val p = prims[0] as DrawingPrimitive.PolylinePrimitive
        assertTrue(p.isClosed)
        assertEquals(3, p.vertices.size)
        assertBulges(listOf(0f, 0f, 0.5f), p.bulges)
        val line = prims[1] as DrawingPrimitive.LinePrimitive
        assertPoint(Point2D(0f, 0f), Point2D(line.startX, line.startY))
        assertPoint(Point2D(0f, -5f), Point2D(line.endX, line.endY))
    }

    @Test
    fun `polyline3DFlagsSkipped`() {
        // 70 含 8（3D polyline）/16（3D polygon mesh）/64（polyface mesh）→ 跳过，但 VERTEX 正常消费
        for (flags in listOf(8, 16, 64, 8 or 16 or 64, 9)) {
            val text = dxf(
                """
                0
                POLYLINE
                8
                0
                70
                $flags
                0
                VERTEX
                10
                0
                20
                0
                42
                0.5
                0
                VERTEX
                10
                10
                20
                0
                0
                VERTEX
                10
                10
                20
                10
                0
                SEQEND
                0
                LINE
                8
                0
                10
                1
                20
                2
                11
                3
                21
                4
                """.trimIndent()
            )
            val prims = DxfReader.parse(text)
            assertEquals("flags=$flags 只保留后续 LINE", 1, prims.size)
            val line = prims[0] as DrawingPrimitive.LinePrimitive
            assertPoint(Point2D(1f, -2f), Point2D(line.startX, line.startY))
            assertPoint(Point2D(3f, -4f), Point2D(line.endX, line.endY))
        }
    }

    // ─── 其它组码 / 实体回归 ───────────────────────────────

    @Test
    fun `lwpolylineWidthCodesIgnored`() {
        val text = dxf(
            """
            0
            LWPOLYLINE
            8
            0
            70
            0
            90
            3
            43
            0.5
            10
            0
            20
            0
            40
            1.0
            41
            2.0
            43
            0.25
            10
            10
            20
            0
            10
            10
            20
            10
            """.trimIndent()
        )
        val p = DxfReader.parse(text).single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(3, p.vertices.size)
        assertPoint(Point2D(0f, 0f), p.vertices[0])
        assertPoint(Point2D(10f, 0f), p.vertices[1])
        assertPoint(Point2D(10f, -10f), p.vertices[2])
        assertBulges(listOf(0f, 0f, 0f), p.bulges)
    }

    @Test
    fun `splineStillFreehandPath`() {
        val text = dxf(
            """
            0
            SPLINE
            8
            0
            70
            0
            11
            0
            21
            0
            11
            10
            21
            0
            11
            10
            21
            10
            """.trimIndent()
        )
        val prims = DxfReader.parse(text)
        assertEquals(1, prims.size)
        val p = prims[0] as DrawingPrimitive.FreehandPath
        assertEquals(3, p.points.size)
        assertPoint(Point2D(0f, 0f), p.points[0])
        assertPoint(Point2D(10f, 0f), p.points[1])
        assertPoint(Point2D(10f, -10f), p.points[2])
        assertFalse(p.isClosed)
        assertTrue(prims.none { it is DrawingPrimitive.PolylinePrimitive })
    }

    @Test
    fun `hatchUnaffected`() {
        val text = dxf(
            """
            0
            HATCH
            8
            0
            62
            1
            100
            AcDbEntity
            100
            AcDbHatch
            10
            0.0
            20
            0.0
            30
            0.0
            210
            0.0
            220
            0.0
            230
            1.0
            2
            SOLID
            70
            1
            71
            0
            91
            1
            92
            3
            72
            0
            73
            1
            93
            3
            10
            0.0
            20
            0.0
            10
            10.0
            20
            0.0
            10
            0.0
            20
            10.0
            97
            0
            75
            0
            76
            1
            98
            0
            """.trimIndent()
        )
        val prims = DxfReader.parse(text)
        assertEquals(1, prims.size)
        assertTrue("HATCH 仍为 FillRegionPrimitive", prims[0] is DrawingPrimitive.FillRegionPrimitive)
        val fill = prims[0] as DrawingPrimitive.FillRegionPrimitive
        assertEquals(1, fill.contours.size)
        assertEquals(3, fill.contours[0].size)
        assertPoint(Point2D(0f, 0f), fill.contours[0][0])
        assertPoint(Point2D(10f, 0f), fill.contours[0][1])
        assertPoint(Point2D(0f, -10f), fill.contours[0][2])
        assertEquals(Color(0xFFE53935), fill.color)
    }

    // ─── INSERT 变换 ──────────────────────────────────────

    @Test
    fun `insertNonUniformWithArcFlattensToPolyline`() {
        // 块内多段线：3 顶点，首段 DXF bulge=0.5（app -0.5 弧段）
        val blocks = block(
            "POLY_ARC",
            """
            0
            LWPOLYLINE
            8
            0
            70
            0
            370
            50
            10
            0
            20
            0
            42
            0.5
            10
            10
            20
            0
            10
            10
            20
            10
            """.trimIndent()
        )
        // 非等比 41=2、42=1 + 平移 (10,20) dxf → app 平移 (10,-20)
        val body = """
            0
            INSERT
            2
            POLY_ARC
            10
            10
            20
            20
            41
            2
            42
            1
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, blocks)).single() as DrawingPrimitive.PolylinePrimitive
        assertFalse(p.isClosed)
        assertTrue("含弧非等比应拍平成多个直线顶点", p.vertices.size > 3)
        assertTrue("拍平后 bulges 全 0", p.bulges.all { it == 0f })
        assertTrue("全部顶点有限", p.vertices.all { it.x.isFinite() && it.y.isFinite() })
        assertPoint(Point2D(10f, -20f), p.vertices.first(), 1e-2f)
        assertPoint(Point2D(30f, -30f), p.vertices.last(), 1e-2f)
        // 块缩放不改线宽
        assertEquals(0.5f, p.strokeWidth, 1e-4f)
    }

    @Test
    fun `insertPreservesStrokeWidth`() {
        // 等比缩放 2 + 平移 (100,20) dxf → app 平移 (100,-20)，含弧段 bulge 保留（det>0 不变号）
        val blocks = block(
            "POLY_UNIFORM",
            """
            0
            LWPOLYLINE
            8
            0
            70
            0
            370
            50
            10
            0
            20
            0
            42
            0.5
            10
            10
            20
            0
            10
            10
            20
            10
            """.trimIndent()
        )
        val body = """
            0
            INSERT
            2
            POLY_UNIFORM
            10
            100
            20
            20
            41
            2
            42
            2
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, blocks)).single() as DrawingPrimitive.PolylinePrimitive
        assertEquals("等比缩放不拍平顶点", 3, p.vertices.size)
        assertPoint(Point2D(100f, -20f), p.vertices[0], 1e-2f)
        assertPoint(Point2D(120f, -20f), p.vertices[1], 1e-2f)
        assertPoint(Point2D(120f, -40f), p.vertices[2], 1e-2f)
        assertBulges(listOf(-0.5f, 0f, 0f), p.bulges)
        // 块缩放只改几何，线宽保持原 0.5mm
        assertEquals(0.5f, p.strokeWidth, 1e-4f)
    }
}
