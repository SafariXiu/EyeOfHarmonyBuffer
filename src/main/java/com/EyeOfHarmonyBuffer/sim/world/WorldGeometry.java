package com.EyeOfHarmonyBuffer.sim.world;

/**
 * 2026-12-07（用户裁决）：<b>世界的几何是「无限折叠平面」，不是球。</b>
 *
 * <p>裁决原文要点：<b>无限世界不可能有"极点这个点"，极点是 Z 上的一条线</b>（否则极圈/赤道的关系无法处理）；
 * <b>X 无限、无周期</b>。
 *
 * <p>由此推出的唯一几何口径：
 * <ul>
 *   <li>面积/散度/泊松算子/纬向平均 ⟹ <b>均匀度量</b>（1 格 = 1 m × 1 m，<b>没有</b> `cos(lat)` 权重）；</li>
 *   <li>`cos(lat)` 与 `sin(lat)` 只保留在<b>物理</b>里：太阳高度、`f = 2Ω sinφ`、`β = 2Ω cosφ / R`；</li>
 *   <li>极点不再有度量奇点 ⟹ `max(1e-6, cos)` 一类极区钳位应当消失。</li>
 * </ul>
 *
 * <p>★ A3-④：物理只有一条路。本常量是<b>编译期唯一开关</b>，不允许按模块各开各的
 * （2026-12-07 P0 审计发现四处选择器有三种默认值，正是这样坏掉的）。
 * 旧值保留在 <code>!PLANE</code> 分支仅供回退取证；生产不得把它改回去。
 */
public final class WorldGeometry {

    /** true = 无限折叠平面（当前裁决）；false = 历史球面（**仅回退取证**）。 */
    public static final boolean PLANE = true;

    /**
     * 纬向长度（m）：平面世界里 X 方向的**窗口宽度**（= Z_CYCLE = 40,000 km，WIDTH_LAPS=1），
     * 与纬度**无关**。历史球面里同一个量是 `2πR·cosφ`。
     */
    public static final double ZONAL_LENGTH_M = WorldContract.Z_CYCLE;

    /**
     * 面积/纬向长度权重：平面 ⟹ **1.0**（均匀）；球面 ⟹ `cos(latRad)`。
     *
     * <p>所有**几何**用途（面积、散度、泊松、纬向平均、1-D 纬度模型的面积元）都必须走这里；
     * **物理**里的 `cos φ`（太阳高度、β）直接算，不经本入口。
     */
    public static double areaWeight(double latRad) {
        return PLANE ? 1.0 : Math.cos(latRad);
    }

    /** 1-D 纬度模型里的纬向长度：平面 ⟹ 常数窗口宽；球面 ⟹ `2πR·cosφ`。 */
    public static double zonalLength(double radiusM, double latRad) {
        return PLANE ? ZONAL_LENGTH_M : 2.0 * Math.PI * radiusM * Math.cos(latRad);
    }

    private WorldGeometry() { }
}
