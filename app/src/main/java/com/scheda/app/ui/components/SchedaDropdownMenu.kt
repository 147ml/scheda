/*
 * Copyright 2022 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified from androidx.compose.material3.DropdownMenuContent /
 * DropdownMenuPositionProvider to remove forced 8dp vertical padding.
 *
 * Scheda 下拉菜单 — 同窗浮层真玻璃版：
 * Popup / Dialog 是独立 Window，采不到页面内 LayerBackdrop（玻璃永远是空的），
 * 因此菜单不再走 Popup：锚点在自己的 Box 里捕获窗口坐标，菜单内容注册进全局
 * GlassMenuHost 单槽，由页面根 Box 末尾的 GlassMenuLayer 统一绘制为真玻璃卡片。
 * 定位候选与 transformOrigin 算法沿用 Material3 的对应实现。
 */
package com.scheda.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.scheda.app.ui.theme.LocalSchedaColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** 菜单槽：主菜单与级联子菜单各占一槽，子菜单才能与主菜单同屏并压住它。 */
enum class GlassMenuSlot { PRIMARY, SECONDARY }

/** 菜单注册数据：锚点布局坐标（live State，读时实时换算窗口矩形）+ 内容 + 关闭回调。 */
class GlassMenuSpec(
    val owner: Any,
    val anchorCoords: State<LayoutCoordinates?>,
    val minWidth: Dp,
    val fallbackColor: Color,
    val shadowElevation: Dp,
    /** true = 菜单右缘与锚点右缘对齐；右上角菜单应启用，避免贴着图标左侧展开。 */
    val alignEnd: Boolean,
    val onDismissRequest: () -> Unit,
    val contentModifier: Modifier,
    val content: @Composable ColumnScope.() -> Unit,
    val slot: GlassMenuSlot = GlassMenuSlot.PRIMARY,
)

/** 全局菜单槽：每个槽至多一个菜单；子菜单叠在主菜单之上。 */
object GlassMenuHost {
    var primary by mutableStateOf<GlassMenuSpec?>(null)
        private set
    var secondary by mutableStateOf<GlassMenuSpec?>(null)
        private set

    fun show(s: GlassMenuSpec) {
        when (s.slot) {
            GlassMenuSlot.PRIMARY -> primary = s
            GlassMenuSlot.SECONDARY -> secondary = s
        }
    }
    fun hide(owner: Any, slot: GlassMenuSlot = GlassMenuSlot.PRIMARY) {
        if (slot == GlassMenuSlot.PRIMARY && primary?.owner === owner) primary = null
        if (slot == GlassMenuSlot.SECONDARY && secondary?.owner === owner) secondary = null
    }
    fun clear() { primary = null; secondary = null }
}

/**
 * 菜单浮层：放在页面根 Box 的最末尾（必须在所有 layerBackdrop 捕获层之外，自指循环铁律）。
 * 主菜单与级联子菜单同屏绘制，子菜单后声明 → z 序更高，压住主菜单右侧一小条。
 * 菜单关闭且退场动画结束后移除命中层，不拦截画布手势。
 */
@Composable
fun GlassMenuLayer(backdrop: Backdrop?, modifier: Modifier = Modifier) {
    val primary = GlassMenuHost.primary
    val secondary = GlassMenuHost.secondary
    // 菜单关闭后卡片还要播退场动画；只有动画也结束才移除全屏命中层。
    // 关键：完全关闭时不能常驻 pointerInput，否则会进入画布每次触摸的命中链。
    var primaryVisible by remember { mutableStateOf(false) }
    var secondaryVisible by remember { mutableStateOf(false) }
    val active = primary != null || secondary != null || primaryVisible || secondaryVisible

    val primaryMenu = primary
    val secondaryMenu = secondary
    val dismiss: () -> Unit = {
        if (primaryMenu != null) primaryMenu.onDismissRequest()
        else secondaryMenu?.onDismissRequest?.invoke()
    }
    val dismissState = rememberUpdatedState(dismiss)
    BackHandler(enabled = active) { dismissState.value() }
    DisposableEffect(Unit) { onDispose { GlassMenuHost.clear() } }

    var layerSize by remember { mutableStateOf(IntSize.Zero) }
    var layerOrigin by remember { mutableStateOf(IntOffset.Zero) }
    var cascadeAnchor by remember { mutableStateOf<IntRect?>(null) }
    LaunchedEffect(primary) { if (primary == null) cascadeAnchor = null }

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned {
                layerSize = it.size
                val b = it.boundsInWindow()
                layerOrigin = IntOffset(b.left.roundToInt(), b.top.roundToInt())
            }
            .then(
                if (active) Modifier.pointerInput(Unit) { detectTapGestures { dismissState.value() } }
                else Modifier
            )
    ) {
        GlassMenuCard(
            spec = primary, backdrop = backdrop,
            layerSize = layerSize, layerOrigin = layerOrigin,
            cascadeAnchor = null, onMeasured = { r -> if (cascadeAnchor != r) cascadeAnchor = r },
            isCascade = false, onVisible = { primaryVisible = it },
        )
        GlassMenuCard(
            spec = secondary, backdrop = backdrop,
            layerSize = layerSize, layerOrigin = layerOrigin,
            cascadeAnchor = cascadeAnchor, onMeasured = {},
            isCascade = true, onVisible = { secondaryVisible = it },
        )
    }
}

