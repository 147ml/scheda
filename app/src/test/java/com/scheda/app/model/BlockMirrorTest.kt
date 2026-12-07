package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 块镜像（BlockRefPrimitive.mirrorPrimitive）回归单测。
 *
 * 历史 bug：块镜像只翻锚点位置，内容朝向不变、旋转角不取反——
 * 出来的是"平移"不是"镜像"，内容居中的块（形心≈包围盒中心）甚至完全无效果。
 *
 * 镜像的精确分解（J·R(θ) = R(-θ)·J，J=反射矩阵）：
 *   锚点绕镜像轴翻转 + 旋转取反 + 内容翻转位（flipX/flipY）切换。
 * 渲染（withBlockTransform）/包围盒（blockMapPoint）/DXF（explodePrimitives）三处同公式。
 */
class BlockMirrorTest {

    private val pi = kotlin.math.PI.toFloat()

    private fun ref(x: Float, y: Float, rotation: Float = 0f, flipX: Boolean = false, flipY: Boolean = false) =
        DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "b1", x = x, y = y, scale = 1.5f, rotation = rotation,
            color = Color.Black, strokeWidth = 1f,
            flipX = flipX, flipY = flipY
        )

    /** 竖直轴镜像：x 翻转、rotation 取反、flipX 切换、y/flipY 不动 */
    @Test
    fun verticalMirrorFlipsAnchorRotationAndFlip() {
        val r = ref(x = 100f, y = 60f, rotation = 30f * pi / 180f).mirrorPrimitive(cx = 0f, cy = 0f, flipY = false)
        assertTrue(r is DrawingPrimitive.BlockRefPrimitive)
        r as DrawingPrimitive.BlockRefPrimitive
        assertEquals(-100f, r.x, 0.01f)     // 2·0 - 100
        assertEquals(60f, r.y, 0.01f)
        assertEquals(-30f * pi / 180f, r.rotation, 0.001f)
        assertTrue(r.flipX)
        assertTrue(!r.flipY)
    }

    /** 水平轴镜像（横屏模式）：y 翻转、rotation 取反、flipY 切换 */
    @Test
    fun horizontalMirrorFlipsYAxis() {
        val r = ref(x = 30f, y = 80f, rotation = 45f * pi / 180f).mirrorPrimitive(cx = 0f, cy = 0f, flipY = true)
        r as DrawingPrimitive.BlockRefPrimitive
        assertEquals(30f, r.x, 0.01f)
        assertEquals(-80f, r.y, 0.01f)      // 2·0 - 80
        assertEquals(-45f * pi / 180f, r.rotation, 0.001f)
        assertTrue(r.flipY)
        assertTrue(!r.flipX)
    }

    /** 同轴双重镜像必须还原（位置/旋转/翻转位全部回原样） */
    @Test
    fun doubleMirrorRestoresOriginal() {
        val a = ref(x = 17f, y = -42f, rotation = 1.1f, flipX = true)
        val b = a.mirrorPrimitive(cx = 250f, cy = -30f, flipY = false) as DrawingPrimitive.BlockRefPrimitive
        val c = b.mirrorPrimitive(cx = 250f, cy = -30f, flipY = false) as DrawingPrimitive.BlockRefPrimitive
        assertEquals(a.x, c.x, 0.01f)
        assertEquals(a.y, c.y, 0.01f)
        assertEquals(a.rotation, c.rotation, 0.001f)
        assertEquals(a.flipX, c.flipX)
        assertEquals(a.flipY, c.flipY)
    }

    /**
     * 镜像必须真的镜像：块内一个非形心点，经"镜像后的 ref 映射"应等于
     * "原 ref 映射结果再整体反射"（绕 cx 竖直轴）。这是翻转位正确性的端到端断言。
     */
    @Test
    fun mirroredContentPointEqualsReflectedWorldPoint() {
        val centroid = Point2D(500f, 300f)
        val cx = 640f // 镜像轴
        val orig = ref(x = 560f, y = 310f, rotation = 30f * pi / 180f)
        val mirrored = orig.mirrorPrimitive(cx = cx, cy = 0f, flipY = false) as DrawingPrimitive.BlockRefPrimitive

        // 内容局部点（非形心，翻转才可见效）
        val p = Point2D(540f, 280f)
        val worldBefore = blockMapPoint(p.x, p.y, orig, centroid)
        val worldAfter = blockMapPoint(p.x, p.y, mirrored, centroid)

        // 期望 = 绕 x=cx 反射
        assertEquals(2f * cx - worldBefore.x, worldAfter.x, 0.05f)
        assertEquals(worldBefore.y, worldAfter.y, 0.05f)
    }

    /** 形心经镜像映射后仍落在锚点上（锚定语义不因翻转破坏） */
    @Test
    fun centroidStillLandsOnAnchorAfterMirror() {
        val centroid = Point2D(500f, 300f)
        val orig = ref(x = 560f, y = 310f, rotation = 30f * pi / 180f)
        val mirrored = orig.mirrorPrimitive(cx = 640f, cy = 0f, flipY = false) as DrawingPrimitive.BlockRefPrimitive
        val got = blockMapPoint(centroid.x, centroid.y, mirrored, centroid)
        assertEquals(mirrored.x, got.x, 0.01f)
        assertEquals(mirrored.y, got.y, 0.01f)
    }
}
