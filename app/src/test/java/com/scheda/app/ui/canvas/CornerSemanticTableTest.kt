package com.scheda.app.ui.canvas

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 四角语义表 cornerSemanticForStep：按「点按步进档位」整体移位。
 *
 * 屏幕槽位固定（y 向下，按屏幕方位顺时针排列）：0=左上、1=右上、2=右下、3=左下
 * → 语义 [0,1,3,2]（左上缩放0、右上↻1、右下缩放3、左下↺2）。
 * 几何角初始槽位（frameRotation=0）：0=TL→0、1=TR→1、2=BL→3(左下)、3=BR→2(右下)，
 * 即 paddedCorners 顺序 [TL,TR,BL,BR] 的摆放。
 *
 * ⚠️ 下面各档位的期望值是照上表**手算**出来的常量，不是复刻实现算的。
 * 期望值对不上先怀疑手算，别改实现去迎合测试。
 */
class CornerSemanticTableTest {

    private val slotSemantic = intArrayOf(0, 1, 3, 2) // 屏幕槽位 → 语义（固定）
    private val baseSlot = intArrayOf(0, 1, 3, 2)     // 几何角 → 初始屏幕槽位

    /** 档位 0（没点过 / 转了整圈）：几何表本身 [0,1,2,3] */
    @Test
    fun step0KeepsGeometryTable() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3), cornerSemanticForStep(0))
    }

    /** 档位 1（点一次 ↻ 顺时针 90°）：按钮停在原屏幕方位，语义表跟着几何角移位 */
    @Test
    fun step1ShiftsOneSlot() {
        assertArrayEquals(intArrayOf(1, 3, 0, 2), cornerSemanticForStep(1))
    }

    /** 档位 2（点两次，180°） */
    @Test
    fun step2ShiftsTwoSlots() {
        assertArrayEquals(intArrayOf(3, 2, 1, 0), cornerSemanticForStep(2))
    }

    /** 档位 3（点三次，270°） */
    @Test
    fun step3ShiftsThreeSlots() {
        assertArrayEquals(intArrayOf(2, 0, 3, 1), cornerSemanticForStep(3))
    }

    /** 档位 4 = 转满一圈，回到几何表 */
    @Test
    fun step4WrapsToGeometryTable() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3), cornerSemanticForStep(4))
    }

    /** 档位 -1（点 ↺ 逆时针 90°）：等价于 +3 */
    @Test
    fun negativeStepWrapsBackwards() {
        assertArrayEquals(intArrayOf(2, 0, 3, 1), cornerSemanticForStep(-1))
    }

    /**
     * 核心不变量：任意档位下，每个屏幕槽位的语义恒定（按钮不换位）。
     * 几何角 geo 被转到屏幕槽位 slot = (baseSlot[geo] + turns) mod 4，
     * 表[geo] 必须等于该槽位的语义 slotSemantic[slot]。
     * 覆盖 turns -4..8（负数、0、多圈），并顺带校验表始终是 0..3 的排列。
     */
    @Test
    fun screenSlotSemanticIsStableForAnyTurns() {
        for (turns in -4..8) {
            val table = cornerSemanticForStep(turns)
            assertEquals("turns=$turns 表必须是 0..3 的排列", listOf(0, 1, 2, 3), table.sorted().toList())
            for (geo in 0..3) {
                val slot = ((baseSlot[geo] + turns) % 4 + 4) % 4
                assertEquals("turns=$turns geo=$geo slot=$slot", slotSemantic[slot], table[geo])
            }
        }
    }
}
