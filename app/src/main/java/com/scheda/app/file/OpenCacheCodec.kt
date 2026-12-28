package com.scheda.app.file

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.scheda.app.model.BlockDef
import com.scheda.app.model.Bounds
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.SnapPoint
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * 打开用二进制快照的载荷编解码。
 *
 * 只编码恢复画布所需的文档本体（图元 / 图层 / 块定义 / 参考图 / 文档变量 / 视口），
 * 不包含撤销历史。全部字段按固定顺序写原始值，供 [OpenCacheStore] 读写。
 */
object OpenCacheCodec {
    private const val PRIMITIVE_FREEHAND = 1
    private const val PRIMITIVE_RECTANGLE = 2
    private const val PRIMITIVE_CIRCLE = 3
    private const val PRIMITIVE_LINE = 4
    private const val PRIMITIVE_NUMBER = 5
    private const val PRIMITIVE_TEXT = 6
    private const val PRIMITIVE_RANGE = 7
    private const val PRIMITIVE_BLOCK_REF = 8
    private const val PRIMITIVE_FILL = 9
    private const val PRIMITIVE_ARC = 10
    private const val PRIMITIVE_POLYLINE = 11

    fun encode(data: DocumentData): ByteArray {
        val out = ByteWriter()
        out.writePrimitives(data.primitives)
        out.writeLayers(data.layers)
        out.writeBlockDefs(data.blockDefs)
        out.writeImages(data.images)
        out.writeDocumentFields(data)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): DocumentData {
        val reader = ByteReader(bytes)
        val primitives = reader.readPrimitives()
        val layers = reader.readLayers()
        val blockDefs = reader.readBlockDefs()
        val images = reader.readImages()
        val data = reader.readDocumentFields(primitives, layers, blockDefs, images)
        reader.ensureFullyConsumed()
        return data
    }

    // ─── writer ─────────────────────────────────────────────

    private class ByteWriter {
        private val bytes = ByteArrayOutputStream()
        private val out = DataOutputStream(bytes)

