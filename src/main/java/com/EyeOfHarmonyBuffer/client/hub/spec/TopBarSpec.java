package com.EyeOfHarmonyBuffer.client.hub.spec;

/**
 * 顶部栏的规格：三个图标键、两种货币、体力条、新闻卡的位置与尺寸。
 *
 * <p>新闻卡与关闭键是<b>右锚定</b>（贴右边缘），其余是左锚定的固定间距 ——
 * 所以这里存的是"距左边多少""距右边多少"，而不是绝对坐标。
 */
public final class TopBarSpec {

    /** 图标键：起点、间距、纵向位置、命中半径、环与图标的尺寸。 */
    public final float iconX0;
    public final float iconStep;
    public final float iconY;
    public final float iconHit;
    public final float iconRing;
    public final float iconRingInner;
    public final float iconGlyph;
    /** 货币栏：两个的起点、纵向位置、宽度、高度。 */
    public final float curX0;
    public final float curX1;
    public final float curY;
    public final float curW;
    public final float curH;
    /** 体力条。 */
    public final float staX;
    public final float staY;
    public final float staW;
    public final float staRatio;
    /** 新闻卡：距右边缘、上边、尺寸。 */
    public final float newsRight;
    public final float newsY;
    public final float newsW;
    public final float newsH;

    public TopBarSpec(float iconX0, float iconStep, float iconY, float iconHit, float iconRing, float iconRingInner,
        float iconGlyph, float curX0, float curX1, float curY, float curW, float curH, float staX, float staY,
        float staW, float staRatio, float newsRight, float newsY, float newsW, float newsH) {
        this.iconX0 = iconX0;
        this.iconStep = iconStep;
        this.iconY = iconY;
        this.iconHit = iconHit;
        this.iconRing = iconRing;
        this.iconRingInner = iconRingInner;
        this.iconGlyph = iconGlyph;
        this.curX0 = curX0;
        this.curX1 = curX1;
        this.curY = curY;
        this.curW = curW;
        this.curH = curH;
        this.staX = staX;
        this.staY = staY;
        this.staW = staW;
        this.staRatio = staRatio;
        this.newsRight = newsRight;
        this.newsY = newsY;
        this.newsW = newsW;
        this.newsH = newsH;
    }

    public static TopBarSpec defaults() {
        // 新闻卡：x 距右边缘、y、宽、高。
        // 位置按"左移 2/3 宽、下移 1/2 高"调过：500 + 380*2/3 ≈ 753，16 + 108/2 = 70
        return new TopBarSpec(300f, 88f, 46f, 30f, 28f, 25f, 26f, 790f, 1002f, 26f, 196f, 40f, 752f, 84f, 250f, 0.52f,
            com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_RIGHT, com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_TOP,
            com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_W, com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_H);
    }
}
