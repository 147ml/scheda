package com.scheda.app.ui.canvas

import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.NumberLabelLayout
import com.scheda.app.model.Point2D
import com.scheda.app.model.RangeLabelLayout
import com.scheda.app.model.RangeTextPlacement
import com.scheda.app.model.blockContentCentroid
import com.scheda.app.model.blockLineWidthScale
import com.scheda.app.model.blockMapPoint
import com.scheda.app.model.blockStrokeReference
import com.scheda.app.model.radToDegrees
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 块引用（BlockRef）的唯一渲染入口。
 *
 * 画布本体、选中光晕、待确认/变换预览、以及嵌套块递归，全部经由本文件的三个函数，
 * 不允许再出现第二套「预览用」的块内图元绘制实现——Preview 与画布不一致的根因就是那份平行实现。
 */

private fun radToDeg(rad: Float): Float = radToDegrees(rad)

/**
 * 块引用的唯一锚定变换：`T(anchor) · R(rotation) · S(scale) · F(flip) · T(-shapeCentroid)`
 *
 * 数学等价于 model 包的 [com.scheda.app.model.blockMapPoint]（包围盒/DXF 导出用它算点），
 * 两侧必须保持一致——渲染侧走矩阵，非渲染侧走点映射。
 *
 * 语义：块内容形心（[blockContentCentroid]，不是 AABB 中心）落在 anchor 上。
 * 同一个公式也被预览（PostCreationOverlay）、包围盒（computeBlockRefWorldBounds / pfoWorldBounds）、
 * DXF 导出（DxfExporter.explodePrimitives）使用，四者必须保持一致。
 *
 * flipX/flipY（镜像翻转）在缩放之后、减形心之前生效：绕形心翻转，形心仍落锚点。
 *
 * ⚠️ Canvas 变换是右乘：`v' = anchor + R(S(F(v - centroid)))`。
 * 形心的平移必须写在**最内层**（最后调用）；写成
 * `translate(anchor - centroid*scale) → rotate → scale`（平移在外层）会让平移量不参与旋转，
 * 块一转内容就整体飘离锚点（实测旋转 45° 可偏出数百世界单位）。
 */
private inline fun DrawScope.withBlockTransform(
    anchor: Offset,
    rotationRad: Float,
    scale: Float,
    centroid: Point2D,
    flipX: Boolean = false,
    flipY: Boolean = false,
    block: DrawScope.() -> Unit
) {
    withTransform({
        translate(anchor.x, anchor.y)
        rotate(radToDeg(rotationRad), Offset.Zero)
        scale(scale, scale, Offset.Zero)
        if (flipX || flipY) scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f, Offset.Zero)
        translate(-centroid.x, -centroid.y)
    }, block)
}

/**
 * 绘制块内容（画布本体 / 预览 / 嵌套块共用）。
 *
 * @param anchor           块引用锚点，坐标系由调用方决定（画布=世界坐标，预览=屏幕坐标）
 * @param rotationRad      块自身旋转 + 调用方的额外旋转（预览要加 PFO 的 edit.rotation）
 * @param scale            块缩放；预览需把 avgScale × canvasScale 一并并进来
 * @param contentStrokeScale 传给块内图元的线宽系数（**已除块缩放**，实现"块缩放不改线宽"）
 * @param dashScale        传给块内图元的虚线系数（**未除块缩放**，实现"虚线随块放大"）
 * @param refStrokeWidth   块引用自身线宽：块整体线宽 = 它（块内各线保持相对比例）
 * @param strokeFloorScale 线宽下限系数（**1/块缩放**）：让 0.1 的 minWidth 在块的局部坐标系里同比缩小，
 *                         否则块放大几十倍后细线会被下限抬粗，屏幕线宽随放大倍数一起膨胀
 * @param screenScale      等效屏幕缩放（块内局部单位 → 屏幕像素）：画布=canvasScale×块缩放链。
 *                         供屏幕像素兜底（极小缩放线宽/带圈数字可读性）按正确坐标系数值换算
 */
