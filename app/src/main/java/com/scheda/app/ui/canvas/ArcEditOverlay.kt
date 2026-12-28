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
import androidx.compose.runtime.key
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
import com.scheda.app.model.ARC_MAX_HANDLE_SWEEP
import com.scheda.app.model.ArcMath
import com.scheda.app.model.CANVAS_SCALE_MIN
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.LineSnap
import com.scheda.app.model.PendingEdit
import com.scheda.app.model.Point2D
import com.scheda.app.model.SnapKind
import com.scheda.app.model.SnapPool
import com.scheda.app.model.SnapResult
import com.scheda.app.model.arcHandlePoints
import com.scheda.app.model.arcMinChordWorld
import com.scheda.app.model.dragSelectedArcEndpoint
import com.scheda.app.model.dragSelectedArcMidHandle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// 端点细点：屏幕常量尺寸（与 LineEndpointOverlay 同口径，不随画布缩放变）
private val ArcEndpointHitSize = 40.dp
private val ArcEndpointRingRadius = 14.dp
private val ArcEndpointRingRadiusVertex = 15.dp
// 吸附波纹：从细点光晕外沿附近起步扩散到最大半径
private val ArcRippleStart = 6.dp
private val ArcRippleMax = 26.dp
// 弧中点手柄：约 24dp 热区，同形细点但换橙色系色心，与蓝色端点区分（不吸附、不播波纹）
private val ArcMidHitSize = 24.dp

// 端点细点配色：待机主题蓝系，吸附切绿色系（边/顶点深浅区分），沿用 LineEndpointOverlay
private val ArcGlowIdle = Color(0xFF2196F3)
private val ArcGlowEdgeSnap = Color(0xFF34C759)
private val ArcGlowVertexSnap = Color(0xFF2E9E4F)
private val ArcCoreIdle = Color(0xFF1565C0)
private val ArcCoreEdgeSnap = Color(0xFF1B7A33)
private val ArcCoreVertexSnap = Color(0xFF1B5E20)
private val ArcCenterIdle = Color(0xFFE3F2FD)
private val ArcCenterSnap = Color(0xFFE8F5E9)
private val ArcSnapRingColor = Color(0xFF34C759)

// 弧中点手柄配色：橙色系色心（不吸附，恒定色）
private val ArcMidGlowIdle = Color(0xFFFF9800)
private val ArcMidCoreIdle = Color(0xFFEF6C00)
private val ArcMidCenterIdle = Color(0xFFFFF3E0)

// 细点形状口径（与 LineEndpointOverlay / DrawingCanvas 拉伸高亮一致）：多层光晕 + 小核 + 中心亮点，
// 屏幕物理 px 口径直接使用。
private val ArcDotGlow = listOf(16f to 0.14f, 10f to 0.26f, 6f to 0.48f)
private const val ArcDotCoreRadius = 4.2f
private const val ArcDotCenterRadius = 1.8f

// 弧身命中带：40dp 高，沿弧按屏幕弧长采样（每段约 56px，4~72 段）
private val ArcBodyHitHeight = 40.dp
private const val ArcBodySegmentTargetPx = 56f
private const val ArcBodyMinSteps = 4
private const val ArcBodyMaxSteps = 72

/**
 * 圆弧编辑层（待确认 / 单选正圆弧共用）：
 * - 两个端点细点（40dp 热区 + 吸附环 + 首次命中波纹）在弧两端，可拖动改弦长/半径/方位，
 *   保持包含角 bulge 与另一端固定，靠近其它图元顶点/边/圆弧时吸附；
 * - 弧中点手柄（约 24dp 热区、橙色色心、不吸附）在弧中点，拖动改半径/曲率（死区翻面 / 300° 限幅由 ArcMath 保证）；
 * - 弧身命中带沿弧采样为若干透明旋转 Box（40dp 高），拖动整体平移（onBodyDrag 传世界增量）；
 * - 命中优先级：端点 > 弧中点 > 弧身（后放置的兄弟节点在 Compose 命中测试中优先）；
 * - 坐标口径：stored（图元存储坐标）→ world（pendingEdit 变换或 offset 平移）→ screen（画布缩放/平移）。
 *   待确认模式下 stored→world 走 pendingEditApplyToPoint，world→stored 走其严格逆变换；
 *   选择态下 stored→world 加 offsetX/Y，world→stored 减 offsetX/Y。
 *
 * 拖拽期间父层通过 onArcChanged 回写图元，arc prop 每帧变化：各 pointerInput key 保持稳定，
 * 内部用 rememberUpdatedState 与本地 latestArc 避免闭包旧值 / 手势重建丢失。
 */
