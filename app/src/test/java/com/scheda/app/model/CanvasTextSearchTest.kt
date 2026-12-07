package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 画布文字搜索：主画布文字 / 数字 / 区间 + 块内同类图元，以及命中后的居中/缩放口径。 */
class CanvasTextSearchTest {

    private fun text(value: String, x: Float, y: Float, size: Float = 40f) =
        DrawingPrimitive.TextPrimitive(value, x, y, fontSize = size, color = Color.Black)

    private fun number(v: Int, x: Float, y: Float, size: Float = 30f) =
        DrawingPrimitive.NumberLabelPrimitive(v, x, y, fontSize = size, color = Color.Black, strokeWidth = 2f)

    private fun range(s: Int, e: Int, x: Float, y: Float) =
        DrawingPrimitive.RangeLabelPrimitive(s, e, x, y, fontSize = 30f, color = Color.Black)

    @Test
    fun findsNumberLabelsAndRanges() {
        val prims = listOf(
            number(12, 1f, 2f),
            range(1, 5, 30f, 40f),
            text("abc", -1f, -2f)
        )
        // 数字按数值命中
        val byNumber = CanvasTextSearch.find(prims, emptyList(), "12")
        assertEquals(1, byNumber.size)
        assertEquals(0, byNumber[0].primitiveIndex)
        assertEquals("12", byNumber[0].text)
        // 区间端点单独搜也能命中（现场只记得某一端的值时）
        val byEnd = CanvasTextSearch.find(prims, emptyList(), "5")
        assertEquals(1, byEnd.size)
        assertEquals(1, byEnd[0].primitiveIndex)
        // 区间连写（箭头 / 连字符）都认
        assertEquals(1, CanvasTextSearch.find(prims, emptyList(), "1-5").size)
        assertEquals(1, CanvasTextSearch.find(prims, emptyList(), "1→5").size)
        // 文字仍然可搜
        assertEquals(1, CanvasTextSearch.find(prims, emptyList(), "ABC").size)
    }

    @Test
    fun findsCanvasTextCaseInsensitively() {
        val prims = listOf(
            text("Total Length", 10f, 20f),
            DrawingPrimitive.LinePrimitive(0f, 0f, 1f, 1f, color = Color.Black, strokeWidth = 1f),
            text("total stations", -30f, 5f, 20f)
        )
        val hits = CanvasTextSearch.find(prims, emptyList(), "TOTAL")
        assertEquals(2, hits.size)
        assertEquals(0, hits[0].primitiveIndex)
        assertEquals(10f, hits[0].x)
        assertEquals(40f, hits[0].fontSize)
        assertEquals(2, hits[1].primitiveIndex)
        assertTrue(CanvasTextSearch.find(prims, emptyList(), "  ").isEmpty())
    }

    @Test
    fun findsTextInsideBlockAndMapsToWorldCoordinates() {
        val def = BlockDef(
            id = "blk", name = "液位块",
            primitives = listOf(text("液位", 10f, 20f, 2f)),
            snapPoints = emptyList()
        )
        val ref = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "blk", x = 100f, y = 200f, scale = 2f,
            color = Color.Black, strokeWidth = 1f
        )
        val hits = CanvasTextSearch.find(listOf(ref), listOf(def), "液")
        assertEquals(1, hits.size)
        assertEquals(0, hits[0].primitiveIndex)
        assertTrue(hits[0].inBlock)
        assertEquals(100f, hits[0].x, 0.001f)
        assertEquals(200f, hits[0].y, 0.001f)
        assertEquals(4f, hits[0].fontSize, 0.001f) // 块内 2 × 引用 scale 2
    }

    @Test
    fun focusScaleKeepsTextReadableAndFitsWidth() {
        val shortHit = text("abc", 0f, 0f).let {
            CanvasTextSearch.find(listOf(it), emptyList(), "abc").first()
        }
        val shortScale = CanvasTextSearch.focusScale(shortHit, 1080f, 1920f)
        assertEquals(CanvasTextSearch.TARGET_FONT_PX, shortHit.fontSize * shortScale * 1.3f, 0.01f)

        val longHit = text("中".repeat(40), 0f, 0f).let {
            CanvasTextSearch.find(listOf(it), emptyList(), "中").first()
        }
        val longScale = CanvasTextSearch.focusScale(longHit, 1080f, 1920f)
        val screenWidth = CanvasTextSearch.estimatedWidth(longHit.text, longHit.fontSize) * longScale
        assertEquals(1080f * CanvasTextSearch.MAX_WIDTH_FRACTION, screenWidth, 0.01f)
        assertTrue(longScale < shortScale)
    }

    @Test
    fun focusScaleClampsToCanvasRange() {
        val tiny = CanvasTextSearch.find(listOf(text("a", 0f, 0f, 0.001f)), emptyList(), "a").first()
        val huge = CanvasTextSearch.find(listOf(text("a", 0f, 0f, 1e6f)), emptyList(), "a").first()
        assertEquals(CANVAS_SCALE_MAX, CanvasTextSearch.focusScale(tiny, 1080f, 1920f), 0.001f)
        assertEquals(CANVAS_SCALE_MIN, CanvasTextSearch.focusScale(huge, 1080f, 1920f), 0.000001f)
    }

    @Test
    fun focusOffsetCentersHitOnScreen() {
        val hit = CanvasTextSearch.find(listOf(text("靶点", 1000f, -500f)), emptyList(), "靶").first()
        val scale = 2f
        val (ox, oy) = CanvasTextSearch.focusOffset(hit, scale, 1080f, 1920f)
        assertEquals(1080f / 2f, hit.x * scale + ox, 0.001f)
        assertEquals(1920f / 2f, hit.y * scale + oy, 0.001f)
    }

    @Test
    fun malformedHitDoesNotPoisonViewport() {
        val bad = TextHit("坏数据", Float.NaN, Float.POSITIVE_INFINITY, Float.NaN, 0)
        assertEquals(1f, CanvasTextSearch.focusScale(bad, 1080f, 1920f), 0.001f)
        val (ox, oy) = CanvasTextSearch.focusOffset(bad, 1f, 1080f, 1920f)
        assertTrue(ox.isFinite() && oy.isFinite())
        assertEquals(1f, CanvasTextSearch.focusScale(bad, 0f, 0f), 0.001f)
    }
}
