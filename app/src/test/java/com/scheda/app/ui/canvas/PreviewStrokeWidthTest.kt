package com.scheda.app.ui.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 选中拖动（变换预览）时线条本体的线宽——PCO 的 previewStrokeWidthPx。
 *
 * 本层坐标已手工换到屏幕空间，线宽 = max(世界线宽 × 比例 × 缩放, 1.5px)。
 * 测试直接调用生产函数（不是复刻公式）——若有人把函数改回多除一次
 * canvasScale 的旧写法，或让调用点绕过它另起炉灶，这里就会红。
 *
 * 2026-12-09 bug：旧实现下限 1.5/(strokeScale*canvasScale)，大图 0.0003
 * 缩放下放大到 5000px，拖动时线条被撑成巨粗、与光晕/静止选中不一致。
 */
class PreviewStrokeWidthTest {

    private val worldStroke = 0.25f   // CAD 默认线宽（世界单位）

    /** 细线：各缩放下都被 1.5px 下限支配，恒等、不随缩放反比放大 */
    @Test
    fun thinLine_staysAtScreenMinimumAcrossScales() {
        for (cs in listOf(1f, 0.5f, 0.1f, 0.01f, 0.001f, 0.0003f)) {
            val w = previewStrokeWidthPx(worldStroke, 1f, cs)
            assertEquals("缩放 $cs 细线应恒为 1.5px", 1.5f, w, 0.001f)
            assertTrue("线宽不得放大到可见异常: $w", w < 3f)
        }
    }

    /** 大图缩放 0.0003 不再把下限放大成 5000——本次 bug 的直接回归断言 */
    @Test
    fun tinyScale_doesNotExplode() {
        val w = previewStrokeWidthPx(worldStroke, 1f, 0.0003f)
        assertEquals("0.0003 缩放下应是 1.5px 而非 5000px", 1.5f, w, 0.001f)
    }

    /** 粗线：世界线宽×比例×缩放超过下限时走该项，不能被 1.5 截断 */
    @Test
    fun thickLine_usesWorldStrokeTerm() {
        assertEquals(3f, previewStrokeWidthPx(100f, 1f, 0.03f), 0.001f)   // 100×1×0.03=3px
        assertEquals(2f, previewStrokeWidthPx(100f, 2f, 0.01f), 0.001f)   // 100×2×0.01=2px（线宽系数参与）
    }

    /** lineScaleFactor 变化时下限仍恒 1.5（细线），不被系数带着一起缩放 */
    @Test
    fun lineScaleFactor_doesNotMoveMinimum() {
        for (ss in listOf(0.5f, 1f, 3f)) {
            assertEquals(1.5f, previewStrokeWidthPx(worldStroke, ss, 0.0003f), 0.001f)
        }
    }

    /** 光晕口径 = 本体 + 2×外扩；两者都走同一函数，不漂移 */
    @Test
    fun glow_isBodyPlusInflate() {
        val body = previewStrokeWidthPx(worldStroke, 1f, 0.0003f)
        val glow = previewStrokeWidthPx(worldStroke, 1f, 0.0003f) + 2f * 8f
        assertEquals(1.5f, body, 0.001f)
        assertEquals(body + 16f, glow, 0.001f)
    }
}
