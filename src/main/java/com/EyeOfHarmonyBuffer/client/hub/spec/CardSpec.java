package com.EyeOfHarmonyBuffer.client.hub.spec;

/**
 * 卡片的几何规格：圆角、描边、底板外扩、图标与文字的相对位置。
 *
 * <p>两种形态共用一份规格，但取用的字段不同：
 * <ul>
 *   <li><b>右列</b>用 {@code radius / ringGap / ringThickness / plateExpand}</li>
 *   <li><b>左列</b>用 {@code huggedPlateExpand / huggedInset}</li>
 * </ul>
 */
public final class CardSpec {

    // 右列：圆角方形
    public final float radius;
    /** 描边距本体多远。 */
    public final float ringGap;
    public final float ringThickness;
    /** 底层灰板相对上层的外扩量。 */
    public final float plateExpand;
    /** 图标边长占比、图标与文字的相对纵向位置。 */
    public final float iconRatio;
    public final float iconYRatio;
    public final float labelYRatio;

    // 左列：贴弧四边形
    public final float huggedPlateExpand;
    public final float huggedInset;
    public final float huggedIconSize;

    public CardSpec(float radius, float ringGap, float ringThickness, float plateExpand, float iconRatio,
        float iconYRatio, float labelYRatio, float huggedPlateExpand, float huggedInset, float huggedIconSize) {
        this.radius = radius;
        this.ringGap = ringGap;
        this.ringThickness = ringThickness;
        this.plateExpand = plateExpand;
        this.iconRatio = iconRatio;
        this.iconYRatio = iconYRatio;
        this.labelYRatio = labelYRatio;
        this.huggedPlateExpand = huggedPlateExpand;
        this.huggedInset = huggedInset;
        this.huggedIconSize = huggedIconSize;
    }

    public static CardSpec defaults() {
        return new CardSpec(12f, 7f, 4f, 1.5f, 0.30f, 0.33f, 0.62f, 2f, 3f, 46f);
    }
}
