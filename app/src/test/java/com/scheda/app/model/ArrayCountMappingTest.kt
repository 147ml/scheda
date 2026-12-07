package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阵列数量手柄映射（ArrayCountMapping）单测。
 *
 * 背景（2026-11-20 修）：数量手柄的拖动换算原先在 pointerInput(Unit) 闭包里捕获了
 * 进入阵列时的旧包围盒 / 旧画布缩放，进入阵列后移动图形或缩放画布就会导致
 * 「一按下行列数暴增、往回拖减不回去」。修复后换算统一走本纯函数，调用方必须喂实时几何。
 *
 * 覆盖：
 *  - 起手恒等（手柄位于第 n 格外边缘 → 映射回 n，不跳动）
 *  - 正向拖出单调、能回到 1
 *  - 反向域与提前翻转点（大图形不必物理穿过）
 *  - 中段死区保持 1 且方向不变
 *  - 单格尺寸无效时不动作（null）
 *  - 回归场景：图形移动后用实时包围盒起手为 1（旧包围盒会算出 7）
 */
class ArrayCountMappingTest {

    /** 简化口径：1px == 1 世界单位，flipCap 直接给 120。 */
    private val flipCap = 120f

    private fun count(
        finger: Float,
        min: Float,
        max: Float,
        base: Float = max - min,
        cell: Float,
        dir: Int = 1,
    ): ArrayCountMapping.CountTarget? =
        ArrayCountMapping.countForAxis(finger, min, max, base, cell, flipCap, dir)

    // ── 起手恒等 ─────────────────────────────────────────────

    @Test
    fun `起手点映射回当前数量`() {
        val min = 0f
        val max = 100f
        val cell = 180f // base 100 + gap 80
        for (n in 1..6) {
            val finger = max + (n - 1) * cell
            val r = count(finger, min, max, cell = cell)
            assertEquals("n=$n 起手应恒等", n, r!!.count)
            assertEquals(1, r.dir)
        }
    }

    @Test
    fun `反向阵列起手点映射回当前数量`() {
        val min = 0f
        val max = 100f
        val cell = 180f
        for (n in 1..5) {
            // 反向时手柄在 min 一侧的外缘
            val finger = min - (n - 1) * cell
            val r = count(finger, min, max, cell = cell, dir = -1)
            assertEquals("反向 n=$n 起手应恒等", n, r!!.count)
            assertEquals(-1, r.dir)
        }
    }

    // ── 正向拖出 / 拖回 ──────────────────────────────────────

    @Test
    fun `正向拖出单调增加且能拖回1`() {
        val min = 0f
        val max = 100f
        val cell = 180f
        val out = listOf(0f, 40f, 120f, 200f, 300f, 400f).map {
            count(max + it, min, max, cell = cell)!!.count
        }
        assertEquals(listOf(1, 2, 2, 3, 3, 4), out)
        // 同一批位置倒着来，数量单调不增，最后回到 1
        val offsets = listOf(0f, 40f, 120f, 200f, 300f, 400f)
        val back = offsets.indices.reversed().map {
            count(max + offsets[it], min, max, cell = cell)!!.count
        }
        assertEquals(out.reversed(), back)
        assertEquals(1, back.last())
    }

    @Test
    fun `跨过一格边界才加一列`() {
        val min = 0f
        val max = 100f
        val cell = 180f
        // 刚好在边缘上 → 1；刚出边缘一点点 → 2（这与原实现语义一致）
        assertEquals(1, count(100f, min, max, cell = cell)!!.count)
        assertEquals(2, count(100.1f, min, max, cell = cell)!!.count)
        // 满一格（179.9）仍 2；到 180.1 变 3
        assertEquals(2, count(279.9f, min, max, cell = cell)!!.count)
        assertEquals(3, count(280.1f, min, max, cell = cell)!!.count)
    }

    // ── 反向域 / 翻转 ────────────────────────────────────────

