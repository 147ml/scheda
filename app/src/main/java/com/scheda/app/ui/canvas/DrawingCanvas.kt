package com.scheda.app.ui.canvas

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.scheda.app.model.ArcMath
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.buildDrawPlan
import com.scheda.app.model.DrawPlanCache
import com.scheda.app.model.visibleEntries
import com.scheda.app.model.BlockDef
import com.scheda.app.model.blockContentCentroid
import com.scheda.app.model.Layer
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.PendingEdit
import com.scheda.app.model.NumberLabelLayout
import com.scheda.app.model.Point2D
import com.scheda.app.model.PolylineDraftVisual
import com.scheda.app.model.PolylineMath
import com.scheda.app.model.catmullRomControlPoints
import com.scheda.app.model.RangeLabelLayout
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.SnapKind
import com.scheda.app.model.StretchOps
import com.scheda.app.model.ToolType
import com.scheda.app.model.TrimExtendMode
import com.scheda.app.model.TrimExtendPreview
import com.scheda.app.ui.theme.LocalSchedaColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Full drawing canvas for the hand-drawn CAD app.
 *
 * Supports all primitive types, three line styles (SOLID / DASHED / LIGHTNING),
 * two-point circle (ellipse) rendering, number labels via native canvas,
 * block-ref placeholders, and post-creation editing overlay.
 *
 * Touch handling: 2-finger events compute pinch-to-zoom via onCanvasTransform.
 * 1-finger events handle drawing/selection. The isHandleActive lambda pauses
 * 1-finger drawing while overlay handles (PaddedFrameOverlay / ArrayOverlay)
 * are being dragged; it is read synchronously at event time so a handle
 * pressed during the Initial pass blocks the canvas on the same event.
 */
@Composable
fun DrawingCanvas(
    primitives: List<DrawingPrimitive>,
    currentPrimitive: DrawingPrimitive?,
    layers: List<Layer>,
    canvasScale: Float,
    canvasOffsetX: Float,
    canvasOffsetY: Float,
    pendingEdit: PendingEdit,
    currentTool: ToolType,
    currentLineStyle: LineStyle,
    selectedIndices: Set<Int> = emptySet(),
    isTransforming: Boolean = false,
    trimExtendPreview: TrimExtendPreview? = null,
    /** OFFSET 命令态预览副本（半透明新图元，像 currentPrimitive 预览那样画） */
    offsetPreview: DrawingPrimitive? = null,
    /** 多段线创建草稿视觉（只画不碰触摸；） */
    polylineDraftVisual: PolylineDraftVisual? = null,
    stretchTargets: List<StretchOps.Target> = emptyList(),
    globalLineScale: Float = 1f,
    blockDefs: List<BlockDef> = emptyList(),
    images: List<ReferenceImage> = emptyList(),
    imageBitmaps: Map<String, Bitmap> = emptyMap(),
    imageManageActive: Boolean = false,
    selectedImageId: String? = null,
    eraserRadius: Float = 30f,
    eraserTouchPoint: Point2D? = null,
    quickEraseEnabled: Boolean = false,
    isHandleActive: () -> Boolean = { false },
    onLongPressEraser: () -> Unit = {},
    onCanvasTransform: (zoom: Float, centroid: Offset, pan: Offset) -> Unit = { _, _, _ -> },
    onTouchStart: (Point2D) -> Unit,
    onTouchMove: (Point2D) -> Unit,
    onTouchEnd: () -> Unit,
    onTouchCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSchedaColors.current
    val darkCanvas = palette.dark
    val scaleState = rememberUpdatedState(canvasScale)
    val offXState = rememberUpdatedState(canvasOffsetX)
    val offYState = rememberUpdatedState(canvasOffsetY)
    val touchStartState = rememberUpdatedState(onTouchStart)
    val touchMoveState = rememberUpdatedState(onTouchMove)
    val touchEndState = rememberUpdatedState(onTouchEnd)
    val touchCancelState = rememberUpdatedState(onTouchCancel)
    val quickEraseState = rememberUpdatedState(quickEraseEnabled)
    val currentToolState = rememberUpdatedState(currentTool)
    val longPressEraserState = rememberUpdatedState(onLongPressEraser)
    val handleActiveState = rememberUpdatedState(isHandleActive)
    val canvasTransformState = rememberUpdatedState(onCanvasTransform)

    // ── 每帧绘制的准备工作（排序 + 包围盒 + 视口剔除）──
    // 原来这三件事都在 Canvas 的 draw lambda 里每帧重做：一张 7901 图元的大图实测
    // 全量排序 3.6ms、逐图元 computeBounds 24ms，拖动时全在抢同一帧的时间。
    //
    // 现在用增量缓存：按图元**实例身份**逐位比对（引用相等，微秒级），
    //   · 平移/缩放视图 → 零重算，只做矩形相交
    //   · 拖动一个图元 → 只重算它自己的包围盒
    //   · 增删/图层变化 → 整体重建
    // 不用 remember(primitives)：编辑是原地替换元素，列表引用不变；
    // 也不用内容签名（hashCode）：freehand/fill 的点全参与，实测 166ms，比重算还贵。
    val measurePaint = remember {
        android.graphics.Paint().apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            isAntiAlias = true
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }
    val planCache = remember { DrawPlanCache(measurePaint) }

    Box(modifier = modifier.fillMaxSize()) {
        // ── Layer 1: Drawing canvas ────────────────────────────
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .background(palette.canvasBg)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        var isDrawing = false
                        var longPressDownTime = 0L
                        var longPressDownPos = Offset.Zero
                        var longPressTriggered = false
                        var longPressBlocked = false
                        var wasZooming = false

                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val pressed = event.changes.filter { ch -> ch.pressed }
                            val pointerCount = pressed.size
                            val s = scaleState.value
                            val ox = offXState.value
                            val oy = offYState.value

                            // ── Long-press detection for temporary eraser ────
                            // 仅单指静止长按可激活；手指移动过或出现多指即作废本次按压，
                            // 必须全部提起后重新长按
                            val qe = quickEraseState.value
                            val ct = currentToolState.value
                            if (qe && ct != ToolType.ERASER) {
                                when {
                                    pointerCount == 1 -> {
                                        val pos = pressed[0].position
                                        val now = System.currentTimeMillis()
                                        if (!longPressTriggered && !longPressBlocked) {
                                            if (longPressDownTime == 0L) {
                                                // 首个事件：记录按下位置和时间
                                                longPressDownTime = now
                                                longPressDownPos = pos
                                            } else {
                                                val dist = (pos - longPressDownPos).getDistance()
                                                if (dist > 5f) {
                                                    // 移动超阈值：本次按压作废，需提起重新长按
                                                    longPressBlocked = true
                                                    longPressDownTime = 0L
                                                } else if (now - longPressDownTime > 700L) {
                                                    longPressEraserState.value()
                                                    longPressTriggered = true
                                                }
                                            }
                                        }
                                    }
                                    pointerCount >= 2 -> {
                                        // 多指（缩放等）：本次手势作废，需全部提起后重新长按
                                        longPressBlocked = true
                                        longPressDownTime = 0L
                                    }
                                }
                            }
                            if (pointerCount == 0) {
                                longPressTriggered = false
                                longPressBlocked = false
                                longPressDownTime = 0L
                                longPressDownPos = Offset.Zero
                            }

                            when {
                                // ── Multi-finger: zoom ──
                                pointerCount >= 2 -> {
                                    wasZooming = true
                                    if (isDrawing) {
                                        isDrawing = false
                                        touchCancelState.value()
                                    }
                                    val dx1 = pressed[0].position.x - pressed[1].position.x
                                    val dy1 = pressed[0].position.y - pressed[1].position.y
                                    val d1 = sqrt(dx1 * dx1 + dy1 * dy1)
                                    val dx2 = pressed[0].previousPosition.x - pressed[1].previousPosition.x
                                    val dy2 = pressed[0].previousPosition.y - pressed[1].previousPosition.y
                                    val d2 = sqrt(dx2 * dx2 + dy2 * dy2)
                                    val zoom = if (d2 > 0f) d1 / d2 else 1f
                                    val centroid = Offset(
                                        pressed.sumOf { it.position.x.toDouble() }.toFloat() / pressed.size,
                                        pressed.sumOf { it.position.y.toDouble() }.toFloat() / pressed.size
                                    )
                                    val prevCentroid = Offset(
                                        pressed.sumOf { it.previousPosition.x.toDouble() }.toFloat() / pressed.size,
                                        pressed.sumOf { it.previousPosition.y.toDouble() }.toFloat() / pressed.size
                                    )
                                    canvasTransformState.value(zoom, centroid, centroid - prevCentroid)
                                    pressed.forEach { ch -> ch.consume() }
                                }

                                // ── Single finger: draw (skip if handle active) ──
                                pointerCount == 1 -> {
                                    if (wasZooming) {
                                        pressed.forEach { it.consume() }
                                        continue
                                    }
                                    if (handleActiveState.value()) {
                                        pressed.forEach { it.consume() }
                                        continue
                                    }
                                    val ch = pressed.first()
                                    val wx = (ch.position.x - ox) / s
                                    val wy = (ch.position.y - oy) / s

                                    if (!isDrawing) {
                                        isDrawing = true
                                        touchStartState.value(Point2D(wx, wy))
                                    } else {
                                        touchMoveState.value(Point2D(wx, wy))
                                    }
                                    ch.consume()
                                }

                                // ── All up: end
                                pointerCount == 0 -> {
                                    wasZooming = false
                                    if (isDrawing) {
                                        isDrawing = false
                                        touchEndState.value()
                                    }
                                }
                            }
                        }
                    }
                }
        ) {
            // 绘制计划必须在 draw lambda 内取：这里的读取会订阅 SnapshotStateList，
            // 图元变了 Compose 才会把它标脏重绘。放到组合期（lambda 外）取值只是捕获一次快照，
            // 拖字号/改颜色后组合次数 +1 但画布不重绘，表现为「改了没反应、缩放一下才生效」。
            val drawPlan = planCache.plan(primitives, layers)
            val visibleLayerIds = layers.filter { it.isVisible }.map { it.id }.toSet()

            withTransform({
                translate(canvasOffsetX, canvasOffsetY)
                scale(canvasScale, canvasScale, Offset.Zero)
            }) {
                // Adaptive grid
                val wl = -canvasOffsetX / canvasScale
                val wt = -canvasOffsetY / canvasScale
                val wr = wl + size.width / canvasScale
                val wb = wt + size.height / canvasScale
                drawGrid(
                    canvasScale, wl, wt, wr, wb,
                    minorColor = palette.canvasGridMinor,
                    majorColor = palette.canvasGridMajor
                )

                // 参考图片：网格之上、所有基元之下（恒最底层，不参与图层排序；
                // 所属图层隐藏则跳过）。native drawBitmap + RectF 浮点目标避免取整抖动
                if (images.isNotEmpty()) {
                    val nc = drawContext.canvas.nativeCanvas
                    val imgPaint = Paint().apply { isAntiAlias = true; isFilterBitmap = true }
                    // 管理模式：给未选中的图片画淡虚线外框（透明度低时也能定位、分辨多张图）
                    val outlinePaint = if (imageManageActive) Paint().apply {
                        isAntiAlias = true
                        style = Paint.Style.STROKE
                        color = 0xAA4B9CD3.toInt()
                        strokeWidth = 1.5f / canvasScale
                        pathEffect = android.graphics.DashPathEffect(
                            floatArrayOf(10f / canvasScale, 6f / canvasScale), 0f)
                    } else null
                    for (img in images) {
                        if (img.layerId !in visibleLayerIds) continue
                        if (!img.visible) continue   // 单张隐藏：不绘制（导出同样跳过）
                        val bmp = imageBitmaps[img.id]
                        nc.save()
                        nc.translate(img.centerX, img.centerY)
                        nc.rotate(img.rotationDeg)
                        if (bmp != null) {
                            imgPaint.alpha = (img.alpha.coerceIn(0f, 1f) * 255).toInt()
                            nc.drawBitmap(bmp, null, RectF(-img.width / 2f, -img.height / 2f, img.width / 2f, img.height / 2f), imgPaint)
                        }
                        if (outlinePaint != null && img.id != selectedImageId) {
                            nc.drawRect(-img.width / 2f, -img.height / 2f, img.width / 2f, img.height / 2f, outlinePaint)
                        }
                        nc.restore()
                    }
                }

                // Committed primitives with selection highlight
                // 绘制顺序与包围盒已在 drawPlan 里算好（图元/图层变化时才重建），
                // 这里每帧只做「包围盒 vs 视口」相交，屏幕外的图元直接跳过。
                // 放大看局部时绘制量从 7901 降到几十分之一；全图查看时等于全画（不损失）。
                for (planEntry in visibleEntries(drawPlan, wl, wt, wr, wb)) {
                    val origIdx = planEntry.index
                    val primitive = planEntry.primitive
                    // Skip selected primitives when transform is active (PostCreationOverlay renders them)
                    if (isTransforming && origIdx in selectedIndices) continue
                    val compoundScale = globalLineScale * primitive.lineScaleFactor
                    // 选中光晕：紧贴元素的淡蓝色辉光，画在元素本体之下
                    // （变换拖动中图元由 PostCreationOverlay 渲染，光晕也在那边画）
                    if (origIdx in selectedIndices) {
                        drawSelectionGlow(primitive, canvasScale, compoundScale, blockDefs)
                    }
                    drawPrimitive(primitive, 1f, compoundScale, blockDefs,
                        screenScale = canvasScale, dark = darkCanvas)
                }

                // S（拉伸）命令态：被框中顶点/局部的持续高亮（暖橙色光晕，画在本体之上）。
                // 只遍历 stretchTargets 这几个图元，不扫描全画布；位置从当前 primitives 派生，拖动时自然跟随。
                if (stretchTargets.isNotEmpty()) {
                    drawStretchHighlight(StretchOps.highlight(primitives, stretchTargets), canvasScale)
                }

                // Current drawing preview
                currentPrimitive?.let { cp ->
                    if (cp.layerId in visibleLayerIds) {
                        // screenScale：正在画的实时预览也要有屏幕线宽兜底（与已提交图元同一下限）。
                        // 不传的话线宽按世界单位算，大图纸（画布缩到 0.0003~0.05）下只有零点零几像素，
                        // 比待确认预览和确认后的图元都细得多、且 0.6 半透明看着发虚（2026-12-10 修）。
                        drawPrimitive(cp, 0.6f, globalLineScale * cp.lineScaleFactor, blockDefs,
                            screenScale = canvasScale, dark = darkCanvas)
                    }
                }

                // 多段线创建草稿视觉：已定顶点/候选细点 + 吸附环 + 首点闭合提示（只画不碰触摸）
                polylineDraftVisual?.let { draft ->
                    drawPolylineDraftVisual(draft, canvasScale)
                }

                // Eraser radius indicator (very light red filled circle)
                if (currentTool == ToolType.ERASER && eraserTouchPoint != null) {
                    val ep = eraserTouchPoint
                    val r = eraserRadius.coerceAtLeast(5f)
                    drawCircle(Color(0x15FF4444), r, Offset(ep.x, ep.y))
                    drawCircle(Color(0x30FF4444), r, Offset(ep.x, ep.y), style = Stroke(width = 2f))
                }

                // TR/EX 命令态预览（世界坐标折线，线宽/虚线间距按屏幕像素折算成世界单位）：
                //  TR = 红虚线（将被剪掉的段，拆分时多段）；EX = 绿虚线（从原端点到边界的延长线）+ 落点圈
                trimExtendPreview?.let { pv ->
                    val isExtend = pv.mode == TrimExtendMode.EXTEND
                    val col = if (isExtend) {
                        if (darkCanvas) Color(0xFF66BB6A) else Color(0xFF2E7D32)
                    } else {
                        if (darkCanvas) Color(0xFFEF5350) else Color(0xFFD32F2F)
                    }
                    val previewStroke = 2.5f / canvasScale
                    val previewDash = PathEffect.dashPathEffect(
                        floatArrayOf(10f / canvasScale, 7f / canvasScale), 0f
                    )
                    for (polyline in pv.polylines) {
                        if (polyline.isEmpty()) continue
                        val path = Path().apply {
                            moveTo(polyline[0].x, polyline[0].y)
                            for (i in 1 until polyline.size) {
                                lineTo(polyline[i].x, polyline[i].y)
                            }
                        }
                        if (polyline.size >= 2) {
                            drawPath(
                                path = path,
                                color = col,
                                style = Stroke(width = previewStroke, pathEffect = previewDash)
                            )
                        }
                        val last = polyline.last()
                        drawCircle(
                            color = col,
                            radius = 4f / canvasScale,
                            center = Offset(last.x, last.y)
                        )
                    }
                }

                // OFFSET 命令态预览：按 0.6 半透明画新副本（与 currentPrimitive 预览同口径）
                offsetPreview?.let { pv ->
                    if (pv.layerId in visibleLayerIds) {
                        drawPrimitive(pv, 0.6f, globalLineScale * pv.lineScaleFactor, blockDefs,
                            screenScale = canvasScale, dark = darkCanvas)
                    }
                }
            }
        }

        // ── Layer 2: Selection overlay ─────────────────────
        // (handled by PostCreationOverlay in DrawingScreen)
    }
}

