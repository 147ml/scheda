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
    fun parsesOnlyUnsignedDigitsForTextToNumber() {
        assertEquals(12, NumberOps.parsePureInt("12"))
        // 首尾空白允许（设计约定：空格 + 数字才转）
        assertEquals(5, NumberOps.parsePureInt(" 5 "))
        assertEquals(0, NumberOps.parsePureInt("0"))
        // 正负号不算数字（设计约定：只转空格与数字，其余收紧）
        // 转成数值会丢掉符号，存量图纸/DXF 里的正负公差标注不能在打开时被静默改写
        assertNull(NumberOps.parsePureInt("-3"))
        assertNull(NumberOps.parsePureInt("+0"))
        assertNull(NumberOps.parsePureInt("-007"))
        // 小数点 / 千分位 / 混字符 / 空串 都不算纯数字（转成数字会丢精度或改语义）
        assertNull(NumberOps.parsePureInt("3.5"))
        assertNull(NumberOps.parsePureInt("1,000"))
        assertNull(NumberOps.parsePureInt("12a"))
        assertNull(NumberOps.parsePureInt(""))
        assertNull(NumberOps.parsePureInt(null))
        assertNull(NumberOps.parsePureInt("１２"))   // 全角数字
        assertNull(NumberOps.parsePureInt("1234567890")) // 超过 9 位
        // 前导零是编号（007、01），转成数值会丢零，一律按文字处理
        assertNull(NumberOps.parsePureInt("007"))
        assertNull(NumberOps.parsePureInt("01"))
    }

    @Test
    fun parsesSignedIntegersForEditingExistingNumbers() {
        // 编辑已有数字用带符号判定：数字图元允许为负（±1 能减到 0 以下），
        // 若用无符号规则，确认一个负数会被误转成文字、丢掉 ±1
        assertEquals(-3, NumberOps.parseSignedInt("-3"))
        assertEquals(0, NumberOps.parseSignedInt("+0"))
        assertEquals(12, NumberOps.parseSignedInt("12"))
        assertEquals(5, NumberOps.parseSignedInt(" 5 "))
        assertNull(NumberOps.parseSignedInt("007"))
        assertNull(NumberOps.parseSignedInt("3.5"))
        assertNull(NumberOps.parseSignedInt("12a"))
        assertNull(NumberOps.parseSignedInt(""))
        assertNull(NumberOps.parseSignedInt(null))
        assertNull(NumberOps.parseSignedInt("1234567890"))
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

    @Test
    fun normalizeConvertsPureIntTextAndLeavesEverythingElseAlone() {
        val t = text("42", 100f, 200f, 55f)
        val n = NumberOps.normalize(t)
        assertTrue(n is DrawingPrimitive.NumberLabelPrimitive)
        assertEquals(42, (n as DrawingPrimitive.NumberLabelPrimitive).value)
        assertEquals(100f, n.x); assertEquals(200f, n.y); assertEquals(55f, n.fontSize)

        // 非纯整数文字原样返回（同一个实例，转换不该顺手改它）
        val mixed = text("A4")
        assertTrue(NumberOps.normalize(mixed) === mixed)
        // 前导零编号保持文字
        val leading = text("007")
        assertTrue(NumberOps.normalize(leading) === leading)
        // 带正负号的保持文字（收紧口径：符号转成数值会丢，存量图纸不能被静默改写）
        val signed = text("-3")
        assertTrue(NumberOps.normalize(signed) === signed)
        val plus = text("+5")
        assertTrue(NumberOps.normalize(plus) === plus)
        // 首尾空白仍转（设计约定：空格 + 数字才转）
        val spaced = NumberOps.normalize(text(" 42 "))
        assertTrue(spaced is DrawingPrimitive.NumberLabelPrimitive)
        assertEquals(42, (spaced as DrawingPrimitive.NumberLabelPrimitive).value)
        // 数字/区间/图形原样返回
        val num = number(7)
        assertTrue(NumberOps.normalize(num) === num)
        val r = range(1, 5)
        assertTrue(NumberOps.normalize(r) === r)
        val line = DrawingPrimitive.LinePrimitive(0f, 0f, 1f, 1f, color = Color.Black, strokeWidth = 1f)
        assertTrue(NumberOps.normalize(line) === line)
    }

    @Test
    fun normalizeIsIdempotent() {
        val once = NumberOps.normalize(text("12"))
        assertTrue(once is DrawingPrimitive.NumberLabelPrimitive)
        // 已转过的再归一化一次仍是它自己，不会退回去也不会重复包装
        assertTrue(NumberOps.normalize(once) === once)
    }

    @Test
    fun normalizeAllKeepsOrderAndLength() {
        // 撤销快照按下标引用图元：归一化绝不能增删或打乱
        val list = listOf(text("1"), text("A"), number(2), text("007"), range(1, 3))
        val out = NumberOps.normalizeAll(list)
        assertEquals(list.size, out.size)
        assertTrue(out[0] is DrawingPrimitive.NumberLabelPrimitive)
        assertTrue(out[1] === list[1])
        assertTrue(out[2] === list[2])
        assertTrue(out[3] === list[3])
        assertTrue(out[4] === list[4])
        // 空列表不炸
        assertEquals(0, NumberOps.normalizeAll(emptyList()).size)
    }
}
