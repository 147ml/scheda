package com.scheda.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowInsetsControllerCompat

internal val SchedaLightColors = SchedaColors.light()
internal val SchedaDarkColors = SchedaColors.dark()

/** 没包主题时按浅色色板取色。 */
val LocalSchedaColors = staticCompositionLocalOf { SchedaLightColors }

/**
 * 全局主题：按偏好 + 系统深色状态选出色板，下发到整棵组合树（Dialog / Popup 与页面同一棵树，同样生效）。
 *
 * 不用 MaterialTheme 包主界面：那会连带改掉默认文字样式和按压水波纹，浅色模式观感会变。
 * 沿用 M3 默认配色的控件改由下方 schedaXxx() 帮助函数按需取色。
 */
@Composable
fun SchedaTheme(prefs: ThemePrefsStore, content: @Composable () -> Unit) {
    val dark = prefs.resolveDark(isSystemInDarkTheme())
    val colors = if (dark) SchedaDarkColors else SchedaLightColors
    SystemBarsFollowTheme(dark)
    CompositionLocalProvider(
        LocalSchedaColors provides colors,
        LocalContentColor provides colors.contentDefault,
        content = content,
    )
}

/**
 * 系统栏图标明暗跟随**应用主题**而不是系统深色：手动模式可能与系统相反
 * （系统浅色、应用深色时，深色图标落在深色状态栏上看不见）。
 */
@Composable
private fun SystemBarsFollowTheme(dark: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, dark) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            val controller = WindowInsetsControllerCompat(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
            // scrim 与 enableEdgeToEdge 的默认值同色；Android 15 起系统栏强制透明，赋值无副作用
            val scrim = if (dark) 0x801B1B1B.toInt() else 0xE6FFFFFF.toInt()
            @Suppress("DEPRECATION")
            window.statusBarColor = scrim
            @Suppress("DEPRECATION")
            window.navigationBarColor = scrim
        }
        onDispose { }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

// ───────────────────────── 沿用 M3 默认配色的控件 ─────────────────────────
// 浅色一律返回 M3 自己的默认值（与深色模式上线前完全一致），深色换成色板。

/** 默认配色的 AlertDialog 容器 / 标题 / 正文。 */
@Composable
fun schedaDialogContainer(): Color =
    LocalSchedaColors.current.let { if (it.dark) it.surfaceSolid else AlertDialogDefaults.containerColor }

@Composable
fun schedaDialogTitleColor(): Color =
    LocalSchedaColors.current.let { if (it.dark) it.textPrimary else AlertDialogDefaults.titleContentColor }

@Composable
fun schedaDialogTextColor(): Color =
    LocalSchedaColors.current.let { if (it.dark) it.textSecondary else AlertDialogDefaults.textContentColor }

/** 没显式指定颜色的 TextButton。 */
@Composable
fun schedaTextButtonColors(): ButtonColors {
    val c = LocalSchedaColors.current
    return ButtonDefaults.textButtonColors(
        contentColor = if (c.dark) c.accentText else MaterialTheme.colorScheme.primary
    )
}

/** 没显式指定颜色的 HorizontalDivider。 */
@Composable
fun schedaDividerColor(): Color =
    LocalSchedaColors.current.let { if (it.dark) it.outlineWeak else MaterialTheme.colorScheme.outlineVariant }

/** 没显式指定颜色的 Slider。 */
@Composable
fun schedaSliderColors(): SliderColors {
    val c = LocalSchedaColors.current
    return if (c.dark) SliderDefaults.colors(
        thumbColor = c.accentText, activeTrackColor = c.accentText, inactiveTrackColor = c.outlineWeak
    ) else SliderDefaults.colors()
}

/** 没显式指定颜色的输入框。 */
@Composable
fun schedaFieldColorsDefault(): TextFieldColors =
    if (LocalSchedaColors.current.dark) schedaFieldColors() else OutlinedTextFieldDefaults.colors()

/** 输入框配色（原先各弹窗手写的那套：蓝色描边 / 深色光标 / 灰色标签）。 */
@Composable
fun schedaFieldColors(): TextFieldColors {
    val c = LocalSchedaColors.current
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Color(0xFF64B5F6), unfocusedBorderColor = c.outline,
        cursorColor = c.textPrimary, focusedTextColor = c.textPrimary, unfocusedTextColor = c.textPrimary,
        focusedLabelColor = Color(0xFF64B5F6), unfocusedLabelColor = c.textDisabled)
}

/** 设置页开关。 */
@Composable
fun schedaSwitchColors(): SwitchColors {
    val c = LocalSchedaColors.current
    return if (c.dark) SwitchDefaults.colors(
        checkedThumbColor = Color(0xFF10344F),
        checkedTrackColor = c.accentText,
        uncheckedThumbColor = Color(0xFFB8BEC6),
        uncheckedTrackColor = c.outlineWeak,
        uncheckedBorderColor = c.outlineStrong,
        // 置灰（自动深色开启时的手动开关）：M3 默认的禁用色是浅色底的口径，深底上会发白
        disabledUncheckedThumbColor = Color(0xFFB8BEC6).copy(alpha = 0.38f),
        disabledUncheckedTrackColor = c.outlineWeak.copy(alpha = 0.38f),
        disabledUncheckedBorderColor = Color.Transparent,
        disabledCheckedThumbColor = Color(0xFF10344F).copy(alpha = 0.38f),
        disabledCheckedTrackColor = c.accentText.copy(alpha = 0.38f),
        disabledCheckedBorderColor = Color.Transparent,
    ) else SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = Color(0xFF1565C0),
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = c.outlineWeak,
        uncheckedBorderColor = Color(0xFF9E9E9E),
    )
}

/** 仍在用 MaterialTheme 的页面（增量更新页）的 M3 配色：浅色保持默认，深色换成深色 scheme。 */
@Composable
fun schedaM3Scheme() =
    if (LocalSchedaColors.current.dark) SchedaDarkM3Scheme else MaterialTheme.colorScheme

/** 深色下给 MaterialTheme 用的 scheme：取色口径与 [SchedaColors.dark] 一致。 */
private val SchedaDarkM3Scheme = darkColorScheme(
    primary = Color(0xFF64B5F6),
    onPrimary = Color(0xFF003258),
    primaryContainer = Color(0xFF1F4A73),
    onPrimaryContainer = Color(0xFFD6E7FF),
    inversePrimary = Color(0xFF1565C0),
    background = Color(0xFF121212),
    onBackground = Color(0xFFE6E6E6),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFE6E6E6),
    surfaceVariant = Color(0xFF1E1E1E),
    onSurfaceVariant = Color(0xFFA0A6B0),
    outline = Color(0xFF7A818C),
    outlineVariant = Color(0xFF2E3034),
    surfaceDim = Color(0xFF121212),
    surfaceBright = Color(0xFF36363A),
    surfaceContainerLowest = Color(0xFF0D0D0D),
    surfaceContainerLow = Color(0xFF1A1A1A),
    surfaceContainer = Color(0xFF1E1E1E),
    surfaceContainerHigh = Color(0xFF1E1E1E),
    surfaceContainerHighest = Color(0xFF282828),
)
