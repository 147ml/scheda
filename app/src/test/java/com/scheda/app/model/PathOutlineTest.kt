package com.scheda.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 并集路径的精确几何 → FreehandPath 顶点（outlineToContour）：不经过采样再还原，
 * 直线端点就是精确顶点、尖角按几何事实判定，都不依赖采样相位。
 */
class PathOutlineTest {

    private fun polygonOutline(vertices: List<Point2D>): PathOutline =
        PathOutline(vertices.first(), vertices.drop(1).map { OutlinePiece.Line(it) })

    /** 圆心 (cx, cy)、半径 r，从角 a0 逆时针到 a1 的圆弧，升阶成一段三次贝塞尔（跨度 ≤ 90° 时误差可忽略）。 */
    private fun arc(cx: Float, cy: Float, r: Float, a0: Double, a1: Double): OutlinePiece.Curve {
        val k = 4.0 / 3.0 * tan((a1 - a0) / 4.0)
        val p0 = Point2D(cx + r * cos(a0).toFloat(), cy + r * sin(a0).toFloat())
        val p1 = Point2D(cx + r * cos(a1).toFloat(), cy + r * sin(a1).toFloat())
        return OutlinePiece.Curve(
            CubicSegment(
                c1 = Point2D(p0.x - (r * k * sin(a0)).toFloat(), p0.y + (r * k * cos(a0)).toFloat()),
                c2 = Point2D(p1.x + (r * k * sin(a1)).toFloat(), p1.y - (r * k * cos(a1)).toFloat()),
                end = p1
            )
        )
    }

    /** 实测样例里的并集：上矩形 283×379、下矩形 253×376，下矩形相对上矩形左侧缩进 leftStep、右侧缩进 rightStep。 */
    private fun stackedUnion(leftStep: Float, rightStep: Float) = listOf(
        Point2D(190f, 677f), Point2D(473f, 677f), Point2D(473f, 1056f), Point2D(473f - rightStep, 1056f),
        Point2D(473f - rightStep, 1393f), Point2D(190f - leftStep, 1393f),
        Point2D(190f - leftStep, 1017f), Point2D(190f, 1017f)
    )

    private fun assertPolygonContour(vertices: List<Point2D>, tag: String) {
        val res = outlineToContour(polygonOutline(vertices))
        assertNotNull("$tag：多边形轮廓不应退化", res)
        res!!
        assertEquals("$tag：顶点数", vertices.size, res.points.size)
        assertEquals("$tag：多边形顶点应全部为尖角", (0 until vertices.size).toSet(), res.sharpCorners)
        for (v in vertices) {
            assertTrue("$tag：顶点 $v 应原样保留", res.points.any { testDist(it, v) <= 1e-3f })
        }
        val deviation = contourDistance(res.points, res.sharpCorners, vertices)
        assertTrue("$tag：渲染轮廓应贴合多边形，最大偏差 $deviation", deviation <= 1e-3f)
    }

