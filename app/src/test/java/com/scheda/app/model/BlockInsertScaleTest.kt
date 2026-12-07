package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图块插入缩放口径测试。
 *
 * 历史教训：插入 scale 曾写死 5×，画布缩放下限放宽到 0.0003 后，
 * 大图里的块插入后只有 1~2px（几乎不可见）；属性面板滑块上限 500× 也让
 * 视口自适应算出的几十万倍被压回 500×，一拖就跳变。
 *
 * 新口径：插入时按视口折算，让块内容恒占视口短边约 24%；
 * 属性滑块以当前 scale 为锚点上下各一个数量级。
 */
class BlockInsertScaleTest {

    // ── 视口自适应 ──────────────────────────────

    @Test
    fun sameBlockKeepsConstantScreenSizeAcrossCanvasZooms() {
        val content = 1000f
        val targetPx = 1080f * BLOCK_INSERT_SCREEN_FRACTION
        for (canvasScale in listOf(CANVAS_SCALE_MIN, 0.01f, 1f, CANVAS_SCALE_MAX)) {
            val scale = blockInsertScaleFor(content, content, 1080f, 1920f, canvasScale)
            val screenPx = content * scale * canvasScale
            assertEquals("缩放 $canvasScale 下屏幕尺寸应恒定", targetPx, screenPx, 0.5f)
        }
    }

    @Test
    fun differentBlockSizesAllLandAtTheSameScreenFraction() {
        val targetPx = 1080f * BLOCK_INSERT_SCREEN_FRACTION
        for (content in listOf(0.5f, 10f, 1000f, 50000f)) {
            val scale = blockInsertScaleFor(content, content, 1080f, 1920f, 1f)
            assertEquals("块尺寸 $content 插入后应占相同屏幕比例", targetPx, content * scale, 0.5f)
        }
    }

    @Test
    fun usesViewportShortEdgeSoPortraitAndLandscapeBehave() {
        val scale = blockInsertScaleFor(1000f, 1000f, 1920f, 1080f, 1f)
        assertEquals(1080f * BLOCK_INSERT_SCREEN_FRACTION, 1000f * scale, 0.5f)
    }

    // ── 边界与畸形输入 ──────────────────────────

    @Test
    fun extremeCasesAreClampedToAbsoluteRange() {
        val tiny = blockInsertScaleFor(0.001f, 0.001f, 1080f, 1920f, CANVAS_SCALE_MIN)
        assertEquals(BLOCK_SCALE_MAX_ABS, tiny, 1e-3f)

        val huge = blockInsertScaleFor(1e9f, 1e9f, 1080f, 1920f, CANVAS_SCALE_MAX)
        assertEquals(BLOCK_SCALE_MIN_ABS, huge, 1e-9f)
    }

    @Test
    fun degenerateInputsFallBackSafely() {
        assertTrue(blockInsertScaleFor(Float.NaN, 100f, 1080f, 1920f, 1f).isFinite())
        assertTrue(blockInsertScaleFor(100f, 100f, Float.NaN, 0f, 1f).isFinite())
        assertTrue(blockInsertScaleFor(100f, 100f, 1080f, 1920f, Float.NaN).isFinite())
        // 空块回退到旧占位框宽度 100（±50）
        assertEquals(1080f * BLOCK_INSERT_SCREEN_FRACTION / 100f,
            blockInsertScaleFor(0f, 0f, 1080f, 1920f, 1f), 1e-3f)
    }

    // ── 属性滑块相对区间 ────────────────────────

    @Test
    fun sliderRangeAlwaysContainsTheAnchor() {
        for (anchor in listOf(0.001f, 1f, 5f, 793f, 1e5f)) {
            val r = blockScaleRangeAround(anchor)
            assertTrue("anchor=$anchor 必须落在 [$r] 内", anchor in r)
        }
    }

    @Test
    fun sliderRangeSpansOneOrderOfMagnitudeEitherWay() {
        val r = blockScaleRangeAround(793f)
        assertEquals(79.3f, r.start, 0.1f)
        assertEquals(7930f, r.endInclusive, 1f)
    }

    @Test
    fun sliderRangeStaysFiniteOnBadInput() {
        for (bad in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val r = blockScaleRangeAround(bad)
            assertTrue("anchor=$bad 得到非法区间 $r", r.start.isFinite() && r.endInclusive > r.start)
        }
        val atMax = blockScaleRangeAround(BLOCK_SCALE_MAX_ABS)
        assertTrue(atMax.endInclusive <= BLOCK_SCALE_MAX_ABS)
    }

    // ── 插入块线宽口径 ──────────────────────────

    @Test
    fun dxfBlockUsesItsOwnStrokeReferenceSoLinesStayThin() {
        // DXF 块内线宽 0.25（CAD 口径）；引用线宽取块内基准 → 系数 1，不放大。
        val dxfContent = listOf(
            DrawingPrimitive.LinePrimitive(0f, 0f, 100f, 0f, Color.Black, 0.25f),
            DrawingPrimitive.LinePrimitive(0f, 10f, 100f, 10f, Color.Black, 0.25f)
        )
        val ref = blockStrokeReference(dxfContent)
        assertEquals(0.25f, ref, 1e-6f)
        assertEquals(1f, blockLineWidthScale(dxfContent, ref), 1e-6f)

        // 回归：旧逻辑拿画笔线宽 5 当引用，块内线被放大 20 倍 → 比周围 CAD 线粗一个数量级。
        assertEquals(20f, blockLineWidthScale(dxfContent, 5f), 1e-3f)
    }

    @Test
    fun handDrawnBlockKeepsItsAppearance() {
        val drawn = listOf(
            DrawingPrimitive.LinePrimitive(0f, 0f, 100f, 0f, Color.Black, 5f)
        )
        assertEquals(1f, blockLineWidthScale(drawn, blockStrokeReference(drawn)), 1e-6f)
    }

    @Test
    fun insertFractionIsHalfOfThePreviousValue() {
        // 回归：插入块比预期大一倍，改为占短边 12%。
        assertEquals(0.12f, BLOCK_INSERT_SCREEN_FRACTION, 1e-6f)
    }
}
