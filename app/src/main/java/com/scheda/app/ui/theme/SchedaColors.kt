package com.scheda.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Scheda 语义色板（深色模式，v3.13）。
 *
 * 界面取色一律走这里，不再在界面里写死颜色字面量：
 * · 浅色值 = 深色模式上线前的原值，浅色模式观感不变；
 * · 深色值按夜间配色：背景 #121212、卡片 #1E1E1E、主文字 #E6E6E6、
 *   次文字 #A0A6B0、主色蓝 #64B5F6、玻璃 20% 白雾面。
 *
 * 画布底随主题走色板（浅色 F0F0F0 / 深色 1E1E1E）；深色下深色图元只在渲染层提亮显示，
 * 存储、DXF / 图片导出、分享图仍按原色（导出与分享恒白底）。
 */
@Immutable
class SchedaColors private constructor(
    val dark: Boolean,

    // ── 面 ──
    /** 页面底色（渐变上端）：首页 / 回收站 / 初始化页 */
    val bg: Color,
    /** 页面渐变下端 */
    val bgEnd: Color,
    /** 画布底：浅色 F0F0F0；深色 1E1E1E（只影响屏幕显示，不改导出/分享） */
    val canvasBg: Color,
    /** 画布网格细线 */
    val canvasGridMinor: Color,
    /** 画布网格主线 */
    val canvasGridMajor: Color,
    /** 列表卡片；也是玻璃面没有捕获源时的回退底 */
    val card: Color,
    /** 弹层里的实心小卡：分类磁贴、线型选项 */
    val cardSolid: Color,
    /** 弹窗底（半透明，透出被虚化的页面） */
    val surface: Color,
    /** 大面积弹层底（图片管理页） */
    val surfaceHigh: Color,
    /** 弹窗实心底 */
    val surfaceSolid: Color,
    /** 下拉菜单没有捕获源时的回退底 */
    val surfaceMenu: Color,
    /** 卡片描边、弹窗里的行底 */
    val hairline: Color,
    /** 未选中控件的描边 */
    val outline: Color,
    /** 磁贴 / 缩略图的浅描边 */
    val outlineWeak: Color,
    /** 输入框的深描边、弹窗外框 */
    val outlineStrong: Color,
    /** 选中行底色（首页强调蓝打底） */
    val rowSelected: Color,
    /** 选中行底色（浅一档的蓝：DXF 文件选择 / 元素筛选） */
    val rowSelectedSoft: Color,

    // ── 字 ──
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    /** 提示 / 占位 / 弱化文字 */
    val textDisabled: Color,
    /** 更弱的一档：占位图标、分隔符 */
    val textFaint: Color,
    /** 没显式指定前景色时的默认内容色（未包 MaterialTheme 时 M3 默认给纯黑） */
    val contentDefault: Color,

    // ── 强调 ──
    /** 文字 / 图标用的强调蓝（主色 #64B5F6 在两种模式下通用，界面里直接写原值） */
    val accentText: Color,
    /** 首页的强调蓝 */
    val accentHome: Color,
    /** 危险操作文字 */
    val danger: Color,

    // ── 玻璃 ──
    /** 浮在页面内容上的玻璃膜 */
    val glassTint: Color,
    /** 浮在画布上的玻璃膜：深色下用近乎不透明的深色膜压得成深玻璃 */
    val glassTintPaper: Color,
    /** 顶栏：浅色下带一层淡蓝膜，区别于其它玻璃面 */
    val glassTintTopBar: Color,
    val glassTintMenu: Color,
    /** 分享进度卡 */
    val glassTintCard: Color,
    /** 玻璃面没有捕获源时的纯色回退 */
    val glassFallback: Color,
    val glassBorder: Color,
    /** 玻璃面上的细分隔线 */
    val glassDivider: Color,
    /** 玻璃面上的占位块 */
    val glassInset: Color,
    /** 工具栏未选中胶囊的膜色渐变 */
    val glassPillTop: Color,
    val glassPillBottom: Color,

    // ── 控件 ──
    val sliderTrack: Color,
    /** 弹窗里（浅底）用的滑杆轨道 */
    val sliderTrackLight: Color,
    /** 小开关胶囊在玻璃面上的文字色 */
    val chipTextOnGlass: Color,
    val chipDisabledText: Color,
    val chipBorder: Color,
) {
    /** 首页 / 回收站 / 初始化页的底色渐变 */
    val pageGradient: Brush = Brush.verticalGradient(listOf(bg, bgEnd))

    /**
     * 玻璃面上的前景色。浅色：玻璃采样的是浅色页面或纸面，原深底配色里的白字要压深；
     * 深色：玻璃膜本身是深色，白字提亮成主文字色，其余原样。
     */
    fun onGlass(c: Color): Color = if (dark) onDarkGlass(c) else lightGlassFg(c)

    /** 深色玻璃面上的前景色（浮动状态栏自带一张浅色映射表，深色下也走这里）。 */
    fun onDarkGlass(c: Color): Color = if (c == Color.White) textPrimary else c

    companion object {
        fun light() = SchedaColors(
            dark = false,
            bg = Color(0xFFF7F8FA),
            bgEnd = Color(0xFFEDEFF3),
            canvasBg = Color(0xFFF0F0F0),
            canvasGridMinor = Color(0xFFE0E0E0),
            canvasGridMajor = Color(0xFFD0D0D0),
            card = Color(0xF2FFFFFF),
            cardSolid = Color(0xFFFFFFFF),
            surface = Color(0xE0FFFFFF),
            surfaceHigh = Color(0xF5FFFFFF),
            surfaceSolid = Color(0xFFF7F7F7),
            surfaceMenu = Color(0xF7FFFFFF),
            hairline = Color(0x0F000000),
            outline = Color(0xFF666666),
            outlineWeak = Color(0xFFE0E0E0),
            outlineStrong = Color(0xFF404042),
            rowSelected = Color(0x2A1976D2),
            rowSelectedSoft = Color(0x334B9CD3),
            textPrimary = Color(0xFF2A2A2A),
            textSecondary = Color(0xFF666666),
            textTertiary = Color(0xFF777777),
            textDisabled = Color(0xFF999999),
            textFaint = Color(0xFFBBBBBB),
            contentDefault = Color.Black,
            accentText = Color(0xFF1565C0),
            accentHome = Color(0xFF1976D2),
            danger = Color(0xFFD32F2F),
            glassTint = Color(0x0AFFFFFF),
            glassTintPaper = Color(0x0AFFFFFF),
            glassTintTopBar = Color(0x3D8CBEFA),
            glassTintMenu = Color(0x59FFFFFF),
            glassTintCard = Color(0xCCFFFFFF),
            glassFallback = Color(0xFF2A2A2A),
            glassBorder = Color(0x80FFFFFF),
            glassDivider = Color(0x22000000),
            glassInset = Color(0x22000000),
            glassPillTop = Color(0xC7FFFFFF),
            glassPillBottom = Color(0x66E3F2FD),
            sliderTrack = Color(0xFF4A4A4A),
            sliderTrackLight = Color(0xFFDCDCDC),
            chipTextOnGlass = Color(0xFF555555),
            chipDisabledText = Color(0xFF555555),
            chipBorder = Color(0xFF666666),
        )

        fun dark() = SchedaColors(
            dark = true,
            bg = Color(0xFF121212),
            bgEnd = Color(0xFF18191C),
            canvasBg = Color(0xFF1E1E1E),
            canvasGridMinor = Color(0xFF2A2C2F),
            canvasGridMajor = Color(0xFF3A3D42),
            card = Color(0xF21E1E1E),
            cardSolid = Color(0xFF282828),
            surface = Color(0xE61E1E1E),
            surfaceHigh = Color(0xF51E1E1E),
            surfaceSolid = Color(0xFF1E1E1E),
            surfaceMenu = Color(0xF71E1E1E),
            hairline = Color(0x1FFFFFFF),
            outline = Color(0xFF7A818C),
            outlineWeak = Color(0xFF34373C),
            outlineStrong = Color(0xFF5C636C),
            rowSelected = Color(0x2E64B5F6),
            rowSelectedSoft = Color(0x2E64B5F6),
            textPrimary = Color(0xFFE6E6E6),
            textSecondary = Color(0xFFA0A6B0),
            textTertiary = Color(0xFF8A919B),
            textDisabled = Color(0xFF727984),
            textFaint = Color(0xFF5C626B),
            contentDefault = Color(0xFFE6E6E6),
            accentText = Color(0xFF64B5F6),
            accentHome = Color(0xFF64B5F6),
            danger = Color(0xFFFF6B6B),
            glassTint = Color(0x33FFFFFF),
            glassTintPaper = Color(0xE6121212),
            glassTintTopBar = Color(0xE6121212),
            glassTintMenu = Color(0xE6121212),
            glassTintCard = Color(0xF21E1E1E),
            glassFallback = Color(0xFF1E1E1E),
            glassBorder = Color(0x40FFFFFF),
            glassDivider = Color(0x22FFFFFF),
            glassInset = Color(0x33FFFFFF),
            glassPillTop = Color(0x33FFFFFF),
            glassPillBottom = Color(0x14FFFFFF),
            sliderTrack = Color(0xFF5C626B),
            sliderTrackLight = Color(0xFF4A5058),
            chipTextOnGlass = Color(0xFFB0B6BF),
            chipDisabledText = Color(0xFF6A7078),
            chipBorder = Color(0x66FFFFFF),
        )
    }
}

/** 浅色玻璃面上的前景色映射（原 `glassAdapt`，整体并入色板）。 */
private fun lightGlassFg(c: Color): Color = when (c) {
    Color.White, Color(0xFFFFFFFF) -> Color(0xFF2A2A2A)
    Color(0xFFF0F0F0), Color(0xFFD6D6D6) -> Color(0xFF555555)
    Color(0xFFCCCCCC) -> Color(0xFF555555)
    Color(0xFFAAAAAA) -> Color(0xFF777777)
    Color(0xFF64B5F6) -> Color(0xFF1565C0)
    Color(0xFF4B9CD3) -> Color(0xFF0D6EA8)
    Color(0xFFFF6B6B) -> Color(0xFFD32F2F)
    Color(0xFFD34B4B) -> Color(0xFFC62828)
    Color(0xFF4CAF50) -> Color(0xFF2E7D32)
    else -> c
}
