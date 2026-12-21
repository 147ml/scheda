package com.scheda.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 深色模式（v3.13）：偏好折算规则 + 两套色板的规格。
 *
 * 色板是纯 Kotlin（不碰 Android 框架），直接在 JVM 里断言：
 * 深色板必须等于约定的夜间配色；浅色板必须等于深色模式上线前的原值——
 * 有人调浅色值时这里会红，保证浅色模式观感不被深色功能带偏。
 */
class ThemePrefsTest {

    // ── 偏好折算 ──

    /** 自动深色开：只看系统，手动值不参与 */
    @Test
    fun autoDark_followsSystemAndIgnoresManual() {
        for (manual in listOf(false, true)) {
            assertTrue("系统深色 → 深色（手动值 $manual 不参与）",
                ThemePrefs.resolveDark(autoDark = true, manualDark = manual, systemDark = true))
            assertFalse("系统浅色 → 浅色（手动值 $manual 不参与）",
                ThemePrefs.resolveDark(autoDark = true, manualDark = manual, systemDark = false))
        }
    }

    /** 自动深色关：只看手动值，与系统相反也照常成立 */
    @Test
    fun manualDark_ignoresSystem() {
        for (system in listOf(false, true)) {
            assertTrue("手动深色 → 深色（系统深色=$system）",
                ThemePrefs.resolveDark(autoDark = false, manualDark = true, systemDark = system))
            assertFalse("手动浅色 → 浅色（系统深色=$system）",
                ThemePrefs.resolveDark(autoDark = false, manualDark = false, systemDark = system))
        }
    }

    /** 默认跟随系统：升级后系统开深色的用户直接得到深色界面 */
    @Test
    fun defaults_followSystem() {
        assertTrue(ThemePrefs.AUTO_DARK_DEFAULT)
        assertFalse(ThemePrefs.MANUAL_DARK_DEFAULT)
    }

    // ── 色板规格 ──

    /** 深色板 = 夜间配色 */
    @Test
    fun darkPalette_matchesSpec() {
        val d = SchedaColors.dark()
        assertTrue(d.dark)
        assertEquals(Color(0xFF121212), d.bg)            // 背景
        assertEquals(Color(0xFF1E1E1E), d.surfaceSolid)  // 卡片 / 弹窗
        assertEquals(Color(0xFFE6E6E6), d.textPrimary)   // 主文字
        assertEquals(Color(0xFFA0A6B0), d.textSecondary) // 次文字
        assertEquals(Color(0xFF64B5F6), d.accentText)    // 主色蓝
        assertEquals(Color(0x33FFFFFF), d.glassTint)     // 玻璃 20% 白雾面
    }

    /** 浅色板 = 深色模式上线前的原值 */
    @Test
    fun lightPalette_keepsLegacyColors() {
        val l = SchedaColors.light()
        assertFalse(l.dark)
        assertEquals(Color(0xFFF7F8FA), l.bg)
        assertEquals(Color(0xE0FFFFFF), l.surface)
        assertEquals(Color(0xFF2A2A2A), l.textPrimary)
        assertEquals(Color(0xFF666666), l.textSecondary)
        assertEquals(Color(0xFF1565C0), l.accentText)
        assertEquals(Color(0xFF1976D2), l.accentHome)
        assertEquals(Color(0x0AFFFFFF), l.glassTint)
        assertEquals(Color.Black, l.contentDefault)
    }

    // ── 玻璃面前景色 ──

    /** 浅色：玻璃采样的是浅色页面 / 纸面，原深底配色里的白字要压深 */
    @Test
    fun lightGlassFg_darkensLegacyDarkBarColors() {
        val l = SchedaColors.light()
        assertEquals(Color(0xFF2A2A2A), l.onGlass(Color.White))
        assertEquals(Color(0xFF2A2A2A), l.onGlass(Color(0xFFFFFFFF)))
        assertEquals(Color(0xFF1565C0), l.onGlass(Color(0xFF64B5F6)))
        assertEquals(Color(0xFF555555), l.onGlass(Color(0xFFCCCCCC)))
        assertEquals(Color(0xFFD32F2F), l.onGlass(Color(0xFFFF6B6B)))
        // 表外的颜色原样返回
        assertEquals(Color(0xFF123456), l.onGlass(Color(0xFF123456)))
    }

    /** 深色：玻璃膜本身是深色，白字提亮成主文字色，其余原样 */
    @Test
    fun darkGlassFg_onlyLiftsWhite() {
        val d = SchedaColors.dark()
        assertEquals(d.textPrimary, d.onGlass(Color.White))
        assertEquals(Color(0xFF64B5F6), d.onGlass(Color(0xFF64B5F6)))
        assertEquals(Color(0xFFAAAAAA), d.onGlass(Color(0xFFAAAAAA)))
        assertEquals(Color(0xFF4CAF50), d.onGlass(Color(0xFF4CAF50)))
    }
}
