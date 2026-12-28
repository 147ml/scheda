package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import com.scheda.app.export.DxfReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 轮廓采样点列整理（合并并集后的核心纯函数）单测：
 * 密集采样点 → 折线顶点 + 尖角集合；直线中间点剔除、曲线采样点保留、拐角还原与退化输入。
 */
class ContourSimplifyTest {

    /** 图 1 那种两矩形并集的 8 顶点轮廓：4 横 4 竖、6 凸 2 凹（按顺时针给出顶点）。 */
    private val eightCornerUnion = listOf(
        Point2D(0f, 0f),
        Point2D(100f, 0f),
        Point2D(100f, 50f),
        Point2D(70f, 50f),
        Point2D(70f, 100f),
        Point2D(30f, 100f),
        Point2D(30f, 50f),
        Point2D(0f, 50f)
    )

    /** 沿闭合多边形周长等距采样，模拟 PathMeasure 的密集采样点列。 */
    private fun samplePolygon(vertices: List<Point2D>, step: Float, startOffset: Float = 0f): List<Point2D> {
        val n = vertices.size
        val lens = FloatArray(n)
        var total = 0f
        for (i in 0 until n) {
            val a = vertices[i]
            val b = vertices[(i + 1) % n]
            val dx = b.x - a.x
            val dy = b.y - a.y
            lens[i] = sqrt(dx * dx + dy * dy)
            total += lens[i]
        }
        val out = ArrayList<Point2D>()
        var d = startOffset
        while (d < total) {
            var rem = d
            var i = 0
            while (i < n - 1 && rem >= lens[i]) {
                rem -= lens[i]
                i++
            }
            val a = vertices[i]
            val b = vertices[(i + 1) % n]
            val t = if (lens[i] <= 0f) 0f else (rem / lens[i]).coerceIn(0f, 1f)
            out.add(Point2D(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
            d += step
        }
        return out
    }

    private fun assertEightCorners(samples: List<Point2D>, label: String) {
        val res = simplifyContour(samples)
        assertEquals("$label：顶点数应为 8", 8, res.points.size)
        assertEquals("$label：8 个顶点都应是尖角", (0 until 8).toSet(), res.sharpCorners)
        // 每个期望拐点都应有一个输出顶点与之重合（顺序允许循环移位）
        var matched = 0
        for (v in eightCornerUnion) {
            val hit = res.points.any { p -> abs(p.x - v.x) <= 0.05f && abs(p.y - v.y) <= 0.05f }
            if (hit) matched++
        }
        assertEquals("$label：8 个直角拐点都应被还原", 8, matched)
        // 每条边都应水平或竖直（4 横 4 竖）
        var horiz = 0
        var vert = 0
        for (i in res.points.indices) {
            val a = res.points[i]
            val b = res.points[(i + 1) % res.points.size]
            if (abs(a.y - b.y) <= 0.05f && abs(a.x - b.x) > 1f) horiz++
            else if (abs(a.x - b.x) <= 0.05f && abs(a.y - b.y) > 1f) vert++
        }
        assertEquals("$label：应有 4 条横边", 4, horiz)
        assertEquals("$label：应有 4 条竖边", 4, vert)
    }

    @Test
    fun eightVertexUnionCornersAlignedWithSamples() {
        // 拐角恰好落在采样点上（采样步长 0.5，周长 400）
        val samples = samplePolygon(eightCornerUnion, step = 0.5f, startOffset = 0f)
        assertTrue(samples.size >= 700)
        assertEightCorners(samples, "拐角对齐采样点")
    }

    @Test
    fun eightVertexUnionCornersStraddledBySamples() {
        // 步长/初相位故意让拐角夹在两个采样点之间（真实 PathMeasure 的典型情况）
        val samples = samplePolygon(eightCornerUnion, step = 0.71f, startOffset = 0.31f)
        assertTrue(samples.size >= 500)
        assertEightCorners(samples, "拐角跨采样点")
    }

    @Test
    fun straightInteriorPointsRemovedAndCurveSamplesKept() {
        // 1) 直线段：密采样矩形 → 只剩 4 个拐角，中间共线点全部剔除
        val rect = listOf(
            Point2D(-60f, -40f), Point2D(60f, -40f),
            Point2D(60f, 40f), Point2D(-60f, 40f)
        )
        val rectSamples = samplePolygon(rect, step = 0.5f, startOffset = 0.13f)
        val rectRes = simplifyContour(rectSamples)
        assertEquals(4, rectRes.points.size)
        assertEquals((0 until 4).toSet(), rectRes.sharpCorners)

        // 2) D 形轮廓：底边是直线（长 200），上半部是半径 100 的半圆弧（约 314 个采样点）
        val r = 100f
        val lineLen = 200f
        val total = lineLen + PI.toFloat() * r
        val dSamples = ArrayList<Point2D>()
        var d = 0.3f
        while (d < total) {
            if (d < lineLen) {
                dSamples.add(Point2D(-r + d, 0f))
            } else {
                val phi = (d - lineLen) / r
                dSamples.add(Point2D(r * cos(phi), r * sin(phi)))
            }
            d += 1f
        }
        val res = simplifyContour(dSamples)
        // 底边与圆弧的 2 个 90° 连接处是尖角
        assertEquals("直弧连接处应合并为 2 个尖角", 2, res.sharpCorners.size)
        for (idx in res.sharpCorners) {
            val p = res.points[idx]
            assertTrue("尖角应在底边端点附近: $p", abs(p.y) <= 0.5f && abs(abs(p.x) - r) <= 0.5f)
        }
        // 直线段内部采样点全部被剔除（不残留 y≈0 且 |x|<98 的中间顶点）
        assertTrue(
            "直线段中间点应剔除",
            res.points.none { abs(it.y) < 0.05f && abs(it.x) < r - 2f }
        )
        // 圆弧段采样点保留（约 314 个，拐角簇各吞掉 1~2 个后仍应 ≥300）
        val arcKept = res.points.count { it.y > 2f }
        assertTrue("圆弧段采样点应保留，实际 $arcKept", arcKept >= 300)
        // 圆弧上的点不进 sharpCorners
        assertTrue(
            "圆弧采样点不应标尖角",
            res.sharpCorners.all { res.points[it].y <= 0.5f }
        )
    }

    @Test
    fun rotatedRectangleContourKeepsFourRightAngles() {
        // 旋转矩形：边不再水平/竖直，检验任意角度拐角的直线交点还原
        val cx = 20f
        val cy = 30f
        val hw = 60f
        val hh = 25f
        val ang = 25.0 * PI / 180.0
        val c = cos(ang).toFloat()
        val s = sin(ang).toFloat()
        fun rot(lx: Float, ly: Float) = Point2D(cx + lx * c - ly * s, cy + lx * s + ly * c)
        val vertices = listOf(rot(-hw, -hh), rot(hw, -hh), rot(hw, hh), rot(-hw, hh))
        val samples = samplePolygon(vertices, step = 0.6f, startOffset = 0.17f)
        val res = simplifyContour(samples)
        assertEquals(4, res.points.size)
        assertEquals((0 until 4).toSet(), res.sharpCorners)
        for (v in vertices) {
            val hit = res.points.any { p -> abs(p.x - v.x) <= 0.05f && abs(p.y - v.y) <= 0.05f }
            assertTrue("旋转矩形顶点应还原: $v", hit)
        }
        // 相邻边应保持垂直（直角未被 Sampled 拐角抹成斜切）
        for (i in res.points.indices) {
            val a = res.points[i]
            val b = res.points[(i + 1) % res.points.size]
            val d = res.points[(i + 2) % res.points.size]
            val e1x = b.x - a.x
            val e1y = b.y - a.y
            val e2x = d.x - b.x
            val e2y = d.y - b.y
            val l1 = sqrt(e1x * e1x + e1y * e1y)
            val l2 = sqrt(e2x * e2x + e2y * e2y)
            assertTrue(l1 > 1f && l2 > 1f)
            assertTrue("旋转矩形相邻边应交 90°", abs(e1x * e2x + e1y * e2y) / (l1 * l2) < 1e-3f)
        }
    }

    private fun dist(a: Point2D, b: Point2D): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return sqrt(dx * dx + dy * dy)
    }

    /** 沿椭圆周长按 PathMeasure 同款步长（max(1, 周长/400)）等弧长采样。 */
    private fun sampleEllipseArcLength(
        rx: Float, ry: Float, phase: Float = 0.13f, cx: Float = 40f, cy: Float = -25f
    ): List<Point2D> {
        val m = 4000
        val dense = List(m + 1) { i ->
            val t = 2.0 * PI * i / m
            Point2D(cx + rx * cos(t).toFloat(), cy + ry * sin(t).toFloat())
        }
        val cum = FloatArray(m + 1)
        for (i in 1..m) {
            val dx = dense[i].x - dense[i - 1].x
            val dy = dense[i].y - dense[i - 1].y
            cum[i] = cum[i - 1] + sqrt(dx * dx + dy * dy)
        }
        val total = cum[m]
        val step = maxOf(1f, total / 400f)
        val out = ArrayList<Point2D>()
        var d = phase * step
        var j = 0
        while (d < total) {
            while (j < m - 1 && cum[j + 1] < d) j++
            val seg = cum[j + 1] - cum[j]
            val f = if (seg > 0f) ((d - cum[j]) / seg).coerceIn(0f, 1f) else 0f
            out.add(
                Point2D(
                    dense[j].x + (dense[j + 1].x - dense[j].x) * f,
                    dense[j].y + (dense[j + 1].y - dense[j].y) * f
                )
            )
            d += step
        }
        return out
    }

    @Test
    fun elongatedEllipseStaysSmoothWithoutFalseCorners() {
        // 复核发现的回归场景：细长椭圆尖端曲率高但不是拐角，平缓段转角小但不是直线。
        // 期望：不产生 sharpCorners、曲线采样点全部保留、输出点仍贴合原椭圆轮廓。
        for ((rx, ry) in listOf(100f to 25f, 100f to 20f, 100f to 10f, 100f to 5f)) {
            val samples = sampleEllipseArcLength(rx, ry)
            assertTrue("椭圆采样点应足够多", samples.size >= 350)
            val res = simplifyContour(samples)
            assertTrue("细长椭圆(${rx}x${ry})不应产生尖角", res.sharpCorners.isEmpty())
            assertEquals("曲线采样点应保留", samples.size, res.points.size)
            val maxDeviation = res.points.maxOf { p -> samples.minOf { q -> dist(p, q) } }
            assertTrue("输出点应贴合原椭圆，最大偏差 $maxDeviation", maxDeviation <= 0.5f)
        }
    }

    @Test
    fun shallowAnglesFoldStraightEdgesWithoutLeftoverVertices() {
        // 自由角度并集里常见的 30°/36°/45°/60° 浅拐角：跨采样点时容易在拐角旁漏掉共线点。
        // 不同初相位密集采样后都应恰好还原 N 个顶点、全部为尖角，直边上不残留共线顶点。
        for (n in listOf(12, 10, 8, 6)) {
            val radius = 120f
            val vertices = List(n) { i ->
                val a = 2.0 * PI * i / n
                Point2D(radius * cos(a).toFloat(), radius * sin(a).toFloat())
            }
            for (phase in listOf(0f, 0.13f, 0.27f, 0.41f, 0.58f, 0.77f, 0.91f)) {
                val samples = samplePolygon(vertices, step = 0.5f, startOffset = phase * 0.5f)
                val res = simplifyContour(samples)
                assertEquals("$n 边形 phase=$phase 顶点数", n, res.points.size)
                assertEquals("$n 边形 phase=$phase 应全部为尖角", (0 until n).toSet(), res.sharpCorners)
                for (v in vertices) {
                    val hit = res.points.any { p -> abs(p.x - v.x) <= 0.05f && abs(p.y - v.y) <= 0.05f }
                    assertTrue("$n 边形 phase=$phase 顶点应还原: $v", hit)
                }
            }
        }
    }

    @Test
    fun circleSamplesStaySmoothWithoutSharpCorners() {
        val radius = 80f
        val count = 400
        val circle = (0 until count).map { i ->
            val a = 2.0 * PI * i / count
            Point2D(12f + radius * cos(a).toFloat(), -7f + radius * sin(a).toFloat())
        }
        val res = simplifyContour(circle)
        assertEquals("圆的 400 个采样点应全部保留", count, res.points.size)
        assertTrue("圆不应产生尖角（保持 Catmull-Rom 平滑）", res.sharpCorners.isEmpty())
    }

    @Test
    fun nearDuplicatesAndDegenerateInputsDoNotCrash() {
        assertTrue(simplifyContour(emptyList()).points.isEmpty())
        assertEquals(1, simplifyContour(listOf(Point2D(1f, 2f))).points.size)
        assertEquals(2, simplifyContour(listOf(Point2D(0f, 0f), Point2D(10f, 0f))).points.size)
        // 全部重合
        val same = simplifyContour(List(10) { Point2D(5f, 5f) })
        assertEquals(1, same.points.size)
        assertTrue(same.sharpCorners.isEmpty())
        // 共线三点
        val collinear = simplifyContour(listOf(Point2D(0f, 0f), Point2D(1f, 0f), Point2D(2f, 0f)))
        assertTrue(collinear.points.isNotEmpty())
        // 非有限坐标被滤掉后仍能处理
        val noisy = simplifyContour(
            listOf(
                Point2D(Float.NaN, 0f),
                Point2D(0f, 0f),
                Point2D(Float.POSITIVE_INFINITY, 1f),
                Point2D(40f, 0f),
                Point2D(40f, 30f),
                Point2D(0f, 30f)
            )
        )
        assertTrue(noisy.points.isNotEmpty())

        // 方形密集采样 + 每个点贴近重复点 + 首尾近重复 → 仍应还原成 4 个尖角
        val rect = listOf(
            Point2D(0f, 0f), Point2D(40f, 0f),
            Point2D(40f, 30f), Point2D(0f, 30f)
        )
        val dense = samplePolygon(rect, step = 0.5f, startOffset = 0.07f)
        val withDuplicates = ArrayList<Point2D>()
        for (p in dense) {
            withDuplicates.add(p)
            withDuplicates.add(Point2D(p.x + 1e-4f, p.y - 1e-4f))
        }
        withDuplicates.add(dense.first().let { Point2D(it.x + 2e-4f, it.y) })
        val res = simplifyContour(withDuplicates)
        assertEquals(4, res.points.size)
        assertEquals((0 until 4).toSet(), res.sharpCorners)
        // 所有点都相同/近重复的退化环
        val collapsed = simplifyContour(List(12) { i -> Point2D(3f + i * 1e-5f, 3f) })
        assertTrue(collapsed.points.size >= 1)
    }

    @Test
    fun mergeEligibilityMatchesClosedShapeRules() {
        val rect = DrawingPrimitive.RectanglePrimitive(
            corners = listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f), Point2D(0f, 10f)),
            color = Color.Black, strokeWidth = 2f
        )
        val circle = DrawingPrimitive.CirclePrimitive(
            centerX = 0f, centerY = 0f, endX = 10f, endY = 0f, rx = 10f, ry = 5f,
            color = Color.Black, strokeWidth = 2f
        )
        val closedFreehand = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(5f, 8f)),
            isClosed = true, color = Color.Black, strokeWidth = 2f
        )
        val openFreehand = closedFreehand.copy(isClosed = false)
        val twoPointClosed = closedFreehand.copy(points = listOf(Point2D(0f, 0f), Point2D(10f, 0f)))
        val line = DrawingPrimitive.LinePrimitive(
            0f, 0f, 10f, 0f, color = Color.Black, strokeWidth = 2f
        )
        val block = DrawingPrimitive.BlockRefPrimitive(
            blockDefId = "b1", x = 0f, y = 0f, color = Color.Black, strokeWidth = 2f
        )
        val text = DrawingPrimitive.TextPrimitive(
            text = "合", x = 0f, y = 0f, color = Color.Black, strokeWidth = 2f
        )
        assertTrue(isUnionMergeablePrimitive(rect))
        assertTrue(isUnionMergeablePrimitive(circle))
        assertTrue(isUnionMergeablePrimitive(closedFreehand))
        assertFalse(isUnionMergeablePrimitive(openFreehand))
        assertFalse(isUnionMergeablePrimitive(twoPointClosed))
        assertFalse(isUnionMergeablePrimitive(line))
        assertFalse(isUnionMergeablePrimitive(block))
        assertFalse(isUnionMergeablePrimitive(text))
        assertFalse(isUnionMergeablePrimitive(null))
    }

    @Test
    fun closedFreehandHandlesFlaggedAndGeometricallyClosedLoops() {
        val square = listOf(
            Point2D(0f, 0f), Point2D(40f, 0f), Point2D(40f, 30f), Point2D(0f, 30f)
        )
        // 显式 isClosed 的闭合手绘
        val flagged = DrawingPrimitive.FreehandPath(
            points = square, isClosed = true, color = Color.Black, strokeWidth = 2f
        )
        assertTrue(isClosedFreehandPath(flagged))
        assertTrue(isUnionMergeablePrimitive(flagged))

        // 手绘工具画出的闭合环不会置 isClosed=true，首尾点在容差内（含完全重合）都应按闭合手绘对待
        val loopExact = DrawingPrimitive.FreehandPath(
            points = square + Point2D(0f, 0f), isClosed = false, color = Color.Black, strokeWidth = 2f
        )
        val loopNear = DrawingPrimitive.FreehandPath(
            points = square + Point2D(0.4f, -0.3f), isClosed = false, color = Color.Black, strokeWidth = 2f
        )
        assertTrue(isClosedFreehandPath(loopExact))
        assertTrue(isClosedFreehandPath(loopNear))
        assertTrue(isUnionMergeablePrimitive(loopExact))
        assertTrue(isUnionMergeablePrimitive(loopNear))

        // 普通开口手绘（C 形，两端相距远）不能误判为闭合
        val openC = DrawingPrimitive.FreehandPath(
            points = square, isClosed = false, color = Color.Black, strokeWidth = 2f
        )
        assertFalse(isClosedFreehandPath(openC))
        assertFalse(isUnionMergeablePrimitive(openC))

        // 大尺寸图形：收口容差随包围盒对角线放大，但开口缺口仍明显大于容差
        val bigLoop = DrawingPrimitive.FreehandPath(
            points = square.map { Point2D(it.x * 20f, it.y * 20f) } + Point2D(4f, 2f),
            isClosed = false, color = Color.Black, strokeWidth = 2f
        )
        val bigOpen = DrawingPrimitive.FreehandPath(
            points = square.map { Point2D(it.x * 20f, it.y * 20f) },
            isClosed = false, color = Color.Black, strokeWidth = 2f
        )
        assertTrue(isClosedFreehandPath(bigLoop))
        assertFalse(isClosedFreehandPath(bigOpen))

        // 不足 3 点/退化重合点不算闭合图形
        val two = DrawingPrimitive.FreehandPath(
            points = listOf(Point2D(0f, 0f), Point2D(10f, 0f)),
            isClosed = false, color = Color.Black, strokeWidth = 2f
        )
        val degenerate = DrawingPrimitive.FreehandPath(
            points = List(5) { Point2D(3f, 3f) },
            isClosed = false, color = Color.Black, strokeWidth = 2f
        )
        assertFalse(isClosedFreehandPath(two))
        assertFalse(isClosedFreehandPath(degenerate))

        // 闭合边也要参与点选距离：闭合手绘点左边（闭合边）能选中，开口 C 形不能
        val leftMid = Point2D(-5f, 15f)
        val closedDist = closedFreehandHitDistance(flagged, leftMid)
        val openDist = closedFreehandHitDistance(openC, leftMid)
        assertEquals(5f, closedDist, 0.01f)
        assertTrue("开口手绘不应把闭合边算进点选距离", openDist > 10f)
    }

    @Test
    fun fillRegionPrimitiveIsMergeableOnlyWithValidContours() {
        val squareRing = listOf(
            Point2D(0f, 0f), Point2D(20f, 0f), Point2D(20f, 20f), Point2D(0f, 20f)
        )
        val fill = DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(squareRing), color = Color.Red
        )
        val emptyFill = DrawingPrimitive.FillRegionPrimitive(
            contours = emptyList(), color = Color.Red
        )
        val shortRingFill = DrawingPrimitive.FillRegionPrimitive(
            contours = listOf(listOf(Point2D(0f, 0f), Point2D(1f, 0f))), color = Color.Red
        )
        assertTrue(isUnionMergeablePrimitive(fill))
        assertFalse(isUnionMergeablePrimitive(emptyFill))
        assertFalse(isUnionMergeablePrimitive(shortRingFill))
    }

    @Test
    fun polylinePrimitiveIsMergeableOnlyWhenClosedWithAtLeastThreeVertices() {
        val square = listOf(
            Point2D(0f, 0f), Point2D(40f, 0f), Point2D(40f, 30f), Point2D(0f, 30f)
        )
        val closed4 = DrawingPrimitive.PolylinePrimitive(
            vertices = square, isClosed = true, color = Color.Black, strokeWidth = 2f
        )
        val closed3 = closed4.copy(vertices = square.take(3))
        val open4 = closed4.copy(isClosed = false)
        val open3 = closed4.copy(vertices = square.take(3), isClosed = false)
        // isClosed=true 但顶点不足 3 个（无法构成闭合轮廓）→ 不可合并
        val closed2 = closed4.copy(vertices = square.take(2), isClosed = true)
        assertTrue(isUnionMergeablePrimitive(closed4))
        assertTrue(isUnionMergeablePrimitive(closed3))
        assertFalse(isUnionMergeablePrimitive(open4))
        assertFalse(isUnionMergeablePrimitive(open3))
        assertFalse(isUnionMergeablePrimitive(closed2))
        assertFalse(isUnionMergeablePrimitive(null))
    }

    /** 按 DxfReader 的文本格式拼一个最小 DXF（仅 ENTITIES 段）。 */
    private fun dxfBody(entity: String): String = """
        0
        SECTION
        2
        ENTITIES
        ${entity.trimIndent()}
        0
        ENDSEC
        0
        EOF
    """.trimIndent()

    @Test
    fun dxfImportedClosedShapesAreRecognizedAsMergeable() {
        // 1) 带闭合标志的 LWPOLYLINE → PolylinePrimitive(isClosed=true)
        val closedLw = dxfBody(
            """
            0
            LWPOLYLINE
            8
            0
            90
            4
            70
            1
            10
            0
            20
            0
            10
            10
            20
            0
            10
            10
            20
            10
            10
            0
            20
            10
            """
        )
        val p1 = DxfReader.parse(closedLw).single() as DrawingPrimitive.PolylinePrimitive
        assertTrue(p1.isClosed)
        assertEquals(4, p1.vertices.size)
        assertTrue(isUnionMergeablePrimitive(p1))

        // 2) 未置闭合标志但首尾点重复的 DXF 多段线 → 导入规范化去重末点并置 isClosed=true
        val repeatedEnd = dxfBody(
            """
            0
            LWPOLYLINE
            8
            0
            90
            5
            70
            0
            10
            0
            20
            0
            10
            10
            20
            0
            10
            10
            20
            10
            10
            0
            20
            10
            10
            0
            20
            0
            """
        )
        val p2 = DxfReader.parse(repeatedEnd).single() as DrawingPrimitive.PolylinePrimitive
        assertTrue(p2.isClosed)
        assertEquals(4, p2.vertices.size)
        assertTrue(isUnionMergeablePrimitive(p2))

        // 3) 满圆 ARC（0→360）→ 折算 CirclePrimitive，仍是可合并的闭合图形
        val fullArc = dxfBody(
            """
            0
            ARC
            8
            0
            10
            0
            20
            0
            40
            30
            50
            0
            51
            360
            """
        )
        val p3 = DxfReader.parse(fullArc).single() as DrawingPrimitive.CirclePrimitive
        assertEquals(30f, p3.radiusX, 1e-4f)
        assertEquals(30f, p3.radiusY, 1e-4f)
        assertTrue(isUnionMergeablePrimitive(p3))

        // 4) DXF 圆 → CirclePrimitive 仍可合并
        val circle = dxfBody(
            """
            0
            CIRCLE
            8
            0
            10
            0
            20
            0
            40
            25
            """
        )
        val p4 = DxfReader.parse(circle).single() as DrawingPrimitive.CirclePrimitive
        assertTrue(isUnionMergeablePrimitive(p4))
    }

    @Test
    fun mergedResultStaysClosedAndCanMergeAgain() {
        // 模拟 ViewModel.mergeSelectedShapes 的产物：simplifyContour 点列 + isClosed=true + sharpCorners
        val simplified = simplifyContour(samplePolygon(eightCornerUnion, step = 0.71f, startOffset = 0.31f))
        val merged = DrawingPrimitive.FreehandPath(
            points = simplified.points,
            isClosed = true,
            color = Color.Black,
            strokeWidth = 2f,
            sharpCorners = simplified.sharpCorners
        )
        assertEquals(8, merged.points.size)
        assertTrue(merged.isClosed)
        // 合并结果再次参与合并 / 被填充工具按闭合图元对待：共用闭合判定
        assertTrue(isClosedFreehandPath(merged))
        assertTrue(isUnionMergeablePrimitive(merged))
        // 点合并结果的首尾闭合边上任意一点都能命中（距离 0）
        val closingMid = Point2D(
            (merged.points.first().x + merged.points.last().x) / 2f,
            (merged.points.first().y + merged.points.last().y) / 2f
        )
        assertEquals(0f, closedFreehandHitDistance(merged, closingMid), 0.01f)

        // 曲线类（圆/椭圆）合并结果的点列也保持闭合可再次合并
        val ellipseMerged = DrawingPrimitive.FreehandPath(
            points = simplifyContour(sampleEllipseArcLength(100f, 20f)).points,
            isClosed = true,
            color = Color.Black,
            strokeWidth = 2f
        )
        assertTrue(ellipseMerged.points.size >= 3)
        assertTrue(isUnionMergeablePrimitive(ellipseMerged))
    }

    @Test
    fun ellipseCubicOutlineMatchesRotatedEllipseGeometry() {
        val cx = 20f
        val cy = -15f
        val rx = 100f
        val ry = 30f
        val rot = 0.6f
        val outline = ellipseCubicOutline(cx, cy, rx, ry, rot)
        assertEquals(4, outline.segments.size)
        // 四段首尾相接并闭合回起点
        var prev = outline.start
        for (seg in outline.segments) {
            assertTrue(seg.end.x.isFinite() && seg.end.y.isFinite())
            prev = seg.end
        }
        assertTrue(abs(prev.x - outline.start.x) < 1e-3f)
        assertTrue(abs(prev.y - outline.start.y) < 1e-3f)
        // 起点/各段终点应在旋转后的椭圆上；贝塞尔内部采样点贴合椭圆
        val cr = cos(rot)
        val sr = sin(rot)
        fun implicitError(p: Point2D): Float {
            val dx = p.x - cx
            val dy = p.y - cy
            val lx = dx * cr + dy * sr
            val ly = -dx * sr + dy * cr
            return abs((lx * lx) / (rx * rx) + (ly * ly) / (ry * ry) - 1f)
        }
        assertTrue(implicitError(outline.start) < 1e-3f)
        var p0 = outline.start
        for (seg in outline.segments) {
            assertTrue("段终点应在椭圆上", implicitError(seg.end) < 1e-3f)
            for (t in listOf(0.25f, 0.5f, 0.75f)) {
                val u = 1f - t
                val bx = u * u * u * p0.x + 3f * u * u * t * seg.c1.x + 3f * u * t * t * seg.c2.x + t * t * t * seg.end.x
                val by = u * u * u * p0.y + 3f * u * u * t * seg.c1.y + 3f * u * t * t * seg.c2.y + t * t * t * seg.end.y
                assertTrue("贝塞尔采样点应贴合椭圆", implicitError(Point2D(bx, by)) < 2e-3f)
            }
            p0 = seg.end
        }
        // 起点切线方向：屏幕 (rx,0) 处顺时针朝 +y（旋转后为 (-sin, cos) 方向）
        val tx = outline.segments[0].c1.x - outline.start.x
        val ty = outline.segments[0].c1.y - outline.start.y
        assertTrue("椭圆轮廓应保持顺时针绕向", tx * (-sr) + ty * cr > 0f)
    }

    /**
     * 按实测样例还原的 12 顶点并集轮廓（线宽 20，右侧两条竖边相距约 31.4 世界单位，
     * 而 400 点上限下采样步长约 20.8，中间短边只有 1~2 个采样点）。
     */
    private fun screenshotUnion(shortStepPx: Float = 11f): List<Point2D> {
        val sc = 20f / 7f
        val xRight = 657f
        val xInner = xRight - shortStepPx
        val raw = listOf(
            Point2D(68f, 572f), Point2D(380f, 572f), Point2D(380f, 707f),
            Point2D(xRight, 707f), Point2D(xRight, 1002f), Point2D(xInner, 1002f),
            Point2D(xInner, 1440f), Point2D(280f, 1440f), Point2D(280f, 1002f),
            Point2D(244f, 1002f), Point2D(244f, 934f), Point2D(68f, 934f)
        )
        return raw.map { Point2D(it.x * sc, it.y * sc) }
    }

    @Test
    fun nearCoincidentEdgesShortStepRecoversTwoExactCornersNotSpike() {
        // 截图场景：两条几乎贴边的图形合并 → 并集右边界有一段很短的横向台阶（两个相近的直角拐角）。
        // 修复前两个拐角落进同一候选簇、外侧直线平行求交失败 → 拐角不进 sharpCorners，
        // Catmull-Rom 过冲成“细长尖刺”。期望：恰好 12 顶点、全部尖角、所有原顶点（含短边两端）精确还原。
        val base = screenshotUnion(shortStepPx = 11f)
        val total = base.indices.sumOf { i ->
            dist(base[i], base[(i + 1) % base.size]).toDouble()
        }.toFloat()
        val step = maxOf(1f, total / 400f)
        val shortEdge = dist(base[4], base[5])
        assertTrue("短边应只有约 1.5 个采样步长", shortEdge / step in 1.2f..1.9f)

        for (angle in listOf(0f, 0.45f)) {
            val c = cos(angle)
            val s = sin(angle)
            val vertices = base.map { Point2D(it.x * c - it.y * s, it.x * s + it.y * c) }
            for (phase in 0 until 24) {
                val samples = samplePolygon(vertices, step = step, startOffset = phase * step / 24f)
                for (rotation in listOf(0, 17, 137)) {
                    val rot = rotation % samples.size
                    val rotated = samples.drop(rot) + samples.take(rot)
                    val res = simplifyContour(rotated)
                    val tag = "angle=$angle phase=$phase rot=$rot"
                    assertEquals("$tag：顶点数应为 12", 12, res.points.size)
                    assertEquals("$tag：12 个顶点应全部为尖角", (0 until 12).toSet(), res.sharpCorners)
                    for (v in vertices) {
                        val hit = res.points.any { p -> dist(p, v) <= 0.05f }
                        assertTrue("$tag：拐点应精确还原 $v", hit)
                    }
                }
            }
        }
    }

    @Test
    fun ultraShortStepWithoutMidSampleStillMarksTransitionSharp() {
        // 边错开更小（短边短于一个采样步长，中间可能没有采样点）时，信息不足以精确还原短边两端，
        // 但也必须把过渡采样点标成尖角（全部 12 点 sharp、所有线段走直线），不能让 Catmull-Rom 长出尖刺。
        val base = screenshotUnion(shortStepPx = 4f)
        val total = base.indices.sumOf { i ->
            dist(base[i], base[(i + 1) % base.size]).toDouble()
        }.toFloat()
        val step = maxOf(1f, total / 400f)
        for (phase in 0 until 12) {
            val samples = samplePolygon(base, step = step, startOffset = phase * step / 12f)
            val res = simplifyContour(samples)
            assertEquals("phase=$phase 顶点数应为 12", 12, res.points.size)
            assertEquals("phase=$phase 过渡点也必须全部标尖角", (0 until 12).toSet(), res.sharpCorners)
        }
    }

    /** 沿密集折线（首尾相接，末点回到起点）按 PathMeasure 同款步长 max(1, 周长/400) 等弧长采样。 */
    private fun sampleDenseArcLength(dense: List<Point2D>, phase: Float): List<Point2D> {
        val cum = FloatArray(dense.size)
        for (i in 1 until dense.size) cum[i] = cum[i - 1] + dist(dense[i], dense[i - 1])
        val total = cum[dense.size - 1]
        val step = maxOf(1f, total / 400f)
        val out = ArrayList<Point2D>()
        var d = phase * step
        var j = 0
        while (d < total) {
            while (j < dense.size - 2 && cum[j + 1] < d) j++
            val seg = cum[j + 1] - cum[j]
            val f = if (seg > 0f) ((d - cum[j]) / seg).coerceIn(0f, 1f) else 0f
            out.add(
                Point2D(
                    dense[j].x + (dense[j + 1].x - dense[j].x) * f,
                    dense[j].y + (dense[j + 1].y - dense[j].y) * f
                )
            )
            d += step
        }
        return out
    }

    private fun perimeter(vertices: List<Point2D>): Float =
        vertices.indices.sumOf { i -> dist(vertices[i], vertices[(i + 1) % vertices.size]).toDouble() }.toFloat()

    /** 上宽下窄、左右略错开的两个竖长矩形并集（实测场景）；leftStep/rightStep 为下矩形相对上矩形左右缩进的像素。 */
    private fun stackedRectUnion(leftStep: Float, rightStep: Float): List<Point2D> {
        val sc = 20f / 7f   // 与线宽 20 的截图同比例换算到世界坐标
        return listOf(
            Point2D(190f, 677f), Point2D(473f, 677f), Point2D(473f, 1056f), Point2D(473f - rightStep, 1056f),
            Point2D(473f - rightStep, 1393f), Point2D(190f - leftStep, 1393f),
            Point2D(190f - leftStep, 1017f), Point2D(190f, 1017f)
        ).map { Point2D(it.x * sc, it.y * sc) }
    }

    private fun assertExactCornersAndCleanRendering(vertices: List<Point2D>, samples: List<Point2D>, tag: String) {
        val res = simplifyContour(samples)
        assertEquals("$tag：顶点数应为 8", 8, res.points.size)
        assertEquals("$tag：8 个顶点应全部为尖角", (0 until 8).toSet(), res.sharpCorners)
        for (v in vertices) {
            assertTrue("$tag：拐点应精确还原 $v", res.points.any { dist(it, v) <= 0.05f })
        }
        val deviation = maxDistanceToPolyline(
            renderClosedContour(res.points, res.sharpCorners), polygonSegments(vertices)
        )
        assertTrue("$tag：渲染轮廓应贴合并集多边形，最大偏差 $deviation", deviation <= 0.05f)
    }

    @Test
    fun offsetStackedRectanglesRecoverShortStepCornersForEverySamplingPhase() {
        // 上矩形 283×379、下矩形 253×376 上下叠放并有一小段重叠：并集一侧是约 3 个采样步长宽的台阶，
        // 另一侧约 9 个。台阶中段采样点的窗口转角常略低于候选阈值（截图相位下约 19.6°），把台阶两侧的两个直角
        // 拆成两个各盖住半边过渡区的候选簇：两个半簇单独拟合拐角都失败，整段被判平滑，再被渲染样条在长直边
        // 末端甩出两根沿直边方向的细长尖刺（截图左侧中上部的那两小段竖线）。
        // 期望：任意起点/相位/绕向下都恰好还原 8 个尖角顶点，且渲染轮廓贴合并集多边形。
        for ((leftStep, rightStep) in listOf(15f to 45f, 20f to 45f, 15f to 20f)) {
            val base = stackedRectUnion(leftStep, rightStep)
            val step = perimeter(base) / 400f
            assertTrue(
                "左侧台阶应只有约 3~4 个采样步长宽",
                dist(base[6], base[7]) / step in 2.5f..4.5f
            )
            for (angle in listOf(0.0, 0.45)) {
                val c = cos(angle).toFloat()
                val s = sin(angle).toFloat()
                val vertices = base.map { Point2D(it.x * c - it.y * s, it.x * s + it.y * c) }
                for (dir in listOf(1, -1)) {
                    for (sv in vertices.indices) {
                        // PathMeasure 的轮廓起点/绕向由并集路径决定，这里穷举起点顶点与两种绕向
                        val ordered = if (dir == 1) vertices.drop(sv) + vertices.take(sv)
                        else listOf(vertices[sv]) + vertices.take(sv).reversed() + vertices.drop(sv + 1).reversed()
                        for (ph in 0 until 24) {
                            val samples = samplePolygon(ordered, step, ph * step / 24f)
                            assertExactCornersAndCleanRendering(
                                vertices, samples, "L$leftStep R$rightStep angle=$angle dir=$dir sv=$sv phase=$ph"
                            )
                        }
                    }
                }
            }
        }
    }

    /** 胶囊轮廓：两条长 length 的直边 + 两端半径 radius 的半圆，返回首尾相接的密集折线。 */
    private fun stadiumOutline(length: Float, radius: Float): List<Point2D> {
        val out = ArrayList<Point2D>()
        val half = length / 2f
        for (i in 0..300) {
            val a = -PI / 2 + PI * i / 300
            out.add(Point2D(half + radius * cos(a).toFloat(), radius * sin(a).toFloat()))
        }
        for (i in 0..300) {
            val a = PI / 2 + PI * i / 300
            out.add(Point2D(-half + radius * cos(a).toFloat(), radius * sin(a).toFloat()))
        }
        out.add(out.first())
        return out
    }

    /** 圆角矩形轮廓（宽 w、高 h、圆角半径 r），返回首尾相接的密集折线。 */
    private fun roundedRectOutline(w: Float, h: Float, r: Float): List<Point2D> {
        val out = ArrayList<Point2D>()
        val hw = w / 2f
        val hh = h / 2f
        val centers = listOf(
            hw - r to -hh + r, hw - r to hh - r, -hw + r to hh - r, -hw + r to -hh + r
        )
        for ((k, center) in centers.withIndex()) {
            for (i in 0..100) {
                val a = -PI / 2 + k * PI / 2 + (PI / 2) * i / 100
                out.add(Point2D(center.first + r * cos(a).toFloat(), center.second + r * sin(a).toFloat()))
            }
        }
        out.add(out.first())
        return out
    }

    @Test
    fun tangentArcAfterLongStraightEdgeRendersWithoutSpike() {
        // 直边与圆弧相切处没有可识别的拐角（转角远低于候选阈值），这一段本就该保持平滑。
        // 但长直边被折叠后，端点是紧挨着远处顶点的平滑点：渲染样条把整条直边的长度当成切线幅度，
        // 在切点处沿直边方向甩出约直边长度 7% 的尖刺（圆接到矩形端头、圆角矩形合并都会出现）。
        // 期望：渲染轮廓贴合原曲线；相切处至多被标成直边端点，圆弧上不得出现尖角。
        val cases = listOf(
            Triple("胶囊 600×15（圆接到长矩形端头）", stadiumOutline(600f, 15f), 0.5f),
            Triple("胶囊 300×40", stadiumOutline(300f, 40f), 0.5f),
            Triple("圆角矩形 300×200 r=30", roundedRectOutline(300f, 200f, 30f), 0.5f),
            // 圆角半径只有约 3 个采样步长：按尖角简化属预期，偏差不应超过一个采样步长
            Triple("圆角矩形 300×200 r=8", roundedRectOutline(300f, 200f, 8f), 2.5f)
        )
        for ((label, dense, tolerance) in cases) {
            val segments = denseSegments(dense)
            for (ph in 0 until 12) {
                val samples = sampleDenseArcLength(dense, ph / 12f)
                val res = simplifyContour(samples)
                val deviation = maxDistanceToPolyline(
                    renderClosedContour(res.points, res.sharpCorners, 16), segments
                )
                assertTrue(
                    "$label phase=$ph：渲染轮廓应贴合原曲线，最大偏差 $deviation",
                    deviation <= tolerance
                )
                val maxSharp = if (label.startsWith("胶囊")) 4 else 8
                assertTrue(
                    "$label phase=$ph：圆弧上不应出现尖角，实际 ${res.sharpCorners.size} 个",
                    res.sharpCorners.size <= maxSharp
                )
            }
        }
    }
}
