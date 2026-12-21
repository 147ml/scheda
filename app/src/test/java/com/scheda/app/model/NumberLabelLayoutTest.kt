package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 带圈数字可见性与圈线宽纯函数单测（NumberLabelLayout）。
 *
 * 回归点：旧画布把给细线路径用的屏幕线宽下限系数
 * `(MIN_SCREEN_STROKE_PX / canvasScale) / PATH_MIN_STROKE_WIDTH`（PATH_MIN=0.1）
 * 直接乘 1.5 传给带圈数字，相当于把 1.5px 屏幕下限放大 15 倍成恒定 22.5px 圈线；
 * 缩小时圈半径跌到几像素、数字也缩没，圈线却一直 22.5px → 实心圆点。
 */
class NumberLabelLayoutTest {

    /** 两字符（如「46」）粗体文字的近似宽度：0.6em × 2 × textSize(=1.3×fontSize) */
    private fun twoDigitTextWidth(fs: Float): Float = 1.56f * fs

    private fun singleDigitTextWidth(fs: Float): Float = 0.78f * fs

    private val scales = listOf(0.0003f, 0.001f, 0.01f, 0.1f, 0.5f, 1f, 2f, 10f, 50f)

    @Test
    fun minVisibleWorld_convertsScreenPixelsToWorldUnits() {
        assertEquals(11f, NumberLabelLayout.minVisibleWorld(11f, 1f), 1e-4f)
        assertEquals(1100f, NumberLabelLayout.minVisibleWorld(11f, 0.01f), 1e-2f)
        assertEquals(1.5f / 10f, NumberLabelLayout.minVisibleWorld(1.5f, 10f), 1e-4f)
        // 非法缩放回退 1，不产生 NaN/Infinity
        assertEquals(11f, NumberLabelLayout.minVisibleWorld(11f, 0f), 1e-4f)
        assertEquals(1.5f, NumberLabelLayout.minVisibleWorld(1.5f, Float.NaN), 1e-4f)
    }

    @Test
    fun circledFontSize_flooredToMinScreenPxOnAllScales() {
        for (s in scales) {
            val fs = NumberLabelLayout.visibleFontSize(30f, circled = true, screenScale = s)
            // 屏幕字号 = fs × s 恒 ≥ 11px
            assertTrue("scale=$s 屏幕字号应 ≥11px，实际 ${fs * s}", fs * s >= NumberLabelLayout.MIN_SCREEN_FONT_PX - 1e-3f)
            // 正常/放大缩放保持原字号，不被人为压小
            if (30f * s >= NumberLabelLayout.MIN_SCREEN_FONT_PX) {
                assertEquals("scale=$s 应保持原字号", 30f, fs, 1e-4f)
            }
        }
    }

    @Test
    fun uncircledFontSize_neverFloored() {
        for (s in scales) {
            assertEquals("scale=$s 非带圈数字不应被屏幕兜底改字号", 30f,
                NumberLabelLayout.visibleFontSize(30f, circled = false, screenScale = s), 1e-4f)
        }
    }

    @Test
    fun ringRadius_usesMaxOfTextHalfWidthAndFontFloor() {
        val fs = 30f
        // 双字符：文字宽一半 > fontSize×0.65（15×1.15=17.25）→ 由文字宽决定
        val two = NumberLabelLayout.ringRadius(twoDigitTextWidth(fs), fs)
        assertEquals(twoDigitTextWidth(fs) / 2f * NumberLabelLayout.RADIUS_PADDING, two, 1e-4f)
        assertTrue(two > 15f * NumberLabelLayout.RADIUS_PADDING)

        // 单字符：0.65×fs 更大 → 由字号决定
        val one = NumberLabelLayout.ringRadius(singleDigitTextWidth(fs), fs)
        assertEquals(fs * 0.65f * NumberLabelLayout.RADIUS_PADDING, one, 1e-4f)
    }

