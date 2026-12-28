package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.google.gson.Gson
import com.scheda.app.model.ArcMath
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.SchedaDocument
import com.scheda.app.model.SerializablePrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * 圆弧图元的存取往返：ArcPrimitive → SerializablePrimitive(type="arc") → JSON → 回到图元。
 *
 * SchedaSerializer 的构造函数要 android.content.Context（只在真实文件读写时用），
 * 单元测试里没有 Context。与 FillRegionSerializationTest 相同，用 Unsafe 跳过构造函数
 * 拿到实例，只调用纯内存的 toDocument / fromDocument / primitiveToSerializable /
 * serializableToPrimitive，不碰任何文件 IO。
 */
class ArcSerializationTest {

    private val gson = Gson()

    private fun serializer(): SchedaSerializer {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val instance = allocate.invoke(theUnsafe, SchedaSerializer::class.java) as SchedaSerializer
        // 构造被跳过 → gson 字段为 null；toJson 走的是同一个 Gson，补上以便直接调用
        SchedaSerializer::class.java.getDeclaredField("gson")
            .apply { isAccessible = true }
            .set(instance, gson)
        return instance
    }

    private fun roundTripData(
        prims: List<DrawingPrimitive>,
        blocks: List<BlockDef> = emptyList()
    ): DocumentData {
        val s = serializer()
        val doc = s.toDocument(
            primitives = prims,
            layers = listOf(Layer(id = 1, name = "图层0")),
            blockDefs = blocks,
            activeLayerId = 1,
            name = "arc-roundtrip"
        )
        val json = s.toJson(doc)
        val parsed = gson.fromJson(json, SchedaDocument::class.java)
        return s.fromDocument(parsed)
    }

    private fun roundTrip(prims: List<DrawingPrimitive>): List<DrawingPrimitive> =
        roundTripData(prims).primitives

    private fun parseDocJson(json: String): DocumentData =
        serializer().fromDocument(gson.fromJson(json, SchedaDocument::class.java))

    private fun rawArc(
        centerX: Float = 0f,
        centerY: Float = 0f,
        rx: Float = 20f,
        ry: Float = 20f,
        rotation: Float = 0f,
        startAngle: Float = 0f,
        sweepAngle: Float = 1f,
        layerId: Int = 1
    ) = SerializablePrimitive(
        type = "arc",
        color = Color.Black.toArgb(),
        strokeWidth = 2f,
        centerX = centerX, centerY = centerY,
        rotation = rotation,
        circleRx = rx, circleRy = ry,
        startAngle = startAngle, sweepAngle = sweepAngle,
        layerId = layerId
    )

    // ─── JSON roundtrip ─────────────────────────────────────

    @Test
    fun circularArcWithAllFieldsSurvivesJsonRoundTrip() {
        val original = DrawingPrimitive.ArcPrimitive(
            centerX = 120.5f, centerY = -45.25f,
            rx = 30f, ry = 30f,
            rotation = 0f, startAngle = 1.25f, sweepAngle = 2.5f,
            color = Color(0xFF112233.toInt()),
            strokeWidth = 3.5f,
            layerId = 4,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.25f
        )
        val back = roundTrip(listOf(original)).single() as DrawingPrimitive.ArcPrimitive
        assertEquals(original, back)

        // 单对象入口（撤销池/分享共用）同样往返
        val s = serializer()
        val viaSingle = s.serializableToPrimitive(s.primitiveToSerializable(original))
        assertEquals(original, viaSingle)
    }

    @Test
    fun ellipticArcWithNegativeSweepSurvivesJsonRoundTrip() {
        val original = DrawingPrimitive.ArcPrimitive(
            centerX = -10f, centerY = 22f,
            rx = 40f, ry = 18f,
            rotation = 0.375f, startAngle = 2.5f, sweepAngle = -1.75f,
            color = Color(0xFF00AAFF.toInt()),
            strokeWidth = 2f,
            layerId = 6,
            lineStyle = LineStyle(),
            lineScaleFactor = 0.75f
        )
        val back = roundTrip(listOf(original)).single() as DrawingPrimitive.ArcPrimitive
        assertEquals(original, back)
        assertEquals(0.375f, back.rotation, 0f)
        assertEquals(40f, back.rx, 0f)
        assertEquals(18f, back.ry, 0f)
        assertTrue("负 sweep 保留符号", back.sweepAngle < 0f)
        assertEquals(-1.75f, back.sweepAngle, 0f)
    }