internal fun DrawScope.drawBlockContents(
    bd: BlockDef,
    blockDefs: List<BlockDef>,
    anchor: Offset,
    rotationRad: Float,
    scale: Float,
    contentStrokeScale: Float,
    dashScale: Float,
    alpha: Float = 1f,
    refStrokeWidth: Float = 1f,
    strokeFloorScale: Float = 1f,
    flipX: Boolean = false,
    flipY: Boolean = false,
    screenScale: Float = 1f,
    // 深色画布：块内图元同样在 drawPrimitive 统一提亮显示（浅色 false 原样）
    dark: Boolean = false
) {
    val centroid = blockContentCentroid(bd.primitives) ?: Point2D(0f, 0f)
    // 块整体线宽跟随块引用线宽（插入时=当前画笔线宽）。DXF 导入的块内线宽是 CAD 口径 0.25mm 级，
    // 直接用会细到几乎看不见；这里按 引用线宽/块内基准 放大，块内相对粗细不变。
    val lwScale = blockLineWidthScale(bd.primitives, refStrokeWidth)
    withBlockTransform(anchor, rotationRad, scale, centroid, flipX, flipY) {
        for (prim in bd.primitives) {
            // 块内每个图元走与画布完全相同的 drawPrimitive（唯一图元渲染入口），
            // 旋转/区间/嵌套块/尖角/线宽比例等行为才不会在预览里缺失。
            drawPrimitive(
                prim, alpha,
                strokeScale = contentStrokeScale * prim.lineScaleFactor * lwScale,
                blockDefs = blockDefs,
                dashScale = dashScale * prim.lineScaleFactor,
                strokeFloorScale = strokeFloorScale,
                screenScale = screenScale,
                dark = dark
            )
        }
    }
}

/**
 * 绘制块内容的光晕趟（选中高亮）。几何与 [drawBlockContents] 完全同源，只是画笔不同。
 *
 * @param strokeScale 块内线宽系数（已除块缩放）
 * @param inflate     当前坐标系下的单边外扩量（调用方需把屏幕 px 换算到块局部单位）
 * @param refStrokeWidth   块引用线宽（与 [drawBlockContents] 同口径）
 * @param strokeFloorScale 线宽下限系数（1/块缩放，与 [drawBlockContents] 同口径）
 */
internal fun DrawScope.drawBlockGlow(
    bd: BlockDef,
    blockDefs: List<BlockDef>,
    anchor: Offset,
    rotationRad: Float,
    scale: Float,
    strokeScale: Float,
    inflate: Float,
    gc: Color,
    refStrokeWidth: Float = 1f,
    strokeFloorScale: Float = 1f,
    flipX: Boolean = false,
    flipY: Boolean = false,
    screenScale: Float = 1f
) {
    val centroid = blockContentCentroid(bd.primitives) ?: Point2D(0f, 0f)
    val lwScale = blockLineWidthScale(bd.primitives, refStrokeWidth)
    withBlockTransform(anchor, rotationRad, scale, centroid, flipX, flipY) {
        for (prim in bd.primitives) {
            drawSelectionGlowPass(
                prim, inflate, gc,
                strokeScale * prim.lineScaleFactor * lwScale,
                blockDefs, strokeFloorScale, screenScale
            )
        }
    }
}

/**
 * 块定义缺失时的占位：方块 + 对角交叉 + 旋转指示线。
 * 画布与预览共用，保证"块被删掉后预览/实际仍是同一个东西"。
 *
 * @param center    当前坐标系下的块锚点
 * @param halfSize  当前坐标系下的半边长（调用方按自己的单位换算）
 */
internal fun DrawScope.drawBlockPlaceholder(
    center: Offset,
    halfSize: Float,
    strokeScale: Float,
    strokeWidth: Float,
    color: Color,
    rotationRad: Float,
    lineStyle: LineStyle
) {
    val left = center.x - halfSize
    val top = center.y - halfSize
    val right = center.x + halfSize
    val bottom = center.y + halfSize

    val boxPath = Path().apply {
        moveTo(left, top)
        lineTo(right, top)
        lineTo(right, bottom)
        lineTo(left, bottom)
        close()
    }
    drawPathWithStyle(
        path = boxPath,
        color = color,
        strokeWidth = strokeWidth,
        lineStyle = lineStyle,
        strokeScale = strokeScale
    )

    val xw = 1.5f * strokeScale
    drawLine(color, Offset(left, top), Offset(right, bottom), strokeWidth = xw)
    drawLine(color, Offset(right, top), Offset(left, bottom), strokeWidth = xw)

    if (rotationRad != 0f) {
        val arrowLen = halfSize + 15f * strokeScale
        val ax = center.x + arrowLen * cos(rotationRad)
        val ay = center.y + arrowLen * sin(rotationRad)
        drawLine(color, center, Offset(ax, ay), strokeWidth = 2f * strokeScale)
    }
}

