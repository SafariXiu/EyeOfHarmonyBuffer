package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import java.util.function.DoubleUnaryOperator;

/**
 * 新 N 层冰 + 1 层雪状态的局部隐式能量储存步（不含相变/质量变化）。
 *
 * <p>方程：`(E_new - E_old)/dt = 表面+底部净热流`，热流由 {@link BulkIceThermal}
 * 的同一节点网络给出；用有限差分 Newton 求新温度。
 * 这是季节储存残差的局部核，不是旧零层 thermoStep 的推进路径。
 */
public final class BulkIceThermalStep {

    public static long DIAG_FAIL_NORM = 0, DIAG_FAIL_SOLVE = 0, DIAG_FAIL_LINE = 0, DIAG_FAIL_ITER = 0;

    private BulkIceThermalStep() {}

    /**
     * 局部热-盐一步：先做隐式热储存更新，再做冰内盐的分子扩散。
     * 仍不含相变质量/盐/淡水更新；盐扩散严格守恒。
     */
    public static boolean implicitHeatAndSaltStep(BulkIceState state, double dt, double tfK,
                                                  DoubleUnaryOperator atmFluxWm2,
                                                  int maxIter, double tol) {
        if (!implicitHeatStep(state, dt, tfK, atmFluxWm2, maxIter, tol)) return false;
        BulkIceSaltTransport.diffuse(state, dt);
        return true;
    }

    /** 底边界为给定进入冰的通量时的热-相变结果（不含融水层；P28 底部通量接线用）。 */
    public static final class FluxPhaseResult {
        public final boolean ok;
        public final double qMeltWm2;
        public final double freshWaterKgM2;
        public final double saltToOceanKgM2;
        public final double unusedWm2;
        public final double tSfK;
        public FluxPhaseResult(boolean ok, double qMeltWm2, double freshWaterKgM2,
                               double saltToOceanKgM2, double unusedWm2, double tSfK) {
            this.ok = ok;
            this.qMeltWm2 = qMeltWm2;
            this.freshWaterKgM2 = freshWaterKgM2;
            this.saltToOceanKgM2 = saltToOceanKgM2;
            this.unusedWm2 = unusedWm2;
            this.tSfK = tSfK;
        }
    }