        fun writeInt(v: Int) = out.writeInt(v)
        fun writeLong(v: Long) = out.writeLong(v)
        fun writeFloat(v: Float) = out.writeFloat(v)
        fun writeBoolean(v: Boolean) = out.writeBoolean(v)
        fun writeString(v: String) {
            val utf = v.toByteArray(Charsets.UTF_8)
            out.writeInt(utf.size)
            out.write(utf)
        }
        fun writeNullableFloat(v: Float?) {
            if (v == null) out.writeBoolean(false) else {
                out.writeBoolean(true)
                out.writeFloat(v)
            }
        }
        fun writeNullableInt(v: Int?) {
            if (v == null) out.writeBoolean(false) else {
                out.writeBoolean(true)
                out.writeInt(v)
            }
        }
        fun writePoints(points: List<Point2D>) {
            out.writeInt(points.size)
            for (p in points) {
                out.writeFloat(p.x)
                out.writeFloat(p.y)
            }
        }
        fun writeRings(rings: List<List<Point2D>>) {
            out.writeInt(rings.size)
            for (ring in rings) writePoints(ring)
        }
        fun writeLineStyle(ls: LineStyle) {
            out.writeInt(ls.type.ordinal)
            out.writeFloat(ls.dashLength)
            out.writeFloat(ls.gapLength)
        }
        fun writeBaseWithLineStyle(p: DrawingPrimitive) {
            out.writeInt(p.color.toArgb())
            out.writeFloat(p.strokeWidth)
            out.writeInt(p.layerId)
            out.writeFloat(p.lineScaleFactor)
            writeLineStyle(p.lineStyle)
        }
        fun writeBaseWithoutLineStyle(p: DrawingPrimitive) {
            out.writeInt(p.color.toArgb())
            out.writeFloat(p.strokeWidth)
            out.writeInt(p.layerId)
            out.writeFloat(p.lineScaleFactor)
        }
        fun writePrimitives(list: List<DrawingPrimitive>) {
            out.writeInt(list.size)
            for (p in list) writePrimitive(p)
        }
        private fun writePrimitive(p: DrawingPrimitive) {
            when (p) {
                is DrawingPrimitive.FreehandPath -> {
                    out.writeInt(PRIMITIVE_FREEHAND)
                    writeBaseWithLineStyle(p)
                    writePoints(p.points)
                    out.writeBoolean(p.isClosed)
                    out.writeInt(p.sharpCorners.size)
                    for (idx in p.sharpCorners) out.writeInt(idx)
                }
                is DrawingPrimitive.RectanglePrimitive -> {
                    out.writeInt(PRIMITIVE_RECTANGLE)
                    writeBaseWithLineStyle(p)
                    writePoints(p.corners)
                    out.writeFloat(p.rotation)
                }
                is DrawingPrimitive.CirclePrimitive -> {
                    out.writeInt(PRIMITIVE_CIRCLE)
                    writeBaseWithLineStyle(p)
                    out.writeFloat(p.centerX)
                    out.writeFloat(p.centerY)
                    out.writeFloat(p.endX)
                    out.writeFloat(p.endY)
                    out.writeFloat(p.rotation)
                    out.writeFloat(p.rx)
                    out.writeFloat(p.ry)
                }
                is DrawingPrimitive.LinePrimitive -> {
                    out.writeInt(PRIMITIVE_LINE)
                    writeBaseWithLineStyle(p)
                    out.writeFloat(p.startX)
                    out.writeFloat(p.startY)
                    out.writeFloat(p.endX)
                    out.writeFloat(p.endY)
                }
                is DrawingPrimitive.NumberLabelPrimitive -> {
                    out.writeInt(PRIMITIVE_NUMBER)
                    writeBaseWithoutLineStyle(p)
                    out.writeInt(p.value)
                    out.writeFloat(p.x)
                    out.writeFloat(p.y)
                    out.writeFloat(p.rotation)
                    out.writeFloat(p.fontSize)
                    out.writeBoolean(p.horizontalOnly)
                    out.writeBoolean(p.circled)
                }
                is DrawingPrimitive.TextPrimitive -> {
                    out.writeInt(PRIMITIVE_TEXT)
                    writeBaseWithoutLineStyle(p)
                    writeString(p.text)
                    out.writeFloat(p.x)
                    out.writeFloat(p.y)
                    out.writeFloat(p.rotation)
                    out.writeFloat(p.fontSize)
                    out.writeBoolean(p.horizontalOnly)
                }
                is DrawingPrimitive.RangeLabelPrimitive -> {
                    out.writeInt(PRIMITIVE_RANGE)
                    writeBaseWithoutLineStyle(p)
                    out.writeInt(p.startValue)
                    out.writeInt(p.endValue)
                    out.writeFloat(p.x)
                    out.writeFloat(p.y)
                    out.writeFloat(p.rotation)
                    out.writeFloat(p.fontSize)
                    out.writeFloat(p.arrowSpan)
                    out.writeBoolean(p.reversed)
                    out.writeBoolean(p.numbersFaceLeft)
                    out.writeBoolean(p.horizontalOnly)
                }
                is DrawingPrimitive.BlockRefPrimitive -> {
                    out.writeInt(PRIMITIVE_BLOCK_REF)
                    writeBaseWithLineStyle(p)
                    writeString(p.blockDefId)
                    out.writeFloat(p.x)
                    out.writeFloat(p.y)
                    out.writeFloat(p.scale)
                    out.writeFloat(p.rotation)
                    out.writeInt(p.snapPointIndex)
                    out.writeBoolean(p.flipX)
                    out.writeBoolean(p.flipY)
                }
                is DrawingPrimitive.FillRegionPrimitive -> {
                    out.writeInt(PRIMITIVE_FILL)
                    writeBaseWithLineStyle(p)
                    writeRings(p.contours)
                }
                is DrawingPrimitive.ArcPrimitive -> {
                    out.writeInt(PRIMITIVE_ARC)
                    writeBaseWithLineStyle(p)
                    out.writeFloat(p.centerX)
                    out.writeFloat(p.centerY)
                    out.writeFloat(p.rx)
                    out.writeFloat(p.ry)
                    out.writeFloat(p.rotation)
                    out.writeFloat(p.startAngle)
                    out.writeFloat(p.sweepAngle)
                }
                is DrawingPrimitive.PolylinePrimitive -> {
                    out.writeInt(PRIMITIVE_POLYLINE)
                    writeBaseWithLineStyle(p)
                    writePoints(p.vertices)
                    out.writeBoolean(p.isClosed)
                    out.writeInt(p.bulges.size)
                    for (b in p.bulges) out.writeFloat(b)
                }
            }
        }
        fun writeLayers(layers: List<Layer>) {
            out.writeInt(layers.size)
            for (l in layers) {
                out.writeInt(l.id)
                writeString(l.name)
                out.writeInt(l.color.toArgb())
                out.writeBoolean(l.isVisible)
                out.writeBoolean(l.isLocked)
            }
        }
        fun writeBlockDefs(blocks: List<BlockDef>) {
            out.writeInt(blocks.size)
            for (b in blocks) {
                writeString(b.id)
                writeString(b.name)
                writePrimitives(b.primitives)
                out.writeInt(b.snapPoints.size)
                for (s in b.snapPoints) {
                    out.writeFloat(s.x)
                    out.writeFloat(s.y)
                    writeString(s.label)
                }
                val bounds = b.bounds
                if (bounds == null) out.writeBoolean(false) else {
                    out.writeBoolean(true)
                    out.writeFloat(bounds.minX)
                    out.writeFloat(bounds.minY)
                    out.writeFloat(bounds.maxX)
                    out.writeFloat(bounds.maxY)
                }
            }
        }
        fun writeImages(images: List<ReferenceImage>) {
            out.writeInt(images.size)
            for (img in images) {
                writeString(img.id)
                writeString(img.data)
                out.writeFloat(img.centerX)
                out.writeFloat(img.centerY)
                out.writeFloat(img.width)
                out.writeFloat(img.height)
                out.writeFloat(img.rotationDeg)
                out.writeFloat(img.alpha)
                out.writeInt(img.layerId)
                writeString(img.name)
                out.writeBoolean(img.visible)
                out.writeInt(img.pixelWidth)
                out.writeInt(img.pixelHeight)
            }
        }
        fun writeDocumentFields(data: DocumentData) {
            out.writeInt(data.activeLayerId)
            out.writeFloat(data.canvasOffsetX)
            out.writeFloat(data.canvasOffsetY)
            out.writeFloat(data.canvasScale)
            out.writeBoolean(data.numberHorizontal)
            out.writeBoolean(data.numberCircled)
            out.writeBoolean(data.textHorizontal)
            out.writeBoolean(data.rangeHorizontal)
            out.writeBoolean(data.rangeReversed)
            out.writeBoolean(data.rangeNumbersFaceLeft)
            out.writeFloat(data.defaultArrowSpan)
            writeNullableFloat(data.strokeWidth)
            writeNullableFloat(data.globalLineScale)
            writeNullableInt(data.numberStart)
            writeNullableInt(data.rangeStart)
            writeNullableInt(data.rangeEnd)
            writeNullableInt(data.rangeLastEnd)
        }
        fun toByteArray(): ByteArray {
            out.flush()
            return bytes.toByteArray()
        }
    }