/** 块内线宽系数：把外层线宽系数按块缩放（含预览的 avgScale）除回去 */
internal fun blockContentStrokeScale(strokeScale: Float, blockScale: Float): Float =
    if (abs(blockScale) > 0.0001f) strokeScale / abs(blockScale) else strokeScale

/** 图块缩略图预览的外留边（Canvas 像素）。 */
internal const val BLOCK_PREVIEW_PADDING = 4f

/** 闪电线型 X 标记伸出路径的最大距离系数（drawXMarkOnSegment 半长 16×strokeScale + 自身线宽 1×strokeScale）。 */
private const val LIGHTNING_X_PAD_FACTOR = 17f

/**
 * 块内容在块局部坐标系下的 AABB（与 [drawBlockContents] 实际绘制同口径）。
 *
 * 预览缩略图原先自己算 bounds：矩形只用未旋转 corners、椭圆只取 max(|dx|,|dy|) 当正圆、
 * 嵌套块直接跳过——形状一旋转或带椭圆/嵌套就跟画布对不上。这里统一按真实渲染口径算：
 * - 矩形用 [DrawingPrimitive.RectanglePrimitive.worldBounds]（绕 AABB 中心旋转）；
 * - 椭圆用 rx/ry + rotation（`computeBounds`）；
 * - 手绘按平滑样条包络，文字/数字/区间按字体度量（无 Paint 时退化为保守估算）；
 * - 带圈数字/区间标注按 [screenScale] 走与渲染相同的屏幕字号兜底与布局（[NumberLabelLayout] /
 *   [RangeLabelLayout]），避免缩略图里被最小字号撑大后裁切；
 * - 嵌套块按 [blockMapPoint]（与渲染矩阵同源）映射内层内容包围盒，定义缺失/空块用占位方块；
 * - 描边图形外扩半个线宽（strokeWidth × lineScaleFactor）；闪电线型再外扩 X 标记；
 * - `visiting` 只用于包围盒递归防环；预览绘制前由 [previewCycleSafeDefs] 把环上定义置空走占位。
 */
internal fun blockContentBounds(
    primitives: List<DrawingPrimitive>,
    blockDefs: List<BlockDef> = emptyList(),
    measurePaint: Paint? = null,
    screenScale: Float? = null,
    visiting: Set<String> = emptySet()
): FloatArray? {
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    var has = false
    fun add(b: FloatArray?) {
        if (b == null) return
        has = true
        if (b[0] < minX) minX = b[0]
        if (b[1] < minY) minY = b[1]
        if (b[2] > maxX) maxX = b[2]
        if (b[3] > maxY) maxY = b[3]
    }
    for (p in primitives) add(primitiveLocalBounds(p, blockDefs, measurePaint, screenScale, visiting))
    return if (has) floatArrayOf(minX, minY, maxX, maxY) else null
}

private fun primitiveLocalBounds(
    p: DrawingPrimitive,
    blockDefs: List<BlockDef>,
    measurePaint: Paint?,
    screenScale: Float?,
    visiting: Set<String>
): FloatArray? = when (p) {
    is DrawingPrimitive.FreehandPath -> p.computeBounds(null)?.let { b ->
        val lf = abs(p.lineScaleFactor)
        // computeBounds 固定按 pad = strokeWidth 包络；渲染描边半宽是 strokeWidth×lf/2，lf>2 时需补差
        val halfStroke = p.strokeWidth * lf * 0.5f
        val deficit = maxOf(0f, halfStroke - p.strokeWidth)
        expandBounds(b, deficit + lightningPad(p))
    }
    is DrawingPrimitive.RectanglePrimitive -> {
        val lf = abs(p.lineScaleFactor)
        expandBounds(p.worldBounds(), p.strokeWidth * lf * 0.5f + lightningPad(p))
    }
    is DrawingPrimitive.CirclePrimitive -> p.computeBounds(measurePaint)?.let {
        val lf = abs(p.lineScaleFactor)
        expandBounds(it, p.strokeWidth * lf * 0.5f + lightningPad(p))
    }
    is DrawingPrimitive.ArcPrimitive -> p.computeBounds(measurePaint)?.let {
        val lf = abs(p.lineScaleFactor)
        expandBounds(it, p.strokeWidth * lf * 0.5f + lightningPad(p))
    }
    is DrawingPrimitive.PolylinePrimitive -> p.computeBounds(null)?.let { b ->
        val lf = abs(p.lineScaleFactor)
        // computeBounds 固定按 pad = strokeWidth 包络；渲染描边半宽是 strokeWidth×lf/2，lf>2 时需补差
        val halfStroke = p.strokeWidth * lf * 0.5f
        expandBounds(b, maxOf(0f, halfStroke - p.strokeWidth) + lightningPad(p))
    }
    is DrawingPrimitive.LinePrimitive -> {
        val pad = p.strokeWidth * abs(p.lineScaleFactor) * 0.5f + lightningPad(p)
        floatArrayOf(
            minOf(p.startX, p.endX) - pad, minOf(p.startY, p.endY) - pad,
            maxOf(p.startX, p.endX) + pad, maxOf(p.startY, p.endY) + pad
        )
    }
    is DrawingPrimitive.NumberLabelPrimitive -> numberLabelBounds(p, measurePaint, screenScale)
    is DrawingPrimitive.TextPrimitive -> textLabelBounds(p, measurePaint)
    is DrawingPrimitive.RangeLabelPrimitive -> rangeLabelBounds(p, measurePaint, screenScale)
    is DrawingPrimitive.BlockRefPrimitive ->
        nestedBlockBounds(p, blockDefs, measurePaint, screenScale, visiting)
    is DrawingPrimitive.FillRegionPrimitive -> p.computeBounds(null)
}

