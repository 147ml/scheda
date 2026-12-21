package com.scheda.app.file

import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.Layer
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.SerializableBlockDef
import com.scheda.app.model.SerializableLayer
import com.scheda.app.model.SerializablePrimitive
import com.scheda.app.model.SerializableUndoHistory
import com.scheda.app.model.SerializableUndoSnapshotRef
import com.scheda.app.model.UndoSnapshot
import java.util.IdentityHashMap

/**
 * 撤销历史增量打包缓存（2026-12-21）。
 *
 * 【线程约束】只在单个写盘线程（saveExecutor）内访问；不提供同步，也不允许主线程读写。
 * 首次访问时记录当前线程作为 owner，之后换线程访问直接抛 IllegalStateException。
 *
 * 【正确性契约】每次 [pack] 的输出必须与无缓存的全量重打包（[SaveDocumentBuilder.packUndoHistory]）
 * 逐字段一致（包括池顺序、快照 refs 索引、imageData）。缓存只做可验证的增量：
 * - append（push/redo）：旧快照列表是 newList 的前缀且逐项同一对象引用 → 旧 refs 原样复用，
 *   旧对象走缓存身份表，只对新增快照/新图元做转换和追加；
 * - trim（pop/undo）：newList 是旧快照列表的前缀 → 复用前段 refs，池尾只裁掉不再被引用的对象
 *   并同步从身份表移除，不留下无人引用的废对象；
 * - rebase（超过上限截断/merge 保留旧快照后缀等）：新旧列表共享至少一个快照对象引用时，
 *   按新列表顺序重建池：旧快照直接按旧池索引扫描，旧对象只搬运池条目、不重新转换，
 *   仅对全新快照里的新对象调用 serializer；若某旧快照的池索引映射保持不变则仍复用旧 ref 实例；
 * - 其余情况（切换文档/重新打开导致快照对象全换、索引/结构对不上、增量路径出现任何异常）
 *   自动丢弃缓存回退全量重打包。
 *
 * 返回的 [SerializableUndoHistory] 中列表/映射在写盘后不会被本缓存原地修改：池列表只在变化时
 * 复制生成新列表，身份表是缓存私有状态。这样即使调用方保留旧结果，下一次保存也不会改坏它。
 */
class UndoHistoryPackCache {

    private data class Packed(
        val snapshots: List<UndoSnapshot>,
        val refs: List<SerializableUndoSnapshotRef>,
        val primPool: List<SerializablePrimitive>,
        val layerPool: List<SerializableLayer>,
        val blockDefPool: List<SerializableBlockDef>,
        val imagePool: List<ReferenceImage>,
        // 与池下标一一对应的原对象（引用），用于裁剪/重建身份表与 imageData
        val primOriginals: List<DrawingPrimitive>,
        val layerOriginals: List<Layer>,
        val blockDefOriginals: List<BlockDef>,
        val imageOriginals: List<ReferenceImage>,
        val primIds: IdentityHashMap<DrawingPrimitive, Int>,
        val layerIds: IdentityHashMap<Layer, Int>,
        val blockDefIds: IdentityHashMap<BlockDef, Int>,
        val imageIds: IdentityHashMap<ReferenceImage, Int>
    )

    private var state: Packed? = null
    private val ownerLock = Any()
    @Volatile
    private var ownerThread: Thread? = null

