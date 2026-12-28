package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * 块引用炸开（单层）：把 [DrawingPrimitive.BlockRefPrimitive] 替换为 [BlockDef.primitives] 的内容图元。
 *
 * 坐标映射沿用 [blockMapPoint]（与 BlockRender.drawBlockContents 同一锚定公式）：
 * `anchor + R(rotation) · S(scale) · F(flip) · (p - 形心)`，形心取 [blockContentCentroid]，
 * 无形心（例如块内只有嵌套块）时与渲染一致按 (0, 0) 处理。
 *
 * 线宽/虚线换算与渲染口径对齐：块内图元在画布上的实际线宽 =
 * `strokeWidth × 全局线宽系数 × 引用 lineScaleFactor × 内容 lineScaleFactor × blockLineWidthScale`
 * （块缩放不改线宽），虚线世界长度还乘 `|块缩放|`。炸成普通图元后 lineScaleFactor 同时进入
 * strokeScale 与 dashScale，所以：
 *  - 普通图元（线/手绘/矩形/圆/文字/数字/填充）：`lineScaleFactor' = 原值 × 引用 lineScaleFactor × |scale|`，
 *    `strokeWidth' = 原值 × blockLineWidthScale / |scale|`；视觉线宽不变、虚线图案保持与块内等长。
 *  - 嵌套块引用：炸开后仍是块引用、继续走块渲染（自身 scale 已并入外层缩放/旋转/翻转），
 *    故 `lineScaleFactor' = 原值 × 引用 lineScaleFactor`（不乘 |scale|）、
 *    `strokeWidth' = 原值 × blockLineWidthScale`（不除 |scale|），避免复合缩放被重复施加到线宽/虚线。
 *  - 区间数字：箭线宽度由固定基准 2f × strokeScale 决定、不读 strokeWidth，故
 *    `lineScaleFactor' = 原值 × 引用 lineScaleFactor × blockLineWidthScale`（不乘 |scale|），
 *    `strokeWidth'` 仍按通用公式；字号与 arrowSpan 按 |scale| 放大。
 *
 * 单层展开：块内嵌套的 BlockRefPrimitive 仍保留为块引用（锚点/旋转/缩放/翻转/线宽参数按复合变换重写），
 * 不递归展开；与 CAD EXPLODE 常规一致，也无循环引用递归风险。
 *
 * 块定义缺失或内容为空的块引用返回 null（调用方保持原引用不动；渲染侧对两种情况画占位符，
 * 替换为空会让占位符凭空消失）。炸出的图元 layerId 统一改为块引用所在图层（块内图元的
 * layerId 不参与块渲染，沿用会改变可见性与图层叠放顺序）；颜色/透明度/线型等其余字段保持原值。
 */
data class BlockExplodeResult(
    val primitives: List<DrawingPrimitive>,
    /** 炸开结果中应保持选中的下标：展开出的新图元 + 因定义缺失/空块原样保留的块引用。 */
    val selectedIndices: Set<Int>,
    val changed: Boolean,
    val explodedCount: Int,
    val skippedCount: Int
)

/** 选区是否满足炸开前提：非空且全部是 [DrawingPrimitive.BlockRefPrimitive]（混入任何非块图元都返回 false）。 */
fun canExplodeBlockRefs(
    primitives: List<DrawingPrimitive>,
    selectedIndices: Set<Int>
): Boolean {
    if (selectedIndices.isEmpty()) return false
    return selectedIndices.all { primitives.getOrNull(it) is DrawingPrimitive.BlockRefPrimitive }
}

/**
 * 单个块引用炸开为一层内容图元（按定义内容顺序）。
 * 块定义缺失或内容为空返回 null。
 */
fun explodeBlockRef(
    ref: DrawingPrimitive.BlockRefPrimitive,
    def: BlockDef?
): List<DrawingPrimitive>? {
    if (def == null || def.primitives.isEmpty()) return null
    val centroid = blockContentCentroid(def.primitives) ?: Point2D(0f, 0f)
    val rawScale = abs(ref.scale)
    val geomScale = if (rawScale.isFinite()) rawScale else 1f
    // 与 BlockRender.blockContentStrokeScale 同阈值：|scale| > 1e-4 才按块缩放除回去
    val strokeDivisor = if (geomScale > MIN_BLOCK_SCALE) geomScale else 1f
    val lwScale = blockLineWidthScale(def.primitives, ref.strokeWidth)
    return def.primitives.map { prim ->
        mapExplodedPrimitive(prim, ref, centroid, geomScale, strokeDivisor, lwScale)
    }
}

/**
 * 按选区原地炸开：未选中图元与展开产物在列表中的相对位置不变（块引用的原位置被其内容图元顺序占据）。
 * 选区不满足 [canExplodeBlockRefs] 时返回 null（调用方不做任何修改）。
 */
