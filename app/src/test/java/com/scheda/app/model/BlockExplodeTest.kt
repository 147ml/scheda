package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 块炸开（BlockExplode）纯逻辑单测：基本块、缩放/旋转/镜像、多块顺序、嵌套一层、
 * 线宽/虚线换算、定义缺失/空块与选区前提。
 */
class BlockExplodeTest {

    private val pi = PI.toFloat()
    private val black = Color.Black
    private val red = Color(0xFFFF0000)
    private val green = Color(0xFF00FF00)
    private val blue = Color(0xFF0000FF)
    private val dashed = LineStyle(LineType.DASHED, 12f, 8f)

    private fun line(
        x1: Float, y1: Float, x2: Float, y2: Float,
        sw: Float = 5f, lf: Float = 1f, layer: Int = 1,
        color: Color = black, style: LineStyle = LineStyle()
    ) = DrawingPrimitive.LinePrimitive(x1, y1, x2, y2, color, sw, layer, style, lf)

    private fun rect(
        cx: Float, cy: Float, hw: Float, hh: Float,
        rotation: Float = 0f, sw: Float = 5f, lf: Float = 1f, layer: Int = 1,
        color: Color = black, style: LineStyle = LineStyle()
    ) = DrawingPrimitive.RectanglePrimitive(
        corners = listOf(
            Point2D(cx - hw, cy - hh), Point2D(cx + hw, cy - hh),
            Point2D(cx + hw, cy + hh), Point2D(cx - hw, cy + hh)
        ),
        rotation = rotation, color = color, strokeWidth = sw,
        layerId = layer, lineStyle = style, lineScaleFactor = lf
    )

    private fun circle(
        cx: Float, cy: Float, rx: Float, ry: Float,
        rotation: Float = 0f, sw: Float = 5f, lf: Float = 1f, layer: Int = 1,
        color: Color = black, style: LineStyle = LineStyle()
    ) = DrawingPrimitive.CirclePrimitive(
        centerX = cx, centerY = cy,
        endX = cx + rx, endY = cy + ry,
        rotation = rotation, rx = rx, ry = ry, color = color, strokeWidth = sw,
        layerId = layer, lineStyle = style, lineScaleFactor = lf
    )

    private fun freehand(
        points: List<Point2D>, sw: Float = 5f, lf: Float = 1f, layer: Int = 1,
        color: Color = black, style: LineStyle = LineStyle(),
        isClosed: Boolean = true, sharp: Set<Int> = emptySet()
    ) = DrawingPrimitive.FreehandPath(
        points, isClosed, color, sw, layer, style, lf, sharp
    )

    private fun text(
        s: String = "AB", x: Float = 10f, y: Float = 20f, rotation: Float = 0.25f,
        fontSize: Float = 30f, layer: Int = 1, color: Color = black
    ) = DrawingPrimitive.TextPrimitive(
        s, x, y, rotation, fontSize, color, 2f, layer, horizontalOnly = true, lineScaleFactor = 1.7f
    )

    private fun number(
        v: Int = 7, x: Float = 15f, y: Float = 25f, rotation: Float = -0.35f,
        fontSize: Float = 24f, circled: Boolean = true, layer: Int = 1, color: Color = black,
        sw: Float = 3f, lf: Float = 1.3f
    ) = DrawingPrimitive.NumberLabelPrimitive(
        v, x, y, rotation, fontSize, color, sw, layer,
        horizontalOnly = false, circled = circled, lineScaleFactor = lf
    )

    private fun range(
        x: Float = 40f, y: Float = -15f, rotation: Float = 0.5f,
        fontSize: Float = 28f, arrowSpan: Float = 1.2f,
        reversed: Boolean = true, faceLeft: Boolean = true,
        layer: Int = 1, color: Color = black, sw: Float = 2f, lf: Float = 0.8f
    ) = DrawingPrimitive.RangeLabelPrimitive(
        startValue = 1, endValue = 9, x = x, y = y, rotation = rotation,
        fontSize = fontSize, arrowSpan = arrowSpan, reversed = reversed,
        numbersFaceLeft = faceLeft, color = color, strokeWidth = sw,
        layerId = layer, horizontalOnly = false, lineScaleFactor = lf
    )

    private fun fill(
        x0: Float = 0f, y0: Float = 0f, x1: Float = 30f, y1: Float = 20f,
        color: Color = Color(0x8800AA00), layer: Int = 3
    ) = DrawingPrimitive.FillRegionPrimitive(
        contours = listOf(
            listOf(Point2D(x0, y0), Point2D(x1, y0), Point2D(x1, y1), Point2D(x0, y1)),
            listOf(Point2D(x0 + 5, y0 + 5), Point2D(x0 + 8, y0 + 5), Point2D(x0 + 8, y0 + 8))
        ),
        color = color, strokeWidth = 0f, layerId = layer,
        lineStyle = LineStyle(), lineScaleFactor = 1.5f
    )

    private fun arc(
        cx: Float, cy: Float, rx: Float, ry: Float,
        rotation: Float = 0f, start: Float = 0f, sweep: Float = 1f,
        sw: Float = 5f, lf: Float = 1f, layer: Int = 1,
        color: Color = black, style: LineStyle = LineStyle()
    ) = DrawingPrimitive.ArcPrimitive(
        centerX = cx, centerY = cy, rx = rx, ry = ry, rotation = rotation,
        startAngle = start, sweepAngle = sweep, color = color, strokeWidth = sw,
        layerId = layer, lineStyle = style, lineScaleFactor = lf
    )

    private fun polyline(
        vertices: List<Point2D>, bulges: List<Float> = emptyList(),
        isClosed: Boolean = false, sw: Float = 5f, lf: Float = 1f, layer: Int = 1,
        color: Color = black, style: LineStyle = LineStyle()
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = vertices, bulges = bulges, isClosed = isClosed,
        color = color, strokeWidth = sw, layerId = layer,
        lineStyle = style, lineScaleFactor = lf
    )

    private fun def(id: String, prims: List<DrawingPrimitive>) =
        BlockDef(id = id, name = id, primitives = prims, snapPoints = emptyList())

    private fun ref(
        blockDefId: String, x: Float, y: Float,
        scale: Float = 1f, rotation: Float = 0f,
        flipX: Boolean = false, flipY: Boolean = false,
        layerId: Int = 42, strokeWidth: Float = 5f, lineScaleFactor: Float = 1f
    ) = DrawingPrimitive.BlockRefPrimitive(
        blockDefId = blockDefId, x = x, y = y, scale = scale, rotation = rotation,
        color = green, strokeWidth = strokeWidth, layerId = layerId,
        lineStyle = dashed, lineScaleFactor = lineScaleFactor,
        snapPointIndex = 3, flipX = flipX, flipY = flipY
    )

    private fun centroidOf(prims: List<DrawingPrimitive>) =
        blockContentCentroid(prims) ?: Point2D(0f, 0f)

    /** 矩形按渲染口径（轴对齐 corners + rotation 绕中心）展开的 4 个世界角点 */
    private fun renderedRectCorners(
        cx: Float, cy: Float, hw: Float, hh: Float, rotation: Float
    ): List<Point2D> {
        val c = cos(rotation); val s = sin(rotation)
        return listOf(
            Point2D(cx + (-hw) * c - (-hh) * s, cy + (-hw) * s + (-hh) * c),
            Point2D(cx + hw * c - (-hh) * s, cy + hw * s + (-hh) * c),
            Point2D(cx + hw * c - hh * s, cy + hw * s + hh * c),
            Point2D(cx - hw * c - hh * s, cy - hw * s + hh * c)
        )
    }

    private fun rectCenterAndHalf(p: DrawingPrimitive.RectanglePrimitive): FloatArray {
        val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
        val cx = (xs.min() + xs.max()) / 2f
        val cy = (ys.min() + ys.max()) / 2f
        return floatArrayOf(cx, cy, (xs.max() - xs.min()) / 2f, (ys.max() - ys.min()) / 2f)
    }

    private fun assertPointSetsEqual(msg: String, expected: List<Point2D>, actual: List<Point2D>, eps: Float = 0.05f) {
        assertEquals("$msg size", expected.size, actual.size)
        for (e in expected) {
            val best = actual.minOf { hypot(e.x - it.x, e.y - it.y) }
            assertTrue("$msg 期望点 (${e.x},${e.y}) 未匹配到实际角点，最近距离=$best", best <= eps)
        }
    }

    private fun assertOnEllipse(
        p: Point2D, cx: Float, cy: Float, rx: Float, ry: Float, rotation: Float, eps: Float = 0.02f
    ) {
        val c = cos(-rotation); val s = sin(-rotation)
        val dx = p.x - cx; val dy = p.y - cy
        val lx = dx * c - dy * s; val ly = dx * s + dy * c
        val v = (lx * lx) / (rx * rx) + (ly * ly) / (ry * ry)
        assertEquals("点 (${p.x},${p.y}) 应落在炸开后的椭圆上", 1f, v, eps)
    }

    // ── 1. 基本块：恒等变换应逐字段保真、顺序不变、layerId 归块引用 ──