// ═══════════════════════════════════════════════════════════
//  Primitive drawing dispatch
// ═══════════════════════════════════════════════════════════

// internal：块渲染（BlockRender.kt）复用同一入口，块内图元不再有第二套绘制实现
internal fun DrawScope.drawPrimitive(
    primitive: DrawingPrimitive,
    alpha: Float,
    strokeScale: Float = 1f,
    blockDefs: List<BlockDef> = emptyList(),
    // 虚线密度缩放：与线宽解耦。块缩放时线宽不变（strokeScale 已补偿），
    // 虚线图案仍按块尺寸放大（dashScale 用未补偿的值）
    dashScale: Float = strokeScale,
    // 线宽下限系数：块内容渲染传 1/块缩放，让 PATH_MIN_STROKE_WIDTH 与各处 1.5f 下限
    // 在块的局部坐标系里同比缩小——否则块放大几十倍后，细线会被下限抬粗（屏幕线宽随放大倍数膨胀）
    strokeFloorScale: Float = 1f,
    // 画布实际缩放（主画布传 canvasScale，块内传块变换后的等效缩放）。
    // 用于极小缩放下把线宽下限抬到「屏幕至少 1px」——CAD 原图线宽 0.25 世界单位，
    // 缩到 0.0003 时只有 0.00008px，整张图的线条都会消失（只剩文字）。
    screenScale: Float = 1f,
    // 深色画布：渲染时把深色图元提亮（只改显示；浅色模式 false 原样）
    dark: Boolean = false
) {
    val floor = if (strokeFloorScale.isFinite() && strokeFloorScale > 0f) strokeFloorScale else 1f
    // 线宽在屏幕上的最小可见宽度。各绘制分支的最终线宽是
    // max(strokeWidth*strokeScale, PATH_MIN_STROKE_WIDTH*strokeFloorScale)，
    // 要把下限提到「屏幕至少 MIN_SCREEN_STROKE_PX」，floor 需等于 (MIN_PX/screenScale)/PATH_MIN。
    //
    // 关键：不能设阈值（曾用 screenScale<0.1 判断，缩放跨过 0.1 时线宽从 1.5px 断崖跌到 0.025px）。
    // 这里始终取 max，让下限随缩放连续变化；只在它真的高于原下限时才生效，
    // 因此正常缩放（此时原下限 0.1 世界单位对应的屏幕宽度更大）行为完全不变。
    val screenFloor = if (screenScale.isFinite() && screenScale > 0f)
        (MIN_SCREEN_STROKE_PX / screenScale) / PATH_MIN_STROKE_WIDTH
    else 0f
    val minFloor = maxOf(floor, screenFloor)
    // 图元颜色的深色提亮只在屏幕绘制入口统一算一次，下面各分支共用（不碰存储色）
    val renderColor = canvasRenderColor(primitive.color, dark)
    when (primitive) {
        is DrawingPrimitive.FreehandPath -> drawFreehandPath(primitive, renderColor, alpha, strokeScale, dashScale, minFloor)
        is DrawingPrimitive.RectanglePrimitive -> drawRectanglePrimitive(primitive, renderColor, alpha, strokeScale, dashScale, minFloor)
        is DrawingPrimitive.CirclePrimitive -> drawCirclePrimitive(primitive, renderColor, alpha, strokeScale, dashScale, minFloor)
        is DrawingPrimitive.ArcPrimitive -> drawArcPrimitive(primitive, renderColor, alpha, strokeScale, dashScale, minFloor)
        is DrawingPrimitive.PolylinePrimitive -> drawPolylinePrimitive(primitive, renderColor, alpha, strokeScale, dashScale, minFloor)
        is DrawingPrimitive.LinePrimitive -> drawLinePrimitive(primitive, renderColor, alpha, strokeScale, dashScale, minFloor)
        is DrawingPrimitive.NumberLabelPrimitive -> drawNumberLabel(primitive, renderColor, alpha, strokeScale, screenScale)
        is DrawingPrimitive.TextPrimitive -> drawTextPrimitive(primitive, renderColor, alpha, strokeScale)
        is DrawingPrimitive.RangeLabelPrimitive -> drawRangeLabel(primitive, renderColor, alpha, strokeScale, screenScale)
        is DrawingPrimitive.BlockRefPrimitive -> drawBlockRef(primitive, renderColor, alpha, strokeScale, blockDefs, dashScale, floor, screenScale, dark)
        is DrawingPrimitive.FillRegionPrimitive -> drawFillRegion(primitive, renderColor, alpha)
    }
}

