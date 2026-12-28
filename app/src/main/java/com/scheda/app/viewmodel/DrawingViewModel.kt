package com.scheda.app.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.AndroidPath
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathSegment
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.scheda.app.file.FileIdentity
import com.scheda.app.file.HistoryBackfillOutcome
import com.scheda.app.file.HistoryBackfillTracker
import com.scheda.app.file.HistoryForSave
import com.scheda.app.file.HotResumePolicy
import com.scheda.app.file.PendingWrites
import com.scheda.app.file.PathWriteQueue
import com.scheda.app.file.SaveCapture
import com.scheda.app.file.SaveDocumentBuilder
import com.scheda.app.file.SaveHistoryResolver
import com.scheda.app.file.UndoHistoryPackCache
import com.scheda.app.file.UndoHistoryLoadResult
import com.scheda.app.file.WriteOutcome
import com.scheda.app.export.DxfExporter
import com.scheda.app.file.DocumentData
import com.scheda.app.file.RecoveryManager
import com.scheda.app.file.SchedaSerializer
import com.scheda.app.file.StorageManager
import com.scheda.app.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class DrawingViewModel(
    private val storageManager: StorageManager,
    private val serializer: SchedaSerializer,
    private val recoveryManager: RecoveryManager,
    private val appContext: Context
) : ViewModel() {

    companion object {
        private const val PREFS_SESSION = "scheda_session"
        private const val KEY_TOOL = "tool"
        /** 多段线细擦：原子段端点合并容差下界（世界单位，避免圆弧重建误差留下微缝）。 */
        private const val POLYLINE_ERASE_EPS = 1e-2f
        private const val KEY_COLOR = "color"
        private const val KEY_STROKE = "stroke_width"
        private const val KEY_LINE_TYPE = "line_type"
        private const val KEY_LINE_DASH = "line_dash"
        private const val KEY_LINE_GAP = "line_gap"
        private const val KEY_GLOBAL_SCALE = "global_scale"
        private const val KEY_ERASER_R = "eraser_radius"
        private const val KEY_LAST_FILE = "last_doc_path"
        private const val KEY_CANVAS_SCALE = "canvas_scale"
        private const val KEY_CANVAS_OX = "canvas_ox"
        private const val KEY_CANVAS_OY = "canvas_oy"
        private const val KEY_TEXT_FS = "text_font_size"
        private const val KEY_NUM_FS = "num_font_size"
        private const val KEY_NUM_START = "num_start"
        private const val KEY_PENDING_TEXT = "pending_text"
        private const val KEY_CONSTRAINT = "constraint"
        private const val KEY_SNAP = "snap"
        private const val KEY_TEXT_HORIZONTAL = "text_horizontal"
        private const val KEY_RANGE_ARROW_SPAN = "range_arrow_span"
        private const val KEY_RANGE_FS = "range_font_size"
        private const val KEY_RANGE_HORIZONTAL = "range_horizontal_only"
        private const val KEY_RANGE_REVERSED = "range_reversed"
        private const val KEY_RANGE_NUMBERS_FACE_LEFT = "range_numbers_face_left"
        private const val KEY_QUICK_ERASE = "quick_erase"
        private const val KEY_FINE_ERASE = "fine_erase"
        private const val KEY_RECT_SQUARE = "rect_square"
        private const val KEY_CIRCLE_MODE = "circle_mode"
        private const val KEY_CIRCLE_ARC_MODE = "circle_arc_mode"
        private const val KEY_POLYLINE_MODE = "polyline_mode"
        private const val KEY_LINE_SNAP = "line_snap"
        private const val KEY_NUM_HORIZONTAL = "num_horizontal_only"
        private const val KEY_NUM_CIRCLED = "num_circled"
        private const val KEY_LANDSCAPE = "landscape_mode"
        private const val KEY_ORTHO = "ortho_mode"
        private const val KEY_NARR_START = "num_array_start"
        private const val KEY_NARR_END = "num_array_end"
        private const val KEY_NARR_FS = "num_array_font_size"
        private const val KEY_NARR_GAP = "num_array_gap"
        private const val KEY_NARR_VERTICAL = "num_array_vertical" // 旧版竖向标记（仅兼容读取）
        private const val KEY_NARR_ROTATION = "num_array_rotation"
        private const val KEY_NARR_CIRCLED = "num_array_circled"
        private const val KEY_OFFSET_DIST = "offset_dist"
        /** 「连成多段线」端点配对容差（屏幕 dp，按 canvasScale 折算世界单位）。 */
        private const val JOIN_ENDPOINTS_TOLERANCE_DP = 11f
        const val MAX_UNDO_HISTORY = 30
        /** 自动保存防抖窗口：合并拖滑条产生的连续触发 */
        private const val SAVE_DEBOUNCE_MS = 250L
    }

    private val sessionPrefs = appContext.getSharedPreferences(PREFS_SESSION, Context.MODE_PRIVATE)

    // ─── Reusable Paint for computeBounds (avoids per-call allocation) ──
    private val boundsMeasurePaint = Paint().apply {
        typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true; textAlign = Paint.Align.CENTER
    }

    // ─── 绘图基元 ──────────────────────────────────────────
    private val _primitives = mutableStateListOf<DrawingPrimitive>()
    val primitives: List<DrawingPrimitive> get() = _primitives

    // ─── 当前正在绘制的基元 ────────────────────────────────
    private val _currentPrimitive = mutableStateOf<DrawingPrimitive?>(null)
    val currentPrimitive: DrawingPrimitive? get() = _currentPrimitive.value

    // ─── 松手编辑 ─────────────────────────────────────────
    private val _pendingEdit = mutableStateOf(PendingEdit())
    val pendingEdit: PendingEdit get() = _pendingEdit.value

    // ─── 选择状态 ──────────────────────────────────────────
    private val _selection = mutableStateOf(SelectionState())
    val selection: SelectionState get() = _selection.value

    // ─── TR/EX 命令态（方案一：选中直线 → 按 TR / EX → 在画布上点位置执行）──
    private val _trimExtendMode = mutableStateOf<TrimExtendMode?>(null)
    val trimExtendMode: TrimExtendMode? get() = _trimExtendMode.value
    private val _trimExtendPreview = mutableStateOf<TrimExtendPreview?>(null)
    val trimExtendPreview: TrimExtendPreview? get() = _trimExtendPreview.value
    /** 手指当前落点（命令态）；抬手时按它执行 */
    private var trimExtendPoint: Point2D? = null
    /** TR/EX 边界池缓存：进入命令态时构建一次，成功执行后失效（只含可见层，ownerIndex = _primitives 下标） */
    private var trimExtendBoundaryCache: List<TrimGeometry.CutCurve>? = null
    /** 边界池坐标 AABB 绝对值最大值算出的世界容差（与缓存同生命周期） */
    private var trimExtendBoundaryEps: Float = 1e-3f

    // ─── OFFSET（偏移）命令态：选中可偏移对象 → 按「偏移」→ 点一侧 → 生成平行/同心副本（源保留，可连续）──
    private val _offsetMode = mutableStateOf(false)
    val offsetMode: Boolean get() = _offsetMode.value
    private val _offsetDistance = mutableFloatStateOf(100f)
    val offsetDistance: Float get() = _offsetDistance.value
    /** 命令态预览副本（世界坐标新图元；无命中/无解为 null） */
    private val _offsetPreview = mutableStateOf<DrawingPrimitive?>(null)
    val offsetPreview: DrawingPrimitive? get() = _offsetPreview.value
    /** 手指当前落点（命令态） */
    private var offsetPoint: Point2D? = null
    /** 最近一次命中的可偏移目标下标（-1=未命中）；用于提交失败时区分「没点到」与「距离过大」 */
    private var offsetHitIndex: Int = -1

    // ─── S（拉伸）命令态：选中对象 → 按 S → 画框（窗口）→ 拖框内顶点 ───
    private val _stretchStage = mutableStateOf<StretchStage?>(null)
    val stretchStage: StretchStage? get() = _stretchStage.value
    /** 画框阶段的选择框（只用于显示虚线框，selectedIndices 为空）；其余时候 null */
    private val _stretchFrame = mutableStateOf<SelectionState?>(null)
    val stretchFrame: SelectionState? get() = _stretchFrame.value
    private var stretchWindowStart: Point2D? = null
    private val _stretchTargets = mutableStateOf<List<StretchOps.Target>>(emptyList())
    private var stretchTargets: List<StretchOps.Target>
        get() = _stretchTargets.value
        set(value) { _stretchTargets.value = value }
    private var stretchOriginals: Map<Int, DrawingPrimitive> = emptyMap()
    private var stretchDragStart: Point2D? = null
    private var stretchUndoPushed = false
    /** S 拖动的正交累计位移（每次按下 begin 新会话）；正交关闭时原样走自由位移 */
    private val stretchOrthoDrag = StretchOrthoDrag()

    /** 当前 S 拉伸高亮目标：只在 DRAG 阶段非空（由 stretchTargets / stretchStage 派生，不另存状态）。 */
    val stretchHighlightTargets: List<StretchOps.Target>
        get() = if (_stretchStage.value == StretchStage.DRAG) stretchTargets else emptyList()

    // ─── 剪贴板 ────────────────────────────────────────────
    private val _clipboard = mutableStateListOf<DrawingPrimitive>()
    val clipboard: List<DrawingPrimitive> get() = _clipboard.toList()

    // ─── 画布视口变换（缩放 + 平移）─────────────────────
    private val _canvasScale = mutableStateOf(1f)
    val canvasScale: Float get() = _canvasScale.value

    private val _canvasOffsetX = mutableStateOf(0f)
    val canvasOffsetX: Float get() = _canvasOffsetX.value

    private val _canvasOffsetY = mutableStateOf(0f)
    val canvasOffsetY: Float get() = _canvasOffsetY.value

    // ─── 横屏模式：UI 布局不变，画布内容与交互逻辑整体旋转 90° ──
    private val _isLandscape = mutableStateOf(false)
    val isLandscape: Boolean get() = _isLandscape.value

    fun toggleOrientation() {
        _isLandscape.value = !_isLandscape.value
        // 只更新工具状态（新建区间数字时继承此值），不修改画布上已确认的区间数字。
        _rangeLabel.value = _rangeLabel.value.copy(numbersFaceLeft = _isLandscape.value)
        // 待确认中的区间数字同步更新朝向
        val pe = _pendingEdit.value
        if (pe.isActive() && pe.primitive is DrawingPrimitive.RangeLabelPrimitive) {
            val p = pe.primitive as DrawingPrimitive.RangeLabelPrimitive
            _pendingEdit.value = pe.copy(primitive = p.copy(numbersFaceLeft = _isLandscape.value))
        }
        saveSettings()
    }

    // ─── 正交模式：移动约束到水平/垂直轴（拖动会话首判主方向后锁轴）、旋转吸附 45° 档 ──
    private val _orthoMode = mutableStateOf(false)
    val orthoMode: Boolean get() = _orthoMode.value
    /** 正交移动会话（选择/待确认各一套，避免跨模式串扰）；会话类型与块编辑器共用一份 */
    private val _orthoSel = OrthoDragSession()
    private val _orthoPe = OrthoDragSession()
    private val _orthoStretch = OrthoDragSession()
    /** 选择态旋转吸附余量（正交 45° 档）；块编辑器有自己的一份，互不影响 */
    private val _selRotSnap = RotationSnapState()
    private var _orthoPeFreeRot: Float? = null

    fun toggleOrthoMode() {
        _orthoMode.value = !_orthoMode.value
        _selRotSnap.reset(); _orthoPeFreeRot = null
        _orthoSel.axis = -1; _orthoPe.axis = -1; _orthoStretch.axis = -1
        // 块编辑器的两套状态（选择移动 / 待确认平移）一起清，避免切换开关后沿用旧轴向与旧旋转余量
        _blockEditorOrthoFreeRot.reset(); _blockEditorOrthoPeFreeRot = null
        _blockEditorOrthoSel.axis = -1; _blockEditorOrthoPe.axis = -1
        saveSettings()
    }

    /** 正交移动约束（会话级）：累计超过阈值后按主方向定轴、只放行该轴增量。
     *  [forceNewSession]=拖动手势首帧（重置累计与轴）；否则 2.5s 无操作兜底视为新会话。
     *  [pe]=true 使用"待确认偏移"独立会话（避免与选择移动互相污染）。
     *  [stretch]=true 使用 S（拉伸）拖动独立会话。
     *  阈值按屏幕等效（8px）折算世界单位；未达阈值前也按当前主方向投影（不产生非正交残余）。
     *  2026-11-21：算法抽到 SelectionTransformOps.orthoConstrain（块编辑器共用），此处仅选会话。 */
    private fun applyOrthoConstraint(
        dx: Float, dy: Float, forceNewSession: Boolean = false, pe: Boolean = false, stretch: Boolean = false
    ): Pair<Float, Float> =
        orthoConstrain(
            session = when {
                stretch -> _orthoStretch
                pe -> _orthoPe
                else -> _orthoSel
            },
            enabled = _orthoMode.value,
            canvasScale = canvasScale,
            dx = dx, dy = dy,
            forceNewSession = forceNewSession
        )

    // ─── 工具状态 ─────────────────────────────────────────
    private val _currentTool = mutableStateOf(ToolType.FREEHAND)
    val currentTool: ToolType get() = _currentTool.value

    private val _currentColor = mutableStateOf(Color.Black)
    val currentColor: Color get() = _currentColor.value

    private val _currentStrokeWidth = mutableFloatStateOf(5f)
    val strokeWidth: Float get() = _currentStrokeWidth.value

    private val _currentLineStyle = mutableStateOf(LineStyle())
    val currentLineStyle: LineStyle get() = _currentLineStyle.value

    private val _globalLineScale = mutableFloatStateOf(1f)
    val globalLineScale: Float get() = _globalLineScale.value

    // ─── 约束/吸附 ────────────────────────────────────────
    private val _constraintEnabled = mutableStateOf(false)
    val constraintEnabled: Boolean get() = _constraintEnabled.value

    private val _snapEnabled = mutableStateOf(false)
    val snapEnabled: Boolean get() = _snapEnabled.value

    // ─── 图层 ─────────────────────────────────────────────
    private val _layers = mutableStateListOf(Layer(id = 0, name = "图层0"))
    val layers: List<Layer> get() = _layers

    private val _activeLayerId = mutableIntStateOf(0)
    val activeLayerId: Int get() = _activeLayerId.value

    // ─── 参考图片（画布最底层底图；不参与选择/橡皮，仅经管理面板调整）───
    private val _images = mutableStateListOf<ReferenceImage>()
    val images: List<ReferenceImage> get() = _images

    /** id → 解码位图。Compose 可观察：后台解码完成后触发画布重绘 */
    val imageBitmaps = mutableStateMapOf<String, Bitmap>()

    // 图片管理模式：管理面板悬浮于画布之上，画布与已有图形始终可见
    private val _imageManageActive = mutableStateOf(false)
    val imageManageActive: Boolean get() = _imageManageActive.value

    private val _imgSelectedId = mutableStateOf<String?>(null)
    val imgSelectedId: String? get() = _imgSelectedId.value

    val selectedImage: ReferenceImage? get() = _images.firstOrNull { it.id == _imgSelectedId.value }

    /** 进入图片管理模式：与图元选择互斥——先清掉已有选择，避免选择框/端点球和图片框同屏 */
    private fun beginImageManage() {
        if (_offsetMode.value) cancelOffsetMode()
        if (_selection.value.selectedIndices.isNotEmpty()) clearSelection()
        _imageManageActive.value = true
    }

    fun enterImageManage() = beginImageManage()

    fun exitImageManage() {
        if (_imgSelectedId.value != null) { _imgSelectedId.value = null; autoSave() }
        _imageManageActive.value = false
    }

    /** 选中图片进入调整（画布上出现 PFO 框）；undo 记录到选中前，一次撤销回滚整段调整 */
    fun selectImage(id: String) {
        if (_imgSelectedId.value == id) { deselectImage(); return }
        _imgSelectedId.value = id
        pushUndo()
    }

    fun deselectImage() {
        if (_imgSelectedId.value != null) { _imgSelectedId.value = null; autoSave() }
    }

    private fun updateSelectedImage(update: (ReferenceImage) -> ReferenceImage) {
        val id = _imgSelectedId.value ?: return
        val idx = _images.indexOfFirst { it.id == id }
        if (idx >= 0) _images[idx] = update(_images[idx])
    }

    fun moveSelectedImage(dx: Float, dy: Float) =
        updateSelectedImage { it.copy(centerX = it.centerX + dx, centerY = it.centerY + dy) }

    /** 等比缩放（保持宽高比；夹紧下限防止拖没） */
    fun scaleSelectedImage(factor: Float) = updateSelectedImage {
        val minDim = min(it.width, it.height)
        val f = factor.coerceIn(20f / minDim, 100f)
        it.copy(width = it.width * f, height = it.height * f)
    }

    /** 旋转（90° 吸附：距最近直角 ≤5° 时吸住，形成档位感，方便扫描图对齐坐标轴） */
    fun rotateSelectedImage(rad: Float) = updateSelectedImage {
        val deg = ((it.rotationDeg + Math.toDegrees(rad.toDouble()).toFloat()) % 360f + 360f) % 360f
        val nearestRaw = (deg / 90f).roundToInt() * 90  // 允许得 360（等价 0），处理跨界
        it.copy(rotationDeg = if (abs(deg - nearestRaw) <= 5f) (nearestRaw % 360).toFloat() else deg)
    }

    /** 正交步进旋转（图片）：精确 ±90°，不走 90° 吸附。 */
    fun stepRotateSelectedImage(rad: Float) = updateSelectedImage {
        val deg = ((it.rotationDeg + Math.toDegrees(rad.toDouble()).toFloat()) % 360f + 360f) % 360f
        it.copy(rotationDeg = deg)
    }

    fun setSelectedImageAlpha(a: Float) =
        updateSelectedImage { it.copy(alpha = a.coerceIn(0.05f, 1f)) }

    /** 把选中图片移到指定图层（图片仍恒垫底，仅随图层显隐/导出；计入选中会话的一次 undo） */
    fun moveSelectedImageToLayer(layerId: Int) =
        updateSelectedImage { it.copy(layerId = layerId) }

    /** 图片重命名（空白名回落由 UI 处理，这里只存原值） */
    fun renameImage(id: String, name: String) {
        val idx = _images.indexOfFirst { it.id == id }
        if (idx < 0) return
        pushUndo()
        _images[idx] = _images[idx].copy(name = name.trim())
        autoSave()
    }

    /** 单张图片显隐：隐藏=不绘制、不导出 DXF */
    fun setImageVisible(id: String, visible: Boolean) {
        val idx = _images.indexOfFirst { it.id == id }
        if (idx < 0) return
        if (_images[idx].visible == visible) return
        pushUndo()
        _images[idx] = _images[idx].copy(visible = visible)
        autoSave()
    }

    /** 把视图平移到指定图片中心（缩略图/管理页「定位」用；viewport 为画布像素尺寸） */
    fun focusImage(id: String, viewportW: Float, viewportH: Float) {
        val img = _images.firstOrNull { it.id == id } ?: return
        if (viewportW <= 0f || viewportH <= 0f) return
        val s = _canvasScale.value
        _canvasOffsetX.value = viewportW / 2f - img.centerX * s
        _canvasOffsetY.value = viewportH / 2f - img.centerY * s
    }

    fun deleteImage(id: String) {
        val idx = _images.indexOfFirst { it.id == id }
        if (idx < 0) return
        pushUndo()
        if (_imgSelectedId.value == id) _imgSelectedId.value = null
        imageBitmaps.remove(id)
        _images.removeAt(idx)
        autoSave()
    }

    /** 系统图库选择器回调：后台解码（降采样 + EXIF 转正 + JPEG Base64），插入即进入调整 */
    fun importReferenceImage(uri: Uri) {
        viewModelScope.launch {
            val decoded = withContext(Dispatchers.IO) { decodeImageForImport(uri) }
            if (decoded == null) {
                android.widget.Toast.makeText(appContext, "图片读取失败", android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            val (bmp, base64) = decoded
            // 初始摆放：当前视口中心、宽取视口世界宽 60%（保宽高比）
            val dm = appContext.resources.displayMetrics
            val worldW = (dm.widthPixels / _canvasScale.value) * 0.6f
            val worldH = worldW * bmp.height / bmp.width
            val img = ReferenceImage(
                id = UUID.randomUUID().toString(),
                data = base64,
                centerX = (dm.widthPixels / 2f - _canvasOffsetX.value) / _canvasScale.value,
                centerY = (dm.heightPixels / 2f - _canvasOffsetY.value) / _canvasScale.value,
                width = worldW, height = worldH,
                layerId = _activeLayerId.value,
                pixelWidth = bmp.width, pixelHeight = bmp.height
            )
            pushUndo()
            _images.add(img)
            imageBitmaps[img.id] = bmp
            // 插入即调：自动进入管理模式并选中新图（PFO 框就位，画布上立即可见）
            beginImageManage()
            _imgSelectedId.value = img.id
            autoSave()
        }
    }

    /** 后台解码：降采样至长边 ≤2048，按 EXIF 方向转正，重编码 JPEG(q85) Base64 */
    private fun decodeImageForImport(uri: Uri): Pair<Bitmap, String>? {
        return try {
            val resolver = appContext.contentResolver
            // 1) 只读尺寸
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            // 2) 降采样解码（RGB_565：参考图只作底图描图用，不需要 8bit 通道，
            //    内存直接减半 —— 2048px 的图按 ARGB_8888 是 12MB/张，多图必爆堆）
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 2048) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            var bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            // 3) EXIF 方向转正
            val orientation = resolver.openInputStream(uri)?.use {
                android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL
                )
            } ?: android.media.ExifInterface.ORIENTATION_NORMAL
            val deg = when (orientation) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (deg != 0f) {
                val m = Matrix().apply { postRotate(deg) }
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                if (rotated != bmp) bmp.recycle()
                bmp = rotated
            }
            // 4) JPEG Base64
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            bmp to Base64.encodeToString(baos.toByteArray(), Base64.DEFAULT)
        } catch (e: Exception) {
            android.util.Log.e("RefImage", "decode failed", e)
            null
        }
    }

    /** 文档加载后为图片后台解码位图；写缓存完成自动触发画布重绘 */
    private fun decodeImageBitmapsAsync(images: List<ReferenceImage>) {
        viewModelScope.launch(Dispatchers.Default) {
            // RGB_565 解码：同尺寸下内存只有 ARGB_8888 的一半（参考图只用于描绘底图）
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            for (img in images) {
                if (imageBitmaps.containsKey(img.id)) continue
                try {
                    val bytes = Base64.decode(img.data, Base64.DEFAULT)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: continue
                    withContext(Dispatchers.Main) { imageBitmaps[img.id] = bmp }
                } catch (e: Exception) {
                    android.util.Log.e("RefImage", "decode base64 failed: ${img.id}", e)
                }
            }
        }
    }

    // ─── 撤销/重做 ───────────────────────────────────────

    private fun takeSnapshot() = UndoSnapshot(
        primitives = _primitives.toList(),
        layers = _layers.toList(),
        blockDefs = _blockDefs.toList(),
        canvasOffsetX = _canvasOffsetX.value,
        canvasOffsetY = _canvasOffsetY.value,
        canvasScale = _canvasScale.value,
        activeLayerId = _activeLayerId.value,
        lastTextFontSize = _lastTextFontSize,
        lastNumberFontSize = _lastNumberFontSize,
        numberLabel = _numberLabel.value,
        selectedIndices = _selection.value.selectedIndices,
        selectionRotation = _selection.value.rotation,
        images = _images.toList()
    )

    private fun restoreSnapshot(s: UndoSnapshot) {
        // 归一化已在「读文件那一刻」完成（打开图纸 + 撤销存档解包），这里直接恢复，不再扫全表
        _primitives.clear(); _primitives.addAll(s.primitives)
        _layers.clear(); _layers.addAll(s.layers)
        _blockDefs.clear(); _blockDefs.addAll(s.blockDefs)
        _images.clear(); _images.addAll(s.images)
        // 撤销删除等操作可能恢复出缓存中已清除的位图 → 重新解码（已缓存的自动跳过）
        if (s.images.isNotEmpty()) decodeImageBitmapsAsync(s.images)
        // 撤销后图片可能已不存在 → 清掉悬空的选中态
        if (_imgSelectedId.value != null && _images.none { it.id == _imgSelectedId.value }) {
            _imgSelectedId.value = null
        }
        _canvasOffsetX.value = s.canvasOffsetX
        _canvasOffsetY.value = s.canvasOffsetY
        _canvasScale.value = s.canvasScale
        _activeLayerId.value = s.activeLayerId
        _lastTextFontSize = s.lastTextFontSize
        _lastNumberFontSize = s.lastNumberFontSize
        _numberLabel.value = s.numberLabel
        // Restore selection if indices are still valid
        val validIndices = s.selectedIndices.filter { it < _primitives.size }.toSet()
        if (validIndices.isNotEmpty()) {
            _selection.value = SelectionState(
                selectedIndices = validIndices,
                bounds = computeSelectionBounds(validIndices),
                rotation = s.selectionRotation
            )
        } else {
            _selection.value = SelectionState()
        }
    }

    private fun pushUndo() {
        undoHistory.add(takeSnapshot())
        if (undoHistory.size > MAX_UNDO_HISTORY) {
            undoHistory.removeAt(0)
        }
        _canUndo.value = undoHistory.isNotEmpty()
        redoHistory.clear()
        _canRedo.value = false
    }

    /** 解包增量格式：池条目只转换一次，恢复出的快照与内存语义一致（共享实例） */
    private fun unpackUndoHistory(
        h: com.scheda.app.model.SerializableUndoHistory,
        liveImages: List<ReferenceImage> = _images.toList()
    ): List<UndoSnapshot> {
        // 基元转换可能失败（未知类型），保留 null 占位使索引不偏移，引用处再跳过
        // 归一化在这里做（读文件那一刻）：池条目全历史共享，转换一次即可，
        // 撤销/重做恢复时不再扫全表，存档池里也不会同时存文字版和数字版两份
        val primPool: List<DrawingPrimitive?> = h.primitivePool.map {
            serializer.serializableToPrimitive(it)?.let { p -> NumberOps.normalize(p) }
        }
        val layerPool = h.layerPool.map { serializer.serializableToLayer(it) }
        val blockDefPool = h.blockDefPool.map { serializer.serializableToBlockDef(it) }
        // 池条目不携带位图数据（增量格式）：按 id 从 imageData（已删除的图）或文档 images（现存图）回填；
        // 旧文件池条目缺 name/visible 字段（name=null）→ resolveUndoImagePool 内先 normalized 补正再 copy
        @Suppress("UNCHECKED_CAST")
        val imagePool: List<ReferenceImage> = resolveUndoImagePool(
            h.imagePool as List<ReferenceImage?>, h.imageData, liveImages
        )
        return h.snapshots.map { s ->
            UndoSnapshot(
                primitives = s.primitiveRefs.mapNotNull { primPool.getOrNull(it) },
                layers = s.layerRefs.mapNotNull { layerPool.getOrNull(it) },
                blockDefs = s.blockDefRefs.mapNotNull { blockDefPool.getOrNull(it) },
                canvasOffsetX = s.canvasOffsetX,
                canvasOffsetY = s.canvasOffsetY,
                canvasScale = s.canvasScale,
                activeLayerId = s.activeLayerId,
                lastTextFontSize = s.lastTextFontSize,
                lastNumberFontSize = s.lastNumberFontSize,
                numberLabel = s.numberLabel ?: NumberLabel(),
                selectedIndices = s.selectedIndices,
                selectionRotation = s.selectionRotation,
                images = s.imageRefs.mapNotNull { imagePool.getOrNull(it) }
            )
        }
    }

    private fun serializableToUndoSnapshot(s: com.scheda.app.model.SerializableUndoSnapshot) = UndoSnapshot(
        // 旧版全量格式同样在读文件那一刻归一化（与增量池格式口径一致）
        primitives = s.primitives.mapNotNull { serializer.serializableToPrimitive(it)?.let { p -> NumberOps.normalize(p) } },
        layers = s.layers.map { serializer.serializableToLayer(it) },
        blockDefs = s.blockDefs.map { serializer.serializableToBlockDef(it) },
        canvasOffsetX = s.canvasOffsetX,
        canvasOffsetY = s.canvasOffsetY,
        canvasScale = s.canvasScale,
        activeLayerId = s.activeLayerId,
        lastTextFontSize = s.lastTextFontSize,
        lastNumberFontSize = s.lastNumberFontSize,
        numberLabel = s.numberLabel ?: NumberLabel(),
        selectedIndices = s.selectedIndices,
        selectionRotation = s.selectionRotation
    )

    /** 从文件恢复撤销历史（旧版文件无此字段则跳过；优先新增量格式，兼容旧全量格式） */
    private fun restoreUndoHistory(
        hist: List<com.scheda.app.model.SerializableUndoSnapshot>?,
        histV2: com.scheda.app.model.SerializableUndoHistory? = null
    ) {
        val snapshots = when {
            histV2 != null -> unpackUndoHistory(histV2, _images.toList())
            !hist.isNullOrEmpty() -> hist.map { serializableToUndoSnapshot(it) }
            else -> return
        }
        if (snapshots.isEmpty()) return
        undoHistory.clear()
        for (s in snapshots.takeLast(MAX_UNDO_HISTORY)) undoHistory.add(s)
        _canUndo.value = undoHistory.isNotEmpty()
    }

    private val undoHistory = mutableListOf<UndoSnapshot>()
    private val redoHistory = mutableListOf<UndoSnapshot>()
    private val _canUndo = mutableStateOf(false)
    /** 多段线草稿期顶栏撤销 = 退一点，因此草稿有点时也允许点击（vm.undo 内部早退）。 */
    val canUndo: Boolean get() = _canUndo.value || (_polylineDraftSize.intValue > 0)
    private val _canRedo = mutableStateOf(false)
    val canRedo: Boolean get() = _canRedo.value

    // ─── 文字工具 ─────────────────────────────────────────
    private val _pendingTextContent = mutableStateOf("")
    val pendingTextContent: String get() = _pendingTextContent.value

    private val _previousTool = mutableStateOf(ToolType.FREEHAND)
    val previousTool: ToolType get() = _previousTool.value

    // ─── 标注数字 ─────────────────────────────────────────
    private val _numberLabel = mutableStateOf(NumberLabel())
    val numberLabel: NumberLabel get() = _numberLabel.value
    private val _rangeLabel = mutableStateOf(RangeLabel())
    val rangeLabel: RangeLabel get() = _rangeLabel.value

    // ─── 数字阵列 ─────────────────────────────────────────
    private val _numArrayLabel = mutableStateOf(NumArrayLabel())
    val numArrayLabel: NumArrayLabel get() = _numArrayLabel.value
    /** 数字阵列编辑模式（已生成未确认，手柄/工具栏可调） */
    private val _numArrayActive = mutableStateOf(false)
    val numArrayActive: Boolean get() = _numArrayActive.value
    /** 本组生成数字在 _primitives 中的索引（生成后不再变动，编辑=整组重建） */
    private var numArrayIndices: List<Int> = emptyList()
    var numArrayBaseX = 0f
        private set
    var numArrayBaseY = 0f
        private set

    // ─── 文档级工具预设（从 .scheda 读写）────────────
    var docDefaultArrowSpan: Float = 1f

    // ─── 橡皮擦 ───────────────────────────────────────────
    private val _eraserRadius = mutableFloatStateOf(200f)   // 内部值=显示值×10，默认显示20
    val eraserRadius: Float get() = _eraserRadius.value
    val displayEraserRadius: Float get() = _eraserRadius.value / 10f
    private val _eraserTouchPoint = mutableStateOf<Point2D?>(null)
    val eraserTouchPoint: Point2D? get() = _eraserTouchPoint.value

    // ─── 长按临时橡皮擦 ───────────────────────────────────
    private val _quickEraseEnabled = mutableStateOf(true)
    val quickEraseEnabled: Boolean get() = _quickEraseEnabled.value
    private val _isTemporaryEraser = mutableStateOf(false)
    val isTemporaryEraser: Boolean get() = _isTemporaryEraser.value
    private var _previousToolBeforeEraser: ToolType = ToolType.FREEHAND
    private var _eraserUndoPushed = false
    // 橡皮擦落下点：落下时不立即擦除，等移动（拖动擦）或抬起（点按擦）再执行，
    // 避免双指缩放的第一触点触发"擦除→快照→取消→撤销→存盘"的卡顿链
    private var eraserDownPoint: Point2D? = null
    private var _rectMidpointActive = false
    // ── 矩形中点拖拽锁定状态（2026-10-13，越界翻转修复；2026-11-21 抽到 SelectionTransformOps 共用）──
    // 主画布与块编辑器各持一个实例，算法只有一份。
    private val _rectDragLock = RectDragLock()
    private val _rectDragHandleWorld = mutableStateOf<Point2D?>(null)
    /** 被拖边中点（世界坐标；PFO 用它让被拖手柄跟随该边；未拖拽=null） */
    val rectDragHandleWorld: Point2D? get() = _rectDragHandleWorld.value

    /** 清空矩形中点拖拽锁定状态（finalize/取消/清空选择时调用） */
    private fun clearRectDragLocks() {
        _rectDragLock.clear()
        _rectDragHandleWorld.value = null
    }
    private val _fineEraseEnabled = mutableStateOf(true)
    val fineEraseEnabled: Boolean get() = _fineEraseEnabled.value

    fun toggleQuickEraseEnabled() { _quickEraseEnabled.value = !_quickEraseEnabled.value }
    fun toggleFineEraseEnabled() { _fineEraseEnabled.value = !_fineEraseEnabled.value }

    // ─── 矩形/圆形/直线标准模式 ──────────────────
    private val _rectangleSquareMode = mutableStateOf(false)
    val rectangleSquareMode: Boolean get() = _rectangleSquareMode.value
    private val _circleCircleMode = mutableStateOf(false)
    val circleCircleMode: Boolean get() = _circleCircleMode.value
    private val _circleArcMode = mutableStateOf(false)
    val circleArcMode: Boolean get() = _circleArcMode.value
    private val _lineSnapMode = mutableStateOf(false)
    val lineSnapMode: Boolean get() = _lineSnapMode.value

    fun toggleRectangleSquareMode() { _rectangleSquareMode.value = !_rectangleSquareMode.value }
    fun toggleCircleCircleMode() {
        _circleCircleMode.value = !_circleCircleMode.value
        // 与圆弧模式互斥：开启正圆时关闭圆弧子模式并清草稿/状态
        if (_circleCircleMode.value && _circleArcMode.value) {
            _circleArcMode.value = false
            clearCircleArcDraft()
            circleArcStage = CircleArcStage.IDLE
            val pe = _pendingEdit.value
            if (pe.isActive() && pe.primitive is DrawingPrimitive.ArcPrimitive) cancelPendingEdit()
            saveSettings()
        }
    }
    fun toggleCircleArcMode() {
        _circleArcMode.value = !_circleArcMode.value
        if (_circleArcMode.value) {
            // 与正圆互斥：圆弧模式只画正圆弧
            _circleCircleMode.value = false
            clearCircleArcDraft()
            circleArcStage = if (_currentTool.value == ToolType.CIRCLE) CircleArcStage.ARMED else CircleArcStage.IDLE
        } else {
            clearCircleArcDraft()
            circleArcStage = CircleArcStage.IDLE
            val pe = _pendingEdit.value
            if (pe.isActive() && pe.primitive is DrawingPrimitive.ArcPrimitive) cancelPendingEdit()
        }
        saveSettings()
    }
    fun toggleLineSnapMode() { _lineSnapMode.value = !_lineSnapMode.value }

    // ─── 多段线创建/顶点编辑────────────────
    private val _polylineMode = mutableStateOf(false)
    val polylineMode: Boolean get() = _polylineMode.value

    private val _polylineDraftVisual = mutableStateOf<PolylineDraftVisual?>(null)
    val polylineDraftVisual: PolylineDraftVisual? get() = _polylineDraftVisual.value
    private val _polylineDraftSize = mutableIntStateOf(0)
    val polylineDraftSize: Int get() = _polylineDraftSize.intValue
    val polylineCloseHot: Boolean get() = _polylineDraftVisual.value?.closeHot == true

    // 草稿全部不持久化（世界坐标；不进 _primitives、不压 undo、不置 hasUnsavedChanges）
    private val polylineDraft = mutableListOf<Point2D>()
    private var polylineCursor: Point2D? = null
    private var polylineDown: Point2D? = null
    /** 首笔按下期间暂存的已解析首点（用于首笔拖动橡皮筋预览/顶点细点）。 */
    private var polylineFirstResolved: Point2D? = null
    private var polylineGestureActive: Boolean = false
    private var polylineSnap: SnapResult? = null
    private var polylineSnapKey: String? = null
    private var polylineCloseHotState: Boolean = false
    private var polylineLastCommitAt: Long = 0L
    private var polylineLastCommitPoint: Point2D? = null
    private var polylineSnapPool: SnapPool? = null
    private var polylineSnapBucket: Int = Int.MIN_VALUE

    // 顶点编辑态（SELECT 单选多段线）
    private val _selectedPolylineVertex = mutableStateOf<Int?>(null)
    val selectedPolylineVertex: Int? get() = _selectedPolylineVertex.value
    private var polylineHandleUndoPushed: Boolean = false

    /** 当前单选的多段线（无选区/非多段线/多选时 null）；含弧多段线同样开放顶点编辑。 */
    val singleSelectedEditablePolyline: DrawingPrimitive.PolylinePrimitive?
        get() {
            val idx = _selection.value.selectedIndices.singleOrNull() ?: return null
            return _primitives.getOrNull(idx) as? DrawingPrimitive.PolylinePrimitive
        }

    fun togglePolylineMode() {
        _polylineMode.value = !_polylineMode.value
        syncPolylineToolState()
        saveSettings()
    }

    private fun polylineDensity(): Float = appContext.resources.displayMetrics.density

    private fun polylineThresholdsNow(): PolylineDraftRules.Thresholds =
        PolylineDraftRules.thresholds(_canvasScale.value, polylineDensity())

    private fun polylineGapBucketFor(scale: Float): Int {
        val cs = scale.coerceAtLeast(CANVAS_SCALE_MIN)
        val d = polylineDensity()
        val worldGap = if (d.isFinite() && d > 0f) 6f * d / cs else 0f
        return if (worldGap <= 0f) 0 else Math.floor(kotlin.math.log2(worldGap.toDouble())).toInt()
    }

    private fun ensurePolylineSnapPool() {
        if (polylineSnapPool != null) return
        val bucket = polylineGapBucketFor(_canvasScale.value)
        val representativeGap = if (bucket == 0) 0f else Math.pow(2.0, bucket.toDouble()).toFloat()
        val visible = _primitives.filter { isEditLayerVisible(it.layerId) }
        polylineSnapPool = LineSnap.buildSnapPool(visible, representativeGap)
        polylineSnapBucket = bucket
    }

    private fun clearPolylineSnapPool() {
        polylineSnapPool = null
        polylineSnapBucket = Int.MIN_VALUE
    }

    private fun clearPolylineGestureState() {
        polylineCursor = null
        polylineDown = null
        polylineFirstResolved = null
        polylineGestureActive = false
        polylineSnap = null
        polylineSnapKey = null
        polylineCloseHotState = false
    }

    private fun clearPolylineDraftInternal(clearPool: Boolean = true) {
        polylineDraft.clear()
        clearPolylineGestureState()
        polylineLastCommitAt = 0L
        polylineLastCommitPoint = null
        if (clearPool) clearPolylineSnapPool()
        if (_currentPrimitive.value is DrawingPrimitive.PolylinePrimitive) _currentPrimitive.value = null
        _polylineDraftSize.intValue = 0
        _polylineDraftVisual.value = null
    }

    /** 清空草稿 + 吸附池 + 预览（切工具/文档变更/完成/取消）。 */
    private fun clearPolylineDraft() = clearPolylineDraftInternal(clearPool = true)

    /** 按当前工具/多段线开关同步创建态并清草稿（沿用圆弧模式口径）。 */
    private fun syncPolylineToolState() {
        clearPolylineDraft()
    }

    /** 刷新草稿预览（_currentPrimitive 0.6 开放折线）与只读草稿视觉（细点/吸附环/闭合环）。 */
    private fun refreshPolylinePreview() {
        _polylineDraftSize.intValue = polylineDraft.size
        val firstAnchor = if (polylineDraft.isEmpty() && polylineGestureActive) polylineFirstResolved else null
        val visualPoints: List<Point2D> = if (firstAnchor != null) listOf(firstAnchor) else polylineDraft.toList()
        val cursorVisual = polylineCursor
        _polylineDraftVisual.value = if (visualPoints.isNotEmpty() || cursorVisual != null) {
            PolylineDraftVisual(
                points = visualPoints,
                cursor = cursorVisual,
                snap = polylineSnap,
                closeHot = polylineCloseHotState
            )
        } else null

        if (!_polylineMode.value || _currentTool.value != ToolType.LINE) {
            if (_currentPrimitive.value is DrawingPrimitive.PolylinePrimitive) _currentPrimitive.value = null
            return
        }
        val previewPoints = ArrayList<Point2D>(visualPoints.size + 1)
        previewPoints.addAll(visualPoints)
        // 闭合热区时不把首点再追加成末点，避免预览提前画出 last→first 闭合线
        val cursorForPreview = if (polylineCloseHotState && cursorVisual == visualPoints.firstOrNull()) null else cursorVisual
        if (cursorForPreview != null &&
            (previewPoints.isEmpty() || PolylineDraftRules.distance(previewPoints.last(), cursorForPreview) > 0.01f)
        ) {
            previewPoints.add(cursorForPreview)
        }
        if (previewPoints.size < 2) {
            if (_currentPrimitive.value is DrawingPrimitive.PolylinePrimitive) _currentPrimitive.value = null
            return
        }
        _currentPrimitive.value = DrawingPrimitive.PolylinePrimitive(
            vertices = previewPoints,
            bulges = emptyList(),
            isClosed = false,
            color = _currentColor.value,
            strokeWidth = _currentStrokeWidth.value,
            layerId = _activeLayerId.value,
            lineStyle = _currentLineStyle.value,
            lineScaleFactor = 1f
        )
    }

    /**
     * 候选点解析：闭合优先于轴锁，轴锁优先于吸附，吸附优先于 raw；
     * 阈值每帧按当前 canvasScale 现算，吸附池按草稿首个按下懒建一次。
     */
    private fun resolvePolylineCandidate(
        raw: Point2D,
        allowAxisLock: Boolean,
        allowClose: Boolean
    ): Point2D = resolvePolylineCandidateInternal(
        raw = raw,
        draftFirst = polylineDraft.firstOrNull(),
        draftSize = polylineDraft.size,
        lastDraft = polylineDraft.lastOrNull(),
        allowAxisLock = allowAxisLock,
        allowClose = allowClose
    )

    private fun resolveSecondPolylinePoint(raw: Point2D, first: Point2D): Point2D =
        resolvePolylineCandidateInternal(
            raw = raw,
            draftFirst = first,
            draftSize = 1,
            lastDraft = first,
            allowAxisLock = true,
            allowClose = false
        )

    private fun resolvePolylineCandidateInternal(
        raw: Point2D,
        draftFirst: Point2D?,
        draftSize: Int,
        lastDraft: Point2D?,
        allowAxisLock: Boolean,
        allowClose: Boolean
    ): Point2D {
        val th = polylineThresholdsNow()
        val axis = allowAxisLock && _lineSnapMode.value
        val effectiveSize = if (allowClose) draftSize else minOf(draftSize, 2)
        // 第一遍不带吸附：先判闭合/轴锁是否抢占（闭合优先、轴锁与吸附互斥）
        val pre = PolylineDraftRules.resolveCandidate(
            raw = raw,
            draftFirst = draftFirst,
            draftSize = effectiveSize,
            lastDraft = lastDraft,
            axisLock = axis,
            snapHit = null,
            thresholds = th
        )
        if (pre.closeHot || pre.axisLocked) {
            polylineCloseHotState = pre.closeHot
            polylineSnap = null
            polylineSnapKey = null
            return pre.point
        }
        ensurePolylineSnapPool()
        val pool = polylineSnapPool ?: SnapPool()
        val hit = LineSnap.snap(
            raw.x, raw.y, pool,
            th.vertexEnter, th.vertexExit, th.edgeEnter, th.edgeExit,
            polylineSnapKey
        )
        val resolved = PolylineDraftRules.resolveCandidate(
            raw = raw,
            draftFirst = draftFirst,
            draftSize = effectiveSize,
            lastDraft = lastDraft,
            axisLock = false,
            snapHit = hit,
            thresholds = th
        )
        polylineSnap = resolved.snap
        polylineSnapKey = hit?.key
        polylineCloseHotState = resolved.closeHot
        return resolved.point
    }

    private fun startPolylinePrimitive(start: Point2D) {
        polylineGestureActive = true
        polylineDown = start
        ensurePolylineSnapPool()
        val first = polylineDraft.isEmpty()
        val candidate = resolvePolylineCandidate(start, allowAxisLock = !first, allowClose = true)
        polylineCursor = candidate
        polylineFirstResolved = if (first) candidate else null
        refreshPolylinePreview()
    }

    private fun updatePolylinePrimitive(point: Point2D) {
        if (!polylineGestureActive) return
        if (polylineDraft.isEmpty()) {
            // 首笔按下拖动：橡皮筋候选按「第二顶点」口径解析（以首点为轴锁/吸附起点），
            // 与抬手 commit 的 resolveSecondPolylinePoint 保持同一预览/提交结果。
            val anchor = polylineFirstResolved ?: polylineDown
            if (anchor != null) {
                polylineCursor = resolvePolylineCandidateInternal(
                    raw = point,
                    draftFirst = anchor,
                    draftSize = 1,
                    lastDraft = anchor,
                    allowAxisLock = true,
                    allowClose = false
                )
                refreshPolylinePreview()
                return
            }
        }
        polylineCursor = resolvePolylineCandidate(
            point,
            allowAxisLock = polylineDraft.isNotEmpty(),
            allowClose = true
        )
        refreshPolylinePreview()
    }

    /** 抬手统一判定：逐点/首笔拖动/点起点闭合/点末点/双击/太近忽略；无活跃手势也吞掉。 */
    private fun commitPolylinePrimitive() {
        val now = System.currentTimeMillis()
        val down = polylineDown
        val p = polylineCursor ?: down
        if (p == null) {
            clearPolylineGestureState()
            refreshPolylinePreview()
            return
        }
        val th = polylineThresholdsNow()
        if (polylineDraft.isEmpty()) {
            val firstRaw = down ?: p
            // 首笔：按下点先经吸附（不轴锁、不闭合）；抬起点是否作为第二顶点由 decideStart 统一判定
            val first = resolvePolylineCandidate(firstRaw, allowAxisLock = false, allowClose = false)
            val isDrag = down != null && PolylineDraftRules.distance(down, p) >= th.tapSlop
            val second = if (isDrag) resolveSecondPolylinePoint(p, first) else null
            val decision = PolylineDraftRules.decideStart(
                down = down ?: firstRaw,
                current = p,
                firstResolved = first,
                secondResolved = second,
                thresholds = th
            )
            val firstPoint = decision.firstPoint ?: first
            polylineDraft.add(firstPoint)
            decision.secondPoint?.let { polylineDraft.add(it) }
            polylineLastCommitAt = now
            polylineLastCommitPoint = polylineDraft.lastOrNull()
            clearPolylineGestureState()
            refreshPolylinePreview()
            return
        }
        val decision = PolylineDraftRules.decide(
            draft = polylineDraft,
            candidate = p,
            now = now,
            lastCommitAt = polylineLastCommitAt,
            lastCommitPoint = polylineLastCommitPoint,
            thresholds = th
        )
        when (decision.action) {
            PolylineDraftRules.Action.CloseAndFinish -> {
                finishPolylineDraft(closed = true)
                return
            }
            PolylineDraftRules.Action.FinishOpen -> {
                finishPolylineDraft(closed = false)
                return
            }
            PolylineDraftRules.Action.AppendVertex -> {
                val pt = decision.point ?: p
                polylineDraft.add(pt)
                polylineLastCommitAt = now
                polylineLastCommitPoint = pt
            }
            PolylineDraftRules.Action.Ignore -> { /* 太近/不足点数：忽略本次落点 */ }
            PolylineDraftRules.Action.StartFirst -> { /* 空草稿分支已处理 */ }
        }
        clearPolylineGestureState()
        refreshPolylinePreview()
    }

    /** 双指缩放等打断：只清候选/吸附/闭合标记，保留已定草稿顶点。 */
    private fun cancelPolylinePrimitive() {
        clearPolylineGestureState()
        if (_currentPrimitive.value is DrawingPrimitive.PolylinePrimitive) _currentPrimitive.value = null
        refreshPolylinePreview()
    }

    /** 实时栏「退一点」/返回键/顶栏撤销：弹末点，不压 undo、不落盘。 */
    fun undoLastPolylineVertex() {
        if (polylineDraft.isEmpty()) return
        polylineDraft.removeAt(polylineDraft.lastIndex)
        clearPolylineGestureState()
        polylineLastCommitAt = 0L
        polylineLastCommitPoint = null
        if (_currentPrimitive.value is DrawingPrimitive.PolylinePrimitive) _currentPrimitive.value = null
        refreshPolylinePreview()
    }

    /** 实时栏「完成 / 闭合」：直接提交（pushUndo 一次 + add + dirty + autoSave），不进 PendingEdit。 */
    fun finishPolylineDraft(closed: Boolean) {
        if (polylineDraft.size < 2) return
        val actualClosed = closed && polylineDraft.size >= 3
        val norm = PolylineMath.normalize(polylineDraft.toList(), emptyList(), actualClosed) ?: return
        val finalPrimitive = DrawingPrimitive.PolylinePrimitive(
            vertices = norm.vertices,
            bulges = norm.bulges,
            isClosed = norm.isClosed,
            color = _currentColor.value,
            strokeWidth = _currentStrokeWidth.value,
            layerId = _activeLayerId.value,
            lineStyle = _currentLineStyle.value,
            lineScaleFactor = 1f
        )
        pushUndo()
        _primitives.add(finalPrimitive)
        hasUnsavedChanges = true
        autoSave()
        clearPolylineDraft()
    }

    /** 实时栏 ×：取消整条草稿，留在多段线模式；不动 undo/落盘。 */
    fun cancelPolylineDraft() {
        clearPolylineDraft()
    }

    /**
     * 返回键/顶栏返回：草稿非空时 >1 点弹末点、=1 点取消草稿并消费；
     * 草稿为空但选中了顶点时清顶点选中并消费；否则返回 false 走原退出链。
     */
    fun handlePolylineBack(): Boolean {
        if (polylineDraft.isNotEmpty()) {
            if (polylineDraft.size > 1) undoLastPolylineVertex() else cancelPolylineDraft()
            return true
        }
        if (_selectedPolylineVertex.value != null) {
            _selectedPolylineVertex.value = null
            polylineHandleUndoPushed = false
            return true
        }
        return false
    }

    /** 顶点编辑态清理：取消顶点选中并复位拖动撤销去重标记。 */
    fun clearPolylineEditState() {
        _selectedPolylineVertex.value = null
        polylineHandleUndoPushed = false
    }

    /** 选区/图元变化后同步顶点选中：非单选多段线、>50 点或越界时清空。 */
    private fun syncSelectedPolylineVertex() {
        val idx = _selection.value.selectedIndices.singleOrNull()
        val p = idx?.let { _primitives.getOrNull(it) as? DrawingPrimitive.PolylinePrimitive }
        if (p == null || !PolylineDraftRules.showsVertexHandles(p.vertices.size)) {
            _selectedPolylineVertex.value = null
            return
        }
        val cur = _selectedPolylineVertex.value
        if (cur != null && cur !in p.vertices.indices) _selectedPolylineVertex.value = null
    }

    private fun refreshPolylineSelectionAfterEdit() {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        _selection.value = _selection.value.copy(
            bounds = computeSelectionBounds(indices),
            rotation = computeSelectionRotation(indices),
            hideMidpoints = hideMidpointsForSelection(_primitives, indices)
        )
    }

    /** overlay tap 顶点：仅改顶点选中，不改选区、不压 undo。 */
    fun selectPolylineVertex(index: Int) {
        val idx = _selection.value.selectedIndices.singleOrNull()
        val p = idx?.let { _primitives.getOrNull(it) as? DrawingPrimitive.PolylinePrimitive }
        if (p == null || !PolylineDraftRules.showsVertexHandles(p.vertices.size) ||
            index !in p.vertices.indices
        ) {
            _selectedPolylineVertex.value = null
            return
        }
        _selectedPolylineVertex.value = index
    }

    /** 拖动顶点直接写回几何（overlay 回调）：保持样式、一次拖动只压一条 undo，松手 finishSelectionDrag 落盘。 */
    fun updateSelectedPolylinePrimitive(newPoly: DrawingPrimitive.PolylinePrimitive) {
        val idx = _selection.value.selectedIndices.singleOrNull() ?: return
        val cur = _primitives.getOrNull(idx) as? DrawingPrimitive.PolylinePrimitive ?: return
        if (newPoly.vertices.size != cur.vertices.size) return
        if (newPoly.vertices.any { !it.x.isFinite() || !it.y.isFinite() }) return
        val fixed = newPoly.copy(
            color = cur.color,
            strokeWidth = cur.strokeWidth,
            layerId = cur.layerId,
            lineStyle = cur.lineStyle,
            lineScaleFactor = cur.lineScaleFactor
        )
        if (!polylineHandleUndoPushed) {
            pushUndo()
            polylineHandleUndoPushed = true
        }
        _primitives[idx] = fixed
        refreshPolylineSelectionAfterEdit()
        hasUnsavedChanges = true
    }

    /** 段中点「+」：插顶点（直段 lerp t；闭合末段追加到末尾），新顶点自动选中。 */
    fun insertSelectedPolylineVertex(segIndex: Int, t: Float) {
        val idx = _selection.value.selectedIndices.singleOrNull() ?: return
        val cur = _primitives.getOrNull(idx) as? DrawingPrimitive.PolylinePrimitive ?: return
        val updated = PolylineMath.insertVertex(cur, segIndex, t) ?: return
        pushUndo()
        _primitives[idx] = updated
        val newIndex = if (cur.isClosed && segIndex == cur.vertices.size - 1) {
            cur.vertices.size
        } else {
            segIndex + 1
        }
        _selectedPolylineVertex.value = newIndex.takeIf { it in updated.vertices.indices }
        refreshPolylineSelectionAfterEdit()
        hasUnsavedChanges = true
        autoSave()
    }

    /** 实时栏「删点」：删除选中顶点（前后段合并为直段；开放至少保留 2 点）。 */
    fun deleteSelectedPolylineVertex() {
        val idx = _selection.value.selectedIndices.singleOrNull() ?: return
        val cur = _primitives.getOrNull(idx) as? DrawingPrimitive.PolylinePrimitive ?: return
        val sel = _selectedPolylineVertex.value ?: return
        if (sel !in cur.vertices.indices) {
            _selectedPolylineVertex.value = null
            return
        }
        if (cur.vertices.size <= 2) {
            _fillMessage.value = "至少保留两个顶点"
            return
        }
        val updated = PolylineMath.deleteVertex(cur, sel) ?: return
        pushUndo()
        _primitives[idx] = updated
        _selectedPolylineVertex.value = null
        refreshPolylineSelectionAfterEdit()
        hasUnsavedChanges = true
        autoSave()
    }

    /** 实时栏「闭合」chip：切换开/闭（开→闭至少 3 点；闭→开保留顶点）。 */
    fun toggleSelectedPolylineClosed() {
        val idx = _selection.value.selectedIndices.singleOrNull() ?: return
        val cur = _primitives.getOrNull(idx) as? DrawingPrimitive.PolylinePrimitive ?: return
        if (!cur.isClosed && cur.vertices.size < 3) {
            _fillMessage.value = "至少三个顶点才能闭合"
            return
        }
        val updated = PolylineMath.toggleClosed(cur)
        if (updated == cur) return
        pushUndo()
        _primitives[idx] = updated
        syncSelectedPolylineVertex()
        refreshPolylineSelectionAfterEdit()
        hasUnsavedChanges = true
        autoSave()
    }

    // ─── 圆弧工具创建状态机───
    private enum class CircleArcStage { IDLE, ARMED, WAITING_B, EDITING }
    private var circleArcStage: CircleArcStage = CircleArcStage.IDLE
    private var circleArcStart: Point2D? = null
    private var circleArcCurrent: Point2D? = null
    private var circleArcGestureActive: Boolean = false
    private var circleArcGestureDown: Point2D? = null

    /** 清圆弧草稿/预览（保留 stage 由调用方决定）。 */
    private fun clearCircleArcDraft() {
        circleArcStart = null
        circleArcCurrent = null
        circleArcGestureDown = null
        circleArcGestureActive = false
        if (_currentPrimitive.value is DrawingPrimitive.ArcPrimitive) _currentPrimitive.value = null
    }

    /** 按当前工具 + 圆弧开关同步创建态并清草稿；待确认圆弧仍激活时保持 EDITING。 */
    private fun syncCircleArcToolState() {
        clearCircleArcDraft()
        val arcPending = _circleArcMode.value && _currentTool.value == ToolType.CIRCLE &&
            _pendingEdit.value.isActive() && _pendingEdit.value.primitive is DrawingPrimitive.ArcPrimitive
        circleArcStage = when {
            arcPending -> CircleArcStage.EDITING
            _circleArcMode.value && _currentTool.value == ToolType.CIRCLE -> CircleArcStage.ARMED
            else -> CircleArcStage.IDLE
        }
    }

    /** 待确认结束（确认/取消）后同步圆弧状态：圆弧模式连续画弧，回 ARMED 并清草稿。 */
    private fun syncCircleArcAfterPending() {
        clearCircleArcDraft()
        circleArcStage = if (_circleArcMode.value && _currentTool.value == ToolType.CIRCLE) {
            CircleArcStage.ARMED
        } else {
            CircleArcStage.IDLE
        }
    }

    /** 文档/图层级批量变更时清理圆弧草稿；若待确认图形是圆弧则一并丢弃并复位正交会话。 */
    private fun clearCircleArcStateOnDocumentMutation() {
        clearCircleArcDraft()
        // 多段线草稿同样属于文档级临时态：图层操作/清空/换文档等一律丢弃并清吸附池
        clearPolylineDraft()
        clearPolylineEditState()
        val pe = _pendingEdit.value
        if (pe.primitive is DrawingPrimitive.ArcPrimitive) {
            _pendingEdit.value = PendingEdit()
            _orthoPe.axis = -1; _orthoPe.accX = 0f; _orthoPe.accY = 0f
        }
        circleArcStage = if (_circleArcMode.value && _currentTool.value == ToolType.CIRCLE) {
            CircleArcStage.ARMED
        } else {
            CircleArcStage.IDLE
        }
    }

    fun enterTemporaryEraser() {
        // 多段线草稿非空：长按不进入临时橡皮（避免草稿态与 _previousTool 串脏）
        if (polylineDraft.isNotEmpty()) return
        if (_offsetMode.value) cancelOffsetMode()
        if (!_quickEraseEnabled.value) return
        if (_currentTool.value == ToolType.ERASER) return
        // 有待确认图形时不激活临时橡皮擦（主画布与块编辑器两套独立状态都要挡）
        if (_pendingEdit.value.isActive()) return
        if (_blockEditorPendingEdit.value.isActive()) return
        // 数字阵列编辑中不激活（避免擦掉组成员破坏整组重建的索引假设）
        if (_numArrayActive.value) return
        // 临时橡皮擦绕过 setTool：同样先退出 TR/EX 命令态（避免命令态残留）
        if (_trimExtendMode.value != null) cancelTrimExtend()
        _isTemporaryEraser.value = true
        _previousToolBeforeEraser = _currentTool.value
        // 取消当前正在画的基元
        if (_currentPrimitive.value != null) {
            _currentPrimitive.value = null
        }
        // 切临时橡皮前清圆弧草稿并退出圆弧创建态（避免工具条显示橡皮但画布仍在画弧状态）
        clearCircleArcDraft()
        circleArcStage = CircleArcStage.IDLE
        _blockEditorCurrent.value = null
        _currentTool.value = ToolType.ERASER
        // 临时橡皮擦只切工具：擦掉的图元由擦除逻辑清选择；未擦掉任何东西时抬手恢复原工具，
        // 选区保留（避免长按误触把已有选择清空）
        val blockSel = _blockEditorSelection.value
        if (blockSel.isActive) _blockEditorSelection.value = blockSel.copy(isActive = false)
    }

    fun exitTemporaryEraser() {
        if (!_isTemporaryEraser.value) return
        _isTemporaryEraser.value = false
        _currentTool.value = _previousToolBeforeEraser
        // 恢复原工具后按圆弧开关同步创建态（草稿保持为空）
        clearCircleArcDraft()
        circleArcStage = if (_circleArcMode.value && _currentTool.value == ToolType.CIRCLE) {
            CircleArcStage.ARMED
        } else {
            CircleArcStage.IDLE
        }
        syncPolylineToolState()
    }

    // ─── 图块 ─────────────────────────────────────────────
    private val _blockDefs = mutableStateListOf<BlockDef>()
    val blockDefs: List<BlockDef> get() = _blockDefs

    private val _blockDraft = mutableStateOf<BlockDraft?>(null)
    val blockDraft: BlockDraft? get() = _blockDraft.value

    // ─── 块编辑器 ─────────────────────────────────────────
    private val _blockEditorPrimitives = mutableStateListOf<DrawingPrimitive>()
    val blockEditorPrimitives: List<DrawingPrimitive> get() = _blockEditorPrimitives
    private val _blockEditorCurrent = mutableStateOf<DrawingPrimitive?>(null)
    val blockEditorCurrent: DrawingPrimitive? get() = _blockEditorCurrent.value
    private val _blockEditorPendingEdit = mutableStateOf(PendingEdit())
    val blockEditorPendingEdit: PendingEdit get() = _blockEditorPendingEdit.value
    private val _blockEditorSelectedIndex = mutableStateOf(-1)
    val blockEditorSelectedIndex: Int get() = _blockEditorSelectedIndex.value
    /** 块编辑器填充：按下只记落点，松手才计算区域（与主画布 labelPendingStart 同口径，状态独立） */
    private var blockEditorPendingFillStart: Point2D? = null
    private val _editingBlockId = mutableStateOf<String?>(null)
    val editingBlockId: String? get() = _editingBlockId.value
    private val _blockEditorViewScale = mutableFloatStateOf(1f)
    val blockEditorViewScale: Float get() = _blockEditorViewScale.value
    private val _blockEditorViewX = mutableFloatStateOf(0f)
    val blockEditorViewX: Float get() = _blockEditorViewX.value
    private val _blockEditorViewY = mutableFloatStateOf(0f)
    val blockEditorViewY: Float get() = _blockEditorViewY.value
    /** 块编辑器选择框状态：与主画布 _selection 完全独立，供 PostCreationOverlay 显示端点球/变换框。
     *  索引恒为 blockEditorSelectedIndex（单选），bounds 随图元变化重算。 */
    private val _blockEditorSelection = mutableStateOf(SelectionState())
    val blockEditorSelection: SelectionState get() = _blockEditorSelection.value
    private var blockEditorEndpointUndoPushed = false
    /** 块编辑器：一次圆弧手柄拖动会话只压一次撤销（松手由 blockEditorFinishSelectionDrag 复位） */
    private var blockEditorArcHandleUndoPushed = false
    // ── 块编辑器选择变换会话状态（与主画布完全隔离；算法共用 SelectionTransformOps）──
    /** 变换会话快照：首次变换时建立并压一条撤销，松手由 blockEditorFinalizeTransform 烘焙 */
    private var _blockEditorTransformState: SelectionTransformSnapshot? = null
    /** 正交旋转吸附余量（选择态 / 待确认态各一份，避免串扰） */
    private val _blockEditorOrthoFreeRot = RotationSnapState()
    private var _blockEditorOrthoPeFreeRot: Float? = null
    /** 正交平移会话（块编辑器自己的，不碰主画布 _orthoSel） */
    private val _blockEditorOrthoSel = OrthoDragSession()
    /** 块编辑器待确认态专用正交会话，避免与选择移动串扰（对应主画布 _orthoPe） */
    private val _blockEditorOrthoPe = OrthoDragSession()
    /** 矩形中点拖锁边状态 + 被拖手柄跟随位置（PFO 用） */
    private val _blockEditorRectDragLock = RectDragLock()
    private val _blockEditorRectDragHandleWorld = mutableStateOf<Point2D?>(null)
    /** 被拖边中点（世界坐标）；块编辑器 PFO 的 dragHandleWorld */
    val blockEditorRectDragHandleWorld: Point2D? get() = _blockEditorRectDragHandleWorld.value
    /** 本次拖动已直接烘焙角点（矩形中点拖），松手跳过快照回烘焙 */
    private var _blockEditorRectMidpointActive = false
    /** 方向键微调撤销合并窗口（0.7s 内连续微调只记一条撤销） */
    private val _blockEditorNudgeGate = NudgeUndoGate()
    /** 统一清块编辑器选择态：任何改动 _blockEditorPrimitives 索引/清空列表的地方都必须调，
     *  否则残留 selectedIndices 指向已删/已偏移图元，端点球会显示在错直线上并改写错图元。 */
    private fun clearBlockEditorSelection() {
        _blockEditorSelection.value = SelectionState()
        _blockEditorSelectedIndex.value = -1
        blockEditorEndpointUndoPushed = false
        blockEditorArcHandleUndoPushed = false
        // 选择没了，未收尾的变换会话必须一起清（否则下次选中会用旧快照烘焙）
        _blockEditorTransformState = null
        _blockEditorRectMidpointActive = false
        _blockEditorRectDragLock.clear()
        _blockEditorRectDragHandleWorld.value = null
        _blockEditorOrthoFreeRot.reset()
    }
    /** 块编辑器选择态变更后的统一同步：写入选中索引集合 + 选择框/旋转/中点隐藏（支持多选）。 */
    private fun setBlockEditorSelection(indices: Set<Int>) {
        val valid = indices.filter { _blockEditorPrimitives.getOrNull(it) != null }.toSet()
        _blockEditorSelectedIndex.value = valid.singleOrNull() ?: -1
        _blockEditorTransformState = null
        _blockEditorRectMidpointActive = false
        _blockEditorRectDragLock.clear()
        _blockEditorRectDragHandleWorld.value = null
        _blockEditorOrthoFreeRot.reset()
        blockEditorEndpointUndoPushed = false
        blockEditorArcHandleUndoPushed = false
        _blockEditorSelection.value = if (valid.isNotEmpty()) SelectionState(
            selectedIndices = valid,
            bounds = blockEditorSelectionBounds(valid),
            rotation = intrinsicRotationOf(_blockEditorPrimitives, valid),
            // 文字/数字不出中点手柄（与主画布点选口径一致）
            hideMidpoints = BlockEditorSelectionOps.hideMidpointsFor(_blockEditorPrimitives, valid)
        ) else SelectionState()
    }
    private val _blockEditorUndoHistory = mutableListOf<List<DrawingPrimitive>>()
    private val _blockEditorRedoHistory = mutableListOf<List<DrawingPrimitive>>()
    private val _canBlockEditorUndo = mutableStateOf(false)
    val canBlockEditorUndo: Boolean get() = _canBlockEditorUndo.value
    private val _canBlockEditorRedo = mutableStateOf(false)
    val canBlockEditorRedo: Boolean get() = _canBlockEditorRedo.value

    // ─── 字号记忆 ─────────────────────────────────────────
    private var _lastTextFontSize: Float = 40f
    private var _lastNumberFontSize: Float = 30f

    // ─── 选择变换快照 ─────────────────────────────────────
    // 快照结构与主画布/块编辑器共用的 SelectionTransformOps 一致（2026-11-21 抽取）
    private var _transformState: SelectionTransformSnapshot? = null

    // ─── 属性对话框 ─────────────────────────────────────
    private val _showPropertiesDlg = mutableStateOf(false)
    val showPropertiesDlg: Boolean get() = _showPropertiesDlg.value
    fun dismissPropertiesDialog() { _showPropertiesDlg.value = false }
    // Array dialog state (selection array pattern)
    private val _showArrayDlg = mutableStateOf(false)
    val showArrayDlg: Boolean get() = _showArrayDlg.value
    val arrayRows = mutableIntStateOf(2)
    val arrayCols = mutableIntStateOf(2)
    val arrayGapX = mutableFloatStateOf(80f)   // horizontal gap between columns
    val arrayGapY = mutableFloatStateOf(80f)   // vertical gap between rows
    val arrayDirX = mutableIntStateOf(1)       // 1=right, -1=left
    val arrayDirY = mutableIntStateOf(1)       // 1=down, -1=up
    fun dismissArrayDialog() { _showArrayDlg.value = false }
    // Active array mode (ghost preview + handles visible)
    private val _arrayActive = mutableStateOf(false)
    val arrayActive: Boolean get() = _arrayActive.value

    private var hasUnsavedChanges = false
    val isDirty: Boolean get() = hasUnsavedChanges
    private var _documentName = mutableStateOf("未命名")
    val documentName: String get() = _documentName.value
    @Volatile private var _documentFile: java.io.File? = null
    private var _documentParent: java.io.File? = null

    // ═══════════════════════════════════════════════════════
    //  工具选择
    // ═══════════════════════════════════════════════════════

    fun setTool(tool: ToolType) {
        // 阵列模式中不允许切换工具
        if (_arrayActive.value) return
        // 数字阵列编辑中不允许切换工具
        if (_numArrayActive.value) return
        // TR/EX 命令态中切工具：先退出命令态
        if (_trimExtendMode.value != null) cancelTrimExtend()
        // OFFSET 命令态中切工具：先退出命令态
        if (_offsetMode.value) cancelOffsetMode()
        // S（拉伸）命令态中切工具：先退出命令态
        if (_stretchStage.value != null) cancelStretch()
        // 有待确认图形(PFO)时：立即取消 PFO/输入，再切换到新工具
        if (_pendingEdit.value.isActive() && tool != _currentTool.value) {
            cancelPendingEdit()
        }
        // 首次进入填充工具时，填充色默认跟随当前描边色（之后用户自选的不再覆盖）
        if (tool == ToolType.FILL && !_fillColorInit) {
            _fillColor.value = _currentColor.value
            _fillColorInit = true
        }
        // 块编辑器的待确认态是独立变量，切工具时必须一起清，否则进选择工具后
        // 旧的端点球/确认框仍赖在画布上，下一次拖动仍命中它（"怎么拖都不跟手"的成因之一）
        if (_blockEditorPendingEdit.value.isActive() && tool != _currentTool.value) {
            _blockEditorPendingEdit.value = PendingEdit()
            _blockEditorCurrent.value = null
        }
        // 块编辑器填充落点与主画布分开存：切工具时清掉，避免旧落点被下一次抬手误用
        if (tool != _currentTool.value) blockEditorPendingFillStart = null
        // 离开块编辑器选择态时清掉独立选择框
        if (tool != ToolType.SELECT &&
            (_blockEditorSelection.value.selectedIndices.isNotEmpty() || _blockEditorSelection.value.isActive)) {
            clearBlockEditorSelection()
        }
        // 选择变换中切工具 → 先应用变换再切
        if (tool != _currentTool.value && _currentTool.value == ToolType.SELECT && _transformState != null) {
            finalizeSelectionTransform()
        }
        _previousTool.value = _currentTool.value
        _currentTool.value = tool
        _isTemporaryEraser.value = false  // 手动切工具退出临时模式
        // 圆弧创建态：切工具后清草稿并同步（回 CIRCLE+圆弧 → ARMED，否则 IDLE；待确认已在上方取消）
        syncCircleArcToolState()
        // 多段线创建态：切工具必清草稿 + 吸附池
        syncPolylineToolState()
        // 切换工具时清除选择和残留的变换状态
        if (tool != ToolType.SELECT) {
            clearSelection()
        }
        saveSettings()
    }
    /**
     * 工具栏颜色按钮：PFO(待确认/选择)期间实时作用到图形本身，不写图纸级颜色；
     * 无 PFO 时才修改图纸级颜色（退出 PFO 后按钮自动恢复显示图纸级颜色）。
     */
    fun setColor(color: Color) {
        // 待确认(PFO)图形：实时跟随
        val pe = _pendingEdit.value
        val prim = pe.primitive
        if (pe.isActive() && prim != null) {
            _pendingEdit.value = pe.copy(primitive = prim.withColor(color))
            return
        }
        // 选择(PFO)图形：实时调整所有选中图形
        val sel = _selection.value.selectedIndices
        if (sel.isNotEmpty()) {
            pushSelectionAdjustUndo()
            for (i in sel.sortedDescending()) {
                val p = _primitives.getOrNull(i) ?: continue
                _primitives[i] = p.withColor(color)
            }
            autoSave()
            return
        }
        _currentColor.value = color
        saveSettings()
    }
    /**
     * 工具栏线宽滑块：PFO(待确认/选择)期间实时作用到图形本身，不写图纸级线宽；
     * 无 PFO 时才修改图纸级线宽（退出 PFO 后滑块自动恢复显示图纸级线宽）。
     */
    fun setStrokeWidth(w: Float) {
        val v = w.coerceIn(1f, 40f)
        // 待确认(PFO)图形：实时跟随
        val pe = _pendingEdit.value
        val prim = pe.primitive
        if (pe.isActive() && prim != null) {
            val updated = shapeWithStrokeWidth(prim, v)
            if (updated != null) { _pendingEdit.value = pe.copy(primitive = updated); return }
        }
        // 选择(PFO)图形：实时调整所有选中图形
        val sel = _selection.value.selectedIndices
        if (sel.isNotEmpty()) {
            pushSelectionAdjustUndo()
            var changed = false
            for (i in sel.sortedDescending()) {
                val p = _primitives.getOrNull(i) ?: continue
                val updated = shapeWithStrokeWidth(p, v) ?: continue
                _primitives[i] = updated; changed = true
            }
            if (changed) autoSave()
            return
        }
        _currentStrokeWidth.value = v
        saveSettings()
    }

    /** 形状类图形支持线宽；块引用也支持（=块内容整体线宽基准，见 blockLineWidthScale）。数字/文字/区间不跟随 */
    private fun shapeWithStrokeWidth(p: DrawingPrimitive, w: Float): DrawingPrimitive? = when (p) {
        is DrawingPrimitive.FreehandPath -> p.copy(strokeWidth = w)
        is DrawingPrimitive.RectanglePrimitive -> p.copy(strokeWidth = w)
        is DrawingPrimitive.CirclePrimitive -> p.copy(strokeWidth = w)
        is DrawingPrimitive.LinePrimitive -> p.copy(strokeWidth = w)
        is DrawingPrimitive.ArcPrimitive -> p.copy(strokeWidth = w)
        is DrawingPrimitive.PolylinePrimitive -> p.copy(strokeWidth = w)
        is DrawingPrimitive.BlockRefPrimitive -> p.copy(strokeWidth = w)
        else -> null
    }

    /** 滑块连续拖动时每次 PFO 会话只压入一次撤销快照（参照橡皮擦的去重模式） */
    private var selectionAdjustUndoPushed = false
    private fun pushSelectionAdjustUndo() {
        if (!selectionAdjustUndoPushed) { pushUndo(); selectionAdjustUndoPushed = true }
    }

    /** 工具栏线宽滑块的显示值：待确认=该图形线宽；单选=该图形线宽；多选=最宽线宽；否则=图纸级线宽 */
    val toolbarStrokeWidth: Float
        get() {
            val pe = _pendingEdit.value
            if (pe.isActive()) {
                when (val p = pe.primitive) {
                    is DrawingPrimitive.FreehandPath -> return p.strokeWidth
                    is DrawingPrimitive.RectanglePrimitive -> return p.strokeWidth
                    is DrawingPrimitive.CirclePrimitive -> return p.strokeWidth
                    is DrawingPrimitive.LinePrimitive -> return p.strokeWidth
                    is DrawingPrimitive.ArcPrimitive -> return p.strokeWidth
                    is DrawingPrimitive.PolylinePrimitive -> return p.strokeWidth
                    is DrawingPrimitive.BlockRefPrimitive -> return p.strokeWidth
                    else -> {}
                }
            }
            val sel = _selection.value.selectedIndices
            if (sel.isNotEmpty()) {
                var maxW = -1f
                for (i in sel) {
                    when (val p = _primitives.getOrNull(i)) {
                        is DrawingPrimitive.FreehandPath -> maxW = maxOf(maxW, p.strokeWidth)
                        is DrawingPrimitive.RectanglePrimitive -> maxW = maxOf(maxW, p.strokeWidth)
                        is DrawingPrimitive.CirclePrimitive -> maxW = maxOf(maxW, p.strokeWidth)
                        is DrawingPrimitive.LinePrimitive -> maxW = maxOf(maxW, p.strokeWidth)
                        is DrawingPrimitive.ArcPrimitive -> maxW = maxOf(maxW, p.strokeWidth)
                        is DrawingPrimitive.PolylinePrimitive -> maxW = maxOf(maxW, p.strokeWidth)
                        is DrawingPrimitive.BlockRefPrimitive -> maxW = maxOf(maxW, p.strokeWidth)
                        else -> {}
                    }
                }
                if (maxW > 0f) return maxW
            }
            return _currentStrokeWidth.value
        }

    /** 工具栏颜色按钮的显示值：待确认=该图形颜色；选择=首个选中图形颜色；否则=图纸级颜色 */
    val toolbarColor: Color
        get() {
            val pe = _pendingEdit.value
            if (pe.isActive()) pe.primitive?.let { return it.color }
            val sel = _selection.value.selectedIndices
            if (sel.isNotEmpty()) {
                sel.minOrNull()?.let { idx -> _primitives.getOrNull(idx)?.let { return it.color } }
            }
            return _currentColor.value
        }
    // 只换线型，保留已调好的虚线间隔（dash/gap 由工具栏“比例”旁的面板单独调）
    fun setLineStyle(style: LineStyle) {
        _currentLineStyle.value = _currentLineStyle.value.copy(type = style.type)
        saveSettings()
    }
    fun setActiveLayer(id: Int) {
        if (_offsetMode.value) cancelOffsetMode()
        val target = _layers.find { it.id == id } ?: return
        if (!target.isVisible) return  // 隐藏层不能设为活动层，避免盲画/盲擦
        if (id != _activeLayerId.value) clearPolylineDraft()
        _activeLayerId.value = id
    }
    fun setGlobalLineScale(s: Float) { _globalLineScale.value = s.coerceIn(0.25f, 4f); saveSettings() }
    fun setEraserRadius(displayR: Float) { _eraserRadius.value = (displayR * 10f).coerceIn(50f, 1000f); saveSettings() }
    fun toggleConstraint() { _constraintEnabled.value = !_constraintEnabled.value; saveSettings() }
    fun toggleSnap() { _snapEnabled.value = !_snapEnabled.value; saveSettings() }
    fun setPendingTextContent(text: String) { _pendingTextContent.value = text }

    fun setNumberLabelStart(value: Int) {
        _numberLabel.value = _numberLabel.value.copy(startFrom = value, currentValue = value)
    }
    fun setNumberFontSize(size: Float) {
        _numberLabel.value = _numberLabel.value.copy(fontSize = size.coerceIn(1f, FONT_WORLD_MAX_ABS))
    }
    fun updateNumberLabelValue(newValue: Int) {
        _numberLabel.value = _numberLabel.value.copy(currentValue = newValue)
    }
    fun getLastTextFontSize(): Float = _lastTextFontSize
    fun getLastNumberFontSize(): Float = _lastNumberFontSize
    /** 文字工具栏字号滑块（无 pending 时）：范围按当前视图缩放折算 */
    fun setLastTextFontSize(size: Float) {
        _lastTextFontSize = size.coerceIn(1f, FONT_WORLD_MAX_ABS); saveSettings()
    }

    // Persisted text orientation
    private val _textHorizontalOnly = mutableStateOf(false)
    val textHorizontalOnly: Boolean get() = _textHorizontalOnly.value
    fun toggleTextOrientation() {
        _textHorizontalOnly.value = !_textHorizontalOnly.value
        saveSettings()
    }
    /** 文字对话框确定时显式设置方向（true=横向） */
    fun setTextOrientation(horizontalOnly: Boolean) {
        _textHorizontalOnly.value = horizontalOnly
        saveSettings()
    }

    // ─── 区间数字 ─────────────────────────────────────────
    fun setRangeValues(start: Int, end: Int) {
        _rangeLabel.value = _rangeLabel.value.copy(startValue = start, endValue = end)
    }
    fun setRangeStart(value: Int) {
        _rangeLabel.value = _rangeLabel.value.copy(startValue = value)
    }
    fun setRangeEnd(value: Int) {
        _rangeLabel.value = _rangeLabel.value.copy(endValue = value)
    }
    fun setRangeFontSize(size: Float) {
        _rangeLabel.value = _rangeLabel.value.copy(fontSize = size.coerceIn(1f, FONT_WORLD_MAX_ABS))
    }
    fun toggleRangeOrientation() {
        _rangeLabel.value = _rangeLabel.value.copy(horizontalOnly = !_rangeLabel.value.horizontalOnly)
    }
    fun toggleRangeReversed() {
        val pe = _pendingEdit.value
        if (pe.isActive() && pe.primitive is DrawingPrimitive.RangeLabelPrimitive) {
            val p = pe.primitive as DrawingPrimitive.RangeLabelPrimitive
            _pendingEdit.value = pe.copy(primitive = p.copy(reversed = !p.reversed))
        }
        _rangeLabel.value = _rangeLabel.value.copy(reversed = !_rangeLabel.value.reversed)
    }
    fun setRangeArrowSpan(span: Float) {
        _rangeLabel.value = _rangeLabel.value.copy(arrowSpan = span)
        docDefaultArrowSpan = span
        saveSettings()
    }

    // ─── 数字阵列 ─────────────────────────────────────────
    /** 松手后在 [start] 生成整组普通数字并进入编辑模式（创建只推一次撤销快照） */
    private fun startNumArray(start: Point2D) {
        val na = _numArrayLabel.value
        numArrayBaseX = start.x; numArrayBaseY = start.y
        pushUndo()
        val first = _primitives.size
        buildNumArrayPrimitives(na).forEach { _primitives.add(it) }
        numArrayIndices = (first until _primitives.size).toList()
        _numArrayActive.value = true
        hasUnsavedChanges = true
    }

    /** 按状态构建一组数字基元（竖屏正立、横屏转 90° 保持"朝下"可读，步长 1，start>end 时倒序；沿 rotationDeg 方向排列） */
    private fun buildNumArrayPrimitives(na: NumArrayLabel): List<DrawingPrimitive.NumberLabelPrimitive> {
        val step = if (na.endValue >= na.startValue) 1 else -1
        val count = abs(na.endValue - na.startValue) + 1
        val rad = Math.toRadians(na.rotationDeg.toDouble())
        val cosA = kotlin.math.cos(rad).toFloat()
        val sinA = kotlin.math.sin(rad).toFloat()
        return (0 until count).map { i ->
            DrawingPrimitive.NumberLabelPrimitive(
                value = na.startValue + step * i,
                x = numArrayBaseX + cosA * na.gap * i, y = numArrayBaseY + sinA * na.gap * i,
                fontSize = clampFontSizeForNewPrimitive(na.fontSize, _canvasScale.value),
                color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = _activeLayerId.value,
                horizontalOnly = true, circled = na.circled,
                rotation = if (_isLandscape.value) (Math.PI / 2).toFloat() else 0f
            )
        }
    }

    /** 编辑中调整参数：整组删旧建新（索引连续成块，不再推撤销快照） */
    private fun regenerateNumArray() {
        if (!_numArrayActive.value || numArrayIndices.isEmpty()) return
        val first = numArrayIndices.first()
        repeat(numArrayIndices.size) { _primitives.removeAt(first) }
        buildNumArrayPrimitives(_numArrayLabel.value).forEach { _primitives.add(it) }
        numArrayIndices = (first until _primitives.size).toList()
        hasUnsavedChanges = true
    }

    fun setNumArrayValues(start: Int, end: Int) {
        _numArrayLabel.value = _numArrayLabel.value.copy(startValue = start, endValue = end)
        if (_numArrayActive.value) regenerateNumArray()
    }
    fun setNumArrayFontSize(size: Float) {
        _numArrayLabel.value = _numArrayLabel.value.copy(fontSize = size.coerceIn(1f, FONT_WORLD_MAX_ABS))
        if (_numArrayActive.value) regenerateNumArray()
    }
    fun setNumArrayGap(gap: Float) {
        _numArrayLabel.value = _numArrayLabel.value.copy(gap = gap.coerceIn(20f, 10000f))
        if (_numArrayActive.value) regenerateNumArray()
    }
    /** 竖向排列开关（对话框用）：在 0°（横向）与 90°（竖向）之间切换 */
    fun toggleNumArrayLayout() {
        val cur = _numArrayLabel.value.rotationDeg % 180f
        val newDeg = if (cur < 45f || cur > 135f) 90f else 0f
        _numArrayLabel.value = _numArrayLabel.value.copy(rotationDeg = newDeg)
        if (_numArrayActive.value) regenerateNumArray()
    }

    // ── 首数字拖动（移动整个阵列；正交开启时锁轴） ──
    private var numArrayDragAxis: Int? = null      // null=未定 / 0=水平 / 1=垂直
    private var numArrayDragUndoPushed = false

    fun beginNumArrayDrag() {
        numArrayDragAxis = null
        numArrayDragUndoPushed = false
    }

    /** 拖动首数字：世界增量平移阵列基点（正交开启时锁定主轴；连续拖动合并为一次 undo、延迟保存） */
    fun moveNumArray(dx: Float, dy: Float) {
        if (!_numArrayActive.value) return
        var ddx = dx; var ddy = dy
        if (_orthoMode.value) {
            if (numArrayDragAxis == null && (dx != 0f || dy != 0f)) {
                numArrayDragAxis = if (abs(dx) >= abs(dy)) 0 else 1
            }
            when (numArrayDragAxis) {
                0 -> ddy = 0f
                1 -> ddx = 0f
            }
        }
        if (ddx == 0f && ddy == 0f) return
        if (!numArrayDragUndoPushed) { pushUndo(); numArrayDragUndoPushed = true }
        numArrayBaseX += ddx
        numArrayBaseY += ddy
        regenerateNumArray()
        _sliderSaveJob?.cancel()
        _sliderSaveJob = viewModelScope.launch {
            kotlinx.coroutines.delay(700L)
            autoSave()
        }
    }

    fun endNumArrayDrag() {
        numArrayDragAxis = null
    }

    /** 方向手柄拖动：以首数字为圆心 360° 旋转（正交开启时吸附 45° 档），角度实时写入排列方向 */
    fun setNumArrayRotation(deg: Float) {
        var norm = ((deg % 360f) + 360f) % 360f
        if (_orthoMode.value) norm = (Math.round(norm / 45f) * 45f) % 360f
        if (abs(_numArrayLabel.value.rotationDeg - norm) < 0.5f) return
        _numArrayLabel.value = _numArrayLabel.value.copy(rotationDeg = norm)
        if (_numArrayActive.value) regenerateNumArray()
    }
    fun toggleNumArrayCircled() {
        _numArrayLabel.value = _numArrayLabel.value.copy(circled = !_numArrayLabel.value.circled)
        if (_numArrayActive.value) regenerateNumArray()
    }

    /** 确认：整组数字定稿为普通数字；首数字自动递增方便连续放下一组 */
    fun confirmNumArray() {
        if (!_numArrayActive.value) return
        val na = _numArrayLabel.value
        val span = na.endValue - na.startValue
        val newStart = na.endValue + (if (span >= 0) 1 else -1)
        _numArrayLabel.value = na.copy(startValue = newStart, endValue = newStart + span)
        _numArrayActive.value = false
        numArrayIndices = emptyList()
        saveSettings()
        autoSave()
    }

    /** 取消：回滚创建时的撤销快照，一次撤掉整组 */
    fun cancelNumArray() {
        if (!_numArrayActive.value) return
        _numArrayActive.value = false
        numArrayIndices = emptyList()
        undo()
    }

    fun toggleHorizontalText() {
        val pe = _pendingEdit.value
        if (pe.isActive()) {
            val prim = pe.primitive
            when (prim) {
                is DrawingPrimitive.TextPrimitive -> {
                    val newHoriz = !prim.horizontalOnly
                    val newRot = if (newHoriz) 0f else (Math.PI / 2).toFloat()
                    _pendingEdit.value = pe.copy(
                        primitive = prim.copy(horizontalOnly = newHoriz, rotation = newRot),
                        bounds = swapBounds(pe.bounds))
                    _textHorizontalOnly.value = newHoriz
                }
                is DrawingPrimitive.NumberLabelPrimitive -> {
                    val newHoriz = !prim.horizontalOnly
                    val newRot = if (newHoriz) 0f else (Math.PI / 2).toFloat()
                    _pendingEdit.value = pe.copy(
                        primitive = prim.copy(horizontalOnly = newHoriz, rotation = newRot),
                        bounds = swapBounds(pe.bounds))
                    _numberLabel.value = _numberLabel.value.copy(horizontalOnly = newHoriz)
                }
                is DrawingPrimitive.RangeLabelPrimitive -> {
                    val newHoriz = !prim.horizontalOnly
                    val newRot = if (newHoriz) 0f else (Math.PI / 2).toFloat()
                    _pendingEdit.value = pe.copy(
                        primitive = prim.copy(horizontalOnly = newHoriz, rotation = newRot),
                        bounds = swapBounds(pe.bounds))
                    _rangeLabel.value = _rangeLabel.value.copy(horizontalOnly = newHoriz)
                }
                else -> {}
            }
        } else {
            when (_currentTool.value) {
                ToolType.RANGE ->
                    _rangeLabel.value = _rangeLabel.value.copy(horizontalOnly = !_rangeLabel.value.horizontalOnly)
                ToolType.TEXT -> {
                    _textHorizontalOnly.value = !_textHorizontalOnly.value
                    saveSettings()
                }
                else ->
                    _numberLabel.value = _numberLabel.value.copy(horizontalOnly = !_numberLabel.value.horizontalOnly)
            }
        }
    }

    /** 数字外圈开关：pending 激活时同步刷新预览和工具状态 */
    fun toggleNumberCircled() {
        val pe = _pendingEdit.value
        val prim = pe.primitive
        if (pe.isActive() && prim is DrawingPrimitive.NumberLabelPrimitive) {
            val newCircled = !prim.circled
            _pendingEdit.value = pe.copy(primitive = prim.copy(circled = newCircled))
            _numberLabel.value = _numberLabel.value.copy(circled = newCircled)
        } else {
            _numberLabel.value = _numberLabel.value.copy(circled = !_numberLabel.value.circled)
        }
    }

    /** Swap bounding box width/height around center (for orientation toggle) */
    private fun swapBounds(bounds: Bounds?): Bounds? {
        if (bounds == null) return null
        val bw = bounds.maxX - bounds.minX
        val bh = bounds.maxY - bounds.minY
        val cx = (bounds.minX + bounds.maxX) / 2f
        val cy = (bounds.minY + bounds.maxY) / 2f
        return Bounds(cx - bh / 2f, cy - bw / 2f, cx + bh / 2f, cy + bw / 2f)
    }

    // ═══════════════════════════════════════════════════════
    //  画布视口变换
    // ═══════════════════════════════════════════════════════

    fun transformCanvas(zoom: Float, centroid: Offset, pan: Offset) {
        val oldScale = _canvasScale.value
        if (oldScale <= 0f) return
        val newScale = (oldScale * zoom).coerceIn(CANVAS_SCALE_MIN, CANVAS_SCALE_MAX)
        if (zoom != 1f) {
            val ratio = newScale / oldScale
            _canvasOffsetX.value = centroid.x - (centroid.x - _canvasOffsetX.value) * ratio
            _canvasOffsetY.value = centroid.y - (centroid.y - _canvasOffsetY.value) * ratio
        }
        _canvasOffsetX.value += pan.x
        _canvasOffsetY.value += pan.y
        _canvasScale.value = newScale
        // 草稿期缩放：阈值每帧按新 canvasScale 现算；跨越手绘抽稀 2^n 档时丢弃吸附池，下次按下重建
        if (polylineSnapPool != null && polylineGapBucketFor(newScale) != polylineSnapBucket) {
            clearPolylineSnapPool()
        }
    }

    fun transformBlockEditorCanvas(zoom: Float, centroid: Offset, pan: Offset) {
        val oldScale = _blockEditorViewScale.value
        if (oldScale <= 0f) return
        val newScale = (oldScale * zoom).coerceIn(CANVAS_SCALE_MIN, CANVAS_SCALE_MAX)
        if (zoom != 1f) {
            val ratio = newScale / oldScale
            _blockEditorViewX.value = centroid.x - (centroid.x - _blockEditorViewX.value) * ratio
            _blockEditorViewY.value = centroid.y - (centroid.y - _blockEditorViewY.value) * ratio
        }
        _blockEditorViewX.value += pan.x
        _blockEditorViewY.value += pan.y
        _blockEditorViewScale.value = newScale
    }

    fun fitToScreen(screenWidth: Float, screenHeight: Float) {
        if (_primitives.isEmpty() && _pendingEdit.value.primitive == null) {
            _canvasScale.value = 1f; _canvasOffsetX.value = 0f; _canvasOffsetY.value = 0f; return
        }
        val allPrimitives = _primitives.toList()
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in allPrimitives) {
            val b = p.computeBounds(boundsMeasurePaint) ?: continue
            minX = minOf(minX, b[0], b[2]); minY = minOf(minY, b[1], b[3])
            maxX = maxOf(maxX, b[0], b[2]); maxY = maxOf(maxY, b[1], b[3])
        }
        _pendingEdit.value.primitive?.let { p ->
            val b = p.computeBounds(boundsMeasurePaint) ?: return@let
            minX = minOf(minX, b[0], b[2]); minY = minOf(minY, b[1], b[3])
            maxX = maxOf(maxX, b[0], b[2]); maxY = maxOf(maxY, b[1], b[3])
        }
        if (minX == Float.MAX_VALUE) return
        val pad = 50f; minX -= pad; minY -= pad; maxX += pad; maxY += pad
        val cw = maxX - minX; val ch = maxY - minY
        if (cw <= 0f || ch <= 0f) return
        val sp = 40f; val aw = screenWidth - 2f * sp; val ah = screenHeight - 2f * sp
        if (aw <= 0f || ah <= 0f) return
        val ns = minOf(aw / cw, ah / ch).coerceIn(CANVAS_SCALE_MIN, CANVAS_SCALE_MAX)
        val cx = (minX + maxX) / 2f; val cy = (minY + maxY) / 2f
        val scx = screenWidth / 2f; val scy = screenHeight / 2f
        _canvasScale.value = ns; _canvasOffsetX.value = scx - cx * ns; _canvasOffsetY.value = scy - cy * ns
    }

    /** 搜索命中定位：文字居中 + 缩放到可读字号，并选中对应主画布图元（块内文字选中其 BlockRef）。 */
    fun focusTextHit(hit: TextHit, screenW: Float, screenH: Float) {
        if (screenW <= 0f || screenH <= 0f) return
        if (_primitives.getOrNull(hit.primitiveIndex) == null) return
        val s = CanvasTextSearch.focusScale(hit, screenW, screenH)
        val (ox, oy) = CanvasTextSearch.focusOffset(hit, s, screenW, screenH)
        _canvasScale.value = s
        _canvasOffsetX.value = ox
        _canvasOffsetY.value = oy
        val indices = setOf(hit.primitiveIndex)
        _selection.value = SelectionState(
            selectedIndices = indices,
            bounds = computeSelectionBounds(indices),
            rotation = computeSelectionRotation(indices),
            hideMidpoints = hit.hideMidpoints
        )
    }

    // ═══════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════
    //  填充区域：点选闭合图形 → 布尔运算 → 生成填充图元
    // ═══════════════════════════════════════════════════════

    private val _fillColor = mutableStateOf(Color.Black)
    val fillColor: Color get() = _fillColor.value
    private var _fillColorInit = false

    private val _fillMessage = mutableStateOf<String?>(null)
    val fillMessage: String? get() = _fillMessage.value
    fun consumeFillMessage() { _fillMessage.value = null }

    /** 最近一次 DXF 导出的告警条数（如填充轮廓环点数不足被跳过），导出成功后提示用 */
    private val _lastExportWarnings = mutableStateOf(0)
    val lastExportWarnings: Int get() = _lastExportWarnings.value

    fun setFillColor(c: Color) { _fillColor.value = c; _fillColorInit = true }

    /** 闭合图元的「点在内部」判定；非闭合图元（线/文字/块）与填充本身返回 null（填充区域只参与合并，不作为再次填充的源） */
    private fun closedPrimitiveContains(p: DrawingPrimitive, x: Float, y: Float): Boolean? = when (p) {
        is DrawingPrimitive.RectanglePrimitive -> {
            val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
            val cx = (xs.min() + xs.max()) / 2f; val cy = (ys.min() + ys.max()) / 2f
            val hw = (xs.max() - xs.min()) / 2f; val hh = (ys.max() - ys.min()) / 2f
            if (hw < 0.5f || hh < 0.5f) null else {
                val dx = x - cx; val dy = y - cy
                val cr = cos(-p.rotation.toDouble()).toFloat(); val sr = sin(-p.rotation.toDouble()).toFloat()
                val lx = dx * cr - dy * sr; val ly = dx * sr + dy * cr
                abs(lx) <= hw && abs(ly) <= hh
            }
        }
        is DrawingPrimitive.CirclePrimitive -> {
            val rx = p.radiusX; val ry = p.radiusY
            if (rx < 0.5f || ry < 0.5f) null else {
                val dx = x - p.centerX; val dy = y - p.centerY
                val cr = cos(-p.rotation.toDouble()).toFloat(); val sr = sin(-p.rotation.toDouble()).toFloat()
                val lx = dx * cr - dy * sr; val ly = dx * sr + dy * cr
                (lx * lx) / (rx * rx) + (ly * ly) / (ry * ry) <= 1f
            }
        }
        is DrawingPrimitive.FreehandPath ->
            if (!isClosedFreehandPath(p)) null else polygonContains(p.points, x, y)
        is DrawingPrimitive.PolylinePrimitive ->
            if (p.isClosed && p.vertices.size >= 3) PolylineMath.pointInPolygon(p, x, y) else null
        is DrawingPrimitive.ArcPrimitive -> null
        else -> null
    }

    private fun polygonContains(ring: List<Point2D>, x: Float, y: Float): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val xi = ring[i].x; val yi = ring[i].y
            val xj = ring[j].x; val yj = ring[j].y
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** 闭合图元 → 世界坐标路径（与画布渲染同一几何：矩形绕中心旋转、椭圆带 rotation） */
    private fun closedPrimitivePath(p: DrawingPrimitive): android.graphics.Path? = when (p) {
        is DrawingPrimitive.RectanglePrimitive -> {
            val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
            val cx = (xs.min() + xs.max()) / 2f; val cy = (ys.min() + ys.max()) / 2f
            val hw = (xs.max() - xs.min()) / 2f; val hh = (ys.max() - ys.min()) / 2f
            if (hw < 0.5f || hh < 0.5f) null else android.graphics.Path().apply {
                val cr = cos(p.rotation.toDouble()).toFloat(); val sr = sin(p.rotation.toDouble()).toFloat()
                val pts = listOf(-hw to -hh, hw to -hh, hw to hh, -hw to hh)
                    .map { (lx, ly) -> Point2D(cx + lx * cr - ly * sr, cy + lx * sr + ly * cr) }
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until 4) lineTo(pts[i].x, pts[i].y)
                close()
            }
        }
        is DrawingPrimitive.CirclePrimitive -> {
            val rx = p.radiusX; val ry = p.radiusY
            if (rx < 0.5f || ry < 0.5f) null else android.graphics.Path().apply {
                // 用显式三次贝塞尔构造椭圆（不再 addOval conic + Matrix），并集输入统一为直线/三次曲线
                val outline = ellipseCubicOutline(p.centerX, p.centerY, rx, ry, p.rotation)
                moveTo(outline.start.x, outline.start.y)
                for (seg in outline.segments) {
                    cubicTo(seg.c1.x, seg.c1.y, seg.c2.x, seg.c2.y, seg.end.x, seg.end.y)
                }
                close()
            }
        }
        is DrawingPrimitive.FreehandPath -> {
            if (!isClosedFreehandPath(p)) null else android.graphics.Path().apply {
                moveTo(p.points[0].x, p.points[0].y)
                for (i in 1 until p.points.size) lineTo(p.points[i].x, p.points[i].y)
                close()
            }
        }
        is DrawingPrimitive.FillRegionPrimitive -> {
            // 填充区域由若干闭合环（外环 + 孔洞）按奇偶规则组成；并集运算直接用同一填充规则
            val rings = p.contours.filter { it.size >= 3 }
            if (rings.isEmpty()) null else android.graphics.Path().apply {
                fillType = android.graphics.Path.FillType.EVEN_ODD
                for (ring in rings) {
                    moveTo(ring[0].x, ring[0].y)
                    for (i in 1 until ring.size) lineTo(ring[i].x, ring[i].y)
                    close()
                }
            }
        }
        is DrawingPrimitive.PolylinePrimitive -> {
            if (!p.isClosed || p.vertices.size < 3) null else {
                val samples = PolylineMath.outlineSamples(p)
                if (samples.size < 3) null else android.graphics.Path().apply {
                    moveTo(samples[0].x, samples[0].y)
                    for (i in 1 until samples.size) lineTo(samples[i].x, samples[i].y)
                    close()
                }
            }
        }
        is DrawingPrimitive.ArcPrimitive -> null
        else -> null
    }

    /** 路径 → 轮廓环点列（每个 contour 一圈，采样密度按周长自适应，最多约 400 点/环） */
    private fun pathToContours(path: android.graphics.Path): List<List<Point2D>> {
        val pm = android.graphics.PathMeasure(path, false)
        val out = ArrayList<List<Point2D>>()
        do {
            val len = pm.length
            if (len >= 2f) {
                val step = maxOf(1f, len / 400f)
                val pts = ArrayList<Point2D>()
                val pos = FloatArray(2)
                var d = 0f
                while (d < len) {
                    pm.getPosTan(d, pos, null)
                    pts.add(Point2D(pos[0], pos[1]))
                    d += step
                }
                if (pts.size >= 3) out.add(pts)
            }
        } while (pm.nextContour())
        return out
    }

    /**
     * 路径 → 每条轮廓的精确几何：逐段读取 moveTo / lineTo / quadraticTo / cubicTo / close，
     * 这里只做「路径指令 → 轮廓段」的映射，几何处理都在 outlineToContour（纯函数，有 JVM 单测）。
     * 并集的输入只有直线与三次曲线（椭圆由 closedPrimitivePath 写成 4 段三次曲线）；迭代器默认把 conic 细分成二次曲线，
     * 万一仍读到 conic、或逐段读取不可用，返回 null 由调用方走采样式兜底。
     */
    private fun pathToOutlines(path: android.graphics.Path): List<PathOutline>? {
        val outlines = ArrayList<PathOutline>()
        var start: Point2D? = null
        var current = Point2D(0f, 0f)
        var pieces = ArrayList<OutlinePiece>()
        fun flush() {
            val s = start ?: return
            if (pieces.isNotEmpty()) {
                outlines.add(PathOutline(s, pieces))
                pieces = ArrayList()
            }
            start = null
        }
        return try {
            val iterator = AndroidPath(path).iterator()
            val pts = FloatArray(8)
            while (iterator.hasNext()) {
                when (iterator.next(pts, 0)) {
                    PathSegment.Type.Move -> {
                        flush()
                        val p = Point2D(pts[0], pts[1])
                        start = p
                        current = p
                    }
                    PathSegment.Type.Line -> {
                        val end = Point2D(pts[0], pts[1])
                        pieces.add(OutlinePiece.Line(end))
                        current = end
                    }
                    PathSegment.Type.Quadratic -> {
                        val end = Point2D(pts[2], pts[3])
                        pieces.add(OutlinePiece.Quadratic(Point2D(pts[0], pts[1]), end))
                        current = end
                    }
                    PathSegment.Type.Conic -> {
                        warnExactOutlineUnused("读到未细分的 conic 段")
                        return null
                    }
                    PathSegment.Type.Cubic -> {
                        val end = Point2D(pts[4], pts[5])
                        pieces.add(
                            OutlinePiece.Curve(CubicSegment(Point2D(pts[0], pts[1]), Point2D(pts[2], pts[3]), end))
                        )
                        current = end
                    }
                    PathSegment.Type.Close -> flush()
                    PathSegment.Type.Done -> break
                }
            }
            flush()
            outlines
        } catch (e: Exception) {
            warnExactOutlineUnused(e.toString())
            null
        } catch (e: LinkageError) {
            // 逐段读取依赖的原生库（API 34 以下的实现）在个别系统上加载失败：合并不受影响，走采样式兜底
            warnExactOutlineUnused(e.toString())
            null
        }
    }

    /** 精确读取的结果没被采用、退回采样式还原时留一条日志：真机复核时能确认合并结果走的是哪条路径。 */
    private fun warnExactOutlineUnused(reason: String) {
        android.util.Log.w("ShapeMerge", "合并：精确读取并集路径未采用，改用采样式还原（$reason）")
    }

    /**
     * 填充工具落下点：取「包含该点的闭合图形」求交，再挖掉「不含该点但与区域重叠」的图形。
     * 两个圆相交时：点中间→交集，点侧边→月牙，点外面→提示无闭合图形。
     */
    private fun fillRegionAt(pt: Point2D) {
        val visible = _primitives.filter { isEditLayerVisible(it.layerId) }
        val res = computeFillRegion(visible, pt)
        val err = res.error
        if (err != null) { _fillMessage.value = err; return }
        if (_selection.value.selectedIndices.isNotEmpty()) clearSelection()
        pushUndo()
        // 所有填充块都排在线条之前（先画），但新填充必须盖在旧填充之上：
        // 同一图层按数组顺序绘制（下标小的先画），固定插 0 会让旧填充后画反盖住新颜色，
        // 所以插到最后一个已有填充之后；没有填充时仍插 0，保持不透明色块在所有线条下面。
        insertFillRegionAfterLastFill(_primitives, res.contours, _fillColor.value, _activeLayerId.value)
        autoSave()
        _fillMessage.value = null
    }

    /** 填充区域几何计算：闭合图形布尔运算得出轮廓环（奇偶规则），失败时带提示文案。 */
    private data class FillRegionComputation(val contours: List<List<Point2D>>, val error: String?)

    private fun computeFillRegion(primitives: List<DrawingPrimitive>, pt: Point2D): FillRegionComputation {
        val containing = ArrayList<DrawingPrimitive>()
        val excluding = ArrayList<DrawingPrimitive>()
        for (p in primitives) {
            val inside = closedPrimitiveContains(p, pt.x, pt.y) ?: continue
            if (inside) containing.add(p) else excluding.add(p)
        }
        if (containing.isEmpty()) return FillRegionComputation(emptyList(), "此处没有闭合图形")

        var acc: android.graphics.Path? = null
        for (p in containing) {
            val pp = closedPrimitivePath(p) ?: continue
            if (acc == null) acc = android.graphics.Path(pp)
            else {
                val next = android.graphics.Path(acc)
                if (!next.op(pp, android.graphics.Path.Op.INTERSECT)) {
                    return FillRegionComputation(emptyList(), "此处没有可填充区域")
                }
                acc = next
            }
        }
        var region = acc ?: return FillRegionComputation(emptyList(), "此处没有闭合图形")

        for (p in excluding) {
            val pp = closedPrimitivePath(p) ?: continue
            val rb = android.graphics.RectF().also { region.computeBounds(it, true) }
            val bb = android.graphics.RectF().also { pp.computeBounds(it, true) }
            if (!android.graphics.RectF.intersects(rb, bb)) continue
            val next = android.graphics.Path(region)
            next.op(pp, android.graphics.Path.Op.DIFFERENCE)
            val nb = android.graphics.RectF().also { next.computeBounds(it, true) }
            if (nb.isEmpty) continue   // 差集把区域挖空（数值退化）：保留原区域
            region = next
        }

        val contours = pathToContours(region)
        if (contours.isEmpty()) return FillRegionComputation(emptyList(), "此处没有可填充区域")
        return FillRegionComputation(contours, null)
    }

    /** 把新填充插在最后一个已有填充之后（无填充插 0），保持填充在下层且新填充压旧填充。 */
    private fun insertFillRegionAfterLastFill(
        list: MutableList<DrawingPrimitive>,
        contours: List<List<Point2D>>,
        color: Color,
        layerId: Int,
    ) {
        var lastFillIndex = -1
        for (i in list.indices) {
            if (list[i] is DrawingPrimitive.FillRegionPrimitive) lastFillIndex = i
        }
        list.add(lastFillIndex + 1, DrawingPrimitive.FillRegionPrimitive(
            contours = contours,
            color = color,
            strokeWidth = 0f,
            layerId = layerId
        ))
    }

    /** 块编辑器填充：与主画布同一套闭合区域判定/布尔运算/生成规则，但只读写块编辑器图元与撤销栈。 */
    private fun blockEditorFillRegionAt(pt: Point2D) {
        // 块编辑器只显示默认图层（id=1），与点选/框选同口径：不可见图元不参与填充判定
        val visible = _blockEditorPrimitives.filter { it.layerId == 1 }
        val res = computeFillRegion(visible, pt)
        val err = res.error
        if (err != null) { _fillMessage.value = err; return }
        if (_blockEditorSelection.value.selectedIndices.isNotEmpty() || _blockEditorSelection.value.isActive) {
            clearBlockEditorSelection()
        }
        blockEditorPushUndo()
        insertFillRegionAfterLastFill(_blockEditorPrimitives, res.contours, _fillColor.value, layerId = 1)
        _fillMessage.value = null
    }

    // ═══════════════════════════════════════════════════════
    //  圆弧工具创建状态机
    // ═══════════════════════════════════════════════════════

    private fun arcMinChordNow(): Float =
        arcMinChordWorld(_canvasScale.value, appContext.resources.displayMetrics.density)

    private fun arcTapSlopNow(): Float =
        arcTapSlopWorld(_canvasScale.value, appContext.resources.displayMetrics.density)

    /** 按 A→当前点刷新默认半圆（bulge=+1）预览；弦长不足或无 A 时清空预览。 */
    private fun refreshCircleArcPreview() {
        val a = circleArcStart
        val b = circleArcCurrent
        val spec = if (a != null && b != null) {
            ArcMath.arcFromEndsBulge(a.x, a.y, b.x, b.y, 1f, arcMinChordNow())
        } else null
        if (spec == null) {
            _currentPrimitive.value = null
            return
        }
        _currentPrimitive.value = DrawingPrimitive.ArcPrimitive(
            centerX = spec.centerX, centerY = spec.centerY,
            rx = spec.rx, ry = spec.ry, rotation = spec.rotation,
            startAngle = spec.startAngle, sweepAngle = spec.sweepAngle,
            color = _currentColor.value, strokeWidth = _currentStrokeWidth.value,
            layerId = _activeLayerId.value, lineStyle = _currentLineStyle.value
        )
    }

    private fun startCircleArcPrimitive(start: Point2D) {
        if (circleArcStage == CircleArcStage.IDLE) circleArcStage = CircleArcStage.ARMED
        circleArcGestureActive = true
        circleArcGestureDown = start
        when (circleArcStage) {
            CircleArcStage.WAITING_B -> {
                // 保留已定的 A，本次按下作为候补 B（点按或拖拽皆可）
            }
            CircleArcStage.ARMED, CircleArcStage.EDITING, CircleArcStage.IDLE -> {
                circleArcStart = start
                circleArcStage = CircleArcStage.ARMED
            }
        }
        circleArcCurrent = start
        refreshCircleArcPreview()
    }

    private fun updateCircleArcPrimitive(point: Point2D) {
        if (!circleArcGestureActive) return
        circleArcCurrent = point
        refreshCircleArcPreview()
    }

    private fun commitCircleArcPrimitive() {
        if (!circleArcGestureActive) return
        circleArcGestureActive = false
        val b = circleArcCurrent ?: circleArcGestureDown
        circleArcGestureDown = null
        val minChord = arcMinChordNow()
        val tapSlop = arcTapSlopNow()
        when (circleArcStage) {
            CircleArcStage.ARMED -> {
                val a = circleArcStart
                if (a == null || b == null) {
                    circleArcStart = null
                    circleArcCurrent = null
                    _currentPrimitive.value = null
                    return
                }
                val chord = kotlin.math.hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat()
                if (chord < tapSlop) {
                    // 点按定 A：进入 WAITING_B 等第二点（保留 A，清预览/候补）
                    circleArcStage = CircleArcStage.WAITING_B
                    circleArcCurrent = null
                    _currentPrimitive.value = null
                    return
                }
                if (chord < minChord) {
                    // 太短不生成：留在 ARMED 并清草稿
                    circleArcStart = null
                    circleArcCurrent = null
                    _currentPrimitive.value = null
                    return
                }
                createCircleArcPending(a, b)
            }
            CircleArcStage.WAITING_B -> {
                val a = circleArcStart
                if (a == null) {
                    // 异常兜底：没有 A 就回 ARMED 重新起弧
                    circleArcStage = CircleArcStage.ARMED
                    circleArcCurrent = null
                    _currentPrimitive.value = null
                    return
                }
                if (b == null) {
                    circleArcCurrent = null
                    _currentPrimitive.value = null
                    return
                }
                val chord = kotlin.math.hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()).toFloat()
                if (chord < minChord) {
                    // 太短：留在 WAITING_B，保留 A 并清候补/预览
                    circleArcCurrent = null
                    _currentPrimitive.value = null
                    return
                }
                createCircleArcPending(a, b)
            }
            else -> {
                // EDITING/IDLE：不生成（待确认由 PCO 处理）
                circleArcCurrent = null
                _currentPrimitive.value = null
            }
        }
    }

    /** 由 A/B 生成默认半圆 ArcPrimitive 并进入 PendingEdit；生成失败安全回 ARMED/WAITING_B。 */
    private fun createCircleArcPending(a: Point2D, b: Point2D) {
        val stageBefore = circleArcStage
        val spec = ArcMath.arcFromEndsBulge(a.x, a.y, b.x, b.y, 1f, arcMinChordNow())
        val arc = if (spec != null) {
            DrawingPrimitive.ArcPrimitive(
                centerX = spec.centerX, centerY = spec.centerY,
                rx = spec.rx, ry = spec.ry, rotation = spec.rotation,
                startAngle = spec.startAngle, sweepAngle = spec.sweepAngle,
                color = _currentColor.value, strokeWidth = _currentStrokeWidth.value,
                layerId = _activeLayerId.value, lineStyle = _currentLineStyle.value
            )
        } else null
        if (arc == null) {
            circleArcStage = if (stageBefore == CircleArcStage.WAITING_B) {
                CircleArcStage.WAITING_B
            } else {
                CircleArcStage.ARMED
            }
            if (circleArcStage == CircleArcStage.ARMED) circleArcStart = null
            circleArcCurrent = null
            circleArcGestureActive = false
            _currentPrimitive.value = null
            return
        }
        val arr = arc.computeBounds(boundsMeasurePaint)
        val bounds = if (arr != null) Bounds(arr[0], arr[1], arr[2], arr[3]) else Bounds(0f, 0f, 100f, 100f)
        _pendingEdit.value = PendingEdit(
            active = true, primitive = arc, bounds = bounds,
            rotation = 0f, scaleX = 1f, scaleY = 1f,
            offsetX = 0f, offsetY = 0f,
            pivotX = (bounds.minX + bounds.maxX) / 2f,
            pivotY = (bounds.minY + bounds.maxY) / 2f
        )
        hasUnsavedChanges = true
        circleArcStage = CircleArcStage.EDITING
        circleArcStart = null
        circleArcCurrent = null
        circleArcGestureActive = false
        _currentPrimitive.value = null
    }

    private fun cancelCircleArcPrimitive() {
        clearCircleArcDraft()
        circleArcStage = if (_pendingEdit.value.isActive()) CircleArcStage.EDITING else CircleArcStage.ARMED
    }

    /**
     * 清圆弧草稿/预览并同步创建态（MainScreen 返回键/顶栏返回调用；pending 由调用方先 confirmPendingEdit）。
     * 只清草稿与预览，不丢弃已确认图元；调用后画布上无圆弧预览残留。
     */
    fun cancelCircleArcDraft() {
        syncCircleArcToolState()
    }

    fun startPrimitive(start: Point2D) {
        val activeLayer = _layers.find { it.id == _activeLayerId.value }
        if (activeLayer?.isLocked == true) return
        // TR/EX 命令态：按下只记落点并算预览，抬手（commitPrimitive）才执行
        if (_trimExtendMode.value != null) {
            trimExtendPoint = start
            _trimExtendPreview.value = computeTrimExtendPreview(start)
            return
        }
        // OFFSET 命令态：按下只算预览（命中选区里最近的可偏移图元 + 侧判定），抬手（commitPrimitive）才提交
        if (_offsetMode.value) {
            offsetPoint = start
            _offsetPreview.value = computeOffsetPreview(start)
            return
        }
        // S（拉伸）命令态：WINDOW=画框 / DRAG=拖动
        if (_stretchStage.value != null) {
            stretchTouchDown(start)
            return
        }
        // 阵列预览中：单指拖动 = 平移原始元素（幽灵预览跟随）
        if (_arrayActive.value) {
            if (_selection.value.selectedIndices.isNotEmpty()) {
                arrayDragLast = start
                arrayDragUndoPushed = false  // 撤销延迟到首次实际移动时再记，避免点按/手柄按下产生空撤销
            }
            return
        }
        if (placePendingImport(start)) return
        // 数字阵列编辑中：单指不做事（间距由手柄调，其余由实时工具栏调）
        if (_numArrayActive.value) return
        // 图片管理模式中：单指不做事（画布仅双指平移缩放 + PFO 手柄，图片不可点选）
        if (_imageManageActive.value) return
        if (_pendingEdit.value.isActive()) return

        // 多段线模式（LINE 子模式）：逐点创建状态机，按下解析首点/候选并刷新草稿预览
        if (_polylineMode.value && _currentTool.value == ToolType.LINE) {
            startPolylinePrimitive(start)
            return
        }

        // 圆弧模式（CIRCLE 子模式）：按下记 A/候补 B，拖动预览默认半圆，抬手在 commitPrimitive 分流
        if (_circleArcMode.value && _currentTool.value == ToolType.CIRCLE) {
            startCircleArcPrimitive(start)
            return
        }

        when (_currentTool.value) {
            ToolType.ERASER -> {
                // 只记落下点并显示橡皮光标，不立即擦除（见 eraserDownPoint 注释）
                eraserDownPoint = start
                _eraserTouchPoint.value = start
                return
            }
            ToolType.SELECT -> { startSelection(start); return }
            ToolType.ANNOTATE, ToolType.TEXT, ToolType.RANGE, ToolType.NUM_ARRAY, ToolType.FILL -> {
                // 只记位置，松手（commitPrimitive）才创建；双指缩放时 cancelPrimitive 清掉，
                // 全程不产生预览，避免缩放手势第一触点闪现数字/文字/填充
                labelPendingStart = start
                return
            }
            ToolType.BLOCK -> { clearSelection(); return }
            else -> {}
        }

        _currentPrimitive.value = when (_currentTool.value) {
            ToolType.FREEHAND -> DrawingPrimitive.FreehandPath(
                points = listOf(start), color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = _activeLayerId.value,
                lineStyle = _currentLineStyle.value
            )
            ToolType.RECTANGLE -> DrawingPrimitive.RectanglePrimitive(
                corners = listOf(Point2D(start.x, start.y), Point2D(start.x, start.y),
                    Point2D(start.x, start.y), Point2D(start.x, start.y)),
                color = _currentColor.value, strokeWidth = _currentStrokeWidth.value,
                layerId = _activeLayerId.value, lineStyle = _currentLineStyle.value
            )
            ToolType.CIRCLE -> DrawingPrimitive.CirclePrimitive(
                centerX = start.x, centerY = start.y, endX = start.x, endY = start.y,
                color = _currentColor.value, strokeWidth = _currentStrokeWidth.value,
                layerId = _activeLayerId.value, lineStyle = _currentLineStyle.value
            )
            ToolType.LINE -> DrawingPrimitive.LinePrimitive(
                startX = start.x, startY = start.y, endX = start.x, endY = start.y,
                color = _currentColor.value, strokeWidth = _currentStrokeWidth.value,
                layerId = _activeLayerId.value, lineStyle = _currentLineStyle.value
            )
            else -> null
        }
    }

    /** 按当前工具在指定位置创建数字/文字/区间基元（松手时才调用，见 labelPendingStart） */
    private fun buildLabelPrimitive(start: Point2D): DrawingPrimitive? = when (_currentTool.value) {
        ToolType.ANNOTATE -> {
            val nl = _numberLabel.value
            val initRotation = if (nl.horizontalOnly) 0f else (Math.PI / 2).toFloat()
            DrawingPrimitive.NumberLabelPrimitive(
                value = nl.currentValue, x = start.x, y = start.y,
                fontSize = clampFontSizeForNewPrimitive(nl.fontSize, _canvasScale.value),
                color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = _activeLayerId.value,
                horizontalOnly = nl.horizontalOnly, circled = nl.circled, rotation = initRotation
            )
        }
        ToolType.TEXT -> {
            val txt = _pendingTextContent.value.ifBlank { "文本" }
            val textHoriz = _textHorizontalOnly.value
            // 纯数字文本直接落成数字格式：能 ±1、能搜到、能再切回文本；
            // 否则它只是个长得像数字的文字，属性面板里也不认它是数字。
            val asNumber = NumberOps.parsePureInt(txt)
            if (asNumber != null) {
                DrawingPrimitive.NumberLabelPrimitive(
                    value = asNumber, x = start.x, y = start.y,
                    fontSize = clampFontSizeForNewPrimitive(_lastTextFontSize, _canvasScale.value),
                    color = _currentColor.value,
                    strokeWidth = _currentStrokeWidth.value, layerId = _activeLayerId.value,
                    horizontalOnly = textHoriz, circled = false,
                    rotation = if (textHoriz) 0f else (Math.PI / 2).toFloat()
                )
            } else {
                DrawingPrimitive.TextPrimitive(
                    text = txt, x = start.x, y = start.y,
                    fontSize = clampFontSizeForNewPrimitive(_lastTextFontSize, _canvasScale.value),
                    color = _currentColor.value,
                    strokeWidth = _currentStrokeWidth.value, layerId = _activeLayerId.value,
                    horizontalOnly = textHoriz, rotation = if (textHoriz) 0f else (Math.PI / 2).toFloat()
                )
            }
        }
        ToolType.RANGE -> {
            val rl = _rangeLabel.value
            // 布局旋转角只表达"横向/竖向"（0 / π/2），横屏偏移由渲染/导出期的纯函数
            // RangeLabelLayout 统一叠加（两端数字"朝下"跟随画布旋转态），不再烘焙进存储值，
            // 这样横竖屏切换时已存在的区间也能跟随。
            val initRotation = if (rl.horizontalOnly) 0f else (Math.PI / 2).toFloat()
            DrawingPrimitive.RangeLabelPrimitive(
                startValue = rl.startValue, endValue = rl.endValue,
                x = start.x, y = start.y,
                fontSize = clampFontSizeForNewPrimitive(rl.fontSize, _canvasScale.value),
                color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = _activeLayerId.value,
                horizontalOnly = rl.horizontalOnly, rotation = initRotation,
                arrowSpan = docDefaultArrowSpan, reversed = rl.reversed,
                numbersFaceLeft = rl.numbersFaceLeft
            )
        }
        else -> null
    }

    fun updatePrimitive(point: Point2D) {
        // 阵列预览中拖动：平移原始元素
        val adl = arrayDragLast
        if (_arrayActive.value && adl != null) {
            val dx = point.x - adl.x; val dy = point.y - adl.y
            arrayDragLast = point
            if (dx != 0f || dy != 0f) {
                if (!arrayDragUndoPushed) { pushUndo(); arrayDragUndoPushed = true }
                arrayDragSelected(dx, dy)
            }
            return
        }
        if (_trimExtendMode.value != null) {
            trimExtendPoint = point
            _trimExtendPreview.value = computeTrimExtendPreview(point)
            return
        }
        if (_offsetMode.value) {
            offsetPoint = point
            _offsetPreview.value = computeOffsetPreview(point)
            return
        }
        if (_stretchStage.value != null) {
            stretchTouchMove(point)
            return
        }
        // 多段线模式：拖动只更新候选点与吸附/轴锁/闭合提示
        if (_polylineMode.value && _currentTool.value == ToolType.LINE) {
            updatePolylinePrimitive(point)
            return
        }
        // 圆弧模式：拖动只更新候补点与预览
        if (_circleArcMode.value && _currentTool.value == ToolType.CIRCLE) {
            updateCircleArcPrimitive(point)
            return
        }
        if (_currentTool.value == ToolType.ERASER) {
            // 首次移动先补擦落下点，避免起点处漏擦
            eraserDownPoint?.let { performErasure(it); eraserDownPoint = null }
            performErasure(point); return
        }
        if (_currentTool.value == ToolType.SELECT) { updateSelection(point); return }
        _currentPrimitive.value = when (val cp = _currentPrimitive.value) {
            is DrawingPrimitive.FreehandPath -> cp.copy(points = cp.points + point)
            is DrawingPrimitive.RectanglePrimitive -> {
                val sx = cp.corners[0].x; val sy = cp.corners[0].y
                if (_rectangleSquareMode.value) {
                    val dx = point.x - sx; val dy = point.y - sy
                    val side = maxOf(abs(dx), abs(dy))
                    val sgnX = if (dx > 0) 1f else if (dx < 0) -1f else 0f
                    val sgnY = if (dy > 0) 1f else if (dy < 0) -1f else 0f
                    val ex = sx + sgnX * side; val ey = sy + sgnY * side
                    cp.copy(corners = listOf(
                        Point2D(sx, sy), Point2D(ex, sy),
                        Point2D(ex, ey), Point2D(sx, ey)
                    ))
                } else cp.copy(corners = listOf(
                    Point2D(sx, sy), Point2D(point.x, sy),
                    Point2D(point.x, point.y), Point2D(sx, point.y))
                )
            }
            is DrawingPrimitive.CirclePrimitive -> {
                if (_circleCircleMode.value) {
                    val dx = point.x - cp.centerX
                    val dy = point.y - cp.centerY
                    val r = maxOf(abs(dx), abs(dy))
                    val sx = if (dx > 0) 1f else if (dx < 0) -1f else 0f
                    val sy = if (dy > 0) 1f else if (dy < 0) -1f else 0f
                    cp.copy(endX = cp.centerX + sx * r, endY = cp.centerY + sy * r)
                } else cp.copy(endX = point.x, endY = point.y)
            }
            is DrawingPrimitive.LinePrimitive -> {
                if (_lineSnapMode.value) {
                    val dx = point.x - cp.startX
                    val dy = point.y - cp.startY
                    if (abs(dx) >= abs(dy)) {
                        cp.copy(endX = point.x, endY = cp.startY)
                    } else {
                        cp.copy(endX = cp.startX, endY = point.y)
                    }
                } else cp.copy(endX = point.x, endY = point.y)
            }
            else -> _currentPrimitive.value
        }
    }

    fun commitPrimitive() {
        arrayDragLast = null
        if (_trimExtendMode.value != null) { commitTrimExtend(); return }
        if (_offsetMode.value) { commitOffset(); return }
        if (_stretchStage.value != null) { stretchTouchEnd(); return }
        // 多段线模式：即使没有活跃手势也吞掉提交，不落入普通图形创建/选择结束分支
        if (_polylineMode.value && _currentTool.value == ToolType.LINE) {
            commitPolylinePrimitive()
            return
        }
        // 圆弧模式：即使当前没有活跃手势也吞掉提交，不落入普通图形创建/选择结束分支
        if (_circleArcMode.value && _currentTool.value == ToolType.CIRCLE) {
            commitCircleArcPrimitive()
            return
        }
        if (_currentTool.value == ToolType.SELECT) { endSelection(); return }
        if (_currentTool.value == ToolType.ERASER) {
            // 点按（全程未移动）：在落下点补一次擦除
            eraserDownPoint?.let { performErasure(it); eraserDownPoint = null }
            _eraserTouchPoint.value = null
            // 什么都没擦掉时不存盘，避免空点一次就整档序列化写盘
            if (_eraserUndoPushed) autoSave()
            _eraserUndoPushed = false
            exitTemporaryEraser(); return
        }
        // 数字/文字/区间：松手时才真正创建基元（按下只记了位置）
        if (_currentPrimitive.value == null && labelPendingStart != null) {
            val st = labelPendingStart!!
            labelPendingStart = null
            // 数字阵列：直接生成整组普通数字，进入专属编辑模式（不进 PendingEdit）
            if (_currentTool.value == ToolType.NUM_ARRAY) { startNumArray(st); return }
            // 填充：点哪填哪（区域由闭合图形布尔运算得出，无结果时提示）
            if (_currentTool.value == ToolType.FILL) { fillRegionAt(st); return }
            _currentPrimitive.value = buildLabelPrimitive(st)
        }
        val cp = _currentPrimitive.value ?: return
        val valid = when (cp) {
            is DrawingPrimitive.FreehandPath -> cp.points.size >= 3
            is DrawingPrimitive.RectanglePrimitive -> cp.corners.map { it.x }.let { xs -> xs.max() - xs.min() > 5f } ||
                cp.corners.map { it.y }.let { ys -> ys.max() - ys.min() > 5f }
            is DrawingPrimitive.CirclePrimitive -> cp.radiusX > 5f || cp.radiusY > 5f
            is DrawingPrimitive.LinePrimitive -> abs(cp.endX - cp.startX) > 3f || abs(cp.endY - cp.startY) > 3f
            else -> true
        }
        if (valid) {
            // 手绘线直接提交，不进预览编辑模式
            if (cp is DrawingPrimitive.FreehandPath) {
                if (_blockDraft.value != null) {
                    _blockDraft.value!!.primitives.add(cp)
                }
                pushUndo()
                _primitives.add(cp); hasUnsavedChanges = true
            } else {
                // 其他图形进入预览编辑模式（blockDraft 在 confirmPendingEdit 中添加）
                val arr = cp.computeBounds(boundsMeasurePaint)
                val bounds = if (arr != null) Bounds(arr[0], arr[1], arr[2], arr[3]) else Bounds(0f, 0f, 100f, 100f)
                _pendingEdit.value = PendingEdit(
                    active = true, primitive = cp, bounds = bounds,
                    rotation = 0f, scaleX = 1f, scaleY = 1f,
                    offsetX = 0f, offsetY = 0f,
                    pivotX = (bounds.minX + bounds.maxX) / 2f,
                    pivotY = (bounds.minY + bounds.maxY) / 2f
                )
                hasUnsavedChanges = true
            }
        }
        _currentPrimitive.value = null
    }

    fun cancelPrimitive() {
        // S（拉伸）命令态：双指缩放等打断 → 收尾当前阶段
        if (_stretchStage.value != null) { stretchTouchCancel(); return }
        // TR/EX 命令态：双指缩放等打断只清预览，命令态保持（抬手前不走执行）
        if (_trimExtendMode.value != null) {
            _trimExtendPreview.value = null
            trimExtendPoint = null
            return
        }
        // OFFSET 命令态：双指缩放等打断只清预览，命令态保持
        if (_offsetMode.value) {
            _offsetPreview.value = null
            offsetPoint = null
            offsetHitIndex = -1
            return
        }
        // 多段线模式：双指缩放等打断只清候选/吸附/闭合标记，保留已定草稿
        if (_polylineMode.value && _currentTool.value == ToolType.LINE) {
            cancelPolylinePrimitive()
            return
        }
        // 圆弧模式：双指缩放等打断清草稿/预览并回到 ARMED（待确认激活则保持 EDITING）
        if (_circleArcMode.value && _currentTool.value == ToolType.CIRCLE) {
            cancelCircleArcPrimitive()
            return
        }
        // 数字阵列编辑中：双指缩放等打断不影响已生成的整组数字
        if (_numArrayActive.value) return
        // Selection persists until explicit deselect — no auto-clear on cancel
        labelPendingStart = null  // 双指缩放等打断：丢弃未创建的数字/文字/区间
        if (_currentTool.value == ToolType.ERASER) {
            eraserDownPoint = null
            _eraserTouchPoint.value = null
            // 双指缩放等打断场景：回滚本次手势已擦除的内容，避免误擦；
            // 什么都没擦掉时跳过撤销与存盘（否则每次双指缩放都要整档序列化写盘，导致卡顿）
            if (_eraserUndoPushed) {
                undo()
                autoSave()
            }
            _eraserUndoPushed = false
            exitTemporaryEraser()
            return
        }
        // Only clear pending edit if it was NOT just created by commitPrimitive
        // (commitPrimitive creates PendingEdit, cancelPrimitive should not undo it)
        if (_pendingEdit.value.isActive() &&
            (_currentTool.value == ToolType.ANNOTATE || _currentTool.value == ToolType.TEXT || _currentTool.value == ToolType.RANGE)) {
            // Don't clear here — let user interact with the preview
            return
        }
        _currentPrimitive.value = null
    }

    // ═══════════════════════════════════════════════════════
    //  松手后编辑
    // ═══════════════════════════════════════════════════════

    fun confirmPendingEdit() {
        val pe = _pendingEdit.value
        if (!pe.isActive()) return
        val primitive = pe.primitive ?: return
        var finalPrimitive = primitive.applyTransform(pe)
        if (_blockDraft.value != null) {
            _blockDraft.value!!.primitives.add(finalPrimitive)
        }
        pushUndo()
        _primitives.add(finalPrimitive)
        _pendingEdit.value = PendingEdit()
        when (finalPrimitive) {
            is DrawingPrimitive.TextPrimitive -> _lastTextFontSize = finalPrimitive.fontSize
            is DrawingPrimitive.NumberLabelPrimitive -> {
                _lastNumberFontSize = finalPrimitive.fontSize
                _numberLabel.value = _numberLabel.value.copy(fontSize = finalPrimitive.fontSize,
                    currentValue = _numberLabel.value.currentValue + 1,
                    horizontalOnly = finalPrimitive.horizontalOnly,
                    circled = finalPrimitive.circled)
            }
            is DrawingPrimitive.RangeLabelPrimitive -> {
                val newStart = finalPrimitive.endValue + 1
                _rangeLabel.value = _rangeLabel.value.copy(
                    startValue = newStart,
                    endValue = newStart + 1,
                    lastEndValue = finalPrimitive.endValue,
                    fontSize = finalPrimitive.fontSize,
                    horizontalOnly = finalPrimitive.horizontalOnly,
                    reversed = finalPrimitive.reversed,
                    arrowSpan = finalPrimitive.arrowSpan)
                // 箭线长度是图纸级变量：确认放置时同步默认值，
                // 保证新建区间数字复用、且随图纸文件保存（buildDocument → defaultArrowSpan）
                docDefaultArrowSpan = finalPrimitive.arrowSpan
            }
            else -> {}
        }
        // 图块插入确认后直接选中并切到选择工具（与 DXF 导入主画布行为一致），便于立即移动/缩放
        if (finalPrimitive is DrawingPrimitive.BlockRefPrimitive) {
            val idx = setOf(_primitives.size - 1)
            _selection.value = SelectionState(
                selectedIndices = idx,
                bounds = computeSelectionBounds(idx),
                rotation = computeSelectionRotation(idx)
            )
            setTool(ToolType.SELECT)
        }
        // 正交移动会话状态复位（待确认结束，防与后续手势串扰）
        _orthoPe.axis = -1; _orthoPe.accX = 0f; _orthoPe.accY = 0f
        // 圆弧待确认结束：保持圆弧模式连续画弧（回 ARMED 并清草稿），否则 IDLE
        syncCircleArcAfterPending()
        autoSave()
    }

    fun cancelPendingEdit() {
        _pendingEdit.value = PendingEdit()
        _orthoPe.axis = -1; _orthoPe.accX = 0f; _orthoPe.accY = 0f
        // 圆弧待确认取消：保持圆弧模式连续画弧（回 ARMED 并清草稿），否则 IDLE
        syncCircleArcAfterPending()
    }

    fun updatePendingOffset(dx: Float, dy: Float) {
        val (mDx, mDy) = applyOrthoConstraint(dx, dy, pe = true)
        val pe = _pendingEdit.value
        _pendingEdit.value = pe.copy(offsetX = pe.offsetX + mDx, offsetY = pe.offsetY + mDy)
    }

    fun updatePendingPrimitive(primitive: DrawingPrimitive) {
        val pe = _pendingEdit.value
        val b = primitive.computeBounds(boundsMeasurePaint)
        val bounds = if (b != null) Bounds(b[0], b[1], b[2], b[3]) else pe.bounds ?: Bounds(0f, 0f, 100f, 100f)
        _pendingEdit.value = pe.copy(primitive = primitive, bounds = bounds)
    }

    /** 矩形中点拖拽更新 — 保持 bounds 中心不变，防止旋转后旋转中心漂移导致对边移位 */
    fun updatePendingRectMidpoint(primitive: DrawingPrimitive) {
        val pe = _pendingEdit.value
        val oldBounds = pe.bounds ?: return
        val oldCx = (oldBounds.minX + oldBounds.maxX) / 2f
        val oldCy = (oldBounds.minY + oldBounds.maxY) / 2f
        val b = primitive.computeBounds(boundsMeasurePaint) ?: return
        val newHw = (b[2] - b[0]) / 2f
        val newHh = (b[3] - b[1]) / 2f
        val bounds = Bounds(oldCx - newHw, oldCy - newHh, oldCx + newHw, oldCy + newHh)
        _pendingEdit.value = pe.copy(primitive = primitive, bounds = bounds)
    }

    fun updatePendingRotation(delta: Float) {
        if (_orthoMode.value) {
            // 正交：旋转吸附 45° 档（seed 校验同上：余量保留 / 切换对齐）
            val cur = _pendingEdit.value.rotation
            val fr = _orthoPeFreeRot
            if (fr == null || Math.abs(Math.round(fr / 45f) * 45f - cur) > 1f) {
                _orthoPeFreeRot = cur
            }
            val free = (_orthoPeFreeRot ?: cur) + delta
            _orthoPeFreeRot = free
            _pendingEdit.value = _pendingEdit.value.copy(rotation = Math.round(free / 45f) * 45f)
        } else {
            _orthoPeFreeRot = null
            _pendingEdit.value = _pendingEdit.value.copy(rotation = _pendingEdit.value.rotation + delta)
        }
    }

    /** 正交步进旋转（待确认态）：精确 ±90°，不走 45° 吸附；落盘由确认时统一提交。 */
    fun stepRotatePending(delta: Float) {
        val pe = _pendingEdit.value
        if (!pe.isActive()) return
        _orthoPeFreeRot = null
        _pendingEdit.value = pe.copy(rotation = pe.rotation + delta)
    }

    fun updatePendingScale(sx: Float, sy: Float) {
        val pe = _pendingEdit.value
        var newScaleX = pe.scaleX * sx
        var newScaleY = pe.scaleY * sy
        val p = pe.primitive
        // 文字/数字/区间：缩放比例区间以「图元自身当前字号」为基准，上下各 10 倍（与滑块同口径）。
        // 不用通用 0.1..10 钳制 —— 那不是字号语义；也不能按视图缩放折算，
        // 否则同一图元换个缩放级别，缩放比例上限就变了（跨缩放不守恒）。
        val baseFs: Float? = when (p) {
            is DrawingPrimitive.TextPrimitive -> p.fontSize
            is DrawingPrimitive.NumberLabelPrimitive -> p.fontSize
            is DrawingPrimitive.RangeLabelPrimitive -> p.fontSize
            else -> null
        }
        val fontRange = baseFs?.let { fontRangeAround(it) }
        if (fontRange != null) {
            val baseFontSize = when (p) {
                is DrawingPrimitive.TextPrimitive -> p.fontSize
                is DrawingPrimitive.NumberLabelPrimitive -> p.fontSize
                is DrawingPrimitive.RangeLabelPrimitive -> p.fontSize
                else -> 1f
            }
            if (baseFontSize > 0f) {
                val minS = fontRange.start / baseFontSize
                val maxS = fontRange.endInclusive / baseFontSize
                newScaleX = newScaleX.coerceIn(minS, maxS)
                newScaleY = newScaleY.coerceIn(minS, maxS)
            }
        } else {
            newScaleX = newScaleX.coerceIn(0.1f, 10f)
            newScaleY = newScaleY.coerceIn(0.1f, 10f)
        }
        _pendingEdit.value = pe.copy(
            scaleX = newScaleX,
            scaleY = newScaleY
        )
    }

    fun updatePendingFontScale(delta: Float) {
        val pe = _pendingEdit.value
        if (pe.primitive is DrawingPrimitive.RangeLabelPrimitive) {
            val p = pe.primitive as DrawingPrimitive.RangeLabelPrimitive
            val newFs = (p.fontSize + delta).coerceIn(1f, FONT_WORLD_MAX_ABS)
            _pendingEdit.value = pe.copy(primitive = p.copy(fontSize = newFs))
        } else {
            val factor = 1f + delta / 50f
            _pendingEdit.value = pe.copy(
                scaleX = (pe.scaleX * factor).coerceIn(0.1f, 10f),
                scaleY = (pe.scaleY * factor).coerceIn(0.1f, 10f)
            )
        }
    }

    fun updatePendingArrowSpan(factor: Float) {
        val pe = _pendingEdit.value
        val p = pe.primitive
        if (p is DrawingPrimitive.RangeLabelPrimitive) {
            val newSpan = (p.arrowSpan * factor).coerceAtLeast(0.2f)
            val updatedPrimitive = p.copy(arrowSpan = newSpan)
            val arr = updatedPrimitive.computeBounds(boundsMeasurePaint)
            val newBounds = if (arr != null) Bounds(arr[0], arr[1], arr[2], arr[3]) else pe.bounds
            _pendingEdit.value = pe.copy(primitive = updatedPrimitive, bounds = newBounds)
        }
    }

    fun updatePendingRangeFontSize(targetSize: Float) {
        val pe = _pendingEdit.value
        val p = pe.primitive
        if (p is DrawingPrimitive.RangeLabelPrimitive) {
            val clamped = targetSize.coerceIn(1f, FONT_WORLD_MAX_ABS)
            _pendingEdit.value = pe.copy(primitive = p.copy(fontSize = clamped))
        }
    }

    fun getPendingEffectiveFontSize(): Float {
        val pe = _pendingEdit.value
        val p = pe.primitive ?: return _lastTextFontSize
        if (!pe.isActive()) return when (p) {
            is DrawingPrimitive.TextPrimitive -> _lastTextFontSize
            is DrawingPrimitive.NumberLabelPrimitive -> _lastNumberFontSize
            is DrawingPrimitive.RangeLabelPrimitive -> _rangeLabel.value.fontSize
            else -> _lastTextFontSize
        }
        val avgScale = sqrt(abs(pe.scaleX * pe.scaleY))
        return when (p) {
            is DrawingPrimitive.TextPrimitive -> clampToRelativeFontRange(p.fontSize, avgScale)
            is DrawingPrimitive.NumberLabelPrimitive -> clampToRelativeFontRange(p.fontSize, avgScale)
            is DrawingPrimitive.RangeLabelPrimitive -> {
                val isUniform = abs(pe.scaleX - pe.scaleY) < 0.01f
                clampToRelativeFontRange(p.fontSize, if (isUniform) avgScale else 1f)
            }
            else -> _lastTextFontSize
        }
    }

    fun updatePendingFontSize(targetSize: Float) {
        val pe = _pendingEdit.value
        val p = pe.primitive ?: return
        val baseFontSize = when (p) {
            is DrawingPrimitive.TextPrimitive -> p.fontSize
            is DrawingPrimitive.NumberLabelPrimitive -> p.fontSize
            else -> return
        }
        if (baseFontSize <= 0f) return
        // 不钳制比例：滑块范围由 getPendingEffectiveFontSize/applyTransform 的
        // coerceIn(30f,5000f) 兜底，保证滑块能拉满整个范围
        val scale = targetSize / baseFontSize
        _pendingEdit.value = pe.copy(scaleX = scale, scaleY = scale)
    }

    fun updatePendingNumberValue(newValue: Int) {
        val pe = _pendingEdit.value
        val p = pe.primitive
        if (p is DrawingPrimitive.NumberLabelPrimitive) {
            _pendingEdit.value = pe.copy(primitive = p.copy(value = newValue))
        }
        _numberLabel.value = _numberLabel.value.copy(currentValue = newValue)
    }

    // ═══════════════════════════════════════════════════════
    //  选择操作
    // ═══════════════════════════════════════════════════════

    fun startSelection(point: Point2D) {
        _transformState = null  // 清除残留的变换快照，防止新拖框与旧变换状态冲突
        _selection.value = _selection.value.copy(
            isActive = true,
            selStartX = point.x, selStartY = point.y,
            selEndX = point.x, selEndY = point.y
        )
    }

    fun updateSelection(point: Point2D) {
        val s = _selection.value
        if (s.isActive) {
            _selection.value = s.copy(selEndX = point.x, selEndY = point.y)
        }
    }

    /** 图层是否可见（不存在视为不可见）：选择/编辑只作用于可见层，与画布渲染一致 */
    private fun isEditLayerVisible(layerId: Int): Boolean =
        _layers.find { it.id == layerId }?.isVisible == true

    fun endSelection() {
        val s = _selection.value
        if (!s.isActive) return  // no drag in progress, keep existing selection
        // 根据拖框方向确定选中模式：左→右=完全包含，右→左=交叉选中
        // 横屏模式：方向轴旋转 90°，改为上→下=完全包含，下→上=交叉选中
        val lr = if (_isLandscape.value) s.selStartY <= s.selEndY else s.selStartX <= s.selEndX
        val selBounds = Bounds(minOf(s.selStartX, s.selEndX), minOf(s.selStartY, s.selEndY),
            maxOf(s.selStartX, s.selEndX), maxOf(s.selStartY, s.selEndY))
        val dragSelected = _primitives.indices.filter { i ->
            val p = _primitives[i] ?: return@filter false
            if (!isEditLayerVisible(p.layerId)) return@filter false  // 隐藏层不参与选择，避免误删/误移不可见元素
            // BlockRef 的 computeBounds 是固定占位框（±50×缩放，不含真实内容）：
            // 用它判"全部盖住"永远差一圈（占位框伸出内容外），必须按真实内容包围盒判
            val pb = if (p is DrawingPrimitive.BlockRefPrimitive) {
                computeBlockRefWorldBounds(p)?.let { floatArrayOf(it.minX, it.minY, it.maxX, it.maxY) }
            } else null
            val bb = pb ?: (p.computeBounds(boundsMeasurePaint) ?: return@filter false)
            if (lr) {
                // FULLY_COVER：完全包含
                bb[0] >= selBounds.minX && bb[1] >= selBounds.minY &&
                    bb[2] <= selBounds.maxX && bb[3] <= selBounds.maxY
            } else {
                // 交叉选中：有交集，且实际碰触图形（不选隔空戳到包围盒的）。
                // BlockRef 的 fenceHitsGeometry 只判锚点在框内——块本体过框但锚点没过就漏选，
                // 真实包围盒相交即算碰到（块内容基本填满包围盒，无需逐图元判断）
                bb[0] <= selBounds.maxX && bb[2] >= selBounds.minX &&
                    bb[1] <= selBounds.maxY && bb[3] >= selBounds.minY &&
                    (pb != null || p.fenceHitsGeometry(selBounds))
            }
        }.toSet()
        // 判断拖框是否有实际面积（区分点击 vs 拖拽）
        val dragW = kotlin.math.abs(s.selEndX - s.selStartX)
        val dragH = kotlin.math.abs(s.selEndY - s.selStartY)
        val isMeaningfulDrag = dragW > 5f || dragH > 5f
        val prevSelected = s.selectedIndices
        if (!isMeaningfulDrag) {
            // 点击：尝试选中最近的基元
            val tapPoint = Point2D(s.selStartX, s.selStartY)
            // 单选多段线点在手柄热区内：由 PolylineEditOverlay 处理，不改选区（防事件穿透把选中项取消）
            val singlePolyIdx = s.selectedIndices.singleOrNull()
            val selectedPoly = singlePolyIdx?.let {
                _primitives.getOrNull(it) as? DrawingPrimitive.PolylinePrimitive
            }
            if (selectedPoly != null &&
                PolylineDraftRules.showsVertexHandles(selectedPoly.vertices.size)
            ) {
                val density = polylineDensity()
                val vertexTol = PolylineDraftRules.vertexHitRadiusWorld(_canvasScale.value, density)
                val midTol = PolylineDraftRules.midpointHitRadiusWorld(_canvasScale.value, density)
                val onVertex = selectedPoly.vertices.any {
                    PolylineDraftRules.distance(it, tapPoint) <= vertexTol
                }
                var onMidHandle = false
                if (!onVertex) {
                    val sc = selectedPoly.segmentCount
                    for (seg in 0 until sc) {
                        val mid = PolylineMath.segmentPointAt(selectedPoly, seg, 0.5f) ?: continue
                        if (PolylineDraftRules.distance(mid, tapPoint) <= midTol) {
                            onMidHandle = true
                            break
                        }
                    }
                }
                if (onVertex || onMidHandle) return
            }
            val tol = 40f / _canvasScale.value
            var bestIdx = -1; var bestDist = Float.MAX_VALUE
            for ((i, p) in _primitives.withIndex()) {
                if (!isEditLayerVisible(p.layerId)) continue  // 隐藏层不参与点选
                // BlockRef 的 distanceTo 只算到锚点（形心）的距离：点块本体边缘永远选不中、
                // 复制的块与原块重叠时还常误中原块——按真实内容包围盒算距离（盒内=0）；
                // FreehandPath 则补上闭合边，避免合并结果/闭合手绘点闭合边选不中
                val dist = when (p) {
                    is DrawingPrimitive.BlockRefPrimitive -> distanceToBlockRef(p, tapPoint)
                    is DrawingPrimitive.FreehandPath -> closedFreehandHitDistance(p, tapPoint)
                    else -> p.distanceTo(tapPoint)
                }
                if (dist < bestDist) { bestDist = dist; bestIdx = i }
            }
            val tappedIdx = if (bestIdx >= 0 && bestDist < tol) bestIdx else -1
            // 点选累加（多选）：点未选中元素→加入；点已选中元素→移出；点空白→保留旧选择
            val newSelected = if (tappedIdx >= 0) {
                if (tappedIdx in prevSelected) prevSelected - tappedIdx else prevSelected + tappedIdx
            } else prevSelected
            _selection.value = SelectionState(
                selectedIndices = newSelected,
                bounds = computeSelectionBounds(newSelected),
                rotation = if (tappedIdx >= 0) computeSelectionRotation(newSelected) else s.rotation,
                direction = if (lr) SelectDirection.FULLY_COVER else SelectDirection.INSIDE_TOUCH,
                hideMidpoints = hideMidpointsForSelection(_primitives, newSelected)
            )
            syncSelectedPolylineVertex()
            return
        }
        // 点击空白 → 保留旧选择；空拖 → 保留旧选择；选到东西 → 合并到旧选择
        val allSelected = if (dragSelected.isNotEmpty()) prevSelected + dragSelected else prevSelected
        _selection.value = SelectionState(
            selectedIndices = allSelected,
            bounds = computeSelectionBounds(allSelected),
            rotation = computeSelectionRotation(allSelected),
            direction = if (lr) SelectDirection.FULLY_COVER else SelectDirection.INSIDE_TOUCH,
            hideMidpoints = hideMidpointsForSelection(_primitives, allSelected)
        )
        syncSelectedPolylineVertex()
    }

    /** Compute rotation for selection frame.
     *  Single selection → match the element's intrinsic rotation.
     *  Multiple selection → unrotated frame. */
    private fun computeSelectionRotation(indices: Set<Int>): Float {
        if (indices.size != 1) return 0f
        return _primitives.getOrNull(indices.first())?.intrinsicRotation ?: 0f
    }

    fun computeSelectionBounds(indices: Set<Int>): Bounds? {
        if (indices.isEmpty()) return null
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in indices) {
            val p = _primitives.getOrNull(i) ?: continue
            // BlockRef 的 computeBounds 是固定占位框，这里按块实际内容计算
            val b = when (p) {
                is DrawingPrimitive.BlockRefPrimitive ->
                    computeBlockRefWorldBounds(p)?.let { floatArrayOf(it.minX, it.minY, it.maxX, it.maxY) }
                // 矩形的 computeBounds 不含旋转，多选框是不旋转的，必须用含旋转的世界 AABB
                is DrawingPrimitive.RectanglePrimitive -> p.worldBounds()
                else -> p.computeBounds(boundsMeasurePaint)
            } ?: continue
            minX = minOf(minX, b[0], b[2]); minY = minOf(minY, b[1], b[3])
            maxX = maxOf(maxX, b[0], b[2]); maxY = maxOf(maxY, b[1], b[3])
        }
        return if (minX != Float.MAX_VALUE) Bounds(minX, minY, maxX, maxY) else null
    }

    /** BlockRef 的世界包围盒：与 BlockRender.withBlockTransform 同一公式（先减形心 → 缩放 → 旋转 → 加锚点） */
    private fun computeBlockRefWorldBounds(p: DrawingPrimitive.BlockRefPrimitive): Bounds? {
        val bd = _blockDefs.find { it.id == p.blockDefId } ?: return null
        val cb = computeBlockBounds(bd.primitives) ?: return null
        // 与渲染同款形心（不是 AABB 中心），否则非对称块的包围盒与实际绘制位置有偏差
        val centroid = blockContentCentroid(bd.primitives) ?: return null
        // 唯一映射在 model.BlockTransform.blockMapPoint（渲染/包围盒/DXF 同源）
        fun map(wx: Float, wy: Float): Point2D = blockMapPoint(wx, wy, p, centroid)
        val pts = listOf(
            map(cb.minX, cb.minY), map(cb.maxX, cb.minY),
            map(cb.maxX, cb.maxY), map(cb.minX, cb.maxY)
        )
        val xs = pts.map { it.x }; val ys = pts.map { it.y }
        return Bounds(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /**
     * 点到 BlockRef 真实内容包围盒的距离（盒内=0）。
     * 点选用：BlockRefPrimitive.distanceTo 只算到锚点的距离，点块本体边缘选不中；
     * 包围盒缺失（块定义丢失）时退回锚点距离。
     */
    private fun distanceToBlockRef(p: DrawingPrimitive.BlockRefPrimitive, point: Point2D): Float {
        val b = computeBlockRefWorldBounds(p) ?: return p.distanceTo(point)
        val dx = maxOf(b.minX - point.x, 0f, point.x - b.maxX)
        val dy = maxOf(b.minY - point.y, 0f, point.y - b.maxY)
        if (dx == 0f && dy == 0f) return 0f
        return sqrt(dx * dx + dy * dy)
    }

    fun clearSelection() {
        if (_trimExtendMode.value != null) cancelTrimExtend()
        if (_offsetMode.value) cancelOffsetMode()
        if (_stretchStage.value != null) cancelStretch()
        _selection.value = SelectionState(
            selScaleX = 1f, selScaleY = 1f, selOffsetX = 0f, selOffsetY = 0f
        )
        _transformState = null
        selectionAdjustUndoPushed = false
        lineEndpointUndoPushed = false
        arcHandleUndoPushed = false
        clearPolylineEditState()
        clearRectDragLocks()
    }

    // ═══════════════════════════════════════════════════════
    //  TR / EX 命令态（选中直线 → 点浮动条 TR / EX → 画布上点位置执行，可连续操作）
    // ═══════════════════════════════════════════════════════

    /** 进入 TR（修剪）/ EX（延伸）命令态：选区里要有对应类型的可操作目标。 */
    fun beginTrimExtend(mode: TrimExtendMode) {
        if (_offsetMode.value) cancelOffsetMode()
        val hasTarget = _selection.value.selectedIndices.any { i ->
            val p = _primitives.getOrNull(i) ?: return@any false
            when (mode) {
                TrimExtendMode.TRIM -> TrimGeometry.isTrimTarget(p)
                TrimExtendMode.EXTEND -> TrimGeometry.isExtendableTarget(p)
            }
        }
        if (!hasTarget) {
            _fillMessage.value = when (mode) {
                TrimExtendMode.TRIM -> "请先选中可修剪的图形"
                TrimExtendMode.EXTEND -> "请先选中可延伸的图形（直线/圆弧/开放手绘/多段线）"
            }
            return
        }
        _trimExtendMode.value = mode
        _trimExtendPreview.value = null
        trimExtendPoint = null
        // 进入命令态时构建一次边界池；成功后失效（别每次 touch move 重建全池）
        trimExtendBoundaryCache = null
        ensureTrimExtendBoundaryPool()
    }

    fun cancelTrimExtend() {
        _trimExtendMode.value = null
        _trimExtendPreview.value = null
        trimExtendPoint = null
        trimExtendBoundaryCache = null
    }

    /** 命令态命中结果：图元索引 + 世界坐标距离（用于单目标与边界批量命中的优先级判定）。 */
    private data class TrimExtendHit(val index: Int, val distance: Float)

    /** EX 点边界批量的一条方案：目标索引 + TrimGeometry 延伸结果。 */
    private data class TrimExtendBatchPlan(
        val targetIndex: Int,
        val outcome: TrimGeometry.ExtendOutcome
    )

    /** 到目标的命中距离：直线/旋转矩形四边/圆椭圆/圆弧/多段线走 distanceTo，手绘走渲染中心线（闭合边也算）。 */
    private fun trimExtendHitDistance(p: DrawingPrimitive, point: Point2D): Float = when (p) {
        is DrawingPrimitive.FreehandPath -> closedFreehandHitDistance(p, point)
        is DrawingPrimitive.LinePrimitive,
        is DrawingPrimitive.RectanglePrimitive,
        is DrawingPrimitive.CirclePrimitive,
        is DrawingPrimitive.ArcPrimitive,
        is DrawingPrimitive.PolylinePrimitive -> p.distanceTo(point)
        else -> Float.MAX_VALUE
    }

    /** 命令态目标命中：扫选区里 isTrimTarget 的图元，容差同点选（屏幕 40px），最近者胜。 */
    private fun trimExtendTargetHit(point: Point2D): TrimExtendHit? {
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        for (i in _selection.value.selectedIndices) {
            val p = _primitives.getOrNull(i) ?: continue
            if (!TrimGeometry.isTrimTarget(p)) continue
            val d = trimExtendHitDistance(p, point)
            if (d < bestDist) { bestDist = d; bestIdx = i }
        }
        val tol = 40f / canvasScale
        return if (bestIdx >= 0 && bestDist <= tol) TrimExtendHit(bestIdx, bestDist) else null
    }

    private fun trimExtendTargetIndex(point: Point2D): Int? = trimExtendTargetHit(point)?.index

    /**
     * 构建 TR/EX 边界池：只收可见层图元，逐图元查表式调 TrimGeometry.cutCurvesOf，
     * ownerIndex = 该图元在 _primitives 的下标；epsLen 用参与坐标 AABB 绝对值的最大值计算。
     */
    private fun ensureTrimExtendBoundaryPool(): List<TrimGeometry.CutCurve> {
        trimExtendBoundaryCache?.let { return it }
        val curves = ArrayList<TrimGeometry.CutCurve>()
        var minX = Float.POSITIVE_INFINITY; var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
        fun include(x: Float, y: Float) {
            if (!x.isFinite() || !y.isFinite()) return
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        for ((i, p) in _primitives.withIndex()) {
            if (!isEditLayerVisible(p.layerId)) continue
            val cc = TrimGeometry.cutCurvesOf(p, i)
            if (cc.isEmpty()) continue
            curves += cc
            for (c in cc) {
                when (c) {
                    is TrimGeometry.CutCurve.Seg -> {
                        include(c.a.x, c.a.y)
                        include(c.b.x, c.b.y)
                    }
                    is TrimGeometry.CutCurve.EllipticArc -> {
                        val r = maxOf(abs(c.rx), abs(c.ry))
                        include(c.cx - r, c.cy - r)
                        include(c.cx + r, c.cy + r)
                    }
                }
            }
        }
        val coordMag = if (minX <= maxX && minY <= maxY) {
            maxOf(abs(minX), abs(maxX), abs(minY), abs(maxY))
        } else 1f
        trimExtendBoundaryEps = TrimGeometry.epsLen(coordMag)
        trimExtendBoundaryCache = curves
        return curves
    }

    /** 目标图元可用的边界：同一缓存池里排除目标自身。 */
    private fun trimExtendBoundariesFor(targetIndex: Int): List<TrimGeometry.CutCurve> =
        ensureTrimExtendBoundaryPool().filter { it.ownerIndex != targetIndex }

    /**
     * 命令态落点在边界对象上（而非选中目标旁）时命中的最近边界图元索引：
     * 容差同点选（屏幕 40px），只认可见层里能参与边界池的图元类型。
     * [excludeSelectedTargets]=true 用于 EX 点边界批量：选区里可延伸的目标不作点选边界
     * （选中的圆/矩形/闭合手绘仍可当边界），避免与「点选中目标延伸自身」撞语义。
     */
    private fun trimExtendBoundaryHit(point: Point2D, excludeSelectedTargets: Boolean = false): TrimExtendHit? {
        val tol = 40f / canvasScale
        val selected = if (excludeSelectedTargets) _selection.value.selectedIndices else emptySet()
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        for ((i, p) in _primitives.withIndex()) {
            if (!TrimGeometry.isTrimTarget(p)) continue
            if (!isEditLayerVisible(p.layerId)) continue
            if (excludeSelectedTargets && i in selected && TrimGeometry.isExtendableTarget(p)) continue
            val d = trimExtendHitDistance(p, point)
            if (d < bestDist) { bestDist = d; bestIdx = i }
        }
        return if (bestIdx >= 0 && bestDist <= tol) TrimExtendHit(bestIdx, bestDist) else null
    }

    private fun trimExtendBoundaryIndex(point: Point2D, excludeSelectedTargets: Boolean = false): Int? =
        trimExtendBoundaryHit(point, excludeSelectedTargets)?.index

    /**
     * EX：落点命中边界对象时，把选区里所有 isExtendableTarget 目标逐条延伸到该边界
     * （按选中索引升序）；一条都碰不到该边界返回空列表。
     */
    private fun collectBoundaryExtends(boundaryIdx: Int): List<TrimExtendBatchPlan> {
        val boundary = _primitives.getOrNull(boundaryIdx) ?: return emptyList()
        if (!isEditLayerVisible(boundary.layerId)) return emptyList()
        // 直接取缓存池里该边界图元的 CutCurve，避免每个 touch move 重复折线化
        val boundaryCurves = ensureTrimExtendBoundaryPool().filter { it.ownerIndex == boundaryIdx }
        if (boundaryCurves.isEmpty()) return emptyList()
        val eps = trimExtendBoundaryEps
        return _selection.value.selectedIndices.sorted().mapNotNull { i ->
            val target = _primitives.getOrNull(i) ?: return@mapNotNull null
            if (!TrimGeometry.isExtendableTarget(target)) return@mapNotNull null
            val outcome = TrimGeometry.extendToBoundary(target, boundaryCurves, eps) ?: return@mapNotNull null
            TrimExtendBatchPlan(i, outcome)
        }
    }

    /**
     * EX 点边界批量优先判定：落点命中非选中可延伸目标的边界对象、且比到选中可延伸目标更近
     * （或没命中可延伸目标）时，返回该边界图元索引；否则返回 null（走单目标口径）。
     */
    private fun preferredClickedBoundaryIndex(point: Point2D): Int? {
        val boundaryHit = trimExtendBoundaryHit(point, excludeSelectedTargets = true) ?: return null
        val targetHit = trimExtendTargetHit(point)
        val target = targetHit?.let { _primitives.getOrNull(it.index) }
        if (targetHit != null && target != null && TrimGeometry.isExtendableTarget(target) &&
            targetHit.distance <= boundaryHit.distance) return null
        return boundaryHit.index
    }

    /** TR/EX 替换掉目标图元后，同步重映射选区索引（其余选中项跟着 _primitives 重排）并刷新选框。 */
    private fun remapSelectionAfterReplace(targetIndex: Int, replacementCount: Int) {
        val sel = _selection.value
        val remapped = TrimExtend.remapSelectionAfterReplace(sel.selectedIndices, targetIndex, replacementCount)
        _selection.value = sel.copy(
            selectedIndices = remapped.selectedIndices,
            bounds = computeSelectionBounds(remapped.selectedIndices),
            rotation = computeSelectionRotation(remapped.selectedIndices)
        )
    }

    /** 原地替换目标图元（索引不变）后刷新选区包围盒/旋转。 */
    private fun refreshSelectionFrame() {
        val sel = _selection.value
        _selection.value = sel.copy(
            bounds = computeSelectionBounds(sel.selectedIndices),
            rotation = computeSelectionRotation(sel.selectedIndices)
        )
    }

    /** 折线世界长度（EX 批量预览挑最短一条用）。 */
    private fun polylineLength(pts: List<Point2D>): Float {
        var total = 0f
        for (i in 1 until pts.size) {
            val dx = pts[i].x - pts[i - 1].x
            val dy = pts[i].y - pts[i - 1].y
            total += sqrt(dx * dx + dy * dy)
        }
        return total
    }

    /** 命令态预览（手指落下/移动时算）：TR = 要剪掉的段（可能多段）；EX = 延长到边界的折线。 */
    private fun computeTrimExtendPreview(point: Point2D): TrimExtendPreview? {
        val mode = _trimExtendMode.value ?: return null
        if (mode == TrimExtendMode.EXTEND) {
            val boundaryIdx = preferredClickedBoundaryIndex(point)
            if (boundaryIdx != null) {
                val batch = collectBoundaryExtends(boundaryIdx)
                val plan = batch.minByOrNull { polylineLength(it.outcome.addedPreview) } ?: return null
                return TrimExtendPreview(mode, listOf(plan.outcome.addedPreview))
            }
        }
        val idx = trimExtendTargetIndex(point) ?: return null
        val target = _primitives.getOrNull(idx) ?: return null
        val boundaries = trimExtendBoundariesFor(idx)
        val eps = trimExtendBoundaryEps
        return when (mode) {
            TrimExtendMode.TRIM -> {
                val outcome = TrimGeometry.trimAt(target, point, boundaries, eps) ?: return null
                TrimExtendPreview(mode, listOf(outcome.removedPreview))
            }
            TrimExtendMode.EXTEND -> {
                val outcome = TrimGeometry.extendAt(target, point, boundaries, eps) ?: return null
                TrimExtendPreview(mode, listOf(outcome.addedPreview))
            }
        }
    }

    /**
     * 命令态抬手：按落点执行一次修剪/延伸 → 压一条撤销；执行完成或失败都不退出命令态、不清选区，
     * 选区索引跟着图元替换重映射，可继续点选下一个目标（或同一目标另一段）。
     */
    private fun commitTrimExtend() {
        val mode = _trimExtendMode.value ?: return
        val point = trimExtendPoint
        trimExtendPoint = null
        _trimExtendPreview.value = null
        if (point == null) return
        // EX 优先处理「点中非选中可延伸目标的边界对象」：批量延伸选区里所有可延伸目标，一次一条撤销
        if (mode == TrimExtendMode.EXTEND) {
            val boundaryIdx = preferredClickedBoundaryIndex(point)
            if (boundaryIdx != null) {
                val plans = collectBoundaryExtends(boundaryIdx)
                if (plans.isNotEmpty()) {
                    pushUndo()
                    for (item in plans) {
                        if (item.targetIndex in _primitives.indices) {
                            _primitives[item.targetIndex] = item.outcome.replacement
                        }
                    }
                    for (item in plans) remapSelectionAfterReplace(item.targetIndex, 1)
                    refreshSelectionFrame()
                    hasUnsavedChanges = true
                    trimExtendBoundaryCache = null
                    autoSave()
                    return
                }
                val hasExtendable = _selection.value.selectedIndices.any { i ->
                    _primitives.getOrNull(i)?.let { TrimGeometry.isExtendableTarget(it) } == true
                }
                _fillMessage.value = if (!hasExtendable) {
                    "请先选中可延伸的图形（直线/圆弧/开放手绘/多段线）"
                } else {
                    "这个方向没有可延伸到的边界"
                }
                return
            }
        }
        val idx = trimExtendTargetHit(point)?.index
        val target = idx?.let { _primitives.getOrNull(it) }
        if (idx != null && target != null) {
            val boundaries = trimExtendBoundariesFor(idx)
            val eps = trimExtendBoundaryEps
            when (mode) {
                TrimExtendMode.TRIM -> {
                    val outcome = TrimGeometry.trimAt(target, point, boundaries, eps)
                    if (outcome == null) {
                        _fillMessage.value = "这里没有可修剪的（线没交到边界）"
                        return
                    }
                    pushUndo()
                    _primitives.removeAt(idx)
                    _primitives.addAll(idx, outcome.replacements)
                    remapSelectionAfterReplace(idx, outcome.replacements.size)
                }
                TrimExtendMode.EXTEND -> {
                    val outcome = TrimGeometry.extendAt(target, point, boundaries, eps)
                    if (outcome == null) {
                        _fillMessage.value = "这个方向没有可延伸到的边界"
                        return
                    }
                    pushUndo()
                    _primitives[idx] = outcome.replacement
                    remapSelectionAfterReplace(idx, 1)
                }
            }
            hasUnsavedChanges = true
            trimExtendBoundaryCache = null
            autoSave()
            return
        }
        // 落点不在选中目标旁：EX 给提示但不退出命令态/不清选区
        if (mode == TrimExtendMode.EXTEND) {
            val hasExtendable = _selection.value.selectedIndices.any { i ->
                _primitives.getOrNull(i)?.let { TrimGeometry.isExtendableTarget(it) } == true
            }
            _fillMessage.value = when {
                !hasExtendable -> "请先选中可延伸的图形（直线/圆弧/开放手绘/多段线）"
                trimExtendBoundaryIndex(point) == null -> "请点要延伸的那一端或边界对象"
                else -> "这个方向没有可延伸到的边界"
            }
            return
        }
        // 修剪落点在空白处（没点到选中的目标）：不改动、留在命令态
    }

    // ═══════════════════════════════════════════════════════
    //  OFFSET 偏移命令态（选中可偏移对象 → 点「偏移」→ 点要偏的一侧生成副本，可连续）
    // ═══════════════════════════════════════════════════════

    /** 进入偏移命令态：选区里要有可偏移对象（直线/正圆/正圆弧/矩形/多段线，含弧段多段线可偏移）。 */
    fun beginOffsetMode() {
        val hasTarget = _selection.value.selectedIndices.any { i ->
            _primitives.getOrNull(i)?.let { OffsetOps.isOffsettable(it) } == true
        }
        if (!hasTarget) {
            _fillMessage.value = "请先选中可偏移的图形（直线/正圆/圆弧/矩形/多段线）"
            return
        }
        if (_trimExtendMode.value != null) cancelTrimExtend()
        if (_stretchStage.value != null) cancelStretch()
        _offsetMode.value = true
        _offsetPreview.value = null
        offsetPoint = null
        offsetHitIndex = -1
    }

    /** 退出偏移命令态（取消按钮 / 返回键 / 切工具 / 清选区 / 撤销重做 / 图层操作 / 清空 / 选择动作 / 临时橡皮）。 */
    fun cancelOffsetMode() {
        _offsetMode.value = false
        _offsetPreview.value = null
        offsetPoint = null
        offsetHitIndex = -1
    }

    /** 设置偏移距离（世界单位 > 0，非法/≤0 忽略）；持久化到会话设置。 */
    fun setOffsetDistance(value: Float) {
        if (!value.isFinite() || value <= 0f) return
        _offsetDistance.value = value
        saveSettings()
    }

    private data class OffsetHit(val index: Int, val distance: Float)

    /** 命令态命中：扫选区里 isOffsettable 的图元，容差同点选（屏幕 40px），最近者胜。 */
    private fun offsetTargetHit(point: Point2D): OffsetHit? {
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        for (i in _selection.value.selectedIndices) {
            val p = _primitives.getOrNull(i) ?: continue
            if (!OffsetOps.isOffsettable(p)) continue
            val d = p.distanceTo(point)
            if (d < bestDist) { bestDist = d; bestIdx = i }
        }
        val tol = 40f / canvasScale
        return if (bestIdx >= 0 && bestDist <= tol) OffsetHit(bestIdx, bestDist) else null
    }

    /** 命令态预览（手指落下/移动时算）：命中目标 → 按落点所在一侧偏移 distance；无命中/无解 → null。 */
    private fun computeOffsetPreview(point: Point2D): DrawingPrimitive? {
        val hit = offsetTargetHit(point)
        offsetHitIndex = hit?.index ?: -1
        val target = hit?.let { _primitives.getOrNull(it.index) } ?: return null
        return OffsetOps.offsetBy(target, point, _offsetDistance.value)
    }

    /**
     * 命令态抬手：有预览 → 压一条撤销、把新副本追加到 _primitives 末尾（避免选区索引平移）、
     * 源对象与选区保持（可连续偏移同一源）；不自动选中新对象；提交后仍留在命令态。
     */
    private fun commitOffset() {
        val point = offsetPoint
        offsetPoint = null
        val preview = _offsetPreview.value
        _offsetPreview.value = null
        val hitIdx = offsetHitIndex
        offsetHitIndex = -1
        if (preview == null) {
            _fillMessage.value = if (point != null && hitIdx >= 0) "偏移距离过大，无法向该侧偏移" else "请点对象的一侧"
            return
        }
        pushUndo()
        _primitives.add(preview)
        hasUnsavedChanges = true
        autoSave()
    }

    // ═══════════════════════════════════════════════════════
    //  S / 拉伸命令态（选中 → 按 S → 画框 → 拖框内顶点）
    // ═══════════════════════════════════════════════════════

    /** 进入 S（拉伸）命令态：选区里要有可拉伸的对象（旋转矩形不在其内）。 */
    fun beginStretch() {
        if (_offsetMode.value) cancelOffsetMode()
        val ok = _selection.value.selectedIndices.any { i ->
            _primitives.getOrNull(i)?.let { StretchOps.isStretchable(it) } == true
        }
        if (!ok) { _fillMessage.value = "请先选中可拉伸的对象"; return }
        _stretchStage.value = StretchStage.WINDOW
        _stretchFrame.value = null
        stretchWindowStart = null
        stretchTargets = emptyList()
        stretchOriginals = emptyMap()
        stretchDragStart = null
        stretchUndoPushed = false
        stretchOrthoDrag.reset()
    }

    fun cancelStretch() {
        // 拖动过程中被主动退出（取消按钮 / 返回 / 切工具 / 清选区）：已应用的位移保留并落盘，
        // 同时刷新选区包围盒（连续拉伸后图元已换位，旧包围盒会过期）
        if (_stretchStage.value == StretchStage.DRAG && stretchUndoPushed) commitStretchProgress()
        _stretchStage.value = null
        _stretchFrame.value = null
        stretchWindowStart = null
        stretchTargets = emptyList()
        stretchOriginals = emptyMap()
        stretchDragStart = null
        stretchUndoPushed = false
        stretchOrthoDrag.reset()
    }

    private fun stretchTouchDown(point: Point2D) {
        when (_stretchStage.value) {
            StretchStage.WINDOW -> {
                stretchWindowStart = point
                _stretchFrame.value = SelectionState(
                    isActive = true,
                    selStartX = point.x, selStartY = point.y,
                    selEndX = point.x, selEndY = point.y
                )
            }
            StretchStage.DRAG -> {
                stretchDragStart = point
                stretchOrthoDrag.begin(point.x, point.y)
                stretchUndoPushed = false
                // 每次拖动从当前图元状态起算（连续拉伸承接上一次结果，而不是回到最初框选时的原样）
                stretchOriginals = stretchTargets.mapNotNull { t ->
                    _primitives.getOrNull(t.index)?.let { t.index to it }
                }.toMap()
            }
            null -> {}
        }
    }

    private fun stretchTouchMove(point: Point2D) {
        when (_stretchStage.value) {
            StretchStage.WINDOW -> {
                val f = _stretchFrame.value ?: return
                _stretchFrame.value = f.copy(selEndX = point.x, selEndY = point.y)
            }
            StretchStage.DRAG -> {
                stretchDragStart ?: return
                // 正交开启时按会话累计约束后的绝对位移；关闭时即自由拖的绝对位移（与旧行为一致）
                val (dx, dy) = stretchOrthoDrag.track(point.x, point.y, _orthoMode.value, canvasScale)
                // 死区：屏幕内 3px 不动（防纯点按误拉伸）；按实际生效位移判定，正交锁轴后垂直拖动不误压撤销
                val dead = screenLenToWorld(3f, canvasScale)
                if (!stretchUndoPushed && dx * dx + dy * dy < dead * dead) return
                if (!stretchUndoPushed) { pushUndo(); stretchUndoPushed = true }
                applyStretch(dx, dy)
            }
            null -> {}
        }
    }

    private fun stretchTouchEnd() {
        when (_stretchStage.value) {
            StretchStage.WINDOW -> {
                val f = _stretchFrame.value
                if (f == null) { cancelStretch(); return }
                val w = kotlin.math.abs(f.selEndX - f.selStartX)
                val h = kotlin.math.abs(f.selEndY - f.selStartY)
                val minSize = screenLenToWorld(5f, canvasScale)
                // 太小（点按）→ 取消
                if (w < minSize && h < minSize) { cancelStretch(); return }
                val bounds = Bounds(
                    minOf(f.selStartX, f.selEndX), minOf(f.selStartY, f.selEndY),
                    maxOf(f.selStartX, f.selEndX), maxOf(f.selStartY, f.selEndY)
                )
                val targets = StretchOps.selectTargets(_primitives, _selection.value.selectedIndices, bounds)
                if (targets.isEmpty()) {
                    _fillMessage.value = "框里没有可拉伸的顶点"
                    _stretchFrame.value = null
                    stretchWindowStart = null
                    return   // 留在 WINDOW 阶段，可重新画框
                }
                stretchTargets = targets
                stretchOriginals = targets.associate { it.index to _primitives[it.index] }
                _stretchFrame.value = null
                stretchDragStart = null
                stretchUndoPushed = false
                _stretchStage.value = StretchStage.DRAG
            }
            StretchStage.DRAG -> {
                if (stretchUndoPushed) commitStretchProgress()
                // 松手后留在 DRAG：同一批被框中的顶点保持选中，可直接继续下一次拖动
                stretchDragStart = null
                stretchUndoPushed = false
                stretchOrthoDrag.reset()
            }
            null -> {}
        }
    }

    private fun stretchTouchCancel() {
        when (_stretchStage.value) {
            StretchStage.WINDOW -> {
                _stretchFrame.value = null
                stretchWindowStart = null
            }
            StretchStage.DRAG -> {
                // 双指缩放等打断：已应用的位移保留并提交（不静默丢掉用户已看到的改动）
                val pushed = stretchUndoPushed
                cancelStretch()
                if (pushed) clearSelection()
            }
            null -> {}
        }
    }

    /** 一次拖动结束（或带未提交位移退出）：落盘 + 同步选区包围盒；撤销快照仍由首次移动时压入。 */
    private fun commitStretchProgress() {
        hasUnsavedChanges = true
        autoSave()
        val sel = _selection.value
        if (sel.selectedIndices.isNotEmpty()) {
            _selection.value = sel.copy(
                bounds = computeSelectionBounds(sel.selectedIndices),
                rotation = computeSelectionRotation(sel.selectedIndices)
            )
        }
    }

    /** 按绝对位移 (dx,dy) 从「本次拖动开始时的图元」重算并写回（拖动中反复调用不累积误差）。 */
    private fun applyStretch(dx: Float, dy: Float) {
        for (t in stretchTargets) {
            val orig = stretchOriginals[t.index] ?: continue
            val np = StretchOps.shift(orig, t.vertices, dx, dy) ?: continue
            if (t.index < _primitives.size) _primitives[t.index] = np
        }
    }

    /** Returns counts of each primitive type in the current selection, keyed by display name. */
    fun getSelectionTypeCounts(): Map<String, Int> {
        val counts = linkedMapOf<String, Int>()
        for (i in _selection.value.selectedIndices.sorted()) {
            if (i >= _primitives.size) continue
            val name = _primitives[i].typeName
            counts[name] = (counts[name] ?: 0) + 1
        }
        return counts
    }

    /** Filter selection to specific indices (used by type filter dialog). */
    fun filterSelectionToIndices(indices: Set<Int>) {
        if (indices.isEmpty()) { clearSelection(); return }
        _selection.value = _selection.value.copy(
            selectedIndices = indices,
            bounds = computeSelectionBounds(indices),
            rotation = computeSelectionRotation(indices)
        )
        syncSelectedPolylineVertex()
    }

    fun moveSelectedPrimitives(dx: Float, dy: Float) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        val (mDx, mDy) = applyOrthoConstraint(dx, dy, forceNewSession = _transformState == null)
        if (_transformState == null) {
            beginSelectionTransformSession(indices)
        }
        _selection.value = _selection.value.movedBy(mDx, mDy)
    }

    // ═══════════════════════════════════════════════════════
    //  选择态：单选直线拖端点（直接烘焙几何，与待确认端点拖拽同口径）
    // ═══════════════════════════════════════════════════════

    /** 一次端点拖动会话只压一次撤销快照（松手由 finishSelectionDrag 复位） */
    private var lineEndpointUndoPushed = false
    /** 一次圆弧手柄拖动会话只压一次撤销快照（松手由 finishSelectionDrag 复位） */
    private var arcHandleUndoPushed = false

    /**
     * 单选直线拖动端点：直接改图元几何（不走 selection 变换参数），另一端固定。
     * 零长保护：两端屏幕距离小于 6dp 不写回，避免拖出一条看不见的线。
     */
    fun moveSelectedLineEndpoint(isStart: Boolean, x: Float, y: Float) {
        val idx = _selection.value.selectedIndices.singleOrNull() ?: return
        val p = _primitives.getOrNull(idx) as? DrawingPrimitive.LinePrimitive ?: return
        val minLen = screenLenToWorld(6f, _canvasScale.value)
        // 零长保护与端点改写算法在 SelectionTransformOps.dragLineEndpoint（块编辑器共用）
        val np = dragLineEndpoint(p, isStart, x, y, minLen) ?: return
        if (!lineEndpointUndoPushed) { pushUndo(); lineEndpointUndoPushed = true }
        _primitives[idx] = np
        // 端点改了，选择框必须跟着走，否则后续阵列/缩放仍按旧包围盒计算
        _selection.value = _selection.value.copy(
            bounds = computeSelectionBounds(setOf(idx)),
            rotation = computeSelectionRotation(setOf(idx))
        )
        hasUnsavedChanges = true
    }

    /**
     * 单选圆弧手柄直接写回（ArcEditOverlay 回调）：保留原图元样式字段，只改几何；
     * 一次拖动会话只压一条撤销（松手由 finishSelectionDrag 复位并落盘）。
     */
    fun updateSelectedArcPrimitive(newArc: DrawingPrimitive.ArcPrimitive) {
        val idx = _selection.value.selectedIndices.singleOrNull() ?: return
        val cur = _primitives.getOrNull(idx) as? DrawingPrimitive.ArcPrimitive ?: return
        val spec = newArc.toArcSpec()
        // 非法几何 / 整圆脏数据不写回，保持上一有效帧
        if (!ArcMath.isRenderable(spec) || ArcMath.isFullTurn(spec)) return
        val fixed = newArc.copy(
            color = cur.color,
            strokeWidth = cur.strokeWidth,
            layerId = cur.layerId,
            lineStyle = cur.lineStyle,
            lineScaleFactor = cur.lineScaleFactor
        )
        if (!arcHandleUndoPushed) { pushUndo(); arcHandleUndoPushed = true }
        _primitives[idx] = fixed
        // 几何改了，选择框/朝向必须跟着刷新（后续阵列/缩放/旋转按新包围盒计算）
        _selection.value = _selection.value.copy(
            bounds = computeSelectionBounds(setOf(idx)),
            rotation = computeSelectionRotation(setOf(idx))
        )
        hasUnsavedChanges = true
    }

    /** 一次选择拖动结束：端点会话标记复位；有未收尾的变换会话先烘焙，再落盘。 */
    fun finishSelectionDrag() {
        lineEndpointUndoPushed = false
        arcHandleUndoPushed = false
        polylineHandleUndoPushed = false
        if (_transformState != null) {
            finalizeSelectionTransform()
            return
        }
        autoSave()
    }

    fun scaleSelectedPrimitives(sx: Float, sy: Float) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        if (_transformState == null) {
            beginSelectionTransformSession(indices)
        }
        _selection.value = _selection.value.scaledBy(sx, sy)
    }

    /** 开启一次选择变换会话（首次变换：快照 + 一次 undo）。 */
    private fun beginSelectionTransformSession(indices: Set<Int>) {
        if (_transformState != null) return
        val s = _selection.value
        val session = snapshotSelectionTransform(indices, _primitives, s)
        _transformState = session
        _selection.value = s.startingAt(session)
        pushUndo()
    }

    /** 正交步进旋转（选择态）：精确 ±90°，不走 45° 吸附余量；UI 之后调 finalizeSelectionTransform()。 */
    fun stepRotateSelected(delta: Float) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        beginSelectionTransformSession(indices)
        _selection.value = _selection.value.stepRotate(delta, _selRotSnap)
    }

    fun rotateSelectedPrimitives(rotation: Float) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        beginSelectionTransformSession(indices)
        // 正交：旋转吸附 45° 档（算法在 SelectionTransformOps.rotateBy，块编辑器共用）
        _selection.value = _selection.value.rotateBy(rotation, _orthoMode.value, _selRotSnap)
    }

    /** 方向键微调：对选中图形做小步平移（连续微调会话 0.7s 内合并为一次 undo；结束后延迟自动保存）。 */
    private val _nudgeGate = NudgeUndoGate()
    private var _nudgeSaveJob: kotlinx.coroutines.Job? = null

    fun nudgeSelection(dx: Float, dy: Float) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        if (_nudgeGate.shouldPushUndo()) pushUndo()
        for (i in indices) {
            val p = _primitives.getOrNull(i) ?: continue
            _primitives[i] = p.shiftPrimitive(dx, dy)
        }
        _selection.value = _selection.value.copy(
            bounds = _selection.value.bounds.shiftedBy(dx, dy),
            initialBounds = null
        )
        hasUnsavedChanges = true
        _nudgeSaveJob?.cancel()
        _nudgeSaveJob = viewModelScope.launch {
            kotlinx.coroutines.delay(700L)
            autoSave()
        }
    }

    /** 选择模式中间手柄拖拽：矩形/圆拉边（对边/对点固定），直线拉端点（另一端固定）。
     *  [amount] 为世界坐标位移（PFO 已做 padding 修正，与手指 1:1）。
     *  [edgeIndex] 为 PFO 中点索引 [top,bottom,left,right]（直线为 [起点侧, 终点侧]）。 */
    fun midpointDragSelected(edgeIndex: Int, amount: Float) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return

        // 首次拖拽：推 undo + 记录快照（整个拖拽手势只记一次，保留快照防止 finalize 回退逻辑误判）
        if (_transformState == null) {
            pushUndo()
            val s = _selection.value
            _transformState = snapshotSelectionTransform(indices, _primitives, s)
            // 同步 SelectionState 的变换起始值：预览 transformEdit 用 sel.start* 算增量，
            // 不更新会残留上一个手势的旧旋转/偏移，导致预览偏转、整体位移
            _selection.value = _selection.value.copy(
                startRotation = s.rotation,
                startScaleX = s.selScaleX, startScaleY = s.selScaleY,
                startX = s.selOffsetX, startY = s.selOffsetY
            )
            _rectMidpointActive = true
            // 首帧：规范化 corners + 锁定被拖边身份（越界翻转修复）
            lockRectDragTargets(indices, edgeIndex)
        }

        // 按类型分发：矩形→dragEdge（对边固定），圆/椭圆→dragEdge（对向顶点固定），直线→拉端点
        for (idx in indices) {
            when (val p = _primitives.getOrNull(idx)) {
                is DrawingPrimitive.RectanglePrimitive -> {
                    // 锁定身份版：固定两点索引 + 首帧法向（越过对边自然翻转、不再换边乱动）
                    _primitives[idx] = applyLockedRectDrag(_rectDragLock, p, edgeIndex, amount)
                }
                is DrawingPrimitive.CirclePrimitive -> {
                    val np = p.dragEdge(edgeIndex.coerceIn(0, 3), amount)
                    _primitives[idx] = np
                    // 手柄跟随被拖顶点（带符号半径）：拉过圆心时手柄连续穿过、不跳对面
                    _rectDragHandleWorld.value = circleDragHandleWorld(np, edgeIndex)
                }
                is DrawingPrimitive.LinePrimitive -> {
                    val dx = p.endX - p.startX; val dy = p.endY - p.startY
                    val len = kotlin.math.sqrt(dx * dx + dy * dy)
                    if (len > 0.001f) {
                        val ux = dx / len; val uy = dy / len
                        _primitives[idx] = if (edgeIndex == 0)
                            p.copy(startX = p.startX - ux * amount, startY = p.startY - uy * amount)
                        else
                            p.copy(endX = p.endX + ux * amount, endY = p.endY + uy * amount)
                    }
                }
                else -> {}
            }
        }

        // 更新"被拖边中点"（世界坐标）供 PFO 让被拖手柄跟随显示
        updateRectDragHandleWorld(indices)

        // 重算选中框包围盒（跟随矩形当前位置，包围盒始终包裹元素）。
        // 注：对单选矩形此处产出"局部 AABB"（computeBounds 不含旋转），
        // 与 PFO「局部 AABB + frameRotation」的约定一致；当前该值仅中心被消费（局部/世界 AABB 中心相同），
        // 不要改成 worldBounds——否则与 frameRotation 叠加有双重旋转隐患。
        // 真正需要世界范围的消费者（如多选合并）请显式调用 worldBounds()。
        val newBounds = unionLocalBounds(_primitives, indices) ?: _selection.value.bounds ?: Bounds(0f, 0f, 100f, 100f)

        // 设置 PFO 选框匹配新矩形（重置 scale/offset，已在角点上直接烘焙）
        _selection.value = _selection.value.copy(
            bounds = newBounds,
            selScaleX = 1f, selScaleY = 1f,
            selOffsetX = 0f, selOffsetY = 0f,
            isTransforming = true
        )
        hasUnsavedChanges = true
    }

    // ── 矩形中点拖拽 锁定实现（2026-10-13，越界翻转修复）──────────────────
    // 锁定状态与算法在 SelectionTransformOps.RectDragLock（块编辑器共用），此处只持有一份实例（见字段区）。

    /** 首帧：规范化 corners 顺序 + 锁定"被拖边身份"（两点索引 / 旋转带符号状态） */
    private fun lockRectDragTargets(indices: Set<Int>, pfoEdgeIndex: Int) {
        val single = indices.singleOrNull()
        val p = single?.let { _primitives.getOrNull(it) } as? DrawingPrimitive.RectanglePrimitive
        val normalized = lockRectDragTargets(_rectDragLock, p, pfoEdgeIndex)
        if (normalized != null && single != null) _primitives[single] = normalized
    }

    /** 更新"被拖边中点"（世界坐标），供 PFO 让被拖手柄跟随显示 */
    private fun updateRectDragHandleWorld(indices: Set<Int>) {
        val single = indices.singleOrNull()
        val prim = single?.let { _primitives.getOrNull(it) }
        // 圆：拖动分支内已设置"被拖顶点"的跟随位置——此处不得清空（否则 override 失效=过圆心跳变回归）
        if (prim is DrawingPrimitive.CirclePrimitive) return
        _rectDragHandleWorld.value = rectDragEdgeHandleWorld(_rectDragLock, prim)
    }

    /** 选择变换实时生效：清除快照但保留旋转（包围盒已更新）。 */
    fun finalizeSelectionTransform() {
        val ts = _transformState
        val s = _selection.value
        // 松手烘焙算法在 SelectionTransformOps.bakeSelectionTransform（块编辑器共用）
        val bake = bakeSelectionTransform(ts, s, _rectMidpointActive)
        for ((i, p) in bake.baked) {
            if (i < _primitives.size) _primitives[i] = p
        }
        _transformState = null
        _rectMidpointActive = false
        clearRectDragLocks()
        // 松手后按烘焙结果同步 bounds（平移+缩放已折算进 bake.bounds），不从基元重算，
        // 避免旋转后的 AABB 与选框 rotation 叠加造成二次旋转
        _selection.value = s.copy(
            isTransforming = false,
            initialBounds = null,
            bounds = bake.bounds,
            // Keep the accumulated rotation so the selection frame stays oriented.
            // It is NOT reset — the baked primitives carry their own intrinsic rotation
            // which computeSelectionRotation will reflect for the next fresh selection.
            rotation = bake.rotation ?: computeSelectionRotation(s.selectedIndices),
            selScaleX = 1f, selScaleY = 1f,
            selOffsetX = 0f, selOffsetY = 0f
        )
        autoSave()
    }

    // ═══════════════════════════════════════════════════════
    //  选择动作（剪切/复制/粘贴/删除）
    // ═══════════════════════════════════════════════════════

    fun executeSelectionAction(action: SelectionAction) {
        // 选择动作会改写选区/删除图元（索引变化）：先退出偏移命令态，避免选区悬空错位
        if (_offsetMode.value) cancelOffsetMode()
        when (action) {
            SelectionAction.PROPERTIES -> {
                if (_selection.value.selectedIndices.isEmpty()) return
                _showPropertiesDlg.value = true
                return  // 不清除选择、不记撤销
            }
            SelectionAction.ARRAY -> {
                if (_selection.value.selectedIndices.isEmpty()) return
                // 每次打开重置：1行1列（无额外拷贝）+ 默认间距，避免上次阵列太远找不到手柄
                arrayRows.intValue = 1
                arrayCols.intValue = 1
                arrayGapX.floatValue = 80f
                arrayGapY.floatValue = 80f
                // 初始手柄方向：竖屏默认右下，横屏默认左下（其余阵列逻辑不变）
                arrayDirX.intValue = if (_isLandscape.value) -1 else 1
                arrayDirY.intValue = 1
                _arrayActive.value = true
                return  // enter array preview mode
            }
            else -> {}
        }
        // 选择动作会改写选区/删除图元（索引变化）：先退出 TR/EX 命令态，避免选区悬空错位
        if (_trimExtendMode.value != null) cancelTrimExtend()
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        clearPolylineEditState()
        pushUndo()
        when (action) {
            SelectionAction.DELETE -> {
                for (i in indices.sortedDescending()) _primitives.removeAt(i)
            }
            SelectionAction.COPY -> {
                _clipboard.clear()
                _clipboard.addAll(indices.map { i -> _primitives[i].deepCopy() })
                val beforeSize = _primitives.size
                for (cp in _clipboard) _primitives.add(cp.shiftPrimitive(30f, 30f))
                val newIndices = (beforeSize until _primitives.size).toSet()
                _selection.value = SelectionState(selectedIndices = newIndices, bounds = computeSelectionBounds(newIndices),
                    rotation = computeSelectionRotation(newIndices),
                    hideMidpoints = hideMidpointsForSelection(_primitives, newIndices))
                autoSave(); return
            }
            SelectionAction.CUT -> {
                _clipboard.clear()
                _clipboard.addAll(indices.map { i -> _primitives[i].deepCopy() })
                for (i in indices.sortedDescending()) _primitives.removeAt(i)
                _selection.value = SelectionState()
                autoSave(); return
            }
            SelectionAction.PASTE -> {
                val newIndices = pasteClipboard()
                if (newIndices.isNotEmpty()) {
                    _selection.value = SelectionState(selectedIndices = newIndices, bounds = computeSelectionBounds(newIndices),
                        rotation = computeSelectionRotation(newIndices),
                        hideMidpoints = hideMidpointsForSelection(_primitives, newIndices))
                }
                autoSave(); return
            }
            SelectionAction.MIRROR -> {
                val bounds = computeSelectionBounds(indices) ?: return
                val cx = (bounds.minX + bounds.maxX) / 2f
                val cy = (bounds.minY + bounds.maxY) / 2f
                // 横屏模式：镜像基准线从竖直轴改为水平轴（翻转 y）
                for (i in indices) {
                    val p = _primitives[i]
                    _primitives[i] = p.mirrorPrimitive(cx, cy, flipY = _isLandscape.value)
                }
                _selection.value = _selection.value.copy(
                    bounds = computeSelectionBounds(indices),
                    // 块/矩形镜像后 rotation 取反，选框角必须跟着刷新（否则框朝向停在旧角度）
                    rotation = computeSelectionRotation(indices)
                )
                autoSave(); return
            }
            else -> {}
        }
        _selection.value = SelectionState()
        autoSave()
    }

    /**
     * 「合并」：把选中的多个闭合图形按并集合并成并集外轮廓（一条或多条闭合手绘路径），原图元被替换。
     * 闭合图形含矩形、圆/椭圆、闭合手绘（显式闭合或首尾收口）、填充区域；结果统一为 isClosed=true 的
     * FreehandPath，之后还能继续合并、被填充工具按闭合图元对待。失败只走现有一次性提示，不改动画布数据。
     */
    fun mergeSelectedShapes() {
        val indices = _selection.value.selectedIndices
        if (indices.size < 2) return
        val selected = indices.map { _primitives.getOrNull(it) }
        // 与按钮显隐条件一致：只接受可参与并集的闭合图形
        if (selected.any { it == null || !isUnionMergeablePrimitive(it) }) return
        val shapes = selected.filterNotNull()

        // 各图元转世界坐标路径后依次求并集（复用 closedPrimitivePath 与填充工具同款 Path.op 几何）
        var unionPath: android.graphics.Path? = null
        for (p in shapes) {
            val pp = closedPrimitivePath(p)
            if (pp == null) {
                _fillMessage.value = "无法合并：并集计算失败"
                return
            }
            if (unionPath == null) {
                unionPath = android.graphics.Path(pp)
            } else {
                val next = android.graphics.Path(unionPath)
                if (!next.op(pp, android.graphics.Path.Op.UNION)) {
                    _fillMessage.value = "无法合并：并集计算失败"
                    return
                }
                unionPath = next
            }
        }
        val union = unionPath ?: return
        if (union.isEmpty) {
            _fillMessage.value = "无法合并：并集为空"
            return
        }

        // 并集可能有多条独立轮廓（如互不相交的图形）：每条轮廓单独生成一条闭合 FreehandPath。
        // 优先直接读取并集路径的精确几何：直线端点就是真实顶点，不依赖采样相位；
        // 逐段读取不可用、或结果与路径自身的包围盒对不上时，退回等距采样 + 启发式还原
        val bounds = android.graphics.RectF().also { union.computeBounds(it, true) }
        val exact = pathToOutlines(union)?.mapNotNull { outlineToContour(it) }
        val simplified = if (exact != null && contoursMatchBounds(exact, bounds.left, bounds.top, bounds.right, bounds.bottom)) {
            exact
        } else {
            if (exact != null) warnExactOutlineUnused("提取结果的包围盒与并集包围盒不符")
            val contours = pathToContours(union)
            if (contours.isEmpty()) {
                _fillMessage.value = "无法合并：并集为空"
                return
            }
            // 采样点列不能直接画：先整理成折线顶点并标出尖角，曲线段的采样点保留给渲染端做平滑
            contours.map { simplifyContour(it) }
        }
        if (simplified.any { it.points.size < 3 }) {
            _fillMessage.value = "无法合并：轮廓退化"
            return
        }

        // 线型/颜色/图层等样式沿用第一个选中图元。填充区域本身没有描边宽度（strokeWidth=0），
        // 若它是第一个选中项，合并出的闭合轮廓需要可见描边：描边宽度取其它选中图元或当前画笔线宽。
        val style = shapes.first()
        val mergedStrokeWidth = if (style.strokeWidth > 0f) style.strokeWidth
            else shapes.firstOrNull { it.strokeWidth > 0f }?.strokeWidth ?: _currentStrokeWidth.value
        val merged = simplified.map { sc ->
            DrawingPrimitive.FreehandPath(
                points = sc.points,
                isClosed = true,
                color = style.color,
                strokeWidth = mergedStrokeWidth,
                layerId = style.layerId,
                lineStyle = style.lineStyle,
                lineScaleFactor = style.lineScaleFactor,
                sharpCorners = sc.sharpCorners
            )
        }

        // 先压撤销快照（保留合并前的图元与选中态），一次撤销即可回到原图元
        pushUndo()
        for (i in indices.sortedDescending()) _primitives.removeAt(i)
        val beforeSize = _primitives.size
        _primitives.addAll(merged)
        val newIndices = (beforeSize until _primitives.size).toSet()
        _selection.value = SelectionState(
            selectedIndices = newIndices,
            bounds = computeSelectionBounds(newIndices),
            rotation = computeSelectionRotation(newIndices)
        )
        _fillMessage.value = null
        autoSave()
    }

    /** 「连成多段线」端点配对容差：屏幕 11dp 折算到世界单位（随画布缩放）。 */
    private fun joinEndpointToleranceWorld(): Float {
        val cs = _canvasScale.value.coerceAtLeast(CANVAS_SCALE_MIN)
        val d = polylineDensity()
        return if (d.isFinite() && d > 0f) JOIN_ENDPOINTS_TOLERANCE_DP * d / cs else 0f
    }

    /**
     * 「连成多段线」：把选中的多条首尾相接的直线 / 正圆弧 / 开放多段线合成为一条多段线。
     *
     * 与「合并」同一替换模式：在最小选中下标处插入结果、删除其余选中图元，
     * 结果成为唯一选中项（刷新 bounds / rotation / hideMidpoints）。成功压一条撤销并落盘；
     * 失败只走一次性提示 [_fillMessage]，不弹窗、不改动画布数据。
     */
    fun joinSelectedIntoPolyline() {
        val indices = _selection.value.selectedIndices
        if (indices.size < 2) return
        if (!PolylineJoin.canJoinPolyline(_primitives.toList(), indices)) {
            _fillMessage.value = PolylineJoin.FAIL_UNSUPPORTED
            return
        }
        val sorted = indices.sorted()
        val selected = sorted.mapNotNull { _primitives.getOrNull(it) }
        if (selected.size != sorted.size) {
            _fillMessage.value = PolylineJoin.FAIL_UNSUPPORTED
            return
        }
        val outcome = PolylineJoin.join(selected, joinEndpointToleranceWorld())
        if (outcome is JoinOutcome.Failure) {
            _fillMessage.value = outcome.reason
            return
        }
        val joined = (outcome as JoinOutcome.Success).polyline

        val insertIndex = sorted.first()
        pushUndo()
        for (i in sorted.sortedDescending()) _primitives.removeAt(i)
        _primitives.add(insertIndex, joined)
        val newIndices = setOf(insertIndex)
        _selection.value = SelectionState(
            selectedIndices = newIndices,
            bounds = computeSelectionBounds(newIndices),
            rotation = computeSelectionRotation(newIndices),
            hideMidpoints = hideMidpointsForSelection(_primitives, newIndices)
        )
        clearPolylineEditState()
        _fillMessage.value = null
        hasUnsavedChanges = true
        autoSave()
    }

    /**
     * 「炸开」：把选中的块引用替换为其块定义内容图元（单层；嵌套块仍保留为块引用）。
     *
     * 仅当选区非空且全部是 BlockRefPrimitive 时执行（与浮动条按钮显隐同一条件函数）。
     * 块定义缺失或内容为空的块引用无法展开，保持原引用不动；若选区里全部是这类块则整次操作不改数据、
     * 不压撤销；若有部分成功则压一条撤销并提示跳过数量。结果选区为炸出的新图元（+ 被跳过的原块引用）。
     */
    fun explodeSelectedBlocks() {
        val result = explodeSelectedBlockRefs(
            primitives = _primitives.toList(),
            blockDefs = _blockDefs.toList(),
            selectedIndices = _selection.value.selectedIndices
        ) ?: return
        if (!result.changed) {
            _fillMessage.value = "无法炸开：块定义缺失或为空"
            return
        }
        // 一次操作只压一条撤销（快照包含炸开前的图元与选区）
        pushUndo()
        _primitives.clear()
        _primitives.addAll(result.primitives)
        _selection.value = SelectionState(
            selectedIndices = result.selectedIndices,
            bounds = computeSelectionBounds(result.selectedIndices),
            rotation = computeSelectionRotation(result.selectedIndices),
            hideMidpoints = hideMidpointsForSelection(result.primitives, result.selectedIndices)
        )
        _fillMessage.value = if (result.skippedCount > 0) {
            "已炸开；${result.skippedCount} 个块定义缺失或为空，已保持原样"
        } else null
        hasUnsavedChanges = true
        autoSave()
    }

    /** 阵列预览中拖动原始元素：直接平移选中基元并同步 bounds（幽灵预览跟随） */
    private var arrayDragLast: Point2D? = null
    /** 数字/文字/区间：按下时只记位置，松手才创建基元（避免双指缩放时第一个触点闪现预览） */
    private var labelPendingStart: Point2D? = null
    private var arrayDragUndoPushed = false

    private fun arrayDragSelected(dx: Float, dy: Float) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        for (i in indices) {
            val p = _primitives.getOrNull(i) ?: continue
            _primitives[i] = p.shiftPrimitive(dx, dy)
        }
        val b = _selection.value.bounds
        _selection.value = _selection.value.copy(
            bounds = b?.let { Bounds(it.minX + dx, it.minY + dy, it.maxX + dx, it.maxY + dy) }
        )
        hasUnsavedChanges = true
    }

    /** Execute array: duplicate the selected primitives in rows×cols grid. */
    fun executeArray() {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty()) return
        val rows = arrayRows.intValue
        val cols = arrayCols.intValue
        val gapX = arrayGapX.floatValue
        val gapY = arrayGapY.floatValue
        val dirX = arrayDirX.intValue
        val dirY = arrayDirY.intValue
        // 1行1列 = 无额外拷贝，直接退出，不产生空撤销
        if (rows * cols <= 1) { _arrayActive.value = false; return }
        pushUndo()
        val firstBounds = computeSelectionBounds(indices) ?: return
        val baseW = firstBounds.maxX - firstBounds.minX
        val baseH = firstBounds.maxY - firstBounds.minY
        val beforeSize = _primitives.size
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (r == 0 && c == 0) continue
                val dx = c * (baseW + gapX) * dirX
                val dy = r * (baseH + gapY) * dirY
                for (i in indices.sorted()) {
                    val p = _primitives[i]
                    _primitives.add(p.deepCopy().shiftPrimitive(dx, dy))
                }
            }
        }
        // 确认后同时选中新生成的元素和原始元素
        val newIndices = (beforeSize until _primitives.size).toSet()
        val all = indices + newIndices
        _selection.value = SelectionState(selectedIndices = all, bounds = computeSelectionBounds(all))
        _arrayActive.value = false
        autoSave()
    }

    fun cancelArray() {
        _arrayActive.value = false
    }

    private fun pasteClipboard(): Set<Int> {
        if (_clipboard.isEmpty()) return emptySet()
        val beforeSize = _primitives.size
        for (cp in _clipboard) _primitives.add(cp.shiftPrimitive(30f, 30f))
        return (beforeSize until _primitives.size).toSet()
    }

    // ═══════════════════════════════════════════════════════
    //  属性更新（选中元素）
    // ═══════════════════════════════════════════════════════

    fun getFirstSelectedColor(): Color {
        val idx = _selection.value.selectedIndices.firstOrNull() ?: return Color.Black
        return _primitives.getOrNull(idx)?.color ?: Color.Black
    }
    fun getFirstSelectedLineStyle(): LineStyle {
        val idx = _selection.value.selectedIndices.firstOrNull() ?: return LineStyle()
        return (_primitives.getOrNull(idx)?.lineStyle) ?: LineStyle()
    }
    fun getFirstSelectedLineScaleFactor(): Float {
        val idx = _selection.value.selectedIndices.firstOrNull() ?: return 1f
        return (_primitives.getOrNull(idx)?.lineScaleFactor) ?: 1f
    }

    // ─── 滑块类连续调节会话：一次会话（900ms 内）= 一个 undo 步 + 延迟自动保存 ──
    private var _sliderSessionTime = 0L
    private var _sliderSaveJob: kotlinx.coroutines.Job? = null

    private fun sliderSessionBegin() {
        val now = System.currentTimeMillis()
        if (now - _sliderSessionTime > 900L) pushUndo()
        _sliderSessionTime = now
    }

    private fun sliderSessionSave() {
        _sliderSaveJob?.cancel()
        _sliderSaveJob = viewModelScope.launch {
            kotlinx.coroutines.delay(900L)
            autoSave()
        }
    }

    /** 线型比例：把选中元素统一设为该值（连续调节合并为一次 undo、延迟保存） */
    fun updateSelectedLineScale(value: Float) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        val v = value.coerceIn(0.25f, 4f)
        sliderSessionBegin()
        for (i in indices.sortedDescending()) {
            _primitives[i] = _primitives[i].withLineScaleFactor(v)
        }
        hasUnsavedChanges = true
        sliderSessionSave()
    }

    fun updateSelectedColor(color: Color) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        pushUndo()
        for (i in indices.sortedDescending()) {
            _primitives[i] = _primitives[i].withColor(color)
        }; autoSave()
    }

    fun updateSelectedLineStyle(style: LineStyle) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        pushUndo()
        for (i in indices.sortedDescending()) {
            val p = _primitives[i]
            // 只换线型，保留每个元素自己的虚线间隔
            val ns = p.lineStyle.copy(type = style.type)
            _primitives[i] = when (p) {
                is DrawingPrimitive.FreehandPath -> p.copy(lineStyle = ns)
                is DrawingPrimitive.RectanglePrimitive -> p.copy(lineStyle = ns)
                is DrawingPrimitive.CirclePrimitive -> p.copy(lineStyle = ns)
                is DrawingPrimitive.LinePrimitive -> p.copy(lineStyle = ns)
                is DrawingPrimitive.ArcPrimitive -> p.copy(lineStyle = ns)
                is DrawingPrimitive.PolylinePrimitive -> p.copy(lineStyle = ns)
                is DrawingPrimitive.BlockRefPrimitive -> p.copy(lineStyle = ns)
                else -> p
            }
        }; autoSave()
    }

    /** 虚线间距倍率（1× = 默认 12/8）：无选中时改当前线型，之后画的虚线生效 */
    fun setCurrentDashScale(mult: Float) {
        val m = mult.coerceIn(0.5f, 5f)
        _currentLineStyle.value = _currentLineStyle.value.copy(
            dashLength = 12f * m, gapLength = 8f * m
        )
        saveSettings()
    }

    /** 虚线间距倍率：有选中时逐元素改间隔（连续调节合并 undo、延迟保存） */
    fun updateSelectedDashScale(mult: Float) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        val m = mult.coerceIn(0.5f, 5f)
        sliderSessionBegin()
        for (i in indices.sortedDescending()) {
            val p = _primitives[i]
            val ls = p.lineStyle.copy(dashLength = 12f * m, gapLength = 8f * m)
            _primitives[i] = when (p) {
                is DrawingPrimitive.FreehandPath -> p.copy(lineStyle = ls)
                is DrawingPrimitive.RectanglePrimitive -> p.copy(lineStyle = ls)
                is DrawingPrimitive.CirclePrimitive -> p.copy(lineStyle = ls)
                is DrawingPrimitive.LinePrimitive -> p.copy(lineStyle = ls)
                is DrawingPrimitive.ArcPrimitive -> p.copy(lineStyle = ls)
                is DrawingPrimitive.PolylinePrimitive -> p.copy(lineStyle = ls)
                is DrawingPrimitive.BlockRefPrimitive -> p.copy(lineStyle = ls)
                else -> p
            }
        }
        hasUnsavedChanges = true
        sliderSessionSave()
    }

    fun updateSelectedFontSize(fontSize: Float) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        sliderSessionBegin()
        val clamped = clampFontWorldSize(fontSize)
        for (i in indices.sortedDescending()) {
            when (val p = _primitives[i]) {
                is DrawingPrimitive.NumberLabelPrimitive -> _primitives[i] = p.copy(fontSize = clamped)
                is DrawingPrimitive.TextPrimitive -> _primitives[i] = p.copy(fontSize = clamped)
                is DrawingPrimitive.RangeLabelPrimitive -> _primitives[i] = p.copy(fontSize = clamped)
                else -> {}
            }
        }
        hasUnsavedChanges = true
        sliderSessionSave()
    }

    fun updateSelectedTextContent(text: String) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        pushUndo()
        for (i in indices.sortedDescending()) {
            val p = _primitives[i]
            if (p is DrawingPrimitive.TextPrimitive) {
                val updated = p.copy(text = text)
                // 内容是纯整数时后台自动转成数字格式（能 ±1、能搜到），否则保持文本——
                // 与新建文字（buildLabelPrimitive）同一判定，工具栏不再提供手动切换入口。
                _primitives[i] = NumberOps.toNumberLabel(updated) ?: updated
            }
        }
        // 文字宽度随内容变化，选择框必须同步重算，否则框停在旧尺寸
        _selection.value = _selection.value.copy(
            bounds = computeSelectionBounds(indices),
            rotation = computeSelectionRotation(indices)
        )
        autoSave()
    }

    /**
     * 编辑选中数字（数字图元的编辑弹窗共用入口）：
     * 整数（含负数，数字图元允许为负）按数字更新；含其他字符（字母、小数、前导零编号等）时
     * 自动转成文字图元，内容原样保留——与「文字改内容时自动转数字」（updateSelectedTextContent）对称。
     * 这里用带符号判定：数字图元本身可以是负数（±1 能减到 0 以下），
     * 若用无符号规则，确认一个负数会被误转成文字、丢掉 ±1。
     */
    fun updateSelectedNumberOrText(raw: String) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        pushUndo()
        val v = NumberOps.parseSignedInt(raw)
        for (i in indices.sortedDescending()) {
            val p = _primitives[i]
            if (p is DrawingPrimitive.NumberLabelPrimitive) {
                _primitives[i] = if (v != null) p.copy(value = v)
                    else NumberOps.toTextPrimitive(p)?.copy(text = raw.trim()) ?: p
            }
        }
        // 数值位数变化（9→10、-1→1）或转成文字后宽度会变，选择框必须同步重算
        _selection.value = _selection.value.copy(
            bounds = computeSelectionBounds(indices),
            rotation = computeSelectionRotation(indices)
        )
        autoSave()
    }

    /**
     * 选中数字整体 ±1：普通数字逐个加/减，区间数字两端同时加/减（跨度不变），
     * 其余类型原样跳过。数字阵列确认后就是一串普通数字，天然被覆盖。
     */
    fun stepSelectedNumbers(delta: Int) {
        val indices = _selection.value.selectedIndices
        if (indices.isEmpty() || delta == 0) return
        val changes = indices.sortedDescending().mapNotNull { i ->
            val p = _primitives.getOrNull(i) ?: return@mapNotNull null
            NumberOps.stepPrimitive(p, delta)?.let { i to it }
        }
        if (changes.isEmpty()) return
        pushUndo()
        for ((i, np) in changes) _primitives[i] = np
        _selection.value = _selection.value.copy(
            bounds = computeSelectionBounds(indices),
            rotation = computeSelectionRotation(indices)
        )
        autoSave()
    }

    fun updateSelectedCircled(circled: Boolean) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        pushUndo()
        for (i in indices.sortedDescending()) {
            val p = _primitives[i]
            if (p is DrawingPrimitive.NumberLabelPrimitive) _primitives[i] = p.copy(circled = circled)
        }; autoSave()
    }

    /** 区间数字朝向：false = 朝下（正向），true = 朝左（数字下方朝屏幕左边） */
    fun updateSelectedRangeNumbersFaceLeft(faceLeft: Boolean) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        pushUndo()
        for (i in indices.sortedDescending()) {
            val p = _primitives[i]
            if (p is DrawingPrimitive.RangeLabelPrimitive) _primitives[i] = p.copy(numbersFaceLeft = faceLeft)
        }; autoSave()
    }

    fun updateSelectedBlockScale(scale: Float) {
        val indices = _selection.value.selectedIndices; if (indices.isEmpty()) return
        // 滑块连续拖动只压一次撤销快照（与工具栏线宽滑块同机制）
        pushSelectionAdjustUndo()
        // 块 scale 是绝对系数，不设业务上限：矩形等图元把几何写回角点，能反复放大累积，
        // 块也必须一致（旧值 0.1~10 会让块永远卡在 10 倍）。只防数值退化。
        val clamped = if (scale.isFinite()) scale.coerceIn(1e-4f, 1e6f) else 1f
        for (i in indices.sortedDescending()) {
            val p = _primitives[i]
            if (p is DrawingPrimitive.BlockRefPrimitive) _primitives[i] = p.copy(scale = clamped)
        }; autoSave()
    }

    // ═══════════════════════════════════════════════════════
    //  文字工具
    // ═══════════════════════════════════════════════════════
    // 文字在对话框确定后只记录内容/方向（setPendingTextContent / setTextOrientation），
    // 等用户点击屏幕时由 startPrimitive(ToolType.TEXT) 在点击处放置，不主动出现在屏幕上。

    // ═══════════════════════════════════════════════════════
    //  图块
    // ═══════════════════════════════════════════════════════

    fun enterBlockDraft() {
        _blockDraft.value = BlockDraft(); _currentTool.value = ToolType.FREEHAND
        syncCircleArcToolState()
        syncPolylineToolState()
    }

    fun addToBlockDraft(points: List<Point2D>) {
        val draft = _blockDraft.value ?: return
        if (points.size < 2) return
        draft.primitives.add(DrawingPrimitive.FreehandPath(points = points, color = _currentColor.value,
            strokeWidth = _currentStrokeWidth.value, layerId = _activeLayerId.value))
    }

    fun saveBlockDraft(name: String): Boolean {
        val draft = _blockDraft.value ?: return false
        if (draft.primitives.isEmpty()) return false
        val id = "block_${System.currentTimeMillis()}"
        val bounds = computeBlockBounds(draft.primitives)
        _blockDefs.add(BlockDef(id = id, name = name, primitives = draft.primitives.toList(), snapPoints = draft.snapPoints.toList(), bounds = bounds))
        _blockDraft.value = null; _currentTool.value = ToolType.SELECT
        syncCircleArcToolState()
        syncPolylineToolState()
        return true
    }

    fun cancelBlockDraft() {
        _blockDraft.value = null; _editingBlockId.value = null; _currentTool.value = ToolType.SELECT
        syncCircleArcToolState()
        syncPolylineToolState()
    }

    // ─── DXF 导入 ───
    /** 已确认待放置的导入基元：主画布下一次点击时以点击点为包围盒中心放置 */
    private val _pendingImportPrims = mutableStateOf<List<DrawingPrimitive>?>(null)
    val pendingImportPrims: List<DrawingPrimitive>? get() = _pendingImportPrims.value
    fun setPendingImport(prims: List<DrawingPrimitive>) {
        clearPolylineDraft()
        clearPolylineEditState()
        _pendingImportPrims.value = prims
    }
    fun clearPendingImport() { _pendingImportPrims.value = null }

    /** 进入块编辑器前的统一收口：清掉主画布临时模式/选区，避免串数据或 setTool 被阵列模式挡住。 */
    private fun prepareBlockEditorEntry() {
        _arrayActive.value = false
        _numArrayActive.value = false
        numArrayIndices = emptyList()
        blockEditorPendingFillStart = null
        if (_pendingEdit.value.isActive()) cancelPendingEdit()
        _currentPrimitive.value = null
        // 进入块编辑器会复用主画布工具/选择状态：清主画布圆弧草稿并退出圆弧创建态（块编辑器不提供画弧）
        clearCircleArcDraft()
        circleArcStage = CircleArcStage.IDLE
        // 多段线 v1 块编辑器不支持创建/顶点编辑：清草稿与顶点选中
        syncPolylineToolState()
        clearPolylineEditState()
        // clearSelection 同时退出主画布 TR/EX / S 命令态并清主画布选区
        clearSelection()
    }

    /** DXF 导入到块：导入基元直接放入块编辑画布（归一到块内默认图层 1） */
    fun enterBlockEditorWithImport(prims: List<DrawingPrimitive>) {
        enterBlockEditor()
        for (p in prims) _blockEditorPrimitives.add(p.withLayerId(1))
        _currentTool.value = ToolType.SELECT
        syncCircleArcToolState()
        syncPolylineToolState()
        clearBlockEditorSelection()
        blockEditorFitPending = true
    }

    /** 块编辑器进入时按内容适配视图（由 BlockEditorScreen 首帧布局触发并复位） */
    var blockEditorFitPending = false
    fun fitBlockEditorViewToContent(w: Float, h: Float) {
        val b = computeBlockBounds(_blockEditorPrimitives) ?: return
        val cw = maxOf(b.maxX - b.minX, 1f); val ch = maxOf(b.maxY - b.minY, 1f)
        val sp = 60f
        val ns = minOf((w - 2 * sp) / cw, (h - 2 * sp) / ch).coerceIn(CANVAS_SCALE_MIN, CANVAS_SCALE_MAX)
        _blockEditorViewScale.value = ns
        _blockEditorViewX.value = w / 2f - (b.minX + b.maxX) / 2f * ns
        _blockEditorViewY.value = h / 2f - (b.minY + b.maxY) / 2f * ns
    }

    /** 在 startPrimitive 最前面调用：有待放置导入内容时，以点击点为中心放置并全选 */
    private fun placePendingImport(start: Point2D): Boolean {
        val prims = _pendingImportPrims.value ?: return false
        if (prims.isNotEmpty()) {
            // 整体包围盒中心 → 点击点
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var has = false
            for (p in prims) {
                val b = p.computeBounds(boundsMeasurePaint) ?: continue
                has = true
                minX = minOf(minX, b[0]); minY = minOf(minY, b[1])
                maxX = maxOf(maxX, b[2]); maxY = maxOf(maxY, b[3])
            }
            val dx = if (has) start.x - (minX + maxX) / 2f else 0f
            val dy = if (has) start.y - (minY + maxY) / 2f else 0f
            pushUndo()
            val beforeSize = _primitives.size
            // 导入内容落到当前活动层（活动层必为可见层），避免 layerId 悬空导致不可见/不可擦除
            for (p in prims) _primitives.add(NumberOps.normalize(p.shiftPrimitive(dx, dy).withLayerId(_activeLayerId.value)))
            val newIndices = (beforeSize until _primitives.size).toSet()
            _selection.value = SelectionState(
                selectedIndices = newIndices,
                bounds = computeSelectionBounds(newIndices),
                rotation = computeSelectionRotation(newIndices)
            )
            setTool(ToolType.SELECT)
            hasUnsavedChanges = true
            autoSave()
        }
        _pendingImportPrims.value = null
        return true
    }

    private fun computeBlockBounds(primitives: List<DrawingPrimitive>): Bounds? {
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var hasAny = false
        for (p in primitives) {
            val b = p.computeBounds(boundsMeasurePaint) ?: continue
            hasAny = true
            minX = minOf(minX, b[0]); minY = minOf(minY, b[1])
            maxX = maxOf(maxX, b[2]); maxY = maxOf(maxY, b[3])
        }
        return if (hasAny) Bounds(minX, minY, maxX, maxY) else null
    }

    fun deleteBlockDef(blockDefId: String) {
        _blockDefs.removeAll { it.id == blockDefId }
        storageManager.deleteBlockFile(blockDefId)
    }

    fun editBlockDef(blockDefId: String): Boolean {
        val bd = _blockDefs.find { it.id == blockDefId } ?: return false
        prepareBlockEditorEntry()
        _editingBlockId.value = blockDefId
        // 初始化块编辑器状态（不调 enterBlockEditor，因为它会清空 _blockEditorPrimitives）
        _blockEditorPrimitives.clear()
        for (p in bd.primitives) _blockEditorPrimitives.add(p)
        _blockEditorCurrent.value = null
        clearBlockEditorSelection()
        _blockEditorPendingEdit.value = PendingEdit()
        _blockEditorViewScale.value = 1f; _blockEditorViewX.value = 0f; _blockEditorViewY.value = 0f
        _blockEditorUndoHistory.clear(); _blockEditorRedoHistory.clear()
        _canBlockEditorUndo.value = false; _canBlockEditorRedo.value = false
        _currentTool.value = ToolType.FREEHAND
        syncCircleArcToolState()
        syncPolylineToolState()
        // 已有图块可能来自 DXF 导入/大坐标/视口平移：按内容适配一次视图，避免内容在屏外导致选不中
        blockEditorFitPending = true
        return true
    }

    fun startBlockInsert(blockDef: BlockDef, screenW: Float = 1080f, screenH: Float = 1920f): Boolean {
        if (_pendingEdit.value.isActive()) return false
        if (blockDef.primitives.isEmpty()) return false
        // 屏幕中心转世界坐标
        val vx = (screenW / 2f - _canvasOffsetX.value) / _canvasScale.value
        val vy = (screenH / 2f - _canvasOffsetY.value) / _canvasScale.value
        // 根据块实际内容算包围盒
        val realBounds = computeBlockBounds(blockDef.primitives)
        // 插入缩放按当前视口折算：块内容恒占视口短边约 24%，与画布缩放解耦。
        // 旧写死 5× 在 0.0003 缩放下只有 1~2px（放大画布后块几乎看不见）。
        val insertScale = blockInsertScaleFor(
            contentW = realBounds?.let { it.maxX - it.minX } ?: 0f,
            contentH = realBounds?.let { it.maxY - it.minY } ?: 0f,
            screenW = screenW, screenH = screenH,
            canvasScale = _canvasScale.value
        )
        val halfW = realBounds?.let { (it.maxX - it.minX) / 2f * insertScale } ?: 50f
        val halfH = realBounds?.let { (it.maxY - it.minY) / 2f * insertScale } ?: 50f
        // 渲染时块内容形心落在锚点（drawBlockRef）：反推锚点，使内容包围盒中心正对屏幕中心
        val centroid = blockContentCentroid(blockDef.primitives)
        val ax = if (realBounds != null && centroid != null)
            vx - ((realBounds.minX + realBounds.maxX) / 2f - centroid.x) * insertScale else vx
        val ay = if (realBounds != null && centroid != null)
            vy - ((realBounds.minY + realBounds.maxY) / 2f - centroid.y) * insertScale else vy
        _pendingEdit.value = PendingEdit(
            active = true,
            primitive = DrawingPrimitive.BlockRefPrimitive(
                blockDefId = blockDef.id, x = ax, y = ay,
                scale = insertScale, rotation = 0f, snapPointIndex = -1,
                // 引用线宽取块内基准，而不是当前画笔线宽：DXF 导入块是 CAD 口径 0.25mm 级，
                // 若拿画笔线宽（1~40）当引用，渲染的 lwScale 会把块内细线放大 20~160 倍，
                // 比周围 CAD 线粗一个数量级。手绘块基准=画笔线宽，行为不变。
                color = _currentColor.value, strokeWidth = blockStrokeReference(blockDef.primitives),
                layerId = _activeLayerId.value, lineStyle = _currentLineStyle.value
            ),
            bounds = Bounds(vx - halfW, vy - halfH, vx + halfW, vy + halfH),
            scaleX = 1f, scaleY = 1f,
            // PFO 旋转轴必须给：BlockRef 在浮层里算不出元素中心，缺省会退到世界原点导致框飞出屏幕
            pivotX = vx, pivotY = vy
        )
        return true
    }

    /** 图块是否有未确认/未落定的内容（待确认框、正在画或填充落点未抬手）：此时不允许保存，避免丢图形。 */
    fun blockEditorHasUnconfirmed(): Boolean =
        _blockEditorPendingEdit.value.isActive() || _blockEditorCurrent.value != null ||
            blockEditorPendingFillStart != null

    fun saveBlockEditorBlock(name: String): Boolean {
        // 有未确认/未落定的图形时拒绝保存：这些图形不在 _blockEditorPrimitives 内，硬存会静默丢弃
        if (blockEditorHasUnconfirmed()) return false
        if (_blockEditorPrimitives.isEmpty()) return false
        val editId = _editingBlockId.value
        val bd = if (editId != null) {
            // 编辑已有块：更新原定义，保持 ID 不变（画布上 BlockRef 引用不断裂）
            val existing = _blockDefs.find { it.id == editId }
            existing?.copy(name = name, primitives = _blockEditorPrimitives.toList())
                ?: BlockDef(id = editId, name = name, primitives = _blockEditorPrimitives.toList(), snapPoints = emptyList())
        } else {
            // 新建块
            BlockDef(id = "block_${System.currentTimeMillis()}", name = name, primitives = _blockEditorPrimitives.toList(), snapPoints = emptyList())
        }
        if (editId != null) {
            // 替换旧定义
            val idx = _blockDefs.indexOfFirst { it.id == editId }
            if (idx >= 0) _blockDefs[idx] = bd
        } else {
            _blockDefs.add(bd)
        }
        _blockEditorPrimitives.clear(); _blockEditorCurrent.value = null
        clearBlockEditorSelection()
        _editingBlockId.value = null
        // 同步到块文件
        storageManager.saveBlockFile(serializer.blockDefToSerializable(bd))
        autoSave()
        return true
    }

    fun enterBlockEditor() {
        prepareBlockEditorEntry()
        _blockEditorPrimitives.clear(); _blockEditorCurrent.value = null
        clearBlockEditorSelection()
        _blockEditorPendingEdit.value = PendingEdit()
        _editingBlockId.value = null
        _blockEditorViewScale.value = 1f; _blockEditorViewX.value = 0f; _blockEditorViewY.value = 0f
        _blockEditorUndoHistory.clear(); _blockEditorRedoHistory.clear()
        _canBlockEditorUndo.value = false; _canBlockEditorRedo.value = false
        blockEditorFitPending = false
        _currentTool.value = ToolType.FREEHAND
        syncCircleArcToolState()
        syncPolylineToolState()
    }

    fun blockEditorStartPrimitive(start: Point2D) {
        if (_blockEditorPendingEdit.value.isActive()) return
        if (_currentTool.value == ToolType.ERASER) {
            blockEditorPerformErasure(start)
            return
        }
        if (_currentTool.value == ToolType.SELECT) {
            // 选择工具：按下先进入框选态（与主画布 startSelection 同口径），点选/框选都在抬手收口，
            // 不在按下时改选区——双指缩放的第一触点不会误清/误选。
            _blockEditorTransformState = null
            _blockEditorSelection.value = _blockEditorSelection.value.copy(
                isActive = true,
                selStartX = start.x, selStartY = start.y,
                selEndX = start.x, selEndY = start.y
            )
            return
        }
        if (_currentTool.value == ToolType.FILL) {
            // 与主画布一致：按下只记落点，松手（blockEditorCommitPrimitive）才计算填充区域
            blockEditorPendingFillStart = start
            return
        }
        _blockEditorCurrent.value = when (_currentTool.value) {
            ToolType.FREEHAND -> DrawingPrimitive.FreehandPath(points = listOf(start), color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = 1, lineStyle = _currentLineStyle.value)
            ToolType.RECTANGLE -> DrawingPrimitive.RectanglePrimitive(corners = listOf(
                Point2D(start.x, start.y), Point2D(start.x, start.y),
                Point2D(start.x, start.y), Point2D(start.x, start.y)),
                color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = 1, lineStyle = _currentLineStyle.value)
            ToolType.CIRCLE -> DrawingPrimitive.CirclePrimitive(centerX = start.x, centerY = start.y,
                endX = start.x, endY = start.y, color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = 1, lineStyle = _currentLineStyle.value)
            ToolType.LINE -> DrawingPrimitive.LinePrimitive(startX = start.x, startY = start.y,
                endX = start.x, endY = start.y, color = _currentColor.value,
                strokeWidth = _currentStrokeWidth.value, layerId = 1, lineStyle = _currentLineStyle.value)
            else -> null
        }
    }

    private fun blockEditorPerformErasure(point: Point2D) {
        _eraserTouchPoint.value = point
        val rSq = _eraserRadius.value * _eraserRadius.value
        val toRemove = mutableListOf<Int>()
        val toAdd = mutableListOf<DrawingPrimitive>()
        for ((i, p) in _blockEditorPrimitives.withIndex()) {
            when (p) {
                is DrawingPrimitive.FreehandPath -> {
                    if (!eraserHitBounds(p, point, rSq)) continue
                    if (shapeHitByEraser(p.points, point, rSq, isClosed = p.isClosed)) {
                        toRemove.add(i)
                        if (_fineEraseEnabled.value) {
                            val segments = splitFreehand(p.points, point, rSq, isClosed = p.isClosed)
                            for (seg in segments) {
                                if (seg.size >= 2) toAdd.add(p.copy(points = seg, isClosed = false,
                                    sharpCorners = remapSharpCorners(p.points, p.sharpCorners, seg) +
                                        cutEndMarkers(seg, p.points.first(), p.points.last(), p.isClosed)))
                            }
                        }
                    }
                }
                is DrawingPrimitive.PolylinePrimitive -> {
                    if (!eraserHitBounds(p, point, rSq)) continue
                    if (!PolylineMath.eraserHit(p, point, sqrt(rSq))) continue
                    if (_fineEraseEnabled.value) {
                        val pieces = PolylineMath.splitAtCircle(p, point, rSq, POLYLINE_ERASE_EPS)
                        // 仅内部命中、圆内没有路径片段（闭合多段线）：细擦保持原对象不动
                        if (!(pieces.size == 1 && pieces[0] === p)) {
                            toRemove.add(i)
                            toAdd.addAll(pieces)
                        }
                    } else {
                        toRemove.add(i)
                    }
                }
                else -> {
                    val dist = p.distanceTo(point)
                    if (dist < _eraserRadius.value) {
                        toRemove.add(i)
                    }
                }
            }
        }
        if (toRemove.isNotEmpty() || toAdd.isNotEmpty()) {
            _blockEditorUndoHistory.add(_blockEditorPrimitives.toList())
            if (_blockEditorUndoHistory.size > MAX_UNDO_HISTORY) _blockEditorUndoHistory.removeAt(0)
            _blockEditorRedoHistory.clear()
            for (idx in toRemove.sortedDescending()) _blockEditorPrimitives.removeAt(idx)
            _blockEditorPrimitives.addAll(toAdd)
            clearBlockEditorSelection()
            _canBlockEditorUndo.value = true; _canBlockEditorRedo.value = false
        }
    }

    fun blockEditorUpdatePrimitive(point: Point2D) {
        if (_currentTool.value == ToolType.ERASER) {
            blockEditorPerformErasure(point)
            return
        }
        if (_currentTool.value == ToolType.SELECT) {
            val s = _blockEditorSelection.value
            if (s.isActive) _blockEditorSelection.value = s.copy(selEndX = point.x, selEndY = point.y)
            return
        }
        if (_currentTool.value == ToolType.FILL) return
        _blockEditorCurrent.value = when (val cp = _blockEditorCurrent.value) {
            is DrawingPrimitive.FreehandPath -> cp.copy(points = cp.points + point)
            is DrawingPrimitive.RectanglePrimitive -> {
                val sx = cp.corners[0].x; val sy = cp.corners[0].y
                if (_rectangleSquareMode.value) {
                    val dx = point.x - sx; val dy = point.y - sy
                    val side = maxOf(abs(dx), abs(dy))
                    val sgnX = if (dx > 0) 1f else if (dx < 0) -1f else 0f
                    val sgnY = if (dy > 0) 1f else if (dy < 0) -1f else 0f
                    val ex = sx + sgnX * side; val ey = sy + sgnY * side
                    cp.copy(corners = listOf(
                        Point2D(sx, sy), Point2D(ex, sy),
                        Point2D(ex, ey), Point2D(sx, ey)
                    ))
                } else cp.copy(corners = listOf(
                    Point2D(sx, sy), Point2D(point.x, sy),
                    Point2D(point.x, point.y), Point2D(sx, point.y))
                )
            }
            is DrawingPrimitive.CirclePrimitive -> {
                if (_circleCircleMode.value) {
                    val dx = point.x - cp.centerX
                    val dy = point.y - cp.centerY
                    val r = maxOf(abs(dx), abs(dy))
                    val sx = if (dx > 0) 1f else if (dx < 0) -1f else 0f
                    val sy = if (dy > 0) 1f else if (dy < 0) -1f else 0f
                    cp.copy(endX = cp.centerX + sx * r, endY = cp.centerY + sy * r)
                } else cp.copy(endX = point.x, endY = point.y)
            }
            is DrawingPrimitive.LinePrimitive -> {
                if (_lineSnapMode.value) {
                    val dx = point.x - cp.startX
                    val dy = point.y - cp.startY
                    if (abs(dx) >= abs(dy)) {
                        cp.copy(endX = point.x, endY = cp.startY)
                    } else {
                        cp.copy(endX = cp.startX, endY = point.y)
                    }
                } else cp.copy(endX = point.x, endY = point.y)
            }
            else -> _blockEditorCurrent.value
        }
    }

    fun blockEditorCommitPrimitive() {
        if (_currentTool.value == ToolType.ERASER) {
            _eraserTouchPoint.value = null
            exitTemporaryEraser()
            return
        }
        if (_currentTool.value == ToolType.SELECT) { blockEditorEndSelection(); return }
        if (_currentTool.value == ToolType.FILL) {
            val st = blockEditorPendingFillStart
            blockEditorPendingFillStart = null
            if (st != null) blockEditorFillRegionAt(st)
            return
        }
        val cp = _blockEditorCurrent.value ?: return
        _blockEditorCurrent.value = null
        // 手绘线直接提交
        if (cp is DrawingPrimitive.FreehandPath) {
            if (cp.points.size < 3) return
            _blockEditorUndoHistory.add(_blockEditorPrimitives.toList())
            if (_blockEditorUndoHistory.size > MAX_UNDO_HISTORY) _blockEditorUndoHistory.removeAt(0)
            _blockEditorRedoHistory.clear()
            _blockEditorPrimitives.add(cp)
            _canBlockEditorUndo.value = true; _canBlockEditorRedo.value = false
        } else {
            // 其他图形进入 PendingEdit 预览
            val arr = cp.computeBounds(boundsMeasurePaint)
            val bounds = if (arr != null) Bounds(arr[0], arr[1], arr[2], arr[3]) else Bounds(0f, 0f, 100f, 100f)
            _blockEditorPendingEdit.value = PendingEdit(
                active = true, primitive = cp, bounds = bounds,
                rotation = 0f, scaleX = 1f, scaleY = 1f,
                offsetX = 0f, offsetY = 0f,
                pivotX = (bounds.minX + bounds.maxX) / 2f,
                pivotY = (bounds.minY + bounds.maxY) / 2f
            )
        }
    }

    /** 块编辑器选择收口：抬手时区分点按（开关累加）与拖框（全包含/交叉，累加到旧选区）。 */
    private fun blockEditorEndSelection() {
        val s = _blockEditorSelection.value
        if (!s.isActive) return
        val scale = _blockEditorViewScale.value
        val start = Point2D(s.selStartX, s.selStartY)
        val end = Point2D(s.selEndX, s.selEndY)
        val minWorld = screenLenToWorld(BlockEditorSelectionOps.DRAG_THRESHOLD_PX, scale)
        val prev = s.selectedIndices
        if (!BlockEditorSelectionOps.isMeaningfulDrag(start, end, minWorld)) {
            val tapped = BlockEditorSelectionOps.hitTestNearest(
                _blockEditorPrimitives, start, scale, _blockDefs, boundsMeasurePaint
            )
            setBlockEditorSelection(BlockEditorSelectionOps.toggleTapSelection(prev, tapped))
            return
        }
        val fullyCover = BlockEditorSelectionOps.isFullyCoverDirection(start, end, _isLandscape.value)
        val fence = Bounds(
            minOf(s.selStartX, s.selEndX), minOf(s.selStartY, s.selEndY),
            maxOf(s.selStartX, s.selEndX), maxOf(s.selStartY, s.selEndY)
        )
        val dragged = BlockEditorSelectionOps.marqueeSelectIndices(
            _blockEditorPrimitives, fence, fullyCover, _blockDefs, boundsMeasurePaint
        )
        // 与主画布一致：框选结果累加到旧选区（preSelected + dragSelected）
        setBlockEditorSelection(prev + dragged)
    }

    /** 块编辑器：选择框内点击转发来的点选（开关式多选；点空白保留旧选区）。 */
    fun blockEditorSelectAt(point: Point2D) {
        if (_currentTool.value != ToolType.SELECT) return
        val tapped = BlockEditorSelectionOps.hitTestNearest(
            _blockEditorPrimitives, point, _blockEditorViewScale.value, _blockDefs, boundsMeasurePaint
        )
        val prev = _blockEditorSelection.value.selectedIndices
        setBlockEditorSelection(BlockEditorSelectionOps.toggleTapSelection(prev, tapped))
    }

    fun blockEditorUpdatePendingOffset(dx: Float, dy: Float) {
        // 正交开关打开时按会话锁定水平/垂直轴（与主画布 updatePendingOffset 同口径：pe 会话、forceNewSession 默认 false）
        val (mDx, mDy) = orthoConstrain(
            session = _blockEditorOrthoPe,
            enabled = _orthoMode.value,
            canvasScale = _blockEditorViewScale.value,
            dx = dx, dy = dy
        )
        val pe = _blockEditorPendingEdit.value
        _blockEditorPendingEdit.value = pe.copy(offsetX = pe.offsetX + mDx, offsetY = pe.offsetY + mDy)
    }

    fun blockEditorUpdatePendingRotation(delta: Float) {
        val pe = _blockEditorPendingEdit.value
        if (_orthoMode.value) {
            // 正交：旋转吸附 45° 档（余量保留/切换对齐，与主画布 updatePendingRotation 同口径）
            val cur = pe.rotation
            val fr = _blockEditorOrthoPeFreeRot
            if (fr == null || Math.abs(Math.round(fr / 45f) * 45f - cur) > 1f) {
                _blockEditorOrthoPeFreeRot = cur
            }
            val free = (_blockEditorOrthoPeFreeRot ?: cur) + delta
            _blockEditorOrthoPeFreeRot = free
            _blockEditorPendingEdit.value = pe.copy(rotation = Math.round(free / 45f) * 45f)
        } else {
            _blockEditorOrthoPeFreeRot = null
            _blockEditorPendingEdit.value = pe.copy(rotation = pe.rotation + delta)
        }
    }

    /** 正交步进旋转（块编辑器待确认态）：精确 ±90°，不走 45° 吸附；确认时统一提交。 */
    fun blockEditorStepRotatePending(delta: Float) {
        val pe = _blockEditorPendingEdit.value
        if (!pe.isActive()) return
        _blockEditorOrthoPeFreeRot = null
        _blockEditorPendingEdit.value = pe.copy(rotation = pe.rotation + delta)
    }

    fun blockEditorUpdatePendingScale(sx: Float, sy: Float) {
        val pe = _blockEditorPendingEdit.value
        _blockEditorPendingEdit.value = pe.copy(
            scaleX = (pe.scaleX * sx).coerceIn(0.1f, 10f),
            scaleY = (pe.scaleY * sy).coerceIn(0.1f, 10f)
        )
    }

    /** 块编辑器里直接改写待确认基元（直线端点拖动等）；主画布同名逻辑见 [updatePendingPrimitive]。 */
    fun blockEditorUpdatePendingPrimitive(primitive: DrawingPrimitive) {
        val pe = _blockEditorPendingEdit.value
        val b = primitive.computeBounds(boundsMeasurePaint)
        val bounds = if (b != null) Bounds(b[0], b[1], b[2], b[3]) else pe.bounds ?: Bounds(0f, 0f, 100f, 100f)
        _blockEditorPendingEdit.value = pe.copy(primitive = primitive, bounds = bounds)
    }

    /** 块编辑器待确认区间数字：箭线长度。主画布同名函数改的是 _pendingEdit，这里必须读自己的。 */
    fun blockEditorUpdatePendingArrowSpan(factor: Float) {
        val pe = _blockEditorPendingEdit.value
        val p = pe.primitive
        if (p is DrawingPrimitive.RangeLabelPrimitive) {
            val updated = p.copy(arrowSpan = (p.arrowSpan * factor).coerceAtLeast(0.2f))
            val arr = updated.computeBounds(boundsMeasurePaint)
            val newBounds = if (arr != null) Bounds(arr[0], arr[1], arr[2], arr[3]) else pe.bounds
            _blockEditorPendingEdit.value = pe.copy(primitive = updated, bounds = newBounds)
        }
    }

    /** 块编辑器待确认区间数字：方向反转。不改图纸级 _rangeLabel（那是主画布的）。 */
    fun blockEditorToggleRangeReversed() {
        val pe = _blockEditorPendingEdit.value
        if (pe.isActive() && pe.primitive is DrawingPrimitive.RangeLabelPrimitive) {
            val p = pe.primitive as DrawingPrimitive.RangeLabelPrimitive
            _blockEditorPendingEdit.value = pe.copy(primitive = p.copy(reversed = !p.reversed))
        }
    }

    /** 块编辑器选择包围盒（单选/多选并集）：与主画布 computeSelectionBounds 同口径。 */
    private fun blockEditorSelectionBounds(indices: Set<Int>): Bounds? =
        BlockEditorSelectionOps.selectionBounds(
            _blockEditorPrimitives, indices, _blockDefs, boundsMeasurePaint
        )

    /** 块编辑器取消选择（选择操作条按钮）。 */
    fun blockEditorClearSelection() { clearBlockEditorSelection() }

    /** 块编辑器删除选中图元：一条撤销，删除后清选区。 */
    fun blockEditorDeleteSelected() {
        val indices = _blockEditorSelection.value.selectedIndices
        if (indices.isEmpty()) return
        val sorted = indices.filter { it in _blockEditorPrimitives.indices }.sortedDescending()
        if (sorted.isEmpty()) { clearBlockEditorSelection(); return }
        blockEditorPushUndo()
        for (i in sorted) _blockEditorPrimitives.removeAt(i)
        clearBlockEditorSelection()
    }

    /** 块编辑器选择态：交给 PCO 显示变换框（任意类型都出框；单选直线仍走 LineEndpointOverlay 端点球）；
     *  框选拖动中（selectedIndices 可空）也必须返回，PCO 才会画选择框。支持多选。 */
    fun blockEditorSelectionForOverlay(): SelectionState? {
        val s = _blockEditorSelection.value
        if (s.selectedIndices.isEmpty() && !s.isActive) return null
        return s
    }

    // ═══════════════════════════════════════════════════════
    //  块编辑器选择变换（与主画布同一套算法，会话状态完全隔离）
    // ═══════════════════════════════════════════════════════

    /** 开启一次块编辑器变换会话（首次操作：快照 + 一条撤销；不触发 autoSave）。 */
    private fun beginBlockEditorTransformSession(onRectMidpoint: Boolean = false) {
        if (_blockEditorTransformState != null) return
        val s = _blockEditorSelection.value
        val indices = s.selectedIndices
        if (indices.isEmpty()) return
        blockEditorPushUndo()
        val session = snapshotSelectionTransform(indices, _blockEditorPrimitives, s)
        _blockEditorTransformState = session
        _blockEditorSelection.value = s.startingAt(session)
        if (onRectMidpoint) _blockEditorRectMidpointActive = true
    }

    /** 拖框整体平移（正交开关打开时按会话约束主轴）。 */
    fun blockEditorMoveSelected(dx: Float, dy: Float) {
        val indices = _blockEditorSelection.value.selectedIndices
        if (indices.isEmpty()) return
        val (mDx, mDy) = orthoConstrain(
            session = _blockEditorOrthoSel,
            enabled = _orthoMode.value,
            canvasScale = _blockEditorViewScale.value,
            dx = dx, dy = dy,
            forceNewSession = _blockEditorTransformState == null
        )
        beginBlockEditorTransformSession()
        _blockEditorSelection.value = _blockEditorSelection.value.movedBy(mDx, mDy)
    }

    /** 角手柄缩放（0.1×~10× 钳制，与主画布同口径）。 */
    fun blockEditorScaleSelected(sx: Float, sy: Float) {
        if (_blockEditorSelection.value.selectedIndices.isEmpty()) return
        beginBlockEditorTransformSession()
        _blockEditorSelection.value = _blockEditorSelection.value.scaledBy(sx, sy)
    }

    /** 角手柄自由旋转；顶栏正交打开时吸附 45°。 */
    fun blockEditorRotateSelected(rotation: Float) {
        if (_blockEditorSelection.value.selectedIndices.isEmpty()) return
        beginBlockEditorTransformSession()
        _blockEditorSelection.value = _blockEditorSelection.value.rotateBy(rotation, _orthoMode.value, _blockEditorOrthoFreeRot)
    }

    /** 旋转角手柄点按步进：精确 ±90°（不走 45° 吸附余量）；UI 之后调 blockEditorFinalizeTransform()。 */
    fun blockEditorStepRotateSelected(delta: Float) {
        if (_blockEditorSelection.value.selectedIndices.isEmpty()) return
        beginBlockEditorTransformSession()
        _blockEditorSelection.value = _blockEditorSelection.value.stepRotate(delta, _blockEditorOrthoFreeRot)
    }

    /** 中点手柄拖拽：矩形/圆拉边（对边/对向顶点固定，可越过翻转），直线拉端点。
     *  [edgeIndex] 为 PFO 中点索引 [top,bottom,left,right]；[amount] 为世界坐标位移。
     *  与主画布 midpointDragSelected 同一套算法（锁边/带符号半宽都在 SelectionTransformOps）。 */
    fun blockEditorMidpointDragSelected(edgeIndex: Int, amount: Float) {
        val indices = _blockEditorSelection.value.selectedIndices
        if (indices.isEmpty()) return
        val firstFrame = _blockEditorTransformState == null
        beginBlockEditorTransformSession(onRectMidpoint = true)
        if (firstFrame) {
            // 首帧：规范化 corners + 锁定被拖边身份（越界翻转修复）
            lockBlockEditorRectDragTargets(indices, edgeIndex)
        }
        for (idx in indices) {
            when (val p = _blockEditorPrimitives.getOrNull(idx)) {
                is DrawingPrimitive.RectanglePrimitive -> {
                    _blockEditorPrimitives[idx] = applyLockedRectDrag(_blockEditorRectDragLock, p, edgeIndex, amount)
                }
                is DrawingPrimitive.CirclePrimitive -> {
                    val np = p.dragEdge(edgeIndex.coerceIn(0, 3), amount)
                    _blockEditorPrimitives[idx] = np
                    // 手柄跟随被拖顶点（带符号半径）：拉过圆心时连续穿过、不跳对面
                    _blockEditorRectDragHandleWorld.value = circleDragHandleWorld(np, edgeIndex)
                }
                is DrawingPrimitive.LinePrimitive -> {
                    val dx = p.endX - p.startX; val dy = p.endY - p.startY
                    val len = kotlin.math.sqrt(dx * dx + dy * dy)
                    if (len > 0.001f) {
                        val ux = dx / len; val uy = dy / len
                        _blockEditorPrimitives[idx] = if (edgeIndex == 0)
                            p.copy(startX = p.startX - ux * amount, startY = p.startY - uy * amount)
                        else
                            p.copy(endX = p.endX + ux * amount, endY = p.endY + uy * amount)
                    }
                }
                else -> {}
            }
        }
        // 被拖边中点（世界坐标）供 PFO 让被拖手柄跟随；圆已在上面写入，不覆盖
        val single = indices.singleOrNull()
        val prim = single?.let { _blockEditorPrimitives.getOrNull(it) }
        if (prim !is DrawingPrimitive.CirclePrimitive) {
            _blockEditorRectDragHandleWorld.value = rectDragEdgeHandleWorld(_blockEditorRectDragLock, prim)
        }
        // 选框贴合新几何（已在角点/顶点上直接烘焙，重置变换参数）
        val newBounds = unionLocalBounds(_blockEditorPrimitives, indices)
            ?: _blockEditorSelection.value.bounds ?: Bounds(0f, 0f, 100f, 100f)
        _blockEditorSelection.value = _blockEditorSelection.value.copy(
            bounds = newBounds,
            selScaleX = 1f, selScaleY = 1f,
            selOffsetX = 0f, selOffsetY = 0f,
            isTransforming = true
        )
    }

    /** 首帧：规范化 corners + 锁定被拖边身份（块编辑器自己的锁实例）。 */
    private fun lockBlockEditorRectDragTargets(indices: Set<Int>, pfoEdgeIndex: Int) {
        val single = indices.singleOrNull()
        val p = single?.let { _blockEditorPrimitives.getOrNull(it) } as? DrawingPrimitive.RectanglePrimitive
        val normalized = lockRectDragTargets(_blockEditorRectDragLock, p, pfoEdgeIndex)
        if (normalized != null && single != null) _blockEditorPrimitives[single] = normalized
    }

    /** 松手烘焙：一次变换会话只记一条撤销；块编辑器不触发主画布 autoSave。 */
    fun blockEditorFinalizeTransform() {
        val ts = _blockEditorTransformState
        val s = _blockEditorSelection.value
        val bake = bakeSelectionTransform(ts, s, _blockEditorRectMidpointActive)
        for ((i, p) in bake.baked) {
            if (i < _blockEditorPrimitives.size) _blockEditorPrimitives[i] = p
        }
        _blockEditorTransformState = null
        _blockEditorRectMidpointActive = false
        _blockEditorRectDragLock.clear()
        _blockEditorRectDragHandleWorld.value = null
        _blockEditorSelection.value = s.copy(
            isTransforming = false,
            initialBounds = null,
            bounds = bake.bounds,
            // 保留累积旋转让选框保持朝向；本次没有变换时按图元重算
            rotation = bake.rotation ?: intrinsicRotationOf(_blockEditorPrimitives, s.selectedIndices),
            selScaleX = 1f, selScaleY = 1f,
            selOffsetX = 0f, selOffsetY = 0f
        )
    }

    /** 方向键微调：单击一步（世界单位），连续微调 0.7s 内合并为一条撤销；不触发 autoSave。 */
    fun blockEditorNudgeSelection(dx: Float, dy: Float) {
        val indices = _blockEditorSelection.value.selectedIndices
        if (indices.isEmpty()) return
        if (_blockEditorNudgeGate.shouldPushUndo()) blockEditorPushUndo()
        for (i in indices) {
            val p = _blockEditorPrimitives.getOrNull(i) ?: continue
            _blockEditorPrimitives[i] = p.shiftPrimitive(dx, dy)
        }
        _blockEditorSelection.value = _blockEditorSelection.value.copy(
            bounds = _blockEditorSelection.value.bounds.shiftedBy(dx, dy),
            initialBounds = null
        )
    }

    /** 拖动已确认直线的端点：另一端固定，零长保护沿用主画布口径。 */
    fun blockEditorMoveSelectedLineEndpoint(isStart: Boolean, x: Float, y: Float) {
        val idx = _blockEditorSelection.value.selectedIndices.singleOrNull() ?: return
        val p = _blockEditorPrimitives.getOrNull(idx) as? DrawingPrimitive.LinePrimitive ?: return
        val minLen = screenLenToWorld(6f, _blockEditorViewScale.value)
        val np = dragLineEndpoint(p, isStart, x, y, minLen) ?: return
        if (!blockEditorEndpointUndoPushed) {
            blockEditorPushUndo(); blockEditorEndpointUndoPushed = true
        }
        _blockEditorPrimitives[idx] = np
        _blockEditorSelection.value = _blockEditorSelection.value.copy(
            bounds = blockEditorSelectionBounds(setOf(idx))
        )
    }

    /**
     * 块编辑器：单选圆弧手柄直接写回（ArcEditOverlay 回调）。保留原图元样式，只改几何；
     * 一次拖动只压一条撤销（松手由 blockEditorFinishSelectionDrag 复位；块编辑器不落盘）。
     */
    fun blockEditorUpdateSelectedArcPrimitive(newArc: DrawingPrimitive.ArcPrimitive) {
        val idx = _blockEditorSelection.value.selectedIndices.singleOrNull() ?: return
        val cur = _blockEditorPrimitives.getOrNull(idx) as? DrawingPrimitive.ArcPrimitive ?: return
        val spec = newArc.toArcSpec()
        if (!ArcMath.isRenderable(spec) || ArcMath.isFullTurn(spec)) return
        val fixed = newArc.copy(
            color = cur.color,
            strokeWidth = cur.strokeWidth,
            layerId = cur.layerId,
            lineStyle = cur.lineStyle,
            lineScaleFactor = cur.lineScaleFactor
        )
        if (!blockEditorArcHandleUndoPushed) {
            blockEditorPushUndo(); blockEditorArcHandleUndoPushed = true
        }
        _blockEditorPrimitives[idx] = fixed
        _blockEditorSelection.value = _blockEditorSelection.value.copy(
            bounds = blockEditorSelectionBounds(setOf(idx)),
            rotation = intrinsicRotationOf(_blockEditorPrimitives, setOf(idx))
        )
    }

    /** 一次拖动结束：端点会话标记复位；有未收尾的变换会话先烘焙。块编辑器不落盘（保存/退出统一处理）。 */
    fun blockEditorFinishSelectionDrag() {
        blockEditorEndpointUndoPushed = false
        blockEditorArcHandleUndoPushed = false
        if (_blockEditorTransformState != null) {
            blockEditorFinalizeTransform()
        }
    }

    /** 块编辑器撤销快照：与主画布 pushUndo 完全隔离。 */
    private fun blockEditorPushUndo() {
        _blockEditorUndoHistory.add(_blockEditorPrimitives.toList())
        if (_blockEditorUndoHistory.size > MAX_UNDO_HISTORY) _blockEditorUndoHistory.removeAt(0)
        _blockEditorRedoHistory.clear()
        _canBlockEditorUndo.value = true; _canBlockEditorRedo.value = false
    }

    fun blockEditorConfirmPendingEdit() {
        val pe = _blockEditorPendingEdit.value
        if (!pe.isActive() || pe.primitive == null) return
        _blockEditorUndoHistory.add(_blockEditorPrimitives.toList())
        if (_blockEditorUndoHistory.size > MAX_UNDO_HISTORY) _blockEditorUndoHistory.removeAt(0)
        _blockEditorRedoHistory.clear()
        _blockEditorPrimitives.add(pe.primitive!!.applyTransform(pe))
        _blockEditorPendingEdit.value = PendingEdit()
        clearBlockEditorSelection()
        // 正交待确认会话复位（与主画布 confirmPendingEdit 同口径：待确认结束，防与后续手势串扰）
        _blockEditorOrthoPe.axis = -1; _blockEditorOrthoPe.accX = 0f; _blockEditorOrthoPe.accY = 0f
        _canBlockEditorUndo.value = true; _canBlockEditorRedo.value = false
    }

    fun blockEditorCancelPrimitive() {
        blockEditorPendingFillStart = null
        if (_currentTool.value == ToolType.ERASER) { _eraserTouchPoint.value = null; exitTemporaryEraser(); return }
        val hadPending = _blockEditorCurrent.value != null || _blockEditorPendingEdit.value.isActive()
        _blockEditorCurrent.value = null
        _blockEditorPendingEdit.value = PendingEdit()
        if (_currentTool.value == ToolType.SELECT && !hadPending) {
            // 双指缩放等打断框选：只结束框选态，保留已有选区（主画布 cancelPrimitive 同样保留选择）
            val s = _blockEditorSelection.value
            if (s.isActive) _blockEditorSelection.value = s.copy(isActive = false)
            _blockEditorOrthoPe.axis = -1; _blockEditorOrthoPe.accX = 0f; _blockEditorOrthoPe.accY = 0f
            return
        }
        clearBlockEditorSelection()
        // 取消待确认同样复位正交平移会话（与主画布 cancelPendingEdit 同口径）
        _blockEditorOrthoPe.axis = -1; _blockEditorOrthoPe.accX = 0f; _blockEditorOrthoPe.accY = 0f
    }

    fun blockEditorUndo() {
        if (_blockEditorUndoHistory.isEmpty()) return
        _blockEditorCurrent.value = null
        _blockEditorPendingEdit.value = PendingEdit()
        blockEditorArcHandleUndoPushed = false
        clearBlockEditorSelection()
        _blockEditorRedoHistory.add(_blockEditorPrimitives.toList())
        _blockEditorPrimitives.clear()
        _blockEditorPrimitives.addAll(_blockEditorUndoHistory.removeLast())
        _canBlockEditorUndo.value = _blockEditorUndoHistory.isNotEmpty()
        _canBlockEditorRedo.value = true
    }

    fun blockEditorRedo() {
        if (_blockEditorRedoHistory.isEmpty()) return
        _blockEditorCurrent.value = null
        _blockEditorPendingEdit.value = PendingEdit()
        blockEditorArcHandleUndoPushed = false
        clearBlockEditorSelection()
        _blockEditorUndoHistory.add(_blockEditorPrimitives.toList())
        if (_blockEditorUndoHistory.size > MAX_UNDO_HISTORY) _blockEditorUndoHistory.removeAt(0)
        _blockEditorPrimitives.clear()
        _blockEditorPrimitives.addAll(_blockEditorRedoHistory.removeLast())
        _canBlockEditorUndo.value = true
        _canBlockEditorRedo.value = _blockEditorRedoHistory.isNotEmpty()
    }

    // ═══════════════════════════════════════════════════════
    //  图层管理
    // ═══════════════════════════════════════════════════════

    fun addLayer(name: String) {
        if (_offsetMode.value) cancelOffsetMode()
        clearCircleArcStateOnDocumentMutation()
        pushUndo()
        val newId = (_layers.maxOfOrNull { it.id } ?: 0) + 1
        // 新图层插入到当前选中图层之上
        val activeIdx = _layers.indexOfFirst { it.id == _activeLayerId.value }
        val insertAt = if (activeIdx >= 0) activeIdx else _layers.size
        _layers.add(insertAt, Layer(id = newId, name = name))
        _activeLayerId.value = newId
    }

    fun addLayerWithName(name: String) { addLayer(name) }

    fun duplicateLayer(id: Int) {
        if (_offsetMode.value) cancelOffsetMode()
        val src = _layers.find { it.id == id } ?: return
        clearCircleArcStateOnDocumentMutation()
        pushUndo()
        val newId = (_layers.maxOfOrNull { it.id } ?: 0) + 1
        val srcIdx = _layers.indexOfFirst { it.id == id }
        val insertAt = if (srcIdx >= 0) srcIdx else _layers.size
        // 复制源层属性（颜色/显隐/锁定）
        _layers.add(insertAt, Layer(id = newId, name = "${src.name}(1)",
            color = src.color, isVisible = src.isVisible, isLocked = src.isLocked))
        // 副本可见才切换活动层（隐藏副本保持当前活动层，避免盲画）
        if (src.isVisible) _activeLayerId.value = newId
        // 复制源图层的所有基元
        for (p in _primitives.filter { it.layerId == id }) {
            _primitives.add(p.withLayerId(newId))
        }
    }

    fun mergeLayers(srcId: Int, dstId: Int) {
        if (_offsetMode.value) cancelOffsetMode()
        clearCircleArcStateOnDocumentMutation()
        pushUndo()
        for (i in _primitives.indices) {
            val p = _primitives[i]
            if (p.layerId == srcId) _primitives[i] = p.withLayerId(dstId)
        }
        removeLayerInternal(srcId)  // 不重复记撤销
    }

    fun toggleLayerVisibility(id: Int) {
        if (_offsetMode.value) cancelOffsetMode()
        if (id == 0) return  // 图层0不可隐藏
        val idx = _layers.indexOfFirst { it.id == id }
        if (idx < 0) return
        val layer = _layers[idx]
        if (layer.isVisible && id == _activeLayerId.value) {
            // 隐藏当前活动层：活动层切换到最近的可见层；没有其他可见层则拒绝隐藏
            val fallback = _layers.withIndex()
                .filter { it.value.id != id && it.value.isVisible }
                .minByOrNull { abs(it.index - idx) } ?: return
            clearCircleArcStateOnDocumentMutation()
            pushUndo()
            _layers[idx] = layer.copy(isVisible = false)
            _activeLayerId.value = fallback.value.id
        } else {
            clearCircleArcStateOnDocumentMutation()
            pushUndo()
            _layers[idx] = layer.copy(isVisible = !layer.isVisible)
        }
        if (_trimExtendMode.value != null) cancelTrimExtend()
        if (_stretchStage.value != null) cancelStretch()
        // 隐藏后把该层基元从选择集剔除，避免误删/误移动不可见元素
        if (!_layers[idx].isVisible) {
            val sel = _selection.value.selectedIndices
            val pruned = sel.filter { _primitives.getOrNull(it)?.layerId != id }.toSet()
            if (pruned.size != sel.size) {
                _selection.value = _selection.value.copy(
                    selectedIndices = pruned,
                    bounds = computeSelectionBounds(pruned),
                    rotation = computeSelectionRotation(pruned)
                )
            }
        }
    }

    fun deleteLayer(id: Int) {
        if (_offsetMode.value) cancelOffsetMode()
        if (id == 0) return  // 图层0不可删除
        if (_layers.size <= 1) return
        if (_trimExtendMode.value != null) cancelTrimExtend()
        if (_stretchStage.value != null) cancelStretch()
        clearCircleArcStateOnDocumentMutation()
        pushUndo()
        removeLayerInternal(id)
    }

    /** 删除图层及其基元，不记撤销（由调用方统一记） */
    private fun removeLayerInternal(id: Int) {
        _layers.removeAll { it.id == id }
        _primitives.removeAll { it.layerId == id }
        if (_activeLayerId.value == id) _activeLayerId.value = _layers.first().id
    }

    fun moveLayer(fromIndex: Int, toIndex: Int) {
        if (_offsetMode.value) cancelOffsetMode()
        val zeroIdx = _layers.indexOfLast { it.id == 0 }
        // 不允许移动图层0，也不允许移动到图层0之后
        if (fromIndex == zeroIdx || toIndex > zeroIdx || toIndex < 0) return
        if (fromIndex == toIndex) return
        clearCircleArcStateOnDocumentMutation()
        pushUndo()
        val layer = _layers.removeAt(fromIndex)
        _layers.add(toIndex, layer)
    }

    fun mergeLayerDown(id: Int) {
        if (_offsetMode.value) cancelOffsetMode()
        if (id == 0) return  // 图层0不能向下合并
        val idx = _layers.indexOfFirst { it.id == id }
        if (idx < 0) return
        // 找到下一层（更靠近图层0的方向）
        val belowIdx = idx + 1
        if (belowIdx >= _layers.size) return
        val belowId = _layers[belowIdx].id
        // 记撤销
        clearCircleArcStateOnDocumentMutation()
        pushUndo()
        // 把当前层的所有基元移到下层
        for (i in _primitives.indices) {
            val p = _primitives[i]
            if (p.layerId == id) _primitives[i] = p.withLayerId(belowId)
        }
        removeLayerInternal(id)  // 不重复记撤销
        _activeLayerId.value = belowId
    }

    fun renameLayer(id: Int, name: String) {
        if (_offsetMode.value) cancelOffsetMode()
        clearCircleArcStateOnDocumentMutation()
        pushUndo()
        val idx = _layers.indexOfFirst { it.id == id }
        if (idx >= 0) _layers[idx] = _layers[idx].copy(name = name)
    }

    // ═══════════════════════════════════════════════════════
    //  撤销 / 重做
    // ═══════════════════════════════════════════════════════

    fun undo() {
        // 多段线草稿期：顶栏撤销 = 退一点（不动 undoHistory、不落盘）
        if (polylineDraft.isNotEmpty()) {
            undoLastPolylineVertex()
            return
        }
        if (_offsetMode.value) cancelOffsetMode()
        if (undoHistory.isEmpty()) return
        if (_trimExtendMode.value != null) cancelTrimExtend()
        if (_stretchStage.value != null) cancelStretch()
        _currentPrimitive.value = null; _pendingEdit.value = PendingEdit()
        // 撤销恢复后清圆弧草稿/待确认并同步创建态（圆弧模式连续画弧），复位手柄撤销去重标记
        syncCircleArcToolState()
        syncPolylineToolState()
        arcHandleUndoPushed = false
        lineEndpointUndoPushed = false
        redoHistory.add(takeSnapshot())
        restoreSnapshot(undoHistory.removeLast())
        _canUndo.value = undoHistory.isNotEmpty(); _canRedo.value = true
        _transformState = null; _eraserUndoPushed = false
        clearPolylineEditState()
    }

    fun redo() {
        // 多段线草稿期：重做 no-op（草稿尚未落盘）
        if (polylineDraft.isNotEmpty()) return
        if (_offsetMode.value) cancelOffsetMode()
        if (redoHistory.isEmpty()) return
        if (_trimExtendMode.value != null) cancelTrimExtend()
        if (_stretchStage.value != null) cancelStretch()
        _currentPrimitive.value = null; _pendingEdit.value = PendingEdit()
        // 重做恢复后清圆弧草稿/待确认并同步创建态，复位手柄撤销去重标记
        syncCircleArcToolState()
        syncPolylineToolState()
        arcHandleUndoPushed = false
        lineEndpointUndoPushed = false
        undoHistory.add(takeSnapshot())
        restoreSnapshot(redoHistory.removeLast())
        _canUndo.value = true; _canRedo.value = redoHistory.isNotEmpty()
        _transformState = null; _eraserUndoPushed = false
        clearPolylineEditState()
    }

    fun clearAll() {
        if (_offsetMode.value) cancelOffsetMode()
        // 清空动作同时丢弃圆弧草稿；待确认弧一并丢弃并复位正交会话
        clearCircleArcStateOnDocumentMutation()
        if (_primitives.isEmpty()) return
        if (_trimExtendMode.value != null) cancelTrimExtend()
        pushUndo()
        _primitives.clear()
    }

    // ═══════════════════════════════════════════════════════
    //  文件输入输出
    // ═══════════════════════════════════════════════════════

    // ─── 保存管线（2026-12-21 同步浅捕获 + 后台构建/写盘 + 同路径合并）───
    // 主线程在 saveNow/autoSave 只做一次一致的浅捕获（SaveCapture：列表引用 + 文档标量，O(N)），
    // buildDocument / packUndoHistory / normalizeAll / cacheData 全部在后台写盘线程完成。
    // 单线程 saveExecutor 保证落盘顺序 = 提交顺序（后写的状态一定是最新的）；
    // pendingWriteQueue 按路径合并：排队中的旧保存任务被同路径最新任务取代丢弃（SUPERSEDED），
    // 正在写的任务不取消，保证源文件任一时刻完整且最终为最新快照。
    // 目标文件在入队时就固定下来：排队期间用户可能已经切到别的图纸，
    // 放到执行时再读 _documentFile 会把旧文档写进新文件。
    private val saveExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "scheda-save").also { it.isDaemon = true }
    }
    /**
     * 撤销历史增量打包缓存：只在 saveExecutor 单线程内读写，主线程只能投递 reset 任务，不得直接访问。
     */
    private val undoHistoryPackCache = UndoHistoryPackCache()
    /** 打开缓存磁盘写入单独排队：不占保存线程、也不让分享等待缓存落盘；同路径只保留最新待写。 */
    private val cacheExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "scheda-opencache").also { it.isDaemon = true }
    }
    /** 撤销历史后台补读单独排队，不占打开路径，也不挡保存线程。 */
    private val historyExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "scheda-history").also { it.isDaemon = true }
    }
    private val pendingWriteQueue = PathWriteQueue<PendingSaveJob>()
    private val saveRunning = AtomicBoolean(false)
    private val pendingCacheQueue = PathWriteQueue<CacheWriteJob>()
    private val cacheRunning = AtomicBoolean(false)

    // 防抖：拖动线宽/透明度这类滑条会按帧触发 autoSave，合并成一次浅捕获。
    private val saveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val saveTick = Runnable { enqueueCurrentDocument() }

    private class PendingSaveJob(
        val file: File,
        val path: String,
        val capture: SaveCapture,
        val writeResult: CompletableFuture<WriteOutcome>
    )

    private class CacheWriteJob(
        val file: File,
        val data: DocumentData?,
        val doc: com.scheda.app.model.SchedaDocument?,
        val identity: FileIdentity
    )

    private val historyTracker = HistoryBackfillTracker()
    // 文档身份/上次保存失败标记：主线程与后台写盘线程共享，统一用 saveStateLock 保护。
    private val saveStateLock = Any()
    @Volatile private var lastKnownIdentity: FileIdentity? = null
    @Volatile private var lastSaveFailedFlag = false

    /** 当前活文档是否上次保存失败（热恢复时提示用户磁盘可能是旧版本、退出会重试）。 */
    val lastSaveFailed: Boolean get() = synchronized(saveStateLock) { lastSaveFailedFlag }

    private fun toastOnMain(message: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** 主线程同步浅捕获：只复制列表引用 + 读取全部文档标量（不可变前提见 SaveCapture 注释）。 */
    private fun captureForSave(): SaveCapture {
        val pending = historyTracker.currentHandle()
        val unavailable = pending == null && historyTracker.isFailed()
        return SaveCapture.fromLive(
            primitives = _primitives,
            layers = _layers,
            blockDefs = _blockDefs,
            images = _images,
            undoHistory = undoHistory,
            name = _documentName.value,
            activeLayerId = _activeLayerId.value,
            canvasOffsetX = _canvasOffsetX.value,
            canvasOffsetY = _canvasOffsetY.value,
            canvasScale = _canvasScale.value,
            numberHorizontal = _numberLabel.value.horizontalOnly,
            numberCircled = _numberLabel.value.circled,
            textHorizontal = _textHorizontalOnly.value,
            rangeHorizontal = _rangeLabel.value.horizontalOnly,
            rangeReversed = _rangeLabel.value.reversed,
            rangeNumbersFaceLeft = _rangeLabel.value.numbersFaceLeft,
            defaultArrowSpan = docDefaultArrowSpan,
            strokeWidth = _currentStrokeWidth.value,
            globalLineScale = _globalLineScale.value,
            numberStart = _numberLabel.value.startFrom,
            rangeStart = _rangeLabel.value.startValue,
            rangeEnd = _rangeLabel.value.endValue,
            rangeLastEnd = _rangeLabel.value.lastEndValue,
            pendingHistory = pending,
            historyUnavailable = unavailable
        )
    }

    private fun enqueueCurrentDocument() {
        val f = _documentFile ?: return
        // 历史补读未完成时先不构建/落盘：等补读完成后回主线程补一次自动保存；
        // 补读失败时也绝不自动写盘（避免空历史覆盖旧文件），退出保存 saveNow 会重试补读。
        if (historyTracker.isPending()) {
            historyTracker.markPendingAutoSave()
            return
        }
        if (historyTracker.isFailed()) {
            android.util.Log.w("DrawingViewModel", "跳过自动保存：撤销历史补读失败，避免覆盖旧文件历史")
            return
        }
        enqueueSave(f)
    }

    /**
     * 统一保存入口（saveNow / autoSave 共用）：
     * 主线程同步浅捕获 → 登记 PendingWrites（snapshot 已完成/异常，write 返回显式结果）→ 后台写盘合并排队。
     */
    private fun enqueueSave(file: File) {
        val path = file.absoluteFile.absolutePath
        val capture: SaveCapture
        val snapshotFuture: CompletableFuture<SaveCapture>
        try {
            capture = captureForSave()
            snapshotFuture = CompletableFuture.completedFuture(capture)
        } catch (t: Throwable) {
            // 快照异常（如 OOM）不能静默跳过写盘：记录、提示，并登记失败结果供等待方识别。
            android.util.Log.e("DrawingViewModel", "构建保存快照失败: ${file.absolutePath}", t)
            toastOnMain("保存失败：${file.name}\n无法创建保存快照，请重试")
            markSaveFailed(file)
            val failedSnapshot = CompletableFuture<SaveCapture>().apply { completeExceptionally(t) }
            val failedWrite = CompletableFuture.completedFuture(WriteOutcome.FAILED)
            PendingWrites.track(path, failedSnapshot, failedWrite)
            return
        }
        val writeResult = CompletableFuture<WriteOutcome>()
        val job = PendingSaveJob(file, path, capture, writeResult)
        val replaced = pendingWriteQueue.offer(path, job)
        // 先登记新条目，再结束被合并的旧任务，避免等待方读到旧的 SUPERSEDED 结果。
        PendingWrites.track(path, snapshotFuture, writeResult)
        replaced?.writeResult?.complete(WriteOutcome.SUPERSEDED)
        ensureSaveDrain()
    }

    private fun ensureSaveDrain() {
        if (!saveRunning.compareAndSet(false, true)) return
        saveExecutor.execute {
            try {
                while (true) {
                    val job = pendingWriteQueue.poll() ?: break
                    val outcome = try {
                        executeSaveJob(job)
                    } catch (t: Throwable) {
                        android.util.Log.e("DrawingViewModel", "保存任务异常: ${job.path}", t)
                        toastOnMain("保存失败：${job.file.name}\n${t.message ?: "内部错误"}")
                        markSaveFailed(job.file)
                        WriteOutcome.FAILED
                    }
                    job.writeResult.complete(outcome)
                }
            } finally {
                saveRunning.set(false)
                // 收尾竞态：置回标记的瞬间可能又有新任务入队，补一次排空
                if (!pendingWriteQueue.isEmpty()) ensureSaveDrain()
            }
        }
    }

    /**
     * 后台写盘任务（saveExecutor 单线程）：
     * 先等独立的历史补读结果并合并一次 → 构建文档/缓存数据 → 写源文件（失败重试一次）→ 更新内存/磁盘缓存。
     */
    private fun executeSaveJob(job: PendingSaveJob): WriteOutcome {
        val history = SaveHistoryResolver.resolve(job.capture, MAX_UNDO_HISTORY)
        if (history is HistoryForSave.Unavailable) {
            // 补读失败/超时：禁止用空历史覆盖源文件里的旧历史（旧文件保持不变）
            android.util.Log.e("DrawingViewModel", "保存取消：撤销历史不可用(${history.reason})，保留旧文件 ${job.path}")
            toastOnMain("保存失败：${job.file.name}\n无法读取图纸的撤销历史，已保留原文件内容")
            markSaveFailed(job.file)
            return WriteOutcome.FAILED
        }
        val undoSnapshots = (history as HistoryForSave.Ready).snapshots
        val doc = try {
            SaveDocumentBuilder.buildDocument(serializer, job.capture, undoSnapshots, undoHistoryPackCache)
        } catch (t: Throwable) {
            android.util.Log.e("DrawingViewModel", "构建保存文档失败: ${job.path}", t)
            toastOnMain("保存失败：${job.file.name}\n${t.message ?: "文档构建失败"}")
            markSaveFailed(job.file)
            return WriteOutcome.FAILED
        }
        // 缓存只是提速：准备失败绝不能拖累正常保存
        val cacheData = try {
            SaveDocumentBuilder.buildCacheData(job.capture)
        } catch (t: Throwable) {
            android.util.Log.e("DrawingViewModel", "构建打开缓存失败: ${t.message}")
            null
        }
        return writeDocument(job.file, doc, cacheData, undoSnapshots)
    }

    /**
     * 写盘并保证失败可见：失败重试一次，仍失败弹长效提示并返回 FAILED。
     * 保存失败不能静默——磁盘满/权限被收回时，用户会误以为已经保存，一关就丢。
     */
    private fun writeDocument(
        file: java.io.File,
        doc: com.scheda.app.model.SchedaDocument,
        preparedCacheData: DocumentData?,
        preparedUndo: List<UndoSnapshot>
    ): WriteOutcome {
        val ok = try { storageManager.saveToFile(file, doc) } catch (_: Throwable) { false }
        val saved = ok || try { storageManager.saveToFile(file, doc) } catch (_: Throwable) { false }
        if (!saved) {
            android.util.Log.e("DrawingViewModel", "保存失败: ${file.absolutePath}")
            toastOnMain("保存失败：${file.name}\n请检查存储空间是否已满或权限是否被收回")
            markSaveFailed(file)
            return WriteOutcome.FAILED
        }
        val identity = FileIdentity.of(file)
        if (identity == null) {
            android.util.Log.e("DrawingViewModel", "保存完成但源文件身份不可读: ${file.absolutePath}")
            markSaveFailed(file)
            return WriteOutcome.FAILED
        }
        markSaveSucceeded(file, identity)
        if (preparedCacheData != null) {
            // 保存成功：用刚写完的源文件身份更新内存缓存，重开同一张图可直接用。
            try {
                storageManager.openCache.putMemoryForSave(
                    identity = identity,
                    data = preparedCacheData,
                    undoHistory = preparedUndo,
                    historyReady = true
                )
            } catch (t: Throwable) {
                android.util.Log.e("DrawingViewModel", "更新打开内存缓存失败: ${t.message}")
            }
            scheduleDiskCacheWrite(file, preparedCacheData, identity)
        } else {
            // 未预先准备缓存本体（缓存准备失败）：在缓存线程按快照转换，不覆盖内存缓存。
            val docForCache = doc.copy(undoHistory = null, undoHistoryV2 = null)
            enqueueDocCacheWrite(file, docForCache, identity)
        }
        return WriteOutcome.SUCCESS
    }

    private fun markSaveSucceeded(file: File, identity: FileIdentity) {
        synchronized(saveStateLock) {
            if (_documentFile?.absoluteFile?.absolutePath == file.absoluteFile.absolutePath) {
                lastKnownIdentity = identity
                lastSaveFailedFlag = false
            }
        }
    }

    private fun markSaveFailed(file: File) {
        synchronized(saveStateLock) {
            if (_documentFile?.absoluteFile?.absolutePath == file.absoluteFile.absolutePath) {
                lastSaveFailedFlag = true
            }
        }
    }

    // ─── 打开缓存写盘：同一路径只保留最新待写，正在写的不取消 ───

    private fun scheduleDiskCacheWrite(file: File, data: DocumentData, identity: FileIdentity) {
        enqueueCacheWrite(CacheWriteJob(file, data, null, identity))
    }

    private fun enqueueDocCacheWrite(file: File, doc: com.scheda.app.model.SchedaDocument, identity: FileIdentity) {
        enqueueCacheWrite(CacheWriteJob(file, null, doc, identity))
    }

    private fun enqueueCacheWrite(job: CacheWriteJob) {
        val path = job.file.absoluteFile.absolutePath
        // 同路径已有排队任务则替换丢弃（旧快照会被身份校验跳过，没必要编码写盘）
        pendingCacheQueue.offer(path, job)
        ensureCacheDrain()
    }

    private fun ensureCacheDrain() {
        if (!cacheRunning.compareAndSet(false, true)) return
        cacheExecutor.execute {
            try {
                while (true) {
                    val job = pendingCacheQueue.poll() ?: break
                    if (job.data == null && FileIdentity.of(job.file) != job.identity) continue
                    try {
                        val data = job.data ?: SaveDocumentBuilder.buildOpenCacheData(serializer, job.doc!!)
                        storageManager.openCache.writeDiskWithIdentity(job.file, data, job.identity)
                    } catch (t: Throwable) {
                        android.util.Log.e("DrawingViewModel", "写打开缓存失败: ${t.message}")
                    }
                }
            } finally {
                cacheRunning.set(false)
                if (!pendingCacheQueue.isEmpty()) ensureCacheDrain()
            }
        }
    }

    fun autoSave() {
        if (_documentFile == null) return
        saveHandler.removeCallbacks(saveTick)
        saveHandler.postDelayed(saveTick, SAVE_DEBOUNCE_MS)
    }

    /**
     * 退出图纸 / 手动保存：不阻塞主线程，只做一次一致的浅捕获并入队后台写盘。
     * 快照在返回前已同步完成；buildDocument/packUndoHistory/normalizeAll/cacheData、历史等待合并、
     * 源文件写盘全部在后台线程继续；打开/新建只需保证浅捕获完成。
     */
    fun saveNow() {
        saveHandler.removeCallbacks(saveTick)
        _sliderSaveJob?.cancel()
        historyTracker.clearPendingAutoSave()
        val f = _documentFile ?: return
        // 之前补读失败时，退出保存前再试一次，尽量把文件里的旧历史补回来再写盘
        if (historyTracker.isFailed() && !historyTracker.isPending()) {
            beginHistoryBackfill(f)
        }
        enqueueSave(f)
    }

    /**
     * 同图热恢复判定：当前活文档仍是目标路径 + 文件身份/在途保存校验通过。
     * 命中时调用方直接回画布，不得取消历史补读、不得读缓存或重新 apply。
     */
    fun canHotResume(file: File): Boolean {
        val target = file.absoluteFile.absolutePath
        val docPath: String?
        val expected: FileIdentity?
        synchronized(saveStateLock) {
            docPath = _documentFile?.absoluteFile?.absolutePath
            expected = lastKnownIdentity
        }
        val actual = FileIdentity.of(file)
        val inFlight = PendingWrites.isWriteInFlight(target)
        return HotResumePolicy.canHotResume(target, docPath, expected, actual, inFlight)
    }

    fun getDocumentFile(): java.io.File? = _documentFile

    /** 加载已有文档 */
    fun loadExistingDocument(doc: com.scheda.app.model.SchedaDocument, file: java.io.File) {
        cancelHistoryBackfill()
        val data = serializer.fromDocument(doc)
        val normalized = NumberOps.normalizeAll(data.primitives)
        applyDocumentBody(data, normalized, file, doc.name)
        restoreUndoHistory(doc.undoHistory, doc.undoHistoryV2)  // 恢复随文件保存的撤销存档
        val identity = FileIdentity.of(file) ?: return
        val cacheData = data.copy(primitives = normalized, undoHistory = null, undoHistoryV2 = null)
        try {
            storageManager.openCache.putMemory(identity, cacheData, undoHistory.toList(), historyReady = true)
            scheduleDiskCacheWrite(file, cacheData, identity)
        } catch (t: Throwable) {
            android.util.Log.e("DrawingViewModel", "更新打开缓存失败: ${t.message}")
        }
    }

    /**
     * 打开图纸前清空画布数据。
     *
     * 打开图纸是异步的（读文件 + 反序列化），切屏瞬间新数据还没到；如果不在切屏前清空，
     * 加载期间画布会继续渲染上一张图的图元，出现先显示旧图、约 1 秒后才刷成新图的现象。
     * 这里只清图元/图片/文档名等"画布可见数据"；图层、块定义、画布缩放偏移不做处理，
     * 由随后的 loadExistingData 整体覆盖，避免清空后出现中间态。
     */
    fun clearForDocumentSwitch() {
        cancelHistoryBackfill()
        _primitives.clear()
        _images.clear()
        imageBitmaps.clear()
        _documentName.value = ""
        synchronized(saveStateLock) {
            _documentFile = null
            lastKnownIdentity = null
            lastSaveFailedFlag = false
        }
        resetPerDocumentState()
    }

    /**
     * 打开回退路径失败/被取消后的清理：不留 `_documentFile=null` 但图层/块定义仍是旧图的半状态。
     * 仅在当前请求仍是有效请求（未被更新请求接管/取消）时由调用方执行。
     */
    fun resetAfterFailedOpen() {
        cancelHistoryBackfill()
        synchronized(saveStateLock) {
            _documentFile = null
            lastKnownIdentity = null
            lastSaveFailedFlag = false
        }
        _primitives.clear()
        _images.clear()
        imageBitmaps.clear()
        _layers.clear()
        _layers.add(Layer(id = 0, name = "图层0"))
        _blockDefs.clear()
        _activeLayerId.value = 0
        _canvasScale.value = 1f
        _canvasOffsetX.value = 0f
        _canvasOffsetY.value = 0f
        _documentName.value = ""
        _documentParent = null
        resetPerDocumentState()
    }

    /**
     * 从已转换的 DocumentData 加载（磁盘快照或正常解析后的主线程应用）。
     * 打开路径不携带撤销历史；历史由 [beginHistoryBackfill] 在后台补读并合并。
     * [rebuildDiskCache] 为 true 时顺手在后台重建磁盘快照（缓存缺失/损坏回退正常解析后用）。
     */
    fun loadExistingData(data: DocumentData, file: java.io.File, rebuildDiskCache: Boolean = false) {
        cancelHistoryBackfill()
        val normalized = NumberOps.normalizeAll(data.primitives)
        applyDocumentBody(data, normalized, file, file.nameWithoutExtension)
        restoreUndoHistory(data.undoHistory, data.undoHistoryV2)
        val hadInlineHistory = data.undoHistory != null || data.undoHistoryV2 != null
        val cacheData = data.copy(primitives = normalized, undoHistory = null, undoHistoryV2 = null)
        val identity = FileIdentity.of(file)
        if (identity != null) {
            try {
                storageManager.openCache.putMemory(
                    identity = identity,
                    data = cacheData,
                    undoHistory = if (hadInlineHistory) undoHistory.toList() else null,
                    historyReady = hadInlineHistory
                )
                if (rebuildDiskCache) scheduleDiskCacheWrite(file, cacheData, identity)
            } catch (t: Throwable) {
                android.util.Log.e("DrawingViewModel", "更新打开缓存失败: ${t.message}")
            }
        }
        if (!hadInlineHistory) beginHistoryBackfill(file)
    }

    private fun applyDocumentBody(
        data: DocumentData,
        normalizedPrimitives: List<DrawingPrimitive>,
        file: java.io.File,
        documentName: String
    ) {
        _primitives.clear()
        for (p in normalizedPrimitives) _primitives.add(p)
        _layers.clear(); for (l in data.layers) _layers.add(l)
        _blockDefs.clear(); for (b in data.blockDefs) _blockDefs.add(b)
        _images.clear(); for (i in data.images) _images.add(i)
        imageBitmaps.clear()
        if (data.images.isNotEmpty()) decodeImageBitmapsAsync(data.images)
        mergeBlockFiles()
        _canvasScale.value = data.canvasScale
        _canvasOffsetX.value = data.canvasOffsetX
        _canvasOffsetY.value = data.canvasOffsetY
        _activeLayerId.value = data.activeLayerId
        _documentName.value = documentName
        synchronized(saveStateLock) {
            _documentFile = file
            lastKnownIdentity = FileIdentity.of(file)
            lastSaveFailedFlag = false
        }
        applyDocumentVariables(data)
        resetPerDocumentState()
        invalidateUndoPackCacheOnSaveThread()
    }

    /**
     * 文档切换/重新打开后旧缓存不再适用：主线程只向写盘线程投递失效任务，不直接读写缓存。
     * 这是按真实对象身份自动回退之外的内存释放优化（投递顺序不保证，正确性不依赖它）。
     */
    private fun invalidateUndoPackCacheOnSaveThread() {
        saveExecutor.execute { undoHistoryPackCache.reset() }
    }

    /** 优先用内存里的最近一张快照直接恢复；历史也已在内存里时连补读都省掉。 */
    fun tryLoadFromMemoryCache(file: java.io.File): Boolean {
        val hit = storageManager.openCache.readMemory(file) ?: return false
        cancelHistoryBackfill()
        val normalized = NumberOps.normalizeAll(hit.data.primitives)
        applyDocumentBody(hit.data, normalized, file, file.nameWithoutExtension)
        val snapshots = hit.undoHistory
        if (hit.historyReady && snapshots != null) {
            undoHistory.clear()
            for (s in snapshots.takeLast(MAX_UNDO_HISTORY)) undoHistory.add(s)
            _canUndo.value = undoHistory.isNotEmpty()
        } else {
            beginHistoryBackfill(file)
        }
        return true
    }

    // ─── 撤销历史后台补读 ─────────────────────────────────

    private fun beginHistoryBackfill(file: java.io.File) {
        // 取消旧文档的合并资格并开始新一次补读；旧独立句柄不会被完成，旧写盘仍可等它。
        historyTracker.cancel()
        val session = historyTracker.begin()
        val generation = session.generation
        val handle = session.handle
        val liveImages = _images.toList()
        val task = Runnable {
            var loadedOk = false
            var snapshots: List<UndoSnapshot> = emptyList()
            try {
                when (val result = storageManager.loadUndoHistory(file)) {
                    is UndoHistoryLoadResult.Failed -> {
                        loadedOk = false
                    }
                    is UndoHistoryLoadResult.Loaded -> {
                        val histV2 = result.data?.undoHistoryV2
                        val legacy = result.data?.undoHistory
                        snapshots = when {
                            histV2 != null -> unpackUndoHistory(histV2, liveImages).takeLast(MAX_UNDO_HISTORY)
                            !legacy.isNullOrEmpty() -> legacy.map { serializableToUndoSnapshot(it) }.takeLast(MAX_UNDO_HISTORY)
                            else -> emptyList()
                        }
                        loadedOk = true
                    }
                }
            } catch (t: Throwable) {
                android.util.Log.e("DrawingViewModel", "撤销历史补读失败: ${file.absolutePath}", t)
                loadedOk = false
                snapshots = emptyList()
            }
            // 独立结果在后台线程直接完成，不依赖主线程 post：主线程繁忙/已取消都不放行/卡住写盘等待者。
            handle.complete(if (loadedOk) HistoryBackfillOutcome.Loaded(snapshots) else HistoryBackfillOutcome.Failed)
            // 回主线程只负责把结果合并进当前 UI 文档（若已切文档/取消则跳过）。
            saveHandler.post { finishHistoryBackfillOnMain(file, generation, loadedOk, snapshots) }
        }
        try {
            historyExecutor.execute(task)
        } catch (t: Throwable) {
            android.util.Log.e("DrawingViewModel", "提交撤销历史补读任务失败", t)
            handle.complete(HistoryBackfillOutcome.Failed)
            saveHandler.post { finishHistoryBackfillOnMain(file, generation, false, emptyList()) }
        }
    }

    private fun finishHistoryBackfillOnMain(
        file: java.io.File,
        generation: Long,
        loadedOk: Boolean,
        snapshots: List<UndoSnapshot>
    ) {
        val isCurrent = historyTracker.finishOnMain(generation, loadedOk)
        if (isCurrent) {
            if (loadedOk) {
                // 文件里的旧快照排在当前会话新操作之前；超上限保留最新的若干条。
                val merged = UndoHistoryMerge.merge(snapshots, undoHistory.toList(), MAX_UNDO_HISTORY)
                undoHistory.clear()
                undoHistory.addAll(merged)
                _canUndo.value = undoHistory.isNotEmpty()
                try {
                    storageManager.openCache.updateMemoryHistory(file, undoHistory.toList())
                } catch (t: Throwable) {
                    android.util.Log.e("DrawingViewModel", "更新内存撤销历史失败: ${t.message}")
                }
            } else {
                android.widget.Toast.makeText(
                    appContext,
                    "撤销历史读取失败，退出保存时将重试并保留旧文件历史",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
        if (isCurrent && historyTracker.consumePendingAutoSave(generation)) {
            saveHandler.removeCallbacks(saveTick)
            enqueueCurrentDocument()
        }
    }

    private fun cancelHistoryBackfill() {
        historyTracker.cancel()
    }

    /**
     * 应用图纸级变量（每张图纸独立，文件间不共享）。
     * 旧版文件缺少这些字段时为 null，回退到默认值：
     * 线性比例=1，线宽=5，数字=1，区间数字首数字=1、尾数字为空。
     */
    private fun applyDocumentVariables(data: DocumentData) {
        // 方向预设与箭头跨距（原有文档级字段）
        _numberLabel.value = _numberLabel.value.copy(horizontalOnly = data.numberHorizontal)
        _numberLabel.value = _numberLabel.value.copy(circled = data.numberCircled)
        _textHorizontalOnly.value = data.textHorizontal
        _rangeLabel.value = _rangeLabel.value.copy(
            horizontalOnly = data.rangeHorizontal,
            reversed = data.rangeReversed,
            numbersFaceLeft = data.rangeNumbersFaceLeft
        )
        docDefaultArrowSpan = data.defaultArrowSpan
        _rangeLabel.value = _rangeLabel.value.copy(arrowSpan = data.defaultArrowSpan)
        // 线宽、线性比例、数字、区间数字首/尾数字
        _currentStrokeWidth.value = (data.strokeWidth ?: 5f).coerceIn(1f, 40f)
        _globalLineScale.value = (data.globalLineScale ?: 1f).coerceIn(0.25f, 4f)
        val numStart = data.numberStart ?: 1
        _numberLabel.value = _numberLabel.value.copy(startFrom = numStart, currentValue = numStart)
        _rangeLabel.value = _rangeLabel.value.copy(
            startValue = data.rangeStart ?: 1,
            endValue = data.rangeEnd ?: 2,
            lastEndValue = data.rangeLastEnd ?: 1
        )
    }

    /** 每个图纸文件独立的状态：撤销/重做历史、选择、变换残留（文件间不共享） */
    private fun resetPerDocumentState() {
        undoHistory.clear(); redoHistory.clear()
        _canUndo.value = false; _canRedo.value = false
        clearSelection()
        _pendingEdit.value = PendingEdit()
        _currentPrimitive.value = null
        // 新图纸不继承圆弧草稿/待确认；按圆弧开关 + 当前工具同步创建态
        syncCircleArcToolState()
        // 新图纸不继承多段线草稿/吸附池与顶点选中
        syncPolylineToolState()
        clearPolylineEditState()
        _imageManageActive.value = false
        _imgSelectedId.value = null
    }

    private fun mergeBlockFiles() {
        val fileBlocks = storageManager.loadAllBlockFiles().mapNotNull { serializer.serializableToBlockDef(it) }
        val existingIds = _blockDefs.map { it.id }.toSet()
        for (fb in fileBlocks) {
            if (fb.id !in existingIds) {
                _blockDefs.add(fb)
            }
        }
    }

    fun exportDxf(context: Context, uri: Uri): Boolean {
        _lastExportWarnings.value = 0
        return try {
            // 临时目录：DXF 与参考图片同目录生成（IMAGE 实体是相对文件名引用）
            val tmpDir = File(context.cacheDir, "dxf_out_${System.currentTimeMillis()}").apply { mkdirs() }
            val tmpFile = File(tmpDir, "${_documentName.value.ifBlank { "export" }}.dxf")
            val res = DxfExporter.export(
                context, tmpFile.absolutePath,
                _primitives.toList(), _layers.toList(), _blockDefs.toList(), _images.toList()
            )
            if (!res.success) {
                android.util.Log.e("DxfExport", "Export failed: ${DxfExporter.getLastError()}")
                tmpDir.deleteRecursively()
                return false
            }
            val out = context.contentResolver.openOutputStream(uri)
            if (out == null) {
                android.util.Log.e("DxfExport", "openOutputStream returned null for uri=$uri")
                tmpDir.deleteRecursively()
                return false
            }
            out.use { o ->
                if (res.imageFiles.isEmpty()) {
                    tmpFile.inputStream().use { ins -> ins.copyTo(o) }
                } else {
                    // 含参考图片：打包 ZIP（解压后 DXF 与图片须放同一目录）
                    java.util.zip.ZipOutputStream(o.buffered()).use { zos ->
                        zos.putNextEntry(java.util.zip.ZipEntry(tmpFile.name))
                        tmpFile.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        for (imgFile in res.imageFiles) {
                            zos.putNextEntry(java.util.zip.ZipEntry(imgFile.name))
                            imgFile.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                }
            }
            tmpDir.deleteRecursively()
            _lastExportWarnings.value = res.warningCount
            true
        } catch (e: Exception) {
            android.util.Log.e("DxfExport", "Export failed", e)
            false
        }
    }

    /** 手动保存（分享前等场景，必须拿到已落盘的文件，故同步等待） */
    fun manualSave(context: Context) { saveNow() }

    // ═══════════════════════════════════════════════════════
    //  橡皮擦
    // ═══════════════════════════════════════════════════════

    private fun performErasure(worldPoint: Point2D) {
        val rSq = _eraserRadius.value * _eraserRadius.value
        _eraserTouchPoint.value = worldPoint
        val activeLayer = _layers.find { it.id == _activeLayerId.value }
        if (activeLayer?.isLocked == true) return

        val toRemove = mutableListOf<DrawingPrimitive>()
        val toAdd = mutableListOf<DrawingPrimitive>()

        for (p in _primitives) {
            if (p.layerId != _activeLayerId.value) continue
            if (!eraserHitBounds(p, worldPoint, rSq)) continue
            when (p) {
                is DrawingPrimitive.FreehandPath -> eraseFreehand(p, worldPoint, rSq, toRemove, toAdd)
                is DrawingPrimitive.RectanglePrimitive -> eraseRect(p, worldPoint, rSq, toRemove, toAdd)
                is DrawingPrimitive.CirclePrimitive -> eraseCircle(p, worldPoint, rSq, toRemove, toAdd)
                is DrawingPrimitive.LinePrimitive -> eraseLine(p, worldPoint, rSq, toRemove, toAdd)
                is DrawingPrimitive.ArcPrimitive -> eraseArc(p, worldPoint, rSq, toRemove)
                is DrawingPrimitive.PolylinePrimitive -> erasePolyline(p, worldPoint, rSq, toRemove, toAdd)
                is DrawingPrimitive.NumberLabelPrimitive -> {
                    // 文字/数字大小不受线型比例影响，命中检测与渲染一致（strokeScale=1）
                    if (textHitByEraser(p.x, p.y, p.value.toString(), p.fontSize, p.rotation, worldPoint, rSq, 1f)) toRemove.add(p)
                }
                is DrawingPrimitive.TextPrimitive -> {
                    if (textHitByEraser(p.x, p.y, p.text, p.fontSize, p.rotation, worldPoint, rSq, 1f)) toRemove.add(p)
                }
                is DrawingPrimitive.RangeLabelPrimitive -> eraseRangeLabel(p, worldPoint, rSq, toRemove)
                is DrawingPrimitive.BlockRefPrimitive -> eraseBlockRef(p, worldPoint, rSq, toRemove)
                is DrawingPrimitive.FillRegionPrimitive -> {
                    // 填充按「整体」擦除：落在区域内的笔触直接删掉这一块色块
                    if (p.containsPoint(worldPoint.x, worldPoint.y)) toRemove.add(p)
                }
            }
        }

        if (toRemove.isNotEmpty() || toAdd.isNotEmpty()) {
            if (!_eraserUndoPushed) {
                pushUndo()
                _eraserUndoPushed = true
            }
            redoHistory.clear(); _canRedo.value = false
            _primitives.removeAll(toRemove)
            _primitives.addAll(toAdd)
            hasUnsavedChanges = true
        }
    }

    // ─── 橡皮擦辅助 ──────────────────────────────────────

    private fun distSq(a: Point2D, b: Point2D): Float {
        val dx = a.x - b.x; val dy = a.y - b.y
        return dx * dx + dy * dy
    }

    /** 线段与圆的交点，返回所有在 [0,1] 内的参数 t（排序后），空列表=无交点 */
    private fun segmentCircleIntersectAll(p1: Point2D, p2: Point2D, center: Point2D, rSq: Float): List<Float> {
        val dx = p2.x - p1.x; val dy = p2.y - p1.y
        val fx = p1.x - center.x; val fy = p1.y - center.y
        val a = dx * dx + dy * dy
        if (a < 0.0001f) return if (distSq(p1, center) < rSq) listOf(0f) else emptyList()
        val b = 2f * (fx * dx + fy * dy)
        val c = fx * fx + fy * fy - rSq
        val disc = b * b - 4f * a * c
        val eps = 1e-4f
        if (disc < -eps) return emptyList()
        val sqrtD = sqrt(maxOf(disc, 0f))
        val t1 = (-b - sqrtD) / (2f * a)
        val t2 = (-b + sqrtD) / (2f * a)
        // 切点（t1==t2 或近切）两个都保留：splitFreehand 会翻转两次=净零变化。
        // 若合并成一个，inside 只翻转一次，切点之后的部分会被误判为圆内而整段删除。
        // 同理，[0,1] 之外的 t 绝不能宽容钳入区间：t<0 的交点在线段起点之前，
        // 钳到 0 会多翻转一次 inside，导致整条线被误判为圆内而整根删除
        return buildList {
            if (t1 >= 0f && t1 <= 1f) add(t1)
            if (t2 >= 0f && t2 <= 1f) add(t2)
        }.sorted()
    }

    /** 在圆交点处切断路径，去掉圈内段，保留圈外段；支持开放/闭合路径 */
    private fun splitFreehand(points: List<Point2D>, center: Point2D, rSq: Float, isClosed: Boolean = false): List<List<Point2D>> {
        if (points.size < 2) return emptyList()
        val n = points.size
        val edgeCount = if (isClosed) n else n - 1
        val result = mutableListOf<List<Point2D>>()
        val current = mutableListOf<Point2D>()

        val epsSq = 4f
        fun addDistinct(pt: Point2D) {
            if (current.isEmpty() || distSq(current.last(), pt) > epsSq) current.add(pt)
        }
        fun emit() {
            if (current.size >= 2) result.add(current.toList())
            current.clear()
        }

        if (distSq(points[0], center) > rSq) current.add(points[0])

        // 每条边按交点切成子段，用子段中点是否在圆内决定保留/丢弃。
        // 不能用 inside 翻转计数：圆边界恰好穿过折线顶点时，相邻两条边会各报一个
        // 交点（前一条 t=1、后一条 t=0），inside 翻转两次净零变化，顶点之后的
        // 所有点被误判为圆内，导致整段残留被吞掉
        for (i in 0 until edgeCount) {
            val a = points[i]
            val b = if (isClosed && i == edgeCount - 1) points[0] else points[i + 1]
            val ts = segmentCircleIntersectAll(a, b, center, rSq)
            var tPrev = 0f
            for (t in ts) {
                val tm = (tPrev + t) / 2f
                val mx = a.x + tm * (b.x - a.x); val my = a.y + tm * (b.y - a.y)
                if (distSq(Point2D(mx, my), center) > rSq) {
                    // 圆外子段：当前没有进行中的保留段时，以子段起点（交点）作为段首
                    if (current.isEmpty()) current.add(Point2D(a.x + tPrev * (b.x - a.x), a.y + tPrev * (b.y - a.y)))
                    addDistinct(Point2D(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y)))
                } else {
                    emit()
                }
                tPrev = t
            }
            // 末尾子段 [tPrev, 1]
            val tm = (tPrev + 1f) / 2f
            val mx = a.x + tm * (b.x - a.x); val my = a.y + tm * (b.y - a.y)
            if (distSq(Point2D(mx, my), center) > rSq) {
                if (current.isEmpty()) current.add(Point2D(a.x + tPrev * (b.x - a.x), a.y + tPrev * (b.y - a.y)))
                addDistinct(b)
            } else {
                emit()
            }
        }
        if (current.size >= 2) {
            // 闭合路径起点已经作为第一点，避免末尾重复
            if (isClosed && current.size > 2 && distSq(current.first(), current.last()) <= epsSq) {
                current.removeAt(current.size - 1)
            }
            if (current.size >= 2) result.add(current.toList())
        }
        // Post-merge: remove near-duplicate consecutive points (within 1px)
        val deduped = result.map { seg ->
            if (seg.size <= 2) seg
            else {
                val out = mutableListOf(seg[0])
                for (k in 1 until seg.size) {
                    if (distSq(out.last(), seg[k]) > 1f) out.add(seg[k])
                }
                out
            }
        }
        // Filter out degenerate segments (碎段渲染成圆头小点"圆啾啾")。
        // 阈值随橡皮半径缩放：小于橡皮尺度的残余段基本都是切割副产品而非有意保留
        val minSegLen = maxOf(8f, sqrt(rSq) * 0.3f)
        return deduped.filter { seg ->
            if (seg.size < 2) return@filter false
            var totalLen = 0f
            for (j in 1 until seg.size) {
                val dx = seg[j].x - seg[j - 1].x; val dy = seg[j].y - seg[j - 1].y
                totalLen += sqrt(dx * dx + dy * dy)
            }
            totalLen >= minSegLen
        }
    }

    /** 通用几何形状擦除命中检测：点在圆内或任意边与圆相交 */
    private fun shapeHitByEraser(pts: List<Point2D>, center: Point2D, rSq: Float, isClosed: Boolean): Boolean {
        if (pts.isEmpty()) return false
        if (pts.any { distSq(it, center) <= rSq }) return true
        val edgeCount = if (isClosed) pts.size else pts.size - 1
        for (i in 0 until edgeCount) {
            val a = pts[i]
            val b = if (isClosed && i == edgeCount - 1) pts[0] else pts[i + 1]
            if (segmentCircleIntersectAll(a, b, center, rSq).isNotEmpty()) return true
        }
        return false
    }

    /** 旋转文字包围盒与圆相交检测 */
    private fun textHitByEraser(x: Float, y: Float, text: String, fontSize: Float, rotation: Float, center: Point2D, rSq: Float, strokeScale: Float = 1f): Boolean {
        if (text.isEmpty()) return distSq(Point2D(x, y), center) <= rSq
        boundsMeasurePaint.textSize = fontSize * 1.3f * strokeScale
        val halfW = boundsMeasurePaint.measureText(text) / 2f
        val fm = boundsMeasurePaint.fontMetrics
        val halfH = (fm.descent - fm.ascent) / 2f
        val cosR = cos(rotation); val sinR = sin(rotation)
        val corners = listOf(
            Point2D(-halfW, -halfH), Point2D(halfW, -halfH),
            Point2D(halfW, halfH), Point2D(-halfW, halfH)
        ).map { local ->
            val rx = local.x * cosR - local.y * sinR
            val ry = local.x * sinR + local.y * cosR
            Point2D(x + rx, y + ry)
        }
        return shapeHitByEraser(corners, center, rSq, isClosed = true)
    }

    // ─── 各元素类型的独立擦除方法 ─────────────────────

    private fun eraseFreehand(p: DrawingPrimitive.FreehandPath, center: Point2D, rSq: Float,
                              toRemove: MutableList<DrawingPrimitive>, toAdd: MutableList<DrawingPrimitive>) {
        if (shapeHitByEraser(p.points, center, rSq, isClosed = p.isClosed)) {
            toRemove.add(p)
            if (_fineEraseEnabled.value) {
                val segments = splitFreehand(p.points, center, rSq, isClosed = p.isClosed)
                for (seg in segments) {
                    if (seg.size >= 2) toAdd.add(p.copy(points = seg, isClosed = false,
                        sharpCorners = remapSharpCorners(p.points, p.sharpCorners, seg) +
                            cutEndMarkers(seg, p.points.first(), p.points.last(), p.isClosed)))
                }
            }
        }
    }

    /** 切割后按点坐标重映射尖角索引：splitFreehand 会插入交点/裁掉点，旧索引指向的点已错位 */
    private fun remapSharpCorners(oldPoints: List<Point2D>, oldSharp: Set<Int>, seg: List<Point2D>): Set<Int> {
        if (oldSharp.isEmpty()) return emptySet()
        val sharpPts = oldSharp.mapNotNullTo(HashSet<Point2D>()) { oldPoints.getOrNull(it) }
        if (sharpPts.isEmpty()) return emptySet()
        return seg.indices.filterTo(HashSet<Int>()) { seg[it] in sharpPts }
    }

    /**
     * 擦除断口标记：段首/段尾只要不是原图元的原生端点，就是橡皮切出来的断口。
     * 记入 sharpCorners 后渲染用方头直切（Butt）+ 斜接（Miter），
     * 避免粗线在断口处出现圆头、看起来像被啃成斜角（允许角被擦掉，但切口要直）。
     */
    private fun cutEndMarkers(
        seg: List<Point2D>,
        origStart: Point2D?,
        origEnd: Point2D?,
        origClosed: Boolean
    ): Set<Int> {
        if (seg.size < 2) return emptySet()
        val eps = 0.01f
        val mark = HashSet<Int>(2)
        val startNative = !origClosed && origStart != null &&
            abs(seg.first().x - origStart.x) < eps && abs(seg.first().y - origStart.y) < eps
        val endNative = !origClosed && origEnd != null &&
            abs(seg.last().x - origEnd.x) < eps && abs(seg.last().y - origEnd.y) < eps
        if (!startNative) mark.add(0)
        if (!endNative) mark.add(seg.lastIndex)
        return mark
    }

    private fun eraseRect(p: DrawingPrimitive.RectanglePrimitive, center: Point2D, rSq: Float,
                          toRemove: MutableList<DrawingPrimitive>, toAdd: MutableList<DrawingPrimitive>) {
        val pts = rectToPoints(p)
        if (shapeHitByEraser(pts, center, rSq, isClosed = true)) {
            toRemove.add(p)
            if (_fineEraseEnabled.value) {
                val segments = splitFreehand(pts, center, rSq, isClosed = true)
                val xs = p.corners.map { it.x }; val ys = p.corners.map { it.y }
                val w = xs.max() - xs.min(); val h = ys.max() - ys.min()
                val segX = maxOf(4, minOf(200, (w / 20f + 0.5f).toInt()))
                val segY = maxOf(4, minOf(200, (h / 20f + 0.5f).toInt()))
                for (seg in segments) {
                    if (seg.size >= 2) {
                        val cornerSet = mutableSetOf<Int>()
                        for (k in seg.indices) {
                            val pt = seg[k]
                            if ((abs(pt.x - pts[0].x) < 0.01f && abs(pt.y - pts[0].y) < 0.01f) ||
                                (abs(pt.x - pts[segX].x) < 0.01f && abs(pt.y - pts[segX].y) < 0.01f) ||
                                (abs(pt.x - pts[segX + segY].x) < 0.01f && abs(pt.y - pts[segX + segY].y) < 0.01f) ||
                                (abs(pt.x - pts[2 * segX + segY].x) < 0.01f && abs(pt.y - pts[2 * segX + segY].y) < 0.01f)) {
                                cornerSet.add(k)
                            }
                        }
                        toAdd.add(DrawingPrimitive.FreehandPath(points = seg, color = p.color, strokeWidth = p.strokeWidth, layerId = p.layerId, lineStyle = p.lineStyle, lineScaleFactor = p.lineScaleFactor, sharpCorners = cornerSet + cutEndMarkers(seg, null, null, true)))
                    }
                }
            }
        }
    }

    private fun eraseCircle(p: DrawingPrimitive.CirclePrimitive, center: Point2D, rSq: Float,
                            toRemove: MutableList<DrawingPrimitive>, toAdd: MutableList<DrawingPrimitive>) {
        val pts = circleToPoints(p)
        if (shapeHitByEraser(pts, center, rSq, isClosed = true)) {
            toRemove.add(p)
            if (_fineEraseEnabled.value) {
                val segments = splitFreehand(pts, center, rSq, isClosed = true)
                for (seg in segments) {
                    if (seg.size >= 2) toAdd.add(DrawingPrimitive.FreehandPath(points = seg, color = p.color, strokeWidth = p.strokeWidth, layerId = p.layerId, lineStyle = p.lineStyle, lineScaleFactor = p.lineScaleFactor, sharpCorners = cutEndMarkers(seg, null, null, true)))
                }
            }
        }
    }

    private fun eraseLine(p: DrawingPrimitive.LinePrimitive, center: Point2D, rSq: Float,
                          toRemove: MutableList<DrawingPrimitive>, toAdd: MutableList<DrawingPrimitive>) {
        val pts = lineToPoints(p)
        if (shapeHitByEraser(pts, center, rSq, isClosed = false)) {
            toRemove.add(p)
            if (_fineEraseEnabled.value) {
                val segments = splitFreehand(pts, center, rSq, isClosed = false)
                for (seg in segments) {
                    if (seg.size >= 2) toAdd.add(DrawingPrimitive.FreehandPath(points = seg, color = p.color, strokeWidth = p.strokeWidth, layerId = p.layerId, lineStyle = p.lineStyle, lineScaleFactor = p.lineScaleFactor, sharpCorners = cutEndMarkers(seg, pts.first(), pts.last(), false)))
                }
            }
        }
    }

    /**
     * 圆弧擦除（P0 整段删除，与圆/椭圆的粗擦一致）：按 [ArcMath.fencePolyline] 采样折线
     * 与橡皮圆求交/含点判定，命中即整条移除；P1 再像 eraseCircle 一样按交点切分成子弧段。
     */
    private fun eraseArc(p: DrawingPrimitive.ArcPrimitive, center: Point2D, rSq: Float,
                         toRemove: MutableList<DrawingPrimitive>) {
        val pts = ArcMath.fencePolyline(p.toArcSpec())
        if (pts.isNotEmpty() && shapeHitByEraser(pts, center, rSq, isClosed = false)) {
            toRemove.add(p)
        }
    }

    /**
     * 多段线擦除：
     *  - 命中判定见 [PolylineMath.eraserHit]（笔触到路径距离 ≤ radius，或闭合多段线内部命中）；
     *  - `_fineEraseEnabled=true` 细擦：`PolylineMath.splitAtCircle` 按擦除圆切段，圆内片段丢弃，
     *    圆外片段生成开放多段线（弧段重算 bulge、最短残段过滤同 splitFreehand）；
     *    仅内部命中而路径未进圆（闭合多段线）时保持原对象不动；
     *  - `_fineEraseEnabled=false` 粗擦（口径）：整条删除。
     * 外层循环已做图层检查与 eraserHitBounds 粗筛。
     */
    private fun erasePolyline(p: DrawingPrimitive.PolylinePrimitive, center: Point2D, rSq: Float,
                              toRemove: MutableList<DrawingPrimitive>, toAdd: MutableList<DrawingPrimitive>) {
        if (!PolylineMath.eraserHit(p, center, sqrt(rSq))) return
        if (_fineEraseEnabled.value) {
            val pieces = PolylineMath.splitAtCircle(p, center, rSq, POLYLINE_ERASE_EPS)
            if (pieces.size == 1 && pieces[0] === p) return
            toRemove.add(p)
            toAdd.addAll(pieces)
        } else {
            toRemove.add(p)
        }
    }

    private fun eraseRangeLabel(p: DrawingPrimitive.RangeLabelPrimitive, center: Point2D, rSq: Float,
                                toRemove: MutableList<DrawingPrimitive>) {
        val arrowLen = maxOf(80f * p.arrowSpan, 20f)
        // 区间数字大小不受线型比例影响，命中检测与渲染一致
        boundsMeasurePaint.textSize = p.fontSize * 1.3f
        val textHalfW = maxOf(boundsMeasurePaint.measureText(p.startValue.toString()),
            boundsMeasurePaint.measureText(p.endValue.toString())) / 2f
        val reach = arrowLen / 2f + textHalfW + p.fontSize * 0.5f
        val cosR = cos(p.rotation); val sinR = sin(p.rotation)
        val hx = reach * cosR; val hy = reach * sinR
        val pts = listOf(Point2D(p.x - hx, p.y - hy), Point2D(p.x + hx, p.y + hy))
        if (shapeHitByEraser(pts, center, rSq, isClosed = false)) toRemove.add(p)
    }

    private fun eraseBlockRef(p: DrawingPrimitive.BlockRefPrimitive, center: Point2D, rSq: Float,
                              toRemove: MutableList<DrawingPrimitive>) {
        val r = sqrt(rSq)
        val blockDef = _blockDefs.find { it.id == p.blockDefId }
        val bounds = blockDef?.bounds
        if (bounds != null) {
            val bw = (bounds.maxX - bounds.minX) * p.scale
            val bh = (bounds.maxY - bounds.minY) * p.scale
            val hx = bw / 2f; val hy = bh / 2f
            // Transform eraser center into block's local coordinate system (account for rotation)
            val cosR = cos(-p.rotation); val sinR = sin(-p.rotation)
            val dx0 = center.x - p.x; val dy0 = center.y - p.y
            val localX = dx0 * cosR - dy0 * sinR
            val localY = dx0 * sinR + dy0 * cosR
            // Point-to-AABB surface distance in local space
            val dx = abs(localX) - hx
            val dy = abs(localY) - hy
            val dist = if (dx <= 0f && dy <= 0f) 0f
            else if (dx > 0f && dy > 0f) sqrt(dx * dx + dy * dy)
            else if (dx > 0f) dx else dy
            if (dist <= r) toRemove.add(p)
        } else if (blockDef != null) {
            // Fallback: compute bounds from block primitives
            val realBounds = computeBlockBounds(blockDef.primitives)
            if (realBounds != null) {
                val bw = (realBounds.maxX - realBounds.minX) * p.scale
                val bh = (realBounds.maxY - realBounds.minY) * p.scale
                val hx = bw / 2f; val hy = bh / 2f
                val cosR = cos(-p.rotation); val sinR = sin(-p.rotation)
                val dx0 = center.x - p.x; val dy0 = center.y - p.y
                val localX = dx0 * cosR - dy0 * sinR
                val localY = dx0 * sinR + dy0 * cosR
                val dx = abs(localX) - hx
                val dy = abs(localY) - hy
                val dist = if (dx <= 0f && dy <= 0f) 0f
                else if (dx > 0f && dy > 0f) sqrt(dx * dx + dy * dy)
                else if (dx > 0f) dx else dy
                if (dist <= r) toRemove.add(p)
            } else {
                if (distSq(Point2D(p.x, p.y), center) <= rSq) toRemove.add(p)
            }
        } else {
            if (distSq(Point2D(p.x, p.y), center) <= rSq) toRemove.add(p)
        }
    }

    /** 包围盒快速排除：圆心到基元包围盒的最短距离如果大于半径则跳过 */
    private fun eraserHitBounds(p: DrawingPrimitive, center: Point2D, rSq: Float): Boolean {
        val r = sqrt(rSq)
        val b = p.computeBounds(boundsMeasurePaint) ?: return true
        // Add padding for eraser detection (strokeWidth / 2f for most types)
        val pad = when (p) {
            is DrawingPrimitive.LinePrimitive -> p.strokeWidth / 2f + 10f
            is DrawingPrimitive.FreehandPath -> p.strokeWidth / 2f
            else -> p.strokeWidth / 2f
        }
        val bounds = Bounds(b[0] - pad, b[1] - pad, b[2] + pad, b[3] + pad)
        val closestX = center.x.coerceIn(bounds.minX - r, bounds.maxX + r)
        val closestY = center.y.coerceIn(bounds.minY - r, bounds.maxY + r)
        return distSq(Point2D(closestX, closestY), center) <= rSq
    }

    /** 矩形轮廓采样 — 先旋转4角再在每条边上等距插点，保证旋转精度 */
    private fun rectToPoints(r: DrawingPrimitive.RectanglePrimitive): List<Point2D> {
        val c = r.corners
        val xs = c.map { it.x }; val ys = c.map { it.y }
        val w = xs.max() - xs.min(); val h = ys.max() - ys.min()
        if (w < 0.01f && h < 0.01f) return listOf(c.first())
        if (!w.isFinite() || !h.isFinite() || w > 1e8f || h > 1e8f) return emptyList()
        val segX = maxOf(4, minOf(200, (w / 20f + 0.5f).toInt()))
        val segY = maxOf(4, minOf(200, (h / 20f + 0.5f).toInt()))
        val pts = mutableListOf<Point2D>()
        // 上边 c[0]→c[1]
        for (i in 0 until segX) {
            val t = i.toFloat() / segX
            pts.add(Point2D(c[0].x + t * (c[1].x - c[0].x), c[0].y + t * (c[1].y - c[0].y)))
        }
        // 右边 c[1]→c[2]
        for (i in 0 until segY) {
            val t = i.toFloat() / segY
            pts.add(Point2D(c[1].x + t * (c[2].x - c[1].x), c[1].y + t * (c[2].y - c[1].y)))
        }
        // 下边 c[2]→c[3]
        for (i in 0 until segX) {
            val t = i.toFloat() / segX
            pts.add(Point2D(c[2].x + t * (c[3].x - c[2].x), c[2].y + t * (c[3].y - c[2].y)))
        }
        // 左边 c[3]→c[0]
        for (i in 0 until segY) {
            val t = i.toFloat() / segY
            pts.add(Point2D(c[3].x + t * (c[0].x - c[3].x), c[3].y + t * (c[0].y - c[3].y)))
        }
        // 应用矩形自身旋转（存储角点为轴对齐 AABB，旋转在 rotation 字段）：
        // 不旋转的话，精细擦除旋转矩形后剩余线段的角度会丢失（变回水平/竖直）
        if (abs(r.rotation) > 0.001f) {
            val cx = (xs.min() + xs.max()) / 2f; val cy = (ys.min() + ys.max()) / 2f
            val cosR = cos(r.rotation); val sinR = sin(r.rotation)
            return pts.map { pt ->
                val dx = pt.x - cx; val dy = pt.y - cy
                Point2D(cx + dx * cosR - dy * sinR, cy + dx * sinR + dy * cosR)
            }
        }
        return pts
    }

    /** 圆形轮廓采样（32 段，不重复首尾） */
    private fun circleToPoints(c: DrawingPrimitive.CirclePrimitive): List<Point2D> {
        val rx = c.radiusX; val ry = c.radiusY
        val cosR = kotlin.math.cos(c.rotation); val sinR = kotlin.math.sin(c.rotation)
        return (0 until 32).map { i ->
            val angle = 2f * Math.PI.toFloat() * i / 32f
            val lx = rx * cos(angle); val ly = ry * sin(angle)
            Point2D(c.centerX + lx * cosR - ly * sinR, c.centerY + lx * sinR + ly * cosR)
        }
    }

    /** 直线的两个端点 */
    private fun lineToPoints(l: DrawingPrimitive.LinePrimitive): List<Point2D> =
        listOf(Point2D(l.startX, l.startY), Point2D(l.endX, l.endY))

    // ═══════════════════════════════════════════════════════
    //  会话持久化：工具设置 + 最后文件
    // ═══════════════════════════════════════════════════════

    init { restoreSettings() }

    fun saveSettings() {
        sessionPrefs.edit().apply {
            putString(KEY_TOOL, _currentTool.value.name)
            putInt(KEY_COLOR, _currentColor.value.toArgb())
            putFloat(KEY_STROKE, _currentStrokeWidth.value)
            putString(KEY_LINE_TYPE, _currentLineStyle.value.type.name)
            putFloat(KEY_LINE_DASH, _currentLineStyle.value.dashLength)
            putFloat(KEY_LINE_GAP, _currentLineStyle.value.gapLength)
            putFloat(KEY_GLOBAL_SCALE, _globalLineScale.value)
            putFloat(KEY_ERASER_R, _eraserRadius.value)
            putFloat(KEY_CANVAS_SCALE, _canvasScale.value)
            putFloat(KEY_CANVAS_OX, _canvasOffsetX.value)
            putFloat(KEY_CANVAS_OY, _canvasOffsetY.value)
            putFloat(KEY_TEXT_FS, _lastTextFontSize)
            putFloat(KEY_NUM_FS, _lastNumberFontSize)
            putInt(KEY_NUM_START, _numberLabel.value.startFrom)
            putString(KEY_PENDING_TEXT, _pendingTextContent.value)
            putBoolean(KEY_CONSTRAINT, _constraintEnabled.value)
            putBoolean(KEY_SNAP, _snapEnabled.value)
            putBoolean(KEY_TEXT_HORIZONTAL, _textHorizontalOnly.value)
            putBoolean(KEY_NUM_HORIZONTAL, _numberLabel.value.horizontalOnly)
            putBoolean(KEY_NUM_CIRCLED, _numberLabel.value.circled)
            putFloat(KEY_RANGE_ARROW_SPAN, _rangeLabel.value.arrowSpan)
            putFloat(KEY_RANGE_FS, _rangeLabel.value.fontSize)
            putBoolean(KEY_RANGE_HORIZONTAL, _rangeLabel.value.horizontalOnly)
            putBoolean(KEY_RANGE_REVERSED, _rangeLabel.value.reversed)
            putBoolean(KEY_RANGE_NUMBERS_FACE_LEFT, _rangeLabel.value.numbersFaceLeft)
            putBoolean(KEY_QUICK_ERASE, _quickEraseEnabled.value)
            putBoolean(KEY_FINE_ERASE, _fineEraseEnabled.value)
            putBoolean(KEY_RECT_SQUARE, _rectangleSquareMode.value)
            putBoolean(KEY_CIRCLE_MODE, _circleCircleMode.value)
            putBoolean(KEY_CIRCLE_ARC_MODE, _circleArcMode.value)
            putBoolean(KEY_POLYLINE_MODE, _polylineMode.value)
            putBoolean(KEY_LINE_SNAP, _lineSnapMode.value)
            putBoolean(KEY_LANDSCAPE, _isLandscape.value)
            putBoolean(KEY_ORTHO, _orthoMode.value)
            putInt(KEY_NARR_START, _numArrayLabel.value.startValue)
            putInt(KEY_NARR_END, _numArrayLabel.value.endValue)
            putFloat(KEY_NARR_FS, _numArrayLabel.value.fontSize)
            putFloat(KEY_NARR_GAP, _numArrayLabel.value.gap)
            putFloat(KEY_NARR_ROTATION, _numArrayLabel.value.rotationDeg)
            putBoolean(KEY_NARR_CIRCLED, _numArrayLabel.value.circled)
            putFloat(KEY_OFFSET_DIST, _offsetDistance.value)
            apply()
        }
    }

    private fun restoreSettings() {
        val p = sessionPrefs ?: return
        _currentTool.value = try { ToolType.valueOf(p.getString(KEY_TOOL, ToolType.FREEHAND.name) ?: ToolType.FREEHAND.name) } catch (_: Exception) { ToolType.FREEHAND }
        _currentColor.value = Color(p.getInt(KEY_COLOR, Color.Black.toArgb()))
        _currentStrokeWidth.value = p.getFloat(KEY_STROKE, 5f)
        _currentLineStyle.value = LineStyle(
            type = try { LineType.valueOf(p.getString(KEY_LINE_TYPE, LineType.SOLID.name) ?: LineType.SOLID.name) } catch (_: Exception) { LineType.SOLID },
            dashLength = p.getFloat(KEY_LINE_DASH, 12f),
            gapLength = p.getFloat(KEY_LINE_GAP, 6f)
        )
        _globalLineScale.value = p.getFloat(KEY_GLOBAL_SCALE, 1f)
        _eraserRadius.value = p.getFloat(KEY_ERASER_R, 200f)
        _canvasScale.value = p.getFloat(KEY_CANVAS_SCALE, 1f)
        _canvasOffsetX.value = p.getFloat(KEY_CANVAS_OX, 0f)
        _canvasOffsetY.value = p.getFloat(KEY_CANVAS_OY, 0f)
        _lastTextFontSize = p.getFloat(KEY_TEXT_FS, 40f).coerceIn(1f, FONT_WORLD_MAX_ABS)
        _lastNumberFontSize = p.getFloat(KEY_NUM_FS, 30f).coerceIn(1f, FONT_WORLD_MAX_ABS)
        val startVal = p.getInt(KEY_NUM_START, 1)
        _numberLabel.value = _numberLabel.value.copy(startFrom = startVal, currentValue = startVal)
        _pendingTextContent.value = p.getString(KEY_PENDING_TEXT, "") ?: ""
        _constraintEnabled.value = p.getBoolean(KEY_CONSTRAINT, false)
        _snapEnabled.value = p.getBoolean(KEY_SNAP, false)
        _textHorizontalOnly.value = p.getBoolean(KEY_TEXT_HORIZONTAL, false)
        _numberLabel.value = _numberLabel.value.copy(horizontalOnly = p.getBoolean(KEY_NUM_HORIZONTAL, true))
        _numberLabel.value = _numberLabel.value.copy(circled = p.getBoolean(KEY_NUM_CIRCLED, false))
        _rangeLabel.value = _rangeLabel.value.copy(arrowSpan = p.getFloat(KEY_RANGE_ARROW_SPAN, 1f),
            fontSize = p.getFloat(KEY_RANGE_FS, 30f).coerceIn(1f, FONT_WORLD_MAX_ABS),
            horizontalOnly = p.getBoolean(KEY_RANGE_HORIZONTAL, true),
            reversed = p.getBoolean(KEY_RANGE_REVERSED, false),
            numbersFaceLeft = p.getBoolean(KEY_RANGE_NUMBERS_FACE_LEFT, false))
        _quickEraseEnabled.value = p.getBoolean(KEY_QUICK_ERASE, true)
        _fineEraseEnabled.value = p.getBoolean(KEY_FINE_ERASE, true)
        _rectangleSquareMode.value = p.getBoolean(KEY_RECT_SQUARE, false)
        _circleCircleMode.value = p.getBoolean(KEY_CIRCLE_MODE, false)
        _circleArcMode.value = p.getBoolean(KEY_CIRCLE_ARC_MODE, false)
        // 多段线开关持久化；工具不是 LINE 时保留开关但惰性（与圆弧模式一致），草稿不持久化
        _polylineMode.value = p.getBoolean(KEY_POLYLINE_MODE, false)
        clearPolylineDraft()
        clearPolylineEditState()
        // 圆弧模式与正圆互斥；重进画布处于圆弧模式但草稿为空，圆形工具下置 ARMED
        if (_circleArcMode.value) {
            _circleCircleMode.value = false
            clearCircleArcDraft()
            circleArcStage = if (_currentTool.value == ToolType.CIRCLE) CircleArcStage.ARMED else CircleArcStage.IDLE
        } else {
            circleArcStage = CircleArcStage.IDLE
        }
        _lineSnapMode.value = p.getBoolean(KEY_LINE_SNAP, false)
        _isLandscape.value = p.getBoolean(KEY_LANDSCAPE, false)
        _orthoMode.value = p.getBoolean(KEY_ORTHO, false)
        _numArrayLabel.value = NumArrayLabel(
            startValue = p.getInt(KEY_NARR_START, 1),
            endValue = p.getInt(KEY_NARR_END, 5),
            fontSize = p.getFloat(KEY_NARR_FS, 30f).coerceIn(1f, FONT_WORLD_MAX_ABS),
            gap = p.getFloat(KEY_NARR_GAP, 100f),
            rotationDeg = p.getFloat(KEY_NARR_ROTATION, if (p.getBoolean(KEY_NARR_VERTICAL, false)) 90f else 0f),
            circled = p.getBoolean(KEY_NARR_CIRCLED, false))
        val savedOffsetDist = p.getFloat(KEY_OFFSET_DIST, 100f)
        _offsetDistance.value = if (savedOffsetDist.isFinite() && savedOffsetDist > 0f) savedOffsetDist else 100f
    }
}