    @Test
    fun ringStrokeWidth_thinScreenFloorIsNotInflated15x() {
        // 旧 bug：任意 canvasScale 下圈线屏幕宽度被固定成 1.5×15 = 22.5px。
        // 修复后：缩小时屏幕圈线恒为 1.5px（屏幕像素下限），不再随 1/scale 放大成 22.5px。
        for (s in listOf(0.0003f, 0.001f, 0.01f, 0.1f)) {
            val fs = NumberLabelLayout.visibleFontSize(30f, true, s)
            val radius = NumberLabelLayout.ringRadius(twoDigitTextWidth(fs), fs)
            val w = NumberLabelLayout.ringStrokeWidth(5f, radius, true, s)
            val screenW = w * s
            assertEquals("scale=$s 缩小时圈线应为屏幕 1.5px 下限", 1.5f, screenW, 1e-2f)
            assertTrue("scale=$s 圈线不应膨胀到旧 bug 的 22.5px", screenW < 2.5f)
            // 圈内净半径必须仍能容纳文字
            assertTrue("scale=$s 圈线不应盖住数字", radius - w / 2f > twoDigitTextWidth(fs) / 2f)
        }
        // 0.5× 时基础世界线宽 5 仍占主导，但被圈半径 16% 封顶：屏幕 2.15px（旧实现是 22.5px）
        val s = 0.5f
        val fs = NumberLabelLayout.visibleFontSize(30f, true, s)
        val radius = NumberLabelLayout.ringRadius(twoDigitTextWidth(fs), fs)
        val w = NumberLabelLayout.ringStrokeWidth(5f, radius, true, s)
        assertEquals(radius * NumberLabelLayout.MAX_RING_STROKE_RATIO, w, 1e-4f)
        assertEquals(2.15f, w * s, 0.01f)
        assertTrue("0.5× 圈线不应盖住数字", radius - w / 2f > twoDigitTextWidth(fs) / 2f)
    }

    @Test
    fun ringStrokeWidth_neverExceedsRadiusRatioAtAnyScale() {
        for (s in scales) {
            val fs = NumberLabelLayout.visibleFontSize(30f, true, s)
            val radius = NumberLabelLayout.ringRadius(twoDigitTextWidth(fs), fs)
            // 极端基础线宽（strokeWidth=40 × 线宽倍率 4 = 160）也不得超过半径占比上限
            val w = NumberLabelLayout.ringStrokeWidth(160f, radius, true, s)
            assertTrue("scale=$s 圈线宽不得超过半径×${NumberLabelLayout.MAX_RING_STROKE_RATIO}",
                w <= radius * NumberLabelLayout.MAX_RING_STROKE_RATIO + 1e-4f)
            assertTrue("scale=$s 圈线宽必须为正", w > 0f)
        }
    }

    @Test
    fun ringStrokeWidth_screenMinimumSurvivesTinyRadius() {
        // 极小圈（半径接近屏幕 8px）时上下限矛盾：保屏幕下限，不出现 min>max 导致异常
        val radiusPx = 8f
        val w = NumberLabelLayout.ringStrokeWidth(0.01f, radiusPx, true, 1f)
        assertEquals(NumberLabelLayout.MIN_SCREEN_RING_STROKE_PX, w, 1e-4f)
        // 圈内仍能容纳单字符文字（0.78×11/2 ≈ 4.3px < 8 - 0.75）
        assertTrue(radiusPx - w / 2f > singleDigitTextWidth(11f) / 2f)
    }

    @Test
    fun ringStrokeWidth_atNormalAndHighZoomStaysBounded() {
        // 1:1：fs=30 双字符半径≈26.9，基础线宽 5px 被压到半径 16% 以内（≈4.3px），不再盖住数字
        val fs1 = NumberLabelLayout.visibleFontSize(30f, true, 1f)
        val r1 = NumberLabelLayout.ringRadius(twoDigitTextWidth(fs1), fs1)
        val w1 = NumberLabelLayout.ringStrokeWidth(5f, r1, true, 1f)
        assertTrue(w1 <= r1 * 0.16f + 1e-3f)
        assertTrue(w1 >= 1.5f - 1e-3f)

        // 放大 10×：屏幕线宽同比放大但相对半径占比恒定有界
        val fs2 = NumberLabelLayout.visibleFontSize(30f, true, 10f)
        val r2 = NumberLabelLayout.ringRadius(twoDigitTextWidth(fs2), fs2)
        val w2 = NumberLabelLayout.ringStrokeWidth(5f, r2, true, 10f)
        assertTrue(w2 <= r2 * 0.16f + 1e-3f)
        assertTrue(w2 * 10f / (r2 * 10f) <= 0.16f + 1e-4f)
    }

