package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint;

/**
 * P28 冰/雪/表面新鲜融水的 bulk 热力学状态核（冰按 N 层，目标 2 层冰 + 1 层雪）。
 *
 * <p>状态量：冰体积、雪体积、冰温度、冰 bulk 盐度。温度↔内能的关系由同一份
 * 卤水液相线关系给出；卤水份额 φ=S/S_brine(T)，不使用线性 μ 常数。
 * 高盐度海冰卤水液相线用 Vancoppenolle et al. (2019) 的三次式（JGR Oceans 124(1), 615–634,
 * doi:10.1029/2018JC014611；NEMO/SI3 icethd_sal.F90 亦用同一式，有效域 −36.2…0 °C）；
 * 海洋自由水冰点仍由 {@link FreezingPoint}（UNESCO 1983，S≤40）给出；冰内卤水不再外推 UNESCO 到高盐度。
 * 冰/卤水混合比焓为
 *   h = (1-φ)·(-L_f + c_ice·T_C) + φ·c_ocean·T_C
 * 与 Bitz-Lipscomb 的平衡混合焓在“卤水比热=c_ocean、冰点关系线性”极限下一致；
 * 这里改用仓库自己的 UNESCO 冰点关系，避免两套冻结温度。
 *
 * <p>当前只提供状态关系与守恒量查询，不推进时间、不调用旧 thermoStep；
 * 它是后续季节/稳态残差的局部热力学核。
 */
public final class BulkIceThermo {

    private BulkIceThermo() {}

    public static final double T_ZERO_C = FreezingPoint.kelvin(0.0);
    private static final double T_MIN_K = 180.0;

    // Vancoppenolle et al. (2019) 卤水液相线 S_br[psu] = a1*(-T) + ... 的系数（T 用 °C，T≤0）。
    // 出处：Vancoppenolle et al., JGR Oceans 124(1), 615-634, 2019, doi:10.1029/2018JC014611；
    // NEMO/SI3 icethd_sal.F90 (nn_liquidus=2) 逐字 "Sbr = -18.7*T - 0.519*T^2 - 0.00535*T^3"。
    private static final double BRINE_LIQUIDUS_A1 = 18.7;
    private static final double BRINE_LIQUIDUS_A2 = 0.519;
    private static final double BRINE_LIQUIDUS_A3 = 0.00535;
    /** 该液相线拟合的有效温度下限（°C）：-36.2。 */
    public static final double BRINE_LIQUIDUS_TMIN_C = -36.2;

    /**
     * 与温度 T 平衡的海冰卤水盐度 psu（Vancoppenolle et al. 2019 液相线）；T 在冰点以下。
     * T 低于有效域 -36.2°C 时钳在边界值（记录为已知域限，不调参）。
     */
    public static double brineSalinityPsu(double tK) {
        double tC = tK - T_ZERO_C;
        if (tC >= 0.0) return 0.0;
        if (tC < BRINE_LIQUIDUS_TMIN_C) tC = BRINE_LIQUIDUS_TMIN_C;
        return -BRINE_LIQUIDUS_A1 * tC
                - BRINE_LIQUIDUS_A2 * tC * tC
                - BRINE_LIQUIDUS_A3 * tC * tC * tC;
    }

