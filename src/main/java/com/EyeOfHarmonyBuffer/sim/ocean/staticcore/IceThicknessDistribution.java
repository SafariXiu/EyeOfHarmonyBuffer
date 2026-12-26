package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import java.util.function.DoubleUnaryOperator;

/**
 * Standard 5-category ice thickness distribution (ITD) skeleton.
 *
 * <p>This is the Phase 2c structure: area/volume/snow per thickness category, instead
 * of forcing frazil into one bulk ice state. It is deliberately not wired into the
 * production path yet. The category bounds are a numerical discretization (CICE-like
 * 0.1/0.3/0.7/1.5 m); they are not physical constants and can be revisited.
 *
 * <p>Units: area is grid-cell fraction; volume is grid-cell mean ice volume (m);
 * snow is grid-cell mean snow volume (m snow). Ice thickness in a category is
 * h = volume / max(area, eps).
 */
public final class IceThicknessDistribution {

    public static final int NCAT = 5;
    public static final double[] BOUNDS = {0.0, 0.1, 0.3, 0.7, 1.5, Double.POSITIVE_INFINITY};
    public static final double EPS = 1.0e-12;
    /** A-1: minimum thickness of new frazil ice [m] (CICE ice_therm_itd.F90: hfrazilmin = 0.05). */
    public static final double H_FRAZIL_MIN = 0.05;

    public final double[][] area;    // [cat][js]
    public final double[][] volume;  // [cat][js]
    public final double[][] snow;    // [cat][js]
    /** 雪→冰形成的雪冰体积（0 psu），按档；0 ≤ fresh[c][js] ≤ volume[c][js]。 */
    public final double[][] fresh;   // [cat][js]
    /**
     * 新焓/盐/卤水/淡水热力学状态（N 层可扩展，当前每档 2 层冰+1 层雪）。
     * 旧零层 thermoStep 尚未填充它；新局部热力求解器接入后成为唯一状态源。
     */
    public final BulkIceState[] thermo;   // [cat * n2 + js]
    private final double[] remapA = new double[NCAT];
    private final double[] remapV = new double[NCAT];
    private final double[] remapS = new double[NCAT];
    private final double[] remapF = new double[NCAT];
    private final int[] remapT = new int[NCAT];
    private final int n2;
    /** True once categories have been populated from the bulk state. */
    public boolean initialized = false;
    // Only geometry-only states use the legacy area/volume cutoff. Positive thermal
    // inventories must be transferred by a physical process, never dropped as noise.
    private double emptyLimit() { return thermoActive ? 0.0 : EPS; }

    /** True once the new bulk thermal state array has been populated (skip remap/scale work otherwise). */
    private boolean thermoActive = false;
    /** Area-weighted surface temperature of the last thermoSurfaceStep call [K] (NaN if none). */
    public double lastAreaWeightedSurfaceTempK = Double.NaN;

    // Radiative geometry only: retained water has already undergone drainage and freezing.
    // Do not feed it through the legacy retention/freezing factors a second time.
    private static double pondFraction(BulkIceState b, double area) {
        if (!AdvectionDiffusionSolver.MELT_POND_CESM_ON) return 0;
        if (!(area > EPS) || !(b.meltWaterVolumeM > 0) || !(b.totalIceVolumeM() > EPS)) return 0;
        double aspect = MeltPondCesm.PNDASPECT;
        double extent = Math.sqrt(b.meltWaterVolumeM / (area * aspect));
        double limit = MeltPondCesm.DPTHHI * b.totalIceVolumeM() / (area * aspect);
        return Math.min(1.0, Math.min(extent, limit));
    }

    private void syncThermalPonds(OceanState st, int js) {
        if (!thermoActive) return;
        double covered = 0, represented = 0;
        for (int c = 0; c < NCAT; c++) {
            BulkIceState b = thermoState(c, js);
            double p = pondFraction(b, b.areaFraction);
            covered += b.areaFraction * p;
            represented += b.areaFraction * p * p * MeltPondCesm.PNDASPECT;
        }
        st.meltPondArea[js] = covered;
        st.meltPondDepth[js] = covered > 0 ? represented / covered : 0;
    }
    // Implicit resistance of the newly frozen film: Q = dT / (R0 + dh/k).
    // The film supplies Q - Fatm from sensible heat first, then freezing.
    private static double filmFlux(BulkIceState b, double tf, double dt, double q, DoubleUnaryOperator flux) {
        if (!(b.meltWaterVolumeM > EPS) || !(q > 0)) return q;
        double dT = BulkIceThermo.T_ZERO_C - tf;
        if (!(dT > 0)) return q;
        double air = flux.applyAsDouble(BulkIceThermo.T_ZERO_C);
        double sensible = b.meltWaterEnergyJm2 / (b.areaFraction * dt);
        double onset = air + sensible;
        if (!(q > onset)) return q;
        double maxGrowth = b.meltWaterMassKgM2() / (b.areaFraction * OceanConstants.RHO_ICE);
        double lo = 0, hi = maxGrowth;
        double resistance = dT / q;
        while (Math.nextUp(lo) < hi) {
            double dh = lo + (hi - lo) * 0.5;
            double bottom = dT / (resistance + dh / OceanConstants.K_ICE);
            double release = dh * OceanConstants.RHO_ICE * OceanConstants.L_FUSION / dt;
            if (bottom > onset + release) lo = dh; else hi = dh;
        }
        return dT / (resistance + hi / OceanConstants.K_ICE);
    }


    /** Area-weighted surface saturation humidity of the last thermoSurfaceStep call [kg/kg]. */
    public double lastAreaWeightedSurfaceQsat = Double.NaN;
    /** 逐档表面面积分数/比湿（供 ABL 有效比湿按分项截断聚合）。 */
    public double[] lastCatAreaFraction = null;
    public double[] lastCatSurfaceQsat = null;
    /** 诊断： enthalpy 路径 eligibility/成功计数 */
    public void resetActualOceanFlux(int n) {
        if (actualOceanFluxWm2 == null || actualOceanFluxWm2.length != n) {
            actualOceanFluxWm2 = new double[n];
        } else {
            java.util.Arrays.fill(actualOceanFluxWm2, 0.0);
        }
    }

    public static long DIAG_ENTH_ELIGIBLE = 0;
    public static long DIAG_ENTH_DONE = 0;
    public static long DIAG_ENTH_ALLICE = 0;
    public static long DIAG_ENTH_LOWMW = 0;
    public static long DIAG_ENTH_SKIP_QC = 0;
    public static long DIAG_ENTH_SKIP_TOP= 0;
    public static long DIAG_ENTH_FAIL = 0;
    public static long DIAG_ENTH_FAIL_MW = 0;
    public static long DIAG_ENTH_FAIL_DRY = 0;
    /** 本季 Stage B 逐子步实际海洋侧底通量（qOcean*a*dt 累计，J/m² 网格平均）。 */
    public double[] actualOceanFluxWm2 = null;

    public IceThicknessDistribution(OceanGrid g) {
        n2 = g.nx * g.ny;
        area = new double[NCAT][n2];
        volume = new double[NCAT][n2];
        snow = new double[NCAT][n2];
        fresh = new double[NCAT][n2];
        thermo = new BulkIceState[NCAT * n2];
        for (int k = 0; k < thermo.length; k++) thermo[k] = new BulkIceState(2);
    }

    /** 新热力学状态（某档/某格）。旧路径不读写它。 */
    public BulkIceState thermoState(int c, int js) {
        return thermo[c * n2 + js];
    }

    /** 是否已填充新热力学状态（未启用时旧路径不做额外工作）。 */
    public boolean hasThermoState() {
        return thermoActive;
    }

    /** 用给定温度/盐度初始化新状态（供新局部热力求解器/过渡种子使用）。 */
    public void initializeThermoState(double iceTempK, double snowTempK) {
        for (int c = 0; c < NCAT; c++) {
            for (int js = 0; js < n2; js++) {
                BulkIceState s = thermo[c * n2 + js];
                double v = volume[c][js];
                double a = area[c][js];
                if (v <= EPS || a <= EPS) { s.clear(); continue; }
                s.setLayersUniform(a, v, OceanConstants.S_ICE_BULK,
                        iceTempK, snow[c][js], snowTempK);
            }
        }
        thermoActive = true;
    }

    /**
     * 新路径单格表面热力步（供生产切换接线）：对每档新状态用 forcing 快照构造 F_atm(T)，
     * 调用 BulkIceSurfaceStep 并把面积/体积/雪写回 ITD 档位；不收敛直接抛异常（不得静默丢能）。
     * 注意：海洋侧盐/淡水/焓通量记账尚未在此并入 P28 Stage B/C（接线时须一并处理）。
     */
    public BulkIceSurfaceStep.Result thermoSurfaceStep(OceanState st, SeaSurfaceForcing f, double theta,
                                                       double dt, double tf, int i, int j, int js) {
        return thermoSurfaceStep(st, f, theta, dt, tf, i, j, js, dt);
    }

    /** fluxWindowSeconds 为本通量账的平均窗口（季长）；dt 为本次子步长。 */
    public BulkIceSurfaceStep.Result thermoSurfaceStep(OceanState st, SeaSurfaceForcing f, double theta,
                                                       double dt, double tf, int i, int j, int js,
                                                       double fluxWindowSeconds) {
        return thermoSurfaceStep(st, f, theta, dt, tf, i, j, js, fluxWindowSeconds, null);
    }

    /** 带逐档海洋→冰底热通量输入（catOceanFluxWm2[c] 正=进入海洋 W/m² 冰面面积；非有限值回退旧底 Tf 边界）。 */
    public BulkIceSurfaceStep.Result thermoSurfaceStep(OceanState st, SeaSurfaceForcing f, double theta,
                                                       double dt, double tf, int i, int j, int js,
                                                       double fluxWindowSeconds, double[] catOceanFluxWm2) {
        return thermoSurfaceStep(st, f, theta, dt, tf, i, j, js, fluxWindowSeconds, catOceanFluxWm2, false);
    }

