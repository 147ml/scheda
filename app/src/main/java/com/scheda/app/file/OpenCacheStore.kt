package com.scheda.app.file

import com.scheda.app.model.UndoSnapshot
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32

/** 源文件身份：绝对路径 + 大小 + 修改时间。任一项变化缓存即失效。 */
data class FileIdentity(
    val path: String,
    val size: Long,
    val mtime: Long
) {
    companion object {
        fun of(file: File): FileIdentity? {
            if (!file.isFile) return null
            return FileIdentity(file.absoluteFile.absolutePath, file.length(), file.lastModified())
        }
    }
}

/**
 * 打开用二进制快照缓存 + 最近一张内存缓存。
 *
 * 磁盘缓存位于 App 私有目录（调用方传入，通常 filesDir/opencache），按源文件绝对路径
 * SHA-256 命名，不写入用户图纸目录。文件头记录格式版本、源路径/大小/mtime 和载荷校验，
 * 任一项不匹配或损坏即作废并回退正常解析。
 *
 * 内存只保留最近一张成功加载的文档本体（+ 可选的内存撤销快照）。
 */
class OpenCacheStore(private val cacheDir: File) {

    companion object {
        private const val MAGIC = 0x53434843 // "SCHC"
        private const val FORMAT_VERSION = 1
        private const val CACHE_EXT = ".bin"
        private const val PART_SUFFIX = ".part"
        private const val MAX_PATH_BYTES = 16 * 1024
        private const val MAX_CACHE_BYTES = 512L * 1024 * 1024
        private const val STALE_PART_AGE_MS = 60_000L

        fun cacheKey(path: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
            }
            return sb.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }

    private data class Header(
        val identity: FileIdentity,
        val payloadLength: Int,
        val payloadCrc: Long
    )

    private data class MemoryEntry(
        val path: String,
        val size: Long,
        val mtime: Long,
        val data: DocumentData,
        val undoHistory: List<UndoSnapshot>?,
        val historyReady: Boolean
    )

    /** 内存缓存命中内容。historyReady=true 时 undoHistory 为当前完整的撤销历史（可为空列表）。 */
    data class MemoryHit(
        val data: DocumentData,
        val undoHistory: List<UndoSnapshot>?,
        val historyReady: Boolean
    )

    @Volatile private var memoryEntry: MemoryEntry? = null

    // ─── 磁盘缓存 ─────────────────────────────────────────

    fun cacheFileFor(path: String): File = File(cacheDir, cacheKey(path) + CACHE_EXT)

    fun readDisk(file: File): DocumentData? {
        val current = FileIdentity.of(file)
        if (current == null) {
            // 源文件不存在/被移走：只清内存缓存；磁盘缓存不立即删除，交给启动清理/后续写入，
            // 避免与 cacheExecutor 刚发布的缓存竞态（2026-12-21）。
            invalidateMemory(file.absoluteFile.absolutePath)
            return null
        }
        val cache = cacheFileFor(current.path)
        if (!cache.isFile) return null
        return try {
            val validated = readAndValidate(cache) ?: return null
            // 身份失配（源文件已被本次保存改写而磁盘缓存还没追上等）只作废本次读取，不立即删文件：
            // 源文件刚保存后 cacheExecutor 可能刚发布新缓存，删 target 会误删新缓存并造成回退慢路径。
            // 旧/损坏缓存交给 cleanupOrphans 或下一次 writeDiskWithIdentity 覆盖。
            if (validated.first.identity != current) return null
            OpenCacheCodec.decode(validated.second)
        } catch (_: Throwable) {
            null
        }
    }

    fun writeDisk(file: File, data: DocumentData): Boolean {
        val identity = FileIdentity.of(file) ?: return false
        return writeDiskWithIdentity(file, data, identity)
    }

    /**
     * 按调用方在写盘成功那一刻抓到的 [identity] 写缓存，避免后台排队期间源文件已被下一次保存改写。
     * 发布前再核对一次源文件身份；若已变化则放弃，由更新的那次保存负责写缓存。
     */
    fun writeDiskWithIdentity(file: File, data: DocumentData, identity: FileIdentity): Boolean {
        if (identity.path != file.absoluteFile.absolutePath) return false
        // 排队期间已有更新的保存落盘 → 直接放弃旧快照，不白做编码
        if (FileIdentity.of(file) != identity) return false
        val target = cacheFileFor(identity.path)
        val tmp = File(cacheDir, target.name + PART_SUFFIX)
        return try {
            cacheDir.mkdirs()
            val payload = OpenCacheCodec.encode(data)
            val crc = CRC32().apply { update(payload) }.value and 0xFFFFFFFFL
            DataOutputStream(FileOutputStream(tmp)).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(FORMAT_VERSION)
                val pathBytes = identity.path.toByteArray(Charsets.UTF_8)
                out.writeInt(pathBytes.size)
                out.write(pathBytes)
                out.writeLong(identity.size)
                out.writeLong(identity.mtime)
                out.writeInt(payload.size)
                out.writeLong(crc)
                out.write(payload)
            }
            val now = FileIdentity.of(file)
            if (now == null || now != identity) {
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            false
        }
    }