    @Test
    fun uncircledRingStroke_isUntouched() {
        // 非带圈数字没有外圈：helper 不应影响其基础线宽
        assertEquals(7f, NumberLabelLayout.ringStrokeWidth(7f, 26f, false, 0.0003f), 1e-4f)
    }

    @Test
    fun screenSpaceRingStroke_floorsAt15pxAndCapsAtRatio() {
        // 预览层屏幕 px：极细基础线 → 1.5px
        assertEquals(1.5f, NumberLabelLayout.ringStrokeWidthPx(0.2f, 30f), 1e-4f)
        // 极粗基础线 → 半径 16%
        val capped = NumberLabelLayout.ringStrokeWidthPx(100f, 30f)
        assertEquals(30f * 0.16f, capped, 1e-4f)
        // 极小圈（半径 8px）时保 1.5px 下限
        assertEquals(1.5f, NumberLabelLayout.ringStrokeWidthPx(0.5f, 8f), 1e-4f)
    }

    @Test
    fun glowInflate_boundedByRadiusAtSmallBadge() {
        // 正常字号半径 ≈24.8px：外扩上限为半径 40% ≈ 9.92px（比 14px 略收，不盖住圈内数字）
        assertEquals(24.8f * 0.4f, NumberLabelLayout.boundedGlowInflate(14f, 24.8f), 1e-2f)
        // 未超过上限的外扩原样保留
        assertEquals(8f, NumberLabelLayout.boundedGlowInflate(8f, 24.8f), 1e-3f)
        // 极小缩放兜底后圈半径只有 ~9px：14px 外扩被压到 3.6px，不会形成大蓝盘
        assertEquals(9f * 0.4f, NumberLabelLayout.boundedGlowInflate(14f, 9f), 1e-3f)
        assertEquals(0f, NumberLabelLayout.boundedGlowInflate(-1f, 9f), 1e-4f)
    }

    @Test
    fun blockScaleUsesLocalToScreenFactor() {
        // 块内局部单位：canvasScale=1、块缩放=10 → 局部→屏幕系数=10；
        // 最小可见字号/圈线在局部坐标里是 11/10、1.5/10，×10 后屏幕仍为 11px / 1.5px。
        val s = 1f * 10f
        val fs = NumberLabelLayout.visibleFontSize(30f, true, s)
        assertEquals("块放大时无需兜底字号", 30f, fs, 1e-4f)
        // 基础线宽 5 世界单位未被上限/下限挤压：保持原线宽
        val w = NumberLabelLayout.ringStrokeWidth(5f, 100f, true, s)
        assertEquals(5f, w, 1e-4f)
        // 极细基础线宽被屏幕下限抬起：局部 1.5/10 = 0.15，×10 后屏幕恰好 1.5px
        val wMin = NumberLabelLayout.ringStrokeWidth(0.01f, 100f, true, s)
        assertEquals("最小圈线在局部坐标 = 1.5/10", 0.15f, wMin, 1e-4f)
        assertEquals("换回屏幕仍是 1.5px", 1.5f, wMin * s, 1e-4f)

        // 块缩小到 0.1×：局部单位比屏幕像素大 10 倍，canvasScale=1 → s=0.1
        val sSmall = 0.1f
        val fsSmall = NumberLabelLayout.visibleFontSize(30f, true, sSmall)
        assertEquals(110f, fsSmall, 1e-3f)
        assertEquals(11f, fsSmall * sSmall, 1e-3f)
    }
}
