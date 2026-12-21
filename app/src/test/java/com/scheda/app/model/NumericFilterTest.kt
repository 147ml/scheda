package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 数值筛选条件：阈值解析、条件匹配、选中项是否全为单个数字、按数值筛索引。 */
class NumericFilterTest {

    private fun text(t: String, x: Float = 10f, y: Float = 20f, size: Float = 40f) =
        DrawingPrimitive.TextPrimitive(t, x, y, fontSize = size, color = Color.Black)

    private fun number(v: Int, x: Float = 10f, y: Float = 20f) =
        DrawingPrimitive.NumberLabelPrimitive(v, x, y, fontSize = 30f, color = Color.Black, strokeWidth = 2f)

    private fun range(s: Int, e: Int) =
        DrawingPrimitive.RangeLabelPrimitive(s, e, 5f, 6f, fontSize = 30f, color = Color.Black)

    private fun line() =
        DrawingPrimitive.LinePrimitive(0f, 0f, 1f, 1f, color = Color.Black, strokeWidth = 1f)

    // ---------- parseFilterThreshold ----------

    @Test
    fun thresholdParsesOnlyNonNegativeIntegers() {
        assertEquals(0, NumberOps.parseFilterThreshold("0"))
        assertEquals(42, NumberOps.parseFilterThreshold("42"))
        assertEquals(Int.MAX_VALUE, NumberOps.parseFilterThreshold("2147483647"))
        // 前导零可容忍（编号式写法不该被当成无效输入）
        assertEquals(7, NumberOps.parseFilterThreshold("007"))
        assertEquals(1, NumberOps.parseFilterThreshold("0000000000000000001"))
    }

    @Test
    fun thresholdRejectsNullAndBlank() {
        assertNull(NumberOps.parseFilterThreshold(null))
        assertNull(NumberOps.parseFilterThreshold(""))
        assertNull(NumberOps.parseFilterThreshold("   "))
        assertNull(NumberOps.parseFilterThreshold("\t\n"))
    }

    @Test
    fun thresholdTrimsSurroundingWhitespace() {
        assertEquals(12, NumberOps.parseFilterThreshold(" 12 "))
        assertEquals(15, NumberOps.parseFilterThreshold("\t15\n"))
        assertEquals(7, NumberOps.parseFilterThreshold(" 007 "))
        // 数字中间夹空格不是纯数字
        assertNull(NumberOps.parseFilterThreshold("1 2"))
    }

    @Test
    fun thresholdRejectsSignsDecimalsAndLetters() {
        assertNull(NumberOps.parseFilterThreshold("-3"))
        assertNull(NumberOps.parseFilterThreshold("+5"))
        assertNull(NumberOps.parseFilterThreshold("3.5"))
        assertNull(NumberOps.parseFilterThreshold("12a"))
        assertNull(NumberOps.parseFilterThreshold("a12"))
        assertNull(NumberOps.parseFilterThreshold("0x10"))
        assertNull(NumberOps.parseFilterThreshold("1e3"))
    }

    @Test
    fun thresholdRejectsOverflowAndFullWidthDigits() {
        // 超出 Int 范围按未填处理
        assertNull(NumberOps.parseFilterThreshold("2147483648"))
        assertNull(NumberOps.parseFilterThreshold("999999999999999999999"))
        // 全角数字的 isDigit() 也是 true（输入法全角模式会带进来），但这里不当数字
        assertNull(NumberOps.parseFilterThreshold("１２"))
        assertNull(NumberOps.parseFilterThreshold("１２３"))
    }

    // ---------- NumericFilter.matches ----------

    @Test
    fun emptyFilterMatchesEveryValue() {
        val f = NumberOps.NumericFilter()
        assertTrue(f.matches(0))
        assertTrue(f.matches(-1))
        assertTrue(f.matches(Int.MIN_VALUE))
        assertTrue(f.matches(Int.MAX_VALUE))
    }

    @Test
    fun greaterThanIsStrictByDefaultAndInclusiveWhenRequested() {
        val strict = NumberOps.NumericFilter(gt = 5)
        assertFalse(strict.matches(4))
        assertFalse(strict.matches(5))
        assertTrue(strict.matches(6))

        val inclusive = NumberOps.NumericFilter(gt = 5, gtInclusive = true)
        assertFalse(inclusive.matches(4))
        assertTrue(inclusive.matches(5))
        assertTrue(inclusive.matches(6))
    }

