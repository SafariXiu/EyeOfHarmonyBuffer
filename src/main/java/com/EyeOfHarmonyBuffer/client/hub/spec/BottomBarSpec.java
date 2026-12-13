package com.EyeOfHarmonyBuffer.client.hub.spec;

/**
 * 底部栏的规格：玩家卡、状态行、MOD 名。
 *
 * <p>这些都在底栏上沿（{@code HubLayout.BOTTOM_BAR_Y}）下方，x 是左锚定的，
 * 所以存"距左边多少"，由布局层统一加 {@code SHIFT_X}。
 */
public final class BottomBarSpec {

    /** 玩家卡：左边距、上边距（相对底栏）、尺寸。 */
    public final float playerX;
    public final float playerTopGap;
    public final float playerW;
    public final float playerH;
    /** 头像框边长。 */
    public final float avatarSize;
    /** 状态行：左边距、纵坐标、尺寸。 */
    public final float statusX;
    public final float statusY;
    public final float statusW;
    public final float statusH;
    /** MOD 名主行（EYE OF HARMONY）的上沿纵坐标。 */
    public final float logoY;
    public final float logoSize;
    public final float logoSubSize;
    /**
     * 副行（BUFFER）相对主行上沿再往下多少。
     *
     * <p>不是行距也不是基线距，是"两行文字各自的<b>顶部</b>之差"。当前值配合 26/10 的字号，
     * 使两行<b>墨迹净距 ≈ 9.2 设计像素</b>（实测：主行墨迹底 ≈ logoY+24.9，副行墨迹顶 ≈ logoY+34.1）。
     * 原来这个数是写死在绘制代码里的 26，净距只有 3.2 —— 副行像贴着主行底边。
     *
     * <p>不能靠"把副行再往下推"来解决：副行墨迹底 = {@code logoY + logoSubDy + 9.58}，
     * 画布高 1080，超出就<b>被屏幕底边切掉</b>（原来 logoY=1042 时副行底已到 1077.6，
     * 只剩 2.4 的余量）。所以<b>要加间距必须同时把 {@link #logoY} 往上调</b>：
     * 这两行现在是 1034 / 32，副行底 1075.6、离画布底 4.4。
     */
    public final float logoSubDy;

    public BottomBarSpec(float playerX, float playerTopGap, float playerW, float playerH, float avatarSize,
        float statusX, float statusY, float statusW, float statusH, float logoY, float logoSize, float logoSubSize,
        float logoSubDy) {
        this.playerX = playerX;
        this.playerTopGap = playerTopGap;
        this.playerW = playerW;
        this.playerH = playerH;
        this.avatarSize = avatarSize;
        this.statusX = statusX;
        this.statusY = statusY;
        this.statusW = statusW;
        this.statusH = statusH;
        this.logoY = logoY;
        this.logoSize = logoSize;
        this.logoSubSize = logoSubSize;
        this.logoSubDy = logoSubDy;
    }

    public static BottomBarSpec defaults() {
        // logo：整块上移到 1034（原本 1042 时副行离画布底边只剩 2.4，再往下推就切）；
        // logoSubDy 32 让两行墨迹净距从 3.2 变成 9.2，字号一个没动（仍是上大下小 26 : 10）。
        return new BottomBarSpec(120f, -10f, 470f, 118f, 61f, 364f, 854f, 500f, 50f, 1034f, 26f, 10f, 32f);
    }
}
