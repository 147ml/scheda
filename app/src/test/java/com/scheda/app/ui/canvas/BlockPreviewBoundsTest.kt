package com.scheda.app.ui.canvas

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * 图块缩略图预览（BlockPreview）的包围盒/适配回归单测。
 *
 * 历史 bug：预览自写一套简化绘制与 bounds——
 * - 旋转矩形只取未旋转 corners，门扇（竖向四角 + rotation）缩略图变回竖直细长条；
 * - 椭圆按 max(|dx|,|dy|) 画正圆，忽略 rx/ry 与 rotation；
 * - 嵌套块不参与 bounds 也不绘制。
 * 现统一走 BlockRender 的 drawBlockContents（与画布同一入口），bounds 也必须同口径。
 */
class BlockPreviewBoundsTest {

    private val pi = PI.toFloat()
    private val black = Color.Black

    private fun assertBounds(msg: String, expected: FloatArray, actual: FloatArray?, eps: Float = 1e-3f) {
        assertTrue("$msg: bounds 不应为 null", actual != null)
        for (i in 0..3) assertEquals("$msg[$i]", expected[i], actual!![i], eps)
    }

    private fun rect(
        minX: Float, minY: Float, maxX: Float, maxY: Float,
        rotation: Float = 0f, strokeWidth: Float = 0f, lineScaleFactor: Float = 1f
    ) = DrawingPrimitive.RectanglePrimitive(
        corners = listOf(
            Point2D(minX, minY), Point2D(maxX, minY),
            Point2D(maxX, maxY), Point2D(minX, maxY)
        ),
        rotation = rotation, color = black, strokeWidth = strokeWidth,
        lineScaleFactor = lineScaleFactor
    )

    @Test
    fun 旋转矩形_包围盒按绕中心旋转展开() {
        // 门扇情形：存的是竖向四角 + 90° 旋转角 → 画布绕 AABB 中心转成横向 100×20
        val r = rect(90f, 50f, 110f, 150f, rotation = pi / 2f)
        assertBounds("旋转 90° 矩形", floatArrayOf(50f, 90f, 150f, 110f), blockContentBounds(listOf(r)))
    }

    @Test
    fun 椭圆_包围盒用rxry与rotation而非取大半径当正圆() {
        val e = DrawingPrimitive.CirclePrimitive(
            centerX = 0f, centerY = 0f, endX = 100f, endY = 0f,
            rotation = 0f, rx = 100f, ry = 20f, color = black, strokeWidth = 0f
        )
        assertBounds("未旋转扁椭圆", floatArrayOf(-100f, -20f, 100f, 20f), blockContentBounds(listOf(e)))
        assertBounds(
            "旋转 90° 扁椭圆", floatArrayOf(-20f, -100f, 20f, 100f),
            blockContentBounds(listOf(e.copy(rotation = pi / 2f)))
        )
    }

    @Test
    fun 圆弧_包围盒按弧段紧致AABB并计线宽与闪电外扩() {
        // 圆心 (10,20)、半径 30、0°→90°（屏幕顺时针：+x 到 +y）→ 弧段只占右下象限
        val arc = DrawingPrimitive.ArcPrimitive(
            centerX = 10f, centerY = 20f, rx = 30f, ry = 30f,
            startAngle = 0f, sweepAngle = pi / 2f,
            color = black, strokeWidth = 0f
        )
        assertBounds("四分之一圆弧紧致AABB", floatArrayOf(10f, 20f, 40f, 50f), blockContentBounds(listOf(arc)))

        // 线宽 4 × 倍率 2 → 单边外扩半个线宽 4
        val thick = arc.copy(strokeWidth = 4f, lineScaleFactor = 2f)
        assertBounds("圆弧线宽外扩", floatArrayOf(6f, 16f, 44f, 54f), blockContentBounds(listOf(thick)))

        // 闪电线型：再加 X 标记外扩 17 × lf=2 = 34 → 单边 4+34=38
        val lightning = thick.copy(lineStyle = LineStyle(LineType.LIGHTNING))
        assertBounds("圆弧闪电外扩", floatArrayOf(-28f, -18f, 78f, 88f), blockContentBounds(listOf(lightning)))

        // 旋转椭圆弧：rotation=90°，rx=30/ry=10，0°→180° → x∈[0,10]、y∈[-10,50]
        val ellipseArc = DrawingPrimitive.ArcPrimitive(
            centerX = 10f, centerY = 20f, rx = 30f, ry = 10f,
            rotation = pi / 2f, startAngle = 0f, sweepAngle = pi,
            color = black, strokeWidth = 0f
        )
        assertBounds("旋转椭圆半弧", floatArrayOf(0f, -10f, 10f, 50f), blockContentBounds(listOf(ellipseArc)))
    }

