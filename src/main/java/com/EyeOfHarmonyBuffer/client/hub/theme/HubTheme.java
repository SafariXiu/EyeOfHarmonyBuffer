package com.EyeOfHarmonyBuffer.client.hub.theme;

/**
 * Hub 界面的视觉常量（配色 + 度量）。
 *
 * <p>取值来自参考图的实测采样：主色为 {@code #F7D726}~{@code #FFEF00} 的黄，
 * 底色是 {@code #090C0C} 级别的近黑，卡片是 {@code #CBC8BE} 的暖灰。
 *
 * <p>所有颜色一律 ARGB（{@code 0xAARRGGBB}），和 {@code HoloDraw} 的约定一致。
 * 改这里就等于换皮，别在绘制代码里写字面量颜色。
 */
public final class HubTheme {

    private HubTheme() {}

    // ==================== 主色 ====================

    /** 工业黄：主强调色、选中态、主按钮。 */
    public static final int ACCENT = 0xFFF7D726;
    /** 高亮黄（更亮，用在光晕/内描边）。 */
    public static final int ACCENT_BRIGHT = 0xFFFFEF00;
    /** 半透明黄，用于色块填充。 */
    /** 告警橙（通知点）。 */
    public static final int DANGER = 0xFFFF7A1A;
    /** 电源键（退出存档）的红色。 */
    public static final int POWER_RED = 0xFFE23B2E;
    /** 电源键底色（压暗的红）。 */
    public static final int POWER_BG = 0xB3401410;

    // ==================== 底色 ====================

    /** 全屏压暗层。 */
    public static final int BACKDROP = 0xE6050708;
    /** 深色面板（顶部条/底部条）。 */
    public static final int PANEL_DARK = 0xC0121512;
    /** 背景网格线。 */
    public static final int GRID = 0x14FFFFFF;

    // ==================== 卡片 ====================

    /** 玩家头像框的底色（深红，因为暂无立绘）。 */
    public static final int AVATAR_BG = 0xB3401410;

    /** 面板类元素（玩家卡、新闻卡、状态行、电源键）的圆角与描边宽度。 */
    public static final float PANEL_RADIUS = 6f;
    public static final float PANEL_RING_W = 2f;

    /** 卡片贴边细边的颜色。 */
    public static final int CARD_BORDER = 0x99FFFFFF;
    /** 底层：不透明灰板（无图标）。 */
    public static final int CARD_PLATE = 0xC06A6A62;
    public static final int CARD_PLATE_HOVER = 0xD0808076;
    /** 上层：白色半透明板（带图标与文字）。 */
    public static final int CARD_FRONT = 0xB8F0F0E8;
    public static final int CARD_FRONT_HOVER = 0xDAFFFFFF;
    /** 距本体 3px 的 1px 圆角描边。 */
    public static final int CARD_RING = 0x66FFFFFF;

    /** 环形主按钮：上层压暗的橄榄金（半透明）。 */
    public static final int BTN_SOFT = 0x998A7A2C;
    public static final int BTN_SOFT_HOVER = 0xCCA08E32;
    /** 环形主按钮：下沿实心亮金。 */
    public static final int BTN_SOLID = 0xF2D8C42A;
    public static final int BTN_SOLID_HOVER = 0xFFF0DC38;

    // ==================== 图层深度（0 = 世界平面，越大越靠近观察者） ====================
    public static final float Z_ARC_YELLOW = 2f;
    public static final float Z_SLOT_PLATE = 3f;
    public static final float Z_ARC_WHITE = 4f;
    public static final float Z_SLOT_FRONT = 5f;
    public static final float Z_BOTTOM_BTN = 6f;
    public static final float Z_PANEL = 10f;
    public static final float Z_LEFT_FRONT = 12f;
    /** 卡片上的深色文字/图标。 */
    public static final int CARD_INK = 0xFF15180F;

    // ==================== 文字 ====================

    public static final int WHITE = 0xFFFFFFFF;
    /** 10% 白：用于细描边、分隔线。 */
    public static final int WHITE_10 = 0x40FFFFFF;
    /** 13% 白：用于占位方块。 */
    public static final int WHITE_13 = 0x22FFFFFF;

    public static final int TEXT = 0xFFFFFFFF;
    public static final int TEXT_DIM = 0xFF9AA09A;

    // ==================== 线条 ====================

    /** 主环亮弧。 */
    public static final int RING_BRIGHT = 0xF2FFFFFF;
    /** 主环暗弧/内描边。 */
    public static final int RING_DIM = 0x4DFFFFFF;
    /** 细分割线。 */
    public static final int LINE_SOFT = 0x33FFFFFF;

    // ==================== 度量（设计空间像素） ====================

    /** 描边基准线宽。 */
    public static final float BORDER = 1.5f;
    /** 卡片平行四边形斜切量。 */
    public static final float SKEW = 14f;
    /** 元文字（小号）设计尺寸。 */
    public static final float FONT_SMALL = 15f;
    /** 正文设计尺寸。 */
    public static final float FONT_BODY = 19f;
    /** 卡片标题设计尺寸。 */
    public static final float FONT_TITLE = 24f;
    /** 数字/数值设计尺寸。 */
    public static final float FONT_NUMBER = 34f;
}
