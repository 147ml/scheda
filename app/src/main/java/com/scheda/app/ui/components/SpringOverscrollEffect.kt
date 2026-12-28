package com.scheda.app.ui.components

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.min

/**
 * Compose 滚动容器的自写弹性回弹（替代 Android 12+ 的系统 overscroll 拉伸）。
 *
 * 为什么不用系统回弹：
 *  - Android 12+ 的 overscroll 拉伸由 EdgeEffect 在 RenderNode 层做（RenderNode.stretch），而液态玻璃
 *    （backdrop）的采样画面是另外录制的 GraphicsLayer，两条渲染路径不共享拉伸状态；
 *  - 结果是回弹期间玻璃采样不到拉伸，玻璃里看到的内容与屏幕不同步（甚至残留拉伸状态导致玻璃歪斜）。
 *
 * 为什么这样写能「回弹与玻璃两全」：
 *  - OverscrollEffect.node 由滚动容器（LazyColumn / LazyRow / verticalScroll / horizontalScroll 等）
 *    挂在滚动容器自身，位于 layerBackdrop 捕获层内部；
 *  - 这里只做普通 Canvas 变换（位移 + 以越界边为锚的轻微拉伸），屏幕绘制与玻璃采样层录制的是
 *    同一份内容、同一份变换，玻璃里看到的回弹与屏幕严格同步；
 *  - 全程不碰 RenderNode.stretch，不会污染采样层；越界量用饱和橡皮筋阻尼，松手用解析弹簧回位；
 *  - 纵向与横向共用同一套弹簧参数和变换规则（按各自轴向的容器尺寸取 16% 与 64dp 的小值），
 *    因为根部的 LocalOverscrollFactory 会同时接管所有滚动容器，横向滚动件也必须有自己的回弹，
 *    否则换成自写 effect 后横向滚到边界会直接没有回弹。
 */
class SpringOverscrollEffect : OverscrollEffect {

    /**
     * 原始越界量（px，带符号）：纵向正 = 顶部下拉，负 = 底部上拉；横向正 = 左边界右拉，负 = 右边界左拉。
     * 方向口径与 Compose OverscrollEffect 一致（applyToScroll 正分量代表朝起始边越界）。
     */
    private var rawOverscrollX by mutableFloatStateOf(0f)
    private var rawOverscrollY by mutableFloatStateOf(0f)

    /** 回位动画的代次：手指重新接管或弹跳重置时自增，旧动画读到不匹配立即退出 */
    private var settleGeneration = 0

