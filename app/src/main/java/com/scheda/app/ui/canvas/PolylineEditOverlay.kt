package com.scheda.app.ui.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.scheda.app.model.CANVAS_SCALE_MIN
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineSnap
import com.scheda.app.model.Point2D
import com.scheda.app.model.PolylineDraftRules
import com.scheda.app.model.PolylineMath
import com.scheda.app.model.SnapKind
import com.scheda.app.model.SnapPool
import com.scheda.app.model.SnapResult

// ─── 细点视觉口径（与 LEO/AEO 同源；internal 供 DrawingCanvas 草稿视觉复用）──
// 细点画在屏幕像素坐标系里：多层光晕 + 小核 + 中心亮点，尺寸按屏幕物理 px 直接使用。
internal val POLYLINE_DOT_GLOW = listOf(16f to 0.14f, 10f to 0.26f, 6f to 0.48f)
internal const val POLYLINE_DOT_CORE_RADIUS = 4.2f
internal const val POLYLINE_DOT_CENTER_RADIUS = 1.8f

// 待机蓝 / 吸附绿（按 SnapKind 分深浅）/ 橙色系「+」与选中环
internal val POLYLINE_IDLE_GLOW = Color(0xFF2196F3)
internal val POLYLINE_IDLE_CORE = Color(0xFF1565C0)
internal val POLYLINE_IDLE_CENTER = Color(0xFFE3F2FD)
internal val POLYLINE_GLOW_EDGE_SNAP = Color(0xFF34C759)
internal val POLYLINE_GLOW_VERTEX_SNAP = Color(0xFF2E9E4F)
internal val POLYLINE_CORE_EDGE_SNAP = Color(0xFF1B7A33)
internal val POLYLINE_CORE_VERTEX_SNAP = Color(0xFF1B5E20)
internal val POLYLINE_CENTER_SNAP = Color(0xFFE8F5E9)
internal val POLYLINE_SNAP_RING_COLOR = Color(0xFF34C759)
internal val POLYLINE_MID_GLOW = Color(0xFFFF9800)
internal val POLYLINE_MID_CORE = Color(0xFFEF6C00)
internal val POLYLINE_MID_CENTER = Color(0xFFFFF3E0)
internal val POLYLINE_SELECTED_RING_COLOR = Color(0xFFFF9800)
internal val POLYLINE_CLOSE_RING_COLOR = Color(0xFFFF9800)

internal val POLYLINE_SNAP_RING_RADIUS = 14.dp
internal val POLYLINE_SNAP_RING_RADIUS_VERTEX = 15.dp
internal val POLYLINE_SELECTED_RING_RADIUS = 14.dp
internal val POLYLINE_CLOSE_RING_RADIUS = 15.dp

private val POLYLINE_HANDLE_HIT_SIZE = 40.dp
private val POLYLINE_MID_HIT_SIZE = 24.dp

/**
 * 多段线顶点编辑层（全直段与含弧多段线均在顶点数不超过阈值时显示；由 PCO selection 分支叠在 PFO 之后）：
 *
 * - 每个顶点一个 40dp 热区细点（蓝色待机；拖动吸附时按 SnapKind 切绿 + 14/15dp 吸附环；
 *   [selectedVertex] 画橙色选中环）；
 * - 每段一个 24dp 热区橙色「+」细点（闭合含末段；直段为弦中点、弧段为 t=0.5 的弧上点），点按在段中点插顶点；
 * - 拖顶点：屏幕累计位移 ÷ canvasScale 得 raw（起手顶点 + 累计位移，不从吸附点累加），
 *   raw 经 LineSnap 吸附（池排除自身 + gapBucket 分档缓存；18/26/14/20dp 滞回）；
 *   零长保护：新位置距任一邻点 < 屏幕 6dp 不写回；写回走 [PolylineMath.moveVertex]；
 * - 轻点顶点（位移小于 touchSlop）：不移动，回调 [onVertexTap]；拖动过则手势结束回调 [onDragEnd]；
 * - 所有热区在 Initial 通道按下即 consume + onHandleActiveChanged(true)，避免事件漏给画布/PFO。
 *
 * 坐标口径：选择态 stored = world（不叠 selOffset；isTransforming 时父层整个不渲染本层），
 * world → screen = (wx * canvasScale + canvasOffsetX, wy * canvasScale + canvasOffsetY)。
 */
