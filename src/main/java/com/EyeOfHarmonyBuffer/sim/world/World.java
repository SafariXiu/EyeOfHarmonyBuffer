package com.EyeOfHarmonyBuffer.sim.world;

import com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanGrid;

/**
 * 「无限世界」的唯一工厂与版本标签（世界定义 v1）。
 *
 * <p><b>为什么有这个类</b>：2026-12-07 之前，世界有四个网格构造器、三个面积、两个度量，
 * 没有任何一处能回答"这个数字属于哪个世界"。定义写在文档里，但代码可以绕过它。
 * 本类把两件事变成不可绕过：
 * <ol>
 *   <li><b>唯一的网格入口</b>：生产代码只准调用 {@link #grid} / {@link #tile}；
 *       直接调 {@code OceanGrid.fullCycle/patch} 会被 {@code WORLDLINT} 判红。</li>
 *   <li><b>版本标签</b>：{@link #tag()} 由定义量算出的 hash 组成，
 *       任何探针/门的输出第一行打印它；缓存键与缓存文件名也纳入它。</li>
 * </ol>
 *
 * <p><b>什么时候必须改 {@link #VERSION}</b>：任何改变"解"的世界定义变动——
 * 空间拓扑、度量、极点边界、辐照形式、自由参数取值。只改文档注释不用改。
 */
public final class World {

    private World() {}

    /** 世界定义版本。改任何会改变解的定义 ⟹ 必须 +1，并与SOLVER_VERSION一起看。 */
    public static final int VERSION = 1;

    /** 极点边界条件：v1 §3 裁决的 C 方案（通道宽度 cos²λ，极线归零）。 */
    public static final String POLE_BC = "C:cos2";

    /** 面积的换算规则：v1 §13。世界没有面积，全球量按"每单位 x、一个 Z 周期"计。 */
    public static final String AREA_RULE = "per-unit-x-over-Z";

    /**
     * 世界定义的指纹：把"决定解"的量全部折进一个 64 位数。
     * 同 hash ⟹ 同一个世界，数字可比；不同 hash ⟹ 不可比，无论名字多像。
     */
    public static long hash() {
        long h = 1469598103934665603L;               // FNV-1a offset
        h = mix(h, VERSION);
        h = mix(h, WorldContract.Z_CYCLE);
        h = mix(h, WorldContract.MAX_D);
        h = mix(h, Double.doubleToLongBits(WorldContract.OMEGA));
        h = mix(h, Double.doubleToLongBits(WorldContract.S0_TSI));
        h = mix(h, Double.doubleToLongBits(WorldContract.OBLIQUITY));
        h = mix(h, POLE_BC.hashCode());
        h = mix(h, AREA_RULE.hashCode());
        return h;
    }

    private static long mix(long h, long v) {
        h ^= v;
        h *= 1099511628211L;                          // FNV-1a prime
        return h;
    }

    /** 一行版本标签。所有探针/门输出的第一行必须是它。 */
    public static String tag() {
        return String.format(java.util.Locale.ROOT,
                "WORLD v%d hash=%016x poleBC=%s area=%s", VERSION, hash(), POLE_BC, AREA_RULE);
    }

    public static void printTag() {
        System.out.println(tag());
        System.out.flush();
    }

    /**
     * 世界网格（一整圈 40,000 km，z 周期，guard row 接缝）。
     * <p>@param x0M 窗口沿 X 的起点（世界 X 无限，任意实数）。
     */
    public static OceanGrid grid(int worldSeed, int cellM, double x0M) {
        return OceanGrid.fullCycle(worldSeed, cellM, x0M);
    }

    /** L1 tile：无限 X 上的一个窗口（不折 x、不跨 z 周期）。 */
    public static OceanGrid tile(int worldSeed, int cellM, int x0, int z0,
                                 int nx, int ny, double widthM, double heightM) {
        return OceanGrid.patch(worldSeed, cellM, x0, z0, nx, ny, widthM, heightM);
    }

    /** L1 tile（开放 y 端）：两端留 ghost 行，由父场/海绵定值，而不是设墙。 */
    public static OceanGrid tile(int worldSeed, int cellM, int x0, int z0,
                                 int nx, int ny, double widthM, double heightM, boolean openY) {
        return OceanGrid.patch(worldSeed, cellM, x0, z0, nx, ny, widthM, heightM, openY);
    }
}