@Composable
fun ArcEditOverlay(
    arc: DrawingPrimitive.ArcPrimitive,
    canvasScale: Float,
    canvasOffsetX: Float,
    canvasOffsetY: Float,
    primitives: List<DrawingPrimitive>,
    excludeIndex: Int = -1,
    offsetX: Float = 0f,
    offsetY: Float = 0f,
    pendingEdit: PendingEdit? = null,
    /** 毛玻璃背景（保留参数以兼容既有调用方；手柄细点改为直接绘制，不再使用玻璃球） */
    backdrop: Backdrop? = null,
    onArcChanged: (DrawingPrimitive.ArcPrimitive) -> Unit,
    onBodyDrag: (Float, Float) -> Unit,
    onHandleActiveChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val spec = arc.toArcSpec()
    if (!ArcMath.isRenderable(spec)) {
        // 退化 / 非有限弧：不画手柄也不响应手势（父层只应传入可编辑正圆弧，这里兜底）
        Box(modifier = modifier.fillMaxSize())
        return
    }

    val density = LocalDensity.current
    val arcState = rememberUpdatedState(arc)
    val csState = rememberUpdatedState(canvasScale)
    val offXState = rememberUpdatedState(offsetX)
    val offYState = rememberUpdatedState(offsetY)
    val peState = rememberUpdatedState(pendingEdit)
    val arcChanged = rememberUpdatedState(onArcChanged)
    val bodyMove = rememberUpdatedState(onBodyDrag)
    val activeCb = rememberUpdatedState(onHandleActiveChanged)
    val densityValue = rememberUpdatedState(density.density)

    val safeScale = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    // 仅正圆弧显示弧中点手柄、允许吸附/曲率编辑；椭圆弧兜底只画端点 + 弧身
    val circular = ArcMath.isCircular(abs(arc.rx), abs(arc.ry))

    // 手绘抽稀间距：屏幕 6dp 折算成世界单位，量化到 2^n 档（池重建条件与 LineEndpointOverlay 一致）。
    val freehandGapPx = with(density) { 6.dp.toPx() }
    val gapBucket = remember(canvasScale) {
        val gapPx = freehandGapPx / canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
        if (gapPx <= 0f) 0 else Math.floor(kotlin.math.log2(gapPx.toDouble())).toInt()
    }
    // 选择态下这条弧自身也在 primitives 里——必须排除，否则端点会被吸回原位。
    val snapSource = remember(primitives, excludeIndex) {
        if (excludeIndex >= 0) primitives.filterIndexed { i, _ -> i != excludeIndex } else primitives
    }
    val pool: SnapPool = remember(snapSource, gapBucket) {
        val representativeGap = if (gapBucket == 0) 0f else
            Math.pow(2.0, gapBucket.toDouble()).toFloat()
        LineSnap.buildSnapPool(snapSource, representativeGap)
    }
    val poolState = rememberUpdatedState(pool)

    // 吸附阈值（dp 经屏幕密度换算，再折算到世界单位；与 LineEndpointOverlay 同口径）
    val thresholds = rememberUpdatedState(
        floatArrayOf(
            with(density) { 18.dp.toPx() } / safeScale,   // vertexEnter
            with(density) { 26.dp.toPx() } / safeScale,   // vertexExit
            with(density) { 14.dp.toPx() } / safeScale,   // edgeEnter
            with(density) { 20.dp.toPx() } / safeScale    // edgeExit
        )
    )
    // 弧中点死区：屏幕 6dp 折算世界单位，至少 1.5 世界单位
    val minSagittaState = rememberUpdatedState(
        maxOf(with(density) { 6.dp.toPx() } / safeScale, 1.5f)
    )

    var startSnap by remember { mutableStateOf<SnapResult?>(null) }
    var endSnap by remember { mutableStateOf<SnapResult?>(null) }
    var startSeq by remember { mutableIntStateOf(0) }
    var endSeq by remember { mutableIntStateOf(0) }

    val startPulse = remember { Animatable(1f) }
    val endPulse = remember { Animatable(1f) }

    // 整体平移（NudgePad / 拖弧身）会让端点离开原吸附点，吸附态随之失效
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

    val handles = arcHandlePoints(arc)
    val startScreen = arcStoredToScreen(
        handles.start.x, handles.start.y,
        canvasScale, canvasOffsetX, canvasOffsetY, offsetX, offsetY, pendingEdit
    )
    val midScreen = arcStoredToScreen(
        handles.mid.x, handles.mid.y,
        canvasScale, canvasOffsetX, canvasOffsetY, offsetX, offsetY, pendingEdit
    )
    val endScreen = arcStoredToScreen(
        handles.end.x, handles.end.y,
        canvasScale, canvasOffsetX, canvasOffsetY, offsetX, offsetY, pendingEdit
    )

    // 弧身命中带：沿弧采样成若干段（屏幕坐标下裁剪为旋转矩形），随 pendingEdit 变换/画布变换自动重算
    val bodySegments: List<ArcBodySegment> = run {
        val approxPts = ArcMath.samplePolyline(spec, 16).map {
            arcStoredToScreen(
                it.x, it.y,
                canvasScale, canvasOffsetX, canvasOffsetY, offsetX, offsetY, pendingEdit
            )
        }
        var approxLen = 0f
        for (i in 1 until approxPts.size) {
            val dx = approxPts[i].x - approxPts[i - 1].x
            val dy = approxPts[i].y - approxPts[i - 1].y
            approxLen += sqrt(dx * dx + dy * dy)
        }
        if (approxLen <= 1f) {
            emptyList<ArcBodySegment>()
        } else {
            val steps = ceil(approxLen / ArcBodySegmentTargetPx).toInt()
                .coerceIn(ArcBodyMinSteps, ArcBodyMaxSteps)
            val pts = ArcMath.samplePolyline(spec, steps).map {
                arcStoredToScreen(
                    it.x, it.y,
                    canvasScale, canvasOffsetX, canvasOffsetY, offsetX, offsetY, pendingEdit
                )
            }
            val out = ArrayList<ArcBodySegment>(steps)
            for (i in 0 until steps) {
                val a = pts[i]
                val b = pts[i + 1]
                val vx = b.x - a.x
                val vy = b.y - a.y
                val len = sqrt(vx * vx + vy * vy)
                if (len > 1f) {
                    out += ArcBodySegment(
                        midX = (a.x + b.x) * 0.5f,
                        midY = (a.y + b.y) * 0.5f,
                        lengthPx = len,
                        angleRad = atan2(vy, vx)
                    )
                }
            }
            out
        }
    }

    fun endpointDrag(isStart: Boolean): Modifier = Modifier.pointerInput(isStart) {
        var baseX = 0f
        var baseY = 0f
        var accX = 0f
        var accY = 0f
        var prevKey: String? = null
        var hadSnap = false
        var latestArc: DrawingPrimitive.ArcPrimitive? = null

        detectDragGestures(
            onDragStart = {
                val l = arcState.value
                val s = l.toArcSpec()
                val base = if (isStart) ArcMath.startPoint(s) else ArcMath.endPoint(s)
                baseX = base.x
                baseY = base.y
                latestArc = l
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
                val curArc = latestArc ?: arcState.value
                val curCircular = ArcMath.isCircular(abs(curArc.rx), abs(curArc.ry))
                val cs = csState.value.coerceAtLeast(CANVAS_SCALE_MIN)
                val pe = peState.value
                val offX = offXState.value
                val offY = offYState.value
                // 屏幕累计增量 → world (/cs) → stored 增量（pendingEdit 逆线性：逆旋 + /scale）
                val delta = arcScreenDeltaToStoredDelta(accX, accY, cs, pe)
                val rawX = baseX + delta.x
                val rawY = baseY + delta.y
                // 吸附判定必须用真实世界坐标（含 pendingEdit / offset），
                // 否则按过 NudgePad / 拖过弧身之后再拖端点，吸附位置会整体偏一个 offset。
                val probe = arcStoredToWorld(rawX, rawY, offX, offY, pe)
                val th = thresholds.value
                val hit = if (curCircular) LineSnap.snap(
                    px = probe.x, py = probe.y,
                    pool = poolState.value,
                    vertexEnter = th[0], vertexExit = th[1],
                    edgeEnter = th[2], edgeExit = th[3],
                    prevKey = prevKey
                ) else null
                prevKey = hit?.key
                if (isStart) startSnap = hit else endSnap = hit
                if (hit != null && !hadSnap) {
                    if (isStart) startSeq++ else endSeq++
                }
                hadSnap = hit != null

                // 命中点 world → stored 逆变换（offset/pivot/rotation/scale 全部减回），未命中用自由位置
                val target = if (hit != null) {
                    arcWorldToStored(hit.x, hit.y, offX, offY, pe)
                } else {
                    Point2D(rawX, rawY)
                }
                val newArc = dragSelectedArcEndpoint(
                    curArc, isStart, target.x, target.y,
                    minChord = arcMinChordWorld(cs, densityValue.value)
                )
                if (newArc != null) {
                    latestArc = newArc
                    arcChanged.value(newArc)
                }
            }
        )
    }

    fun midHandleDrag(): Modifier = Modifier.pointerInput(Unit) {
        var baseX = 0f
        var baseY = 0f
        var accX = 0f
        var accY = 0f
        var latestArc: DrawingPrimitive.ArcPrimitive? = null

        detectDragGestures(
            onDragStart = {
                val l = arcState.value
                val m = ArcMath.midPoint(l.toArcSpec())
                baseX = m.x
                baseY = m.y
                latestArc = l
                accX = 0f
                accY = 0f
                activeCb.value(true)
            },
            onDragEnd = { activeCb.value(false) },
            onDragCancel = { activeCb.value(false) },
            onDrag = { change, dragAmount ->
                change.consume()
                accX += dragAmount.x
                accY += dragAmount.y
                val curArc = latestArc ?: arcState.value
                val cs = csState.value.coerceAtLeast(CANVAS_SCALE_MIN)
                val pe = peState.value
                // 手指相对手柄中心的位移（stored）：累计屏幕增量 → world → stored，纯 1:1 跟手，无吸附
                val delta = arcScreenDeltaToStoredDelta(accX, accY, cs, pe)
                val fingerX = baseX + delta.x
                val fingerY = baseY + delta.y
                val newArc = dragSelectedArcMidHandle(
                    curArc, fingerX, fingerY,
                    minSagitta = minSagittaState.value,
                    maxSweep = ARC_MAX_HANDLE_SWEEP,
                    minChord = arcMinChordWorld(cs, densityValue.value)
                )
                if (newArc != null) {
                    latestArc = newArc
                    arcChanged.value(newArc)
                }
            }
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 吸附环 + 首次命中波纹（画在端点细点之下；弧中点不吸附无波纹）
        Canvas(Modifier.fillMaxSize()) {
            fun drawSnapFx(center: Offset, snap: SnapResult?, pulse: Float) {
                if (snap == null) return
                val vertex = snap.kind == SnapKind.VERTEX
                drawCircle(
                    color = ArcSnapRingColor.copy(alpha = if (vertex) 0.8f else 0.55f),
                    radius = (if (vertex) ArcEndpointRingRadiusVertex else ArcEndpointRingRadius).toPx(),
                    center = center,
                    style = Stroke(width = 1.25.dp.toPx())
                )
                if (pulse < 1f) {
                    val t = pulse.coerceIn(0f, 1f)
                    val r0 = ArcRippleStart
                    drawCircle(
                        color = ArcSnapRingColor.copy(alpha = 0.42f * (1f - t)),
                        radius = (r0 + (ArcRippleMax - r0) * t).toPx(),
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                }
            }
            drawSnapFx(startScreen, startSnap, startPulse.value)
            drawSnapFx(endScreen, endSnap, endPulse.value)
        }

        // 弧身拖动：沿弧采样的透明旋转命中带（高 40dp）。每段独立 pointerInput，
        // graphicsLayer 必须在 pointerInput 之前，命中测试才按旋转后的矩形边界走。
        for ((index, segment) in bodySegments.withIndex()) {
            key(index) {
                ArcBodyHitSegment(
                    segment = segment,
                    bodyMove = bodyMove.value,
                    activeCb = activeCb.value,
                    canvasScale = canvasScale
                )
            }
        }

        // 弧中点手柄（仅正圆弧；优先级低于端点、高于弧身）
        if (circular) {
            ArcMidHandleBall(
                center = midScreen,
                dragModifier = midHandleDrag()
            )
        }

        // 端点细点最后放置：命中优先级 端点 > 弧中点 > 弧身
        ArcEndpointBall(
            center = startScreen,
            snap = startSnap,
            pulse = startPulse.value,
            dragModifier = endpointDrag(true)
        )
        ArcEndpointBall(
            center = endScreen,
            snap = endSnap,
            pulse = endPulse.value,
            dragModifier = endpointDrag(false)
        )
    }
}

// ─── 坐标变换（stored ↔ world ↔ screen） ─────────────────────

/** stored → world：待确认态走 pendingEditApplyToPoint（scale → 绕 pivot 旋转 → offset）；否则只加选择平移 offset。 */
private fun arcStoredToWorld(
    x: Float,
    y: Float,
    offsetX: Float,
    offsetY: Float,
    pendingEdit: PendingEdit?
): Point2D {
    if (pendingEdit != null) {
        val w = pendingEditApplyToPoint(Offset(x, y), pendingEdit)
        return Point2D(w.x, w.y)
    }
    return Point2D(x + offsetX, y + offsetY)
}

/**
 * world → stored：pendingEdit 的严格逆变换
 * （先减 offset，再减 pivot、逆旋、除以 scaleX/Y、加回 pivot，scale 0 保护）；否则减 offset。
 */
private fun arcWorldToStored(
    wx: Float,
    wy: Float,
    offsetX: Float,
    offsetY: Float,
    pendingEdit: PendingEdit?
): Point2D {
    val pe = pendingEdit ?: return Point2D(wx - offsetX, wy - offsetY)
    val dx = wx - pe.pivotX - pe.offsetX
    val dy = wy - pe.pivotY - pe.offsetY
    val c = cos(pe.rotation)
    val s = sin(pe.rotation)
    val lx = dx * c + dy * s
    val ly = -dx * s + dy * c
    val sx = if (abs(pe.scaleX) > 1e-6f) pe.pivotX + lx / pe.scaleX else pe.pivotX
    val sy = if (abs(pe.scaleY) > 1e-6f) pe.pivotY + ly / pe.scaleY else pe.pivotY
    return Point2D(sx, sy)
}

/** stored → screen：先经 stored→world，再乘画布缩放加画布平移。 */
private fun arcStoredToScreen(
    x: Float,
    y: Float,
    canvasScale: Float,
    canvasOffsetX: Float,
    canvasOffsetY: Float,
    offsetX: Float,
    offsetY: Float,
    pendingEdit: PendingEdit?
): Offset {
    val w = arcStoredToWorld(x, y, offsetX, offsetY, pendingEdit)
    val cs = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    return Offset(w.x * cs + canvasOffsetX, w.y * cs + canvasOffsetY)
}

/**
 * 屏幕累计增量 → stored 增量：先 /画布缩放 得 world 增量，
 * 待确认态再做 pendingEdit 逆线性（逆旋 + 除以 scaleX/Y），否则原样。
 */
private fun arcScreenDeltaToStoredDelta(
    dxScreen: Float,
    dyScreen: Float,
    canvasScale: Float,
    pendingEdit: PendingEdit?
): Point2D {
    val cs = canvasScale.coerceAtLeast(CANVAS_SCALE_MIN)
    val wx = dxScreen / cs
    val wy = dyScreen / cs
    val pe = pendingEdit ?: return Point2D(wx, wy)
    val c = cos(pe.rotation)
    val s = sin(pe.rotation)
    val lx = wx * c + wy * s
    val ly = -wx * s + wy * c
    val sx = if (abs(pe.scaleX) > 1e-6f) lx / pe.scaleX else 0f
    val sy = if (abs(pe.scaleY) > 1e-6f) ly / pe.scaleY else 0f
    return Point2D(sx, sy)
}

// ─── 命中带 / 手柄视觉 ───────────────────────────────────────

private data class ArcBodySegment(
    val midX: Float,
    val midY: Float,
    val lengthPx: Float,
    val angleRad: Float
)

@Composable
private fun ArcBodyHitSegment(
    segment: ArcBodySegment,
    bodyMove: (Float, Float) -> Unit,
    activeCb: (Boolean) -> Unit,
    canvasScale: Float
) {
    val density = LocalDensity.current
    val segmentState = rememberUpdatedState(segment)
    val moveState = rememberUpdatedState(bodyMove)
    val activeState = rememberUpdatedState(activeCb)
    val csState = rememberUpdatedState(canvasScale)
    val heightPx = with(density) { ArcBodyHitHeight.toPx() }
    val widthDp = with(density) { segment.lengthPx.toDp() }

    Box(
        modifier = Modifier
            .offset {
                val cur = segmentState.value
                IntOffset((cur.midX - cur.lengthPx / 2f).toInt(), (cur.midY - heightPx / 2f).toInt())
            }
            .size(widthDp, ArcBodyHitHeight)
            // graphicsLayer 必须在 pointerInput 之前，命中测试才按旋转后的矩形边界走；
            // 放在后面会退化成未旋转的水平 axis-aligned 带，弧身按上去点不中。
            .graphicsLayer {
                rotationZ = Math.toDegrees(segmentState.value.angleRad.toDouble()).toFloat()
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { activeState.value(true) },
                    onDragEnd = { activeState.value(false) },
                    onDragCancel = { activeState.value(false) },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        // dragAmount 是旋转层逆变换后的局部坐标（= R(-θ)·屏幕增量），
                        // 直接用会让弧身拖动方向偏移。转回屏幕增量：
                        // d_screen = R(θ)·dragAmount，再除以画布缩放得到世界增量。
                        val angle = segmentState.value.angleRad
                        val c = cos(angle)
                        val s = sin(angle)
                        val cs = csState.value.coerceAtLeast(CANVAS_SCALE_MIN)
                        moveState.value(
                            (dragAmount.x * c - dragAmount.y * s) / cs,
                            (dragAmount.x * s + dragAmount.y * c) / cs
                        )
                    }
                )
            }
    )
}

