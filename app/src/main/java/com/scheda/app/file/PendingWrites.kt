package com.scheda.app.file

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 写盘任务结果；SUPERSEDED = 排队中的旧写盘被同路径更新的保存合并丢弃，从未执行 */
enum class WriteOutcome { SUCCESS, FAILED, SUPERSEDED }

/**
 * 后台写入登记表（2026-10-14，2026-12-09 按文件两段式登记，2026-12-21 显式结果语义）。
 *
 * 2026-12-21 起保存快照改为「主线程同步浅捕获」：saveNow/autoSave 在提交时同步完成浅拷贝，
 * 登记一个已完成的 snapshot Future（捕获抛异常时以异常完成，供等待方区分失败）；
 * buildDocument/packUndoHistory/normalizeAll/cacheData 与全部写盘都在后台线程执行。
 * write Future 的结果为 [WriteOutcome]（成功/失败/被同路径更新的保存合并取代），
 * 等待方必须区分成功/失败/超时，不能只看 isDone。
 *
 * 等待口径：
 * - [awaitAllSnapshots]：打开/新建图纸前用，等所有快照就绪并区分成功/失败/超时；
 * - [awaitWritten]：打开/分享前用，等指定文件写盘完成并区分成功/失败/超时（无在途写盘=NONE）；
 * - [awaitAllWrites]：删除/批量删除/移动文件前用（挂起，不阻塞主线程），等所有写盘结束后才允许移动/删除。
 */
object PendingWrites {
    private class Entry(val snapshot: Future<*>, val write: Future<*>)

    /** awaitAllSnapshots 结果：正常、快照异常/失败、超时 */
    enum class SnapshotResult { SUCCESS, FAILED, TIMEOUT }

    /** awaitWritten 结果：成功、失败（业务失败或异常）、超时（仍在写）、NONE（该路径没有在途写盘） */
    enum class WaitResult {
        SUCCESS, FAILED, TIMEOUT, NONE;
        val isOk: Boolean get() = this == SUCCESS || this == NONE
    }

    /** awaitAllWrites 结果：全部成功、全部结束但有失败、超时仍有未结束写盘 */
    enum class AllWritesResult {
        COMPLETED, COMPLETED_WITH_FAILURES, TIMEOUT;
        val completed: Boolean get() = this != TIMEOUT
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    /**
     * 已结束但失败的写盘结果按路径保留一次：awaitAllSnapshots/awaitAllWrites 清理失败条目时写入，
     * 供随后该路径的 awaitWritten 识别为 FAILED（否则失败记录被清理后会被误判 NONE=成功）。
     * 下一次该路径 track 新保存或 awaitWritten 读取一次后清除。
     */
    private val failedPaths = ConcurrentHashMap.newKeySet<String>()

    /** 登记某文件的本次保存：snapshot 已完成/未完成都可能，write 依赖 snapshot。 */
    fun track(path: String, snapshot: Future<*>, write: Future<*>) {
        failedPaths.remove(path)
        entries[path] = Entry(snapshot, write)
    }

    /** 该路径是否有排队/执行中的写盘（热恢复「在途保存」校验与 UI 反馈用）。 */
    fun isWriteInFlight(path: String): Boolean {
        val entry = entries[path] ?: return false
        return !entry.write.isDone
    }

    /** 是否还有未完成的快照或写盘（首页「正在后台保存…」提示用）。 */
    fun hasPendingWrites(): Boolean = entries.values.any { !it.write.isDone || !it.snapshot.isDone }

