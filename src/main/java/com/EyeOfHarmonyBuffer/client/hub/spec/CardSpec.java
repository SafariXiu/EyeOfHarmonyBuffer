package com.EyeOfHarmonyBuffer.client.hub.spec;

import com.EyeOfHarmonyBuffer.client.hub.theme.HubMaterial;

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
    /** 文字字号（随卡片尺寸缩放，不再写死主题字号）。 */
    public final float labelSize;
    /** 正面的程序化材质（右列细网格 / 左列等高线）。 */
    public final HubMaterial material;

    public CardSpec(float radius, float ringGap, float ringThickness, float borderWidth, float sideExpand, float sideDx,
        float sideDy, float iconRatio, float iconYRatio, float labelYRatio, float huggedIconSize, float labelSize,
        HubMaterial material) {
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
        this.labelSize = labelSize;
        this.material = material;
    }

    /** 派生一份只换材质的规格（其余参数不变）。 */
    public CardSpec withMaterial(HubMaterial m) {
        return new CardSpec(radius, ringGap, ringThickness, borderWidth, sideExpand, sideDx, sideDy, iconRatio,
            iconYRatio, labelYRatio, huggedIconSize, labelSize, m);
    }

    /** 左列（大卡片）。 */
    public static CardSpec defaults() {
        return new CardSpec(12f, 7f, 4f, 1.5f, 2f, 0f, 10f, 0.30f, 0.33f, 0.62f, 46f, 24f, HubMaterial.CONTOUR);
    }

    /**
     * 右列。格子从 168 缩到 130，但<b>图标中心与字号按原绝对尺寸折算</b>：
     * <ul>
     *   <li>图标中心距卡顶：原 168 × 0.33 ≈ 55.4，现 55.4 / 130 ≈ <b>0.426</b>（落在 {@code iconYRatio}）；</li>
     *   <li>字号：仍是 19（{@link #labelSize}）；</li>
     *   <li>圆角：10（130 的格子看起来正合适）。</li>
     * </ul>
     *
     * <p>注意图标<b>尺寸</b>仍按 {@code iconRatio = 0.30} 走，即 130 × 0.30 = 39，
     * 比 168 时的 50.4 小一号。若要恢复原尺寸，iconRatio 应取 50.4 / 130 ≈ 0.388。
     */
    public static CardSpec rightColumn() {
        return new CardSpec(10f, 7f, 4f, 1.5f, 2f, 0f, 10f, 0.30f, 0.426f, 0.62f, 46f, 19f, HubMaterial.GRID);
    }
}
