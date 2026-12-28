package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.BlockDef
import com.scheda.app.model.Bounds
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.SerializableUndoHistory
import com.scheda.app.model.SerializableUndoSnapshotRef
import com.scheda.app.model.SnapPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** 二进制打开快照载荷：全部图元类型 + 文档字段 roundtrip，以及损坏载荷拒绝。 */
class OpenCacheCodecTest {

    private fun color(v: Long): Color = Color(v.toInt())

    private fun readIntBE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun writeIntBE(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun allPrimitives(): List<DrawingPrimitive> {
        val pureDash = LineStyle(LineType.DASHED, 15f, 6f)
        val lightning = LineStyle(LineType.LIGHTNING, 20f, 4f)
        return listOf(
            DrawingPrimitive.FreehandPath(
                points = listOf(Point2D(1f, 2f), Point2D(3.5f, -4.25f), Point2D(5f, 6f)),
                isClosed = true,
                color = color(0xFF112233),
                strokeWidth = 4f,
                layerId = 7,
                lineStyle = pureDash,
                lineScaleFactor = 1.25f,
                sharpCorners = setOf(0, 2)
            ),
            DrawingPrimitive.RectanglePrimitive(
                corners = listOf(
                    Point2D(10f, 20f), Point2D(110f, 20f),
                    Point2D(110f, 70f), Point2D(10f, 70f)
                ),
                rotation = 0.5f,
                color = color(0xFFFF0000),
                strokeWidth = 3f,
                layerId = 2,
                lineStyle = lightning,
                lineScaleFactor = 2f
            ),
            DrawingPrimitive.CirclePrimitive(
                centerX = -12.5f, centerY = 8.25f,
                endX = 88.75f, endY = 9.25f,
                rotation = -0.25f, rx = -50f, ry = 25f,
                color = color(0x8000FF00),
                strokeWidth = 2f,
                layerId = 3,
                lineStyle = pureDash,
                lineScaleFactor = 0.75f
            ),
            DrawingPrimitive.LinePrimitive(
                startX = 1.5f, startY = 2.5f, endX = 30f, endY = 40f,
                color = color(0xFF0000FF),
                strokeWidth = 5f,
                layerId = 4,
                lineStyle = lightning,
                lineScaleFactor = 1.1f
            ),
            DrawingPrimitive.NumberLabelPrimitive(
                value = 42,
                x = 100f, y = 200f,
                rotation = 1.2f, fontSize = 33f,
                color = color(0xFF00FFFF),
                strokeWidth = 6f,
                layerId = 5,
                horizontalOnly = true,
                circled = true,
                lineScaleFactor = 1.5f
            ),
            DrawingPrimitive.TextPrimitive(
                text = "图纸 Room-42 标注",
                x = -3f, y = 4f,
                rotation = 0.1f, fontSize = 44f,
                color = color(0xFFFF00FF),
                strokeWidth = 2.5f,
                layerId = 6,
                horizontalOnly = false,
                lineScaleFactor = 1.3f
            ),
            DrawingPrimitive.RangeLabelPrimitive(
                startValue = 10, endValue = 20,
                x = 7f, y = 8f,
                rotation = 0.3f, fontSize = 31f,
                arrowSpan = 2.5f,
                reversed = true,
                numbersFaceLeft = true,
                color = color(0xFF123456),
                strokeWidth = 3.5f,
                layerId = 8,
                horizontalOnly = false,
                lineScaleFactor = 1.4f
            ),
            DrawingPrimitive.BlockRefPrimitive(
                blockDefId = "block_abc",
                x = 50f, y = 60f,
                scale = 2.25f, rotation = -0.4f,
                color = color(0xFF654321),
                strokeWidth = 4.5f,
                layerId = 9,
                lineStyle = pureDash,
                snapPointIndex = 3,
                lineScaleFactor = 1.6f,
                flipX = true,
                flipY = false
            ),
            DrawingPrimitive.FillRegionPrimitive(
                contours = listOf(
                    listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f), Point2D(0f, 100f)),
                    listOf(Point2D(20f, 20f), Point2D(40f, 20f), Point2D(40f, 40f), Point2D(20f, 40f))
                ),
                color = color(0xFFABCDEF),
                strokeWidth = 0f,
                layerId = 10,
                lineStyle = lightning,
                lineScaleFactor = 1.7f
            ),
            DrawingPrimitive.ArcPrimitive(
                centerX = -22.5f, centerY = 33.75f,
                rx = 60f, ry = 24.5f,
                rotation = 0.35f, startAngle = 1.25f, sweepAngle = -2.5f,
                color = color(0xFF00AA55),
                strokeWidth = 3.25f,
                layerId = 11,
                lineStyle = pureDash,
                lineScaleFactor = 1.8f
            ),
            DrawingPrimitive.PolylinePrimitive(
                vertices = listOf(
                    Point2D(0f, 0f), Point2D(40f, -10f),
                    Point2D(60f, 25f), Point2D(10f, 30f)
                ),
                bulges = listOf(0.5f, 0f, -0.25f, 0f),
                isClosed = true,
                color = color(0xFF778899),
                strokeWidth = 2.75f,
                layerId = 12,
                lineStyle = pureDash,
                lineScaleFactor = 1.9f
            )
        )
    }

    private fun sampleData(): DocumentData {
        val longPayload = "IMG数据" + "A".repeat(70_000)
        val image = ReferenceImage(
            id = "img-1",
            data = longPayload,
            centerX = 12.5f, centerY = 13.5f,
            width = 400f, height = 300f,
            rotationDeg = 90f, alpha = 0.65f,
            layerId = 2, name = "参考底图",
            visible = false, pixelWidth = 2048, pixelHeight = 1536
        )
        val block = BlockDef(
            id = "block_abc",
            name = "图块甲",
            primitives = listOf(
                DrawingPrimitive.LinePrimitive(
                    startX = 0f, startY = 0f, endX = 100f, endY = 0f,
                    color = Color.Black, strokeWidth = 2f, layerId = 1
                ),
                DrawingPrimitive.NumberLabelPrimitive(
                    value = 0, x = 50f, y = 20f, color = Color.Black, strokeWidth = 2f, layerId = 1
                ),
                DrawingPrimitive.ArcPrimitive(
                    centerX = 20f, centerY = 10f,
                    rx = 15f, ry = 15f,
                    rotation = 0f, startAngle = 0.5f, sweepAngle = 1.75f,
                    color = Color.Black, strokeWidth = 2f, layerId = 1
                ),
                DrawingPrimitive.PolylinePrimitive(
                    vertices = listOf(Point2D(0f, 0f), Point2D(20f, 0f), Point2D(20f, 20f)),
                    bulges = listOf(0.4f, 0f, 0f),
                    isClosed = true,
                    color = Color.Black, strokeWidth = 2f, layerId = 1
                )
            ),
            snapPoints = listOf(SnapPoint(0f, 0f, "左端"), SnapPoint(100f, 0f, "右端")),
            bounds = Bounds(0f, 0f, 100f, 40f)
        )
        return DocumentData(
            primitives = allPrimitives(),
            layers = listOf(
                Layer(0, "图层0", color(0xFF000000), true, false),
                Layer(7, "标注层", color(0xFF00AAFF), false, true)
            ),
            blockDefs = listOf(block),
            activeLayerId = 7,
            canvasOffsetX = -123.5f,
            canvasOffsetY = 456.25f,
            canvasScale = 2.75f,
            numberHorizontal = false,
            numberCircled = true,
            textHorizontal = false,
            rangeHorizontal = false,
            rangeReversed = true,
            rangeNumbersFaceLeft = true,
            defaultArrowSpan = 2.5f,
            strokeWidth = 7.5f,
            globalLineScale = 1.75f,
            numberStart = 10,
            rangeStart = 11,
            rangeEnd = 22,
            rangeLastEnd = 21,
            undoHistory = null,
            undoHistoryV2 = null,
            images = listOf(image)
        )
    }

    @Test
    fun allPrimitiveTypesAndDocumentFieldsRoundTrip() {
        val original = sampleData()
        // 历史不进入二进制快照载荷，即使调用方传了也要被忽略
        val withHistory = original.copy(
            undoHistoryV2 = SerializableUndoHistory(
                snapshots = listOf(SerializableUndoSnapshotRef())
            )
        )
        val decoded = OpenCacheCodec.decode(OpenCacheCodec.encode(withHistory))
        assertEquals(original, decoded)
        assertNull(decoded.undoHistory)
        assertNull(decoded.undoHistoryV2)
        assertEquals(11, decoded.primitives.size)
        assertEquals("A".repeat(70_000).length + "IMG数据".length, decoded.images.single().data.length)
        // 块内多段线也走 tag 11 往返
        assertEquals(4, decoded.blockDefs.single().primitives.size)
    }

    @Test
    fun arcRoundTripsWithoutTouchingExistingTags() {
        // 只追加 tag=10：旧 tag 1..9 的字节顺序不变，旧缓存（仅 1..9）仍按原顺序可读
        val arc = DrawingPrimitive.ArcPrimitive(
            centerX = 1.5f, centerY = -2.5f,
            rx = 40f, ry = 20f,
            rotation = -0.75f, startAngle = 5.5f, sweepAngle = 3.25f,
            color = color(0xFF336699),
            strokeWidth = 4f,
            layerId = 6,
            lineStyle = LineStyle(LineType.LIGHTNING, 20f, 4f),
            lineScaleFactor = 0.9f
        )
        val decoded = OpenCacheCodec.decode(
            OpenCacheCodec.encode(
                DocumentData(
                    primitives = listOf(arc),
                    layers = emptyList(),
                    blockDefs = emptyList(),
                    activeLayerId = 0
                )
            )
        )
        assertEquals(listOf<DrawingPrimitive>(arc), decoded.primitives)
        // 载荷第一个 int 是图元数量，第二个 int 是 tag：必须追加为 10 而不是复用旧 tag
        val bytes = OpenCacheCodec.encode(
            DocumentData(
                primitives = listOf(arc),
                layers = emptyList(),
                blockDefs = emptyList(),
                activeLayerId = 0
            )
        )
        val tag = ((bytes[4].toInt() and 0xFF) shl 24) or
            ((bytes[5].toInt() and 0xFF) shl 16) or
            ((bytes[6].toInt() and 0xFF) shl 8) or
            (bytes[7].toInt() and 0xFF)
        assertEquals(10, tag)
    }

    @Test
    fun nullableDocumentVariablesRoundTripAsNull() {
        val original = DocumentData(
            primitives = emptyList(),
            layers = emptyList(),
            blockDefs = emptyList(),
            activeLayerId = 0,
            strokeWidth = null,
            globalLineScale = null,
            numberStart = null,
            rangeStart = null,
            rangeEnd = null,
            rangeLastEnd = null,
            images = emptyList()
        )
        assertEquals(original, OpenCacheCodec.decode(OpenCacheCodec.encode(original)))
    }

    @Test
    fun polylineRoundTripsWithTagElevenWithoutTouchingExistingTags() {
        // 只追加 tag=11：既有 1..10 字节布局不变，旧程序读 tag 11 抛 unknown → 回退 JSON
        val polyline = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(40f, -10f), Point2D(60f, 25f)),
            bulges = listOf(0.5f, -0.25f, 0f),
            isClosed = false,
            color = color(0xFF225588),
            strokeWidth = 3.5f,
            layerId = 5,
            lineStyle = LineStyle(LineType.DASHED, 15f, 6f),
            lineScaleFactor = 1.2f
        )
        val data = DocumentData(
            primitives = listOf(polyline),
            layers = emptyList(),
            blockDefs = emptyList(),
            activeLayerId = 0
        )
        val bytes = OpenCacheCodec.encode(data)
        assertEquals(data, OpenCacheCodec.decode(bytes))
        // 载荷第一个 int 是图元数量，第二个 int 是 tag：polyline 必须追加为 11（大端）
        assertEquals(1, readIntBE(bytes, 0))
        assertEquals(11, readIntBE(bytes, 4))
    }

    @Test
    fun corruptedPolylinePayloadIsRejected() {
        val polyline = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(5f, 0f), Point2D(5f, 5f)),
            bulges = listOf(0.25f, 0.5f, 0f),
            isClosed = false,
            color = color(0xFF336699),
            strokeWidth = 2f,
            layerId = 1
        )
        val data = DocumentData(
            primitives = listOf(polyline),
            layers = emptyList(),
            blockDefs = emptyList(),
            activeLayerId = 0
        )
        // 单条多段线载荷布局（大端）：[0..3] 图元数，[4..7] tag，
        // [8..35] base+lineStyle(28 字节)，[36..39] 点数，[40..63] 3 个点，
        // [64] isClosed，[65..68] bulgeCount，[69..80] 3 个 bulge。
        val template = OpenCacheCodec.encode(data)
        assertEquals(11, readIntBE(template, 4))
        assertEquals(3, readIntBE(template, 36))
        assertEquals(1, OpenCacheCodec.decode(template).primitives.size)

        // bulge 数量与顶点数量不符
        val mismatch = template.copyOf()
        writeIntBE(mismatch, 65, 4)
        assertThrows(IOException::class.java) { OpenCacheCodec.decode(mismatch) }

        // 非有限顶点
        val nonFiniteVertex = template.copyOf()
        writeIntBE(nonFiniteVertex, 40, Float.NaN.toRawBits())
        assertThrows(IOException::class.java) { OpenCacheCodec.decode(nonFiniteVertex) }

        // 非有限 bulge
        val nonFiniteBulge = template.copyOf()
        writeIntBE(nonFiniteBulge, 69, Float.POSITIVE_INFINITY.toRawBits())
        assertThrows(IOException::class.java) { OpenCacheCodec.decode(nonFiniteBulge) }

        // 顶点不足两个
        val singleVertex = data.copy(
            primitives = listOf(
                polyline.copy(
                    vertices = listOf(Point2D(1f, 2f)),
                    bulges = listOf(0f)
                )
            )
        )
        assertThrows(IOException::class.java) {
            OpenCacheCodec.decode(OpenCacheCodec.encode(singleVertex))
        }
    }

    @Test
    fun truncatedOrCorruptedPayloadIsRejected() {
        val bytes = OpenCacheCodec.encode(sampleData())
        assertThrows(IOException::class.java) {
            OpenCacheCodec.decode(bytes.copyOf(bytes.size - 1))
        }
        assertThrows(IOException::class.java) {
            OpenCacheCodec.decode(ByteArray(3))
        }
        val unknownTag = bytes.copyOf()
        // 第一个图元 tag 位于偏移 4（大端 int），把低字节改成未知 tag 99
        unknownTag[7] = 99
        assertThrows(IOException::class.java) {
            OpenCacheCodec.decode(unknownTag)
        }
    }
}
