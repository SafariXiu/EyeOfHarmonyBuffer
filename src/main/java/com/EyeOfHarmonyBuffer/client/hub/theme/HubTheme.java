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

    /** 左列卡片 → 弧带连接排线的颜色：灰板与正面之间的亮灰。 */
    public static final int CARD_LINK = 0xFFADADA5;
    /** 白弧 → 新闻卡排线的颜色：参考图实测的金琥珀（比 DANGER 更黄、更暖）。 */
    public static final int LINK_AMBER = 0xFFD4941D;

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
    /**
     * 地图圆盘所在的平面。
     *
     * <p><b>任何必须"贴着地图"的装饰（主环、刻度、指北针）都必须用这个深度</b>。
     * 原因：界面是斜视的，深度会被投影成<b>屏幕上的纵向位移</b> ——
     * 30° 倾角、层次增益 18 时，z=2 就抬高 18 像素、z=4 抬高 37 像素，
     * 半径还会被放大 2.4%。看起来就像"装饰偏移了"。
     * 要厚度请用固定的 XY 偏移，别用深度差（见交接说明 §4.3）。
     */
    public static final float Z_MAP_PLANE = 0f;
    public static final float Z_SLOT_PLATE = 3f;
    public static final float Z_SLOT_FRONT = 5f;
    public static final float Z_BOTTOM_BTN = 6f;
    public static final float Z_PANEL = 10f;
    /**
     * 新闻卡所在的层深（比顶栏其余元素低）。
     *
     * <p>白弧 → 新闻卡的那束排线从弧带层（{@link #Z_SLOT_FRONT}）爬到这一层收尾，
     * 末端必须落在卡片的平面上才接得上；数值 6 只是"够低"，与 {@link #Z_BOTTOM_BTN} 同值纯属巧合。
     */
    public static final float Z_NEWS = 6f;
    /** 左列卡片的<b>背板（灰板）</b>：比正面低一层，形成厚度。 */
    public static final float Z_LEFT_BACK = 8f;
    /** 左列卡片的<b>正面</b>：和顶栏/底栏同级。 */
    public static final float Z_LEFT_FRONT = 10f;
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

    /** 细分割线。 */
    public static final int LINE_SOFT = 0x33FFFFFF;

    // ==================== 度量（设计空间像素） ====================

    /** 元文字（小号）设计尺寸。 */
    public static final float FONT_SMALL = 15f;
    /** 正文设计尺寸。 */
    public static final float FONT_BODY = 19f;
    /** 卡片标题设计尺寸。 */
    public static final float FONT_TITLE = 24f;
    /** 数字/数值设计尺寸。 */
    public static final float FONT_NUMBER = 34f;
}
