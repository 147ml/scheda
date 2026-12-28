package com.scheda.app.export

import androidx.compose.ui.graphics.Color
import com.scheda.app.model.ARC_FULL_TURN_EPS
import com.scheda.app.model.ARC_MIN_SWEEP
import com.scheda.app.model.ArcMath
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.FONT_WORLD_MAX_ABS
import com.scheda.app.model.Bounds
import com.scheda.app.model.LineStyle
import com.scheda.app.model.LineType
import com.scheda.app.model.PendingEdit
import com.scheda.app.model.Point2D
import com.scheda.app.model.PolylineMath
import com.scheda.app.model.TrimGeometry
import java.io.File
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/**
 * DXF 读取器：把常见实体解析为 app 基元。
 *
 * 约定与 DxfWriter 完全反向：
 * - appY = -dxfY（app 的 Y 向下，DXF 的 Y 向上）
 * - appRotation = -dxfAngle（弧度）
 * - 图层信息不落到 app 图层（layerId = 1），但图层的线型/线宽参与外观判定
 * - INSERT 块引用按 BLOCK 定义炸开成图形（最多两层，防循环）
 *
 * 线宽/线型口径（对齐 CAD）：
 * - 线宽：实体组码 370 → BYLAYER 时取图层 370 → 仍无则按 CAD 默认 0.25mm；单位 1/100mm。
 *   1 DXF 单位 = 1 画布单位，所以 0.25mm 线宽在画布里就是 0.25。
 * - 线型：实体组码 6 → BYLAYER 时取图层 6；非 Continuous 一律映射为虚线，
 *   dash/gap 取 LTYPE 表 49 段长 × $LTSCALE（图纸单位）。
 *
 * HATCH 填充：
 * - 支持实心填充（2=SOLID 或 70=1）转成 FillRegionPrimitive；多环按奇偶规则写入 contours。
 * - 边界支持 polyline（92 bit1=2；含 72/73/93、可选 42 bulge 圆弧离散）
 *   与 edge（92 无 bit1：line / arc / ellipse 边，多条边按端点自动串联）。
 * - 颜色：420 true color 优先；否则 62 ACI（256=BYLAYER / 0=BYBLOCK / 缺失时查 LAYER 表 62）；
 *   仍无则默认 ACI 7 色 0xFF222222。图层仍统一 layerId = 1。
 * - 法向仅支持 ±Z：210/220/230=(0,0,1) 取原值，(0,0,-1) 按 OCS 翻转 X；倾斜法向跳过。
 * - 不支持：非 SOLID 图案填充、含 SPLINE 边的 HATCH、非 ±Z 法向、退化环（<3 点或零面积）。
 *
 * 其余不支持的实体（DIMENSION / 3D 等）直接跳过。
 */
object DxfReader {

    private const val TWO_PI = 6.283185307179586

    /** DXF 逆时针扫角归一 [0, 2π)：a2-a1 按 2π 取模，≤0 视为正向绕回（0→2π 整圈）。 */
    private fun dxfCcwSweep(a1: Double, a2: Double): Double {
        var s = (a2 - a1) % TWO_PI
        if (s <= 0.0) s += TWO_PI
        return s
    }

    fun read(file: File): List<DrawingPrimitive> {
        val bytes = file.readBytes()
        var text = String(bytes, Charsets.UTF_8)
        // 中文 DXF 多为 GBK 编码：UTF-8 解码出现替换符时回退 GBK
        if (text.contains('�')) text = String(bytes, charset("GBK"))
        return parse(text)
    }

    private data class BlockRec(val name: String, val baseX: Float, val baseY: Float, val entities: List<List<Pair<Int, String>>>)
    private data class LayerRec(val linetype: String?, val lineweight: Int?, val color: Int? = null)
    private data class LtypeRec(val pattern: List<Float>)
    private data class EntityStyle(val color: Color, val strokeWidth: Float, val lineStyle: LineStyle)