    private val effectNode = object : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            val rawX = rawOverscrollX
            val rawY = rawOverscrollY
            if (rawX == 0f && rawY == 0f) {
                drawContent()
                return
            }
            // 视觉位移上限：沿滚动轴向的容器尺寸 16% 与 64dp 取小，小容器不至于把内容拉飞，大容器保持克制的回弹量
            val maxVisualXPx = min(size.width * 0.16f, ElasticSpring.MAX_OVERSCROLL_DP.dp.toPx())
            val maxVisualYPx = min(size.height * 0.16f, ElasticSpring.MAX_OVERSCROLL_DP.dp.toPx())
            val visualX = if (rawX != 0f && maxVisualXPx > 0f) ElasticSpring.rubberBand(rawX, maxVisualXPx) else 0f
            val visualY = if (rawY != 0f && maxVisualYPx > 0f) ElasticSpring.rubberBand(rawY, maxVisualYPx) else 0f
            if (visualX == 0f && visualY == 0f) {
                drawContent()
                return
            }
            val stretchX = 1f + abs(visualX) / size.width.coerceAtLeast(1f) * MAX_STRETCH_RATIO
            val stretchY = 1f + abs(visualY) / size.height.coerceAtLeast(1f) * MAX_STRETCH_RATIO
            // 起始边越界（visual > 0）内容向正方向移、以起始边为缩放锚点；末尾边越界（visual < 0）反向、以末尾边为锚点
            val pivotX = if (visualX > 0f) 0f else size.width
            val pivotY = if (visualY > 0f) 0f else size.height
            val canvas = drawContext.canvas
            canvas.save()
            // 先位移再缩放：矩阵为 T(visual) * S(pivot)，位移本身不会被缩放放大
            drawContext.transform.translate(visualX, visualY)
            if (visualX != 0f) drawContext.transform.scale(stretchX, 1f, Offset(pivotX, 0f))
            if (visualY != 0f) drawContext.transform.scale(1f, stretchY, Offset(0f, pivotY))
            drawContent()
            canvas.restore()
        }

        override fun onDetach() {
            // 节点离开组合（例如列表被筛成空）时结束残留状态，避免旧回弹量在重新挂载时突然生效
            rawOverscrollX = 0f
            rawOverscrollY = 0f
            settleGeneration++
        }
    }

    override val node: DelegatableNode get() = effectNode

    override val isInProgress: Boolean get() = rawOverscrollX != 0f || rawOverscrollY != 0f

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset
    ): Offset {
        // 还挂在树上之前不产生回弹，原样透传滚动
        if ((delta.x == 0f && delta.y == 0f) || !effectNode.isAttached) return performScroll(delta)
        val isUserInput = source == NestedScrollSource.UserInput
        if (isUserInput) {
            // 手指重新接管：终止尚未结束的回位弹簧，避免弹簧与拖动同时改位移造成抖动
            settleGeneration++
        }

        var remainingX = delta.x
        var remainingY = delta.y
        var consumedByOverscrollX = 0f
        var consumedByOverscrollY = 0f
        // 反向滚动时先把已经拉出的回弹量沿原路收回去，收完才让列表正常滚动（跟手、不跳）；
        // 惯性滚动（SideEffect）用 4 倍速率快速回缩，避免反向 fling 期间整段回弹挂住不回收
        val unwindRate = if (isUserInput) 1f else DESTRETCH_MULTIPLIER
        // 只在本次 delta 确实带该轴分量时处理该轴，避免嵌套滚动中另一轴被父容器消费的返回值被误当成越界输入
        if (delta.x != 0f) {
            val current = rawOverscrollX
            if (current > 0f && remainingX < 0f) {
                val unwind = min(-remainingX, current / unwindRate)
                setOverscrollX(current - unwind * unwindRate)
                remainingX += unwind
                consumedByOverscrollX -= unwind
            } else if (current < 0f && remainingX > 0f) {
                val unwind = min(remainingX, -current / unwindRate)
                setOverscrollX(current + unwind * unwindRate)
                remainingX -= unwind
                consumedByOverscrollX += unwind
            }
        }
        if (delta.y != 0f) {
            val current = rawOverscrollY
            if (current > 0f && remainingY < 0f) {
                val unwind = min(-remainingY, current / unwindRate)
                setOverscrollY(current - unwind * unwindRate)
                remainingY += unwind
                consumedByOverscrollY -= unwind
            } else if (current < 0f && remainingY > 0f) {
                val unwind = min(remainingY, -current / unwindRate)
                setOverscrollY(current + unwind * unwindRate)
                remainingY -= unwind
                consumedByOverscrollY += unwind
            }
        }
        if (remainingX == 0f && remainingY == 0f) return Offset(consumedByOverscrollX, consumedByOverscrollY)

        val consumedByScroll = performScroll(Offset(remainingX, remainingY))
        val overscrollFactor = if (isUserInput) 1f else FLING_OVERSCROLL_FACTOR
        if (delta.x != 0f) {
            val leftoverX = remainingX - consumedByScroll.x
            // 在边界继续往越界方向滚：拖动的剩余量全部转成回弹量（1:1）；
            // 惯性滚动（SideEffect）只吸收一小部分，避免撞边硬停
            if (leftoverX != 0f) setOverscrollX(rawOverscrollX + leftoverX * overscrollFactor)
        }
        if (delta.y != 0f) {
            val leftoverY = remainingY - consumedByScroll.y
            if (leftoverY != 0f) setOverscrollY(rawOverscrollY + leftoverY * overscrollFactor)
        }
        return Offset(consumedByScroll.x + consumedByOverscrollX, consumedByScroll.y + consumedByOverscrollY)
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity
    ) {
        var flingVelocity = velocity
        var settleVelocityX = 0f
        var settleVelocityY = 0f
        val currentX = rawOverscrollX
        // 松手时速度还朝当前越界方向（与 raw 同号）：把速度交给回位弹簧（先顺势再拉回），
        // 不再交给列表做无效 fling
        if (currentX > 0f && velocity.x > 0f) {
            settleVelocityX = velocity.x
            flingVelocity = Velocity(0f, flingVelocity.y)
        } else if (currentX < 0f && velocity.x < 0f) {
            settleVelocityX = velocity.x
            flingVelocity = Velocity(0f, flingVelocity.y)
        }
        val currentY = rawOverscrollY
        if (currentY > 0f && velocity.y > 0f) {
            settleVelocityY = velocity.y
            flingVelocity = Velocity(flingVelocity.x, 0f)
        } else if (currentY < 0f && velocity.y < 0f) {
            settleVelocityY = velocity.y
            flingVelocity = Velocity(flingVelocity.x, 0f)
        }

        val consumedVelocity = try {
            performFling(flingVelocity)
        } catch (e: CancellationException) {
            // 新拖动会通过 applyToScroll 接管；若节点已经离开组合，清掉残留避免下次挂载带着旧位移
            if (!effectNode.isAttached) {
                rawOverscrollX = 0f
                rawOverscrollY = 0f
            }
            throw e
        }
        if (rawOverscrollX != 0f || rawOverscrollY != 0f) {
            // performFling 返回已消费速度，剩余速度 = 传入速度 - 已消费速度；
            // 惯性撞边留下的回弹量若还有同向剩余速度，一并并入弹簧初速
            val absorbX = if (settleVelocityX != 0f) {
                settleVelocityX
            } else {
                val leftover = flingVelocity.x - consumedVelocity.x
                if ((rawOverscrollX > 0f && leftover > 0f) || (rawOverscrollX < 0f && leftover < 0f)) leftover else 0f
            }
            val absorbY = if (settleVelocityY != 0f) {
                settleVelocityY
            } else {
                val leftover = flingVelocity.y - consumedVelocity.y
                if ((rawOverscrollY > 0f && leftover > 0f) || (rawOverscrollY < 0f && leftover < 0f)) leftover else 0f
            }
            animateToRest(absorbX, absorbY)
        }
    }

    /**
     * 用解析弹簧把原始越界量拉回 0；每帧通过 withFrameNanos 拿帧时间，
     * 写入后显式失效绘制节点，屏幕与玻璃采样层同帧更新。
     */
    private suspend fun animateToRest(initialVelocityX: Float, initialVelocityY: Float) {
        val generation = ++settleGeneration
        val startX = rawOverscrollX
        val startY = rawOverscrollY
        if (startX == 0f && startY == 0f && initialVelocityX == 0f && initialVelocityY == 0f) return
        var startNanos = 0L
        withFrameNanos { startNanos = it }
        while (true) {
            val frameNanos = withFrameNanos { it }
            if (generation != settleGeneration) return
            val elapsed = (frameNanos - startNanos) / 1_000_000_000f
            val stateX = ElasticSpring.evaluate(startX, initialVelocityX, elapsed)
            val stateY = ElasticSpring.evaluate(startY, initialVelocityY, elapsed)
            if (abs(stateX.position) < ElasticSpring.REST_POSITION_PX &&
                abs(stateX.velocity) < ElasticSpring.REST_VELOCITY_PX_PER_SEC &&
                abs(stateY.position) < ElasticSpring.REST_POSITION_PX &&
                abs(stateY.velocity) < ElasticSpring.REST_VELOCITY_PX_PER_SEC
            ) {
                setOverscrollX(0f)
                setOverscrollY(0f)
                return
            }
            setOverscrollX(stateX.position)
            setOverscrollY(stateY.position)
        }
    }

    /**
     * 写入回弹量并显式请求绘制节点重绘（不依赖绘制期状态读取是否被原生渲染快照观察捕获）。
     * 屏幕与玻璃采样层都挂在同一绘制节点下，重绘一次两边同帧拿到同一份位移。
     */
    private fun setOverscrollX(value: Float) {
        val normalized = if (abs(value) < 0.01f) 0f else value
        if (normalized == rawOverscrollX) return
        rawOverscrollX = normalized
        if (effectNode.isAttached) effectNode.invalidateDraw()
    }

    private fun setOverscrollY(value: Float) {
        val normalized = if (abs(value) < 0.01f) 0f else value
        if (normalized == rawOverscrollY) return
        rawOverscrollY = normalized
        if (effectNode.isAttached) effectNode.invalidateDraw()
    }

    private companion object {
        /** 拉伸比例：位移达到 64dp 时最多把内容再拉长约 4%，有弹性但不夸张 */
        const val MAX_STRETCH_RATIO = 0.5f

        /** 惯性滑到边界时，把越界量的一小部分转成回弹（避免撞边硬停） */
        const val FLING_OVERSCROLL_FACTOR = 0.35f

        /** 惯性滚动反向时回弹量的回收倍率（与系统 stretch 的 fling destretch 口径一致） */
        const val DESTRETCH_MULTIPLIER = 4f
    }
}
