package com.EyeOfHarmonyBuffer.client.hub.theme;

/**
 * 卡面 / 按钮表面的<b>程序化材质</b>。
 *
 * <p>都在片元着色器里按局部坐标生成，不占顶点、不用纹理（见 {@code HubGlBatchShader}）。
 */
public enum HubMaterial {
    /** 无材质，纯色填充。 */
    NONE,
    /** 极淡的细网格：横竖等距，格距由 {@link HubTheme#CARD_GRID_CELL} 决定。 */
    GRID,
    /**
     * 等高线：同一个平滑标量场的等值线。
     *
     * <p>平行、互不相交是<b>数学上保证</b>的（等值线不能交叉），梯度大的地方自然变密、
     * 小的地斖变疏，偶尔出现闭合环——正是参考图里那种"地形等高线"的观感。
     */
    CONTOUR
}