fun explodeSelectedBlockRefs(
    primitives: List<DrawingPrimitive>,
    blockDefs: List<BlockDef>,
    selectedIndices: Set<Int>
): BlockExplodeResult? {
    if (!canExplodeBlockRefs(primitives, selectedIndices)) return null
    // 与渲染侧 blockDefs.find { it.id == ... } 同口径：重复 id 时取第一个定义
    val defMap = LinkedHashMap<String, BlockDef>()
    for (def in blockDefs) if (!defMap.containsKey(def.id)) defMap[def.id] = def
    val out = ArrayList<DrawingPrimitive>(primitives.size)
    val newSelected = LinkedHashSet<Int>()
    var exploded = 0
    var skipped = 0
    for ((index, primitive) in primitives.withIndex()) {
        if (index !in selectedIndices) {
            out.add(primitive)
            continue
        }
        val ref = primitive as DrawingPrimitive.BlockRefPrimitive
        val mapped = explodeBlockRef(ref, defMap[ref.blockDefId])
        if (mapped == null) {
            newSelected.add(out.size)
            out.add(ref)
            skipped++
        } else {
            exploded++
            for (item in mapped) {
                newSelected.add(out.size)
                out.add(item)
            }
        }
    }
    return BlockExplodeResult(
        primitives = out,
        selectedIndices = newSelected,
        changed = exploded > 0,
        explodedCount = exploded,
        skippedCount = skipped
    )
}

private const val MIN_BLOCK_SCALE = 1e-4f
private val PI_F = PI.toFloat()

/**
 * 世界朝向换算：把块内局部旋转角映射为炸开后的普通图元旋转角。
 *
 * 块变换线性部分 `L = R(ρ)·S(s)·F`：
 *  - `F=diag(1,1)` 或 `diag(-1,-1)`（行列式 +1）：只改旋转角符号（双镜像时多转 π）；
 *  - 单轴镜像（行列式 -1）：方向角 = `ρ + σ·θ`（含 flipX 的 π 修正），保留基准线方向；
 *  - `scale < 0` 等价于再转 π。
 * 普通图元没有镜像字段：单轴镜像块内的文字/数字/区间字形无法真正镜像，这里保留其基准线朝向。
 */
private fun mapRotation(ref: DrawingPrimitive.BlockRefPrimitive, localRotation: Float): Float {
    val fx = if (ref.flipX) -1f else 1f
    val sigma = if (ref.flipX != ref.flipY) -1f else 1f
    val scaleSign = if (ref.scale < 0f) PI_F else 0f
    val flipSign = if (fx < 0f) PI_F else 0f
    return ref.rotation + sigma * localRotation + scaleSign + flipSign
}

/**
 * 矩形/椭圆的朝向：两者都是中心对称图形，θ 与 θ+π 是同一个形状。
 * 旋转角是否为 0 会影响 CirclePrimitive 在 drawCirclePrimitive 里的分支
 * （rotation≈0 走 Compose 虚线+线宽下限，否则走 nativeCanvas 实线），而翻转/负缩放
 * 会带来额外的 π（同一形状但可能误切分支），所以只在与原图元的分支判定不一致时，
 * 在 ±π 等价代表里挑一个与原分支一致的角；一般角度保持原值不额外归一。
 */
private fun mapShapeRotation(ref: DrawingPrimitive.BlockRefPrimitive, localRotation: Float): Float {
    val sigma = if (ref.flipX != ref.flipY) -1f else 1f
    val twoPi = 2f * PI_F
    var a = (ref.rotation + sigma * localRotation) % twoPi
    if (a > PI_F) a -= twoPi
    if (a <= -PI_F) a += twoPi
    val wasZero = abs(localRotation) < 0.001f
    fun isZeroBranch(x: Float) = abs(x) < 0.001f
    if (wasZero != isZeroBranch(a)) {
        val alt = if (a >= 0f) a - PI_F else a + PI_F
        if (wasZero == isZeroBranch(alt)) return alt
        val alt2 = if (a >= 0f) a + PI_F else a - PI_F
        if (wasZero == isZeroBranch(alt2)) return alt2
    }
    return a
}

/**
 * 区间数字两端数字朝向：普通图元只能在 0（朝下）与 +90°（朝左）中选，
 * 取与块变换后原朝向最接近的一档；块未旋转/未镜像时原样保留。
 */
private fun mapRangeNumbersFaceLeft(
    ref: DrawingPrimitive.BlockRefPrimitive,
    original: Boolean
): Boolean {
    val origAngle = RangeLabelLayout.numberAngleFor(original)
    val desired = mapRotation(ref, origAngle)
    val d0 = angleDistance(desired, 0f)
    val d90 = angleDistance(desired, RangeLabelLayout.PI_HALF)
    return when {
        d90 < d0 - 1e-4f -> true
        d0 < d90 - 1e-4f -> false
        else -> original
    }
}

