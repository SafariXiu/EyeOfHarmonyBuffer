package com.EyeOfHarmonyBuffer.client.hub.spec;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;

/**
 * 环形主按钮的规格：<b>只有数据，没有绘制逻辑</b>。
 *
 * <p>把十个散落的常量收成一个不可变对象后：
 * <ul>
 *   <li>整组换样式 = 换一个 spec 实例，不用改绘制代码</li>
 *   <li>以后可以从配置/JSON 生成，玩家能调按钮的大小与弧度</li>
 *   <li>绘制类只负责"按这份规格画"，职责单一</li>
 * </ul>
 */
public final class ArcButtonSpec {

    /** 外半径。 */
    public final float rOut;
    /** 内半径。 */
    public final float rIn;
    /** 角度范围（正下方 90° 为中点，角度顺时针增长）。 */
    public final float a0;
    public final float a1;
    /** 灰色底板相对上层的外扩量。 */
    public final float plateExpand;
    /** 中间缺口宽度（设计像素），内部换算成角度。 */
    public final float gapPx;
    /** 实心亮金的分界线：在文字下方多少、法线斜率（0 = 水平）。 */
    public final float cutBelow;
    public final float cutSlope;
    /** 外描边：与底板之间的空隙、线宽。 */
    public final float outlineGap;
    public final float outlineWidth;

    public ArcButtonSpec(float rOut, float rIn, float a0, float a1, float plateExpand, float gapPx, float cutBelow,
        float cutSlope, float outlineGap, float outlineWidth) {
        this.rOut = rOut;
        this.rIn = rIn;
        this.a0 = a0;
        this.a1 = a1;
        this.plateExpand = plateExpand;
        this.gapPx = gapPx;
        this.cutBelow = cutBelow;
        this.cutSlope = cutSlope;
        this.outlineGap = outlineGap;
        this.outlineWidth = outlineWidth;
    }

    /** 以当前设计为准的默认规格：外缘距地图内圈 18、环带厚 104、跨度 54°~126°。 */
    public static ArcButtonSpec defaults() {
        float rOut = HubLayout.RING_R - 18f;
        return new ArcButtonSpec(rOut, rOut - 104f, 54f, 126f, 4f, 20f, 14f, 0.30f, 7f, 4f);
    }
}
