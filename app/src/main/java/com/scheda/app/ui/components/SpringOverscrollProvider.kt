package com.scheda.app.ui.components

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

/**
 * 自写弹性回弹的工厂：每个滚动容器各拿一个独立的 OverscrollEffect 实例。
 *
 * 为什么用单例工厂而不是在每个调用点手传 effect：
 *  - Compose 的 LazyColumn / LazyRow / LazyVerticalGrid 与 Modifier.verticalScroll/horizontalScroll
 *    默认都从 LocalOverscrollFactory 取 effect；在根部换掉 factory 即可一次覆盖全部滚动容器，
 *    不会漏掉某个调用点而退回系统 stretch；
 *  - 工厂本身无状态，用单例可以让 CompositionLocal 的值保持稳定，避免重组时反复重建 effect 与绘制节点；
 *  - createOverscrollEffect() 每次返回新实例，避免多个滚动容器共享同一个越界状态。
 */
private object SpringOverscrollFactory : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = SpringOverscrollEffect()

    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * 在 Compose 根部提供自写弹性回弹（替代 Android 12+ 的系统 overscroll 拉伸）。
 *
 * 为什么必须在根部统一提供：
 *  - 系统 stretch 写在 RenderNode 层，backdrop 的玻璃采样层拿不到，回弹时玻璃与内容不同步；
 *  - 换成本地 Canvas 变换后，绘制节点挂在滚动容器自身、位于 layerBackdrop 捕获层内部，
 *    屏幕与玻璃采样同一份变换；只有整棵树都换掉 factory，才不会在某个滚动容器上残留系统 stretch。
 */
@Composable
fun SpringOverscrollProvider(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalOverscrollFactory provides SpringOverscrollFactory,
        content = content,
    )
}
