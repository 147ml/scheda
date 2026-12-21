package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 区间数字朝向纯函数 RangeLabelLayout 的单元测试。
 *
 * 核心断言：显示只由图元存储的布局旋转角决定，与全局横屏开关无关——
 * 两端数字绘制角默认 0（朝下/正向），numberAngle=π/2 时为朝左（锚点与箭头不变），
 * 区间线沿布局方向（横向区间 0 / 竖向区间 π/2）。
 */
class RangeLabelLayoutTest {

    private val tol = 1e-4f
    private val px = 100f
    private val py = 200f
    private val fs = 30f
    private val span = 1f

    /** 期望锚点（由局部偏移绕箭头朝向旋转） */
    private fun rotated(x: Float, y: Float, angle: Float, lx: Float, ly: Float): Pair<Float, Float> {
        val c = cos(angle); val s = sin(angle)
        return (x + lx * c - ly * s) to (y + lx * s + ly * c)
    }

    private fun assertAngle(expected: Float, actual: Float) {
        assertTrue(
            "角度不符 expected=$expected actual=$actual",
            abs(expected - actual) < tol
        )
    }

    private fun assertPoint(expected: Pair<Float, Float>, actualX: Float, actualY: Float) {
        assertTrue(
            "锚点不符 expected=(${expected.first},${expected.second}) actual=($actualX,$actualY)",
            abs(expected.first - actualX) < tol && abs(expected.second - actualY) < tol
        )
    }

    @Test
    fun horizontalRange_endTextUpright_arrowHorizontal() {
        val layout = RangeLabelLayout.compute(0f, px, py, fs, span, reversed = false)
        val d = RangeLabelLayout.arrowHalfLength(span) + fs

        // 两端数字绘制角 = 0：文字正向
        assertAngle(0f, layout.startText.angle)
        assertAngle(0f, layout.endText.angle)
        // 区间线朝向 0（横向），起始端在左、结束端在右
        assertAngle(0f, layout.arrowAngle)
        assertPoint(rotated(px, py, 0f, -d, 0f), layout.startText.x, layout.startText.y)
        assertPoint(rotated(px, py, 0f, d, 0f), layout.endText.x, layout.endText.y)
    }

    @Test
    fun verticalRange_arrowVertical_endTextStillUpright() {
        val rot = (PI / 2).toFloat()
        val layout = RangeLabelLayout.compute(rot, px, py, fs, span, reversed = false)
        val d = RangeLabelLayout.arrowHalfLength(span) + fs

        // 两端数字绘制角仍为 0：不随区间朝向旋转
        assertAngle(0f, layout.startText.angle)
        assertAngle(0f, layout.endText.angle)
        // 区间线朝向 π/2（竖向）
        assertAngle(rot, layout.arrowAngle)
        assertPoint(rotated(px, py, rot, -d, 0f), layout.startText.x, layout.startText.y)
        assertPoint(rotated(px, py, rot, d, 0f), layout.endText.x, layout.endText.y)
    }

    // ── 反向 ──

    @Test
    fun reversedDoesNotSwapAnchors() {
        val layout = RangeLabelLayout.compute(0f, px, py, fs, span, reversed = true)
        val d = RangeLabelLayout.arrowHalfLength(span) + fs

        assertAngle(0f, layout.startText.angle)
        assertPoint(rotated(px, py, 0f, -d, 0f), layout.startText.x, layout.startText.y)
        assertPoint(rotated(px, py, 0f, d, 0f), layout.endText.x, layout.endText.y)
    }

    // ── 中间数字 ──

    @Test
    fun middleTextFollowsIntervalLineDirection() {
        val rot = (PI / 2).toFloat()
        val layout = RangeLabelLayout.compute(rot, px, py, fs, span)
        // 中间数字"跟随区间线方向"：绘制角 = 区间线朝向角，锚点 = 区间中心
        assertAngle(layout.arrowAngle, layout.middleText.angle)
        assertPoint(px to py, layout.middleText.x, layout.middleText.y)
    }

    @Test
    fun middleTextFollowsIntervalLineWhenHorizontal() {
        val layout = RangeLabelLayout.compute(0f, px, py, fs, span)
        assertAngle(0f, layout.middleText.angle)
        assertPoint(px to py, layout.middleText.x, layout.middleText.y)
    }

    // ── 数字朝向（朝下/朝左） ──