    /**
     * 打包一次撤销历史。空历史会清空缓存并返回空结果（与全量重打包一致）。
     */
    fun pack(
        serializer: SchedaSerializer,
        capture: SaveCapture,
        undoList: List<UndoSnapshot>
    ): SerializableUndoHistory {
        checkThread()
        val snapshots = undoList.toList()
        if (snapshots.isEmpty()) {
            state = null
            return SerializableUndoHistory()
        }
        val prev = state
        if (prev != null) {
            try {
                if (snapshots.size >= prev.snapshots.size &&
                    prefixMatches(prev.snapshots, snapshots, prev.snapshots.size)
                ) {
                    return packAppend(serializer, capture, prev, snapshots)
                }
                if (snapshots.size <= prev.snapshots.size &&
                    prefixMatches(prev.snapshots, snapshots, snapshots.size)
                ) {
                    return packTrim(capture, prev, snapshots)
                }
                val oldRefsBySnapshot = IdentityHashMap<UndoSnapshot, SerializableUndoSnapshotRef>()
                for (i in prev.snapshots.indices) {
                    oldRefsBySnapshot[prev.snapshots[i]] = prev.refs[i]
                }
                if (snapshots.any { oldRefsBySnapshot.containsKey(it) }) {
                    return packRebase(serializer, capture, prev, snapshots, oldRefsBySnapshot)
                }
                // 新旧列表没有任何同一快照对象引用（切换文档/重新打开/补读回填全新对象）：回退全量
            } catch (t: Throwable) {
                // 缓存状态可能只更新了一半：先丢弃，保证下一次不会拿到坏缓存
                state = null
                if (t !is Exception) throw t
            }
        }
        state = null
        return fullPack(serializer, capture, snapshots)
    }

    /** 清空缓存（文档切换/历史清空时由写盘线程调用）。 */
    fun reset() {
        checkThread()
        state = null
    }

    private fun checkThread() {
        val current = Thread.currentThread()
        if (ownerThread === current) return
        synchronized(ownerLock) {
            val owner = ownerThread
            if (owner === current) return
            // 首次访问绑定 owner；若原写盘 worker 已退出（异常替换线程），允许新写盘线程接管。
            if (owner == null || !owner.isAlive) {
                ownerThread = current
                return
            }
            throw IllegalStateException(
                "UndoHistoryPackCache 只能在写盘线程访问（owner=${owner.name}, current=${current.name}）"
            )
        }
    }

    private fun prefixMatches(
        old: List<UndoSnapshot>,
        new: List<UndoSnapshot>,
        count: Int
    ): Boolean {
        for (i in 0 until count) {
            if (old[i] !== new[i]) return false
        }
        return true
    }

    // ─── 全量重打包（无缓存/回退路径） ─────────────────────

    private fun fullPack(
        serializer: SchedaSerializer,
        capture: SaveCapture,
        snapshots: List<UndoSnapshot>
    ): SerializableUndoHistory {
        val primIds = IdentityHashMap<DrawingPrimitive, Int>()
        val layerIds = IdentityHashMap<Layer, Int>()
        val blockDefIds = IdentityHashMap<BlockDef, Int>()
        val imageIds = IdentityHashMap<ReferenceImage, Int>()
        val primPool = ArrayList<SerializablePrimitive>()
        val layerPool = ArrayList<SerializableLayer>()
        val blockDefPool = ArrayList<SerializableBlockDef>()
        val imagePool = ArrayList<ReferenceImage>()
        val primOriginals = ArrayList<DrawingPrimitive>()
        val layerOriginals = ArrayList<Layer>()
        val blockDefOriginals = ArrayList<BlockDef>()
        val imageOriginals = ArrayList<ReferenceImage>()

        fun primRef(p: DrawingPrimitive): Int {
            val existing = primIds[p]
            if (existing != null) return existing
            val idx = primPool.size
            primPool.add(serializer.primitiveToSerializable(p))
            primOriginals.add(p)
            primIds[p] = idx
            return idx
        }
        fun layerRef(l: Layer): Int {
            val existing = layerIds[l]
            if (existing != null) return existing
            val idx = layerPool.size
            layerPool.add(serializer.layerToSerializable(l))
            layerOriginals.add(l)
            layerIds[l] = idx
            return idx
        }
        fun blockDefRef(b: BlockDef): Int {
            val existing = blockDefIds[b]
            if (existing != null) return existing
            val idx = blockDefPool.size
            blockDefPool.add(serializer.blockDefToSerializable(b))
            blockDefOriginals.add(b)
            blockDefIds[b] = idx
            return idx
        }
        fun imageRef(i: ReferenceImage): Int {
            val existing = imageIds[i]
            if (existing != null) return existing
            val idx = imagePool.size
            imagePool.add(stripForUndoPool(i))
            imageOriginals.add(i)
            imageIds[i] = idx
            return idx
        }

        val refs = ArrayList<SerializableUndoSnapshotRef>(snapshots.size)
        for (s in snapshots) {
            val pRefs = ArrayList<Int>(s.primitives.size)
            for (p in s.primitives) pRefs.add(primRef(p))
            val lRefs = ArrayList<Int>(s.layers.size)
            for (l in s.layers) lRefs.add(layerRef(l))
            val bRefs = ArrayList<Int>(s.blockDefs.size)
            for (b in s.blockDefs) bRefs.add(blockDefRef(b))
            val iRefs = ArrayList<Int>(s.images.size)
            for (i in s.images) iRefs.add(imageRef(i))
            refs.add(buildSnapshotRef(s, pRefs, lRefs, bRefs, iRefs))
        }
        val newState = Packed(
            snapshots = snapshots,
            refs = refs,
            primPool = primPool,
            layerPool = layerPool,
            blockDefPool = blockDefPool,
            imagePool = imagePool,
            primOriginals = primOriginals,
            layerOriginals = layerOriginals,
            blockDefOriginals = blockDefOriginals,
            imageOriginals = imageOriginals,
            primIds = primIds,
            layerIds = layerIds,
            blockDefIds = blockDefIds,
            imageIds = imageIds
        )
        val history = toHistory(newState, capture)
        state = newState
        return history
    }

