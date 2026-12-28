package com.scheda.app.export

import com.scheda.app.model.ArcMath
import com.scheda.app.model.ArcSpec
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

/**
 * DXF 圆弧导入：ARC → ArcPrimitive（满圆折算 CirclePrimitive）、
 * ELLIPSE 41/42 部分弧 → ArcPrimitive（无 41/42 或整圈保持整椭圆 CirclePrimitive）、
 * INSERT 内圆弧的精确变换 / 非等比+旋转椭圆弧回退 FreehandPath / 线宽保持。
 */
class DxfReaderArcTest {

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

    private fun block(name: String, entities: String, baseX: String = "0", baseY: String = "0"): String = """
        0
        BLOCK
        2
        $name
        10
        $baseX
        20
        $baseY
        $entities
        0
        ENDBLK
    """.trimIndent()

    private fun assertPoint(expected: Point2D, actual: Point2D, tol: Float = 1e-2f) {
        assertEquals("x", expected.x, actual.x, tol)
        assertEquals("y", expected.y, actual.y, tol)
    }

    // ─── ARC ──────────────────────────────────────────────

    @Test
    fun `ARC 解析为 ArcPrimitive 圆心 y 翻转 半径 起止角 负 sweep 与样式`() {
        val text = dxf(
            """
            0
            ARC
            8
            0
            10
            100
            20
            50
            40
            30
            50
            0
            51
            90
            6
            DASHED
            370
            50
            """.trimIndent()
        )
        val prims = DxfReader.parse(text)
        assertEquals(1, prims.size)
        val p = prims[0] as DrawingPrimitive.ArcPrimitive
        assertEquals(100f, p.centerX, 1e-3f)
        assertEquals(-50f, p.centerY, 1e-3f)
        assertEquals(30f, p.radiusX, 1e-3f)
        assertEquals(30f, p.radiusY, 1e-3f)
        assertEquals(0f, p.rotation, 1e-5f)
        assertEquals(0f, p.startAngle, 1e-4f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-4f)
        // 样式继承：DASHED + 370=50 → 0.5mm
        assertEquals(LineType.DASHED, p.lineStyle.type)
        assertEquals(0.5f, p.strokeWidth, 1e-4f)
        // 几何端点：DXF 0°→90° 对应 app (130,-50)→(100,-80)
        val spec = p.toArcSpec()
        assertPoint(Point2D(130f, -50f), ArcMath.startPoint(spec))
        assertPoint(Point2D(100f, -80f), ArcMath.endPoint(spec))
    }

    @Test
    fun `ARC 跨 0 度与逆时针大弧换算`() {
        // 300° → 60°：CCW 扫 120°，app start=60°, sweep=-120°
        val crossZero = dxf(
            """
            0
            ARC
            10
            10
            20
            20
            40
            10
            50
            300
            51
            60
            """.trimIndent()
        )
        val p1 = DxfReader.parse(crossZero).single() as DrawingPrimitive.ArcPrimitive
        assertEquals(10f, p1.centerX, 1e-3f)
        assertEquals(-20f, p1.centerY, 1e-3f)
        assertEquals((PI / 3).toFloat(), p1.startAngle, 1e-4f)
        assertEquals((-2 * PI / 3).toFloat(), p1.sweepAngle, 1e-4f)
        val s1 = p1.toArcSpec()
        // DXF 300° 点 = (10+5, 20-5√3) → app (15, -20+5√3)
        assertPoint(Point2D(15f, -20f + 5f * kotlin.math.sqrt(3f)), ArcMath.startPoint(s1))
        // DXF 60° 点 = (10+5, 20+5√3) → app (15, -20-5√3)
        assertPoint(Point2D(15f, -20f - 5f * kotlin.math.sqrt(3f)), ArcMath.endPoint(s1))

        // 90° → 30°：CCW 扫 300°，app start=270°, sweep=-300°
        val majorArc = dxf(
            """
            0
            ARC
            10
            0
            20
            0
            40
            10
            50
            90
            51
            30
            """.trimIndent()
        )
        val p2 = DxfReader.parse(majorArc).single() as DrawingPrimitive.ArcPrimitive
        assertEquals((3 * PI / 2).toFloat(), p2.startAngle, 1e-4f)
        assertEquals((-5 * PI / 3).toFloat(), p2.sweepAngle, 1e-4f)
        val s2 = p2.toArcSpec()
        assertPoint(Point2D(0f, -10f), ArcMath.startPoint(s2))
        assertPoint(Point2D(10f * kotlin.math.sqrt(3f) / 2f, -5f), ArcMath.endPoint(s2))
    }

