package com.scheda.app.file

import android.content.Context
import com.google.gson.Gson
import com.scheda.app.model.FONT_WORLD_MAX_ABS
import com.scheda.app.model.*
import com.scheda.app.model.DrawingPrimitive.*
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Scheda 文档序列化工具。
 *
 * SchedaDocument (data class) ↔ JSON
 * 每 commit 一笔即时存 .recovery。
 */
class SchedaSerializer(private val context: Context) {

    private val gson = Gson()

    fun toJson(doc: SchedaDocument): String = gson.toJson(doc)

    // ═══════════════════════════════════════════════════════
    //  内部数据 ↔ SchedaDocument (可序列化)
    // ═══════════════════════════════════════════════════════

    fun toDocument(
        primitives: List<DrawingPrimitive>,
        layers: List<Layer>,
        blockDefs: List<BlockDef>,
        activeLayerId: Int,
        name: String,
        canvasOffsetX: Float = 0f,
        canvasOffsetY: Float = 0f,
        canvasScale: Float = 1f,
        numberHorizontal: Boolean = true,
        numberCircled: Boolean = false,
        textHorizontal: Boolean = true,
        rangeHorizontal: Boolean = true,
        rangeReversed: Boolean = false,
        rangeNumbersFaceLeft: Boolean = false,
        defaultArrowSpan: Float = 1f,
        strokeWidth: Float? = null,
        globalLineScale: Float? = null,
        numberStart: Int? = null,
        rangeStart: Int? = null,
        rangeEnd: Int? = null,
        rangeLastEnd: Int? = null,
        undoHistoryV2: SerializableUndoHistory? = null,
        images: List<ReferenceImage> = emptyList()
    ): SchedaDocument {
        return SchedaDocument(
            version = 8,
            name = name,
            primitives = primitives.map { it.toSerializable() },
            layers = layers.map { it.toSerializable() },
            blockDefs = blockDefs.map { it.toSerializable() },
            activeLayerId = activeLayerId,
            currentTool = "FREEHAND",
            updatedAt = System.currentTimeMillis(),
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
            undoHistoryV2 = undoHistoryV2,
            images = images.ifEmpty { null }
        )
    }

    fun fromDocument(doc: SchedaDocument): DocumentData {
        // 旧图纸的参考图没有 11-04 新增的 name/visible 字段：Gson 不走构造函数，
        // 缺字段读出来是 null / false（Kotlin 默认值不生效），这里统一补正。
        val images = doc.images?.map { it.normalized() } ?: emptyList()
        @Suppress("UNCHECKED_CAST")
        val undoHistoryV2 = doc.undoHistoryV2?.let { h ->
            h.copy(imagePool = (h.imagePool as List<ReferenceImage?>).mapNotNull { it?.normalized() })
        }
        return DocumentData(
            primitives = doc.primitives.mapNotNull { it.toPrimitive() },
            layers = doc.layers.map { it.toLayer() },
            blockDefs = doc.blockDefs.map { it.toBlockDef() },
            activeLayerId = doc.activeLayerId,
            canvasOffsetX = doc.canvasOffsetX,
            canvasOffsetY = doc.canvasOffsetY,
            canvasScale = doc.canvasScale,
            numberHorizontal = doc.numberHorizontal,
            numberCircled = doc.numberCircled,
            textHorizontal = doc.textHorizontal,
            rangeHorizontal = doc.rangeHorizontal,
            rangeReversed = doc.rangeReversed,
            rangeNumbersFaceLeft = doc.rangeNumbersFaceLeft,
            defaultArrowSpan = doc.defaultArrowSpan,
            strokeWidth = doc.strokeWidth,
            globalLineScale = doc.globalLineScale,
            numberStart = doc.numberStart,
            rangeStart = doc.rangeStart,
            rangeEnd = doc.rangeEnd,
            rangeLastEnd = doc.rangeLastEnd,
            undoHistory = doc.undoHistory,
            undoHistoryV2 = undoHistoryV2,
            images = images
        )
    }

    // ═══════════════════════════════════════════════════════
    //  序列化转换扩展
    // ═══════════════════════════════════════════════════════

