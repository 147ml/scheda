package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.google.gson.Gson
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import com.scheda.app.model.SchedaDocument
import com.scheda.app.model.SerializablePrimitive
import com.scheda.app.model.SerializableUndoHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多段线图元的存取往返：PolylinePrimitive → SerializablePrimitive(type="polyline") → JSON → 回到图元。
 *
 * 与 ArcSerializationTest 相同：SchedaSerializer 的构造函数要 android.content.Context，
 * 单元测试用 Unsafe 跳过构造拿到实例，只调用纯内存的 toDocument / fromDocument /
 * primitiveToSerializable / serializableToPrimitive，不碰文件 IO。
 * 缺字段/脏数据用原始 JSON 字符串构造 SchedaDocument（Gson 不走构造器，缺键字段为 null）。
 */
class PolylineSerializationTest {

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
            name = "polyline-roundtrip"
        )
        val json = s.toJson(doc)
        val parsed = gson.fromJson(json, SchedaDocument::class.java)
        return s.fromDocument(parsed)
    }

    private fun roundTrip(prims: List<DrawingPrimitive>): List<DrawingPrimitive> =
        roundTripData(prims).primitives

    private fun parseDocJson(json: String): DocumentData =
        serializer().fromDocument(gson.fromJson(json, SchedaDocument::class.java))

    private fun rawPolyline(
        points: List<List<Float>>? = listOf(listOf(0f, 0f), listOf(10f, 0f), listOf(10f, 10f)),
        bulges: List<Float>? = null,
        isClosed: Boolean? = null,
        color: Int = Color.Black.toArgb(),
        strokeWidth: Float = 2f,
        layerId: Int = 1,
        lineScaleFactor: Float? = null
    ) = SerializablePrimitive(
        type = "polyline",
        color = color,
        strokeWidth = strokeWidth,
        points = points,
        isClosed = isClosed,
        bulges = bulges,
        layerId = layerId,
        lineScaleFactor = lineScaleFactor
    )

    private fun docJson(primitives: String): String = """
        {"version":8,"name":"polyline-raw","primitives":[$primitives],
         "layers":[],"blockDefs":[],"activeLayerId":0}
    """.trimIndent()

    // ─── JSON roundtrip ─────────────────────────────────────

    @Test
    fun polylineFullFieldsRoundTrip() {
        val closed = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(
                Point2D(10f, 20f), Point2D(60f, 15f),
                Point2D(80f, 70f), Point2D(15f, 55f)
            ),
            bulges = listOf(0.5f, 0f, -0.75f, 0f),
            isClosed = true,
            color = Color(0xFF112233.toInt()),
            strokeWidth = 3.5f,
            layerId = 4,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.25f
        )
        val open = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(50f, 0f), Point2D(50f, 40f)),
            bulges = listOf(0f, 0.25f, 0f),
            isClosed = false,
            color = Color(0xFF00AAFF.toInt()),
            strokeWidth = 2f,
            layerId = 2,
            lineStyle = LineStyle(),
            lineScaleFactor = 0.75f
        )
        val back = roundTrip(listOf(closed, open))
        assertEquals(listOf<DrawingPrimitive>(closed, open), back)

        // 单对象入口（撤销池/分享共用）同样往返
        val s = serializer()
        assertEquals(closed, s.serializableToPrimitive(s.primitiveToSerializable(closed)))
        assertEquals(open, s.serializableToPrimitive(s.primitiveToSerializable(open)))
    }

    @Test
    fun polylineTypeStringIsPolyline() {
        val poly = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f)),
            bulges = listOf(0f, 0f, 0f),
            isClosed = false,
            color = Color(0xFF123456.toInt()),
            strokeWidth = 2f,
            layerId = 5,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.5f
        )
        val s = serializer()
        val doc = s.toDocument(
            primitives = listOf(poly),
            layers = listOf(Layer(5, "多段线层")),
            blockDefs = emptyList(),
            activeLayerId = 5,
            name = "polyline-json"
        )
        val json = s.toJson(doc)

        assertTrue(json.contains("\"type\":\"polyline\""))
        assertTrue(json.contains("\"points\":[[0.0,0.0],[100.0,0.0],[100.0,100.0]]"))
        assertTrue(json.contains("\"isClosed\":false"))
        assertTrue(json.contains("\"bulges\":[0.0,0.0,0.0]"))
        assertTrue(json.contains("\"lineType\":\"DASHED\""))
        assertTrue(json.contains("\"dashLength\":15.0"))
        assertTrue(json.contains("\"gapLength\":6.0"))
        assertTrue(json.contains("\"lineScaleFactor\":1.5"))
        assertTrue(json.contains("\"strokeWidth\":2.0"))
        assertTrue(json.contains("\"layerId\":5"))
        assertTrue(json.contains("\"version\":8"))
        // 不写其它图元专用字段
        assertFalse(json.contains("\"startAngle\""))
        assertFalse(json.contains("\"corners\""))
        assertFalse(json.contains("\"sharpCorners\""))

        val back = s.fromDocument(gson.fromJson(json, SchedaDocument::class.java)).primitives.single()
        assertTrue(back is DrawingPrimitive.PolylinePrimitive)
        assertEquals(poly, back)
    }

    @Test
    fun documentVersionIsEight() {
        // 默认值 8（新增 polyline 图元）
        assertEquals(8, SchedaDocument().version)

        val s = serializer()
        val doc = s.toDocument(
            primitives = emptyList(),
            layers = listOf(Layer(0, "图层0")),
            blockDefs = emptyList(),
            activeLayerId = 0,
            name = "v8"
        )
        assertEquals(8, doc.version)
        assertTrue(s.toJson(doc).contains("\"version\":8"))
    }

    // ─── 缺字段旧 JSON / 脏数据兜底 ─────────────────────────

    @Test
    fun missingBulgesDefaultsToAllStraight() {
        // 缺 bulges 键（旧 JSON/手绘风格数据）：Gson 不走构造器 → null → 当全直线补齐
        val json = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,0.0],[10.0,10.0]],"isClosed":false}"""
        )
        val fromJson = parseDocJson(json).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(3, fromJson.vertices.size)
        assertEquals(listOf(0f, 0f, 0f), fromJson.bulges)
        assertFalse(fromJson.isClosed)
        assertEquals(0f, fromJson.vertices[0].x, 0f)
        assertEquals(0f, fromJson.vertices[0].y, 0f)
        assertEquals(10f, fromJson.vertices[2].x, 0f)
        assertEquals(10f, fromJson.vertices[2].y, 0f)

        // 直接 SerializablePrimitive（bulges=null）同口径
        val s = serializer()
        val direct = s.serializableToPrimitive(
            rawPolyline(points = listOf(listOf(0f, 0f), listOf(5f, 5f)), bulges = null, isClosed = null)
        ) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(0f, 0f), direct.bulges)
        assertFalse(direct.isClosed)

        // 闭合路径缺 bulges 同样补齐为全 0（保留闭合）
        val closedJson = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,0.0],[10.0,10.0]],"isClosed":true}"""
        )
        val closed = parseDocJson(closedJson).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertTrue(closed.isClosed)
        assertEquals(listOf(0f, 0f, 0f), closed.bulges)
    }

    @Test
    fun bulgeLengthMismatchNormalizedOnRead() {
        // 缺的补 0
        val shorter = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,0.0],[20.0,0.0],[30.0,0.0]],
                "isClosed":false,"bulges":[0.5,-0.25]}"""
        )
        val a = parseDocJson(shorter).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(4, a.vertices.size)
        assertEquals(listOf(0.5f, -0.25f, 0f, 0f), a.bulges)

        // 超长的按顶点数截断（闭合保留末位）
        val longer = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,0.0],[10.0,10.0]],
                "isClosed":true,"bulges":[0.5,0.25,-0.5,1.0,2.0]}"""
        )
        val b = parseDocJson(longer).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(3, b.vertices.size)
        assertEquals(listOf(0.5f, 0.25f, -0.5f), b.bulges)
        assertTrue(b.isClosed)

        // 直接 SerializablePrimitive 入口同口径
        val s = serializer()
        val c = s.serializableToPrimitive(
            rawPolyline(
                points = listOf(listOf(0f, 0f), listOf(10f, 0f), listOf(10f, 10f)),
                bulges = listOf(0.5f),
                isClosed = false
            )
        ) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(0.5f, 0f, 0f), c.bulges)
    }

    @Test
    fun nonFiniteVertexDropsPrimitive() {
        val s = serializer()
        // JSON 数字语法不含 NaN/Infinity，读侧非有限点用 SerializablePrimitive 直接验证
        assertNull(
            "x=NaN",
            s.serializableToPrimitive(
                rawPolyline(points = listOf(listOf(Float.NaN, 0f), listOf(10f, 0f)))
            )
        )
        assertNull(
            "x=+Inf",
            s.serializableToPrimitive(
                rawPolyline(points = listOf(listOf(0f, 0f), listOf(Float.POSITIVE_INFINITY, 10f)))
            )
        )
        assertNull(
            "y=-Inf",
            s.serializableToPrimitive(
                rawPolyline(
                    points = listOf(
                        listOf(0f, Float.NEGATIVE_INFINITY),
                        listOf(10f, 0f), listOf(10f, 10f)
                    )
                )
            )
        )
        // 畸形点（不足两个分量）与 null 点同样整条丢弃
        assertNull(
            s.serializableToPrimitive(
                rawPolyline(points = listOf(listOf(1f), listOf(10f, 0f), listOf(10f, 10f)))
            )
        )
        val nullPointJson = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],null,[5.0,5.0]],"isClosed":false}"""
        )
        assertTrue(parseDocJson(nullPointJson).primitives.isEmpty())

        // 整条丢弃、不抛异常，其余合法图元照常保留
        val doc = SchedaDocument(
            primitives = listOf(
                rawPolyline(
                    points = listOf(listOf(0f, 0f), listOf(Float.NaN, 5f), listOf(8f, 8f))
                ),
                rawPolyline(points = listOf(listOf(0f, 0f), listOf(10f, 10f)))
            )
        )
        val data = s.fromDocument(doc)
        assertEquals(1, data.primitives.size)
        val kept = data.primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(2, kept.vertices.size)
        assertEquals(10f, kept.vertices[1].x, 0f)
    }

    @Test
    fun fewerThanTwoVerticesDropsPrimitive() {
        val s = serializer()
        assertNull("points=null", s.serializableToPrimitive(rawPolyline(points = null)))
        assertNull("points=[]", s.serializableToPrimitive(rawPolyline(points = emptyList())))
        assertNull(
            "1 点",
            s.serializableToPrimitive(rawPolyline(points = listOf(listOf(1f, 2f))))
        )
        // 相邻重复点合并后不足 2 点 → 丢弃
        assertNull(
            "重复点",
            s.serializableToPrimitive(
                rawPolyline(points = listOf(listOf(5f, 5f), listOf(5f, 5f)))
            )
        )

        val onePointJson = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[1.0,2.0]],"isClosed":false}"""
        )
        assertTrue(parseDocJson(onePointJson).primitives.isEmpty())

        val emptyJson = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[],"isClosed":true}"""
        )
        assertTrue(parseDocJson(emptyJson).primitives.isEmpty())

        val missingPointsJson = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,"isClosed":false}"""
        )
        assertTrue(parseDocJson(missingPointsJson).primitives.isEmpty())
    }

    @Test
    fun smallBulgeClearedAndHugeBulgeClamped() {
        val s = serializer()
        // |b| < 1e-4 归 0；1e-4 边界保留
        val small = s.serializableToPrimitive(
            rawPolyline(
                points = listOf(listOf(0f, 0f), listOf(10f, 0f), listOf(20f, 0f)),
                bulges = listOf(5e-5f, 2e-4f, 0f),
                isClosed = false
            )
        ) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(0f, 2e-4f, 0f), small.bulges)

        // 闭合：|b|>399 钳到 ±399（边界 399 保留）
        val huge = s.serializableToPrimitive(
            rawPolyline(
                points = listOf(listOf(0f, 0f), listOf(10f, 0f), listOf(10f, 10f)),
                bulges = listOf(500f, -1000f, 399f),
                isClosed = true
            )
        ) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(399f, -399f, 399f), huge.bulges)
        assertTrue(huge.isClosed)

        // 开放：末位恒归 0
        val openHuge = s.serializableToPrimitive(
            rawPolyline(
                points = listOf(listOf(0f, 0f), listOf(10f, 0f), listOf(10f, 10f)),
                bulges = listOf(500f, -1000f, 399f),
                isClosed = false
            )
        ) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(399f, -399f, 0f), openHuge.bulges)

        // 非有限 bulge 归 0
        val nonFinite = s.serializableToPrimitive(
            rawPolyline(
                points = listOf(listOf(0f, 0f), listOf(10f, 0f), listOf(10f, 10f)),
                bulges = listOf(Float.NaN, Float.POSITIVE_INFINITY, -Float.NEGATIVE_INFINITY),
                isClosed = true
            )
        ) as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(0f, 0f, 0f), nonFinite.bulges)

        // JSON 路径：bulges 里的巨大值同样钳制
        val json = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,0.0],[10.0,10.0]],
                "isClosed":false,"bulges":[0.00005,500.0,0.0]}"""
        )
        val fromJson = parseDocJson(json).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(listOf(0f, 399f, 0f), fromJson.bulges)
    }

    @Test
    fun closedTwoPointDowngradesToOpen() {
        val s = serializer()
        // 闭合 2 点 → 规范化降为开放
        val downgraded = s.serializableToPrimitive(
            rawPolyline(
                points = listOf(listOf(0f, 0f), listOf(10f, 5f)),
                bulges = listOf(0.5f, 0f),
                isClosed = true
            )
        ) as DrawingPrimitive.PolylinePrimitive
        assertFalse(downgraded.isClosed)
        assertEquals(2, downgraded.vertices.size)
        assertEquals(listOf(0.5f, 0f), downgraded.bulges)

        // JSON 路径同样降开放
        val json = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,5.0]],"isClosed":true,"bulges":[0.5,0.0]}"""
        )
        val fromJson = parseDocJson(json).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertFalse(fromJson.isClosed)
        assertEquals(listOf(0.5f, 0f), fromJson.bulges)

        // 闭合重复末点：去末点（连同其出段 bulge），保留闭合
        val deduped = s.serializableToPrimitive(
            rawPolyline(
                points = listOf(
                    listOf(0f, 0f), listOf(10f, 0f),
                    listOf(10f, 10f), listOf(0f, 0f)
                ),
                bulges = listOf(0.25f, 0.5f, -0.25f, 1.0f),
                isClosed = true
            )
        ) as DrawingPrimitive.PolylinePrimitive
        assertTrue(deduped.isClosed)
        assertEquals(
            listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f)),
            deduped.vertices
        )
        assertEquals(listOf(0.25f, 0.5f, -0.25f), deduped.bulges)
    }

    @Test
    fun styleFieldsPreserved() {
        val original = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(1f, 2f), Point2D(30f, 40f)),
            bulges = listOf(0.5f, 0f),
            isClosed = false,
            color = Color(0xFF445566.toInt()),
            strokeWidth = 3f,
            layerId = 6,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.25f
        )
        val back = roundTrip(listOf(original)).single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(original, back)
        assertEquals(Color(0xFF445566.toInt()).toArgb(), back.color.toArgb())
        assertEquals(3f, back.strokeWidth, 0f)
        assertEquals(6, back.layerId)
        assertEquals(LineType.DASHED, back.lineStyle.type)
        assertEquals(15f, back.lineStyle.dashLength, 0f)
        assertEquals(6f, back.lineStyle.gapLength, 0f)
        assertEquals(1.25f, back.lineScaleFactor, 0f)

        // 缺样式键的原始 JSON：走既有兜底（SOLID / 12 / 8 / 1f）
        val bareJson = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,10.0]]}"""
        )
        val bare = parseDocJson(bareJson).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(LineType.SOLID, bare.lineStyle.type)
        assertEquals(12f, bare.lineStyle.dashLength, 0f)
        assertEquals(8f, bare.lineStyle.gapLength, 0f)
        assertEquals(1f, bare.lineScaleFactor, 0f)

        // 未知 lineType 兜底 SOLID，不丢弃图元
        val badLineTypeJson = docJson(
            """{"type":"polyline","color":-16777216,"strokeWidth":2.0,
                "points":[[0.0,0.0],[10.0,10.0]],"lineType":"NO_SUCH_TYPE"}"""
        )
        val badLineType =
            parseDocJson(badLineTypeJson).primitives.single() as DrawingPrimitive.PolylinePrimitive
        assertEquals(LineType.SOLID, badLineType.lineStyle.type)
    }

    // ─── 块定义 / 撤销池 / 未知类型 ─────────────────────────

    @Test
    fun blockDefWithPolylineRoundTrip() {
        val line = DrawingPrimitive.LinePrimitive(
            startX = 0f, startY = 0f, endX = 100f, endY = 0f,
            color = Color.Black, strokeWidth = 2f, layerId = 1
        )
        val polyA = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(40f, 20f), Point2D(80f, 0f)),
            bulges = listOf(0.5f, 0f, 0f),
            isClosed = true,
            color = Color(0xFFAA0000.toInt()), strokeWidth = 2f, layerId = 1
        )
        val polyB = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(
                Point2D(10f, 10f), Point2D(50f, 10f),
                Point2D(50f, 50f), Point2D(10f, 50f)
            ),
            bulges = listOf(0f, 0.25f, 0f, 0f),
            isClosed = false,
            color = Color(0xFF00AA00.toInt()), strokeWidth = 3f, layerId = 2,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f), lineScaleFactor = 1.5f
        )
        val block = BlockDef(
            id = "blk_poly",
            name = "含多段线图块",
            primitives = listOf(line, polyA, polyB),
            snapPoints = emptyList(),
            bounds = null
        )
        val data = roundTripData(prims = emptyList(), blocks = listOf(block))
        val back = data.blockDefs.single()
        assertEquals("blk_poly", back.id)
        assertEquals("含多段线图块", back.name)
        assertEquals(3, back.primitives.size)
        assertTrue(back.primitives[1] is DrawingPrimitive.PolylinePrimitive)
        assertTrue(back.primitives[2] is DrawingPrimitive.PolylinePrimitive)
        assertEquals(block.primitives, back.primitives)

        // 块 JSON 内也以 type=polyline 存储
        val s = serializer()
        val doc = s.toDocument(
            primitives = emptyList(),
            layers = listOf(Layer(1, "图层0")),
            blockDefs = listOf(block),
            activeLayerId = 1,
            name = "block-polyline"
        )
        val json = s.toJson(doc)
        assertEquals(2, Regex("\"type\":\"polyline\"").findAll(json).count())

        // 单块转换入口（块编辑器/.block 复用）也支持
        val serBlock = s.blockDefToSerializable(block)
        assertEquals(block, s.serializableToBlockDef(serBlock))
    }

    @Test
    fun undoPoolPrimitiveRoundTrip() {
        val original = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(
                Point2D(0f, 0f), Point2D(20f, 5f),
                Point2D(30f, 30f), Point2D(5f, 25f)
            ),
            bulges = listOf(0.5f, 0f, -0.25f, 0f),
            isClosed = true,
            color = Color(0xFF00AA55.toInt()),
            strokeWidth = 3f,
            layerId = 2,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.5f
        )
        val s = serializer()
        // 撤销池条目走单对象入口（UndoHistoryPackCache 打包/解包）
        val serialized = s.primitiveToSerializable(original)
        assertEquals("polyline", serialized.type)
        assertEquals(listOf(0.5f, 0f, -0.25f, 0f), serialized.bulges)
        assertEquals(original, s.serializableToPrimitive(serialized))

        // 经完整文档 JSON 保存/重开：undoHistoryV2.primitivePool 内的多段线原样保留
        val history = SerializableUndoHistory(primitivePool = listOf(serialized))
        val doc = s.toDocument(
            primitives = emptyList(),
            layers = listOf(Layer(1, "图层0")),
            blockDefs = emptyList(),
            activeLayerId = 1,
            name = "undo-pool-polyline",
            undoHistoryV2 = history
        )
        val json = s.toJson(doc)
        assertTrue(json.contains("\"bulges\":[0.5,0.0,-0.25,0.0]"))
        val reparsed = gson.fromJson(json, SchedaDocument::class.java)
        val poolEntry = reparsed.undoHistoryV2!!.primitivePool.single()
        assertEquals("polyline", poolEntry.type)
        assertEquals(original, s.serializableToPrimitive(poolEntry))
        // 从文档整体读回后撤销池仍可解出同一多段线
        val data = s.fromDocument(reparsed)
        assertEquals(
            original,
            s.serializableToPrimitive(data.undoHistoryV2!!.primitivePool.single())
        )
    }

    @Test
    fun unknownTypeStillDropped() {
        val s = serializer()
        val unknown = SerializablePrimitive(
            type = "mystery",
            color = Color.Black.toArgb(),
            strokeWidth = 1f
        )
        assertNull(s.serializableToPrimitive(unknown))
        val json = docJson("""{"type":"mystery","color":-16777216,"strokeWidth":1.0}""")
        assertTrue(parseDocJson(json).primitives.isEmpty())
    }
}