    @Test
    fun `ARC 0 到 360 与缺失角度折算 CirclePrimitive`() {
        val full = dxf(
            """
            0
            ARC
            10
            5
            20
            7
            40
            30
            50
            0
            51
            360
            """.trimIndent()
        )
        val p = DxfReader.parse(full).single() as DrawingPrimitive.CirclePrimitive
        assertEquals(5f, p.centerX, 1e-3f)
        assertEquals(-7f, p.centerY, 1e-3f)
        assertEquals(30f, p.radiusX, 1e-3f)
        assertEquals(30f, p.radiusY, 1e-3f)
        assertEquals(35f, p.endX, 1e-3f)
        assertEquals(-7f, p.endY, 1e-3f)
        assertEquals(0f, p.rotation, 1e-5f)

        // 缺失 50/51：沿用旧 while(sweep<=0) 语义 → 满圆
        val missingAngles = dxf(
            """
            0
            ARC
            10
            1
            20
            2
            40
            10
            """.trimIndent()
        )
        val pm = DxfReader.parse(missingAngles).single() as DrawingPrimitive.CirclePrimitive
        assertEquals(1f, pm.centerX, 1e-3f)
        assertEquals(-2f, pm.centerY, 1e-3f)
        assertEquals(10f, pm.radiusX, 1e-3f)

        // 50=51：CCW 扫满 2π → 满圆
        val sameAngles = dxf(
            """
            0
            ARC
            10
            0
            20
            0
            40
            10
            50
            45
            51
            45
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(sameAngles).single() is DrawingPrimitive.CirclePrimitive)
    }

    @Test
    fun `ARC 退化半径或垃圾字段不崩 跳过`() {
        val zeroR = dxf(
            """
            0
            ARC
            10
            0
            20
            0
            40
            0
            50
            0
            51
            90
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(zeroR).isEmpty())

        val negativeR = dxf(
            """
            0
            ARC
            10
            0
            20
            0
            40
            -5
            50
            0
            51
            90
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(negativeR).isEmpty())

        val garbage = dxf(
            """
            0
            ARC
            10
            abc
            20
            def
            40
            xyz
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(garbage).isEmpty())

        // 极短弧（< ARC_MIN_SWEEP）：跳过而非崩
        val tiny = dxf(
            """
            0
            ARC
            10
            0
            20
            0
            40
            10
            50
            0
            51
            0.0001
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(tiny).isEmpty())
    }

    // ─── ELLIPSE ──────────────────────────────────────────

    @Test
    fun `ELLIPSE 无 41 42 或整圈仍为 CirclePrimitive 整椭圆`() {
        val noParams = dxf(
            """
            0
            ELLIPSE
            10
            100
            20
            50
            11
            30
            21
            40
            40
            0.5
            """.trimIndent()
        )
        val p = DxfReader.parse(noParams).single() as DrawingPrimitive.CirclePrimitive
        assertEquals(100f, p.centerX, 1e-3f)
        assertEquals(-50f, p.centerY, 1e-3f)
        assertEquals(50f, p.radiusX, 1e-3f)
        assertEquals(25f, p.radiusY, 1e-3f)
        val expectedRot = -atan2(40f, 30f)
        assertEquals(expectedRot, p.rotation, 1e-4f)
        // endX/endY 沿用既有整椭圆构造公式：cx + rx·cos(rot) - ry·sin(rot), cy + rx·sin(rot) + ry·cos(rot)
        // rot=-atan2(40,30) → cos=0.6, sin=-0.8 → endX=100+30+20=150, endY=-50-40+15=-75
        assertEquals(150f, p.endX, 5e-2f)
        assertEquals(-75f, p.endY, 5e-2f)

        val fullParams = dxf(
            """
            0
            ELLIPSE
            10
            100
            20
            50
            11
            30
            21
            40
            40
            0.5
            41
            0
            42
            ${2 * PI}
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(fullParams).single() is DrawingPrimitive.CirclePrimitive)

        val sameParams = dxf(
            """
            0
            ELLIPSE
            10
            0
            20
            0
            11
            20
            21
            0
            40
            0.5
            41
            1.0
            42
            1.0
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(sameParams).single() is DrawingPrimitive.CirclePrimitive)
    }

    @Test
    fun `ELLIPSE 41 42 部分弧解析为 ArcPrimitive 旋转 半径 参数与端点`() {
        val text = dxf(
            """
            0
            ELLIPSE
            10
            100
            20
            40
            11
            30
            21
            40
            40
            0.5
            41
            0
            42
            ${PI / 2}
            """.trimIndent()
        )
        val p = DxfReader.parse(text).single() as DrawingPrimitive.ArcPrimitive
        assertEquals(100f, p.centerX, 1e-3f)
        assertEquals(-40f, p.centerY, 1e-3f)
        assertEquals(50f, p.radiusX, 1e-3f)
        assertEquals(25f, p.radiusY, 1e-3f)
        assertEquals(-atan2(40f, 30f), p.rotation, 1e-4f)
        assertEquals(0f, p.startAngle, 1e-4f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-4f)
        val spec = p.toArcSpec()
        // DXF t=0 点 = center+major = (130, 80) → app (130, -80)
        assertPoint(Point2D(130f, -80f), ArcMath.startPoint(spec))
        // DXF t=90° 点 = center+minor = (80, 55) → app (80, -55)
        assertPoint(Point2D(80f, -55f), ArcMath.endPoint(spec))
        // 弧中点 θ=-45°：局部 (35.355, -17.678) 旋转 rot 后约 (7.071, -38.891) → (107.071, -78.891)
        assertPoint(Point2D(107.071f, -78.891f), ArcMath.midPoint(spec), 2e-2f)
    }

    @Test
    fun `ELLIPSE 41 42 起止参数非零时换算正确`() {
        // startParam=π/2, endParam=π → CCW 扫 π/2，app start=-π/2→3π/2, sweep=-π/2
        val text = dxf(
            """
            0
            ELLIPSE
            10
            0
            20
            0
            11
            20
            21
            0
            40
            0.5
            41
            ${PI / 2}
            42
            ${PI}
            """.trimIndent()
        )
        val p = DxfReader.parse(text).single() as DrawingPrimitive.ArcPrimitive
        assertEquals(20f, p.radiusX, 1e-3f)
        assertEquals(10f, p.radiusY, 1e-3f)
        assertEquals(0f, p.rotation, 1e-4f)
        assertEquals((3 * PI / 2).toFloat(), p.startAngle, 1e-4f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-4f)
        val spec = p.toArcSpec()
        // DXF t=π/2 → app θ=-π/2 → (0, -10)；DXF t=π → app θ=-π → (-20, 0)
        assertPoint(Point2D(0f, -10f), ArcMath.startPoint(spec))
        assertPoint(Point2D(-20f, 0f), ArcMath.endPoint(spec))
    }

    @Test
    fun `ELLIPSE 退化 ratio 或缺失字段不崩`() {
        fun ellipse(ratioLine: String, majorLine: String = "11\n            20\n            21\n            0"): String = dxf(
            """
            0
            ELLIPSE
            10
            0
            20
            0
            $majorLine
            $ratioLine
            """.trimIndent()
        )
        // ratio=0 / 负 ratio / 非有限（1e999→Infinity）→ 跳过
        assertTrue(DxfReader.parse(ellipse("40\n            0")).isEmpty())
        assertTrue(DxfReader.parse(ellipse("40\n            -0.5")).isEmpty())
        assertTrue(DxfReader.parse(ellipse("40\n            1e999")).isEmpty())
        // 缺失 ratio → 沿用旧默认 1.0 → 整圆（CirclePrimitive，rx=ry）
        val missingRatio = DxfReader.parse(ellipse("")).single() as DrawingPrimitive.CirclePrimitive
        assertEquals(20f, missingRatio.radiusX, 1e-3f)
        assertEquals(20f, missingRatio.radiusY, 1e-3f)
        // major=0 → 跳过
        assertTrue(DxfReader.parse(ellipse("40\n            0.5", majorLine = "11\n            0\n            21\n            0")).isEmpty())
        // 垃圾字段不崩
        val garbage = dxf(
            """
            0
            ELLIPSE
            10
            abc
            11
            xyz
            40
            nope
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(garbage).isEmpty())
        // 仅 41 缺 42 → 按缺省整圈处理（旧整椭圆回归）
        val onlyStart = dxf(
            """
            0
            ELLIPSE
            10
            0
            20
            0
            11
            20
            21
            0
            40
            0.5
            41
            1.0
            """.trimIndent()
        )
        assertTrue(DxfReader.parse(onlyStart).single() is DrawingPrimitive.CirclePrimitive)
    }

