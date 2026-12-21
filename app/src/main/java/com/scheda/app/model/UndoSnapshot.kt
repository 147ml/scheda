package com.scheda.app.model

/**
 * 内存中的撤销快照（与持久化的 SerializableUndoSnapshot 对应）。
 * 不可变约定（保存浅捕获前提）：快照创建时列表已复制/只读，实例创建后不得原地修改；
 * SaveCapture 复制快照列表引用并在后台读取，编辑只允许替换快照实例。
 */
data class UndoSnapshot(
    val primitives: List<DrawingPrimitive>,
    val layers: List<Layer>,
    val blockDefs: List<BlockDef>,
    val canvasOffsetX: Float,
    val canvasOffsetY: Float,
    val canvasScale: Float,
    val activeLayerId: Int,
    val lastTextFontSize: Float,
    val lastNumberFontSize: Float,
    val numberLabel: NumberLabel,
    val selectedIndices: Set<Int> = emptySet(),
    val selectionRotation: Float = 0f,
    val images: List<ReferenceImage> = emptyList()
)
