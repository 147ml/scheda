package com.scheda.app.viewmodel

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scheda.app.file.PendingWrites
import com.scheda.app.file.RecycleBinManager
import com.scheda.app.file.ShareSelection
import com.scheda.app.file.ShareUtil
import com.scheda.app.file.SchedaSerializer
import com.scheda.app.file.StorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 首页 ViewModel — 文件夹导航 + 文件浏览与分享 + 回收站。统一走 java.io.File。
 */
class HomeViewModel(
    private val storageManager: StorageManager,
    private val shareUtil: ShareUtil,
    private val serializer: SchedaSerializer,
    private val recycleBin: RecycleBinManager
) : ViewModel() {

    // ═══════════════════════════════════════════════════════
    //  数据模型
    // ═══════════════════════════════════════════════════════

    /** 面包屑节点 */
    data class Crumb(val name: String, val dir: File)
    /** 首页文件条目 */
    data class Item(val file: File, val name: String, val isDir: Boolean, val size: Long = 0L, val mod: Long = 0L)

    // ═══════════════════════════════════════════════════════
    //  状态
    // ═══════════════════════════════════════════════════════

    private val _items = mutableStateListOf<Item>()
    val items: List<Item> get() = _items

    private val _crumbs = mutableStateListOf<Crumb>()
    val crumbs: List<Crumb> get() = _crumbs

    private val _curDir = mutableStateOf<File?>(null)
    val curDir: File? get() = _curDir.value

    private val _loading = mutableStateOf(false)
    val loading: Boolean get() = _loading.value

    private val _err = mutableStateOf<String?>(null)
    val err: String? get() = _err.value
    /** 文件操作串行/重复点击防护（delete/move 走挂起等待，避免双击并发执行） */
    private val _fileOpBusy = mutableStateOf(false)
    val fileBusy: Boolean get() = _fileOpBusy.value

    private val _title = mutableStateOf("")
    val title: String get() = _title.value

    /** 完整路径显示（crumbs拼接） */
    val displayPath: String get() = _crumbs.joinToString(" › ") { it.name }

    private val _share = mutableStateOf(false)
    val share: Boolean get() = _share.value

    val hasSel: Boolean get() = _sel.isNotEmpty()
    private val _sel = mutableStateListOf<File>()
    val sel: List<File> get() = _sel

    // ═══════════════════════════════════════════════════════
    //  回收站状态
    // ═══════════════════════════════════════════════════════

    private val _showRecycle = mutableStateOf(false)
    val showRecycle: Boolean get() = _showRecycle.value

    private val _recycleItems = mutableStateListOf<RecycleBinManager.RecycleItem>()
    val recycleItems: List<RecycleBinManager.RecycleItem> get() = _recycleItems

    val recycleCount: Int get() = _recycleItems.size

    // ═══════════════════════════════════════════════════════
    //  导航
    // ═══════════════════════════════════════════════════════

    fun init() {
        val root = storageManager.getRoot() ?: return
        _crumbs.clear()
        _crumbs.add(Crumb(root.name ?: "根目录", root))
        _title.value = root.name ?: "根目录"
        load(root)
    }

    fun refresh() { load(_curDir.value ?: return) }

    private fun load(dir: File) {
        _curDir.value = dir
        _loading.value = true
        _items.clear()
        try {
            for (f in storageManager.listContents(dir)) {
                // 隐藏回收站目录
                if (f.isDirectory && f.name == ".scheda_recycle") continue
                _items.add(Item(f,
                    name = f.name.removeSuffix(".scheda").ifBlank { f.name },
                    isDir = f.isDirectory,
                    size = if (!f.isDirectory) f.length() else 0L,
                    mod = f.lastModified()))
            }
            _loading.value = false
        } catch (e: Exception) { _err.value = "加载失败"; _loading.value = false }
    }

    fun enter(dir: File) {
        val name = dir.name ?: "?"
        _crumbs.add(Crumb(name, dir))
        _title.value = name
        clearSel()
        _share.value = false
        load(dir)
    }

    fun up() {
        if (_crumbs.size <= 1) return
        _crumbs.removeLast()
        val p = _crumbs.last().dir
        _title.value = _crumbs.last().name
        clearSel()
        _share.value = false
        load(p)
    }

    fun goto(idx: Int) {
        if (idx < 0 || idx >= _crumbs.size) return
        while (_crumbs.size > idx + 1) _crumbs.removeLast()
        load(_crumbs.last().dir)
    }

    // ═══════════════════════════════════════════════════════
    //  文件操作
    // ═══════════════════════════════════════════════════════

    fun newFolder(name: String): Boolean {
        if (name.isBlank()) return false
        val dir = _curDir.value ?: return false
        val ok = File(dir, name.trim()).mkdirs()
        if (ok) refresh()
        return ok
    }

    /**
     * 删除/移动文件前挂起等待后台写盘结束（2026-12-21）。
     * 不再主线程阻塞（旧实现最多冻 2 秒且超时后照常操作，导致旧保存任务在原路径"幽灵复活"）；
     * 只有确认写盘全部结束才执行文件操作，超时则拒绝并提示稍后重试。
     */
    private suspend fun waitWritesBeforeFileOp(): Boolean {
        val result = PendingWrites.awaitAllWrites(timeoutMs = 30_000)
        if (result == PendingWrites.AllWritesResult.TIMEOUT) {
            _err.value = "后台保存尚未完成，请稍后重试"
            return false
        }
        return true
    }

    private fun beginFileOp(): Boolean {
        if (_fileOpBusy.value) return false
        _fileOpBusy.value = true
        return true
    }

    private fun endFileOp() { _fileOpBusy.value = false }

    /**
     * 删除 → 移入回收站。
     * 2026-12-21：在 viewModelScope 挂起执行（不阻塞主线程，也不随 HomeScreen 离开组合被取消）；
     * 只有确认后台写盘全部结束才执行文件移动，超时拒绝，避免旧保存任务在原路径“幽灵复活”。
     */
    fun delete(item: Item) {
        if (!beginFileOp()) return
        viewModelScope.launch {
            try {
                if (!waitWritesBeforeFileOp()) return@launch
                val ok = withContext(Dispatchers.IO) { recycleBin.moveToRecycle(item.file) }
                if (ok) { _sel.remove(item.file); refresh() }
            } finally {
                endFileOp()
            }
        }
    }

    // ═══════════════════════════════════════════════════════
    //  分享
    // ═══════════════════════════════════════════════════════

    fun enterShare() { _share.value = true; _sel.clear() }
    fun exitShare() { _share.value = false; _sel.clear() }
    fun toggle(item: Item) { if (_sel.contains(item.file)) _sel.remove(item.file) else _sel.add(item.file) }
    fun isSel(item: Item) = _sel.contains(item.file)
    fun clearSel() { _sel.clear() }

    /** 选中批量删除 → 移入回收站（viewModelScope 内挂起执行，不随 HomeScreen 销毁取消） */
    fun deleteSel() {
        if (!beginFileOp()) return
        viewModelScope.launch {
            try {
                if (!waitWritesBeforeFileOp()) return@launch
                val targets = _sel.toList()
                withContext(Dispatchers.IO) { for (f in targets) { recycleBin.moveToRecycle(f) } }
                _sel.clear()
                refresh()
            } finally {
                endFileOp()
            }
        }
    }

    fun doShare() {
        val selected = _sel.toList()
        if (selected.isEmpty()) return
        // 文件夹先递归展开为图纸；空文件夹给明确提示，不再把目录交给 readText
        val files = ShareSelection.expand(selected)
        if (files.isEmpty()) {
            _err.value = "所选文件夹中没有可分享的图纸"
            return
        }
        try {
            if (files.size == 1) {
                shareUtil.shareFile(files.first())
            } else {
                val base = ShareSelection.commonBase(selected)
                val entryNames = files.associateWith { ShareSelection.entryName(base, it) }
                shareUtil.shareMultipleFiles(files, entryNames)
            }
            exitShare()
        } catch (e: Exception) {
            _err.value = "分享失败: ${e.message}"
        }
    }

    /** 将选中的文件/文件夹移动到目标目录（viewModelScope 内挂起执行，结束后回调结果） */
    fun moveItems(targetDir: File, onFinished: (Boolean) -> Unit = {}) {
        val fl = _sel.toList()
        if (fl.isEmpty()) { onFinished(false); return }
        if (!beginFileOp()) { onFinished(false); return }
        viewModelScope.launch {
            var moved = false
            try {
                if (!waitWritesBeforeFileOp()) return@launch
                val (ok, error) = withContext(Dispatchers.IO) {
                    try {
                        for (f in fl) {
                            val dest = File(targetDir, f.name)
                            // 移动前清掉旧路径对应的打开缓存（目标路径的缓存按路径 hash，不会命中旧项）
                            storageManager.openCache.invalidateFor(f)
                            if (!f.renameTo(dest)) {
                                return@withContext false to "移动 ${f.name} 失败"
                            }
                        }
                        true to null
                    } catch (e: Exception) {
                        false to "移动失败: ${e.message}"
                    }
                }
                if (!ok) {
                    error?.let { _err.value = it }
                    refresh()
                    return@launch
                }
                _sel.clear()
                _share.value = false
                refresh()
                moved = true
            } finally {
                endFileOp()
                onFinished(moved)
            }
        }
    }

    fun clearErr() { _err.value = null }

    /** 根目录 */
    fun getRoot(): File? = storageManager.getRoot()

    // ═══════════════════════════════════════════════════════
    //  回收站操作
    // ═══════════════════════════════════════════════════════

    /** 打开回收站 */
    fun openRecycleBin() {
        _recycleItems.clear()
        _recycleItems.addAll(recycleBin.getItems())
        _showRecycle.value = true
    }

    /** 关闭回收站 */
    fun closeRecycleBin() {
        _showRecycle.value = false
        _recycleItems.clear()
        refresh()
    }

    /** 从回收站还原 */
    fun restoreFromRecycle(item: RecycleBinManager.RecycleItem): Boolean {
        return recycleBin.restore(item).also {
            if (it) {
                _recycleItems.remove(item)
                // 如果回到回收站视图后刷新
                if (_recycleItems.isEmpty()) _showRecycle.value = false
            }
        }
    }

    /** 从回收站永久删除 */
    fun deleteFromRecycle(item: RecycleBinManager.RecycleItem): Boolean {
        return recycleBin.deletePermanently(item).also {
            if (it) _recycleItems.remove(item)
        }
    }

    /** 清空回收站 */
    fun emptyRecycleBin() {
        recycleBin.emptyBin()
        _recycleItems.clear()
        _showRecycle.value = false
    }
}