    fun parse(text: String): List<DrawingPrimitive> {
        // 1) 按 group code 0 切分为记录流
        val lines = text.split(Regex("\r\n|\r|\n"))
        val records = mutableListOf<MutableList<Pair<Int, String>>>()
        var cur: MutableList<Pair<Int, String>>? = null
        var i = 0
        while (i + 1 < lines.size) {
            val code = lines[i].trim().toIntOrNull() ?: -1
            val value = lines[i + 1]
            i += 2
            if (code == 0) {
                cur = mutableListOf()
                cur.add(0 to value.trim())
                records.add(cur)
            } else {
                cur?.add(code to value)
            }
        }

        // 2) 收集 BLOCK 定义（块内实体只属于块定义，不能当顶层实体再导入一遍）
        val blocks = mutableMapOf<String, BlockRec>()
        val blockOwned = BooleanArray(records.size)
        run {
            var idx = 0
            while (idx < records.size) {
                val rec = records[idx]
                if (rec.firstOrNull()?.second == "BLOCK") {
                    val name = gv(rec, 2) ?: ""
                    val bx = (gd(rec, 10) ?: 0.0).toFloat()
                    val by = -(gd(rec, 20) ?: 0.0).toFloat()
                    blockOwned[idx] = true
                    val ents = mutableListOf<List<Pair<Int, String>>>()
                    idx++
                    while (idx < records.size && records[idx].firstOrNull()?.second != "ENDBLK") {
                        blockOwned[idx] = true
                        ents.add(records[idx])
                        idx++
                    }
                    if (idx < records.size) blockOwned[idx] = true // ENDBLK
                    if (name.isNotEmpty()) blocks[name] = BlockRec(name, bx, by, ents)
                }
                idx++
            }
        }

        // 3) 收集图层线型/线宽与线型定义（CAD 外观口径）
        val layers = mutableMapOf<String, LayerRec>()
        val ltypes = mutableMapOf<String, LtypeRec>()
        for (rec in records) {
            when (rec.firstOrNull()?.second) {
                "LAYER" -> {
                    val name = gv(rec, 2)?.trim()?.uppercase() ?: ""
                    if (name.isNotEmpty()) {
                        layers[name] = LayerRec(gv(rec, 6)?.trim(), gi(rec, 370), gi(rec, 62))
                    }
                }
                "LTYPE" -> {
                    val name = gv(rec, 2)?.trim()?.uppercase() ?: ""
                    if (name.isNotEmpty()) {
                        // 49 = 段长：正=dash，负=gap，0=点
                        ltypes[name] = LtypeRec(
                            rec.filter { it.first == 49 }.mapNotNull { it.second.trim().toFloatOrNull() }
                        )
                    }
                }
            }
        }
        val ltscale = (headerValue(records, "\$LTSCALE") ?: 1.0).toFloat().takeIf { it > 0f } ?: 1f

        // 4) 解析顶层实体（跳过 BLOCK…ENDBLK 段内的记录，它们已收进块定义）
        val out = mutableListOf<DrawingPrimitive>()
        var idx = 0
        while (idx < records.size) {
            if (blockOwned[idx]) { idx++; continue }
            val rec = records[idx]
            val type = rec.firstOrNull()?.second
            if (type == "POLYLINE") {
                // 顺序消费 VERTEX 直到 SEQEND；3D 多段线 / 3D 网格 / 多面网格（70 含 8/16/64）跳过
                val flags = gi(rec, 70) ?: 0
                val closed = (flags and 1) != 0
                val skipUnsupported3d = (flags and (8 or 16 or 64)) != 0
                val pts = mutableListOf<Point2D>()
                val dxfBulges = mutableListOf<Float>()
                idx++
                while (idx < records.size && records[idx].firstOrNull()?.second != "SEQEND") {
                    val v = records[idx]
                    if (v.firstOrNull()?.second == "VERTEX") {
                        val x = (gd(v, 10) ?: 0.0).toFloat()
                        val y = -(gd(v, 20) ?: 0.0).toFloat()
                        pts.add(Point2D(x, y))
                        // 42 bulge 在 VERTEX 上可选：dxf 口径，转 app 时取反（见 polylinePrimitive）
                        dxfBulges.add((gd(v, 42) ?: 0.0).toFloat())
                    }
                    idx++
                }
                if (!skipUnsupported3d && pts.size >= 2) {
                    val p = polylinePrimitive(
                        pts, dxfBulges, closed, styleOf(rec, layers, ltypes, ltscale)
                    )
                    if (p != null) out.add(p)
                }
            } else {
                out.addAll(entityToPrimitives(rec, blocks, layers, ltypes, ltscale, 0))
            }
            idx++
        }
        return out
    }

