package com.scheda.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.scheda.app.ui.theme.LocalSchedaColors
import com.scheda.app.ui.theme.ThemePrefsStore
import com.scheda.app.ui.theme.schedaSwitchColors

/**
 * 设置页（v3.13）：深色模式开关，从首页顶栏进入。
 * · 「跟随系统切换深色模式」开：跟随系统深色模式；
 * · 关：下方「深色模式」可手动切换（自动开启时置灰）。
 * 两项都持久化，改动即时生效（SchedaTheme 读同一份状态）。
 */
@Composable
fun SettingsScreen(theme: ThemePrefsStore, onBack: () -> Unit) {
    val c = LocalSchedaColors.current
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().background(c.pageGradient)) {
        Surface(color = c.surface, shadowElevation = 1.dp) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().height(48.dp).padding(start = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.Outlined.ArrowBack, "返回", tint = c.textPrimary)
                }
                Text("设置", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = c.textPrimary)
            }
        }

        Column(Modifier.padding(16.dp)) {
            Text("外观", fontSize = 12.sp, color = c.textTertiary,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = c.card,
                border = BorderStroke(1.dp, c.hairline)
            ) {
                Column(Modifier.fillMaxWidth()) {
                    SettingSwitchRow(
                        title = "跟随系统切换深色模式",
                        checked = theme.autoDark,
                        onCheckedChange = { theme.updateAutoDark(it) }
                    )
                    HorizontalDivider(thickness = 0.5.dp, color = c.hairline,
                        modifier = Modifier.padding(start = 16.dp))
                    SettingSwitchRow(
                        title = "深色模式",
                        checked = theme.manualDark,
                        enabled = !theme.autoDark,
                        onCheckedChange = { theme.updateManualDark(it) }
                    )
                }
            }
        }
    }
}

/** 标题 + 右侧开关；整行可点，开关本体不重复响应。 */
@Composable
private fun SettingSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    val c = LocalSchedaColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            color = if (enabled) c.textPrimary else c.textDisabled,
            modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, colors = schedaSwitchColors())
    }
}
