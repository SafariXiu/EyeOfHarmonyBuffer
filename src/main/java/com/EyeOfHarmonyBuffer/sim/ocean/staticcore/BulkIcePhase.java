package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * 2 层冰 + 1 层雪 + 表面新鲜融水层的 bulk 相变质量/盐/淡水更新（能量守恒）。
 * 表面融化产生的淡水进入显式融水层；融水降温/再冻结在同一状态里保守更新。
 *
 * <p>从表面向下按层的**当前 bulk 比焓**消耗热量：Q_used = −h·dm；
 * 海洋得到盐水/淡水；冰内剩余状态的 E、volume、salt 按比例变化。
 * 不使用经验盐度剖面/表层厚度；这是相变质量账的第一步，不是最终表面相变模型。
 */
public final class BulkIcePhase {

    private BulkIcePhase() {}

    /**
     * 消耗表面融化热 qMelt (W/m² 冰面) 去融雪/冰。
     * 返回 {freshWaterKgM2, saltToOceanKgM2, unusedWm2}（均为网格面积平均）。
     */
    public static double[] applySurfaceMelt(BulkIceState state, double qMeltWm2, double dt) {
        double[] out = new double[]{0.0, 0.0, Math.max(0.0, qMeltWm2)};
        if (state == null || !(qMeltWm2 > 0.0) || !(dt > 0.0) || !(state.areaFraction > 0.0)) return out;
        double area = state.areaFraction;
        double qRemain = qMeltWm2 * area * dt; // J/m² grid
        double fresh = 0.0, saltOut = 0.0;

        // 雪：先融雪；用雪当前 bulk 比焓
        if (state.snowVolumeM > 1.0e-12 && qRemain > 0.0) {
            double ts = state.snowTemperatureK();
            double h = BulkIceThermo.snowSpecificEnthalpyJkg(ts);
            double ePerMass = -h;
            double mass = OceanConstants.RHO_SNOW * state.snowVolumeM;
            if (ePerMass > 0.0 && mass > 0.0) {
                double dm = Math.min(mass, qRemain / ePerMass);
                qRemain -= dm * ePerMass;
                state.snowVolumeM = Math.max(0.0, state.snowVolumeM - dm / OceanConstants.RHO_SNOW);
                state.snowEnergyJm2 -= h * dm;
                fresh += dm;
                if (state.snowVolumeM <= 0.0) { state.snowVolumeM = 0.0; state.snowEnergyJm2 = 0.0; }
            }
        }

        // 冰：从表层（k=0）向下融；按 bulk 混合焓（与底部融化共用 meltIceLayer）
        double[] acc = new double[]{fresh, saltOut};
        for (int k = 0; k < state.nIceLayers && qRemain > 0.0; k++) {
            qRemain = meltIceLayer(state, k, qRemain, acc);
        }
        fresh = acc[0]; saltOut = acc[1];

        // 层全部融完时，面积也应缩减到仍有冰的层；目前 2 层结构只保留仍为体积的层，
        // 面积变化留给 ITD 的面积活动集，避免在状态核里偷偷重分配。
        // 融出的淡水（盐已分离回海洋）在 0°C 进入表面新鲜融水层；参考 0°C 液态水能量为 0。
        if (fresh > 0.0) {
            state.meltWaterVolumeM += fresh / OceanConstants.RHO_FRESH;
        }
        out[0] = fresh;
        out[1] = saltOut;
        out[2] = qRemain / (area * dt);
        return out;
    }