@Composable
fun PolylineEditOverlay(
    polyline: DrawingPrimitive.PolylinePrimitive,
    canvasScale: Float,
    canvasOffsetX: Float,
    canvasOffsetY: Float,
    primitives: List<DrawingPrimitive>,
    excludeIndex: Int = -1,
    selectedVertex: Int? = null,
    showMidHandles: Boolean = true,
    backdrop: Backdrop? = null,
    onPolylineChanged: (DrawingPrimitive.PolylinePrimitive) -> Unit,
    onVertexTap: (Int) -> Unit,
    onInsertVertex: (segIndex: Int, t: Float) -> Unit,
    onHandleActiveChanged: (Boolean) -> Unit,
    onDragEnd: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // 超过阈值的多段线退回 PFO（不生成数千个 Compose 节点）
    if (!PolylineDraftRules.showsVertexHandles(polyline.vertices.size) ||
        polyline.vertices.size < 2
    ) {
        Box(modifier = modifier.fillMaxSize())
        return
    }

    val density = LocalDensity.current
    val touchSlopState = rememberUpdatedState(LocalViewConfiguration.current.touchSlop)
    val polyState = rememberUpdatedState(polyline)
    val csState = rememberUpdatedState(canvasScale)
    val polyChanged = rememberUpdatedState(onPolylineChanged)
    val vertexTap = rememberUpdatedState(onVertexTap)
    val insertVertex = rememberUpdatedState(onInsertVertex)
    val activeCb = rememberUpdatedState(onHandleActiveChanged)
    val dragEndState = rememberUpdatedState(onDragEnd)

    val safeScale = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    val freehandGapPx = with(density) { 6.dp.toPx() }
    // 吸附池重建条件与 LEO/AEO 一致：primitives / excludeIndex 或缩放跨 2^n 档
    val gapBucket = remember(canvasScale) {
        val gapPx = freehandGapPx / canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
        if (gapPx <= 0f) 0 else Math.floor(kotlin.math.log2(gapPx.toDouble())).toInt()
    }
    val snapSource = remember(primitives, excludeIndex) {
        if (excludeIndex >= 0) primitives.filterIndexed { i, _ -> i != excludeIndex } else primitives
    }
    val pool: SnapPool = remember(snapSource, gapBucket) {
        val representativeGap = if (gapBucket == 0) 0f else
            Math.pow(2.0, gapBucket.toDouble()).toFloat()
        LineSnap.buildSnapPool(snapSource, representativeGap)
    }
    val poolState = rememberUpdatedState(pool)

    // 吸附阈值（dp → px → 世界单位；18/26/14/20dp 与 LEO 同口径）
    val thresholds = rememberUpdatedState(
        floatArrayOf(
            18f * density.density / safeScale,
            26f * density.density / safeScale,
            14f * density.density / safeScale,
            20f * density.density / safeScale
        )
    )
    // 零长保护：屏幕 6dp 折算世界单位
    val minLenWorld = rememberUpdatedState(6f * density.density / safeScale)

    // 拖动中的吸附视觉只作用于当前被拖顶点
    var activeDragVertex by remember { mutableStateOf(-1) }
    var dragSnap by remember { mutableStateOf<SnapResult?>(null) }

    fun screenOf(wx: Float, wy: Float): Offset =
        Offset(wx * canvasScale + canvasOffsetX, wy * canvasScale + canvasOffsetY)

    fun vertexDragModifier(index: Int): Modifier = Modifier.pointerInput(index) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down.consume()
            val polyAtDown = polyState.value
            if (index !in polyAtDown.vertices.indices) return@awaitEachGesture
            val base = polyAtDown.vertices[index]
            var latestPoly = polyAtDown
            var accX = 0f
            var accY = 0f
            var prevKey: String? = null
            var dragging = false
            var up = false
            val startPos = down.position
            val slop = touchSlopState.value
            val pointerId = down.id
            activeDragVertex = index
            dragSnap = null
            activeCb.value(true)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = event.changes.firstOrNull { it.id == pointerId } ?: break
                    ch.consume()
                    if (!ch.pressed) {
                        up = true
                        break
                    }
                    accX += ch.position.x - ch.previousPosition.x
                    accY += ch.position.y - ch.previousPosition.y
                    if (!dragging && (ch.position - startPos).getDistance() > slop) {
                        dragging = true
                    }
                    if (!dragging) continue

                    // 从起手顶点 + 累计屏幕位移推自由位置（不从吸附点累加，防吸附期间丢位移）
                    val cs = csState.value.coerceAtLeast(CANVAS_SCALE_MIN)
                    val rawX = base.x + accX / cs
                    val rawY = base.y + accY / cs
                    val th = thresholds.value
                    val hit = LineSnap.snap(
                        px = rawX,
                        py = rawY,
                        pool = poolState.value,
                        vertexEnter = th[0],
                        vertexExit = th[1],
                        edgeEnter = th[2],
                        edgeExit = th[3],
                        prevKey = prevKey
                    )
                    prevKey = hit?.key
                    dragSnap = hit
                    val tx = if (hit != null) hit.x else rawX
                    val ty = if (hit != null) hit.y else rawY
                    if (!tx.isFinite() || !ty.isFinite()) continue

                    val verts = latestPoly.vertices
                    val n = verts.size
                    if (n < 2) continue
                    val minDist = minLenWorld.value
                    val closed = latestPoly.isClosed
                    val prevIdx = (index - 1 + n) % n
                    val nextIdx = (index + 1) % n
                    val blocked = if (closed) {
                        tooClose(tx, ty, verts[prevIdx], minDist) ||
                            tooClose(tx, ty, verts[nextIdx], minDist)
                    } else {
                        (index > 0 && tooClose(tx, ty, verts[index - 1], minDist)) ||
                            (index < n - 1 && tooClose(tx, ty, verts[index + 1], minDist))
                    }
                    if (!blocked) {
                        val moved = PolylineMath.moveVertex(latestPoly, index, Point2D(tx, ty))
                        if (moved != latestPoly) {
                            latestPoly = moved
                            polyChanged.value(moved)
                        }
                    }
                }
            } finally {
                if (dragging) {
                    dragEndState.value()
                } else if (up) {
                    vertexTap.value(index)
                }
                activeDragVertex = -1
                dragSnap = null
                activeCb.value(false)
            }
        }
    }

    fun midTapModifier(segIndex: Int): Modifier = Modifier.pointerInput(segIndex) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            down.consume()
            val startPos = down.position
            val slop = touchSlopState.value
            val pointerId = down.id
            var moved = false
            var up = false
            activeCb.value(true)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = event.changes.firstOrNull { it.id == pointerId } ?: break
                    ch.consume()
                    if (!ch.pressed) {
                        up = true
                        break
                    }
                    if (!moved && (ch.position - startPos).getDistance() > slop) moved = true
                }
            } finally {
                if (up && !moved) {
                    insertVertex.value(segIndex, 0.5f)
                }
                activeCb.value(false)
            }
        }
    }

    val n = polyline.vertices.size
    val segCount = PolylineMath.segmentCount(polyline)

    Box(modifier = modifier.fillMaxSize()) {
        // 段中点「+」手柄先放（命中优先级低于顶点细点）
        if (showMidHandles) {
            for (s in 0 until segCount) {
                val mid = PolylineMath.segmentPointAt(polyline, s, 0.5f)
                if (mid == null) continue
                val center = screenOf(mid.x, mid.y)
                key(-1 - s) {
                    PolylineMidHandleBall(
                        center = center,
                        tapModifier = midTapModifier(s)
                    )
                }
            }
        }

        // 顶点细点最后放：命中优先级 顶点 > 段中点「+」> PFO
        for (i in 0 until n) {
            val v = polyline.vertices[i]
            val center = screenOf(v.x, v.y)
            key(i) {
                PolylineVertexBall(
                    center = center,
                    selected = selectedVertex == i,
                    snap = if (activeDragVertex == i) dragSnap else null,
                    dragModifier = vertexDragModifier(i)
                )
            }
        }
    }
}