    // ─── reader ─────────────────────────────────────────────

    private class ByteReader(private val bytes: ByteArray) {
        private var pos = 0

        private fun remaining(): Int = bytes.size - pos
        private fun need(count: Int) {
            if (count < 0 || count > remaining()) throw IOException("cache truncated")
        }
        private fun readIntRaw(): Int {
            need(4)
            val v = ((bytes[pos].toInt() and 0xFF) shl 24) or
                ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            return v
        }
        fun readInt(): Int = readIntRaw()
        fun readLong(): Long {
            val hi = readIntRaw().toLong() and 0xFFFFFFFFL
            val lo = readIntRaw().toLong() and 0xFFFFFFFFL
            return (hi shl 32) or lo
        }
        fun readFloat(): Float = java.lang.Float.intBitsToFloat(readIntRaw())
        fun readBoolean(): Boolean {
            need(1)
            val b = bytes[pos++].toInt() and 0xFF
            if (b != 0 && b != 1) throw IOException("bad boolean")
            return b == 1
        }
        fun readString(): String {
            val len = readIntRaw()
            need(len)
            val s = String(bytes, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }
        fun readCount(minBytesPerItem: Int): Int {
            val count = readIntRaw()
            if (count < 0) throw IOException("bad count")
            if (minBytesPerItem > 0 && count.toLong() * minBytesPerItem > remaining().toLong()) {
                throw IOException("cache count too large")
            }
            return count
        }
        fun readNullableFloat(): Float? = if (readBoolean()) readFloat() else null
        fun readNullableInt(): Int? = if (readBoolean()) readInt() else null
        fun readPoints(): List<Point2D> {
            val count = readCount(8)
            return ArrayList<Point2D>(count).apply {
                repeat(count) { add(Point2D(readFloat(), readFloat())) }
            }
        }
        fun readRings(): List<List<Point2D>> {
            val count = readCount(4)
            return ArrayList<List<Point2D>>(count).apply {
                repeat(count) { add(readPoints()) }
            }
        }
        fun readLineStyle(): LineStyle {
            val ordinal = readIntRaw()
            val types = LineType.values()
            if (ordinal !in types.indices) throw IOException("bad line type")
            return LineStyle(types[ordinal], readFloat(), readFloat())
        }
        private fun readColor(): Color = Color(readIntRaw())
        fun readPrimitives(): List<DrawingPrimitive> {
            val count = readCount(2)
            return ArrayList<DrawingPrimitive>(count).apply {
                repeat(count) { add(readPrimitive()) }
            }
        }
        private fun readPrimitive(): DrawingPrimitive {
            val tag = readIntRaw()
            return when (tag) {
                PRIMITIVE_FREEHAND -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    val pts = readPoints()
                    val closed = readBoolean()
                    val sharpCount = readCount(4)
                    val sharp = HashSet<Int>(sharpCount)
                    repeat(sharpCount) { sharp.add(readIntRaw()) }
                    DrawingPrimitive.FreehandPath(
                        points = pts, isClosed = closed, color = color, strokeWidth = sw,
                        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf,
                        sharpCorners = sharp
                    )
                }
                PRIMITIVE_RECTANGLE -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    val corners = readPoints()
                    val rotation = readFloat()
                    DrawingPrimitive.RectanglePrimitive(
                        corners = corners, rotation = rotation, color = color, strokeWidth = sw,
                        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_CIRCLE -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    DrawingPrimitive.CirclePrimitive(
                        centerX = readFloat(), centerY = readFloat(),
                        endX = readFloat(), endY = readFloat(),
                        rotation = readFloat(), rx = readFloat(), ry = readFloat(),
                        color = color, strokeWidth = sw, layerId = layerId,
                        lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_LINE -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    DrawingPrimitive.LinePrimitive(
                        startX = readFloat(), startY = readFloat(),
                        endX = readFloat(), endY = readFloat(),
                        color = color, strokeWidth = sw, layerId = layerId,
                        lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_NUMBER -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    DrawingPrimitive.NumberLabelPrimitive(
                        value = readIntRaw(), x = readFloat(), y = readFloat(),
                        rotation = readFloat(), fontSize = readFloat(),
                        color = color, strokeWidth = sw, layerId = layerId,
                        horizontalOnly = readBoolean(), circled = readBoolean(),
                        lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_TEXT -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    DrawingPrimitive.TextPrimitive(
                        text = readString(), x = readFloat(), y = readFloat(),
                        rotation = readFloat(), fontSize = readFloat(),
                        color = color, strokeWidth = sw, layerId = layerId,
                        horizontalOnly = readBoolean(), lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_RANGE -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    DrawingPrimitive.RangeLabelPrimitive(
                        startValue = readIntRaw(), endValue = readIntRaw(),
                        x = readFloat(), y = readFloat(), rotation = readFloat(),
                        fontSize = readFloat(), arrowSpan = readFloat(),
                        reversed = readBoolean(), numbersFaceLeft = readBoolean(),
                        color = color, strokeWidth = sw, layerId = layerId,
                        horizontalOnly = readBoolean(), lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_BLOCK_REF -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    DrawingPrimitive.BlockRefPrimitive(
                        blockDefId = readString(), x = readFloat(), y = readFloat(),
                        scale = readFloat(), rotation = readFloat(),
                        color = color, strokeWidth = sw, layerId = layerId,
                        lineStyle = lineStyle, snapPointIndex = readIntRaw(),
                        lineScaleFactor = lsf, flipX = readBoolean(), flipY = readBoolean()
                    )
                }
                PRIMITIVE_FILL -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    DrawingPrimitive.FillRegionPrimitive(
                        contours = readRings(), color = color, strokeWidth = sw,
                        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_ARC -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    DrawingPrimitive.ArcPrimitive(
                        centerX = readFloat(), centerY = readFloat(),
                        rx = readFloat(), ry = readFloat(),
                        rotation = readFloat(), startAngle = readFloat(), sweepAngle = readFloat(),
                        color = color, strokeWidth = sw, layerId = layerId,
                        lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                }
                PRIMITIVE_POLYLINE -> {
                    val color = readColor()
                    val sw = readFloat()
                    val layerId = readIntRaw()
                    val lsf = readFloat()
                    val lineStyle = readLineStyle()
                    val pts = readPoints()
                    val closed = readBoolean()
                    val bulgeCount = readCount(4)
                    if (pts.size < 2) throw IOException("polyline needs at least two vertices")
                    if (pts.any { !it.x.isFinite() || !it.y.isFinite() }) {
                        throw IOException("non-finite polyline vertex")
                    }
                    if (bulgeCount != pts.size) throw IOException("polyline bulge count mismatch")
                    val bulges = ArrayList<Float>(bulgeCount)
                    repeat(bulgeCount) {
                        val b = readFloat()
                        if (!b.isFinite()) throw IOException("non-finite polyline bulge")
                        bulges.add(b)
                    }
                    DrawingPrimitive.PolylinePrimitive(
                        vertices = pts, bulges = bulges, isClosed = closed,
                        color = color, strokeWidth = sw, layerId = layerId,
                        lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                }
                else -> throw IOException("unknown primitive tag $tag")
            }
        }
        fun readLayers(): List<Layer> {
            val count = readCount(10)
            return ArrayList<Layer>(count).apply {
                repeat(count) {
                    add(Layer(
                        id = readIntRaw(), name = readString(), color = readColor(),
                        isVisible = readBoolean(), isLocked = readBoolean()
                    ))
                }
            }
        }
        fun readBlockDefs(): List<BlockDef> {
            val count = readCount(4)
            return ArrayList<BlockDef>(count).apply {
                repeat(count) {
                    val id = readString()
                    val name = readString()
                    val prims = readPrimitives()
                    val snapCount = readCount(9)
                    val snaps = ArrayList<SnapPoint>(snapCount).apply {
                        repeat(snapCount) { add(SnapPoint(readFloat(), readFloat(), readString())) }
                    }
                    val bounds = if (readBoolean()) {
                        Bounds(readFloat(), readFloat(), readFloat(), readFloat())
                    } else null
                    add(BlockDef(id, name, prims, snaps, bounds))
                }
            }
        }
        fun readImages(): List<ReferenceImage> {
            val count = readCount(20)
            return ArrayList<ReferenceImage>(count).apply {
                repeat(count) {
                    add(ReferenceImage(
                        id = readString(), data = readString(),
                        centerX = readFloat(), centerY = readFloat(),
                        width = readFloat(), height = readFloat(),
                        rotationDeg = readFloat(), alpha = readFloat(),
                        layerId = readIntRaw(), name = readString(),
                        visible = readBoolean(), pixelWidth = readIntRaw(), pixelHeight = readIntRaw()
                    ))
                }
            }
        }
        fun readDocumentFields(
            primitives: List<DrawingPrimitive>,
            layers: List<Layer>,
            blockDefs: List<BlockDef>,
            images: List<ReferenceImage>
        ): DocumentData {
            val activeLayerId = readIntRaw()
            val canvasOffsetX = readFloat()
            val canvasOffsetY = readFloat()
            val canvasScale = readFloat()
            val numberHorizontal = readBoolean()
            val numberCircled = readBoolean()
            val textHorizontal = readBoolean()
            val rangeHorizontal = readBoolean()
            val rangeReversed = readBoolean()
            val rangeNumbersFaceLeft = readBoolean()
            val defaultArrowSpan = readFloat()
            val strokeWidth = readNullableFloat()
            val globalLineScale = readNullableFloat()
            val numberStart = readNullableInt()
            val rangeStart = readNullableInt()
            val rangeEnd = readNullableInt()
            val rangeLastEnd = readNullableInt()
            return DocumentData(
                primitives = primitives,
                layers = layers,
                blockDefs = blockDefs,
                activeLayerId = activeLayerId,
                canvasOffsetX = canvasOffsetX,
                canvasOffsetY = canvasOffsetY,
                canvasScale = canvasScale,
                numberHorizontal = numberHorizontal,
                numberCircled = numberCircled,
                textHorizontal = textHorizontal,
                rangeHorizontal = rangeHorizontal,
                rangeReversed = rangeReversed,
                rangeNumbersFaceLeft = rangeNumbersFaceLeft,
                defaultArrowSpan = defaultArrowSpan,
                strokeWidth = strokeWidth,
                globalLineScale = globalLineScale,
                numberStart = numberStart,
                rangeStart = rangeStart,
                rangeEnd = rangeEnd,
                rangeLastEnd = rangeLastEnd,
                undoHistory = null,
                undoHistoryV2 = null,
                images = images
            )
        }
        fun ensureFullyConsumed() {
            if (pos != bytes.size) throw IOException("cache trailing bytes")
        }
    }
}