    @Test
    fun `基本块炸开保持几何样式顺序且归块引用图层`() {
        val prims = listOf(
            line(0f, 0f, 10f, 0f, sw = 5f, layer = 7, color = red, style = dashed),
            freehand(
                listOf(Point2D(0f, 10f), Point2D(20f, 10f), Point2D(20f, 30f), Point2D(5f, 25f)),
                sw = 3f, lf = 2f, layer = 8, color = blue, style = dashed, sharp = setOf(1, 2)
            ),
            rect(15f, 30f, 12f, 6f, rotation = 0.3f, sw = 4f, lf = 0.7f, layer = 9, color = green, style = dashed),
            circle(100f, 100f, 10f, 5f, rotation = 0.4f, sw = 2f, lf = 1.2f, layer = 10, color = red, style = dashed),
            text("AB", 10f, 20f, rotation = 0.2f, fontSize = 30f, layer = 3, color = black),
            number(7, 15f, 25f, rotation = 0.1f, fontSize = 20f, circled = true, layer = 4, color = green, sw = 3f, lf = 1.3f),
            range(40f, -15f, rotation = 0.5f, fontSize = 24f, arrowSpan = 1.2f, reversed = true, faceLeft = true, layer = 5, color = blue),
            fill()
        )
        val c = centroidOf(prims)
        val r = ref("b1", c.x, c.y, lineScaleFactor = 1f, strokeWidth = blockStrokeReference(prims), layerId = 42)
        val out = explodeBlockRef(r, def("b1", prims))
        assertNotNull(out)
        out!!

        assertEquals(prims.size, out.size)
        // 顺序保持
        assertEquals(
            listOf(
                DrawingPrimitive.LinePrimitive::class,
                DrawingPrimitive.FreehandPath::class,
                DrawingPrimitive.RectanglePrimitive::class,
                DrawingPrimitive.CirclePrimitive::class,
                DrawingPrimitive.TextPrimitive::class,
                DrawingPrimitive.NumberLabelPrimitive::class,
                DrawingPrimitive.RangeLabelPrimitive::class,
                DrawingPrimitive.FillRegionPrimitive::class
            ),
            out.map { it::class }
        )
        // 恒等变换 + 引用线宽=基准线宽 + 领域比例 1：除图层外字段原样
        for (i in prims.indices) {
            val orig = prims[i]
            val got = out[i]
            assertEquals("layerId[$i]", 42, got.layerId)
            assertPrimitiveEqualTo(orig, got)
        }
        // 颜色与线型保持
        assertEquals(red, out[0].color)
        assertEquals(dashed, out[0].lineStyle)
        assertEquals(blue, out[6].color)
    }

    /** 恒等映射保真断言（坐标按浮点误差容差比较，样式字段精确比较） */
    private fun assertPrimitiveEqualTo(orig: DrawingPrimitive, got: DrawingPrimitive, eps: Float = 1e-3f) {
        assertEquals(orig.color, got.color)
        assertEquals(orig.strokeWidth, got.strokeWidth, eps)
        assertEquals(orig.lineScaleFactor, got.lineScaleFactor, eps)
        assertEquals(orig.lineStyle, got.lineStyle)
        when (orig) {
            is DrawingPrimitive.LinePrimitive -> {
                val g = got as DrawingPrimitive.LinePrimitive
                assertEquals(orig.startX, g.startX, eps); assertEquals(orig.startY, g.startY, eps)
                assertEquals(orig.endX, g.endX, eps); assertEquals(orig.endY, g.endY, eps)
            }
            is DrawingPrimitive.FreehandPath -> {
                val g = got as DrawingPrimitive.FreehandPath
                assertEquals(orig.points.size, g.points.size)
                for (k in orig.points.indices) {
                    assertEquals(orig.points[k].x, g.points[k].x, eps)
                    assertEquals(orig.points[k].y, g.points[k].y, eps)
                }
                assertEquals(orig.isClosed, g.isClosed)
                assertEquals(orig.sharpCorners, g.sharpCorners)
            }
            is DrawingPrimitive.RectanglePrimitive -> {
                val g = got as DrawingPrimitive.RectanglePrimitive
                assertEquals(orig.rotation, g.rotation, eps)
                val o = rectCenterAndHalf(orig); val n = rectCenterAndHalf(g)
                assertEquals(o[0], n[0], eps); assertEquals(o[1], n[1], eps)
                assertEquals(o[2], n[2], eps); assertEquals(o[3], n[3], eps)
            }
            is DrawingPrimitive.CirclePrimitive -> {
                val g = got as DrawingPrimitive.CirclePrimitive
                assertEquals(orig.centerX, g.centerX, eps); assertEquals(orig.centerY, g.centerY, eps)
                assertEquals(orig.radiusX, g.radiusX, eps); assertEquals(orig.radiusY, g.radiusY, eps)
                assertEquals(orig.rotation, g.rotation, eps)
            }
            is DrawingPrimitive.TextPrimitive -> {
                val g = got as DrawingPrimitive.TextPrimitive
                assertEquals(orig.text, g.text)
                assertEquals(orig.x, g.x, eps); assertEquals(orig.y, g.y, eps)
                assertEquals(orig.rotation, g.rotation, eps); assertEquals(orig.fontSize, g.fontSize, eps)
                assertEquals(orig.horizontalOnly, g.horizontalOnly)
            }
            is DrawingPrimitive.NumberLabelPrimitive -> {
                val g = got as DrawingPrimitive.NumberLabelPrimitive
                assertEquals(orig.value, g.value)
                assertEquals(orig.x, g.x, eps); assertEquals(orig.y, g.y, eps)
                assertEquals(orig.rotation, g.rotation, eps); assertEquals(orig.fontSize, g.fontSize, eps)
                assertEquals(orig.circled, g.circled); assertEquals(orig.horizontalOnly, g.horizontalOnly)
            }
            is DrawingPrimitive.RangeLabelPrimitive -> {
                val g = got as DrawingPrimitive.RangeLabelPrimitive
                assertEquals(orig.startValue, g.startValue); assertEquals(orig.endValue, g.endValue)
                assertEquals(orig.x, g.x, eps); assertEquals(orig.y, g.y, eps)
                assertEquals(orig.rotation, g.rotation, eps); assertEquals(orig.fontSize, g.fontSize, eps)
                assertEquals(orig.arrowSpan, g.arrowSpan, eps); assertEquals(orig.reversed, g.reversed)
                assertEquals(orig.numbersFaceLeft, g.numbersFaceLeft); assertEquals(orig.horizontalOnly, g.horizontalOnly)
            }
            is DrawingPrimitive.FillRegionPrimitive -> {
                val g = got as DrawingPrimitive.FillRegionPrimitive
                assertEquals(orig.contours.size, g.contours.size)
                for (r in orig.contours.indices) {
                    assertEquals(orig.contours[r].size, g.contours[r].size)
                    for (k in orig.contours[r].indices) {
                        assertEquals(orig.contours[r][k].x, g.contours[r][k].x, eps)
                        assertEquals(orig.contours[r][k].y, g.contours[r][k].y, eps)
                    }
                }
            }
            is DrawingPrimitive.ArcPrimitive -> {
                val g = got as DrawingPrimitive.ArcPrimitive
                assertEquals(orig.centerX, g.centerX, eps); assertEquals(orig.centerY, g.centerY, eps)
                assertEquals(orig.rx, g.rx, eps); assertEquals(orig.ry, g.ry, eps)
                assertEquals(orig.rotation, g.rotation, eps)
                assertEquals(orig.startAngle, g.startAngle, eps)
                assertEquals(orig.sweepAngle, g.sweepAngle, eps)
            }
            is DrawingPrimitive.PolylinePrimitive -> {
                val g = got as DrawingPrimitive.PolylinePrimitive
                assertEquals(orig.vertices.size, g.vertices.size)
                for (k in orig.vertices.indices) {
                    assertEquals(orig.vertices[k].x, g.vertices[k].x, eps)
                    assertEquals(orig.vertices[k].y, g.vertices[k].y, eps)
                }
                assertEquals(orig.bulges, g.bulges)
                assertEquals(orig.isClosed, g.isClosed)
            }
            is DrawingPrimitive.BlockRefPrimitive -> throw AssertionError("基本块用例不含块引用")
        }
    }

    // ── 2. 缩放 + 线宽/虚线换算 ──

