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
 * 选择变换共享算法（SelectionTransformOps）单测：主画布与块编辑器对拍 + 关键行为回归。
 *
 * 为什么要单独测纯算法：两个 ViewModel 都依赖 Compose snapshot state / android.graphics.Paint，
 * JVM 单测里无法实例化。两块 UI 实际调用的是同一份算法（[EditorHarness] 按两侧 VM 的调用序列
 * 组合这些函数，仅状态实例不同），因此这里锁死几何结果 = 锁死两侧行为。
 *
 * 覆盖：整体平移、缩放、旋转（含 45° 吸附 / ±90° 步进）、矩形中点拖（含越界翻转）、
 * 圆中点拖、直线端点拖、松手烘焙、微调撤销合并。
 */
class SelectionTransformOpsTest {

    private val pi = PI.toFloat()

    // ─── 测试夹具：模拟一个编辑器的选择变换会话（主画布 / 块编辑器各一个实例） ───

    /** 按 主画布/块编辑器 VM 的真实调用顺序组合共享算法；两侧差异只有各自的状态实例。 */
    private class EditorHarness(val primitives: MutableList<DrawingPrimitive>) {
        var sel = SelectionState()
        var session: SelectionTransformSnapshot? = null
        val ortho = OrthoDragSession()
        val rotSnap = RotationSnapState()
        val rectLock = RectDragLock()
        var rectMidpointActive = false
        /** 撤销栈：每次会话开始压一条 */
        val undoStack = mutableListOf<List<DrawingPrimitive>>()

        fun select(index: Int) {
            sel = SelectionState(
                selectedIndices = setOf(index),
                bounds = boundsOf(primitives[index].computeBounds(null)),
                rotation = primitives[index].intrinsicRotation
            )
        }

        fun beginSession(rectMidpoint: Boolean = false) {
            if (session != null) return
            undoStack.add(primitives.toList())
            val s = snapshotSelectionTransform(sel.selectedIndices, primitives, sel)
            session = s
            sel = sel.startingAt(s)
            if (rectMidpoint) rectMidpointActive = true
        }

        fun move(dx: Float, dy: Float, orthoEnabled: Boolean = false, canvasScale: Float = 1f) {
            val (mx, my) = orthoConstrain(ortho, orthoEnabled, canvasScale, dx, dy,
                forceNewSession = session == null)
            beginSession()
            sel = sel.movedBy(mx, my)
        }

        fun scale(sx: Float, sy: Float) { beginSession(); sel = sel.scaledBy(sx, sy) }

        fun rotate(delta: Float, orthoEnabled: Boolean = false) {
            beginSession(); sel = sel.rotateBy(delta, orthoEnabled, rotSnap)
        }

        fun stepRotate(delta: Float) { beginSession(); sel = sel.stepRotate(delta, rotSnap) }

        fun midpoint(edgeIndex: Int, amount: Float) {
            val first = session == null
            beginSession(rectMidpoint = true)
            val idx = sel.selectedIndices.single()
            val p = primitives[idx]
            if (first && p is DrawingPrimitive.RectanglePrimitive) {
                lockRectDragTargets(rectLock, p, edgeIndex)?.let { primitives[idx] = it }
            }
            when (val q = primitives[idx]) {
                is DrawingPrimitive.RectanglePrimitive ->
                    primitives[idx] = applyLockedRectDrag(rectLock, q, edgeIndex, amount)
                is DrawingPrimitive.CirclePrimitive ->
                    primitives[idx] = q.dragEdge(edgeIndex.coerceIn(0, 3), amount)
                is DrawingPrimitive.LinePrimitive -> {
                    val dx = q.endX - q.startX; val dy = q.endY - q.startY
                    val len = kotlin.math.sqrt(dx * dx + dy * dy)
                    if (len > 0.001f) {
                        val ux = dx / len; val uy = dy / len
                        primitives[idx] = if (edgeIndex == 0)
                            q.copy(startX = q.startX - ux * amount, startY = q.startY - uy * amount)
                        else q.copy(endX = q.endX + ux * amount, endY = q.endY + uy * amount)
                    }
                }
                else -> {}
            }
            sel = sel.copy(
                bounds = unionLocalBounds(primitives, sel.selectedIndices) ?: sel.bounds,
                selScaleX = 1f, selScaleY = 1f, selOffsetX = 0f, selOffsetY = 0f,
                isTransforming = true
            )
        }

