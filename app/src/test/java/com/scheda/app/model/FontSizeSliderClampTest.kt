package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 大字号滑块纯逻辑回归：世界字号收口、滑块范围收口、对数 fraction/值互算。
 *
 * 背景：字号滑块的相对区间是「锚点 ± 一个数量级」，但世界字号硬上限是 2,000,000、硬下限是 1。
 * 锚点 > 20 万时旧 [fontRangeAround] 的上限（锚点×10）会超过 200 万，滑轨上半段对应的值在写入侧
 * 永远被 clamp 回 200 万；锚点 < 10 时下限 < 1 同理。这里锁死收口后的三件事：
 *   · [clampFontWorldSize] 与 ViewModel 写入 clamp 同口径；
 *   · [fontSliderRangeAround] 只收口两端，普通锚点（10..200000）与原 [fontRangeAround] 等价；
 *   · [logSliderFraction] / [logSliderValue] 在收口后的范围上互逆、单调、不越界、不产生 NaN。
 */
class FontSizeSliderClampTest {

    private val minAbs = FONT_WORLD_MIN_ABS
    private val maxAbs = FONT_WORLD_MAX_ABS

    // ── clampFontWorldSize ──────────────────────────────────

    @Test
    fun clampHandlesZeroNegativeAndTiny() {
        assertEquals(1f, clampFontWorldSize(0f), 0f)
        assertEquals(1f, clampFontWorldSize(-0f), 0f)
        assertEquals(1f, clampFontWorldSize(-5f), 0f)
        assertEquals(1f, clampFontWorldSize(0.5f), 0f)
        assertEquals(1f, clampFontWorldSize(0.999f), 0f)
        assertEquals(1f, clampFontWorldSize(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun clampKeepsLegalSizesUntouched() {
        for (v in listOf(1f, 1.5f, 30f, 40f, 3762.7f, 200_000f, 500_000f, 1_000_000f, 2_000_000f)) {
            assertEquals("合法字号 $v 应原样返回", v, clampFontWorldSize(v), 0f)
        }
    }

    @Test
    fun clampCapsHugeSizesAndPositiveInfinity() {
        assertEquals(2_000_000f, clampFontWorldSize(2_000_001f), 0f)
        assertEquals(2_000_000f, clampFontWorldSize(5_000_000f), 0f)
        assertEquals(2_000_000f, clampFontWorldSize(20_000_000f), 0f)
        assertEquals(2_000_000f, clampFontWorldSize(Float.MAX_VALUE), 0f)
        assertEquals(2_000_000f, clampFontWorldSize(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun clampTurnsNaNIntoMin() {
        assertEquals(1f, clampFontWorldSize(Float.NaN), 0f)
    }

    @Test
    fun clampIsBoundedAndIdempotent() {
        val inputs = listOf(
            Float.NEGATIVE_INFINITY, -5f, 0f, 0.5f, 1f, 40f, 200_000f, 500_000f,
            1_000_000f, 2_000_000f, 5_000_000f, Float.POSITIVE_INFINITY, Float.NaN
        )
        for (v in inputs) {
            val once = clampFontWorldSize(v)
            assertTrue("clamp($v)=$once 必须有限", once.isFinite())
            assertTrue("clamp($v)=$once 必须落在 [$minAbs, $maxAbs]", once in minAbs..maxAbs)
            assertEquals("clamp 幂等：$v", once, clampFontWorldSize(once), 0f)
        }
    }

    // ── fontSliderRangeAround ───────────────────────────────

    @Test
    fun normalAnchorRangeMatchesLegacyFontRangeAround() {
        for (anchor in listOf(10f, 10.5f, 30f, 40f, 1000f, 3762.7f, 50_000f, 100_000f, 199_999f, 200_000f)) {
            val legacy = fontRangeAround(anchor)
            val range = fontSliderRangeAround(anchor)
            assertEquals("锚点 $anchor 下限应与原区间一致", legacy.start, range.start, 0f)
            assertEquals("锚点 $anchor 上限应与原区间一致", legacy.endInclusive, range.endInclusive, 0f)
            assertEquals(legacy, range)
        }
    }

    @Test
    fun hugeAnchorRangeIsCappedAtWorldMax() {
        val r2m = fontSliderRangeAround(2_000_000f)
        assertEquals(200_000f, r2m.start, 0f)
        assertEquals(2_000_000f, r2m.endInclusive, 0f)

        val r1m = fontSliderRangeAround(1_000_000f)
        assertEquals(100_000f, r1m.start, 0f)
        assertEquals(2_000_000f, r1m.endInclusive, 0f)

        val r500k = fontSliderRangeAround(500_000f)
        assertEquals(50_000f, r500k.start, 0f)
        assertEquals(2_000_000f, r500k.endInclusive, 0f)

        val r200kPlus = fontSliderRangeAround(200_001f)
        assertEquals(20_000.1f, r200kPlus.start, 1e-2f)
        assertEquals(2_000_000f, r200kPlus.endInclusive, 0f)

        // 超过硬上限的锚点先收口到 2M，再算区间
        assertEquals(r2m, fontSliderRangeAround(2_000_001f))
        assertEquals(r2m, fontSliderRangeAround(5_000_000f))
        assertEquals(r2m, fontSliderRangeAround(Float.POSITIVE_INFINITY))
    }

    @Test
    fun tinyAnchorRangeIsFlooredAtWorldMin() {
        val r1 = fontSliderRangeAround(1f)
        assertEquals(1f, r1.start, 0f)
        assertEquals(10f, r1.endInclusive, 0f)

        val r5 = fontSliderRangeAround(5f)
        assertEquals(1f, r5.start, 0f)
        assertEquals(50f, r5.endInclusive, 0f)

        // 低于硬下限的锚点先收口到 1，再算区间
        assertEquals(r1, fontSliderRangeAround(0.5f))
        assertEquals(r1, fontSliderRangeAround(0f))
        assertEquals(r1, fontSliderRangeAround(-3f))
        assertEquals(r1, fontSliderRangeAround(Float.NaN))
        assertEquals(r1, fontSliderRangeAround(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun rangeAlwaysContainsAnchorAndStaysInsideWorldBounds() {
        val anchors = listOf(
            1f, 2f, 5f, 9f, 10f, 30f, 40f, 1000f, 20_000f, 100_000f,
            200_000f, 200_001f, 300_000f, 500_000f, 1_000_000f, 2_000_000f
        )
        for (anchor in anchors) {
            val r = fontSliderRangeAround(anchor)
            assertTrue("锚点 $anchor 区间 $r 端点必须有限", r.start.isFinite() && r.endInclusive.isFinite())
            assertTrue("锚点 $anchor 下限 ${r.start} 不得低于 $minAbs", r.start >= minAbs)
            assertTrue("锚点 $anchor 上限 ${r.endInclusive} 不得高于 $maxAbs", r.endInclusive <= maxAbs)
            assertTrue("锚点 $anchor 区间 $r 必须非退化", r.start < r.endInclusive)
            assertTrue("锚点 $anchor 必须落在 $r 内", anchor in r)
        }
        // 非法锚点：收口后的合法值在区间内，区间本身仍合法
        for (bad in listOf(0f, -5f, 0.5f, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, 5_000_000f)) {
            val r = fontSliderRangeAround(bad)
            val clamped = clampFontWorldSize(bad)
            assertTrue("非法锚点 $bad 得到 $r", r.start >= minAbs && r.endInclusive <= maxAbs && r.start < r.endInclusive)
            assertTrue("非法锚点 $bad 收口为 $clamped，应落在 $r 内", clamped in r)
        }
    }

    // ── logSliderFraction / logSliderValue ──────────────────

    @Test
    fun logFractionMapsRangeEndpointsToZeroAndOne() {
        val ranges = listOf(
            1f..10f,
            20_000f..200_000f,
            50_000f..2_000_000f,
            100_000f..2_000_000f,
            200_000f..2_000_000f,
        )
        for (r in ranges) {
            assertEquals("lo 应映射到 0：$r", 0f, logSliderFraction(r.start, r), 1e-6f)
            assertEquals("hi 应映射到 1：$r", 1f, logSliderFraction(r.endInclusive, r), 1e-6f)
        }
    }

    @Test
    fun logFractionUsesLog10Formula() {
        val ranges = listOf(50_000f..2_000_000f, 100_000f..2_000_000f, 200_000f..2_000_000f)
        for (r in ranges) {
            val lo = r.start.toDouble()
            val hi = r.endInclusive.toDouble()
            for (v in listOf(250_000f, 500_000f, 1_000_000f, 1_500_000f)) {
                val expected = (log10(v / lo) / log10(hi / lo)).toFloat()
                assertEquals("range=$r value=$v", expected, logSliderFraction(v, r), 1e-5f)
            }
        }
    }

    @Test
    fun logValueAndFractionAreInverseAndStayInsideWorldBounds() {
        // 大字号锚点 + 收口后的范围：0→lo、1→hi、中间单调、往返一致、绝不超 2M
        val anchors = listOf(1f, 10f, 200_000f, 500_000f, 1_000_000f, 2_000_000f)
        for (anchor in anchors) {
            val r = fontSliderRangeAround(anchor)
            assertEquals("anchor=$anchor 的 0 档应落在 lo", r.start, logSliderValue(0f, r), 1e-3f)
            assertEquals("anchor=$anchor 的 1 档应落在 hi", r.endInclusive, logSliderValue(1f, r), r.endInclusive * 1e-6f + 1e-3f)

            var prevValue = logSliderValue(0f, r)
            var prevFraction = 0f
            for (i in 1..20) {
                val f = i / 20f
                val v = logSliderValue(f, r)
                val back = logSliderFraction(v, r)
                assertTrue("anchor=$anchor f=$f value=$v 必须有限且不越界", v.isFinite() && v in minAbs..maxAbs && v in r)
                assertTrue("anchor=$anchor f=$f value 应单调不减：$prevValue → $v", v >= prevValue - 1e-3f)
                assertTrue("anchor=$anchor f=$f fraction 应单调不减：$prevFraction → $back", back >= prevFraction - 1e-5f)
                assertEquals("anchor=$anchor f=$f 往返误差", f, back, 1e-4f)
                prevValue = v
                prevFraction = back
            }
            assertEquals("anchor=$anchor 扫到末尾应为 1", 1f, prevFraction, 1e-5f)

            for (v in listOf(r.start, (r.start + r.endInclusive) / 2f, sqrt(r.start.toDouble() * r.endInclusive.toDouble()).toFloat(), r.endInclusive)) {
                val back = logSliderValue(logSliderFraction(v, r), r)
                assertEquals("anchor=$anchor value=$v 往返误差", v, back, v * 1e-4f + 1e-2f)
            }
        }
    }

    @Test
    fun twoMillionAnchorMidDragStaysBelowCap() {
        // 2M 锚点收口后范围 = [200k, 2M]：中点约 632,455.5，不再是「拖到 50% 以外全被压回 2M」
        val range = fontSliderRangeAround(2_000_000f)
        assertEquals(200_000f, range.start, 0f)
        assertEquals(2_000_000f, range.endInclusive, 0f)
        val mid = logSliderValue(0.5f, range)
        assertEquals(632_455.5f, mid, 1f)
        assertEquals(0.5f, logSliderFraction(mid, range), 1e-5f)
        for (i in 0..100) {
            val f = i / 100f
            val v = clampFontWorldSize(logSliderValue(f, range))
            assertTrue("f=$f → $v 不得超出世界区间", v in minAbs..maxAbs)
            assertEquals("f=$f 往返", f, logSliderFraction(v, range), 2e-3f)
        }
    }

    @Test
    fun logFractionCoercesOutOfRangeFiniteValues() {
        val r = 200_000f..2_000_000f
        assertEquals(0f, logSliderFraction(1f, r), 0f)
        assertEquals(0f, logSliderFraction(-100f, r), 0f)
        assertEquals(1f, logSliderFraction(50_000_000f, r), 0f)
        assertEquals(1f, logSliderFraction(2_000_001f, r), 0f)
    }

    @Test
    fun logFractionHandlesInvalidRangeOrValueSafely() {
        val badRanges = listOf(
            (0f..0f),
            (0f..10f),
            (-10f..10f),
            (10f..10f),
            (10f..1f),
            (Float.NaN..10f),
            (1f..Float.POSITIVE_INFINITY),
        )
        for (r in badRanges) {
            val f = logSliderFraction(100f, r)
            assertTrue("非法区间 $r 的 fraction 应是有限 0..1，实际 $f", f.isFinite() && f == 0f)
            val v = logSliderValue(0.5f, r)
            if (r.start.isFinite()) {
                assertEquals("非法区间 $r 应返回 lo", r.start, v, 0f)
            } else {
                assertTrue("非有限区间 $r 返回 lo（可非有限）", v.isNaN() || !v.isFinite())
            }
        }
        val good = 100_000f..2_000_000f
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals("非法值 $bad 应返回 0", 0f, logSliderFraction(bad, good), 0f)
            assertEquals("非法 fraction $bad 按 0 处理 → lo", good.start, logSliderValue(bad, good), 0f)
        }
    }

    @Test
    fun logValueCoercesOutOfRangeFractions() {
        val r = 100_000f..2_000_000f
        assertEquals(r.start, logSliderValue(-1f, r), 0f)
        assertEquals(r.start, logSliderValue(0f, r), 1e-3f)
        assertEquals(r.endInclusive, logSliderValue(1f, r), 1f)
        assertEquals(r.endInclusive, logSliderValue(2f, r), 1f)
        // 收口后的每个范围：任意 fraction 都落在世界合法区间且不超上限
        for (anchor in listOf(1f, 10f, 1000f, 200_000f, 500_000f, 1_000_000f, 2_000_000f)) {
            val range = fontSliderRangeAround(anchor)
            for (f in listOf(-0.5f, 0f, 0.25f, 0.5f, 0.75f, 1f, 1.5f)) {
                val v = logSliderValue(f, range)
                assertTrue("anchor=$anchor f=$f → $v", v.isFinite() && v in minAbs..maxAbs && v in range)
            }
        }
    }
}
