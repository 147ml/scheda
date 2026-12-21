package com.scheda.app.ui.canvas

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineStyle
import com.scheda.app.model.Point2D
import com.scheda.app.ui.theme.SchedaColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DarkCanvasRenderTest {

    private fun luma(c: Color): Float =
        0.299f * c.red + 0.587f * c.green + 0.114f * c.blue

    private fun hueDeg(c: Color): Float {
        val r = c.red; val g = c.green; val b = c.blue
        val maxC = maxOf(r, g, b); val minC = minOf(r, g, b)
        val d = maxC - minC
        if (d <= 1e-6f) return 0f
        val h = if (maxC == r) {
            (g - b) / d + if (g < b) 6f else 0f
        } else if (maxC == g) {
            (b - r) / d + 2f
        } else {
            (r - g) / d + 4f
        }
        return h * 60f
    }

    private fun saturation(c: Color): Float {
        val r = c.red; val g = c.green; val b = c.blue
        val maxC = maxOf(r, g, b); val minC = minOf(r, g, b)
        val d = maxC - minC
        if (d <= 1e-6f) return 0f
        val l = (maxC + minC) / 2f
        return d / (1f - abs(2f * l - 1f))
    }

    private fun hueDistance(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return minOf(d, 360f - d)
    }

    // ── 色板：浅色画布维持旧值；深色画布变深 ──

    @Test
    fun canvasPalette_lightKeepsLegacy_darkIsDark() {
        val l = SchedaColors.light()
        assertEquals(Color(0xFFF0F0F0), l.canvasBg)
        assertEquals(Color(0xFFE0E0E0), l.canvasGridMinor)
        assertEquals(Color(0xFFD0D0D0), l.canvasGridMajor)

        val d = SchedaColors.dark()
        assertEquals(Color(0xFF1E1E1E), d.canvasBg)
        assertTrue("深色画布底应明显偏暗: luma=${luma(d.canvasBg)}", luma(d.canvasBg) < 0.15f)
        assertTrue("深色网格线应低对比、比画布略亮", luma(d.canvasGridMinor) < 0.30f)
        assertTrue("深色网格主线应略亮于细线", luma(d.canvasGridMajor) > luma(d.canvasGridMinor))
        assertTrue("深色网格线不应亮过浅色网格", luma(d.canvasGridMajor) < luma(l.canvasGridMinor))
    }

    // ── 浅色模式：不映射，原色返回 ──

    @Test
    fun lightMode_neverMaps() {
        val colors = listOf(
            Color.Black, Color(0xFF333333), Color(0xFF1565C0),
            Color.Red, Color.Blue, Color(0xFF4B9CD3), Color.White, SchedaColors.light().canvasBg
        )
        for (c in colors) {
            assertEquals("浅色模式不得改色: $c", c, canvasRenderColor(c, darkCanvas = false))
        }
    }

    // ── 黑 → 近白，alpha 保留 ──

    @Test
    fun black_brightensToNearWhite() {
        val out = brightenForDarkCanvas(Color.Black)
        assertEquals(1f, out.alpha, 1e-6f)
        assertTrue("黑线应提亮到近白: luma=${luma(out)}", luma(out) > 0.85f)
        assertTrue("应接近白色而非纯黑: r=${out.red}", out.red > 0.85f)
        assertEquals(out.red, out.green, 1e-5f)
        assertEquals(out.red, out.blue, 1e-5f)

        val semi = brightenForDarkCanvas(Color(0x80000000))
        assertEquals(0x80 / 255f, semi.alpha, 1e-4f)
        assertTrue("半透明黑也应提亮", luma(semi) > 0.85f)
    }

    @Test
    fun transparentColor_unchanged() {
        val clear = Color(0x00000000)
        assertEquals(clear, brightenForDarkCanvas(clear))
    }

    // ── 深灰 → 浅灰（保持无彩）──

    @Test
    fun darkGray_brightensToLightGray() {
        val input = Color(0xFF333333)
        val out = brightenForDarkCanvas(input)
        assertTrue("深灰应被提亮: luma=${luma(out)}", luma(out) > luma(input))
        assertTrue("深灰不应被提成纯白: luma=${luma(out)}", luma(out) < 0.85f)
        assertEquals(out.red, out.green, 1e-5f)
        assertEquals(out.red, out.blue, 1e-5f)
    }

    // ── 有色深色：保持色相与饱和度，只抬明度 ──

    @Test
    fun coloredDarkColors_keepHue() {
        val colors = listOf(
            Color(0xFFFF0000),   // 纯红
            Color(0xFF0000FF),   // 纯蓝
            Color(0xFF8B0000),   // 深红
            Color(0xFF1565C0),   // 深蓝
            Color(0xFF1B5E20),   // 深绿
            Color(0xFFE65100),   // 深橙
        )
        for (c in colors) {
            val out = brightenForDarkCanvas(c)
            assertTrue("深色有色应提亮: $c luma ${luma(c)} -> ${luma(out)}", luma(out) > luma(c))
            assertTrue("应保持色相: $c hue=${hueDeg(c)} out=${hueDeg(out)}",
                hueDistance(hueDeg(c), hueDeg(out)) < 0.5f)
            assertEquals("应保持饱和度: $c", saturation(c), saturation(out), 0.01f)
            assertEquals("alpha 应保持", c.alpha, out.alpha, 1e-6f)
        }
        // 红还是红、蓝还是蓝
        val red = brightenForDarkCanvas(Color(0xFFFF0000))
        assertTrue(red.red > red.green && red.red > red.blue)
        val blue = brightenForDarkCanvas(Color(0xFF0000FF))
        assertTrue(blue.blue > blue.red && blue.blue > blue.green)
    }

    // ── 亮色保持不动 ──

    @Test
    fun brightColors_unchanged() {
        val bright = listOf(
            Color.White, Color(0xFFFFFFFF), Color(0xFFF0F0F0), Color(0xFF808080),
            Color(0xFF64B5F6), Color(0xFF4B9CD3), Color(0xFFFFEB3B),
            Color(0xFF00FF00), Color(0xFFAAAAAA), Color(0xFF64B5F6)
        )
        for (c in bright) {
            assertEquals("亮色应保持: $c", c, brightenForDarkCanvas(c))
        }
    }

    // ── 亮度阈值边界 ──

    @Test
    fun thresholdBoundary() {
        val atThreshold = Color(0.5f, 0.5f, 0.5f) // luma = 0.5
        assertEquals(atThreshold, brightenForDarkCanvas(atThreshold))
        val justBelow = Color(0.49f, 0.49f, 0.49f)
        val out = brightenForDarkCanvas(justBelow)
        assertNotEquals("略低于阈值应开始提亮", justBelow, out)
        assertTrue("提亮后亮度应高于输入", luma(out) > luma(justBelow))
        assertEquals(Color(0xFF808080), brightenForDarkCanvas(Color(0xFF808080)))
    }

    // ── 只改显示：不碰图元的存储色（含填充）──

    @Test
    fun renderColor_doesNotMutateStoredPrimitiveColors() {
        val black = Color.Black
        val line = DrawingPrimitive.LinePrimitive(0f, 0f, 10f, 0f, black, 1f)
        val fill = DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(0f, 10f))),
            color = Color(0xFF222222)
        )
        val freehand = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(5f, 5f)),
            color = black, strokeWidth = 1f, lineStyle = LineStyle()
        )
        for (p in listOf(line, fill, freehand)) {
            assertNotEquals("深色渲染应提亮显示色", p.color, p.renderColor(darkCanvas = true))
            assertEquals("深色渲染不得修改存储色", black.let { if (p === fill) Color(0xFF222222) else it }, p.color)
            assertEquals("浅色渲染保持原色", p.color, p.renderColor(darkCanvas = false))
            assertTrue("提亮后填充/线条都应更亮", luma(p.renderColor(true)) > luma(p.color))
        }
    }
}
