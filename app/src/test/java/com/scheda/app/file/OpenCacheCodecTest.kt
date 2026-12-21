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
        assertEquals(9, decoded.primitives.size)
        assertEquals("A".repeat(70_000).length + "IMG数据".length, decoded.images.single().data.length)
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
    fun truncatedOrCorruptedPayloadIsRejected() {
        val bytes = OpenCacheCodec.encode(sampleData())
        assertThrows(IOException::class.java) {
            OpenCacheCodec.decode(bytes.copyOf(bytes.size - 1))
        }
        assertThrows(IOException::class.java) {
            OpenCacheCodec.decode(ByteArray(3))
        }
        val unknownTag = bytes.copyOf()
        // 第一个图元 tag 位于载荷最开头（大端 int）
        unknownTag[3] = 99
        assertThrows(IOException::class.java) {
            OpenCacheCodec.decode(unknownTag)
        }
    }
}
