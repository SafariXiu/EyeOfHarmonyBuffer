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
    /** MOD 名的纵坐标（水平居中于圆盘）。 */
    public final float logoY;
    public final float logoSize;
    public final float logoSubSize;

    public BottomBarSpec(float playerX, float playerTopGap, float playerW, float playerH, float avatarSize,
        float statusX, float statusY, float statusW, float statusH, float logoY, float logoSize, float logoSubSize) {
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
    }

    public static BottomBarSpec defaults() {
        return new BottomBarSpec(120f, -10f, 470f, 118f, 61f, 364f, 854f, 500f, 50f, 1042f, 26f, 10f);
    }
}
