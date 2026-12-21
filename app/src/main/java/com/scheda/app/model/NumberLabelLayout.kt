package com.scheda.app.model

import kotlin.math.max

/**
 * 带圈数字（[DrawingPrimitive.NumberLabelPrimitive] 且 `circled = true`）的可见性与线宽纯函数。
 *
 * 画布绘制、选中光晕、待确认/选择变换预览共用这一份口径：
 * - 缩小到屏幕尺寸不足时，把圈内数字与圈半径抬到屏幕最小可见尺寸，任意视图缩放下都保持可读，
 *   不会缩成一个看不清数字的小点；
 * - 圈线宽取 `基础线宽` 与上下限的夹值：下限保证极小缩放下仍可见（屏幕最小像素），
 *   上限为圈半径的固定比例，防止粗线把圈内数字盖住、变成实心圆点；
 * - 这里不读 Compose/View 状态、不依赖 Android 文字测量：文字宽度由调用方按可见字号测量后传入。
 *
 * 缩放换算约定：[screenScale] 是当前坐标系局部单位 → 屏幕像素的系数
 * （主画布 = canvasScale；块内 = canvasScale × 块缩放链；屏幕空间预览 = 1）。
 * 需要按屏幕像素兜底的尺寸都除以它折算到当前坐标系，才能同时兼容主画布、块内与预览。
 */
object NumberLabelLayout {
    /** 世界字号 → Paint textSize 的换算（与历史画布/导出/预览口径一致） */
    const val TEXT_SIZE_FACTOR = 1.3f
    /** 圈半径下限系数：文字宽一半与 `fontSize × 本系数` 取大 */
    const val RADIUS_MIN_FONT_FACTOR = 0.65f
    /** 圈半径余量：包住文字再留约 15% 余量 */
    const val RADIUS_PADDING = 1.15f
    /** 圆心相对锚点的纵向偏移（fontSize 倍数，与文字视觉中心对齐） */
    const val RING_CENTER_OFFSET = 0.055f
    /** 文字基线相对锚点的纵向偏移（fontSize 倍数） */
    const val TEXT_BASELINE_OFFSET = 0.4f

    /** 带圈数字在屏幕上的最小字号（世界字号口径；Paint.textSize = 本值 × [TEXT_SIZE_FACTOR]） */
    const val MIN_SCREEN_FONT_PX = 11f
    /** 圈线在屏幕上的最小可见宽度（px） */
    const val MIN_SCREEN_RING_STROKE_PX = 1.5f
    /** 圈线宽相对圈半径的最大占比：防止线宽随缩放/线宽倍率失控盖住数字 */
    const val MAX_RING_STROKE_RATIO = 0.16f
    /** 选中光晕单边外扩相对圈半径的最大占比：极小缩放兜底字号后光晕不能变成大蓝盘 */
    const val MAX_GLOW_INFLATE_RATIO = 0.4f

    /** 屏幕像素尺寸折算到当前坐标系（世界/局部单位）后的长度。 */
    fun minVisibleWorld(minScreenPx: Float, screenScale: Float): Float {
        val s = if (screenScale.isFinite() && screenScale > 0f) screenScale else 1f
        val px = if (minScreenPx.isFinite() && minScreenPx > 0f) minScreenPx else 0f
        return px / s
    }

    /**
     * 可见字号（当前坐标系单位）。
     * 非带圈数字保持原字号（数字只由字号决定，不参与屏幕兜底）；
     * 带圈数字在缩得太小时抬到屏幕 [MIN_SCREEN_FONT_PX]。
     */
    fun visibleFontSize(fontSize: Float, circled: Boolean, screenScale: Float): Float {
        val fs = if (fontSize.isFinite() && fontSize > 0f) fontSize else 1f
        if (!circled) return fs
        return max(fs, minVisibleWorld(MIN_SCREEN_FONT_PX, screenScale))
    }

    /** 圈半径：按可见字号测得的文字宽（[textWidth]）与字号下限取大，再留 [RADIUS_PADDING] 余量。 */
    fun ringRadius(textWidth: Float, visibleFontSize: Float): Float {
        val w = if (textWidth.isFinite() && textWidth > 0f) textWidth else 0f
        val fs = if (visibleFontSize.isFinite() && visibleFontSize > 0f) visibleFontSize else 0f
        return max(w / 2f, fs * RADIUS_MIN_FONT_FACTOR) * RADIUS_PADDING
    }

    /** 圈线宽上限（当前坐标系单位）：圈半径 × [MAX_RING_STROKE_RATIO]。 */
    fun maxRingStrokeWidth(radius: Float): Float {
        val r = if (radius.isFinite() && radius > 0f) radius else 0f
        return r * MAX_RING_STROKE_RATIO
    }

    /**
     * 圈线宽（当前坐标系单位）。
     * [baseWidth] = strokeWidth × strokeScale；下限为屏幕 [MIN_SCREEN_RING_STROKE_PX] 折算值，
     * 上限为 [maxRingStrokeWidth]；上下限矛盾（极小圈）时保下限，避免线完全消失。
     */
    fun ringStrokeWidth(
        baseWidth: Float,
        radius: Float,
        circled: Boolean,
        screenScale: Float
    ): Float {
        val b = if (baseWidth.isFinite() && baseWidth > 0f) baseWidth else 0f
        if (!circled) return b
        val minW = minVisibleWorld(MIN_SCREEN_RING_STROKE_PX, screenScale)
        val maxW = max(minW, maxRingStrokeWidth(radius))
        return b.coerceIn(minW, maxW)
    }

    /**
     * 屏幕空间版本的圈线宽（预览层坐标已是屏幕 px）。
     * [basePx] 为世界线宽折算后的屏幕宽度；下限 [MIN_SCREEN_RING_STROKE_PX]，上限随圈半径。
     */
    fun ringStrokeWidthPx(basePx: Float, radiusPx: Float): Float {
        val b = if (basePx.isFinite() && basePx > 0f) basePx else 0f
        val maxW = max(MIN_SCREEN_RING_STROKE_PX, maxRingStrokeWidth(radiusPx))
        return b.coerceIn(MIN_SCREEN_RING_STROKE_PX, maxW)
    }

    /** 选中光晕单边外扩上限：不超过圈半径的 [MAX_GLOW_INFLATE_RATIO]。 */
    fun boundedGlowInflate(inflate: Float, radius: Float): Float {
        val i = if (inflate.isFinite() && inflate > 0f) inflate else 0f
        val r = if (radius.isFinite() && radius > 0f) radius else 0f
        return minOf(i, r * MAX_GLOW_INFLATE_RATIO)
    }
}
