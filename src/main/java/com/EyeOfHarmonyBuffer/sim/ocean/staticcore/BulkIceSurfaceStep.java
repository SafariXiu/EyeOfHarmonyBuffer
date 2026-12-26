package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.util.function.DoubleUnaryOperator;

/**
 * 表面准稳态热解 + 相变耦合步（局部核）。
 *
 * <p>无表面融水时：用 {@link BulkIceSteadyThermal} 解稳态热传导与表面相变活动集
 * （雪/淡水冰表面 T_melt=0°C；裸含盐冰 T_melt=Tf(S_top)），qMelt>0 时把融热交给
 * {@link BulkIcePhase#applySurfaceMelt}（淡水进融水层、盐返海洋）。
 *
 * <p>有表面新鲜融水层时：融水层作为 0°C 边界（淡水冻结温度），用固定表面温度
 * 稳态导热解温度廓线；表面净热 qNet>0 用于融雪/表层冰（进入融水层），qNet<0 用于
 * 融水降温/在 0°C 冻结（{@link BulkIcePhase#applyMeltWaterHeatFlux}，冻结淡冰加到表层冰）。
 * 融水层是显式状态（体积/内能），不是经验厚度；温度按淡水 CP_FRESH 计算。
 *
 * <p>不调用旧 thermoStep，不引入经验剖面/调参。
 */
public final class BulkIceSurfaceStep {

    private BulkIceSurfaceStep() {}

    public static final class Result {
        public final boolean converged;
        public final double qMeltWm2;
        public final double freshWaterKgM2;
        public final double saltToOceanKgM2;
        public final double frozenFreshWaterKgM2;
        public final double unusedWm2;
        public final double tSfK;
        public final double[] tIceK;
        public final double tSnowK;
        public final double energyAfterThermalJm2;
        public final boolean meltWaterSurface;
        public Result(boolean converged, double qMeltWm2, double freshWaterKgM2,
                      double saltToOceanKgM2, double frozenFreshWaterKgM2, double unusedWm2,
                      double tSfK, double[] tIceK, double tSnowK,
                      double energyAfterThermalJm2, boolean meltWaterSurface) {
            this.converged = converged;
            this.qMeltWm2 = qMeltWm2;
            this.freshWaterKgM2 = freshWaterKgM2;
            this.saltToOceanKgM2 = saltToOceanKgM2;
            this.frozenFreshWaterKgM2 = frozenFreshWaterKgM2;
            this.unusedWm2 = unusedWm2;
            this.tSfK = tSfK;
            this.tIceK = tIceK;
            this.tSnowK = tSnowK;
            this.energyAfterThermalJm2 = energyAfterThermalJm2;
            this.meltWaterSurface = meltWaterSurface;
        }
    }

    private static double totalEnergy(BulkIceState s) {
        return s.totalIceEnergyJm2() + s.snowEnergyJm2 + s.meltWaterEnergyJm2;
    }

    private static Result fail() {
        return new Result(false, 0.0, 0.0, 0.0, 0.0, 0.0, Double.NaN,
                new double[0], Double.NaN, Double.NaN, false);
    }

