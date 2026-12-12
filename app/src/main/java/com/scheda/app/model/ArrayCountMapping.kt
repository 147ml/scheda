package com.scheda.app.model

import kotlin.math.ceil
import kotlin.math.max

/**
 * 阵列数量手柄的「手指位置 → 数量/方向」映射（纯函数，便于单测与仿真对拍）。
 *
 * 口径（与 ArrayOverlay 原有几何语义一致）：
 *  - 正向域（finger > max）：n = 1 + ceil((finger - max) / cell)，起手点恒等；刚出边缘即 2；
 *  - 反向域（finger < flip = min + max(0, base - flipCap)）：n = 1 + ceil((min - finger) / cell)，
 *    d <= 0（大图形提前翻转）时取 2；方向转为 -1；
 *  - 中段（实体内）是死区：数量 1、方向不变。
 *
 * 手柄位于「第 n 格的外边缘」，所以起手时 finger == 外边缘 → 映射回当前 n，不会跳动。
 * 调用方必须传**实时**的包围盒/单格宽/画布缩放换算出的 finger——闭包里缓存旧几何值会
 * 让起手数量直接错位（历史上就是这个问题导致行列数暴增/减不回去）。
 */
object ArrayCountMapping {

    /** @param count 目标数量；@param dir 目标方向（1=正向、-1=反向） */
    data class CountTarget(val count: Int, val dir: Int)

    /**
     * @param finger 手指位置折算到世界坐标（已扣除画布偏移与选区偏移）
     * @param min      包围盒起点（X 用 minX、Y 用 minY）
     * @param max      包围盒终点（X 用 maxX、Y 用 maxY）
     * @param base     图形在对应轴上的尺寸
     * @param cell     单格尺寸 = base + gap
     * @param flipCap  翻转死区长度（世界单位）
     * @param dir      当前方向
     * @return null = 单格尺寸无效（调用方不动作，保持原状）
     */
    fun countForAxis(
        finger: Float,
        min: Float,
        max: Float,
        base: Float,
        cell: Float,
        flipCap: Float,
        dir: Int,
    ): CountTarget? {
        if (cell <= 0.1f) return null
        val flip = min + max(0f, base - flipCap)
        return when {
            finger < flip -> {
                val d = min - finger
                val n = if (d <= 0f) 2 else max(2, 1 + ceil(d / cell).toInt())
                CountTarget(n, -1)
            }
            finger > max -> {
                val u = (finger - max) / cell
                val n = if (u <= 0f) 1 else max(2, 1 + ceil(u).toInt())
                CountTarget(n, 1)
            }
            else -> CountTarget(1, dir)
        }
    }
}
