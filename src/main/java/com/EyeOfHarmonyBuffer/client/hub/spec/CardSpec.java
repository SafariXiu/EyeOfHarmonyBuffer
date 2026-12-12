package com.EyeOfHarmonyBuffer.client.hub.spec;

/**
 * 卡片的构造规格。<b>不再逐层描述几何</b>，只描述"从面板派生出去的几层"：
 *
 * <pre>
 *   面板           形状本身
 *   侧面           形状外扩 sideExpand、平移 sideDx/sideDy
 *   空隙           形状外扩 ringGap
 *   描边           中线在形状外扩 ringGap + ringThickness/2 处，宽 ringThickness
 * </pre>
 *
 * 左右两列共用同一份规格，形状不同而已（圆角矩形 / 贴弧四边形）。
 */
public final class CardSpec {

    /** 面板圆角（右列用；左列是四边形，忽略）。 */
    public final float radius;
    /** 面板到外侧描边的空隙。 */
    public final float ringGap;
    public final float ringThickness;
    /** 面板自身边缘的细边宽度（贴着边界画，不同于外侧那圈分离的描边）。 */
    public final float borderWidth;
    /** 侧面（灰板）相对面板的外扩与平移。 */
    public final float sideExpand;
    public final float sideDx;
    public final float sideDy;
    /** 图标边长占比、图标与文字的相对纵向位置。 */
    public final float iconRatio;
    public final float iconYRatio;
    public final float labelYRatio;
    /** 左列图标尺寸。 */
    public final float huggedIconSize;

    public CardSpec(float radius, float ringGap, float ringThickness, float borderWidth, float sideExpand, float sideDx,
        float sideDy, float iconRatio, float iconYRatio, float labelYRatio, float huggedIconSize) {
        this.radius = radius;
        this.ringGap = ringGap;
        this.ringThickness = ringThickness;
        this.borderWidth = borderWidth;
        this.sideExpand = sideExpand;
        this.sideDx = sideDx;
        this.sideDy = sideDy;
        this.iconRatio = iconRatio;
        this.iconYRatio = iconYRatio;
        this.labelYRatio = labelYRatio;
        this.huggedIconSize = huggedIconSize;
    }

    public static CardSpec defaults() {
        return new CardSpec(12f, 7f, 4f, 1.5f, 2f, 0f, 10f, 0.30f, 0.33f, 0.62f, 46f);
    }
}