private fun angleDistance(a: Float, b: Float): Float {
    val twoPi = PI_F * 2f
    var d = (a - b) % twoPi
    if (d < 0f) d += twoPi
    return if (d > PI_F) twoPi - d else d
}

private fun mapExplodedPrimitive(
    p: DrawingPrimitive,
    ref: DrawingPrimitive.BlockRefPrimitive,
    centroid: Point2D,
    geomScale: Float,
    strokeDivisor: Float,
    lwScale: Float
): DrawingPrimitive {
    val mappedStrokeWidth = p.strokeWidth * lwScale / strokeDivisor
    val mappedLineScale = p.lineScaleFactor * ref.lineScaleFactor * geomScale
    val layerId = ref.layerId
    fun map(x: Float, y: Float): Point2D = blockMapPoint(x, y, ref, centroid)

    return when (p) {
        is DrawingPrimitive.LinePrimitive -> {
            val s = map(p.startX, p.startY)
            val e = map(p.endX, p.endY)
            p.copy(
                startX = s.x, startY = s.y, endX = e.x, endY = e.y,
                strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
            )
        }
        is DrawingPrimitive.FreehandPath -> p.copy(
            points = p.points.map { map(it.x, it.y) },
            strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
        )
        is DrawingPrimitive.PolylinePrimitive -> p.copy(
            // 顶点严格走 blockMapPoint；bulge 仅在反射（单轴镜像，det<0）时取反：
            // 旋转/等比缩放/负缩放（等价旋转 π）保持弧向，flipX 与 flipY 同时翻转（det>0）也保持弧向。
            vertices = p.vertices.map { map(it.x, it.y) },
            bulges = if (ref.flipX != ref.flipY) p.bulges.map { if (it == 0f) 0f else -it } else p.bulges,
            strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
        )
        is DrawingPrimitive.FillRegionPrimitive -> p.copy(
            contours = p.contours.map { ring -> ring.map { map(it.x, it.y) } },
            strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
        )
        is DrawingPrimitive.RectanglePrimitive -> {
            val xs = p.corners.map { it.x }
            val ys = p.corners.map { it.y }
            val cx0 = (xs.min() + xs.max()) / 2f
            val cy0 = (ys.min() + ys.max()) / 2f
            val hw = (xs.max() - xs.min()) / 2f * geomScale
            val hh = (ys.max() - ys.min()) / 2f * geomScale
            val c = map(cx0, cy0)
            p.copy(
                corners = listOf(
                    Point2D(c.x - hw, c.y - hh), Point2D(c.x + hw, c.y - hh),
                    Point2D(c.x + hw, c.y + hh), Point2D(c.x - hw, c.y + hh)
                ),
                rotation = mapShapeRotation(ref, p.rotation),
                strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
            )
        }
        is DrawingPrimitive.CirclePrimitive -> {
            val c = map(p.centerX, p.centerY)
            val rx = p.radiusX * geomScale
            val ry = p.radiusY * geomScale
            val rot = mapShapeRotation(ref, p.rotation)
            val cosR = cos(rot)
            val sinR = sin(rot)
            // 零半径不能依赖 endX/endY 回退（旋转后会算出非零半径），显式把它落在圆心轴线上
            val endX = if (rx == 0f) c.x else c.x + rx * cosR - ry * sinR
            val endY = if (ry == 0f) c.y else c.y + rx * sinR + ry * cosR
            p.copy(
                centerX = c.x, centerY = c.y,
                endX = endX, endY = endY,
                rotation = rot, rx = rx, ry = ry,
                strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
            )
        }
        is DrawingPrimitive.ArcPrimitive -> {
            // 圆心严格走唯一映射 blockMapPoint；线性部分 M = R(ρ)·diag(scale·fx, scale·fy)
            // 与 blockMapPoint 同公式（负缩放等价旋转 π，单轴镜像 det<0 由 transformAffine 反射弧向）。
            val cD = map(p.centerX, p.centerY)
            val fx = if (ref.flipX) -1f else 1f
            val fy = if (ref.flipY) -1f else 1f
            val signedScale = geomScale * (if (ref.scale < 0f) -1f else 1f)
            val cr = cos(ref.rotation)
            val sr = sin(ref.rotation)
            val a = cr * signedScale * fx
            val b = -sr * signedScale * fy
            val c = sr * signedScale * fx
            val d = cr * signedScale * fy
            // 平移由映射后的圆心反推：center' = M·center + t
            val tx = (cD.x.toDouble() - (a.toDouble() * p.centerX + b.toDouble() * p.centerY)).toFloat()
            val ty = (cD.y.toDouble() - (c.toDouble() * p.centerX + d.toDouble() * p.centerY)).toFloat()
            val out = ArcMath.transformAffine(p.toArcSpec(), a, b, c, d, tx, ty)
            if (out != null) {
                p.copy(
                    centerX = out.centerX, centerY = out.centerY,
                    rx = out.rx, ry = out.ry,
                    rotation = out.rotation,
                    startAngle = out.startAngle, sweepAngle = out.sweepAngle,
                    strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
                )
            } else {
                // 退化弧（零/近零半径、扫角过小、非有限）或零缩放：transformAffine 拒绝时仍按同一
                // 相似变换（旋转/镜像/等比缩放）公式映射角度与半轴，保证炸开是全域函数不抛异常。
                val delta = if (a == 0f && c == 0f) 0f else atan2(c, a)
                val circular = ArcMath.isCircular(p.rx, p.ry)
                val nRx = abs(p.rx) * geomScale
                val nRy = abs(p.ry) * geomScale
                val mirrored = ref.flipX != ref.flipY
                val mapped = if (!mirrored) {
                    if (circular) ArcSpec(cD.x, cD.y, nRx, nRy, 0f, p.startAngle + delta, p.sweepAngle)
                    else ArcSpec(cD.x, cD.y, nRx, nRy, p.rotation + delta, p.startAngle, p.sweepAngle)
                } else {
                    if (circular) ArcSpec(cD.x, cD.y, nRx, nRy, 0f, -p.startAngle + delta, -p.sweepAngle)
                    else ArcSpec(cD.x, cD.y, nRx, nRy, delta - p.rotation, -p.startAngle, -p.sweepAngle)
                }
                val canon = ArcMath.canonicalize(mapped)
                p.copy(
                    centerX = canon.centerX, centerY = canon.centerY,
                    rx = canon.rx, ry = canon.ry, rotation = canon.rotation,
                    startAngle = canon.startAngle, sweepAngle = canon.sweepAngle,
                    strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
                )
            }
        }
        is DrawingPrimitive.TextPrimitive -> {
            val t = map(p.x, p.y)
            p.copy(
                x = t.x, y = t.y,
                rotation = mapRotation(ref, p.rotation),
                fontSize = p.fontSize * geomScale,
                strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
            )
        }
        is DrawingPrimitive.NumberLabelPrimitive -> {
            val t = map(p.x, p.y)
            p.copy(
                x = t.x, y = t.y,
                rotation = mapRotation(ref, p.rotation),
                fontSize = p.fontSize * geomScale,
                strokeWidth = mappedStrokeWidth, lineScaleFactor = mappedLineScale, layerId = layerId
            )
        }
        is DrawingPrimitive.RangeLabelPrimitive -> {
            val t = map(p.x, p.y)
            p.copy(
                x = t.x, y = t.y,
                rotation = mapRotation(ref, p.rotation),
                fontSize = p.fontSize * geomScale,
                arrowSpan = p.arrowSpan * geomScale,
                numbersFaceLeft = mapRangeNumbersFaceLeft(ref, p.numbersFaceLeft),
                strokeWidth = mappedStrokeWidth,
                // 箭线宽度固定按 2f × strokeScale（不读 strokeWidth），故不乘 |scale|，只保留块内相对比例
                lineScaleFactor = p.lineScaleFactor * ref.lineScaleFactor * lwScale * (geomScale / strokeDivisor),
                layerId = layerId
            )
        }
        is DrawingPrimitive.BlockRefPrimitive -> {
            val anchor = map(p.x, p.y)
            // 复合线性部分：L_outer · L_inner；外层的翻转让内层旋转角取反，翻转位按异或合并，
            // 负缩放等价于再转 π。嵌套块仍是块引用，不递归展开。
            val sigma = if (ref.flipX != ref.flipY) -1f else 1f
            val totalScale = ref.scale * p.scale
            val totalAbs = abs(totalScale).let { if (it.isFinite()) it else 0f }
            val rot = ref.rotation + sigma * p.rotation + (if (totalScale < 0f) PI_F else 0f)
            p.copy(
                x = anchor.x, y = anchor.y,
                scale = totalAbs,
                rotation = rot,
                flipX = ref.flipX != p.flipX,
                flipY = ref.flipY != p.flipY,
                // 嵌套块仍走块渲染，其 scale 已吸收外层缩放；线宽/虚线只继承引用线宽系数与比例，
                // 不能乘/除外层 |scale|，否则缩放被重复施加一次。
                strokeWidth = p.strokeWidth * lwScale,
                lineScaleFactor = p.lineScaleFactor * ref.lineScaleFactor,
                layerId = layerId
            )
        }
    }
}