    // ─── 增量：尾部追加（push / redo） ─────────────────────

    private fun packAppend(
        serializer: SchedaSerializer,
        capture: SaveCapture,
        prev: Packed,
        snapshots: List<UndoSnapshot>
    ): SerializableUndoHistory {
        val addedPrimPool = ArrayList<SerializablePrimitive>()
        val addedLayerPool = ArrayList<SerializableLayer>()
        val addedBlockDefPool = ArrayList<SerializableBlockDef>()
        val addedImagePool = ArrayList<ReferenceImage>()
        val addedPrimOriginals = ArrayList<DrawingPrimitive>()
        val addedLayerOriginals = ArrayList<Layer>()
        val addedBlockDefOriginals = ArrayList<BlockDef>()
        val addedImageOriginals = ArrayList<ReferenceImage>()

        val addedRefs = ArrayList<SerializableUndoSnapshotRef>(snapshots.size - prev.refs.size)
        for (i in prev.refs.size until snapshots.size) {
            val s = snapshots[i]
            val pRefs = ArrayList<Int>(s.primitives.size)
            for (p in s.primitives) {
                val existing = prev.primIds[p]
                if (existing != null) {
                    pRefs.add(existing)
                } else {
                    val idx = prev.primPool.size + addedPrimPool.size
                    addedPrimPool.add(serializer.primitiveToSerializable(p))
                    addedPrimOriginals.add(p)
                    prev.primIds[p] = idx
                    pRefs.add(idx)
                }
            }
            val lRefs = ArrayList<Int>(s.layers.size)
            for (l in s.layers) {
                val existing = prev.layerIds[l]
                if (existing != null) {
                    lRefs.add(existing)
                } else {
                    val idx = prev.layerPool.size + addedLayerPool.size
                    addedLayerPool.add(serializer.layerToSerializable(l))
                    addedLayerOriginals.add(l)
                    prev.layerIds[l] = idx
                    lRefs.add(idx)
                }
            }
            val bRefs = ArrayList<Int>(s.blockDefs.size)
            for (b in s.blockDefs) {
                val existing = prev.blockDefIds[b]
                if (existing != null) {
                    bRefs.add(existing)
                } else {
                    val idx = prev.blockDefPool.size + addedBlockDefPool.size
                    addedBlockDefPool.add(serializer.blockDefToSerializable(b))
                    addedBlockDefOriginals.add(b)
                    prev.blockDefIds[b] = idx
                    bRefs.add(idx)
                }
            }
            val iRefs = ArrayList<Int>(s.images.size)
            for (img in s.images) {
                val existing = prev.imageIds[img]
                if (existing != null) {
                    iRefs.add(existing)
                } else {
                    val idx = prev.imagePool.size + addedImagePool.size
                    addedImagePool.add(stripForUndoPool(img))
                    addedImageOriginals.add(img)
                    prev.imageIds[img] = idx
                    iRefs.add(idx)
                }
            }
            addedRefs.add(buildSnapshotRef(s, pRefs, lRefs, bRefs, iRefs))
        }

        val primPool = if (addedPrimPool.isEmpty()) prev.primPool else prev.primPool + addedPrimPool
        val layerPool = if (addedLayerPool.isEmpty()) prev.layerPool else prev.layerPool + addedLayerPool
        val blockDefPool =
            if (addedBlockDefPool.isEmpty()) prev.blockDefPool else prev.blockDefPool + addedBlockDefPool
        val imagePool = if (addedImagePool.isEmpty()) prev.imagePool else prev.imagePool + addedImagePool
        val primOriginals =
            if (addedPrimOriginals.isEmpty()) prev.primOriginals else prev.primOriginals + addedPrimOriginals
        val layerOriginals =
            if (addedLayerOriginals.isEmpty()) prev.layerOriginals else prev.layerOriginals + addedLayerOriginals
        val blockDefOriginals = if (addedBlockDefOriginals.isEmpty()) {
            prev.blockDefOriginals
        } else {
            prev.blockDefOriginals + addedBlockDefOriginals
        }
        val imageOriginals =
            if (addedImageOriginals.isEmpty()) prev.imageOriginals else prev.imageOriginals + addedImageOriginals
        val refs = if (addedRefs.isEmpty()) {
            prev.refs
        } else {
            ArrayList<SerializableUndoSnapshotRef>(prev.refs.size + addedRefs.size).apply {
                addAll(prev.refs)
                addAll(addedRefs)
            }
        }
        val newState = Packed(
            snapshots = snapshots,
            refs = refs,
            primPool = primPool,
            layerPool = layerPool,
            blockDefPool = blockDefPool,
            imagePool = imagePool,
            primOriginals = primOriginals,
            layerOriginals = layerOriginals,
            blockDefOriginals = blockDefOriginals,
            imageOriginals = imageOriginals,
            primIds = prev.primIds,
            layerIds = prev.layerIds,
            blockDefIds = prev.blockDefIds,
            imageIds = prev.imageIds
        )
        val history = toHistory(newState, capture)
        state = newState
        return history
    }

