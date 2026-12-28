package com.scheda.app.ui.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.abs
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.scheda.app.ui.components.panelTouchGuard
import com.scheda.app.model.ArcMath
import com.scheda.app.model.ArrayCountMapping
import com.scheda.app.model.Bounds
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.NumberLabelLayout
import com.scheda.app.model.Point2D
import com.scheda.app.model.PolylineMath
import com.scheda.app.ui.theme.LocalSchedaColors

/**
 * Array preview overlay with ghost elements and draggable handles for spacing and count.
 *
 * Handles are positioned:
 * - Column spacing: midpoint between original and first column ghost, along X
 * - Row spacing: midpoint between original and first row ghost, along Y
 * - Column count: right end of first row (last column position)
 * - Row count: bottom end of first column (last row position)
 */
@Composable
fun ArrayOverlay(
    rows: Int,
    cols: Int,
    gapX: Float,
    gapY: Float,
    bounds: Bounds,
    canvasScale: Float,
    canvasOffsetX: Float,
    canvasOffsetY: Float,
    dirX: Int = 1,
    dirY: Int = 1,
    selOffsetX: Float = 0f,
    selOffsetY: Float = 0f,
    onGapXChange: (Float) -> Unit,
    onGapYChange: (Float) -> Unit,
    onColsChange: (Int) -> Unit,
    onRowsChange: (Int) -> Unit,
    onDirXChange: (Int) -> Unit = {},
    onDirYChange: (Int) -> Unit = {},
    onHandleActiveChanged: (Boolean) -> Unit = {},
    primitives: List<DrawingPrimitive> = emptyList(),
    globalLineScale: Float = 1f,
    // 块 ghost 渲染需要定义表（drawBlockContents 递归画块内容/嵌套块）
    blockDefs: List<BlockDef> = emptyList(),
    modifier: Modifier = Modifier
) {
    val darkCanvas = LocalSchedaColors.current.dark
    if (rows <= 0 || cols <= 0) return
    val density = LocalDensity.current
    val handleSize = 36.dp
    val handleRadiusPx = with(density) { handleSize.toPx() / 2f }

    val baseW = bounds.maxX - bounds.minX
    val baseH = bounds.maxY - bounds.minY
    val cx = (bounds.minX + bounds.maxX) / 2f
    val cy = (bounds.minY + bounds.maxY) / 2f

    fun worldToScreen(wx: Float, wy: Float): Offset =
        Offset(wx * canvasScale + canvasOffsetX, wy * canvasScale + canvasOffsetY)

    // Handle positions in world coords (with direction + selection offset)
    // Column spacing handle: midpoint between original edge and first column ghost
    // （反向阵列时 ghost 在 minX 一侧，手柄跟随到对应边缘）
    val colSpacingX = (if (dirX > 0) bounds.maxX else bounds.minX) + gapX / 2f * dirX + selOffsetX
    val colSpacingY = cy + selOffsetY
    // Row spacing handle: midpoint between original edge and first row ghost
    val rowSpacingX = cx + selOffsetX
    val rowSpacingY = (if (dirY > 0) bounds.maxY else bounds.minY) + gapY / 2f * dirY + selOffsetY
    // Column count handle: right/left edge of last column (first row)
    val colCountX = if (dirX > 0) bounds.maxX + (cols - 1) * (baseW + gapX) * dirX + selOffsetX
                    else bounds.minX + (cols - 1) * (baseW + gapX) * dirX + selOffsetX
    val colCountY = cy + selOffsetY
    // Row count handle: bottom/top edge of last row (first column)
    val rowCountX = cx + selOffsetX
    val rowCountY = if (dirY > 0) bounds.maxY + (rows - 1) * (baseH + gapY) * dirY + selOffsetY
                    else bounds.minY + (rows - 1) * (baseH + gapY) * dirY + selOffsetY

    val colSpacingScreen = worldToScreen(colSpacingX, colSpacingY)
    val rowSpacingScreen = worldToScreen(rowSpacingX, rowSpacingY)
    val colCountScreen = worldToScreen(colCountX, colCountY)
    val rowCountScreen = worldToScreen(rowCountX, rowCountY)

    // 手柄拖动换算必须读**实时**几何：pointerInput(Unit) 只在首次组合捕获参数，
    // 进入阵列后移动图形 / 缩放画布会让捕获的旧包围盒、旧缩放与实时值错位，
    // 表现为一按下数量手柄行列数就暴增、往回拖也减不回去（2026-11-20 修）。
    val boundsState = rememberUpdatedState(bounds)
    val canvasScaleState = rememberUpdatedState(canvasScale)
    val flipCapPxState = rememberUpdatedState(with(density) { 120.dp.toPx() })

    // 数量手柄拖动中跟随手指（松手后吸附回整格边缘）
    var colCountDragX by remember { mutableStateOf<Float?>(null) }
    var rowCountDragY by remember { mutableStateOf<Float?>(null) }
    val colCountScreenEff = colCountDragX?.let { Offset(it, colCountScreen.y) } ?: colCountScreen
    val rowCountScreenEff = rowCountDragY?.let { Offset(rowCountScreen.x, it) } ?: rowCountScreen

    Box(modifier = modifier.fillMaxSize()) {
        // Ghost preview canvas
        Canvas(modifier = Modifier.fillMaxSize()) {
            // 深色画布下固定半透明蓝太暗，换成更亮的浅蓝；浅色保持原色
            val ghostColor = if (darkCanvas) Color(0xAA90CAF9) else Color(0x804B9CD3)
            val ghostAlpha = 0.35f
            // Draw ghost primitives for each array position
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    if (r == 0 && c == 0) continue
                    val dx = c * (baseW + gapX) * dirX + selOffsetX
                    val dy = r * (baseH + gapY) * dirY + selOffsetY
                    for (prim in primitives) {
                        when (prim) {
                            is DrawingPrimitive.FillRegionPrimitive -> {
                                val path = Path().apply {
                                    fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                                    for (ring in prim.contours) {
                                        if (ring.size < 3) continue
                                        moveTo(ring[0].x + dx, ring[0].y + dy)
                                        for (i in 1 until ring.size) lineTo(ring[i].x + dx, ring[i].y + dy)
                                        close()
                                    }
                                }
                                drawPath(path, ghostColor.copy(alpha = ghostColor.alpha * ghostAlpha))
                            }
                            is DrawingPrimitive.FreehandPath -> {
                                if (prim.points.size < 2) continue
                                val modelPts = prim.points.map { Point2D(it.x + dx, it.y + dy) }
                                val path = smoothPathFromPoints(modelPts, prim.isClosed)
                                drawPathWithStyle(
                                    path = path,
                                    color = ghostColor,
                                    strokeWidth = prim.strokeWidth,
                                    lineStyle = prim.lineStyle,
                                    strokeScale = globalLineScale
                                )
                                if (prim.lineStyle.type == LineType.LIGHTNING) {
                                    drawLightningOnPolyline(modelPts, prim.isClosed, ghostColor, globalLineScale)
                                }
                            }
                            is DrawingPrimitive.RectanglePrimitive -> {
                                // 与 DrawingCanvas 一致：AABB 角点绕中心按 rotation 旋转
                                val xs = prim.corners.map { it.x }; val ys = prim.corners.map { it.y }
                                val rcx = (xs.min() + xs.max()) / 2f; val rcy = (ys.min() + ys.max()) / 2f
                                val hw = (xs.max() - xs.min()) / 2f; val hh = (ys.max() - ys.min()) / 2f
                                val cosP = kotlin.math.cos(prim.rotation); val sinP = kotlin.math.sin(prim.rotation)
                                fun gcorner(lx: Float, ly: Float): Offset {
                                    val wx = rcx + lx * cosP - ly * sinP + dx
                                    val wy = rcy + lx * sinP + ly * cosP + dy
                                    return worldToScreen(wx, wy)
                                }
                                val pts = listOf(gcorner(-hw, -hh), gcorner(hw, -hh), gcorner(hw, hh), gcorner(-hw, hh))
                                val path = Path().apply { moveTo(pts[0].x, pts[0].y); lineTo(pts[1].x, pts[1].y); lineTo(pts[2].x, pts[2].y); lineTo(pts[3].x, pts[3].y); close() }
                                val sw = maxOf(prim.strokeWidth * globalLineScale, 1f)
                                drawPath(path, ghostColor, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                            }
                            is DrawingPrimitive.CirclePrimitive -> {
                                val center = worldToScreen(prim.centerX + dx, prim.centerY + dy)
                                val rx = prim.radiusX * canvasScale
                                val ry = prim.radiusY * canvasScale
                                val sw = maxOf(prim.strokeWidth * globalLineScale, 1f)
                                if (abs(prim.rotation) > 0.001f && abs(rx - ry) > 0.5f) {
                                    // 旋转椭圆：原生画布绕中心旋转
                                    val nc = drawContext.canvas.nativeCanvas
                                    val paint = Paint().apply {
                                        color = ghostColor.toArgb()
                                        style = Paint.Style.STROKE
                                        strokeWidth = sw; isAntiAlias = true
                                    }
                                    nc.save()
                                    nc.rotate(prim.rotation * 180f / kotlin.math.PI.toFloat(), center.x, center.y)
                                    nc.drawOval(center.x - rx, center.y - ry, center.x + rx, center.y + ry, paint)
                                    nc.restore()
                                } else {
                                    val path = Path().apply { addOval(androidx.compose.ui.geometry.Rect(center.x - rx, center.y - ry, center.x + rx, center.y + ry)) }
                                    drawPath(path, ghostColor, style = Stroke(sw))
                                }
                            }
                            is DrawingPrimitive.ArcPrimitive -> {
                                // 与画布同源：精确圆弧 Path + withTransform 旋转；幽灵沿用 Circle 分支口径画实线
                                val arc = prim.toArcSpec()
                                if (ArcMath.isRenderable(arc)) {
                                    val center = worldToScreen(prim.centerX + dx, prim.centerY + dy)
                                    val rx = abs(prim.rx) * canvasScale
                                    val ry = abs(prim.ry) * canvasScale
                                    val sw = maxOf(prim.strokeWidth * globalLineScale, 1f)
                                    val path = buildArcPath(
                                        center = center,
                                        rx = rx,
                                        ry = ry,
                                        startAngleRad = prim.startAngle,
                                        sweepAngleRad = prim.sweepAngle,
                                        fullTurn = ArcMath.isFullTurn(arc)
                                    )
                                    withArcRotation(prim.rotation, center) {
                                        drawPath(path, ghostColor, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                    }
                                }
                            }
                            is DrawingPrimitive.PolylinePrimitive -> {
                                if (prim.vertices.size >= 2) {
                                    // 几何平移 (dx,dy) 后逐段采样（弧按 bulges）映射到屏幕
                                    val shifted = PolylineMath.shift(prim, dx, dy)
                                    val path = buildMappedPolylinePath(shifted) { x, y -> worldToScreen(x, y) }
                                    drawPathWithStyle(
                                        path = path,
                                        color = ghostColor,
                                        strokeWidth = prim.strokeWidth,
                                        lineStyle = prim.lineStyle,
                                        strokeScale = globalLineScale
                                    )
                                    if (prim.lineStyle.type == LineType.LIGHTNING) {
                                        for (m in PolylineMath.lightningXPositions(shifted)) {
                                            val sp = worldToScreen(m.x, m.y)
                                            // 屏幕平移/等比缩放不改变切向方向；直接传世界切向避免极小缩放下
                                            // 长度被 canvasScale 压到 drawXMarkOnSegment 的最小阈值以下。
                                            drawXMarkOnSegment(
                                                sp,
                                                Offset(m.tangentX, m.tangentY),
                                                ghostColor,
                                                globalLineScale
                                            )
                                        }
                                    }
                                }
                            }
                            is DrawingPrimitive.LinePrimitive -> {
                                val s = worldToScreen(prim.startX + dx, prim.startY + dy)
                                val e = worldToScreen(prim.endX + dx, prim.endY + dy)
                                val sw = maxOf(prim.strokeWidth * globalLineScale, 1f)
                                drawLine(ghostColor, s, e, sw, StrokeCap.Round)
                            }
                            is DrawingPrimitive.TextPrimitive -> {
                                val sc = worldToScreen(prim.x + dx, prim.y + dy)
                                val p = Paint().apply {
                                    typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true
                                    textAlign = Paint.Align.CENTER
                                    textSize = prim.fontSize * canvasScale
                                    color = ghostColor.toArgb()
                                }
                                val nc = drawContext.canvas.nativeCanvas
                                nc.save(); nc.translate(sc.x, sc.y)
                                nc.rotate(prim.rotation * 180f / kotlin.math.PI.toFloat())
                                nc.drawText(prim.text, 0f, p.fontMetrics.descent * 0.3f, p)
                                nc.restore()
                            }
                            is DrawingPrimitive.NumberLabelPrimitive -> {
                                val sc = worldToScreen(prim.x + dx, prim.y + dy)
                                val fsRaw = prim.fontSize * canvasScale
                                val fs = NumberLabelLayout.visibleFontSize(fsRaw, prim.circled, 1f)
                                val p = Paint().apply {
                                    typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true
                                    textAlign = Paint.Align.CENTER
                                    textSize = fs * NumberLabelLayout.TEXT_SIZE_FACTOR
                                    color = ghostColor.toArgb()
                                }
                                val nc = drawContext.canvas.nativeCanvas
                                nc.save(); nc.translate(sc.x, sc.y)
                                nc.rotate(prim.rotation * 180f / kotlin.math.PI.toFloat())
                                if (prim.circled) {
                                    // 与主画布一致：外圈圆心对齐文字视觉中心，圈线按屏幕像素兜底并限制相对半径
                                    val textWidth = p.measureText(prim.value.toString())
                                    val radius = NumberLabelLayout.ringRadius(textWidth, fs)
                                    val circlePaint = Paint().apply {
                                        color = ghostColor.toArgb()
                                        style = Paint.Style.STROKE
                                        strokeWidth = NumberLabelLayout.ringStrokeWidthPx(
                                            maxOf(prim.strokeWidth * globalLineScale, 1f), radius
                                        )
                                        isAntiAlias = true
                                    }
                                    nc.drawCircle(0f, -fs * NumberLabelLayout.RING_CENTER_OFFSET, radius, circlePaint)
                                }
                                nc.drawText(prim.value.toString(), 0f, fs * NumberLabelLayout.TEXT_BASELINE_OFFSET, p)
                                nc.restore()
                            }
                            is DrawingPrimitive.RangeLabelPrimitive -> {
                                val sc = worldToScreen(prim.x + dx, prim.y + dy)
                                val p = Paint().apply {
                                    typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true
                                    textAlign = Paint.Align.CENTER
                                    textSize = prim.fontSize * canvasScale
                                    color = ghostColor.toArgb()
                                }
                                val nc = drawContext.canvas.nativeCanvas
                                nc.save(); nc.translate(sc.x, sc.y)
                                nc.rotate(prim.rotation * 180f / kotlin.math.PI.toFloat())
                                nc.drawText("${prim.startValue}→${prim.endValue}", 0f, p.fontMetrics.descent * 0.3f, p)
                                nc.restore()
                            }
                            is DrawingPrimitive.BlockRefPrimitive -> {
                                // 与 PFO 预览同口径画真实块内容（屏幕系）。
                                // 本叠层没有 withTransform，一切都在屏幕坐标：
                                //   · 几何变换矩阵的 scale 要含 canvasScale（世界→屏幕）
                                //   · 线宽系数只带 globalLineScale（线宽不是几何，不该再乘一次世界缩放）
                                // 此前这里是 strokeScale = canvasScale * globalLineScale，等于把线宽压成万分之一，
                                // 大画布（0.0003）下幽灵单元几乎完全不可见。
                                val bd = blockDefs.find { it.id == prim.blockDefId }
                                val sc = worldToScreen(prim.x + dx, prim.y + dy)
                                if (bd != null && bd.primitives.isNotEmpty()) {
                                    val absS = abs(prim.scale).coerceAtLeast(1e-4f)
                                    drawBlockContents(
                                        bd = bd,
                                        blockDefs = blockDefs,
                                        anchor = sc,
                                        rotationRad = prim.rotation,
                                        scale = prim.scale * canvasScale,
                                        contentStrokeScale = blockContentStrokeScale(globalLineScale, prim.scale),
                                        dashScale = globalLineScale,
                                        alpha = ghostAlpha,
                                        refStrokeWidth = prim.strokeWidth,
                                        strokeFloorScale = 1f / absS,
                                        screenScale = abs(prim.scale * canvasScale),
                                        flipX = prim.flipX,
                                        flipY = prim.flipY,
                                        dark = darkCanvas
                                    )
                                } else {
                                    // 定义缺失：小叉占位（原行为）
                                    val sz = 8f   // 屏幕 px：占位标记不随世界缩放变化
                                    drawLine(ghostColor, Offset(sc.x - sz, sc.y - sz), Offset(sc.x + sz, sc.y + sz), 1.5f)
                                    drawLine(ghostColor, Offset(sc.x + sz, sc.y - sz), Offset(sc.x - sz, sc.y + sz), 1.5f)
                                }
                            }
                        }
                    }
                }
            }

            // Handle visuals — 三角指向手柄：蓝填充 + 白描边 + 投影，
            // 方向跟随阵列朝向（反向阵列时三角自动镜像）；数量手柄内部带加号
            val triH = with(density) { 13.dp.toPx() }   // 三角形半长（尖端方向）
            val triW = with(density) { 11.dp.toPx() }   // 三角形半宽（底边方向）

            fun drawTriHandle(center: Offset, dir: Offset, plus: Boolean) {
                val px = -dir.y; val py = dir.x  // dir 的法向
                val tipX = center.x + dir.x * triH; val tipY = center.y + dir.y * triH
                val bx = center.x - dir.x * triH; val by = center.y - dir.y * triH
                fun build(dy: Float) = Path().apply {
                    moveTo(tipX, tipY + dy)
                    lineTo(bx + px * triW, by + py * triW + dy)
                    lineTo(bx - px * triW, by - py * triW + dy)
                    close()
                }
                drawPath(build(1.5f), Color(0x33000000))  // 投影
                // 彩色玻璃：尖端高光 → 底边实色（透明度压低压实，保证可读）；
                // 深色画布下白膜会显白，换成深蓝→亮蓝实色渐变，保持手柄是深色且白加号清晰
                drawPath(build(0f), androidx.compose.ui.graphics.Brush.linearGradient(
                    colors = if (darkCanvas) listOf(Color(0xFF1976D2), Color(0xFF0D47A1))
                             else listOf(Color(0xE6FFFFFF), Color(0xF24B9CD3)),
                    start = Offset(tipX, tipY), end = Offset(bx, by)))
                drawPath(build(0f), if (darkCanvas) Color(0xCCFFFFFF) else Color(0x99FFFFFF),
                    style = Stroke(width = 1.5f, join = StrokeJoin.Round))
                if (plus) {
                    // 质心处画白色小加号
                    val cxp = (tipX + 2 * bx) / 3f; val cyp = (tipY + 2 * by) / 3f
                    val a = triW * 0.4f
                    drawLine(Color.White, Offset(cxp - a, cyp), Offset(cxp + a, cyp), 2.5f, StrokeCap.Round)
                    drawLine(Color.White, Offset(cxp, cyp - a), Offset(cxp, cyp + a), 2.5f, StrokeCap.Round)
                }
            }

            if (cols > 1) drawTriHandle(colSpacingScreen, Offset(dirX.toFloat(), 0f), plus = false)
            if (rows > 1) drawTriHandle(rowSpacingScreen, Offset(0f, dirY.toFloat()), plus = false)
            drawTriHandle(colCountScreenEff, Offset(dirX.toFloat(), 0f), plus = true)
            drawTriHandle(rowCountScreenEff, Offset(0f, dirY.toFloat()), plus = true)
        }

        // Column spacing handle (drag horizontal → gapX) — hidden when cols <= 1
        if (cols > 1) {
        val csGapXState = rememberUpdatedState(gapX)
        val csDirXState = rememberUpdatedState(dirX)
        Box(Modifier.offset { IntOffset((colSpacingScreen.x - handleRadiusPx).toInt(), (colSpacingScreen.y - handleRadiusPx).toInt()) }
            .size(handleSize).clip(CircleShape)
            .panelTouchGuard(onHandleActiveChanged)
            .pointerInput(Unit) {
                detectDragGestures { ch, da ->
                    ch.consume()
                    // 最小间距 0：单元间距 = 图形宽度 + gap ≥ 图形宽度
                    // 反向阵列时向阵列生长方向（左）拖才增大间距
                    val newGap = (csGapXState.value + da.x * csDirXState.value / canvasScaleState.value)
                        .coerceIn(0f, 10000f)
                    onGapXChange(newGap)
                }
            })
        }

        // Row spacing handle (drag vertical → gapY) — hidden when rows <= 1
        if (rows > 1) {
        val rsGapYState = rememberUpdatedState(gapY)
        val rsDirYState = rememberUpdatedState(dirY)
        Box(Modifier.offset { IntOffset((rowSpacingScreen.x - handleRadiusPx).toInt(), (rowSpacingScreen.y - handleRadiusPx).toInt()) }
            .size(handleSize).clip(CircleShape)
            .panelTouchGuard(onHandleActiveChanged)
            .pointerInput(Unit) {
                detectDragGestures { ch, da ->
                    ch.consume()
                    // 最小间距 0：单元间距 = 图形高度 + gap ≥ 图形高度
                    // 反向阵列时向阵列生长方向（上）拖才增大间距
                    val newGap = (rsGapYState.value + da.y * rsDirYState.value / canvasScaleState.value)
                        .coerceIn(0f, 10000f)
                    onGapYChange(newGap)
                }
            })
        }

        // Column count handle (drag to adjust count, follows finger)
        val colsState = rememberUpdatedState(cols)
        val dirXState = rememberUpdatedState(dirX)
        val colCountScreenState = rememberUpdatedState(colCountScreen)
        val canvasOffsetXState = rememberUpdatedState(canvasOffsetX)
        val selOffsetXState = rememberUpdatedState(selOffsetX)
        val gapXState = rememberUpdatedState(gapX)
        Box(Modifier.offset { IntOffset((colCountScreenEff.x - handleRadiusPx).toInt(), (colCountScreenEff.y - handleRadiusPx).toInt()) }
            .size(handleSize).clip(CircleShape)
            .panelTouchGuard(onHandleActiveChanged)
            .pointerInput(Unit) {
                // 以拖动起点为锚累加位移，避免手柄吸附跳动造成计数失控
                var anchorScreenX = 0f
                var dragAccX = 0f
                detectDragGestures(
                    onDragStart = {
                        anchorScreenX = colCountScreenState.value.x
                        dragAccX = 0f
                        colCountDragX = anchorScreenX
                    },
                    onDragEnd = { colCountDragX = null },
                    onDragCancel = { colCountDragX = null },
                    onDrag = { ch, da ->
                        ch.consume()
                        dragAccX += da.x
                        colCountDragX = anchorScreenX + dragAccX
                        val sc = canvasScaleState.value
                        val b = boundsState.value
                        val fx = (anchorScreenX + dragAccX - canvasOffsetXState.value) / sc - selOffsetXState.value
                        val bw = b.maxX - b.minX
                        val cellW = bw + gapXState.value
                        // 映射（与手柄位置语义严格对齐，手柄位于第 n 列外边缘；实现见 ArrayCountMapping）：
                        //   正向域 1+ceil((fx-maxX)/cellW)，起手恒等、跨出边缘即 2；
                        //   反向域 1+ceil((minX-fx)/cellW)，翻转点 flipX = minX+max(0,baseW-flipCap)；
                        //   中段（实体内）死区：保持 1 列、方向不变。
                        val target = ArrayCountMapping.countForAxis(
                            finger = fx,
                            min = b.minX,
                            max = b.maxX,
                            base = bw,
                            cell = cellW,
                            flipCap = flipCapPxState.value / sc,
                            dir = dirXState.value,
                        )
                        if (target != null) {
                            if (target.dir != dirXState.value) onDirXChange(target.dir)
                            if (target.count != colsState.value) onColsChange(target.count)
                        }
                    }
                )
            })

        // Row count handle (drag to adjust count, follows finger)
        val rowsState = rememberUpdatedState(rows)
        val dirYState = rememberUpdatedState(dirY)
        val rowCountScreenState = rememberUpdatedState(rowCountScreen)
        val canvasOffsetYState = rememberUpdatedState(canvasOffsetY)
        val selOffsetYState = rememberUpdatedState(selOffsetY)
        val gapYState = rememberUpdatedState(gapY)
        Box(Modifier.offset { IntOffset((rowCountScreenEff.x - handleRadiusPx).toInt(), (rowCountScreenEff.y - handleRadiusPx).toInt()) }
            .size(handleSize).clip(CircleShape)
            .panelTouchGuard(onHandleActiveChanged)
            .pointerInput(Unit) {
                var anchorScreenY = 0f
                var dragAccY = 0f
                detectDragGestures(
                    onDragStart = {
                        anchorScreenY = rowCountScreenState.value.y
                        dragAccY = 0f
                        rowCountDragY = anchorScreenY
                    },
                    onDragEnd = { rowCountDragY = null },
                    onDragCancel = { rowCountDragY = null },
                    onDrag = { ch, da ->
                        ch.consume()
                        dragAccY += da.y
                        rowCountDragY = anchorScreenY + dragAccY
                        val sc = canvasScaleState.value
                        val b = boundsState.value
                        val fy = (anchorScreenY + dragAccY - canvasOffsetYState.value) / sc - selOffsetYState.value
                        val bh = b.maxY - b.minY
                        val cellH = bh + gapYState.value
                        // 与列数手柄同款映射（纵向，实现见 ArrayCountMapping）：
                        // 正向 1+ceil、反向 1+ceil（d<=0 取 2）、翻转点 flipY = minY+max(0,baseH-flipCap)、中段死区 1。
                        val target = ArrayCountMapping.countForAxis(
                            finger = fy,
                            min = b.minY,
                            max = b.maxY,
                            base = bh,
                            cell = cellH,
                            flipCap = flipCapPxState.value / sc,
                            dir = dirYState.value,
                        )
                        if (target != null) {
                            if (target.dir != dirYState.value) onDirYChange(target.dir)
                            if (target.count != rowsState.value) onRowsChange(target.count)
                        }
                    }
                )
            })
    }
}