    /** 卤水液相线反解：给定卤水盐度 psu，返回冻结温度 K（数值二分，与上式同一条关系）。 */
    public static double brineFreezingKelvin(double salinityPsu) {
        double s = Math.max(0.0, salinityPsu);
        if (s <= 0.0) return T_ZERO_C;
        double tMin = T_ZERO_C + BRINE_LIQUIDUS_TMIN_C;
        double sMax = brineSalinityPsu(tMin);
        if (s >= sMax) return tMin;
        double lo = tMin, hi = T_ZERO_C;
        for (int it = 0; it < 90; it++) {
            double mid = 0.5 * (lo + hi);
            if (brineSalinityPsu(mid) > s) lo = mid; else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /** 固相矿物中的盐占 bulk 总盐的质量分数（0..1）；FREZCHEM 相图/Toner 热力学见 BulkIceSaltPhase。 */
    public static double solidSaltFraction(double tK) {
        return BulkIceSaltPhase.solidSaltFraction(tK);
    }

    /** 每 kg 固相盐结合的水质量 kg/kg；见 BulkIceSaltPhase。 */
    public static double hydrationWaterPerSaltKgKg(double tK) {
        return BulkIceSaltPhase.hydrationWaterPerSaltKgKg(tK);
    }

    /** 每 kg 固相盐的溶解反应焓 J/kg salt（正=吸热；析出放热）。 */
    public static double dissolutionEnthalpyJkgSalt(double tK) {
        return BulkIceSaltPhase.dissolutionEnthalpyJkgSalt(tK);
    }

    // At the nominal liquidus some salt can still be bound in hydrated solids.
    // A fully liquid layer requires both zero ice and zero mineral inventory.
    static double liquidEndpoint(double s) {
        double lo = brineFreezingKelvin(s);
        if (solidSaltFraction(lo) == 0) return lo;
        double hi = T_ZERO_C;
        while (Math.nextUp(lo) < hi) {
            double mid = (lo + hi) * 0.5;
            if (solidSaltFraction(mid) > 0) lo = mid; else hi = mid;
        }
        return hi;
    }

    private static double liquidShare(double s, double t, double fsm, double mineral) {
        double sb = brineSalinityPsu(t);
        double capacity = Math.max(0, 1 - mineral);
        return sb > 0 ? Math.min(capacity, (1 - fsm) * s / sb) : capacity;
    }

    /** 冰内卤水质量分数 φ_br = (1−fsm(T))·S/S_br(T)（Vancoppenolle et al. 2019 式3）。 */
    public static double brineFraction(double salinityPsu, double tK) {
        double s = Math.max(0.0, salinityPsu);
        if (s <= 0.0) return 0.0;
        double fsm = solidSaltFraction(tK);
        double mineral = fsm * s / 1000.0 * (1 + hydrationWaterPerSaltKgKg(tK));
        return liquidShare(s, tK, fsm, mineral);
    }

    /** 卤水比焓 J/kg（相对 0°C 液态水；与冰混合焓同一口径）。 */
    public static double brineSpecificEnthalpyJkg(double tK) {
        return OceanConstants.C_OCEAN * (tK - T_ZERO_C);
    }

    /**
     * 海冰比焓 J/kg（参考 0°C 液态水为 0；负值=需输入能量才能融化）。
     *
     * <p>卤水与水合矿物共享总质量上限，其余为纯冰；溶解反应焓单独计入。
     * 两者都来自外部热力学模型，不含拟合/调参；推导见 BulkIceSaltPhase 与
     * 工作目录/中期/P28-固相盐析出溶解-文献与数据-2026-12-15.md。
     */
    public static double iceSpecificEnthalpyJkg(double salinityPsu, double tK) {
        double s = Math.max(0.0, salinityPsu);
        double tc = tK - T_ZERO_C;
        double hIce = -OceanConstants.L_FUSION + OceanConstants.C_ICE * tc;
        double hBrine = OceanConstants.C_OCEAN * tc;
        if (s <= 0.0) return hIce;
        double fsm = solidSaltFraction(tK);
        double solidSalt = fsm * s / 1000.0;                 // kg salt / kg bulk ice
        double mineralMass = solidSalt * (1.0 + hydrationWaterPerSaltKgKg(tK));
        double liquid = liquidShare(s, tK, fsm, mineralMass);
        return (1 - mineralMass - liquid) * hIce + (liquid + mineralMass) * hBrine
                - solidSalt * dissolutionEnthalpyJkgSalt(tK);
    }

    /** 雪（纯冰）比焓 J/kg。 */
    public static double snowSpecificEnthalpyJkg(double tK) {
        return -OceanConstants.L_FUSION + OceanConstants.C_ICE * (tK - T_ZERO_C);
    }

    /** 表面新鲜液态融水比焓 J/kg（参考 0°C 液态水为 0；用淡水 CP_FRESH，不套海水热容）。 */
    public static double meltWaterSpecificEnthalpyJkg(double tK) {
        return OceanConstants.CP_FRESH * (tK - T_ZERO_C);
    }

    /** 表面新鲜液态融水柱内能 J/m²（volume 为网格面积平均水层厚度）。 */
    public static double meltWaterEnergyJm2(double volumeM, double tK) {
        return OceanConstants.RHO_FRESH * Math.max(0.0, volumeM)
                * meltWaterSpecificEnthalpyJkg(tK);
    }

    /** 给定新鲜融水柱内能/体积，反解温度。 */
    public static double meltWaterTemperatureK(double energyJm2, double volumeM) {
        if (!(volumeM > 0.0)) return Double.NaN;
        return T_ZERO_C + energyJm2 / (OceanConstants.RHO_FRESH * volumeM * OceanConstants.CP_FRESH);
    }

    /** 冰柱总内能 J/m²（网格面积平均），volume 单位 m。 */
    public static double iceEnergyJm2(double volumeM, double salinityPsu, double tK) {
        return OceanConstants.RHO_ICE * Math.max(0.0, volumeM)
                * iceSpecificEnthalpyJkg(salinityPsu, tK);
    }

    /** 雪柱总内能 J/m²。 */
    public static double snowEnergyJm2(double snowVolumeM, double tK) {
        return OceanConstants.RHO_SNOW * Math.max(0.0, snowVolumeM)
                * snowSpecificEnthalpyJkg(tK);
    }

    /** 冰盐存量 kg/m²（盐度 psu = g/kg）。 */
    public static double saltMassKgM2(double volumeM, double salinityPsu) {
        return OceanConstants.RHO_ICE * Math.max(0.0, volumeM)
                * Math.max(0.0, salinityPsu) / 1000.0;
    }

    /** 卤水质量 kg/m²。 */
    public static double brineMassKgM2(double volumeM, double salinityPsu, double tK) {
        return OceanConstants.RHO_ICE * Math.max(0.0, volumeM)
                * brineFraction(salinityPsu, tK);
    }

    /** 卤水焓 J/m²（相对 0°C 液态水）。 */
    public static double brineEnthalpyJm2(double volumeM, double salinityPsu, double tK) {
        return brineMassKgM2(volumeM, salinityPsu, tK)
                * OceanConstants.C_OCEAN * (tK - T_ZERO_C);
    }

    /** 固相盐质量 kg/m²（总盐中的 fsm 部分）。 */
    public static double solidSaltMassKgM2(double volumeM, double salinityPsu, double tK) {
        return OceanConstants.RHO_ICE * Math.max(0.0, volumeM)
                * Math.max(0.0, salinityPsu) / 1000.0 * solidSaltFraction(tK);
    }

    /** 固相盐结合的水质量 kg/m²（水合水）。 */
    public static double hydrationWaterMassKgM2(double volumeM, double salinityPsu, double tK) {
        return solidSaltMassKgM2(volumeM, salinityPsu, tK) * hydrationWaterPerSaltKgKg(tK);
    }

    /** 固相矿物总质量 kg/m²（盐 + 水合水）。 */
    public static double mineralMassKgM2(double volumeM, double salinityPsu, double tK) {
        return solidSaltMassKgM2(volumeM, salinityPsu, tK)
                + hydrationWaterMassKgM2(volumeM, salinityPsu, tK);
    }

    /** 固相纯冰质量 kg/m²；满足 纯冰+卤水+矿物 = ρ_ice·V。 */
    public static double pureIceMassKgM2(double volumeM, double salinityPsu, double tK) {
        double m = OceanConstants.RHO_ICE * Math.max(0.0, volumeM);
        return Math.max(0.0, m - brineMassKgM2(volumeM, salinityPsu, tK)
                - mineralMassKgM2(volumeM, salinityPsu, tK));
    }

    /** 固相矿物焓 J/m²（相对 0°C 液态水）：m_mineral·c_ocean·T_C − m_saltsolid·ΔH_diss(T)。 */
    public static double mineralEnthalpyJm2(double volumeM, double salinityPsu, double tK) {
        double ms = mineralMassKgM2(volumeM, salinityPsu, tK);
        if (!(ms > 0.0)) return 0.0;
        return ms * OceanConstants.C_OCEAN * (tK - T_ZERO_C)
                - solidSaltMassKgM2(volumeM, salinityPsu, tK) * dissolutionEnthalpyJkgSalt(tK);
    }

    /** 纯冰固相的焓 J/m²；与卤水焓、矿物焓相加 = iceEnergyJm2。 */
    public static double solidIceEnthalpyJm2(double volumeM, double salinityPsu, double tK) {
        double mIce = pureIceMassKgM2(volumeM, salinityPsu, tK);
        return mIce * (-OceanConstants.L_FUSION + OceanConstants.C_ICE * (tK - T_ZERO_C));
    }

    /** 给定冰柱内能和盐度，反解温度（单调二分到机器精度附近）。 */
    public static double iceTemperatureK(double energyJm2, double volumeM, double salinityPsu) {
        double s = Math.max(0.0, salinityPsu);
        double tHi = liquidEndpoint(s);
        if (!(volumeM > 0.0) || !Double.isFinite(energyJm2)) return tHi;
        double targetSpecific = energyJm2 / (OceanConstants.RHO_ICE * volumeM);
        double hHi = iceSpecificEnthalpyJkg(s, tHi);
        // Above the saline liquid endpoint, dissolved brine carries sensible heat.
        // Pure ice remains pinned at 0 C until its latent interval is exhausted.
        if (targetSpecific >= hHi) return s > 0
                ? Math.max(tHi, T_ZERO_C + targetSpecific / OceanConstants.C_OCEAN) : tHi;
        double lo = T_MIN_K, hi = tHi;
        for (int it = 0; it < 90; it++) {
            double mid = 0.5 * (lo + hi);
            if (iceSpecificEnthalpyJkg(s, mid) < targetSpecific) lo = mid; else hi = mid;
        }
        return 0.5 * (lo + hi);
    }

    /** 给定雪柱内能，反解雪温。 */
    public static double snowTemperatureK(double energyJm2, double snowVolumeM) {
        if (!(snowVolumeM > 0.0)) return T_ZERO_C;
        double target = energyJm2 / (OceanConstants.RHO_SNOW * snowVolumeM);
        return T_ZERO_C + (target + OceanConstants.L_FUSION) / OceanConstants.C_ICE;
    }

    /**
     * 卤水密度 kg/m³（线性近似）：ρ_b(Mg/m³) = 1 + 0.0008·S_b(‰)，即 kg/m³ = 1000 + 0.8·S_b。
     * 出处：Cox & Weeks (1983) CRREL Report 82-30 式 (5) 引用 Zubov (1945)/Cox & Weeks (1975)（原文用于海冰卤水体积换算）。
     */
    public static double brineDensityKgM3(double salinityPsu) {
        return 1000.0 + 0.8 * Math.max(0.0, salinityPsu);
    }

    /** 冰点，供上层冻结/融化活动集使用（与冰内卤水同一液相线）。 */
    public static double freezingKelvin(double salinityPsu) {
        return brineFreezingKelvin(salinityPsu);
    }
}