    /** 清理源文件已不存在、已改名或身份失配的缓存，以及损坏/版本不符的缓存和残留临时文件。 */
    fun cleanupOrphans() {
        val files = cacheDir.listFiles() ?: return
        for (f in files) {
            if (!f.isFile) continue
            if (f.name.endsWith(PART_SUFFIX)) {
                // 只清崩溃遗留的旧临时文件；刚重启组合时可能还有正在写的缓存任务
                if (System.currentTimeMillis() - f.lastModified() > STALE_PART_AGE_MS) {
                    runCatching { f.delete() }
                }
                continue
            }
            if (!f.name.endsWith(CACHE_EXT)) continue
            try {
                // 启动清理只读文件头（不扫整份载荷，避免缓存多时拖慢启动）；载荷损坏留到打开时校验作废。
                val header = DataInputStream(BufferedInputStream(FileInputStream(f))).use { readHeader(it) }
                val source = File(header.identity.path)
                val current = FileIdentity.of(source)
                if (current == null || current != header.identity || cacheFileFor(header.identity.path) != f) {
                    f.delete()
                }
            } catch (_: Throwable) {
                runCatching { f.delete() }
            }
        }
    }

    private fun readAndValidate(cache: File): Pair<Header, ByteArray>? {
        if (!cache.isFile || cache.length() > MAX_CACHE_BYTES) return null
        val raw = cache.readBytes()
        DataInputStream(ByteArrayInputStream(raw)).use { input ->
            val header = readHeader(input)
            val remaining = input.available()
            if (header.payloadLength != remaining) return null
            val payload = ByteArray(remaining)
            input.readFully(payload)
            val actualCrc = CRC32().apply { update(payload) }.value and 0xFFFFFFFFL
            if (actualCrc != header.payloadCrc) return null
            return header to payload
        }
    }

    private fun readHeader(input: DataInputStream): Header {
        if (input.readInt() != MAGIC) throw IOException("bad cache magic")
        if (input.readInt() != FORMAT_VERSION) throw IOException("bad cache version")
        val pathLen = input.readInt()
        if (pathLen <= 0 || pathLen > MAX_PATH_BYTES) throw IOException("bad cache path")
        val pathBytes = ByteArray(pathLen)
        input.readFully(pathBytes)
        val path = String(pathBytes, Charsets.UTF_8)
        val size = input.readLong()
        val mtime = input.readLong()
        val payloadLength = input.readInt()
        if (payloadLength < 0) throw IOException("bad cache payload length")
        val crc = input.readLong()
        return Header(FileIdentity(path, size, mtime), payloadLength, crc)
    }

    // ─── 内存缓存 ─────────────────────────────────────────

    fun readMemory(file: File): MemoryHit? {
        val current = FileIdentity.of(file)
        if (current == null) {
            invalidateMemory(file.absoluteFile.absolutePath)
            return null
        }
        val entry = memoryEntry ?: return null
        if (entry.path != current.path) return null
        if (entry.size != current.size || entry.mtime != current.mtime) {
            synchronized(this) {
                if (memoryEntry === entry) memoryEntry = null
            }
            return null
        }
        return MemoryHit(entry.data, entry.undoHistory?.toList(), entry.historyReady)
    }

    fun putMemory(
        identity: FileIdentity,
        data: DocumentData,
        undoHistory: List<UndoSnapshot>?,
        historyReady: Boolean
    ) {
        putMemoryInternal(identity, data, undoHistory, historyReady, replaceOtherPath = true)
    }

    /**
     * 后台保存完成时更新内存缓存：若用户已经打开/加载了另一张图纸（内存里已是别的路径），
     * 这次旧图的保存不得把"最近一张"覆盖回旧图。
     */
    fun putMemoryForSave(
        identity: FileIdentity,
        data: DocumentData,
        undoHistory: List<UndoSnapshot>?,
        historyReady: Boolean
    ) {
        putMemoryInternal(identity, data, undoHistory, historyReady, replaceOtherPath = false)
    }

    private fun putMemoryInternal(
        identity: FileIdentity,
        data: DocumentData,
        undoHistory: List<UndoSnapshot>?,
        historyReady: Boolean,
        replaceOtherPath: Boolean
    ) {
        val current = FileIdentity.of(File(identity.path))
        if (current == null || current != identity) return
        val body = data.copy(undoHistory = null, undoHistoryV2 = null)
        synchronized(this) {
            val existing = memoryEntry
            if (!replaceOtherPath && existing != null && existing.path != identity.path) return
            memoryEntry = MemoryEntry(
                path = identity.path,
                size = identity.size,
                mtime = identity.mtime,
                data = body,
                undoHistory = undoHistory?.toList(),
                historyReady = historyReady
            )
        }
    }

    /** 后台历史补读完成后，把已经解析好的内存撤销快照补进当前内存缓存。 */
    fun updateMemoryHistory(file: File, undoHistory: List<UndoSnapshot>) {
        val current = FileIdentity.of(file) ?: return
        synchronized(this) {
            val entry = memoryEntry ?: return
            if (entry.path != current.path || entry.size != current.size || entry.mtime != current.mtime) return
            memoryEntry = entry.copy(undoHistory = undoHistory.toList(), historyReady = true)
        }
    }

    fun invalidateMemory(path: String) {
        val abs = File(path).absoluteFile.absolutePath
        synchronized(this) {
            if (memoryEntry?.path == abs) memoryEntry = null
        }
    }

    fun invalidateAllMemory() {
        synchronized(this) {
            memoryEntry = null
        }
    }

    // ─── 删除 / 移动 / 改名时清理 ─────────────────────────

    /** 文件被删除、移入回收站或移动前调用：清掉源文件（或整个文件夹内图纸）对应的磁盘缓存与内存缓存。 */
    fun invalidateFor(file: File) {
        val paths = if (file.isDirectory) {
            file.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".scheda") }
                .map { it.absoluteFile.absolutePath }
                .toList()
        } else {
            listOf(file.absoluteFile.absolutePath)
        }
        for (path in paths) invalidateForPath(path)
    }

    fun invalidateForPath(path: String) {
        val abs = File(path).absoluteFile.absolutePath
        runCatching { cacheFileFor(abs).delete() }
        invalidateMemory(abs)
    }
}