private fun expandBounds(b: FloatArray, pad: Float): FloatArray {
    if (!pad.isFinite() || pad <= 0f) return b
    return floatArrayOf(b[0] - pad, b[1] - pad, b[2] + pad, b[3] + pad)
}

private fun lightningPad(p: DrawingPrimitive): Float =
    if (p.lineStyle.type == LineType.LIGHTNING) LIGHTNING_X_PAD_FACTOR * abs(p.lineScaleFactor) else 0f

/** 相对锚点 (x,y) 的局部矩形旋转后取世界 AABB（用于数字/文字带自转角的包围盒）。 */
private fun rotatedLocalRectBounds(
    x: Float, y: Float,
    lx0: Float, ly0: Float, lx1: Float, ly1: Float,
    rotation: Float
): FloatArray {
    if (abs(rotation) < 0.001f) return floatArrayOf(x + lx0, y + ly0, x + lx1, y + ly1)
    val c = cos(rotation); val s = sin(rotation)
    val localX = floatArrayOf(lx0, lx1, lx1, lx0)
    val localY = floatArrayOf(ly0, ly0, ly1, ly1)
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    for (i in 0 until 4) {
        val wx = x + localX[i] * c - localY[i] * s
        val wy = y + localX[i] * s + localY[i] * c
        if (wx < minX) minX = wx
        if (wy < minY) minY = wy
        if (wx > maxX) maxX = wx
        if (wy > maxY) maxY = wy
    }
    return floatArrayOf(minX, minY, maxX, maxY)
}

private fun textLabelBounds(
    p: DrawingPrimitive.TextPrimitive,
    measurePaint: Paint?
): FloatArray {
    if (measurePaint != null) p.computeBounds(measurePaint)?.let { return it }
    // 无 Paint 回退：Paint.textSize = fontSize×1.3，粗体拉丁/中文按偏高字宽保守估算
    val hw = 0.7f * p.fontSize * p.text.length.coerceAtLeast(1)
    val hh = 0.75f * p.fontSize
    return rotatedLocalRectBounds(p.x, p.y, -hw, -hh, hw, hh, p.rotation)
}