    @Test
    fun `小图形整个实体内都是1列死区`() {
        // base 100 < flipCap 120 → flipX = min，实体内部全死区
        val min = 0f
        val max = 100f
        assertEquals(1, count(1f, min, max, cell = 180f, dir = 1)!!.count)
        assertEquals(1, count(50f, min, max, cell = 180f, dir = 1)!!.count)
        assertEquals(1, count(99f, min, max, cell = 180f, dir = 1)!!.count)
        // 死区内方向不变（传入 -1 就保持 -1）
        assertEquals(-1, count(50f, min, max, cell = 180f, dir = -1)!!.dir)
    }

    @Test
    fun `大图形在提前翻转点翻转且不必穿过整个图形`() {
        val min = 0f
        val max = 1000f
        val cell = 1180f // base 1000 + gap 180
        val flip = min + (1000f - flipCap) // 880
        // 翻转点右侧一点：仍在正向死区
        val before = count(flip + 1f, min, max, cell = cell, dir = 1)!!
        assertEquals(1, before.count)
        assertEquals(1, before.dir)
        // 翻转点左侧一点：方向转 -1，数量按 (min - finger) 计算
        val after = count(flip - 1f, min, max, cell = cell, dir = 1)!!
        assertEquals(-1, after.dir)
        // 翻转点内侧：d = minX - finger = 0 - 879 < 0 → 直接取 2
        assertEquals(2, after.count)
        // 继续往左、越过左边缘后每格加一
        assertEquals(2, count(-1f, min, max, cell = cell, dir = -1)!!.count)
        assertEquals(2, count(-180f, min, max, cell = cell, dir = -1)!!.count)
        assertEquals(2, count(-1180f, min, max, cell = cell, dir = -1)!!.count)
        assertEquals(3, count(-1181f, min, max, cell = cell, dir = -1)!!.count)
    }

    @Test
    fun `反向状态下越过右边缘会切回正向`() {
        val min = 0f
        val max = 100f
        val cell = 180f
        // 从反向（dir=-1）把手指拖过右边缘：方向切回 +1，数量从 2 起
        val r = count(101f, min, max, cell = cell, dir = -1)!!
        assertEquals(1, r.dir)
        assertEquals(2, r.count)
    }

    // ── 边界 ────────────────────────────────────────────────

    @Test
    fun `单格尺寸无效时不动作`() {
        assertNull(count(500f, 0f, 100f, base = 0.05f, cell = 0.05f))
        assertNull(count(500f, 0f, 100f, base = 0f, cell = 0.1f))
    }

    // ── 本次 bug 的数值回归（映射口径；接线由 ArrayOverlay 读 rememberUpdatedState 保证） ──

    @Test
    fun `映射入参必须是实时包围盒（旧包围盒会算成7列）`() {
        // 进入阵列时图形在 (0,0)-(100,50)，之后被拖到 (1000,800)-(1100,850)。
        val newMin = 1000f
        val newMax = 1100f
        val cell = 180f
        val handleAtRightEdge = newMax // 1 列时手柄恰好停在右边缘

        val live = count(handleAtRightEdge, newMin, newMax, cell = cell)!!
        assertEquals("用实时包围盒，起手必须还是 1 列", 1, live.count)

        // 对照：若仍用旧包围盒（0..100），同一个手指位置会被算成 7 列（原 bug 的数值）
        val stale = count(handleAtRightEdge, 0f, 100f, cell = cell)!!
        assertEquals(7, stale.count)
        assertTrue("这正是修复前「一按下就暴增」的数值", stale.count > live.count)
    }

    @Test
    fun `图形移动后往回拖能减到1`() {
        val newMin = 1000f
        val newMax = 1100f
        val cell = 180f
        // 拖到 max + 2 格 → 3 列；再拖回右边缘 → 1 列
        assertEquals(3, count(newMax + 2 * cell, newMin, newMax, cell = cell)!!.count)
        assertEquals(2, count(newMax + cell, newMin, newMax, cell = cell)!!.count)
        assertEquals(1, count(newMax, newMin, newMax, cell = cell)!!.count)
        assertEquals(1, count(newMax - 1f, newMin, newMax, cell = cell)!!.count)
    }
}
