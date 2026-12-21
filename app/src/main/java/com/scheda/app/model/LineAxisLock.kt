package com.scheda.app.model

import kotlin.math.sqrt

/**
 * 正交锁定下拖直线端点的轴向约束：把「起手端点 + 手指累计位移」投影到这条线自己的方向上。
 *
 * 画布是等比缩放，方向单位向量在屏幕与世界坐标下一致；传入的累计位移是屏幕像素，
 * 返回值是 primitive 坐标（不含 pendingEdit.offset）。
 */
object LineAxisLock {

    /** 线方向单位向量；零长线回退到水平方向，避免除零 */
    fun axisUnit(startX: Float, startY: Float, endX: Float, endY: Float): FloatArray {
        val dx = endX - startX
        val dy = endY - startY
        val len = sqrt(dx * dx + dy * dy)
        if (len < 1e-4f) return floatArrayOf(1f, 0f)
        return floatArrayOf(dx / len, dy / len)
    }

    /**
     * 把屏幕累计位移投影到线的方向上，返回新的端点 primitive 坐标（另一端固定）。
     *
     * @param baseX/baseY 起手端点的 primitive 坐标
     * @param axisX/axisY 线方向单位向量（[axisUnit] 的结果）
     * @param accScreenX/accScreenY 手指累计位移（屏幕像素）
     * @param canvasScale 画布缩放（屏幕像素 → primitive 单位）
     */
    fun project(
        baseX: Float,
        baseY: Float,
        axisX: Float,
        axisY: Float,
        accScreenX: Float,
        accScreenY: Float,
        canvasScale: Float
    ): FloatArray {
        val s = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
        val along = accScreenX * axisX + accScreenY * axisY
        return floatArrayOf(baseX + axisX * along / s, baseY + axisY * along / s)
    }
}
