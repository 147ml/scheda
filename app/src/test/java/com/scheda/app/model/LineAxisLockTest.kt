package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LineAxisLockTest {

    private val eps = 1e-3f
    private val epsDiag = 1e-2f

    /** 竖线：横向分量被丢弃，只保留竖直位移 */
    @Test
    fun verticalLineKeepsOnlyVerticalComponent() {
        val axis = LineAxisLock.axisUnit(10f, 10f, 10f, 110f)
        assertEquals(0f, axis[0], eps)
        assertEquals(1f, axis[1], eps)

        val p = LineAxisLock.project(
            baseX = 10f, baseY = 10f,
            axisX = axis[0], axisY = axis[1],
            accScreenX = 40f, accScreenY = 60f,
            canvasScale = 2f
        )
        assertEquals(10f, p[0], eps)
        assertEquals(40f, p[1], eps)
    }

    /** 横线：纵向分量被丢弃 */
    @Test
    fun horizontalLineKeepsOnlyHorizontalComponent() {
        val axis = LineAxisLock.axisUnit(0f, 0f, 100f, 0f)
        assertEquals(1f, axis[0], eps)
        assertEquals(0f, axis[1], eps)

        val p = LineAxisLock.project(
            baseX = 0f, baseY = 0f,
            axisX = axis[0], axisY = axis[1],
            accScreenX = 25f, accScreenY = -40f,
            canvasScale = 1f
        )
        assertEquals(25f, p[0], eps)
        assertEquals(0f, p[1], eps)
    }

    /** 45° 斜线：位移投影到斜向，两个分量相等 */
    @Test
    fun diagonalLineProjectsOntoItsOwnDirection() {
        val axis = LineAxisLock.axisUnit(0f, 0f, 100f, 100f)

        val p = LineAxisLock.project(
            baseX = 0f, baseY = 0f,
            axisX = axis[0], axisY = axis[1],
            accScreenX = 10f, accScreenY = 0f,
            canvasScale = 1f
        )
        assertEquals(5f, p[0], epsDiag)
        assertEquals(5f, p[1], epsDiag)
    }

    /** 反向拖：沿负方向收缩 */
    @Test
    fun reverseDragShrinksAlongAxis() {
        val axis = LineAxisLock.axisUnit(0f, 0f, 0f, 50f)

        val p = LineAxisLock.project(
            baseX = 0f, baseY = 0f,
            axisX = axis[0], axisY = axis[1],
            accScreenX = 0f, accScreenY = -30f,
            canvasScale = 1f
        )
        assertEquals(0f, p[0], eps)
        assertEquals(-30f, p[1], eps)
    }

    /** 零长线回退到水平方向，不除零 */
    @Test
    fun zeroLengthLineFallsBackToHorizontal() {
        val axis = LineAxisLock.axisUnit(5f, 5f, 5f, 5f)
        assertEquals(1f, axis[0], eps)
        assertEquals(0f, axis[1], eps)

        val p = LineAxisLock.project(
            baseX = 5f, baseY = 5f,
            axisX = axis[0], axisY = axis[1],
            accScreenX = 10f, accScreenY = 7f,
            canvasScale = 1f
        )
        assertEquals(15f, p[0], eps)
        assertEquals(5f, p[1], eps)
    }
}
