package com.EyeOfHarmonyBuffer.sim.zonal;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM;
import com.EyeOfHarmonyBuffer.sim.atmos.ParcelLift;
import com.EyeOfHarmonyBuffer.sim.atmos.PrecipField;
import com.EyeOfHarmonyBuffer.sim.atmos.Radiation;
import com.EyeOfHarmonyBuffer.sim.atmos.VerticalColumn;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * ★ 2026-11-14（1b/2）：**同步时间步进的纬向季节模型**（19 纬一起推进）。
 *
 * <p>每步：各纬柱在固定 Ts 下解大气（|dH|<1）→ F_i；
 * 再用**隐式扩散**（三对角）把大气经向输运 Q 并入，更新 Ts。
 * 隐式 ⟹ 10 天步长也稳定（显式扩散数 D·dt/Δy² 会 >1）。
 */
public final class SeasonalZonal {

    public static final int NL = 19;
    public static final double DT_ATM = 7200.0;
    public static final int MAX_ATM = 3000;

    // 云长波研究臂的显式输入（仅 CLOUD_LW_ON=true 时用；默认关，旧路径零影响）。
    /** Research arm: prognostic column water W. Default false => old path bit-identical. */
    public static boolean W_STATE_ON = false;
    /** Research arm: use the existing ZonalWaterBudget MFC closure for W. Default false. */
    public static boolean WATER_MFC_ON = false;
    /** Retired with the 2.5D ocean removal (2026-11-16). Kept only so stale probes fail loudly. */
    @Deprecated public static final boolean OHT_FROM_OCEAN = false;
    /** Research arm: infinite-X plane geometry (q=-dF/dz, no 2*pi*R*cos). Default false. */
    public static boolean PLANE_GEOMETRY = false;

    /**
     * ★★★ 2026-11-29（P1 海气耦合）：**外部海温边界**（19 纬，K；NaN = 该纬由模型自己解）。
     *
     * <p>为什么需要：本模型原本自己解表面温度。和海洋耦合之后，海面上的表面温度必须**由海洋给**，
     * 大气只回答「在这个海温上柱的收支是多少、还给海洋多少通量」。
     *
     * <p>null ⟹ 完全旧行为（逐位不变）。这是**输入**，不是开关（A3-④）。
     */
    public static double[] SST_FIX_19 = null;

    /**
     * ★ 2026-11-30（门① 口径）：柱的大气是否包含**井混合吸收项** `K_M`。
     *
     * <p>`StationaryWave.olrClear`（模型自己的闭合）是**纯水汽**灰体 ⟹ 要复现它，柱也不能有 `K_M`。
     * `K_M` 当初加进来是为了补偿「柱太干」（单柱无水分辐合），而湿度现在由气候给定 ⟹ 不再需要。
     */
    public static boolean COLUMN_WELLMIXED = true;

    /**
     * ★★★ 2026-11-30：**柱的湿度用模型自己的 RH 闭合**（`VerticalColumn.qRef`，Betts & Miller）。
     *
     * <p>为什么：单柱 RCE 会把水汽降水掉（比气候干 2–5 倍）；而用**总体量**强制（`cwv19`）
     * 又因为廓线形状不同让 OLR 在 196…332 之间乱跳（同一个 cwv、差 135 W/m²）。
     * RH 闭合同时给出**物理廓线**与**总量**，且水汽随温度自动反馈（无自由参数）。
     */
    public static boolean PRESCRIBE_QREF = false;

    /**
     * ★★★ 2026-11-30：**水汽辐合源项**（松弛式）。柱的水汽向气候的柱水汽松弛，
     * 时标用**模型自己的降水时标** `τ = W/P`（可降水量/降水率），不是自由参数。
     *
     * <p>为什么必须是源项：覆盖 `q`（`PRESCRIBE_QREF`）会跑飞——`qRef=RH·qSat(T)` 随温度上升
     * ⟹ 凝结放潜热 ⟹ 温度更高 ⟹ 更多凝结（实测柱温冲到 ~390 K、cwv 6544）。
     * 松弛是线性稳定项，且守恒（只在纬度间重分配，总质量由 `cwv19` 定）。
     */
    public static boolean MOISTURE_RELAX = false;

    /**
     * ★★★ 2026-11-30（打断循环）：湿度目标**由柱自己的 T 廓线**导出（`qRefColumnWater`），
     * 而不是读旧气候的 `PrecipField.columnWater`。
     */
    public static boolean SELF_HUMIDITY = false;

    /** 云量 RH 阈值；ECMWF IFS/Sundqvist 形式，原文精确式待核对。 */
    public static final double CLOUD_RH_C = 0.80;
    /** 降水质量 -> 云水路径的停留时标 [s]；Smith & Barstad (2004) 的云延迟时标。 */
    public static final double CLOUD_LWP_TAU = 1000.0;
    /** 长波质量吸收系数 [m²/kg]；0.1 m²/g 的 Stephens (1978) 量级，待核对原文/单位。 */
    public static final double CLOUD_KAPPA = 100.0;

    private SeasonalZonal() {}