/** 子菜单压住主菜单的宽度（px，布局时换算）。 */
private const val CASCADE_OVERLAP_DP = 12f

/**
 * 单个菜单卡片：自己维护进出场动画（退场播完再摘内容）。
 * 位置计算与玻璃采样逆变换沿用原单槽实现，避免破坏其他菜单调用点。
 */
@Composable
private fun GlassMenuCard(
    spec: GlassMenuSpec?,
    backdrop: Backdrop?,
    layerSize: IntSize,
    layerOrigin: IntOffset,
    cascadeAnchor: IntRect?,
    onMeasured: (IntRect) -> Unit,
    isCascade: Boolean,
    onVisible: (Boolean) -> Unit,
) {
    var shown by remember { mutableStateOf<GlassMenuSpec?>(null) }
    val ts = remember { MutableTransitionState(false) }
    LaunchedEffect(spec) {
        if (spec != null) {
            shown = spec
            onVisible(true)
            ts.targetState = true
        } else {
            ts.targetState = false
            while (!ts.isIdle) delay(16)   // 退场动画播完再摘内容
            shown = null
            onVisible(false)
        }
    }
    val current = shown ?: return
    if (!ts.currentState && !ts.targetState) return

    val c = LocalSchedaColors.current
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    var measuredOwner by remember { mutableStateOf<Any?>(null) }
    // 锚点持有 LayoutCoordinates 活引用，每次打开菜单时实时换算窗口矩形。
    // 不能缓存 IntRect：页面转场期间 boundsInWindow() 会返回 (0,0,0,0)，缓存后菜单会卡在左上角。
    val coords = current.anchorCoords.value
    val anchorWin = if (coords != null && coords.isAttached) {
        val r = coords.boundsInWindow()
        IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
    } else IntRect.Zero
    val density = LocalDensity.current
    // 窗口坐标 → 本层坐标（浮层原点不在窗口 (0,0) 时，直接用窗口坐标会整体偏移）
    val anchor = IntRect(
        anchorWin.left - layerOrigin.x,
        anchorWin.top - layerOrigin.y,
        anchorWin.right - layerOrigin.x,
        anchorWin.bottom - layerOrigin.y
    )
    val overlapPx = with(density) { CASCADE_OVERLAP_DP.dp.roundToPx() }
    val offset = with(density) {
        cascadeMenuOffset(anchor, menuSize, layerSize, cascadeAnchor, this, isCascade, overlapPx, current.alignEnd)
    }
    val menuRect = IntRect(offset.x, offset.y, offset.x + menuSize.width, offset.y + menuSize.height)
    // 子菜单从父菜单最后一项向左展开：支点固定在右下角（贴着主菜单的那条边、触发它的那一行）。
    // 主菜单仍按锚点与自身矩形的相交位置取支点，跟随触发按钮方向。
    val origin = if (isCascade) TransformOrigin(1f, 1f) else calcTransformOrigin(anchor, menuRect)
    val transition = rememberTransition(ts, if (isCascade) "GlassSubmenu" else "GlassMenu")
    val scale by transition.animateFloat(
        transitionSpec = { spring(dampingRatio = 0.7f, stiffness = 400f) }
    ) { open -> if (open) 1f else if (isCascade) 0.82f else 0.8f }
    val alpha by transition.animateFloat(
        transitionSpec = { tween(durationMillis = 150) }
    ) { open -> if (open) 1f else 0f }
    // 本菜单尺寸量到前整体不画（消首帧错位闪跳）
    val ready = measuredOwner === current.owner && menuSize.width > 0
    // ⚠️ 库的 layerBlock 通道只支持「以绘制区域左上角为原点」的缩放：
    // Backdrop 的逆变换只吃 rotationZ + scaleX/scaleY，transformOrigin/translation 都被忽略。
    // 要用按钮方向当缩放支点，就把支点残差补到布局位移上：
    //   屏幕位置 = offset + (1−s)·O + p·s = offset + O + (p−O)·s，等价于以 O 为支点缩放。
    val pivotX = origin.pivotFractionX * menuSize.width
    val pivotY = origin.pivotFractionY * menuSize.height
    // 子菜单额外从主菜单左缘滑出：scale 小的时候向右退进主菜单，展开时向左滑到位。
    val slideOut = if (isCascade) ((1f - scale) * (menuSize.width - overlapPx)).roundToInt() else 0
    val animShift = IntOffset(
        ((1f - scale) * pivotX).roundToInt() + slideOut,
        ((1f - scale) * pivotY).roundToInt()
    )
    // ⚠️ 动画变换必须走 layerBlock 通道：库对它做采样逆变换补偿，玻璃与背景 1:1 对齐；
    // 变换放外层 graphicsLayer 会让采样按布局矩形取整块 → 弹出期间"提前透出"未盖住的内容。
    val layerBlock: GraphicsLayerScope.() -> Unit = {
        scaleX = scale
        scaleY = scale
        this.alpha = if (ready) alpha else 0f
    }

    val menuShape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .offset { offset + animShift }
            // 宽度按内容自适应：先量内容内在宽度，再夹在 [minWidth, 屏幕 3/4] 之间。
            // minWidth 只是下限（太窄的菜单不好点），不是定宽。
            .widthIn(
                min = current.minWidth,
                max = with(density) { (layerSize.width * 0.75f).toDp() },
            )
            .width(IntrinsicSize.Max)
            .onGloballyPositioned {
                menuSize = it.size
                measuredOwner = current.owner
                // 用不含动画位移的落点回报，避免主菜单测量值在弹出过程中抖动
                onMeasured(IntRect(offset.x, offset.y, offset.x + it.size.width, offset.y + it.size.height))
            }
            // 卡片自身吞掉空白区点击，防止点菜单内部误触发外点关闭
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .glassSurface(
                backdrop = backdrop,
                shape = menuShape,
                tint = c.glassTintMenu,
                fallback = current.fallbackColor,
                layerBlock = layerBlock,
            )
            .border(1.dp, c.glassBorder, menuShape)
    ) {
        Column(current.contentModifier.fillMaxWidth(), content = current.content)
    }
}

