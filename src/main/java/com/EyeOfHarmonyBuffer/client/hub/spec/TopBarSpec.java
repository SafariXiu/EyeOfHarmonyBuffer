package com.EyeOfHarmonyBuffer.client.hub.spec;

/**
 * 顶部栏的规格：三个图标键、两种货币、体力条、新闻卡的位置与尺寸。
 *
 * <p>新闻卡与关闭键是<b>右锚定</b>（贴右边缘），其余是左锚定的固定间距 ——
 * 所以这里存的是"距左边多少""距右边多少"，而不是绝对坐标。
 */
public final class TopBarSpec {

    /** 图标键：起点、间距、纵向位置、命中半径、图标尺寸（已无外环）。 */
    public final float iconX0;
    public final float iconStep;
    public final float iconY;
    public final float iconHit;
    public final float iconGlyph;
    /** 货币栏：两个的起点、纵向位置、宽度、高度。 */
    /** 货币：纵向位置 + 命中高度（横向由文字宽度实时决定，见 HubTopBar.drawCurrencies）。 */
    public final float curY;
    public final float curH;
    /** 体力条。 */
    public final float staX;
    public final float staY;
    public final float staW;
    /** 体力条高度：和状态条（{@code BottomBarSpec.statusH}）一致。 */
    public final float staH;
    public final float staRatio;
    /** 新闻卡：距右边缘、上边、尺寸。 */
    public final float newsRight;
    public final float newsY;
    public final float newsW;
    public final float newsH;

    public TopBarSpec(float iconX0, float iconStep, float iconY, float iconHit, float iconGlyph, float curY,
        float curH, float staX, float staY, float staW, float staH, float staRatio,
        float newsRight, float newsY, float newsW, float newsH) {
        this.iconX0 = iconX0;
        this.iconStep = iconStep;
        this.iconY = iconY;
        this.iconHit = iconHit;
        this.iconGlyph = iconGlyph;
        this.curY = curY;
        this.curH = curH;
        this.staX = staX;
        this.staY = staY;
        this.staW = staW;
        this.staH = staH;
        this.staRatio = staRatio;
        this.newsRight = newsRight;
        this.newsY = newsY;
        this.newsW = newsW;
        this.newsH = newsH;
    }

    public static TopBarSpec defaults() {
        // 货币 / 体力：全部以<b>地图圆盘</b>为参照，用圆参数推，不写死坐标。
        float cx = com.EyeOfHarmonyBuffer.client.hub.HubLayout.RING_CX;
        float cy = com.EyeOfHarmonyBuffer.client.hub.HubLayout.RING_CY;
        float r = com.EyeOfHarmonyBuffer.client.hub.HubLayout.RING_R;
        float curH = 40f;
        // 两个货币：以竖直中轴（Y 轴）镜像贴在中轴两侧，两块"靠近的边"相隔 20px；
        // y 取地图半径中点。锚点是各自靠中轴的那条边。
        float curY = 100f;
        // 体力条：第二象限 45° 方向、圆盘边缘那一点作为胶囊中心 → 斜压在左上角
        float staW = 250f;
        float staH = 50f;
        float diag = r * 0.70710678f;
        float staX = cx - diag - staW * 0.5f;
        float staY = cy - diag - staH * 0.5f;
        return new TopBarSpec(250f, 128f, 116f, 78f, 78f, curY, curH, staX, staY, staW, staH, 0.52f,
            com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_RIGHT, com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_TOP,
            com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_W, com.EyeOfHarmonyBuffer.client.hub.HubLayout.NEWS_H);
    }
}
