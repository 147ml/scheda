package com.scheda.app.model

/**
 * 合并从文件补读回来的旧撤销历史与当前会话中已经产生的新历史。
 *
 * 文件里的旧快照排在前面，当前新操作排在后面；总数超过上限时保留最新的若干条。
 */
object UndoHistoryMerge {
    fun merge(
        fileHistory: List<UndoSnapshot>,
        currentHistory: List<UndoSnapshot>,
        maxSnapshots: Int
    ): List<UndoSnapshot> {
        if (maxSnapshots <= 0) return emptyList()
        return (fileHistory + currentHistory).takeLast(maxSnapshots)
    }
}