    // ─── 增量：尾部裁剪（pop / undo） ──────────────────────

    private fun packTrim(
        capture: SaveCapture,
        prev: Packed,
        snapshots: List<UndoSnapshot>
    ): SerializableUndoHistory {
        var maxPrim = -1
        var maxLayer = -1
        var maxBlock = -1
        var maxImage = -1
        for (i in 0 until snapshots.size) {
            val r = prev.refs[i]
            for (x in r.primitiveRefs) {
                check(x in prev.primPool.indices) { "primitive ref out of range: $x" }
                if (x > maxPrim) maxPrim = x
            }
            for (x in r.layerRefs) {
                check(x in prev.layerPool.indices) { "layer ref out of range: $x" }
                if (x > maxLayer) maxLayer = x
            }
            for (x in r.blockDefRefs) {
                check(x in prev.blockDefPool.indices) { "blockDef ref out of range: $x" }
                if (x > maxBlock) maxBlock = x
            }
            for (x in r.imageRefs) {
                check(x in prev.imagePool.indices) { "image ref out of range: $x" }
                if (x > maxImage) maxImage = x
            }
        }
        val keepPrim = maxPrim + 1
        val keepLayer = maxLayer + 1
        val keepBlock = maxBlock + 1
        val keepImage = maxImage + 1
        check(prev.primOriginals.size == prev.primPool.size)
        check(prev.layerOriginals.size == prev.layerPool.size)
        check(prev.blockDefOriginals.size == prev.blockDefPool.size)
        check(prev.imageOriginals.size == prev.imagePool.size)

        removeDropped(prev.primIds, prev.primOriginals, keepPrim)
        removeDropped(prev.layerIds, prev.layerOriginals, keepLayer)
        removeDropped(prev.blockDefIds, prev.blockDefOriginals, keepBlock)
        removeDropped(prev.imageIds, prev.imageOriginals, keepImage)

        val primPool = trimPrefix(prev.primPool, keepPrim)
        val layerPool = trimPrefix(prev.layerPool, keepLayer)
        val blockDefPool = trimPrefix(prev.blockDefPool, keepBlock)
        val imagePool = trimPrefix(prev.imagePool, keepImage)
        val primOriginals = trimPrefix(prev.primOriginals, keepPrim)
        val layerOriginals = trimPrefix(prev.layerOriginals, keepLayer)
        val blockDefOriginals = trimPrefix(prev.blockDefOriginals, keepBlock)
        val imageOriginals = trimPrefix(prev.imageOriginals, keepImage)
        val refs = ArrayList(prev.refs.subList(0, snapshots.size))
        val newState = Packed(
            snapshots = snapshots,
            refs = refs,
            primPool = primPool,
            layerPool = layerPool,
            blockDefPool = blockDefPool,
            imagePool = imagePool,
            primOriginals = primOriginals,
            layerOriginals = layerOriginals,
            blockDefOriginals = blockDefOriginals,
            imageOriginals = imageOriginals,
            primIds = prev.primIds,
            layerIds = prev.layerIds,
            blockDefIds = prev.blockDefIds,
            imageIds = prev.imageIds
        )
        val history = toHistory(newState, capture)
        state = newState
        return history
    }