    @Test
    fun serializedJsonHasArcTypeAndReusesExistingFields() {
        val arc = DrawingPrimitive.ArcPrimitive(
            centerX = 7.5f, centerY = -3.25f,
            rx = 22f, ry = 11f,
            rotation = 0.5f, startAngle = 0.75f, sweepAngle = -1.5f,
            color = Color(0xFF123456.toInt()),
            strokeWidth = 4f,
            layerId = 5,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.5f
        )
        val s = serializer()
        val doc = s.toDocument(
            primitives = listOf(arc),
            layers = listOf(Layer(5, "弧层")),
            blockDefs = emptyList(),
            activeLayerId = 5,
            name = "arc-json"
        )
        val json = s.toJson(doc)

        assertTrue(json.contains("\"type\":\"arc\""))
        assertTrue(json.contains("\"startAngle\":0.75"))
        assertTrue(json.contains("\"sweepAngle\":-1.5"))
        assertTrue(json.contains("\"circleRx\":22.0"))
        assertTrue(json.contains("\"circleRy\":11.0"))
        assertTrue(json.contains("\"centerX\":7.5"))
        assertTrue(json.contains("\"centerY\":-3.25"))
        assertTrue(json.contains("\"rotation\":0.5"))
        assertTrue(json.contains("\"lineType\":\"DASHED\""))
        assertTrue(json.contains("\"dashLength\":15.0"))
        assertTrue(json.contains("\"gapLength\":6.0"))
        assertTrue(json.contains("\"lineScaleFactor\":1.5"))
        assertTrue(json.contains("\"strokeWidth\":4.0"))
        assertTrue(json.contains("\"layerId\":5"))
        // 复用已有字段，不写冗余 endX/endY
        assertFalse(json.contains("\"endX\""))
        assertFalse(json.contains("\"endY\""))

        // 版本 7 → 8（新增 polyline 图元）：仅信息字段，JSON 里写入 8
        assertEquals(8, doc.version)
        assertTrue(json.contains("\"version\":8"))

        val back = s.fromDocument(gson.fromJson(json, SchedaDocument::class.java)).primitives.single()
        assertTrue(back is DrawingPrimitive.ArcPrimitive)
        assertEquals(arc, back)
    }

    // ─── 规范化 ─────────────────────────────────────────────

    @Test
    fun circularArcCanonicalizesRotationIntoStartAngle() {
        val s = serializer()
        // rx≈ry → 正圆弧：rotation 并入 startAngle，rotation 归 0
        val raw = rawArc(
            centerX = 1f, centerY = 2f,
            rx = 25f, ry = 25.0001f,
            rotation = 0.5f, startAngle = 0.2f, sweepAngle = 1.0f
        )
        val arc = s.serializableToPrimitive(raw) as DrawingPrimitive.ArcPrimitive
        assertEquals(0f, arc.rotation, 0f)
        assertEquals(0.7f, arc.startAngle, 1e-5f)
        assertEquals(25f, arc.rx, 0f)
        assertEquals(25.0001f, arc.ry, 0f)
        assertEquals(1.0f, arc.sweepAngle, 0f)

        // 跨 2π：startAngle 归一 [0,2π)
        val wrapped = s.serializableToPrimitive(
            raw.copy(rotation = 1.0f, startAngle = 6.0f)
        ) as DrawingPrimitive.ArcPrimitive
        assertEquals(0f, wrapped.rotation, 0f)
        assertEquals(ArcMath.normalizedAngle(7.0f), wrapped.startAngle, 1e-5f)
        assertTrue(wrapped.startAngle >= 0f && wrapped.startAngle < 2f * PI.toFloat())
    }

    @Test
    fun ellipticArcKeepsRotationAndAxes() {
        val s = serializer()
        val raw = rawArc(
            centerX = 3f, centerY = 4f,
            rx = 40f, ry = 20f,
            rotation = 0.3f, startAngle = 0.2f, sweepAngle = -1.2f
        )
        val arc = s.serializableToPrimitive(raw) as DrawingPrimitive.ArcPrimitive
        assertEquals(0.3f, arc.rotation, 0f)
        assertEquals(0.2f, arc.startAngle, 0f)
        assertEquals(40f, arc.rx, 0f)
        assertEquals(20f, arc.ry, 0f)
        assertEquals(-1.2f, arc.sweepAngle, 0f)
    }