    @Test
    fun faceLeftNumbers_rotateEndTexts90deg_anchorsAndArrowUnchanged() {
        // numberAngle = +π/2（朝左：数字下方朝屏幕左边）：两端数字绘制角跟随，锚点与箭头朝向不变
        for (rot in listOf(0f, (PI / 2).toFloat())) {
            val layout = RangeLabelLayout.compute(rot, px, py, fs, span, reversed = false,
                numberAngle = RangeLabelLayout.PI_HALF)
            val d = RangeLabelLayout.arrowHalfLength(span) + fs

            assertAngle(RangeLabelLayout.PI_HALF, layout.startText.angle)
            assertAngle(RangeLabelLayout.PI_HALF, layout.endText.angle)
            assertAngle(rot, layout.arrowAngle)
            assertPoint(rotated(px, py, rot, -d, 0f), layout.startText.x, layout.startText.y)
            assertPoint(rotated(px, py, rot, d, 0f), layout.endText.x, layout.endText.y)
        }
    }

    @Test
    fun numberAngleForMapping() {
        assertAngle(0f, RangeLabelLayout.numberAngleFor(false))
        assertAngle(RangeLabelLayout.PI_HALF, RangeLabelLayout.numberAngleFor(true))
    }

    // ── 几何一致性 ──

    @Test
    fun anchorDistanceFromCenterIsHalfPlusGap() {
        for (rot in listOf(0f, (PI / 2).toFloat(), (PI / 4).toFloat())) {
            val layout = RangeLabelLayout.compute(rot, px, py, fs, span)
            val d = RangeLabelLayout.arrowHalfLength(span) + fs
            val ds = kotlin.math.hypot(layout.startText.x - px, layout.startText.y - py)
            val de = kotlin.math.hypot(layout.endText.x - px, layout.endText.y - py)
            assertTrue("起始端距离不符 ds=$ds d=$d", abs(ds - d) < tol)
            assertTrue("结束端距离不符 de=$de d=$d", abs(de - d) < tol)
        }
    }

    // ── 大画布（极小缩放）下的可见性下限 ──────────────────
    //
    // 回归：字号下限 11px、翼长下限固定 10px、线宽下限固定 2px 三者互不相干，
    // 缩小时数字被抬到 11px、箭线仍按世界尺寸缩短，翼长却固定 10px（翼尖距 10×√2≈14px > 11px 字高）
    // → 箭头又大又粗、翼长几乎占满两数字之间的空间。正确语义是：
    //   字号触底时整个标注按同一系数同比放大；翼长/线宽下限随可见字号收窄，
    //   与数字保持正常 1:1 时的比例（翼长约为字号的 0.30~1/3，线宽约 1/15 且至少保留 1px）。

    private fun wingWorldAt(fontSize: Float, scale: Float): Float {
        val fs = RangeLabelLayout.visibleFontSize(fontSize, scale)
        return RangeLabelLayout.visibleWingLength(maxOf(4f, fs * 0.3f), fs, scale)
    }

    @Test
    fun normalScaleKeepsOriginalSizes() {
        val fs = RangeLabelLayout.visibleFontSize(30f, 1f)
        assertEquals(2f, RangeLabelLayout.visibleStrokeWidth(2f, 1f, fs, 1f), tol)
        assertEquals(10f, wingWorldAt(30f, 1f), tol)
        assertEquals(30f, fs, tol)
        assertEquals(40f, RangeLabelLayout.visibleArrowHalfLength(1f, 30f, 1f), tol)
    }

    @Test
    fun normalAndZoomedInVisualsUnchanged() {
        // 1:1 及放大（默认字号 30）：字号/半长原样，翼长与线宽与旧实现逐值一致
        for (scale in listOf(1f, 1.05f, 1.11f, 1.5f, 2f, 4f, 10f)) {
            val fs = RangeLabelLayout.visibleFontSize(30f, scale)
            assertEquals("scale=$scale 放大时字号原样", 30f, fs, tol)
            assertEquals("scale=$scale 放大时箭线半长原样", 40f,
                RangeLabelLayout.visibleArrowHalfLength(1f, 30f, scale), tol)
            assertEquals("scale=$scale 放大时翼长与旧实现一致", maxOf(9f, 10f / scale),
                wingWorldAt(30f, scale), tol)
            assertEquals("scale=$scale 放大时线宽与旧实现一致", maxOf(2f, 2f / scale),
                RangeLabelLayout.visibleStrokeWidth(2f, 1f, fs, scale), tol)
        }
    }

