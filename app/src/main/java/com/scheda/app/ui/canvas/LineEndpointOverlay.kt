package com.scheda.app.ui.canvas

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.scheda.app.model.CANVAS_SCALE_MIN
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineAxisLock
import com.scheda.app.model.LineSnap
import com.scheda.app.model.SnapKind
import com.scheda.app.model.SnapResult
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// 端点细点：屏幕常量尺寸（和 PFO 手柄一致，不随画布缩放变）
private val EndpointHitSize = 40.dp
private val EndpointRingRadius = 14.dp
private val EndpointRingRadiusVertex = 15.dp
// 吸附波纹：从细点光晕外沿附近起步扩散到最大半径
private val EndpointRippleStart = 6.dp
private val EndpointRippleMax = 26.dp

// 细点配色：待机用主题蓝系（浅灰画布 #F0F0F0 与深色背景 #121212 下都清晰）；吸附仍切绿色系，
// 继续用颜色区分边吸附（偏 #34C759）与顶点吸附（偏 #2E9E4F）。
private val GlowIdle = Color(0xFF2196F3)
private val GlowEdgeSnap = Color(0xFF34C759)
private val GlowVertexSnap = Color(0xFF2E9E4F)
private val CoreIdle = Color(0xFF1565C0)
private val CoreEdgeSnap = Color(0xFF1B7A33)
private val CoreVertexSnap = Color(0xFF1B5E20)
private val CenterIdle = Color(0xFFE3F2FD)
private val CenterSnap = Color(0xFFE8F5E9)
private val SnapRingColor = Color(0xFF34C759)

// 细点形状口径（与 DrawingCanvas 拉伸高亮的顶点光点一致）：多层光晕 + 小核 + 中心亮点。
// 这里画在屏幕像素坐标系里，尺寸直接按屏幕物理 px 用，不再经 dp 放大。
private val EndpointDotGlow = listOf(16f to 0.14f, 10f to 0.26f, 6f to 0.48f)
private const val EndpointDotCoreRadius = 4.2f
private const val EndpointDotCenterRadius = 1.8f

/**
 * 直线待确认的端点编辑层：两个细点（多层蓝色光晕 + 小核 + 中心亮点）直接压在线的两端上，
 * 替代整套框 + 旋转/缩放手柄。
 *
 * - 拖动端点改线长/角度，另一端固定，1:1 跟手（手指世界位移直接累加到端点）；
 * - 正交锁定（[orthoLocked]）时只沿这条线自己的方向伸缩，角度不变，吸附暂停；
 * - 靠近其它线段/角点/交点/圆周时吸附，顶点级（端点、角点、交点、圆心）优先于边级；
 * - 首次吸附播一次波纹 + 细点轻弹 + 变绿，吸附视觉仍走绿色吸附环/波纹；沿同一目标继续滑动不重播（靠 key 判定）。
 */
