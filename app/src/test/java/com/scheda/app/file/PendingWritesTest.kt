package com.scheda.app.file

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CompletableFuture

/** PendingWrites 显式结果语义：成功/失败/异常/超时，不把 isDone 当成功；挂起等待全部写盘。 */
class PendingWritesTest {

    @Before
    fun setUp() {
        PendingWrites.clearForTest()
    }

    @After
    fun tearDown() {
        PendingWrites.clearForTest()
    }

    private fun doneWrite(outcome: WriteOutcome = WriteOutcome.SUCCESS): CompletableFuture<WriteOutcome> =
        CompletableFuture.completedFuture(outcome)

    private fun doneSnapshot(): CompletableFuture<String> = CompletableFuture.completedFuture("snap")

    @Test
    fun awaitWrittenDistinguishesSuccessFailureExceptionTimeoutAndNone(): Unit = runBlocking {
        PendingWrites.track("/pw/ok.scheda", doneSnapshot(), doneWrite(WriteOutcome.SUCCESS))
        assertEquals(PendingWrites.WaitResult.SUCCESS, PendingWrites.awaitWritten("/pw/ok.scheda", 100))

        PendingWrites.track("/pw/fail.scheda", doneSnapshot(), doneWrite(WriteOutcome.FAILED))
        assertEquals(
            "isDone=true 但业务失败必须是 FAILED",
            PendingWrites.WaitResult.FAILED,
            PendingWrites.awaitWritten("/pw/fail.scheda", 100)
        )

        val exceptional = CompletableFuture<WriteOutcome>().apply {
            completeExceptionally(IllegalStateException("boom"))
        }
        PendingWrites.track("/pw/ex.scheda", doneSnapshot(), exceptional)
        assertEquals(PendingWrites.WaitResult.FAILED, PendingWrites.awaitWritten("/pw/ex.scheda", 100))

        val slow = CompletableFuture<WriteOutcome>()
        PendingWrites.track("/pw/slow.scheda", doneSnapshot(), slow)
        assertEquals(PendingWrites.WaitResult.TIMEOUT, PendingWrites.awaitWritten("/pw/slow.scheda", 40))
        slow.complete(WriteOutcome.SUCCESS)

        assertEquals(PendingWrites.WaitResult.NONE, PendingWrites.awaitWritten("/pw/none.scheda", 40))
    }

    @Test
    fun awaitWrittenWaitsForCompletionAndReturnsFinalOutcome(): Unit = runBlocking {
        val write = CompletableFuture<WriteOutcome>()
        PendingWrites.track("/pw/wait.scheda", doneSnapshot(), write)
        val waiter = async(Dispatchers.IO) { PendingWrites.awaitWritten("/pw/wait.scheda", 2_000) }
        delay(80)
        assertFalse(waiter.isCompleted)
        write.complete(WriteOutcome.FAILED)
        assertEquals(PendingWrites.WaitResult.FAILED, waiter.await())
    }

    @Test
    fun awaitWrittenFollowsNewerSaveWhenOldTaskIsCoalesced(): Unit = runBlocking {
        val path = "/pw/coalesce.scheda"
        val oldWrite = CompletableFuture<WriteOutcome>()
        PendingWrites.track(path, doneSnapshot(), oldWrite)
        val waiter = async(Dispatchers.IO) { PendingWrites.awaitWritten(path, 2_000) }
        delay(60)

        // 同路径新保存登记并取代旧的排队任务：旧任务被合并为 SUPERSEDED
        val newWrite = CompletableFuture<WriteOutcome>()
        PendingWrites.track(path, doneSnapshot(), newWrite)
        oldWrite.complete(WriteOutcome.SUPERSEDED)
        delay(60)
        assertFalse("旧任务被合并不能当作写盘成功放行", waiter.isCompleted)
        newWrite.complete(WriteOutcome.SUCCESS)
        assertEquals(PendingWrites.WaitResult.SUCCESS, waiter.await())
    }

    @Test
    fun awaitAllSnapshotsReportsOomSnapshotFailureAndTimeout(): Unit = runBlocking {
        PendingWrites.track("/pw/s-ok.scheda", doneSnapshot(), doneWrite())
        assertEquals(PendingWrites.SnapshotResult.SUCCESS, PendingWrites.awaitAllSnapshots(100))

        val oomSnapshot = CompletableFuture<String>().apply { completeExceptionally(OutOfMemoryError("oom")) }
        PendingWrites.track("/pw/s-fail.scheda", oomSnapshot, doneWrite(WriteOutcome.FAILED))
        assertEquals(
            "快照异常完成不能当作成功",
            PendingWrites.SnapshotResult.FAILED,
            PendingWrites.awaitAllSnapshots(100)
        )

        val snap = CompletableFuture<String>()
        val write = CompletableFuture<WriteOutcome>()
        PendingWrites.track("/pw/s-slow.scheda", snap, write)
        assertEquals(PendingWrites.SnapshotResult.TIMEOUT, PendingWrites.awaitAllSnapshots(40))
        snap.complete("late")
        write.complete(WriteOutcome.SUCCESS)
    }