    @Test
    fun `缩放映射与线宽虚线口径`() {
        val prims = listOf(
            line(0f, 0f, 10f, 20f, sw = 4f, lf = 1.5f, layer = 7, color = red, style = dashed),
            rect(15f, 30f, 12f, 6f, rotation = 0.3f, sw = 8f, lf = 0.7f, layer = 9, color = green, style = dashed),
            circle(100f, 100f, 10f, 5f, rotation = 0.4f, sw = 2f, lf = 1.2f, layer = 10, color = blue),
            text("AB", 10f, 20f, rotation = 0.2f, fontSize = 30f, layer = 3),
            number(7, 15f, 25f, rotation = 0.1f, fontSize = 20f, circled = true, layer = 4, sw = 3f, lf = 1.3f),
            range(40f, -15f, rotation = 0.5f, fontSize = 24f, arrowSpan = 1.2f, layer = 5, sw = 2f, lf = 0.8f),
            fill()
        )
        val c = centroidOf(prims)
        val scale = 2f
        val refLf = 2.5f
        val refSw = 6f
        val r = ref("b2", 200f, 300f, scale = scale, rotation = 0f, layerId = 42, strokeWidth = refSw, lineScaleFactor = refLf)
        val lwScale = blockLineWidthScale(prims, refSw) // 6 / 8 = 0.75
        assertEquals(0.75f, lwScale, 1e-4f)

        val out = explodeBlockRef(r, def("b2", prims))!!
        fun map(x: Float, y: Float) = blockMapPoint(x, y, r, c)

        // 几何映射
        val ol = out[0] as DrawingPrimitive.LinePrimitive
        val p1 = map(0f, 0f); val p2 = map(10f, 20f)
        assertEquals(p1.x, ol.startX, 1e-2f); assertEquals(p1.y, ol.startY, 1e-2f)
        assertEquals(p2.x, ol.endX, 1e-2f); assertEquals(p2.y, ol.endY, 1e-2f)

        val orc = out[1] as DrawingPrimitive.RectanglePrimitive
        val ob = rectCenterAndHalf(orc)
        val rcCenter = map(15f, 30f)
        assertEquals(rcCenter.x, ob[0], 1e-2f); assertEquals(rcCenter.y, ob[1], 1e-2f)
        assertEquals(12f * scale, ob[2], 1e-2f); assertEquals(6f * scale, ob[3], 1e-2f)
        assertEquals(0.3f, orc.rotation, 1e-5f)

        val oc = out[2] as DrawingPrimitive.CirclePrimitive
        val cc = map(100f, 100f)
        assertEquals(cc.x, oc.centerX, 1e-2f); assertEquals(cc.y, oc.centerY, 1e-2f)
        assertEquals(20f, oc.radiusX, 1e-2f); assertEquals(10f, oc.radiusY, 1e-2f)

        val ot = out[3] as DrawingPrimitive.TextPrimitive
        assertEquals(30f * scale, ot.fontSize, 1e-3f)
        val on = out[4] as DrawingPrimitive.NumberLabelPrimitive
        assertEquals(20f * scale, on.fontSize, 1e-3f)
        val org = out[5] as DrawingPrimitive.RangeLabelPrimitive
        assertEquals(24f * scale, org.fontSize, 1e-3f)
        assertEquals(1.2f * scale, org.arrowSpan, 1e-3f)

        // 路径类：视觉线宽乘积不变、虚线世界倍数按 |scale| 放大
        val origLine = prims[0] as DrawingPrimitive.LinePrimitive
        assertEquals(origLine.strokeWidth * lwScale / scale, ol.strokeWidth, 1e-4f)
        assertEquals(origLine.lineScaleFactor * refLf * scale, ol.lineScaleFactor, 1e-4f)
        assertEquals(
            origLine.strokeWidth * refLf * origLine.lineScaleFactor * lwScale,
            ol.strokeWidth * ol.lineScaleFactor, 1e-4f
        )
        // 矩形/圆/数字同口径
        val origRect = prims[1] as DrawingPrimitive.RectanglePrimitive
        assertEquals(origRect.strokeWidth * lwScale / scale, orc.strokeWidth, 1e-4f)
        assertEquals(origRect.lineScaleFactor * refLf * scale, orc.lineScaleFactor, 1e-4f)
        val origCircle = prims[2] as DrawingPrimitive.CirclePrimitive
        assertEquals(origCircle.strokeWidth * lwScale / scale, oc.strokeWidth, 1e-4f)
        assertEquals(origCircle.lineScaleFactor * refLf * scale, oc.lineScaleFactor, 1e-4f)
        val origNum = prims[4] as DrawingPrimitive.NumberLabelPrimitive
        assertEquals(origNum.strokeWidth * lwScale / scale, on.strokeWidth, 1e-4f)
        assertEquals(origNum.lineScaleFactor * refLf * scale, on.lineScaleFactor, 1e-4f)
        assertEquals(
            origNum.strokeWidth * refLf * origNum.lineScaleFactor * lwScale,
            on.strokeWidth * on.lineScaleFactor, 1e-4f
        )
        // 区间数字：箭线宽度不读 strokeWidth，lineScaleFactor 不乘 |scale|
        val origRange = prims[5] as DrawingPrimitive.RangeLabelPrimitive
        assertEquals(origRange.strokeWidth * lwScale / scale, org.strokeWidth, 1e-4f)
        assertEquals(origRange.lineScaleFactor * refLf * lwScale, org.lineScaleFactor, 1e-4f)
        // 填充：无描边，轮廓按映射，字段按通用口径
        val origFill = prims[6] as DrawingPrimitive.FillRegionPrimitive
        val ofill = out[6] as DrawingPrimitive.FillRegionPrimitive
        val expectedFill = origFill.contours.map { ring -> ring.map { map(it.x, it.y) } }
        assertEquals(expectedFill, ofill.contours)
        assertEquals(origFill.strokeWidth * lwScale / scale, ofill.strokeWidth, 1e-4f)
        assertEquals(origFill.lineScaleFactor * refLf * scale, ofill.lineScaleFactor, 1e-4f)
        // 全部归块引用图层
        assertTrue(out.all { it.layerId == 42 })
    }

    // ── 3. 旋转 + 任意缩放：线、矩形、椭圆、文字/数字/区间朝向 ──

    private fun makeRotationPrims() = listOf(
        line(3f, 7f, 20f, 30f, sw = 5f, layer = 2, color = red),
        rect(15f, 30f, 12f, 6f, rotation = 0.35f, sw = 4f, lf = 0.7f, layer = 3, style = dashed),
        circle(100f, 100f, 10f, 5f, rotation = 0.4f, sw = 2f, layer = 4, color = blue),
        text("AB", 10f, 20f, rotation = 0.2f, fontSize = 30f, layer = 3),
        number(7, 15f, 25f, rotation = 0.1f, fontSize = 20f, circled = true, layer = 4, sw = 3f, lf = 1.3f),
        range(40f, -15f, rotation = 0.5f, fontSize = 24f, arrowSpan = 1.2f, reversed = true, faceLeft = false, layer = 5, sw = 2f, lf = 0.8f)
    )

    @Test
    fun `旋转缩放映射_线矩形椭圆与文字朝向`() {
        val prims = makeRotationPrims()
        val c = centroidOf(prims)
        val rotation = 37f * pi / 180f
        val scale = 1.5f
        val r = ref("b3", 320f, -40f, scale = scale, rotation = rotation, layerId = 42, strokeWidth = 6f, lineScaleFactor = 1.8f)
        val out = explodeBlockRef(r, def("b3", prims))!!
        fun map(x: Float, y: Float) = blockMapPoint(x, y, r, c)

        // 线端点
        val ol = out[0] as DrawingPrimitive.LinePrimitive
        val lp1 = map(3f, 7f); val lp2 = map(20f, 30f)
        assertEquals(lp1.x, ol.startX, 1e-2f); assertEquals(lp1.y, ol.startY, 1e-2f)
        assertEquals(lp2.x, ol.endX, 1e-2f); assertEquals(lp2.y, ol.endY, 1e-2f)

        // 矩形：原渲染角点 → 块映射 == 炸后渲染角点
        val orc = out[1] as DrawingPrimitive.RectanglePrimitive
        val origRect = prims[1] as DrawingPrimitive.RectanglePrimitive
        val ob0 = rectCenterAndHalf(origRect)
        val origCorners = renderedRectCorners(ob0[0], ob0[1], ob0[2], ob0[3], origRect.rotation)
            .map { map(it.x, it.y) }
        val nb = rectCenterAndHalf(orc)
        val newCorners = renderedRectCorners(nb[0], nb[1], nb[2], nb[3], orc.rotation)
        assertPointSetsEqual("旋转缩放矩形", origCorners, newCorners)

        // 椭圆：原采样点映射后应落在炸后椭圆上
        val oc = out[2] as DrawingPrimitive.CirclePrimitive
        val origCircle = prims[2] as DrawingPrimitive.CirclePrimitive
        for (k in 0 until 12) {
            val t = k * 2f * pi / 12f
            val lx = origCircle.radiusX * cos(t); val ly = origCircle.radiusY * sin(t)
            val cr = cos(origCircle.rotation); val sr = sin(origCircle.rotation)
            val world = Point2D(
                origCircle.centerX + lx * cr - ly * sr,
                origCircle.centerY + lx * sr + ly * cr
            )
            assertOnEllipse(map(world.x, world.y), oc.centerX, oc.centerY, oc.radiusX, oc.radiusY, oc.rotation)
        }
        assertEquals(15f, oc.radiusX, 1e-2f)
        assertEquals(7.5f, oc.radiusY, 1e-2f)

        // 文字/数字：位置、字号、旋转 = 块旋转 + 自身旋转
        val ot = out[3] as DrawingPrimitive.TextPrimitive
        val tp = map(10f, 20f)
        assertEquals(tp.x, ot.x, 1e-2f); assertEquals(tp.y, ot.y, 1e-2f)
        assertEquals(30f * scale, ot.fontSize, 1e-3f)
        assertEquals(rotation + 0.2f, ot.rotation, 1e-4f)
        val on = out[4] as DrawingPrimitive.NumberLabelPrimitive
        val np = map(15f, 25f)
        assertEquals(np.x, on.x, 1e-2f); assertEquals(np.y, on.y, 1e-2f)
        assertEquals(20f * scale, on.fontSize, 1e-3f)
        assertEquals(rotation + 0.1f, on.rotation, 1e-4f)

        // 区间数字：旋转跟随、两端文字位置沿箭线方向映射
        val org = out[5] as DrawingPrimitive.RangeLabelPrimitive
        val origRange = prims[5] as DrawingPrimitive.RangeLabelPrimitive
        val rp = map(40f, -15f)
        assertEquals(rp.x, org.x, 1e-2f); assertEquals(rp.y, org.y, 1e-2f)
        assertEquals(rotation + 0.5f, org.rotation, 1e-4f)
        assertEquals(24f * scale, org.fontSize, 1e-3f)
        assertEquals(1.2f * scale, org.arrowSpan, 1e-3f)
        // 箭头尖端（含 reversed）映射一致
        val half = RangeLabelLayout.arrowHalfLength(origRange.arrowSpan)
        val dir = Point2D(cos(origRange.rotation), sin(origRange.rotation))
        val sign = if (origRange.reversed) -1f else 1f
        val origTipLocal = Point2D(
            origRange.x + sign * half * dir.x,
            origRange.y + sign * half * dir.y
        )
        val expectedTip = map(origTipLocal.x, origTipLocal.y)
        val newHalf = RangeLabelLayout.arrowHalfLength(org.arrowSpan)
        val sign2 = if (org.reversed) -1f else 1f
        val actualTip = Point2D(
            org.x + sign2 * newHalf * cos(org.rotation),
            org.y + sign2 * newHalf * sin(org.rotation)
        )
        assertEquals(expectedTip.x, actualTip.x, 1e-2f)
        assertEquals(expectedTip.y, actualTip.y, 1e-2f)
    }