    @Test
    fun negativeRadiiAreAbsNormalized() {
        // 与 ArcMath.canonicalize / Circle.radiusX 同口径：半轴存负值时取绝对值
        val s = serializer()
        val arc = s.serializableToPrimitive(
            rawArc(rx = -30f, ry = -15f, sweepAngle = 1.5f)
        ) as DrawingPrimitive.ArcPrimitive
        assertEquals(30f, arc.rx, 0f)
        assertEquals(15f, arc.ry, 0f)
    }

    // ─── 缺字段旧 JSON 兜底 ─────────────────────────────────

    @Test
    fun missingOptionalFieldsInJsonFallBackToDefaults() {
        // 半截/旧 JSON：缺 centerX/centerY/startAngle/lineType/layerId/lineScaleFactor 等
        val json = """
            {
              "version": 6,
              "name": "old-arc",
              "primitives": [
                {"type":"arc","color":-16777216,"strokeWidth":2.0,
                 "circleRx":30.0,"circleRy":20.0,"sweepAngle":0.8,"rotation":0.4}
              ],
              "layers": [],
              "blockDefs": [],
              "activeLayerId": 0
            }
        """.trimIndent()
        val arc = parseDocJson(json).primitives.single() as DrawingPrimitive.ArcPrimitive
        assertEquals(0f, arc.centerX, 0f)
        assertEquals(0f, arc.centerY, 0f)
        assertEquals(0f, arc.startAngle, 0f)
        assertEquals(0.4f, arc.rotation, 0f)
        assertEquals(30f, arc.rx, 0f)
        assertEquals(20f, arc.ry, 0f)
        assertEquals(0.8f, arc.sweepAngle, 0f)
        assertEquals(LineType.SOLID, arc.lineStyle.type)
        assertEquals(1f, arc.lineScaleFactor, 0f)
        assertEquals(2f, arc.strokeWidth, 0f)
    }

    @Test
    fun minimalArcJsonWithOnlyRadiiAndSweepLoadsWithZeroCenter() {
        // 只有半径与扫角、其余全缺：center/rotation/start 走默认 0，仍可读出
        val json = """
            {"version":6,"name":"min","primitives":[
              {"type":"arc","color":-16777216,"strokeWidth":1.0,
               "circleRx":10.0,"circleRy":10.0,"sweepAngle":0.5}
            ],"layers":[],"blockDefs":[],"activeLayerId":0}
        """.trimIndent()
        val arc = parseDocJson(json).primitives.single() as DrawingPrimitive.ArcPrimitive
        assertEquals(0f, arc.centerX, 0f)
        assertEquals(0f, arc.centerY, 0f)
        assertEquals(0f, arc.rotation, 0f)
        assertEquals(0f, arc.startAngle, 0f)
        assertEquals(10f, arc.rx, 0f)
        assertEquals(10f, arc.ry, 0f)
        assertEquals(0.5f, arc.sweepAngle, 0f)
    }

    @Test
    fun arcMissingSweepOrRadiiIsDroppedNotCrashing() {
        val s = serializer()
        // 缺 sweepAngle → 0 → 退化丢弃
        assertNull(s.serializableToPrimitive(rawArc().copy(sweepAngle = null)))
        // 缺 circleRx/circleRy → 0 → 丢弃
        assertNull(s.serializableToPrimitive(rawArc().copy(circleRx = null)))
        assertNull(s.serializableToPrimitive(rawArc().copy(circleRy = null)))
        // 缺 sweepAngle 的原始 JSON 同样安静丢弃
        val noSweepJson = """
            {"version":6,"primitives":[
              {"type":"arc","color":-16777216,"strokeWidth":1.0,"circleRx":10.0,"circleRy":10.0}
            ],"layers":[],"blockDefs":[],"activeLayerId":0}
        """.trimIndent()
        assertTrue(parseDocJson(noSweepJson).primitives.isEmpty())
    }