    public static Result apply(BulkIceState state, double dt, double bottomTfK,
                               DoubleUnaryOperator atmFluxWm2, int maxIter, double tol) {
        int baseSub = AdvectionDiffusionSolver.P28_CTX_SUB;
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub;
        boolean entry = state != null && dt > 0.0 && state.areaFraction > 0.0
                && state.totalIceVolumeM() > 1.0e-12 && atmFluxWm2 != null
                && Double.isFinite(bottomTfK);
        if (!AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_ENTRY, entry)) {
            return fail();
        }
        int n = state.nIceLayers;
        double area = state.areaFraction;
        // 只对实际有体积的冰层求解（薄冰可能只有表层；零体积层不能以 1e-6 假厚度进入导热）。
        int[] active = new int[n];
        int na = 0;
        for (int k = 0; k < n; k++) {
            AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 30 + k;
            if (AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_LAYER,
                    state.layerVolumeM[k] > 1.0e-12)) active[na++] = k;
        }
        // P0-1 active-set 一致性：档位存在判定用 总冰量 > EPS，但逐层判定用 layer > 1e-12。
        // 两层冰各略小于 1e-12、总和 > 1e-12 时会出现 na==0 -> 必失败（实测 jvp-fail）。
        // 此时取体积最大的正层作为活动层（只影响 V<=2e-12 的非物理微小冰量，不改变正常路径）。
        if (na == 0) {
            int best = -1;
            double bestV = 0.0;
            for (int k = 0; k < n; k++) {
                double v = state.layerVolumeM[k];
                if (v > bestV) { bestV = v; best = k; }
            }
            if (best >= 0) active[na++] = best;
        }
        if (na == 0) return fail();
        double[] hIce = new double[na];
        double[] guess = new double[na];
        for (int a = 0; a < na; a++) {
            int k = active[a];
            double v = Math.max(0.0, state.layerVolumeM[k]);
            hIce[a] = Math.max(1.0e-6, v / area);
            double tk = state.layerTemperatureK(k);
            guess[a] = Double.isFinite(tk) && tk > 150.0 ? tk : bottomTfK;
        }
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 3;
        boolean hasSnow = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_SURF_HASSNOW, state.snowVolumeM > 1.0e-12);
        double hSnow = hasSnow ? state.snowVolumeM / area : 0.0;
        double guessSnow = hasSnow ? state.snowTemperatureK() : 0.0;
        if (!Double.isFinite(guessSnow)) guessSnow = bottomTfK;
        int top = active[0];
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 4;
        boolean hasWater = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_SURF_HASWATER, state.meltWaterVolumeM > 1.0e-12);

        if (hasWater) {
            BulkIceSteadyThermal.ConductionResult th = BulkIceSteadyThermal.solveFixedSurfaceTemperature(
                    hIce, guess, hSnow, guessSnow, bottomTfK, BulkIceThermo.T_ZERO_C, maxIter, tol);
            if (!th.converged) return fail();
            double[] tIceFull = mapTemperatures(n, active, na, th.tIceK);
            syncTemperatures(state, tIceFull, th.tSnowK, hasSnow);
            double eAfterThermal = totalEnergy(state);
            double gTop = BulkIceThermal.topConductanceWm2K(hIce, hasSnow ? hSnow : 0.0);
            double tTop = hasSnow ? th.tSnowK : th.tIceK[0];
            // 融水层稳态热阻：0°C 冰-水界面到水层顶（K_WATER=0.56 W/m/K，仓库既有物性）。
            double hw = state.meltWaterVolumeM / area;
            double rw = hw > 0.0 ? hw / OceanConstants.K_WATER : 0.0;
            double f0 = atmFluxWm2.applyAsDouble(BulkIceThermo.T_ZERO_C);
            double tSf = BulkIceThermo.T_ZERO_C;
            double qSupplied = f0;
            if (f0 > 0.0 && rw > 0.0) {
                double lo = BulkIceThermo.T_ZERO_C, hi = 400.0;
                double fHi = atmFluxWm2.applyAsDouble(hi) - (hi - BulkIceThermo.T_ZERO_C) / rw;
                if (Double.isFinite(fHi) && fHi < 0.0) {
                    for (int it = 0; it < 60; it++) {
                        double mid = 0.5 * (lo + hi);
                        double fm = atmFluxWm2.applyAsDouble(mid) - (mid - BulkIceThermo.T_ZERO_C) / rw;
                        if (fm > 0.0) lo = mid; else hi = mid;
                    }
                    tSf = 0.5 * (lo + hi);
                    qSupplied = (tSf - BulkIceThermo.T_ZERO_C) / rw;
                }
            }
            double qNet = qSupplied + gTop * (tTop - BulkIceThermo.T_ZERO_C);
            double qMelt = 0.0, fresh = 0.0, saltOut = 0.0, frozen = 0.0, unused = 0.0;
            AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 5;
            boolean qPos = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_SURF_QNET_POS, qNet > 0.0);
            boolean qNeg = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_SURF_QNET_NEG, qNet < 0.0);
            if (qPos) {
                qMelt = qNet;
                double[] ph = BulkIcePhase.applySurfaceMelt(state, qNet, dt);
                fresh = ph[0]; saltOut = ph[1]; unused = ph[2];
            } else if (qNeg) {
                double[] fz = BulkIcePhase.applyMeltWaterHeatFlux(state, qNet, dt);
                frozen = fz[0]; unused = fz[1];
            }
            return new Result(true, qMelt, fresh, saltOut, frozen, unused,
                    tSf, tIceFull, th.tSnowK, eAfterThermal, true);
        }

        double tMelt = hasSnow ? BulkIceThermo.T_ZERO_C
                : BulkIceThermo.freezingKelvin(state.layerSalinityPsu(top));
        BulkIceSteadyThermal.Result th = BulkIceSteadyThermal.solve(
                hIce, guess, hSnow, guessSnow, bottomTfK, atmFluxWm2, tMelt, maxIter, tol);
        if (!th.converged) {
            return new Result(false, 0.0, 0.0, 0.0, 0.0, 0.0, th.tSfK,
                    mapTemperatures(n, active, na, th.tIceK), th.tSnowK, Double.NaN, false);
        }
        double[] tIceFull = mapTemperatures(n, active, na, th.tIceK);
        syncTemperatures(state, tIceFull, th.tSnowK, hasSnow);
        double eAfterThermal = totalEnergy(state);
        double qMelt = Math.max(0.0, th.qMeltWm2);
        double fresh = 0.0, saltOut = 0.0, unused = 0.0;
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 6;
        if (AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_QMELT_POS, qMelt > 0.0)) {
            double[] ph = BulkIcePhase.applySurfaceMelt(state, qMelt, dt);
            fresh = ph[0]; saltOut = ph[1]; unused = ph[2];
        }
        return new Result(true, qMelt, fresh, saltOut, 0.0, unused, th.tSfK,
                tIceFull, th.tSnowK, eAfterThermal, false);
    }

    private static double[] mapTemperatures(int n, int[] active, int na, double[] tAct) {
        double[] out = new double[n];
        for (int k = 0; k < n; k++) out[k] = Double.NaN;
        for (int a = 0; a < na; a++) out[active[a]] = tAct[a];
        return out;
    }

    private static void syncTemperatures(BulkIceState state, double[] tIceK, double tSnowK,
                                         boolean hasSnow) {
        for (int k = 0; k < state.nIceLayers; k++) {
            double v = state.layerVolumeM[k];
            if (!(v > 1.0e-12)) {
                state.layerEnergyJm2[k] = 0.0;
                continue;
            }
            state.layerEnergyJm2[k] = BulkIceThermo.iceEnergyJm2(v,
                    state.layerSalinityPsu(k), tIceK[k]);
        }
        if (hasSnow) {
            state.snowEnergyJm2 = BulkIceThermo.snowEnergyJm2(state.snowVolumeM, tSnowK);
        }
    }

    public static Result apply(BulkIceState state, double dt, double bottomTfK,
                               DoubleUnaryOperator atmFluxWm2) {
        return apply(state, dt, bottomTfK, atmFluxWm2, 50, 1.0e-9);
    }

    /**
     * 底部通量边界版本：bottomFluxIntoIceWm2>0 表示海洋向冰底传热（W/m² 冰面面积）。
     * 与 {@link #apply} 使用同一套表面相变/融水层/内部温度状态更新，仅底边界由 Tf Dirichlet
     * 改为海洋热通量（供 P28 通量耦合使用）。
     */
    public static Result applyWithBottomFlux(BulkIceState state, double dt,
                                             double bottomFluxIntoIceWm2,
                                             DoubleUnaryOperator atmFluxWm2,
                                             int maxIter, double tol) {
        int baseSub = AdvectionDiffusionSolver.P28_CTX_SUB;
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub;
        boolean entry = state != null && dt > 0.0 && state.areaFraction > 0.0
                && state.totalIceVolumeM() > 1.0e-12 && atmFluxWm2 != null
                && Double.isFinite(bottomFluxIntoIceWm2);
        if (!AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_ENTRY, entry)) {
            return fail();
        }
        int n = state.nIceLayers;
        double area = state.areaFraction;
        int[] active = new int[n];
        int na = 0;
        for (int k = 0; k < n; k++) {
            AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 30 + k;
            if (AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_LAYER,
                    state.layerVolumeM[k] > 1.0e-12)) active[na++] = k;
        }
        if (na == 0) {
            int best = -1;
            double bestV = 0.0;
            for (int k = 0; k < n; k++) {
                double v = state.layerVolumeM[k];
                if (v > bestV) { bestV = v; best = k; }
            }
            if (best >= 0) active[na++] = best;
        }
        if (na == 0) return fail();
        double[] hIce = new double[na];
        double[] guess = new double[na];
        for (int a = 0; a < na; a++) {
            int k = active[a];
            double v = Math.max(0.0, state.layerVolumeM[k]);
            hIce[a] = Math.max(1.0e-6, v / area);
            double tk = state.layerTemperatureK(k);
            guess[a] = Double.isFinite(tk) && tk > 150.0 ? tk : BulkIceThermo.T_ZERO_C;
        }
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 3;
        boolean hasSnow = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_SURF_HASSNOW, state.snowVolumeM > 1.0e-12);
        double hSnow = hasSnow ? state.snowVolumeM / area : 0.0;
        double guessSnow = hasSnow ? state.snowTemperatureK() : 0.0;
        if (!Double.isFinite(guessSnow)) guessSnow = BulkIceThermo.T_ZERO_C;
        int top = active[0];
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 4;
        boolean hasWater = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_SURF_HASWATER, state.meltWaterVolumeM > 1.0e-12);

        if (hasWater) {
            BulkIceSteadyThermal.ConductionResult th = BulkIceSteadyThermal.solveFixedSurfaceWithBottomFlux(
                    hIce, guess, hSnow, guessSnow, bottomFluxIntoIceWm2,
                    BulkIceThermo.T_ZERO_C, maxIter, tol);
            if (!th.converged) return fail();
            double[] tIceFull = mapTemperatures(n, active, na, th.tIceK);
            syncTemperatures(state, tIceFull, th.tSnowK, hasSnow);
            double eAfterThermal = totalEnergy(state);
            double gTop = BulkIceThermal.topConductanceWm2K(hIce, hasSnow ? hSnow : 0.0);
            double tTop = hasSnow ? th.tSnowK : th.tIceK[0];
            double hw = state.meltWaterVolumeM / area;
            double rw = hw > 0.0 ? hw / OceanConstants.K_WATER : 0.0;
            double f0 = atmFluxWm2.applyAsDouble(BulkIceThermo.T_ZERO_C);
            double tSf = BulkIceThermo.T_ZERO_C;
            double qSupplied = f0;
            if (f0 > 0.0 && rw > 0.0) {
                double lo = BulkIceThermo.T_ZERO_C, hi = 400.0;
                double fHi = atmFluxWm2.applyAsDouble(hi) - (hi - BulkIceThermo.T_ZERO_C) / rw;
                if (Double.isFinite(fHi) && fHi < 0.0) {
                    for (int it = 0; it < 60; it++) {
                        double mid = 0.5 * (lo + hi);
                        double fm = atmFluxWm2.applyAsDouble(mid) - (mid - BulkIceThermo.T_ZERO_C) / rw;
                        if (fm > 0.0) lo = mid; else hi = mid;
                    }
                    tSf = 0.5 * (lo + hi);
                    qSupplied = (tSf - BulkIceThermo.T_ZERO_C) / rw;
                }
            }
            double qNet = qSupplied + gTop * (tTop - BulkIceThermo.T_ZERO_C);
            double qMelt = 0.0, fresh = 0.0, saltOut = 0.0, frozen = 0.0, unused = 0.0;
            AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 5;
            boolean qPos = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_SURF_QNET_POS, qNet > 0.0);
            boolean qNeg = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_SURF_QNET_NEG, qNet < 0.0);
            if (qPos) {
                qMelt = qNet;
                double[] ph = BulkIcePhase.applySurfaceMelt(state, qNet, dt);
                fresh = ph[0]; saltOut = ph[1]; unused = ph[2];
            } else if (qNeg) {
                double[] fz = BulkIcePhase.applyMeltWaterHeatFlux(state, qNet, dt);
                frozen = fz[0]; unused = fz[1];
            }
            return new Result(true, qMelt, fresh, saltOut, frozen, unused,
                    tSf, tIceFull, th.tSnowK, eAfterThermal, true);
        }

        double tMelt = hasSnow ? BulkIceThermo.T_ZERO_C
                : BulkIceThermo.freezingKelvin(state.layerSalinityPsu(top));
        BulkIceSteadyThermal.Result th = BulkIceSteadyThermal.solveWithBottomFlux(
                hIce, guess, hSnow, guessSnow, bottomFluxIntoIceWm2,
                atmFluxWm2, tMelt, maxIter, tol);
        if (!th.converged) {
            return new Result(false, 0.0, 0.0, 0.0, 0.0, 0.0, th.tSfK,
                    mapTemperatures(n, active, na, th.tIceK), th.tSnowK, Double.NaN, false);
        }
        double[] tIceFull = mapTemperatures(n, active, na, th.tIceK);
        syncTemperatures(state, tIceFull, th.tSnowK, hasSnow);
        double eAfterThermal = totalEnergy(state);
        double qMelt = Math.max(0.0, th.qMeltWm2);
        double fresh = 0.0, saltOut = 0.0, unused = 0.0;
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 6;
        if (AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_QMELT_POS, qMelt > 0.0)) {
            double[] ph = BulkIcePhase.applySurfaceMelt(state, qMelt, dt);
            fresh = ph[0]; saltOut = ph[1]; unused = ph[2];
        }
        return new Result(true, qMelt, fresh, saltOut, 0.0, unused, th.tSfK,
                tIceFull, th.tSnowK, eAfterThermal, false);
    }

    public static Result applyWithBottomFlux(BulkIceState state, double dt,
                                             double bottomFluxIntoIceWm2,
                                             DoubleUnaryOperator atmFluxWm2) {
        return applyWithBottomFlux(state, dt, bottomFluxIntoIceWm2, atmFluxWm2, 50, 1.0e-9);
    }

    /**
     * 只读诊断/耦合用：在给定底部海洋冰点与大气通量下，求该冰柱的稳态温度廓线与
     * **底部进入海洋的导热通量** [W/m² 冰面面积，正=进入海洋]。
     * 不修改 BulkIceState；与 {@link #apply} 使用同一套稳态热传导/融水层边界。
     * 底部导热：q_ocean = -g_base*(Tf - T_bottom_layer) = g_base*(T_bottom_layer - Tf)，
     * g_base = 2 K_ICE / h_bottom（与 {@link BulkIceThermal#conductionResidualN} 同离散）。
     */
    public static double steadyOceanFluxWm2(BulkIceState state, double bottomTfK,
                                             DoubleUnaryOperator atmFluxWm2,
                                             int maxIter, double tol) {
        int baseSub = AdvectionDiffusionSolver.P28_CTX_SUB;
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub;
        boolean entry = state != null && state.areaFraction > 0.0
                && state.totalIceVolumeM() > 1.0e-12 && atmFluxWm2 != null
                && Double.isFinite(bottomTfK);
        if (!AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_ENTRY, entry)) {
            return Double.NaN;
        }
        int n = state.nIceLayers;
        double area = state.areaFraction;
        int[] active = new int[n];
        int na = 0;
        for (int k = 0; k < n; k++) {
            AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 30 + k;
            if (AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_SURF_LAYER,
                    state.layerVolumeM[k] > 1.0e-12)) active[na++] = k;
        }
        if (na == 0) {
            int best = -1;
            double bestV = 0.0;
            for (int k = 0; k < n; k++) {
                double v = state.layerVolumeM[k];
                if (v > bestV) { bestV = v; best = k; }
            }
            if (best >= 0) active[na++] = best;
        }
        if (na == 0) return Double.NaN;
        double[] hIce = new double[na];
        double[] guess = new double[na];
        for (int a = 0; a < na; a++) {
            int k = active[a];
            double v = Math.max(0.0, state.layerVolumeM[k]);
            hIce[a] = Math.max(1.0e-6, v / area);
            double tk = state.layerTemperatureK(k);
            guess[a] = Double.isFinite(tk) && tk > 150.0 ? tk : bottomTfK;
        }
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 3;
        boolean hasSnow = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_SURF_HASSNOW, state.snowVolumeM > 1.0e-12);
        double hSnow = hasSnow ? state.snowVolumeM / area : 0.0;
        double guessSnow = hasSnow ? state.snowTemperatureK() : 0.0;
        if (!Double.isFinite(guessSnow)) guessSnow = bottomTfK;
        int top = active[0];
        AdvectionDiffusionSolver.P28_CTX_SUB = 10 * baseSub + 4;
        boolean hasWater = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_SURF_HASWATER, state.meltWaterVolumeM > 1.0e-12);
        double[] tIceK;
        if (hasWater) {
            BulkIceSteadyThermal.ConductionResult th = BulkIceSteadyThermal.solveFixedSurfaceTemperature(
                    hIce, guess, hSnow, guessSnow, bottomTfK, BulkIceThermo.T_ZERO_C, maxIter, tol);
            if (!th.converged) return Double.NaN;
            tIceK = th.tIceK;
        } else {
            double tMelt = hasSnow ? BulkIceThermo.T_ZERO_C
                    : BulkIceThermo.freezingKelvin(state.layerSalinityPsu(top));
            BulkIceSteadyThermal.Result th = BulkIceSteadyThermal.solve(
                    hIce, guess, hSnow, guessSnow, bottomTfK, atmFluxWm2, tMelt, maxIter, tol);
            if (!th.converged) return Double.NaN;
            tIceK = th.tIceK;
        }
        int last = na - 1;
        double gBase = 2.0 * OceanConstants.K_ICE / Math.max(1.0e-6, hIce[last]);
        return gBase * (tIceK[last] - bottomTfK);
    }
}
