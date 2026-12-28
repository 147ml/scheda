package com.scheda.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import com.scheda.app.ui.components.SpringOverscrollProvider
import com.scheda.app.ui.screens.MainScreen
import com.scheda.app.ui.theme.SchedaTheme
import com.scheda.app.ui.theme.ThemePrefsStore

/**
 * 主 Activity — Scheda 手绘 CAD 应用入口。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // 根部统一换掉系统 overscroll：全部滚动容器使用自写弹性回弹，玻璃采样与内容同帧同步
            SpringOverscrollProvider {
                // 主题偏好挂在 Activity 级：设置页改开关 → 这里重组 → 全局换色
                val themePrefs = remember { ThemePrefsStore(applicationContext) }
                SchedaTheme(prefs = themePrefs) {
                    MainScreen(theme = themePrefs)
                }
            }
        }
    }
}