private fun tooClose(tx: Float, ty: Float, v: Point2D, minDist: Float): Boolean {
    val dx = tx - v.x
    val dy = ty - v.y
    return dx * dx + dy * dy < minDist * minDist
}

@Composable
private fun PolylineVertexBall(
    center: Offset,
    selected: Boolean,
    snap: SnapResult?,
    dragModifier: Modifier
) {
    val density = LocalDensity.current
    val hitPx = with(density) { POLYLINE_HANDLE_HIT_SIZE.toPx() }

    val glowColor = when (snap?.kind) {
        SnapKind.VERTEX -> POLYLINE_GLOW_VERTEX_SNAP
        SnapKind.EDGE -> POLYLINE_GLOW_EDGE_SNAP
        null -> POLYLINE_IDLE_GLOW
    }
    val coreColor = when (snap?.kind) {
        SnapKind.VERTEX -> POLYLINE_CORE_VERTEX_SNAP
        SnapKind.EDGE -> POLYLINE_CORE_EDGE_SNAP
        null -> POLYLINE_IDLE_CORE
    }
    val centerColor = if (snap != null) POLYLINE_CENTER_SNAP else POLYLINE_IDLE_CENTER

    Box(
        modifier = Modifier
            .offset { IntOffset((center.x - hitPx / 2f).toInt(), (center.y - hitPx / 2f).toInt()) }
            .size(POLYLINE_HANDLE_HIT_SIZE)
            .then(dragModifier),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            // 吸附环（绿，顶点 15dp / 边 14dp）
            if (snap != null) {
                val vertex = snap.kind == SnapKind.VERTEX
                drawCircle(
                    color = POLYLINE_SNAP_RING_COLOR.copy(alpha = if (vertex) 0.8f else 0.55f),
                    radius = (if (vertex) POLYLINE_SNAP_RING_RADIUS_VERTEX else POLYLINE_SNAP_RING_RADIUS).toPx(),
                    center = c,
                    style = Stroke(width = 1.25.dp.toPx())
                )
            }
            // 选中环（橙，画在细点外；与吸附环叠加时保证选中可见）
            if (selected) {
                drawCircle(
                    color = POLYLINE_SELECTED_RING_COLOR.copy(alpha = 0.95f),
                    radius = POLYLINE_SELECTED_RING_RADIUS.toPx(),
                    center = c,
                    style = Stroke(width = 2.dp.toPx())
                )
            }
            for ((rPx, alpha) in POLYLINE_DOT_GLOW) {
                drawCircle(glowColor.copy(alpha = alpha), radius = rPx, center = c)
            }
            drawCircle(coreColor, radius = POLYLINE_DOT_CORE_RADIUS, center = c)
            drawCircle(centerColor, radius = POLYLINE_DOT_CENTER_RADIUS, center = c)
        }
    }
}

