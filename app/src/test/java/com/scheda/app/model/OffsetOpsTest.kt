package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * OFFSET（偏移）纯几何单测：
 * 直线两侧方向/距离、圆内外、圆弧内外、矩形内外、旋转矩形内外（局部系判定）、
 * 距离过大/结果退化 null、零长/退化 null、不支持类型 null、样式保留、isFinite 校验。
 */
class OffsetOpsTest {

    private val styleColor = Color(0xFF123456)
    private val styleLine = LineStyle(LineType.DASHED, 9f, 4f)

    private fun line(
        x1: Float, y1: Float, x2: Float, y2: Float,
        color: Color = styleColor, strokeWidth: Float = 3.5f, layerId: Int = 9,
        lineStyle: LineStyle = styleLine, lineScaleFactor: Float = 1.75f
    ) = DrawingPrimitive.LinePrimitive(
        x1, y1, x2, y2, color, strokeWidth, layerId, lineStyle, lineScaleFactor
    )

    private fun circle(
        cx: Float, cy: Float, r: Float,
        rx: Float = r, ry: Float = r, rotation: Float = 0f,
        color: Color = styleColor, strokeWidth: Float = 3.5f, layerId: Int = 9,
        lineStyle: LineStyle = styleLine, lineScaleFactor: Float = 1.75f
    ) = DrawingPrimitive.CirclePrimitive(
        centerX = cx, centerY = cy,
        endX = cx + r, endY = cy,
        rotation = rotation, rx = rx, ry = ry,
        color = color, strokeWidth = strokeWidth, layerId = layerId,
        lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun arc(
        cx: Float, cy: Float, rx: Float, ry: Float = rx,
        rotation: Float = 0f, startAngle: Float = 0f, sweepAngle: Float = (PI / 2).toFloat(),
        color: Color = styleColor, strokeWidth: Float = 3.5f, layerId: Int = 9,
        lineStyle: LineStyle = styleLine, lineScaleFactor: Float = 1.75f
    ) = DrawingPrimitive.ArcPrimitive(
        centerX = cx, centerY = cy, rx = rx, ry = ry, rotation = rotation,
        startAngle = startAngle, sweepAngle = sweepAngle,
        color = color, strokeWidth = strokeWidth, layerId = layerId,
        lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun rect(
        minX: Float, minY: Float, maxX: Float, maxY: Float,
        rotation: Float = 0f,
        color: Color = styleColor, strokeWidth: Float = 3.5f, layerId: Int = 9,
        lineStyle: LineStyle = styleLine, lineScaleFactor: Float = 1.75f
    ) = DrawingPrimitive.RectanglePrimitive(
        corners = listOf(
            Point2D(minX, minY), Point2D(maxX, minY),
            Point2D(maxX, maxY), Point2D(minX, maxY)
        ),
        rotation = rotation,
        color = color, strokeWidth = strokeWidth, layerId = layerId,
        lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    private fun polyline(
        vertices: List<Point2D>,
        bulges: List<Float> = emptyList(),
        isClosed: Boolean = false,
        color: Color = styleColor, strokeWidth: Float = 3.5f, layerId: Int = 9,
        lineStyle: LineStyle = styleLine, lineScaleFactor: Float = 1.75f
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = vertices, bulges = bulges, isClosed = isClosed,
        color = color, strokeWidth = strokeWidth, layerId = layerId,
        lineStyle = lineStyle, lineScaleFactor = lineScaleFactor
    )

    // ─── 直线 ───

    @Test
    fun lineOffsetsToBothSidesByDistance() {
        val l = line(10f, 20f, 110f, 20f)
        // 下方（+y，n=(0,1)）→ 向下偏移 15
        val below = OffsetOps.offsetBy(l, Point2D(60f, 100f), 15f) as DrawingPrimitive.LinePrimitive
        assertEquals(10f, below.startX, 1e-3f)
        assertEquals(35f, below.startY, 1e-3f)
        assertEquals(110f, below.endX, 1e-3f)
        assertEquals(35f, below.endY, 1e-3f)
        // 上方 → 向上偏移 15
        val above = OffsetOps.offsetBy(l, Point2D(60f, -50f), 15f) as DrawingPrimitive.LinePrimitive
        assertEquals(10f, above.startX, 1e-3f)
        assertEquals(5f, above.startY, 1e-3f)
        assertEquals(110f, above.endX, 1e-3f)
        assertEquals(5f, above.endY, 1e-3f)
    }

    @Test
    fun lineOffsetFollowsUnitNormalForDiagonal() {
        val l = line(0f, 0f, 30f, 40f) // len=50, u=(0.6,0.8), n=(-0.8,0.6)
        // tap 在 +n 一侧（中点 (15,20) 再 +n*10 = (7,26)）
        val out = OffsetOps.offsetBy(l, Point2D(7f, 26f), 10f) as DrawingPrimitive.LinePrimitive
        assertEquals(-8f, out.startX, 1e-3f)
        assertEquals(6f, out.startY, 1e-3f)
        assertEquals(22f, out.endX, 1e-3f)
        assertEquals(46f, out.endY, 1e-3f)
        // tap 在 −n 一侧 → 反向
        val out2 = OffsetOps.offsetBy(l, Point2D(23f, 14f), 10f) as DrawingPrimitive.LinePrimitive
        assertEquals(8f, out2.startX, 1e-3f)
        assertEquals(-6f, out2.startY, 1e-3f)
        assertEquals(38f, out2.endX, 1e-3f)
        assertEquals(34f, out2.endY, 1e-3f)
    }

    @Test
    fun lineZeroLengthAndInvalidDistanceReturnNull() {
        val zero = line(5f, 5f, 5f, 5f)
        assertNull(OffsetOps.offsetBy(zero, Point2D(100f, 100f), 10f))
        val l = line(0f, 0f, 100f, 0f)
        assertNull(OffsetOps.offsetBy(l, Point2D(50f, 10f), 0f))
        assertNull(OffsetOps.offsetBy(l, Point2D(50f, 10f), -10f))
        assertNull(OffsetOps.offsetBy(l, Point2D(50f, 10f), Float.NaN))
        assertNull(OffsetOps.offsetBy(l, Point2D(Float.NaN, 10f), 10f))
    }

    // ─── 圆 ───

    @Test
    fun circleOffsetOuterAndInner() {
        val c = circle(10f, 20f, 30f, rotation = 0f)
        val outer = OffsetOps.offsetBy(c, Point2D(60f, 20f), 10f) as DrawingPrimitive.CirclePrimitive
        assertEquals(10f, outer.centerX, 1e-3f)
        assertEquals(20f, outer.centerY, 1e-3f)
        assertEquals(40f, outer.rx, 1e-3f)
        assertEquals(40f, outer.ry, 1e-3f)
        assertEquals(50f, outer.endX, 1e-3f)
        assertEquals(20f, outer.endY, 1e-3f)
        assertEquals(0f, outer.rotation, 1e-3f)

        val inner = OffsetOps.offsetBy(c, Point2D(20f, 20f), 10f) as DrawingPrimitive.CirclePrimitive
        assertEquals(10f, inner.centerX, 1e-3f)
        assertEquals(20f, inner.centerY, 1e-3f)
        assertEquals(20f, inner.rx, 1e-3f)
        assertEquals(20f, inner.ry, 1e-3f)
        assertEquals(30f, inner.endX, 1e-3f)
        assertEquals(20f, inner.endY, 1e-3f)
    }

    @Test
    fun circleOffsetKeepsRotationAndRecomputesLegacyEndPoint() {
        val rot = (PI / 2).toFloat()
        val c = circle(10f, 20f, 30f, rotation = rot)
        val out = OffsetOps.offsetBy(c, Point2D(60f, 20f), 10f) as DrawingPrimitive.CirclePrimitive
        assertEquals(rot, out.rotation, 1e-5f)
        // 落在 +x 半径点：endX = cx + R·cos(rotation)，endY = cy + R·sin(rotation)
        assertEquals(10f, out.endX, 1e-3f)
        assertEquals(20f + 40f, out.endY, 1e-3f)
    }

    @Test
    fun circleOffsetTooLargeOrTooSmallReturnsNull() {
        val c = circle(0f, 0f, 30f)
        // 向内偏移超过半径 → 负半径
        assertNull(OffsetOps.offsetBy(c, Point2D(5f, 0f), 31f))
        // 结果半径 ≤ 0.5 → 无解
        assertNull(OffsetOps.offsetBy(c, Point2D(5f, 0f), 29.6f))
        assertNull(OffsetOps.offsetBy(c, Point2D(5f, 0f), 30f))
        // 退化圆（半径 0）→ null
        val degenerate = DrawingPrimitive.CirclePrimitive(
            centerX = 0f, centerY = 0f, endX = 0f, endY = 0f,
            color = Color.Black, strokeWidth = 1f
        )
        assertNull(OffsetOps.offsetBy(degenerate, Point2D(10f, 0f), 10f))
    }

    // ─── 圆弧 ───

    @Test
    fun arcOffsetOuterAndInnerKeepsOtherFields() {
        val a = arc(5f, -3f, 50f, rotation = 0.3f, startAngle = 0.7f, sweepAngle = 2.1f)
        val outer = OffsetOps.offsetBy(a, Point2D(105f, -3f), 10f) as DrawingPrimitive.ArcPrimitive
        assertEquals(5f, outer.centerX, 1e-3f)
        assertEquals(-3f, outer.centerY, 1e-3f)
        assertEquals(60f, outer.rx, 1e-3f)
        assertEquals(60f, outer.ry, 1e-3f)
        assertEquals(0.3f, outer.rotation, 1e-5f)
        assertEquals(0.7f, outer.startAngle, 1e-5f)
        assertEquals(2.1f, outer.sweepAngle, 1e-5f)

        val inner = OffsetOps.offsetBy(a, Point2D(10f, -3f), 10f) as DrawingPrimitive.ArcPrimitive
        assertEquals(40f, inner.rx, 1e-3f)
        assertEquals(40f, inner.ry, 1e-3f)
        assertEquals(0.3f, inner.rotation, 1e-5f)
        assertEquals(0.7f, inner.startAngle, 1e-5f)
        assertEquals(2.1f, inner.sweepAngle, 1e-5f)
    }

    @Test
    fun arcOffsetTooLargeOrDegenerateReturnsNull() {
        val a = arc(0f, 0f, 30f)
        assertNull(OffsetOps.offsetBy(a, Point2D(5f, 0f), 30f))
        assertNull(OffsetOps.offsetBy(a, Point2D(5f, 0f), 29.6f))
        assertNull(OffsetOps.offsetBy(arc(0f, 0f, 0f), Point2D(60f, 0f), 10f))
    }

    // ─── 矩形 ───

    @Test
    fun rectOffsetOuterAndInner() {
        val r = rect(0f, 0f, 100f, 50f) // 中心 (50,25)，hw=50 hh=25
        val outer = OffsetOps.offsetBy(r, Point2D(50f, 100f), 10f) as DrawingPrimitive.RectanglePrimitive
        assertEquals(0f, outer.rotation, 1e-5f)
        assertEquals(listOf(-10f, -10f, 110f, -10f, 110f, 60f, -10f, 60f), outer.corners.flatMap { listOf(it.x, it.y) })
        // 仍以 (50,25) 为中心、轴对齐
        assertEquals(50f, (outer.corners.minOf { it.x } + outer.corners.maxOf { it.x }) / 2f, 1e-3f)
        assertEquals(25f, (outer.corners.minOf { it.y } + outer.corners.maxOf { it.y }) / 2f, 1e-3f)

        val inner = OffsetOps.offsetBy(r, Point2D(50f, 25f), 10f) as DrawingPrimitive.RectanglePrimitive
        assertEquals(listOf(10f, 10f, 90f, 10f, 90f, 40f, 10f, 40f), inner.corners.flatMap { listOf(it.x, it.y) })
    }

    @Test
    fun rectOffsetTooLargeReturnsNull() {
        val r = rect(0f, 0f, 100f, 50f) // hh=25
        // 向内 30 → hh'=-5；向内 25 → hh'=0 ≤ eps；向内 24.6 → hh'=0.4 ≤ 0.5
        assertNull(OffsetOps.offsetBy(r, Point2D(50f, 25f), 30f))
        assertNull(OffsetOps.offsetBy(r, Point2D(50f, 25f), 25f))
        assertNull(OffsetOps.offsetBy(r, Point2D(50f, 25f), 24.6f))
    }

    @Test
    fun rotatedRectUsesLocalFrameForInsideOutside() {
        // 100×50 矩形绕中心 (50,25) 旋转 90°：旋转后世界范围 x∈[25,75], y∈[-25,75]
        val r = rect(0f, 0f, 100f, 50f, rotation = (PI / 2).toFloat())
        // (5,25) 在轴对齐 AABB 内、但在旋转后矩形外（局部 ly=45>hh=25）→ 应向外扩张
        val outer = OffsetOps.offsetBy(r, Point2D(5f, 25f), 10f) as DrawingPrimitive.RectanglePrimitive
        assertEquals((PI / 2).toFloat(), outer.rotation, 1e-5f)
        // hw'=60 hh'=35，中心仍 (50,25)，corners 仍轴对齐 AABB
        assertEquals(listOf(-10f, -10f, 110f, -10f, 110f, 60f, -10f, 60f), outer.corners.flatMap { listOf(it.x, it.y) })

        // (50,30) 在旋转后矩形内（局部 lx=5, ly=0）→ 应向内收缩
        val inner = OffsetOps.offsetBy(r, Point2D(50f, 30f), 10f) as DrawingPrimitive.RectanglePrimitive
        assertEquals((PI / 2).toFloat(), inner.rotation, 1e-5f)
        assertEquals(listOf(10f, 10f, 90f, 10f, 90f, 40f, 10f, 40f), inner.corners.flatMap { listOf(it.x, it.y) })
    }

    @Test
    fun rectDegenerateReturnsNull() {
        val empty = DrawingPrimitive.RectanglePrimitive(
            corners = emptyList(), rotation = 0f, color = Color.Black, strokeWidth = 1f
        )
        assertNull(OffsetOps.offsetBy(empty, Point2D(10f, 10f), 5f))
        val flat = DrawingPrimitive.RectanglePrimitive(
            corners = listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 0f), Point2D(0f, 0f)),
            rotation = 0f, color = Color.Black, strokeWidth = 1f
        )
        assertNull(OffsetOps.offsetBy(flat, Point2D(50f, 100f), 5f))
    }

    // ─── 多段线（仅全直段） ───

    @Test
    fun straightPolylinesAreOffsettableForOpenAndClosed() {
        // 2 点开放（等同直线）
        assertTrue(OffsetOps.isOffsettable(polyline(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))))
        // 多点开放（L 形折线）
        assertTrue(OffsetOps.isOffsettable(polyline(
            listOf(Point2D(0f, 0f), Point2D(60f, 0f), Point2D(60f, 40f), Point2D(120f, 40f))
        )))
        // 闭合 4 点直段
        assertTrue(OffsetOps.isOffsettable(polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f), Point2D(0f, 60f)),
            isClosed = true
        )))
        // 闭合 3 点直段
        assertTrue(OffsetOps.isOffsettable(polyline(
            listOf(Point2D(0f, 0f), Point2D(80f, 0f), Point2D(40f, 60f)),
            isClosed = true
        )))
        // 显式全零 bulges 等价全直段
        assertTrue(OffsetOps.isOffsettable(polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)),
            bulges = listOf(0f, 0f, 0f), isClosed = true
        )))
    }

    @Test
    fun polylinesWithArcSegmentsAreOffsettableInPhaseThree() {
        // 开放：首段含正 bulge
        val openArc = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)),
            bulges = listOf(0.5f, 0f, 0f)
        )
        assertTrue(OffsetOps.isOffsettable(openArc))
        // 闭合：闭合边（末段）含负 bulge
        val closedArc = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)),
            bulges = listOf(0f, 0f, -0.4f), isClosed = true
        )
        assertTrue(OffsetOps.isOffsettable(closedArc))
        // 负 bulge 同样视为弧段
        val negArc = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)),
            bulges = listOf(-0.5f, 0f, 0f)
        )
        assertTrue(OffsetOps.isOffsettable(negArc))
        // 简单半圆单段：offsetBy 路由到 PolylineOffset 并保留样式/开放
        val semicircle = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f)),
            bulges = listOf(1f, 0f)
        )
        val out = OffsetOps.offsetBy(semicircle, Point2D(50f, -90f), 10f)
        assertNotNull(out)
        assertTrue(out is DrawingPrimitive.PolylinePrimitive)
        val outP = out as DrawingPrimitive.PolylinePrimitive
        assertFalse(outP.isClosed)
        assertEquals(styleColor, outP.color)
        assertEquals(3.5f, outP.strokeWidth, 1e-5f)
        assertEquals(9, outP.layerId)
        assertEquals(styleLine, outP.lineStyle)
        assertEquals(1.75f, outP.lineScaleFactor, 1e-5f)
        assertEquals(1f, outP.bulges[0], 1e-4f)
        // 弧段半径塌陷（R' ≤ 0.5）→ 失败 null
        val smallArc = polyline(
            listOf(Point2D(0f, 0f), Point2D(40f, 0f)),
            bulges = listOf(1f, 0f)
        )
        assertNull(OffsetOps.offsetBy(smallArc, Point2D(20f, -5f), 20f))
    }

    @Test
    fun degeneratePolylinesAreNotOffsettable() {
        // NaN 顶点
        val nanVert = polyline(listOf(Point2D(Float.NaN, 0f), Point2D(100f, 0f), Point2D(100f, 60f)))
        assertFalse(OffsetOps.isOffsettable(nanVert))
        assertNull(OffsetOps.offsetBy(nanVert, Point2D(50f, 20f), 10f))
        // 非有限 bulge
        val nanBulge = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)),
            bulges = listOf(Float.NaN, 0f, 0f)
        )
        assertFalse(OffsetOps.isOffsettable(nanBulge))
        assertNull(OffsetOps.offsetBy(nanBulge, Point2D(50f, 20f), 10f))
        // 重复点 / 零长：2 点完全重合，规范化后不足 2 点
        val dup = polyline(listOf(Point2D(5f, 5f), Point2D(5f, 5f)))
        assertFalse(OffsetOps.isOffsettable(dup))
        assertNull(OffsetOps.offsetBy(dup, Point2D(50f, 20f), 10f))
        // 闭合但全部顶点重合（零长）
        val allSame = polyline(
            listOf(Point2D(5f, 5f), Point2D(5f, 5f), Point2D(5f, 5f)),
            isClosed = true
        )
        assertFalse(OffsetOps.isOffsettable(allSame))
        assertNull(OffsetOps.offsetBy(allSame, Point2D(50f, 20f), 10f))
        // 少于 2 点
        val single = polyline(listOf(Point2D(5f, 5f)))
        assertFalse(OffsetOps.isOffsettable(single))
        assertNull(OffsetOps.offsetBy(single, Point2D(50f, 20f), 10f))
        val empty = polyline(emptyList())
        assertFalse(OffsetOps.isOffsettable(empty))
        assertNull(OffsetOps.offsetBy(empty, Point2D(50f, 20f), 10f))
    }

    @Test
    fun polylineSegmentCountLimitIsEnforcedAfterNormalize() {
        val limit = PolylineOffset.MAX_OFFSET_SEGMENTS
        assertEquals(512, limit)
        // 开放 n 点 = n−1 段：513 点 = 512 段（边界允许），514 点 = 513 段（拒绝）
        val openAtLimit = polyline(List(limit + 1) { i -> Point2D(i * 2f, 0f) })
        assertTrue(OffsetOps.isOffsettable(openAtLimit))
        val openOver = polyline(List(limit + 2) { i -> Point2D(i * 2f, 0f) })
        assertFalse(OffsetOps.isOffsettable(openOver))
        assertNull(OffsetOps.offsetBy(openOver, Point2D(10f, 20f), 5f))
        // 闭合 n 点 = n 段：512 点 = 512 段（边界允许），513 点 = 513 段（拒绝）
        fun sawtooth(n: Int) = List(n) { i -> Point2D(i * 2f, (i % 2) * 5f) }
        val closedAtLimit = polyline(sawtooth(limit), isClosed = true)
        assertTrue(OffsetOps.isOffsettable(closedAtLimit))
        val closedOver = polyline(sawtooth(limit + 1), isClosed = true)
        assertFalse(OffsetOps.isOffsettable(closedOver))
        assertNull(OffsetOps.offsetBy(closedOver, Point2D(10f, 20f), 5f))
        // 规范化去重末点后段数才作数：512 个唯一顶点 + 重复首点收口 = 闭合 512 段（允许）
        val dupEnd = polyline(sawtooth(limit) + Point2D(0f, 0f), isClosed = true)
        assertTrue(OffsetOps.isOffsettable(dupEnd))
    }

    @Test
    fun polylineOffsetByReturnsPolylineAndPreservesStyleAndClosedness() {
        val open = polyline(
            listOf(Point2D(0f, 0f), Point2D(60f, 0f), Point2D(60f, 40f)),
            bulges = listOf(0f, 0f, 0f)
        )
        val outOpen = OffsetOps.offsetBy(open, Point2D(30f, 20f), 10f)
        assertNotNull(outOpen)
        assertTrue(outOpen is DrawingPrimitive.PolylinePrimitive)
        val outP = outOpen as DrawingPrimitive.PolylinePrimitive
        assertFalse(outP.isClosed)
        assertEquals(styleColor, outP.color)
        assertEquals(3.5f, outP.strokeWidth, 1e-5f)
        assertEquals(9, outP.layerId)
        assertEquals(styleLine, outP.lineStyle)
        assertEquals(1.75f, outP.lineScaleFactor, 1e-5f)
        // 源对象不被改动
        assertFalse(open.isClosed)
        assertEquals(3, open.vertices.size)
        assertEquals(listOf(0f, 0f, 0f), open.bulges)

        val closed = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 80f), Point2D(0f, 80f)),
            isClosed = true
        )
        val outClosed = OffsetOps.offsetBy(closed, Point2D(50f, 40f), 10f)
        assertNotNull(outClosed)
        assertTrue(outClosed is DrawingPrimitive.PolylinePrimitive)
        val outC = outClosed as DrawingPrimitive.PolylinePrimitive
        assertTrue(outC.isClosed)
        assertEquals(styleColor, outC.color)
        assertEquals(3.5f, outC.strokeWidth, 1e-5f)
        assertEquals(9, outC.layerId)
        assertEquals(styleLine, outC.lineStyle)
        assertEquals(1.75f, outC.lineScaleFactor, 1e-5f)
    }

    @Test
    fun polylineOffsetRejectsInvalidDistanceAndTap() {
        val open = polyline(listOf(Point2D(0f, 0f), Point2D(60f, 0f), Point2D(60f, 40f)))
        assertNull(OffsetOps.offsetBy(open, Point2D(30f, 20f), 0f))
        assertNull(OffsetOps.offsetBy(open, Point2D(30f, 20f), -10f))
        assertNull(OffsetOps.offsetBy(open, Point2D(30f, 20f), Float.NaN))
        assertNull(OffsetOps.offsetBy(open, Point2D(30f, 20f), Float.POSITIVE_INFINITY))
        assertNull(OffsetOps.offsetBy(open, Point2D(Float.NaN, 20f), 10f))
        assertNull(OffsetOps.offsetBy(open, Point2D(30f, Float.POSITIVE_INFINITY), 10f))
    }

    // ─── 可偏移判定 / 不支持类型 ───

    @Test
    fun isOffsettableTrueForSupportedTypes() {
        assertTrue(OffsetOps.isOffsettable(line(0f, 0f, 100f, 0f)))
        assertTrue(OffsetOps.isOffsettable(circle(0f, 0f, 30f)))
        assertTrue(OffsetOps.isOffsettable(arc(0f, 0f, 30f)))
        assertTrue(OffsetOps.isOffsettable(rect(0f, 0f, 100f, 50f)))
        assertTrue(OffsetOps.isOffsettable(rect(0f, 0f, 100f, 50f, rotation = 0.5f)))
    }

    @Test
    fun unsupportedTypesAreNotOffsettableAndReturnNull() {
        val ellipse = circle(0f, 0f, 0f, rx = 50f, ry = 20f)
        val ellipseArc = arc(0f, 0f, 50f, ry = 20f)
        val freehand = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(10f, 10f), Point2D(20f, 0f), Point2D(30f, 10f)),
            color = Color.Black, strokeWidth = 2f
        )
        val fill = DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f), Point2D(0f, 10f))),
            color = Color.Black, strokeWidth = 0f
        )
        val text = DrawingPrimitive.TextPrimitive(
            text = "A", x = 0f, y = 0f, color = Color.Black, strokeWidth = 2f
        )
        val number = DrawingPrimitive.NumberLabelPrimitive(
            value = 1, x = 0f, y = 0f, color = Color.Black, strokeWidth = 2f
        )
        val range = DrawingPrimitive.RangeLabelPrimitive(
            startValue = 1, endValue = 5, x = 0f, y = 0f, color = Color.Black, strokeWidth = 2f
        )
        val block = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "b1", x = 0f, y = 0f, color = Color.Black, strokeWidth = 2f
        )
        val unsupported = listOf<DrawingPrimitive>(ellipse, ellipseArc, freehand, fill, text, number, range, block)
        for (p in unsupported) {
            assertFalse("${p.typeName} 不应可偏移", OffsetOps.isOffsettable(p))
            assertNull(OffsetOps.offsetBy(p, Point2D(20f, 20f), 10f))
        }
    }

    // ─── 样式保留 / isFinite ───

    @Test
    fun offsetPreservesStyleFieldsForAllSupportedTypes() {
        val results = listOf(
            OffsetOps.offsetBy(line(0f, 0f, 100f, 0f), Point2D(50f, 20f), 10f),
            OffsetOps.offsetBy(circle(0f, 0f, 30f), Point2D(60f, 0f), 10f),
            OffsetOps.offsetBy(arc(0f, 0f, 30f), Point2D(60f, 0f), 10f),
            OffsetOps.offsetBy(rect(0f, 0f, 100f, 50f), Point2D(50f, 100f), 10f),
            OffsetOps.offsetBy(
                polyline(listOf(Point2D(0f, 0f), Point2D(60f, 0f), Point2D(60f, 40f))),
                Point2D(30f, -20f), 10f
            )
        )
        for (r in results) {
            assertNotNull(r)
            r!!
            assertEquals(styleColor, r.color)
            assertEquals(3.5f, r.strokeWidth, 1e-5f)
            assertEquals(9, r.layerId)
            assertEquals(styleLine, r.lineStyle)
            assertEquals(1.75f, r.lineScaleFactor, 1e-5f)
        }
    }

    @Test
    fun nonFiniteInputsReturnNull() {
        assertNull(OffsetOps.offsetBy(line(0f, 0f, Float.NaN, 0f), Point2D(10f, 10f), 5f))
        assertNull(OffsetOps.offsetBy(line(0f, 0f, 100f, 0f), Point2D(Float.POSITIVE_INFINITY, 0f), 5f))
        assertNull(OffsetOps.offsetBy(circle(0f, 0f, 30f), Point2D(60f, 0f), Float.POSITIVE_INFINITY))
        assertNull(OffsetOps.offsetBy(circle(Float.NaN, 0f, 30f), Point2D(60f, 0f), 5f))
        assertNull(OffsetOps.offsetBy(arc(0f, 0f, Float.NaN), Point2D(60f, 0f), 5f))
        assertNull(OffsetOps.offsetBy(arc(0f, 0f, 30f, rotation = Float.NaN), Point2D(60f, 0f), 5f))
        val badRect = DrawingPrimitive.RectanglePrimitive(
            corners = listOf(Point2D(0f, 0f), Point2D(Float.NaN, 0f), Point2D(10f, 10f), Point2D(0f, 10f)),
            rotation = 0f, color = Color.Black, strokeWidth = 1f
        )
        assertNull(OffsetOps.offsetBy(badRect, Point2D(5f, 5f), 5f))
    }
}