@Composable
fun LineEndpointOverlay(
    line: DrawingPrimitive.LinePrimitive,
    offsetX: Float,
    offsetY: Float,
    canvasScale: Float,
    canvasOffsetX: Float,
    canvasOffsetY: Float,
    primitives: List<DrawingPrimitive>,
    /** 吸附池要排除的自身索引（选择态下这条线已在 primitives 里；待确认态传 -1） */
    excludeIndex: Int = -1,
    /** 正交锁定：端点只沿这条线自己的方向移动（另一端固定，线角度不变） */
    orthoLocked: Boolean = false,
    /** 毛玻璃背景（保留参数以兼容既有调用方；端点细点改为直接绘制，不再使用玻璃球） */
    backdrop: Backdrop?,
    onMoveEndpoint: (isStart: Boolean, x: Float, y: Float) -> Unit,
    onBodyDrag: (dx: Float, dy: Float) -> Unit,
    onHandleActiveChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val lineState = rememberUpdatedState(line)
    val csState = rememberUpdatedState(canvasScale)
    val moveState = rememberUpdatedState(onMoveEndpoint)
    val bodyMove = rememberUpdatedState(onBodyDrag)
    val activeCb = rememberUpdatedState(onHandleActiveChanged)
    val orthoState = rememberUpdatedState(orthoLocked)

    val safeScale = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    val minLenPx = with(density) { 6.dp.toPx() }
    // 手绘简化间距：屏幕 6dp 折算成世界单位。缩放越小手绘点在屏幕上越挤，抽稀越狠——这是正确行为。
    val freehandGapPx = with(density) { 6.dp.toPx() }
    // 吸附池的重建条件：图元集合变化、或缩放跨过一档。
    // 不能每次 canvasScale 变都重建——7901 个图元逐个 simplify 一遍，缩放期间每帧都重建一次。
    // 量化到 2 的整数次幂：同一档内点距差异不到 2 倍，吸附结果在像素上难以分辨，但省掉了绝大部分重建。
    val gapBucket = remember(canvasScale) {
        val gapPx = freehandGapPx / canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
        if (gapPx <= 0f) 0 else Math.floor(kotlin.math.log2(gapPx.toDouble())).toInt()
    }
    // 选择态下这条线自身也在 primitives 里——必须排除，否则端点会被吸回原位。
    val snapPool = remember(primitives, excludeIndex) {
        if (excludeIndex >= 0) primitives.filterIndexed { i, _ -> i != excludeIndex } else primitives
    }
    val pool = remember(snapPool, gapBucket) {
        // 用该档的**代表**间距建池（2^n），而不是每帧的精确值：同一档内结果一致，避免重建后吸附点漂移。
        val representativeGap = if (gapBucket == 0) 0f else
            Math.pow(2.0, gapBucket.toDouble()).toFloat()
        LineSnap.buildPool(snapPool, representativeGap)
    }

    val thresholds = rememberUpdatedState(
        floatArrayOf(
            with(density) { 18.dp.toPx() } / safeScale,   // vertexEnter
            with(density) { 26.dp.toPx() } / safeScale,   // vertexExit
            with(density) { 14.dp.toPx() } / safeScale,   // edgeEnter
            with(density) { 20.dp.toPx() } / safeScale    // edgeExit
        )
    )

    var startSnap by remember { mutableStateOf<SnapResult?>(null) }
    var endSnap by remember { mutableStateOf<SnapResult?>(null) }
    var startSeq by remember { mutableIntStateOf(0) }
    var endSeq by remember { mutableIntStateOf(0) }

    val startPulse = remember { Animatable(1f) }
    val endPulse = remember { Animatable(1f) }

    // 整体平移（NudgePad / 拖线身）会让端点离开原吸附点，吸附态随之失效
    LaunchedEffect(offsetX, offsetY) {
        startSnap = null
        endSnap = null
    }

    LaunchedEffect(startSeq) {
        if (startSeq > 0) {
            startPulse.snapTo(0f)
            startPulse.animateTo(1f, tween(320, easing = LinearOutSlowInEasing))
        }
    }
    LaunchedEffect(endSeq) {
        if (endSeq > 0) {
            endPulse.snapTo(0f)
            endPulse.animateTo(1f, tween(320, easing = LinearOutSlowInEasing))
        }
    }

    fun screenOf(wx: Float, wy: Float) = Offset(
        (wx + offsetX) * canvasScale + canvasOffsetX,
        (wy + offsetY) * canvasScale + canvasOffsetY
    )

    val startScreen = screenOf(line.startX, line.startY)
    val endScreen = screenOf(line.endX, line.endY)

    fun endpointDrag(isStart: Boolean): Modifier = Modifier.pointerInput(isStart) {
        var baseX = 0f
        var baseY = 0f
        var accX = 0f
        var accY = 0f
        var prevKey: String? = null
        var hadSnap = false
        var axisX = 1f
        var axisY = 0f
        var axisLocked = false

        detectDragGestures(
            onDragStart = {
                val l = lineState.value
                baseX = if (isStart) l.startX else l.endX
                baseY = if (isStart) l.startY else l.endY
                axisLocked = orthoState.value
                if (axisLocked) {
                    val ax = LineAxisLock.axisUnit(l.startX, l.startY, l.endX, l.endY)
                    axisX = ax[0]
                    axisY = ax[1]
                    // 正交期间不走吸附，清掉残留的吸附态（球色/绿环跟着复位）
                    if (isStart) startSnap = null else endSnap = null
                }
                accX = 0f
                accY = 0f
                // 起手若已吸着：退出阈值按该目标算（滞回），且不算“首次吸附”
                val existing = if (isStart) startSnap else endSnap
                prevKey = existing?.key
                hadSnap = existing != null
                activeCb.value(true)
            },
            onDragEnd = { activeCb.value(false) },
            onDragCancel = { activeCb.value(false) },
            onDrag = { change, dragAmount ->
                change.consume()
                // 用「起手端点 + 累计手指位移」推自由位置，而不是从当前（可能被吸附改写的）
                // 端点累加——否则吸附期间手指继续走，端点会丢失那段位移、脱离时错位。
                accX += dragAmount.x
                accY += dragAmount.y
                // primitive 坐标（写回用）不含 pe.offset；吸附判定必须用真实世界坐标（含 offset），
                // 否则按过 NudgePad / 拖过线身之后再拖端点，吸附位置会整体偏一个 offset。
                val cs = csState.value.coerceAtLeast(CANVAS_SCALE_MIN)
                val rawX: Float
                val rawY: Float
                if (axisLocked) {
                    val p = LineAxisLock.project(baseX, baseY, axisX, axisY, accX, accY, cs)
                    rawX = p[0]
                    rawY = p[1]
                } else {
                    rawX = baseX + accX / cs
                    rawY = baseY + accY / cs
                }
                val probeX = rawX + offsetX
                val probeY = rawY + offsetY

                val th = thresholds.value
                val (segs, circles) = pool
                val hit = if (axisLocked) null else LineSnap.snap(
                    px = probeX, py = probeY,
                    segments = segs, circles = circles,
                    vertexEnter = th[0], vertexExit = th[1],
                    edgeEnter = th[2], edgeExit = th[3],
                    prevKey = prevKey
                )
                prevKey = hit?.key
                if (isStart) startSnap = hit else endSnap = hit
                if (hit != null && !hadSnap) {
                    if (isStart) startSeq++ else endSeq++
                }
                hadSnap = hit != null

                val wx = if (hit != null) hit.x - offsetX else rawX
                val wy = if (hit != null) hit.y - offsetY else rawY
                // 零长保护：两端距离小于 6dp（屏幕）时不写回，避免确认出一条看不见的线
                val fixedX = if (isStart) lineState.value.endX else lineState.value.startX
                val fixedY = if (isStart) lineState.value.endY else lineState.value.startY
                val ddx = wx - fixedX
                val ddy = wy - fixedY
                val minLen = minLenPx / cs
                if (ddx * ddx + ddy * ddy >= minLen * minLen) {
                    moveState.value(isStart, wx, wy)
                }
            }
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 波纹 + 常驻吸附环（画在端点细点之下）
        Canvas(Modifier.fillMaxSize()) {
            fun drawSnapFx(center: Offset, snap: SnapResult?, pulse: Float) {
                if (snap == null) return
                val vertex = snap.kind == SnapKind.VERTEX
                drawCircle(
                    color = SnapRingColor.copy(alpha = if (vertex) 0.8f else 0.55f),
                    radius = (if (vertex) EndpointRingRadiusVertex else EndpointRingRadius).toPx(),
                    center = center,
                    style = Stroke(width = 1.25.dp.toPx())
                )
                if (pulse < 1f) {
                    val t = pulse.coerceIn(0f, 1f)
                    val r0 = EndpointRippleStart
                    drawCircle(
                        color = SnapRingColor.copy(alpha = 0.42f * (1f - t)),
                        radius = (r0 + (EndpointRippleMax - r0) * t).toPx(),
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                }
            }
            drawSnapFx(startScreen, startSnap, startPulse.value)
            drawSnapFx(endScreen, endSnap, endPulse.value)
        }

        // 线身拖动：沿线的透明命中带（宽 40dp，与端点热区同宽），保留原来的整体平移手感
        val vx = endScreen.x - startScreen.x
        val vy = endScreen.y - startScreen.y
        val lenPx = sqrt(vx * vx + vy * vy)
        if (lenPx > 1f) {
            val midX = (startScreen.x + endScreen.x) / 2f
            val midY = (startScreen.y + endScreen.y) / 2f
            val bodyW = lenPx.coerceAtMost(4000f)
            val bodyH = with(density) { 40.dp.toPx() }
            val angleRad = atan2(vy, vx)
            val angleDeg = Math.toDegrees(angleRad.toDouble()).toFloat()
            // pointerInput(Unit) 拖拽期间不重建，闭包会捕获首次的角度；用 rememberUpdatedState 读最新值
            val angleRadState = rememberUpdatedState(angleRad)
            Box(
                modifier = Modifier
                    .offset { IntOffset((midX - bodyW / 2f).toInt(), (midY - bodyH / 2f).toInt()) }
                    .size(with(density) { bodyW.toDp() }, 40.dp)
                    // 命中带沿斜线：graphicsLayer 必须在 pointerInput 之前，命中测试才按旋转后的
                    // 矩形边界走；放后面会退化成未旋转的水平 axis-aligned 带，斜线按上去点不中。
                    .graphicsLayer { rotationZ = angleDeg }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { activeCb.value(true) },
                            onDragEnd = { activeCb.value(false) },
                            onDragCancel = { activeCb.value(false) },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                // dragAmount 是旋转层逆变换后的局部坐标（= R(-θ)·屏幕增量），
                                // 直接用会让斜线拖动方向偏移、近竖直表现为反向。转回屏幕增量：
                                // d_screen = R(θ)·dragAmount，再除以画布缩放得到世界增量。
                                val c = cos(angleRadState.value)
                                val s = sin(angleRadState.value)
                                val cs = csState.value.coerceAtLeast(CANVAS_SCALE_MIN)
                                bodyMove.value(
                                    (dragAmount.x * c - dragAmount.y * s) / cs,
                                    (dragAmount.x * s + dragAmount.y * c) / cs
                                )
                            }
                        )
                    }
            )
        }

        EndpointBall(
            center = startScreen,
            snap = startSnap,
            pulse = startPulse.value,
            dragModifier = endpointDrag(true)
        )
        EndpointBall(
            center = endScreen,
            snap = endSnap,
            pulse = endPulse.value,
            dragModifier = endpointDrag(false)
        )
    }
}

