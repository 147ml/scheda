package com.scheda.app.file

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.stream.JsonReader
import com.scheda.app.model.SchedaDocument
import com.scheda.app.model.SerializableBlockDef
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter

/**
 * 文件系统管理 — MANAGE_EXTERNAL_STORAGE + java.io.File 单一后端。
 *
 * SAF 仅用于首次选目录（OpenDocumentTree），之后一切读写走 File API。
 * HyperOS 砍了 takePersistUriPermission，SAF 持久化不可用，所以不依赖它。
 */
class StorageManager(context: Context) {
    val context: Context = context.applicationContext
    /** 打开用二进制快照缓存（App 私有 filesDir/opencache，不进用户图纸目录）。 */
    val openCache: OpenCacheStore = OpenCacheStore(File(this.context.filesDir, "opencache"))

    companion object {
        private const val PREFS_NAME = "scheda_storage"
        private const val KEY_ROOT_PATH = "root_path"
        private const val TAG = "StorageManager"

        /** 保存中间态后缀：写入用临时文件，成功后才原子替换目标文件 */
        const val PART_SUFFIX = ".part"
    }

    // 2026-10-14：改紧凑 JSON——原 setPrettyPrinting 使文件体积约 ×2.3、序列化/写盘耗时大幅增加；
    // 读取端 Gson 兼容任意格式，不影响既有文件。
    private val gson: Gson = GsonBuilder().create()
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // 块库缓存（2026-12-09）：块文件只在保存/删除块时变化，
    // 每次打开图纸都重读并解析全部 .block 是纯浪费。
    // 签名 = 块目录路径 + 每个 .block 的 name/size/lastModified；签名不变直接返回缓存副本。
    @Volatile private var cachedBlocks: List<SerializableBlockDef>? = null
    @Volatile private var cachedSignature: String? = null

    // ═══════════════════════════════════════════════════════
    //  状态
    // ═══════════════════════════════════════════════════════

    /** 用户选的根目录真实路径（/storage/emulated/0/Scheda） */
    val rootPath: String?
        get() = prefs.getString(KEY_ROOT_PATH, null)

    /** 全部文件访问权限 */
    val hasFullAccess: Boolean
        get() = Environment.isExternalStorageManager()

    /** App 是否可以正常读写文件 */
    val isAccessible: Boolean
        get() = hasFullAccess && rootPath != null && File(rootPath!!).exists()

    /** 是否已完成首次设置 */
    val isInitialized: Boolean
        get() = rootPath != null

    // ═══════════════════════════════════════════════════════
    //  首次设置：SAF 选目录 → 存路径
    // ═══════════════════════════════════════════════════════

    /**
     * 将 SAF tree URI 转成真实路径并持久化。
     * content://.../tree/primary%3AScheda → /storage/emulated/0/Scheda
     */
    fun setRootFromTreeUri(uri: Uri) {
        val path = treeUriToPath(uri)
        if (path != null) {
            prefs.edit().putString(KEY_ROOT_PATH, path).apply()
            File(path).mkdirs()
            android.util.Log.i(TAG, "根目录已设置: $path")
        } else {
            android.util.Log.e(TAG, "无法从 URI 解析路径: $uri")
        }
    }

    private fun treeUriToPath(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val parts = docId.split(":", limit = 2)
        if (parts.size < 2) return null
        return if (parts[0] == "primary") {
            "${Environment.getExternalStorageDirectory().absolutePath}/${parts[1]}"
        } else {
            "/storage/${parts[0]}/${parts[1]}"  // SD 卡
        }
    }

