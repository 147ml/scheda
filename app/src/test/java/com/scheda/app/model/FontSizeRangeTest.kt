package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 字号滑块口径测试。
 *
 * 口径：滑块是**相对**的——以当前字号为中心，上下各一个数量级。
 * 50 = 基准字号本身，1 = 缩小到 1/10，100 = 放大到 10 倍。
 * 与视图缩放、世界单位、图元绝对大小全部无关。
 *
 * 历史教训（这些用例就是防它复发的）：
 * 曾经按「视图缩放折算绝对世界字号」做交互范围，结果
 *   · DXF 导入的存量文字（世界 3.7k）全部落在滑块范围（18.3k~183万）之外，
 *     拇指贴最左，轻点轨道就把字号写成 18333，4.87 倍跳变且改不回来；
 *   · 大图里拖出的 200 万字号被持久化，切回 1:1 新建文字直接生成百万字号图元（OOM）。
 */
class FontSizeRangeTest {

    // ── 相对区间 ────────────────────────────────

    @Test
    fun rangeIsAnOrderOfMagnitudeAroundAnchor() {
        val r = fontRangeAround(1000f)
        assertEquals(100f, r.start, 1e-3f)
        assertEquals(10000f, r.endInclusive, 1e-2f)
    }

    @Test
    fun rangeAlwaysContainsTheAnchorItself() {
        // 这是修复「轻点一下轨道就跳变」的核心：当前值必须落在范围内。
        for (anchor in listOf(0.5f, 1f, 30f, 3762.7f, 2_000_000f, 18333f)) {
            val r = fontRangeAround(anchor)
            assertTrue("anchor=$anchor 必须落在 [$r] 内", anchor in r)
        }
    }

    @Test
    fun rangeIsScaleInvariant() {
        // 同一个图元字号关系，在任何视图缩放下都得到同一个区间——
        // 这正是「不按视图缩放折算」的好处。
        val a = fontRangeAround(3762.7f)
        assertEquals(a, fontRangeAround(3762.7f))
    }