    @Test
    fun smallScaleWingKeepsNormalProportionToDigits() {
        // 任意缩放（含 0.0003 最小画布缩放）下，翼长/可见字号的屏幕比都保持正常值 0.30~1/3，
        // 不会再出现缩小时翼长固定 10px、翼/字比冲到 ~0.9 的现象。
        val scales = listOf(0.0003f, 0.001f, 0.01f, 0.05f, 0.1f, 0.2f, 0.3f, 0.5f, 0.9f, 1f, 1.5f, 2f, 10f)
        for (scale in scales) {
            val fs = RangeLabelLayout.visibleFontSize(30f, scale)
            val fontPx = fs * scale
            val wingPx = wingWorldAt(30f, scale) * scale
            val ratio = wingPx / fontPx
            assertTrue("scale=$scale 翼/字屏幕比=$ratio 应在正常范围内 (0.299~0.334)", ratio in 0.299f..0.334f)
            assertTrue("scale=$scale 翼长不得超过字号 1/3", wingPx <= fontPx / 3f + 1e-3f)
        }
    }

    @Test
    fun tinyScaleLabelFreezesAtThresholdProportions() {
        // 字号触底时整个标注都是 1:1 默认标注的 11/30 等比缩小版：
        // 字号 11px、箭线半长 40×11/30≈14.67px、翼长 10×11/30≈3.67px、线宽 1px。
        val scale = 0.0003f
        val fs = RangeLabelLayout.visibleFontSize(30f, scale)
        val half = RangeLabelLayout.visibleArrowHalfLength(1f, 30f, scale)
        val wing = wingWorldAt(30f, scale)
        val stroke = RangeLabelLayout.visibleStrokeWidth(2f, 1f, fs, scale)
        assertEquals(11f, fs * scale, 1e-2f)
        assertEquals(40f * 11f / 30f, half * scale, 1e-2f)
        assertEquals(10f * 11f / 30f, wing * scale, 1e-2f)
        assertEquals(1f, stroke * scale, 1e-2f)
        // 旧 bug：翼长屏幕恒为 10px（翼/字 ≈ 0.91），现在 3.67px
        assertTrue("翼长屏幕 ${wing * scale}px 应远小于旧固定 10px", wing * scale < 4f)
        assertTrue("线宽屏幕 ${stroke * scale}px 应小于旧固定 2px", stroke * scale <= 1.01f)
    }

    @Test
    fun smallScaleArrowAndAnchorsScaleWithVisibleFont() {
        // 箭线半长/文字锚点与可见字号同乘 visibilityScale，比例不随缩放漂移
        val halfOverFont = RangeLabelLayout.arrowHalfLength(1f) / 30f
        for (scale in listOf(0.0003f, 0.01f, 0.1f, 0.25f, 0.366f, 0.5f, 1f, 2f)) {
            val fs = RangeLabelLayout.visibleFontSize(30f, scale)
            val half = RangeLabelLayout.visibleArrowHalfLength(1f, 30f, scale)
            assertEquals("scale=$scale 半长/字号应保持原始比", halfOverFont, half / fs, 1e-3f)
            val layout = RangeLabelLayout.compute(0f, px, py, fs, 1f, halfLength = half)
            val d = kotlin.math.hypot(layout.startText.x - px, layout.startText.y - py)
            assertEquals("scale=$scale 文字锚点应随箭线同比外移", (halfOverFont + 1f) * fs, d, 1e-2f)
        }
    }

    @Test
    fun screenFloorsTrackVisibleFont() {
        assertEquals(11f, RangeLabelLayout.visibleFontScreenPx(30f, 0.1f), tol)
        assertEquals(30f, RangeLabelLayout.visibleFontScreenPx(30f, 1f), tol)
        assertEquals(10f, RangeLabelLayout.wingFloorScreenPx(30f), tol)
        assertEquals(10f * 11f / 30f, RangeLabelLayout.wingFloorScreenPx(11f), 1e-3f)
        assertEquals(10f, RangeLabelLayout.wingFloorScreenPx(60f), tol) // 放大时仍以旧 10px 封顶
        assertEquals(2f, RangeLabelLayout.strokeFloorScreenPx(30f), tol)
        assertEquals(1f, RangeLabelLayout.strokeFloorScreenPx(11f), tol)
        assertEquals(2f, RangeLabelLayout.strokeFloorScreenPx(60f), tol)
        // 触底后可见字号被放大到恰好 11px：k × 30 × 0.0003 = 11
        assertEquals(11f, RangeLabelLayout.visibilityScale(30f, 0.0003f) * 30f * 0.0003f, 1e-2f)
    }

