package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.google.gson.Gson
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import com.scheda.app.model.SchedaDocument
import com.scheda.app.model.SerializablePrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 填充区域的存取往返：FillRegionPrimitive → SerializablePrimitive → JSON → 回到图元。
 *
 * SchedaSerializer 的构造函数要 android.content.Context（只在真实文件读写时用），
 * 单元测试里没有 Context。这里用 Unsafe 跳过构造函数拿到实例，只调用纯内存的
 * toDocument / fromDocument / primitiveToSerializable / serializableToPrimitive，
 * 不碰任何文件 IO，也不改生产代码的可见性。
 */
class FillRegionSerializationTest {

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

    private fun ring(vararg pts: Pair<Float, Float>) = pts.map { Point2D(it.first, it.second) }

    private val outer = ring(0f to 0f, 100f to 0f, 100f to 100f, 0f to 100f)
    private val holeA = ring(10f to 10f, 30f to 10f, 30f to 30f, 10f to 30f)
    private val holeB = ring(70f to 70f, 90f to 70f, 90f to 90f, 70f to 90f)

    private fun fill(
        contours: List<List<Point2D>>,
        color: Color = Color.Blue,
        layerId: Int = 3,
        lineStyle: LineStyle = LineStyle(),
        lineScaleFactor: Float = 1f
    ) = DrawingPrimitive.FillRegionPrimitive(
        contours = contours, color = color, layerId = layerId,
        lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun roundTrip(prims: List<DrawingPrimitive>): List<DrawingPrimitive> {
        val s = serializer()
        val doc = s.toDocument(
            primitives = prims,
            layers = listOf(Layer(id = 3, name = "填充层")),
            blockDefs = emptyList(),
            activeLayerId = 3,
            name = "fill-roundtrip"
        )
        val json = s.toJson(doc)
        val parsed = gson.fromJson(json, SchedaDocument::class.java)
        return s.fromDocument(parsed).primitives
    }

    @Test
    fun fillSurvivesJsonRoundTrip() {
        val original = fill(
            contours = listOf(outer, holeA),
            lineStyle = LineStyle(type = LineType.DASHED, dashLength = 15f, gapLength = 6f),
            lineScaleFactor = 1.5f
        )
        val back = roundTrip(listOf(original)).single() as DrawingPrimitive.FillRegionPrimitive

        assertEquals("外环 + 1 个孔洞都要回来", 2, back.contours.size)
        assertEquals(original.contours, back.contours)
        assertEquals(original.color.toArgb(), back.color.toArgb())
        assertEquals(3, back.layerId)
        assertEquals(LineType.DASHED, back.lineStyle.type)
        assertEquals(15f, back.lineStyle.dashLength, 0.001f)
        assertEquals(6f, back.lineStyle.gapLength, 0.001f)
        assertEquals(1.5f, back.lineScaleFactor, 0.001f)
        // 几何行为也要一致：孔洞仍被排除
        assertTrue(back.containsPoint(50f, 50f))
        assertTrue(!back.containsPoint(20f, 20f))
    }

    @Test
    fun multiHoleFillSurvivesRoundTrip() {
        val back = roundTrip(listOf(fill(listOf(outer, holeA, holeB))))
            .single() as DrawingPrimitive.FillRegionPrimitive
        assertEquals(3, back.contours.size)
        assertEquals(outer, back.contours[0])
        assertEquals(holeA, back.contours[1])
        assertEquals(holeB, back.contours[2])
        assertTrue(back.containsPoint(50f, 50f))
        assertTrue(!back.containsPoint(20f, 20f))
        assertTrue(!back.containsPoint(80f, 80f))
    }

    @Test
    fun serializedFormIsFillTypeWithNestedContours() {
        val sp = serializer().primitiveToSerializable(fill(listOf(outer, holeA)))
        assertEquals("fill", sp.type)
        val contours = sp.contours!!
        assertEquals(2, contours.size)
        assertEquals(4, contours[0].size)
        assertEquals(listOf(0f, 0f), contours[0][0])
        assertEquals(listOf(100f, 100f), contours[0][2])
        assertEquals(listOf(30f, 30f), contours[1][2])
    }

    @Test
    fun jsonPayloadKeepsContoursNesting() {
        val s = serializer()
        val doc = s.toDocument(
            primitives = listOf(fill(listOf(outer, holeA))),
            layers = listOf(Layer(id = 3, name = "填充层")),
            blockDefs = emptyList(), activeLayerId = 3, name = "t"
        )
        val json = s.toJson(doc)
        assertTrue("JSON 里必须有 contours 字段", json.contains("\"contours\""))
        assertTrue("类型标记是 fill", json.contains("\"type\":\"fill\""))
        // 两层嵌套：环列表 → 点列表 → 2 个 float
        val raw = gson.fromJson(json, SchedaDocument::class.java).primitives[0].contours!!
        assertEquals(2, raw.size)
        assertEquals(4, raw[0].size)
        assertEquals(2, raw[0][0].size)
    }

    @Test
    fun primitiveToSerializableThenBackIsIdentity() {
        val s = serializer()
        val original = fill(listOf(outer, holeA))
        val back = s.serializableToPrimitive(s.primitiveToSerializable(original))
                as DrawingPrimitive.FillRegionPrimitive
        assertEquals(original.contours, back.contours)
        assertEquals(original.color.toArgb(), back.color.toArgb())
        assertEquals(original.layerId, back.layerId)
    }

    @Test
    fun fillWithoutContoursIsDroppedOnLoad() {
        // 老文件/半截数据：type=fill 但没有 contours 字段 → 不是合法填充，丢弃而不是崩
        val legacy = SerializablePrimitive(
            type = "fill", layerId = 1, color = Color.Black.toArgb(), strokeWidth = 0f,
            lineType = LineType.SOLID.name, dashLength = 12f, gapLength = 8f,
            lineScaleFactor = 1f, contours = null
        )
        assertNull(serializer().serializableToPrimitive(legacy))
    }

    @Test
    fun degenerateFillWithShortRingsIsDroppedOnLoad() {
        // 所有环都 <3 点：构不成面积，加载时直接丢（toPrimitive 的守卫）
        val degenerate = fill(listOf(ring(0f to 0f, 10f to 0f), ring(5f to 5f)))
        assertTrue("序列化仍会写出数据", serializer().primitiveToSerializable(degenerate).contours!!.size == 2)
        assertTrue("但加载时被丢弃", roundTrip(listOf(degenerate)).isEmpty())
    }

    @Test
    fun emptyContoursFillIsDroppedOnLoad() {
        val empty = fill(emptyList())
        assertTrue("空 contours 序列化成空数组", serializer().primitiveToSerializable(empty).contours!!.isEmpty())
        assertTrue(roundTrip(listOf(empty)).isEmpty())
    }

    @Test
    fun fillKeepsPlaceAmongOtherPrimitives() {
        val line = DrawingPrimitive.LinePrimitive(
            startX = 0f, startY = 0f, endX = 10f, endY = 10f,
            color = Color.Black, strokeWidth = 2f, layerId = 1
        )
        val back = roundTrip(listOf(line, fill(listOf(outer, holeA, holeB))))
        assertEquals(2, back.size)
        assertTrue(back[0] is DrawingPrimitive.LinePrimitive)
        assertTrue(back[1] is DrawingPrimitive.FillRegionPrimitive)
    }
}
