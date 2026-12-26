package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint;

/**
 * 3D 海洋内核共享的物理常数与两参数函数。
 *
 * <p>从 legacy 2.5D 的 {@code ClimberOcean} 抽出：3D 静态解只依赖这些量，
 * 不再依赖 2.5D 盆地求解器。数值与原处逐字相同。
 */
public final class OceanConstants {

    private OceanConstants() {}

    /** 参考海水密度 kg/m^3（与 AdvectionDiffusionSolver.RHO0 同值）。 */
    public static final double RHO_REF = 1027.8;
    /**
     * 海水定压比热 J/(kg K)（与 AdvectionDiffusionSolver.CP_SEA 同值）。
     * UNESCO 1983 多项式（S=35、T≈0 °C、p=0 附近 ≈3985；20 °C ≈3993）。
     * 见 工作目录/长期/水与冰的比热-文献取值-2026-12-02.md。
     */
    public static final double C_OCEAN = 3985.0;
    /**
     * 淡水定压比热 J/(kg K)，0 °C 附近。
     * 出处：工作目录/长期/水与冰的比热-文献取值-2026-12-02.md（0 °C ≈4219；CRC/工程手册；
     * 不套用海水 C_OCEAN）。仅用于表面新鲜融水层，不用于海水/卤水。
     */
     public static final double CP_FRESH = 4219.0;
    /** 混合层厚度 m。 */
    public static final double H_MIXED = 50.0;

    /** 冰的热传导率 W/m/K（Semtner 1976）。 */
    public static final double K_ICE = 2.0;
    /**
     * 纯冰的比热容 J/(kg K)。物理性质：0 °C 附近 ≈2.0–2.1e3，随温度下降（-30 °C ≈1.9e3）。
     * 来源：Engineering Toolbox "Ice - Thermal Properties"；Petrenko & Whitworth, Physics of Ice。
     * 注意：海冰=冰+卤水，有效比热更高；本模型未解析卤水焓 ⟹ 用纯冰值是已记录的简化。
     * 2026-12-02 用户批准登记（A1-②：常数须有外部出处）。
     */
    public static final double C_ICE = 2.1e3;
    /** 冰密度 kg/m^3。 */
    public static final double RHO_ICE = 917.0;
    /** 熔化潜热 J/kg。 */
    public static final double L_FUSION = 3.34e5;

    /**
     * ★ 2026-12-11（P21 / 裁决 445）：**海冰 bulk 盐度** [psu = g/kg]。
     *
     * <p>出处（D1）：CICE issue #706《Add true salt flux computation》正文——
     * 「...using the actual bulk salinity in the sea ice **instead of 4 psu**. This is essentially
     * computing **d(hS)/dt** or salt volume change in the thermodynamics.」
     * ⟹ 4 psu 是 CICE 的默认 bulk 盐度；正确形式是把盐当**冰体积上的示踪物**（d(h·S)/dt），
     * 而不是把它折算成"纯淡水"的虚拟通量。证据：工作目录/中期/LIT-冰盐与卤水-2026-12-11.md §1–§2、
     * 冰盐储库-设计-2026-12-11.md §4（round 4 核查记录）。
     *
     * <p>用法（唯一实现见 {@code PrognosticSalinity.iceExchangeSalinity}）：冰形态变化 dh 时
     * 冰带走/归还的盐 = S_ICE_BULK × ρ_ice × dh；海洋一侧的净盐通量 = −(s − S_ICE_BULK) × 淡水通量。
     * 结冰 ⟹ 海洋失去淡水（−s·fw 浓缩）但只付 S_ICE_BULK·fw 的盐；融冰 ⟹ 收回 4 psu 的水，不是纯淡水。
     */
    public static final double S_ICE_BULK = 4.0;
    /** 冰厚上限 m（仅 legacy SurfaceTemperatureSolver 用；3D 生产不加 cap）。 */
    public static final double ICE_MAX = 3.0;

    /** 雪密度 kg/m^3（Icepack icepack_parameters.F90 rhos=330）。 */
    public static final double RHO_SNOW = 330.0;
    /** 雪导热率 W/(m K)（Icepack icepack_parameters.F90 ksno=0.30）。 */
    public static final double K_SNOW = 0.30;
    /**
     * 海水中 NaCl 的分子扩散系数 m²/s（0°C、1.0 N）。
     * 来源：Proc. R. Soc. A 103 (1923) 260 表：NaCl 1.0N, 0°C, D=0.778×10^-5 cm²/s
     * = 7.78e-10 m²/s。用于冰内卤水层的物理盐扩散；不是拟合系数。
     */
    public static final double D_SALT_BRINE = 7.78e-10;
    /** 淡水密度 kg/m^3（SI 常用值；用于 snowfall 的 m <-> kg/m2 换算）。 */
    public static final double RHO_FRESH = 1000.0;
    /** 雨/雪分配：全雪温度 K（0 C）。 */
    public static final double T_SNOW = 273.15;
    /** 雨/雪分配：全雨温度 K（2 C，2 K 过渡带；模型参数化，不是物理常数）。 */
    public static final double T_RAIN = 275.15;

    /** 侧向融化 m1, m2（Icepack frzmlt_bottom_lateral；Maykut & Perovich 1987）。 */
    public static final double LAT_M1 = 1.6e-6;
    public static final double LAT_M2 = 1.36;
    /** 有效浮冰形状/直径（Icepack 默认 floeshape=0.66, floediam=300 m；Steele 1992）。 */
    public static final double FLOE_SHAPE = 0.66;
    public static final double FLOE_DIAM = 300.0;

    /** 0 °C 出现海冰。 */
    public static final double T_ICE0 = 273.15;
    /** Water thermal conductivity, material constant at 0 C (W/m/K). */
    public static final double K_WATER = 0.56;
    /** 参考盐度冰点 K（FreezingPoint，S=35）。 */
    public static final double T_FREEZE = FreezingPoint.referenceKelvin();
    /** 冰反照率（Petoukhov et al. 2000 Table 1）。 */
    public static final double ALB_ICE = 0.62;

    /** Bryan-Lewis 垂直扩散（m^2/s），z 为深度（m，正=向下）。 */
    public static double blKv(double zM) {
        return (0.8 + (1.05 / Math.PI) * Math.atan(4.5e-5 * (zM * 100.0 - 2500.0e2))) * 1.0e-4;
    }

    /** Bryan-Lewis 水平扩散（m^2/s）。 */
    public static double blKh(double zM) {
        return 1000.0 + 4000.0 * Math.exp(-zM / 500.0);
    }

    /** 海冰密集度（0..1）：0 °C 出现、−1.8 °C 全覆盖，线性。 */
    public static double iceFraction(double t) {
        if (t >= T_ICE0) return 0.0;
        if (t <= T_FREEZE) return 1.0;
        return (T_ICE0 - t) / (T_ICE0 - T_FREEZE);
    }
}
