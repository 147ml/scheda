package com.scheda.app.file

import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.NumberOps
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.SchedaDocument
import com.scheda.app.model.SerializableUndoHistory
import com.scheda.app.model.UndoHistoryMerge
import com.scheda.app.model.UndoSnapshot
import com.scheda.app.viewmodel.DrawingViewModel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 保存快照（2026-12-21 同步浅捕获）。
 *
 * 【不可变前提】浅捕获只复制列表引用与文档标量，后台写盘线程直接读取这些对象。
 * 这一前提依赖以下实体全部不可变：
 * - [DrawingPrimitive]（sealed class 下各 data class，全部 val 字段；points/corners 等只读 List）
 * - [Layer]、[BlockDef]、[ReferenceImage]（data class，val 字段 + 只读 List/Set）
 * - [UndoSnapshot]（data class，快照列表在创建时已 toList()/快照内只读引用）
 * 编辑这些对象时只能通过 copy() 替换列表元素，禁止原地修改其中的集合/字段。
 * 若将来为性能引入原地修改或可变集合，必须同步改回深拷贝（或先破坏本前提的代码不得合入）。
 *
 * 主线程在 saveNow/autoSave 时同步构造 SaveCapture（O(N) 引用拷贝），之后修改活状态
 * （_primitives/_layers/_blockDefs/_images/undoHistory）不会影响已捕获快照。
 * buildDocument / packUndoHistory / normalizeAll / 打开缓存数据构造全部在后台写盘线程完成。
 */
data class SaveCapture(
    /** 捕获时的不可变图元引用列表（见上：依赖 DrawingPrimitive 不可变） */
    val primitives: List<DrawingPrimitive>,
    val layers: List<Layer>,
    val blockDefs: List<BlockDef>,
    val images: List<ReferenceImage>,
    /** 捕获时的会话撤销快照（最多 MAX_UNDO_HISTORY 条引用） */
    val undoHistory: List<UndoSnapshot>,
    // 文档标量（必须与 buildDocument / 打开缓存读取的字段一一对应，后台不再读活字段）
    val name: String,
    val activeLayerId: Int,
    val canvasOffsetX: Float,
    val canvasOffsetY: Float,
    val canvasScale: Float,
    val numberHorizontal: Boolean,
    val numberCircled: Boolean,
    val textHorizontal: Boolean,
    val rangeHorizontal: Boolean,
    val rangeReversed: Boolean,
    val rangeNumbersFaceLeft: Boolean,
    val defaultArrowSpan: Float,
    val strokeWidth: Float,
    val globalLineScale: Float,
    val numberStart: Int,
    val rangeStart: Int,
    val rangeEnd: Int,
    val rangeLastEnd: Int,
    /** 捕获时若有尚未完成的撤销历史补读，这里持有其独立结果；写盘前等待并合并一次 */
    val pendingHistory: HistoryBackfillHandle? = null,
    /** 捕获时补读已失败且无在途重试：禁止用空历史覆盖旧文件 */
    val historyUnavailable: Boolean = false
) {
    companion object {
        /**
         * 同步浅捕获：只做列表引用复制（toList）和标量读取，必须在主线程执行且不做任何序列化/归一化。
         */
        fun fromLive(
            primitives: List<DrawingPrimitive>,
            layers: List<Layer>,
            blockDefs: List<BlockDef>,
            images: List<ReferenceImage>,
            undoHistory: List<UndoSnapshot>,
            name: String,
            activeLayerId: Int,
            canvasOffsetX: Float,
            canvasOffsetY: Float,
            canvasScale: Float,
            numberHorizontal: Boolean = true,
            numberCircled: Boolean = false,
            textHorizontal: Boolean = true,
            rangeHorizontal: Boolean = true,
            rangeReversed: Boolean = false,
            rangeNumbersFaceLeft: Boolean = false,
            defaultArrowSpan: Float = 1f,
            strokeWidth: Float = 5f,
            globalLineScale: Float = 1f,
            numberStart: Int = 1,
            rangeStart: Int = 1,
            rangeEnd: Int = 2,
            rangeLastEnd: Int = 1,
            pendingHistory: HistoryBackfillHandle? = null,
            historyUnavailable: Boolean = false
        ): SaveCapture = SaveCapture(
            primitives = primitives.toList(),
            layers = layers.toList(),
            blockDefs = blockDefs.toList(),
            images = images.toList(),
            undoHistory = undoHistory.toList(),
            name = name,
            activeLayerId = activeLayerId,
            canvasOffsetX = canvasOffsetX,
            canvasOffsetY = canvasOffsetY,
            canvasScale = canvasScale,
            numberHorizontal = numberHorizontal,
            numberCircled = numberCircled,
            textHorizontal = textHorizontal,
            rangeHorizontal = rangeHorizontal,
            rangeReversed = rangeReversed,
            rangeNumbersFaceLeft = rangeNumbersFaceLeft,
            defaultArrowSpan = defaultArrowSpan,
            strokeWidth = strokeWidth,
            globalLineScale = globalLineScale,
            numberStart = numberStart,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            rangeLastEnd = rangeLastEnd,
            pendingHistory = pendingHistory,
            historyUnavailable = historyUnavailable
        )
    }
}

