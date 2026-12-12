package com.EyeOfHarmonyBuffer.client.hub.spec;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;

/**
 * 环形主按钮的规格。
 *
 * <p>形状定义：<b>圆环被一条水平弦切掉上半部分，再在正中竖切一刀，取左右两半</b>。
 * 因此每条边界是四段：
 * <ol>
 *   <li>上边 —— 水平弦（直线）</li>
 *   <li>内圆弧 —— 弦与内圆的交点往下弯到中缝</li>
 *   <li>中缝 —— 竖直线</li>
 *   <li>外圆弧 —— 与地图<b>同心</b>的外圆，扫回弦与外圆的交点（尖角）</li>
 * </ol>
 */
public final class ArcButtonSpec {

    /** 外半径（与地图同心，所以外弧的弧度自动和地图一致）。 */
    public final float rOut;
    /** 内半径：决定"中缝"的长度，也就是按钮的厚度。 */
    public final float rIn;
    /** 水平弦的起始角（度）。角度越小，弦越高、按钮越短。左按钮取 90~180 之间。 */
    public final float startDeg;
    /** 中缝宽度。 */
    public final float gapPx;
    /**
     * 上边从"远端"算起，走到这个比例处开始往下弯（0.7 = 70%）。
     * 弯过去的形状是一条四分之一椭圆：起点水平、终点竖直。
     */
    public final float dipStart;
    /** 内端下沉的比例：相对按钮的水平长度（0.1 = 10%）。 */
    public final float dipDepth;
    /** 灰色侧面：相对本体外扩多少、往下平移多少。 */
    public final float sideExpand;
    public final float sideDy;
    /**
     * 半透明 / 不透明黄的分界线：<b>水平</b>，且<b>从底边往上量</b>。
     *
     * <p>底部 {@code solidRatio} 这一截是不透明亮金，往上都是半透明。
     * {@code solidOffset} 是对这条线的微调（正数 = 往上收）。
     */
    public final float solidRatio;
    public final float solidOffset;
    /** 本体外描边：与本体之间的空隙、线宽。 */
    public final float outlineGap;
    public final float outlineWidth;
    /** 灰板描边的空隙：单独可调，不跟本体共用。 */
    public final float sideOutlineGap;
    /** 内容排版：图标边长、文字字号、图标与文字的间距、内容锚点在长度上的比例。 */
    public final float iconSize;
    public final float textSize;
    public final float contentGap;
    public final float contentAnchor;

    public ArcButtonSpec(float rOut, float rIn, float startDeg, float gapPx, float dipStart, float dipDepth,
        float sideExpand, float sideDy, float solidRatio, float solidOffset, float outlineGap, float outlineWidth,
        float sideOutlineGap, float iconSize, float textSize, float contentGap, float contentAnchor) {
        this.dipStart = dipStart;
        this.dipDepth = dipDepth;
        this.rOut = rOut;
        this.rIn = rIn;
        this.startDeg = startDeg;
        this.gapPx = gapPx;
        this.sideExpand = sideExpand;
        this.sideDy = sideDy;
        this.solidRatio = solidRatio;
        this.solidOffset = solidOffset;
        this.outlineGap = outlineGap;
        this.outlineWidth = outlineWidth;
        this.sideOutlineGap = sideOutlineGap;
        this.iconSize = iconSize;
        this.textSize = textSize;
        this.contentGap = contentGap;
        this.contentAnchor = contentAnchor;
    }

    /**
     * 默认：外半径 = 地图半径 - 18（外面留一圈呼吸），内半径 290（厚度 196），
     * 弦在 165°。
     *
     * <p>165° 是有讲究的：弦到圆心的垂直距离 = R·sin(165°) ≈ 126，
     * 小于内半径 290，所以弦会"落进"内圆 —— 上边先是一段直的，
     * 之后接上内圆弧往下弯，这正是参考图里那道弧。
     */
    public static ArcButtonSpec defaults() {
        // sideExpand 必须够大，灰板才露得出来；它的描边才能和本体那圈错开。
        return new ArcButtonSpec(HubLayout.RING_R - 18f, 290f, 135f, 20f, 0.80f, 0.05f, 4f, 6f, 0.30f, 0f,
            7f, 4f, 7f, 38f, 26f, 18f, 0.55f);
    }
}
