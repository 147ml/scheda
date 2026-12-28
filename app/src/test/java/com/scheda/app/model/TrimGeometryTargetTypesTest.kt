package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TrimGeometry.isTrimTarget / isExtendableTarget 的图元类型分发单测。
 *
 * 口径：
 *  - TR（isTrimTarget）：Line / Rectangle / Circle / Arc / Freehand（开放或闭合）/
 *    多段线（开放或闭合、全直或含弧，解锁）为 true；
 *    Text / NumberLabel / RangeLabel / BlockRef / FillRegion 为 false（仅按图元类型判定）。
 *  - EX（isExtendableTarget）：Line / Arc / 开放 Freehand / 开放多段线（全直或含弧，解锁）为 true；
 *    闭合 Freehand（显式 isClosed=true、首尾收口、容差内近收口）、Rectangle、Circle、
 *    闭合多段线以及 Text / NumberLabel / RangeLabel / BlockRef / FillRegion 为 false。
 */
class TrimGeometryTargetTypesTest {

    private val ink = Color.Black

    // ─── 图元构造 ─────────────────────────────────────────

    private fun line() = DrawingPrimitive.LinePrimitive(
        startX = 0f, startY = 0f, endX = 100f, endY = 0f,
        color = ink, strokeWidth = 2f
    )