    @Test
    fun awaitAllWritesWaitsAllAndDistinguishesFailuresAndTimeout(): Unit = runBlocking {
        PendingWrites.track("/pw/w1.scheda", doneSnapshot(), doneWrite(WriteOutcome.SUCCESS))
        PendingWrites.track("/pw/w2.scheda", doneSnapshot(), doneWrite(WriteOutcome.FAILED))
        assertEquals(PendingWrites.AllWritesResult.COMPLETED_WITH_FAILURES, PendingWrites.awaitAllWrites(100))

        PendingWrites.clearForTest()
        PendingWrites.track("/pw/w3.scheda", doneSnapshot(), doneWrite(WriteOutcome.SUCCESS))
        assertEquals(PendingWrites.AllWritesResult.COMPLETED, PendingWrites.awaitAllWrites(100))

        PendingWrites.clearForTest()
        val write = CompletableFuture<WriteOutcome>()
        PendingWrites.track("/pw/w4.scheda", doneSnapshot(), write)
        val waiter = async(Dispatchers.IO) { PendingWrites.awaitAllWrites(1_000) }
        delay(60)
        assertFalse("写盘未完成时挂起等待，不立即放行文件删除/移动", waiter.isCompleted)
        write.complete(WriteOutcome.SUCCESS)
        assertEquals(PendingWrites.AllWritesResult.COMPLETED, waiter.await())
    }

    @Test
    fun awaitAllWritesTimesOutWithoutReleasingWrite(): Unit = runBlocking {
        val snap = CompletableFuture<String>()
        val write = CompletableFuture<WriteOutcome>()
        PendingWrites.track("/pw/never.scheda", snap, write)
        assertEquals(PendingWrites.AllWritesResult.TIMEOUT, PendingWrites.awaitAllWrites(40))
        assertFalse(PendingWrites.AllWritesResult.TIMEOUT.completed)
        snap.complete("late")
        write.complete(WriteOutcome.SUCCESS)
    }

    @Test
    fun inFlightAndSnapshotExceptionPairing(): Unit = runBlocking {
        val write = CompletableFuture<WriteOutcome>()
        PendingWrites.track("/pw/inflight.scheda", doneSnapshot(), write)
        assertTrue(PendingWrites.isWriteInFlight("/pw/inflight.scheda"))
        assertTrue(PendingWrites.hasPendingWrites())
        assertFalse(PendingWrites.isWriteInFlight("/pw/other.scheda"))
        write.complete(WriteOutcome.SUCCESS)
        assertFalse(PendingWrites.isWriteInFlight("/pw/inflight.scheda"))

        // 快照构造异常：登记异常快照 + 失败写盘结果，等待方必须识别失败
        val oom = CompletableFuture<String>().apply { completeExceptionally(OutOfMemoryError("oom")) }
        PendingWrites.track("/pw/snapfail.scheda", oom, doneWrite(WriteOutcome.FAILED))
        assertEquals(
            PendingWrites.WaitResult.FAILED,
            PendingWrites.awaitWritten("/pw/snapfail.scheda", 100)
        )
    }

    @Test
    fun failedWriteSurvivesSnapshotPruneUntilAwaitWrittenReportsItOnce() = runBlocking {
        val path = "/pw/fail-after-prune.scheda"
        PendingWrites.track(path, doneSnapshot(), doneWrite(WriteOutcome.FAILED))
        // 打开其他图纸/等待快照时会清理已完成条目：失败结果不能被清理成 NONE（成功语义）
        assertEquals(PendingWrites.SnapshotResult.SUCCESS, PendingWrites.awaitAllSnapshots(100))
        assertEquals(PendingWrites.WaitResult.FAILED, PendingWrites.awaitWritten(path, 100))
        assertEquals("失败提示只消费一次", PendingWrites.WaitResult.NONE, PendingWrites.awaitWritten(path, 100))

        // 同一路径新的成功保存会清掉旧的失败标记
        PendingWrites.track(path, doneSnapshot(), doneWrite(WriteOutcome.FAILED))
        assertEquals(PendingWrites.SnapshotResult.SUCCESS, PendingWrites.awaitAllSnapshots(100))
        PendingWrites.track(path, doneSnapshot(), doneWrite(WriteOutcome.SUCCESS))
        assertEquals(PendingWrites.WaitResult.SUCCESS, PendingWrites.awaitWritten(path, 100))

        // 快照异常条目被 awaitAllSnapshots 报告失败后，失败标记仍可供该路径 awaitWritten 识别一次
        val oomPath = "/pw/oom-after-prune.scheda"
        val oom = CompletableFuture<String>().apply { completeExceptionally(OutOfMemoryError("oom")) }
        PendingWrites.track(oomPath, oom, doneWrite(WriteOutcome.FAILED))
        assertEquals(PendingWrites.SnapshotResult.FAILED, PendingWrites.awaitAllSnapshots(100))
        assertEquals(PendingWrites.WaitResult.FAILED, PendingWrites.awaitWritten(oomPath, 100))
    }
}