    @Test
    fun unknownTypeIsStillDroppedWithoutCrashing() {
        val s = serializer()
        val unknown = SerializablePrimitive(
            type = "mystery",
            color = Color.Black.toArgb(),
            strokeWidth = 1f
        )
        assertNull(s.serializableToPrimitive(unknown))
        val json = """
            {"version":6,"primitives":[{"type":"mystery","color":-16777216,"strokeWidth":1.0}],
             "layers":[],"blockDefs":[],"activeLayerId":0}
        """.trimIndent()
        assertTrue(parseDocJson(json).primitives.isEmpty())
    }

    // ─── 退化数据 ───────────────────────────────────────────

    @Test
    fun degenerateArcsReturnNullOnLoad() {
        val s = serializer()
        // 半径零 / 非有限
        assertNull("rx=0", s.serializableToPrimitive(rawArc(rx = 0f)))
        assertNull("ry=0", s.serializableToPrimitive(rawArc(ry = 0f)))
        assertNull("rx=NaN", s.serializableToPrimitive(rawArc(rx = Float.NaN)))
        assertNull("ry=NaN", s.serializableToPrimitive(rawArc(ry = Float.NaN)))
        assertNull("rx=+Inf", s.serializableToPrimitive(rawArc(rx = Float.POSITIVE_INFINITY)))
        assertNull("ry=-Inf", s.serializableToPrimitive(rawArc(ry = Float.NEGATIVE_INFINITY)))
        // 扫角近 0 / 非有限
        assertNull("sweep=0", s.serializableToPrimitive(rawArc(sweepAngle = 0f)))
        assertNull("sweep=5e-5", s.serializableToPrimitive(rawArc(sweepAngle = 5e-5f)))
        assertNull("sweep=-5e-5", s.serializableToPrimitive(rawArc(sweepAngle = -5e-5f)))
        assertNull("sweep=NaN", s.serializableToPrimitive(rawArc(sweepAngle = Float.NaN)))
        assertNull("sweep=+Inf", s.serializableToPrimitive(rawArc(sweepAngle = Float.POSITIVE_INFINITY)))
        assertNull("sweep=-Inf", s.serializableToPrimitive(rawArc(sweepAngle = Float.NEGATIVE_INFINITY)))
        // 中心 / 旋转 / 起始角非有限
        assertNull("centerX=NaN", s.serializableToPrimitive(rawArc(centerX = Float.NaN)))
        assertNull("centerY=+Inf", s.serializableToPrimitive(rawArc(centerY = Float.POSITIVE_INFINITY)))
        assertNull("rotation=NaN", s.serializableToPrimitive(rawArc(rotation = Float.NaN)))
        assertNull("startAngle=NaN", s.serializableToPrimitive(rawArc(startAngle = Float.NaN)))
        // 边界：1e-3 rad 仍合法
        assertNotNull(s.serializableToPrimitive(rawArc(sweepAngle = 1e-3f)))
        assertNotNull(s.serializableToPrimitive(rawArc(sweepAngle = -1e-3f)))
    }

    // ─── 整圆 → CirclePrimitive ─────────────────────────────

