package com.scheda.app.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 主题偏好的读写与状态（SharedPreferences 持久化）。
 *
 * 两个开关都是 Compose 状态：设置页改动 → [SchedaTheme] 重组 → 全局换色，无需重启。
 * 折算规则见 [ThemePrefs]（纯函数，单测覆盖）。
 */
class ThemePrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 自动深色：开 = 跟随系统 */
    var autoDark: Boolean by mutableStateOf(
        prefs.getBoolean(ThemePrefs.KEY_AUTO_DARK, ThemePrefs.AUTO_DARK_DEFAULT)
    )
        private set

    /** 手动深色：仅在 [autoDark] 关闭时生效；值一直保留，重新关掉自动时沿用上次选择 */
    var manualDark: Boolean by mutableStateOf(
        prefs.getBoolean(ThemePrefs.KEY_MANUAL_DARK, ThemePrefs.MANUAL_DARK_DEFAULT)
    )
        private set

    fun resolveDark(systemDark: Boolean): Boolean =
        ThemePrefs.resolveDark(autoDark, manualDark, systemDark)

    fun updateAutoDark(value: Boolean) {
        autoDark = value
        prefs.edit().putBoolean(ThemePrefs.KEY_AUTO_DARK, value).apply()
    }

    fun updateManualDark(value: Boolean) {
        manualDark = value
        prefs.edit().putBoolean(ThemePrefs.KEY_MANUAL_DARK, value).apply()
    }

    companion object {
        const val PREFS_NAME = "scheda_theme"
    }
}