@Composable
private fun ArcEndpointBall(
    center: Offset,
    snap: SnapResult?,
    pulse: Float,
    dragModifier: Modifier
) {
    val density = LocalDensity.current
    val hitPx = with(density) { ArcEndpointHitSize.toPx() }

    // 光晕色：待机蓝，吸附切绿（边/顶点用不同深浅区分，按 hit.kind 切换）
    val glowColor by animateColorAsState(
        targetValue = when (snap?.kind) {
            SnapKind.VERTEX -> ArcGlowVertexSnap
            SnapKind.EDGE -> ArcGlowEdgeSnap
            null -> ArcGlowIdle
        },
        animationSpec = tween(180),
        label = "arcEndpointGlow"
    )
    val coreColor by animateColorAsState(
        targetValue = when (snap?.kind) {
            SnapKind.VERTEX -> ArcCoreVertexSnap
            SnapKind.EDGE -> ArcCoreEdgeSnap
            null -> ArcCoreIdle
        },
        animationSpec = tween(180),
        label = "arcEndpointCore"
    )
    val centerColor by animateColorAsState(
        targetValue = if (snap != null) ArcCenterSnap else ArcCenterIdle,
        animationSpec = tween(180),
        label = "arcEndpointCenter"
    )
    val scale = 1f + 0.14f * sin(PI.toFloat() * pulse.coerceIn(0f, 1f))

    Box(
        modifier = Modifier
            .offset { IntOffset((center.x - hitPx / 2f).toInt(), (center.y - hitPx / 2f).toInt()) }
            .size(ArcEndpointHitSize)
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
            for ((rPx, alpha) in ArcDotGlow) {
                drawCircle(glowColor.copy(alpha = alpha), radius = rPx, center = c)
            }
            drawCircle(coreColor, radius = ArcDotCoreRadius, center = c)
            drawCircle(centerColor, radius = ArcDotCenterRadius, center = c)
        }
    }
}

@Composable
private fun ArcMidHandleBall(
    center: Offset,
    dragModifier: Modifier
) {
    val density = LocalDensity.current
    val hitPx = with(density) { ArcMidHitSize.toPx() }

    Box(
        modifier = Modifier
            .offset { IntOffset((center.x - hitPx / 2f).toInt(), (center.y - hitPx / 2f).toInt()) }
            .size(ArcMidHitSize)
            .then(dragModifier),
        contentAlignment = Alignment.Center
    ) {
        // 与端点同形细点，橙色系色心（不吸附，无吸附环/波纹/动画）
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            for ((rPx, alpha) in ArcDotGlow) {
                drawCircle(ArcMidGlowIdle.copy(alpha = alpha), radius = rPx, center = c)
            }
            drawCircle(ArcMidCoreIdle, radius = ArcDotCoreRadius, center = c)
            drawCircle(ArcMidCenterIdle, radius = ArcDotCenterRadius, center = c)
        }
    }
}