    @Test
    fun lessThanIsStrictByDefaultAndInclusiveWhenRequested() {
        val strict = NumberOps.NumericFilter(lt = 5)
        assertTrue(strict.matches(4))
        assertFalse(strict.matches(5))
        assertFalse(strict.matches(6))

        val inclusive = NumberOps.NumericFilter(lt = 5, ltInclusive = true)
        assertTrue(inclusive.matches(4))
        assertTrue(inclusive.matches(5))
        assertFalse(inclusive.matches(6))
    }

    @Test
    fun filterWithOnlyOneSideLeavesOtherSideOpen() {
        val onlyGt = NumberOps.NumericFilter(gt = 10)
        assertFalse(onlyGt.matches(Int.MIN_VALUE))
        assertTrue(onlyGt.matches(Int.MAX_VALUE))

        val onlyLt = NumberOps.NumericFilter(lt = 10)
        assertTrue(onlyLt.matches(Int.MIN_VALUE))
        assertFalse(onlyLt.matches(Int.MAX_VALUE))
    }

    @Test
    fun filterWithBothSidesMatchesOnlyWithinRange() {
        val strict = NumberOps.NumericFilter(gt = 1, lt = 4)
        assertFalse(strict.matches(1))
        assertTrue(strict.matches(2))
        assertTrue(strict.matches(3))
        assertFalse(strict.matches(4))

        val inclusive = NumberOps.NumericFilter(gt = 1, gtInclusive = true, lt = 4, ltInclusive = true)
        assertFalse(inclusive.matches(0))
        assertTrue(inclusive.matches(1))
        assertTrue(inclusive.matches(4))
        assertFalse(inclusive.matches(5))
    }

    @Test
    fun crossedBoundsNeverMatch() {
        // 下界 10、上界 5：区间交叉无解
        val crossed = NumberOps.NumericFilter(gt = 10, lt = 5)
        for (v in listOf(Int.MIN_VALUE, 0, 5, 10, Int.MAX_VALUE)) assertFalse(crossed.matches(v))
        // 两侧同为严格时，等于下界 / 上界也不匹配
        val sameStrict = NumberOps.NumericFilter(gt = 5, lt = 5)
        for (v in listOf(4, 5, 6)) assertFalse(sameStrict.matches(v))
        // 两侧都含等号时，恰好等于边界值才是唯一解
        val sameInclusive = NumberOps.NumericFilter(gt = 5, gtInclusive = true, lt = 5, ltInclusive = true)
        assertTrue(sameInclusive.matches(5))
        assertFalse(sameInclusive.matches(4))
        assertFalse(sameInclusive.matches(6))
    }

    @Test
    fun filterHandlesIntBoundaryValuesWithoutOverflow() {
        // 下界取 Int.MIN_VALUE：严格时 MIN 不匹配，含等号时匹配
        val gtMin = NumberOps.NumericFilter(gt = Int.MIN_VALUE)
        assertFalse(gtMin.matches(Int.MIN_VALUE))
        assertTrue(gtMin.matches(Int.MIN_VALUE + 1))
        assertTrue(NumberOps.NumericFilter(gt = Int.MIN_VALUE, gtInclusive = true).matches(Int.MIN_VALUE))

        // 上界取 Int.MAX_VALUE：严格时 MAX 不匹配，含等号时匹配
        val ltMax = NumberOps.NumericFilter(lt = Int.MAX_VALUE)
        assertTrue(ltMax.matches(Int.MAX_VALUE - 1))
        assertFalse(ltMax.matches(Int.MAX_VALUE))
        assertTrue(NumberOps.NumericFilter(lt = Int.MAX_VALUE, ltInclusive = true).matches(Int.MAX_VALUE))

        // 下界为 Int.MAX_VALUE / 上界为 Int.MIN_VALUE 的极端判断也不溢出
        val onlyMax = NumberOps.NumericFilter(gt = Int.MAX_VALUE, gtInclusive = true)
        assertFalse(onlyMax.matches(Int.MAX_VALUE - 1))
        assertTrue(onlyMax.matches(Int.MAX_VALUE))
        assertFalse(NumberOps.NumericFilter(gt = Int.MAX_VALUE).matches(Int.MAX_VALUE))

        val onlyMin = NumberOps.NumericFilter(lt = Int.MIN_VALUE, ltInclusive = true)
        assertTrue(onlyMin.matches(Int.MIN_VALUE))
        assertFalse(onlyMin.matches(Int.MIN_VALUE + 1))
        assertFalse(NumberOps.NumericFilter(lt = Int.MIN_VALUE).matches(Int.MIN_VALUE))

        // 不可能区间（下界 MAX、上界 MIN）不因加减一溢出成可匹配
        val impossible = NumberOps.NumericFilter(gt = Int.MAX_VALUE, lt = Int.MIN_VALUE)
        assertFalse(impossible.matches(Int.MIN_VALUE))
        assertFalse(impossible.matches(Int.MAX_VALUE))
    }