/** 子菜单定位：主菜单左侧、右缘压住主菜单 [overlapPx]；左侧空间不够时退回原候选算法。 */
private fun cascadeMenuOffset(
    anchor: IntRect,
    menu: IntSize,
    layer: IntSize,
    parent: IntRect?,
    density: Density,
    isCascade: Boolean,
    overlapPx: Int,
    alignEnd: Boolean,
): IntOffset {
    val fallback = computeMenuOffset(anchor, menu, layer, density, alignEnd)
    if (!isCascade || parent == null || menu.width == 0) return fallback
    val margin = with(density) { 8.dp.roundToPx() }
    val x = parent.left - menu.width + overlapPx
    // 底部对齐：子菜单从主菜单最后一项（触发它的那一行）向左展开，
    // 展开支点落在那一行上，动画方向才自然。
    val y = parent.bottom - menu.height
    if (x < margin || y < margin || y + menu.height > layer.height - margin) return fallback
    return IntOffset(x, y)
}

/**
 * 下拉菜单（注册进 GlassMenuLayer 绘制）。
 * 必须放在只包含「锚点 + 本菜单」的 Box 内部：matchParentSize 捕获节点不参与父测量，
 * 父 Box 边界即锚点边界（全部 4 个调用点已核实满足此前提）。
 */