    private fun <T> removeDropped(
        ids: IdentityHashMap<T, Int>,
        originals: List<T>,
        keep: Int
    ) {
        for (i in originals.size - 1 downTo keep) {
            ids.remove(originals[i])
        }
    }

    private fun <T> trimPrefix(list: List<T>, keep: Int): List<T> {
        return when {
            keep >= list.size -> list
            keep <= 0 -> emptyList()
            else -> list.subList(0, keep).toList()
        }
    }

    // ─── 增量：按新列表顺序重建（超过上限截断 / merge 等） ───

    private fun packRebase(
        serializer: SchedaSerializer,
        capture: SaveCapture,
        prev: Packed,
        snapshots: List<UndoSnapshot>,
        oldRefsBySnapshot: IdentityHashMap<UndoSnapshot, SerializableUndoSnapshotRef>
    ): SerializableUndoHistory {
        val primMap = IntArray(prev.primPool.size) { -1 }
        val layerMap = IntArray(prev.layerPool.size) { -1 }
        val blockMap = IntArray(prev.blockDefPool.size) { -1 }
        val imageMap = IntArray(prev.imagePool.size) { -1 }

        val outPrimPool = ArrayList<SerializablePrimitive>()
        val outLayerPool = ArrayList<SerializableLayer>()
        val outBlockPool = ArrayList<SerializableBlockDef>()
        val outImagePool = ArrayList<ReferenceImage>()
        val outPrimOriginals = ArrayList<DrawingPrimitive>()
        val outLayerOriginals = ArrayList<Layer>()
        val outBlockOriginals = ArrayList<BlockDef>()
        val outImageOriginals = ArrayList<ReferenceImage>()

        // 新快照里出现、但不在旧池里的新对象，按身份去重
        val freshPrimIds = IdentityHashMap<DrawingPrimitive, Int>()
        val freshLayerIds = IdentityHashMap<Layer, Int>()
        val freshBlockIds = IdentityHashMap<BlockDef, Int>()
        val freshImageIds = IdentityHashMap<ReferenceImage, Int>()

        fun oldPrimToNew(oldIdx: Int): Int {
            check(oldIdx in prev.primPool.indices) { "primitive index out of range: $oldIdx" }
            val mapped = primMap[oldIdx]
            if (mapped >= 0) return mapped
            val idx = outPrimPool.size
            primMap[oldIdx] = idx
            outPrimPool.add(prev.primPool[oldIdx])
            outPrimOriginals.add(prev.primOriginals[oldIdx])
            return idx
        }
        fun oldLayerToNew(oldIdx: Int): Int {
            check(oldIdx in prev.layerPool.indices) { "layer index out of range: $oldIdx" }
            val mapped = layerMap[oldIdx]
            if (mapped >= 0) return mapped
            val idx = outLayerPool.size
            layerMap[oldIdx] = idx
            outLayerPool.add(prev.layerPool[oldIdx])
            outLayerOriginals.add(prev.layerOriginals[oldIdx])
            return idx
        }
        fun oldBlockToNew(oldIdx: Int): Int {
            check(oldIdx in prev.blockDefPool.indices) { "blockDef index out of range: $oldIdx" }
            val mapped = blockMap[oldIdx]
            if (mapped >= 0) return mapped
            val idx = outBlockPool.size
            blockMap[oldIdx] = idx
            outBlockPool.add(prev.blockDefPool[oldIdx])
            outBlockOriginals.add(prev.blockDefOriginals[oldIdx])
            return idx
        }
        fun oldImageToNew(oldIdx: Int): Int {
            check(oldIdx in prev.imagePool.indices) { "image index out of range: $oldIdx" }
            val mapped = imageMap[oldIdx]
            if (mapped >= 0) return mapped
            val idx = outImagePool.size
            imageMap[oldIdx] = idx
            outImagePool.add(prev.imagePool[oldIdx])
            outImageOriginals.add(prev.imageOriginals[oldIdx])
            return idx
        }

        fun primRefFor(p: DrawingPrimitive): Int {
            val oldIdx = prev.primIds[p]
            if (oldIdx != null) return oldPrimToNew(oldIdx)
            val fresh = freshPrimIds[p]
            if (fresh != null) return fresh
            val idx = outPrimPool.size
            outPrimPool.add(serializer.primitiveToSerializable(p))
            outPrimOriginals.add(p)
            freshPrimIds[p] = idx
            return idx
        }
        fun layerRefFor(l: Layer): Int {
            val oldIdx = prev.layerIds[l]
            if (oldIdx != null) return oldLayerToNew(oldIdx)
            val fresh = freshLayerIds[l]
            if (fresh != null) return fresh
            val idx = outLayerPool.size
            outLayerPool.add(serializer.layerToSerializable(l))
            outLayerOriginals.add(l)
            freshLayerIds[l] = idx
            return idx
        }
        fun blockRefFor(b: BlockDef): Int {
            val oldIdx = prev.blockDefIds[b]
            if (oldIdx != null) return oldBlockToNew(oldIdx)
            val fresh = freshBlockIds[b]
            if (fresh != null) return fresh
            val idx = outBlockPool.size
            outBlockPool.add(serializer.blockDefToSerializable(b))
            outBlockOriginals.add(b)
            freshBlockIds[b] = idx
            return idx
        }
        fun imageRefFor(img: ReferenceImage): Int {
            val oldIdx = prev.imageIds[img]
            if (oldIdx != null) return oldImageToNew(oldIdx)
            val fresh = freshImageIds[img]
            if (fresh != null) return fresh
            val idx = outImagePool.size
            outImagePool.add(stripForUndoPool(img))
            outImageOriginals.add(img)
            freshImageIds[img] = idx
            return idx
        }

        val refs = ArrayList<SerializableUndoSnapshotRef>(snapshots.size)
        for (s in snapshots) {
            val cached = oldRefsBySnapshot[s]
            if (cached != null) {
                var sameIndices = true
                val pRefs = ArrayList<Int>(cached.primitiveRefs.size)
                for (oldIdx in cached.primitiveRefs) {
                    val mapped = oldPrimToNew(oldIdx)
                    if (mapped != oldIdx) sameIndices = false
                    pRefs.add(mapped)
                }
                val lRefs = ArrayList<Int>(cached.layerRefs.size)
                for (oldIdx in cached.layerRefs) {
                    val mapped = oldLayerToNew(oldIdx)
                    if (mapped != oldIdx) sameIndices = false
                    lRefs.add(mapped)
                }
                val bRefs = ArrayList<Int>(cached.blockDefRefs.size)
                for (oldIdx in cached.blockDefRefs) {
                    val mapped = oldBlockToNew(oldIdx)
                    if (mapped != oldIdx) sameIndices = false
                    bRefs.add(mapped)
                }
                val iRefs = ArrayList<Int>(cached.imageRefs.size)
                for (oldIdx in cached.imageRefs) {
                    val mapped = oldImageToNew(oldIdx)
                    if (mapped != oldIdx) sameIndices = false
                    iRefs.add(mapped)
                }
                refs.add(
                    if (sameIndices) cached
                    else buildSnapshotRef(s, pRefs, lRefs, bRefs, iRefs)
                )
            } else {
                val pRefs = ArrayList<Int>(s.primitives.size)
                for (p in s.primitives) pRefs.add(primRefFor(p))
                val lRefs = ArrayList<Int>(s.layers.size)
                for (l in s.layers) lRefs.add(layerRefFor(l))
                val bRefs = ArrayList<Int>(s.blockDefs.size)
                for (b in s.blockDefs) bRefs.add(blockRefFor(b))
                val iRefs = ArrayList<Int>(s.images.size)
                for (img in s.images) iRefs.add(imageRefFor(img))
                refs.add(buildSnapshotRef(s, pRefs, lRefs, bRefs, iRefs))
            }
        }

        val primIds = IdentityHashMap<DrawingPrimitive, Int>()
        for (i in outPrimOriginals.indices) primIds[outPrimOriginals[i]] = i
        val layerIds = IdentityHashMap<Layer, Int>()
        for (i in outLayerOriginals.indices) layerIds[outLayerOriginals[i]] = i
        val blockDefIds = IdentityHashMap<BlockDef, Int>()
        for (i in outBlockOriginals.indices) blockDefIds[outBlockOriginals[i]] = i
        val imageIds = IdentityHashMap<ReferenceImage, Int>()
        for (i in outImageOriginals.indices) imageIds[outImageOriginals[i]] = i

        val newState = Packed(
            snapshots = snapshots,
            refs = refs,
            primPool = outPrimPool,
            layerPool = outLayerPool,
            blockDefPool = outBlockPool,
            imagePool = outImagePool,
            primOriginals = outPrimOriginals,
            layerOriginals = outLayerOriginals,
            blockDefOriginals = outBlockOriginals,
            imageOriginals = outImageOriginals,
            primIds = primIds,
            layerIds = layerIds,
            blockDefIds = blockDefIds,
            imageIds = imageIds
        )
        val history = toHistory(newState, capture)
        state = newState
        return history
    }

