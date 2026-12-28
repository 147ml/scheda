package com.scheda.app.model

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直线端点吸附（LineSnap）的规则单测。
 *
 * 覆盖：边级投影 / 顶点级绝对优先 / 交点 / 共享端点 key 稳定 / 滞回 /
 * 圆（圆心 + 圆周）/ 旋转矩形角点 / 手绘抽稀 / 延长线不吸附 / 圆弧 /
 * 多段线（直段 / 闭合边 / 弧段 / 退化段 / 滞回）。
 */
class LineSnapTest {

    private val vIn = 18f
    private val vOut = 26f
    private val eIn = 14f
    private val eOut = 20f

    private fun seg(key: String, ax: Float, ay: Float, bx: Float, by: Float) =
        SnapSegment(key, ax, ay, bx, by)

    private fun snap(
        px: Float, py: Float,
        segs: List<SnapSegment> = emptyList(),
        circles: List<SnapCircle> = emptyList(),
        prevKey: String? = null
    ) = LineSnap.snap(px, py, segs, circles, vIn, vOut, eIn, eOut, prevKey)

    @Test
    fun edgeSnapProjectsOntoSegment() {
        val segs = listOf(seg("L0", 0f, 0f, 100f, 0f))
        val hit = snap(50f, 10f, segs)
        assertNotNull(hit)
        hit!!
        assertEquals(SnapKind.EDGE, hit.kind)
        assertEquals("L0", hit.key)
        assertEquals(50f, hit.x, 0.001f)
        assertEquals(0f, hit.y, 0.001f)
    }

    @Test
    fun vertexBeatsCloserEdge() {
        // L1 的边在 x=50 上，手指 (50,6) 到它的距离是 0；到交点 (50,0) 是 6。
        // 顶点级必须压过"更近的边"。
        val segs = listOf(
            seg("L0", 0f, 0f, 100f, 0f),
            seg("L1", 50f, -50f, 50f, 50f)
        )
        val hit = snap(50f, 6f, segs)
        assertNotNull(hit)
        hit!!
        assertEquals(SnapKind.VERTEX, hit.kind)
        assertEquals(50f, hit.x, 0.001f)
        assertEquals(0f, hit.y, 0.001f)
    }

    @Test
    fun sharedEndpointHasStableKey() {
        // 两条线共用端点 (100,0)：无论命中哪条线的端点、无论线段顺序，
        // key 必须是同一个（否则沿线段滑动时会被当作新目标、重播吸附动效）
        val a = seg("L0", 0f, 0f, 100f, 0f)
        val b = seg("L1", 100f, 0f, 100f, 100f)
        val hit1 = snap(101f, 1f, listOf(a, b))!!
        val hit2 = snap(101f, 1f, listOf(b, a))!!
        assertEquals(SnapKind.VERTEX, hit1.kind)
        assertEquals(hit1.key, hit2.key)
        assertTrue(hit1.key.startsWith("V"))
    }

    @Test
    fun hysteresisKeepsCurrentTargetButNotNewOne() {
        val segs = listOf(seg("L0", 0f, 0f, 100f, 0f))
        // 距边 17：超过进入阈值 14，但在退出阈值 20 内
        val fresh = snap(50f, 17f, segs, prevKey = null)
        assertNull(fresh)
        val kept = snap(50f, 17f, segs, prevKey = "L0")
        assertNotNull(kept)
        assertEquals("L0", kept!!.key)
    }

    @Test
    fun releaseBeyondExitThreshold() {
        val segs = listOf(seg("L0", 0f, 0f, 100f, 0f))
        // 距边 25：超过退出阈值 20，即使 prevKey 相同也脱离
        assertNull(snap(50f, 25f, segs, prevKey = "L0"))
    }

