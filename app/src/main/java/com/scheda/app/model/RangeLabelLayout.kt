package com.scheda.app.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * 区间数字单段文字（两端数字 / 中间数字）的绘制信息。
 *
 * 坐标与角度约定：
 * - 锚点 [x]/[y] 为世界/模型坐标（App 画布坐标，Y 向下）。
 * - [angle] 为文字绘制角，弧度、屏幕顺时针为正（与 Android Canvas.rotate 语义一致）。
 */
data class RangeTextPlacement(
    val angle: Float,
    val x: Float,
    val y: Float
)

/** 区间数字朝向角度计算的结果：区间线（箭头）朝向 + 各文字段的绘制角度与锚点。 */
data class RangeLabelLayoutInfo(
    /** 区间线（箭头）朝向角（弧度，屏幕顺时针为正），= 布局旋转角 + 横屏偏移。 */
    val arrowAngle: Float,
    /** 起始端数字的绘制角度与锚点。 */
    val startText: RangeTextPlacement,
    /** 结束端数字的绘制角度与锚点。 */
    val endText: RangeTextPlacement,
    /** 中间数字的绘制角度与锚点（当前数据模型无中间数字字段，规则默认"跟随区间线方向"）。 */
    val middleText: RangeTextPlacement
)

/**
 * 区间数字朝向角度纯函数：画布渲染（Compose）与 DXF 导出两条独立路径共用，
 * 保证两处方向永远一致。输入布局旋转角，输出文字绘制角度与锚点信息。
 *
 * 朝向规则：
 * 1. 两端数字绘制角 = [numberAngle]（0 = 朝下/正向，π/2 = 朝左——数字下方朝屏幕左边，
 *    从上往下读），只影响数字本身的朝向，不随区间朝向旋转，也不动锚点与箭头。
 * 2. 区间线（箭头）朝向 = 布局旋转角（0 = 横向区间，π/2 = 竖向区间）。
 *    显示只由图元存储数据决定，与全局横屏开关无关：横屏模式只影响新图元
 *    生成时写入的 rotation，已有图元（含旧图纸）渲染永远不变。
 * 3. 中间数字（未启用）默认"跟随区间线方向"（angle = [arrowAngle]）。
 */
object RangeLabelLayout {

    /** 90°（弧度），横屏旋转偏移量（仅供生成新图元时使用，渲染路径不再消费）。 */
    val PI_HALF: Float = (PI / 2).toFloat()

    /**
     * 默认字号（[REFERENCE_FONT_SCREEN_PX] = 30px）下区间箭线的屏幕最小可见宽度（px）。
     * 字号被缩到更小时下限随可见字号收窄（见 [strokeFloorScreenPx]），避免箭线相对数字变粗；
     * 放大时仍以本值封顶（放大后的原始线宽由缩放本身变粗，不需要下限再抬）。
     */
    const val MIN_ARROW_STROKE_PX = 2f
    /**
     * 默认字号（30px）下箭头两翼的屏幕最小可见长度（px）。
     * 旧实现把它当固定值套在所有缩放下：字号下限 11px 时翼长仍是 10px，
     * 翼长几乎追平数字、翼尖（×√2 后 14px）甚至比数字还长。现改为随可见字号收窄（见 [wingFloorScreenPx]）。
     */
    const val MIN_ARROW_WING_PX = 10f
    /** 两端数字的屏幕最小可见字号（px）：大画布缩小时仍要能读数。 */
    const val MIN_ARROW_FONT_PX = 11f
    /** 翼长/线宽屏幕下限的参考字号（px），对应 [DrawingPrimitive.RangeLabelPrimitive.fontSize] 默认 30。 */
    const val REFERENCE_FONT_SCREEN_PX = 30f
    /** 极小时箭线仍保留的屏幕最小线宽（px）：低于 1px 会发虚消失。 */
    const val MIN_VISIBLE_STROKE_PX = 1f

    private fun safeScale(screenScale: Float): Float =
        if (screenScale.isFinite() && screenScale > 0f) screenScale else 1f

    /**
     * 把世界单位尺寸按屏幕像素下限兜底。
     * 用 max 而不是阈值切换：缩放跨过临界点时不会断崖跳变，正常缩放完全不改原值。
     */
    fun visibleSize(worldSize: Float, screenScale: Float, minScreenPx: Float): Float {
        val s = safeScale(screenScale)
        return maxOf(worldSize, minScreenPx / s)
    }

    /** 可见字号（屏幕 px）= max(世界字号 × 缩放, [MIN_ARROW_FONT_PX])。 */
    fun visibleFontScreenPx(worldFontSize: Float, screenScale: Float): Float =
        visibleSize(worldFontSize, screenScale, MIN_ARROW_FONT_PX) * safeScale(screenScale)