private fun numberLabelBounds(
    p: DrawingPrimitive.NumberLabelPrimitive,
    measurePaint: Paint?,
    screenScale: Float?
): FloatArray {
    val fs = when {
        screenScale != null -> NumberLabelLayout.visibleFontSize(p.fontSize, p.circled, screenScale)
        p.fontSize.isFinite() && p.fontSize > 0f -> p.fontSize
        else -> 1f
    }
    val text = p.value.toString()
    var hw: Float
    var top: Float
    var bottom: Float
    var ringRadius = 0f
    var ringCenterY = 0f
    var ringStrokeHalf = 0f
    if (measurePaint != null) {
        measurePaint.textSize = fs * NumberLabelLayout.TEXT_SIZE_FACTOR
        val textWidth = measurePaint.measureText(text)
        val fm = measurePaint.fontMetrics
        // 与 drawNumberLabel 一致：基线在锚点下方 fs×TEXT_BASELINE_OFFSET
        val baseline = fs * NumberLabelLayout.TEXT_BASELINE_OFFSET
        hw = textWidth / 2f
        top = baseline + fm.ascent
        bottom = baseline + fm.descent
        if (p.circled) {
            ringRadius = NumberLabelLayout.ringRadius(textWidth, fs)
            ringCenterY = -fs * NumberLabelLayout.RING_CENTER_OFFSET
            val sw = NumberLabelLayout.ringStrokeWidth(
                p.strokeWidth * p.lineScaleFactor, ringRadius, true, screenScale ?: 1f
            )
            ringStrokeHalf = sw / 2f
        }
    } else {
        // 无 Paint 回退：Paint.textSize = fs×1.3，数字/粗体按偏高字宽保守估算
        val textWidth = 0.8f * fs * text.length.coerceAtLeast(1)
        hw = textWidth / 2f
        top = -0.7f * fs
        bottom = 0.7f * fs
        if (p.circled) {
            ringRadius = NumberLabelLayout.ringRadius(textWidth, fs)
            ringCenterY = -fs * NumberLabelLayout.RING_CENTER_OFFSET
            ringStrokeHalf = ringRadius * NumberLabelLayout.MAX_RING_STROKE_RATIO / 2f
        }
    }
    var lx0 = -hw; var lx1 = hw
    var ly0 = top; var ly1 = bottom
    if (p.circled) {
        val outer = ringRadius + ringStrokeHalf
        lx0 = minOf(lx0, -outer); lx1 = maxOf(lx1, outer)
        ly0 = minOf(ly0, ringCenterY - outer); ly1 = maxOf(ly1, ringCenterY + outer)
    }
    return rotatedLocalRectBounds(p.x, p.y, lx0, ly0, lx1, ly1, p.rotation)
}

private fun rangeLabelBounds(
    p: DrawingPrimitive.RangeLabelPrimitive,
    measurePaint: Paint?,
    screenScale: Float?
): FloatArray {
    val fs: Float
    val half: Float
    val wingWorld: Float
    val strokeWidth: Float
    if (screenScale != null) {
        fs = RangeLabelLayout.visibleFontSize(p.fontSize, screenScale)
        half = RangeLabelLayout.visibleArrowHalfLength(p.arrowSpan, p.fontSize, screenScale)
        wingWorld = RangeLabelLayout.visibleWingLength(maxOf(4f, fs * 0.3f), fs, screenScale)
        strokeWidth = RangeLabelLayout.visibleStrokeWidth(2f, p.lineScaleFactor, fs, screenScale)
    } else {
        fs = if (p.fontSize.isFinite() && p.fontSize > 0f) p.fontSize else 1f
        half = RangeLabelLayout.arrowHalfLength(p.arrowSpan)
        wingWorld = maxOf(4f, fs * 0.3f)
        strokeWidth = 2f * p.lineScaleFactor
    }
    val layout = RangeLabelLayout.compute(
        storedRotation = p.rotation, x = p.x, y = p.y, fontSize = fs,
        arrowSpan = p.arrowSpan, reversed = p.reversed,
        numberAngle = RangeLabelLayout.numberAngleFor(p.numbersFaceLeft),
        halfLength = half
    )
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    fun include(px: Float, py: Float) {
        if (px < minX) minX = px
        if (py < minY) minY = py
        if (px > maxX) maxX = px
        if (py > maxY) maxY = py
    }
    val halfStroke = abs(strokeWidth) / 2f
    fun includeStroked(px: Float, py: Float) {
        include(px - halfStroke, py - halfStroke)
        include(px + halfStroke, py + halfStroke)
    }
    val cosA = cos(layout.arrowAngle); val sinA = sin(layout.arrowAngle)
    includeStroked(p.x - half * cosA, p.y - half * sinA)
    includeStroked(p.x + half * cosA, p.y + half * sinA)
    // 箭头两翼：尖端在结束端（reversed 在起始端）
    val dirSign = if (p.reversed) -1f else 1f
    val tipX = p.x + dirSign * half * cosA
    val tipY = p.y + dirSign * half * sinA
    val (wing1, wing2) = RangeLabelLayout.arrowheadWingOffsets(layout.arrowAngle, p.reversed)
    includeStroked(tipX + wingWorld * wing1.first, tipY + wingWorld * wing1.second)
    includeStroked(tipX + wingWorld * wing2.first, tipY + wingWorld * wing2.second)

    val startText = if (p.reversed) p.endValue.toString() else p.startValue.toString()
    val endText = if (p.reversed) p.startValue.toString() else p.endValue.toString()
    fun includeText(text: String, placement: RangeTextPlacement) {
        val textWidth: Float; val halfH: Float
        if (measurePaint != null) {
            measurePaint.textSize = fs
            textWidth = measurePaint.measureText(text)
            val fm = measurePaint.fontMetrics
            halfH = (fm.descent - fm.ascent) / 2f
        } else {
            textWidth = 0.8f * fs * text.length.coerceAtLeast(1)
            halfH = 0.6f * fs
        }
        // 两端数字各按自己的绘制角绕锚点旋转（不随区间旋转角整体转盒子）
        val c = cos(placement.angle); val s = sin(placement.angle)
        val hw = textWidth / 2f
        include(placement.x - hw * c - halfH * s, placement.y - hw * s + halfH * c)
        include(placement.x + hw * c - halfH * s, placement.y + hw * s + halfH * c)
        include(placement.x + hw * c + halfH * s, placement.y + hw * s - halfH * c)
        include(placement.x - hw * c + halfH * s, placement.y - hw * s - halfH * c)
    }
    includeText(startText, layout.startText)
    includeText(endText, layout.endText)
    return floatArrayOf(minX, minY, maxX, maxY)
}

