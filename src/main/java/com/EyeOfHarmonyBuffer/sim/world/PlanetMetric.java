package com.EyeOfHarmonyBuffer.sim.world;

/**
 * 行星度量 —— 全仓「口径」的唯一来源。
 *
 * <p>为什么要有这个类（2026-11-03 审计）：同一个世界出现了多个周长。
 * 大气/降水/陆地分析按 40,000 km；而 3D 海洋的 {@code OceanGrid.WIDTH_M} 是 80,000 km
 * （MITgcm 80k 实验遗留：{@code delX=144*555555.5556}），并且全域没有 cos(lat) 面积权重。
 * 本类把【半径 / 周长 / 面积 / 网格单元真实面积】收成一处，消费者只允许引用这里。
 *
 * <p>数值全部由 {@link WorldContract} 派生，<b>不新造任何常数</b>：
 * <pre>
 *   MAX_D       = 10,000,000 m        极到赤道
 *   R_EFF       = MAX_D / (pi/2)      = 6,366,197.7 m
 *   CIRC        = 4 * MAX_D           = 40,000,000 m   （= Z_CYCLE = 2*pi*R，浮点上逐位相等）
 *
 * <p>★ 2026-12-07（世界定义 v1 §13）：**本类不给"行星面积"。**
 * 世界在 X 上无限 ⟹ ∫dA 发散，不存在总面积。能定义的只有：
 * <ul>
 *   <li>纬向周期 {@code Z = 4*MAX_D}（一个 z 周期的长度）—— 常量 {@link #CIRCUMFERENCE_M}；</li>
 *   <li>窗口面积 {@code W * Z} —— 只对给定的窗口 W 有意义，由网格自己报告，不是世界常量。</li>
 * </ul>
 * "全球平均" 一律定义为**一个 z 周期上的均值** {@code (1/Z)∫_0^Z f dz}；
 * "总量" 一律是**每单位 x 长度**的量。禁止任何以 {@code 4*pi*R^2} 为分母的行星平均。
 * （原 {@code AREA_M2} / {@code circumferenceAt} / {@code cellAreaM2} 已删除：零消费者，
 *   且它们编码的正是"球面有面积"这个在 v1 里不成立的假设。）
 * </pre>
 *
 * <p>⚠ 关于「无限世界」：X 无限、无周期（见 {@link WorldContract}）。任何周期箱都是
 * <b>模型边界</b>，不参与本类的定义；跨了几圈要在使用处显式写出（例如
 * {@code OceanGrid.WIDTH_LAPS}），不得再用 80_000_000 这种字面量。
 *
 * <p>口径自检：{@link #circumferenceDrift()} 必须 ≈ 0；探针 {@code NMETRIC} 会检查
 * 各消费者（OceanGrid / LandContract / 大气的 2*pi*R 表达式）是否与本类一致。
 */
public final class PlanetMetric {

    private PlanetMetric() {}

    /** 有效行星半径（m）= MAX_D/(pi/2) = 6,366,197.7。 */
    public static final double RADIUS_M = WorldContract.R_EFF;

    /** 赤道周长（m）= 整条子午圈 = 4*MAX_D = 2*pi*R = 40,000,000。 */
    public static final double CIRCUMFERENCE_M = WorldContract.Z_CYCLE;

    /** 2*pi*R 与 CIRC 的相对差。定义正确时应 ≈ 0（浮点量级 1e-16）。 */
    public static double circumferenceDrift() {
        return Math.abs(2.0 * Math.PI * RADIUS_M - CIRCUMFERENCE_M) / CIRCUMFERENCE_M;
    }
}