    /**
     * 字号撞到屏幕下限时的整体放大系数 k（>= 1）。
     *
     * 正常/放大缩放（世界字号 × 缩放 ≥ [MIN_ARROW_FONT_PX]）时 k = 1，渲染原样；
     * 字号被抬到最小屏幕字号时 k > 1，箭线半长与文字锚点必须同乘 k，
     * 让整个区间标注（数字 + 箭线 + 箭头）保持原始比例，而不是只放大数字、箭头留在原世界尺寸。
     */
    fun visibilityScale(worldFontSize: Float, screenScale: Float): Float {
        val s = safeScale(screenScale)
        val world = if (worldFontSize.isFinite() && worldFontSize > 0f) worldFontSize else return 1f
        val screen = world * s
        if (!screen.isFinite() || screen <= 0f) return 1f
        return maxOf(1f, MIN_ARROW_FONT_PX / screen)
    }

    /**
     * 箭头翼长的屏幕下限（px）：旧实现固定 10px，与字号下限 11px 几乎等长；
     * 现在按可见字号占默认字号的比例收窄，并仍以旧 10px 封顶：
     * - 可见字号 ≥ 30px（正常/放大）：仍为 10px，视觉不变；
     * - 可见字号 11px（缩小触底）：约 3.67px，与 11px 数字保持默认 10/30 ≈ 1/3 的翼/字比。
     */
    fun wingFloorScreenPx(visibleFontScreenPx: Float): Float {
        val f = if (visibleFontScreenPx.isFinite() && visibleFontScreenPx > 0f) visibleFontScreenPx else 0f
        return minOf(MIN_ARROW_WING_PX, f * MIN_ARROW_WING_PX / REFERENCE_FONT_SCREEN_PX)
    }

    /**
     * 箭线线宽的屏幕下限（px）：按可见字号占默认字号的比例收窄，夹在 [MIN_VISIBLE_STROKE_PX]
     * 与旧 [MIN_ARROW_STROKE_PX] 之间。可见字号 ≥ 30px 时仍为 2px（正常/放大视觉不变），
     * 11px 时约 1px，避免 2px 线宽相对 11px 数字显得又粗又笨。
     */
    fun strokeFloorScreenPx(visibleFontScreenPx: Float): Float {
        val f = if (visibleFontScreenPx.isFinite() && visibleFontScreenPx > 0f) visibleFontScreenPx else 0f
        val proportional = f * MIN_ARROW_STROKE_PX / REFERENCE_FONT_SCREEN_PX
        return maxOf(MIN_VISIBLE_STROKE_PX, minOf(MIN_ARROW_STROKE_PX, proportional))
    }

    /**
     * 箭线宽度（当前坐标系单位）：世界值 `base * strokeScale`，
     * 下限由可见字号决定（[strokeFloorScreenPx]），随字号同比收窄。
     * [visibleFontWorld] 为当前坐标系下的可见字号（已经过 [visibleFontSize] 兜底）。
     */
    fun visibleStrokeWidth(
        baseWorld: Float,
        strokeScale: Float,
        visibleFontWorld: Float,
        screenScale: Float
    ): Float {
        val s = safeScale(screenScale)
        return maxOf(baseWorld * strokeScale, strokeFloorScreenPx(visibleFontWorld * s) / s)
    }

    /**
     * 兼容旧调用口径（未显式传可见字号，按默认 30 字号估算下限）；
     * 渲染路径请用带 [visibleFontWorld] 的重载，才能让下限跟随实际字号收窄。
     */
    fun visibleStrokeWidth(baseWorld: Float, strokeScale: Float, screenScale: Float): Float =
        visibleStrokeWidth(
            baseWorld, strokeScale,
            visibleFontSize(REFERENCE_FONT_SCREEN_PX, screenScale), screenScale
        )

    /**
     * 箭头翼长（当前坐标系单位）：原始翼长（世界值）与随可见字号收窄的屏幕下限取大。
     * [visibleFontWorld] 为当前坐标系下的可见字号（已经过 [visibleFontSize] 兜底）。
     */
    fun visibleWingLength(worldWing: Float, visibleFontWorld: Float, screenScale: Float): Float {
        val s = safeScale(screenScale)
        return maxOf(worldWing, wingFloorScreenPx(visibleFontWorld * s) / s)
    }

    /** 兼容旧调用口径（未显式传可见字号，按默认 30 字号估算下限）。 */
    fun visibleWingLength(worldWing: Float, screenScale: Float): Float =
        visibleWingLength(
            worldWing,
            visibleFontSize(REFERENCE_FONT_SCREEN_PX, screenScale), screenScale
        )