@Composable
fun BoxScope.SchedaDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    minWidth: Dp = 120.dp,
    /** 没捕获源时的回退底；不传跟色板 */
    containerColor: Color = Color.Unspecified,
    shadowElevation: Dp = 4.dp,
    /** 右上角菜单传 true，让菜单右缘与“更多”按钮右缘对齐。 */
    alignEnd: Boolean = false,
    slot: GlassMenuSlot = GlassMenuSlot.PRIMARY,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = LocalSchedaColors.current
    val anchorCoords = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val owner = remember { Any() }
    val fallbackColor = if (containerColor == Color.Unspecified) c.surfaceMenu else containerColor
    // 闭包过期防护：内容/回调每帧取最新值，spec 本体只建一次
    val contentState = rememberUpdatedState(content)
    val dismissState = rememberUpdatedState(onDismissRequest)

    Box(
        Modifier
            .matchParentSize()
            .onGloballyPositioned { c -> anchorCoords.value = c }
    )

    val spec = remember(owner, fallbackColor) {
        GlassMenuSpec(
            owner = owner,
            anchorCoords = anchorCoords,
            minWidth = minWidth,
            fallbackColor = fallbackColor,
            shadowElevation = shadowElevation,
            alignEnd = alignEnd,
            onDismissRequest = { dismissState.value() },
            contentModifier = modifier,
            content = {
                val userContent = contentState.value
                userContent(this)
            },
            slot = slot,
        )
    }
    DisposableEffect(expanded) {
        if (expanded) GlassMenuHost.show(spec) else GlassMenuHost.hide(owner, slot)
        onDispose { GlassMenuHost.hide(owner, slot) }
    }
}

// ── 定位（Material3 DropdownMenuPositionProvider 候选算法） ──────────

private fun computeMenuOffset(
    anchor: IntRect,
    menu: IntSize,
    layer: IntSize,
    density: Density,
    alignEnd: Boolean,
): IntOffset {
    if (menu.width == 0 || menu.height == 0 || layer.width == 0) {
        return IntOffset(anchor.left, anchor.bottom)
    }
    val hMargin = with(density) { 8.dp.roundToPx() }
    // 垂直安全边距：原 48dp（Material3 给状态栏的余量）对浮动菜单太大，底部按钮会把候选全挤掉
    val vMargin = with(density) { 8.dp.roundToPx() }
    val xCandidates = if (alignEnd) {
        listOf(
            anchor.right - menu.width,      // 锚点右对齐（右上角菜单优先）
            anchor.left,
            if (anchor.center.x < layer.width / 2) 0 else layer.width - menu.width,
        )
    } else {
        listOf(
            anchor.left,                       // 锚点左对齐
            anchor.right - menu.width,          // 锚点右对齐
            if (anchor.center.x < layer.width / 2) 0 else layer.width - menu.width, // 贴边兜底
        )
    }
    val gap = with(density) { 6.dp.roundToPx() }
    val yCandidates = listOf(
        anchor.bottom + gap,               // 锚点下方（留 6dp 空隙）
        anchor.top - menu.height - gap,    // 上翻（留 6dp 空隙，避免贴着按钮）
        anchor.top - menu.height / 2,      // 与锚点垂直居中
        if (anchor.center.y < layer.height / 2) 0 else layer.height - menu.height,
    )
    val x = pickCandidate(xCandidates, menu.width, layer.width, hMargin)
    val y = pickCandidate(yCandidates, menu.height, layer.height, vMargin)
    return IntOffset(x, y)
}

private fun pickCandidate(candidates: List<Int>, menuSize: Int, windowSize: Int, margin: Int): Int {
    for (index in candidates.indices) {
        val candidate = candidates[index]
        if (candidate >= margin && candidate + menuSize <= windowSize - margin) return candidate
        if (index == candidates.lastIndex) {
            return if (menuSize >= windowSize - 2 * margin) {
                (windowSize - menuSize) / 2
            } else {
                candidate.coerceIn(margin, windowSize - margin - menuSize)
            }
        }
    }
    return 0
}

private fun calcTransformOrigin(anchor: IntRect, menu: IntRect): TransformOrigin {
    val pivotX = when {
        menu.left >= anchor.right -> 0f
        menu.right <= anchor.left -> 1f
        menu.width == 0 -> 0f
        else -> {
            val intersectionCenter =
                (maxOf(anchor.left, menu.left) + minOf(anchor.right, menu.right)) / 2
            (intersectionCenter - menu.left).toFloat() / menu.width
        }
    }
    val pivotY = when {
        menu.top >= anchor.bottom -> 0f
        menu.bottom <= anchor.top -> 1f
        menu.height == 0 -> 0f
        else -> {
            val intersectionCenter =
                (maxOf(anchor.top, menu.top) + minOf(anchor.bottom, menu.bottom)) / 2
            (intersectionCenter - menu.top).toFloat() / menu.height
        }
    }
    return TransformOrigin(pivotX, pivotY)
}