    private fun DrawingPrimitive.toSerializable(): SerializablePrimitive {
        val base = SerializablePrimitive(
            type = "",
            layerId = layerId,
            color = color.toArgb(),
            strokeWidth = strokeWidth,
            lineType = lineStyle.type.name,
            dashLength = lineStyle.dashLength,
            gapLength = lineStyle.gapLength,
            lineScaleFactor = lineScaleFactor
        )
        return when (this) {
            is FreehandPath -> base.copy(
                type = "freehand",
                points = points.map { listOf(it.x, it.y) },
                isClosed = isClosed,
                sharpCorners = sharpCorners.toList()
            )
            is RectanglePrimitive -> base.copy(
                type = "rectangle",
                corners = corners.map { listOf(it.x, it.y) },
                rotation = rotation
            )
            is CirclePrimitive -> base.copy(
                type = "circle",
                centerX = centerX, centerY = centerY,
                endX = endX, endY = endY,
                rotation = rotation,
                circleRx = rx, circleRy = ry
            )
            is ArcPrimitive -> base.copy(
                type = "arc",
                centerX = centerX, centerY = centerY,
                rotation = rotation,
                circleRx = rx, circleRy = ry,
                startAngle = startAngle, sweepAngle = sweepAngle
            )
            is PolylinePrimitive -> base.copy(
                type = "polyline",
                points = vertices.map { listOf(it.x, it.y) },
                isClosed = isClosed,
                bulges = bulges
            )
            is LinePrimitive -> base.copy(
                type = "line",
                startX = startX, startY = startY,
                endX = endX, endY = endY
            )
            is NumberLabelPrimitive -> base.copy(
                type = "number",
                value = value,
                x = x, y = y,
                rotation = rotation,
                fontSize = fontSize,
                horizontalOnly = horizontalOnly,
                circled = circled
            )
            is DrawingPrimitive.TextPrimitive -> base.copy(
                type = "text",
                text = text,
                x = x, y = y,
                rotation = rotation,
                fontSize = fontSize,
                horizontalOnly = horizontalOnly
            )
            is DrawingPrimitive.RangeLabelPrimitive -> base.copy(
                type = "range",
                value = startValue,
                endValue = endValue,
                x = x, y = y,
                rotation = rotation,
                fontSize = fontSize,
                horizontalOnly = horizontalOnly,
                scale = arrowSpan,
                reversed = reversed,
                numbersFaceLeft = numbersFaceLeft
            )
            is DrawingPrimitive.BlockRefPrimitive -> base.copy(
                type = "blockRef",
                blockDefId = blockDefId,
                x = x, y = y,
                scale = scale,
                rotation = rotation,
                snapPointIndex = snapPointIndex,
                flipX = flipX,
                flipY = flipY
            )
            is DrawingPrimitive.FillRegionPrimitive -> base.copy(
                type = "fill",
                contours = contours.map { ring -> ring.map { listOf(it.x, it.y) } }
            )
        }
    }