// ─── 撤销历史补读独立结果 ─────────────────────────────────

sealed class HistoryBackfillOutcome {
    /** 补读/解析成功；snapshots 可能为空（文件本身没有历史，视为成功） */
    data class Loaded(val snapshots: List<UndoSnapshot>) : HistoryBackfillOutcome()
    /** 补读/解析失败；禁止用空历史覆盖源文件里的旧历史 */
    object Failed : HistoryBackfillOutcome()
}

/**
 * 一次撤销历史补读的独立结果句柄。
 *
 * 完成信号在补读线程解析结束后直接触发，不依赖主线程 post；cancelHistoryBackfill 只取消
 * “把结果合并进当前 UI 文档”的资格，绝不会提前完成这个句柄或放行写盘等待。
 * 写盘任务只读取此 Future，等待结果并按文件历史 + 捕获时会话历史合并一次。
 */
class HistoryBackfillHandle {
    private val future = CompletableFuture<HistoryBackfillOutcome>()
    val result: Future<HistoryBackfillOutcome> get() = future
    val isDone: Boolean get() = future.isDone
    fun complete(outcome: HistoryBackfillOutcome) {
        future.complete(outcome)
    }
}

/**
 * 当前文档的撤销历史补读状态（generation、当前独立句柄、失败标记、等待补读后再自动保存的标记）。
 * 只在主线程读写，内部 synchronized 保证后台/测试线程观察安全。
 */
class HistoryBackfillTracker {
    class Session(val generation: Long, val handle: HistoryBackfillHandle)

    private val lock = Any()
    private var generation = 0L
    private var handle: HistoryBackfillHandle? = null
    private var failed = false
    private var pendingAutoSave = false

    /** 开始一次新的补读；旧句柄保留给旧写盘任务继续等待，不在这里完成。 */
    fun begin(): Session = synchronized(lock) {
        generation += 1
        val session = Session(generation, HistoryBackfillHandle())
        handle = session.handle
        failed = false
        session
    }

    fun currentHandle(): HistoryBackfillHandle? = synchronized(lock) { handle }
    fun isPending(): Boolean = currentHandle() != null
    fun isFailed(): Boolean = synchronized(lock) { failed }

    /**
     * 补读结果已回到主线程：仅当 generation 仍为当前代时生效。
     * 清掉 pending 句柄并记录是否失败；返回 true 表示可以合并进当前活文档。
     */
    fun finishOnMain(generation: Long, loadedOk: Boolean): Boolean = synchronized(lock) {
        if (generation != this.generation) return false
        handle = null
        failed = !loadedOk
        true
    }

    fun markPendingAutoSave() {
        synchronized(lock) { pendingAutoSave = true }
    }

    fun clearPendingAutoSave() {
        synchronized(lock) { pendingAutoSave = false }
    }

    /** 取走等待补读结束后再自动保存的标记；仅当前代有效。 */
    fun consumePendingAutoSave(generation: Long): Boolean = synchronized(lock) {
        if (generation != this.generation) return false
        val value = pendingAutoSave
        pendingAutoSave = false
        value
    }

    /**
     * 切换文档/取消补读合并资格：generation 递增，当前句柄从状态上摘除，但**不完成**旧句柄——
     * 旧文件的写盘任务仍会等它的独立结果并合并，补读任务也照常解析完成。
     */
    fun cancel() {
        synchronized(lock) {
            generation += 1
            handle = null
            failed = false
            pendingAutoSave = false
        }
    }
}