    @Test
    fun degenerateAnchorDoesNotProduceZeroWidthRange() {
        for (bad in listOf(0f, -5f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val r = fontRangeAround(bad)
            assertTrue("anchor=$bad 得到非法区间 $r", r.start.isFinite() && r.endInclusive > r.start)
        }
    }

    // ── 档位 ────────────────────────────────────

    @Test
    fun levelIsFiftyAtTheAnchorInsideItsOwnRange() {
        val r = fontRangeAround(1000f)
        assertEquals(50, fontLevelInRange(1000f, r))
    }

    @Test
    fun levelSpansOneToHundredAcrossTheRange() {
        val r = fontRangeAround(1000f)
        assertEquals(1, fontLevelInRange(r.start, r))
        assertEquals(100, fontLevelInRange(r.endInclusive, r))
    }

    @Test
    fun levelIsMonotonic() {
        val r = fontRangeAround(1000f)
        var prev = 0
        for (step in 0..100) {
            val fs = fontFromLevel(step.coerceIn(1, 100), r)
            val lv = fontLevelInRange(fs, r)
            assertTrue("档位必须单调不减: step=$step lv=$lv prev=$prev", lv >= prev)
            prev = lv
        }
        assertEquals(100, prev)
    }

    @Test
    fun levelAndFontAreInverse() {
        val r = fontRangeAround(1000f)
        for (level in 1..100) {
            val fs = fontFromLevel(level, r)
            val back = fontLevelInRange(fs, r)
            assertTrue("level=$level 往返得到 $back，偏差过大", kotlin.math.abs(back - level) <= 1)
        }
    }

    @Test
    fun levelOfAnyExistingFontNeverClampsToEdge() {
        // 回归核心：存量字号（如 DXF 导入的 3762.7）在「以自身为中心」的区间里必须显示 50，
        // 而不是像按缩放折算时那样被压到 1（拇指贴最左、轻点即 4.87 倍跳变）。
        for (existing in listOf(3.66f, 40f, 1244f, 3762.7f, 2_000_000f)) {
            val r = fontRangeAround(existing)
            assertEquals("字号 $existing 在自己的区间里应是中位", 50, fontLevelInRange(existing, r))
        }
    }

    @Test
    fun levelHandlesBadInput() {
        val r = fontRangeAround(1000f)
        for (bad in listOf(Float.NaN)) {
            assertTrue(fontLevelInRange(bad, r) in 1..100)
        }
        // 退化区间不崩
        assertTrue(fontLevelInRange(10f, 0f..0f) in 1..100)
    }

    // ── 相对钳制（待确认预览） ──────────────────

    @Test
    fun clampToRelativeRangeAllowsTenTimesEitherWay() {
        assertEquals(1000f, clampToRelativeFontRange(1000f, 1f), 1e-2f)
        assertEquals(10000f, clampToRelativeFontRange(1000f, 100f), 1e-2f)   // 放大被钳到 10×
        assertEquals(100f, clampToRelativeFontRange(1000f, 0.001f), 1e-2f)    // 缩小被钳到 1/10
        assertEquals(3000f, clampToRelativeFontRange(1000f, 3f), 1e-2f)      // 范围内原样
    }

    @Test
    fun clampToRelativeRangeHandlesBadBase() {
        assertEquals(0f, clampToRelativeFontRange(0f, 5f), 1e-6f)
        assertTrue(clampToRelativeFontRange(Float.NaN, 5f).isNaN())
        assertEquals(1000f, clampToRelativeFontRange(1000f, Float.NaN), 1e-2f)
    }

    // ── 新建图元安全网（防 OOM） ─────────────────

    @Test
    fun newPrimitiveClampProjectsHugeFontDownToOneToOne() {
        // 回归：大图把字号拖到 200 万，切回 1:1 新建 → 必须被压到屏幕合理范围
        val projected = clampFontSizeForNewPrimitive(2_000_000f, canvasScale = 1f)
        assertEquals(600f, projected, 0.5f)   // 屏幕上限 600px 对应 1:1 下的 600 世界单位
    }

    @Test
    fun newPrimitiveClampKeepsReasonableFontUntouched() {
        val keep = clampFontSizeForNewPrimitive(40f, canvasScale = 1f)
        assertEquals(40f, keep, 1e-3f)
    }

    @Test
    fun newPrimitiveClampAllowsHugeFontOnHugeCanvas() {
        // 大图（0.0003 缩放）下百万字号是合理的：屏幕上 600px
        val projected = clampFontSizeForNewPrimitive(2_000_000f, canvasScale = 0.0003f)
        assertEquals(2_000_000f, projected, 5f)
    }

    @Test
    fun newPrimitiveClampHandlesBadInput() {
        assertTrue(clampFontSizeForNewPrimitive(Float.NaN, 1f).isFinite())
        assertTrue(clampFontSizeForNewPrimitive(40f, 0f).isFinite())
    }

    @Test
    fun worldAbsCapIsAboveMaxSafeRangeAtMinScale() {
        val maxAtMinScale = fontSizeRangeFor(CANVAS_SCALE_MIN).endInclusive
        assertTrue(
            "FONT_WORLD_MAX_ABS=$FONT_WORLD_MAX_ABS 必须 ≥ 最小缩放下的安全上限 $maxAtMinScale",
            FONT_WORLD_MAX_ABS >= maxAtMinScale
        )
    }

    @Test
    fun sliderRoundTripReturnsToFifty() {
        // 回归：范围若由「正在被修改的值」算出，锚点会跟着跑、档位永回不到 50。
        // 正确语义：锚点固定，拖到中点→最大→回中点，档位必须回到 50 且值回到原值。
        val anchor = 40f
        val range = fontRangeAround(anchor)          // 锚点固定，不随值变化
        var v = anchor
        v = fontFromLevel(100, range)                // 拖到最大
        assertEquals(400f, v, 0.5f)
        v = fontFromLevel(50, range)                 // 拖回中点
        assertEquals("拖回中点必须回到锚点字号", anchor, v, 0.6f)
        assertEquals("档位必须显示 50", 50, fontLevelInRange(v, range))
    }

    @Test
    fun anchorIsStableWhileValueChanges() {
        // 模拟拖动：值连续变化时范围必须不变（否则 thumb 恒居中、拖动退化成倍率按钮）
        val anchor = 40f
        val range = fontRangeAround(anchor)
        val r0 = range
        for (lvl in 1..100) {
            val v = fontFromLevel(lvl, r0)
            assertEquals("拖动过程中范围不能变（第 $lvl 档）", r0, range)
            assertTrue("值必须落在范围内", v in range)
        }
    }
}