    // ---------- isAllNumberLabels ----------

    @Test
    fun allNumberLabelsRequiresNonEmptyIndicesOfNumbers() {
        val primitives = listOf(number(1), number(2), number(3))
        assertTrue(NumberOps.isAllNumberLabels(primitives, listOf(0)))
        assertTrue(NumberOps.isAllNumberLabels(primitives, listOf(0, 2)))
        assertTrue(NumberOps.isAllNumberLabels(primitives, listOf(2, 1, 0)))
        // 空索引不算「全是数字」
        assertFalse(NumberOps.isAllNumberLabels(primitives, emptyList()))
        assertFalse(NumberOps.isAllNumberLabels(emptyList(), emptyList()))
    }

    @Test
    fun allNumberLabelsRejectsMixedNonNumberPrimitives() {
        val rangeMixed = listOf(number(1), range(1, 5))
        assertFalse(NumberOps.isAllNumberLabels(rangeMixed, listOf(0, 1)))

        val lineMixed = listOf(number(1), line())
        assertFalse(NumberOps.isAllNumberLabels(lineMixed, listOf(0, 1)))

        val textMixed = listOf(number(1), text("A4"))
        assertFalse(NumberOps.isAllNumberLabels(textMixed, listOf(0, 1)))

        // 只取数字那一项本身仍是 true
        assertTrue(NumberOps.isAllNumberLabels(textMixed, listOf(0)))
        // 区间数字虽属于「数字类」，但不是单个数字，不能做数值筛选
        assertFalse(NumberOps.isAllNumberLabels(listOf(range(1, 5)), listOf(0)))
    }

    @Test
    fun allNumberLabelsRejectsOutOfRangeIndices() {
        val primitives = listOf(number(1), number(2))
        assertFalse(NumberOps.isAllNumberLabels(primitives, listOf(0, 2)))
        assertFalse(NumberOps.isAllNumberLabels(primitives, listOf(-1)))
        assertFalse(NumberOps.isAllNumberLabels(primitives, listOf(-1, 0)))
        assertFalse(NumberOps.isAllNumberLabels(emptyList(), listOf(0)))
    }

    // ---------- filterNumberIndices ----------