    public static final class Result {
        public final double[] latDeg = new double[NL];
        public final double[][] ts = new double[NL][];
        public double[][] pMmDay = null;   // 降水 [mm/day]
        public double[][] wKgM2 = null;    // 柱水汽 [kg/m²]
        public double[][] wStateKgM2 = null; // prognostic W state [kg/m²]
        public double[][] mfcMmDay = null;   // mean-flow MFC [mm/day]
        public double[][] wBudgetMmDay = null; // q-budget residual [mm/day]
        public double wStartKgM2 = 0.0, wEndKgM2 = 0.0;
        public double epIntegralKgM2 = 0.0, mfcIntegralKgM2 = 0.0;
        public double[][] tMean = null;    // 年均 T(p)（NL × N），最后一年平均
        public double[][] eMmDay = null;   // 蒸发 [mm/day]
        public double globalMeanK = 0.0;
        public double maxAmpK = 0.0;
        /** ★ 2026-11-29（P1 仪表）：最后一年的最后一步，逐纬 TOA 收支（W/m²）。 */
        public double[] asr19 = new double[NL];
        public double[] olr19 = new double[NL];
        /** 逐纬的地表净通量（正=进入表面）= 大气还给海洋/陆地的能量。 */
        public double[] surfNet19 = new double[NL];
        /** ★ 2026-11-29（P2 诊断）：逐纬年均感热/潜热（W/m²，正=离开表面）。 */
        public double[] sh19 = new double[NL];
        public double[] lh19 = new double[NL];
        /** 逐纬年均**地表吸收短波**（W/m²）—— 海洋求解器需要它按穿透分布进入。 */
        public double[] sw19 = new double[NL];
        /** 逐纬柱水汽（kg/m²），最后一年平均 —— 用来对照气候的 columnWater。 */
        public double[] cwv19 = new double[NL];
        /** 最后一步的逐纬温度廓线（诊断用，NL×N）。 */
        public double[][] tLast = null;
        /** G1：|ASR − OLR − surfNet| 的最大值（柱收支闭合残差，W/m²）。 */
        public double maxColumnResid = 0.0;
        public long ms = 0;
    }

    /** Build one cloud layer from the previous step's condensate/RH; LWP comes from the prognostic state. */
    private static void applyCloud(VerticalColumn c, double lwp) {
        if (!VerticalColumn.CLOUD_LW_ON && !VerticalColumn.CLOUD_SW_ON) return;
        int layer = -1;
        if (c.lastCloudTopPa > 0.0) {
            double best = 1.0e30;
            for (int k = 0; k < VerticalColumn.N; k++) {
                double d = Math.abs(VerticalColumn.PC[k] - c.lastCloudTopPa);
                if (d < best) { best = d; layer = k; }
            }
        } else {
            double best = -1.0;
            for (int k = 0; k < VerticalColumn.N; k++) {
                double rh = c.q[k] / Math.max(1.0e-12, ParcelLift.qs(c.t[k], VerticalColumn.PC[k]));
                if (rh > best) { best = rh; layer = k; }
            }
        }
        if (layer < 0) layer = VerticalColumn.N / 2;
        double rh = c.q[layer] / Math.max(1.0e-12, ParcelLift.qs(c.t[layer], VerticalColumn.PC[layer]));
        double frac = (rh - CLOUD_RH_C) / (1.0 - CLOUD_RH_C);
        frac = Math.max(0.0, Math.min(1.0, frac));
        c.cloudLayer = layer;
        c.cloudFrac = frac;
        c.cloudLwpKgM2 = Math.max(0.0, lwp);
        c.cloudKappaM2Kg = CLOUD_KAPPA;
    }

    public static Result run(double fixedLandFrac, int years, int stepsPerYear) {
        return run(fixedLandFrac, years, stepsPerYear, 0.0);
    }