    // ─── 输出构造 ──────────────────────────────────────────

    private fun toHistory(
        packed: Packed,
        capture: SaveCapture
    ): SerializableUndoHistory {
        return SerializableUndoHistory(
            primitivePool = packed.primPool,
            layerPool = packed.layerPool,
            blockDefPool = packed.blockDefPool,
            imagePool = packed.imagePool,
            snapshots = packed.refs,
            imageData = buildImageData(capture.images, packed.imageOriginals)
        )
    }

    private fun buildSnapshotRef(
        s: UndoSnapshot,
        primitiveRefs: List<Int>,
        layerRefs: List<Int>,
        blockDefRefs: List<Int>,
        imageRefs: List<Int>
    ): SerializableUndoSnapshotRef = SerializableUndoSnapshotRef(
        primitiveRefs = primitiveRefs,
        layerRefs = layerRefs,
        blockDefRefs = blockDefRefs,
        imageRefs = imageRefs,
        activeLayerId = s.activeLayerId,
        canvasOffsetX = s.canvasOffsetX,
        canvasOffsetY = s.canvasOffsetY,
        canvasScale = s.canvasScale,
        lastTextFontSize = s.lastTextFontSize,
        lastNumberFontSize = s.lastNumberFontSize,
        numberLabel = s.numberLabel,
        selectedIndices = s.selectedIndices,
        selectionRotation = s.selectionRotation
    )

    /**
     * 与全量打包的 imageData 构造完全一致：按图片池首次出现顺序遍历原对象，
     * 不在文档 images 里且带位图数据的图登记 id → Base64；空则 null。
     */
    private fun buildImageData(
        liveImages: List<ReferenceImage>,
        imageOriginals: List<ReferenceImage>
    ): Map<String, String>? {
        val liveImageIds = HashSet<String>(liveImages.size)
        for (img in liveImages) liveImageIds.add(img.id)
        var data: HashMap<String, String>? = null
        for (img in imageOriginals) {
            if (img.data.isNotEmpty() && img.id !in liveImageIds) {
                if (data == null) data = HashMap()
                data[img.id] = img.data
            }
        }
        return data
    }

    /** 池条目只留变换元数据：与 ReferenceImage.stripDataForUndoPool 的池输出一致。 */
    private fun stripForUndoPool(img: ReferenceImage): ReferenceImage {
        return if (img.data.isEmpty()) img else img.copy(data = "")
    }
}