    /**
     * 含时间储存的隐式热-相变一步，底边界为进入冰的通量 qBaseIntoIceWm2（正=海洋→冰）。
     * 表面有融水层时，冰/雪顶面用 0°C 淡水融点边界，融水层按 f0−qIntoIce 做融化/冻结相变；
     * 不满足或未收敛返回 ok=false，调用方回退旧表面步。
     */
    public static FluxPhaseResult phaseStepWithBottomFlux(BulkIceState state, double dt,
                                                          double qBaseIntoIceWm2,
                                                          DoubleUnaryOperator atmFluxWm2,
                                                          int maxIter, double tol) {
        // Algebraically eliminate empty placeholder layers from the transient system.
        if (state != null && state.nIceLayers == 2
                && (state.layerVolumeM[0] == 0) != (state.layerVolumeM[1] == 0)) {
            int k = state.layerVolumeM[0] > 0 ? 0 : 1;
            BulkIceState one = new BulkIceState(1);
            one.areaFraction = state.areaFraction;
            one.layerVolumeM[0] = state.layerVolumeM[k];
            one.layerEnergyJm2[0] = state.layerEnergyJm2[k];
            one.layerSaltKgM2[0] = state.layerSaltKgM2[k];
            one.snowVolumeM = state.snowVolumeM;
            one.snowEnergyJm2 = state.snowEnergyJm2;
            one.meltWaterVolumeM = state.meltWaterVolumeM;
            one.meltWaterEnergyJm2 = state.meltWaterEnergyJm2;
            FluxPhaseResult result = phaseStepWithBottomFlux(one, dt, qBaseIntoIceWm2, atmFluxWm2, maxIter, tol);
            if (result.ok) {
                state.layerVolumeM[k] = one.layerVolumeM[0];
                state.layerEnergyJm2[k] = one.layerEnergyJm2[0];
                state.layerSaltKgM2[k] = one.layerSaltKgM2[0];
                state.snowVolumeM = one.snowVolumeM;
                state.snowEnergyJm2 = one.snowEnergyJm2;
                state.meltWaterVolumeM = one.meltWaterVolumeM;
                state.meltWaterEnergyJm2 = one.meltWaterEnergyJm2;
            }
            return result;
        }
        AdvectionDiffusionSolver.P28_CTX_SUB = 0;
        boolean entryOk = state != null && dt > 0.0 && state.areaFraction > 0.0
                && Double.isFinite(qBaseIntoIceWm2) && atmFluxWm2 != null
                && state.layerVolumeM[0] > 0.0;
        if (!AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_PHASE_ENTRY, entryOk)) {
            return new FluxPhaseResult(false, 0.0, 0.0, 0.0, 0.0, Double.NaN);
        }
        AdvectionDiffusionSolver.P28_CTX_SUB = 0;
        boolean meltwaterSurface = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_PHASE_MW, state.meltWaterVolumeM > 1.0e-12);
        double fixedSurfaceK = meltwaterSurface ? BulkIceThermo.T_ZERO_C : Double.NaN;
        BulkIceState prior = meltwaterSurface ? state.copy() : null;
        double initialFilmHeat = prior == null ? 0 : prior.meltWaterEnergyJm2
                + prior.meltWaterMassKgM2() * OceanConstants.L_FUSION;
        double[] qMelt = new double[1];
        if (!implicitHeatStepInternal(state, dt, Double.NaN, atmFluxWm2, maxIter, tol,
                !meltwaterSurface, qMelt, qBaseIntoIceWm2, fixedSurfaceK)
                && !(!meltwaterSurface
                && solveSnowColumn(state, dt, qBaseIntoIceWm2, atmFluxWm2, tol, qMelt))) {
            // Retry the same storage equations on the melting branch. Accept only if
            // the solved surface can actually supply nonnegative melt energy.
            if (meltwaterSurface) return new FluxPhaseResult(false, 0, 0, 0, 0, Double.NaN);
            BulkIceState trial = state.copy();
            double hs = trial.snowVolumeM / trial.areaFraction;
            boolean snow = hs > 1.0e-12;
            double tm = snow ? BulkIceThermo.T_ZERO_C : BulkIceThermo.freezingKelvin(trial.layerSalinityPsu(0));
            if (!implicitHeatStepInternal(trial, dt, Double.NaN, atmFluxWm2, maxIter, tol,
                    false, null, qBaseIntoIceWm2, tm)) return new FluxPhaseResult(false, 0, 0, 0, 0, Double.NaN);
            double top = snow ? trial.snowTemperatureK() : trial.layerTemperatureK(0);
            double g = BulkIceThermal.topConductanceWm2K(new double[]{trial.layerVolumeM[0] / trial.areaFraction}, hs);
            double melt = atmFluxWm2.applyAsDouble(tm) - g * (tm - top);
            if (!(melt >= 0) || !Double.isFinite(melt) || top > tm)
                return new FluxPhaseResult(false, 0, 0, 0, 0, Double.NaN);
            qMelt[0] = melt;
            System.arraycopy(trial.layerEnergyJm2, 0, state.layerEnergyJm2, 0, state.nIceLayers);
            state.snowEnergyJm2 = trial.snowEnergyJm2;
        }
        int nIce = state.nIceLayers;
        double area = state.areaFraction;
        double[] hThick = new double[nIce];
        for (int k = 0; k < nIce; k++) hThick[k] = state.layerVolumeM[k] / area;
        double hsThick = state.snowVolumeM / area;
        AdvectionDiffusionSolver.P28_CTX_SUB = 0;
        boolean hasSnow = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_PHASE_SNOW, hsThick > 1.0e-12);
        double tTop = hasSnow ? state.snowTemperatureK() : state.layerTemperatureK(0);
        double gTop = BulkIceThermal.topConductanceWm2K(hThick, hasSnow ? hsThick : 0.0);
        double tMelt = hasSnow ? BulkIceThermo.T_ZERO_C
                : BulkIceThermo.freezingKelvin(state.layerSalinityPsu(0));
        if (meltwaterSurface) {
            double qIntoIce = gTop * (BulkIceThermo.T_ZERO_C - tTop);
            double f0 = atmFluxWm2.applyAsDouble(BulkIceThermo.T_ZERO_C);
            double qNet = f0 - qIntoIce;
            // Exhausted liquid cannot keep the surface pinned for the whole step.
            // Solve the dry branch from the initial state, crediting the exact enthalpy
            // released by freezing the film at 0 C as a boundary source, once.
            if (qNet < 0
                    && -qNet * area * dt > initialFilmHeat) {
                BulkIceState dry = prior;
                double mass = dry.meltWaterMassKgM2();
                dry.layerVolumeM[0] += mass / OceanConstants.RHO_ICE;
                dry.layerEnergyJm2[0] -= mass * OceanConstants.L_FUSION;
                dry.meltWaterVolumeM = dry.meltWaterEnergyJm2 = 0;
                double release = initialFilmHeat / (area * dt);
                FluxPhaseResult alt = phaseStepWithBottomFlux(dry, dt, qBaseIntoIceWm2,
                        temp -> atmFluxWm2.applyAsDouble(temp) + release, maxIter, tol);
                if (alt.ok && alt.tSfK <= BulkIceThermo.T_ZERO_C && alt.qMeltWm2 == 0) {
                    System.arraycopy(dry.layerVolumeM, 0, state.layerVolumeM, 0, nIce);
                    System.arraycopy(dry.layerEnergyJm2, 0, state.layerEnergyJm2, 0, nIce);
                    System.arraycopy(dry.layerSaltKgM2, 0, state.layerSaltKgM2, 0, nIce);
                    state.snowEnergyJm2 = dry.snowEnergyJm2;
                    state.meltWaterVolumeM = state.meltWaterEnergyJm2 = 0;
                    return alt;
                }
            }
            AdvectionDiffusionSolver.HeatTrace ht=AdvectionDiffusionSolver.currentHeatTrace();
            if (ht!=null && ht.currentPhase!=null) {
                ht.currentPhase[26]=qIntoIce; ht.currentPhase[27]=qNet;
            }
            double qm = 0.0, fresh = 0.0, salt = 0.0, unused = 0.0;
            AdvectionDiffusionSolver.P28_CTX_SUB = 0;
            boolean qPos = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_PHASE_QNET_POS, qNet > 0.0);
            boolean qNeg = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_PHASE_QNET_NEG, qNet < 0.0);
            if (qPos) {
                qm = qNet;
                double[] ph = BulkIcePhase.applySurfaceMelt(state, qNet, dt);
                fresh = ph[0]; salt = ph[1]; unused = ph[2];
            } else if (qNeg) {
                double[] fz = BulkIcePhase.applyMeltWaterHeatFlux(state, qNet, dt);
                unused = fz[1];
            }
            BulkIceSaltTransport.diffuse(state, dt);
            return new FluxPhaseResult(true, qm, fresh, salt, unused, BulkIceThermo.T_ZERO_C);
        }
        double tSf = BulkIceThermal.surfaceStateKAndMeltWm2(tTop, gTop, atmFluxWm2, tMelt)[0];
        double qm = Math.max(0.0, qMelt[0]);
        AdvectionDiffusionSolver.P28_CTX_SUB = 0;
        boolean qmPos = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_PHASE_QMELT_POS, qm > 0.0);
        double[] phase = qmPos
                ? BulkIcePhase.applySurfaceMelt(state, qm, dt)
                : new double[]{0.0, 0.0, 0.0};
        BulkIceSaltTransport.diffuse(state, dt);
        return new FluxPhaseResult(true, qm, phase[0], phase[1], phase[2], tSf);
    }

    /**
     * 局部热-相变一步：热储存步允许表面融化活动集，随后用 qMelt 做 bulk 相变质量/盐/淡水更新，最后做盐扩散。
     * 返回 BulkIcePhase 的 {freshWaterKgM2, saltToOceanKgM2, unusedWm2}；失败返回 null。
     */
    public static double[] implicitHeatAndPhaseStep(BulkIceState state, double dt, double tfK,
                                                    DoubleUnaryOperator atmFluxWm2,
                                                    int maxIter, double tol) {
        double[] qMelt = new double[1];
        if (!implicitHeatStepInternal(state, dt, tfK, atmFluxWm2, maxIter, tol, true, qMelt,
                Double.NaN, Double.NaN)) return null;
        double[] phase = qMelt[0] > 0.0
                ? BulkIcePhase.applySurfaceMelt(state, qMelt[0], dt)
                : new double[]{0.0, 0.0, 0.0};
        BulkIceSaltTransport.diffuse(state, dt);
        return phase;
    }

    /** 就地更新 state 的 N 层冰/雪内能；保持体积、盐量、雪量不变。 */
    public static boolean implicitHeatStep(BulkIceState state, double dt, double tfK,
                                            DoubleUnaryOperator atmFluxWm2,
                                            int maxIter, double tol) {
        return implicitHeatStepInternal(state, dt, tfK, atmFluxWm2, maxIter, tol, false, null,
                Double.NaN, Double.NaN);
    }

    // Pure ice and snow have linear sensible storage. Eliminate the ice node
    // from backward Euler, then bracket the snow-node balance on its physical interval.
    private static boolean solveSnowColumn(BulkIceState b, double dt, double bottom,
                                           DoubleUnaryOperator air, double tol, double[] melt) {
        if (b.nIceLayers != 1 || b.layerSaltKgM2[0] != 0 || !(b.layerVolumeM[0] > 0)) return false;
        double area = b.areaFraction, hs = b.snowVolumeM / area;
        if (!(hs > 1e-12)) return false;
        double hi = b.layerVolumeM[0] / area;
        double g = 2 * OceanConstants.K_SNOW / hs;
        double link = 2 / (hs / OceanConstants.K_SNOW + Math.max(hi, 1e-6) / OceanConstants.K_ICE);
        double ci = hi * OceanConstants.RHO_ICE * OceanConstants.C_ICE / dt;
        double cs = hs * OceanConstants.RHO_SNOW * OceanConstants.C_ICE / dt;
        double tm = BulkIceThermo.T_ZERO_C;
        double ti0 = tm + (b.layerEnergyJm2[0] / (b.layerVolumeM[0] * OceanConstants.RHO_ICE)
                + OceanConstants.L_FUSION) / OceanConstants.C_ICE;
        double ts0 = b.snowTemperatureK();
        DoubleUnaryOperator ice = ts -> (ci * ti0 + link * ts + bottom) / (ci + link);
        DoubleUnaryOperator balance = ts -> {
            double skin = BulkIceThermal.surfaceStateKAndMeltWm2(ts, g, air, tm)[0];
            return cs * (ts - ts0) + link * (ts - ice.applyAsDouble(ts)) - g * (skin - ts);
        };
        double lo = 180, high = tm;
        if (!(balance.applyAsDouble(lo) <= 0 && balance.applyAsDouble(high) >= 0)) return false;
        while (Math.nextUp(lo) < high) {
            double mid = (lo + high) / 2;
            if (balance.applyAsDouble(mid) > 0) high = mid; else lo = mid;
        }
        double ts = Math.abs(balance.applyAsDouble(lo)) < Math.abs(balance.applyAsDouble(high)) ? lo : high;
        double ti = ice.applyAsDouble(ts);
        double[] skin = BulkIceThermal.surfaceStateKAndMeltWm2(ts, g, air, tm);
        double err = air.applyAsDouble(skin[0]) - g * (skin[0] - ts) - skin[1];
        if (!(ti >= 180 && ti <= tm && Math.abs(err) * area < tol
                && Math.abs(balance.applyAsDouble(ts)) * area < tol)) return false;
        b.layerEnergyJm2[0] = BulkIceThermo.iceEnergyJm2(b.layerVolumeM[0], 0, ti);
        b.snowEnergyJm2 = BulkIceThermo.snowEnergyJm2(b.snowVolumeM, ts);
        melt[0] = skin[1];
        return true;
    }

    private static boolean implicitHeatStepInternal(BulkIceState state, double dt, double tfK,
                                                    DoubleUnaryOperator atmFluxWm2,
                                                    int maxIter, double tol,
                                                    boolean allowSurfacePhase, double[] qMeltOut,
                                                    double qBaseIntoIceWm2, double fixedSurfaceK) {
        if (qMeltOut != null) qMeltOut[0] = 0.0;
        boolean ihsEntry = state != null && dt > 0.0 && state.areaFraction > 0.0;
        AdvectionDiffusionSolver.P28_CTX_SUB = 0;
        if (!AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_IHS_ENTRY, ihsEntry)) return false;
        int nIce = state.nIceLayers;
        double area = state.areaFraction;
        double[] hThick = new double[nIce];
        for (int k = 0; k < nIce; k++) {
            double hk = state.layerVolumeM[k] / area;
            // 零体积层以极小厚度占位，不进入能量储存；热阻可忽略（等价于该层不存在）。
            hThick[k] = hk > 0.0 ? hk : 1.0e-6;
        }
        double hsThick = state.snowVolumeM / area;
        AdvectionDiffusionSolver.P28_CTX_SUB = 0;
        boolean hasSnow = AdvectionDiffusionSolver.branchTape(
                AdvectionDiffusionSolver.BT_IHS_SNOW, hsThick > 1.0e-12);
        double tSnow0 = hasSnow ? state.snowTemperatureK() : 0.0;
        int nVar = nIce + (hasSnow ? 1 : 0);
        double[] t = new double[nVar];
        for (int k = 0; k < nIce; k++) {
            double tk = state.layerTemperatureK(k);
            AdvectionDiffusionSolver.P28_CTX_SUB = k;
            boolean layerPos = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_IHS_LAYER, state.layerVolumeM[k] > 0.0);
            if (!layerPos || !Double.isFinite(tk)) {
                tk = Double.isFinite(tfK) ? tfK : OceanConstants.T_ICE0;
            }
            t[k] = tk;
        }
        if (hasSnow) t[nIce] = tSnow0;
        double[] eIceOld = new double[nIce];
        for (int k = 0; k < nIce; k++) eIceOld[k] = state.layerEnergyJm2[k];
        double eSnowOld = state.snowEnergyJm2;
        AdvectionDiffusionSolver.HeatTrace trace=AdvectionDiffusionSolver.currentHeatTrace();
        double[] sample=trace==null ? null : trace.currentPhase;
        for (int it = 0; it < maxIter; it++) {
            double[] r = residual(state, t, hasSnow, hThick, hsThick, nIce,
                    eIceOld, eSnowOld, dt, tfK, atmFluxWm2, area, qBaseIntoIceWm2, fixedSurfaceK);
            double norm = norm(r);
            if (sample!=null) {
                sample[8]=it; sample[9]=norm; sample[10]=r[0]; sample[11]=hasSnow ? r[nIce] : 0;
            }
            if (!Double.isFinite(norm)) { DIAG_FAIL_NORM++; return false; }
            if (norm < tol) {
                double qMelt = 0.0;
                if (!Double.isFinite(fixedSurfaceK)) {
                    double topT = hasSnow ? t[nIce] : t[0];
                    double gTop = hasSnow ? 2.0 * OceanConstants.K_SNOW / hsThick
                            : 2.0 * OceanConstants.K_ICE / hThick[0];
                    double tMeltConv = hasSnow ? BulkIceThermo.T_ZERO_C
                            : BulkIceThermo.freezingKelvin(state.layerSalinityPsu(0));
                    qMelt = BulkIceThermal.surfaceStateKAndMeltWm2(topT, gTop, atmFluxWm2, tMeltConv)[1];
                    AdvectionDiffusionSolver.P28_CTX_SUB = 20;
                    if (AdvectionDiffusionSolver.branchTape(
                            AdvectionDiffusionSolver.BT_IHS_REJECT, qMelt > 0.0 && !allowSurfacePhase)) {
                        // 表面已在融点且有未兑现潜热：拒绝静默混过去，交给相变模块。
                        return false;
                    }
                }
                if (qMeltOut != null) qMeltOut[0] = Math.max(0.0, qMelt);
                for (int k = 0; k < nIce; k++) {
                    AdvectionDiffusionSolver.P28_CTX_SUB = 10 + k;
                    if (AdvectionDiffusionSolver.branchTape(
                            AdvectionDiffusionSolver.BT_IHS_LAYER_WRITE, state.layerVolumeM[k] > 0.0)) {
                        state.layerEnergyJm2[k] = BulkIceThermo.iceEnergyJm2(
                                state.layerVolumeM[k], state.layerSalinityPsu(k), t[k]);
                    } else {
                        state.layerEnergyJm2[k] = 0.0;
                    }
                }
                state.snowEnergyJm2 = hasSnow
                        ? BulkIceThermo.snowEnergyJm2(state.snowVolumeM, t[nIce]) : 0.0;
                return true;
            }
            double[][] jac = new double[nVar][nVar];
            double eps = 1.0e-4;
            for (int col = 0; col < nVar; col++) {
                double[] tp = t.clone();
                tp[col] += eps;
                double[] rp = residual(state, tp, hasSnow, hThick, hsThick, nIce,
                        eIceOld, eSnowOld, dt, tfK, atmFluxWm2, area, qBaseIntoIceWm2, fixedSurfaceK);
                for (int row = 0; row < nVar; row++) jac[row][col] = (rp[row] - r[row]) / eps;
            }
            double[] step = solve(jac, r);
            if (step == null) { DIAG_FAIL_SOLVE++; return false; }
            double alpha = 1.0;
            boolean accepted = false;
            for (int ls = 0; ls < 12; ls++) {
                double[] tTrial = new double[nVar];
                for (int k = 0; k < nVar; k++) {
                    tTrial[k] = Math.max(180.0, t[k] - alpha * step[k]);
                }
                double[] rTrial = residual(state, tTrial, hasSnow, hThick, hsThick, nIce,
                        eIceOld, eSnowOld, dt, tfK, atmFluxWm2, area, qBaseIntoIceWm2, fixedSurfaceK);
                if (norm(rTrial) < norm) {
                    t = tTrial;
                    accepted = true;
                    break;
                }
                alpha *= 0.5;
            }
            if (!accepted) {
                if (sample!=null) sample[8]=-it-1;
                if (Double.isFinite(fixedSurfaceK) && Double.isFinite(qBaseIntoIceWm2)
                        && fixedFilmIncrements(state, hThick, hasSnow ? hsThick : 0, fixedSurfaceK,
                                qBaseIntoIceWm2, dt, maxIter, tol)) return true;
                DIAG_FAIL_LINE++; return false;
            }
        }
        DIAG_FAIL_ITER++;
        return false;
    }

    // A short pinned-film step can stall in T because E(T)-Eold loses digits.
    // Iterate in energy increments, verifying the same implicit flux equation at
    // the temperatures recovered from the stored energies. No tolerance change.
    private static boolean fixedFilmIncrements(BulkIceState state, double[] h, double hs,
            double surface, double base, double dt, int maxIter, double tol) {
        int n = h.length;
        for (double v : state.layerVolumeM) if (!(v > 0)) return false;
        BulkIceState trial = state.copy();
        double[] temperatures = new double[n], increment = new double[n + (hs > 0 ? 1 : 0)];
        for (int it = 0; it < maxIter; it++) {
            for (int k = 0; k < n; k++) {
                temperatures[k] = trial.layerTemperatureK(k);
                if (!(temperatures[k] >= 180 && temperatures[k] < BulkIceThermo.liquidEndpoint(trial.layerSalinityPsu(k))))
                    return false;
            }
            double snow = hs > 0 ? trial.snowTemperatureK() : 0;
            if (hs > 0 && !(snow >= 180 && snow <= BulkIceThermo.T_ZERO_C)) return false;
            double[] flux = BulkIceThermal.conductionResidualNFlux(h, temperatures, hs, snow, surface, base);
            double norm2 = 0;
            for (int k = 0; k < increment.length; k++) {
                double residual = increment[k] / dt - state.areaFraction * flux[k];
                norm2 += residual * residual;
                increment[k] = dt * state.areaFraction * flux[k];
            }
            if (!Double.isFinite(norm2)) return false;
            if (it > 0 && Math.sqrt(norm2) < tol) {
                System.arraycopy(trial.layerEnergyJm2, 0, state.layerEnergyJm2, 0, n);
                state.snowEnergyJm2 = trial.snowEnergyJm2;
                return true;
            }
            for (int k = 0; k < n; k++) trial.layerEnergyJm2[k] = state.layerEnergyJm2[k] + increment[k];
            if (hs > 0) trial.snowEnergyJm2 = state.snowEnergyJm2 + increment[n];
        }
        return false;
    }

    private static double[] residual(BulkIceState state, double[] t, boolean hasSnow,
                                     double[] hThick, double hsThick, int nIce,
                                     double[] eIceOld, double eSnowOld, double dt, double tfK,
                                     DoubleUnaryOperator atmFluxWm2, double area, double qBaseIntoIceWm2,
                                     double fixedSurfaceK) {
        double[] tIce = new double[nIce];
        System.arraycopy(t, 0, tIce, 0, nIce);
        double tSnow = hasSnow ? t[nIce] : 0.0;
        double tMelt = hasSnow ? BulkIceThermo.T_ZERO_C
                : BulkIceThermo.freezingKelvin(state.layerSalinityPsu(0));
        double[] r;
        if (Double.isFinite(fixedSurfaceK)) {
            r = Double.isFinite(qBaseIntoIceWm2)
                    ? BulkIceThermal.conductionResidualNFlux(hThick, tIce,
                            hasSnow ? hsThick : 0.0, tSnow, fixedSurfaceK, qBaseIntoIceWm2)
                    : BulkIceThermal.conductionResidualN(hThick, tIce,
                            hasSnow ? hsThick : 0.0, tSnow, tfK, fixedSurfaceK);
        } else {
            r = Double.isFinite(qBaseIntoIceWm2)
                    ? BulkIceThermal.steadyResidualNFlux(hThick, tIce, hasSnow ? hsThick : 0.0,
                            tSnow, qBaseIntoIceWm2, atmFluxWm2, tMelt)
                    : BulkIceThermal.steadyResidualN(hThick, tIce, hasSnow ? hsThick : 0.0,
                            tSnow, tfK, atmFluxWm2, tMelt);
            if (hasSnow) {
                // At a free surface root F_atm = G_top (Ts - T_snow). For a thin
                // snow layer the RHS loses digits. Exclude clamps and non-roots.
                double gTop=BulkIceThermal.topConductanceWm2K(hThick,hsThick);
                double ts=BulkIceThermal.surfaceStateKAndMeltWm2(tSnow,gTop,atmFluxWm2,tMelt)[0];
                if (ts>180.0 && ts<tMelt) {
                    double f=atmFluxWm2.applyAsDouble(ts);
                    double mismatch=f-gTop*(ts-tSnow);
                    if (Math.abs(mismatch)<=4*gTop*Math.ulp(ts)+4*Math.ulp(f))
                        r[nIce]+=mismatch;
                }
            }
        }
        double[] out = new double[nIce + (hasSnow ? 1 : 0)];
        for (int k = 0; k < nIce; k++) {
            double eNew = BulkIceThermo.iceEnergyJm2(state.layerVolumeM[k],
                    state.layerSalinityPsu(k), tIce[k]);
            out[k] = (eNew - eIceOld[k]) / dt - area * r[k];
        }
        if (hasSnow) {
            double eSnowNew = BulkIceThermo.snowEnergyJm2(state.snowVolumeM, tSnow);
            out[nIce] = (eSnowNew - eSnowOld) / dt - area * r[nIce];
        }
        return out;
    }

    private static double norm(double[] r) {
        double n = 0.0;
        for (double x : r) n += x * x;
        return Math.sqrt(n);
    }

    /** 小型 Gauss 消元（部分主元）；N 层+雪最多几个变量。 */
    private static double[] solve(double[][] a, double[] b) {
        int n = b.length;
        double[][] m = new double[n][n + 1];
        for (int i = 0; i < n; i++) {
            System.arraycopy(a[i], 0, m[i], 0, n);
            m[i][n] = b[i];
        }
        for (int col = 0; col < n; col++) {
            int piv = col;
            for (int i = col + 1; i < n; i++) {
                if (Math.abs(m[i][col]) > Math.abs(m[piv][col])) piv = i;
            }
            if (Math.abs(m[piv][col]) < 1.0e-30) return null;
            double[] tmp = m[col]; m[col] = m[piv]; m[piv] = tmp;
            for (int i = col + 1; i < n; i++) {
                double f = m[i][col] / m[col][col];
                for (int j = col; j <= n; j++) m[i][j] -= f * m[col][j];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = m[i][n];
            for (int j = i + 1; j < n; j++) s -= m[i][j] * x[j];
            if (Math.abs(m[i][i]) < 1.0e-30) return null;
            x[i] = s / m[i][i];
        }
        return x;
    }
}
