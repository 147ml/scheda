package com.scheda.app.file

import android.net.Uri
import androidx.core.content.FileProvider

/**
 * FileProvider 子类：修正 .dxf 的 MIME 类型。
 *
 * 安卓系统的 MIME 表（AOSP mime.types）把 .dxf 映射为 image/vnd.dxf，
 * FileProvider.getType() 据此把分享出去的文件标成「图片」：
 *  1) 系统分享面板显示为图片；
 *  2) 接收方（微信/QQ/文件管理）按 MIME 反推扩展名时，image/vnd.dxf 在系统里
 *     没有登记任何扩展名 → 保存成「没有后缀」的文件（实测，
 *     所有分享渠道都一样）。
 *
 * 对 .dxf 强制返回 application/octet-stream，分享链路按普通文件对待，
 * 接收方以 ClipData / EXTRA_TITLE 里带出的「xxx.dxf」文件名为准。
 */
class SchedaFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? {
        val path = uri.path
        if (path != null && path.endsWith(".dxf", ignoreCase = true)) {
            return "application/octet-stream"
        }
        return super.getType(uri)
    }
}
