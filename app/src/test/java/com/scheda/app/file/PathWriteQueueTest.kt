package com.scheda.app.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同文件写盘合并：排队中的旧任务被最新任务替换丢弃，正在执行（已 poll 取走）的不受影响。 */
class PathWriteQueueTest {

    @Test
    fun samePathCoalescesQueuedJobsAndKeepsFifoAcrossPaths() {
        val queue = PathWriteQueue<String>()
        assertNull(queue.offer("/a.scheda", "a-1"))
        assertEquals("旧排队任务被替换并返回供标记 SUPERSEDED", "a-1", queue.offer("/a.scheda", "a-2"))
        assertTrue(queue.contains("/a.scheda"))
        assertNull(queue.offer("/b.scheda", "b-1"))

        assertEquals("a-2", queue.poll())
        assertEquals("b-1", queue.poll())
        assertTrue(queue.isEmpty())
    }

    @Test
    fun polledRunningJobIsNotCancelledByNewOffer() {
        val queue = PathWriteQueue<String>()
        queue.offer("/a.scheda", "running")
        assertEquals("running", queue.poll())
        assertFalse("正在执行的任务已离开待写队列", queue.contains("/a.scheda"))

        assertNull("同路径后来的任务只能排队，不能替换正在执行的任务", queue.offer("/a.scheda", "queued-next"))
        assertEquals("queued-next", queue.offer("/a.scheda", "queued-latest"))
        assertEquals("queued-latest", queue.poll())
    }
}
