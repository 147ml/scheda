package com.scheda.app.model

/**
 * 分享框选几何（纯逻辑，便于 JVM 单测）。
 *
 * 坐标系：屏幕像素（与 PaddedFrameOverlay 的角点/中点手柄同一套口径）。
 * 只在框选分享模式里使用，不参与主画布的图元变换。
 *
 * 手柄布局（与画布选中框一致）：
 *   - 4 个角手柄：拖动时以其**对角**为锚点做等比缩放，锚点全程不动。
 *   - 4 个中间手柄：index 0=上 1=下 2=左 3=右，拖动只移动该条边，对边不动。
 *   - 框内拖动：整体平移。
 *
 * 所有结果都钳制在 [minX, minY, maxX, maxY]（可见视口）内，且宽高不小于 [minSize]。
 * 钳制顺序：先按锚点算出目标边，再整体夹回视口——夹完锚点可能被动位移，
 * 但不会出现框跑出屏幕或宽高为负的情况。
 */
object ShareFrameGeometry {

    /** 选区矩形（屏幕像素）。 */
    data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val isEmpty: Boolean get() = width <= 0f || height <= 0f
    }

    /** 一次拖动的命中目标。由覆盖层统一处理，避免手势层随选区显隐重建。 */
    enum class DragTarget {
        CREATE,
        BODY,
        CORNER_TL,
        CORNER_TR,
        CORNER_BL,
        CORNER_BR,
        MID_TOP,
        MID_BOTTOM,
        MID_LEFT,
        MID_RIGHT,
    }

    /**
     * 命中测试：角手柄优先于中手柄，中手柄优先于框内。
     * 空框时整块视口都是 CREATE；非空框外部返回 null。
     * 半径用屏幕像素，和 ShareFrameOverlay 的 40dp 触摸热区一致。
     */
    fun dragTargetAt(rect: Rect, x: Float, y: Float, handleRadius: Float): DragTarget? {
        if (rect.isEmpty) return DragTarget.CREATE
        val r2 = handleRadius * handleRadius
        fun hit(px: Float, py: Float): Boolean {
            val dx = x - px
            val dy = y - py
            return dx * dx + dy * dy <= r2
        }

        if (hit(rect.left, rect.top)) return DragTarget.CORNER_TL
        if (hit(rect.right, rect.top)) return DragTarget.CORNER_TR
        if (hit(rect.left, rect.bottom)) return DragTarget.CORNER_BL
        if (hit(rect.right, rect.bottom)) return DragTarget.CORNER_BR

        val cx = (rect.left + rect.right) / 2f
        val cy = (rect.top + rect.bottom) / 2f
        if (hit(cx, rect.top)) return DragTarget.MID_TOP
        if (hit(cx, rect.bottom)) return DragTarget.MID_BOTTOM
        if (hit(rect.left, cy)) return DragTarget.MID_LEFT
        if (hit(rect.right, cy)) return DragTarget.MID_RIGHT

        return if (x >= rect.left && x <= rect.right && y >= rect.top && y <= rect.bottom) {
            DragTarget.BODY
        } else {
            null
        }
    }

    /** 手柄编号常量，避免调用点散落魔法数字。 */
    const val HANDLE_TOP = 0
    const val HANDLE_BOTTOM = 1
    const val HANDLE_LEFT = 2
    const val HANDLE_RIGHT = 3

    /**
     * 拖角手柄缩放：以对角为锚点。corner 0=TL 1=TR 2=BL 3=BR。
     * 保证 left<right、top<bottom 恒成立，避免渲染期出现负宽高。
     */
    fun dragCorner(rect: Rect, corner: Int, dx: Float, dy: Float, bounds: Rect, minSize: Float): Rect {
        if (rect.isEmpty) return rect
        // 锚点 = 对角（固定不动）
        val anchorX = if (corner == 0 || corner == 2) rect.right else rect.left
        val anchorY = if (corner == 0 || corner == 1) rect.bottom else rect.top
        // 被拖角的原始位置与它相对锚点的方向
        val fromX = if (corner == 0 || corner == 2) rect.left else rect.right
        val fromY = if (corner == 0 || corner == 1) rect.top else rect.bottom
        val dirX = if (corner == 0 || corner == 2) -1f else 1f
        val dirY = if (corner == 0 || corner == 1) -1f else 1f
        // 目标位置夹在视口内，且与锚点至少 minSize（保序，不翻转）
        var toX = (fromX + dx).coerceIn(bounds.left, bounds.right)
        var toY = (fromY + dy).coerceIn(bounds.top, bounds.bottom)
        if ((toX - anchorX) * dirX < minSize) toX = anchorX + dirX * minSize
        if ((toY - anchorY) * dirY < minSize) toY = anchorY + dirY * minSize
        return clamp(
            Rect(minOf(anchorX, toX), minOf(anchorY, toY), maxOf(anchorX, toX), maxOf(anchorY, toY)),
            bounds, minSize
        )
    }

    /**
     * 拖中间手柄：只移动该边，对边不动；越过对边时停在最小尺寸。
     */
    fun dragMidpoint(rect: Rect, edge: Int, delta: Float, bounds: Rect, minSize: Float): Rect {
        if (rect.isEmpty) return rect
        var left = rect.left; var top = rect.top
        var right = rect.right; var bottom = rect.bottom
        when (edge) {
            // 注意：coerceIn 在 lo > hi 时会抛 IllegalArgumentException，这里手工夹；
            // 框贴住视口边时 top+minSize 会超过 bounds.bottom，必须防住。
            HANDLE_TOP -> top = clampRange(top + delta, bounds.top, bottom - minSize)
            HANDLE_BOTTOM -> bottom = clampRange(bottom + delta, top + minSize, bounds.bottom)
            HANDLE_LEFT -> left = clampRange(left + delta, bounds.left, right - minSize)
            HANDLE_RIGHT -> right = clampRange(right + delta, left + minSize, bounds.right)
            else -> return rect
        }
        return clamp(Rect(left, top, right, bottom), bounds, minSize)
    }

    /** 安全夹取：lo > hi 时取 lo（先保证这一侧，另一侧交给 clamp 兜）。 */
    private fun clampRange(v: Float, lo: Float, hi: Float): Float =
        if (lo > hi) lo else v.coerceIn(lo, hi)

    /** 框内拖动：整体平移，宽高不变，夹在视口内。 */
    fun dragBody(rect: Rect, dx: Float, dy: Float, bounds: Rect): Rect {
        if (rect.isEmpty) return rect
        val w = rect.width; val h = rect.height
        val maxLeft = maxOf(bounds.left, bounds.right - w)
        val maxTop = maxOf(bounds.top, bounds.bottom - h)
        val left = (rect.left + dx).coerceIn(bounds.left, maxLeft)
        val top = (rect.top + dy).coerceIn(bounds.top, maxTop)
        return Rect(left, top, left + w, top + h)
    }

    /** 视口变化（横竖屏切换）后把框重新夹回可见区域。 */
    fun clamp(rect: Rect, bounds: Rect, minSize: Float): Rect {
        if (bounds.width <= 0f || bounds.height <= 0f) return rect
        var left = rect.left; var top = rect.top
        var right = rect.right; var bottom = rect.bottom

        // 先保证最小尺寸（视口不够大时退化为满视口）
        val maxW = bounds.width
        val maxH = bounds.height
        val w = (right - left).coerceIn(minOf(minSize, maxW), maxW)
        val h = (bottom - top).coerceIn(minOf(minSize, maxH), maxH)
        if (right - left != w) right = left + w
        if (bottom - top != h) bottom = top + h

        // 再整体平移回视口
        if (left < bounds.left) { right += bounds.left - left; left = bounds.left }
        if (right > bounds.right) { left -= right - bounds.right; right = bounds.right }
        if (top < bounds.top) { bottom += bounds.top - top; top = bounds.top }
        if (bottom > bounds.bottom) { top -= bottom - bounds.bottom; bottom = bounds.bottom }
        return Rect(left, top, right, bottom)
    }

    /**
     * 从按下点拖到当前点生成选区：支持任意方向（右下→左上也归一成正序），
     * 拖动中不强制最小尺寸（框小也能实时看见），整体夹回视口。
     */
    fun dragCreate(startX: Float, startY: Float, currentX: Float, currentY: Float, bounds: Rect): Rect =
        clamp(
            Rect(minOf(startX, currentX), minOf(startY, currentY),
                maxOf(startX, currentX), maxOf(startY, currentY)),
            bounds, 0f
        )

    /** 松手时过小（任一边 < [minSize]）的框作废，让用户重新拖一次。 */
    fun finalizeDrag(rect: Rect, minSize: Float): Rect =
        if (rect.width < minSize || rect.height < minSize) Rect(0f, 0f, 0f, 0f) else rect

    /** 进入框选模式时的初始框：视口居中、占 [ratio]。 */
    fun initialRect(bounds: Rect, ratio: Float, minSize: Float): Rect {
        if (bounds.width <= 0f || bounds.height <= 0f) return Rect(0f, 0f, 0f, 0f)
        val w = (bounds.width * ratio).coerceIn(minOf(minSize, bounds.width), bounds.width)
        val h = (bounds.height * ratio).coerceIn(minOf(minSize, bounds.height), bounds.height)
        val cx = (bounds.left + bounds.right) / 2f
        val cy = (bounds.top + bounds.bottom) / 2f
        return Rect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }

    /**
     * 屏幕像素 → 画布世界坐标：world = (screen − offset) / scale。
     * 供离屏渲染按选区取景使用；顺序反了也归一成正序。
     */
    fun toWorld(rect: Rect, canvasScale: Float, canvasOffsetX: Float, canvasOffsetY: Float): Rect {
        val s = if (canvasScale.isFinite() && canvasScale > 0f) canvasScale else 1f
        val x0 = (rect.left - canvasOffsetX) / s
        val x1 = (rect.right - canvasOffsetX) / s
        val y0 = (rect.top - canvasOffsetY) / s
        val y1 = (rect.bottom - canvasOffsetY) / s
        return Rect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1))
    }

    /**
     * 导出位图尺寸：按选区的**世界坐标**尺寸算，与当前画布缩放/视角无关。
     *
     * 每世界单位输出 [pxPerWorldUnit] 像素；长边夹在 [[minSide], [maxSide]] 内，
     * 保证小选区也够清晰、超大选区不会 OOM。比例始终按世界矩形等比保持。
     * 返回 null 表示选区退化，不该出图。
     */
    fun bitmapSizeForWorld(
        world: Rect,
        pxPerWorldUnit: Float,
        maxSide: Int,
        minSide: Int
    ): Pair<Int, Int>? {
        if (world.isEmpty) return null
        var w = (world.width * pxPerWorldUnit).toInt()
        var h = (world.height * pxPerWorldUnit).toInt()
        if (w < 1 || h < 1) return null
        val longest = maxOf(w, h)
        // 先压上限（防 OOM），再抬下限（小范围也出高清图），两步都等比
        if (longest > maxSide) {
            val k = maxSide.toFloat() / longest
            w = maxOf(1, (w * k).toInt())
            h = maxOf(1, (h * k).toInt())
        } else if (longest < minSide) {
            val k = minSide.toFloat() / longest
            w = maxOf(1, (w * k).toInt())
            h = maxOf(1, (h * k).toInt())
        }
        return w to h
    }

    /**
     * 导出分辨率基准：让图纸里"主流最小字"在导出图上有 [targetFontPx] 像素高。
     *
     * 只用图纸的**字号集合**算，与当前视角/选区无关（选区只决定导出范围大小）。
     * 字号口径：字高 = fontSize × 1.3（见 TextPrimitive 绘制），故 ppw = targetFontPx / (baseFont × 1.3)。
     *
     * [fontSizes] 传整张图纸所有文字图元的 fontSize（世界单位，>0）。
     * 稳健分位而非严格最小值：先剔除 < 中位数/10 的离群小字（个别录入异常不该把
     * 整图分辨率拖到 OOM），再取剩余的 p5 分位作基准；实测样本剔除 1 个 3.66 后基准 622。
     * 返回 null 表示无有效文字，调用方回退到固定 ppw 口径。
     */
    fun fontBasedPxPerWorld(
        fontSizes: List<Float>,
        targetFontPx: Float = 24f,
        lowPercentile: Float = 0.05f,
    ): Float? {
        val valid = fontSizes.filter { it.isFinite() && it > 0f }.sorted()
        if (valid.isEmpty()) return null
        val median = valid[valid.size / 2]
        val cutoff = median / 10f
        val robust = if (cutoff > 0f) valid.filter { it >= cutoff } else valid
        if (robust.isEmpty()) return null
        val idx = (robust.size * lowPercentile.coerceIn(0f, 1f)).toInt().coerceIn(0, robust.size - 1)
        val base = robust[idx]
        if (base <= 0f) return null
        return targetFontPx / (base * 1.3f)
    }

    /**
     * 按选区屏幕尺寸算位图倍数（旧口径，依赖当前缩放；导出不再使用，保留供兼容）。
     */
    fun bitmapSize(rect: Rect, scale: Float, maxSide: Int): Pair<Int, Int>? {
        if (rect.isEmpty) return null
        val w = (rect.width * scale).toInt()
        val h = (rect.height * scale).toInt()
        if (w < 1 || h < 1) return null
        val longest = maxOf(w, h)
        if (longest <= maxSide) return w to h
        val k = maxSide.toFloat() / longest
        return maxOf(1, (w * k).toInt()) to maxOf(1, (h * k).toInt())
    }
}
