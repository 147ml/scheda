package com.scheda.app.ui.canvas

import androidx.compose.ui.geometry.Offset
import com.scheda.app.model.PendingEdit
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI

/**
 * 被拖手柄跟随位置的变换 pendingEditApplyToPoint：
 * 存储视觉点 → 世界坐标，必须与图形预览 drawPrimitiveAt.worldToScreen 同一套式子。
 *
 * 期望值按渲染公式独立手算（不复刻实现），核心场景是"待确认里点过旋转按钮"
 * （rotation 在 pendingEdit、图元自身 0°）——此前手柄直接用存储中点，
 * 与被拖的边差一个旋转角（2026-11-17 手柄飞出）。
 */
class PendingEditHandleTransformTest {

    private fun pe(
        rotation: Float = 0f,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        pivotX: Float = 0f,
        pivotY: Float = 0f,
    ) = PendingEdit(
        active = true, rotation = rotation,
        scaleX = scaleX, scaleY = scaleY,
        offsetX = offsetX, offsetY = offsetY,
        pivotX = pivotX, pivotY = pivotY,
    )

    private val r90 = (PI / 2).toFloat()
    private val r180 = PI.toFloat()

    /** 未旋转时原样透传（修复前的既有行为，防回归） */
    @Test
    fun identityWhenNoTransform() {
        val out = pendingEditApplyToPoint(Offset(130f, 50f), pe(pivotX = 100f, pivotY = 50f))
        assertEquals(130f, out.x, 0.001f)
        assertEquals(50f, out.y, 0.001f)
    }

    /** 待确认旋转 90°：存储上边中点 (0,-25) → 世界 (25,0)（视觉右边中点）——本次 bug 的直接场景 */
    @Test
    fun rotate90mapsStoredTopMidToVisualRightMid() {
        val out = pendingEditApplyToPoint(Offset(0f, -25f), pe(rotation = r90))
        assertEquals(25f, out.x, 0.001f)
        assertEquals(0f, out.y, 0.001f)
    }

    /** 旋转 180°：上边中点翻到下边 (0,25) */
    @Test
    fun rotate180mapsStoredTopMidToBottomMid() {
        val out = pendingEditApplyToPoint(Offset(0f, -25f), pe(rotation = r180))
        assertEquals(0f, out.x, 0.001f)
        assertEquals(25f, out.y, 0.001f)
    }

    /** scale 先于 rotation 施加：scaleY=2 把 (0,-25) 拉到 (0,-50)，再转 90° → (50,0) */
    @Test
    fun scaleAppliedBeforeRotation() {
        val out = pendingEditApplyToPoint(Offset(0f, -25f), pe(rotation = r90, scaleY = 2f))
        assertEquals(50f, out.x, 0.001f)
        assertEquals(0f, out.y, 0.001f)
    }

    /** offset 最后加 */
    @Test
    fun offsetAddedLast() {
        val out = pendingEditApplyToPoint(Offset(5f, 5f), pe(offsetX = 10f, offsetY = 20f))
        assertEquals(15f, out.x, 0.001f)
        assertEquals(25f, out.y, 0.001f)
    }

    /** 绕非原点 pivot 旋转：pivot(100,100)，其正上方 25 的点转 90° → pivot 正右方 (125,100) */
    @Test
    fun rotationIsAroundPivotNotOrigin() {
        val out = pendingEditApplyToPoint(Offset(100f, 75f), pe(rotation = r90, pivotX = 100f, pivotY = 100f))
        assertEquals(125f, out.x, 0.001f)
        assertEquals(100f, out.y, 0.001f)
    }

    /**
     * 对拍：手柄路径（pendingEditApplyToPoint → PFO 的 worldToScreen）
     * vs 渲染路径（drawPrimitiveAt.worldToScreen 完整式子，测试内独立复算）——
     * 两条路径算同一个屏幕点。实现里漏掉 rotation/scale/offset 任何一项，此用例即失败。
     */
    @Test
    fun handlePathAgreesWithPreviewRenderingPath() {
        val stored = Offset(70f, 60f)                       // 存储视觉点
        val pend = pe(
            rotation = r90, scaleX = 1.5f, scaleY = 0.8f,
            offsetX = 3f, offsetY = -7f, pivotX = 40f, pivotY = 60f,
        )
        val canvasScale = 2.5f; val canvasOffX = 11f; val canvasOffY = 22f

        // 路径 A：手柄（本修复）→ PFO worldToScreen（只做画布 scale/offset）
        val world = pendingEditApplyToPoint(stored, pend)
        val viaHandle = Offset(world.x * canvasScale + canvasOffX, world.y * canvasScale + canvasOffY)

        // 路径 B：图形预览渲染（drawPrimitiveAt.worldToScreen 完整式，独立复算）
        val lx = (stored.x - pend.pivotX) * pend.scaleX
        val ly = (stored.y - pend.pivotY) * pend.scaleY
        val c = kotlin.math.cos(pend.rotation); val s = kotlin.math.sin(pend.rotation)
        val rx = pend.pivotX + lx * c - ly * s + pend.offsetX
        val ry = pend.pivotY + lx * s + ly * c + pend.offsetY
        val viaRender = Offset(rx * canvasScale + canvasOffX, ry * canvasScale + canvasOffY)

        assertEquals(viaRender.x, viaHandle.x, 0.001f)
        assertEquals(viaRender.y, viaHandle.y, 0.001f)
    }
}
