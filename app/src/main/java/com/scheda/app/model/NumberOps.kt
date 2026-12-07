package com.scheda.app.model

/**
 * 数字图元的通用操作：纯数字识别、文本⇄数字互转、整体 ±1。
 *
 * 纯 JVM 逻辑（不碰 Android / Compose），便于单测。
 * 「数字类」指 [DrawingPrimitive.NumberLabelPrimitive]（单个数字，含数字阵列拆出的每个数字）
 * 与 [DrawingPrimitive.RangeLabelPrimitive]（区间首→尾）。
 */
object NumberOps {

    /** 纯整数文本：可带正负号，允许首尾空白；小数点、千分位、全角数字一律不当数字。 */
    private val PURE_INT = Regex("^[+-]?[0-9]{1,9}$")

    /**
     * 文本是纯整数时返回其值，否则 null。
     * 上限 9 位（|v| < 1e9）——现场标注不会更大，超长串当文本处理，避免转成数字后溢出。
     */
    fun parsePureInt(raw: String?): Int? {
        val t = raw?.trim() ?: return null
        if (t.isEmpty() || !PURE_INT.matches(t)) return null
        return t.toIntOrNull()
    }

    /** 数字类图元：可 ±1、可被搜索 */
    fun isNumberLike(p: DrawingPrimitive): Boolean =
        p is DrawingPrimitive.NumberLabelPrimitive || p is DrawingPrimitive.RangeLabelPrimitive

    /** 图元用于搜索的文本；非文字/数字类返回 null。 */
    fun searchText(p: DrawingPrimitive): String? = when (p) {
        is DrawingPrimitive.TextPrimitive -> p.text
        is DrawingPrimitive.NumberLabelPrimitive -> p.value.toString()
        is DrawingPrimitive.RangeLabelPrimitive -> "${p.startValue}→${p.endValue}"
        else -> null
    }

    /** 区间数字的搜索别名：左端、右端、以及常见连接写法，便于只搜端点也能命中。 */
    fun rangeSearchTexts(start: Int, end: Int): List<String> = listOf(
        "$start→$end", "$start-$end", "$start $end", "$start", "$end"
    )

    /** 单个图元 ±delta；非数字类返回 null（调用方据此跳过）。溢出钳到 Int 边界。 */
    fun stepPrimitive(p: DrawingPrimitive, delta: Int): DrawingPrimitive? {
        if (delta == 0) return null
        return when (p) {
            is DrawingPrimitive.NumberLabelPrimitive -> p.copy(value = addClamped(p.value, delta))
            is DrawingPrimitive.RangeLabelPrimitive -> p.copy(
                startValue = addClamped(p.startValue, delta),
                endValue = addClamped(p.endValue, delta)
            )
            else -> null
        }
    }

    /** 文本 → 数字（内容不是纯整数、或本来不是文字时返回 null）。几何/样式字段原样搬运，不带外圈。 */
    fun toNumberLabel(p: DrawingPrimitive): DrawingPrimitive.NumberLabelPrimitive? {
        if (p !is DrawingPrimitive.TextPrimitive) return null
        val v = parsePureInt(p.text) ?: return null
        return DrawingPrimitive.NumberLabelPrimitive(
            value = v, x = p.x, y = p.y, rotation = p.rotation, fontSize = p.fontSize,
            color = p.color, strokeWidth = p.strokeWidth, layerId = p.layerId,
            horizontalOnly = p.horizontalOnly, circled = false, lineScaleFactor = p.lineScaleFactor
        )
    }

    /** 数字 → 文本（非数字类返回 null）。外圈信息随之丢弃（文本无圈），其余字段原样搬运。 */
    fun toTextPrimitive(p: DrawingPrimitive): DrawingPrimitive.TextPrimitive? {
        if (p !is DrawingPrimitive.NumberLabelPrimitive) return null
        return DrawingPrimitive.TextPrimitive(
            text = p.value.toString(), x = p.x, y = p.y, rotation = p.rotation,
            fontSize = p.fontSize, color = p.color, strokeWidth = p.strokeWidth,
            layerId = p.layerId, horizontalOnly = p.horizontalOnly, lineScaleFactor = p.lineScaleFactor
        )
    }

    private fun addClamped(v: Int, delta: Int): Int =
        (v.toLong() + delta.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}