    private fun rect() = DrawingPrimitive.RectanglePrimitive(
        corners = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 50f), Point2D(0f, 50f)
        ),
        color = ink, strokeWidth = 2f
    )

    private fun circle() = DrawingPrimitive.CirclePrimitive(
        centerX = 0f, centerY = 0f, endX = 50f, endY = 0f,
        rx = 50f, ry = 30f,
        color = ink, strokeWidth = 2f
    )

    private fun arc() = DrawingPrimitive.ArcPrimitive(
        centerX = 0f, centerY = 0f, rx = 40f, ry = 40f,
        startAngle = 0f, sweepAngle = 1f,
        color = ink, strokeWidth = 2f
    )

    /** 开放手绘：3 个点，首尾相距 √(100²+50²)≈111.8，远超闭合容差。 */
    private val openPoints = listOf(
        Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f)
    )

    private fun freehandOpen() = DrawingPrimitive.FreehandPath(
        points = openPoints, isClosed = false, color = ink, strokeWidth = 2f
    )

    /** 显式 isClosed=true，但点列首尾并未收口（仅靠标志位闭合）。 */
    private fun freehandExplicitClosed() = DrawingPrimitive.FreehandPath(
        points = openPoints, isClosed = true, color = ink, strokeWidth = 2f
    )

    /** isClosed=false，但末点重复首点 (0,0)，靠几何收口闭合。 */
    private fun freehandClosedByEndpoints() = DrawingPrimitive.FreehandPath(
        points = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f),
            Point2D(0f, 50f), Point2D(0f, 0f)
        ),
        isClosed = false, color = ink, strokeWidth = 2f
    )

    private fun text() = DrawingPrimitive.TextPrimitive(
        text = "AB", x = 10f, y = 20f, color = ink, strokeWidth = 1f
    )

    private fun numberLabel() = DrawingPrimitive.NumberLabelPrimitive(
        value = 7, x = 10f, y = 20f, color = ink, strokeWidth = 2f
    )

    private fun rangeLabel() = DrawingPrimitive.RangeLabelPrimitive(
        startValue = 1, endValue = 9, x = 10f, y = 20f, color = ink
    )

    private fun blockRef() = DrawingPrimitive.BlockRefPrimitive(
        blockDefId = "b1", x = 10f, y = 20f, color = ink, strokeWidth = 2f
    )

    private fun fill() = DrawingPrimitive.FillRegionPrimitive(
        contours = listOf(
            listOf(
                Point2D(0f, 0f), Point2D(30f, 0f),
                Point2D(30f, 20f), Point2D(0f, 20f)
            )
        ),
        color = ink
    )

    private fun polylineOpen() = DrawingPrimitive.PolylinePrimitive(
        vertices = openPoints,
        isClosed = false,
        color = ink, strokeWidth = 2f
    )

    private fun polylineClosed() = DrawingPrimitive.PolylinePrimitive(
        vertices = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 50f), Point2D(0f, 50f)
        ),
        isClosed = true,
        color = ink, strokeWidth = 2f
    )

    private fun polylineArcOpen() = DrawingPrimitive.PolylinePrimitive(
        vertices = openPoints,
        bulges = listOf(0.5f, 0f, 0f),
        isClosed = false,
        color = ink, strokeWidth = 2f
    )

    private fun polylineArcClosed() = DrawingPrimitive.PolylinePrimitive(
        vertices = listOf(
            Point2D(0f, 0f), Point2D(100f, 0f),
            Point2D(100f, 50f), Point2D(0f, 50f)
        ),
        bulges = listOf(0f, 0f, 0f, 0.5f),
        isClosed = true,
        color = ink, strokeWidth = 2f
    )

    private fun polylineDegenerate() = DrawingPrimitive.PolylinePrimitive(
        vertices = listOf(Point2D(0f, 0f)),
        isClosed = false,
        color = ink, strokeWidth = 2f
    )

    // ─── TR：isTrimTarget ─────────────────────────────────

    @Test
    fun trimTargetAcceptsLineRectCircleArcAndAllFreehandKinds() {
        val cases = listOf(
            "LinePrimitive" to line(),
            "RectanglePrimitive" to rect(),
            "CirclePrimitive" to circle(),
            "ArcPrimitive" to arc(),
            "FreehandPath(open)" to freehandOpen(),
            "FreehandPath(isClosed=true)" to freehandExplicitClosed(),
            "FreehandPath(首尾收口)" to freehandClosedByEndpoints()
        )
        for ((name, primitive) in cases) {
            assertTrue("isTrimTarget($name) 应为 true", TrimGeometry.isTrimTarget(primitive))
        }
    }

    @Test
    fun trimTargetRejectsTextNumberRangeBlockRefAndFill() {
        val cases = listOf(
            "TextPrimitive" to text(),
            "NumberLabelPrimitive" to numberLabel(),
            "RangeLabelPrimitive" to rangeLabel(),
            "BlockRefPrimitive" to blockRef(),
            "FillRegionPrimitive" to fill()
        )
        for ((name, primitive) in cases) {
            assertFalse("isTrimTarget($name) 应为 false", TrimGeometry.isTrimTarget(primitive))
        }
    }

    // ─── EX：isExtendableTarget ──────────────────────────

    @Test
    fun extendableTargetAcceptsLineArcAndOpenFreehand() {
        val open = freehandOpen()
        assertFalse("前置：开放手绘不应被 isClosedFreehandPath 判为闭合", isClosedFreehandPath(open))
        val cases = listOf(
            "LinePrimitive" to line(),
            "ArcPrimitive" to arc(),
            "FreehandPath(open)" to open
        )
        for ((name, primitive) in cases) {
            assertTrue("isExtendableTarget($name) 应为 true", TrimGeometry.isExtendableTarget(primitive))
        }
    }

    @Test
    fun extendableTargetRejectsExplicitlyClosedFreehand() {
        // 同一组未收口顶点：isClosed=false 可延伸，isClosed=true（显式闭合）不可延伸。
        val open = freehandOpen()
        val explicitClosed = freehandExplicitClosed()
        assertFalse("前置：对照组 isClosed=false 且首尾未收口", isClosedFreehandPath(open))
        assertTrue("前置：显式闭合组 isClosed=true", explicitClosed.isClosed)
        assertTrue("同顶点的开放手绘应可延伸", TrimGeometry.isExtendableTarget(open))
        assertFalse("显式 isClosed=true 的手绘不可延伸", TrimGeometry.isExtendableTarget(explicitClosed))
    }

    @Test
    fun extendableTargetRejectsFreehandClosedByEndpoints() {
        val closed = freehandClosedByEndpoints()
        assertFalse("前置：未显式设 isClosed", closed.isClosed)
        assertTrue("前置：首尾收口应被判定为闭合", isClosedFreehandPath(closed))
        assertFalse("首尾收口闭合手绘不可延伸", TrimGeometry.isExtendableTarget(closed))
        assertTrue("首尾收口闭合手绘仍可修剪", TrimGeometry.isTrimTarget(closed))
    }

    @Test
    fun extendableTargetRejectsNearClosedFreehandWithinTolerance() {
        // 首尾仅差 (0.5, 0.5)（gap≈0.707），远小于对角线 2.5%（≈2.80）→ 容差内视为闭合。
        val nearClosed = DrawingPrimitive.FreehandPath(
            points = listOf(
                Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f),
                Point2D(0f, 50f), Point2D(0.5f, 0.5f)
            ),
            isClosed = false, color = ink, strokeWidth = 2f
        )
        assertFalse("前置：未显式设 isClosed", nearClosed.isClosed)
        assertTrue("前置：容差内近收口应判为闭合", isClosedFreehandPath(nearClosed))
        assertFalse("近收口闭合手绘不可延伸", TrimGeometry.isExtendableTarget(nearClosed))
        assertTrue("近收口闭合手绘仍可修剪", TrimGeometry.isTrimTarget(nearClosed))
    }

    @Test
    fun extendableTargetRejectsRectangleCircleAndNonGeometryTypes() {
        val cases = listOf(
            "RectanglePrimitive" to rect(),
            "CirclePrimitive" to circle(),
            "TextPrimitive" to text(),
            "NumberLabelPrimitive" to numberLabel(),
            "RangeLabelPrimitive" to rangeLabel(),
            "BlockRefPrimitive" to blockRef(),
            "FillRegionPrimitive" to fill()
        )
        for ((name, primitive) in cases) {
            assertFalse("isExtendableTarget($name) 应为 false", TrimGeometry.isExtendableTarget(primitive))
        }
    }

    // ─── 多段线（含弧段解锁）────────────────────

    @Test
    fun trimTargetAcceptsStraightAndArcOpenClosedPolyline() {
        assertTrue("开放全直段多段线可修剪", TrimGeometry.isTrimTarget(polylineOpen()))
        assertTrue("闭合全直段多段线可修剪", TrimGeometry.isTrimTarget(polylineClosed()))
        assertTrue("含弧段开放多段线可修剪", TrimGeometry.isTrimTarget(polylineArcOpen()))
        assertTrue("含弧段闭合多段线可修剪", TrimGeometry.isTrimTarget(polylineArcClosed()))
        assertFalse("单顶点退化多段线不可修剪", TrimGeometry.isTrimTarget(polylineDegenerate()))
    }

    @Test
    fun extendableTargetAcceptsOpenStraightAndArcPolylineOnly() {
        assertTrue("开放全直段多段线可延伸", TrimGeometry.isExtendableTarget(polylineOpen()))
        assertFalse("闭合全直段多段线不可延伸", TrimGeometry.isExtendableTarget(polylineClosed()))
        assertTrue("含弧段开放多段线可延伸", TrimGeometry.isExtendableTarget(polylineArcOpen()))
        assertFalse("含弧段闭合多段线不可延伸", TrimGeometry.isExtendableTarget(polylineArcClosed()))
        assertFalse("退化多段线不可延伸", TrimGeometry.isExtendableTarget(polylineDegenerate()))
    }
}
