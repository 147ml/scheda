package com.scheda.app.file

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 分享图片：把画布选区渲染成 PNG 并拉起系统分享面板。
 *
 * 与 [ShareUtil] 的 DXF 分享分开：那条链要转 DXF、可能打 ZIP，
 * 这条只产一张 PNG，不碰图纸文件本身。
 */
class ShareImageUtil(private val context: Context) {

    private val cacheDir = File(context.cacheDir, "shares").also { it.mkdirs() }

    /**
     * 把位图写到缓存目录并拉起分享面板。
     * PNG 压缩走 IO 线程，系统分享面板回到主线程启动，避免确认分享后界面卡死。
     *
     * @return 是否成功写入并拉起分享面板
     */
    suspend fun shareBitmap(bitmap: Bitmap, docName: String): Boolean {
        val file = withContext(Dispatchers.IO) { writeBitmap(bitmap, docName) } ?: return false
        return withContext(Dispatchers.Main) { sendPng(file) }
    }

    private fun writeBitmap(bitmap: Bitmap, docName: String): File? {
        val safeName = docName.ifBlank { "未命名" }
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .take(60)
        val file = File(cacheDir, "${safeName}_${System.currentTimeMillis()}.png")
        try {
            FileOutputStream(file).use { fos ->
                // PNG 无损：图纸线条多，JPEG 会把细线糊掉
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)) return null
            }
            return file
        } catch (e: Throwable) {
            android.util.Log.e("ShareImageUtil", "write png failed", e)
            return null
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun sendPng(file: File): Boolean {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, file.name)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            // 部分接收方（微信/QQ）靠 ClipData 拿流，只给 EXTRA_STREAM 会收到空文件
            clipData = android.content.ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(Intent.createChooser(send, "分享图片").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        } catch (e: Throwable) {
            android.util.Log.e("ShareImageUtil", "chooser failed", e)
            android.widget.Toast.makeText(context, "无法拉起分享面板", android.widget.Toast.LENGTH_SHORT).show()
            false
        }
    }
}