    // ─── 导出公式 ↔ 导入 往返锁定 ─────────────────────────

    @Test
    fun `toDxfArc 与 ARC 导入往返几何一致`() {
        val cases = listOf(
            ArcSpec(100f, 50f, 30f, 30f, 0f, 0.4f, 1.1f),
            ArcSpec(100f, 50f, 30f, 30f, 0f, 5.5f, -1.1f),
            ArcSpec(-20f, -70f, 15f, 15f, 0f, 0f, -(3 * PI / 2).toFloat())
        )
        for (orig in cases) {
            val dxfArc = ArcMath.toDxfArc(orig)
            assertTrue(dxfArc != null)
            dxfArc!!
            val text = dxf(
                """
                0
                ARC
                10
                ${dxfArc.centerX}
                20
                ${dxfArc.centerY}
                40
                ${dxfArc.radius}
                50
                ${dxfArc.startAngleDeg}
                51
                ${dxfArc.endAngleDeg}
                """.trimIndent()
            )
            val parsed = DxfReader.parse(text).single() as DrawingPrimitive.ArcPrimitive
            val parsedSpec = parsed.toArcSpec()
            // DXF ARC 恒逆时针：sweep>0 时导出把起止角对调（导入起点=原终点、终点=原起点）；
            // sweep<0 时替换后 DXF 方向与原弧一致，导入起止点与原弧相同。
            if (orig.sweepAngle > 0f) {
                assertPoint(ArcMath.endPoint(orig), ArcMath.startPoint(parsedSpec), 5e-2f)
                assertPoint(ArcMath.startPoint(orig), ArcMath.endPoint(parsedSpec), 5e-2f)
            } else {
                assertPoint(ArcMath.startPoint(orig), ArcMath.startPoint(parsedSpec), 5e-2f)
                assertPoint(ArcMath.endPoint(orig), ArcMath.endPoint(parsedSpec), 5e-2f)
            }
            assertEquals(abs(orig.sweepAngle), abs(parsed.sweepAngle), 5e-3f)
            for (u in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val pt = ArcMath.pointAt(orig, u)
                assertEquals(0f, ArcMath.distanceTo(parsedSpec, pt), 0.05f)
            }
        }
    }

