package com.scheda.app.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.scheda.app.model.BlockDef
import com.scheda.app.model.DrawingPrimitive
import com.scheda.app.model.DrawPlanCache
import com.scheda.app.model.Layer
import com.scheda.app.model.ReferenceImage
import com.scheda.app.model.ShareFrameGeometry
import com.scheda.app.model.visibleEntries
import com.scheda.app.ui.canvas.drawPrimitive

/**
 * 分享图片：把画布的一段区域离屏渲染成 PNG。
 *
 * 绘制走 [drawPrimitive] 同一个入口（与屏幕渲染共用一套 dispatch），
 * 不另写第二套绘制逻辑——否则两边观感必然漂移。
 *
 * 刻意**不画**的东西（设计约定：只输出框内画面内容）：
 *   - 自适应网格线（属于编辑辅助，不是图纸内容）
 *   - 选中光晕 / 手柄 / 待确认框（都属于编辑态）
 *   - 橡皮擦半径指示圈
 *
 * 参考底图会画（它属于图纸内容，用户导入的描图底稿）。
 */
object ShareImageRenderer {

    /**
     * 画布底色：**纯白**（设计约定 2026-12-10：导出图进文档/打印，背景必须是纯白）。
     * 屏幕画布 DrawingCanvas 仍是 0xFFF0F0F0 浅灰——导出与屏幕**刻意不同色**，
     * 不要再"对齐画布色"改回去；F0F0F0 放进纯白文档能看出色差。
     */
    private const val CANVAS_BG = 0xFFFFFFFF.toInt()

    /**
     * @param world 选区在**世界坐标**下的矩形（用 ShareFrameGeometry.toWorld 换算）
     * @param outW/outH 输出位图尺寸（ShareFrameGeometry.bitmapSize）
     * @return 渲染结果；选区退化或分配失败时返回 null
     */
    fun render(
        primitives: List<DrawingPrimitive>,
        layers: List<Layer>,
        blockDefs: List<BlockDef>,
        images: List<ReferenceImage>,
        imageBitmaps: Map<String, Bitmap>,
        globalLineScale: Float,
        world: ShareFrameGeometry.Rect,
        outW: Int,
        outH: Int,
    ): Bitmap? {
        if (outW <= 0 || outH <= 0) return null
        if (world.width <= 0f || world.height <= 0f) return null
        val bitmap = try {
            Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        } catch (e: Throwable) {
            return null
        }
        val canvas = Canvas(bitmap)
        canvas.drawColor(CANVAS_BG)

        // 世界 → 位图的缩放：位图宽度 / 选区世界宽度。
        // 注意这里**不是** canvasScale：输出分辨率可能与屏幕不同（×2 放大、或撞上限缩小）。
        val k = outW / world.width
        val kY = outH / world.height

        val drawScope = CanvasDrawScope()
        val paint = Paint().apply {
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            isAntiAlias = true
            textAlign = Paint.Align.CENTER
        }
        val planCache = DrawPlanCache(paint)
        val plan = planCache.plan(primitives, layers)
        val visibleLayerIds = layers.filter { it.isVisible }.map { it.id }.toSet()

        drawScope.draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = ComposeCanvas(canvas),
            size = Size(outW.toFloat(), outH.toFloat())
        ) {
            withTransform({
                // 按选区原点平移到左上角，再缩放到输出分辨率
                translate(-world.left * k, -world.top * kY)
                scale(k, kY, Offset.Zero)
            }) {
                // 裁切到选区：屏幕渲染靠布局 clipToBounds，离屏渲染没有布局裁切，
                // 不手动 clip 会把选区外的图元与底图画进来
                clipRect(
                    left = world.left, top = world.top,
                    right = world.right, bottom = world.bottom
                ) {
                    // 参考底图（图纸内容，属于导出的一部分）
                    if (images.isNotEmpty()) {
                        val nc = drawContext.canvas.nativeCanvas
                        val imgPaint = Paint().apply { isAntiAlias = true; isFilterBitmap = true }
                        for (img in images) {
                            if (img.layerId !in visibleLayerIds) continue
                            if (!img.visible) continue
                            val bmp = imageBitmaps[img.id]
                            if (bmp == null) continue
                            nc.save()
                            nc.translate(img.centerX, img.centerY)
                            nc.rotate(img.rotationDeg)
                            imgPaint.alpha = (img.alpha.coerceIn(0f, 1f) * 255).toInt()
                            nc.drawBitmap(
                                bmp, null,
                                RectF(-img.width / 2f, -img.height / 2f, img.width / 2f, img.height / 2f),
                                imgPaint
                            )
                            nc.restore()
                        }
                    }

                    // 图元：视口剔除按选区世界矩形做，只画框内（含边缘）
                    // screenScale 传 k：线宽下限按输出分辨率折算，放大出图不会被下限抬粗
                    for (entry in visibleEntries(plan, world.left, world.top, world.right, world.bottom)) {
                        val primitive = entry.primitive
                        val compoundScale = globalLineScale * primitive.lineScaleFactor
                        // 不画选中光晕 / 手柄 / 待确认框：只输出画面内容
                        drawPrimitive(primitive, 1f, compoundScale, blockDefs, screenScale = k)
                    }
                }
            }
        }

        return bitmap
    }
}