    @Test
    fun 嵌套块_包围盒按blockMapPoint映射内层内容() {
        val inner = BlockDef(
            id = "inner", name = "inner",
            primitives = listOf(rect(0f, 0f, 10f, 20f)),
            snapPoints = emptyList()
        )
        val ref = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "inner", x = 100f, y = 50f,
            scale = 2f, rotation = pi / 2f,
            color = black, strokeWidth = 1f
        )
        val b = blockContentBounds(listOf(ref), listOf(inner))
        // 内层 [0,0,10,20] 形心 (5,10)；×2 转 90° → x∈±20、y∈±10；加锚点 (100,50)
        assertBounds("嵌套旋转块", floatArrayOf(80f, 40f, 120f, 60f), b)
    }

    @Test
    fun 嵌套块_镜像翻转也按渲染映射计入_缺失定义退回占位方块() {
        val inner = BlockDef(
            id = "inner", name = "inner",
            // 两个偏置矩形让形心 (17.5,5) 偏离包围盒中心 (25,5)，flipX 才可从 bounds 看出来
            primitives = listOf(rect(0f, 0f, 10f, 10f), rect(10f, 0f, 50f, 10f)),
            snapPoints = emptyList()
        )
        val flipped = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "inner", x = 0f, y = 0f, scale = 1f,
            color = black, strokeWidth = 1f, flipX = true
        )
        // 内层 bounds [0,0,50,10] 形心 (17.5,5)；flipX: x' = -(x-17.5) → [-32.5,17.5]，y 仍 [-5,5]
        assertBounds("翻转嵌套块", floatArrayOf(-32.5f, -5f, 17.5f, 5f), blockContentBounds(listOf(flipped), listOf(inner)))

        val missing = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "gone", x = 30f, y = 40f, scale = 2f,
            color = black, strokeWidth = 1f, lineScaleFactor = 1f
        )
        // 占位方块：半边长 30×scale×lineScaleFactor，箭线再伸 15×lineScaleFactor
        assertBounds("缺失块占位", floatArrayOf(-45f, -35f, 105f, 115f), blockContentBounds(listOf(missing), emptyList()))

        val thick = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "gone", x = 10f, y = 20f, scale = 1f,
            color = black, strokeWidth = 1f, lineScaleFactor = 2f
        )
        // h = (30×1 + 15)×2 = 90 → 锚点 (10,20) 四周 ±90
        assertBounds("占位带线宽倍率", floatArrayOf(-80f, -70f, 100f, 110f), blockContentBounds(listOf(thick), emptyList()))
    }

    @Test
    fun 预览适配_包围盒中心落画布中心且四周留4px边() {
        val centroid = Point2D(220f, 210f) // 形心与包围盒中心 (200,225) 故意不同
        val fit = blockPreviewFit(floatArrayOf(100f, 200f, 300f, 250f), centroid, 204f, 104f)
        // 可用宽 204-8=196，200 宽 → s=0.98（高度 96/50 更大）
        assertEquals(0.98f, fit.scale, 1e-4f)
        fun mapX(x: Float) = fit.anchor.x + fit.scale * (x - centroid.x)
        fun mapY(y: Float) = fit.anchor.y + fit.scale * (y - centroid.y)
        // drawBlockContents 矩阵语义：v' = anchor + s * (v - centroid)
        assertEquals("中心 x", 102f, mapX(200f), 1e-3f)
        assertEquals("中心 y", 52f, mapY(225f), 1e-3f)
        assertEquals("左边距", 4f, mapX(100f), 1e-3f)
        assertEquals("右边距", 200f, mapX(300f), 1e-3f)
    }

    @Test
    fun 线宽与lineScaleFactor参与包围盒外扩() {
        // 描边宽 4 × 倍率 2 = 8 → 单边外扩半个线宽 4
        val r = rect(10f, 20f, 30f, 40f, strokeWidth = 4f, lineScaleFactor = 2f)
        assertBounds("线宽外扩", floatArrayOf(6f, 16f, 34f, 44f), blockContentBounds(listOf(r)))
    }

    @Test
    fun 手绘线宽倍率与闪电X标记计入包围盒() {
        // 手绘 computeBounds 固定 pad=strokeWidth=2；实际半线宽 = 2×5/2 = 5 → 补差 3
        val f = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(100f, 0f)),
            color = black, strokeWidth = 2f, lineScaleFactor = 5f
        )
        assertBounds("手绘 lf=5", floatArrayOf(-5f, -5f, 105f, 5f), blockContentBounds(listOf(f)))

        // 直线半线宽 1 + 闪电 X 标记 17×lf=17 → 单边 18
        val lightningLine = DrawingPrimitive.LinePrimitive(
            0f, 0f, 100f, 0f, black, strokeWidth = 2f,
            lineStyle = LineStyle(LineType.LIGHTNING)
        )
        assertBounds("闪电直线", floatArrayOf(-18f, -18f, 118f, 18f), blockContentBounds(listOf(lightningLine)))
    }

    @Test
    fun 带圈数字与区间标注_屏幕字号兜底计入包围盒() {
        val num = DrawingPrimitive.NumberLabelPrimitive(
            value = 7, x = 0f, y = 0f, fontSize = 30f,
            color = black, strokeWidth = 2f, circled = true
        )
        val numBase = blockContentBounds(listOf(num), screenScale = 1f)!!
        val numSmall = blockContentBounds(listOf(num), screenScale = 0.2f)!!
        assertTrue(
            "带圈数字屏幕字号兜底应放大包围盒: ${numSmall[2] - numSmall[0]} vs ${numBase[2] - numBase[0]}",
            numSmall[2] - numSmall[0] > (numBase[2] - numBase[0]) * 1.5f
        )

        val range = DrawingPrimitive.RangeLabelPrimitive(
            startValue = 1, endValue = 2, x = 0f, y = 0f, fontSize = 30f,
            color = black, strokeWidth = 2f
        )
        val rangeBase = blockContentBounds(listOf(range), screenScale = 1f)!!
        val rangeSmall = blockContentBounds(listOf(range), screenScale = 0.1f)!!
        assertTrue(
            "区间标注屏幕字号兜底应放大包围盒: ${rangeSmall[2] - rangeSmall[0]} vs ${rangeBase[2] - rangeBase[0]}",
            rangeSmall[2] - rangeSmall[0] > (rangeBase[2] - rangeBase[0]) * 2.5f
        )
    }

    @Test
    fun 旋转区间标注_两端数字保持水平朝向计入包围盒() {
        // 四位数字保持水平（textWidth=0.8×30×4=96 → 水平半宽 48），整体框旋转仅会低估 x 半宽
        val p = DrawingPrimitive.RangeLabelPrimitive(
            startValue = 1000, endValue = 2000, x = 0f, y = 0f,
            rotation = pi / 2f, fontSize = 30f, arrowSpan = 1f,
            numbersFaceLeft = false, color = black, strokeWidth = 2f
        )
        val b = blockContentBounds(listOf(p), screenScale = 1f)!!
        assertTrue("x 方向应包住水平数字: width=${b[2] - b[0]}", b[2] - b[0] >= 95f)
    }

    @Test
    fun 循环块引用_包围盒递归有界退回占位() {
        val a = BlockDef(
            id = "a", name = "a",
            primitives = listOf(
                DrawingPrimitive.BlockRefPrimitive("b", 0f, 0f, color = black, strokeWidth = 1f)
            ),
            snapPoints = emptyList()
        )
        val b = BlockDef(
            id = "b", name = "b",
            primitives = listOf(
                DrawingPrimitive.BlockRefPrimitive("a", 10f, 0f, color = black, strokeWidth = 1f)
            ),
            snapPoints = emptyList()
        )
        val root = DrawingPrimitive.BlockRefPrimitive("a", 0f, 0f, color = black, strokeWidth = 1f)
        val bounds = blockContentBounds(listOf(root), listOf(a, b))
        assertTrue(
            "A→B→A bounds 应终止并给出占位包围盒",
            bounds != null && bounds[2] > bounds[0] && bounds[3] > bounds[1]
        )
        val self = BlockDef(
            id = "self", name = "self",
            primitives = listOf(
                DrawingPrimitive.BlockRefPrimitive("self", 0f, 0f, color = black, strokeWidth = 1f)
            ),
            snapPoints = emptyList()
        )
        assertTrue("自引用 bounds 应终止", blockContentBounds(self.primitives, listOf(self)) != null)
    }

    @Test
    fun 预览适配_高度受限与零高度() {
        val fit = blockPreviewFit(floatArrayOf(0f, 0f, 10f, 100f), Point2D(5f, 50f), 104f, 204f)
        // 可用 96×196 → sx=9.6, sy=1.96 → s=1.96
        assertEquals(1.96f, fit.scale, 1e-4f)
        assertEquals("中心 x", 52f, fit.anchor.x + fit.scale * (5f - 5f), 1e-3f)
        assertEquals("中心 y", 102f, fit.anchor.y + fit.scale * (50f - 50f), 1e-3f)

        val flat = blockPreviewFit(floatArrayOf(0f, 0f, 100f, 0f), Point2D(50f, 0f), 104f, 104f)
        // bh=0 按 1 处理：sx=0.96, sy=96 → s=0.96
        assertEquals(0.96f, flat.scale, 1e-4f)
    }

    @Test
    fun 多段线_包围盒含弧极值与线宽倍率及闪电外扩() {
        // (0,0)→(100,0)、bulge=+1（上半圆，圆心 (50,0)、r=50）：
        // 仅顶点 AABB 为 [0,0,100,0]，含弧极值后 y 最小到 -50。
        val base = DrawingPrimitive.PolylinePrimitive(
            vertices = listOf(Point2D(0f, 0f), Point2D(100f, 0f)),
            bulges = listOf(1f, 0f),
            isClosed = false,
            color = black, strokeWidth = 0f, lineScaleFactor = 1f
        )
        assertBounds("多段线弧极值", floatArrayOf(0f, -50f, 100f, 0f), blockContentBounds(listOf(base)))

        // 线宽 4 × 倍率 4：computeBounds pad=4（[-4,-54,104,4]）；渲染半线宽 = 4×4/2 = 8 → 补差 4
        val thick = base.copy(strokeWidth = 4f, lineScaleFactor = 4f)
        assertBounds("多段线线宽倍率", floatArrayOf(-8f, -58f, 108f, 8f), blockContentBounds(listOf(thick)))

        // 闪电线型：半线宽 4×2/2 = 4 与 pad=4 抵消，再加 X 标记外扩 17×lf=34
        val lightning = base.copy(
            strokeWidth = 4f, lineScaleFactor = 2f,
            lineStyle = LineStyle(LineType.LIGHTNING)
        )
        assertBounds("多段线闪电外扩", floatArrayOf(-38f, -88f, 138f, 38f), blockContentBounds(listOf(lightning)))
    }
}