    /** 区间数字字号：缩得太小时抬到屏幕 [MIN_ARROW_FONT_PX]。 */
    fun visibleFontSize(worldFontSize: Float, screenScale: Float): Float =
        visibleSize(worldFontSize, screenScale, MIN_ARROW_FONT_PX)

    /**
     * 箭头半长（当前坐标系单位）：字号撞屏幕下限时与字号同乘 [visibilityScale]，
     * 保证箭线/文字锚点与数字保持原始比例（正常/放大缩放 k = 1 原样）。
     */
    fun visibleArrowHalfLength(arrowSpan: Float, worldFontSize: Float, screenScale: Float): Float =
        arrowHalfLength(arrowSpan) * visibilityScale(worldFontSize, screenScale)

    /** 两端数字绘制角：false = 朝下（正向，0），true = 朝左（+90°，屏幕顺时针）。 */
    fun numberAngleFor(numbersFaceLeft: Boolean): Float = if (numbersFaceLeft) PI_HALF else 0f

    /** 区间线（箭头）朝向角 = 布局旋转角。 */
    fun arrowAngle(storedRotation: Float): Float = storedRotation

    /** 箭头半长（与画布绘制 drawRangeLabel 一致：arrowLen/2）。 */
    fun arrowHalfLength(arrowSpan: Float): Float = max(40f * arrowSpan, 10f)

    /**
     * 箭头两翼终点相对尖端的单位偏移（未乘翼长）：尖端朝向角 dirA = arrowAngle
     *（反向时 +π，尖端落在起始端、朝反方向），两翼 = 尖端反方向 ±45°。
     * 返回值各分量范围 √2 内，调用方乘翼长 hs 得实际偏移（与历史视觉一致，不做归一）。
     * 画布渲染（Compose）、待确认预览、DXF 导出三处共用同一公式，方向永远一致。
     */
    fun arrowheadWingOffsets(arrowAngle: Float, reversed: Boolean): Pair<Pair<Float, Float>, Pair<Float, Float>> {
        val dirA = if (reversed) arrowAngle + PI.toFloat() else arrowAngle
        val cosD = cos(dirA); val sinD = sin(dirA)
        return Pair(
            (sinD - cosD) to -(sinD + cosD),   // 翼1 = 反方向 +45°
            (-(sinD + cosD)) to (cosD - sinD)  // 翼2 = 反方向 -45°
        )
    }

    /**
     * 计算区间数字完整朝向布局。
     *
     * @param storedRotation 布局旋转角（弧度，屏幕顺时针为正）；0 = 横向区间，π/2 = 竖向区间。
     * @param x/y            区间中心锚点（世界坐标）。
     * @param fontSize       字号（决定数字与箭头末端的间距）。
     * @param arrowSpan      箭线跨度倍率。
     * @param reversed       是否反向（起始/结束端互换、箭头朝起始端）。
     * @param numberAngle    两端数字绘制角（弧度，屏幕顺时针为正）；0 = 朝下/正向，π/2 = 朝左。
     * @param halfLength     箭线半长（当前坐标系单位）；默认由 [arrowHalfLength] 从 [arrowSpan] 推出
     *                       （DXF 导出走默认值，世界几何不变）。画布/预览在字号触发屏幕下限时
     *                       传入按 [visibilityScale] 放大后的半长，文字锚点随箭线同比外移。
     */
    fun compute(
        storedRotation: Float,
        x: Float,
        y: Float,
        fontSize: Float,
        arrowSpan: Float,
        reversed: Boolean = false,
        numberAngle: Float = 0f,
        halfLength: Float = arrowHalfLength(arrowSpan)
    ): RangeLabelLayoutInfo {
        val half = halfLength
        val d = half + fontSize
        val arrowA = arrowAngle(storedRotation)
        val textA = numberAngle
        val cosA = cos(arrowA); val sinA = sin(arrowA)

        fun rotateLocal(lx: Float, ly: Float): Pair<Float, Float> {
            val wx = x + lx * cosA - ly * sinA
            val wy = y + lx * sinA + ly * cosA
            return wx to wy
        }

        // reversed 不影响锚点位置——调用方（drawPrimitiveAt/drawRangeLabel）
        // 已经用 reversed 互换文字内容，如果 compute 再互换锚点就互相抵消。
        // 箭头方向由 arrowheadWingOffsets(arrowAngle, reversed) 在调用方控制。
        val startLocal = -d
        val endLocal = d
        val (sx, sy) = rotateLocal(startLocal, 0f)
        val (ex, ey) = rotateLocal(endLocal, 0f)

        return RangeLabelLayoutInfo(
            arrowAngle = arrowA,
            startText = RangeTextPlacement(textA, sx, sy),
            endText = RangeTextPlacement(textA, ex, ey),
            middleText = RangeTextPlacement(arrowA, x, y)
        )
    }
}
