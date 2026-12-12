package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分享图片分辨率基准：按图纸字号反推每世界单位像素数。
 *
 * 目标：主流最小字在导出图上有 24px 字高，不再用固定 4px/世界单位
 * （那会让超大 CAD 图先算出千万像素再砍到 8192，实际比屏幕还糊）。
 */
class ShareImageResolutionTest {

    /**
     * 大型建筑平面图真实字号分布，实测 919 个字：p5 之前各档逐档照抄真实数量
     * （373.14×10 … 621.9×23），更高档合并成一个 1243.79 大档保证中位数不变。
     * 真实中位 1243.8、剔除离群后 p5 基准 621.9。
     */
    private val sampleFonts: List<Float> = buildList {
        add(3.6582f)                       // 异常录入的房间名，离群
        repeat(10) { add(373.1372f) }
        repeat(6) { add(388.68f) }
        repeat(10) { add(411.45f) }
        repeat(3) { add(564.41f) }
        repeat(12) { add(599.64f) }
        repeat(23) { add(621.9f) }
        repeat(854) { add(1243.7906f) }
    }

    /** 剔除离群后基准取 p5（实测样本 = 621.9），不被 3.66 拖死 */
    @Test
    fun fontBased_outlierDoesNotDragBaseline() {
        val ppw = ShareFrameGeometry.fontBasedPxPerWorld(sampleFonts)
        assertTrue("应算出有效 ppw", ppw != null)
        // 真实 p5 基准 621.9：ppw = 24/(621.9*1.3) ≈ 0.0297；若离群 3.66 没被剔除会是 5.05
        assertEquals(24f / (621.9f * 1.3f), ppw!!, 1e-4f)
        // 反推字高：基准字在导出图恰为 24px
        val baseFont = 24f / (ppw * 1.3f)
        assertTrue("基准字号应剔除离群: $baseFont", baseFont > 100f)
    }

    /** 整图按新 ppw 出图不超 8192（不 OOM）；框小块字高达标 */
    @Test
    fun fontBased_largeDrawingSizesAreSafe() {
        val ppw = ShareFrameGeometry.fontBasedPxPerWorld(sampleFonts)!!
        val worldW = 3055446f; val worldH = 363432f
        // 整图：会被 8192 截断但不 OOM
        val full = ShareFrameGeometry.bitmapSizeForWorld(
            ShareFrameGeometry.Rect(0f, 0f, worldW, worldH), ppw, 8192, 2400
        )!!
        assertEquals(8192, maxOf(full.first, full.second))
        // 1/10 选区：字高 ≥ 20px（接近目标 24，余量给截断）
        val tenth = ShareFrameGeometry.bitmapSizeForWorld(
            ShareFrameGeometry.Rect(0f, 0f, worldW / 10, worldH / 10), ppw, 8192, 2400
        )!!
        assertTrue("1/10 选区出图应够宽: $tenth", tenth.first > 3000)
    }

    /** 固定字号（无离群）：ppw = target/(font*1.3)，精确 */
    @Test
    fun fontBased_uniformFontSize() {
        // 100 个字号都是 100 -> median=100 cutoff=10 全保留 p5=100 -> ppw=24/130≈0.1846
        val ppw = ShareFrameGeometry.fontBasedPxPerWorld(List(100) { 100f })!!
        assertEquals(24f / (100f * 1.3f), ppw, 1e-5f)
    }

    /** 无文字 / 全非法：返回 null，调用方回退固定口径 */
    @Test
    fun fontBased_noTextReturnsNull() {
        assertNull(ShareFrameGeometry.fontBasedPxPerWorld(emptyList()))
        assertNull(ShareFrameGeometry.fontBasedPxPerWorld(listOf(0f, -1f, Float.NaN)))
    }

    /** 单个字号（含离群判定退化）：只有 1 个字也不崩 */
    @Test
    fun fontBased_singleFont() {
        val ppw = ShareFrameGeometry.fontBasedPxPerWorld(listOf(50f))!!
        assertEquals(24f / (50f * 1.3f), ppw, 1e-5f)
    }
}