    @Test
    fun tinyScaleKeepsArrowVisibleOnScreen() {
        val scale = 0.01f
        val fs = RangeLabelLayout.visibleFontSize(30f, scale)
        val sw = RangeLabelLayout.visibleStrokeWidth(2f, 1f, fs, scale)
        val hs = wingWorldAt(30f, scale)
        assertTrue("箭线屏幕宽 ${sw * scale} 应 >= 1px", sw * scale >= RangeLabelLayout.MIN_VISIBLE_STROKE_PX - tol)
        assertTrue("箭头翼屏幕长 ${hs * scale} 应可见", hs * scale > 1f)
        assertTrue("数字屏幕字号 ${fs * scale} 应 >= 11px", fs * scale >= RangeLabelLayout.MIN_ARROW_FONT_PX - tol)
    }

    @Test
    fun largeWorldSizesAreNeverThickened() {
        // 基础尺寸远大于下限时原样返回（scale=0.1，字号 200：屏幕字号 20px，下限收窄到 1.33/6.67）
        assertEquals(200f, RangeLabelLayout.visibleStrokeWidth(200f, 1f, 200f, 0.1f), tol)
        assertEquals(200f, RangeLabelLayout.visibleWingLength(200f, 200f, 0.1f), tol)
        assertEquals(200f, RangeLabelLayout.visibleFontSize(200f, 0.1f), tol)
        assertEquals(400f, RangeLabelLayout.visibleArrowHalfLength(10f, 200f, 0.1f), tol)
    }

    @Test
    fun invalidScaleFallsBackToOne() {
        for (scale in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val fs = RangeLabelLayout.visibleFontSize(30f, scale)
            assertEquals(2f, RangeLabelLayout.visibleStrokeWidth(2f, 1f, fs, scale), tol)
            assertEquals(10f, RangeLabelLayout.visibleWingLength(10f, fs, scale), tol)
            assertEquals(40f, RangeLabelLayout.visibleArrowHalfLength(1f, 30f, scale), tol)
            assertEquals(1f, RangeLabelLayout.visibilityScale(30f, scale), tol)
        }
    }

    // ── DXF 导出不变：默认半长仍由原始 arrowSpan 推出 ─────────

    @Test
    fun computeDefaultHalfLengthKeepsDxfGeometry() {
        val rot = (PI / 2).toFloat()
        val default = RangeLabelLayout.compute(rot, px, py, 30f, 2f, reversed = true,
            numberAngle = RangeLabelLayout.PI_HALF)
        val explicit = RangeLabelLayout.compute(rot, px, py, 30f, 2f, reversed = true,
            numberAngle = RangeLabelLayout.PI_HALF,
            halfLength = RangeLabelLayout.arrowHalfLength(2f))
        assertEquals(default.startText.x, explicit.startText.x, tol)
        assertEquals(default.startText.y, explicit.startText.y, tol)
        assertEquals(default.endText.x, explicit.endText.x, tol)
        assertEquals(default.endText.y, explicit.endText.y, tol)
        assertEquals(default.arrowAngle, explicit.arrowAngle, tol)
        assertEquals(80f, RangeLabelLayout.arrowHalfLength(2f), tol)

        // 画布触底时传入放大半长：锚点跟着外移，但仍满足 d = half + fs
        val scale = 0.1f
        val fs = RangeLabelLayout.visibleFontSize(30f, scale)
        val half = RangeLabelLayout.visibleArrowHalfLength(2f, 30f, scale)
        val small = RangeLabelLayout.compute(0f, px, py, fs, 2f, halfLength = half)
        assertEquals(-(half + fs), small.startText.x - px, tol)
        assertEquals(+(half + fs), small.endText.x - px, tol)
        // DXF 世界几何（未传 halfLength）保持原始 d = 80 + 30 = 110
        val dx = RangeLabelLayout.compute(0f, px, py, 30f, 2f)
        assertEquals(-(80f + 30f), dx.startText.x - px, tol)
        assertEquals(+(80f + 30f), dx.endText.x - px, tol)
    }
}
