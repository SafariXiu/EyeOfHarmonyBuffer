package com.EyeOfHarmonyBuffer.client.hub.scene;

/**
 * 图层的<b>提交顺序</b>（越小越先画 = 越靠后）。
 *
 * <h3>这个类只负责"先后"，不负责"远近"</h3>
 * 这个界面没有深度缓冲，遮挡<b>完全</b>由"画的先后"决定。以前顺序是从
 * {@code HubTheme.Z_*}（投影深度）排出来的，于是"调一下浮多高"会意外改掉遮挡关系；
 * 现在两者分开：顺序看这里，远近看 {@code HubDepth}。
 *
 * <p>不变量：场景按 order <b>升序</b>提交；层内（多个 part）也按 order 升序。
 * 违反它会让"远的盖住近的"，调试期可由 {@code -Deohb.hub.drawOrder=true} 自动抓。
 *
 * <h3>改顺序的规矩</h3>
 * 这里的值是<b>唯一的</b>顺序真相，和 {@code HubScreen} 里的注册顺序无关
 * （注册顺序只影响同 order 时的稳定性）。插入新图层请取相邻两个值之间的整数，
 * 留出空档（10 / 20 / 30…），避免下次又要重排一堆数字。
 */
public final class HubOrder {

    private HubOrder() {}

    /** 地图两侧的弧带（并且是地图圆盘之后的第一层）。 */
    public static final int MAP_ARCS = 10;
    /** 右侧格子列。 */
    public static final int RIGHT = 20;
    /** 底部两颗环形主按钮。 */
    public static final int BUTTONS = 30;
    /** 左侧四张大卡。 */
    public static final int LEFT = 40;
    /** 顶栏（新闻卡 → 面板元素 → 浮空层，见 {@code HubTopBar} 的三个 part）。 */
    public static final int TOP = 50;
    /** 底栏（玩家卡、电源键、状态行、MOD 名）。 */
    public static final int BOTTOM = 60;
}