    private fun SerializablePrimitive.toPrimitive(): DrawingPrimitive? {
        val lineStyle = LineStyle(
            type = try { LineType.valueOf(lineType) } catch (_: Exception) { LineType.SOLID },
            dashLength = dashLength ?: 12f,
            gapLength = gapLength ?: 8f
        )
        val color = androidx.compose.ui.graphics.Color(color)
        val lsf = lineScaleFactor ?: 1f
        return when (type) {
            "freehand" -> FreehandPath(
                points = points?.map { Point2D(it[0], it[1]) } ?: emptyList(),
                isClosed = isClosed ?: false,
                color = color, strokeWidth = strokeWidth,
                layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf,
                sharpCorners = sharpCorners?.toSet() ?: emptySet()
            )
            "rectangle" -> {
                val c = corners
                if (c != null && c.size == 4) {
                    RectanglePrimitive(
                        corners = c.map { Point2D(it[0], it[1]) },
                        rotation = rotation ?: 0f,
                        color = color, strokeWidth = strokeWidth,
                        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                } else {
                    RectanglePrimitive(
                        startX = startX ?: 0f, startY = startY ?: 0f,
                        endX = endX ?: 0f, endY = endY ?: 0f,
                        rotation = rotation ?: 0f,
                        color = color, strokeWidth = strokeWidth,
                        layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                    )
                }
            }
            "circle" -> CirclePrimitive(
                centerX = centerX ?: 0f, centerY = centerY ?: 0f,
                endX = endX ?: 0f, endY = endY ?: 0f,
                rotation = rotation ?: 0f,
                rx = circleRx ?: 0f, ry = circleRy ?: 0f,
                color = color, strokeWidth = strokeWidth,
                layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
            )
            "arc" -> {
                // Gson 不走构造器：可空字段全部 ?: 兜底；旧 arc JSON 缺字段 → 默认/丢弃
                val cx = centerX ?: 0f
                val cy = centerY ?: 0f
                val rot = rotation ?: 0f
                val start = startAngle ?: 0f
                val sweep = sweepAngle ?: 0f
                // 半轴取 abs（与 Circle/ArcMath 口径一致），拒绝零/非有限
                val rxA = abs(circleRx ?: 0f)
                val ryA = abs(circleRy ?: 0f)
                if (!cx.isFinite() || !cy.isFinite() || !rot.isFinite() || !start.isFinite() ||
                    !rxA.isFinite() || !ryA.isFinite() || !sweep.isFinite() ||
                    rxA <= 0f || ryA <= 0f || abs(sweep) < ARC_MIN_SWEEP
                ) {
                    null
                } else {
                    // 正圆弧 rotation 归 0 并把方位并入 startAngle；椭圆弧保留 rotation / rx / ry
                    val canon = ArcMath.canonicalize(ArcSpec(cx, cy, rxA, ryA, rot, start, sweep))
                    if (ArcMath.isFullTurn(canon)) {
                        // |sweep|≈2π 的整圆/整椭圆（脏数据或旧转换）→ CirclePrimitive，
                        // 维持“圆弧永远是有缺口的开放弧”不变量
                        CirclePrimitive(
                            centerX = canon.centerX, centerY = canon.centerY,
                            // 落在椭圆 +x 半轴端点（rotation=0 时即 (cx+rx, cy)），与 Circle 现有构造口径一致
                            endX = canon.centerX + canon.rx * cos(canon.rotation),
                            endY = canon.centerY + canon.rx * sin(canon.rotation),
                            rotation = canon.rotation,
                            rx = canon.rx, ry = canon.ry,
                            color = color, strokeWidth = strokeWidth,
                            layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                        )
                    } else {
                        ArcPrimitive(
                            centerX = canon.centerX, centerY = canon.centerY,
                            rx = canon.rx, ry = canon.ry,
                            rotation = canon.rotation,
                            startAngle = canon.startAngle, sweepAngle = canon.sweepAngle,
                            color = color, strokeWidth = strokeWidth,
                            layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                        )
                    }
                }
            }
            "polyline" -> {
                // Gson 不走构造器：bulges 旧 JSON/手绘文件缺键 → null（当全直线）
                val raw = points
                if (raw == null) {
                    null
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val rows = raw as List<List<Float?>?>
                    val verts = rows.mapNotNull { pt ->
                        val x = pt?.getOrNull(0)
                        val y = pt?.getOrNull(1)
                        if (x != null && y != null && x.isFinite() && y.isFinite()) {
                            Point2D(x, y)
                        } else null
                    }
                    // 任何非有限/畸形点丢弃整条（不跳点），避免顶点与 bulges 下标错位
                    val norm = if (verts.size == rows.size) {
                        @Suppress("UNCHECKED_CAST")
                        val rawBulges = (bulges as? List<Float?>) ?: emptyList()
                        PolylineMath.normalize(verts, rawBulges.map { it ?: 0f }, isClosed ?: false)
                    } else null
                    if (norm == null) {
                        null
                    } else {
                        PolylinePrimitive(
                            vertices = norm.vertices,
                            bulges = norm.bulges,
                            isClosed = norm.isClosed,
                            color = color, strokeWidth = strokeWidth,
                            layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                        )
                    }
                }
            }
            "line" -> LinePrimitive(
                startX = startX ?: 0f, startY = startY ?: 0f,
                endX = endX ?: 0f, endY = endY ?: 0f,
                color = color, strokeWidth = strokeWidth,
                layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
            )
            "number" -> NumberLabelPrimitive(
                value = value ?: 0,
                x = x ?: 0f, y = y ?: 0f,
                rotation = rotation ?: 0f,
                fontSize = (fontSize ?: 30f).coerceIn(1f, FONT_WORLD_MAX_ABS),
                color = color, strokeWidth = strokeWidth,
                layerId = layerId, horizontalOnly = horizontalOnly ?: false,
                circled = circled ?: false, lineScaleFactor = lsf
            )
            "text" -> TextPrimitive(
                text = text ?: "",
                x = x ?: 0f, y = y ?: 0f,
                rotation = rotation ?: 0f,
                fontSize = (fontSize ?: 40f).coerceIn(1f, FONT_WORLD_MAX_ABS),
                color = color, strokeWidth = strokeWidth,
                layerId = layerId, horizontalOnly = horizontalOnly ?: false, lineScaleFactor = lsf
            )
            "range" -> RangeLabelPrimitive(
                startValue = value ?: 1,
                endValue = endValue ?: 2,
                x = x ?: 0f, y = y ?: 0f,
                rotation = rotation ?: 0f,
                fontSize = (fontSize ?: 30f).coerceIn(1f, FONT_WORLD_MAX_ABS),
                arrowSpan = scale ?: 1f,
                reversed = reversed ?: false,
                numbersFaceLeft = numbersFaceLeft ?: false,
                color = color, strokeWidth = strokeWidth,
                layerId = layerId, horizontalOnly = horizontalOnly ?: true, lineScaleFactor = lsf
            )
            "blockRef" -> BlockRefPrimitive(
                blockDefId = blockDefId ?: "",
                x = x ?: 0f, y = y ?: 0f,
                scale = scale ?: 1f,
                rotation = rotation ?: 0f,
                snapPointIndex = snapPointIndex ?: -1,
                color = color, strokeWidth = strokeWidth,
                layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf,
                flipX = flipX ?: false,
                flipY = flipY ?: false
            )
            "fill" -> {
                val rings = contours?.map { ring -> ring.map { Point2D(it[0], it[1]) } } ?: emptyList()
                if (rings.all { it.size < 3 }) null
                else FillRegionPrimitive(
                    contours = rings,
                    color = color, strokeWidth = strokeWidth,
                    layerId = layerId, lineStyle = lineStyle, lineScaleFactor = lsf
                )
            }
            else -> null
        }
    }

    private fun Layer.toSerializable() = SerializableLayer(
        id = id, name = name,
        color = color.toArgb(),
        isVisible = isVisible, isLocked = isLocked
    )

    private fun SerializableLayer.toLayer() = Layer(
        id = id, name = name,
        color = androidx.compose.ui.graphics.Color(color),
        isVisible = isVisible, isLocked = isLocked
    )

    fun blockDefToSerializable(bd: BlockDef): SerializableBlockDef = bd.toSerializable()
    fun serializableToBlockDef(sb: SerializableBlockDef): BlockDef = sb.toBlockDef()

    /** Convert a single SerializablePrimitive to DrawingPrimitive (shared with ShareUtil). */
    fun serializableToPrimitive(sp: SerializablePrimitive): DrawingPrimitive? = sp.toPrimitive()

    /** Convert a single DrawingPrimitive to SerializablePrimitive (used for undo-history persistence). */
    fun primitiveToSerializable(p: DrawingPrimitive): SerializablePrimitive = p.toSerializable()

    /** Convert a single Layer to SerializableLayer (used for undo-history persistence). */
    fun layerToSerializable(l: Layer): SerializableLayer = l.toSerializable()

    /** Convert a single SerializableLayer to Layer (shared with ShareUtil). */
    fun serializableToLayer(sl: SerializableLayer): Layer = sl.toLayer()

    private fun BlockDef.toSerializable() = SerializableBlockDef(
        id = id, name = name,
        primitives = primitives.map { it.toSerializable() },
        snapPoints = snapPoints.map { listOf(it.x, it.y) }
    )

    private fun SerializableBlockDef.toBlockDef() = BlockDef(
        id = id, name = name,
        primitives = primitives.mapNotNull { it.toPrimitive() },
        snapPoints = snapPoints.map { SnapPoint(it[0], it[1]) }
    )
}

/** 从 SchedaDocument 反序列化后的完整数据 */
data class DocumentData(
    val primitives: List<DrawingPrimitive>,
    val layers: List<Layer>,
    val blockDefs: List<BlockDef>,
    val activeLayerId: Int,
    val canvasOffsetX: Float = 0f,
    val canvasOffsetY: Float = 0f,
    val canvasScale: Float = 1f,
    val numberHorizontal: Boolean = true,
    val numberCircled: Boolean = false,
    val textHorizontal: Boolean = true,
    val rangeHorizontal: Boolean = true,
    val rangeReversed: Boolean = false,
    val rangeNumbersFaceLeft: Boolean = false,
    val defaultArrowSpan: Float = 1f,
    // 图纸级变量（null = 旧版文件无此字段，加载时用默认值）
    val strokeWidth: Float? = null,
    val globalLineScale: Float? = null,
    val numberStart: Int? = null,
    val rangeStart: Int? = null,
    val rangeEnd: Int? = null,
    val rangeLastEnd: Int? = null,
    // 撤销历史（null = 无此字段）。undoHistory 为旧版全量格式，undoHistoryV2 为增量池格式
    val undoHistory: List<SerializableUndoSnapshot>? = null,
    val undoHistoryV2: SerializableUndoHistory? = null,
    // 参考图片（旧版文件无此字段 → 空列表）
    val images: List<ReferenceImage> = emptyList()
)