sealed class HistoryForSave {
    /** 可以写盘；snapshots 为最终要持久化的历史（空列表表示不写 undoHistoryV2） */
    data class Ready(val snapshots: List<UndoSnapshot>) : HistoryForSave()
    /** 补读失败/等待超时：调用方禁止用空历史覆盖源文件里的旧历史，旧文件保持不变 */
    data class Unavailable(val reason: String) : HistoryForSave()
}

object SaveHistoryResolver {
    /**
     * 写盘前解析最终撤销历史：
     * - 捕获时补读已完成：直接使用捕获的会话历史（截断到上限）；
     * - 捕获时补读 pending：等待独立结果 Future，成功后与捕获的历史合并一次（文件旧历史在前、会话新操作在后）；
     * - 补读失败或等待超时：返回 Unavailable（禁止覆盖旧文件历史）。
     */
    fun resolve(
        capture: SaveCapture,
        maxSnapshots: Int = DrawingViewModel.MAX_UNDO_HISTORY,
        timeoutMs: Long = 120_000
    ): HistoryForSave {
        val handle = capture.pendingHistory
        if (handle == null) {
            if (capture.historyUnavailable) {
                return HistoryForSave.Unavailable("history backfill failed before capture")
            }
            return HistoryForSave.Ready(capture.undoHistory.takeLast(maxSnapshots.coerceAtLeast(0)))
        }
        val outcome = try {
            handle.result.get(timeoutMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            return HistoryForSave.Unavailable("history backfill timeout")
        } catch (e: Throwable) {
            return HistoryForSave.Unavailable("history backfill error: ${e.message}")
        }
        return when (outcome) {
            is HistoryBackfillOutcome.Failed -> HistoryForSave.Unavailable("history backfill failed")
            is HistoryBackfillOutcome.Loaded -> {
                val merged = UndoHistoryMerge.merge(outcome.snapshots, capture.undoHistory, maxSnapshots)
                HistoryForSave.Ready(merged)
            }
        }
    }
}

/**
 * 后台写盘用的文档/缓存构造器（全部在主线程之外调用）。
 * 这些函数只读取 [SaveCapture] 中已捕获的不可变列表与标量，绝不读取 ViewModel 活状态。
 */
object SaveDocumentBuilder {

    fun buildDocument(
        serializer: SchedaSerializer,
        capture: SaveCapture,
        undoSnapshots: List<UndoSnapshot>,
        packCache: UndoHistoryPackCache? = null
    ): SchedaDocument {
        val packedHistory = when {
            undoSnapshots.isEmpty() -> {
                // 空历史也要让写盘线程上的缓存失效，避免切换文档/清空后残留旧池
                packCache?.reset()
                null
            }
            packCache != null -> packCache.pack(serializer, capture, undoSnapshots)
            else -> packUndoHistory(serializer, capture, undoSnapshots)
        }
        return serializer.toDocument(
            primitives = capture.primitives,
            layers = capture.layers,
            blockDefs = capture.blockDefs,
            activeLayerId = capture.activeLayerId,
            name = capture.name,
            canvasOffsetX = capture.canvasOffsetX,
            canvasOffsetY = capture.canvasOffsetY,
            canvasScale = capture.canvasScale,
            numberHorizontal = capture.numberHorizontal,
            numberCircled = capture.numberCircled,
            textHorizontal = capture.textHorizontal,
            rangeHorizontal = capture.rangeHorizontal,
            rangeReversed = capture.rangeReversed,
            rangeNumbersFaceLeft = capture.rangeNumbersFaceLeft,
            defaultArrowSpan = capture.defaultArrowSpan,
            strokeWidth = capture.strokeWidth,
            globalLineScale = capture.globalLineScale,
            numberStart = capture.numberStart,
            rangeStart = capture.rangeStart,
            rangeEnd = capture.rangeEnd,
            rangeLastEnd = capture.rangeLastEnd,
            undoHistoryV2 = packedHistory,
            images = capture.images
        )
    }

    /**
     * 撤销历史增量池打包（无跨保存缓存的全量重打包基线）。每次调用都从头遍历并重建身份表/池，
     * 供测试作为增量打包的逐字段对照，也用于缓存失效时的回退路径。
     * [undoList] 为已合并/截断的最终历史，[capture] 提供当前图元/图层/块/图片引用。
     * 实际保存时若传入 [UndoHistoryPackCache]，由它在 saveExecutor 单线程内跨保存复用。
     */
    fun packUndoHistory(
        serializer: SchedaSerializer,
        capture: SaveCapture,
        undoList: List<UndoSnapshot>
    ): SerializableUndoHistory = UndoHistoryPackCache().pack(serializer, capture, undoList)