    /** 引导用户去系统设置开启全部文件访问权限 */
    fun openFullAccessSettings() {
        if (!hasFullAccess) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
                    context.startActivity(intent)
                } catch (_: Exception) { /* no settings available */ }
            }
        }
    }

    // ═══════════════════════════════════════════════════════
    //  文件操作（java.io.File）
    // ═══════════════════════════════════════════════════════

    fun getRoot(): File? = rootPath?.let { File(it) }

    /** 列出指定目录的直接子内容（文件 + 文件夹，不递归）。目录优先排序。隐藏 blocks/ 目录与保存中间态文件。 */
    fun listContents(dir: File): List<File> {
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter { !(it.isDirectory && it.name == "blocks") }
            .filter { it.isDirectory || !it.name.endsWith(PART_SUFFIX) }
            .sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name })
    }

    /** 列出根目录及子目录下所有 .scheda 文件 */
    fun listSchedaFiles(): List<File> {
        val r = getRoot() ?: return emptyList()
        return collectSchedaFiles(r, depth = 2)
    }

    private fun collectSchedaFiles(dir: File, depth: Int): List<File> {
        if (depth < 0) return emptyList()
        val result = mutableListOf<File>()
        val files = dir.listFiles() ?: return result
        for (f in files.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name })) {
            if (f.isDirectory) {
                result.addAll(collectSchedaFiles(f, depth - 1))
            } else if (f.name.endsWith(".scheda")) {
                result.add(f)
            }
        }
        return result
    }

    /** 加载文档 */
    fun loadDocument(name: String): SchedaDocument? {
        val r = getRoot() ?: return null
        val file = findFile(r, name) ?: return null
        return loadDocument(file)
    }

    /** 直接从 File 加载文档（打开路径：跳过撤销历史字段，历史由后台单独补读）。 */
    fun loadDocument(file: File): SchedaDocument? {
        return try {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                DocumentJsonParser.parseDocument(gson, JsonReader(reader))
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "加载文件失败: ${e.message}")
            null
        }
    }

    /** 后台补读撤销历史（只解析 undoHistory / undoHistoryV2，其余字段跳过）。 */
    fun loadUndoHistory(file: File): UndoHistoryLoadResult {
        return try {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                UndoHistoryLoadResult.Loaded(DocumentJsonParser.parseUndoHistory(gson, JsonReader(reader)))
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "补读撤销历史失败: ${e.message}")
            UndoHistoryLoadResult.Failed(e.message)
        }
    }

    /** 启动时清理已删除/改名源文件的孤儿快照缓存。 */
    fun cleanupOpenCache() {
        try {
            openCache.cleanupOrphans()
        } catch (e: Exception) {
            android.util.Log.e(TAG, "清理打开缓存失败: ${e.message}")
        }
    }

    /** 保存文档（根目录下） */
    fun saveDocument(name: String, doc: SchedaDocument): Boolean {
        val r = getRoot() ?: return false
        val fileName = if (name.endsWith(".scheda")) name else "$name.scheda"
        val file = File(r, fileName)
        return saveToFile(file, doc)
    }

    /**
     * 保存到指定文件。
     *
     * 流式写入：直接 JsonWriter → OutputStreamWriter → FileOutputStream，
     * 不再先构造整串 JSON 再转 UTF-8 字节数组——多参考图图纸的文档可达数十 MB，
     * 那两步会在堆上再复制 2~3 份，是"图片一多就崩"的直接原因。
     *
     * 因为改成了流式（边序列化边落盘），必须写临时文件再原子替换：
     * 序列化中途失败（含 OOM）只留下一个临时文件，原图纸完好无损。
     */
    fun saveToFile(file: File, doc: SchedaDocument): Boolean {
        val target = file.absoluteFile
        val tmp = File(target.parentFile, target.name + PART_SUFFIX)
        return try {
            target.parentFile?.mkdirs()
            OutputStreamWriter(FileOutputStream(tmp), Charsets.UTF_8).use { w ->
                gson.toJson(doc, w)
            }
            if (!tmp.renameTo(target)) {
                // 个别文件系统 rename 不覆盖已存在文件 → 退化为复制后删除
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        } catch (t: Throwable) {
            // 含 OutOfMemoryError：写入中途失败绝不能把原图纸截断
            android.util.Log.e(TAG, "保存文件失败: ${t.message}")
            tmp.delete()
            false
        }
    }

    /** 在根目录下删除文件 */
    fun deleteFile(name: String): Boolean {
        val r = getRoot() ?: return false
        val file = findFile(r, name) ?: return false
        val deleted = file.delete()
        if (deleted) openCache.invalidateForPath(file.absoluteFile.absolutePath)
        return deleted
    }

    /** 创建子文件夹 */
    fun createFolder(name: String): Boolean {
        val r = getRoot() ?: return false
        return File(r, name).mkdirs()
    }

    /** 在根目录下创建新的 .scheda 文件，如果已存在返回 null */
    fun createDocument(name: String): File? {
        val root = getRoot() ?: return null
        return createDocumentIn(name, root)
    }

    /** 在指定目录下创建 .scheda 文件（已存在时返回 null 不覆盖） */
    fun createDocumentIn(name: String, parent: File): File? {
        val fileName = if (name.endsWith(".scheda")) name else "$name.scheda"
        val file = File(parent, fileName)
        if (file.exists()) {
            android.util.Log.w(TAG, "文件已存在: $fileName — 跳过创建")
            return null
        }
        return try {
            file.parentFile?.mkdirs()
            file.createNewFile()
            file
        } catch (e: Exception) {
            android.util.Log.e(TAG, "创建文件失败: ${e.message}")
            null
        }
    }

    // ═══════════════════════════════════════════════════════
    //  块文件 (.block)
    // ═══════════════════════════════════════════════════════

    fun getBlocksDir(): File? {
        val root = getRoot() ?: return null
        val dir = File(root, "blocks")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun saveBlockFile(bd: SerializableBlockDef): Boolean {
        val dir = getBlocksDir() ?: return false
        val file = File(dir, "${bd.id}.block")
        return try {
            file.writeText(gson.toJson(bd), Charsets.UTF_8)
            invalidateBlockCache()
            true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "保存块文件失败: ${e.message}")
            false
        }
    }

    fun deleteBlockFile(blockId: String): Boolean {
        val dir = getBlocksDir() ?: return false
        val file = File(dir, "${blockId}.block")
        val deleted = file.exists() && file.delete()
        if (deleted) invalidateBlockCache()
        return deleted
    }

    fun loadAllBlockFiles(): List<SerializableBlockDef> {
        val dir = getBlocksDir() ?: return emptyList()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".block") } ?: return emptyList()
        val signature = blockSignature(dir, files)
        val cached = cachedBlocks
        if (cached != null && signature == cachedSignature) return cached.toList()

        val loaded = files.sortedBy { it.name }.mapNotNull { f ->
            try {
                gson.fromJson(f.readText(Charsets.UTF_8), SerializableBlockDef::class.java)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "加载块文件失败 ${f.name}: ${e.message}")
                null
            }
        }
        // 先发布内容、再发布签名：并发读者看到新签名时，对应内容一定已经就绪。
        cachedBlocks = loaded
        cachedSignature = signature
        // 返回副本，防止调用方增删元素污染缓存
        return loaded.toList()
    }

    /** 块目录签名：目录路径 + 文件名/大小/修改时间，任一块变化都会失配。 */
    private fun blockSignature(dir: File, files: Array<File>): String = buildString {
        append(dir.absolutePath)
        for (f in files.sortedBy { it.name }) {
            append('|').append(f.name).append(':').append(f.length()).append(':').append(f.lastModified())
        }
    }

    private fun invalidateBlockCache() {
        cachedBlocks = null
        cachedSignature = null
    }

    // ═══════════════════════════════════════════════════════
    //  helper
    // ═══════════════════════════════════════════════════════

    private fun findFile(dir: File, name: String): File? {
        val fileName = if (name.endsWith(".scheda")) name else "$name.scheda"
        val direct = File(dir, fileName)
        if (direct.exists()) return direct
        return searchDir(dir, fileName)
    }

    private fun searchDir(dir: File, fileName: String): File? {
        val files = dir.listFiles() ?: return null
        for (f in files) {
            if (f.isDirectory) {
                val found = searchDir(f, fileName)
                if (found != null) return found
            } else if (f.name == fileName) {
                return f
            }
        }
        return null
    }
}