    @Test
    fun `toDxfEllipse 与 ELLIPSE 导入往返几何一致 含 rx大于ry rx小于ry 旋转 负 sweep`() {
        val cases = listOf(
            ArcSpec(10f, 20f, 40f, 20f, 0.3f, 0.4f, 1.3f),
            ArcSpec(10f, 20f, 20f, 40f, 0.3f, 0.5f, 1.2f),
            ArcSpec(-30f, 45f, 25f, 18f, -0.7f, 4.5f, -2.1f)
        )
        for (orig in cases) {
            val ell = ArcMath.toDxfEllipse(orig)
            assertTrue(ell != null)
            ell!!
            val text = dxf(
                """
                0
                ELLIPSE
                10
                ${ell.centerX}
                20
                ${ell.centerY}
                11
                ${ell.majorX}
                21
                ${ell.majorY}
                40
                ${ell.ratio}
                41
                ${ell.startParam}
                42
                ${ell.endParam}
                """.trimIndent()
            )
            val parsed = DxfReader.parse(text).single() as DrawingPrimitive.ArcPrimitive
            val parsedSpec = parsed.toArcSpec()
            // ELLIPSE 参数 t=φ0-θ 反号：sweep>0 时导出对调起止参数（导入起点=原终点）；
            // sweep<0 时导入起止点与原弧相同。
            if (orig.sweepAngle > 0f) {
                assertPoint(ArcMath.endPoint(orig), ArcMath.startPoint(parsedSpec), 5e-2f)
                assertPoint(ArcMath.startPoint(orig), ArcMath.endPoint(parsedSpec), 5e-2f)
            } else {
                assertPoint(ArcMath.startPoint(orig), ArcMath.startPoint(parsedSpec), 5e-2f)
                assertPoint(ArcMath.endPoint(orig), ArcMath.endPoint(parsedSpec), 5e-2f)
            }
            assertEquals(abs(orig.sweepAngle), abs(parsed.sweepAngle), 5e-3f)
            for (u in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val pt = ArcMath.pointAt(orig, u)
                assertEquals(0f, ArcMath.distanceTo(parsedSpec, pt), 0.1f)
            }
        }
    }