    /**
     * ohtScale is retained only for signature compatibility and is IGNORED.
     * The 2026-11-15 audit removed the Earth T2019 OHT table from this path;
     * transport is now the model's own diffusive closure.
     */
    public static Result run(double fixedLandFrac, int years, int stepsPerYear, double ohtScale) {
        long t0 = System.currentTimeMillis();
        double[] qOht = null;   // 2.5D OHT bridge removed; model diffusion carries the transport
        Result r = new Result();
        double[] ts = new double[NL];
        VerticalColumn[] cols = new VerticalColumn[NL];
        double[] cap = new double[NL], alb = new double[NL], heat = new double[NL];
        double[] landFrac = new double[NL];
        double[] d = new double[NL];
        double[] lwpState = new double[NL];   // prognostic LWP [kg/m²], source=P, sink=LWP/tau
        double[] wState = new double[NL];     // prognostic column water [kg/m²], research arm
        for (int i = 0; i < NL; i++) {
            double lat = -90.0 + 10.0 * i;
            r.latDeg[i] = lat;
            double k = (fixedLandFrac >= 0.0) ? fixedLandFrac
                    : Math.max(0.0, Math.min(1.0, com.EyeOfHarmonyBuffer.sim2.land.ZonalLandProfile.at(Math.toRadians(lat))));
            landFrac[i] = k;
            heat[i] = (1.0 - k) * Atmosphere.C_SEA + k * Atmosphere.C_LAND;
            // ★★ 2026-11-29（P2 第一步）：**冰/雪反照率**。
            //   原实现在这里就固定成「开阔海/陆地」混合，之后永不更新 ⟹ 高纬没有冰、行星反照率只有 ~0.26
            //   ⟹ 实测 G2 = +54 W/m²（行星在吸热）。冰反照率用 climlab 的 AI=0.62（零新常数）。
            alb[i] = surfaceAlbedo(landFrac[i], 280.0);
            d[i] = 0.0;   // filled from the model's own T each step; no Earth table
            cols[i] = new VerticalColumn();
            cols[i].init(280.0, 0.010, 1.0, 6.0);
            wState[i] = cols[i].cwv();
            ts[i] = 280.0;
            cap[i] = Radiation.CP * PrecipField.P_SURF / PrecipField.G_ACC;
        }
        double dtSeason = 365.0 * 86400.0 / stepsPerYear;
        double dy = Math.toRadians(10.0) * WorldContract.R_EFF;
        double R = WorldContract.R_EFF;
        double saveAlb = VerticalColumn.ALBEDO;
        VerticalColumn.FIXED_TS = true;
        double[] f = new double[NL];
        double[] mfcStep = new double[NL];
        // ★ 2026-11-22（C 项，并行）：这几个结果数组原来在第一个线程里**懒分配**，
        //   并行后会有「两个线程各分配一份、写到被丢弃的那份」的竞态 ⟹ 提前分配。
        //   （只在最后一年写，值不受影响。）
        if (r.pMmDay == null) r.pMmDay = new double[NL][stepsPerYear];
        if (r.eMmDay == null) r.eMmDay = new double[NL][stepsPerYear];
        if (r.wBudgetMmDay == null) r.wBudgetMmDay = new double[NL][stepsPerYear];
        if (r.wKgM2 == null) r.wKgM2 = new double[NL][stepsPerYear];
        if (r.wStateKgM2 == null) r.wStateKgM2 = new double[NL][stepsPerYear];
        if (r.tMean == null) r.tMean = new double[NL][VerticalColumn.N];
        double wgtSum = 0.0;
        for (int i = 0; i < NL; i++) wgtSum += Math.cos(Math.toRadians(r.latDeg[i]));
        int k850 = 0;
        double best850 = 1.0e30;
        for (int k = 0; k < VerticalColumn.N; k++) {
            double dd = Math.abs(VerticalColumn.PC[k] - 85000.0);
            if (dd < best850) { best850 = dd; k850 = k; }
        }
        for (int y = 0; y < years; y++) {
            for (int j = 0; j < stepsPerYear; j++) {
                double theta = 2.0 * Math.PI * j / stepsPerYear;
                double dec = 0.409 * Math.cos(theta);
                // ★ 2026-11-22（C 项，并行）：19 个纬度**相互独立**（扩散与 MFC 都在本步之后串行应用）
                //   ⟹ 并行不改变任何一列的算术顺序 ⟹ 结果逐位一致（已用状态哈希验证）。
                //   反照率改用**实例级覆盖**（c.albedoOverride），否则线程间会互相踩静态 ALBEDO。
                final int yF = y, jF = j;
                final double decF = dec;
                // ★ 2026-11-29（P2）：每步按**当前表面温度**更新反照率（冰/雪反馈）。
                for (int i = 0; i < NL; i++) {
                    double tNow = ts[i];
                    double sstFixA = (SST_FIX_19 != null && i < SST_FIX_19.length) ? SST_FIX_19[i] : Double.NaN;
                    if (Double.isFinite(sstFixA)) tNow = sstFixA;
                    alb[i] = surfaceAlbedo(landFrac[i], tNow);
                }
                for (int i = 0; i < NL; i++) {
                    final int ii = i;
                    TASKS.add(() -> { stepColumn(ii, yF, jF, cols, ts, wState, lwpState, f, alb,
                            decF, dtSeason, years, stepsPerYear, r); return null; });
                }
                try {
                    POOL.invokeAll(TASKS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("SeasonalZonal parallel step interrupted", ie);
                }
                TASKS.clear();
                // 2026-11-15: MFC is applied once per step, after all columns are solved.
                if (W_STATE_ON && WATER_MFC_ON) {
                    double[] eMm = new double[NL];
                    for (int q = 0; q < NL; q++) eMm[q] = Math.max(0.0, cols[q].lastEFluxKgM2S) * 86400.0;
                    double[] pEq = ZonalWaterBudget.precipitation(r.latDeg, wState, eMm,
                            latDeg -> com.EyeOfHarmonyBuffer.sim.atmos.HadleyCell.wZmSolved(latDeg));
                    for (int i = 0; i < NL; i++) {
                        mfcStep[i] = (pEq[i] - eMm[i]) / 86400.0;
                        if (Double.isFinite(mfcStep[i])) {
                            wState[i] = Math.max(0.0, wState[i] + mfcStep[i] * dtSeason);
                        }
                    }
                    if (y == years - 1) {
                        if (r.mfcMmDay == null) r.mfcMmDay = new double[NL][stepsPerYear];
                        for (int i = 0; i < NL; i++) r.mfcMmDay[i][j] = mfcStep[i] * 86400.0;
                    }
                }
                if (W_STATE_ON) {
                    r.wEndKgM2 = 0.0;   // per-step accumulator, not annual accumulation
                    if (y == years - 1 && j == 0) {
                        for (int i = 0; i < NL; i++) r.wStartKgM2 += Math.cos(Math.toRadians(r.latDeg[i])) * wState[i];
                    }
                    for (int i = 0; i < NL; i++) {
                        double cw = Math.cos(Math.toRadians(r.latDeg[i]));
                        r.wEndKgM2 += cw * wState[i];
                        if (y == years - 1) {
                            r.epIntegralKgM2 += cw * (cols[i].lastEFluxKgM2S - cols[i].lastPFluxKgM2S) * dtSeason;
                            r.mfcIntegralKgM2 += cw * mfcStep[i] * dtSeason;
                        }
                    }
                }
                // 2026-11-15: diffusivity from the model's own 850-hPa T, not Earth tables.
                for (int i = 1; i < NL - 1; i++) {
                    d[i] = DiffusiveTransport.diffusivityFromT(r.latDeg[i],
                            cols[i - 1].t[k850], cols[i].t[k850], cols[i + 1].t[k850]);
                }
                d[0] = 0.0;
                d[NL - 1] = 0.0;
                // 隐式扩散：T^{n+1} − (dt/C)·L(T^{n+1}) = T^n + (dt/C)·F
                double[] a = new double[NL], b = new double[NL], c2 = new double[NL], rhs = new double[NL];
                for (int i = 0; i < NL; i++) {
                    double phi = Math.toRadians(r.latDeg[i]);
                    double cosI = Math.max(0.02, Math.cos(phi));
                    double km, kp, gm, gp;
                    if (PLANE_GEOMETRY) {
                        double dz = Math.toRadians(10.0) * WorldContract.R_EFF;
                        km = (i > 0) ? 0.5 * (d[i] + d[i - 1]) : 0.0;
                        kp = (i < NL - 1) ? 0.5 * (d[i] + d[i + 1]) : 0.0;
                        gm = cap[i] * km / (dz * dz);
                        gp = cap[i] * kp / (dz * dz);
                    } else {
                        km = (i > 0) ? Math.cos(0.5 * (phi + Math.toRadians(r.latDeg[i - 1]))) * 0.5 * (d[i] + d[i - 1]) : 0.0;
                        kp = (i < NL - 1) ? Math.cos(0.5 * (phi + Math.toRadians(r.latDeg[i + 1]))) * 0.5 * (d[i] + d[i + 1]) : 0.0;
                        gm = cap[i] * km / (cosI * dy * dy);
                        gp = cap[i] * kp / (cosI * dy * dy);
                    }
                    double dtc = dtSeason / heat[i];
                    a[i] = -dtc * gm;
                    c2[i] = -dtc * gp;
                    b[i] = 1.0 - a[i] - c2[i];
                    rhs[i] = ts[i] + dtc * (f[i] + (qOht == null ? 0.0 : qOht[i]));
                    // ★ 2026-11-29（P1）：外部海温的纬度上，表面温度**钉住**（方程退化为恒等行）。
                    double fixLat = (SST_FIX_19 != null && i < SST_FIX_19.length) ? SST_FIX_19[i] : Double.NaN;
                    if (Double.isFinite(fixLat)) { a[i] = 0.0; c2[i] = 0.0; b[i] = 1.0; rhs[i] = fixLat; }
                }
                double[] x = solveTri(a, b, c2, rhs);
                for (int i = 0; i < NL; i++) ts[i] = x[i];
                if (y == years - 1) {
                    if (r.ts[0] == null) for (int i = 0; i < NL; i++) r.ts[i] = new double[stepsPerYear];
                    for (int i = 0; i < NL; i++) r.ts[i][j] = ts[i];
                }
            }
        }
        VerticalColumn.FIXED_TS = false;
        VerticalColumn.ALBEDO = saveAlb;
        double wsum = 0.0, tsum = 0.0;
        for (int i = 0; i < NL; i++) {
            double cw = Math.cos(Math.toRadians(r.latDeg[i]));
            double mean = 0.0, mn = 1e9, mx = -1e9;
            for (double t : r.ts[i]) { mean += t; mn = Math.min(mn, t); mx = Math.max(mx, t); }
            mean /= r.ts[i].length;
            r.maxAmpK = Math.max(r.maxAmpK, mx - mn);
            tsum += mean * cw; wsum += cw;
        }
        if (r.tMean != null) for (int i = 0; i < NL; i++) for (int k = 0; k < VerticalColumn.N; k++) r.tMean[i][k] /= stepsPerYear;
        r.globalMeanK = tsum / wsum;
        if (wgtSum > 0.0) {
            r.wStartKgM2 /= wgtSum;
            r.wEndKgM2 /= wgtSum;
            r.epIntegralKgM2 /= wgtSum;
            r.mfcIntegralKgM2 /= wgtSum;
        }
        if (stepsPerYear > 0) {
            double inv = 1.0 / stepsPerYear;
            for (int i = 0; i < NL; i++) {
                r.asr19[i] *= inv;
                r.olr19[i] *= inv;
                r.surfNet19[i] *= inv;
                r.maxColumnResid = Math.max(r.maxColumnResid,
                        Math.abs(r.asr19[i] - r.olr19[i] - r.surfNet19[i]));
            }
        }
        r.ms = System.currentTimeMillis() - t0;
        return r;
    }

    /**
     * ★★★ 2026-11-29（P2 核心）：**把大气当状态量解** —— 柱的温度廓线自己演化，
     * 并且**大气**（不是只有地表）参与经向热输运。
     *
     * <p>为什么必须这样：`run()` 每步把柱解到「固定 Ts 下的 RCE」⟹ `Ta` 是 `Ts` 的函数 ⟹
     * 实测 `dTa/dSST = +1.447`（门 < 0.8）、`τ = 321…2429 天`（门 30–120）。
     * 真实大气让 `dTa/dSST < 1` 靠的是**水平热输运**：一个纬度的 SST 变化被邻纬度空气稀释。
     *
     * <p>实现：每步
     * <ol>
     *   <li>用上一步的 T850 算**经向扩散的辐合** `Q(i)`（W/m²，正=进入该柱）；</li>
     *   <li>`cols[i].qAtmExtraWm2 = Q(i)`（现成钩子：按质量均匀加在整层）；</li>
     *   <li>`cols[i].step(dt, cz, 200)` —— 辐射 + 对流 + 凝结，**Ts 由海洋钉住**。</li>
     * </ol>
     */
    public static Result runPrognostic(double[] sst19, int years, int stepsPerYear) {
        return runPrognostic(sst19, null, years, stepsPerYear);
    }

    /**
     * ★★★ 2026-11-30（门①）：**湿度由气候给定**的版本。
     *
     * <p>为什么必须给：单柱 RCE 会把水汽降水掉，实测比气候干 2–5 倍
     * （0°: 12.9 vs 33.6；40°: 4.1 vs 13.7）⟹ 长波永远对不上。而 `olrClear` 用的水汽
     * 来自 {@code PrecipField.columnWater}（体量式，≈33 kg/m²）⟹ 两者不是同一个大气。
     *
     * <p>口径与 {@code StationaryWave.olrColumn} 一致：`q(k) = cwv / MASS_TOTAL`（均匀）。
     *
     * @param cwv19 逐纬柱水汽 [kg/m²]；null ⟹ 退回「柱自己解湿度」的旧行为
     */
    public static Result runPrognostic(double[] sst19, double[] cwv19, int years, int stepsPerYear) {
        // ★★★ 2026-11-30（仪表修复）：**显式固定光学口径**。
        //   长波在 `VerticalColumn.setupOptics()` 里由【全局可变状态】K_M/K_W 决定，而它们
        //   会由 `ClimlabEBM.buildSelfRadiationState()` 永久改写 ⟹ 不同调用者会拿到不同口径：
        //   实测同一个 Ts=283 K，有井混合项时 OLR≈250，没有时 OLR≈322（差 72 W/m²！）。
        //   这里先按生产口径建一次辐射状态，保证本方法的结果可复现、与生产一致。
        ClimlabEBM.buildSelfRadiationState();
        // ★ 2026-11-30（诊断臂）：`buildSelfRadiationState()` 会**无条件**把 W_REF 改成世界柱水汽均值
        //   （≈28.9），而 K_W ∝ 1/W_REF ⟹ 光学厚度被钉死在 TAU0_LW，水汽反馈被关掉。
        //   这里可把 W_REF 钉回设计值 50（`VerticalColumn.W_REF_DESIGN = 50`）。
        if (VerticalColumn.W_REF_FORCE_DESIGN) {
            VerticalColumn.W_REF = VerticalColumn.W_REF_DESIGN;
            VerticalColumn.setupOptics();
        }
        if (!COLUMN_WELLMIXED) {
            VerticalColumn.KM_WELLMIXED_ON = false;
            VerticalColumn.K_M = 0.0;
            VerticalColumn.setupOptics();
        }
        long t0 = System.currentTimeMillis();
        Result r = new Result();
        VerticalColumn[] cols = new VerticalColumn[NL];
        double[] landFrac = new double[NL], alb = new double[NL], qAtm = new double[NL], d = new double[NL];
        double[] lwpState = new double[NL];   // ★ 2026-11-29：预报路径也必须配云（原来漏了）
        int k850 = 0;
        double best850 = 1.0e30;
        for (int k = 0; k < VerticalColumn.N; k++) {
            double dd = Math.abs(VerticalColumn.PC[k] - 85000.0);
            if (dd < best850) { best850 = dd; k850 = k; }
        }
        for (int i = 0; i < NL; i++) {
            double lat = -90.0 + 10.0 * i;
            r.latDeg[i] = lat;
            landFrac[i] = Math.max(0.0, Math.min(1.0,
                    com.EyeOfHarmonyBuffer.sim2.land.ZonalLandProfile.at(Math.toRadians(lat))));
            cols[i] = new VerticalColumn();
            cols[i].init(280.0, 0.010, 1.0, 6.0);
        }
        double dtSeason = 365.0 * 86400.0 / stepsPerYear;
        double dy = Math.toRadians(10.0) * WorldContract.R_EFF;
        double cap = Radiation.CP * PrecipField.P_SURF / PrecipField.G_ACC;
        boolean saveFixed = VerticalColumn.FIXED_TS;
        VerticalColumn.FIXED_TS = true;
        try {
            for (int y = 0; y < years; y++) {
                for (int j = 0; j < stepsPerYear; j++) {
                    double theta = 2.0 * Math.PI * j / stepsPerYear;
                    double dec = 0.409 * Math.cos(theta);
                    // (1) 经向扩散率（用上一步的 T850）
                    for (int i = 1; i < NL - 1; i++) {
                        d[i] = DiffusiveTransport.diffusivityFromT(r.latDeg[i],
                                cols[i - 1].t[k850], cols[i].t[k850], cols[i + 1].t[k850]);
                    }
                    d[0] = 0.0; d[NL - 1] = 0.0;
                    // (2) 每根柱自己往前走一步（Ts 由海洋给）
                    for (int i = 0; i < NL; i++) {
                        VerticalColumn c = cols[i];
                        double ts = sst19[i];
                        c.tSfc = ts;
                        alb[i] = surfaceAlbedo(landFrac[i], ts);
                        c.albedoOverride = alb[i];
                        c.qAtmExtraWm2 = 0.0;   // ★ 改用逐层扩散（见下），不再整层均匀加热
                        applyCloud(c, lwpState[i]);
                        if (PRESCRIBE_QREF) {
                            for (int kk = 0; kk < VerticalColumn.N; kk++) c.q[kk] = c.qRef(kk);
                        }
                        if (MOISTURE_RELAX && cwv19 != null) {
                            double W = c.cwv();
                            double pStepM = (c.precipConv + c.precipLs) / dtSeason;   // kg/m²/s
                            double tauM = pStepM > 1.0e-9 ? Math.max(1.0, W / pStepM) : 5.0 * 86400.0;
                            double frac = Math.min(0.5, dtSeason / tauM);
                            double target = SELF_HUMIDITY ? c.qRefColumnWater() : Math.max(0.0, cwv19[i]);
                            double dW = (target - W) * frac;
                            if (W > 1.0e-9) {
                                double fac = 1.0 + dW / W;
                                for (int kk = 0; kk < VerticalColumn.N; kk++) c.q[kk] *= fac;
                                // ★★★ 2026-11-30（守恒修复）：注入的水汽必须按「蒸发」记账。
                                //   不记账的后果实测：热带 P≈4.6 mm/day ⟹ 凝结释放 L·P = 132 W/m²，
                                //   正好等于「表面通量 146 vs TOA 14」的那个缺口。
                                // 从**表层**扣潜热（水汽按「从海表蒸发」来）：能量守恒，且不动 lastSurfNet 的定义。
                                c.t[VerticalColumn.N - 1] -= Radiation.LV * dW / (VerticalColumn.MASS[VerticalColumn.N - 1] * Radiation.CP);
                            }
                        }
                        if (cwv19 != null) {
                            // ★ 2026-11-30：**保持廓线形状、只缩放总量**（均匀铺到高空会让很冷的层发射，OLR 崩）
                            double cur = c.cwv();
                            if (cur > 1.0e-6) {
                                double fac = Math.max(0.0, cwv19[i]) / cur;
                                for (int kk = 0; kk < VerticalColumn.N; kk++) c.q[kk] *= fac;
                            } else {
                                double qU = Math.max(0.0, cwv19[i]) / VerticalColumn.MASS_TOTAL;
                                for (int kk = 0; kk < VerticalColumn.N; kk++) c.q[kk] = qU;
                            }
                        }
                        double cz = Math.max(0.01, Radiation.insolation(Math.toRadians(r.latDeg[i]), dec) / VerticalColumn.S0);
                        if (cwv19 != null) {
                            // ★ RCE-with-fixed-q：每步把柱解到（给定水汽下的）平衡，收支才闭合
                            c.solveAtmosphereFixedQ(cwv19[i], 7200.0, cz, 200.0, 1.0, 50);
                            // ★★ 2026-11-30（记账修复）：用**收敛后的状态**重算一次辐射再采样，
                            //   否则 asr/olr 是收敛前最后一步的值，与 surfNet 差 6.3 W/m²。
                            c.radiation(cz, 0.0);
                        } else {
                            c.step(dtSeason, cz, 200.0);
                        }
                        // ★ step() 只填 precipConv/precipLs（每步质量 kg/m²），不填 lastPFluxKgM2S。
                        double pStep = c.precipConv + c.precipLs;
                        lwpState[i] = (lwpState[i] + Math.max(0.0, pStep)) / (1.0 + dtSeason / CLOUD_LWP_TAU);

                        if (y == years - 1) {
                            r.asr19[i] += c.asr;
                            r.olr19[i] += c.olr;
                            r.surfNet19[i] += c.lastSurfNet;
                            r.sh19[i] += c.sh;
                            r.lh19[i] += c.lh;
                            r.sw19[i] += c.swSfcDown * (1.0 - alb[i]);
                            r.cwv19[i] += c.cwv();
                            if (y == years - 1 && j == stepsPerYear - 1) {
                                if (r.tLast == null) r.tLast = new double[NL][VerticalColumn.N];
                                System.arraycopy(c.t, 0, r.tLast[i], 0, VerticalColumn.N);
                            }
                            if (r.ts[i] == null) r.ts[i] = new double[stepsPerYear];
                            r.ts[i][j] = c.t[VerticalColumn.N - 1];
                        }
                    }
                    // (3) ★ 2026-11-29（P2 修正）：**逐层**经向扩散（涡动扩散作用在每一层，
                    //     热容量用该层的质量），而不是把辐合整层均匀灌进去。
                    //     旧做法实测把极区柱底加热到 290 K（海面只有 240 K）——边界层是反的。
                    for (int k = 0; k < VerticalColumn.N; k++) {
                        double capK = Radiation.CP * VerticalColumn.MASS[k];
                        double[] a1 = new double[NL], b1 = new double[NL], c3 = new double[NL], r1 = new double[NL];
                        for (int i = 0; i < NL; i++) {
                            double cosI = Math.max(0.02, Math.cos(Math.toRadians(r.latDeg[i])));
                            // ★★ 守恒形式：扩散率乘**界面** cos，除以**中心** cos ⟹ 全球求和严格抵消
                            double km = 0.0, kp = 0.0;
                            if (i > 0) {
                                double cosM = Math.max(0.02, Math.cos(Math.toRadians(0.5 * (r.latDeg[i] + r.latDeg[i - 1]))));
                                km = cosM * 0.5 * (d[i] + d[i - 1]);
                            }
                            if (i < NL - 1) {
                                double cosP = Math.max(0.02, Math.cos(Math.toRadians(0.5 * (r.latDeg[i] + r.latDeg[i + 1]))));
                                kp = cosP * 0.5 * (d[i] + d[i + 1]);
                            }
                            double dtc = dtSeason / capK;
                            a1[i] = -dtc * capK * km / (cosI * dy * dy);
                            c3[i] = -dtc * capK * kp / (cosI * dy * dy);
                            b1[i] = 1.0 - a1[i] - c3[i];
                            r1[i] = cols[i].t[k];
                        }
                        double[] xk = solveTri(a1, b1, c3, r1);
                        for (int i = 0; i < NL; i++) cols[i].t[k] = xk[i];
                        // ★★ 2026-11-30（P2 补物理）：**水汽也要经向输送**。
                        //   只有温度扩散时，每根柱会把水汽"下干"：实测 RCE 柱 cwv 比气候少 1.5–4 倍
                        //   （0°: 23.8 vs 34.6；40°: 4.1 vs 13.7）⟹ 长波太透明、OLR 基准对不上。
                        //   与温度同构：扩散系数相同，"热容量"换成该层质量 MASS[k]。
                        if (cwv19 != null) continue;   // 湿度由气候给 ⟹ 不做水汽输送
                        double capQ = VerticalColumn.MASS[k];
                        double[] aq = new double[NL], bq = new double[NL], cq = new double[NL], rq = new double[NL];
                        for (int i = 0; i < NL; i++) {
                            double cosI = Math.max(0.02, Math.cos(Math.toRadians(r.latDeg[i])));
                            double km = 0.0, kp = 0.0;
                            if (i > 0) {
                                double cosM = Math.max(0.02, Math.cos(Math.toRadians(0.5 * (r.latDeg[i] + r.latDeg[i - 1]))));
                                km = cosM * 0.5 * (d[i] + d[i - 1]);
                            }
                            if (i < NL - 1) {
                                double cosP = Math.max(0.02, Math.cos(Math.toRadians(0.5 * (r.latDeg[i] + r.latDeg[i + 1]))));
                                kp = cosP * 0.5 * (d[i] + d[i + 1]);
                            }
                            double dtc = dtSeason / capQ;
                            aq[i] = -dtc * capQ * km / (cosI * dy * dy);
                            cq[i] = -dtc * capQ * kp / (cosI * dy * dy);
                            bq[i] = 1.0 - aq[i] - cq[i];
                            rq[i] = cols[i].q[k];
                        }
                        double[] qk = solveTri(aq, bq, cq, rq);
                        for (int i = 0; i < NL; i++) if (qk[i] > 0.0) cols[i].q[k] = qk[i];
                    }
                }
            }
        } finally {
            VerticalColumn.FIXED_TS = saveFixed;
        }
        if (stepsPerYear > 0) {
            double inv = 1.0 / stepsPerYear;
            for (int i = 0; i < NL; i++) {
                r.asr19[i] *= inv; r.olr19[i] *= inv; r.surfNet19[i] *= inv;
                r.sh19[i] *= inv; r.lh19[i] *= inv; r.sw19[i] *= inv; r.cwv19[i] *= inv;
                r.maxColumnResid = Math.max(r.maxColumnResid,
                        Math.abs(r.asr19[i] - r.olr19[i] - r.surfNet19[i]));
            }
        }
        r.ms = System.currentTimeMillis() - t0;
        return r;
    }

    /**
     * ★★ 2026-11-29（P2 第一步）：**地表反照率**（含冰/雪）。
     *
     * <p>冰/雪判据与常数全部来自 climlab（{@link ClimlabEBM#TF_C}、{@link ClimlabEBM#AI}）⟹ 零新参数（G5）。
     * 冰覆盖时取 AI；否则开阔海/陆地按陆地占比混合。
     */
    private static double surfaceAlbedo(double landFrac, double tSfcK) {
        double open = Radiation.ALB_SEA + landFrac * (Radiation.ALB_LAND - Radiation.ALB_SEA);
        boolean frozen = tSfcK < ClimlabEBM.TF_C + 273.15;
        return frozen ? Math.max(open, ClimlabEBM.AI) : open;
    }

    private static double[] solveTri(double[] a, double[] b, double[] c, double[] d) {
        int n = b.length;
        double[] cp = new double[n], dp = new double[n], x = new double[n];
        cp[0] = c[0] / b[0]; dp[0] = d[0] / b[0];
        for (int i = 1; i < n; i++) {
            double m = b[i] - a[i] * cp[i - 1];
            cp[i] = (i < n - 1) ? c[i] / m : 0.0;
            dp[i] = (d[i] - a[i] * dp[i - 1]) / m;
        }
        x[n - 1] = dp[n - 1];
        for (int i = n - 2; i >= 0; i--) x[i] = dp[i] - cp[i] * x[i + 1];
        return x;
    }

    // ==================== 并行（C 项） ====================

    /** 19 纬并行用的固定线程池（惰性创建；线程数 = min(NL, 可用核数)）。 */
    private static final java.util.concurrent.ExecutorService POOL =
            java.util.concurrent.Executors.newFixedThreadPool(
                    Math.max(1, Math.min(NL, Runtime.getRuntime().availableProcessors())),
                    rr -> {
                        Thread t = new Thread(rr, "seasonal-zonal-col");
                        t.setDaemon(true);
                        return t;
                    });

    /** 每步复用的任务列表（避免每步 new 19 个对象）。 */
    private static final java.util.List<java.util.concurrent.Callable<Void>> TASKS =
            new java.util.ArrayList<>(NL);

    /**
     * 单个纬度的推进（从 run() 的循环体**逐字**提取）。
     *
     * <p>★ 2026-11-22（C 项，并行）：提取成静态方法是为了让 19 个纬度能并行；
     * 方法体内的算术顺序与原来**逐字相同**，因此结果逐位一致。
     * 唯一的改动是反照率从「写静态 ALBEDO」改成「写实例的 albedoOverride」。
     */
    private static void stepColumn(int i, int y, int j, VerticalColumn[] cols, double[] ts,
                                   double[] wState, double[] lwpState, double[] f, double[] alb,
                                   double dec, double dtSeason, int years, int stepsPerYear,
                                   Result r) {
        VerticalColumn c = cols[i];
        c.albedoOverride = alb[i];
        if (W_STATE_ON) c.setColumnWater(wState[i]);
        // ★ 2026-11-29（P1）：有外部海温就用它（海洋给表面温度），否则自己解。
        double sstFix = (SST_FIX_19 != null && i < SST_FIX_19.length) ? SST_FIX_19[i] : Double.NaN;
        c.tSfc = Double.isFinite(sstFix) ? sstFix : ts[i];
        double latRad = Math.toRadians(r.latDeg[i]);
        double cz = Math.max(0.01, Radiation.insolation(latRad, dec) / VerticalColumn.S0);
        applyCloud(c, lwpState[i]);
        c.solveAtmosphere(DT_ATM, cz, 200.0, 1.0, MAX_ATM);
        f[i] = c.lastSurfNet;
        if (Boolean.getBoolean("eoh.zonal.debug") && i == NL - 1 && y == years - 1 && j == stepsPerYear - 1) {
            System.out.println(String.format(java.util.Locale.ROOT,
                "[DBG] lat=%+.0f tSfc=%.2f alb=%.3f cz=%.3f olr=%.2f asr=%.2f surf=%.2f Ttop=%.1f Tbot=%.1f tau=%.3f cloudLayer=%d res=%.3f",
                r.latDeg[i], c.tSfc, alb[i], cz, c.olr, c.asr, c.lastSurfNet, c.t[0], c.t[VerticalColumn.N - 1],
                c.lastTauTot, c.cloudLayer, c.budgetResidual())
                + String.format(java.util.Locale.ROOT, " cwv=%.2f sh=%.1f lh=%.1f qBot=%.3e KM=%.3e KW=%.3e", c.cwv(), c.sh, c.lh, c.q[VerticalColumn.N - 1], VerticalColumn.K_M, VerticalColumn.K_W));
        }
        if (y == years - 1) {   // ★ 2026-11-29（P1）：**全年平均**，不是单步瞬时
            r.asr19[i] += c.asr;
            r.olr19[i] += c.olr;
            r.surfNet19[i] += c.lastSurfNet;
        }
        // prognostic cloud water: source P, sink LWP/tau, implicit update
        lwpState[i] = (lwpState[i] + Math.max(0.0, c.lastPFluxKgM2S) * dtSeason)
                / (1.0 + dtSeason / CLOUD_LWP_TAU);
        if (W_STATE_ON) {
            wState[i] = c.cwv();
        }
        if (y == years - 1) {
            r.pMmDay[i][j] = c.lastPFluxKgM2S * 86400.0;
            r.eMmDay[i][j] = c.lastEFluxKgM2S * 86400.0;
            r.wBudgetMmDay[i][j] = c.lastWBudgetResidualMean * 86400.0;
            r.wKgM2[i][j] = c.cwv();
            r.wStateKgM2[i][j] = wState[i];
            for (int k = 0; k < VerticalColumn.N; k++) r.tMean[i][k] += c.t[k];
        }
    }
}