package com.scheda.app.ui.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.scheda.app.model.ShareFrameGeometry
import com.scheda.app.model.ShareFrameGeometry.Rect
import com.scheda.app.ui.theme.LocalSchedaColors
import kotlin.math.roundToInt

/**
 * 分享图片的框选覆盖层。
 *
 * 与画布选中框的手柄口径一致（4 角 + 4 中点），但语义不同：
 *   · 角手柄 = 对角锚点缩放（不是选中框的等比缩放会话）
 *   · 中手柄 = 单边移动、对边不动
 *   · 框内拖动 = 整体平移
 * 全部纯屏幕像素计算，几何在 [ShareFrameGeometry] 里、有单测覆盖。
 */
@Composable
fun ShareFrameOverlay(
    rect: Rect,
    viewport: Rect,
    onRectChange: (Rect) -> Unit,
    onCancel: () -> Unit,
    onShare: () -> Unit,
    backdrop: Backdrop? = null,
    /** 底部按钮让位（底栏高度 + 安全区），由调用方折算成 px。 */
    bottomInsetPx: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val darkCanvas = LocalSchedaColors.current.dark
    val density = LocalDensity.current
    val handleSize = 40.dp
    val handleRadiusPx = with(density) { handleSize.toPx() / 2f }
    val minSizePx = with(density) { 60.dp.toPx() }
    // 拖拽期间协程不重建，回调必须取最新（同 PFO 的闭包过期坑）
    val rectState = rememberUpdatedState(rect)
    val viewportState = rememberUpdatedState(viewport)
    val changeState = rememberUpdatedState(onRectChange)

    Box(modifier = modifier.fillMaxSize()) {
        // ── 框外压暗 + 框线 ────────────────────────────
        Canvas(Modifier.fillMaxSize()) {
            // 半透明黑罩，挖掉选区（四条边围出来的"口"字）
            val mask = Color(0x66000000)
            val r = rectState.value
            if (r.width > 0f && r.height > 0f) {
                // 上
                drawRect(mask, topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(size.width, r.top.coerceAtLeast(0f)))
                // 下
                val bottomTop = r.bottom.coerceAtMost(size.height)
                drawRect(mask, topLeft = Offset(0f, bottomTop), size = androidx.compose.ui.geometry.Size(size.width, (size.height - bottomTop).coerceAtLeast(0f)))
                // 左
                drawRect(mask, topLeft = Offset(0f, r.top.coerceAtLeast(0f)), size = androidx.compose.ui.geometry.Size(r.left.coerceAtLeast(0f), r.height))
                // 右
                val rightLeft = r.right.coerceAtMost(size.width)
                drawRect(mask, topLeft = Offset(rightLeft, r.top.coerceAtLeast(0f)), size = androidx.compose.ui.geometry.Size((size.width - rightLeft).coerceAtLeast(0f), r.height))

                // 蓝框
                val frame = Path().apply {
                    moveTo(r.left, r.top); lineTo(r.right, r.top)
                    lineTo(r.right, r.bottom); lineTo(r.left, r.bottom); close()
                }
                drawPath(frame, Color(0xFF4B9CD3), style = Stroke(width = 2f))
            }
        }

        // ── 统一拖动手势层 ────────────────────────────────
        // 这一层必须常驻：空框拖出选区后 rect 会从 isEmpty 变成非空，
        // 如果按状态增删 pointerInput，正在拖的手势会被 Compose 取消（表现为拖不动/卡死）。
        Box(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val target = ShareFrameGeometry.dragTargetAt(
                    rectState.value, down.position.x, down.position.y, handleRadiusPx
                ) ?: return@awaitEachGesture
                down.consume()
                var last = down.position

                if (target == ShareFrameGeometry.DragTarget.CREATE) {
                    changeState.value(
                        ShareFrameGeometry.dragCreate(
                            down.position.x, down.position.y,
                            down.position.x, down.position.y, viewportState.value
                        )
                    )
                }

                val completed = drag(down.id) { change ->
                    change.consume()
                    val current = rectState.value
                    val delta = change.position - last
                    last = change.position
                    when (target) {
                        ShareFrameGeometry.DragTarget.CREATE -> changeState.value(
                            ShareFrameGeometry.dragCreate(
                                down.position.x, down.position.y,
                                change.position.x, change.position.y, viewportState.value
                            )
                        )
                        ShareFrameGeometry.DragTarget.BODY -> changeState.value(
                            ShareFrameGeometry.dragBody(current, delta.x, delta.y, viewportState.value)
                        )
                        ShareFrameGeometry.DragTarget.CORNER_TL ->
                            changeState.value(ShareFrameGeometry.dragCorner(current, 0, delta.x, delta.y, viewportState.value, minSizePx))
                        ShareFrameGeometry.DragTarget.CORNER_TR ->
                            changeState.value(ShareFrameGeometry.dragCorner(current, 1, delta.x, delta.y, viewportState.value, minSizePx))
                        ShareFrameGeometry.DragTarget.CORNER_BL ->
                            changeState.value(ShareFrameGeometry.dragCorner(current, 2, delta.x, delta.y, viewportState.value, minSizePx))
                        ShareFrameGeometry.DragTarget.CORNER_BR ->
                            changeState.value(ShareFrameGeometry.dragCorner(current, 3, delta.x, delta.y, viewportState.value, minSizePx))
                        ShareFrameGeometry.DragTarget.MID_TOP ->
                            changeState.value(ShareFrameGeometry.dragMidpoint(current, ShareFrameGeometry.HANDLE_TOP, delta.y, viewportState.value, minSizePx))
                        ShareFrameGeometry.DragTarget.MID_BOTTOM ->
                            changeState.value(ShareFrameGeometry.dragMidpoint(current, ShareFrameGeometry.HANDLE_BOTTOM, delta.y, viewportState.value, minSizePx))
                        ShareFrameGeometry.DragTarget.MID_LEFT ->
                            changeState.value(ShareFrameGeometry.dragMidpoint(current, ShareFrameGeometry.HANDLE_LEFT, delta.x, viewportState.value, minSizePx))
                        ShareFrameGeometry.DragTarget.MID_RIGHT ->
                            changeState.value(ShareFrameGeometry.dragMidpoint(current, ShareFrameGeometry.HANDLE_RIGHT, delta.x, viewportState.value, minSizePx))
                    }
                }

                if (target == ShareFrameGeometry.DragTarget.CREATE && completed) {
                    // 拖得太小就作废，让用户重新拖；手势层仍保持挂载，下一次可直接重试。
                    changeState.value(ShareFrameGeometry.finalizeDrag(rectState.value, minSizePx))
                }
            }
        })

        // ── 框内拖动（整体平移）────────────────────────
        Box(
            Modifier
                .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                .size(
                    with(density) { rect.width.coerceAtLeast(1f).toDp() },
                    with(density) { rect.height.coerceAtLeast(1f).toDp() }
                )
        )

        // ── 4 个角手柄（对角锚点缩放）──────────────────
        // 几何顺序：0=TL 1=TR 2=BL 3=BR
        val corners = listOf(
            Offset(rect.left, rect.top),
            Offset(rect.right, rect.top),
            Offset(rect.left, rect.bottom),
            Offset(rect.right, rect.bottom),
        )
        for (c in corners) {
            Box(
                modifier = Modifier
                    .offset { IntOffset((c.x - handleRadiusPx).roundToInt(), (c.y - handleRadiusPx).roundToInt()) }
                    .size(handleSize)
                    .clip(CircleShape)
            ) {
                // 普通小圆点：白色实心 + 蓝描边，去掉原来的大玻璃按钮和叉号
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .border(2.dp, Color(0xFF4B9CD3), CircleShape)
                )
            }
        }

        // ── 4 个中间手柄（单边移动）────────────────────
        val mids = listOf(
            Offset((rect.left + rect.right) / 2f, rect.top),
            Offset((rect.left + rect.right) / 2f, rect.bottom),
            Offset(rect.left, (rect.top + rect.bottom) / 2f),
            Offset(rect.right, (rect.top + rect.bottom) / 2f),
        )
        for ((i, m) in mids.withIndex()) {
            val isHoriz = i >= 2   // 左右手柄画竖向药丸，上下画横向药丸（与画布一致）
            Box(
                modifier = Modifier
                    .offset { IntOffset((m.x - handleRadiusPx).roundToInt(), (m.y - handleRadiusPx).roundToInt()) }
                    .size(handleSize)
                    .clip(CircleShape)
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(if (isHoriz) 14.dp else 26.dp, if (isHoriz) 26.dp else 14.dp)
                            .glassHandle(
                                backdrop, RoundedCornerShape(7.dp),
                                if (darkCanvas) Color(0x808CBEFA) else Color(0x3D8CBEFA)
                            )
                    )
                }
            }
        }

        // ── 底部取消 / 分享 ───────────────────────────
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .offset { IntOffset(0, -(bottomInsetPx + with(density) { 24.dp.toPx() }).roundToInt()) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val btnSize = 36.dp
            val capsule = RoundedCornerShape(btnSize / 2)
            FloatingActionButton(
                onClick = onCancel, modifier = Modifier.size(btnSize),
                containerColor = Color(0xFF757575), contentColor = Color.White, shape = capsule
            ) { Icon(Icons.Default.Close, "取消", modifier = Modifier.size(18.dp)) }
            Spacer(Modifier.width(12.dp))
            FloatingActionButton(
                // 这个 Material3 版本的 FAB 没有 enabled 参数：空框时点着不响应并压暗提示
                onClick = { if (!rect.isEmpty) onShare() },
                modifier = Modifier.size(btnSize).alpha(if (rect.isEmpty) 0.45f else 1f),
                containerColor = Color(0xFF4CAF50), contentColor = Color.White, shape = capsule
            ) { Icon(Icons.Default.Check, "分享", modifier = Modifier.size(18.dp)) }
        }

        // 顶部提示（框选模式下画布不能编辑，说明当前状态）
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, with(density) { 12.dp.toPx() }.roundToInt()) }
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x99000000))
        ) {
            Text(
                if (rect.isEmpty) "拖动选择要分享的区域" else "拖动调整范围，四角可缩放",
                fontSize = 13.sp, color = Color.White,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}