        fun finalize() {
            val bake = bakeSelectionTransform(session, sel, rectMidpointActive)
            for ((i, p) in bake.baked) primitives[i] = p
            session = null
            rectMidpointActive = false
            rectLock.clear()
            sel = sel.copy(
                isTransforming = false, initialBounds = null, bounds = bake.bounds,
                rotation = bake.rotation ?: intrinsicRotationOf(primitives, sel.selectedIndices),
                selScaleX = 1f, selScaleY = 1f, selOffsetX = 0f, selOffsetY = 0f
            )
        }

        fun undoCopies(): Int = undoStack.size
        fun undo() { primitives.clear(); primitives.addAll(undoStack.removeLast()) }
    }

    private fun rect(x0: Float, y0: Float, x1: Float, y1: Float, rotation: Float = 0f) =
        DrawingPrimitive.RectanglePrimitive(
            corners = listOf(Point2D(x0, y0), Point2D(x1, y0), Point2D(x1, y1), Point2D(x0, y1)),
            rotation = rotation, color = Color.Black, strokeWidth = 2f
        )

    private fun circle(cx: Float, cy: Float, rx: Float, ry: Float) =
        DrawingPrimitive.CirclePrimitive(
            centerX = cx, centerY = cy, endX = cx + rx, endY = cy + ry,
            rx = rx, ry = ry, color = Color.Black, strokeWidth = 2f
        )

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float) =
        DrawingPrimitive.LinePrimitive(
            startX = x0, startY = y0, endX = x1, endY = y1,
            color = Color.Black, strokeWidth = 2f
        )

    private fun polyline(
        vararg pts: Pair<Float, Float>,
        bulges: List<Float> = emptyList(),
        closed: Boolean = false
    ) = DrawingPrimitive.PolylinePrimitive(
        vertices = pts.map { Point2D(it.first, it.second) },
        bulges = bulges,
        isClosed = closed,
        color = Color.Black,
        strokeWidth = 2f
    )

    private fun cornersOf(p: DrawingPrimitive): List<Point2D> =
        (p as DrawingPrimitive.RectanglePrimitive).corners

    private fun assertCorners(expected: List<Point2D>, got: List<Point2D>, delta: Float = 0.01f) {
        assertEquals("corner count", expected.size, got.size)
        for (i in expected.indices) {
            assertEquals("corner[$i].x", expected[i].x, got[i].x, delta)
            assertEquals("corner[$i].y", expected[i].y, got[i].y, delta)
        }
    }

    // ═══════════════════════════════════════════════════════
    //  对拍：同一初始图元、同一组参数，两侧产出几何相等
    // ═══════════════════════════════════════════════════════

    @Test
    fun moveBakeMatchesBetweenMainAndBlock() {
        val main = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        val block = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        for (h in listOf(main, block)) {
            h.select(0)
            h.move(30f, 20f)
            h.move(10f, 5f)   // 同一会话内累加
            h.finalize()
        }
        assertCorners(cornersOf(main.primitives[0]), cornersOf(block.primitives[0]))
        assertCorners(listOf(
            Point2D(40f, 25f), Point2D(140f, 25f), Point2D(140f, 75f), Point2D(40f, 75f)
        ), cornersOf(block.primitives[0]))
        // 一次会话 = 一条撤销；撤销一次回到原位
        assertEquals(1, block.undoCopies())
        block.undo()
        assertCorners(listOf(
            Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f), Point2D(0f, 50f)
        ), cornersOf(block.primitives[0]))
    }

    @Test
    fun scaleBakeMatchesAndScalesBounds() {
        val main = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        val block = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        for (h in listOf(main, block)) {
            h.select(0)
            h.scale(2f, 3f)
            h.finalize()
        }
        assertCorners(cornersOf(main.primitives[0]), cornersOf(block.primitives[0]))
        // 绕选框中心 (50,25) 缩放 2×/3×
        assertCorners(listOf(
            Point2D(-50f, -50f), Point2D(150f, -50f), Point2D(150f, 100f), Point2D(-50f, 100f)
        ), cornersOf(block.primitives[0]))
        val b = block.sel.bounds!!
        assertEquals(-50f, b.minX, 0.01f); assertEquals(150f, b.maxX, 0.01f)
        assertEquals(-50f, b.minY, 0.01f); assertEquals(100f, b.maxY, 0.01f)
        assertEquals(1f, block.sel.selScaleX, 0.0001f)
        assertEquals(0f, block.sel.selOffsetX, 0.0001f)
    }

    @Test
    fun rotateBakeKeepsFrameRotationAndGeometry() {
        val main = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        val block = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        for (h in listOf(main, block)) {
            h.select(0)
            h.rotate((pi / 2))
            h.finalize()
        }
        assertCorners(cornersOf(main.primitives[0]), cornersOf(block.primitives[0]))
        // 绕中心转 90°：存储角点回到同一 AABB，旋转角累加 90°
        assertCorners(listOf(
            Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f), Point2D(0f, 50f)
        ), cornersOf(block.primitives[0]))
        val r = (block.primitives[0] as DrawingPrimitive.RectanglePrimitive).rotation
        assertEquals(pi / 2, r, 0.001f)
        // 选框保持朝向（旋转由框承担，bounds 不被二次旋转）
        assertEquals(pi / 2, block.sel.rotation, 0.001f)
    }

    @Test
    fun rectMidpointDragBakeMatchesAndKeepsOppositeEdge() {
        val main = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        val block = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        for (h in listOf(main, block)) {
            h.select(0)
            h.midpoint(0, 10f)    // PFO 上边中点，向上（外法向）10
            h.midpoint(0, 10f)
            h.finalize()
        }
        assertCorners(cornersOf(main.primitives[0]), cornersOf(block.primitives[0]))
        // 下边（y=50）固定；上边从 0 移到 -20；宽度不变
        assertCorners(listOf(
            Point2D(0f, -20f), Point2D(100f, -20f), Point2D(100f, 50f), Point2D(0f, 50f)
        ), cornersOf(block.primitives[0]))
        assertEquals(1, block.undoCopies())
        assertEquals(-20f, block.sel.bounds!!.minY, 0.01f)  // 选框随几何更新（中点拖直接烘焙）
    }

    @Test
    fun circleMidpointDragMatchesAndKeepsOppositeVertex() {
        val main = EditorHarness(mutableListOf(circle(50f, 50f, 40f, 20f)))
        val block = EditorHarness(mutableListOf(circle(50f, 50f, 40f, 20f)))
        for (h in listOf(main, block)) {
            h.select(0)
            h.midpoint(3, 30f)    // PFO 右边中点，向右 30
            h.finalize()
        }
        val a = main.primitives[0] as DrawingPrimitive.CirclePrimitive
        val b = block.primitives[0] as DrawingPrimitive.CirclePrimitive
        assertEquals(a.centerX, b.centerX, 0.01f)
        assertEquals(a.radiusX, b.radiusX, 0.01f)
        // 对向顶点 (10,50) 固定：中心 65、半径 55
        assertEquals(65f, b.centerX, 0.01f)
        assertEquals(55f, b.radiusX, 0.01f)
        assertEquals(50f, b.centerY, 0.01f)
    }

    @Test
    fun lineEndpointDragMatchesAndRejectsZeroLength() {
        val main = EditorHarness(mutableListOf(line(0f, 0f, 100f, 0f)))
        val block = EditorHarness(mutableListOf(line(0f, 0f, 100f, 0f)))
        for (h in listOf(main, block)) {
            h.select(0)
            h.midpoint(1, 20f)    // 终点方向延长
            h.finalize()
        }
        val a = main.primitives[0] as DrawingPrimitive.LinePrimitive
        val b = block.primitives[0] as DrawingPrimitive.LinePrimitive
        assertEquals(a.endX, b.endX, 0.01f)
        assertEquals(120f, b.endX, 0.01f)
        assertEquals(0f, (main.primitives[0] as DrawingPrimitive.LinePrimitive).startX, 0.01f)

        // 端点球拖拽：零长保护（6 世界单位）不写回
        val p = line(0f, 0f, 100f, 0f)
        assertNull(dragLineEndpoint(p, isStart = true, x = 98f, y = 1f, minLen = 6f))
        val moved = dragLineEndpoint(p, isStart = true, x = 20f, y = 30f, minLen = 6f)
        assertNotNull(moved)
        assertEquals(20f, moved!!.startX, 0.0001f)
        assertEquals(100f, moved.endX, 0.0001f)
    }

    // ═══════════════════════════════════════════════════════
    //  中点拖：越过对边翻转（锁定身份，不换边）
    // ═══════════════════════════════════════════════════════

    @Test
    fun rectMidpointDragAcrossOppositeEdgeFlipsWithoutSwitchingEdges() {
        val h = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        h.select(0)
        h.midpoint(1, -20f)      // 拖下边（PFO bottom → edge2），向上 20
        h.midpoint(1, -120f)     // 越过上边继续往上
        h.finalize()
        val c = cornersOf(h.primitives[0])
        // 上边(y=0)固定不动，下边被拖到 y=-90（越过后仍继续跟随，不换边）
        assertEquals(0f, c[0].y, 0.01f)
        assertEquals(0f, c[1].y, 0.01f)
        assertEquals(-90f, c[2].y, 0.01f)
        assertEquals(-90f, c[3].y, 0.01f)
    }

    // ═══════════════════════════════════════════════════════
    //  正交：平移锁轴 / 旋转 45° 吸附 / ±90° 步进
    // ═══════════════════════════════════════════════════════

    @Test
    fun orthoMoveLocksDominantAxis() {
        val s = OrthoDragSession()
        // 未达 8px 阈值：按主方向投影，不锁轴
        assertEquals(2f to 0f, orthoConstrain(s, true, 1f, 2f, 1f, now = 1000L))
        // 累计超过阈值：锁水平轴
        val (x1, y1) = orthoConstrain(s, true, 1f, 10f, 2f, now = 1010L)
        assertEquals(10f, x1, 0.0001f); assertEquals(0f, y1, 0.0001f)
        // 锁轴后竖直增量被丢弃
        val (x2, y2) = orthoConstrain(s, true, 1f, 0f, 50f, now = 1020L)
        assertEquals(0f, x2, 0.0001f); assertEquals(0f, y2, 0.0001f)
        // 正交关闭：原样透传
        assertEquals(3f to 7f, orthoConstrain(s, false, 1f, 3f, 7f, now = 1030L))
    }

    @Test
    fun rotateSnapsOnOrthoGridInStoredUnit() {
        // 存储单位与主画布一致（弧度），吸附式沿用主画布原式 Math.round(x/45)*45。
        // 注：锁正交时 PFO 禁用旋转手柄拖动、只认点按 ±90，本分支是历史口径——1:1 保留不改。
        val snap = RotationSnapState()
        var sel = SelectionState(selectedIndices = setOf(0))
        sel = sel.rotateBy(50f, true, snap)
        assertEquals(45f, sel.rotation, 0.001f)
        // 连续拖动保留自由余量：50+20=70 → 吸到 90
        sel = sel.rotateBy(20f, true, snap)
        assertEquals(90f, sel.rotation, 0.001f)
        // 关掉正交：自由累加
        sel = sel.rotateBy(10f, false, snap)
        assertEquals(100f, sel.rotation, 0.001f)
    }

    @Test
    fun stepRotateIsExact90AndClearsSnapRemainder() {
        val snap = RotationSnapState()
        // 正交吸附会留下自由余量
        SelectionState(selectedIndices = setOf(0)).rotateBy(50f, true, snap)
        assertNotNull(snap.freeRot)
        // 点按步进：精确 ±90°（=π/2 存储单位），且余量清零
        var stepped = SelectionState(selectedIndices = setOf(0))
        stepped = stepped.stepRotate((PI / 2).toFloat(), snap)
        assertEquals(PI.toFloat() / 2, stepped.rotation, 0.0001f)
        assertNull(snap.freeRot)
        stepped = stepped.stepRotate(-(PI / 2).toFloat(), snap)
        assertEquals(0f, stepped.rotation, 0.0001f)
    }

    // ═══════════════════════════════════════════════════════
    //  烘焙 / 微调撤销合并
    // ═══════════════════════════════════════════════════════

    @Test
    fun bakeWithoutSessionChangesNothing() {
        val p = rect(0f, 0f, 100f, 50f)
        val sel = SelectionState(selectedIndices = setOf(0), bounds = boundsOf(p.computeBounds(null)),
            rotation = 0.3f, isTransforming = false)
        val out = bakeSelectionTransform(null, sel, false)
        assertTrue(out.baked.isEmpty())
        assertEquals(sel.bounds, out.bounds)
        assertNull(out.rotation)
    }

    @Test
    fun bakeSkipsSnapshotWhenRectMidpointAlreadyBaked() {
        val p = rect(0f, 0f, 100f, 50f)
        val sel0 = SelectionState(selectedIndices = setOf(0), bounds = boundsOf(p.computeBounds(null)))
        val session = snapshotSelectionTransform(setOf(0), listOf(p), sel0)
        val sel = sel0.copy(isTransforming = true, rotation = 0.5f)
        val out = bakeSelectionTransform(session, sel, rectMidpointActive = true)
        // 角点已被直接烘焙：不得再用快照回退
        assertTrue(out.baked.isEmpty())
        assertEquals(0.5f, out.rotation!!, 0.0001f)
    }

    @Test
    fun nudgeMergesIntoSingleUndoWithinWindow() {
        val h = EditorHarness(mutableListOf(rect(0f, 0f, 100f, 50f)))
        h.select(0)
        val gate = NudgeUndoGate()
        // 模拟连续微调：0/200/400/600ms 内只压一条撤销
        for ((i, t) in listOf(1000L, 1200L, 1400L, 1600L).withIndex()) {
            if (gate.shouldPushUndo(t)) h.undoStack.add(h.primitives.toList())
            h.primitives[0] = h.primitives[0].shiftPrimitive(1f, 0f)
            if (i == 3) assertEquals(1, h.undoStack.size)
        }
        // 超窗后再次微调 → 新的一条撤销
        if (gate.shouldPushUndo(2400L)) h.undoStack.add(h.primitives.toList())
        assertEquals(2, h.undoStack.size)
        // 撤销一次回到第二次微调前的状态（4 步平移），再撤销一次回到原位
        h.undo()
        assertCorners(listOf(
            Point2D(4f, 0f), Point2D(104f, 0f), Point2D(104f, 50f), Point2D(4f, 50f)
        ), cornersOf(h.primitives[0]))
        h.undo()
        assertCorners(listOf(
            Point2D(0f, 0f), Point2D(100f, 0f), Point2D(100f, 50f), Point2D(0f, 50f)
        ), cornersOf(h.primitives[0]))
    }

    @Test
    fun boundsShiftHelpersFollowGeometry() {
        val b = Bounds(0f, 0f, 100f, 50f)
        assertEquals(Bounds(5f, -5f, 105f, 45f), b.shiftedBy(5f, -5f))
        assertNull((null as Bounds?).shiftedBy(1f, 1f))
        val u = unionLocalBounds(mutableListOf(rect(0f, 0f, 10f, 10f), circle(50f, 50f, 5f, 5f)), setOf(0, 1))
        assertEquals(0f, u!!.minX, 0.01f)
        assertEquals(55f, u.maxX, 0.01f)
    }

    // ═══════════════════════════════════════════════════════
    //  圆弧手柄纯几何（主画布/块编辑器/ArcEditOverlay 共用）
    // ═══════════════════════════════════════════════════════

    private fun halfArc() = DrawingPrimitive.ArcPrimitive(
        centerX = 0f, centerY = 0f, rx = 1f, ry = 1f,
        rotation = 0f, startAngle = pi, sweepAngle = pi,
        color = Color.Black, strokeWidth = 3f, layerId = 2,
        lineStyle = LineStyle(LineType.DASHED, 12f, 8f), lineScaleFactor = 1.5f
    )

    private fun ellipseArc() = DrawingPrimitive.ArcPrimitive(
        centerX = 0f, centerY = 0f, rx = 10f, ry = 5f,
        rotation = 0f, startAngle = 0f, sweepAngle = pi,
        color = Color.Black, strokeWidth = 3f
    )

    @Test
    fun arcHandlePointsMatchParameterization() {
        // 半圆 A(-1,0) → 弧中点(0,-1)（屏幕上方）→ B(1,0)
        val pts = arcHandlePoints(halfArc())
        assertEquals(-1f, pts.start.x, 1e-3f); assertEquals(0f, pts.start.y, 1e-3f)
        assertEquals(0f, pts.mid.x, 1e-3f); assertEquals(-1f, pts.mid.y, 1e-3f)
        assertEquals(1f, pts.end.x, 1e-3f); assertEquals(0f, pts.end.y, 1e-3f)
    }

    @Test
    fun dragSelectedArcEndpointKeepsBulgeFixedEndAndStyle() {
        val arc = halfArc()
        val oldBulge = ArcMath.bulgeOfArc(arc.toArcSpec())
        // 拖终点到 (2,0)：起点固定、bulge 保持、样式字段保留
        val movedEnd = dragSelectedArcEndpoint(arc, isStart = false, x = 2f, y = 0f, minChord = 0.1f)!!
        assertEquals(-1f, ArcMath.startPoint(movedEnd.toArcSpec()).x, 1e-3f)
        assertEquals(0f, ArcMath.startPoint(movedEnd.toArcSpec()).y, 1e-3f)
        assertEquals(2f, ArcMath.endPoint(movedEnd.toArcSpec()).x, 1e-3f)
        assertEquals(0f, ArcMath.endPoint(movedEnd.toArcSpec()).y, 1e-3f)
        assertEquals(oldBulge, ArcMath.bulgeOfArc(movedEnd.toArcSpec()), 1e-3f)
        assertEquals(arc.color, movedEnd.color)
        assertEquals(3f, movedEnd.strokeWidth, 0f)
        assertEquals(2, movedEnd.layerId)
        assertEquals(LineType.DASHED, movedEnd.lineStyle.type)
        assertEquals(1.5f, movedEnd.lineScaleFactor, 0f)
        // 拖起点到 (-2,0)：终点固定
        val movedStart = dragSelectedArcEndpoint(arc, isStart = true, x = -2f, y = 0f, minChord = 0.1f)!!
        assertEquals(-2f, ArcMath.startPoint(movedStart.toArcSpec()).x, 1e-3f)
        assertEquals(1f, ArcMath.endPoint(movedStart.toArcSpec()).x, 1e-3f)
        assertEquals(oldBulge, ArcMath.bulgeOfArc(movedStart.toArcSpec()), 1e-3f)
        // 零长保护 / 非圆拒绝
        assertNull(dragSelectedArcEndpoint(arc, isStart = true, x = 1f, y = 0f, minChord = 0.1f))
        assertNull(dragSelectedArcEndpoint(ellipseArc(), isStart = false, x = 2f, y = 2f, minChord = 0.1f))
    }

    @Test
    fun dragSelectedArcMidHandleKeepsEndpointsLimitsAndFlips() {
        val arc = halfArc()
        val a = ArcMath.startPoint(arc.toArcSpec())
        val b = ArcMath.endPoint(arc.toArcSpec())
        // 向上拖远（手指 y=-2，中垂线 h=2）：端点不动、包含角变大且被 300° 限幅
        val bigger = dragSelectedArcMidHandle(arc, x = 0f, y = -2f, minSagitta = 0.2f)!!
        assertEquals(a.x, ArcMath.startPoint(bigger.toArcSpec()).x, 1e-3f)
        assertEquals(a.y, ArcMath.startPoint(bigger.toArcSpec()).y, 1e-3f)
        assertEquals(b.x, ArcMath.endPoint(bigger.toArcSpec()).x, 1e-3f)
        assertEquals(b.y, ArcMath.endPoint(bigger.toArcSpec()).y, 1e-3f)
        assertTrue(ArcMath.midPoint(bigger.toArcSpec()).y < -1f)
        assertTrue(kotlin.math.abs(bigger.sweepAngle) <= ARC_MAX_HANDLE_SWEEP + 0.02f)
        assertEquals(3f, bigger.strokeWidth, 0f)
        // 死区内保持原侧（当前上方半圆，手指略过弦到下方 0.05 < hMin 0.2）
        val kept = dragSelectedArcMidHandle(arc, x = 0f, y = 0.05f, minSagitta = 0.2f)!!
        assertTrue(ArcMath.midPoint(kept.toArcSpec()).y < 0f)
        // 越过死区（0.3 > hMin 0.2）翻面到下方
        val flipped = dragSelectedArcMidHandle(arc, x = 0f, y = 0.3f, minSagitta = 0.2f)!!
        assertTrue(ArcMath.midPoint(flipped.toArcSpec()).y > 0f)
        // 非正圆弧/过短 null
        assertNull(dragSelectedArcMidHandle(ellipseArc(), x = 0f, y = -5f, minSagitta = 0.2f))
        assertNull(dragSelectedArcMidHandle(arc, x = 0f, y = -2f, minSagitta = 0.2f, minChord = 5f))
    }

    @Test
    fun arcGeometryHelpersAndMidpointHiding() {
        // c_min = max(8, 12dp / canvasScale)
        assertEquals(24f, arcMinChordWorld(1f, 2f), 1e-4f)
        assertEquals(8f, arcMinChordWorld(100f, 2f), 1e-4f)
        assertEquals(3f, arcTapSlopWorld(2f, 2f), 1e-4f)
        // 可编辑手柄只限非整圆正圆弧
        assertTrue(isArcHandleEditable(halfArc()))
        assertFalse(isArcHandleEditable(ellipseArc()))
        assertFalse(isArcHandleEditable(null))
        val fullDirty = halfArc().copy(rotation = 0f, startAngle = 0f, sweepAngle = 2f * pi - 0.0002f)
        assertFalse(isArcHandleEditable(fullDirty))
        assertFalse(isArcHandleEditable(line(0f, 0f, 1f, 0f)))
        // 含 Arc 选区隐藏中点（PFO 禁非等比）；文字/数字口径保留
        val prims = listOf(
            DrawingPrimitive.TextPrimitive("a", 0f, 0f, color = Color.Black, strokeWidth = 1f),
            DrawingPrimitive.NumberLabelPrimitive(1, 0f, 0f, color = Color.Black, strokeWidth = 1f),
            line(0f, 0f, 10f, 0f),
            halfArc()
        )
        assertTrue(hideMidpointsForSelection(prims, setOf(0, 1)))
        assertTrue(hideMidpointsForSelection(prims, setOf(3)))
        assertTrue(hideMidpointsForSelection(prims, setOf(2, 3)))
        assertFalse(hideMidpointsForSelection(prims, setOf(0, 2)))
        assertFalse(hideMidpointsForSelection(prims, setOf(2)))
        assertFalse(hideMidpointsForSelection(prims, emptySet()))
    }

    // ═══════════════════════════════════════════════════════
    //  多段线隐藏 PFO 中点
    // ═══════════════════════════════════════════════════════

    @Test
    fun hideMidpointsForSinglePolylineTrue() {
        val poly = polyline(0f to 0f, 100f to 0f, 100f to 50f)
        assertTrue("单选多段线隐藏 PFO 4 个中点", hideMidpointsForSelection(listOf(poly), setOf(0)))
        assertTrue(
            hideMidpointsForSelection(listOf(line(0f, 0f, 10f, 0f), poly), setOf(1))
        )
        // 单选直线仍不隐藏
        assertFalse(hideMidpointsForSelection(listOf(line(0f, 0f, 10f, 0f)), setOf(0)))
    }

    @Test
    fun hideMidpointsForPolylineWithArcSelected() {
        val arcPoly = polyline(0f to 0f, 20f to 0f, 20f to 20f, bulges = listOf(1f, 0f, 0f))
        assertTrue("含弧段多段线单选仍隐藏中点", hideMidpointsForSelection(listOf(arcPoly), setOf(0)))
        // 选区含 Arc 时沿用既有口径（任意 Arc → true）
        assertTrue(
            hideMidpointsForSelection(listOf(arcPoly, halfArc()), setOf(0, 1))
        )
        // 多选（多段线 + 直线）不因多段线本身强制隐藏；两直线多选也不隐藏
        assertFalse(
            hideMidpointsForSelection(
                listOf(polyline(0f to 0f, 10f to 0f), line(0f, 0f, 20f, 0f)),
                setOf(0, 1)
            )
        )
        assertFalse(
            hideMidpointsForSelection(
                listOf(line(0f, 0f, 10f, 0f), line(20f, 0f, 30f, 0f)),
                setOf(0, 1)
            )
        )
    }
}