    @Test
    fun circleCenterAndRim() {
        val pool = LineSnap.buildPool(
            listOf(
                DrawingPrimitive.CirclePrimitive(
                    centerX = 0f, centerY = 0f, endX = 50f, endY = 50f,
                    rotation = 0f, rx = 0f, ry = 0f,
                    color = Color.Black, strokeWidth = 2f
                )
            )
        )
        // 圆心：顶点级
        assertEquals(50f, pool.second.first().rx, 0.001f)
        val center = snap(5f, 3f, pool.first, pool.second)!!
        assertEquals(SnapKind.VERTEX, center.kind)
        assertEquals(0f, center.x, 0.001f)
        assertEquals(0f, center.y, 0.001f)

        // 圆周：边级，落点在 (49.61, 6.20) 附近
        val q = LineSnap.closestOnCircle(48f, 6f, SnapCircle("C0", 0f, 0f, 50f, 50f, 0f))
        assertEquals(49.614f, q.x, 0.01f)
        assertEquals(6.202f, q.y, 0.01f)
        val rim = snap(48f, 6f, pool.first, pool.second)!!
        assertEquals(SnapKind.EDGE, rim.kind)
        assertEquals("C0", rim.key)
        assertEquals(49.614f, rim.x, 0.05f)
        assertEquals(6.202f, rim.y, 0.05f)
    }