private fun nestedBlockBounds(
    p: DrawingPrimitive.BlockRefPrimitive,
    blockDefs: List<BlockDef>,
    measurePaint: Paint?,
    screenScale: Float?,
    visiting: Set<String>
): FloatArray? {
    val inner = blockDefs.find { it.id == p.blockDefId }
    if (inner != null && inner.primitives.isNotEmpty() && p.blockDefId !in visiting) {
        // 内层局部单位 → 屏幕像素的等效缩放 = 外层 screenScale × |块引用 scale|
        val innerScreenScale = screenScale?.let { it * abs(p.scale) }
        val cb = blockContentBounds(
            inner.primitives, blockDefs, measurePaint, innerScreenScale, visiting + p.blockDefId
        )
        if (cb == null) return null
        // 与 BlockRender.withBlockTransform 同一映射（model.BlockTransform.blockMapPoint）
        val centroid = blockContentCentroid(inner.primitives) ?: Point2D(0f, 0f)
        fun map(wx: Float, wy: Float): Point2D = blockMapPoint(wx, wy, p, centroid)
        val pts = listOf(
            map(cb[0], cb[1]), map(cb[2], cb[1]),
            map(cb[2], cb[3]), map(cb[0], cb[3])
        )
        return floatArrayOf(
            pts.minOf { it.x }, pts.minOf { it.y },
            pts.maxOf { it.x }, pts.maxOf { it.y }
        )
    }
    // 定义缺失/空块：drawBlockRef 画占位方块（半边长 30×scale×strokeScale，箭线再伸 15×strokeScale，
    // 预览顶层 strokeScale = lineScaleFactor）
    val h = (30f * abs(p.scale) + 15f) * abs(p.lineScaleFactor)
    return floatArrayOf(p.x - h, p.y - h, p.x + h, p.y + h)
}

/**
 * 预览防环：若从 [root] 可达的块引用存在 A→B→A / 自引用，把环上定义在传给渲染与 bounds 的列表里
 * 置为空块——drawBlockRef 对空块走占位分支，既终止递归（避免预览阶段 StackOverflow）
 * 又与包围盒的占位口径一致。只在预览路径使用，不改变主画布渲染行为。
 */
private fun previewCycleSafeDefs(root: BlockDef, blockDefs: List<BlockDef>): List<BlockDef> {
    val defsById = HashMap<String, BlockDef>()
    for (d in blockDefs) if (d.id !in defsById) defsById[d.id] = d
    // 根块自身内容由 drawBlockContents(bd = root) 直接绘制，其引用解析以 root 当前内容为准
    defsById[root.id] = root
    val state = HashMap<String, Int>()  // 1=在栈上，2=已完成
    val cyclic = HashSet<String>()
    fun dfs(id: String, stack: MutableList<String>) {
        val st = state[id]
        if (st == 2) return
        if (st == 1) {
            val idx = stack.indexOf(id)
            if (idx >= 0) for (i in idx until stack.size) cyclic.add(stack[i])
            return
        }
        state[id] = 1
        stack.add(id)
        val def = defsById[id]
        if (def != null) {
            for (prim in def.primitives) {
                if (prim is DrawingPrimitive.BlockRefPrimitive && prim.blockDefId in defsById) {
                    dfs(prim.blockDefId, stack)
                }
            }
        }
        stack.removeAt(stack.size - 1)
        state[id] = 2
    }
    dfs(root.id, ArrayList())
    if (cyclic.isEmpty()) return blockDefs
    return blockDefs.map { if (it.id in cyclic) it.copy(primitives = emptyList()) else it }
}