    @Test
    fun fullTurnArcIsConvertedToCirclePrimitiveOnLoad() {
        val twoPi = 2f * PI.toFloat()
        val s = serializer()
        fun fullArc(
            rx: Float = 30f, ry: Float = 30f,
            rotation: Float = 0f, sweep: Float = twoPi
        ) = DrawingPrimitive.ArcPrimitive(
            centerX = 5f, centerY = -7f,
            rx = rx, ry = ry,
            rotation = rotation, startAngle = 1.5f, sweepAngle = sweep,
            color = Color(0xFF445566.toInt()),
            strokeWidth = 3f,
            layerId = 6,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.25f
        )

        // 保存 → JSON → 读回：|sweep|=2π 转 CirclePrimitive，样式/中心/半径保留
        val circle = roundTrip(listOf(fullArc())).single() as DrawingPrimitive.CirclePrimitive
        assertEquals(5f, circle.centerX, 0f)
        assertEquals(-7f, circle.centerY, 0f)
        assertEquals(30f, circle.rx, 0f)
        assertEquals(30f, circle.ry, 0f)
        assertEquals(0f, circle.rotation, 0f)
        assertEquals(Color(0xFF445566.toInt()).toArgb(), circle.color.toArgb())
        assertEquals(3f, circle.strokeWidth, 0f)
        assertEquals(6, circle.layerId)
        assertEquals(LineType.DASHED, circle.lineStyle.type)
        assertEquals(15f, circle.lineStyle.dashLength, 0f)
        assertEquals(6f, circle.lineStyle.gapLength, 0f)
        assertEquals(1.25f, circle.lineScaleFactor, 0f)
        // endX/endY 与 rx/ry/rotation 自洽（落在 +x 半径点）
        assertEquals(35f, circle.endX, 1e-4f)
        assertEquals(-7f, circle.endY, 1e-4f)

        // 阈值内（2π - 5e-4 ≥ 2π - ARC_FULL_TURN_EPS）也转圆
        assertTrue(
            s.serializableToPrimitive(s.primitiveToSerializable(fullArc(sweep = twoPi - 5e-4f)))
                is DrawingPrimitive.CirclePrimitive
        )
        // 负向满圆同样转圆
        assertTrue(
            s.serializableToPrimitive(s.primitiveToSerializable(fullArc(sweep = -twoPi)))
                is DrawingPrimitive.CirclePrimitive
        )
        // 未达阈值仍是圆弧（保留有缺口不变量）
        val almost = s.serializableToPrimitive(
            s.primitiveToSerializable(fullArc(sweep = twoPi - 0.01f))
        )
        assertTrue(almost is DrawingPrimitive.ArcPrimitive)
        assertEquals(twoPi - 0.01f, (almost as DrawingPrimitive.ArcPrimitive).sweepAngle, 1e-5f)

        // 整椭圆（rx≠ry）满扫角 → CirclePrimitive 保留半轴与 rotation
        val fullEllipse = s.serializableToPrimitive(
            rawArc(
                centerX = 1f, centerY = 2f,
                rx = 40f, ry = 20f,
                rotation = 0.6f, startAngle = 0.3f, sweepAngle = twoPi
            )
        ) as DrawingPrimitive.CirclePrimitive
        assertEquals(1f, fullEllipse.centerX, 0f)
        assertEquals(2f, fullEllipse.centerY, 0f)
        assertEquals(0.6f, fullEllipse.rotation, 0f)
        assertEquals(40f, fullEllipse.rx, 0f)
        assertEquals(20f, fullEllipse.ry, 0f)

        // 正圆弧满扫角：规范化后 rotation 归 0 再转圆
        val fullCirc = s.serializableToPrimitive(
            rawArc(
                centerX = 25f, centerY = -3f,
                rx = 25f, ry = 25f,
                rotation = 0.5f, startAngle = 0.3f, sweepAngle = twoPi
            )
        ) as DrawingPrimitive.CirclePrimitive
        assertEquals(0f, fullCirc.rotation, 0f)
        assertEquals(25f, fullCirc.rx, 0f)
        assertEquals(25f, fullCirc.ry, 0f)
        assertEquals(50f, fullCirc.endX, 1e-4f)
        assertEquals(-3f, fullCirc.endY, 1e-4f)
    }

    // ─── 块定义 / 混排顺序 ──────────────────────────────────

    @Test
    fun arcInsideBlockDefSurvivesRoundTrip() {
        val line = DrawingPrimitive.LinePrimitive(
            startX = 0f, startY = 0f, endX = 100f, endY = 0f,
            color = Color.Black, strokeWidth = 2f, layerId = 1
        )
        val arcA = DrawingPrimitive.ArcPrimitive(
            centerX = 50f, centerY = 20f,
            rx = 15f, ry = 15f,
            rotation = 0f, startAngle = 0.5f, sweepAngle = 1.75f,
            color = Color(0xFFAA0000.toInt()), strokeWidth = 2f, layerId = 1
        )
        val arcB = DrawingPrimitive.ArcPrimitive(
            centerX = 20f, centerY = 30f,
            rx = 30f, ry = 12f,
            rotation = -0.25f, startAngle = 4.0f, sweepAngle = -2.25f,
            color = Color(0xFF00AA00.toInt()), strokeWidth = 3f, layerId = 2,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f), lineScaleFactor = 1.5f
        )
        val block = BlockDef(
            id = "blk_arc",
            name = "含圆弧图块",
            primitives = listOf(line, arcA, arcB),
            snapPoints = emptyList(),
            bounds = null
        )
        val data = roundTripData(prims = emptyList(), blocks = listOf(block))
        val back = data.blockDefs.single()
        assertEquals("blk_arc", back.id)
        assertEquals("含圆弧图块", back.name)
        assertEquals(3, back.primitives.size)
        assertTrue(back.primitives[1] is DrawingPrimitive.ArcPrimitive)
        assertTrue(back.primitives[2] is DrawingPrimitive.ArcPrimitive)
        assertEquals(block.primitives, back.primitives)

