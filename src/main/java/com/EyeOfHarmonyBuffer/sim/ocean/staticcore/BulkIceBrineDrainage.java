package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * 海冰卤水重力排水（Darcy；无调参强度系数）：按物理渗透率把各层卤水排向海洋，
 * 同时返回海洋侧质量/盐/焓交换量，保证冰内+海洋总质量、总盐、总能量闭合。
 *
 * <p>物理闭合并有出处：
 * <ul>
 *  <li>渗透率 K = 3e-8·max(φ_v−0.05,0)^3 m²（φ_v=卤水体积分数；Golden et al. 2007 关系，
 *      Icepack `icepack_therm_mushy.F90 permeability(phi)` 采用同一式，phic=0.05；
 *      5% 临界卤水体积分数见 Golden, Ackley & Lytle, Science 280, 1998）；</li>
 *  <li>Darcy 速度 q = K_eff·g·(ρ_b−ρ_o)/(ρ_b·ν_b)，K_eff 为从该层到冰底海洋的厚度加权调和平均；</li>
 *  <li>卤水密度 ρ_b=1000+0.8·S_b（Cox & Weeks 1983 CRREL 82-30 式5引 Zubov 1945 / Cox & Weeks 1975）；</li>
 *  <li>海洋密度用仓库 EOS-80（UNESCO 1983）在 (S_ocean,T_ocean) 处；</li>
 *  <li>卤水运动黏度 ν_b=1.8e-6 m²/s（Thomas et al. 2020 引用的卤水参考值；NEMO/SI3 `icethd_sal.F90 zvisc=1.8e-6`）。</li>
 * </ul>
 *
 * <p>不引入可调强度参数；仅使用有出处的物性常数与 5% 渗流阈值。
 * 排水按等盐度卤水移除：每层体积按 ρ_ice 换算随质量减少，盐/能量按卤水份额减少；
 * 卤水份额由当前 T/S 的相平衡算出（不是经验盐度剖面）。
 */
public final class BulkIceBrineDrainage {

    private BulkIceBrineDrainage() {}

    /** 海冰卤水连通/渗流临界体积分数（"rule of fives"）：Golden, Ackley & Lytle (1998) Science 280；Icepack phic=0.05。 */
    public static final double BRINE_PERCOLATION_VOLFRAC = 0.05;
    /** 渗透率系数 m²：Icepack icepack_therm_mushy.F90 permeability(phi) = 3e-8*max(phi-phic,0)^3（引 Golden et al. 2007）。 */
    private static final double PERM_COEF_M2 = 3.0e-8;
    /** 卤水运动黏度 m²/s：NEMO/SI3 icethd_sal.F90 zvisc=1.8e-6；Thomas et al. (2020) 卤水参考值。 */
    public static final double BRINE_KINEMATIC_VISCOSITY = 1.8e-6;

    /** 由卤水体积分数算渗透率 m²；低于渗流阈值返回 0。 */
    public static double permeabilityM2(double brineVolumeFraction) {
        double excess = brineVolumeFraction - BRINE_PERCOLATION_VOLFRAC;
        if (!(excess > 0.0)) return 0.0;
        return PERM_COEF_M2 * excess * excess * excess;
    }

    /** 单层卤水体积分数 φ_v = brine volume / bulk volume；无冰/无卤水返回 0。 */
    public static double layerBrineVolumeFraction(BulkIceState state, int k) {
        if (!(state.layerVolumeM[k] > 0.0)) return 0.0;
        return state.layerBrineVolumeM(k) / state.layerVolumeM[k];
    }

    /**
     * 从某层到冰底海洋的有效渗透率（厚度加权调和平均；由该层与之下各层串联）。
     * 任一层低于渗流阈值或缺失则返回 0（流体无法穿过）。
     */
    public static double effectivePermeabilityToOceanM2(BulkIceState state, int k) {
        double area = state.areaFraction;
        if (!(area > 0.0)) return 0.0;
        double sumH = 0.0, sumInv = 0.0;
        for (int j = k; j < state.nIceLayers; j++) {
            double v = state.layerVolumeM[j];
            if (!(v > 1.0e-12)) return 0.0;
            double perm = permeabilityM2(layerBrineVolumeFraction(state, j));
            if (!(perm > 0.0)) return 0.0;
            double h = v / area;
            sumH += h;
            sumInv += h / perm;
        }
        if (!(sumInv > 0.0) || !(sumH > 0.0)) return 0.0;
        return sumH / sumInv;
    }

    /**
     * 对整列冰做一次重力排水；返回海洋侧获得的 {waterKgM2, saltKgM2, enthalpyJm2}（网格面积平均）。
     * 冰内状态同步保守更新（质量、盐、能量与海洋侧收支相等）。
     * oceanSalinityPsu 为海洋表层盐度，oceanTempK 为海洋温度（用于密度差）。
     */
    public static double[] drainToOcean(BulkIceState state, double dt,
                                        double oceanSalinityPsu, double oceanTempK) {
        double[] out = new double[]{0.0, 0.0, 0.0};
        boolean entry = state != null && dt > 0.0 && state.areaFraction > 0.0
                && Double.isFinite(oceanSalinityPsu) && Double.isFinite(oceanTempK);
        if (!AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_BRINE_ENTRY, entry)) return out;
        if (!(oceanSalinityPsu > 0.0)) return out;
        int n = state.nIceLayers;
        double area = state.areaFraction;
        double rhoOcean = Eos80.density0K(oceanSalinityPsu, oceanTempK);
        if (!(rhoOcean > 0.0) || !Double.isFinite(rhoOcean)) return out;
        double[] dm = new double[n];
        double[] sbr = new double[n];
        double[] rhoB = new double[n];
        double[] hB = new double[n];
        for (int k = 0; k < n; k++) {
            double v = state.layerVolumeM[k];
            if (!(v > 1.0e-12)) continue;
            double t = state.layerTemperatureK(k);
            sbr[k] = BulkIceThermo.brineSalinityPsu(t);
            rhoB[k] = BulkIceThermo.brineDensityKgM3(sbr[k]);
            hB[k] = BulkIceThermo.brineSpecificEnthalpyJkg(t);
            double drho = rhoB[k] - rhoOcean;
            if (!(drho > 0.0)) continue;
            double perm = effectivePermeabilityToOceanM2(state, k);
            if (!(perm > 0.0)) continue;
            double q = perm * WorldContract.GRAVITY * drho / (rhoB[k] * BRINE_KINEMATIC_VISCOSITY);
            double brineMass = state.layerBrineMassKgM2(k);
            dm[k] = Math.min(brineMass, rhoB[k] * q * area * dt);
        }
        for (int k = 0; k < n; k++) {
            double m = dm[k];
            if (!(m > 0.0)) continue;
            double v = state.layerVolumeM[k];
            double saltRemove = Math.min(state.layerSaltKgM2[k], m * sbr[k] / 1000.0);
            double water = m - saltRemove;
            double eOut = m * hB[k];
            state.layerVolumeM[k] = Math.max(0.0, v - m / OceanConstants.RHO_ICE);
            state.layerSaltKgM2[k] = Math.max(0.0, state.layerSaltKgM2[k] - saltRemove);
            state.layerEnergyJm2[k] -= eOut;
            if (state.layerVolumeM[k] <= 1.0e-12) {
                state.layerVolumeM[k] = 0.0;
                state.layerSaltKgM2[k] = 0.0;
                state.layerEnergyJm2[k] = 0.0;
            }
            out[0] += water;
            out[1] += saltRemove;
            out[2] += eOut;
        }
        return out;
    }
}