/** 极小缩放下线宽的屏幕最小可见宽度（px）。1.5 是 1080p 屏上稳定可辨的下限。 */
private const val MIN_SCREEN_STROKE_PX = 1.5f

/**
 * 填充区域：多环按奇偶规则合成一条路径一次性实心绘制。
 * 无描边——边界靠底下源图形的线条（填充刻意画在源图形下层，避免不透明色块盖线）。
 */
private fun DrawScope.drawFillRegion(p: DrawingPrimitive.FillRegionPrimitive, color: Color, alpha: Float) {
    if (p.contours.isEmpty()) return
    val path = Path().apply {
        fillType = PathFillType.EvenOdd
        for (ring in p.contours) {
            if (ring.size < 3) continue
            moveTo(ring[0].x, ring[0].y)
            for (i in 1 until ring.size) lineTo(ring[i].x, ring[i].y)
            close()
        }
    }
    drawPath(path, color.copy(alpha = color.alpha * alpha))
}

// ═══════════════════════════════════════════════════════════
//  FreehandPath
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawFreehandPath(
    p: DrawingPrimitive.FreehandPath,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    dashScale: Float = strokeScale,
    strokeFloorScale: Float = 1f
) {
    if (p.points.size < 2) return
    val path = smoothPathFromPoints(p.points, p.isClosed, p.sharpCorners)
    // 擦除断口：sharpCorners 里的端点索引 = 切口，画成方头直切；未标记的端点保持圆头（手绘笔触）
    val buttStart = !p.isClosed && 0 in p.sharpCorners
    val buttEnd = !p.isClosed && p.points.lastIndex in p.sharpCorners
    val cutStyled = buttStart || buttEnd
    drawPathWithStyle(
        path = path,
        color = color.copy(alpha = alpha),
        strokeWidth = p.strokeWidth,
        lineStyle = p.lineStyle,
        strokeScale = strokeScale,
        dashScale = dashScale,
        minWidth = PATH_MIN_STROKE_WIDTH * strokeFloorScale,
        cap = if (cutStyled) StrokeCap.Butt else StrokeCap.Round,
        join = if (cutStyled) StrokeJoin.Miter else StrokeJoin.Round
    )
    if (cutStyled) {
        // Butt 是整条路径统一的，会把原生端点也切方 → 这里把不该切的端点补回圆头
        val w = maxOf(p.strokeWidth * strokeScale, PATH_MIN_STROKE_WIDTH * strokeFloorScale)
        val c = color.copy(alpha = alpha)
        if (!buttStart) {
            drawCircle(color = c, radius = w / 2f,
                center = Offset(p.points.first().x, p.points.first().y))
        }
        if (!buttEnd) {
            drawCircle(color = c, radius = w / 2f,
                center = Offset(p.points.last().x, p.points.last().y))
        }
    }

    // 闪电线型：按原始采样点的整段路径总长均匀分布X标记（不逐段调用，避免5px间距碎片化）
    if (p.lineStyle.type == LineType.LIGHTNING) {
        drawLightningOnPolyline(p.points, p.isClosed, color.copy(alpha = alpha), strokeScale)
    }
}

// ═══════════════════════════════════════════════════════════
//  Polyline lightning: distribute X evenly along total path length
// ═══════════════════════════════════════════════════════════

internal fun DrawScope.drawLightningOnPolyline(
    points: List<Point2D>, isClosed: Boolean, color: Color, strokeScale: Float
) {
    // 计算总长和各段长
    val numSegs = if (isClosed) points.size else points.size - 1
    val segLens = FloatArray(numSegs)
    var totalLen = 0f
    for (i in 0 until numSegs) {
        val next = (i + 1) % points.size
        val dx = points[next].x - points[i].x
        val dy = points[next].y - points[i].y
        segLens[i] = sqrt(dx * dx + dy * dy)
        totalLen += segLens[i]
    }
    if (totalLen < 1f) return

    val n = maxOf(2, (totalLen / 120f).toInt())
    for (k in 1..n) {
        val target = (k.toFloat() / (n + 1)) * totalLen
        var accumulated = 0f
        for (segIdx in 0 until numSegs) {
            if (accumulated + segLens[segIdx] >= target) {
                val next = (segIdx + 1) % points.size
                val localT = if (segLens[segIdx] > 0f) (target - accumulated) / segLens[segIdx] else 0f
                val px = points[segIdx].x + localT * (points[next].x - points[segIdx].x)
                val py = points[segIdx].y + localT * (points[next].y - points[segIdx].y)
                val sdx = points[next].x - points[segIdx].x
                val sdy = points[next].y - points[segIdx].y
                drawXMarkOnSegment(Offset(px, py), Offset(sdx, sdy), color, strokeScale)
                break
            }
            accumulated += segLens[segIdx]
        }
    }
}

/** Catmull-Rom to cubic Bezier: build a smooth path through sampled points.
 *  @param sharpCorners indices of points that should remain sharp (straight lines instead of curves).
 *  控制点由 catmullRomControlPoints 给出：点距悬殊处不会像教科书式 Catmull-Rom 那样在短段上过冲出尖刺。
 */
