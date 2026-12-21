package com.scheda.app.ui.theme

/**
 * 主题偏好的折算规则（纯 Kotlin，无 Android 依赖，JVM 单测可验）。
 *
 * 偏好只有两个开关：
 * · 自动深色 [KEY_AUTO_DARK]：开 = 跟随系统深色模式；关 = 用手动开关 [KEY_MANUAL_DARK]。
 * · 手动深色 [KEY_MANUAL_DARK]：仅自动深色关闭时生效，其值始终保留（重新打开自动再关掉时还在）。
 */
object ThemePrefs {
    const val KEY_AUTO_DARK = "theme_auto_dark"
    const val KEY_MANUAL_DARK = "theme_manual_dark"

    /** 默认跟随系统：系统开深色的用户升级后直接得到深色界面。 */
    const val AUTO_DARK_DEFAULT = true
    const val MANUAL_DARK_DEFAULT = false

    /** 折算成「当前是否深色」：自动开 = 看系统，自动关 = 只看手动值（与系统无关）。 */
    fun resolveDark(autoDark: Boolean, manualDark: Boolean, systemDark: Boolean): Boolean =
        if (autoDark) systemDark else manualDark
}
