package com.scheda.app.model

/**
 * 数字图元的通用操作：纯数字识别、文本⇄数字互转、整体 ±1、数值筛选条件。
 *
 * 纯 JVM 逻辑（不碰 Android / Compose），便于单测。
 * 「数字类」指 [DrawingPrimitive.NumberLabelPrimitive]（单个数字，含数字阵列拆出的每个数字）
 * 与 [DrawingPrimitive.RangeLabelPrimitive]（区间首→尾）。
 */
object NumberOps {

    /**
     * 纯数字文本（文字 → 数字方向用）：允许首尾空白，只认无符号整数。
     *
     * 正负号不算（+5、-0、-3 一律按文字保留）——设计约定：只有「空格 + 数字」才转，
     * 转成数值会丢掉符号，存量图纸与 DXF 里的正负公差标注不能在打开时被静默改写。
     * 前导零不算数字（007、01、00 均按文字保留）——现场这类是编号，转成数值会丢掉前导零；
     * 单独的 "0" 本身仍是数字（设计约定）。
     * 小数点、千分位、全角数字一律不当数字。
     */
    private val PURE_INT = Regex("^(0|[1-9][0-9]{0,8})$")

    /** 带符号整数（编辑已有数字时用）：数字图元本身可以是负数（±1 能减到 0 以下）。 */
    private val SIGNED_INT = Regex("^[+-]?(0|[1-9][0-9]{0,8})$")

    /**
     * 文本是纯数字时返回其值，否则 null。用于「文字 → 数字」方向（新建文字、归一化）。
     * 上限 9 位（|v| < 1e9）——现场标注不会更大，超长串当文本处理，避免转成数字后溢出。
     */
    fun parsePureInt(raw: String?): Int? = parseWith(PURE_INT, raw)

    /**
     * 文本是带符号整数时返回其值，否则 null。用于「编辑已有数字」方向——
     * 数字图元允许为负，若沿用无符号规则，确认一个负数会被误转成文字、丢掉 ±1。
     */
    fun parseSignedInt(raw: String?): Int? = parseWith(SIGNED_INT, raw)

    private fun parseWith(re: Regex, raw: String?): Int? {
        val t = raw?.trim() ?: return null
        if (t.isEmpty() || !re.matches(t)) return null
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
        is DrawingPrimitive.ArcPrimitive -> null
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
            is DrawingPrimitive.ArcPrimitive -> null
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

    /**
     * 归一化：文字图元内容是纯整数时转成数字图元，其余原样返回。
     *
     * 挂载点＝所有「图元进入主画布」的入口（打开图纸、撤销/重做恢复、DXF 导入落位）。
     * 新建文字与改内容已在写入时转换；存量图元只有走这些入口才有机会转，
     * 不转的话数字类判定（isNumberLike）认不出它，选中后 ±1 按钮不出现。
     * 幂等：已转过的数字图元不是 TextPrimitive，toNumberLabel 返回 null，原样返回。
     */
    fun normalize(p: DrawingPrimitive): DrawingPrimitive = toNumberLabel(p) ?: p

    /** 列表版归一化：顺序与长度不变（撤销快照按下标引用图元，绝不能增删）。 */
    fun normalizeAll(list: List<DrawingPrimitive>): List<DrawingPrimitive> = list.map { normalize(it) }

    /**
     * 数值筛选条件：类型筛选结果全是数字时的二次筛选（大于 / 小于，各侧可含等号）。
     *
     * 默认严格大于 / 严格小于（`>` / `<`）；gtInclusive=true 时改为 `>=`，ltInclusive=true 时改为 `<=`。
     * 某侧为 null 表示该侧不限；两侧都为 null 时任何 Int 都匹配。
     * 比较前提升为 Long，Int.MIN_VALUE / Int.MAX_VALUE 边界附近也不会有加减溢出。
     */
    data class NumericFilter(
        val gt: Int? = null,
        val gtInclusive: Boolean = false,
        val lt: Int? = null,
        val ltInclusive: Boolean = false
    ) {
        fun matches(value: Int): Boolean {
            val v = value.toLong()
            val g = gt?.toLong()
            if (g != null && (if (gtInclusive) v < g else v <= g)) return false
            val l = lt?.toLong()
            if (l != null && (if (ltInclusive) v > l else v >= l)) return false
            return true
        }
    }

    /** 筛选阈值只认半角数字串（全角数字、正负号、小数点、字母一律不算）。 */
    private val FILTER_UNSIGNED_INT = Regex("^[0-9]+$")

    /**
     * 解析数值筛选阈值：只收非负整数，解析失败一律按「未填」返回 null。
     *
     * 允许首尾空白；前导零可容忍（"007" -> 7，去掉零再转避免超长零串被误判溢出）；
     * 空串 / 全空白、正负号、小数点、字母、全角数字、超出 Int 范围（如 2147483648）都返回 null。
     * 这里兜底输入法带进来的非半角字符（"１２" 的 Char.isDigit() 为 true，但不当数字）。
     */
    fun parseFilterThreshold(raw: String?): Int? {
        val t = raw?.trim() ?: return null
        if (t.isEmpty() || !FILTER_UNSIGNED_INT.matches(t)) return null
        return t.trimStart('0').ifEmpty { "0" }.toIntOrNull()
    }

    /**
     * 选中的索引是否「全是单个数字」：索引非空、全部在范围内、且都是
     * [DrawingPrimitive.NumberLabelPrimitive]。空集合、越界索引、混入区间数字 / 文字 / 直线
     * 等其它图元时返回 false——调用方据此决定是否在类型筛选之后继续弹数值筛选框。
     */
    fun isAllNumberLabels(primitives: List<DrawingPrimitive>, indices: Collection<Int>): Boolean {
        if (indices.isEmpty()) return false
        return indices.all { i ->
            i in primitives.indices && primitives[i] is DrawingPrimitive.NumberLabelPrimitive
        }
    }

    /**
     * 从 [indices] 中筛出数值满足 [filter] 的数字图元索引。
     *
     * 越界索引与非 [DrawingPrimitive.NumberLabelPrimitive] 的索引直接忽略；
     * 结果去重（Set），不改变图元列表本身。
     */
    fun filterNumberIndices(
        primitives: List<DrawingPrimitive>,
        indices: Collection<Int>,
        filter: NumericFilter
    ): Set<Int> {
        val result = LinkedHashSet<Int>()
        for (i in indices) {
            val p = primitives.getOrNull(i) as? DrawingPrimitive.NumberLabelPrimitive ?: continue
            if (filter.matches(p.value)) result.add(i)
        }
        return result
    }

    private fun addClamped(v: Int, delta: Int): Int =
        (v.toLong() + delta.toLong()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}