internal fun smoothPathFromPoints(points: List<Point2D>, isClosed: Boolean, sharpCorners: Set<Int> = emptySet()): Path {
    val n = points.size
    if (n < 2) return Path()
    val cp = FloatArray(4)
    return Path().apply {
        moveTo(points[0].x, points[0].y)
        if (n == 2) {
            lineTo(points[1].x, points[1].y)
            return@apply
        }
        if (isClosed) {
            // 从 i = 0 开始：闭合样条共 n 段，段 i→(i+1)%n 的起点就是当前点。
            // 若从 i = 1 开始，第一条 cubicTo 会从 points[0] 直接跨到 points[2]，
            // 0→1 段丢失（全尖角的 DXF 闭合折线会因此缺掉第一个顶点）
            for (i in 0 until n) {
                val dest = (i + 1) % n
                // 尖角的入边和出边都必须是直线，否则出边按 Catmull-Rom 平滑会把角抹圆
                if (i in sharpCorners || dest in sharpCorners) {
                    lineTo(points[dest].x, points[dest].y)
                    continue
                }
                val p0 = points[(i - 1 + n) % n]
                val p1 = points[i]
                val p2 = points[dest]
                val p3 = points[(i + 2) % n]
                catmullRomControlPoints(p0.x, p0.y, p1.x, p1.y, p2.x, p2.y, p3.x, p3.y, cp)
                cubicTo(cp[0], cp[1], cp[2], cp[3], p2.x, p2.y)
            }
        } else {
            lineTo(points[1].x, points[1].y)
            for (i in 1 until n - 2) {
                // 尖角的入边和出边都必须是直线，否则出边按 Catmull-Rom 平滑会把角抹圆
                if (i in sharpCorners || (i + 1) in sharpCorners) {
                    lineTo(points[i + 1].x, points[i + 1].y)
                    continue
                }
                val p0 = points[i - 1]
                val p1 = points[i]
                val p2 = points[i + 1]
                val p3 = points[i + 2]
                catmullRomControlPoints(p0.x, p0.y, p1.x, p1.y, p2.x, p2.y, p3.x, p3.y, cp)
                cubicTo(cp[0], cp[1], cp[2], cp[3], p2.x, p2.y)
            }
            lineTo(points[n - 1].x, points[n - 1].y)
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  RectanglePrimitive
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawRectanglePrimitive(
    p: DrawingPrimitive.RectanglePrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    dashScale: Float = strokeScale,
    strokeFloorScale: Float = 1f
) {
    val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
    val left = xs.min(); val top = ys.min()
    val right = xs.max(); val bottom = ys.max()
    val cx = (left + right) / 2f
    val cy = (top + bottom) / 2f
    // 矩形实际半宽/半高（前旋转尺寸）
    val hw = (right - left) / 2f
    val hh = (bottom - top) / 2f

    val rectPath = Path().apply {
        if (kotlin.math.abs(p.rotation) < 0.001f) {
            moveTo(left, top)
            lineTo(right, top)
            lineTo(right, bottom)
            lineTo(left, bottom)
        } else {
            val cosR = kotlin.math.cos(p.rotation)
            val sinR = kotlin.math.sin(p.rotation)
            // 用实际半宽/半高计算4个角，再旋转，而非旋转AABB角点
            fun corner(wx: Float, wy: Float): Offset {
                val dx = wx - cx; val dy = wy - cy
                return Offset(cx + dx * cosR - dy * sinR, cy + dx * sinR + dy * cosR)
            }
            val c0 = corner(cx - hw, cy - hh)
            val c1 = corner(cx + hw, cy - hh)
            val c2 = corner(cx + hw, cy + hh)
            val c3 = corner(cx - hw, cy + hh)
            moveTo(c0.x, c0.y)
            lineTo(c1.x, c1.y)
            lineTo(c2.x, c2.y)
            lineTo(c3.x, c3.y)
        }
        close()
    }
    drawPathWithStyle(
        path = rectPath,
        color = color.copy(alpha = alpha),
        strokeWidth = p.strokeWidth,
        lineStyle = p.lineStyle,
        strokeScale = strokeScale,
        dashScale = dashScale,
        minWidth = PATH_MIN_STROKE_WIDTH * strokeFloorScale
    )

    // Lightning X marks along the perimeter
    if (p.lineStyle.type == LineType.LIGHTNING) {
        val cosR = kotlin.math.cos(p.rotation)
        val sinR = kotlin.math.sin(p.rotation)
        fun rot(wx: Float, wy: Float): Offset {
            val dx = wx - cx; val dy = wy - cy
            return Offset(cx + dx * cosR - dy * sinR, cy + dx * sinR + dy * cosR)
        }
        val edges = listOf(
            rot(left, top) to rot(right, top),
            rot(right, top) to rot(right, bottom),
            rot(right, bottom) to rot(left, bottom),
            rot(left, bottom) to rot(left, top)
        )
        for ((a, b) in edges) {
            drawLightningXMarks(a, b, color.copy(alpha = alpha), strokeScale)
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  CirclePrimitive (two-point diameter mode, supports ellipse)
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawCirclePrimitive(
    p: DrawingPrimitive.CirclePrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    dashScale: Float = strokeScale,
    strokeFloorScale: Float = 1f
) {
    val rx = p.radiusX
    val ry = p.radiusY
    if (rx < 0.5f && ry < 0.5f) return

    val path = Path().apply {
        addOval(Rect(p.centerX - rx, p.centerY - ry, p.centerX + rx, p.centerY + ry))
    }
    val paint = android.graphics.Paint().apply {
        this.color = color.copy(alpha = alpha).toArgb()
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = p.strokeWidth * strokeScale
        isAntiAlias = true
    }
    if (kotlin.math.abs(p.rotation) < 0.001f) {
        drawPathWithStyle(
            path = path,
            color = color.copy(alpha = alpha),
            strokeWidth = p.strokeWidth,
            lineStyle = p.lineStyle,
            strokeScale = strokeScale,
            dashScale = dashScale,
            minWidth = PATH_MIN_STROKE_WIDTH * strokeFloorScale
        )
    } else {
        drawContext.canvas.nativeCanvas.save()
        drawContext.canvas.nativeCanvas.rotate(p.rotation * 180f / PI.toFloat(), p.centerX, p.centerY)
        drawContext.canvas.nativeCanvas.drawOval(
            p.centerX - rx, p.centerY - ry, p.centerX + rx, p.centerY + ry, paint
        )
        drawContext.canvas.nativeCanvas.restore()
    }

    // Lightning X marks along the perimeter
    if (p.lineStyle.type == LineType.LIGHTNING) {
        val circumference = PI.toFloat() * (3f * (rx + ry) - sqrt((3f * rx + ry) * (rx + 3f * ry)))
        val intervalScaled = 30f / strokeScale.coerceAtLeast(0.25f)
        val count = maxOf(8, (circumference / 120f).toInt())
        val cosR = cos(p.rotation); val sinR = sin(p.rotation)
        for (i in 0 until count) {
            val angle = (i.toFloat() / count) * 2f * PI.toFloat()
            val lx = rx * cos(angle); val ly = ry * sin(angle)
            val px = p.centerX + lx * cosR - ly * sinR
            val py = p.centerY + lx * sinR + ly * cosR
            val ltx = -rx * sin(angle); val lty = ry * cos(angle)
            val tx2 = ltx * cosR - lty * sinR; val ty2 = ltx * sinR + lty * cosR
            drawXMarkOnSegment(Offset(px, py), Offset(tx2, ty2), color.copy(alpha = alpha), strokeScale)
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  ArcPrimitive (exact arc/ellipse arc path; rotation via withTransform)
// ═══════════════════════════════════════════════════════════

/**
 * 在 [center] 处构造未旋转的精确圆弧路径（[rx]/[ry] 为非负半径，当前坐标系单位）。
 *
 * 角度口径与 [DrawingPrimitive.ArcPrimitive] / [ArcMath] 一致：0° 在 +x（3 点钟），
 * 正 sweep 视觉顺时针；整圆脏数据（|sweep|≈2π）走 addOval 兜底（与 CirclePrimitive 同款）。
 * 椭圆旋转由调用方用 [withArcRotation] 包住绘制，避免丢旋转。
 */
internal fun buildArcPath(
    center: Offset,
    rx: Float,
    ry: Float,
    startAngleRad: Float,
    sweepAngleRad: Float,
    fullTurn: Boolean
): Path = Path().apply {
    val oval = Rect(center.x - rx, center.y - ry, center.x + rx, center.y + ry)
    if (fullTurn) addOval(oval) else addArcRad(oval, startAngleRad, sweepAngleRad)
}

/**
 * 以 [center] 为轴心按 [rotationRad] 旋转绘制（屏幕坐标正角=视觉顺时针，与 ArcPrimitive 口径一致）。
 * 旋转是等距变换，不改变线宽/虚线间距，可直接包住 drawPathWithStyle / drawPath。
 */
internal fun DrawScope.withArcRotation(
    rotationRad: Float,
    center: Offset,
    block: DrawScope.() -> Unit
) {
    if (abs(rotationRad) < 0.001f) {
        block()
    } else {
        withTransform({
            rotate(degrees = rotationRad * 180f / PI.toFloat(), pivot = center)
        }) {
            block()
        }
    }
}

/** 圆弧 LIGHTNING 的一个 X 标记：世界坐标位置 + 沿弧切向（用于对齐 ±45° X）。 */
internal data class ArcXMark(val point: Offset, val tangent: Offset)

/**
 * 圆弧 LIGHTNING 的 X 标记布点（世界坐标）：按弧长等分，间距 120（n = max(2, L/120)，
 * k=1..n，t=k/(n+1)），与 [drawLightningXMarks] 同口径。
 * 圆用解析弧长 L=r·|sweep|；椭圆按采样折线累计弧长反查参数 u（保证弧长等分）。
 * 预览层经 worldToScreen 映射同一批世界点，因此画布/预览完全一致。
 */
internal fun arcLightningXMarkPositions(p: DrawingPrimitive.ArcPrimitive): List<ArcXMark> {
    val arc = p.toArcSpec()
    if (!ArcMath.isRenderable(arc)) return emptyList()
    val rx = abs(p.rx); val ry = abs(p.ry)
    val sweep = p.sweepAngle
    val circular = ArcMath.isCircular(rx, ry)
    val steps = maxOf(24, ceil(abs(sweep) / (PI.toFloat() / 64f)).toInt())
    val cum: FloatArray? = if (circular) null else FloatArray(steps + 1)
    if (cum != null) {
        var prev = ArcMath.pointAt(arc, 0f)
        for (i in 1..steps) {
            val cur = ArcMath.pointAt(arc, i.toFloat() / steps)
            val dx = cur.x - prev.x; val dy = cur.y - prev.y
            cum[i] = cum[i - 1] + sqrt(dx * dx + dy * dy)
            prev = cur
        }
    }
    val totalLen = cum?.get(steps) ?: (rx * abs(sweep))
    if (!totalLen.isFinite() || totalLen < 1e-3f) return emptyList()
    val n = maxOf(2, (totalLen / 120f).toInt())
    val cosR = cos(p.rotation); val sinR = sin(p.rotation)
    return (1..n).map { k ->
        val f = k.toFloat() / (n + 1)
        val u = if (cum == null) f else arcParamAtLengthFraction(cum, totalLen, f)
        val theta = p.startAngle + sweep * u
        val pt = ArcMath.pointAtAngle(arc, theta)
        val ltx = -rx * sin(theta); val lty = ry * cos(theta)
        ArcXMark(
            point = Offset(pt.x, pt.y),
            tangent = Offset(ltx * cosR - lty * sinR, ltx * sinR + lty * cosR)
        )
    }
}

/** 折线累计弧长 [cum]（总长 [total]）上弧长分数 [fraction] 对应的参数 u∈[0,1]。 */
private fun arcParamAtLengthFraction(cum: FloatArray, total: Float, fraction: Float): Float {
    if (cum.size < 2 || !(total > 0f)) return fraction
    val target = total * fraction
    var lo = 0
    var hi = cum.size - 1
    while (lo + 1 < hi) {
        val mid = (lo + hi) ushr 1
        if (cum[mid] <= target) lo = mid else hi = mid
    }
    val seg = cum[hi] - cum[lo]
    val local = if (seg > 1e-9f) ((target - cum[lo]) / seg).coerceIn(0f, 1f) else 0f
    return (lo + local) / (cum.size - 1).toFloat()
}

private fun DrawScope.drawArcPrimitive(
    p: DrawingPrimitive.ArcPrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    dashScale: Float = strokeScale,
    strokeFloorScale: Float = 1f
) {
    val arc = p.toArcSpec()
    if (!ArcMath.isRenderable(arc)) return
    val rx = abs(p.rx); val ry = abs(p.ry)
    val center = Offset(p.centerX, p.centerY)
    val path = buildArcPath(
        center = center,
        rx = rx,
        ry = ry,
        startAngleRad = p.startAngle,
        sweepAngleRad = p.sweepAngle,
        fullTurn = ArcMath.isFullTurn(arc)
    )
    val renderCol = color.copy(alpha = alpha)
    withArcRotation(p.rotation, center) {
        drawPathWithStyle(
            path = path,
            color = renderCol,
            strokeWidth = p.strokeWidth,
            lineStyle = p.lineStyle,
            strokeScale = strokeScale,
            dashScale = dashScale,
            minWidth = PATH_MIN_STROKE_WIDTH * strokeFloorScale
        )
    }
    // LIGHTNING：drawPathWithStyle 只画实线路径，X 标记按弧长布点
    if (p.lineStyle.type == LineType.LIGHTNING) {
        for (m in arcLightningXMarkPositions(p)) {
            drawXMarkOnSegment(m.point, m.tangent, renderCol, strokeScale)
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  PolylinePrimitive
// ═══════════════════════════════════════════════════════════

/**
 * 多段线世界坐标 Path：直段 lineTo，弧段用精确 Path.arcTo（bulge 弧恒为正圆弧，
 * r = |spec.rx|，角度由弧度换算）。不可绘制（半径/扫角过小、非有限）或近满
 * （|sweep| >= 2π-0.02，arcTo 不可靠）时按 π/32 步长用 [ArcMath.pointAt] 采样兜底。
 * 闭合路径包含末段：末段为直段时 lineTo 回首点、为弧段时 arcTo 回首点。
 */
internal fun buildPolylinePath(p: DrawingPrimitive.PolylinePrimitive): Path {
    val path = Path()
    val verts = p.vertices
    if (verts.size < 2) return path
    val n = verts.size
    val sc = PolylineMath.segmentCount(p)
    if (sc <= 0) return path
    val piF = PI.toFloat()
    val twoPi = 2f * piF
    path.moveTo(verts[0].x, verts[0].y)
    for (s in 0 until sc) {
        val a = verts[s]
        val b = verts[(s + 1) % n]
        val spec = PolylineMath.segmentArc(a, b, p.bulgeAt(s))
        if (spec != null) {
            val r = abs(spec.rx)
            val nearFull = abs(spec.sweepAngle) >= twoPi - 0.02f
            if (ArcMath.isRenderable(spec) && r > 0f && r.isFinite() && !nearFull) {
                path.arcTo(
                    Rect(spec.centerX - r, spec.centerY - r, spec.centerX + r, spec.centerY + r),
                    spec.startAngle * 180f / piF,
                    spec.sweepAngle * 180f / piF,
                    false
                )
            } else {
                val steps = maxOf(2, ceil(abs(spec.sweepAngle) / (piF / 32f)).toInt())
                for (k in 1..steps) {
                    val pt = ArcMath.pointAt(spec, k.toFloat() / steps.toFloat())
                    path.lineTo(pt.x, pt.y)
                }
            }
        } else {
            path.lineTo(b.x, b.y)
        }
    }
    return path
}

/**
 * 多段线映射到目标坐标系（屏幕等）的 Path：直段映射两端点，弧段按 π/32 步长采样
 * bulges 弧后逐点映射；闭合路径包含末段。
 *
 * 预览（PostCreationOverlay）与阵列幽灵（ArrayOverlay）共用，避免两份采样实现漂移。
 */
internal fun buildMappedPolylinePath(
    p: DrawingPrimitive.PolylinePrimitive,
    mapPoint: (Float, Float) -> Offset
): Path {
    val path = Path()
    val verts = p.vertices
    if (verts.size < 2) return path
    val n = verts.size
    val sc = PolylineMath.segmentCount(p)
    if (sc <= 0) return path
    val piF = PI.toFloat()
    val first = mapPoint(verts[0].x, verts[0].y)
    path.moveTo(first.x, first.y)
    for (s in 0 until sc) {
        val a = verts[s]
        val b = verts[(s + 1) % n]
        val spec = PolylineMath.segmentArc(a, b, p.bulgeAt(s))
        if (spec != null) {
            val steps = maxOf(2, ceil(abs(spec.sweepAngle) / (piF / 32f)).toInt())
            for (k in 1..steps) {
                val pt = ArcMath.pointAt(spec, k.toFloat() / steps.toFloat())
                val sp = mapPoint(pt.x, pt.y)
                path.lineTo(sp.x, sp.y)
            }
        } else {
            val sp = mapPoint(b.x, b.y)
            path.lineTo(sp.x, sp.y)
        }
    }
    return path
}

private fun DrawScope.drawPolylinePrimitive(
    p: DrawingPrimitive.PolylinePrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    dashScale: Float = strokeScale,
    strokeFloorScale: Float = 1f
) {
    if (p.vertices.size < 2) return
    val path = buildPolylinePath(p)
    drawPathWithStyle(
        path = path,
        color = color.copy(alpha = alpha),
        strokeWidth = p.strokeWidth,
        lineStyle = p.lineStyle,
        strokeScale = strokeScale,
        dashScale = dashScale,
        minWidth = PATH_MIN_STROKE_WIDTH * strokeFloorScale,
        cap = StrokeCap.Round,
        join = StrokeJoin.Round
    )
    // LIGHTNING：drawPathWithStyle 只画实线路径，X 标记由 PolylineMath 按弧长布点
    if (p.lineStyle.type == LineType.LIGHTNING) {
        val renderCol = color.copy(alpha = alpha)
        for (m in PolylineMath.lightningXPositions(p)) {
            drawXMarkOnSegment(
                Offset(m.x, m.y), Offset(m.tangentX, m.tangentY), renderCol, strokeScale
            )
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  LinePrimitive
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawLinePrimitive(
    p: DrawingPrimitive.LinePrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    dashScale: Float = strokeScale,
    strokeFloorScale: Float = 1f
) {
    val start = Offset(p.startX, p.startY)
    val end = Offset(p.endX, p.endY)

    val linePath = Path().apply {
        moveTo(start.x, start.y)
        lineTo(end.x, end.y)
    }
    drawPathWithStyle(
        path = linePath,
        color = color.copy(alpha = alpha),
        strokeWidth = p.strokeWidth,
        lineStyle = p.lineStyle,
        strokeScale = strokeScale,
        dashScale = dashScale,
        minWidth = PATH_MIN_STROKE_WIDTH * strokeFloorScale
    )

    // Lightning X marks along the line
    if (p.lineStyle.type == LineType.LIGHTNING) {
        drawLightningXMarks(start, end, color.copy(alpha = alpha), strokeScale)
    }
}

// ═══════════════════════════════════════════════════════════
//  NumberLabelPrimitive (via native canvas)
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawNumberLabel(
    p: DrawingPrimitive.NumberLabelPrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    screenScale: Float = 1f
) {
    val text = p.value.toString()
    val hc = color.copy(alpha = alpha).toArgb()
    // 带圈数字在屏幕过小时抬到最小可见字号（圈/数字不缩成看不清的小点）；非带圈保持原字号
    val fs = NumberLabelLayout.visibleFontSize(p.fontSize, p.circled, screenScale)
    val paint = Paint()
    paint.color = hc
    // 数字大小只由字号决定，不受线型比例影响
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.isAntiAlias = true
    paint.textAlign = Paint.Align.CENTER
    // 先在原始字号下测宽再按可见字号等比放大：避免极小缩放兜底时用超大 textSize 做测量
    val origFs = if (p.fontSize.isFinite() && p.fontSize > 0f) p.fontSize else 1f
    paint.textSize = origFs * NumberLabelLayout.TEXT_SIZE_FACTOR
    val textWidth = paint.measureText(text) * (fs / origFs)
    paint.textSize = fs * NumberLabelLayout.TEXT_SIZE_FACTOR

    drawContext.canvas.nativeCanvas.apply {
        val cx = p.x
        val cy = p.y

        if (p.circled) {
            // 外圈：圆心对齐文字视觉中心（baseline 上方约 0.35*textSize）
            val radius = NumberLabelLayout.ringRadius(textWidth, fs)
            val cy0 = cy - fs * NumberLabelLayout.RING_CENTER_OFFSET
            val circlePaint = Paint().apply {
                this.color = hc
                style = Paint.Style.STROKE
                // 圈线宽：屏幕最小像素兜底 + 圈半径占比封顶，任意缩放下不失控
                strokeWidth = NumberLabelLayout.ringStrokeWidth(
                    p.strokeWidth * strokeScale, radius, true, screenScale
                )
                isAntiAlias = true
            }
            if (p.rotation == 0f) {
                drawCircle(cx, cy0, radius, circlePaint)
            } else {
                save()
                rotate(p.rotation * 180f / PI.toFloat(), cx, cy)
                drawCircle(cx, cy0, radius, circlePaint)
                restore()
            }
        }

        if (p.rotation == 0f) {
            drawText(text, cx, cy + fs * NumberLabelLayout.TEXT_BASELINE_OFFSET, paint)
        } else {
            save()
            rotate(p.rotation * 180f / PI.toFloat(), cx, cy)
            drawText(text, cx, cy + fs * NumberLabelLayout.TEXT_BASELINE_OFFSET, paint)
            restore()
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  TextPrimitive
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawTextPrimitive(
    p: DrawingPrimitive.TextPrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f
) {
    if (p.text.isBlank()) return
    val hc = color.copy(alpha = alpha).toArgb()
    val paint = Paint().apply {
        this.color = hc
        // 文字大小只由字号决定，不受线型比例影响
        textSize = p.fontSize * 1.3f
        typeface = Typeface.DEFAULT_BOLD
        isAntiAlias = true
        textAlign = Paint.Align.CENTER
    }
    val textWidth = paint.measureText(p.text)
    // 按字体度量真正垂直居中：ink 中心 == 锚点 (p.x, p.y) == 包围盒中心
    val fm = paint.fontMetrics
    val baseline = p.y - (fm.ascent + fm.descent) / 2f
    drawContext.canvas.nativeCanvas.apply {
        val cx = p.x
        if (kotlin.math.abs(p.rotation) < 0.01f) {
            drawText(p.text, cx, baseline, paint)
        } else {
            save()
            rotate(p.rotation * 180f / PI.toFloat(), cx, p.y)
            drawText(p.text, cx, baseline, paint)
            restore()
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  RangeLabelPrimitive
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawRangeLabel(
    p: DrawingPrimitive.RangeLabelPrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    screenScale: Float = 1f
) {
    // 区间数字大小只由字号决定，不受线型比例影响（箭头线宽仍随线宽比例）。
    // 大画布缩小时字号/箭线/箭头会跌破 1px 消失，这里按屏幕像素兜底（与预览层同源）：
    //   字号触底时箭线半长与文字锚点按同一系数同比放大，翼长/线宽下限随可见字号收窄，
    //   整个标注保持原始比例（不再让固定的 10px 翼长几乎追平 11px 的最小字号）。
    val fs = RangeLabelLayout.visibleFontSize(p.fontSize, screenScale)
    val half = RangeLabelLayout.visibleArrowHalfLength(p.arrowSpan, p.fontSize, screenScale)
    val hc = color.copy(alpha = alpha).toArgb()
    val paint = Paint().apply {
        this.color = hc; textSize = fs; isAntiAlias = true; textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    val nc = drawContext.canvas.nativeCanvas
    val layout = RangeLabelLayout.compute(p.rotation, p.x, p.y, fs, p.arrowSpan, p.reversed,
        numberAngle = RangeLabelLayout.numberAngleFor(p.numbersFaceLeft), halfLength = half)

    // 区间线（箭头）：局部 (-half,0)→(+half,0) 绕中心按 arrowAngle 旋转（与纯函数同旋转公式）
    val cosA = kotlin.math.cos(layout.arrowAngle); val sinA = kotlin.math.sin(layout.arrowAngle)
    val ax1x = p.x - half * cosA; val ax1y = p.y - half * sinA
    val ax2x = p.x + half * cosA; val ax2y = p.y + half * sinA

    val ap = Paint().apply {
        this.color = hc
        strokeWidth = RangeLabelLayout.visibleStrokeWidth(2f, strokeScale, fs, screenScale)
        isAntiAlias = true
    }
    nc.drawLine(ax1x, ax1y, ax2x, ax2y, ap)

    // 箭头：非反向在结束端（+half），反向在起始端（-half）；翼公式统一走 RangeLabelLayout
    val hs = RangeLabelLayout.visibleWingLength(maxOf(4f, fs * 0.3f), fs, screenScale)
    val tipX = if (p.reversed) ax1x else ax2x
    val tipY = if (p.reversed) ax1y else ax2y
    val (wing1, wing2) = RangeLabelLayout.arrowheadWingOffsets(layout.arrowAngle, p.reversed)
    nc.drawLine(tipX, tipY, tipX + hs * wing1.first, tipY + hs * wing1.second, ap)
    nc.drawLine(tipX, tipY, tipX + hs * wing2.first, tipY + hs * wing2.second, ap)

    // 两端数字：锚点与绘制角由纯函数给出（朝下=正向 0 / 朝左=+90°），垂直居中对齐锚点
    fun drawRangeText(text: String, anchor: com.scheda.app.model.RangeTextPlacement) {
        val fm = paint.fontMetrics
        val baseline = anchor.y - (fm.ascent + fm.descent) / 2f
        if (kotlin.math.abs(anchor.angle) < 0.01f) {
            nc.drawText(text, anchor.x, baseline, paint)
        } else {
            nc.save()
            nc.rotate(anchor.angle * 180f / kotlin.math.PI.toFloat(), anchor.x, anchor.y)
            nc.drawText(text, anchor.x, baseline, paint)
            nc.restore()
        }
    }
    val startValueText = if (p.reversed) p.endValue.toString() else p.startValue.toString()
    val endValueText = if (p.reversed) p.startValue.toString() else p.endValue.toString()
    drawRangeText(startValueText, layout.startText)
    drawRangeText(endValueText, layout.endText)
}

// ═══════════════════════════════════════════════════════════
//  BlockRefPrimitive (simple box placeholder)
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawBlockRef(
    p: DrawingPrimitive.BlockRefPrimitive,
    color: Color,
    alpha: Float,
    strokeScale: Float = 1f,
    blockDefs: List<BlockDef> = emptyList(),
    dashScale: Float = strokeScale,
    strokeFloorScale: Float = 1f,
    screenScale: Float = 1f,
    dark: Boolean = false
) {
    val bd = blockDefs.find { it.id == p.blockDefId }
    if (bd != null && bd.primitives.isNotEmpty()) {
        // 块内线宽不随块缩放（CAD 口径：线宽是图形属性，块缩放只改几何）。
        // 绘制发生在块的 scale 变换内，这里把系数先除回去，净线宽仍 = strokeWidth × strokeScale。
        // dashScale 用未除块缩放的值：虚线图案随块放大，与线宽解耦。
        // refStrokeWidth = 块引用自身线宽：块整体线宽跟随它（插入时=画笔线宽），块内相对粗细保留。
        // 变换与块内图元绘制都在 BlockRender.drawBlockContents（唯一入口），
        // 预览/嵌套块/光晕共用同一份，避免再次漂移。
        val absScale = abs(p.scale).coerceAtLeast(1e-4f)
        drawBlockContents(
            bd = bd,
            blockDefs = blockDefs,
            anchor = Offset(p.x, p.y),
            rotationRad = p.rotation,
            scale = p.scale,
            contentStrokeScale = blockContentStrokeScale(strokeScale, p.scale),
            dashScale = dashScale,
            alpha = alpha,
            refStrokeWidth = p.strokeWidth,
            // 线宽下限换算到块局部坐标系；嵌套块逐层累乘
            strokeFloorScale = strokeFloorScale / absScale,
            // 等效屏幕缩放：块内局部单位 → 屏幕像素的换算系数（canvasScale × 块缩放链）
            screenScale = screenScale * absScale,
            flipX = p.flipX,
            flipY = p.flipY,
            dark = dark
        )
    } else {
        // 块定义缺失：占位方块（与预览共用同一 helper）
        drawBlockPlaceholder(
            center = Offset(p.x, p.y),
            halfSize = 30f * p.scale * strokeScale,
            strokeScale = strokeScale,
            strokeWidth = p.strokeWidth,
            color = color.copy(alpha = alpha),
            rotationRad = p.rotation,
            lineStyle = p.lineStyle
        )
    }
}

// ═══════════════════════════════════════════════════════════
//  Line-style-aware path drawing
// ═══════════════════════════════════════════════════════════

/**
 * 路径描边的最小线宽（画布单位）：CAD 线宽最小可到 0.05mm，导入图纸常用 0.25mm
 * 这里只兜底到 0.1，不再用 1.5 把细线抬粗（手绘线宽最小 1，不受影响）。
 * 块内容渲染要把它按 1/块缩放 缩小（见 drawPrimitive 的 strokeFloorScale）。
 */
internal const val PATH_MIN_STROKE_WIDTH = 0.1f

internal fun DrawScope.drawPathWithStyle(
    path: Path,
    color: Color,
    strokeWidth: Float,
    lineStyle: LineStyle,
    strokeScale: Float = 1f,
    // 虚线密度缩放：默认与线宽同源；块内容渲染时单独传"未补偿"的值，
    // 实现"线宽不随块缩放、虚线图案随块放大"
    dashScale: Float = strokeScale,
    // 线宽下限（画布单位）：块内容渲染时按 1/块缩放 传入，避免块放大后细线被下限抬粗
    minWidth: Float = PATH_MIN_STROKE_WIDTH,
    // 端头/拐角样式：擦除产生的断口用 Butt+Miter（直切、直角），手绘用 Round
    cap: StrokeCap = StrokeCap.Round,
    join: StrokeJoin = StrokeJoin.Round
) {
    val w = maxOf(strokeWidth * strokeScale, minWidth)
    when (lineStyle.type) {
        LineType.SOLID -> {
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = w,
                    cap = cap,
                    join = join
                )
            )
        }
        LineType.DASHED -> {
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = w,
                    cap = cap,
                    join = join,
                    pathEffect = PathEffect.dashPathEffect(
                        floatArrayOf(lineStyle.dashLength * dashScale, lineStyle.gapLength * dashScale)
                    )
                )
            )
        }
        LineType.LIGHTNING -> {
            // Draw solid path
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = w,
                    cap = cap,
                    join = join
                )
            )
            // X marks are drawn by the caller per-primitive
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  选中光晕：淡蓝色、紧贴元素轮廓（多趟加宽描边模拟软辉光，画在元素本体之下）
// ═══════════════════════════════════════════════════════════

/** 选中光晕颜色（淡蓝）；PostCreationOverlay 变换预览共用同一套 */
internal val SELECTION_GLOW_COLOR = Color(0xFF90CAF9)

/** 光晕趟数：（单边外扩屏幕 px, 透明度），由内向外逐趟变淡变宽 */
internal val SELECTION_GLOW_PASSES = listOf(3f to 0.50f, 8f to 0.28f, 14f to 0.15f)

// ═══════════════════════════════════════════════════════════
//  S（拉伸）高亮：暖橙色局部发光（顶点光点 + 选中相邻边），画在图元本体之上
// ═══════════════════════════════════════════════════════════

/** 拉伸高亮颜色：暖橙，与选中淡蓝光晕明显区分；浅灰画布与深色主题下都醒目 */
internal val STRETCH_HIGHLIGHT_COLOR = Color(0xFFFF9800)
private val STRETCH_HIGHLIGHT_CORE = Color(0xFFE65100)
private val STRETCH_HIGHLIGHT_CENTER = Color(0xFFFFF8E1)
/** 顶点光晕：（屏幕半径 px, 透明度），由外向内逐趟变亮 */
private val STRETCH_VERTEX_GLOW = listOf(16f to 0.14f, 10f to 0.26f, 6f to 0.48f)
/** 局部边光晕：（单边外扩屏幕 px, 透明度），由内向外逐趟变淡变宽 */
private val STRETCH_EDGE_GLOW = listOf(2f to 0.42f, 6f to 0.24f, 11f to 0.11f)

private fun DrawScope.drawStretchHighlight(hl: StretchOps.Highlight, canvasScale: Float) {
    val cs = if (canvasScale > 0.001f) canvasScale else 1f
    for ((a, b) in hl.edges) {
        val start = Offset(a.x, a.y)
        val end = Offset(b.x, b.y)
        for ((inflatePx, alpha) in STRETCH_EDGE_GLOW) {
            drawLine(
                color = STRETCH_HIGHLIGHT_COLOR.copy(alpha = alpha),
                start = start, end = end,
                strokeWidth = (2f + 2f * inflatePx) / cs,
                cap = StrokeCap.Round
            )
        }
        drawLine(
            color = STRETCH_HIGHLIGHT_CORE.copy(alpha = 0.92f),
            start = start, end = end,
            strokeWidth = 2f / cs,
            cap = StrokeCap.Round
        )
    }
    for (pt in hl.vertices) {
        val center = Offset(pt.x, pt.y)
        for ((rPx, alpha) in STRETCH_VERTEX_GLOW) {
            drawCircle(STRETCH_HIGHLIGHT_COLOR.copy(alpha = alpha), rPx / cs, center)
        }
        drawCircle(STRETCH_HIGHLIGHT_CORE, 4.2f / cs, center)
        drawCircle(STRETCH_HIGHLIGHT_CENTER, 1.8f / cs, center)
    }
}

/**
 * 多段线创建草稿视觉（世界坐标，位于 withTransform 内；尺寸按屏幕 px/dp ÷ canvasScale 折算）：
 * 已定顶点画蓝色细点；cursor 候选点按吸附结果切绿（边/顶点深浅区分）并带 14/15dp 吸附环；
 * [PolylineDraftVisual.closeHot] 时在首点画橙色闭合提示环（闭合优先于吸附，不画吸附环）。
 * 仅绘制，不处理触摸。
 */
private fun DrawScope.drawPolylineDraftVisual(
    draft: PolylineDraftVisual,
    canvasScale: Float
) {
    val cs = if (canvasScale.isFinite() && canvasScale > 0f) canvasScale else 1f
    fun drawDot(x: Float, y: Float, glow: Color, core: Color, center: Color) {
        if (!x.isFinite() || !y.isFinite()) return
        val c = Offset(x, y)
        for ((rPx, alpha) in POLYLINE_DOT_GLOW) {
            drawCircle(glow.copy(alpha = alpha), radius = rPx / cs, center = c)
        }
        drawCircle(core, radius = POLYLINE_DOT_CORE_RADIUS / cs, center = c)
        drawCircle(center, radius = POLYLINE_DOT_CENTER_RADIUS / cs, center = c)
    }

    for (pt in draft.points) {
        drawDot(pt.x, pt.y, POLYLINE_IDLE_GLOW, POLYLINE_IDLE_CORE, POLYLINE_IDLE_CENTER)
    }

    val closeHot = draft.closeHot
    if (closeHot) {
        val first = draft.points.firstOrNull()
        if (first != null && first.x.isFinite() && first.y.isFinite()) {
            val c = Offset(first.x, first.y)
            val r = POLYLINE_CLOSE_RING_RADIUS.toPx() / cs
            val sw = 2.dp.toPx() / cs
            drawCircle(
                color = POLYLINE_CLOSE_RING_COLOR.copy(alpha = 0.28f),
                radius = r * 1.4f,
                center = c,
                style = Stroke(width = sw)
            )
            drawCircle(
                color = POLYLINE_CLOSE_RING_COLOR.copy(alpha = 0.95f),
                radius = r,
                center = c,
                style = Stroke(width = sw)
            )
        }
    }

    val cursor = draft.cursor
    if (cursor != null) {
        // 闭合优先于吸附：closeHot 时不画吸附环，候选点按待机蓝显示
        val snap = if (closeHot) null else draft.snap
        val kind = snap?.kind
        val glow = when (kind) {
            SnapKind.VERTEX -> POLYLINE_GLOW_VERTEX_SNAP
            SnapKind.EDGE -> POLYLINE_GLOW_EDGE_SNAP
            null -> POLYLINE_IDLE_GLOW
        }
        val core = when (kind) {
            SnapKind.VERTEX -> POLYLINE_CORE_VERTEX_SNAP
            SnapKind.EDGE -> POLYLINE_CORE_EDGE_SNAP
            null -> POLYLINE_IDLE_CORE
        }
        val center = if (kind != null) POLYLINE_CENTER_SNAP else POLYLINE_IDLE_CENTER
        drawDot(cursor.x, cursor.y, glow, core, center)
        if (snap != null && cursor.x.isFinite() && cursor.y.isFinite()) {
            val vertex = snap.kind == SnapKind.VERTEX
            val radius = (if (vertex) POLYLINE_SNAP_RING_RADIUS_VERTEX else POLYLINE_SNAP_RING_RADIUS).toPx() / cs
            drawCircle(
                color = POLYLINE_SNAP_RING_COLOR.copy(alpha = if (vertex) 0.8f else 0.55f),
                radius = radius,
                center = Offset(cursor.x, cursor.y),
                style = Stroke(width = 1.25.dp.toPx() / cs)
            )
        }
    }
}

/** 世界坐标空间光晕入口：canvasScale 用于把屏幕 px 外扩量换算成世界单位 */
private fun DrawScope.drawSelectionGlow(
    p: DrawingPrimitive,
    canvasScale: Float,
    strokeScale: Float,
    blockDefs: List<BlockDef>
) {
    // 0.0003 也是合法视图缩放（CANVAS_SCALE_MIN）：不能退化成 1，否则光晕外扩量被当世界单位，屏幕上看不见
    val cs = if (canvasScale.isFinite() && canvasScale > 0f) canvasScale else 1f
    for ((inflatePx, alpha) in SELECTION_GLOW_PASSES) {
        drawSelectionGlowPass(
            p, inflatePx / cs, SELECTION_GLOW_COLOR.copy(alpha = alpha), strokeScale, blockDefs,
            strokeFloorScale = 1f, screenScale = cs
        )
    }
}

/** 单趟光晕：[inflate] 为当前坐标系的单边外扩量，[gc] 为本趟颜色（含透明度） */
// internal：块光晕（BlockRender.drawBlockGlow）复用同一光晕实现
internal fun DrawScope.drawSelectionGlowPass(
    p: DrawingPrimitive,
    inflate: Float,
    gc: Color,
    strokeScale: Float,
    blockDefs: List<BlockDef>,
    // 线宽下限系数：块内容光晕传 1/块缩放，否则块放大后光晕底宽被 1.5f 下限抬粗
    strokeFloorScale: Float = 1f,
    // 当前坐标系的等效屏幕缩放（世界 → 屏幕；光晕里的带圈数字与本体同口径缩放）
    screenScale: Float = 1f
) {
    val nc = drawContext.canvas.nativeCanvas
    when (p) {
        is DrawingPrimitive.FillRegionPrimitive -> {
            // 填充无描边，光晕按轮廓描一圈，选中时能看清边界
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                for (ring in p.contours) {
                    if (ring.size < 3) continue
                    moveTo(ring[0].x, ring[0].y)
                    for (i in 1 until ring.size) lineTo(ring[i].x, ring[i].y)
                    close()
                }
            }
            drawPath(path, gc, style = Stroke(maxOf(1.5f, 2f * inflate), join = StrokeJoin.Round))
        }
        is DrawingPrimitive.FreehandPath -> {
            if (p.points.size < 2) return
            val path = smoothPathFromPoints(p.points, p.isClosed, p.sharpCorners)
            val w = maxOf(p.strokeWidth * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
            drawPath(path, gc, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        is DrawingPrimitive.RectanglePrimitive -> {
            // 与 drawRectanglePrimitive 同一几何（含旋转）
            val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
            val left = xs.min(); val top = ys.min()
            val right = xs.max(); val bottom = ys.max()
            val cx = (left + right) / 2f; val cy = (top + bottom) / 2f
            val hw = (right - left) / 2f; val hh = (bottom - top) / 2f
            val path = Path().apply {
                if (abs(p.rotation) < 0.001f) {
                    moveTo(left, top); lineTo(right, top); lineTo(right, bottom); lineTo(left, bottom)
                } else {
                    val cosR = cos(p.rotation); val sinR = sin(p.rotation)
                    fun corner(wx: Float, wy: Float): Offset {
                        val dx = wx - cx; val dy = wy - cy
                        return Offset(cx + dx * cosR - dy * sinR, cy + dx * sinR + dy * cosR)
                    }
                    val c0 = corner(cx - hw, cy - hh); val c1 = corner(cx + hw, cy - hh)
                    val c2 = corner(cx + hw, cy + hh); val c3 = corner(cx - hw, cy + hh)
                    moveTo(c0.x, c0.y); lineTo(c1.x, c1.y); lineTo(c2.x, c2.y); lineTo(c3.x, c3.y)
                }
                close()
            }
            val w = maxOf(p.strokeWidth * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
            drawPath(path, gc, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        is DrawingPrimitive.CirclePrimitive -> {
            val rx = p.radiusX; val ry = p.radiusY
            if (rx < 0.5f && ry < 0.5f) return
            val w = maxOf(p.strokeWidth * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
            if (abs(p.rotation) < 0.001f) {
                val path = Path().apply {
                    addOval(Rect(p.centerX - rx, p.centerY - ry, p.centerX + rx, p.centerY + ry))
                }
                drawPath(path, gc, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            } else {
                val paint = Paint().apply {
                    color = gc.toArgb(); style = Paint.Style.STROKE; strokeWidth = w; isAntiAlias = true
                }
                nc.save()
                nc.rotate(p.rotation * 180f / PI.toFloat(), p.centerX, p.centerY)
                nc.drawOval(p.centerX - rx, p.centerY - ry, p.centerX + rx, p.centerY + ry, paint)
                nc.restore()
            }
        }
        is DrawingPrimitive.ArcPrimitive -> {
            val arc = p.toArcSpec()
            if (!ArcMath.isRenderable(arc)) return
            val rx = abs(p.rx); val ry = abs(p.ry)
            val center = Offset(p.centerX, p.centerY)
            val path = buildArcPath(
                center = center,
                rx = rx,
                ry = ry,
                startAngleRad = p.startAngle,
                sweepAngleRad = p.sweepAngle,
                fullTurn = ArcMath.isFullTurn(arc)
            )
            val w = maxOf(p.strokeWidth * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
            withArcRotation(p.rotation, center) {
                drawPath(path, gc, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        is DrawingPrimitive.PolylinePrimitive -> {
            if (p.vertices.size < 2) return
            val path = buildPolylinePath(p)
            val w = maxOf(p.strokeWidth * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
            drawPath(path, gc, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        is DrawingPrimitive.LinePrimitive -> {
            val w = maxOf(p.strokeWidth * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
            drawLine(gc, Offset(p.startX, p.startY), Offset(p.endX, p.endY),
                strokeWidth = w, cap = StrokeCap.Round)
        }
        is DrawingPrimitive.NumberLabelPrimitive -> {
            // 文字光晕：FILL_AND_STROKE 把字形轮廓均匀加粗，本体画在上层后只露一圈边
            val fs = NumberLabelLayout.visibleFontSize(p.fontSize, p.circled, screenScale)
            val paint = Paint().apply {
                color = gc.toArgb(); textSize = fs * NumberLabelLayout.TEXT_SIZE_FACTOR
                typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true; textAlign = Paint.Align.CENTER
            }
            if (p.circled) {
                val textWidth = paint.measureText(p.value.toString())
                val radius = NumberLabelLayout.ringRadius(textWidth, fs)
                val cy0 = p.y - fs * NumberLabelLayout.RING_CENTER_OFFSET
                // 极小缩放兜底字号后光晕外扩量按圈半径封顶，避免变成大蓝盘盖住圈内数字
                val glowInflate = NumberLabelLayout.boundedGlowInflate(inflate, radius)
                paint.style = Paint.Style.FILL_AND_STROKE; paint.strokeWidth = 2f * glowInflate
                val cw = NumberLabelLayout.ringStrokeWidth(
                    p.strokeWidth * strokeScale, radius, true, screenScale
                ) + 2f * glowInflate
                val cp = Paint().apply {
                    color = gc.toArgb(); style = Paint.Style.STROKE; strokeWidth = cw; isAntiAlias = true
                }
                if (p.rotation == 0f) {
                    nc.drawCircle(p.x, cy0, radius, cp)
                } else {
                    nc.save(); nc.rotate(p.rotation * 180f / PI.toFloat(), p.x, p.y)
                    nc.drawCircle(p.x, cy0, radius, cp); nc.restore()
                }
            } else {
                paint.style = Paint.Style.FILL_AND_STROKE; paint.strokeWidth = 2f * inflate
            }
            if (p.rotation == 0f) {
                nc.drawText(p.value.toString(), p.x, p.y + fs * NumberLabelLayout.TEXT_BASELINE_OFFSET, paint)
            } else {
                nc.save(); nc.rotate(p.rotation * 180f / PI.toFloat(), p.x, p.y)
                nc.drawText(p.value.toString(), p.x, p.y + fs * NumberLabelLayout.TEXT_BASELINE_OFFSET, paint); nc.restore()
            }
        }
        is DrawingPrimitive.TextPrimitive -> {
            if (p.text.isBlank()) return
            val paint = Paint().apply {
                color = gc.toArgb(); textSize = p.fontSize * 1.3f
                typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true; textAlign = Paint.Align.CENTER
                style = Paint.Style.FILL_AND_STROKE; strokeWidth = 2f * inflate
            }
            val fm = paint.fontMetrics
            val baseline = p.y - (fm.ascent + fm.descent) / 2f
            if (abs(p.rotation) < 0.01f) {
                nc.drawText(p.text, p.x, baseline, paint)
            } else {
                nc.save(); nc.rotate(p.rotation * 180f / PI.toFloat(), p.x, p.y)
                nc.drawText(p.text, p.x, baseline, paint); nc.restore()
            }
        }
        is DrawingPrimitive.RangeLabelPrimitive -> {
            // 与 drawRangeLabel 同一几何（含数字朝向 numbersFaceLeft 与屏幕字号下限）
            val fs = RangeLabelLayout.visibleFontSize(p.fontSize, screenScale)
            val half = RangeLabelLayout.visibleArrowHalfLength(p.arrowSpan, p.fontSize, screenScale)
            val layout = RangeLabelLayout.compute(p.rotation, p.x, p.y, fs, p.arrowSpan, p.reversed,
                numberAngle = RangeLabelLayout.numberAngleFor(p.numbersFaceLeft), halfLength = half)
            val cosA = cos(layout.arrowAngle); val sinA = sin(layout.arrowAngle)
            val ax1x = p.x - half * cosA; val ax1y = p.y - half * sinA
            val ax2x = p.x + half * cosA; val ax2y = p.y + half * sinA
            val w = maxOf(2f * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
            drawLine(gc, Offset(ax1x, ax1y), Offset(ax2x, ax2y), strokeWidth = w, cap = StrokeCap.Round)
            val hs = RangeLabelLayout.visibleWingLength(maxOf(4f, fs * 0.3f), fs, screenScale)
            val tipX = if (p.reversed) ax1x else ax2x
            val tipY = if (p.reversed) ax1y else ax2y
            val (wing1, wing2) = RangeLabelLayout.arrowheadWingOffsets(layout.arrowAngle, p.reversed)
            drawLine(gc, Offset(tipX, tipY), Offset(tipX + hs * wing1.first, tipY + hs * wing1.second), strokeWidth = w, cap = StrokeCap.Round)
            drawLine(gc, Offset(tipX, tipY), Offset(tipX + hs * wing2.first, tipY + hs * wing2.second), strokeWidth = w, cap = StrokeCap.Round)
            val paint = Paint().apply {
                color = gc.toArgb(); textSize = fs; isAntiAlias = true; textAlign = Paint.Align.CENTER
                typeface = Typeface.DEFAULT_BOLD
                style = Paint.Style.FILL_AND_STROKE; strokeWidth = 2f * inflate
            }
            fun glowText(text: String, anchor: com.scheda.app.model.RangeTextPlacement) {
                val fm = paint.fontMetrics
                val baseline = anchor.y - (fm.ascent + fm.descent) / 2f
                if (abs(anchor.angle) < 0.01f) {
                    nc.drawText(text, anchor.x, baseline, paint)
                } else {
                    nc.save(); nc.rotate(anchor.angle * 180f / PI.toFloat(), anchor.x, anchor.y)
                    nc.drawText(text, anchor.x, baseline, paint); nc.restore()
                }
            }
            val startValueText = if (p.reversed) p.endValue.toString() else p.startValue.toString()
            val endValueText = if (p.reversed) p.startValue.toString() else p.endValue.toString()
            glowText(startValueText, layout.startText)
            glowText(endValueText, layout.endText)
        }
        is DrawingPrimitive.BlockRefPrimitive -> {
            // 与 drawBlockRef 同一锚定（唯一入口 BlockRender.drawBlockGlow），光晕递归贴块内容
            val bd = blockDefs.find { it.id == p.blockDefId }
            if (bd != null && bd.primitives.isNotEmpty()) {
                drawBlockGlow(
                    bd = bd,
                    blockDefs = blockDefs,
                    anchor = Offset(p.x, p.y),
                    rotationRad = p.rotation,
                    scale = p.scale,
                    strokeScale = blockContentStrokeScale(strokeScale, p.scale),
                    // 光晕外扩量换算成块内局部单位（矩阵已含块的 scale）
                    inflate = if (p.scale != 0f) inflate / p.scale else inflate,
                    gc = gc,
                    refStrokeWidth = p.strokeWidth,
                    strokeFloorScale = strokeFloorScale / abs(p.scale).coerceAtLeast(1e-4f),
                    screenScale = screenScale * abs(p.scale),
                    flipX = p.flipX,
                    flipY = p.flipY
                )
            } else {
                val halfSize = 30f * p.scale * strokeScale
                val path = Path().apply {
                    moveTo(p.x - halfSize, p.y - halfSize); lineTo(p.x + halfSize, p.y - halfSize)
                    lineTo(p.x + halfSize, p.y + halfSize); lineTo(p.x - halfSize, p.y + halfSize); close()
                }
                val w = maxOf(p.strokeWidth * strokeScale, 1.5f * strokeFloorScale) + 2f * inflate
                drawPath(path, gc, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

// ═══════════════════════════════════════════════════════════
//  Lightning X marks along a line segment
// ═══════════════════════════════════════════════════════════

// internal：待确认/选择变换预览（PostCreationOverlay）复用同一套 X 标记绘制，
// 保证预览与确认后的最终渲染完全一致（否则预览里闪电只剩一条实线）
internal fun DrawScope.drawLightningXMarks(
    from: Offset,
    to: Offset,
    color: Color,
    strokeScale: Float = 1f
) {
    val dx = to.x - from.x
    val dy = to.y - from.y
    val length = sqrt(dx * dx + dy * dy)
    if (length < 1f) return

    // 间距 120px（与 DXF 导出一致），最少 2 个内点
    val n = maxOf(2, (length / 120f).toInt())
    for (k in 1..n) {
        val t = k.toFloat() / (n + 1)
        val px = from.x + t * dx
        val py = from.y + t * dy
        // X 标记相对线段方向旋转 ±45°
        drawXMarkOnSegment(Offset(px, py), Offset(dx, dy), color, strokeScale)
    }
}

// ═══════════════════════════════════════════════════════════
//  Single X mark — two crossed lines at ±45° to a direction
// ═══════════════════════════════════════════════════════════

/** Draw X mark rotated to align with segment direction (for lightning style). */
internal fun DrawScope.drawXMarkOnSegment(
    center: Offset,
    dir: Offset,  // segment direction vector
    color: Color,
    strokeScale: Float = 1f
) {
    val len = sqrt(dir.x * dir.x + dir.y * dir.y)
    if (len < 0.001f) return
    val ux = dir.x / len; val uy = dir.y / len  // unit direction
    val cos45 = 0.7071068f; val sin45 = 0.7071068f
    val s = 16f * strokeScale  // half-size
    val w = 2f * strokeScale
    // X mark: two lines at ±45° relative to segment direction → 90° between them
    val d1x = s * (ux * cos45 - uy * sin45)
    val d1y = s * (ux * sin45 + uy * cos45)
    val d2x = s * (ux * cos45 + uy * sin45)
    val d2y = s * (-ux * sin45 + uy * cos45)
    drawLine(color, Offset(center.x - d1x, center.y - d1y), Offset(center.x + d1x, center.y + d1y), strokeWidth = w)
    drawLine(color, Offset(center.x - d2x, center.y - d2y), Offset(center.x + d2x, center.y + d2y), strokeWidth = w)
}

// ═══════════════════════════════════════════════════════════
//  Adaptive grid
// ═══════════════════════════════════════════════════════════

private fun DrawScope.drawGrid(
    scale: Float,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    minorColor: Color = Color(0xFFE0E0E0),
    majorColor: Color = Color(0xFFD0D0D0)
) {
    // 极端缩放下网格会退化成海量细线（曾致 ANR：0.0003 缩放 × 固定 50 间距 = 每帧 21 万条）。
    // 这里按「可见范围最多画多少条」反推最小间距，作为兜底——正常缩放时永远碰不到。
    val spanX = right - left
    val spanY = bottom - top
    val maxSpan = maxOf(spanX, spanY)
    val minSpacing = if (maxSpan > 0f && maxSpan.isFinite()) maxSpan / MAX_GRID_LINES else 0f
    val spacing = maxOf(niceGridSpacing(scale), minSpacing)

    val startX = floor(left / spacing).toFloat() * spacing
    val startY = floor(top / spacing).toFloat() * spacing

    val majorEvery = when {
        spacing < 1f -> 100
        spacing < 10f -> 10
        spacing < 100f -> 5
        else -> 5
    }

    var x = startX
    while (x < right) {
        val isMajor = ((x / spacing).toInt() % majorEvery) == 0
        drawLine(
            if (isMajor) majorColor else minorColor,
            Offset(x, top), Offset(x, bottom),
            strokeWidth = if (isMajor) 0.8f else 0.4f
        )
        x += spacing
    }

    var y = startY
    while (y < bottom) {
        val isMajor = ((y / spacing).toInt() % majorEvery) == 0
        drawLine(
            if (isMajor) majorColor else minorColor,
            Offset(left, y), Offset(right, y),
            strokeWidth = if (isMajor) 0.8f else 0.4f
        )
        y += spacing
    }
}

/** 网格每帧可见范围的最大线数（横竖各取此值）。2400px 屏上约 12px 一格，足够密。 */
private const val MAX_GRID_LINES = 200f

private fun niceGridSpacing(scale: Float): Float {
    if (!scale.isFinite() || scale <= 0f) return 50f
    val targetPixels = 50f
    var raw = targetPixels / scale
    val magnitude = 10.0.pow(floor(log10(raw.toDouble()))).toFloat()
    val normalized = raw / magnitude
    raw = when {
        normalized < 1.5f -> magnitude
        normalized < 3.5f -> 2f * magnitude
        normalized < 7.5f -> 5f * magnitude
        else -> 10f * magnitude
    }
    return raw.coerceAtLeast(0.001f)
}
