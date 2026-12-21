package com.scheda.app.ui.canvas

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.DrawingPrimitive
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 深色画布渲染提亮（仅显示层）。
 *
 * 图元存的是绝对色（默认黑线），深色画布上会隐没；导出 / 分享仍是白底、不能用提亮后的颜色。
 * 所以只在屏幕绘制时做映射，不改图元存储色、保存、DXF / 图片导出与分享图。
 *
 * 映射公式（HSL 口径，保持色相与饱和度，只抬明度）：
 *   luma = 0.299R + 0.587G + 0.114B（sRGB 感知亮度）
 *   luma >= [DARK_BRIGHTEN_LUMA_THRESHOLD] → 原色返回（亮色保持）
 *   否则 t = (阈值 - luma) / 阈值 ∈ [0,1]，
 *       L' = L + ([DARK_BRIGHTEN_MAX_LIGHTNESS] - L) * t（L 为 HSL 明度），
 *       H / S / alpha 不变，再由 HSL 还原 RGB。
 * 于是纯黑 → 近白（#EBEBEB 级）、深灰 → 浅灰、纯红仍红、纯蓝仍蓝（只是更亮）；
 * 浅色模式不调用本映射，颜色原样。
 */
internal const val DARK_BRIGHTEN_LUMA_THRESHOLD = 0.5f
internal const val DARK_BRIGHTEN_MAX_LIGHTNESS = 0.92f

/** 屏幕渲染取色：浅色原样返回；深色画布把深色向白提亮。 */
internal fun canvasRenderColor(color: Color, darkCanvas: Boolean): Color =
    if (darkCanvas) brightenForDarkCanvas(color) else color

/** 图元屏幕渲染取色（只改显示，不动 [DrawingPrimitive.color] 存储值）。 */
internal fun DrawingPrimitive.renderColor(darkCanvas: Boolean): Color =
    canvasRenderColor(color, darkCanvas)

/** 深色画布上的深色提亮纯函数：保持色相 / 饱和度 / alpha，只调 HSL 明度。 */
internal fun brightenForDarkCanvas(color: Color): Color {
    val alpha = color.alpha
    if (alpha <= 0f) return color
    val r = color.red
    val g = color.green
    val b = color.blue
    val luma = 0.299f * r + 0.587f * g + 0.114f * b
    if (luma >= DARK_BRIGHTEN_LUMA_THRESHOLD) return color

    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val lightness = (maxC + minC) / 2f
    val delta = maxC - minC
    val t = ((DARK_BRIGHTEN_LUMA_THRESHOLD - luma) / DARK_BRIGHTEN_LUMA_THRESHOLD).coerceIn(0f, 1f)
    val newL = lightness + (DARK_BRIGHTEN_MAX_LIGHTNESS - lightness).coerceAtLeast(0f) * t

    // 灰度（无彩）：三通道同值，直接按目标明度返回
    if (delta <= 1e-6f) {
        return Color(newL, newL, newL, alpha)
    }

    // 有色：从 RGB 提取 HSL 的 H/S，再用原 H/S + 新 L 还原 RGB
    val saturation = (delta / (1f - abs(2f * lightness - 1f)).coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
    val hue = when (maxC) {
        r -> ((g - b) / delta + if (g < b) 6f else 0f)
        g -> ((b - r) / delta + 2f)
        else -> ((r - g) / delta + 4f)
    } * 60f
    val c = (1f - abs(2f * newL - 1f)) * saturation
    val hp = hue / 60f
    val x = c * (1f - abs(hp % 2f - 1f))
    val (r1, g1, b1) = when {
        hp < 1f -> Triple(c, x, 0f)
        hp < 2f -> Triple(x, c, 0f)
        hp < 3f -> Triple(0f, c, x)
        hp < 4f -> Triple(0f, x, c)
        hp < 5f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = newL - c / 2f
    return Color(
        (r1 + m).coerceIn(0f, 1f),
        (g1 + m).coerceIn(0f, 1f),
        (b1 + m).coerceIn(0f, 1f),
        alpha
    )
}
