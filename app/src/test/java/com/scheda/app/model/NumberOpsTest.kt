package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 数字图元通用操作：纯数字识别、±1（含区间）、文本⇄数字互转。 */
class NumberOpsTest {

    private fun text(t: String, x: Float = 10f, y: Float = 20f, size: Float = 40f) =
        DrawingPrimitive.TextPrimitive(t, x, y, fontSize = size, color = Color.Black)

    private fun number(v: Int, x: Float = 10f, y: Float = 20f) =
        DrawingPrimitive.NumberLabelPrimitive(v, x, y, fontSize = 30f, color = Color.Black, strokeWidth = 2f)

    private fun range(s: Int, e: Int) =
        DrawingPrimitive.RangeLabelPrimitive(s, e, 5f, 6f, fontSize = 30f, color = Color.Black)

    @Test
    fun parsesOnlyPureIntegers() {
        assertEquals(12, NumberOps.parsePureInt("12"))
        assertEquals(5, NumberOps.parsePureInt(" 5 "))
        assertEquals(-3, NumberOps.parsePureInt("-3"))
        assertEquals(0, NumberOps.parsePureInt("+0"))
        // 小数点 / 千分位 / 混字符 / 空串 都不算纯数字（转成数字会丢精度或改语义）
        assertNull(NumberOps.parsePureInt("3.5"))
        assertNull(NumberOps.parsePureInt("1,000"))
        assertNull(NumberOps.parsePureInt("12a"))
        assertNull(NumberOps.parsePureInt(""))
        assertNull(NumberOps.parsePureInt(null))
        assertNull(NumberOps.parsePureInt("１２"))   // 全角数字
        assertNull(NumberOps.parsePureInt("1234567890")) // 超过 9 位
    }

    @Test
    fun stepsNumberAndRangeButNotText() {
        assertEquals(6, (NumberOps.stepPrimitive(number(5), 1) as DrawingPrimitive.NumberLabelPrimitive).value)
        assertEquals(4, (NumberOps.stepPrimitive(number(5), -1) as DrawingPrimitive.NumberLabelPrimitive).value)
        // 区间两端同时 ±1，跨度不变
        val r = NumberOps.stepPrimitive(range(1, 5), 1) as DrawingPrimitive.RangeLabelPrimitive
        assertEquals(2, r.startValue)
        assertEquals(6, r.endValue)
        val back = NumberOps.stepPrimitive(range(10, 3), -1) as DrawingPrimitive.RangeLabelPrimitive
        assertEquals(9, back.startValue)
        assertEquals(2, back.endValue)
        assertNull(NumberOps.stepPrimitive(text("ABC"), 1))
    }

    @Test
    fun stepClampsInsteadOfOverflowing() {
        val max = NumberOps.stepPrimitive(number(Int.MAX_VALUE), 1) as DrawingPrimitive.NumberLabelPrimitive
        assertEquals(Int.MAX_VALUE, max.value)
        val min = NumberOps.stepPrimitive(number(Int.MIN_VALUE), -1) as DrawingPrimitive.NumberLabelPrimitive
        assertEquals(Int.MIN_VALUE, min.value)
    }

    @Test
    fun convertsPureNumericTextToNumberKeepingGeometryAndStyle() {
        val t = text("42", 100f, 200f, 55f)
        val n = NumberOps.toNumberLabel(t)!!
        assertEquals(42, n.value)
        assertEquals(100f, n.x)
        assertEquals(200f, n.y)
        assertEquals(55f, n.fontSize)
        assertEquals(false, n.circled)
        // 非纯数字文本不转
        assertNull(NumberOps.toNumberLabel(text("A4")))
        // 数字本身不再重复转
        assertNull(NumberOps.toNumberLabel(n))
    }

    @Test
    fun convertsNumberBackToText() {
        val n = number(7, 30f, 40f)
        val t = NumberOps.toTextPrimitive(n)!!
        assertEquals("7", t.text)
        assertEquals(30f, t.x)
        assertEquals(40f, t.y)
        assertNull(NumberOps.toTextPrimitive(text("7")))
    }

    @Test
    fun searchCoversNumbersAndRanges() {
        assertEquals("42", NumberOps.searchText(number(42)))
        assertEquals("1→5", NumberOps.searchText(range(1, 5)))
        assertEquals("abc", NumberOps.searchText(text("abc")))
        assertNull(NumberOps.searchText(DrawingPrimitive.LinePrimitive(0f, 0f, 1f, 1f, color = Color.Black, strokeWidth = 1f)))

        val texts = NumberOps.rangeSearchTexts(1, 5)
        assertTrue(texts.contains("1→5"))
        assertTrue(texts.contains("1-5"))
        assertTrue(texts.contains("5"))
    }

    @Test
    fun numberLikeOnlyMatchesNumberAndRange() {
        assertTrue(NumberOps.isNumberLike(number(1)))
        assertTrue(NumberOps.isNumberLike(range(1, 2)))
        assertTrue(!NumberOps.isNumberLike(text("1")))
    }
}