    @Test
    fun filterNumberIndicesByValue() {
        val primitives = listOf(number(1), number(5), number(10), number(15))
        val all = listOf(0, 1, 2, 3)
        assertEquals(setOf(1, 2), NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = 1, lt = 15)))
        assertEquals(setOf(2, 3), NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = 5)))
        assertEquals(setOf(0, 1), NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(lt = 10)))
        // 只处理传入的索引子集
        assertEquals(setOf(1), NumberOps.filterNumberIndices(primitives, listOf(1, 3), NumberOps.NumericFilter(lt = 10)))
    }

    @Test
    fun filterIgnoresNonNumberAndOutOfRangeIndices() {
        val primitives = listOf(
            number(7),    // 0
            range(1, 5),  // 1
            text("42"),   // 2
            line(),       // 3
            number(20)    // 4
        )
        val result = NumberOps.filterNumberIndices(
            primitives,
            listOf(-1, 0, 1, 2, 3, 4, 5, 99),
            NumberOps.NumericFilter(gt = 0)
        )
        assertEquals(setOf(0, 4), result)
        // 索引重复只保留一次
        assertEquals(
            setOf(0),
            NumberOps.filterNumberIndices(primitives, listOf(0, 0, 0), NumberOps.NumericFilter(lt = 10))
        )
    }

    @Test
    fun filterReturnsEmptySetWhenNothingMatchesOrInputEmpty() {
        val primitives = listOf(number(1), number(2))
        assertTrue(NumberOps.filterNumberIndices(primitives, listOf(0, 1), NumberOps.NumericFilter(gt = 100)).isEmpty())
        assertTrue(NumberOps.filterNumberIndices(primitives, emptyList(), NumberOps.NumericFilter()).isEmpty())
        assertTrue(NumberOps.filterNumberIndices(emptyList(), listOf(0, 1), NumberOps.NumericFilter()).isEmpty())
        // 全是非数字图元：即使条件为空（全匹配）也不返回任何索引
        val nonNumbers = listOf(range(1, 3), text("5"), line())
        assertTrue(NumberOps.filterNumberIndices(nonNumbers, listOf(0, 1, 2), NumberOps.NumericFilter()).isEmpty())
    }

    @Test
    fun filterRespectsStrictVersusInclusiveBounds() {
        val primitives = listOf(number(4), number(5), number(6), number(7))
        val all = listOf(0, 1, 2, 3)
        // 严格 gt=5：剔除 5 本身
        assertEquals(setOf(2, 3), NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = 5)))
        // 含等号 gt=5：保留 5
        assertEquals(
            setOf(1, 2, 3),
            NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = 5, gtInclusive = true))
        )
        // 严格 lt=6：剔除 6 本身
        assertEquals(setOf(0, 1), NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(lt = 6)))
        // 含等号 lt=6：保留 6
        assertEquals(
            setOf(0, 1, 2),
            NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(lt = 6, ltInclusive = true))
        )
        // 下界严格、上界含等号：只有 6
        assertEquals(
            setOf(2),
            NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = 5, lt = 6, ltInclusive = true))
        )
        // 两侧都含等号 5..6：只剩 5、6
        assertEquals(
            setOf(1, 2),
            NumberOps.filterNumberIndices(
                primitives, all,
                NumberOps.NumericFilter(gt = 5, gtInclusive = true, lt = 6, ltInclusive = true)
            )
        )
        // 两侧都严格 5 < v < 6：无整数解
        assertTrue(
            NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = 5, lt = 6)).isEmpty()
        )
    }

    @Test
    fun filterHandlesNegativeAndBoundaryValuesInLabels() {
        // 数字图元本身可以是负数（±1 能减到 0 以下），筛选直接按数值比较
        val primitives = listOf(number(Int.MIN_VALUE), number(-5), number(0), number(5), number(Int.MAX_VALUE))
        val all = listOf(0, 1, 2, 3, 4)
        assertEquals(setOf(3, 4), NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = 0)))
        assertEquals(setOf(0, 1), NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(lt = 0)))
        // 含等号下界 Int.MIN_VALUE、严格上界 -5：只剩 Int.MIN_VALUE
        assertEquals(
            setOf(0),
            NumberOps.filterNumberIndices(
                primitives, all,
                NumberOps.NumericFilter(gt = Int.MIN_VALUE, gtInclusive = true, lt = -5)
            )
        )
        // 严格下界 -5、严格上界 5：只剩 0；两侧含等号时 0、5、-5 都保留
        assertEquals(
            setOf(2),
            NumberOps.filterNumberIndices(primitives, all, NumberOps.NumericFilter(gt = -5, lt = 5))
        )
        assertEquals(
            setOf(1, 2, 3),
            NumberOps.filterNumberIndices(
                primitives, all,
                NumberOps.NumericFilter(gt = -5, gtInclusive = true, lt = 5, ltInclusive = true)
            )
        )
        // 极大 / 极小区间（含两端）不溢出：Int.MIN..Int.MAX 所有值都在界内
        assertEquals(
            setOf(0, 1, 2, 3, 4),
            NumberOps.filterNumberIndices(
                primitives, all,
                NumberOps.NumericFilter(gt = Int.MIN_VALUE, gtInclusive = true, lt = Int.MAX_VALUE, ltInclusive = true)
            )
        )
    }
}
