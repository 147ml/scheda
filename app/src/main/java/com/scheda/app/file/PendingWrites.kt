package com.scheda.app.file

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * 后台写入登记表（2026-10-14，2026-12-09 改为按文件两段式登记）。
 *
 * saveNow 把「构建快照（buildDocument）」和「写盘」拆成两个 Future：
 * - snapshot 读的是 ViewModel 的活状态，切换/新建文档前必须等它完成，
 *   否则旧文件的保存任务会把新图的状态写进旧文件；
 * - write 只消费已经不可变的快照，可以在后台继续，不再阻塞打开下一张图纸。
 *
 * 等待口径：
 * - [awaitAllSnapshots]：打开/新建图纸前用，等所有未完成快照（全局 ViewModel 状态只有一份，
 *   必须全部就绪才能清空/切换）；
 * - [await]：分享前用，只等指定文件的快照（写盘可能仍在后台，原子替换保证文件始终完整）；
 * - [awaitBlocking]：删除/批量删除/移动文件前用，等所有写盘完成，避免与文件移动竞争。
 *
 * 快照与写盘分别跑在 DrawingViewModel 的两个单线程 executor 上：
 * 共用会让「上一张大图的写盘」挡在「下一次快照」前面，等于又回到等整盘写完。
 */
object PendingWrites {
    private class Entry(val snapshot: Future<*>, val write: Future<*>)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** 登记某文件的本次保存：snapshot 已完成/未完成都可能，write 依赖 snapshot。 */
    fun track(path: String, snapshot: Future<*>, write: Future<*>) {
        entries[path] = Entry(snapshot, write)
        pruneCompleted()
    }

    /**
     * 等所有未完成快照（打开/新建图纸前用）。
     * 统一 deadline 30s：正常快照几百毫秒，超时说明存储或线程异常，返回 false 让调用方**拒绝切换**——
     * 不能放行：快照没完成就清空画布，旧文件的保存任务可能把新文档的数据写进旧文件。
     */
    suspend fun awaitAllSnapshots(timeoutMs: Long = 30_000): Boolean = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val pending = entries.values.filter { !it.snapshot.isDone }
            if (pending.isEmpty()) break
            if (deadline - System.nanoTime() <= 0) break
            for (e in pending) {
                val remain = deadline - System.nanoTime()
                if (remain <= 0) break
                try { e.snapshot.get(remain, TimeUnit.NANOSECONDS) } catch (_: Throwable) {}
            }
        }
        val allDone = entries.values.all { it.snapshot.isDone }
        pruneCompleted()
        allDone
    }

    /**
     * 等指定文件的写盘完成（分享前用）。
     * 与 [await] 的区别：分享要的是「落盘文件」本身，必须确保写盘结束、
     * 拿到的是含最新编辑的版本，而不是上一完整版本（原子替换只保证不损坏，不保证最新）。
     */
    suspend fun awaitWritten(path: String) {
        val e = entries[path] ?: return
        if (!e.write.isDone) {
            withContext(Dispatchers.IO) {
                try { e.write.get(15, TimeUnit.SECONDS) } catch (_: Throwable) {}
            }
        }
        pruneCompleted()
    }

    /** 同步有限等待所有写盘完成（仅供无法异步化的文件操作）；极端窗口最多等 timeoutMs。 */
    fun awaitBlocking(timeoutMs: Long = 2000) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        for (entry in entries.entries) {
            val e = entry.value
            if (e.write.isDone) continue
            val remain = deadline - System.nanoTime()
            if (remain <= 0) break
            try { e.write.get(remain, TimeUnit.NANOSECONDS) } catch (_: Throwable) {}
        }
        pruneCompleted()
    }

    /** 清理快照与写盘都结束的条目（避免按文件累积）。 */
    private fun pruneCompleted() {
        for (entry in entries.entries) {
            val e = entry.value
            if (e.snapshot.isDone && e.write.isDone) entries.remove(entry.key, e)
        }
    }
}
