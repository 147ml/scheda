package com.scheda.app.model

import androidx.compose.ui.graphics.Color

/**
 * 图层。
 * 不可变约定（保存浅捕获前提）：val 字段 data class，编辑只能 copy() 替换；禁止原地修改。
 */
data class Layer(
    val id: Int,
    val name: String,
    val color: Color = Color.Black,
    val isVisible: Boolean = true,
    val isLocked: Boolean = false
)
