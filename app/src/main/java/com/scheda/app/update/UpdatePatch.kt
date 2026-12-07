package com.scheda.app.update

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * 增量更新补丁容器（.schedaupd）的解析与合成。
 *
 * 容器 = zip，内含：
 *  - meta.json    —— 目标包名、可补丁的源版本与其 APK SHA-256、目标版本与其 APK SHA-256
 *  - body.bsdiff  —— 标准 BSDIFF40 补丁体（发布端 jbsdiff 生成，客户端流式合成）
 *
 * 纯 JVM 逻辑，不依赖 Android API，可跑单元测试；
 * 补丁容器由发布端离线脚本生成，不随本仓库分发。
 */
data class PatchMeta(
    @SerializedName("package") val pkg: String,
    @SerializedName("fromVersions") val fromVersions: List<String>,
    @SerializedName("fromSha256") val fromSha256: List<String>,
    @SerializedName("toVersion") val toVersion: String,
    @SerializedName("toSha256") val toSha256: String,
    /**
     * 综合补丁的多基底清单（一个补丁适配多个旧版本）。
     * 缺省 = 单基底补丁，只认 fromSha256 + body.bsdiff。
     * 必须可空：Gson 用 Unsafe 建实例，不执行 Kotlin 默认值，旧格式 meta.json 这里会是 null。
     */
    @SerializedName("bodies") val bodies: List<PatchBody>? = null,
)

/** 综合补丁里的一个源版本：[fromSha256] 的 APK 用容器内 [entry] 这份补丁体合成。 */
data class PatchBody(
    @SerializedName("fromVersion") val fromVersion: String,
    @SerializedName("fromSha256") val fromSha256: String,
    @SerializedName("entry") val entry: String,
)

class PatchException(message: String) : Exception(message)

private const val LEGACY_BODY = "body.bsdiff"

/**
 * 已解析的补丁容器：meta + 容器内全部补丁体（entry 名 → 字节）。
 *
 * 选体规则：先按 [PatchMeta.bodies] 用当前 APK 的 SHA-256 精确匹配；
 * 没匹配到（或单基底补丁）再回退 fromSha256 + body.bsdiff。
 */
class PatchContainer(val meta: PatchMeta, private val entries: Map<String, ByteArray>) {

    /** 本补丁可应用的源版本（失败提示用）：综合布局取 bodies，单基底取 fromVersions */
    val sourceVersions: List<String>
        get() = meta.bodies?.takeIf { it.isNotEmpty() }?.map { it.fromVersion } ?: meta.fromVersions

    /** 按当前已装 APK 的 SHA-256 选补丁体；null = 当前版本不在适用范围内 */
    fun bodyFor(currentSha: String): ByteArray? {
        meta.bodies
            ?.firstOrNull { it.fromSha256.equals(currentSha, ignoreCase = true) }
            ?.let { hit -> entries[hit.entry]?.let { return it } }
        if (meta.fromSha256.any { it.equals(currentSha, ignoreCase = true) }) {
            entries[LEGACY_BODY]?.let { return it }
        }
        return null
    }
}

object UpdatePatch {

    /**
     * 解析补丁容器。兼容两种布局：
     *  - 单基底：meta.json + body.bsdiff
     *  - 综合（多基底）：meta.json + body.bsdiff + body-<源版本>.bsdiff，meta.bodies 列出对应关系
     * 格式错误抛 [PatchException]。
     */
    fun readContainer(input: InputStream): PatchContainer {
        var meta: PatchMeta? = null
        val bodies = LinkedHashMap<String, ByteArray>()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when {
                    entry.name == "meta.json" -> {
                        val bos = ByteArrayOutputStream()
                        zip.copyTo(bos)
                        meta = try {
                            Gson().fromJson(String(bos.toByteArray(), Charsets.UTF_8), PatchMeta::class.java)
                        } catch (e: Exception) {
                            throw PatchException("meta.json 解析失败")
                        }
                    }
                    entry.name.endsWith(".bsdiff") -> {
                        val bos = ByteArrayOutputStream()
                        zip.copyTo(bos)
                        bodies[entry.name] = bos.toByteArray()
                    }
                }
            }
        }
        val m = meta ?: throw PatchException("容器缺少 meta.json")
        if (m.pkg.isEmpty() || m.toSha256.isEmpty()) throw PatchException("meta.json 字段不完整")
        if (bodies.isEmpty()) throw PatchException("容器缺少补丁体")
        // 综合布局：meta 声明的每个 entry 必须真的在容器里，否则合成阶段才发现就晚了
        for (b in m.bodies.orEmpty()) {
            if (b.entry.isEmpty() || !bodies.containsKey(b.entry)) {
                throw PatchException("容器缺少补丁体：${b.entry.ifEmpty { b.fromVersion }}")
            }
        }
        return PatchContainer(m, bodies)
    }

    /** 文件 SHA-256（十六进制小写）。 */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 用旧 APK + 补丁体合成新 APK，写入 [outFile]，返回新文件 SHA-256。
     * 流式合成：峰值内存 = 1MB 级缓冲，与 APK 大小无关。
     * 任何异常由调用方统一兜底提示装整包。
     */
    fun apply(oldApk: File, patchBody: ByteArray, outFile: File): String {
        outFile.parentFile?.mkdirs()
        StreamingPatch.patch(oldApk, patchBody, outFile)
        return sha256(outFile)
    }
}