    /**
     * 融化单层冰（按当前 bulk 比焓）：消耗 qRemain [J/m² grid]，把淡水/盐累加进 acc[0]/acc[1]，
     * 返回剩余热量。表面融化和底部融化共用这一份层内相变实现。
     */
    private static double meltIceLayer(BulkIceState state, int k, double qRemain, double[] acc) {
        double v = state.layerVolumeM[k];
        if (!(v > 1.0e-12) || !(qRemain > 0.0)) return qRemain;
        double s = state.layerSalinityPsu(k);
        double t = state.layerTemperatureK(k);
        double h = BulkIceThermo.iceSpecificEnthalpyJkg(s, t);
        double ePerMass = -h;
        double mass = OceanConstants.RHO_ICE * v;
        if (!(ePerMass > 0.0) || !(mass > 0.0)) return qRemain;
        double dm = Math.min(mass, qRemain / ePerMass);
        double frac = dm / mass;
        qRemain -= dm * ePerMass;
        double saltRemoved = state.layerSaltKgM2[k] * frac;
        double freshMass = dm - saltRemoved;
        state.layerVolumeM[k] = Math.max(0.0, v * (1.0 - frac));
        // Remove the same fraction of volume and stored enthalpy, including near exhaustion.
        state.layerEnergyJm2[k] *= 1.0 - frac;
        state.layerSaltKgM2[k] = Math.max(0.0, state.layerSaltKgM2[k] - saltRemoved);
        acc[0] += freshMass;
        acc[1] += saltRemoved;
        if (state.layerVolumeM[k] <= 0.0) {
            state.layerVolumeM[k] = 0.0;
            state.layerEnergyJm2[k] = 0.0;
            state.layerSaltKgM2[k] = 0.0;
        }
        return qRemain;
    }

    /**
     * 底部融化：热量 qMeltWm2>0（按冰面面积计）从最下层冰 k=n-1 向上融；
     * 融出的淡水/盐直接返回海洋（不进入表面融水层）。
     * 返回 {freshWaterKgM2, saltToOceanKgM2, unusedWm2}；能量与盐守恒与表面融化同一实现。
     */
    public static double[] applyBottomMelt(BulkIceState state, double qMeltWm2, double dt) {
        double[] out = new double[]{0.0, 0.0, Math.max(0.0, qMeltWm2)};
        if (state == null || !(qMeltWm2 > 0.0) || !(dt > 0.0) || !(state.areaFraction > 0.0)) return out;
        double area = state.areaFraction;
        double qRemain = qMeltWm2 * area * dt;
        double[] acc = new double[2];
        for (int k = state.nIceLayers - 1; k >= 0 && qRemain > 0.0; k--) {
            qRemain = meltIceLayer(state, k, qRemain, acc);
        }
        out[0] = acc[0];
        out[1] = acc[1];
        out[2] = qRemain / (area * dt);
        return out;
    }

    /**
     * 底部冻结（纯冰、排盐）：把 freshWaterMassKgM2 [kg/m² grid] 的海洋淡水在冰底冻成纯冰，
     * 加入最下层冰 k=n-1；盐不进固相（盐留在海洋/卤水），湖冰总量盐不变。
     * oceanTempK 为海水温度（用于与冰焓差），iceTempK 为新冰温度。
     * 返回 {iceMassKgM2, heatToOceanJm2}，heatToOcean>0 表示结冰放热给海洋。
     * 海洋侧质量/盐/能量闭合：海洋失去 freshWaterMassKgM2 淡水、获得 heatToOceanJm2 热量。
     */
    public static double[] applyBottomFreeze(BulkIceState state, double freshWaterMassKgM2,
                                             double oceanTempK, double iceTempK) {
        double[] out = new double[]{0.0, 0.0};
        if (state == null || !(freshWaterMassKgM2 > 0.0) || !(state.areaFraction > 0.0)
                || !Double.isFinite(oceanTempK) || !Double.isFinite(iceTempK)) return out;
        double m = freshWaterMassKgM2;
        int k = state.nIceLayers - 1;
        double hIce = BulkIceThermo.iceSpecificEnthalpyJkg(0.0, iceTempK);
        double hOceanLiquid = OceanConstants.C_OCEAN * (oceanTempK - BulkIceThermo.T_ZERO_C);
        state.layerVolumeM[k] += m / OceanConstants.RHO_ICE;
        state.layerEnergyJm2[k] += m * hIce;
        // 盐度不增：固相纯冰不带盐。
        out[0] = m;
        out[1] = m * (hOceanLiquid - hIce);
        return out;
    }