        // 块 JSON 内也以 type=arc 存储
        val s = serializer()
        val doc = s.toDocument(
            primitives = emptyList(),
            layers = listOf(Layer(1, "图层0")),
            blockDefs = listOf(block),
            activeLayerId = 1,
            name = "block-arc"
        )
        val json = s.toJson(doc)
        assertEquals(2, Regex("\"type\":\"arc\"").findAll(json).count())

        // 单块转换入口（块编辑器/.block 复用）也支持
        val serBlock = s.blockDefToSerializable(block)
        assertEquals(block, s.serializableToBlockDef(serBlock))
    }

    @Test
    fun arcsKeepOrderAmongMixedPrimitives() {
        val line = DrawingPrimitive.LinePrimitive(
            startX = 0f, startY = 0f, endX = 10f, endY = 5f,
            color = Color.Black, strokeWidth = 2f, layerId = 1
        )
        val arcA = DrawingPrimitive.ArcPrimitive(
            centerX = 1f, centerY = 2f, rx = 10f, ry = 10f,
            rotation = 0f, startAngle = 0.25f, sweepAngle = 1.25f,
            color = Color.Red, strokeWidth = 3f, layerId = 2
        )
        val circle = DrawingPrimitive.CirclePrimitive(
            centerX = 50f, centerY = 50f, endX = 70f, endY = 50f,
            rotation = 0f, rx = 20f, ry = 20f,
            color = Color.Blue, strokeWidth = 4f, layerId = 3
        )
        val arcB = DrawingPrimitive.ArcPrimitive(
            centerX = -5f, centerY = 7f, rx = 30f, ry = 15f,
            rotation = -0.25f, startAngle = 4.5f, sweepAngle = -2.0f,
            color = Color.Green, strokeWidth = 5f, layerId = 4
        )
        val arcC = DrawingPrimitive.ArcPrimitive(
            centerX = 100f, centerY = 120f, rx = 8f, ry = 8f,
            rotation = 0f, startAngle = 5.5f, sweepAngle = 0.75f,
            color = Color(0xFF336699.toInt()), strokeWidth = 1.5f, layerId = 5
        )
        val back = roundTrip(listOf(line, arcA, circle, arcB, arcC))
        assertEquals(5, back.size)
        assertTrue(back[0] is DrawingPrimitive.LinePrimitive)
        assertEquals(arcA, back[1])
        assertTrue(back[2] is DrawingPrimitive.CirclePrimitive)
        assertEquals(arcB, back[3])
        assertEquals(arcC, back[4])
    }

    // ─── 旧文件兼容 ─────────────────────────────────────────

    @Test
    fun versionEightIsWrittenAndOldVersionDocumentStillLoads() {
        val s = serializer()
        val doc = s.toDocument(
            primitives = emptyList(),
            layers = listOf(Layer(0, "图层0")),
            blockDefs = emptyList(),
            activeLayerId = 0,
            name = "v8"
        )
        assertEquals(8, doc.version)

        // 旧 version=6 文件（无 arc）照常读取，不做迁移
        val oldJson = """
            {"version":6,"name":"old","primitives":[
              {"type":"line","color":-16777216,"strokeWidth":2.0,
               "startX":0.0,"startY":0.0,"endX":10.0,"endY":10.0,
               "layerId":1,"lineType":"SOLID","dashLength":12.0,"gapLength":8.0,"lineScaleFactor":1.0}
            ],"layers":[],"blockDefs":[],"activeLayerId":0}
        """.trimIndent()
        val data = parseDocJson(oldJson)
        val line = data.primitives.single() as DrawingPrimitive.LinePrimitive
        assertEquals(10f, line.endX, 0f)
        assertEquals(10f, line.endY, 0f)
    }
}