@Composable
private fun PolylineMidHandleBall(
    center: Offset,
    tapModifier: Modifier
) {
    val density = LocalDensity.current
    val hitPx = with(density) { POLYLINE_MID_HIT_SIZE.toPx() }

    Box(
        modifier = Modifier
            .offset { IntOffset((center.x - hitPx / 2f).toInt(), (center.y - hitPx / 2f).toInt()) }
            .size(POLYLINE_MID_HIT_SIZE)
            .then(tapModifier),
        contentAlignment = Alignment.Center
    ) {
        // 橙色系同形细点 + 细小「+」符号（点按在段中点插顶点；不吸附、无环、无动画）
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            for ((rPx, alpha) in POLYLINE_DOT_GLOW) {
                drawCircle(POLYLINE_MID_GLOW.copy(alpha = alpha), radius = rPx, center = c)
            }
            drawCircle(POLYLINE_MID_CORE, radius = POLYLINE_DOT_CORE_RADIUS, center = c)
            drawCircle(POLYLINE_MID_CENTER, radius = POLYLINE_DOT_CENTER_RADIUS, center = c)
            val arm = 3.2f
            val strokeW = 1.4f
            drawLine(
                color = POLYLINE_MID_CENTER,
                start = Offset(c.x - arm, c.y),
                end = Offset(c.x + arm, c.y),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = POLYLINE_MID_CENTER,
                start = Offset(c.x, c.y - arm),
                end = Offset(c.x, c.y + arm),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }
    }
}