    // ── 4. 镜像 flipX/flipY：线面填充跟随唯一映射，文字保留基准线方向 ──

    @Test
    fun `镜像映射_线矩形椭圆填充与文字基准方向`() {
        val prims = makeRotationPrims() + listOf(
            freehand(listOf(Point2D(1f, 2f), Point2D(15f, 4f), Point2D(9f, 18f)), sw = 3f, lf = 1.2f),
            fill(0f, 0f, 30f, 20f)
        )
        val c = centroidOf(prims)
        val rotation = 25f * pi / 180f
        val scale = 1.3f
        val flips = listOf(false to false, true to false, false to true, true to true)
        for ((fx, fy) in flips) {
            val r = ref("b4", 120f, 80f, scale = scale, rotation = rotation, flipX = fx, flipY = fy, layerId = 42, strokeWidth = 6f, lineScaleFactor = 1.4f)
            val out = explodeBlockRef(r, def("b4", prims))!!
            fun map(x: Float, y: Float) = blockMapPoint(x, y, r, c)

            val ol = out[0] as DrawingPrimitive.LinePrimitive
            val lp1 = map(3f, 7f); val lp2 = map(20f, 30f)
            assertEquals("fx=$fx fy=$fy", lp1.x, ol.startX, 1e-2f); assertEquals(lp1.y, ol.startY, 1e-2f)
            assertEquals(lp2.x, ol.endX, 1e-2f); assertEquals(lp2.y, ol.endY, 1e-2f)

            val orc = out[1] as DrawingPrimitive.RectanglePrimitive
            val origRect = prims[1] as DrawingPrimitive.RectanglePrimitive
            val ob0 = rectCenterAndHalf(origRect)
            val expectedCorners = renderedRectCorners(ob0[0], ob0[1], ob0[2], ob0[3], origRect.rotation)
                .map { map(it.x, it.y) }
            val nb = rectCenterAndHalf(orc)
            val actualCorners = renderedRectCorners(nb[0], nb[1], nb[2], nb[3], orc.rotation)
            assertPointSetsEqual("镜像矩形 fx=$fx fy=$fy", expectedCorners, actualCorners)

            val oc = out[2] as DrawingPrimitive.CirclePrimitive
            val origCircle = prims[2] as DrawingPrimitive.CirclePrimitive
            for (k in 0 until 12) {
                val t = k * 2f * pi / 12f
                val lx = origCircle.radiusX * cos(t); val ly = origCircle.radiusY * sin(t)
                val cr = cos(origCircle.rotation); val sr = sin(origCircle.rotation)
                val world = Point2D(
                    origCircle.centerX + lx * cr - ly * sr,
                    origCircle.centerY + lx * sr + ly * cr
                )
                assertOnEllipse(map(world.x, world.y), oc.centerX, oc.centerY, oc.radiusX, oc.radiusY, oc.rotation)
            }

            val ofree = out[6] as DrawingPrimitive.FreehandPath
            val origFree = prims[6] as DrawingPrimitive.FreehandPath
            assertEquals(origFree.points.map { map(it.x, it.y) }, ofree.points)
            val ofill = out[7] as DrawingPrimitive.FillRegionPrimitive
            val origFill = prims[7] as DrawingPrimitive.FillRegionPrimitive
            assertEquals(origFill.contours.map { ring -> ring.map { map(it.x, it.y) } }, ofill.contours)

            // 文字/数字：位置映射 + 基准线方向等于块变换后的原基线方向
            val ot = out[3] as DrawingPrimitive.TextPrimitive
            val tp = map(10f, 20f)
            assertEquals(tp.x, ot.x, 1e-2f); assertEquals(tp.y, ot.y, 1e-2f)
            val origText = prims[3] as DrawingPrimitive.TextPrimitive
            val baseDx = cos(origText.rotation); val baseDy = sin(origText.rotation)
            val q0 = map(origText.x, origText.y)
            val q1 = map(origText.x + baseDx, origText.y + baseDy)
            val len = hypot(q1.x - q0.x, q1.y - q0.y)
            val expectedDir = Point2D((q1.x - q0.x) / len, (q1.y - q0.y) / len)
            assertEquals("fx=$fx fy=$fy 文字基准线x", expectedDir.x, cos(ot.rotation), 1e-3f)
            assertEquals("fx=$fx fy=$fy 文字基准线y", expectedDir.y, sin(ot.rotation), 1e-3f)
            assertEquals(30f * scale, ot.fontSize, 1e-3f)

            val org = out[5] as DrawingPrimitive.RangeLabelPrimitive
            val origRange = prims[5] as DrawingPrimitive.RangeLabelPrimitive
            val rp = map(40f, -15f)
            assertEquals(rp.x, org.x, 1e-2f); assertEquals(rp.y, org.y, 1e-2f)
            // 箭线尖端（含镜像/reversed）
            val half = RangeLabelLayout.arrowHalfLength(origRange.arrowSpan)
            val dir = Point2D(cos(origRange.rotation), sin(origRange.rotation))
            val sign = if (origRange.reversed) -1f else 1f
            val tipLocal = Point2D(origRange.x + sign * half * dir.x, origRange.y + sign * half * dir.y)
            val expectedTip = map(tipLocal.x, tipLocal.y)
            val newHalf = RangeLabelLayout.arrowHalfLength(org.arrowSpan)
            val sign2 = if (org.reversed) -1f else 1f
            val actualTip = Point2D(org.x + sign2 * newHalf * cos(org.rotation), org.y + sign2 * newHalf * sin(org.rotation))
            assertEquals("fx=$fx fy=$fy 区间尖端x", expectedTip.x, actualTip.x, 1e-2f)
            assertEquals("fx=$fx fy=$fy 区间尖端y", expectedTip.y, actualTip.y, 1e-2f)
        }
    }

    // ── 5. 多块、原地顺序保持与选区前提 ──

    @Test
    fun `多块炸开_原地顺序选区与显隐前提`() {
        val lineA = line(0f, 0f, 1f, 1f, color = red)
        val circleB = circle(50f, 50f, 5f, 5f, color = green)
        val textC = text("C", 100f, 100f, color = blue)
        val lineD = line(10f, 10f, 20f, 20f, color = blue)
        val textD = text("D", 30f, 30f, color = Color.Yellow)
        val rectD = rect(60f, 60f, 5f, 3f, color = Color.Cyan)
        val fillD = fill(0f, 0f, 10f, 10f, color = Color.Magenta)
        val def1 = def("d1", listOf(lineD, textD))
        val def2 = def("d2", listOf(rectD, fillD))
        val r1 = ref("d1", 10f, 10f)
        val r2 = ref("d2", 20f, 20f)
        val prims = listOf(lineA, r1, circleB, r2, textC)

        // 显隐前提
        assertFalse(canExplodeBlockRefs(prims, emptySet()))
        assertFalse(canExplodeBlockRefs(prims, setOf(0, 1))) // 混入直线
        assertFalse(canExplodeBlockRefs(prims, setOf(1, 2))) // 混入圆
        assertFalse(canExplodeBlockRefs(prims, setOf(99)))
        assertTrue(canExplodeBlockRefs(prims, setOf(1)))
        assertTrue(canExplodeBlockRefs(prims, setOf(1, 3)))
        assertNull(explodeSelectedBlockRefs(prims, listOf(def1, def2), setOf(0, 1)))
        assertNull(explodeSelectedBlockRefs(prims, listOf(def1, def2), emptySet()))

        val res = explodeSelectedBlockRefs(prims, listOf(def1, def2), setOf(1, 3))!!
        assertEquals(true, res.changed)
        assertEquals(2, res.explodedCount)
        assertEquals(0, res.skippedCount)
        assertEquals(7, res.primitives.size)
        // 位置/顺序：lineA, [lineD,textD], circleB, [rectD,fillD], textC
        assertSame(lineA, res.primitives[0])
        assertTrue(res.primitives[1] is DrawingPrimitive.LinePrimitive)
        assertEquals(blue, res.primitives[1].color)
        assertTrue(res.primitives[2] is DrawingPrimitive.TextPrimitive)
        assertEquals(Color.Yellow, res.primitives[2].color)
        assertSame(circleB, res.primitives[3])
        assertTrue(res.primitives[4] is DrawingPrimitive.RectanglePrimitive)
        assertEquals(Color.Cyan, res.primitives[4].color)
        assertTrue(res.primitives[5] is DrawingPrimitive.FillRegionPrimitive)
        assertEquals(Color.Magenta, res.primitives[5].color)
        assertSame(textC, res.primitives[6])
        // 结果选区 = 炸出的新图元（原位置上的连续下标）
        assertEquals(setOf(1, 2, 4, 5), res.selectedIndices)
        assertTrue(res.primitives.filterIndexed { i, _ -> i in res.selectedIndices }.all { it.layerId == 42 })
    }