    /** 三次贝塞尔在参数 t 处切开（de Casteljau），返回前后两段；p0 是这段曲线的起点。 */
    private fun splitCubic(p0: Point2D, seg: CubicSegment, t: Float): Pair<CubicSegment, CubicSegment> {
        fun lerp(a: Point2D, b: Point2D) = Point2D(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
        val q0 = lerp(p0, seg.c1)
        val q1 = lerp(seg.c1, seg.c2)
        val q2 = lerp(seg.c2, seg.end)
        val r0 = lerp(q0, q1)
        val r1 = lerp(q1, q2)
        val s = lerp(r0, r1)
        return CubicSegment(q0, r0, s) to CubicSegment(r1, q2, seg.end)
    }

    /** conic（端点 p0、p2，控制点 p1，权重 w）二分 level 次成 2^level 段二次曲线，返回（控制点 → 终点）。 */
    private fun conicQuads(p0: Point2D, p1: Point2D, p2: Point2D, w: Float, level: Int, out: MutableList<Pair<Point2D, Point2D>>) {
        if (level == 0) {
            out.add(p1 to p2)
            return
        }
        // 有理贝塞尔的中点细分：两段子 conic 的控制点 s、u 与切分点 t 共线，所以相邻两段二次曲线切向连续
        val k = 1f + w
        val s = Point2D((p0.x + w * p1.x) / k, (p0.y + w * p1.y) / k)
        val t = Point2D((p0.x + 2f * w * p1.x + p2.x) / (2f * k), (p0.y + 2f * w * p1.y + p2.y) / (2f * k))
        val u = Point2D((w * p1.x + p2.x) / k, (w * p1.y + p2.y) / k)
        conicQuads(p0, s, t, k / 2f, level - 1, out)
        conicQuads(t, u, p2, k / 2f, level - 1, out)
    }

    /** 圆心 (cx, cy)、半径 r 的圆弧从角 a0 到 a1（跨度不超过 90°）：整段是一条 conic（权重 cos(Δ/2)，控制点在两端切线交点），二分 level 次。 */
    private fun arcQuads(cx: Float, cy: Float, r: Float, a0: Double, a1: Double, level: Int): List<Pair<Point2D, Point2D>> {
        val half = (a1 - a0) / 2.0
        val k = (1.0 / cos(half)).toFloat()
        val out = ArrayList<Pair<Point2D, Point2D>>()
        conicQuads(
            Point2D(cx + r * cos(a0).toFloat(), cy + r * sin(a0).toFloat()),
            Point2D(cx + r * k * cos(a0 + half).toFloat(), cy + r * k * sin(a0 + half).toFloat()),
            Point2D(cx + r * cos(a1).toFloat(), cy + r * sin(a1).toFloat()),
            cos(half).toFloat(), level, out
        )
        return out
    }

    @Test
    fun polygonOutlineKeepsExactVerticesWhateverTheStepWidth() {
        // 采样式管线里台阶不足一个采样步长时（约 5px）只能切角兜底；直接读取几何则多窄的台阶都是精确顶点
        assertPolygonContour(stackedUnion(15f, 45f), "截图台阶 15/45")
        assertPolygonContour(stackedUnion(20f, 20f), "台阶 20/20")
        assertPolygonContour(stackedUnion(0.5f, 2f), "亚像素台阶 0.5/2")
    }

    @Test
    fun tinyStepSurvivesAtLargeCanvasCoordinates() {
        // 画布坐标很大时 float 的最小分辨间隔也随之变大，但 0.5 的真实台阶不能被当成重复点合并掉
        val dx = 100000f
        val dy = -80000f
        assertPolygonContour(stackedUnion(0.5f, 2f).map { Point2D(it.x + dx, it.y + dy) }, "坐标 1e5 量级")
    }

    @Test
    fun collinearAndZeroLengthPiecesDoNotLeaveExtraVertices() {
        // 左侧没有错位时，下矩形左边与上矩形左边共线：中间的共线顶点和零长段都不应出现在结果里
        val vertices = stackedUnion(0f, 45f)
        val res = outlineToContour(polygonOutline(vertices))
        assertNotNull(res)
        res!!
        assertEquals(6, res.points.size)
        assertEquals((0 until 6).toSet(), res.sharpCorners)
        assertFalse("共线的中间顶点 (190,1017) 应被合并", res.points.any { abs(it.x - 190f) < 1e-3f && abs(it.y - 1017f) < 1e-3f })

        // 显式重复的顶点同样被丢弃
        val square = listOf(Point2D(0f, 0f), Point2D(40f, 0f), Point2D(40f, 0f), Point2D(40f, 30f), Point2D(0f, 30f))
        val dup = outlineToContour(polygonOutline(square))
        assertNotNull(dup)
        assertEquals(4, dup!!.points.size)
    }

    @Test
    fun circleOutlineIsSampledSmoothlyWithoutCorners() {
        val cx = 40f
        val cy = -25f
        val rx = 100f
        val ry = 30f
        val rot = 0.6f
        val o = ellipseCubicOutline(cx, cy, rx, ry, rot)
        val res = outlineToContour(PathOutline(o.start, o.segments.map { OutlinePiece.Curve(it) }))
        assertNotNull(res)
        res!!
        assertTrue("椭圆不应出现尖角", res.sharpCorners.isEmpty())
        assertTrue("采样点数应接近 400，实际 ${res.points.size}", res.points.size in 395..405)
        // 点应落在椭圆上
        val cr = cos(rot)
        val sr = sin(rot)
        for (p in res.points) {
            val dx = p.x - cx
            val dy = p.y - cy
            val lx = dx * cr + dy * sr
            val ly = -dx * sr + dy * cr
            assertTrue("采样点应贴合椭圆 $p", abs((lx * lx) / (rx * rx) + (ly * ly) / (ry * ry) - 1f) < 1e-3f)
        }
        // 画出来的曲线也应贴合椭圆的密集折线
        val dense = ArrayList<Point2D>()
        var prev = o.start
        dense.add(prev)
        for (seg in o.segments) {
            var p0 = prev
            for (k in 1..200) {
                val t = k / 200f
                val u = 1f - t
                dense.add(
                    Point2D(
                        u * u * u * p0.x + 3f * u * u * t * seg.c1.x + 3f * u * t * t * seg.c2.x + t * t * t * seg.end.x,
                        u * u * u * p0.y + 3f * u * u * t * seg.c1.y + 3f * u * t * t * seg.c2.y + t * t * t * seg.end.y
                    )
                )
            }
            prev = seg.end
        }
        val deviation = maxDistanceToPolyline(renderClosedContour(res.points, res.sharpCorners), denseSegments(dense))
        assertTrue("渲染曲线应贴合椭圆，最大偏差 $deviation", deviation <= 0.1f)
    }

    @Test
    fun straightEdgesEndAtSharpVerticesWhereTheyMeetTangentArcs() {
        // 圆接到长矩形端头：直边与半圆相切、没有真正的拐角，但直边必须在端点结束（保持直线）
        val length = 600f
        val r = 15f
        val h = length / 2
        val outline = PathOutline(
            Point2D(-h, -r),
            listOf(
                OutlinePiece.Line(Point2D(h, -r)),
                arc(h, 0f, r, -PI / 2, 0.0), arc(h, 0f, r, 0.0, PI / 2),
                OutlinePiece.Line(Point2D(-h, r)),
                arc(-h, 0f, r, PI / 2, PI), arc(-h, 0f, r, PI, 3 * PI / 2)
            )
        )
        val res = outlineToContour(outline)
        assertNotNull(res)
        res!!
        assertEquals("直边的 4 个端点应是尖角顶点", 4, res.sharpCorners.size)
        val expected = listOf(Point2D(-h, -r), Point2D(h, -r), Point2D(h, r), Point2D(-h, r))
        for (i in res.sharpCorners) {
            val p = res.points[i]
            assertTrue("尖角应是直边端点 $p", expected.any { testDist(it, p) <= 1e-3f })
        }
        // 其余点都在半圆上（不在直边上）
        for (i in res.points.indices) {
            if (i in res.sharpCorners) continue
            val p = res.points[i]
            val cx = if (p.x > 0f) h else -h
            assertTrue("平滑点应在半圆上 $p", abs(testDist(p, Point2D(cx, 0f)) - r) <= 0.05f)
        }
        val deviation = maxDistanceToPolyline(
            renderClosedContour(res.points, res.sharpCorners), denseSegments(capsuleReference(length, r))
        )
        assertTrue("渲染轮廓应贴合胶囊形，最大偏差 $deviation", deviation <= 0.3f)
    }

    @Test
    fun lineMeetingArcAtAnAngleFormsSharpCorners() {
        // D 形：底边直线与上半圆在两端成 90°，是真正的拐角
        val r = 100f
        val outline = PathOutline(
            Point2D(-r, 0f),
            listOf(OutlinePiece.Line(Point2D(r, 0f)), arc(0f, 0f, r, 0.0, PI / 2), arc(0f, 0f, r, PI / 2, PI))
        )
        val res = outlineToContour(outline)
        assertNotNull(res)
        res!!
        assertEquals("直弧连接处应是 2 个尖角", setOf(0, 1), res.sharpCorners)
        assertTrue(testDist(res.points[0], Point2D(-r, 0f)) <= 1e-3f)
        assertTrue(testDist(res.points[1], Point2D(r, 0f)) <= 1e-3f)
        // 两条相接的圆弧段之间平滑连续：只有这两个顶点，其余都是圆弧上的平滑采样点
        assertTrue("圆弧采样点数应在 245 附近，实际 ${res.points.size}", res.points.size in 243..247)
        val dense = ArrayList<Point2D>()
        for (k in 0..600) {
            val a = PI * k / 600
            dense.add(Point2D(r * cos(a).toFloat(), r * sin(a).toFloat()))
        }
        dense.add(dense.first())
        val deviation = maxDistanceToPolyline(renderClosedContour(res.points, res.sharpCorners), denseSegments(dense))
        assertTrue("渲染轮廓应贴合 D 形，最大偏差 $deviation", deviation <= 0.2f)
    }

    @Test
    fun curvesMeetingAtAnAngleFormASharpVertex() {
        // 两段圆弧首尾相接但方向折转 90°（两个相交圆的并集在交点处就是这样）：交点必须是尖角
        val r = 50f
        val outline = PathOutline(
            Point2D(0f, -r),
            listOf(
                arc(0f, 0f, r, -PI / 2, 0.0),          // (0,-r) → (r,0)，终点切向朝 +y
                arc(r, r, r, -PI / 2, 0.0),            // (r,0) → (2r,r)，起点切向朝 +x
                OutlinePiece.Line(Point2D(2f * r, -r))
            )
        )
        val res = outlineToContour(outline)
        assertNotNull(res)
        res!!
        assertEquals(4, res.sharpCorners.size)
        assertTrue(
            "圆弧交点 (r,0) 应是尖角顶点",
            res.sharpCorners.any { testDist(res.points[it], Point2D(r, 0f)) <= 1e-3f }
        )
    }

    @Test
    fun circleStickingOutOfARectangleKeepsCornersOnlyAtTheIntersections() {
        // 「圆 + 矩形」的并集按 Path.op 的输出结构：圆的四段三次曲线在交点处被切开，直线接到切出来的半段曲线上。
        // 交点和矩形角点是尖角；同一段椭圆曲线被切开的各部分之间切向连续，不能出顶点
        val o = ellipseCubicOutline(0f, 0f, 100f, 100f)
        val (headA, _) = splitCubic(o.start, o.segments[0], 0.6f)                  // (100,0) → 交点 A
        val a = headA.end
        val (headB, tailB) = splitCubic(o.segments[0].end, o.segments[1], 0.4f)    // → 交点 B → (-100,0)
        val b = headB.end
        val top = 150f
        val res = outlineToContour(
            PathOutline(
                o.start,
                listOf(
                    OutlinePiece.Curve(headA),
                    OutlinePiece.Line(Point2D(a.x, top)), OutlinePiece.Line(Point2D(b.x, top)), OutlinePiece.Line(b),
                    OutlinePiece.Curve(tailB), OutlinePiece.Curve(o.segments[2]), OutlinePiece.Curve(o.segments[3])
                )
            )
        )
        assertNotNull(res)
        res!!
        val corners = listOf(a, Point2D(a.x, top), Point2D(b.x, top), b)
        assertEquals("只在交点与矩形角点出尖角，实际尖角 ${res.sharpCorners}", 4, res.sharpCorners.size)
        for (i in res.sharpCorners) {
            assertTrue("尖角 ${res.points[i]} 应是交点或矩形角点", corners.any { testDist(it, res.points[i]) <= 1e-3f })
        }
        // 输出从「直线接到圆弧」的交点出发，其后是矩形的三条边，再沿圆弧绕回来
        assertTrue(testDist(res.points[0], a) <= 1e-3f)
        assertTrue(testDist(res.points[1], Point2D(a.x, top)) <= 1e-3f)
        assertTrue(testDist(res.points[3], b) <= 1e-3f)
        // 参考轮廓：矩形三条边 + 圆上从 B 沿椭圆轮廓的绕向（角度递增）绕过底部回到 A 的真实圆弧
        val aAng = atan2(a.y.toDouble(), a.x.toDouble())
        val bAng = atan2(b.y.toDouble(), b.x.toDouble())
        val dense = ArrayList<Point2D>()
        dense.add(a)
        dense.add(Point2D(a.x, top))
        dense.add(Point2D(b.x, top))
        dense.add(b)
        for (k in 0..400) {
            val ang = bAng + (2 * PI + aAng - bAng) * k / 400.0
            dense.add(Point2D(100f * cos(ang).toFloat(), 100f * sin(ang).toFloat()))
        }
        dense.add(a)
        val deviation = maxDistanceToPolyline(renderClosedContour(res.points, res.sharpCorners), denseSegments(dense))
        assertTrue("渲染轮廓应贴合「圆 + 矩形」的真实边界，最大偏差 $deviation", deviation <= 0.1f)
    }

    @Test
    fun quadraticPiecesPromoteToTheIdenticalCubic() {
        // 二次曲线升阶后的三次曲线与原二次曲线逐点重合：直接给三次曲线、给二次曲线，结果应完全相同
        val p0 = Point2D(3f, -4f)
        val q = Point2D(20f, 30f)
        val p2 = Point2D(40f, 2f)
        val cubic = quadraticToCubic(p0, q, p2)
        // 曲线中点：二次 = 1/4·p0 + 1/2·q + 1/4·p2；三次 = 1/8·p0 + 3/8·c1 + 3/8·c2 + 1/8·p2
        val quadMid = Point2D(0.25f * p0.x + 0.5f * q.x + 0.25f * p2.x, 0.25f * p0.y + 0.5f * q.y + 0.25f * p2.y)
        val cubicMid = Point2D(
            0.125f * p0.x + 0.375f * cubic.c1.x + 0.375f * cubic.c2.x + 0.125f * p2.x,
            0.125f * p0.y + 0.375f * cubic.c1.y + 0.375f * cubic.c2.y + 0.125f * p2.y
        )
        assertTrue("升阶不应改变曲线中点，偏差 ${testDist(quadMid, cubicMid)}", testDist(quadMid, cubicMid) <= 1e-3f)
        val viaQuad = outlineToContour(PathOutline(p0, listOf(OutlinePiece.Quadratic(q, p2), OutlinePiece.Line(p0))))
        val viaCubic = outlineToContour(PathOutline(p0, listOf(OutlinePiece.Curve(cubic), OutlinePiece.Line(p0))))
        assertNotNull(viaQuad)
        assertNotNull(viaCubic)
        assertEquals(viaCubic!!.points, viaQuad!!.points)
        assertEquals(viaCubic.sharpCorners, viaQuad.sharpCorners)
    }

    @Test
    fun circleMadeOfSubdividedQuadsIsSampledSmoothlyWithoutCorners() {
        // 保险路径：如果某个平台的路径迭代器把圆给出成「每 90° 一段 conic 再二分 3 次」的 32 段二次曲线，
        // 相邻两段在接点处切向相同，必须当作同一条曲线连续取点，不能在 32 个接点上都摆尖角
        val cx = 40f
        val cy = -25f
        val r = 100f
        val quads = (0 until 4).flatMap { arcQuads(cx, cy, r, it * PI / 2, (it + 1) * PI / 2, 3) }
        assertEquals(32, quads.size)
        val res = outlineToContour(
            PathOutline(Point2D(cx + r, cy), quads.map { OutlinePiece.Quadratic(it.first, it.second) })
        )
        assertNotNull(res)
        res!!
        assertTrue("细分后的圆不应出现尖角，实际 ${res.sharpCorners.size} 个", res.sharpCorners.isEmpty())
        assertTrue("采样点数应接近 400，实际 ${res.points.size}", res.points.size in 395..405)
        // 画出来的轮廓贴合这 32 段二次曲线本身
        val dense = ArrayList<Point2D>()
        dense.add(Point2D(cx + r, cy))
        for ((control, end) in quads) {
            val p0 = dense[dense.size - 1]
            for (k in 1..40) {
                val t = k / 40f
                val u = 1f - t
                dense.add(
                    Point2D(
                        u * u * p0.x + 2f * u * t * control.x + t * t * end.x,
                        u * u * p0.y + 2f * u * t * control.y + t * t * end.y
                    )
                )
            }
        }
        val deviation = maxDistanceToPolyline(renderClosedContour(res.points, res.sharpCorners), denseSegments(dense))
        assertTrue("渲染曲线应贴合路径里的 32 段二次曲线，最大偏差 $deviation", deviation <= 0.1f)
        // 与真正的圆只差 32 边形的弦高（约 0.5% × 半径），这是路径自身的精度
        val radial = res.points.maxOf { abs(testDist(it, Point2D(cx, cy)) - r) }
        assertTrue("采样点应贴近圆周，最大径向偏差 $radial", radial <= 0.5f)
    }

    @Test
    fun outlineThatDoesNotReturnToStartIsClosedWithAStraightLine() {
        val res = outlineToContour(
            PathOutline(Point2D(0f, 0f), listOf(OutlinePiece.Line(Point2D(40f, 0f)), OutlinePiece.Line(Point2D(40f, 30f))))
        )
        assertNotNull(res)
        assertEquals(3, res!!.points.size)
        assertEquals((0 until 3).toSet(), res.sharpCorners)
    }

    @Test
    fun degenerateOutlinesReturnNull() {
        assertNull(outlineToContour(PathOutline(Point2D(0f, 0f), emptyList())))
        // 所有段都是零长
        assertNull(
            outlineToContour(
                PathOutline(
                    Point2D(1f, 2f),
                    listOf(OutlinePiece.Line(Point2D(1f, 2f)), OutlinePiece.Line(Point2D(1f, 2f)))
                )
            )
        )
        // 只有两个顶点围不成面
        assertNull(
            outlineToContour(
                PathOutline(Point2D(0f, 0f), listOf(OutlinePiece.Line(Point2D(5f, 0f))))
            )
        )
        // 共线的三点没有面积
        assertNull(
            outlineToContour(
                PathOutline(
                    Point2D(0f, 0f),
                    listOf(OutlinePiece.Line(Point2D(5f, 0f)), OutlinePiece.Line(Point2D(9f, 0f)))
                )
            )
        )
        // 非有限坐标
        assertNull(
            outlineToContour(
                PathOutline(Point2D(Float.NaN, 0f), listOf(OutlinePiece.Line(Point2D(1f, 1f))))
            )
        )
    }

    @Test
    fun boundsCheckRejectsExtractionThatMissedGeometry() {
        val square = SimplifiedContour(
            listOf(Point2D(0f, 0f), Point2D(10f, 0f), Point2D(10f, 10f), Point2D(0f, 10f)), emptySet()
        )
        assertTrue(contoursMatchBounds(listOf(square), 0f, 0f, 10f, 10f))
        // 曲线极值可能落在采样点之间：允许尺度 0.1% 的误差
        assertTrue(contoursMatchBounds(listOf(square), -0.005f, -0.005f, 10.005f, 10.005f))
        // 漏掉一条轮廓或一段：差 5% 必须拒绝
        assertFalse(contoursMatchBounds(listOf(square), -0.5f, 0f, 10f, 10f))
        assertFalse(contoursMatchBounds(listOf(square), 0f, 0f, 10f, 10.5f))
        assertFalse(contoursMatchBounds(emptyList(), 0f, 0f, 1f, 1f))
        assertFalse(contoursMatchBounds(listOf(square), Float.NaN, 0f, 10f, 10f))
    }
}
