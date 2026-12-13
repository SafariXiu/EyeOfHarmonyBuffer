package com.EyeOfHarmonyBuffer.client.hub.theme;

/**
 * 界面的<b>深度</b>常量（设计空间的 z，0 = 地图平面）。
 *
 * <h3>这个类只负责"远近"，不负责"先后"</h3>
 * 深度进投影，于是决定三件事：屏幕上被抬高多少、被放大多少、随视角摆动（视差）多厉害。
 * 它<b>完全不参与遮挡</b> —— 这个界面没有深度缓冲，谁盖住谁只由<b>提交顺序</b>决定
 * （顺序常量见 {@code HubOrder}）。
 *
 * <p>换句话：想让它"浮起来"就改这里，想让它"画在前面"就改 {@code HubOrder} / 代码顺序。
 * 这两件事以前共用一个 {@code z}，是"改深度结果遮挡变了"这类问题的根源。
 *
 * <h3>凹槽深度</h3>
 * 同一个元件内部可以有不同的深度，这是有意的设计，不是层级：
 * 卡片的灰板（{@link #LEFT_BACK}）比正面（{@link #LEFT_FRONT}）低一层，形成"厚度"。
 */
public final class HubDepth {

    private HubDepth() {}

    /**
     * 地图圆盘所在的平面。
     *
     * <p><b>任何必须"贴着地图"的装饰（主环、刻度、指北针）都必须用这个深度</b>。
     * 原因：界面是斜视的，深度会被投影成<b>屏幕上的纵向位移</b> ——
     * 倾角 20°、深度增益 22 时，深度 2 就抬高约 16 像素、深度 4 抬高约 32 像素，
     * 半径还会被放大 2%。看起来就像"装饰偏移了"。
     * 要厚度请用固定的 XY 偏移，别用深度差（见交接说明 §4.3）。
     */
    public static final float MAP_PLANE = 0f;

    public static final float SLOT_PLATE = 3f;
    public static final float SLOT_FRONT = 5f;
    public static final float BOTTOM_BTN = 6f;
    /** 新闻卡所在的深度（比顶栏其余元素低）。 */
    public static final float NEWS = 6f;
    /** 左列卡片的<b>背板（灰板）</b>：比正面低一层，形成厚度。 */
    public static final float LEFT_BACK = 8f;
    public static final float PANEL = 10f;
    /** 左列卡片的<b>正面</b>：和顶栏/底栏同级。 */
    public static final float LEFT_FRONT = 10f;
    /** 浮空层：货币 + 体力。真的浮在更前面（更大的透视、更大的视差）。 */
    public static final float FLOAT = 14f;
}