    // ── group code 读取辅助 ──
    private fun gv(rec: List<Pair<Int, String>>, code: Int): String? =
        rec.firstOrNull { it.first == code }?.second?.trim()
    private fun gd(rec: List<Pair<Int, String>>, code: Int): Double? =
        gv(rec, code)?.toDoubleOrNull()
    private fun gi(rec: List<Pair<Int, String>>, code: Int): Int? =
        gv(rec, code)?.let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() }

    /** HEADER 段变量值（变量名 9 → 紧随的 40；header 变量没有 0 分隔，都落在同一条记录里） */
    private fun headerValue(records: List<List<Pair<Int, String>>>, name: String): Double? {
        for (rec in records) {
            for (i in rec.indices) {
                if (rec[i].first == 9 && rec[i].second.trim() == name) {
                    for (j in i + 1 until rec.size) {
                        if (rec[j].first == 9) break
                        if (rec[j].first == 40) return rec[j].second.trim().toDoubleOrNull()
                    }
                }
            }
        }
        return null
    }

    private val ACI_COLORS = mapOf(
        1 to Color(0xFFE53935), 2 to Color(0xFFFDD835), 3 to Color(0xFF43A047),
        4 to Color(0xFF00ACC1), 5 to Color(0xFF1E88E5), 6 to Color(0xFF8E24AA),
        7 to Color(0xFF222222), 8 to Color(0xFF757575), 9 to Color(0xFFBDBDBD)
    )

    private fun entityColor(rec: List<Pair<Int, String>>): Color {
        gi(rec, 420)?.let { return Color(0xFF000000.toInt() or (it and 0xFFFFFF)) }
        gi(rec, 62)?.let { ACI_COLORS[it]?.let { c -> return c } }
        return Color(0xFF222222)
    }

    /**
     * 按 CAD 口径解析实体外观：
     * 颜色 → 420/62；线型 → 6（BYLAYER 落图层）；线宽 → 370（BYLAYER 落图层），
     * 都查不到时按 CAD 默认线宽 0.25mm。
     */
    private fun styleOf(
        rec: List<Pair<Int, String>>,
        layers: Map<String, LayerRec>,
        ltypes: Map<String, LtypeRec>,
        ltscale: Float
    ): EntityStyle {
        val layerName = gv(rec, 8)?.trim()?.uppercase() ?: "0"
        val layer = layers[layerName] ?: layers["0"]

        // ── 线型 ──
        var ltName = gv(rec, 6)?.trim()?.uppercase().orEmpty()
        if (ltName.isEmpty() || ltName == "BYLAYER" || ltName == "BYBLOCK") {
            ltName = layer?.linetype?.trim()?.uppercase().orEmpty()
        }
        val lineStyle = if (ltName.isEmpty() || ltName == "CONTINUOUS") {
            LineStyle(LineType.SOLID)
        } else {
            // Scheda 只有实线/虚线：CAD 的 DASHED/HIDDEN/CENTER/DASHDOT/PHANTOM 等统一按虚线画，
            // dash/gap 用 LTYPE 定义里第一段正/负长度 × LTSCALE，保证疏密与 CAD 一致
            val pat = ltypes[ltName]?.pattern.orEmpty()
            val dash = pat.firstOrNull { it > 0f } ?: 12f
            val gap = pat.firstOrNull { it < 0f }?.let { -it } ?: 8f
            LineStyle(
                type = LineType.DASHED,
                dashLength = (dash * ltscale).coerceIn(0.5f, 5000f),
                gapLength = (gap * ltscale).coerceIn(0.5f, 5000f)
            )
        }

        // ── 线宽（1/100 mm；-1=BYLAYER, -2=BYBLOCK, -3=DEFAULT，其它负值同 DEFAULT） ──
        var lw = gi(rec, 370)
        if (lw == -1 || lw == -2) lw = layer?.lineweight
        if (lw == null || lw < 0) lw = 25 // CAD 默认线宽 0.25mm
        val width = (lw / 100f).coerceIn(0.1f, 5f)

        return EntityStyle(entityColor(rec), width, lineStyle)
    }

    /**
     * 多段线（LWPOLYLINE / POLYLINE+VERTEX）→ [DrawingPrimitive.PolylinePrimitive]。
     *
     * 口径：
     * - **DXF 42 bulge 与 app 符号相反**：`dxf_bulge = -app_bulge`，导入时取反；
     * - DXF y 翻转为 appY = -dxfY（顶点已由调用方翻转）；
     * - 闭合 `70 & 1`；闭合/未闭合但 >=3 点且首尾重合（距离 <= eps）：去末点及其出段 bulge，
     *   并置 isClosed = true（未闭合首尾重复在 DXF 中常用来表达闭环）；
     * - 末尾交给 [PolylineMath.normalize] 统一规范化；<2 点或非法顶点返回 null（调用方跳过）。
     */
    private fun polylinePrimitive(
        vertices: List<Point2D>,
        dxfBulges: List<Float>,
        closed: Boolean,
        style: EntityStyle
    ): DrawingPrimitive.PolylinePrimitive? {
        if (vertices.size < 2) return null
        var coordMag = 1f
        for (v in vertices) {
            if (v.x.isFinite()) coordMag = maxOf(coordMag, abs(v.x))
            if (v.y.isFinite()) coordMag = maxOf(coordMag, abs(v.y))
        }
        val eps = TrimGeometry.epsLen(coordMag)

        val appBulges = List(vertices.size) { i ->
            val dxfBulge = if (i < dxfBulges.size) dxfBulges[i] else 0f
            if (dxfBulge.isFinite()) -dxfBulge else 0f
        }
        var verts = vertices
        var bulges = appBulges
        var isClosed = closed
        if (verts.size >= 3 && dist2D(verts.first(), verts.last()) <= eps) {
            // 去掉重复末点及其出段 bulge；前一点出段 bulge 成为新的闭合段
            verts = verts.dropLast(1)
            bulges = bulges.dropLast(1)
            isClosed = true
        }
        val normalized = PolylineMath.normalize(verts, bulges, isClosed) ?: return null
        if (normalized.vertices.size < 2) return null
        return DrawingPrimitive.PolylinePrimitive(
            vertices = normalized.vertices,
            bulges = normalized.bulges,
            isClosed = normalized.isClosed,
            color = style.color,
            strokeWidth = style.strokeWidth,
            layerId = 1,
            lineStyle = style.lineStyle,
            lineScaleFactor = 1f
        )
    }

    private fun dist2D(a: Point2D, b: Point2D): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    /** 多段线顺序扫描：10 开启新顶点、20 写当前顶点 y（app 翻转）、42 写当前顶点 dxf bulge */
    private fun parseLwPolyline(
        rec: List<Pair<Int, String>>,
        style: EntityStyle
    ): DrawingPrimitive.PolylinePrimitive? {
        val closed = ((gi(rec, 70) ?: 0) and 1) != 0
        val xs = mutableListOf<Float>()
        val ys = mutableListOf<Float>()
        val dxfBulges = mutableListOf<Float>()
        var current = -1
        for ((code, raw) in rec) {
            when (code) {
                10 -> {
                    val x = raw.trim().toFloatOrNull()
                    xs.add(x ?: 0f)
                    ys.add(0f)
                    dxfBulges.add(0f)
                    current = xs.size - 1
                }
                20 -> if (current >= 0) {
                    val y = raw.trim().toFloatOrNull()
                    ys[current] = if (y != null) -y else 0f
                }
                42 -> if (current >= 0) {
                    val b = raw.trim().toFloatOrNull()
                    dxfBulges[current] = b ?: 0f
                }
                // 忽略 38 高程、40/41/43 宽度、90 顶点数（宽容）；其余组码也与多段线几何无关
                else -> {}
            }
        }
        if (xs.size < 2) return null
        val vertices = xs.indices.map { index -> Point2D(xs[index], ys[index]) }
        return polylinePrimitive(vertices, dxfBulges, closed, style)
    }

    /** 换回原线宽：INSERT 的块缩放只该改几何，不该改线宽（applyTransform 会乘 avgScale） */
    private fun keepOriginalStrokeWidth(p: DrawingPrimitive, original: Float): DrawingPrimitive = when (p) {
        is DrawingPrimitive.FreehandPath -> p.copy(strokeWidth = original)
        is DrawingPrimitive.LinePrimitive -> p.copy(strokeWidth = original)
        is DrawingPrimitive.RectanglePrimitive -> p.copy(strokeWidth = original)
        is DrawingPrimitive.CirclePrimitive -> p.copy(strokeWidth = original)
        is DrawingPrimitive.ArcPrimitive -> p.copy(strokeWidth = original)
        is DrawingPrimitive.PolylinePrimitive -> p.copy(strokeWidth = original)
        else -> p
    }

    /**
     * INSERT 内图元变换：等比缩放/旋转/平移，以及正圆弧或轴对齐椭圆弧的非等比缩放，
     * 都走 [DrawingPrimitive.ArcPrimitive.applyTransform]（ArcMath.applyPendingTransform）得到精确 Arc；
     * 非等比缩放 + 已旋转椭圆弧会被剪切成一般椭圆、无法用 Arc 字段表达，按约定回退为变换后的离散
     * FreehandPath（视觉与 CAD 一致）。多段线统一走 [DrawingPrimitive.PolylinePrimitive.applyTransform]
     * （内部 [PolylineMath.mapAffine]：相似/反射保持 bulge，含弧非等比缩放拍平为直段）。
     */
    private fun applyInsertTransform(p: DrawingPrimitive, edit: PendingEdit): DrawingPrimitive {
        if (p is DrawingPrimitive.ArcPrimitive) {
            val sx = edit.scaleX; val sy = edit.scaleY
            val nonUniform = abs(abs(sx) - abs(sy)) > 1e-6f * maxOf(1f, maxOf(abs(sx), abs(sy)))
            if (!ArcMath.isCircular(p.rx, p.ry) && abs(p.rotation) > 1e-5f && nonUniform) {
                // 最多 0.5° 一段并取偶数段，保证中点/起止点等分采样密度足够
                val rawSteps = maxOf(8, ceil(abs(p.sweepAngle) / (Math.PI / 360.0)).toInt())
                val steps = if (rawSteps % 2 == 0) rawSteps else rawSteps + 1
                val pts = ArcMath.samplePolyline(p.toArcSpec(), steps)
                val freehand = DrawingPrimitive.FreehandPath(
                    points = pts, isClosed = false,
                    color = p.color, strokeWidth = p.strokeWidth,
                    layerId = p.layerId, lineStyle = p.lineStyle,
                    lineScaleFactor = p.lineScaleFactor
                )
                return freehand.applyTransform(edit)
            }
        }
        return p.applyTransform(edit)
    }

    // ── HATCH 实心填充解析（几何先按 OCS 平面解析，输出前统一转 app 坐标） ──

    private data class HatchPoint(val x: Double, val y: Double)

    /**
     * HATCH 专用颜色规则：420 true color 优先；否则 62 ACI；
     * 62=256（BYLAYER）/ 62=0（BYBLOCK）/ 缺失时回退图层 62；仍无则默认 ACI 7 色。
     * 独立于 [entityColor]，不改其它实体的既有颜色行为。
     */
    private fun hatchColor(rec: List<Pair<Int, String>>, layers: Map<String, LayerRec>): Color {
        gi(rec, 420)?.let { return Color(0xFF000000.toInt() or (it and 0xFFFFFF)) }
        val aci = gi(rec, 62)
        if (aci != null && aci in 1..255) {
            return ACI_COLORS[aci] ?: Color(0xFF222222)
        }
        val layerName = gv(rec, 8)?.trim()?.uppercase() ?: "0"
        val layerAci = (layers[layerName] ?: layers["0"])?.color
        if (layerAci != null && layerAci in 1..255) {
            return ACI_COLORS[layerAci] ?: Color(0xFF222222)
        }
        return Color(0xFF222222)
    }

    private fun hatchDist2(a: HatchPoint, b: HatchPoint): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return dx * dx + dy * dy
    }

    private fun hatchRingArea(ring: List<HatchPoint>): Double {
        var sum = 0.0
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            sum += a.x * b.y - b.x * a.y
        }
        return abs(sum) / 2.0
    }

    /** 圆弧边离散（角度为度，ccw 为 DXF 73 逆时针标志） */
    private fun hatchArcPoints(
        cx: Double, cy: Double, r: Double,
        startDeg: Double, endDeg: Double, ccw: Boolean
    ): List<HatchPoint> {
        if (r <= 0.0) return emptyList()
        val a1 = Math.toRadians(startDeg)
        val a2 = Math.toRadians(endDeg)
        var sweep = a2 - a1
        if (ccw) {
            while (sweep <= 0.0) sweep += 2.0 * Math.PI
        } else {
            while (sweep >= 0.0) sweep -= 2.0 * Math.PI
        }
        val steps = maxOf(8, ceil(abs(sweep) / (Math.PI / 16.0)).toInt())
        return (0..steps).map { k ->
            val a = a1 + sweep * k / steps
            HatchPoint(cx + r * cos(a), cy + r * sin(a))
        }
    }

    /** 椭圆弧边离散：长短轴按 DXF 约定，长轴 (mx,my)，短轴 = 长轴逆时针转 90° × ratio */
    private fun hatchEllipsePoints(
        cx: Double, cy: Double,
        mx: Double, my: Double, ratio: Double,
        startDeg: Double, endDeg: Double, ccw: Boolean
    ): List<HatchPoint> {
        if (mx == 0.0 && my == 0.0) return emptyList()
        val minorX = -my * ratio
        val minorY = mx * ratio
        val a1 = Math.toRadians(startDeg)
        val a2 = Math.toRadians(endDeg)
        var sweep = a2 - a1
        if (ccw) {
            while (sweep <= 0.0) sweep += 2.0 * Math.PI
        } else {
            while (sweep >= 0.0) sweep -= 2.0 * Math.PI
        }
        val steps = maxOf(8, ceil(abs(sweep) / (Math.PI / 16.0)).toInt())
        return (0..steps).map { k ->
            val t = a1 + sweep * k / steps
            HatchPoint(
                cx + mx * cos(t) + minorX * sin(t),
                cy + my * cos(t) + minorY * sin(t)
            )
        }
    }

    /** polyline 边界顶点间的 bulge 圆弧离散（bulge = tan(包角/4)，正=逆时针） */
    private fun hatchBulgeArcPoints(a: HatchPoint, b: HatchPoint, bulge: Double): List<HatchPoint> {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val chord = hypot(dx, dy)
        if (chord < 1e-9 || abs(bulge) < 1e-9) return listOf(a, b)
        val theta = 4.0 * atan(bulge)
        if (abs(theta) < 1e-9) return listOf(a, b)
        val half = theta / 2.0
        val sinHalf = sin(half)
        if (abs(sinHalf) < 1e-9) return listOf(a, b)
        val radius = chord / (2.0 * abs(sinHalf))
        val tanHalf = tan(half)
        val offset = if (abs(tanHalf) < 1e-12) 0.0 else chord / (2.0 * tanHalf)
        val cx = (a.x + b.x) / 2.0 + (-dy / chord) * offset
        val cy = (a.y + b.y) / 2.0 + (dx / chord) * offset
        val startAngle = atan2(a.y - cy, a.x - cx)
        val steps = maxOf(2, ceil(abs(theta) / (Math.PI / 16.0)).toInt())
        val pts = ArrayList<HatchPoint>(steps + 1)
        for (k in 0..steps) {
            val ang = startAngle + theta * k / steps
            pts.add(HatchPoint(cx + radius * cos(ang), cy + radius * sin(ang)))
        }
        pts[0] = a
        pts[steps] = b
        return pts
    }

    /**
     * 把一条环的多段边按端点自动串联（边的顺序与方向不保证）：
     * 优先接当前链尾，其次接链头；两端都接不上就另起一条链。
     */
    private fun joinHatchEdges(edges: List<List<HatchPoint>>): List<List<HatchPoint>> {
        if (edges.isEmpty()) return emptyList()
        var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        var count = 0
        for (e in edges) for (p in e) {
            minX = minOf(minX, p.x); maxX = maxOf(maxX, p.x)
            minY = minOf(minY, p.y); maxY = maxOf(maxY, p.y)
            count++
        }
        if (count == 0) return emptyList()
        val extent = hypot(maxX - minX, maxY - minY)
        val tol = maxOf(1e-3, extent * 1e-5)
        val tol2 = tol * tol
        fun joined(a: HatchPoint, b: HatchPoint): Boolean = hatchDist2(a, b) <= tol2

        val pool = edges.map { it.toMutableList() }.toMutableList()
        val out = mutableListOf<List<HatchPoint>>()
        while (pool.isNotEmpty()) {
            val chain = ArrayList<HatchPoint>()
            chain.addAll(pool.removeAt(0))
            var grew = true
            while (grew && pool.isNotEmpty()) {
                grew = false
                var foundIdx = -1
                var attachToTail = true
                var reversed = false
                for (idx in pool.indices) {
                    val e = pool[idx]
                    if (joined(chain.last(), e.first())) {
                        foundIdx = idx; attachToTail = true; reversed = false; break
                    }
                    if (joined(chain.last(), e.last())) {
                        foundIdx = idx; attachToTail = true; reversed = true; break
                    }
                }
                if (foundIdx < 0) {
                    for (idx in pool.indices) {
                        val e = pool[idx]
                        if (joined(chain.first(), e.last())) {
                            foundIdx = idx; attachToTail = false; reversed = false; break
                        }
                        if (joined(chain.first(), e.first())) {
                            foundIdx = idx; attachToTail = false; reversed = true; break
                        }
                    }
                }
                if (foundIdx < 0) break
                val e = pool.removeAt(foundIdx)
                if (attachToTail) {
                    val seq = if (reversed) e.asReversed() else e
                    for (k in 1 until seq.size) chain.add(seq[k])
                } else {
                    // 接到链头：先把该边摆成「末点贴住 chain.first()」的方向，再去掉重复的末点
                    val seq = if (reversed) e.asReversed() else e
                    val prefix = ArrayList<HatchPoint>(seq.size)
                    for (k in 0 until seq.size - 1) prefix.add(seq[k])
                    chain.addAll(0, prefix)
                }
                grew = true
            }
            if (chain.size > 1 && joined(chain.first(), chain.last())) {
                chain.removeAt(chain.size - 1)
            }
            if (chain.isNotEmpty()) out.add(chain)
        }
        return out
    }

    /** polyline 边界顶点 + bulge → 环点列（闭合环末尾不重复首点） */
    private fun buildPolylineHatchRing(
        vertices: List<HatchPoint>,
        bulges: List<Double>,
        closed: Boolean
    ): List<HatchPoint> {
        val n = vertices.size
        if (n < 2) return emptyList()
        val segments = if (closed) n else n - 1
        val ring = ArrayList<HatchPoint>()
        for (i in 0 until segments) {
            val a = vertices[i]
            val b = vertices[(i + 1) % n]
            val bulge = bulges.getOrElse(i) { 0.0 }
            if (abs(bulge) < 1e-9 || hatchDist2(a, b) < 1e-18) {
                ring.add(a)
            } else {
                // 弧段包含首尾端点；末点由下一段起点（或闭合首点）承担，避免重复
                val arc = hatchBulgeArcPoints(a, b, bulge)
                for (k in 0 until arc.size - 1) ring.add(arc[k])
            }
        }
        if (!closed) ring.add(vertices[n - 1])
        return ring
    }

    private fun parseHatch(
        rec: List<Pair<Int, String>>,
        layers: Map<String, LayerRec>
    ): List<DrawingPrimitive> {
        // AcDbHatch 之前是 AcDbEntity（图层 8 / 颜色 62、420 等），定位后从填充数据开始顺序解析
        val hatchStart = rec.indexOfFirst {
            it.first == 100 && it.second.trim().equals("AcDbHatch", ignoreCase = true)
        }.let { if (it >= 0) it + 1 else 1 }

        var patternName = ""
        var solidFlag = 0
        // 10/20 是 OCS 原点（规范通常写 0），30 为高程；法向 ±Z 时高程只影响 Z，2D 画布不使用
        var originX = 0.0
        var originY = 0.0
        var normalX = 0.0
        var normalY = 0.0
        var normalZ = 1.0
        var loopCount = -1
        var i = hatchStart
        while (i < rec.size) {
            val c = rec[i].first
            val v = rec[i].second.trim()
            when (c) {
                10 -> originX = v.toDoubleOrNull() ?: 0.0
                20 -> originY = v.toDoubleOrNull() ?: 0.0
                210 -> normalX = v.toDoubleOrNull() ?: 0.0
                220 -> normalY = v.toDoubleOrNull() ?: 0.0
                230 -> normalZ = v.toDoubleOrNull() ?: 1.0
                2 -> patternName = v.uppercase()
                70 -> solidFlag = v.toIntOrNull() ?: 0
                91 -> {
                    loopCount = v.toIntOrNull() ?: 0
                    i++
                    break
                }
            }
            i++
        }
        if (loopCount <= 0) return emptyList()

        // 仅支持实心填充：pattern=SOLID 或 70=1；图案填充直接跳过
        if (solidFlag != 1 && patternName != "SOLID") return emptyList()

        // 法向仅支持 ±Z（倾斜平面跳过）：
        // N=(0,0,1) 时 OCS=WCS；N=(0,0,-1) 时 Arbitrary Axis 得 Ax=(-1,0,0)、Ay=(0,1,0)，WCS 翻转 X
        if (abs(normalX) > 1e-6 || abs(normalY) > 1e-6 || abs(abs(normalZ) - 1.0) > 1e-6) {
            return emptyList()
        }
        val flipX = normalZ < 0.0
        val ocsToApp: (HatchPoint) -> Point2D = { p ->
            val x = p.x + originX
            val y = p.y + originY
            Point2D((if (flipX) -x else x).toFloat(), (-y).toFloat())
        }

        val rings = mutableListOf<List<HatchPoint>>()
        var loop = 0
        while (loop < loopCount && i < rec.size) {
            loop++
            // 定位环起点的 92 边界类型标志；先遇 75（填充样式）说明环已结束
            while (i < rec.size && rec[i].first != 92 && rec[i].first != 75) i++
            if (i >= rec.size || rec[i].first != 92) break
            val pathType = rec[i].second.trim().toIntOrNull() ?: 0
            i++

            if ((pathType and 2) != 0) {
                // ── polyline 边界：72 bulge 标志 / 73 闭合 / 93 顶点数 ──
                var closed = true
                var vertexCount = 0
                var headerDone = false
                while (i < rec.size && !headerDone) {
                    val c = rec[i].first
                    when (c) {
                        72 -> i++
                        73 -> {
                            closed = (rec[i].second.trim().toDoubleOrNull() ?: 1.0) != 0.0
                            i++
                        }
                        93 -> {
                            vertexCount = rec[i].second.trim().toIntOrNull() ?: 0
                            i++
                            headerDone = true
                        }
                        92, 97, 75 -> headerDone = true
                        else -> i++
                    }
                }
                val verts = mutableListOf<HatchPoint>()
                val bulges = mutableListOf<Double>()
                var pendingX: Double? = null
                while (i < rec.size) {
                    val c = rec[i].first
                    if (c == 97 || c == 92 || c == 75) break
                    val v = rec[i].second.trim().toDoubleOrNull()
                    when (c) {
                        10 -> pendingX = v
                        20 -> {
                            val x = pendingX
                            if (x != null && v != null) {
                                verts.add(HatchPoint(x, v))
                                // 42 是每个顶点的可选组码（bulge=0 的顶点经常省略）：
                                // 每读到一个顶点先补 0，后面若紧跟 42 再覆盖最后一个顶点
                                bulges.add(0.0)
                            }
                            pendingX = null
                        }
                        42 -> if (v != null && bulges.isNotEmpty()) bulges[bulges.lastIndex] = v
                    }
                    i++
                }
                if (vertexCount in 1 until verts.size) {
                    while (verts.size > vertexCount) verts.removeAt(verts.size - 1)
                    while (bulges.size > vertexCount) bulges.removeAt(bulges.size - 1)
                }
                val ring = buildPolylineHatchRing(verts, bulges, closed)
                if (ring.size >= 3 && hatchRingArea(ring) > 1e-7) rings.add(ring)
            } else {
                // ── edge 边界：93 边数，每边以 72 类型开头（1=LINE、2=ARC、3=ELLIPSE、4=SPLINE） ──
                var edgeCount = 0
                var headerDone = false
                while (i < rec.size && !headerDone) {
                    val c = rec[i].first
                    when (c) {
                        93 -> {
                            edgeCount = rec[i].second.trim().toIntOrNull() ?: 0
                            i++
                            headerDone = true
                        }
                        92, 97, 75 -> headerDone = true
                        else -> i++
                    }
                }
                if (edgeCount > 0) {
                    val edges = mutableListOf<List<HatchPoint>>()
                    var unsupportedEdge = false
                    for (e in 0 until edgeCount) {
                        // 下一条边类型码 72；先遇 97/92/75 说明边数不足
                        while (i < rec.size && rec[i].first != 72 &&
                            rec[i].first != 97 && rec[i].first != 92 && rec[i].first != 75) i++
                        if (i >= rec.size || rec[i].first != 72) {
                            unsupportedEdge = true
                            break
                        }
                        val edgeType = rec[i].second.trim().toIntOrNull() ?: 0
                        i++
                        when (edgeType) {
                            1 -> {
                                var x1: Double? = null; var y1: Double? = null
                                var x2: Double? = null; var y2: Double? = null
                                while (i < rec.size) {
                                    val c = rec[i].first
                                    if (c == 72 || c == 97 || c == 92 || c == 75) break
                                    val v = rec[i].second.trim().toDoubleOrNull()
                                    when (c) {
                                        10 -> x1 = v
                                        20 -> y1 = v
                                        11 -> x2 = v
                                        21 -> y2 = v
                                    }
                                    i++
                                }
                                if (x1 != null && y1 != null && x2 != null && y2 != null) {
                                    edges.add(listOf(HatchPoint(x1, y1), HatchPoint(x2, y2)))
                                }
                            }
                            2 -> {
                                var cx = 0.0; var cy = 0.0
                                var radius: Double? = null
                                var a1 = 0.0; var a2 = 0.0
                                var ccw = true
                                while (i < rec.size) {
                                    val c = rec[i].first
                                    if (c == 72 || c == 97 || c == 92 || c == 75) break
                                    val v = rec[i].second.trim().toDoubleOrNull()
                                    when (c) {
                                        10 -> cx = v ?: cx
                                        20 -> cy = v ?: cy
                                        40 -> radius = v
                                        50 -> a1 = v ?: a1
                                        51 -> a2 = v ?: a2
                                        73 -> ccw = (v ?: 1.0) != 0.0
                                    }
                                    i++
                                }
                                val r = radius
                                if (r != null && r > 0.0) {
                                    edges.add(hatchArcPoints(cx, cy, r, a1, a2, ccw))
                                }
                            }
                            3 -> {
                                var cx = 0.0; var cy = 0.0
                                var mx = 0.0; var my = 0.0
                                var ratio = 1.0
                                var a1 = 0.0; var a2 = 0.0
                                var ccw = true
                                while (i < rec.size) {
                                    val c = rec[i].first
                                    if (c == 72 || c == 97 || c == 92 || c == 75) break
                                    val v = rec[i].second.trim().toDoubleOrNull()
                                    when (c) {
                                        10 -> cx = v ?: cx
                                        20 -> cy = v ?: cy
                                        11 -> mx = v ?: mx
                                        21 -> my = v ?: my
                                        40 -> ratio = v ?: ratio
                                        50 -> a1 = v ?: a1
                                        51 -> a2 = v ?: a2
                                        73 -> ccw = (v ?: 1.0) != 0.0
                                    }
                                    i++
                                }
                                if (mx != 0.0 || my != 0.0) {
                                    edges.add(hatchEllipsePoints(cx, cy, mx, my, ratio, a1, a2, ccw))
                                }
                            }
                            else -> unsupportedEdge = true // SPLINE 边等暂不支持
                        }
                        if (unsupportedEdge) break
                    }
                    if (unsupportedEdge) return emptyList()
                    val joined = joinHatchEdges(edges)
                    for (ring in joined) {
                        if (ring.size >= 3 && hatchRingArea(ring) > 1e-7) rings.add(ring)
                    }
                }
            }

            // 按规范消费环后的 97（源边界对象数）与随后的 330 handles
            if (i < rec.size && rec[i].first == 97) {
                val sourceCount = rec[i].second.trim().toIntOrNull() ?: 0
                i++
                var remaining = sourceCount
                while (i < rec.size && remaining > 0) {
                    val c = rec[i].first
                    if (c == 92 || c == 75 || c == 97) break
                    if (c == 330) remaining--
                    i++
                }
            }
        }

        if (rings.isEmpty()) return emptyList()
        val contours = rings.map { ring -> ring.map(ocsToApp) }.filter { it.size >= 3 }
        if (contours.isEmpty()) return emptyList()
        return listOf(
            DrawingPrimitive.FillRegionPrimitive(
                contours = contours,
                color = hatchColor(rec, layers),
                strokeWidth = 0f,
                layerId = 1
            )
        )
    }

    private fun entityToPrimitives(
        rec: List<Pair<Int, String>>,
        blocks: Map<String, BlockRec>,
        layers: Map<String, LayerRec>,
        ltypes: Map<String, LtypeRec>,
        ltscale: Float,
        depth: Int
    ): List<DrawingPrimitive> {
        val style = styleOf(rec, layers, ltypes, ltscale)
        val color = style.color
        return when (rec.firstOrNull()?.second) {
            "LINE" -> {
                val x1 = (gd(rec, 10) ?: 0.0).toFloat(); val y1 = -(gd(rec, 20) ?: 0.0).toFloat()
                val x2 = (gd(rec, 11) ?: 0.0).toFloat(); val y2 = -(gd(rec, 21) ?: 0.0).toFloat()
                listOf(DrawingPrimitive.LinePrimitive(
                    x1, y1, x2, y2, color, style.strokeWidth, lineStyle = style.lineStyle))
            }
            "LWPOLYLINE" -> {
                val p = parseLwPolyline(rec, style)
                if (p != null) listOf<DrawingPrimitive>(p) else emptyList()
            }
            "SPLINE" -> {
                // 样条：用控制点(11/21)折线近似（自家导出文件的回导路径）
                val pts = rec.filter { it.first == 11 || it.first == 21 }
                    .let { pairs ->
                        val xs = pairs.filter { it.first == 11 }.map { it.second.trim().toFloatOrNull() ?: 0f }
                        val ys = pairs.filter { it.first == 21 }.map { -(it.second.trim().toFloatOrNull() ?: 0f) }
                        xs.zip(ys) { x, y -> Point2D(x, y) }
                    }
                if (pts.size < 2) emptyList()
                else {
                    val closed = ((gi(rec, 70) ?: 0) and 1) != 0
                    listOf(DrawingPrimitive.FreehandPath(
                        points = pts, isClosed = closed, color = color,
                        strokeWidth = style.strokeWidth, lineStyle = style.lineStyle))
                }
            }
            "CIRCLE" -> {
                val cx = (gd(rec, 10) ?: 0.0).toFloat(); val cy = -(gd(rec, 20) ?: 0.0).toFloat()
                val r = (gd(rec, 40) ?: 0.0).toFloat()
                if (r <= 0f) emptyList()
                else listOf(DrawingPrimitive.CirclePrimitive(
                    centerX = cx, centerY = cy, endX = cx + r, endY = cy,
                    rx = r, ry = r, color = color, strokeWidth = style.strokeWidth,
                    lineStyle = style.lineStyle))
            }
            "ARC" -> {
                val cx = (gd(rec, 10) ?: 0.0).toFloat()
                val dxfCy = (gd(rec, 20) ?: 0.0).toFloat()
                val cy = -dxfCy
                val r = (gd(rec, 40) ?: 0.0).toFloat()
                if (!cx.isFinite() || !cy.isFinite() || !r.isFinite() || r <= 0f) emptyList()
                else {
                    // 缺失角度按旧 while(sweep<=0) 语义：默认 0/0 → 满圆
                    val a1Deg = (gd(rec, 50) ?: 0.0).let { if (it.isFinite()) it else 0.0 }
                    val a2Deg = (gd(rec, 51) ?: 0.0).let { if (it.isFinite()) it else 0.0 }
                    val ccw = dxfCcwSweep(Math.toRadians(a1Deg), Math.toRadians(a2Deg))
                    if (ccw >= TWO_PI - ARC_FULL_TURN_EPS.toDouble()) {
                        // 满圆 / 0→360 / 起止相同：折算 CirclePrimitive（与 CIRCLE 分支同口径）
                        listOf(DrawingPrimitive.CirclePrimitive(
                            centerX = cx, centerY = cy, endX = cx + r, endY = cy,
                            rx = r, ry = r, color = color, strokeWidth = style.strokeWidth,
                            lineStyle = style.lineStyle))
                    } else if (ccw < ARC_MIN_SWEEP.toDouble()) emptyList()
                    else {
                        // DXF 逆时针扫掠；app 侧 y 翻转、θ = -φ，sweep 取负
                        val spec = ArcMath.fromDxfArc(cx, dxfCy, r, a1Deg.toFloat(), a2Deg.toFloat())
                        if (spec == null) emptyList()
                        else listOf(DrawingPrimitive.ArcPrimitive(
                            centerX = spec.centerX, centerY = spec.centerY,
                            rx = spec.rx, ry = spec.ry, rotation = spec.rotation,
                            startAngle = spec.startAngle, sweepAngle = spec.sweepAngle,
                            color = color, strokeWidth = style.strokeWidth,
                            lineStyle = style.lineStyle))
                    }
                }
            }
            "ELLIPSE" -> {
                val cx = (gd(rec, 10) ?: 0.0).toFloat()
                val dxfCy = (gd(rec, 20) ?: 0.0).toFloat()
                val cy = -dxfCy
                val mx = (gd(rec, 11) ?: 0.0).toFloat(); val my = (gd(rec, 21) ?: 0.0).toFloat()
                val ratio = (gd(rec, 40) ?: 1.0).toFloat()
                val major = hypot(mx.toDouble(), my.toDouble()).toFloat()
                if (!cx.isFinite() || !cy.isFinite() || !mx.isFinite() || !my.isFinite() ||
                    !ratio.isFinite() || ratio <= 0f || !major.isFinite() || major <= 0f
                ) emptyList()
                else {
                    fun fullEllipse(): List<DrawingPrimitive> {
                        val rx = major; val ry = major * ratio
                        if (!ry.isFinite() || ry <= 0f) return emptyList()
                        val rot = -atan2(my, mx)
                        return listOf(DrawingPrimitive.CirclePrimitive(
                            centerX = cx, centerY = cy,
                            endX = cx + rx * cos(rot) - ry * sin(rot),
                            endY = cy + rx * sin(rot) + ry * cos(rot),
                            rotation = rot, rx = rx, ry = ry,
                            color = color, strokeWidth = style.strokeWidth, lineStyle = style.lineStyle))
                    }
                    val spRaw = gd(rec, 41)?.takeIf { it.isFinite() }
                    val epRaw = gd(rec, 42)?.takeIf { it.isFinite() }
                    if (spRaw == null || epRaw == null) {
                        // 无 41/42：保持旧行为，整椭圆 → CirclePrimitive
                        fullEllipse()
                    } else {
                        val delta = dxfCcwSweep(spRaw, epRaw)
                        val nearZeroRaw = abs((epRaw - spRaw) % TWO_PI) < 1e-6
                        if (delta >= TWO_PI - ARC_FULL_TURN_EPS.toDouble() || nearZeroRaw) {
                            // 0..2π 或 41≈42：整圈 → 仍 CirclePrimitive（旧回归）
                            fullEllipse()
                        } else if (delta < ARC_MIN_SWEEP.toDouble()) emptyList()
                        else {
                            // 部分弧：App θ = -t（DXF 参数 t），sweep 取负
                            val spec = ArcMath.fromDxfEllipse(
                                cx, dxfCy, mx, my, ratio, spRaw.toFloat(), epRaw.toFloat()
                            )
                            if (spec == null) emptyList()
                            else listOf(DrawingPrimitive.ArcPrimitive(
                                centerX = spec.centerX, centerY = spec.centerY,
                                rx = spec.rx, ry = spec.ry, rotation = spec.rotation,
                                startAngle = spec.startAngle, sweepAngle = spec.sweepAngle,
                                color = color, strokeWidth = style.strokeWidth,
                                lineStyle = style.lineStyle))
                        }
                    }
                }
            }
            "TEXT", "MTEXT" -> {
                val raw = if (rec.first().second == "MTEXT") {
                    rec.filter { it.first == 1 || it.first == 3 }.joinToString("") { it.second }
                } else gv(rec, 1) ?: ""
                val content = stripMtext(raw)
                if (content.isBlank()) emptyList()
                else {
                    val hasAlign = (gi(rec, 72) ?: 0) != 0 || (gi(rec, 73) ?: 0) != 0
                    val useSecond = hasAlign && gv(rec, 11) != null
                    val px = (gd(rec, if (useSecond) 11 else 10) ?: 0.0).toFloat()
                    val py = -(gd(rec, if (useSecond) 21 else 20) ?: 0.0).toFloat()
                    val height = (gd(rec, 40) ?: 30.0).toFloat()
                    val rot = -Math.toRadians(gd(rec, 50) ?: 0.0).toFloat()
                    listOf(DrawingPrimitive.TextPrimitive(
                        text = content, x = px, y = py,
                        rotation = rot, fontSize = (height / 1.3f).coerceIn(1f, FONT_WORLD_MAX_ABS),
                        color = color, horizontalOnly = true))
                }
            }
            "INSERT" -> {
                if (depth >= 2) return emptyList()
                val name = gv(rec, 2) ?: return emptyList()
                val blk = blocks[name] ?: return emptyList()
                val ix = (gd(rec, 10) ?: 0.0).toFloat(); val iy = -(gd(rec, 20) ?: 0.0).toFloat()
                val sx = (gd(rec, 41) ?: 1.0).toFloat(); val sy = (gd(rec, 42) ?: 1.0).toFloat()
                val rot = -Math.toRadians(gd(rec, 50) ?: 0.0).toFloat()
                val edit = PendingEdit(
                    active = true,
                    rotation = rot, scaleX = sx, scaleY = sy,
                    offsetX = ix - blk.baseX, offsetY = iy - blk.baseY,
                    bounds = Bounds(blk.baseX, blk.baseY, blk.baseX, blk.baseY),
                    pivotX = blk.baseX, pivotY = blk.baseY
                )
                val out = mutableListOf<DrawingPrimitive>()
                for (sub in blk.entities) {
                    if (sub.firstOrNull()?.second == "INSERT" && depth >= 1) continue
                    for (p in entityToPrimitives(sub, blocks, layers, ltypes, ltscale, depth + 1)) {
                        // 块引用缩放只改几何（CAD 口径）：applyTransform 会把线宽乘缩放系数，这里恢复原线宽
                        out.add(keepOriginalStrokeWidth(applyInsertTransform(p, edit), p.strokeWidth))
                    }
                }
                out
            }
            "HATCH" -> parseHatch(rec, layers)
            else -> emptyList()
        }
    }

    /** 去掉 MTEXT 内联格式码（\A1; \f...; \H2.5x; {} 等），\P 换行转空格 */
    private fun stripMtext(s: String): String {
        var t = s.replace("\\P", " ")
        t = t.replace(Regex("\\\\[A-Za-z][^;{}]*;"), "")
        t = t.replace(Regex("[{}]"), "")
        return t.trim()
    }
}