    BulkIceSurfaceStep.Result thermoSurfaceStep(OceanState st, SeaSurfaceForcing f, double theta,
                                               double dt, double tf, int i, int j, int js,
                                               double fluxWindowSeconds, double[] catOceanFluxWm2, boolean settleBottom) {
        double bottomHeat = 0;
        if (!thermoActive) return null;
        OceanGrid g = st.grid;
        int x = (int) Math.round(g.xOf(i));
        int z = (int) Math.round(g.zOf(j));
        Object snap = f.atmSnapshot(x, z, theta);
        BulkIceSurfaceStep.Result last = null;
        double waterOut = 0.0, saltOut = 0.0, enthalpyOut = 0.0;
        double tsfWeighted = 0.0, tsfArea = 0.0, qsatWeighted = 0.0;
        lastAreaWeightedSurfaceTempK = Double.NaN;
        lastAreaWeightedSurfaceQsat = Double.NaN;
        if (lastCatAreaFraction == null || lastCatAreaFraction.length < NCAT) {
            lastCatAreaFraction = new double[NCAT];
            lastCatSurfaceQsat = new double[NCAT];
        }
        java.util.Arrays.fill(lastCatAreaFraction, 0.0);
        java.util.Arrays.fill(lastCatSurfaceQsat, Double.NaN);
        int q0 = st.idx(i, j, 0);
        for (int c = 0; c < NCAT; c++) {
            BulkIceState s = thermo[c * n2 + js];
            AdvectionDiffusionSolver.P28_CTX_C = c;
            AdvectionDiffusionSolver.P28_CTX_SUB = 0;
            if (!AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_TS_AREA, !(s.areaFraction <= EPS))) continue;
            if (!AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_TS_PRESENT,
                    (s.totalIceVolumeM() > EPS) || (s.snowVolumeM > EPS))) {
                if (AdvectionDiffusionSolver.branchTape(
                        AdvectionDiffusionSolver.BT_TS_MW_EPS, s.meltWaterVolumeM > EPS)) {
                    // 无冰无雪时表面融水不能滞留：整层返回海洋（淡水+焓），不造盐。
                    waterOut += OceanConstants.RHO_FRESH * s.meltWaterVolumeM;
                    enthalpyOut += s.meltWaterEnergyJm2;
                    s.meltWaterVolumeM = 0.0;
                    s.meltWaterEnergyJm2 = 0.0;
                }
                continue;
            }
            double a = Math.max(EPS, s.areaFraction);
            double h = Math.max(0.05, s.totalIceVolumeM() / a);
            double hs = s.snowVolumeM / a;
            double pond = pondFraction(s, a);
            final double hh = h, hss = hs, pp = pond;
            DoubleUnaryOperator flux = T -> f.netHeatFluxWm2Snap(snap, x, z, theta, T,
                    1.0, hh, hss, pp);
            double iceVolBeforeSurface = P28EnergyLedger.ON ? s.totalIceVolumeM() : 0.0;
            double stateEnergyBefore = P28EnergyLedger.ON ? s.totalInternalEnergyJm2() : 0.0;
            double qcSteady;
            try {
                qcSteady = (catOceanFluxWm2 != null && c < catOceanFluxWm2.length
                        && Double.isFinite(catOceanFluxWm2[c]))
                        ? catOceanFluxWm2[c]
                        : BulkIceSurfaceStep.steadyOceanFluxWm2(s, tf, flux, 50, 1.0e-9);
            } catch (BulkIceThermal.SurfaceFailure ex) {
                throw iceFailure(ex, "substep-bottom", js, c, x, z, theta, a, h, hs);
            }
            if (catOceanFluxWm2 == null) qcSteady = filmFlux(s, tf, dt, qcSteady, flux);
            boolean enthalpyDone = false;
            AdvectionDiffusionSolver.HeatTrace phaseTrace=AdvectionDiffusionSolver.currentHeatTrace();
            double[] sample=null;
            if (phaseTrace!=null && js==phaseTrace.column) {
                int season=(int)Math.round(2*theta/Math.PI)&3;
                // Counterfactual on the pinned liquid surface only: Qatm is evaluated at 0 C.
                if (AdvectionDiffusionSolver.P28_EXPLICIT_T_ON && phaseTrace.reference!=null
                        && phaseTrace.phaseHold!=0 && season==phaseTrace.replaceSeason && s.meltWaterVolumeM>1e-12) {
                    double[] ref=phaseTrace.reference.phase[season][phaseTrace.step][c];
                    if (ref!=null && ref[4]>1e-12 && ref[12]==1 && ref[13]==BulkIceThermo.T_ZERO_C) {
                        if ((phaseTrace.phaseHold&1)!=0) qcSteady=ref[7];
                        if ((phaseTrace.phaseHold&2)!=0) {
                            DoubleUnaryOperator real=flux;
                            flux=T->T==BulkIceThermo.T_ZERO_C ? ref[19] : real.applyAsDouble(T);
                        }
                        phaseTrace.heldSteps++;
                    }
                }
                sample=new double[]{a,s.layerVolumeM[0],s.layerVolumeM[1],s.snowVolumeM,s.meltWaterVolumeM,
                        s.layerTemperatureK(0),s.snowTemperatureK(),qcSteady,0,Double.NaN,0,0,0,0,
                        s.totalMassKgM2(),s.totalInternalEnergyJm2(),0,0,0,0,0,0,0,0,0,0,0,0};
                phaseTrace.phase[(int)Math.round(2*theta/Math.PI)&3][phaseTrace.step][c]=sample;
            }
            boolean qcFinite = AdvectionDiffusionSolver.observeBranch(
                    AdvectionDiffusionSolver.OBS_QC_FINITE, Double.isFinite(qcSteady));
            if (qcFinite) {
                {
                    boolean hadMeltWater = AdvectionDiffusionSolver.branchTape(
                            AdvectionDiffusionSolver.BT_TS_HADMW, s.meltWaterVolumeM > 1.0e-12);
                    DIAG_ENTH_ELIGIBLE++;
                    if (!(s.layerVolumeM[0] > 0.0)) DIAG_ENTH_SKIP_TOP++;
                    BulkIceThermalStep.FluxPhaseResult er;
                    if (sample!=null) phaseTrace.currentPhase=sample;
                    try { er=BulkIceThermalStep.phaseStepWithBottomFlux(s, dt, -qcSteady, flux, 50, 1.0e-9); }
                    catch (BulkIceThermal.SurfaceFailure ex) {
                        throw iceFailure(ex, "transient", js, c, x, z, theta, a, h, hs);
                    }
                    finally { if (sample!=null) phaseTrace.currentPhase=null; }
                    AdvectionDiffusionSolver.observeBranch(AdvectionDiffusionSolver.OBS_ER_OK, er.ok);
                    if (!er.ok) {
                        DIAG_ENTH_FAIL++;
                        if (hadMeltWater) DIAG_ENTH_FAIL_MW++; else DIAG_ENTH_FAIL_DRY++;
                    }
                    if (er.ok && Double.isFinite(er.tSfK)) {
                        int nIce = s.nIceLayers;
                        double[] tIce = new double[nIce];
                        double eAfter = s.totalInternalEnergyJm2();
                        for (int k = 0; k < nIce; k++) tIce[k] = s.layerTemperatureK(k);
                        double tSnow = s.snowVolumeM > 1.0e-12 ? s.snowTemperatureK() : Double.NaN;
                        last = new BulkIceSurfaceStep.Result(true, er.qMeltWm2,
                                er.freshWaterKgM2, er.saltToOceanKgM2, 0.0, er.unusedWm2,
                                er.tSfK, tIce, tSnow, eAfter, false);
                        enthalpyDone = true;
                        DIAG_ENTH_DONE++;
                    }
                }
            } else {
                DIAG_ENTH_SKIP_QC++;
            }
            if (!enthalpyDone) {
                try {
                        if (Double.isFinite(qcSteady)) {
                            AdvectionDiffusionSolver.P28_CTX_SUB = 1;
                            last = BulkIceSurfaceStep.applyWithBottomFlux(s, dt, -qcSteady, flux);
                        } else {
                            AdvectionDiffusionSolver.P28_CTX_SUB = 2;
                            last = BulkIceSurfaceStep.apply(s, dt, tf, flux);
                        }
                } catch (BulkIceThermal.SurfaceFailure ex) {
                    throw iceFailure(ex, "fallback", js, c, x, z, theta, a, h, hs);
                }
            }
            if (sample!=null && last!=null) {
                sample[12]=enthalpyDone ? 1 : qcFinite ? 2 : 3;
                sample[13]=last.tSfK;
            }
            AdvectionDiffusionSolver.observeBranch(AdvectionDiffusionSolver.OBS_ENTH_DONE, enthalpyDone);
            // 表面步未消费的剩余热（全部冰/雪已融完，或融水全部冻完后的过冷）：
            // 不能静默丢弃。正剩余随淡水泵回海洋；负剩余施加到顶层冰内能（须在表面步能量诊断之前，
            // 否则 ΔE 漏掉这部分储热）。
            boolean lastConv = AdvectionDiffusionSolver.observeBranch(
                    AdvectionDiffusionSolver.OBS_LAST_CONV, last != null && last.converged);
            AdvectionDiffusionSolver.P28_CTX_SUB = 2;
            boolean unusedNz = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_UNUSED_NZ, last != null && last.converged
                    && Double.isFinite(last.unusedWm2) && last.unusedWm2 != 0.0);
            boolean unusedPos = AdvectionDiffusionSolver.branchTape(
                    AdvectionDiffusionSolver.BT_UNUSED_POS, last != null && last.converged
                    && last.unusedWm2 > 0.0);
            if (lastConv && unusedNz) {
                if (unusedPos) {
                    enthalpyOut += last.unusedWm2 * a * dt;
                    if (P28EnergyLedger.ON) {
                        P28EnergyLedger.addDiagIceSurfUnusedOcean(
                                last.unusedWm2 * a * g.cellAreaM2(j) * dt);
                    }
                } else {
                    int topActU = -1;
                    for (int kU = 0; kU < s.nIceLayers; kU++) {
                        if (s.layerVolumeM[kU] > 1.0e-12) { topActU = kU; break; }
                    }
                    if (topActU >= 0) s.layerEnergyJm2[topActU] += last.unusedWm2 * a * dt;
                }
            }
            if (sample!=null && lastConv) {
                sample[16]=s.totalIceVolumeM(); sample[17]=s.meltWaterVolumeM;
                sample[18]=s.totalMassKgM2()-sample[14]+last.saltToOceanKgM2;
                sample[19]=flux.applyAsDouble(last.tSfK);
                sample[20]=(s.totalInternalEnergyJm2()-sample[15])/(a*dt);
                sample[21]=sample[20]-(sample[19]-qcSteady-Math.max(0,last.unusedWm2));
                sample[22]=last.unusedWm2;
            }
            if (P28EnergyLedger.ON && last != null && last.converged) {
                P28EnergyLedger.addDiagIceSurfStepDEnergy((s.totalInternalEnergyJm2() - stateEnergyBefore)
                        * g.cellAreaM2(j));
                double iceVolAfterSurface = s.totalIceVolumeM();
                P28EnergyLedger.addIceThermoLatent(-OceanConstants.RHO_ICE * OceanConstants.L_FUSION
                        * (iceVolAfterSurface - iceVolBeforeSurface) * g.cellAreaM2(j));
                int lastAct = -1;
                for (int k = 0; k < s.nIceLayers; k++) {
                    if (s.layerVolumeM[k] > 1.0e-12) lastAct = k;
                }
                if (lastAct >= 0 && last.tIceK != null && last.tIceK.length > lastAct
                        && Double.isFinite(last.tIceK[lastAct])) {
                    double qOcean;
                    if (enthalpyDone && Double.isFinite(qcSteady)) {
                        // 焓步的底边界通量是显式给定的 ocean→ice 通量（正=进入海洋），
                        // 实际交换按该给定通量记账；不能用瞬态温度反算稳态底导热。
                        qOcean = qcSteady;
                    } else {
                        double hLast = Math.max(1.0e-6, s.layerVolumeM[lastAct] / Math.max(EPS, s.areaFraction));
                        double gB = 2.0 * OceanConstants.K_ICE / hLast;
                        qOcean = gB * (last.tIceK[lastAct] - tf);
                    }
                    P28EnergyLedger.addDiagIceCondActual(qOcean * a * g.cellAreaM2(j) * dt);
                    // 逐档路径表面能量差拆分（用于定位 SURFSTEP_ENERGY_MISMATCH 来源）
                    double dEcat = (s.totalInternalEnergyJm2() - stateEnergyBefore) * g.cellAreaM2(j);
                    double qAtmCat = flux.applyAsDouble(last.tSfK) * dt * a * g.cellAreaM2(j);
                    double unusedOceanCat = last.unusedWm2 > 0.0
                            ? last.unusedWm2 * a * g.cellAreaM2(j) * dt : 0.0;
                    double misCat = dEcat - (qAtmCat - unusedOceanCat - qOcean * a * g.cellAreaM2(j) * dt);
                    if (enthalpyDone) P28EnergyLedger.addDiagEnthSurfMismatch(misCat);
                    else P28EnergyLedger.addDiagFallbackSurfMismatch(misCat);
                }
            }
            if (lastConv && Double.isFinite(qcSteady)) {
                // Both enthalpy and fixed-flux fallback used this imposed flux, even on melt-out.
                double joules = qcSteady * a * dt;
                bottomHeat += joules;
                if (actualOceanFluxWm2 != null) actualOceanFluxWm2[js] += joules;
            } else if (lastConv && (settleBottom || actualOceanFluxWm2 != null)) {
                int lastActF = -1;
                for (int kF = 0; kF < s.nIceLayers; kF++) {
                    if (s.layerVolumeM[kF] > 1.0e-12) lastActF = kF;
                }
                if (lastActF >= 0 && last.tIceK != null && last.tIceK.length > lastActF
                        && Double.isFinite(last.tIceK[lastActF])) {
                    double hLastF = Math.max(1.0e-6, s.layerVolumeM[lastActF] / Math.max(EPS, s.areaFraction));
                    double gBF = 2.0 * OceanConstants.K_ICE / hLastF;
                    double qOceanF = gBF * (last.tIceK[lastActF] - tf);
                    double joules = qOceanF * a * dt;
                    if (settleBottom) bottomHeat += joules;
                    if (actualOceanFluxWm2 != null) actualOceanFluxWm2[js] += joules;
                }
            }
            if (last != null && last.converged) {
                AdvectionDiffusionSolver.HeatTrace trace=AdvectionDiffusionSolver.currentHeatTrace();
                if (trace!=null && trace.column==js && fluxWindowSeconds>0) {
                    double[] row=trace.heat[(int)Math.round(2*theta/Math.PI)&3];
                    if (row!=null) {
                        row[13]+=a*dt/fluxWindowSeconds;
                        row[14]+=a*dt/fluxWindowSeconds*flux.applyAsDouble(last.tSfK);
                    }
                }
                double qSatC = com.EyeOfHarmonyBuffer.sim.atmos.PrecipField.qSat(last.tSfK);
                AdvectionDiffusionSolver.IceObserver observer = AdvectionDiffusionSolver.iceObserver();
                if (observer != null) observer.surface(js, a * dt, flux.applyAsDouble(last.tSfK), qcSteady, enthalpyDone);
                // Diagnostic reconstruction at the accepted skin only, not at every Newton trial.
                AdvectionDiffusionSolver.SurfaceAudit surface = AdvectionDiffusionSolver.surfaceAudit();
                if (surface != null) surface.acceptedIce(
                        f.surfaceFluxComponents(x,z,theta,last.tSfK,1.0,hh,hss,pp),
                        a * dt * g.cellAreaM2(j), enthalpyDone);
                tsfWeighted += a * last.tSfK;
                qsatWeighted += a * qSatC;
                tsfArea += a;
                lastCatAreaFraction[c] = a;
                lastCatSurfaceQsat[c] = qSatC;
            }
            if (last != null && last.converged && P28EnergyLedger.ON) {
                double e = dt * a * g.cellAreaM2(j);
                double qAtm = flux.applyAsDouble(last.tSfK);
                P28EnergyLedger.addIceSurface(qAtm * e);
                double[] cc = f.surfaceFluxComponents(x, z, theta, last.tSfK, 1.0, hh, hss, pp);
                if (cc != null) {
                    P28EnergyLedger.addIceComponents(cc[0] * e, -cc[1] * e, -cc[2] * e, -cc[3] * e);
                }
            }
            if (last == null || !last.converged) {
                throw new IllegalStateException("thermoSurfaceStep: unconverged c=" + c + " js=" + js
                        + " tSf=" + (last == null ? Double.NaN : last.tSfK)
                        + " h=" + h + " hs=" + hs
                        + " T0=" + s.layerTemperatureK(0) + " S0=" + s.layerSalinityPsu(0)
                        + " V=" + s.totalIceVolumeM() + " snow=" + s.snowVolumeM
                        + " V0=" + s.layerVolumeM[0] + " V1=" + s.layerVolumeM[1]
                        + " T1=" + s.layerTemperatureK(1)
                        + " tf=" + tf + " dt=" + dt);
            }
            saltOut += Math.max(0.0, last.saltToOceanKgM2);
            AdvectionDiffusionSolver.P28_CTX_SUB = 3;
            double[] fl = BulkIceMeltwaterFlushing.flushToOcean(s, dt);
            waterOut += fl[0]; saltOut += fl[1]; enthalpyOut += fl[2];
            AdvectionDiffusionSolver.P28_CTX_SUB = 4;
            double[] dr = BulkIceBrineDrainage.drainToOcean(s, dt, st.s[q0], st.t[q0]);
            waterOut += dr[0]; saltOut += dr[1]; enthalpyOut += dr[2];
            AdvectionDiffusionSolver.P28_CTX_SUB = 5;
            double[] fm = BulkIcePhase.drainFullyLiquidLayers(s);
            waterOut += fm[0]; saltOut += fm[1]; enthalpyOut += fm[2];
            if (sample!=null) {
                sample[23]=fl[0]+dr[0]+fm[0]; sample[24]=s.meltWaterVolumeM;
                sample[25]=s.totalIceVolumeM();
            }
            AdvectionDiffusionSolver.P28_CTX_SUB = 6;
            if (AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_TS_MW_CLEAN,
                    !(s.totalIceVolumeM() > EPS) && !(s.snowVolumeM > EPS)
                    && s.meltWaterVolumeM > EPS)) {
                waterOut += OceanConstants.RHO_FRESH * s.meltWaterVolumeM;
                enthalpyOut += s.meltWaterEnergyJm2;
                s.meltWaterVolumeM = 0.0;
                s.meltWaterEnergyJm2 = 0.0;
            }
        }
        lastAreaWeightedSurfaceTempK = tsfArea > 0.0 ? tsfWeighted / tsfArea : Double.NaN;
        lastAreaWeightedSurfaceQsat = tsfArea > 0.0 ? qsatWeighted / tsfArea : Double.NaN;
        // 融水冲刷/卤水排出/全液相层返回海洋的焓：冰状态已扣除该焓，海洋侧必须接收，否则淡水焓不守恒。
        // 按 ML 内层厚权重注入海洋温度，并记入独立账本/预算源项。
        if (enthalpyOut != 0.0 && Double.isFinite(enthalpyOut)) {
            double hMlH = Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
            double dTH = enthalpyOut / (OceanConstants.RHO_REF * OceanConstants.C_OCEAN * hMlH);
            double depH = 0.0;
            int wlH = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
            for (int kH = 0; kH < wlH; kH++) {
                double fracH = Math.max(0.0, Math.min(g.dz[kH], hMlH - depH)) / g.dz[kH];
                depH += fracH * g.dz[kH];
                if (fracH > 0.0 && Double.isFinite(dTH)) st.t[st.idx(i, j, kH)] += dTH * fracH;
            }
            if (P28EnergyLedger.ON) {
                double heatJ = enthalpyOut * g.cellAreaM2(j);
                P28EnergyLedger.addOceanFreshwaterHeat(heatJ);
                P28EnergyLedger.T_SRC_J += heatJ;
                P28EnergyLedger.T_STORAGE_FREE_J += heatJ;
            }
        }
        convertSnowToIceInThermo(st, js);
        double fw = fluxWindowSeconds > 0.0 ? fluxWindowSeconds : dt;
        st.bulkIceWaterFlux[js] += waterOut / fw;
        st.bulkIceSaltFlux[js] += saltOut / fw;
        st.bulkIceEnthalpyFlux[js] += enthalpyOut / fw;
        syncCategoriesFromThermoCell(js);
        if (settleBottom) AdvectionDiffusionSolver.settleBottomHeat(st, js, bottomHeat, fw);
        syncThermalPonds(st, js);
        return last;
    }

    private static BulkIceThermal.SurfaceFailure iceFailure(BulkIceThermal.SurfaceFailure cause,
            String stage, int js, int c, int x, int z, double theta, double area, double h, double hs) {
        return cause.at(stage + " js=" + js + " category=" + c + " x=" + x + " z=" + z
                + " theta=" + theta + " area=" + area + " iceM=" + h + " snowM=" + hs);
    }

    /**
     * 只读耦合用：该格各档新冰状态在给定海洋冰点 tf 下的稳态底部导热通量（网格平均 W/m²，
     * 正=进入海洋）。使用 {@link BulkIceSurfaceStep#steadyOceanFluxWm2} 的同一套稳态热传导；
     * 不修改任何状态。无新状态或无冰返回 0；某档不收敛返回 NaN（由调用方抛错，不静默丢能）。
     */
    public double steadyOceanHeatFluxWm2(OceanState st, SeaSurfaceForcing f, double theta,
                                         int i, int j, int js, double tfK) {
        return steadyOceanHeatFluxWm2(st, f, theta, i, j, js, tfK, null);
    }

    /** 同 {@link #steadyOceanHeatFluxWm2}，并输出逐档的海洋热通量（正=进入海洋 W/m² 冰面面积）。 */
    public double steadyOceanHeatFluxWm2(OceanState st, SeaSurfaceForcing f, double theta,
                                         int i, int j, int js, double tfK, double[] catOut) {
        if (!thermoActive || st == null || f == null) return 0.0;
        if (catOut != null) java.util.Arrays.fill(catOut, Double.NaN);
        OceanGrid g = st.grid;
        int x = (int) Math.round(g.xOf(i));
        int z = (int) Math.round(g.zOf(j));
        Object snap = f.atmSnapshot(x, z, theta);
        double qGrid = 0.0;
        for (int c = 0; c < NCAT; c++) {
            BulkIceState s = thermo[c * n2 + js];
            AdvectionDiffusionSolver.P28_CTX_C = c;
            AdvectionDiffusionSolver.P28_CTX_SUB = 10 + c;
            if (!AdvectionDiffusionSolver.branchTape(AdvectionDiffusionSolver.BT_STEADY_CAT,
                    s.areaFraction > EPS && s.totalIceVolumeM() > EPS)) continue;
            double a = Math.max(EPS, s.areaFraction);
            double h = Math.max(0.05, s.totalIceVolumeM() / a);
            double hs = s.snowVolumeM / a;
            double pond = pondFraction(s, a);
            final double hh = h, hss = hs, pp = pond;
            java.util.function.DoubleUnaryOperator flux = T ->
                    f.netHeatFluxWm2Snap(snap, x, z, theta, T, 1.0, hh, hss, pp);
            double qc;
            try {
                qc = BulkIceSurfaceStep.steadyOceanFluxWm2(s, tfK, flux, 50, 1.0e-9);
            } catch (BulkIceThermal.SurfaceFailure ex) {
                throw iceFailure(ex, "steady-bottom", js, c, x, z, theta, a, h, hs);
            }
            AdvectionDiffusionSolver.HeatTrace trace=AdvectionDiffusionSolver.currentHeatTrace();
            if (trace!=null && trace.column==js) {
                trace.cat[(int)Math.round(2*theta/Math.PI)&3][c]=new double[]{a,s.layerVolumeM[0],s.layerVolumeM[1],
                        s.snowVolumeM,s.meltWaterVolumeM,tfK,pond,qc,a*qc,flux.applyAsDouble(tfK)};
            }
            if (!Double.isFinite(qc)) return Double.NaN;
            if (catOut != null && c < catOut.length) catOut[c] = qc;
            qGrid += a * qc;
        }
        return qGrid;
    }

    /** 只同步一个格的新热力学状态：按当前档位 area/volume/snow 重置该格各档状态（给定温度/默认盐度）。 */
    public void syncThermoCell(int js, double iceTempK, double snowTempK) {
        for (int c = 0; c < NCAT; c++) {
            BulkIceState s = thermo[c * n2 + js];
            double v = volume[c][js];
            double a = area[c][js];
            if (v <= EPS || a <= EPS) { s.clear(); continue; }
            s.setLayersUniform(a, v, OceanConstants.S_ICE_BULK, iceTempK, snow[c][js], snowTempK);
        }
        thermoActive = true;
    }

    /** 把某格新热力学状态的总面积/体积/雪写回 ITD 各档（供新路径接线；不改盐/雪冰记账）。 */
    public void syncCategoriesFromThermoCell(int js) {
        if (!thermoActive) return;
        for (int c = 0; c < NCAT; c++) {
            BulkIceState s = thermo[c * n2 + js];
            area[c][js] = Math.max(0.0, Math.min(1.0, s.areaFraction));
            volume[c][js] = Math.max(0.0, s.totalIceVolumeM());
            snow[c][js] = Math.max(0.0, s.snowVolumeM);
            fresh[c][js] = Math.max(0.0, Math.min(volume[c][js], fresh[c][js]));
            if (volume[c][js] <= emptyLimit()) {
                area[c][js] = 0.0;
                fresh[c][js] = 0.0;
                snow[c][js] = 0.0;
            }
        }
    }

    /** 整网格新状态打包长度（每档/格 5+3*nIce；当前 nIce=2）。 */
    public static int thermoPackedSizeForGrid(OceanGrid g) {
        return NCAT * g.nx * g.ny * (5 + 3 * 2);
    }

    /** 某格全部档位新状态的总冰盐 kg/m²（固相+溶解盐）。 */
    public double thermoTotalIceSaltKgM2(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += thermo[c * n2 + js].totalIceSaltKgM2();
        return s;
    }

    /** 某格全部档位新状态的总冰内能 J/m²（不含雪/融水）。 */
    public double thermoTotalIceEnergyJm2(int js) {
        double e = 0.0;
        for (int c = 0; c < NCAT; c++) e += thermo[c * n2 + js].totalIceEnergyJm2();
        return e;
    }

    /** 某格全部档位新状态的总冰体积 m（与 totalVolume 同口径）。 */
    public double thermoTotalIceVolumeM(int js) {
        double v = 0.0;
        for (int c = 0; c < NCAT; c++) v += thermo[c * n2 + js].totalIceVolumeM();
        return v;
    }

    /** 新热力学状态的打包长度（每个档/格：area,snowV,snowE,mwV,mwE + 每层 V,E,S）。 */
    public int thermoPackedSize() {
        int nIce = thermo[0].nIceLayers;
        return thermo.length * (5 + 3 * nIce);
    }

    /** 打包全部新热力学状态为连续 double[]（用于 AnnualMap/P28AnnualMap 状态向量）。 */
    public double[] packThermoState() {
        int nIce = thermo[0].nIceLayers;
        int stride = 5 + 3 * nIce;
        double[] out = new double[thermo.length * stride];
        int o = 0;
        for (int k = 0; k < thermo.length; k++) {
            BulkIceState s = thermo[k];
            out[o++] = s.areaFraction;
            out[o++] = s.snowVolumeM;
            out[o++] = s.snowEnergyJm2;
            out[o++] = s.meltWaterVolumeM;
            out[o++] = s.meltWaterEnergyJm2;
            for (int m = 0; m < nIce; m++) {
                out[o++] = s.layerVolumeM[m];
                out[o++] = s.layerEnergyJm2[m];
                out[o++] = s.layerSaltKgM2[m];
            }
        }
        return out;
    }

    /** 从连续 double[] 的 offset 处解包全部新热力学状态（逆 packThermoState）。 */
    public void unpackThermoState(double[] src, int offset) {
        int nIce = thermo[0].nIceLayers;
        int stride = 5 + 3 * nIce;
        int o = offset;
        for (int k = 0; k < thermo.length; k++) {
            BulkIceState s = thermo[k];
            s.areaFraction = src[o++];
            s.snowVolumeM = src[o++];
            s.snowEnergyJm2 = src[o++];
            s.meltWaterVolumeM = src[o++];
            s.meltWaterEnergyJm2 = src[o++];
            for (int m = 0; m < nIce; m++) {
                s.layerVolumeM[m] = src[o++];
                s.layerEnergyJm2[m] = src[o++];
                s.layerSaltKgM2[m] = src[o++];
            }
        }
        thermoActive = true;
    }

    /** 深拷贝新热力学状态数组（用于快照/恢复；每个厚度档独立）。 */
    public BulkIceState[] snapshotThermoState() {
        BulkIceState[] snap = new BulkIceState[thermo.length];
        for (int k = 0; k < thermo.length; k++) snap[k] = thermo[k].copy();
        return snap;
    }

    /** 用快照恢复新热力学状态数组（拷贝回现有对象）。 */
    public void restoreThermoState(BulkIceState[] snap) {
        if (snap == null || snap.length != thermo.length)
            throw new IllegalArgumentException("thermo snapshot length");
        for (int k = 0; k < thermo.length; k++) copyState(snap[k], thermo[k]);
        thermoActive = true;
    }

    /** Disk restoration only: the existing thermal slots have already been populated. */
    void restoreThermoActivation(boolean active) { thermoActive = active; }

    /** Copy all physical layers without allocating a packed array or activating an empty state. */
    void copyThermoFrom(IceThicknessDistribution src) {
        if (thermo.length != src.thermo.length) throw new IllegalArgumentException("ice grid mismatch");
        for (int k = 0; k < thermo.length; k++) copyState(src.thermo[k], thermo[k]);
        thermoActive = src.thermoActive;
    }

    private static void copyState(BulkIceState src, BulkIceState dst) {
        dst.areaFraction = src.areaFraction;
        System.arraycopy(src.layerVolumeM, 0, dst.layerVolumeM, 0, dst.nIceLayers);
        System.arraycopy(src.layerEnergyJm2, 0, dst.layerEnergyJm2, 0, dst.nIceLayers);
        System.arraycopy(src.layerSaltKgM2, 0, dst.layerSaltKgM2, 0, dst.nIceLayers);
        dst.snowVolumeM = src.snowVolumeM;
        dst.snowEnergyJm2 = src.snowEnergyJm2;
        dst.meltWaterVolumeM = src.meltWaterVolumeM;
        dst.meltWaterEnergyJm2 = src.meltWaterEnergyJm2;
    }

    private static void addStateExtensive(BulkIceState dst, BulkIceState src) {
        dst.areaFraction += src.areaFraction;
        for (int k = 0; k < dst.nIceLayers; k++) {
            dst.layerVolumeM[k] += src.layerVolumeM[k];
            dst.layerEnergyJm2[k] += src.layerEnergyJm2[k];
            dst.layerSaltKgM2[k] += src.layerSaltKgM2[k];
        }
        dst.snowVolumeM += src.snowVolumeM;
        dst.snowEnergyJm2 += src.snowEnergyJm2;
        dst.meltWaterVolumeM += src.meltWaterVolumeM;
        dst.meltWaterEnergyJm2 += src.meltWaterEnergyJm2;
    }

    private void scaleThermoIceOnly(int js, int c, double keep, MeltCarry out) {
        BulkIceState s = thermo[c * n2 + js];
        double before=out==null ? 0 : s.totalIceEnergyJm2();
        for (int k = 0; k < s.nIceLayers; k++) {
            s.layerVolumeM[k] *= keep;
            s.layerEnergyJm2[k] *= keep;
            s.layerSaltKgM2[k] *= keep;
        }
        if (s.totalIceVolumeM() <= emptyLimit()) {
            if (out!=null) {
                out.liquidKg+=s.meltWaterMassKgM2();
                out.snowKg+=OceanConstants.RHO_SNOW*s.snowVolumeM;
                out.enthalpyJ+=s.meltWaterEnergyJm2+s.snowEnergyJm2;
            }
            s.clear();
        }
        if (out!=null) out.solidJ+=before-s.totalIceEnergyJm2();
    }

    /** Basal heat is per grid area. Spend it from the bottom up, leaving the lid intact.
     * Return only the snow mass actually liquefied; stranded solid snow becomes fresh ice. */
    double meltBasal(OceanState st, int js, double heat) {
        double cover = totalArea(js), snowWater = 0;
        if (!(cover > 0)) return 0;
        for (int c = 0; c < NCAT; c++) {
            BulkIceState b = thermoState(c, js);
            double before = b.totalIceVolumeM();
            if (!(before > 0) || !(area[c][js] > 0)) continue;
            double left = heat * (area[c][js] / cover);
            for (int k = b.nIceLayers - 1; k >= 0 && left > 0; k--) {
                if (!(b.layerVolumeM[k] > 0)) continue;
                double cost = -b.layerEnergyJm2[k];
                double keep = cost > left ? (cost - left) / cost : 0.0;
                b.layerVolumeM[k] *= keep;
                b.layerEnergyJm2[k] *= keep;
                b.layerSaltKgM2[k] *= keep;
                left = Math.max(0, left - cost);
            }
            // No layer-resolved snow-ice tracer exists. Keep the existing mixed tracer rule.
            fresh[c][js] *= b.totalIceVolumeM() / before;
            if (b.totalIceVolumeM() == 0) {
                // The liquid drains when support disappears; its signed heat travels with it.
                left += b.meltWaterEnergyJm2;
                double snowMass = OceanConstants.RHO_SNOW * b.snowVolumeM;
                double cost = -b.snowEnergyJm2;
                double keep = cost > left && cost > 0 ? Math.min(1.0, (cost - left) / cost) : 0;
                snowWater += snowMass * (1.0 - keep);
                b.clear();
                if (keep > 0) {
                    double v = snowMass * keep / OceanConstants.RHO_ICE;
                    b.areaFraction = area[c][js];
                    b.layerVolumeM[0] = fresh[c][js] = v;
                    b.layerEnergyJm2[0] = -cost * keep;
                    st.snowToIceSeason[js] += v;
                }
            }
            volume[c][js] = b.totalIceVolumeM();
            snow[c][js] = b.snowVolumeM;
            area[c][js] = b.areaFraction;
        }
        return snowWater;
    }

    private void scaleThermoCategory(int js, int c, double keep) {
        BulkIceState s = thermo[c * n2 + js];
        for (int k = 0; k < s.nIceLayers; k++) {
            s.layerVolumeM[k] *= keep;
            s.layerEnergyJm2[k] *= keep;
            s.layerSaltKgM2[k] *= keep;
        }
        s.snowVolumeM *= keep;
        s.snowEnergyJm2 *= keep;
        s.meltWaterVolumeM *= keep;
        s.meltWaterEnergyJm2 *= keep;
        s.areaFraction *= keep;
        double empty = emptyLimit();
        if (s.totalIceVolumeM() <= empty && s.snowVolumeM <= empty && s.meltWaterVolumeM <= empty) {
            s.clear();
        }
    }

    /** Rebuild categories from the existing bulk state. */
    public void initFromState(OceanState st) {
        clear();
        OceanGrid g = st.grid;
        for (int j = 0; j < g.ny; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                double a = Math.max(0.0, Math.min(1.0, st.iceFraction[js]));
                double v = Math.max(0.0, st.iceThickness[js]);
                if (a <= EPS || v <= EPS) continue;
                double h = v / a;
                int c = category(h);
                area[c][js] += a;
                volume[c][js] += v;
                snow[c][js] += Math.max(0.0, st.snowThickness[js]);
                fresh[c][js] += Math.min(v, Math.max(0.0, st.iceFreshThickness[js]));
            }
        }
        initialized = true;
    }

    /**
     * ★ 2026-12-11（P21-b）：把本格**所有档**的冰体积按 {@code frac}（0..1）缩放，保持档位分布形状。
     *
     * <p>为什么需要：{@code meltIceFromSurfaceHeat} 是**只改 bulk 冰厚**的物理步（对流掺上来的热量
     * 先融冰），而 PHASE2 生产路径的冰真值在 {@code st.itd.volume[]}；下一次
     * {@code itd.transport} 结尾的 {@link #syncToState} 会用档位总和**覆盖** bulk
     * ⟹ 底部融化被静默撤销，可它的淡水/盐通量已经记进账 ⟹ 海洋凭空多一份融水、少一份盐。
     * 实测（探针 ICESALT，1×36×15）：块内账目逐位相等，块后每季凭空少 1.4–3.3 m 冰。
     *
     * <p>缩放而不是 {@link #initFromState}：后者会把整格冰塞进**一个**档，抹掉分布。
     */
    public void scaleVolume(int js, double frac) {
        if (!(frac > 0.0)) return;
        double keep = Math.max(0.0, 1.0 - frac);
        for (int c = 0; c < NCAT; c++) {
            volume[c][js] *= keep;
            fresh[c][js] *= keep;
            if (thermoActive) scaleThermoCategory(js, c, keep);
            if (volume[c][js] <= emptyLimit()) {
                volume[c][js] = 0.0;
                fresh[c][js] = 0.0;
                area[c][js] = 0.0;   // 不变量：a>0 ⟺ h>0
                if (thermoActive) thermo[c * n2 + js].clear();
            }
        }
    }

    /**
     * ★ 2026-12-11（P21-b）：把 **bulk 冰厚** 与 **各档体积** 对齐（按比例缩放，保持分布形状）。
     *
     * <p>为什么必须有这一步：PHASE2 生产路径有两处会写冰体积 —— ① {@code phase2SurfaceStep}
     * → {@link #thermoStep}（走档位）；② 第二个格点循环里的核化 / 过冷增长 / 侧向融化（**只写 bulk**）。
     * 而 {@link #transport} 读的是**档位**、结尾 {@link #syncToState} 又把档位总和写回 bulk
     * ⟹ ② 的那些变化在输运时被**静默覆盖**（它们对应的淡水/盐通量却已经记进账）。
     *
     * <p>实测（探针 ICESALT，1×36×15，-Deoh.iceledger）：块内 rec==true 逐位相等；
     * {@code afterMelt} 仍相等；**{@code afterTransport} 每季凭空少 1.4–3.3 m 冰** ⟹ 就是这个覆盖。
     *
     * <p>缩放而不是 {@link #initFromState}：后者把整格冰塞进一个档，抹掉厚度分布。
     */
    public void reconcileToBulk(OceanState st) {
        if (!initialized) return;
        OceanGrid g = st.grid;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                double tot = totalVolume(js);
                double bulk = Math.max(0.0, st.iceThickness[js]);
                if (tot > EPS) {
                    double k = bulk / tot;
                    if (Math.abs(k - 1.0) > 1.0e-12) {
                        for (int c = 0; c < NCAT; c++) {
                            volume[c][js] *= k;
                            // 总冰减少（k<1）视为混合冰融化：雪冰按比例减少；
                            // 总冰增加（k>1）是海水冰生长：雪冰绝对量不变。
                            if (k < 1.0) fresh[c][js] *= k;
                            if (volume[c][js] <= emptyLimit()) {
                                volume[c][js] = 0.0;
                                fresh[c][js] = 0.0;
                                area[c][js] = 0.0;   // 不变量：a>0 ⟺ h>0
                            }
                        }
                    }
                } else if (bulk > EPS) {
                    // 新冰（核化）只进了 bulk：按 A-1 的面积律放进最薄档。
                    double a = Math.max(0.0, Math.min(1.0,
                            AdvectionDiffusionSolver.iceAreaFromVolume(bulk)));
                    int c = category(a > EPS ? bulk / a : bulk);
                    area[c][js] += a;
                    volume[c][js] += bulk;
                }
                // ★ 2026-12-11（P21-c）：面积也按 bulk 对齐，否则下一次 syncToState 会把
                //   bulk 的 iceFraction（例如"年平均口径"那一次写回）覆盖成上一季的档位面积。
                double aTot = totalArea(js);
                double aBulk = Math.max(0.0, Math.min(1.0, st.iceFraction[js]));
                if (aTot > EPS && aBulk > EPS) {
                    double ka = aBulk / aTot;
                    if (Math.abs(ka - 1.0) > 1.0e-12) {
                        for (int c = 0; c < NCAT; c++) area[c][js] *= ka;
                    }
                }
            }
    }

    /**
     * ★ 2026-12-15：生产第二循环的 bulk 雪→冰转换把增量同时写入 ITD 的最大面积档，
     * 使雪冰体积随档位输运/融化，而不是只留在 bulk 里。
     */
    /** 加厚某档纯冰体积（格平均，0 psu）；thermoActive 时同步新状态层0 体积与焓。 */
    public void addPureIceVolumeToCategory(int js, int c, double dV, double tempK) {
        if (!(dV > 0.0)) return;
        volume[c][js] += dV;
        if (thermoActive) {
            BulkIceState s = thermo[c * n2 + js];
            s.areaFraction = area[c][js];
            s.layerVolumeM[0] += dV;
            s.layerEnergyJm2[0] += dV * OceanConstants.RHO_ICE
                    * BulkIceThermo.iceSpecificEnthalpyJkg(0.0, tempK);
        }
    }

    public void convertSnowToIceInThermo(OceanState st, int js) {
        if (!thermoActive) return;
        for (int c = 0; c < NCAT; c++) {
            BulkIceState s = thermo[c * n2 + js];
            double a = s.areaFraction;
            if (!(a > EPS)) continue;
            double v = s.totalIceVolumeM();
            if (!(v > 0.0) || !(s.snowVolumeM > 0.0)) continue;
            double h = v / a;
            double freeboard = Math.max(0.0,
                    h * (OceanConstants.RHO_REF - OceanConstants.RHO_ICE) / OceanConstants.RHO_REF);
            double hs = s.snowVolumeM / a;
            if (!(hs > freeboard)) continue;
            double snowVol = Math.min(s.snowVolumeM, (hs - freeboard) * a);
            if (!(snowVol > 0.0)) continue;
            double dV = snowVol * OceanConstants.RHO_SNOW / OceanConstants.RHO_ICE;
            if (!(dV > 0.0)) continue;
            double frac = snowVol / s.snowVolumeM;
            double eSnow = s.snowEnergyJm2 * frac;
            s.snowVolumeM -= snowVol;
            s.snowEnergyJm2 -= eSnow;
            if (s.snowVolumeM <= 1.0e-18) { s.snowVolumeM = 0.0; s.snowEnergyJm2 = 0.0; }
            s.layerVolumeM[0] += dV;
            s.layerEnergyJm2[0] += eSnow;
            snow[c][js] = Math.max(0.0, snow[c][js] - snowVol);
            volume[c][js] = s.totalIceVolumeM();
            fresh[c][js] = Math.min(volume[c][js], fresh[c][js] + dV);
            st.snowToIceSeason[js] += dV;
            AdvectionDiffusionSolver.LAST_SNOW_ICE_KG += snowVol * OceanConstants.RHO_SNOW;
        }
    }

    /** 降雪：加到最大面积档的雪体积（格平均），thermoActive 时同步新状态的雪体积与雪焓。 */
    public void addSnowfall(int js, double dSnowVolumeGrid, double snowTempK) {
        if (!(dSnowVolumeGrid > 0.0)) return;
        int cTop = 0;
        for (int c = 1; c < NCAT; c++)
            if (area[c][js] > area[cTop][js]) cTop = c;
        addSnowfallToCategory(js, cTop, dSnowVolumeGrid, snowTempK);
    }

    void addSnowfallToCategory(int js, int cTop, double dSnowVolumeGrid, double snowTempK) {
        snow[cTop][js] += dSnowVolumeGrid;
        if (thermoActive) {
            BulkIceState s = thermo[cTop * n2 + js];
            s.snowVolumeM += dSnowVolumeGrid;
            s.snowEnergyJm2 += BulkIceThermo.snowEnergyJm2(dSnowVolumeGrid, snowTempK);
        }
    }

    public void addSnowIceVolume(int js, double dV) {
        if (!(dV > 0.0)) return;
        int cTop = 0;
        for (int c = 1; c < NCAT; c++)
            if (area[c][js] > area[cTop][js]) cTop = c;
        if (area[cTop][js] <= EPS) return;
        volume[cTop][js] += dV;
        fresh[cTop][js] = Math.min(volume[cTop][js], fresh[cTop][js] + dV);
        if (thermoActive) {
            // 雪→冰：0 psu 纯冰，参考 0°C 纯冰焓（h=-L_f）。
            BulkIceState s = thermo[cTop * n2 + js];
            s.layerVolumeM[0] += dV;
            s.layerEnergyJm2[0] += -OceanConstants.L_FUSION
                    * OceanConstants.RHO_ICE * dV;
        }
    }

    /**
     * ★ 2026-12-15：把逐档雪冰体积对齐到 bulk 的 {@code st.iceFreshThickness}（年均写回/诊断用）。
     * 按各档冰体积比例分配，保持 0 ≤ fresh ≤ volume；总冰体积须已由 reconcileToBulk 对齐。
     */
    public void alignFreshToBulk(OceanState st) {
        if (!initialized) return;
        OceanGrid g = st.grid;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                double totV = totalVolume(js);
                double target = Math.max(0.0, Math.min(totV, st.iceFreshThickness[js]));
                if (target <= EPS) {
                    for (int c = 0; c < NCAT; c++) fresh[c][js] = 0.0;
                } else if (totV > EPS) {
                    for (int c = 0; c < NCAT; c++) {
                        fresh[c][js] = Math.max(0.0, Math.min(volume[c][js], target * volume[c][js] / totV));
                    }
                }
            }
    }

    public void clear() {
        initialized = false;
        for (int c = 0; c < NCAT; c++) {
            java.util.Arrays.fill(area[c], 0.0);
            java.util.Arrays.fill(volume[c], 0.0);
            java.util.Arrays.fill(snow[c], 0.0);
            java.util.Arrays.fill(fresh[c], 0.0);
            for (int js = 0; js < n2; js++) thermo[c * n2 + js].clear();
        }
        thermoActive = false;
    }

    public int category(double h) {
        if (!(h > 0.0)) return 0;
        for (int c = 0; c < NCAT; c++) {
            if (h < BOUNDS[c + 1]) return c;
        }
        return NCAT - 1;
    }

    public double totalArea(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += area[c][js];
        return s;
    }

    public double totalVolume(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += volume[c][js];
        return s;
    }

    /** Total snow-ice (fresh) volume in a column [m, grid-mean]. */
    public double totalFreshVolume(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += fresh[c][js];
        return s;
    }

    public double totalSnow(int js) {
        double s = 0.0;
        for (int c = 0; c < NCAT; c++) s += snow[c][js];
        return s;
    }

    /** Write totals back to the bulk state (single-category coupling). */
    public void syncToState(OceanState st) {
        OceanGrid g = st.grid;
        for (int j = 0; j < g.ny; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                syncCell(st, j * g.nx + i);
            }
        }
    }

    /**
     * ★★ 2026-12-14（性能，F-3 之后）：**只同步一个格**。
     *
     * <p>为什么必须有：phase2 的每个子步只改一个格（thermoStep(i,j)），却调用了
     * 全网格版 syncToState() —— 一季 412,920 个子步 × 5,184 格 = **21 亿次格点更新**，
     * 实测占一季的 38 s（phase2 的 60%）。逐格版本是同一份物理，只改遍历范围。
     */
    public void syncCell(OceanState st, int js) {
        double a = totalArea(js);
        if (a > 1.0) {
            // ★ 2026-11-21（#4 底层审查）：面积是几何量；体积/雪是质量/能量。
            // 面积 >1 时只能把面积归一到 1（cap area + retain mass），
            // 绝不能把 volume/snow 一起缩放，否则静默丢质量。
            // 完整的机械重分布 ψ 在后续步骤补；这里只修质量守恒 bug。
            double inv = 1.0 / a;
            for (int c = 0; c < NCAT; c++) {
                area[c][js] *= inv;
                if (thermoActive) thermoState(c, js).areaFraction = area[c][js];
            }
            a = 1.0;
        }
        st.iceFraction[js] = Math.max(0.0, Math.min(1.0, a));
        st.iceThickness[js] = Math.max(0.0, totalVolume(js));
        st.snowThickness[js] = Math.max(0.0, totalSnow(js));
        st.iceFreshThickness[js] = Math.max(0.0, Math.min(st.iceThickness[js], totalFreshVolume(js)));
        syncThermalPonds(st, js);
    }

    /**
     * Add frazil volume to the thinnest category. The new area is the remaining
     * open-water fraction; no reference thickness is used. Returns the volume created.
     */
    public double addFrazil(int js, double dm) {
        if (!(dm > 0.0)) return 0.0;
        double open = Math.max(0.0, 1.0 - totalArea(js));
        if (open <= EPS) return 0.0;
        // A-1 (2026-12-02): area grows continuously with the volume created:
        //   dA = dm / H_FRAZIL_MIN  (capped by the open-water fraction), as in CICE
        //   ai0new = min(aice0, vi0new/hfrazilmin). The old code filled the whole
        //   open-water area at once, making the year map discontinuous.
        double dA = Math.min(open, dm / H_FRAZIL_MIN);
        area[0][js] += dA;
        volume[0][js] += dm;
        if (thermoActive) {
            // 核化生成 0 psu 纯冰；参考海水冰点 OceanConstants.T_FREEZE 仅作核化冰初温。
            BulkIceState s = thermo[js];
            s.areaFraction = area[0][js];
            s.layerVolumeM[0] += dm;
            s.layerEnergyJm2[0] += OceanConstants.RHO_ICE * dm
                    * BulkIceThermo.iceSpecificEnthalpyJkg(0.0, OceanConstants.T_FREEZE);
        }
        return dm;
    }

    /** Largest absolute difference between category totals and the bulk state. */
    public double conservationError(OceanState st) {
        double err = 0.0;
        OceanGrid g = st.grid;
        for (int j = 0; j < g.ny; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                err = Math.max(err, Math.abs(totalArea(js) - st.iceFraction[js]));
                err = Math.max(err, Math.abs(totalVolume(js) - st.iceThickness[js]));
                err = Math.max(err, Math.abs(totalSnow(js) - st.snowThickness[js]));
            }
        }
        return err;
    }

    /**
     * Standard per-category zero-layer thermodynamics for one grid cell.
     * The caller owns the open-water/ML part and the salt/freshwater totals.
     */
    public void thermoStep(OceanState st, SeaSurfaceForcing f, double theta,
                           double dt, double tf, int i, int j, int js) {
        OceanGrid g = st.grid;
        int x = (int) Math.round(g.xOf(i));
        int z = (int) Math.round(g.zOf(j));
        double dVsum = 0.0;   // 本步该格的总体积变化（融池的水源）
        for (int c = 0; c < NCAT; c++) {
            double a = area[c][js];
            if (a <= EPS) continue;
            double v = volume[c][js];
            double h = v / a;
            double hs = snow[c][js] / a;
            double qAtTf = f.netHeatFluxWm2(x, z, theta, tf, 1.0, h);
            double dV, qUse;
            double pond = AdvectionDiffusionSolver.MELT_POND_CESM_ON
                    ? st.meltPondArea[js] / Math.max(a, 1.0e-9) : 0.0;
            if (qAtTf > 0.0) {
                double qIce = qAtTf;
                qUse = qAtTf;
                if (snow[c][js] > 0.0 && hs > 0.0) {
                    double dSnow = Math.min(snow[c][js],
                            qAtTf * dt * a / (OceanConstants.RHO_SNOW * OceanConstants.L_FUSION));
                    snow[c][js] -= dSnow;
                    if (dSnow > 0.0) {
                        st.snowMeltFlux[js] += dSnow * OceanConstants.RHO_SNOW / dt;
                        AdvectionDiffusionSolver.LAST_SNOW_MELT_KG += dSnow * OceanConstants.RHO_SNOW;
                        qIce -= dSnow * OceanConstants.RHO_SNOW * OceanConstants.L_FUSION / (dt * a);
                    }
                }
                dV = -Math.max(0.0, qIce) * dt
                        / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION) * a;
            } else {
                double qs = AdvectionDiffusionSolver.iceSurfaceFlux(f, theta, x, z,
                        tf, h, 1.0, hs, pond);
                qUse = AdvectionDiffusionSolver.LAST_ICE_SURFACE_NET_FLUX;
                if (AdvectionDiffusionSolver.D3_ICE_ATMOS_ON) {
                    st.iceSurfaceTemp[js] = AdvectionDiffusionSolver.LAST_ICE_SURFACE_TEMP;
                }
                dV = qs * dt
                        / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION) * a;
            }
            P28EnergyLedger.addIceSurface(qUse * dt * a * g.cellAreaM2(j));
            if (P28EnergyLedger.ON) {
                double[] cc = (qAtTf > 0.0)
                        ? f.surfaceFluxComponents(x, z, theta, tf, 1.0, h, 0.0, 0.0)
                        : f.surfaceFluxComponents(x, z, theta, AdvectionDiffusionSolver.LAST_ICE_SURFACE_TEMP,
                                1.0, h, hs, pond);
                if (cc != null) {
                    double e = dt * a * g.cellAreaM2(j);
                    P28EnergyLedger.addIceComponents(cc[0] * e, -cc[1] * e, -cc[2] * e, -cc[3] * e);
                }
            }
            P28EnergyLedger.addIceThermoLatent(-OceanConstants.RHO_ICE * OceanConstants.L_FUSION
                    * dV * g.cellAreaM2(j));
            if (i == TRACE_I && j == TRACE_J) {
                TRACE_QSUM += qAtTf * dt;
                TRACE_DVSUM += dV;
                TRACE_MAXH = Math.max(TRACE_MAXH, v / Math.max(EPS, a));
                TRACE_SNOWMAX = Math.max(TRACE_SNOWMAX, snow[c][js] / Math.max(EPS, a));
                TRACE_N++;
            }
            // ★ 2026-12-11（P24）：把零层热力步的收支拆成两项（只写不读）。
            if (dV > 0.0) AdvectionDiffusionSolver.LAST_ITD_CONDGROW_M += dV;
            else AdvectionDiffusionSolver.LAST_ITD_SURFMELT_M += -dV;
            if (dV < 0.0 && v > 0.0) {
                // 混合冰融化：雪冰按体积比例减少（海水冰/雪冰在档内按比例融失）。
                fresh[c][js] *= Math.max(0.0, (v + dV) / v);
            }
            v += dV;
            dVsum += dV;
            if (v <= 0.0 || a <= EPS) {
                area[c][js] = 0.0;
                volume[c][js] = 0.0;
                fresh[c][js] = 0.0;
                if (snow[c][js] > 0.0) {
                    st.snowMeltFlux[js] += snow[c][js] * OceanConstants.RHO_SNOW / dt;
                    AdvectionDiffusionSolver.LAST_SNOW_MELT_KG += snow[c][js] * OceanConstants.RHO_SNOW;
                }
                snow[c][js] = 0.0;
            } else {
                volume[c][js] = v;
            }
            // snow -> ice conversion when snow load exceeds freeboard (mass-conserving)
            if (v > 0.0 && a > EPS && snow[c][js] > 0.0) {
                double hh = v / a;
                double freeboard = Math.max(0.0,
                        hh * (OceanConstants.RHO_REF - OceanConstants.RHO_ICE)
                                / OceanConstants.RHO_REF);
                double hsNow = snow[c][js] / a;
                if (hsNow > freeboard) {
                    double excess = hsNow - freeboard;
                    double snowVol = excess * a;
                    snow[c][js] -= snowVol;
                    double dVsnow = snowVol * OceanConstants.RHO_SNOW / OceanConstants.RHO_ICE;
                    volume[c][js] += dVsnow;
                    fresh[c][js] += dVsnow;                    // 雪冰：0 psu
                    st.snowToIceSeason[js] += dVsnow;          // 本季雪冰形成量
                    AdvectionDiffusionSolver.LAST_SNOW_ICE_KG += snowVol * OceanConstants.RHO_SNOW;
                }
            }
        }
        // Lateral melt is applied by FloeSizeDistribution after thermoStep.
        if (ITD_REMAP_ON) remapCategories(js);
        // ★ 2026-12-07（A0-③⑤）：融池更新放在**它被读取的同一个方法**里（见上方 pond 变量），
        //   这样「读得到、不演化」在结构上不可能再发生。旧分支（!PHASE2）也走同一个入口。
        double aTot = totalArea(js), vTot = totalVolume(js);
        double tsfcPond = Double.isFinite(st.iceSurfaceTemp[js]) ? st.iceSurfaceTemp[js] : tf;
        double meltRate = (aTot > 1.0e-9 && dt > 0.0)
                ? Math.max(0.0, -dVsum) / aTot / dt : 0.0;
        AdvectionDiffusionSolver.updateMeltPond(st, js, aTot, vTot, tsfcPond, meltRate, 0.0, dt);
    }

    /**
     * 一阶守恒厚度重映射：每个类别的 mean h = V/A 落到新的厚度 bin；
     * area/volume/snow 一起搬，总量严格守恒。默认不调用（ITD_REMAP_ON=false）。
     */
    public void remapCategories(int js) {
        BulkIceState[] oldThermo = null;
        if (thermoActive) {
            oldThermo = new BulkIceState[NCAT];
            for (int c = 0; c < NCAT; c++) {
                oldThermo[c] = thermo[c * n2 + js].copy();
                thermo[c * n2 + js].clear();
            }
        }
        for (int c = 0; c < NCAT; c++) { remapA[c] = 0.0; remapV[c] = 0.0; remapS[c] = 0.0; remapF[c] = 0.0; remapT[c] = -1; }
        for (int c = 0; c < NCAT; c++) {
            double a = area[c][js];
            if (a <= emptyLimit()) continue;
            double v = volume[c][js];
            double h = v / a;
            int t = category(h);
            remapT[c] = t;
            remapA[t] += a;
            remapV[t] += v;
            remapS[t] += snow[c][js];
            remapF[t] += fresh[c][js];
        }
        for (int c = 0; c < NCAT; c++) {
            area[c][js] = remapA[c];
            volume[c][js] = remapV[c];
            snow[c][js] = remapS[c];
            fresh[c][js] = remapF[c];
        }
        if (thermoActive && oldThermo != null) {
            for (int c = 0; c < NCAT; c++) {
                int t = remapT[c];
                if (t >= 0) addStateExtensive(thermo[t * n2 + js], oldThermo[c]);
            }
        }
    }

    /** Remap all wet cells (used after transport when ITD_REMAP_ON). */
    public void remapAll(OceanState st) {
        OceanGrid g = st.grid;
        for (int j = 1; j < g.ny - 1; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                remapCategories(j * g.nx + i);
            }
        }
    }

    /** Transport moves the thermal inventory; geometry can redistribute area but cannot melt ice. */
    private void reconcileThermoAfterTransport(OceanState st, double dt) {
        if (!thermoActive || !(dt > 0.0)) return;
        OceanGrid g = st.grid;
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                for (int c = 0; c < NCAT; c++) {
                    BulkIceState s = thermo[c * n2 + js];
                    double sv0 = s.totalIceVolumeM();
                    // Geometry may ridge, but must not melt a tracer or manufacture heat.
                    // Use the advected area only if geometry lost the entire footprint.
                    double a = area[c][js];
                    if (sv0 > 0 && !(a > 0)) a = s.areaFraction;
                    if (sv0 > 0 && !(a > 0)) throw new IllegalStateException("ice without footprint");
                    area[c][js] = s.areaFraction = sv0 > 0 ? Math.min(1.0, a) : 0.0;
                    volume[c][js] = sv0;
                    snow[c][js] = s.snowVolumeM;
                    fresh[c][js] = Math.min(fresh[c][js], sv0);
                }
            }
        }
        syncToState(st);
    }

    public void transport(OceanState st, SeaSurfaceForcing f, double theta, double dt) {
        LAST_AREA_BEFORE = 0.0; LAST_AREA_AFTER = 0.0;
        LAST_RIDGE_LOST = 0.0; LAST_RIDGE_VOL = 0.0; LAST_RIDGE_COUNT = 0L;
        LAST_RIDGE_AREA_IN = 0.0; LAST_RIDGE_AREA_OUT = 0.0;
        LAST_RIDGE_VOL_IN = 0.0; LAST_RIDGE_VOL_OUT = 0.0;
        LAST_RIDGE_PREV_IN = 0.0; LAST_RIDGE_PREV_OUT = 0.0;
        LAST_RIDGE_ORPHAN_VOL = 0.0; LAST_RIDGE_ORPHAN = 0L;
        int n = st.iceFraction.length;
        double[] areaBefore = null;
        double[] volBefore = null;
        if (RIDGING_ON) {
            areaBefore = new double[n];
            volBefore = new double[n];
            for (int js = 0; js < n; js++) { areaBefore[js] = totalArea(js); volBefore[js] = totalVolume(js); }
        }
        if (!st.fsd.initialized) st.fsd.initFromState(st);
        if (thermoActive && (AdvectionDiffusionSolver.ICE_OPEN_X
                || AdvectionDiffusionSolver.ICE_TRANSPORT_REMAP_ON)) {
            throw new IllegalStateException(
                    "ITD.transport: thermoActive 尚不支持 ICE_OPEN_X / ICE_TRANSPORT_REMAP_ON");
        }
        for (int c = 0; c < NCAT; c++) {
            for (int js = 0; js < n; js++) {
                st.iceFraction[js] = area[c][js];
                st.iceThickness[js] = volume[c][js];
                st.snowThickness[js] = snow[c][js];
                st.iceFreshThickness[js] = fresh[c][js];
            }
            AdvectionDiffusionSolver.transportIce(st.grid, st, f, theta, dt);
            for (int js = 0; js < n; js++) {
                area[c][js] = st.iceFraction[js];
                volume[c][js] = st.iceThickness[js];
                snow[c][js] = st.snowThickness[js];
                fresh[c][js] = Math.max(0.0, Math.min(volume[c][js], st.iceFreshThickness[js]));
            }
        }
        for (int js = 0; js < n; js++) LAST_AREA_BEFORE += areaBefore == null ? 0.0 : areaBefore[js];
        for (int js = 0; js < n; js++) LAST_AREA_AFTER += totalArea(js);
        // Ridging must use the area loss *before* syncToState caps total area;
        // otherwise the cap loss and the ridging loss double-count.
        // ★★ 2026-12-07（读完 transportIce 之后的裁决）：**ITD 层不做第二套 ridging**。
        //
        // 原因：脊化（面积开阖 + 体积保留）**已经**在 {@code AdvectionDiffusionSolver.transportIce}
        // 里实现了，而且是正确的三连闭合：
        //   areaAfterRidging / areaAfterConvergence / areaAfterVolumeConvergence，
        // 每个的注释都写明"**体积/雪由调用方保留**"⟹ 面积缩小、体积不动 ⟹ 厚度上升。
        //
        // 这里如果再来一次，就是**同一份物理算两遍**：面积被扣两次（本类原 redistribute），
        // 或者体积被堆两次（本类的 ridgeVolume）。两者都破坏守恒——实测：
        //   · redistribute 版：面积重复扣减，drop ≠ LOST（4/5 种子不通过）
        //   · ridgeVolume 版：每年凭空造冰 +0.9%～+1.9%（ASSERT-2 抓到）
        //
        // 所以：{@code RIDGING_ON} 恒为 false；ITD 只负责"多档容器 + 档间重映射"（ITD_REMAP_ON），
        // 不负责脊化。脊化的唯一入口是 transportIce 的面积闭合。
        if (RIDGING_ON && areaBefore != null) {
            for (int js = 0; js < n; js++) {
                double lost = areaBefore[js] - totalArea(js);
                if (lost > EPS) { st.fsd.reconcile(st, js); st.fsd.breakup(js, lost); }
            }
        }
        syncToState(st);
        // Advect enthalpy, salt and water with the same velocity field as the category geometry.
        if (thermoActive) {
            BulkIceTransport.transportThermo(st, f, theta, dt);
            reconcileThermoAfterTransport(st, dt);
        }
        for (int js = 0; js < n; js++) st.fsd.reconcile(st, js);
    }

    /**
     * ★ 2026-11-20（P3）：机械重分布（ridging）—— Thorndike et al. (1975) 的 ψ(g) 的**体块实现**。
     *
     * <p>物理：冰盖**辐聚**时面积减少而体积保留 ⟹ 剩下的冰必须变厚。本方法把损失的面积
     * {@code dArea} 从**最薄的类别**里扣掉（这些冰被压碎、并入厚冰），把对应的体积
     * **全部并入最厚的非空类别**（不增加它的面积）⟹ 该类别厚度上升。
     *
     * <p>守恒：面积恰好减少 {@code dArea}；**体积严格守恒**（扣除的体积 = 加入的体积）。
     * 这与 Thorndike 1975 的 ψ 在「只保留 ridging 模态、无热力源汇」时一致；
     * 与 Lipscomb (2001) 的 remapping 相比，这里不做跨类别的重映射（5 类粗分档下重映射的
     * 数值扩散大于物理增益），只做「薄 → 厚」的体积转移。
     *
     * <p>默认不启用（由 {@link #RIDGING_ON} 控制）；关闭时本方法不被调用 ⟹ 逐位不变。
     *
     * @param js    网格单元
     * @param dArea 因辐聚损失的冰面积（>0，单位：格子比例）
     * @return 被转移的体积（m，诊断用）
     */
    /**
     * ★ 2026-12-07（A0-① 修复）：**辐聚只堆体积，不扣面积**。
     *
     * <p>物理（Thorndike 1975）：辐聚减少的是**面积**（由输运负责），体积必须留在格内
     * ——输运带走的 `dVol` 要原样堆到最厚的非空档，使平均厚度上升。
     *
     * <p>不变量：
     * <ul>
     *   <li>面积**不变**（本方法一行都不改 {@code area[][]}）；</li>
     *   <li>体积严格守恒（只做加法）；</li>
     *   <li>格内已无冰时不静默丢体积，记账到 {@link #LAST_RIDGE_ORPHAN_VOL} 供测试报警。</li>
     * </ul>
     *
     * @param js   网格单元
     * @param dVol 输运从这个格带走的体积（m，>0）
     * @param dArea 输运从这个格带走的面积（仅用于诊断/长度守恒的校核）
     * @return 实际堆回去的体积
     */
    public double ridgeVolume(int js, double dVol, double dArea) {
        if (!(dVol > 0.0)) return 0.0;
        int top = -1;
        for (int c = NCAT - 1; c >= 0; c--) if (area[c][js] > EPS) { top = c; break; }
        if (top < 0) {
            // 格内已经没有冰了：体积无处可放。这不该发生（都空了说明输运把体积也搬走了，
            // 那 lostV 应当≈0）。记账，不许静默吞掉。
            LAST_RIDGE_ORPHAN_VOL += dVol;
            LAST_RIDGE_ORPHAN++;
            return 0.0;
        }
        LAST_RIDGE_AREA_IN += totalArea(js);
        LAST_RIDGE_VOL_IN += totalVolume(js);
        LAST_RIDGE_COUNT++;
        LAST_RIDGE_LOST += dArea;
        volume[top][js] += dVol;
        LAST_RIDGE_VOL += dVol;
        LAST_RIDGE_AREA_OUT += totalArea(js);
        LAST_RIDGE_VOL_OUT += totalVolume(js);
        return dVol;
    }

    /** @deprecated 2026-12-07：会**重复扣面积**（输运已扣过一次）。保留仅供历史对照，勿调用。 */
    @Deprecated
    public double redistribute(int js, double dArea) {
        if (!(dArea > 0.0)) return 0.0;
        double aTot = totalArea(js);
        if (aTot <= EPS) return 0.0;
        // 守恒审计（2026-12-07）：入口/出口的体积与面积，供 RIDGETEST 核对。
        LAST_RIDGE_AREA_IN += aTot;
        LAST_RIDGE_VOL_IN += totalVolume(js);
        double take = Math.min(dArea, aTot);
        LAST_RIDGE_LOST += take;
        LAST_RIDGE_COUNT++;
        double removedVol = 0.0;
        double removedSnow = 0.0;
        double removedArea = 0.0;
        double left = take;
        for (int c = 0; c < NCAT && left > EPS; c++) {
            double a = area[c][js];
            if (a <= EPS) continue;
            double da = Math.min(a, left);
            double h = volume[c][js] / a;
            double ds = da * (snow[c][js] / a);
            area[c][js] = a - da;
            double dv = da * h;
            volume[c][js] -= dv;
            snow[c][js] -= ds;
            removedVol += dv;
            removedSnow += ds;
            removedArea += da;
            left -= da;
            if (area[c][js] <= EPS) {
                // ★ 2026-12-07（守恒修复）：清零时必须把**残余体积**并进 removedVol，
                //   否则 category 被"抹平"时那一点体积凭空消失（面积被丢弃、体积也必须被搬运）。
                removedSnow += snow[c][js];
                removedVol += volume[c][js];
                area[c][js] = 0.0;
                volume[c][js] = 0.0;
                snow[c][js] = 0.0;
            }
        }
        // 并入最厚的非空类别；若全空，则把面积与体积放回第 0 类（保守退化）
        int top = -1;
        for (int c = NCAT - 1; c >= 0; c--) if (area[c][js] > EPS) { top = c; break; }
        if (top < 0) {
            area[0][js] += removedArea;
            volume[0][js] += removedVol;
            snow[0][js] += removedSnow;
        } else {
            volume[top][js] += removedVol;
            snow[top][js] += removedSnow;
        }
        LAST_RIDGE_VOL += removedVol;
        LAST_RIDGE_AREA_OUT += totalArea(js);
        LAST_RIDGE_VOL_OUT += totalVolume(js);
        return removedVol;
    }

    /** 是否启用 ridging（默认 false ⟹ 不改变任何现有行为）。 */
    // ★ 2026-12-07：作为**世界设定**登记（World.ICE_RIDGING，默认 false，待漂移场验证后再开）。
    public static boolean RIDGING_ON = com.EyeOfHarmonyBuffer.sim.world.World.ICE_RIDGING;
    public static double LAST_AREA_BEFORE = 0.0, LAST_AREA_AFTER = 0.0;
    public static double LAST_RIDGE_LOST = 0.0, LAST_RIDGE_VOL = 0.0;
    /** 守恒审计（2026-12-07）：ridging 前后累计的面积/体积。 */
    public static double LAST_RIDGE_AREA_IN = 0.0, LAST_RIDGE_AREA_OUT = 0.0;
    public static double LAST_RIDGE_VOL_IN = 0.0, LAST_RIDGE_VOL_OUT = 0.0;
    /** 输运前 / 辐聚后的体积（必须相等：辐聚只是把输运带走的体积堆回去）。 */
    public static double LAST_RIDGE_PREV_IN = 0.0, LAST_RIDGE_PREV_OUT = 0.0;
    /** 格内无冰却还有体积可堆 ⟹ 静默丢冰；必须为 0。 */
    public static double LAST_RIDGE_ORPHAN_VOL = 0.0;
    public static long LAST_RIDGE_ORPHAN = 0L;
    public static long LAST_RIDGE_COUNT = 0L;
    public static int TRACE_I = -1, TRACE_J = -1;
    public static double TRACE_QSUM = 0.0, TRACE_DVSUM = 0.0, TRACE_MAXH = 0.0, TRACE_SNOWMAX = 0.0;
    public static long TRACE_N = 0L;

    /**
     * ★ 2026-11-21（#4 步骤②）：热力改变厚度后做**厚度空间守恒重映射**
     * （一阶 donor-cell；CICE/Lipscomb 的线性 remap 后续可替换）。
     * 默认 false ⟹ Phase2 路径逐位不变。
     */
    // ★ 2026-12-07（世界定义 v1）：热力重映射成为默认（World.ICE_ITD_REMAP）。
    public static boolean ITD_REMAP_ON = com.EyeOfHarmonyBuffer.sim.world.World.ICE_ITD_REMAP;

    /** Apply an area loss to all categories proportionally (FSD lateral melt). */
    public void applyLateralLoss(int js, double lossArea) {
        if (!(lossArea > 0.0)) return;
        double a = totalArea(js);
        if (a <= EPS) return;
        double f = Math.max(0.0, 1.0 - lossArea / a);
        for (int c = 0; c < NCAT; c++) {
            area[c][js] *= f;
            volume[c][js] *= f;
            snow[c][js] *= f;
            fresh[c][js] *= f;
            if (thermoActive) scaleThermoCategory(js, c, f);
        }
    }

    /** Probe-only inventory of non-ice reservoirs discarded by external solid melt.
     * The caller already accounts for solid mass, salt and imposed latent heat. */
    public static final class MeltCarry {
        public double liquidKg, snowKg, enthalpyJ, solidJ;
        public double waterKg() { return liquidKg+snowKg; }
        // Signed energy: melt has already withdrawn latentJ (<0) from the sea.
        public double oceanHeat(double latentJ) { return enthalpyJ+(solidJ-latentJ); }
    }

    public MeltCarry meltWithCarry(int js,double dm) {
        if (!thermoActive || !Double.isFinite(dm) || dm<0) throw new IllegalArgumentException("melt inventory");
        MeltCarry out=new MeltCarry();
        meltVolume(js,dm,out);
        return out;
    }

    /** Remove up to dm of ice volume, starting at the thinnest category. */
    public double meltVolume(int js, double dm) {
        return meltVolume(js,dm,null);
    }

    private double meltVolume(int js, double dm, MeltCarry out) {
        double left = Math.max(0.0, dm);
        double removed = 0.0;
        for (int c = 0; c < NCAT && left > 0.0; c++) {
            double v = volume[c][js];
            if (v <= 0.0) continue;
            double take = Math.min(v, left);
            double keep = Math.max(0.0, (v - take) / v);
            if (v > 0.0) fresh[c][js] *= keep;
            if (thermoActive) scaleThermoIceOnly(js, c, keep, out);
            volume[c][js] = v - take;
            left -= take;
            removed += take;
            if (volume[c][js] <= emptyLimit()) {
                area[c][js] = 0.0;
                volume[c][js] = 0.0;
                snow[c][js] = 0.0;
                fresh[c][js] = 0.0;
            }
        }
        return removed;
    }
}