@Composable
private fun EndpointBall(
    center: Offset,
    snap: SnapResult?,
    pulse: Float,
    dragModifier: Modifier
) {
    val density = LocalDensity.current
    val hitPx = with(density) { EndpointHitSize.toPx() }

    // 光晕色：待机蓝，吸附切绿（边/顶点用不同深浅区分）
    val glowColor by animateColorAsState(
        targetValue = when (snap?.kind) {
            SnapKind.VERTEX -> GlowVertexSnap
            SnapKind.EDGE -> GlowEdgeSnap
            null -> GlowIdle
        },
        animationSpec = tween(180),
        label = "endpointGlow"
    )
    // 小核色：待机深蓝，吸附对应加深绿
    val coreColor by animateColorAsState(
        targetValue = when (snap?.kind) {
            SnapKind.VERTEX -> CoreVertexSnap
            SnapKind.EDGE -> CoreEdgeSnap
            null -> CoreIdle
        },
        animationSpec = tween(180),
        label = "endpointCore"
    )
    // 中心亮点：待机近白蓝，吸附近白绿
    val centerColor by animateColorAsState(
        targetValue = if (snap != null) CenterSnap else CenterIdle,
        animationSpec = tween(180),
        label = "endpointCenter"
    )
    val scale = 1f + 0.14f * sin(PI.toFloat() * pulse.coerceIn(0f, 1f))

    Box(
        modifier = Modifier
            .offset { IntOffset((center.x - hitPx / 2f).toInt(), (center.y - hitPx / 2f).toInt()) }
            .size(EndpointHitSize)
            .then(dragModifier),
        contentAlignment = Alignment.Center
    ) {
        // 细点画在 40dp 触控热区正中：多层光晕 + 小核 + 中心亮点（屏幕 px 口径，直接按 px 绘制）
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
        ) {
            val c = Offset(size.width / 2f, size.height / 2f)
            for ((rPx, alpha) in EndpointDotGlow) {
                drawCircle(glowColor.copy(alpha = alpha), radius = rPx, center = c)
            }
            drawCircle(coreColor, radius = EndpointDotCoreRadius, center = c)
            drawCircle(centerColor, radius = EndpointDotCenterRadius, center = c)
        }
    }
}