    // ── 6. 嵌套块：炸一层，嵌套仍为块引用且复合变换等价 ──

    @Test
    fun `嵌套块只炸一层_复合变换与线宽等价`() {
        val innerPrims = listOf(
            line(10f, 20f, 30f, 40f, sw = 4f, lf = 1.1f, layer = 5, color = blue, style = dashed),
            rect(10f, 5f, 10f, 5f, rotation = 0.2f, sw = 2f, lf = 0.9f, layer = 5)
        )
        val innerDef = def("inner", innerPrims)
        val cInner = centroidOf(innerPrims)
        val extraLine = line(100f, 0f, 120f, 20f, sw = 6f, lf = 1f, layer = 7, color = red)
        val sample = Point2D(12f, 25f)

        val outerFlips = listOf(false to false, true to false, false to true, true to true)
        val innerFlips = listOf(false to false, true to false, false to true, true to true)
        for ((ofx, ofy) in outerFlips) {
            for ((ifx, ify) in innerFlips) {
                val nestedPrim = DrawingPrimitive.BlockRefPrimitive(
                    blockDefId = "inner", x = 40f, y = -30f,
                    scale = 1.7f, rotation = 0.6f,
                    color = green, strokeWidth = 3f, layerId = 6,
                    lineStyle = dashed, snapPointIndex = 2,
                    lineScaleFactor = 1.4f, flipX = ifx, flipY = ify
                )
                val outerPrims = listOf(nestedPrim, extraLine)
                val outerDef = def("outer", outerPrims)
                val cOuter = centroidOf(outerPrims) // (110, 10)：嵌套块不参与形心
                val outerRef = ref(
                    "outer", 200f, 300f, scale = 1.5f, rotation = 0.4f,
                    flipX = ofx, flipY = ofy, layerId = 77, strokeWidth = 8f, lineScaleFactor = 1.3f
                )
                val outerLw = blockLineWidthScale(outerPrims, outerRef.strokeWidth) // 8 / 6
                val out = explodeBlockRef(outerRef, outerDef)!!
                assertEquals(2, out.size)
                val outNested = out[0] as DrawingPrimitive.BlockRefPrimitive
                val outExtra = out[1] as DrawingPrimitive.LinePrimitive

                // 只炸一层：嵌套仍是块引用（未把 inner 的 line/rect 展开出来）
                assertEquals("inner", outNested.blockDefId)
                assertEquals(77, outNested.layerId)
                assertEquals(6, nestedPrim.layerId) // 原定义对象不被修改

                val absOuter = 1.5f
                assertEquals(
                    "ofx=$ofx ofy=$ofy ifx=$ifx ify=$ify nested sw",
                    nestedPrim.strokeWidth * outerLw, outNested.strokeWidth, 1e-4f
                )
                assertEquals(
                    nestedPrim.lineScaleFactor * outerRef.lineScaleFactor,
                    outNested.lineScaleFactor, 1e-4f
                )
                assertEquals(absOuter * nestedPrim.scale, outNested.scale, 1e-4f)
                assertEquals(ofx != ifx, outNested.flipX)
                assertEquals(ofy != ify, outNested.flipY)
                assertEquals(nestedPrim.snapPointIndex, outNested.snapPointIndex)
                assertEquals(nestedPrim.color, outNested.color)
                assertEquals(dashed, outNested.lineStyle)

                // 复合坐标映射：外层(内层(p)) == 新嵌套引用(p)
                val inOuterLocal = blockMapPoint(sample.x, sample.y, nestedPrim, cInner)
                val expected = blockMapPoint(inOuterLocal.x, inOuterLocal.y, outerRef, cOuter)
                val actual = blockMapPoint(sample.x, sample.y, outNested, cInner)
                assertEquals("ofx=$ofx ofy=$ofy ifx=$ifx ify=$ify nested x", expected.x, actual.x, 0.05f)
                assertEquals("ofx=$ofx ofy=$ofy ifx=$ifx ify=$ify nested y", expected.y, actual.y, 0.05f)

                // 嵌套生效线宽乘积等价（外层引用线宽/缩放/比例链不丢失）
                val innerLw = blockLineWidthScale(innerPrims, nestedPrim.strokeWidth)
                val outInnerLw = blockLineWidthScale(innerPrims, outNested.strokeWidth)
                val innerLine = innerPrims[0] as DrawingPrimitive.LinePrimitive
                val origVisual = innerLine.strokeWidth * outerRef.lineScaleFactor * nestedPrim.lineScaleFactor *
                    outerLw * innerLw * innerLine.lineScaleFactor
                val outVisual = innerLine.strokeWidth * outNested.lineScaleFactor * outInnerLw * innerLine.lineScaleFactor
                assertEquals(
                    "ofx=$ofx ofy=$ofy ifx=$ifx ify=$ify nested visual width",
                    origVisual, outVisual, 1e-2f
                )
                // 嵌套块内虚线世界长度等价（虚线系数不除块缩放，炸一层后不能多乘外层 |scale|）
                assertEquals(dashed, innerLine.lineStyle)
                val origDashFactor =
                    outerRef.lineScaleFactor * nestedPrim.lineScaleFactor * innerLine.lineScaleFactor *
                    absOuter * nestedPrim.scale
                val outDashFactor =
                    outNested.lineScaleFactor * innerLine.lineScaleFactor * outNested.scale
                assertEquals(
                    "ofx=$ofx ofy=$ofy ifx=$ifx ify=$ify nested dash world length",
                    origDashFactor, outDashFactor, 1e-3f
                )

                // 外层普通内容与先前的线宽映射一致
                val origExtra = extraLine
                assertEquals(origExtra.strokeWidth * outerLw / absOuter, outExtra.strokeWidth, 1e-4f)
                assertEquals(origExtra.lineScaleFactor * outerRef.lineScaleFactor * absOuter, outExtra.lineScaleFactor, 1e-4f)
            }
        }
    }