    /**
     * 纯冰在融点按焓确定固液比例，液态部分以零参考焓离开；全融后剩余热随水交付。
     * 含盐层达到全液态焓才整层交付。返回 {waterKgM2, saltKgM2, enthalpyJm2}。
     */
    public static double[] drainFullyLiquidLayers(BulkIceState state) {
        double[] out = new double[]{0.0, 0.0, 0.0};
        if (state == null) return out;
        for (int k = 0; k < state.nIceLayers; k++) {
            double v = state.layerVolumeM[k];
            if (!(v > 0.0)) continue;
            // At zero salinity both phases coexist at 0 C. The solid endpoint is
            // -mL, not the liquid endpoint. Liquid exits at zero reference enthalpy.
            if (state.layerSaltKgM2[k] == 0.0) {
                double energy = state.layerEnergyJm2[k];
                double mass = OceanConstants.RHO_ICE * v;
                if (energy <= -mass * OceanConstants.L_FUSION) continue;
                if (energy < 0.0) {
                    double solid = -energy / OceanConstants.L_FUSION;
                    out[0] += mass - solid;
                    state.layerVolumeM[k] = solid / OceanConstants.RHO_ICE;
                    continue;
                }
                out[0] += mass;
                out[2] += energy;
                state.layerVolumeM[k] = 0.0;
                state.layerEnergyJm2[k] = 0.0;
                continue;
            }
            // Keep the saline inversion cutoff separate from the analytic pure-ice case.
            if (v <= 1.0e-12) continue;
            double sBulk = state.layerSalinityPsu(k);
            double tf = BulkIceThermo.liquidEndpoint(sBulk);
            double hLiq = BulkIceThermo.brineSpecificEnthalpyJkg(tf);
            double eLiq = OceanConstants.RHO_ICE * v * hLiq;
            double tol = 1.0e-9 * Math.max(1.0, Math.abs(eLiq));
            AdvectionDiffusionSolver.P28_CTX_SUB = 20 + k;
            if (AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_DRAIN_LAYER, state.layerEnergyJm2[k] >= eLiq - tol)) {
                double salt = state.layerSaltKgM2[k];
                double e = state.layerEnergyJm2[k];
                out[0] += OceanConstants.RHO_ICE * v - salt;
                out[1] += salt;
                out[2] += e;
                state.layerVolumeM[k] = 0.0;
                state.layerSaltKgM2[k] = 0.0;
                state.layerEnergyJm2[k] = 0.0;
            }
        }
        AdvectionDiffusionSolver.P28_CTX_SUB = 30;
        if (AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_DRAIN_AREA, state.totalIceVolumeM() <= 0.0)) {
            state.areaFraction = 0.0;
        }
        return out;
    }

    /**
     * 雪→冰（质量/能量守恒）：把 freshIceMassKgM2 的雪按当前雪温转成 0 psu 纯冰加入最上层冰（k=0）。
     * 雪与纯冰在模型中用同一 C_ICE/L_FUSION，故单位质量比焓相同；总质量/盐/内能守恒。
     * 返回实际转换质量 kg/m²（不超过当前雪质量）。
     */
    public static double applySnowToIce(BulkIceState state, double freshIceMassKgM2) {
        if (state == null || !(freshIceMassKgM2 > 0.0) || !(state.snowVolumeM > 1.0e-12)
                || state.nIceLayers < 1) return 0.0;
        double snowMass = OceanConstants.RHO_SNOW * state.snowVolumeM;
        double m = Math.min(snowMass, freshIceMassKgM2);
        if (!(m > 0.0)) return 0.0;
        double ts = state.snowTemperatureK();
        double h = BulkIceThermo.snowSpecificEnthalpyJkg(ts);
        state.snowVolumeM = Math.max(0.0, state.snowVolumeM - m / OceanConstants.RHO_SNOW);
        state.snowEnergyJm2 -= m * h;
        if (state.snowVolumeM <= 0.0) {
            state.snowVolumeM = 0.0;
            state.snowEnergyJm2 = 0.0;
        }
        state.layerVolumeM[0] += m / OceanConstants.RHO_ICE;
        state.layerEnergyJm2[0] += m * BulkIceThermo.iceSpecificEnthalpyJkg(0.0, ts);
        return m;
    }

    /**
     * 静水浮力自由板驱动的雪→冰：雪面超过冰的自由板时，被淹没的多余雪转为雪冰（0 psu）。
     * 自由板 h_f=max(0,hIce*(ρ_ocean−ρ_ice)/ρ_ocean)（阿基米德浮力，无调参）；
     * 只转换超过 h_f 的雪质量，调用 applySnowToIce 保持质量/盐/能量守恒。
     * 默认海洋密度用仓库既有 RHO_REF。返回转换质量 kg/m²。
     */
    public static double applySnowToIceByFreeboard(BulkIceState state) {
        return applySnowToIceByFreeboard(state, OceanConstants.RHO_REF);
    }

    public static double applySnowToIceByFreeboard(BulkIceState state, double oceanDensityKgM3) {
        if (state == null || !(state.areaFraction > 0.0) || !(state.snowVolumeM > 1.0e-12)
                || !(oceanDensityKgM3 > OceanConstants.RHO_ICE)) return 0.0;
        double a = state.areaFraction;
        double hIce = state.totalIceVolumeM() / a;
        if (!(hIce > 0.0)) return 0.0;
        double hSnow = state.snowVolumeM / a;
        double hFreeboard = Math.max(0.0,
                hIce * (oceanDensityKgM3 - OceanConstants.RHO_ICE) / oceanDensityKgM3);
        if (hSnow <= hFreeboard) return 0.0;
        double excessSnowVolume = (hSnow - hFreeboard) * a;
        return applySnowToIce(state, OceanConstants.RHO_SNOW * excessSnowVolume);
    }

    /**
     * 表面新鲜融水层与大气/表面的净热通量交换（qNet>0 进入表面，按冰面面积计）。
     *
     * <p>能量不足（qNet<0）时先降温，低于 0°C 的部分在 0°C 冻结为淡冰，
     * 加入最上层冰（k=0；表面层）并保持总量守恒。返回 {frozenKgM2, unusedWm2}；
     * unusedWm2>0 表示没有融水可吸热，<0 表示融水全冻后仍欠热（交给冰内热步）。
     */
    public static double[] applyMeltWaterHeatFlux(BulkIceState state, double qNetWm2, double dt) {
        double[] out = new double[]{0.0, qNetWm2};
        if (state == null || !(dt > 0.0) || !(state.areaFraction > 0.0)
                || !Double.isFinite(qNetWm2)) return out;
        if (!AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_MW_HEAT_PRESENT, state.meltWaterVolumeM > 1.0e-12)) return out;
        double area = state.areaFraction;
        double qGrid = qNetWm2 * area * dt; // J/m² grid, >0 into surface
        if (AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_MW_HEAT_GRIDPOS, qGrid >= 0.0)) {
            state.meltWaterEnergyJm2 += qGrid;
            out[1] = 0.0;
            return out;
        }
        double eTry = state.meltWaterEnergyJm2 + qGrid;
        if (AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_MW_HEAT_ETRY, eTry >= 0.0)) {
            state.meltWaterEnergyJm2 = eTry;
            out[1] = 0.0;
            return out;
        }
        double liquidMass = state.meltWaterMassKgM2();
        double dm = Math.min(liquidMass, -eTry / OceanConstants.L_FUSION);
        double eLeft = eTry + dm * OceanConstants.L_FUSION;
        state.meltWaterVolumeM = Math.max(0.0,
                state.meltWaterVolumeM - dm / OceanConstants.RHO_FRESH);
        state.meltWaterEnergyJm2 = eLeft;
        if (state.meltWaterVolumeM <= 0.0) {
            state.meltWaterVolumeM = 0.0;
            state.meltWaterEnergyJm2 = 0.0;
        }
        if (dm > 0.0) {
            // 0°C 淡冰加入最上层冰；盐度不增（淡水冰）。体积用 ρ_ice 换算。
            state.layerVolumeM[0] += dm / OceanConstants.RHO_ICE;
            state.layerEnergyJm2[0] += -OceanConstants.L_FUSION * dm;
        }
        out[0] = dm;
        out[1] = eLeft / (area * dt);
        return out;
    }
}
