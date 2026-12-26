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
    /**
     * ★ 2026-12-10（W-1）：**v2** —— 大气柱水汽 W 变成预报量（`AtmosWater`），
     * 降水/蒸发由 W 驱动。这改变了同一个 x 给出的世界 ⟹ 版本必须变，否则缓存会静默命中旧解。
     * v1 = W 为诊断量（历史）。
     */
    public static final int VERSION = 2;

    /** 极点边界条件：v1 §3 裁决的 C 方案（通道宽度 cos²λ，极线归零）。 */
    public static final String POLE_BC = "C:cos2";

    /** 面积的换算规则：v1 §13。世界没有面积，全球量按"每单位 x、一个 Z 周期"计。 */
    public static final String AREA_RULE = "per-unit-x-over-Z";

    // ------------------------------------------------------------------
    // 冰的物理开关 —— **世界设定**（2026-12-07 裁决：物理上有的就要）
    // ------------------------------------------------------------------

    /** Phase-2 冰：ITD/FSD/雪/融池按子步处理（`AdvectionDiffusionSolver.phase2SurfaceStep`）。 */
    public static final boolean ICE_PHASE2 = true;
    /** 雪：降水相态为雪时在冰上累积，并从淡水通量里扣除。 */
    public static final boolean ICE_SNOW = true;
    /** 融池（CESM 参数化）。 */
    public static final boolean ICE_MELT_POND = true;
    /** 冰状态 V2：冰密集度是预报量（`transportIce` 的前提）。 */
    public static final boolean ICE_STATE_V2 = true;
    /** ITD 热力重映射：冰增厚/融化后在厚度档之间搬体积（ITD 的标准做法；不开则多档只是摆设）。 */
    public static final boolean ICE_ITD_REMAP = true;
    /** ITD 机械辐聚（ridging）。需要冰漂移**辐聚**才触发 ⟹ 先验证漂移场再开。 */
    /**
     * ITD 层的机械辐聚。
     *
     * <p>★ 2026-12-07（读完 transportIce 后裁决）：**恒为 false**。
     * 脊化（面积开阖、体积保留、厚度上升）已经由 {@code transportIce} 的三连面积闭合实现，
     * 在 ITD 层再做一遍就是同一份物理算两遍：要么面积扣两次，要么体积堆两次，两者都破坏守恒。
     * ITD 只负责多档容器与档间重映射（{@link #ICE_ITD_REMAP}）。
     */
    public static final boolean ICE_RIDGING = false;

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
        // 冰的物理开关属于世界定义：换组合 = 换世界 ⟹ 缓存必须失效。
        h = mix(h, ICE_PHASE2 ? 1 : 0);
        h = mix(h, ICE_SNOW ? 1 : 0);
        h = mix(h, ICE_MELT_POND ? 1 : 0);
        h = mix(h, ICE_STATE_V2 ? 1 : 0);
        h = mix(h, ICE_ITD_REMAP ? 1 : 0);
        h = mix(h, ICE_RIDGING ? 1 : 0);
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

    // ==================================================================
    // 访问模式（2026-12-07）：P = 程序化采样，S = 求解求值
    // ==================================================================

    /**
     * 当前是否处于**求解求值**模式。
     *
     * <p><b>为什么必须有这个开关</b>：本仓的缓存（61 个 ThreadLocal + 152 个可变静态 + 实例缓存）
     * 是按"程序化采样"设计的——同一个 `(x,z)` 的答案永不改变。但 `M(x)` 是**求解求值**：
     * 同一个 `(x,z)` 的答案**随状态 x 改变**。两种模式共用一份缓存 ⟹ 缓存变成隐藏状态。
     *
     * <p>实测（2026-12-07）：小网格两次 `M` 逐位相同；大网格温启动差 1e-8；
     * **任何清理都让差异恶化到 5.13～7868** ⟹ 不能靠清缓存修，只能靠**旁路**。
     *
     * <p>纪律：`if (World.inSolve())` 的缓存**不读也不写**，但也不清空——
     * 清空会破坏一次性初始化（已实测），旁路不会。
     */
    // Scope belongs to the calling thread. Nested annual maps must not end the outer solve.
    private static final ThreadLocal<Integer> SOLVE_DEPTH = new ThreadLocal<>();

    public static boolean inSolve() { return SOLVE_DEPTH.get() != null; }

    public static void beginSolve() {
        Integer depth = SOLVE_DEPTH.get();
        SOLVE_DEPTH.set(depth == null ? 1 : depth + 1);
    }

    public static void endSolve() {
        Integer depth = SOLVE_DEPTH.get();
        if (depth == null) throw new IllegalStateException("unbalanced solve scope");
        if (depth == 1) SOLVE_DEPTH.remove();
        else SOLVE_DEPTH.set(depth - 1);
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