    // ─── INSERT ───────────────────────────────────────────

    @Test
    fun `INSERT 内 ARC 等比缩放旋转平移为精确 Arc 且线宽保持`() {
        // 块内 ARC：DXF 圆心 (10,0)、r=5、0°→90° → app 圆心 (10,0)、start=0、sweep=-π/2
        val blocks = block(
            "B1",
            """
            0
            ARC
            8
            0
            10
            10
            20
            0
            40
            5
            50
            0
            51
            90
            6
            DASHED
            370
            50
            """.trimIndent()
        )
        // INSERT：平移 (100,20)→app(100,-20)、缩放 2、DXF 旋转 90°→app -π/2
        val body = """
            0
            INSERT
            2
            B1
            10
            100
            20
            20
            41
            2
            42
            2
            50
            90
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, blocks)).single() as DrawingPrimitive.ArcPrimitive
        // 圆心 (10,0) → 缩放 (20,0) → 旋转 -90° (0,-20) → 平移 (100,-40)
        assertEquals(100f, p.centerX, 1e-2f)
        assertEquals(-40f, p.centerY, 1e-2f)
        assertEquals(10f, p.radiusX, 1e-2f)
        assertEquals(10f, p.radiusY, 1e-2f)
        assertEquals(0f, p.rotation, 1e-3f)
        assertEquals((3 * PI / 2).toFloat(), p.startAngle, 1e-3f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-3f)
        val spec = p.toArcSpec()
        assertPoint(Point2D(100f, -50f), ArcMath.startPoint(spec), 1e-2f)
        assertPoint(Point2D(90f, -40f), ArcMath.endPoint(spec), 1e-2f)
        // 块缩放不改线宽/线型
        assertEquals(0.5f, p.strokeWidth, 1e-4f)
        assertEquals(LineType.DASHED, p.lineStyle.type)
    }

    @Test
    fun `INSERT 内 ARC 非等比缩放仍为精确椭圆弧 Arc`() {
        val blocks = block(
            "B1",
            """
            0
            ARC
            10
            10
            20
            0
            40
            5
            50
            0
            51
            90
            """.trimIndent()
        )
        val body = """
            0
            INSERT
            2
            B1
            10
            100
            20
            0
            41
            2
            42
            1
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, blocks)).single() as DrawingPrimitive.ArcPrimitive
        assertEquals(120f, p.centerX, 1e-2f)
        assertEquals(0f, p.centerY, 1e-2f)
        assertEquals(10f, p.radiusX, 1e-2f)
        assertEquals(5f, p.radiusY, 1e-2f)
        assertEquals(0f, p.rotation, 1e-4f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-4f)
        val spec = p.toArcSpec()
        assertPoint(Point2D(130f, 0f), ArcMath.startPoint(spec), 1e-2f)
        assertPoint(Point2D(120f, -5f), ArcMath.endPoint(spec), 1e-2f)
    }

    @Test
    fun `INSERT 内已旋转椭圆弧等比缩放旋转仍为精确 Arc`() {
        val blocks = block(
            "B2",
            """
            0
            ELLIPSE
            10
            10
            20
            0
            11
            30
            21
            40
            40
            0.5
            41
            0
            42
            ${PI / 2}
            370
            50
            """.trimIndent()
        )
        val body = """
            0
            INSERT
            2
            B2
            10
            100
            20
            0
            41
            2
            42
            2
            50
            90
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, blocks)).single() as DrawingPrimitive.ArcPrimitive
        // 块内 arc：圆心 (10,0), rotation=-atan2(40,30)=-0.9272952, rx=50, ry=25, start=0, sweep=-π/2
        // 等比 2 + 旋转 -π/2 + 平移 (100,0)
        assertEquals(100f, p.centerX, 1e-2f)
        assertEquals(-20f, p.centerY, 1e-2f)
        assertEquals(100f, p.radiusX, 1e-2f)
        assertEquals(50f, p.radiusY, 1e-2f)
        assertEquals(-atan2(40f, 30f) - (PI / 2).toFloat(), p.rotation, 1e-3f)
        assertEquals(0f, p.startAngle, 1e-3f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-3f)
        assertEquals(0.5f, p.strokeWidth, 1e-4f)
    }

    @Test
    fun `INSERT 内轴对齐椭圆弧非等比缩放仍为精确 Arc`() {
        val blocks = block(
            "B3",
            """
            0
            ELLIPSE
            10
            10
            20
            0
            11
            20
            21
            0
            40
            0.5
            41
            0
            42
            ${PI / 2}
            """.trimIndent()
        )
        val body = """
            0
            INSERT
            2
            B3
            10
            100
            20
            0
            41
            2
            42
            1
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, blocks)).single() as DrawingPrimitive.ArcPrimitive
        // 块内 arc：圆心 (10,0), rx=20, ry=10, rotation=0, start=0, sweep=-π/2
        // 非等比 sx=2,sy=1 → 圆心 (120,0), rx=40, ry=10, rotation=0（轴对齐保持精确）
        assertEquals(120f, p.centerX, 1e-2f)
        assertEquals(0f, p.centerY, 1e-2f)
        assertEquals(40f, p.radiusX, 1e-2f)
        assertEquals(10f, p.radiusY, 1e-2f)
        assertEquals(0f, p.rotation, 1e-4f)
        assertEquals(0f, p.startAngle, 1e-4f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-4f)
        val spec = p.toArcSpec()
        assertPoint(Point2D(160f, 0f), ArcMath.startPoint(spec), 1e-2f)
        assertPoint(Point2D(120f, -10f), ArcMath.endPoint(spec), 1e-2f)
    }

    @Test
    fun `INSERT 内非等比缩放加已旋转椭圆弧回退为离散 FreehandPath 且线宽保持`() {
        val blocks = block(
            "B2",
            """
            0
            ELLIPSE
            10
            10
            20
            0
            11
            30
            21
            40
            40
            0.5
            41
            0
            42
            ${PI / 2}
            370
            50
            """.trimIndent()
        )
        // 非等比 41=2 42=1，无旋转：块内起点 app (40,-40)、终点 (-10,-15)
        val body = """
            0
            INSERT
            2
            B2
            10
            100
            20
            0
            41
            2
            42
            1
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, blocks)).single()
        assertTrue("非等比+旋转椭圆弧应回退 FreehandPath，实际=${p::class.simpleName}", p is DrawingPrimitive.FreehandPath)
        val fh = p as DrawingPrimitive.FreehandPath
        assertFalse(fh.isClosed)
        assertTrue("离散点应足够密", fh.points.size >= 8)
        // 起点 (40,-40) → 缩放 (80,-40) → 平移 (100,0) = (180,-40)；终点 (-10,-15) → (80,-15)
        assertPoint(Point2D(180f, -40f), fh.points.first(), 1e-2f)
        assertPoint(Point2D(80f, -15f), fh.points.last(), 1e-2f)
        // 中点 θ=-π/4 约 (10 + 7.071, 0 - 38.891) = (17.071,-38.891) → (134.142,-38.891)
        val mid = Point2D(134.142f, -38.891f)
        val nearest = fh.points.minOf { kotlin.math.hypot((it.x - mid.x).toDouble(), (it.y - mid.y).toDouble()) }
        assertTrue("弧中点采样应贴近变换后的中点，最近距离=$nearest", nearest < 0.5)
        for (pt in fh.points) {
            assertTrue(pt.x.isFinite() && pt.y.isFinite())
        }
        // 块缩放不改线宽
        assertEquals(0.5f, fh.strokeWidth, 1e-4f)
    }

    @Test
    fun `INSERT 嵌套两层块内 ARC 仍解析`() {
        val inner = block(
            "INNER",
            """
            0
            ARC
            10
            0
            20
            0
            40
            10
            50
            0
            51
            90
            """.trimIndent()
        )
        val outer = block(
            "OUTER",
            """
            0
            INSERT
            2
            INNER
            10
            5
            20
            0
            41
            2
            42
            2
            """.trimIndent()
        )
        val body = """
            0
            INSERT
            2
            OUTER
            10
            100
            20
            0
            41
            1
            42
            1
        """.trimIndent()
        val p = DxfReader.parse(dxf(body, inner + "\n" + outer)).single() as DrawingPrimitive.ArcPrimitive
        // 内层圆心 (0,0) r=10；外层平移 +5 缩放 2 → 圆心 (5,0) r=20；顶层平移 +100 → 圆心 (105,0) r=20
        assertEquals(105f, p.centerX, 1e-2f)
        assertEquals(0f, p.centerY, 1e-2f)
        assertEquals(20f, p.radiusX, 1e-2f)
        assertEquals(20f, p.radiusY, 1e-2f)
        assertEquals((-PI / 2).toFloat(), p.sweepAngle, 1e-3f)
    }

    // ─── 迁移：LWPOLYLINE 42 bulge 导入为 PolylinePrimitive ─────

    @Test
    fun `LWPOLYLINE 42 bulge 导入为 PolylinePrimitive 且符号取反`() {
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
            42
            0.5
            10
            10
            20
            0
            42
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
        assertPoint(Point2D(0f, 0f), p.vertices[0], 1e-3f)
        assertPoint(Point2D(10f, 0f), p.vertices[1], 1e-3f)
        assertPoint(Point2D(10f, -10f), p.vertices[2], 1e-3f)
        assertFalse(p.isClosed)
        // DXF 42=0.5 → app bulge=-0.5；开放路径末位归一为 0，长度与顶点对齐
        assertEquals(listOf(-0.5f, 0f, 0f), p.bulges)
        assertTrue("不再产出 FreehandPath", prims.none { it is DrawingPrimitive.FreehandPath })
        assertTrue("bulge 不转 Arc", prims.none { it is DrawingPrimitive.ArcPrimitive })
    }
}
