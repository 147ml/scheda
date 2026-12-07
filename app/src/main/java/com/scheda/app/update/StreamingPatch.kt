package com.scheda.app.update

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels

/**
 * 流式 BSDIFF40 补丁合成。
 *
 * 补丁体只有 MB 级 → header 后三段（ctrl/diff/extra 的 bzip2 压缩段）按已知长度切成独立
 * byte[]，各自包 ByteArrayInputStream，避开 BZip2CompressorInputStream 跨段 over-read；
 * 旧 APK 用 RandomAccessFile 按 oldPos 定位（ctrl 的 z 是旧文件回退量、**可为负**——顺序流
 * skip 的写法遇到负 z 会炸），新 APK 顺序写。峰值内存 = 两块 1MB 复用缓冲 + 补丁体本身，
 * 与 APK 大小无关。
 *
 * 格式（与发布端 jbsdiff 一致，两路输出逐字节相同）：
 *  header 32B = "BSDIFF40" + ctrlLen(8) + diffLen(8) + newSize(8)，
 *    整数小端 8 字节、buf[7] 的 bit7 是符号位（z 可为负；x/y 与三个长度恒非负）；
 *  随后 ctrl、diff、extra 三段 bzip2 数据连续排列，extra 段到补丁体末尾。
 *  ctrl 每组 (x, y, z)：
 *    ① 新文件追加 x 字节 = 旧文件 oldPos 起 x 字节 + diff 流顺序读 x 字节（逐字节有符号相加）
 *    ② 新文件追加 y 字节 = extra 流顺序读 y 字节（原样拷贝）
 *    ③ 旧文件位置 oldPos += z（可回退，下一轮 diff 前 seek 到位）
 */
object StreamingPatch {

    private const val MAGIC = "BSDIFF40"
    private const val HDR_SIZE = 32
    private const val BUF = 1 shl 20 // 1MB 复用缓冲 ×2（old / diff）

    /** 合成：旧 APK + 补丁体 → 写入 [outFile]。异常原样抛出，由调用方兜底提示装整包。 */
    fun patch(oldFile: File, patchBody: ByteArray, outFile: File) {
        require(patchBody.size >= HDR_SIZE) { "补丁体过短" }
        require(String(patchBody, 0, 8, Charsets.US_ASCII) == MAGIC) { "补丁体不是 BSDIFF40" }
        val ctrlLen = offsetAt(patchBody, 8)
        val diffLen = offsetAt(patchBody, 16)
        val newSize = offsetAt(patchBody, 24)
        require(ctrlLen >= 0 && diffLen >= 0 && newSize >= 0) { "补丁头长度异常" }
        val total = HDR_SIZE.toLong() + ctrlLen + diffLen
        require(total <= patchBody.size) { "补丁体截断" }

        val ctrlStart = HDR_SIZE
        val diffStart = HDR_SIZE + ctrlLen.toInt()
        val extraStart = diffStart + diffLen.toInt()
        val ctrlSeg = patchBody.copyOfRange(ctrlStart, diffStart)
        val diffSeg = patchBody.copyOfRange(diffStart, extraStart)
        val extraSeg = patchBody.copyOfRange(extraStart, patchBody.size)

        val ctrlIn = bzip(ctrlSeg)
        val diffIn = bzip(diffSeg)
        val extraIn = bzip(extraSeg)
        val raf = RandomAccessFile(oldFile, "r")
        val oldIn = Channels.newInputStream(raf.channel) // 每轮 diff 前 raf.seek(oldPos) 定位
        val oldLen = raf.length()
        val out = BufferedOutputStream(FileOutputStream(outFile), BUF)
        try {
            var newPos = 0L
            var oldPos = 0L
            val bufOld = ByteArray(BUF)
            val bufDiff = ByteArray(BUF)
            while (newPos < newSize) {
                val x = readOffset(ctrlIn)
                val y = readOffset(ctrlIn)
                val z = readOffset(ctrlIn)
                // x/y 是块长恒非负；z 是旧文件回退量、可为负（bsdiff 官方语义）
                require(x >= 0 && y >= 0) { "ctrl 块长异常" }

                // ① diff：new = old + diff（逐字节有符号相加，溢出按 mod 256 回绕，与 bspatch 一致）
                require(oldPos >= 0 && oldPos + x <= oldLen) { "旧文件位置越界" }
                raf.seek(oldPos)
                var rem = x
                while (rem > 0) {
                    val n = minOf(rem, BUF.toLong()).toInt()
                    readFully(oldIn, bufOld, n)
                    readFully(diffIn, bufDiff, n)
                    for (i in 0 until n) {
                        bufOld[i] = (bufOld[i].toInt() + bufDiff[i].toInt()).toByte()
                    }
                    out.write(bufOld, 0, n)
                    newPos += n
                    rem -= n
                }
                oldPos += x

                // ② extra：原样拷贝（不动旧文件位置）
                rem = y
                while (rem > 0) {
                    val n = minOf(rem, BUF.toLong()).toInt()
                    readFully(extraIn, bufOld, n)
                    out.write(bufOld, 0, n)
                    newPos += n
                    rem -= n
                }

                // ③ 旧文件位置更新 z（可负=回退；下一轮 diff 前统一 seek）
                oldPos += z
            }
            out.flush()
        } finally {
            runCatching { out.close() }
            runCatching { raf.close() }
            runCatching { ctrlIn.close() }
            runCatching { diffIn.close() }
            runCatching { extraIn.close() }
        }
    }

    /** BSDIFF40 offset：小端 8 字节，buf[7] 取低 7 位为最高字节、bit7 为符号。 */
    private fun offsetAt(buf: ByteArray, at: Int): Long {
        var y = (buf[at + 7].toInt() and 0x7f).toLong()
        for (i in 6 downTo 0) {
            y = (y shl 8) or (buf[at + i].toInt() and 0xff).toLong()
        }
        if (buf[at + 7] < 0) y = -y
        return y
    }

    private fun readOffset(`in`: InputStream): Long {
        val b = ByteArray(8)
        readFully(`in`, b, 8)
        return offsetAt(b, 0)
    }

    private fun bzip(seg: ByteArray): InputStream =
        BZip2CompressorInputStream(BufferedInputStream(ByteArrayInputStream(seg)))

    private fun readFully(`in`: InputStream, buf: ByteArray, n: Int) {
        var off = 0
        while (off < n) {
            val r = `in`.read(buf, off, n - off)
            if (r < 0) throw EOFException("补丁数据提前结束（$off/$n）")
            off += r
        }
    }
}