    @Test
    fun rotatedRectangleCornersEnterPool() {
        val rect = DrawingPrimitive.RectanglePrimitive(
            corners = listOf(
                Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f), Point2D(0f, 50f)
            ),
            rotation = (Math.PI / 2.0).toFloat(),
            color = Color.Black, strokeWidth = 2f
        )
        val pool = LineSnap.buildPool(listOf(rect))
        assertEquals(4, pool.first.size)
        // 绕中心 (50,25) 顺时针 90°：原角 (0,0) → (75,-25)
        val hit = snap(74f, -24f, pool.first, pool.second)
        assertNotNull(hit)
        assertEquals(SnapKind.VERTEX, hit!!.kind)
        assertEquals(75f, hit.x, 0.01f)
        assertEquals(-25f, hit.y, 0.01f)
    }

    @Test
    fun degenerateCircleSnapsAsSegment() {
        val pool = LineSnap.buildPool(
            listOf(
                DrawingPrimitive.CirclePrimitive(
                    centerX = 0f, centerY = 0f, endX = 0f, endY = 50f,
                    rotation = 0f, rx = 0f, ry = 0f,
                    color = Color.Black, strokeWidth = 2f
                )
            )
        )
        // radiusX=0 → 退化成竖直线段 (0,-50)~(0,50)
        assertEquals(1, pool.first.size)
        assertEquals(0, pool.second.size)
        val hit = snap(6f, 20f, pool.first, pool.second)!!
        assertEquals(SnapKind.EDGE, hit.kind)
        assertEquals(0f, hit.x, 0.001f)
        assertEquals(20f, hit.y, 0.001f)
    }

    @Test
    fun freehandIsSimplified() {
        val points = (0..100).map { Point2D(it.toFloat(), 0f) }
        val path = DrawingPrimitive.FreehandPath(
            points = points, isClosed = false,
            color = Color.Black, strokeWidth = 2f
        )
        val pool = LineSnap.buildPool(listOf(path), freehandMinGap = 5f)
        // 100 段被抽稀到 ~20 段
        assertTrue("segments=${pool.first.size}", pool.first.size in 15..25)
    }

    @Test
    fun extensionLineDoesNotSnap() {
        val segs = listOf(seg("L0", 0f, 0f, 100f, 0f))
        // (140,0) 在延长线上，但既不在线段本体、也不在端点阈值内
        assertNull(snap(140f, 0f, segs))
    }

    // ── 圆弧吸附（SnapArc / SnapPool / closestOnArc） ──

    private fun quarterArc() = DrawingPrimitive.ArcPrimitive(
        centerX = 0f, centerY = 0f, rx = 100f, ry = 100f,
        rotation = 0f, startAngle = 0f, sweepAngle = (Math.PI / 2.0).toFloat(),
        color = Color.Black, strokeWidth = 2f
    )

    private fun snapPool(
        px: Float, py: Float, pool: SnapPool, prevKey: String? = null
    ) = LineSnap.snap(px, py, pool, vIn, vOut, eIn, eOut, prevKey)

    @Test
    fun arcEntersPoolAndOldSignatureRemainsCompatible() {
        val arc = quarterArc()
        val full = LineSnap.buildSnapPool(listOf(arc))
        assertEquals(1, full.arcs.size)
        val a = full.arcs.single()
        assertEquals("A0", a.key)
        assertEquals(100f, a.rx, 0f)
        assertEquals(0f, a.startAngle, 0f)
        assertEquals((Math.PI / 2.0).toFloat(), a.sweepAngle, 0f)
        // 旧 buildPool 签名仍返回 (segments, circles)，不破坏老调用方
        val (segs, circles) = LineSnap.buildPool(listOf(arc))
        assertTrue(segs.isEmpty())
        assertTrue(circles.isEmpty())
    }

    @Test
    fun arcVerticesAndBodySnap() {
        val pool = LineSnap.buildSnapPool(listOf(quarterArc()))
        // 端点 (100,0)：顶点级
        val endHit = snapPool(100.5f, 0.5f, pool)!!
        assertEquals(SnapKind.VERTEX, endHit.kind)
        assertEquals(100f, endHit.x, 0.01f)
        assertEquals(0f, endHit.y, 0.01f)
        // 圆心 (0,0)：顶点级
        val centerHit = snapPool(1f, 1.5f, pool)!!
        assertEquals(SnapKind.VERTEX, centerHit.kind)
        assertEquals(0f, centerHit.x, 0.01f)
        assertEquals(0f, centerHit.y, 0.01f)
        // 弧身 45° 附近：边级，最近点落在圆上
        val bodyHit = snapPool(70f, 70f, pool)!!
        assertEquals(SnapKind.EDGE, bodyHit.kind)
        assertEquals("A0", bodyHit.key)
        val r = kotlin.math.hypot(bodyHit.x.toDouble(), bodyHit.y.toDouble())
        assertEquals(100.0, r, 0.05)
        assertEquals(bodyHit.x, bodyHit.y, 0.05f)
    }

    @Test
    fun arcClosestPointClampsOutsideSweepAndHysteresisWorks() {
        val a = SnapArc(
            key = "A0", cx = 0f, cy = 0f, rx = 10f, ry = 10f,
            rotation = 0f, startAngle = 0f, sweepAngle = (Math.PI / 2.0).toFloat()
        )
        // 第三象限 (-7.07,-7.07) 不在 0..90° 内，应 clamp 到较近端点（start (10,0) 还是 end (0,10)）
        val q = LineSnap.closestOnArc(-7f, -7f, a)
        val dStart = kotlin.math.hypot(q.x - 10.0, q.y.toDouble())
        val dEnd = kotlin.math.hypot(q.x.toDouble(), q.y - 10.0)
        assertTrue(dStart < 1e-2 || dEnd < 1e-2)
        // 边级滞回：距弧身 17（> eIn 14, < eOut 20）
        val pool = LineSnap.buildSnapPool(listOf(quarterArc()))
        // 45° 方向上半径 117 的点：到弧身 17、到两端点约 86（顶点阈值 18 不命中）
        val px = (117.0 / kotlin.math.sqrt(2.0)).toFloat()
        val hitFresh = snapPool(px, px, pool, prevKey = null)
        assertNull(hitFresh)
        val hitKept = snapPool(px, px, pool, prevKey = "A0")!!
        assertEquals(SnapKind.EDGE, hitKept.kind)
        assertEquals("A0", hitKept.key)
        assertEquals(px / 117f * 100f, hitKept.x, 0.5f)
    }

    // ── 多段线吸附（PolylinePrimitive 直段 + 弧段入池 / 吸附 / 滞回） ──

    private fun polyline(
        vertices: List<Point2D>,
        bulges: List<Float> = emptyList(),
        isClosed: Boolean = false
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = vertices,
        bulges = bulges,
        isClosed = isClosed,
        color = Color.Black,
        strokeWidth = 2f
    )

    @Test
    fun polylineOpenStraightSegmentsEnterPool() {
        val p = polyline(listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f)))
        val pool = LineSnap.buildSnapPool(listOf(p))
        assertEquals(2, pool.segments.size)
        assertTrue(pool.arcs.isEmpty())
        assertTrue(pool.circles.isEmpty())

        val s0 = pool.segments[0]
        assertEquals("P0_s0", s0.key)
        assertEquals(0f, s0.ax, 0f)
        assertEquals(0f, s0.ay, 0f)
        assertEquals(100f, s0.bx, 0f)
        assertEquals(0f, s0.by, 0f)

        val s1 = pool.segments[1]
        assertEquals("P0_s1", s1.key)
        assertEquals(100f, s1.ax, 0f)
        assertEquals(0f, s1.ay, 0f)
        assertEquals(100f, s1.bx, 0f)
        assertEquals(50f, s1.by, 0f)
    }

    @Test
    fun polylineClosedStraightAddsClosingSegmentAndSnapsOnIt() {
        val square = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f), Point2D(0f, 100f)),
            isClosed = true
        )
        val pool = LineSnap.buildSnapPool(listOf(square))
        assertEquals(4, pool.segments.size)
        assertEquals(
            listOf("P0_s0", "P0_s1", "P0_s2", "P0_s3"),
            pool.segments.map { it.key }
        )
        assertTrue(pool.arcs.isEmpty())
        // 闭合段 last→first：(0,100) → (0,0)
        val closing = pool.segments[3]
        assertEquals(0f, closing.ax, 0f)
        assertEquals(100f, closing.ay, 0f)
        assertEquals(0f, closing.bx, 0f)
        assertEquals(0f, closing.by, 0f)

        // 距闭合边 5、远离四角点 → 命中闭合边 P0_s3
        val hit = snapPool(5f, 50f, pool)!!
        assertEquals(SnapKind.EDGE, hit.kind)
        assertEquals("P0_s3", hit.key)
        assertEquals(0f, hit.x, 0.001f)
        assertEquals(50f, hit.y, 0.001f)
    }

    @Test
    fun polylineArcSegmentEntersPoolWithExpectedArcParameters() {
        // (0,0)→(100,0) 直段 + (100,0)→(100,100) 半圆弧（bulge=1，圆心 (100,50)，半径 50）
        val mixed = polyline(
            vertices = listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f)),
            bulges = listOf(0f, 1f)
        )
        val pool = LineSnap.buildSnapPool(listOf(mixed))
        assertEquals(1, pool.segments.size)
        assertEquals("P0_s0", pool.segments.single().key)
        assertEquals(0f, pool.segments.single().ax, 0f)
        assertEquals(0f, pool.segments.single().ay, 0f)
        assertEquals(100f, pool.segments.single().bx, 0f)
        assertEquals(0f, pool.segments.single().by, 0f)

        assertEquals(1, pool.arcs.size)
        val arc = pool.arcs.single()
        assertEquals("P0_a1", arc.key)
        assertEquals(100f, arc.cx, 0.001f)
        assertEquals(50f, arc.cy, 0.001f)
        assertEquals(50f, arc.rx, 0.001f)
        assertEquals(50f, arc.ry, 0.001f)
        assertEquals(0f, arc.rotation, 0f)
        assertEquals((3.0 * Math.PI / 2.0).toFloat(), arc.startAngle, 0.001f)
        assertEquals(Math.PI.toFloat(), arc.sweepAngle, 0.001f)

        // 弧起止点严格落在两顶点上
        val spec = ArcSpec(arc.cx, arc.cy, arc.rx, arc.ry, arc.rotation, arc.startAngle, arc.sweepAngle)
        val start = ArcMath.startPoint(spec)
        val end = ArcMath.endPoint(spec)
        assertEquals(100f, start.x, 0.01f)
        assertEquals(0f, start.y, 0.01f)
        assertEquals(100f, end.x, 0.01f)
        assertEquals(100f, end.y, 0.01f)
    }

    @Test
    fun polylineVertexBeatsCloserEdge() {
        val p = polyline(listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f)))
        val pool = LineSnap.buildSnapPool(listOf(p))
        // 手指 (98,4)：到 P0_s0 的边距离 4，到顶点 (100,0) 距离 √20≈4.47；
        // 顶点级必须压过更近的边。
        val hit = snapPool(98f, 4f, pool)!!
        assertEquals(SnapKind.VERTEX, hit.kind)
        assertEquals(100f, hit.x, 0.001f)
        assertEquals(0f, hit.y, 0.001f)
        assertTrue(hit.key.startsWith("V"))
    }

    @Test
    fun polylineStraightEdgeSnap() {
        val p = polyline(listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 60f)))
        val pool = LineSnap.buildSnapPool(listOf(p))
        val hit = snapPool(50f, 6f, pool)!!
        assertEquals(SnapKind.EDGE, hit.kind)
        assertEquals("P0_s0", hit.key)
        assertEquals(50f, hit.x, 0.001f)
        assertEquals(0f, hit.y, 0.001f)
    }

    @Test
    fun polylineArcBodySnap() {
        val mixed = polyline(
            vertices = listOf(Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 100f)),
            bulges = listOf(0f, 1f)
        )
        val pool = LineSnap.buildSnapPool(listOf(mixed))
        // 弧段 P0_a1 是圆心 (100,50)、半径 50 的右半圆（过 (150,50)）；
        // 手指 (140,50) 距弧身 10，远离各顶点与圆心。
        val hit = snapPool(140f, 50f, pool)!!
        assertEquals(SnapKind.EDGE, hit.kind)
        assertEquals("P0_a1", hit.key)
        assertEquals(150f, hit.x, 0.001f)
        assertEquals(50f, hit.y, 0.001f)
    }

    @Test
    fun polylineDegenerateSegmentsAreSkippedOrFallBack() {
        // 相邻重复点被 normalize 合并：不产生零长段
        val dup = polyline(listOf(Point2D(0f, 0f), Point2D(0f, 0f), Point2D(100f, 0f)))
        val dupPool = LineSnap.buildSnapPool(listOf(dup))
        assertEquals(1, dupPool.segments.size)
        assertEquals("P0_s0", dupPool.segments.single().key)
        assertEquals(100f, dupPool.segments.single().bx, 0f)
        assertTrue(dupPool.arcs.isEmpty())

        // 全部顶点重合 → normalize 返回 null → 空池
        val allSame = polyline(listOf(Point2D(5f, 5f), Point2D(5f, 5f), Point2D(5f, 5f)))
        val samePool = LineSnap.buildSnapPool(listOf(allSame))
        assertTrue(samePool.segments.isEmpty())
        assertTrue(samePool.circles.isEmpty())
        assertTrue(samePool.arcs.isEmpty())

        // 非有限顶点 → 整条跳过
        val bad = polyline(listOf(Point2D(0f, 0f), Point2D(Float.NaN, 0f)))
        val badPool = LineSnap.buildSnapPool(listOf(bad))
        assertTrue(badPool.segments.isEmpty())
        assertTrue(badPool.arcs.isEmpty())

        // 极小 bulge（< MIN_BULGE）→ 按直段入池
        val tinyBulge = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f)),
            bulges = listOf(5e-5f)
        )
        val tinyPool = LineSnap.buildSnapPool(listOf(tinyBulge))
        assertTrue(tinyPool.arcs.isEmpty())
        assertEquals("P0_s0", tinyPool.segments.single().key)

        // bulge 有效但半径 0.001 < ARC_MIN_RADIUS，弧不可绘制 → 退化为直段
        val tinyArc = polyline(
            listOf(Point2D(0f, 0f), Point2D(0.002f, 0f)),
            bulges = listOf(1f)
        )
        val tinyArcPool = LineSnap.buildSnapPool(listOf(tinyArc))
        assertTrue(tinyArcPool.arcs.isEmpty())
        assertEquals(1, tinyArcPool.segments.size)
        assertEquals("P0_s0", tinyArcPool.segments.single().key)
    }

    @Test
    fun polylineHysteresisWorksForSegmentAndArcKeys() {
        // 直段滞回：距 P0_s0 的边 17（> eIn 14，< eOut 20）
        val line = polyline(listOf(Point2D(0f, 0f), Point2D(100f, 0f)))
        val pool = LineSnap.buildSnapPool(listOf(line))
        assertNull(snapPool(50f, 17f, pool, prevKey = null))
        val kept = snapPool(50f, 17f, pool, prevKey = "P0_s0")!!
        assertEquals(SnapKind.EDGE, kept.kind)
        assertEquals("P0_s0", kept.key)
        assertEquals(50f, kept.x, 0.001f)
        assertEquals(0f, kept.y, 0.001f)
        // 距边 25 > eOut 20：即使 prevKey 相同也脱离
        assertNull(snapPool(50f, 25f, pool, prevKey = "P0_s0"))

        // 弧段滞回：(0,0)→(100,0)、bulge=1 的上半圆，圆心 (50,0)，半径 50，弧顶 (50,-50)
        val arcPath = polyline(
            listOf(Point2D(0f, 0f), Point2D(100f, 0f)),
            bulges = listOf(1f)
        )
        val arcPool = LineSnap.buildSnapPool(listOf(arcPath))
        assertEquals(1, arcPool.arcs.size)
        assertEquals("P0_a0", arcPool.arcs.single().key)
        // 手指 (50,-67)：距弧身 17（> eIn 14，< eOut 20）
        assertNull(snapPool(50f, -67f, arcPool, prevKey = null))
        val arcKept = snapPool(50f, -67f, arcPool, prevKey = "P0_a0")!!
        assertEquals(SnapKind.EDGE, arcKept.kind)
        assertEquals("P0_a0", arcKept.key)
        assertEquals(50f, arcKept.x, 0.01f)
        assertEquals(-50f, arcKept.y, 0.01f)
        // 距弧身 25 > eOut 20：脱离
        assertNull(snapPool(50f, -75f, arcPool, prevKey = "P0_a0"))
    }

    @Test
    fun polylineKeysUsePrimitiveIndexAndStayStable() {
        val line = DrawingPrimitive.LinePrimitive(
            startX = 0f, startY = 0f, endX = 10f, endY = 0f,
            color = Color.Black, strokeWidth = 2f
        )
        val mixed = polyline(
            vertices = listOf(Point2D(20f, 0f), Point2D(120f, 0f), Point2D(120f, 100f)),
            bulges = listOf(0f, 1f)
        )
        val pool = LineSnap.buildSnapPool(listOf(line, mixed))
        // key 里的图元下标取 primitives.withIndex() 的下标（多段线是 1），段下标从 0 起
        assertEquals(listOf("L0", "P1_s0"), pool.segments.map { it.key })
        assertEquals(listOf("P1_a1"), pool.arcs.map { it.key })
        // 重复构建同一输入得到相同 key
        val again = LineSnap.buildSnapPool(listOf(line, mixed))
        assertEquals(pool.segments.map { it.key }, again.segments.map { it.key })
        assertEquals(pool.arcs.map { it.key }, again.arcs.map { it.key })
    }
}