    /**
     * 从捕获构造打开缓存数据（原 buildOpenCacheDataFromLive）：
     * NumberOps.normalizeAll 等 O(N) 工作全部在后台线程完成，不再在主线程快照里做。
     */
    fun buildCacheData(capture: SaveCapture): DocumentData {
        return DocumentData(
            primitives = NumberOps.normalizeAll(capture.primitives),
            layers = capture.layers,
            blockDefs = capture.blockDefs,
            activeLayerId = capture.activeLayerId,
            canvasOffsetX = capture.canvasOffsetX,
            canvasOffsetY = capture.canvasOffsetY,
            canvasScale = capture.canvasScale,
            numberHorizontal = capture.numberHorizontal,
            numberCircled = capture.numberCircled,
            textHorizontal = capture.textHorizontal,
            rangeHorizontal = capture.rangeHorizontal,
            rangeReversed = capture.rangeReversed,
            rangeNumbersFaceLeft = capture.rangeNumbersFaceLeft,
            defaultArrowSpan = capture.defaultArrowSpan,
            strokeWidth = capture.strokeWidth,
            globalLineScale = capture.globalLineScale,
            numberStart = capture.numberStart,
            rangeStart = capture.rangeStart,
            rangeEnd = capture.rangeEnd,
            rangeLastEnd = capture.rangeLastEnd,
            undoHistory = null,
            undoHistoryV2 = null,
            images = capture.images
        )
    }

    /** 从已构建文档重建打开缓存数据（缓存本体准备失败时的后台兜底路径）。 */
    fun buildOpenCacheData(serializer: SchedaSerializer, doc: SchedaDocument): DocumentData {
        val bare = doc.copy(undoHistory = null, undoHistoryV2 = null)
        val data = serializer.fromDocument(bare)
        return data.copy(
            primitives = NumberOps.normalizeAll(data.primitives),
            undoHistory = null,
            undoHistoryV2 = null
        )
    }
}

/**
 * 同图热恢复判定（纯逻辑，便于 JVM 单测固化）：
 * 目标文件必须就是 ViewModel 当前活文档路径、文件仍存在，且：
 * - 当前磁盘身份 == 最后已知/最后成功写入身份（未被外部修改），或
 * - 该路径有本应用在途保存（此次保存可能刚替换文件、身份尚未回报）时允许热恢复。
 * 文件被外部修改（身份变化且无在途保存）、移动、删除 → 返回 false，回退正常加载流程。
 * 已知局限：FileIdentity 只有 path+size+mtime，同大小同毫秒的外部修改识别不出。
 */
object HotResumePolicy {
    fun canHotResume(
        targetPath: String,
        documentPath: String?,
        expectedIdentity: FileIdentity?,
        actualIdentity: FileIdentity?,
        saveInFlight: Boolean
    ): Boolean {
        if (documentPath == null || targetPath != documentPath) return false
        if (actualIdentity == null || actualIdentity.path != targetPath) return false
        if (expectedIdentity != null && expectedIdentity.path == targetPath && actualIdentity == expectedIdentity) {
            return true
        }
        return saveInFlight
    }
}

/**
 * 按路径合并的待写队列（源文件写盘 / 磁盘打开缓存写盘共用）：
 * 同一路径只保留最新待写任务；被取走（正在执行）的任务不在队列里，后续入队不会取消它。
 * 线程安全；[offer] 返回被替换的旧排队任务，供调用方标记为 SUPERSEDED/丢弃。
 */
class PathWriteQueue<J : Any> {
    private val lock = Any()
    private val jobs = LinkedHashMap<String, J>()

    fun offer(path: String, job: J): J? = synchronized(lock) { jobs.put(path, job) }

    fun poll(): J? = synchronized(lock) {
        val iterator = jobs.entries.iterator()
        if (!iterator.hasNext()) return null
        val entry = iterator.next()
        iterator.remove()
        entry.value
    }

    fun isEmpty(): Boolean = synchronized(lock) { jobs.isEmpty() }
    fun contains(path: String): Boolean = synchronized(lock) { jobs.containsKey(path) }
}