/** 预览缩放与锚点：图块内容包围盒中心落在缩略图 Canvas 中心，四周留 [padding]。 */
internal data class BlockPreviewFit(val scale: Float, val anchor: Offset)

internal fun blockPreviewFit(
    bounds: FloatArray,
    centroid: Point2D,
    canvasWidth: Float,
    canvasHeight: Float,
    padding: Float = BLOCK_PREVIEW_PADDING
): BlockPreviewFit {
    val bw = bounds[2] - bounds[0]
    val bh = bounds[3] - bounds[1]
    val sx = (canvasWidth - padding * 2f) / bw.coerceAtLeast(1f)
    val sy = (canvasHeight - padding * 2f) / bh.coerceAtLeast(1f)
    val s = minOf(sx, sy)
    val bcx = (bounds[0] + bounds[2]) / 2f
    val bcy = (bounds[1] + bounds[3]) / 2f
    // drawBlockContents 锚定语义：内容形心落 anchor → 反推使包围盒中心落画布中心
    return BlockPreviewFit(
        scale = s,
        anchor = Offset(
            canvasWidth / 2f - s * (bcx - centroid.x),
            canvasHeight / 2f - s * (bcy - centroid.y)
        )
    )
}

/**
 * 图块缩略图预览绘制：唯一入口仍走 [drawBlockContents]（与画布 drawBlockRef 同一路径），
 * 只负责把块内容按内容包围盒等比缩放进缩略图并居中。
 *
 * 参数口径等价于「画布以 canvasScale = fit.scale 显示一个 scale=1 的块引用」：
 * contentStrokeScale / dashScale = 1、refStrokeWidth 取块内基准使 lwScale=1、
 * screenScale = fit.scale 供屏幕像素兜底；深色提亮由 dark 传给 drawPrimitive（与画布同源）。
 */
internal fun DrawScope.drawBlockPreview(
    bd: BlockDef,
    blockDefs: List<BlockDef> = emptyList(),
    measurePaint: Paint? = null,
    padding: Float = BLOCK_PREVIEW_PADDING,
    dark: Boolean = false
) {
    if (bd.primitives.isEmpty()) return
    val defs = previewCycleSafeDefs(bd, blockDefs)
    val initialBounds = blockContentBounds(bd.primitives, defs, measurePaint) ?: return
    val centroid = blockContentCentroid(bd.primitives) ?: Point2D(0f, 0f)
    var fit = blockPreviewFit(initialBounds, centroid, size.width, size.height, padding)
    if (!fit.scale.isFinite() || fit.scale <= 0f) return
    // 屏幕像素字号兜底（带圈数字/区间标注）随 fit.scale 放大：按等效 screenScale 重算 bounds 再适配
    for (i in 0 until 5) {
        val ss = abs(fit.scale).coerceAtLeast(1e-4f)
        val refined = blockContentBounds(bd.primitives, defs, measurePaint, screenScale = ss) ?: break
        val next = blockPreviewFit(refined, centroid, size.width, size.height, padding)
        if (!next.scale.isFinite() || next.scale <= 0f) break
        val converged = abs(next.scale - fit.scale) <= 1e-4f * maxOf(1f, abs(fit.scale))
        fit = next
        if (converged) break
    }
    drawBlockContents(
        bd = bd,
        blockDefs = defs,
        anchor = fit.anchor,
        rotationRad = 0f,
        scale = fit.scale,
        contentStrokeScale = 1f,
        dashScale = 1f,
        alpha = 1f,
        refStrokeWidth = blockStrokeReference(bd.primitives),
        strokeFloorScale = 1f,
        flipX = false,
        flipY = false,
        screenScale = abs(fit.scale).coerceAtLeast(1e-4f),
        dark = dark
    )
}
