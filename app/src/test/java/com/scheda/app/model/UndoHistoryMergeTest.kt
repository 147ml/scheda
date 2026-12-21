package com.scheda.app.model

import com.scheda.app.viewmodel.DrawingViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 补读回来的旧撤销历史与当前新操作快照的合并规则。 */
class UndoHistoryMergeTest {

    private fun snapshot(tag: Int): UndoSnapshot = UndoSnapshot(
        primitives = emptyList(),
        layers = emptyList(),
        blockDefs = emptyList(),
        canvasOffsetX = 0f,
        canvasOffsetY = 0f,
        canvasScale = 1f,
        activeLayerId = tag,
        lastTextFontSize = 40f,
        lastNumberFontSize = 30f,
        numberLabel = NumberLabel()
    )

    @Test
    fun fileHistoryComesBeforeCurrentSessionOps() {
        val fileHist = listOf(snapshot(1), snapshot(2))
        val current = listOf(snapshot(3))
        assertEquals(
            listOf(1, 2, 3),
            UndoHistoryMerge.merge(fileHist, current, DrawingViewModel.MAX_UNDO_HISTORY).map { it.activeLayerId }
        )
    }

    @Test
    fun overflowKeepsTheNewestSnapshotsInOrder() {
        val fileHist = (1..3).map { snapshot(it) }
        val current = (4..5).map { snapshot(it) }
        // 合并后共 5 条，上限 3：保留最新的 3 条（旧历史 3 + 新操作 4、5），旧的 1、2 被截掉
        assertEquals(listOf(3, 4, 5), UndoHistoryMerge.merge(fileHist, current, 3).map { it.activeLayerId })
    }

    @Test
    fun emptySidesAndZeroLimitAreHandled() {
        val current = listOf(snapshot(9))
        val fileHist = listOf(snapshot(1), snapshot(2), snapshot(3))
        assertEquals(
            listOf(9),
            UndoHistoryMerge.merge(emptyList(), current, DrawingViewModel.MAX_UNDO_HISTORY).map { it.activeLayerId }
        )
        assertEquals(listOf(2, 3), UndoHistoryMerge.merge(fileHist, emptyList(), 2).map { it.activeLayerId })
        assertTrue(UndoHistoryMerge.merge(fileHist, current, 0).isEmpty())
    }
}
