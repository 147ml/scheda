package com.scheda.app.model

import kotlin.math.abs
import kotlin.math.min

/**
 * 画布文字搜索与定位（纯 JVM 逻辑，便于单测）。
 *
 * 搜索范围：主画布的文字 / 数字 / 区间数字 + 画布上 BlockRef 引用块内的同类图元
 * （DXF 图块里的标注通常就在这里）。命中后返回图元索引与**世界坐标**中心，
 * 由 ViewModel 直接换算视口，不改图纸内容、不进撤销栈。
 */
data class TextHit(
    val text: String,
    /** 文字中心的世界坐标（块内文字已按 blockMapPoint 映射到世界） */
    val x: Float,
    val y: Float,
    /** 世界单位字高（块内文字已乘引用缩放） */
    val fontSize: Float,
    /** 主画布图元索引：画布文字是它自己，块内文字是所在 BlockRef */
    val primitiveIndex: Int,
    val inBlock: Boolean = false,
    /** 与主画布点选口径一致：文字类不出中点手柄 */
    val hideMidpoints: Boolean = true
)

object CanvasTextSearch {

    /** 命中后目标屏幕字高（px）。与渲染的 textSize=fontSize*1.3 同口径。 */
    const val TARGET_FONT_PX = 30f
    /** 长文本最多占视口宽度比例，避免一行字比屏幕还宽。 */
    const val MAX_WIDTH_FRACTION = 0.72f
    private const val TEXT_SIZE_FACTOR = 1.3f

    /** 按输入顺序返回匹配项；空查询返回空列表。大小写法不敏感。 */
    fun find(
        primitives: List<DrawingPrimitive>,
        blockDefs: List<BlockDef>,
        query: String
    ): List<TextHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val result = ArrayList<TextHit>()
        val defs = blockDefs.associateBy { it.id }

        for ((index, p) in primitives.withIndex()) {
            when (p) {
                is DrawingPrimitive.TextPrimitive -> {
                    if (p.text.contains(q, ignoreCase = true)) {
                        result.add(TextHit(p.text, p.x, p.y, p.fontSize, index))
                    }
                }
                // 数字格式同样可搜索：单个数字按数值匹配
                is DrawingPrimitive.NumberLabelPrimitive -> {
                    val s = p.value.toString()
                    if (s.contains(q, ignoreCase = true)) {
                        result.add(TextHit(s, p.x, p.y, p.fontSize, index))
                    }
                }
                // 区间数字：整串（1→5 / 1-5）与两端端点都能命中
                is DrawingPrimitive.RangeLabelPrimitive -> {
                    val matched = NumberOps.rangeSearchTexts(p.startValue, p.endValue)
                        .any { it.contains(q, ignoreCase = true) }
                    if (matched) {
                        result.add(TextHit(
                            "${p.startValue}→${p.endValue}", p.x, p.y, p.fontSize, index
                        ))
                    }
                }
                is DrawingPrimitive.BlockRefPrimitive -> {
                    val def = defs[p.blockDefId] ?: continue
                    val centroid = blockContentCentroid(def.primitives) ?: continue
                    for (t in def.primitives) {
                        // 块内可能出现的可搜索图元：文字 / 数字 / 区间数字
                        val label: String
                        val tx: Float
                        val ty: Float
                        val fontSize: Float
                        when (t) {
                            is DrawingPrimitive.TextPrimitive -> {
                                label = t.text; tx = t.x; ty = t.y; fontSize = t.fontSize
                            }
                            is DrawingPrimitive.NumberLabelPrimitive -> {
                                label = t.value.toString(); tx = t.x; ty = t.y; fontSize = t.fontSize
                            }
                            is DrawingPrimitive.RangeLabelPrimitive -> {
                                label = "${t.startValue}→${t.endValue}"
                                tx = t.x; ty = t.y; fontSize = t.fontSize
                            }
                            is DrawingPrimitive.ArcPrimitive -> continue
                            else -> continue
                        }
                        val matched = label.contains(q, ignoreCase = true) ||
                            (t is DrawingPrimitive.RangeLabelPrimitive &&
                                NumberOps.rangeSearchTexts(t.startValue, t.endValue)
                                    .any { it.contains(q, ignoreCase = true) })
                        if (!matched) continue
                        val world = blockMapPoint(tx, ty, p, centroid)
                        result.add(TextHit(
                            text = label,
                            x = world.x, y = world.y,
                            fontSize = fontSize * abs(p.scale),
                            primitiveIndex = index,
                            inBlock = true
                        ))
                    }
                }
                is DrawingPrimitive.ArcPrimitive -> Unit
                else -> Unit
            }
        }
        return result
    }

    /** 字高优先 30px；长文本再按视口宽度收窄，最后钳到画布允许的总缩放区间。 */
    fun focusScale(hit: TextHit, screenW: Float, screenH: Float): Float {
        if (screenW <= 0f || screenH <= 0f) return 1f
        // 畸形字号（NaN/Inf/0）不能进视口，否则 scale 变 NaN 会让整张画布消失
        val font = hit.fontSize.takeIf { it.isFinite() && it > 0f } ?: return 1f
        val byHeight = TARGET_FONT_PX / (font * TEXT_SIZE_FACTOR)
        val width = estimatedWidth(hit.text, font)
        val byWidth = if (width.isFinite() && width > 0f) screenW * MAX_WIDTH_FRACTION / width else Float.MAX_VALUE
        return min(byHeight, byWidth).coerceIn(CANVAS_SCALE_MIN, CANVAS_SCALE_MAX)
    }

    /** 把命中文字的世界坐标中心放到屏幕正中；畸形坐标按原点处理。 */
    fun focusOffset(hit: TextHit, scale: Float, screenW: Float, screenH: Float): Pair<Float, Float> {
        val x = hit.x.takeIf { it.isFinite() } ?: 0f
        val y = hit.y.takeIf { it.isFinite() } ?: 0f
        return screenW / 2f - x * scale to screenH / 2f - y * scale
    }

    /** 粗估文字世界宽度：中日韩字符按 1em、其余按 0.6em（与渲染的 1.3 倍字高同口径）。 */
    fun estimatedWidth(text: String, fontSize: Float): Float {
        val em = text.sumOf { if (it.code > 0x2E80) 1.0 else 0.6 }
        return em.toFloat() * fontSize * TEXT_SIZE_FACTOR
    }
}
