package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * 表面新鲜融水冲刷（flushing）：融水在重力水头下经连通孔隙下渗，置换并带走冰内卤水。
 *
 * <p>物理：Darcy 速度 `q = K_eff·g·h_w/(ν_b·h_ice)`（h_w=融水层厚度，h_ice=总冰厚；
 * K_eff 为顶到海洋的有效渗透率，沿用 {@link BulkIceBrineDrainage} 的 Golden 2007 关系与 5% 阈值；
 * ν_b 与 g 同为已登记参考值）。无任何调参强度系数。
 *
 * <p>质量/盐/能量守恒交换：融水层失淡水质量 dm（0°C）；冰内各层按卤水质量比例用淡水置换卤水
 * （移除盐 dm_b·S_br/1000、层内能减 dm_b·h_b；体积不变），卤水质量/盐/焓返回海洋。
 */
public final class BulkIceMeltwaterFlushing {

    private BulkIceMeltwaterFlushing() {}

    /** 返回海洋侧获得的 {waterKgM2, saltKgM2, enthalpyJm2}（网格面积平均，正=进入海洋）。 */
    public static double[] flushToOcean(BulkIceState state, double dt) {
        double[] out = new double[]{0.0, 0.0, 0.0};
        boolean entry = state != null && dt > 0.0 && state.areaFraction > 0.0
                && state.meltWaterVolumeM > 1.0e-12 && state.totalIceVolumeM() > 1.0e-12;
        if (!AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_FLUSH_ENTRY, entry)) return out;
        double area = state.areaFraction;
        double hIce = state.totalIceVolumeM() / area;
        double hw = state.meltWaterVolumeM / area;
        if (!(hIce > 0.0) || !(hw > 0.0)) return out;
        double perm = BulkIceBrineDrainage.effectivePermeabilityToOceanM2(state, 0);
        if (!(perm > 0.0)) return out;
        double q = perm * WorldContract.GRAVITY * hw
                / (BulkIceBrineDrainage.BRINE_KINEMATIC_VISCOSITY * hIce);
        double dmBudget = Math.min(state.meltWaterMassKgM2(),
                OceanConstants.RHO_FRESH * q * area * dt);
        double totalBrine = state.totalBrineMassKgM2();
        if (!(dmBudget > 0.0) || !(totalBrine > 0.0)) return out;
        dmBudget = Math.min(dmBudget, totalBrine);
        double mwFraction = dmBudget / state.meltWaterMassKgM2();
        double mwEnergyRemoved = state.meltWaterEnergyJm2 * mwFraction;
        state.meltWaterVolumeM *= (1.0 - mwFraction);
        state.meltWaterEnergyJm2 *= (1.0 - mwFraction);
        out[2] += mwEnergyRemoved;
        if (state.meltWaterVolumeM <= 1.0e-12) {
            state.meltWaterVolumeM = 0.0;
            state.meltWaterEnergyJm2 = 0.0;
        }
        for (int k = 0; k < state.nIceLayers; k++) {
            double mb = state.layerBrineMassKgM2(k);
            if (!(mb > 0.0)) continue;
            double dm = dmBudget * mb / totalBrine;
            double t = state.layerTemperatureK(k);
            double sbr = BulkIceThermo.brineSalinityPsu(t);
            double hb = BulkIceThermo.brineSpecificEnthalpyJkg(t);
            double saltOut = Math.min(state.layerSaltKgM2[k], dm * sbr / 1000.0);
            state.layerSaltKgM2[k] = Math.max(0.0, state.layerSaltKgM2[k] - saltOut);
            state.layerEnergyJm2[k] -= dm * hb;
            out[0] += dm - saltOut;
            out[1] += saltOut;
            out[2] += dm * hb;
        }
        return out;
    }
}