    /**
     * 等所有未完成快照（打开/新建图纸前用）。
     * 统一 deadline 30s：同步浅捕获正常已瞬时完成；超时说明线程异常，返回 TIMEOUT 让调用方拒绝切换。
     * 快照 Future 以异常完成（如 OOM）时返回 FAILED，不能把 isDone 当成功。
     */
    suspend fun awaitAllSnapshots(timeoutMs: Long = 30_000): SnapshotResult = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0))
        while (true) {
            val pending = entries.values.filter { !it.snapshot.isDone }
            if (pending.isEmpty()) break
            var interrupted = false
            for (e in pending) {
                val remain = deadline - System.nanoTime()
                if (remain <= 0) break
                try {
                    e.snapshot.get(remain, TimeUnit.NANOSECONDS)
                } catch (_: TimeoutException) {
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    interrupted = true
                    break
                } catch (_: Throwable) {
                    // 异常完成（ExecutionException 等）：下面统一检查，不得当作成功
                }
            }
            if (interrupted) break
            if (entries.values.any { !it.snapshot.isDone } && deadline - System.nanoTime() <= 0) {
                return@withContext SnapshotResult.TIMEOUT
            }
        }
        if (entries.values.any { !it.snapshot.isDone }) return@withContext SnapshotResult.TIMEOUT
        var failed = false
        for (e in entries.values) {
            try {
                e.snapshot.get()
            } catch (_: Throwable) {
                failed = true
            }
        }
        pruneCompleted(keepFailures = true)
        if (failed) SnapshotResult.FAILED else SnapshotResult.SUCCESS
    }

    /**
     * 等指定文件的写盘完成（打开/分享前用）。
     * 分享要的是「落盘文件」本身，必须确保写盘成功结束（拿到含最新编辑的版本）；
     * 打开路径只有当返回 FAILED 时提示用户读到的是旧版本，TIMEOUT 表示仍在写。
     */
    suspend fun awaitWritten(path: String, timeoutMs: Long = 15_000): WaitResult = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0))
        while (true) {
            val e = entries[path] ?: return@withContext noEntryResult(path)
            if (!e.write.isDone) {
                val remain = deadline - System.nanoTime()
                if (remain <= 0) {
                    if (entries[path] === e) return@withContext WaitResult.TIMEOUT
                    continue
                }
                try {
                    e.write.get(remain, TimeUnit.NANOSECONDS)
                } catch (_: TimeoutException) {
                    // 仍在写：下面按 isDone 判 TIMEOUT
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@withContext WaitResult.TIMEOUT
                } catch (_: Throwable) {
                    // ExecutionException：Future 异常完成，outcomeOf 会判 FAILED
                }
            }
            // 等待期间同路径已登记更新的保存（旧任务被合并/取代）：改等最新任务，避免把旧结果当成功
            if (entries[path] !== e) continue
            val result = outcomeOf(e.write)
            if (e.snapshot.isDone && e.write.isDone) {
                entries.remove(path, e)
                pruneCompleted(keepFailures = true)
            }
            return@withContext result
        }
        @Suppress("UNREACHABLE_CODE")
        return@withContext WaitResult.TIMEOUT
    }

    /**
     * 挂起等待所有已登记写盘结束（删除/批量删除/移动文件前用；不阻塞主线程）。
     * 返回 TIMEOUT 时调用方不得执行文件操作；COMPLETED_WITH_FAILURES 表示写盘都已结束但有失败（无在途写盘，可安全操作）。
     */
    suspend fun awaitAllWrites(timeoutMs: Long = 30_000): AllWritesResult = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0))
        while (true) {
            val pending = entries.values.filter { !it.write.isDone }
            if (pending.isEmpty()) break
            var interrupted = false
            for (e in pending) {
                val remain = deadline - System.nanoTime()
                if (remain <= 0) break
                try {
                    e.write.get(remain, TimeUnit.NANOSECONDS)
                } catch (_: TimeoutException) {
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    interrupted = true
                    break
                } catch (_: Throwable) {
                }
            }
            if (interrupted) break
            if (entries.values.any { !it.write.isDone } && deadline - System.nanoTime() <= 0) {
                return@withContext AllWritesResult.TIMEOUT
            }
        }
        if (entries.values.any { !it.write.isDone }) return@withContext AllWritesResult.TIMEOUT
        var failed = false
        for (e in entries.values) {
            if (outcomeOf(e.write) == WaitResult.FAILED) failed = true
            try {
                e.snapshot.get()
            } catch (_: Throwable) {
                failed = true
            }
        }
        pruneCompleted(keepFailures = true)
        if (failed) AllWritesResult.COMPLETED_WITH_FAILURES else AllWritesResult.COMPLETED
    }

    /** 路径没有在途条目时的结果：若之前清理失败条目时留下失败标记则报告一次 FAILED，否则 NONE。 */
    private fun noEntryResult(path: String): WaitResult =
        if (failedPaths.remove(path)) WaitResult.FAILED else WaitResult.NONE

    private fun outcomeOf(future: Future<*>): WaitResult {
        if (!future.isDone) return WaitResult.TIMEOUT
        return try {
            when (val result = future.get()) {
                WriteOutcome.SUCCESS -> WaitResult.SUCCESS
                WriteOutcome.FAILED -> WaitResult.FAILED
                // 被同路径更新的保存合并丢弃：本次写盘没有执行，不能当作成功
                WriteOutcome.SUPERSEDED -> WaitResult.FAILED
                is Boolean -> if (result) WaitResult.SUCCESS else WaitResult.FAILED
                else -> WaitResult.SUCCESS
            }
        } catch (_: ExecutionException) {
            WaitResult.FAILED
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            WaitResult.TIMEOUT
        } catch (_: Throwable) {
            WaitResult.FAILED
        }
    }

    /** 清理快照与写盘都结束的条目（避免按文件累积）；[keepFailures] 时把失败结果留作一次性失败标记。 */
    private fun pruneCompleted(keepFailures: Boolean = false) {
        for (entry in entries.entries) {
            val e = entry.value
            if (e.snapshot.isDone && e.write.isDone) {
                if (keepFailures && (outcomeOf(e.write) == WaitResult.FAILED || snapshotFailed(e.snapshot))) {
                    failedPaths.add(entry.key)
                }
                entries.remove(entry.key, e)
            }
        }
    }

    private fun snapshotFailed(snapshot: Future<*>): Boolean = try {
        snapshot.get()
        false
    } catch (_: Throwable) {
        true
    }

    /** 仅 JVM 单测用：清空全局登记表，避免用例间相互影响。 */
    internal fun clearForTest() {
        entries.clear()
        failedPaths.clear()
    }
}