    @Test
    fun `块内只有嵌套块时形心按原点映射同渲染`() {
        val innerDef = def("inner", listOf(line(0f, 0f, 10f, 0f)))
        val nestedPrim = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "inner", x = 40f, y = -30f, scale = 1.2f, rotation = 0.3f,
            color = green, strokeWidth = 3f, layerId = 6, lineScaleFactor = 1.1f
        )
        val outerDef = def("outerOnlyNested", listOf(nestedPrim))
        val outerRef = ref("outerOnlyNested", 50f, 60f, scale = 1.4f, rotation = 0.25f, layerId = 77)
        val out = explodeBlockRef(outerRef, outerDef)
        assertNotNull(out)
        val n = out!!.single() as DrawingPrimitive.BlockRefPrimitive
        // 渲染侧 blockContentCentroid 返回 null 时 drawBlockContents 用 (0,0)
        val expectedAnchor = blockMapPoint(nestedPrim.x, nestedPrim.y, outerRef, Point2D(0f, 0f))
        assertEquals(expectedAnchor.x, n.x, 1e-2f)
        assertEquals(expectedAnchor.y, n.y, 1e-2f)
        // 与真实 inner 形心映射（非 null）区分：若误用 inner 形心会不同
        val wrongAnchor = blockMapPoint(nestedPrim.x, nestedPrim.y, outerRef, centroidOf(innerDef.primitives))
        assertTrue(hypot(wrongAnchor.x - n.x, wrongAnchor.y - n.y) > 1f)
    }

    // ── 7. 定义缺失 / 空块：保留原块引用、不崩溃、不产生空撤销 ──

    @Test
    fun `块定义缺失或空块保持原样并报告跳过`() {
        val missingRef = ref("missing", 10f, 10f)
        assertNull(explodeBlockRef(missingRef, null))
        val emptyDef = def("empty", emptyList())
        val emptyRef = ref("empty", 20f, 20f)
        assertNull(explodeBlockRef(emptyRef, emptyDef))

        val lineA = line(0f, 0f, 1f, 1f)
        val prims = listOf(lineA, missingRef, emptyRef)
        val res = explodeSelectedBlockRefs(prims, listOf(emptyDef), setOf(1, 2))!!
        assertFalse(res.changed)
        assertEquals(0, res.explodedCount)
        assertEquals(2, res.skippedCount)
        assertEquals(3, res.primitives.size)
        assertSame(lineA, res.primitives[0])
        assertSame(missingRef, res.primitives[1])
        assertSame(emptyRef, res.primitives[2])
        assertEquals(setOf(1, 2), res.selectedIndices)

        // 混合：一个可炸、一个缺定义 → 可炸的展开，缺定义的留在原位仍选中
        val validDef = def("valid", listOf(line(5f, 5f, 15f, 15f)))
        val validRef = ref("valid", 30f, 30f)
        val mixed = listOf(missingRef, validRef, lineA)
        val mixRes = explodeSelectedBlockRefs(mixed, listOf(validDef, emptyDef), setOf(0, 1))!!
        assertTrue(mixRes.changed)
        assertEquals(1, mixRes.explodedCount)
        assertEquals(1, mixRes.skippedCount)
        assertEquals(3, mixRes.primitives.size)
        assertSame(missingRef, mixRes.primitives[0])
        assertTrue(mixRes.primitives[1] is DrawingPrimitive.LinePrimitive)
        assertSame(lineA, mixRes.primitives[2])
        assertEquals(setOf(0, 1), mixRes.selectedIndices)

        // 重复块定义 id：与渲染侧 find 一致取第一个
        val dupFirst = def("dup", listOf(line(1f, 1f, 2f, 2f, color = red)))
        val dupSecond = def("dup", listOf(line(3f, 3f, 4f, 4f, color = blue)))
        val dupRes = explodeSelectedBlockRefs(
            listOf(ref("dup", 0f, 0f)), listOf(dupFirst, dupSecond), setOf(0)
        )!!
        assertEquals(red, dupRes.primitives.single().color)
    }

    // ── 8. 负缩放 / 边界朝向与区间 numbersFaceLeft 选择 ──

    @Test
    fun `负缩放与单轴镜像的朝向统一公式`() {
        val prims = listOf(line(0f, 0f, 10f, 0f), text("T", 5f, 5f, rotation = 0.3f), number(3, 8f, 8f, rotation = -0.2f))
        val c = centroidOf(prims)
        val refs = listOf(
            ref("b5", 100f, 100f, scale = 1.4f, rotation = 0.7f, flipX = true, flipY = false),
            ref("b5", 100f, 100f, scale = 1.4f, rotation = 0.7f, flipX = false, flipY = true),
            ref("b5", 100f, 100f, scale = 1.4f, rotation = 0.7f, flipX = true, flipY = true),
            ref("b5", 100f, 100f, scale = -1.4f, rotation = 0.7f, flipX = false, flipY = false)
        )
        for (r in refs) {
            val out = explodeBlockRef(r, def("b5", prims))!!
            fun map(x: Float, y: Float) = blockMapPoint(x, y, r, c)
            // 线端点映射
            val ol = out[0] as DrawingPrimitive.LinePrimitive
            val p1 = map(0f, 0f); val p2 = map(10f, 0f)
            assertEquals(p1.x, ol.startX, 1e-2f); assertEquals(p1.y, ol.startY, 1e-2f)
            assertEquals(p2.x, ol.endX, 1e-2f); assertEquals(p2.y, ol.endY, 1e-2f)
            // 文字朝向 = 块变换后基线的方向
            val ot = out[1] as DrawingPrimitive.TextPrimitive
            val orig = prims[1] as DrawingPrimitive.TextPrimitive
            val dirLocal = Point2D(cos(orig.rotation), sin(orig.rotation))
            val q0 = map(orig.x, orig.y)
            val q1 = map(orig.x + dirLocal.x, orig.y + dirLocal.y)
            val len = hypot(q1.x - q0.x, q1.y - q0.y)
            assertEquals((q1.x - q0.x) / len, cos(ot.rotation), 1e-3f)
            assertEquals((q1.y - q0.y) / len, sin(ot.rotation), 1e-3f)
            // 负缩放字号仍按 |scale| 缩放
            assertEquals(30f * 1.4f, ot.fontSize, 1e-3f)
        }
    }

    @Test
    fun `区间数字朝左标志在块旋转90度时选取最接近朝向`() {
        val r = ref("b6", 10f, 10f, scale = 1f, rotation = pi / 2f)
        val rPrims = listOf(range(0f, 0f, rotation = 0f, faceLeft = false, arrowSpan = 1f))
        // 块内只有区间图元：形心按 (0,0)（与渲染一致）
        val out = explodeBlockRef(r, def("b6", rPrims))!!.single() as DrawingPrimitive.RangeLabelPrimitive
        assertTrue(out.numbersFaceLeft) // 块旋转 90°：原本朝下(0) 变 +90°（朝左）
        assertEquals(pi / 2f, out.rotation, 1e-4f)
        // 未旋转时标志保持
        val identity = ref("b6", 0f, 0f, scale = 1f, rotation = 0f)
        val out2 = explodeBlockRef(identity, def("b6", rPrims))!!.single() as DrawingPrimitive.RangeLabelPrimitive
        assertFalse(out2.numbersFaceLeft)
        assertEquals(0f, out2.rotation, 1e-4f)
    }

    @Test
    fun `镜像翻转负缩放不把轴对齐虚线圆误切到native实线分支`() {
        val circlePrim = circle(
            50f, 60f, 10f, 10f, rotation = 0f, sw = 3f, layer = 4, color = blue, style = dashed
        )
        val def = def("b7", listOf(circlePrim))
        val c = centroidOf(listOf(circlePrim))
        // flipX / flipY 单轴镜像与负缩放都会让 mapRotation 多出 π，但圆/椭圆 mod π 同一形状；
        // 归一后 rotation 必须仍为 0，保持 drawCirclePrimitive 的虚线分支。
        for (r in listOf(
            ref("b7", 10f, 10f, scale = 1f, rotation = 0f, flipX = true),
            ref("b7", 10f, 10f, scale = 1f, rotation = 0f, flipY = true),
            ref("b7", 10f, 10f, scale = -1f, rotation = 0f),
            ref("b7", 10f, 10f, scale = 1f, rotation = pi)
        )) {
            val out = explodeBlockRef(r, def)!!.single() as DrawingPrimitive.CirclePrimitive
            assertEquals(abs(out.rotation), 0f, 1e-5f)
            assertEquals(abs(r.scale) * 10f, out.radiusX, 1e-3f)
            assertEquals(abs(r.scale) * 10f, out.radiusY, 1e-3f)
            assertEquals(dashed, out.lineStyle)
            val expected = blockMapPoint(50f, 60f, r, c)
            assertEquals(expected.x, out.centerX, 1e-2f)
            assertEquals(expected.y, out.centerY, 1e-2f)
        }
    }

    // ── 9. 块内圆弧：平移/旋转/缩放/镜像/负缩放/样式/嵌套 ──

    /** 圆弧炸开断言：圆心走 blockMapPoint，半轴 ×|scale|，参数化逐点满足 blockMapPoint 映射。 */
    private fun assertArcMapped(
        msg: String,
        orig: DrawingPrimitive.ArcPrimitive,
        got: DrawingPrimitive.ArcPrimitive,
        ref: DrawingPrimitive.BlockRefPrimitive,
        centroid: Point2D,
        eps: Float = 0.05f
    ) {
        val expectedCenter = blockMapPoint(orig.centerX, orig.centerY, ref, centroid)
        assertEquals("$msg centerX", expectedCenter.x, got.centerX, eps)
        assertEquals("$msg centerY", expectedCenter.y, got.centerY, eps)
        assertEquals("$msg rx", abs(orig.rx) * abs(ref.scale), got.rx, eps)
        assertEquals("$msg ry", abs(orig.ry) * abs(ref.scale), got.ry, eps)
        val origSpec = orig.toArcSpec()
        val gotSpec = got.toArcSpec()
        val steps = 16
        for (k in 0..steps) {
            val u = k.toFloat() / steps
            val p = ArcMath.pointAt(origSpec, u)
            val expected = blockMapPoint(p.x, p.y, ref, centroid)
            val actual = ArcMath.pointAt(gotSpec, u)
            assertEquals("$msg u=$u x", expected.x, actual.x, eps)
            assertEquals("$msg u=$u y", expected.y, actual.y, eps)
        }
    }

    @Test
    fun `块内圆弧_恒等平移旋转缩放与正圆椭圆`() {
        val circular = arc(
            20f, 30f, 12f, 12f, rotation = 0f, start = 0.4f, sweep = 1.2f,
            sw = 4f, lf = 1.5f, layer = 7, color = red, style = dashed
        )
        val ellipse = arc(
            60f, -10f, 20f, 8f, rotation = 0.5f, start = 0.7f, sweep = -2.1f,
            sw = 6f, lf = 0.8f, layer = 8, color = blue
        )
        val prims = listOf(circular, ellipse)
        val c = centroidOf(prims)

        // 恒等映射（锚点=形心、无旋转/缩放/翻转、引用线宽=基准线宽）：除 layerId 外逐字段保真
        val identityRef = ref(
            "arcId", c.x, c.y, scale = 1f, rotation = 0f, layerId = 42,
            strokeWidth = blockStrokeReference(prims), lineScaleFactor = 1f
        )
        val identityOut = explodeBlockRef(identityRef, def("arcId", prims))!!
        assertEquals(2, identityOut.size)
        for (i in prims.indices) {
            assertEquals(42, identityOut[i].layerId)
            assertPrimitiveEqualTo(prims[i], identityOut[i])
        }

        // 平移 + 旋转 + 缩放
        val transformRefs = listOf(
            ref("arcT", 200f, 300f, scale = 1f, rotation = 0f, layerId = 42,
                strokeWidth = blockStrokeReference(prims), lineScaleFactor = 1f),
            ref("arcT", 320f, -40f, scale = 1.5f, rotation = 37f * pi / 180f, layerId = 42,
                strokeWidth = 6f, lineScaleFactor = 1.8f),
            ref("arcT", -80f, 55f, scale = 0.6f, rotation = -1.1f, layerId = 42,
                strokeWidth = 5f, lineScaleFactor = 0.9f),
            ref("arcT", 10f, 20f, scale = 2.25f, rotation = 2.8f, layerId = 42,
                strokeWidth = 9f, lineScaleFactor = 1.2f)
        )
        for (r in transformRefs) {
            val out = explodeBlockRef(r, def("arcT", prims))!!
            assertEquals(2, out.size)
            for (i in prims.indices) {
                val orig = prims[i] as DrawingPrimitive.ArcPrimitive
                val got = out[i] as DrawingPrimitive.ArcPrimitive
                assertArcMapped("scale=${r.scale} rot=${r.rotation} idx=$i", orig, got, r, c)
                assertEquals(42, got.layerId)
                assertEquals(orig.color, got.color)
                assertEquals(orig.lineStyle, got.lineStyle)
            }
        }
    }

    @Test
    fun `块内圆弧_flipX_flipY_双翻转与负缩放`() {
        val circular = arc(
            20f, 30f, 12f, 12f, rotation = 0f, start = 0.4f, sweep = -1.2f,
            sw = 4f, lf = 1.5f, layer = 7, color = red, style = dashed
        )
        val ellipse = arc(
            60f, -10f, 20f, 8f, rotation = 0.5f, start = 0.7f, sweep = 2.1f,
            sw = 6f, lf = 0.8f, layer = 8, color = blue
        )
        val prims = listOf(circular, ellipse)
        val c = centroidOf(prims)
        val refs = listOf(
            ref("arcF", 120f, 80f, scale = 1.3f, rotation = 0.4f, flipX = true, flipY = false, layerId = 42),
            ref("arcF", 120f, 80f, scale = 0.8f, rotation = -0.35f, flipX = false, flipY = true, layerId = 42),
            ref("arcF", 120f, 80f, scale = 1.1f, rotation = 0.9f, flipX = true, flipY = true, layerId = 42),
            ref("arcF", 120f, 80f, scale = -1.4f, rotation = 0.7f, flipX = false, flipY = false, layerId = 42),
            ref("arcF", 120f, 80f, scale = -1.4f, rotation = 0.7f, flipX = true, flipY = false, layerId = 42),
            ref("arcF", 120f, 80f, scale = -0.9f, rotation = -0.5f, flipX = false, flipY = true, layerId = 42),
            ref("arcF", 120f, 80f, scale = -1.2f, rotation = 0.25f, flipX = true, flipY = true, layerId = 42)
        )
        for (r in refs) {
            val out = explodeBlockRef(r, def("arcF", prims))!!
            for (i in prims.indices) {
                val orig = prims[i] as DrawingPrimitive.ArcPrimitive
                val got = out[i] as DrawingPrimitive.ArcPrimitive
                val msg = "scale=${r.scale} rot=${r.rotation} fx=${r.flipX} fy=${r.flipY} idx=$i"
                assertArcMapped(msg, orig, got, r, c)
                assertEquals(msg, 42, got.layerId)
            }
        }
    }

    @Test
    fun `块内圆弧_线宽线宽系数与图层口径`() {
        val arcPrim = arc(
            5f, 12f, 10f, 6f, rotation = 0.3f, start = 0.2f, sweep = 1.4f,
            sw = 4f, lf = 1.5f, layer = 7, color = red, style = dashed
        )
        val prims = listOf(arcPrim)
        val c = centroidOf(prims)
        val refSw = 8f
        val refLf = 1.3f
        val scale = 2f
        val r = ref(
            "arcStyle", 200f, 300f, scale = scale, rotation = 0.5f,
            layerId = 42, strokeWidth = refSw, lineScaleFactor = refLf
        )
        val lwScale = blockLineWidthScale(prims, refSw) // 8 / 4 = 2
        assertEquals(2f, lwScale, 1e-4f)
        val out = explodeBlockRef(r, def("arcStyle", prims))!!.single() as DrawingPrimitive.ArcPrimitive
        assertEquals(arcPrim.strokeWidth * lwScale / scale, out.strokeWidth, 1e-4f)
        assertEquals(arcPrim.lineScaleFactor * refLf * scale, out.lineScaleFactor, 1e-4f)
        assertEquals(4f, out.strokeWidth, 1e-4f)
        assertEquals(3.9f, out.lineScaleFactor, 1e-4f)
        assertEquals(42, out.layerId)
        assertEquals(red, out.color)
        assertEquals(dashed, out.lineStyle)
        assertArcMapped("style", arcPrim, out, r, c)
    }

    @Test
    fun `嵌套块内圆弧两层炸开等价复合映射`() {
        val innerArc = arc(
            12f, -8f, 15f, 9f, rotation = 0.35f, start = 0.6f, sweep = -1.8f,
            sw = 4f, lf = 1.2f, layer = 5, color = blue, style = dashed
        )
        val innerDef = def("arcInner", listOf(innerArc))
        val cInner = centroidOf(innerDef.primitives)
        val nestedPrim = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "arcInner", x = 40f, y = -30f, scale = 1.7f, rotation = 0.6f,
            color = green, strokeWidth = 3f, layerId = 6, lineStyle = dashed,
            snapPointIndex = 2, lineScaleFactor = 1.4f, flipX = true, flipY = false
        )
        val extraLine = line(100f, 0f, 120f, 20f, sw = 6f, lf = 1f, layer = 7, color = red)
        val outerDef = def("arcOuter", listOf(nestedPrim, extraLine))
        val cOuter = centroidOf(outerDef.primitives)
        val outerFlips = listOf(false to false, true to false, false to true, true to true)
        for ((ofx, ofy) in outerFlips) {
            for (outerScale in listOf(1.5f, -1.5f)) {
                val outerRef = ref(
                    "arcOuter", 200f, 300f, scale = outerScale, rotation = 0.4f,
                    flipX = ofx, flipY = ofy, layerId = 77, strokeWidth = 8f, lineScaleFactor = 1.3f
                )
                val outOuter = explodeBlockRef(outerRef, outerDef)!!
                val outNested = outOuter[0] as DrawingPrimitive.BlockRefPrimitive
                assertEquals("arcInner", outNested.blockDefId)
                assertEquals(77, outNested.layerId)
                // 只炸一层：内层圆弧不被展开
                assertTrue(outOuter.none { it is DrawingPrimitive.ArcPrimitive })

                val outArc = explodeBlockRef(outNested, innerDef)!!.single() as DrawingPrimitive.ArcPrimitive
                val origSpec = innerArc.toArcSpec()
                val gotSpec = outArc.toArcSpec()
                val steps = 16
                for (k in 0..steps) {
                    val u = k.toFloat() / steps
                    val p0 = ArcMath.pointAt(origSpec, u)
                    val p1 = blockMapPoint(p0.x, p0.y, nestedPrim, cInner)
                    val expected = blockMapPoint(p1.x, p1.y, outerRef, cOuter)
                    val actual = ArcMath.pointAt(gotSpec, u)
                    val msg = "ofx=$ofx ofy=$ofy scale=$outerScale u=$u"
                    assertEquals("$msg x", expected.x, actual.x, 0.1f)
                    assertEquals("$msg y", expected.y, actual.y, 0.1f)
                }
                assertEquals(77, outArc.layerId)
                assertEquals(innerArc.color, outArc.color)
                assertEquals(innerArc.lineStyle, outArc.lineStyle)
            }
        }
    }

    @Test
    fun `退化圆弧与零缩放炸开走回退公式不抛异常`() {
        val degenerate = arc(10f, 20f, 8f, 8f, start = 0f, sweep = 0f, sw = 3f, lf = 1.2f, layer = 9)
        val prims = listOf(degenerate)
        val c = centroidOf(prims) // 无效弧 computesBounds=null → 形心按 (0,0)
        val r = ref("arcDeg", 50f, 60f, scale = 2f, rotation = 0.5f, layerId = 42, strokeWidth = 6f)
        val out = explodeBlockRef(r, def("arcDeg", prims))!!.single() as DrawingPrimitive.ArcPrimitive
        val expected = blockMapPoint(10f, 20f, r, c)
        assertEquals(expected.x, out.centerX, 1e-2f)
        assertEquals(expected.y, out.centerY, 1e-2f)
        assertEquals(16f, out.rx, 1e-3f)
        assertEquals(16f, out.ry, 1e-3f)
        assertEquals(42, out.layerId)

        // 零缩放：圆心塌到块锚点，半径 0
        val zeroRef = ref("arcDeg", 50f, 60f, scale = 0f, rotation = 0.5f, layerId = 42, strokeWidth = 6f)
        val zeroOut = explodeBlockRef(zeroRef, def("arcDeg", prims))!!.single() as DrawingPrimitive.ArcPrimitive
        assertEquals(50f, zeroOut.centerX, 1e-2f)
        assertEquals(60f, zeroOut.centerY, 1e-2f)
        assertEquals(0f, zeroOut.rx, 1e-4f)
        assertEquals(0f, zeroOut.ry, 1e-4f)
    }

    // ── 10. 块内多段线：顶点映射与 blockMapPoint 对拍、bulge 在反射下取反 ──

    /** 多段线炸开断言：顶点走 blockMapPoint；轮廓采样点（含弧）逐点满足同一映射。 */
    private fun assertPolylineMapped(
        msg: String,
        orig: DrawingPrimitive.PolylinePrimitive,
        got: DrawingPrimitive.PolylinePrimitive,
        ref: DrawingPrimitive.BlockRefPrimitive,
        centroid: Point2D,
        eps: Float = 0.05f
    ) {
        assertEquals("$msg vertices size", orig.vertices.size, got.vertices.size)
        for (k in orig.vertices.indices) {
            val exp = blockMapPoint(orig.vertices[k].x, orig.vertices[k].y, ref, centroid)
            assertEquals("$msg vertex[$k].x", exp.x, got.vertices[k].x, eps)
            assertEquals("$msg vertex[$k].y", exp.y, got.vertices[k].y, eps)
        }
        val origSamples = PolylineMath.outlineSamples(orig)
        val gotSamples = PolylineMath.outlineSamples(got)
        assertEquals("$msg sample count", origSamples.size, gotSamples.size)
        for (k in origSamples.indices) {
            val exp = blockMapPoint(origSamples[k].x, origSamples[k].y, ref, centroid)
            assertEquals("$msg sample[$k].x", exp.x, gotSamples[k].x, eps)
            assertEquals("$msg sample[$k].y", exp.y, gotSamples[k].y, eps)
        }
    }

    @Test
    fun `多段线炸开_平移旋转等比缩放负缩放与bulge不变`() {
        val open = polyline(
            vertices = listOf(Point2D(0f, 0f), Point2D(40f, 0f), Point2D(60f, 20f)),
            bulges = listOf(0.5f, -0.25f, 0f),
            isClosed = false,
            sw = 5f, lf = 1.2f, layer = 7, color = red, style = dashed
        )
        val closed = polyline(
            vertices = listOf(Point2D(10f, -10f), Point2D(30f, -10f), Point2D(20f, 15f)),
            bulges = listOf(0.4f, -0.6f, 0.8f),
            isClosed = true,
            sw = 3f, lf = 0.8f, layer = 8, color = blue, style = LineStyle()
        )
        val prims = listOf(open, closed)
        val c = centroidOf(prims)

        // 平移：锚点 = 形心 + 位移、scale=1、无旋转 → 顶点纯平移，bulge/闭合/样式不变
        val dx = 130f; val dy = -45f
        val transRef = ref(
            "plT", c.x + dx, c.y + dy, scale = 1f, rotation = 0f, layerId = 42,
            strokeWidth = blockStrokeReference(prims), lineScaleFactor = 1f
        )
        val transOut = explodeBlockRef(transRef, def("plT", prims))!!
        assertEquals(2, transOut.size)
        for (i in prims.indices) {
            val orig = prims[i] as DrawingPrimitive.PolylinePrimitive
            val got = transOut[i] as DrawingPrimitive.PolylinePrimitive
            assertEquals("平移 idx=$i vertices size", orig.vertices.size, got.vertices.size)
            for (k in orig.vertices.indices) {
                assertEquals("平移 idx=$i v[$k].x", orig.vertices[k].x + dx, got.vertices[k].x, 1e-3f)
                assertEquals("平移 idx=$i v[$k].y", orig.vertices[k].y + dy, got.vertices[k].y, 1e-3f)
            }
            assertEquals("平移 idx=$i bulges", orig.bulges, got.bulges)
            assertEquals("平移 idx=$i closed", orig.isClosed, got.isClosed)
            assertEquals("平移 idx=$i sw", orig.strokeWidth, got.strokeWidth, 1e-4f)
            assertEquals("平移 idx=$i lf", orig.lineScaleFactor, got.lineScaleFactor, 1e-4f)
            assertEquals("平移 idx=$i layer", 42, got.layerId)
            assertEquals("平移 idx=$i color", orig.color, got.color)
            assertEquals("平移 idx=$i style", orig.lineStyle, got.lineStyle)
        }

        // 旋转 + 等比缩放 + 线宽/虚线换算：bulge 不变，顶点与轮廓采样对拍
        val rotation = 37f * pi / 180f
        val scale = 2.5f
        val refSw = 8f
        val refLf = 1.8f
        val lwScale = blockLineWidthScale(prims, refSw)
        val r = ref(
            "plRS", 320f, -40f, scale = scale, rotation = rotation,
            layerId = 42, strokeWidth = refSw, lineScaleFactor = refLf
        )
        val out = explodeBlockRef(r, def("plRS", prims))!!
        assertEquals(2, out.size)
        for (i in prims.indices) {
            val orig = prims[i] as DrawingPrimitive.PolylinePrimitive
            val got = out[i] as DrawingPrimitive.PolylinePrimitive
            assertPolylineMapped("旋转缩放 idx=$i", orig, got, r, c)
            assertEquals("idx=$i bulges size", orig.bulges.size, got.bulges.size)
            for (k in orig.bulges.indices) {
                assertEquals("idx=$i bulge[$k]", orig.bulges[k], got.bulges[k], 1e-5f)
            }
            assertEquals("idx=$i closed", orig.isClosed, got.isClosed)
            assertEquals("idx=$i layer", 42, got.layerId)
            assertEquals("idx=$i color", orig.color, got.color)
            assertEquals("idx=$i style", orig.lineStyle, got.lineStyle)
            assertEquals("idx=$i sw", orig.strokeWidth * lwScale / scale, got.strokeWidth, 1e-4f)
            assertEquals("idx=$i lf", orig.lineScaleFactor * refLf * scale, got.lineScaleFactor, 1e-4f)
        }

        // 负 scale：等价于旋转 π，bulge 不变（不是反射）
        val negScale = 1.6f
        val baseRot = 0.35f
        val negRef = ref(
            "plNeg", 200f, 300f, scale = -negScale, rotation = baseRot,
            layerId = 42, strokeWidth = refSw
        )
        val piRef = ref(
            "plNeg", 200f, 300f, scale = negScale, rotation = baseRot + pi,
            layerId = 42, strokeWidth = refSw
        )
        val negOut = explodeBlockRef(negRef, def("plNeg", prims))!!
        val piOut = explodeBlockRef(piRef, def("plNeg", prims))!!
        val lwNeg = blockLineWidthScale(prims, refSw)
        for (i in prims.indices) {
            val orig = prims[i] as DrawingPrimitive.PolylinePrimitive
            val neg = negOut[i] as DrawingPrimitive.PolylinePrimitive
            val rotPi = piOut[i] as DrawingPrimitive.PolylinePrimitive
            assertPolylineMapped("负缩放 idx=$i", orig, neg, negRef, c)
            for (k in neg.vertices.indices) {
                assertEquals("负缩放=旋转π idx=$i v[$k].x", rotPi.vertices[k].x, neg.vertices[k].x, 1e-2f)
                assertEquals("负缩放=旋转π idx=$i v[$k].y", rotPi.vertices[k].y, neg.vertices[k].y, 1e-2f)
            }
            for (k in orig.bulges.indices) {
                assertEquals("负缩放 bulge 不变 idx=$i b[$k]", orig.bulges[k], neg.bulges[k], 1e-5f)
            }
            assertEquals("负缩放 sw idx=$i", orig.strokeWidth * lwNeg / negScale, neg.strokeWidth, 1e-4f)
            assertEquals("负缩放 lf idx=$i", orig.lineScaleFactor * negRef.lineScaleFactor * negScale, neg.lineScaleFactor, 1e-4f)
        }
    }

    @Test
    fun `多段线炸开_单轴镜像bulge取反_双翻转与负缩放保持`() {
        val open = polyline(
            vertices = listOf(Point2D(0f, 0f), Point2D(40f, 10f), Point2D(70f, -20f)),
            bulges = listOf(0.5f, -0.75f, 0f),
            isClosed = false,
            sw = 5f, lf = 1.2f, layer = 7, color = red, style = dashed
        )
        val closed = polyline(
            vertices = listOf(Point2D(10f, -10f), Point2D(30f, 0f), Point2D(20f, 15f)),
            bulges = listOf(0.4f, -0.6f, 0.8f),
            isClosed = true,
            sw = 3f, lf = 0.8f, layer = 8, color = blue, style = LineStyle()
        )
        val prims = listOf(open, closed)
        val c = centroidOf(prims)
        val flips = listOf(false to false, true to false, false to true, true to true)
        for ((fx, fy) in flips) {
            for (scale in listOf(1.3f, -1.3f)) {
                val r = ref(
                    "plF", 120f, 80f, scale = scale, rotation = 0.4f,
                    flipX = fx, flipY = fy, layerId = 42, strokeWidth = 6f, lineScaleFactor = 1.4f
                )
                val out = explodeBlockRef(r, def("plF", prims))!!
                val mirrored = fx != fy
                for (i in prims.indices) {
                    val orig = prims[i] as DrawingPrimitive.PolylinePrimitive
                    val got = out[i] as DrawingPrimitive.PolylinePrimitive
                    val msg = "scale=$scale fx=$fx fy=$fy idx=$i"
                    assertPolylineMapped(msg, orig, got, r, c)
                    assertEquals("$msg bulge size", orig.bulges.size, got.bulges.size)
                    for (k in orig.bulges.indices) {
                        val expected = if (mirrored) -orig.bulges[k] else orig.bulges[k]
                        assertEquals("$msg bulge[$k]", expected, got.bulges[k], 1e-5f)
                    }
                    assertEquals("$msg closed", orig.isClosed, got.isClosed)
                    assertEquals("$msg layer", 42, got.layerId)
                    assertEquals("$msg color", orig.color, got.color)
                    assertEquals("$msg style", orig.lineStyle, got.lineStyle)
                }
            }
        }
    }
}
