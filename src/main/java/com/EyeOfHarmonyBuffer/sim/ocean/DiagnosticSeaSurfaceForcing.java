package com.EyeOfHarmonyBuffer.sim.ocean;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.atmos.AtmosphereBoundaryLayer1D;
import com.EyeOfHarmonyBuffer.sim.atmos.PrecipField;
import com.EyeOfHarmonyBuffer.sim.atmos.Radiation;
import com.EyeOfHarmonyBuffer.sim.ocean.staticcore.AdvectionDiffusionSolver;
import com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants;
import com.EyeOfHarmonyBuffer.sim.ocean.staticcore.P28EnergyLedger;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;
import java.util.HashMap;

/**
 * F2 诊断版 L0 -> L1 通量（默认无消费者）。
 *
 * <p>只用现有 Atmosphere/Radiation/PrecipField 公式，不新增常数。
 * <p>风应力/热通量可用；淡水 E-P 尚未接线，调用会抛 UnsupportedOperationException，
 * 不返回假 0。
 */
public final class DiagnosticSeaSurfaceForcing implements SeaSurfaceForcing {

    private final long seed;
    private final int cell;
    private final int gradStep;
    private final HashMap<Long, double[]> ATMO = new HashMap<>();
    private final HashMap<Long, AtmosphereBoundaryLayer1D> ABL = new HashMap<>();
    /**
     * ★★ 2026-12-14（性能）：windAt() 的缓存。
     *
     * <p>为什么可以缓存：windAt 只读 (x,z,θ) 与 kappa/WALKER_PROVIDER，**不写任何物理状态**
     * （只写 WALKER_CALLS 这类诊断计数）。实测它占一季的 **40%**（80 s 里的 30 s）。
     *
     * <p>失效：{@link #clearMemo()}（AirSeaCoupling 每轮换 provider 时调用）。
     */
    private final HashMap<Long, double[]> WIND = new HashMap<>();
    /** surfaceTemp 缓存（纯函数：只读 zonal 表 + κ，不写状态）。 */
    private final HashMap<Long, Double> TSURF = new HashMap<>();
    /** eddyWindSpeed10m 缓存（纯函数：只读 (lat, θ)）。 */
    private final HashMap<Long, Double> EDDY = new HashMap<>();
    /** 2026-11-22 (#4)：默认关；打开才建 per-cell 1D ABL。 */
    // ★ 2026-12-11（P23，A3-④：物理只有一条路）：原来的 `ATMOS_ABL_1D_ON` 开关**已删除**。
    //   它曾默认关、且只在 legacy 冰分支里被推进 ⟹ 实测 ABL_ADV_CALLS=0：边界层从未运行，
    //   atmo() 永远读初值（气候基线 Ta），于是冰面 Ta 比融点低 20–30 K、感热 150–880 W/m²、
    //   融化判据永不成立、冰只增不减。接进 PHASE2 并验证后（极区 SH 156→31 W/m²、65°S 夏季出现
    //   表面融化、年冰体积 −6.2%、26 门仅 T2 残差改善），**不再保留"关"的那一支**。
    public static long ABL_ATMO_CALLS = 0, ABL_ADV_CALLS = 0, ABL_STEP_CALLS = 0;
    public static double ABL_MIN_THETA = Double.POSITIVE_INFINITY;
    /** RS-P0 G6-1 landmine: cloud LW surface increment without a TOA/OLR counterpart -- warn once. */
    public static double ABL_MAX_THETA = Double.NEGATIVE_INFINITY;
    public static double ABL_LAST_BEFORE = Double.NaN, ABL_LAST_AFTER = Double.NaN;

    private final boolean allWetFixture;

    public DiagnosticSeaSurfaceForcing(long seed, int cell, int gradStep) {
        this(seed, cell, gradStep, false);
    }

    /** Test fixture only: the prescribed all-wet ocean has no land lapse-rate term. */
    public static DiagnosticSeaSurfaceForcing allWetFixture(long seed, int cell, int gradStep) {
        return new DiagnosticSeaSurfaceForcing(seed, cell, gradStep, true);
    }

    private DiagnosticSeaSurfaceForcing(long seed, int cell, int gradStep, boolean allWetFixture) {
        this.allWetFixture = allWetFixture;
        this.seed = seed;
        this.cell = cell;
        this.gradStep = gradStep;
    }

    private double freeTemperature(int x, int z, double theta) {
        if (!allWetFixture) return Atmosphere.surfaceTemp(x, z, seed, cell, theta);
        return Atmosphere.seaSurfaceTemp(WorldContract.latOf(z), theta) + Atmosphere.sstAnom(x, z, theta);
    }

    private static long key(int x, int z, double theta) {
        long h = x * 1000003L + z;
        h = h * 31 + Double.doubleToLongBits(theta);
        return h;
    }

    private static long ablKey(int x, int z) { return x * 1000003L + z; }

    /** eddyWindSpeed10m 的缓存（纯函数）。 */
    private double eddyCached(double latRad, double theta) {
        long k = Double.doubleToLongBits(latRad) * 31 + Double.doubleToLongBits(theta);
        Double v = EDDY.get(k);
        if (v != null) return v;
        double e = Atmosphere.eddyWindSpeed10m(latRad, theta);
        if (EDDY.size() > 200000) EDDY.clear();
        EDDY.put(k, e);
        return e;
    }

    private AtmosphereBoundaryLayer1D ablFor(int x, int z, double theta) {
        long k = ablKey(x, z);
        AtmosphereBoundaryLayer1D c = ABL.get(k);
        if (c != null) return c;
        c = new AtmosphereBoundaryLayer1D(new double[]{2.0, 10.0, 30.0});
        double tclim = freeTemperature(x, z, theta);
        if (!Double.isFinite(tclim)) return null;
        double qclim = PrecipField.qAir(tclim);
        double[] uv = Atmosphere.windAt(x, z, seed, cell, theta, gradStep);
        for (int n = 0; n < c.z.length; n++) {
            c.theta[n] = tclim;
            c.q[n] = qclim;
            c.u[n] = uv[0];
            c.v[n] = uv[1];
        }
        if (ABL.size() > 100000) ABL.clear();
        ABL.put(k, c);
        return c;
    }

    /** 诊断开关：冻结 ABL 演化（只用于受控 A/B；默认 true）。 */
    public static boolean ABL_ADVANCE_ON = true;
    @Override public void advanceBoundaryLayer(int x, int z, double theta, double dt, double tsK, double qs) {
        if (P28EnergyLedger.ON) AtmosphereBoundaryLayer1D.LAST_ENERGY_VALID = false;
        if (!ABL_ADVANCE_ON) return;
        AtmosphereBoundaryLayer1D c = ABL.get(ablKey(x, z));
        if (c == null || !Double.isFinite(c.theta[0])) return;
        ABL_ADV_CALLS++;
        ABL_LAST_BEFORE = c.theta[0];
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(9);
        double freeT = freeTemperature(x, z, theta);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(9);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(10);
        double freeQ = PrecipField.qAir(freeT);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(10);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(11);
        double[] uv = Atmosphere.windAt(x, z, seed, cell, theta, gradStep);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(11);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(12);
        double[] at = atmo(x, z, theta);
        double chv = at[2];
        c.surfaceAOverride = Double.isFinite(chv) ? chv / Atmosphere.RHO_AIR : Double.NaN;
        try {
            c.coupledSurfaceStep(dt, tsK, qs, freeT, freeQ, uv[0], uv[1],
                    Atmosphere.RHO_AIR, PrecipField.CP_AIR, Radiation.LV,
                    0.0, 0.0, 0.985);
        } finally {
            c.surfaceAOverride = Double.NaN;
        }
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(12);
        ABL_STEP_CALLS++;
        ABL_LAST_AFTER = c.theta[0];
    }

    @Override public void solveSteadyBoundaryLayer(int x, int z, double theta, double tsK, double qs) {
        if (P28EnergyLedger.ON) AtmosphereBoundaryLayer1D.LAST_ENERGY_VALID = false;
        if (!ABL_ADVANCE_ON) return;
        AtmosphereBoundaryLayer1D c = ABL.get(ablKey(x, z));
        if (c == null) c = ablFor(x, z, theta);
        if (c == null || !Double.isFinite(c.theta[0])) return;
        double freeT = freeTemperature(x, z, theta);
        double freeQ = PrecipField.qAir(freeT);
        double[] uv = Atmosphere.windAt(x, z, seed, cell, theta, gradStep);
        double[] at = atmo(x, z, theta);
        double chv = at[2];
        c.surfaceAOverride = Double.isFinite(chv) ? chv / Atmosphere.RHO_AIR : Double.NaN;
        try {
            c.solveSteady(tsK, qs, freeT, freeQ, uv[0], uv[1],
                    Atmosphere.RHO_AIR, PrecipField.CP_AIR, 200, 1.0e-10);
        } finally {
            c.surfaceAOverride = Double.NaN;
        }
        ABL_LAST_BEFORE = c.theta[0];
        ABL_LAST_AFTER = c.theta[0];
    }
    /**
     * P28 自洽闭合用：深拷贝全部已创建的 1D ABL 列。
     * 返回的 HashMap 快照独立于当前 ABL，可反复 restore。
     */
    @Override public Object snapshotBoundaryLayer() {
        HashMap<Long, AtmosphereBoundaryLayer1D> copy = new HashMap<>();
        for (Long k : ABL.keySet()) copy.put(k, ABL.get(k).copy());
        return copy;
    }

    @Override @SuppressWarnings("unchecked")
    public void restoreBoundaryLayer(Object snapshot) {
        ABL.clear();
        if (snapshot == null) return;
        HashMap<Long, AtmosphereBoundaryLayer1D> copy =
                (HashMap<Long, AtmosphereBoundaryLayer1D>) snapshot;
        for (Long k : copy.keySet()) ABL.put(k, copy.get(k).copy());
    }

    @Override @SuppressWarnings("unchecked")
    public double boundaryLayerMaxThetaChange(Object snapshot) {
        if (!(snapshot instanceof HashMap)) return Double.NaN;
        HashMap<Long, AtmosphereBoundaryLayer1D> snap =
                (HashMap<Long, AtmosphereBoundaryLayer1D>) snapshot;
        double mx = 0.0;
        boolean any = false;
        for (Long k : ABL.keySet()) {
            AtmosphereBoundaryLayer1D b = snap.get(k);
            if (b == null) continue;
            AtmosphereBoundaryLayer1D a = ABL.get(k);
            any = true;
            int n = Math.min(a.theta.length, b.theta.length);
            for (int i = 0; i < n; i++) mx = Math.max(mx, Math.abs(a.theta[i] - b.theta[i]));
        }
        return any ? mx : 0.0;
    }

    @Override @SuppressWarnings("unchecked")
    public void relaxBoundaryLayer(Object snapshot, double newWeight) {
        if (!(snapshot instanceof HashMap)) return;
        double keep = Math.max(0.0, Math.min(1.0, newWeight));
        HashMap<Long, AtmosphereBoundaryLayer1D> snap =
                (HashMap<Long, AtmosphereBoundaryLayer1D>) snapshot;
        for (Long k : ABL.keySet()) {
            AtmosphereBoundaryLayer1D old = snap.get(k);
            if (old == null) continue;
            AtmosphereBoundaryLayer1D now = ABL.get(k);
            int n = Math.min(now.theta.length, old.theta.length);
            for (int i = 0; i < n; i++) {
                now.theta[i] = old.theta[i] + keep * (now.theta[i] - old.theta[i]);
                now.q[i] = old.q[i] + keep * (now.q[i] - old.q[i]);
                now.u[i] = old.u[i] + keep * (now.u[i] - old.u[i]);
                now.v[i] = old.v[i] + keep * (now.v[i] - old.v[i]);
            }
        }
    }

    @Override public int boundaryLayerProfileSize() { return 12; }

    @Override public double[] packBoundaryLayerProfile(int x, int z, double theta) {
        AtmosphereBoundaryLayer1D c = ablFor(x, z, theta);
        if (c == null) return null;
        int n = c.z.length;
        double[] p = new double[4 * n];
        for (int k = 0; k < n; k++) {
            p[k] = c.theta[k];
            p[n + k] = c.q[k];
            p[2 * n + k] = c.u[k];
            p[3 * n + k] = c.v[k];
        }
        return p;
    }

    @Override public void unpackBoundaryLayerProfile(int x, int z, double theta, double[] profile) {
        if (profile == null) return;
        AtmosphereBoundaryLayer1D c = ablFor(x, z, theta);
        if (c == null) return;
        int n = c.z.length;
        if (profile.length < 4 * n) return;
        for (int k = 0; k < n; k++) {
            c.theta[k] = profile[k];
            c.q[k] = profile[n + k];
            c.u[k] = profile[2 * n + k];
            c.v[k] = profile[3 * n + k];
        }
    }

    /** [ta, qa, chv, wind]；只依赖 (x,z,theta)。 */
    private double[] atmo(int x, int z, double theta) {
        long k = key(x, z, theta);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(17);
        // ★ 2026-12-11（P23）：边界层是**每列的状态**（每步都在变）⟹ atmo() 不再走 (x,z,θ) 缓存。
        //   原来那条缓存的键不含 ABL 状态（A6「缓存键漏了输入」），P23 之前靠开关把缓存绕开。
        //
        // ★★ 2026-12-14（性能）：**恢复单条记忆化，但由调用方显式失效**。
        //   二分求冰面温度（iceSurfaceFlux，24 次迭代 + 2 次端点）用的是同一个 (x,z,θ)，
        //   冰/边界层状态在这期间不变 ⟹ 26 次 atmo 可以只算 1 次。
        //   （曾试过恢复它：26 次二分只算 1 次 atmo，提速 4×，但 maxT 偏 −2.95 K ⟹ 不纯，已删。）
        // ※ 2026-12-14：曾试过单条记忆化（26 次二分只算 1 次 atmo），提速 4×，
        //   但实测 maxT 偏 −2.95 K ⟹ atmo() 对演化中的状态**不是纯函数**，记忆化不合法。已删除。
        //   要用这个提速，必须先让 atmo() 成为纯函数（或按"每次二分快照一次"重构签名）。
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(18);
        long kt = key(x, z, theta);
        Double taBoxed = TSURF.get(kt);
        double ta;
        if (taBoxed != null) {
            ta = taBoxed;
        } else {
            ta = freeTemperature(x, z, theta);
            if (TSURF.size() > 200000) TSURF.clear();
            TSURF.put(kt, ta);
        }
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(18);
        if (AdvectionDiffusionSolver.D3_ICE_ATMOS_ON && Atmosphere.ICE_PROVIDER != null) {
            Atmosphere.IceProvider p = Atmosphere.ICE_PROVIDER;
            double fi = p.iceFraction(x, z);
            double ts = p.iceSurfaceTemp(x, z);
            if (fi > 0.0 && Double.isFinite(ts)) {
                if (fi > 1.0) fi = 1.0;
                ta += fi * (ts - ta);
            }
        }
        // ★ 2026-12-03（Phase 1 / P1-2）：slab 大气——用有自己能量收支的 T_atm 替代诊断 ta。
        //   null 时逐位不变；NaN（干格/无根）时回落到诊断 ta。
        Atmosphere.TatmProvider tp = Atmosphere.TATM_PROVIDER;
        if (tp != null) {
            double tAtm = tp.tAtm(x, z, theta);
            if (Double.isFinite(tAtm)) ta = tAtm;
        }
        double qa = PrecipField.qAir(ta);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(19);
        long kw = key(x, z, theta);
        double[] uv = WIND.get(kw);
        if (uv == null) {
            uv = Atmosphere.windAt(x, z, seed, cell, theta, gradStep);
            if (WIND.size() > 200000) WIND.clear();
            WIND.put(kw, uv);
        }
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(19);
        double u = uv[0], v = uv[1];
        // 2026-11-20（D1b）：沃克项在 Atmosphere.windAt 里加（这里不再重复，避免双计）。
        double wind = Math.hypot(u, v);
        // 2026-12-01（用户裁决：不再 A/B，物理直接落地）：海洋强迫的风速含天气尺度涡动风。
        double latRad = WorldContract.latOf(z);
        double windEff = Math.hypot(wind, eddyCached(latRad, theta));
        double chv = Radiation.bulkCoeff(0.0, windEff);
        // ★ 2026-12-11（P23）：**表面通量一律用 1-D 边界层的最低层**（唯一路径）。
        //   边界层每步由 AD 的冰步推进（advanceBoundaryLayer），顶层通过 K 廓线耦回自由大气。
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(20);
        AtmosphereBoundaryLayer1D c = ablFor(x, z, theta);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(20);
        // ★ 2026-12-11（F-2）：四个量**都要**判有限。原来只判 theta[0]，而 q/u/v 由三对角隐式步给出，
        //   一旦某步退化就可能出 NaN ⟹ chv/通量 NaN ⟹ 表层 T = NaN ⟹ 海洋速度爆炸
        //   （实测 P3DOCEAN/NEVPDYN：PROGNOSTIC_T_NONFINITE 后 ICE_CFL_TOO_LARGE, uF=-1.29e6 m/s）。
        if (c != null && Double.isFinite(c.theta[0]) && Double.isFinite(c.q[0])
                && Double.isFinite(c.u[0]) && Double.isFinite(c.v[0])) {
            ABL_ATMO_CALLS++;
            ABL_MIN_THETA = Math.min(ABL_MIN_THETA, c.theta[0]);
            ABL_MAX_THETA = Math.max(ABL_MAX_THETA, c.theta[0]);
            ta = c.theta[0];
            qa = c.q[0];
            u = c.u[0];
            v = c.v[0];
            wind = Math.hypot(u, v);
            windEff = Math.hypot(wind, eddyCached(latRad, theta));
            chv = Radiation.bulkCoeff(0.0, windEff);
        }
        // 2026-12-05：降水派生云量 cf 通道已删除（不守恒，且云的长波已由 applyCloud 双侧一致）。
        double[] a = new double[]{ta, qa, chv, windEff, u, v};
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(17);
        return a;
    }


    /** ★ 2026-11-28：清空 atmo() 的记忆化（键只有 (x,z,θ)，不含 SST/冰 provider 状态）。 */
    @Override public void clearMemo() {
        ATMO.clear();
        WIND.clear();   // ★ 2026-12-14：windAt 缓存随 provider 一起失效
        TSURF.clear(); EDDY.clear();
        // ★ 2026-12-11（P23）：边界层也必须清 —— 它是**每列的状态**，键是 (x,z)，
        //   跨 `AnnualMap` 调用残留会让 M(x) 依赖"上一次调用"（MAPPURE 实测 differing 583455/995330）。
        //   清空后每张年映射从气候态重新初始化边界层（它的小时级弛豫让这个近似足够小），
        //   M 重新成为 x 的纯函数。ABL 若将来成为预报量，这条就该删掉（它已进 x）。
        ABL.clear();
    }

    private double[] tau(int x, int z, double theta) {
        // 2026-12-01：用含涡动风的 |U_eff|（atmo 的 a[3]）乘平均风方向。
        double[] a = atmo(x, z, theta);
        double cd = Atmosphere.cdOf(Atmosphere.kappaMemo(x, z, seed, cell));
        double k = Atmosphere.RHO_AIR * cd * a[3];
        return new double[]{k * a[4], k * a[5]};
    }

    @Override public double windStressX(int x, int z, double theta) {
        return tau(x, z, theta)[0];
    }

    @Override public double windStressZ(int x, int z, double theta) {
        return tau(x, z, theta)[1];
    }

    @Override public double windU(int x, int z, double theta) {
        return atmo(x, z, theta)[4];
    }

    @Override public double windV(int x, int z, double theta) {
        return atmo(x, z, theta)[5];
    }

    public double shortwaveWm2(int x, int z, double theta, double sstK) {
        double lat = WorldContract.latOf(z);
        double dec = Atmosphere.subsolarLat(theta);
        double[] at = atmo(x, z, theta);
        // ★ 2026-11-09（阶段 3 / A1）：开阔水反照率用 ALB_SEA，不再用
        //   Radiation.albedo(false,...) 的 FDD 气候态海冰反照率（272 K 给 0.633）。
        double alb = Radiation.ALB_SEA;
        double asr = Radiation.absSolarSurface(lat, dec, alb);
        return Radiation.components(sstK, asr, at[0], at[1], at[2], 1.0, Math.toDegrees(lat))[0];
    }

    @Override public double netHeatFluxWm2(int x, int z, double theta, double sstK) {
        return netHeatFluxWm2(x, z, theta, sstK, 0.0);
    }

    @Override public double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction) {
        return netHeatFluxWm2(x, z, theta, sstK, iceFraction,
                Radiation.iceThicknessM(WorldContract.latOf(z)));
    }


    /**
     * ★ 2026-11-20（D3/选项 a）：**冰面温度恒温器** —— 有日照且被冰覆盖时，贴地气温不低于冰点。
     *
     * <p>物理：融化的冰面把边界层钉在 0 °C（海冰的经典「温度恒温器」），而模型的 {@code ta}
     * 来自气候函数（用了**海表**季节振幅 `A_SEA_K`，高纬只有 2–4 K）⟹ 极地夏季只有 259 K，
     * 冰永远不化。本开关只在**有日照**时生效（极夜不改），默认 false ⟹ 逐位不变。
     */
    public static boolean ICE_AIR_THERMOSTAT = false;
    /** 2026-11-21（#4 步骤④ D3）：雪反照率（用已有 snowBroadband 常数）。默认 false ⟹ 逐位不变。 */
    public static boolean D3_SNOW_ALBEDO_ON = false;
    /** 2026-11-20（b 诊断）：**全年**（不限日照）把冰上气温钉在冰点。默认 false ⟹ 逐位不变。 */
    public static boolean ICE_AIR_THERMOSTAT_ALL = false;

    @Override public double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction,
                                           double iceThicknessM) {
        return netHeatFluxWm2(x, z, theta, sstK, iceFraction, iceThicknessM, 0.0);
    }

    @Override public double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction,
                                           double iceThicknessM, double snowThicknessM) {
        return netHeatFluxWm2(x, z, theta, sstK, iceFraction, iceThicknessM, snowThicknessM, 0.0);
    }

    @Override public double netHeatFluxWm2(int x, int z, double theta, double sstK, double iceFraction,
                                           double iceThicknessM, double snowThicknessM,
                                           double pondFraction) {
        return fluxWith(atmo(x, z, theta), x, z, theta, sstK, iceFraction,
                iceThicknessM, snowThicknessM, pondFraction);
    }

    /** ★ 2026-12-14：快照版（二分内部只算一次 atmo）。 */
    @Override public Object atmSnapshot(int x, int z, double theta) { return atmo(x, z, theta); }

    @Override public double netHeatFluxWm2Snap(Object snap, int x, int z, double theta, double sstK,
                                               double iceFraction, double iceThicknessM,
                                               double snowThicknessM, double pondFraction) {
        if (!(snap instanceof double[])) {
            return netHeatFluxWm2(x, z, theta, sstK, iceFraction, iceThicknessM, snowThicknessM, pondFraction);
        }
        return fluxWith((double[]) snap, x, z, theta, sstK, iceFraction,
                iceThicknessM, snowThicknessM, pondFraction);
    }

    /** 唯一实现：给定大气三元组求净通量（A0-⑥-5，一份物理两处入口）。 */
    private double fluxWith(double[] at, int x, int z, double theta, double sstK,
                            double iceFraction, double iceThicknessM,
                            double snowThicknessM, double pondFraction) {
        double[] c = componentsWith(at, x, z, theta, sstK, iceFraction,
                iceThicknessM, snowThicknessM, pondFraction);
        AdvectionDiffusionSolver.SurfaceAudit audit = AdvectionDiffusionSolver.surfaceAudit();
        if (audit != null && iceFraction == 0) audit.capture(c);
        return c[0] - c[1] - c[2] - c[3];
    }

    /** 同一次净通量求值的分项 [Qsw,Qlw,Qsen,Qlat]；与 fluxWith 完全同一口径。 */
    private double[] componentsWith(double[] at, int x, int z, double theta, double sstK,
                                    double iceFraction, double iceThicknessM,
                                    double snowThicknessM, double pondFraction) {
        double lat = WorldContract.latOf(z);
        double dec = Atmosphere.subsolarLat(theta);
        double ta = at[0], qa = at[1], chv = at[2];
        if (ICE_AIR_THERMOSTAT_ALL && iceFraction > 0.5) {
            // 2026-11-20（b 诊断）：全年把冰上气温钉在冰点 ⟹ 若冰仍长，则增长来自海洋而非大气
            double tf = com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.T_FREEZE;
            if (ta < tf) ta = tf;
        }
        if (ICE_AIR_THERMOSTAT && iceFraction > 0.5
                && Radiation.insolation(lat, dec) > 0.0) {
            double tf = com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.T_FREEZE;
            if (ta < tf) ta = tf;
        }
        // ★ 2026-11-09（阶段 3 / A1）：开阔水是 ALB_SEA；冰面才用冰反照率，
        //   按【实际】iceFraction 混合。旧式 aOcean 走 FDD 气候态冰，0–9 °C 水
        //   被当成 0.63→0.06 的反照率，是冰 runaway 的正反馈源。
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(21);
        double aOcean = Radiation.ALB_SEA;
        double aIce = (D3_SNOW_ALBEDO_ON && snowThicknessM > 1.0e-6)
                ? Radiation.snowBroadband(sstK)
                : Radiation.seaIceAlbedo(lat, sstK, iceThicknessM);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(21);
        if (AdvectionDiffusionSolver.MELT_POND_CESM_ON && pondFraction > 0.0) {
            double p = Math.max(0.0, Math.min(1.0, pondFraction));
            aIce = (1.0 - p) * aIce + p * Radiation.ALB_SEA;
        }
        double alb = aOcean + iceFraction * (aIce - aOcean);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(22);
        double asr = Radiation.absSolarSurface(lat, dec, alb);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(22);
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStart(23);
        double[] c = Radiation.components(sstK, asr, ta, qa, chv, 1.0, Math.toDegrees(lat));
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.StaticOceanSolver.profStop(23);
        return c;
    }

    /**
     * ★ 2026-11-20（B 取证）：与 {@link #netHeatFluxWm2(int,int,double,double,double)} **同口径**的分项。
     * 冰厚用 5 参路径的同一取值（`Radiation.iceThicknessM(lat)`），所以 Qnet = Qsw−Qlw−Qsen−Qlat 与实测净通量一致。
     */
    @Override public double[] surfaceFluxComponents(int x, int z, double theta, double sstK,
                                                    double iceFraction) {
        double lat = WorldContract.latOf(z);
        double dec = Atmosphere.subsolarLat(theta);
        double[] at = atmo(x, z, theta);
        double ta = at[0], qa = at[1], chv = at[2];
        double aOcean = Radiation.ALB_SEA;
        double aIce = Radiation.seaIceAlbedo(lat, sstK, Radiation.iceThicknessM(lat));
        double alb = aOcean + iceFraction * (aIce - aOcean);
        double asr = Radiation.absSolarSurface(lat, dec, alb);
        return Radiation.components(sstK, asr, ta, qa, chv, 1.0, Math.toDegrees(lat));
    }

    @Override public double[] surfaceFluxComponents(int x, int z, double theta, double sstK,
                                                    double iceFraction, double iceThicknessM,
                                                    double snowThicknessM, double pondFraction) {
        return componentsWith(atmo(x, z, theta), x, z, theta, sstK, iceFraction,
                iceThicknessM, snowThicknessM, pondFraction);
    }

    @Override public double[] airState(int x, int z, double theta) {
        double[] at = atmo(x, z, theta);
        return new double[]{at[0], at[1], at[2]};
    }

    @Override public double snowfallMperS(int x, int z, double theta) {
        // ★★ 2026-12-10（A0-⑥ 一处实现）：降水只有一份 —— W-1 的 `P = E + C(W)`（收支一致）。
        // 旧写法用 `PrecipField.mmPerDay`（EPS_C·ρ·q·w）是**第二份 P**：极区给出 1,236 mm/yr，
        // 而本世界在该带只供得起 410（`PZONE` 实测）⟹ 雪量偏高 3 倍 ⟹ 冰无界增长。
        // 只有在季推进尚未建立缓存时（例如单元测试直接调用）才回落到旧式。
        com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanGrid lg =
                com.EyeOfHarmonyBuffer.sim.ocean.staticcore.AtmosWater.LAST_GRID;
        double pMmDay;
        if (com.EyeOfHarmonyBuffer.sim.ocean.staticcore.AtmosWater.hasFlux() && lg != null) {
            pMmDay = com.EyeOfHarmonyBuffer.sim.ocean.staticcore.AtmosWater.pKgM2S(
                    lg.iOf(x), lg.jOf(z), lg.nx) * 86400.0;
        } else {
            pMmDay = PrecipField.mmPerDay(x, z, seed, cell, theta, gradStep);
        }
        if (!(pMmDay > 0.0)) return 0.0;
        double ta = atmo(x, z, theta)[0];
        double f = (OceanConstants.T_RAIN - ta)
                / (OceanConstants.T_RAIN - OceanConstants.T_SNOW);
        if (f <= 0.0) return 0.0;
        if (f >= 1.0) f = 1.0;
        // mm/day -> kg/m2/s -> m/s water equivalent（1 mm = 1 kg/m2）。
        return pMmDay / (86400.0 * OceanConstants.RHO_FRESH) * f;
    }

    /**
     * ★ 2026-11-26（P1 根因）：**全球淡水通量守恒修正** —— 减去面积加权的全球平均 P−E。
     *
     * <p>实测（c12_FRESHWATER）：当前 P−E 的全球平均是 **+3.417e-5 kg/m2/s = +2.95 mm/天**，
     * 比全球平均降水（约 2.7 mm/天）还大 ⟹ 水循环未闭合，海洋被持续灌淡水，
     * 盐度 400 年漂到 **0.60–50.00 psu**，环流由盐度驱动并无界膨胀（MOC 228→502 Sv）。
     *
     * <p>这不是调参：封闭世界里**总水量守恒**，全球平均的净淡水通量必须为 0。
     * 本开关只把这个已测出的偏差整体扣掉，不改变任何空间结构。
     *
     * <p>默认 <b>false</b> ⟹ 逐位不变。{@link #FW_MEAN_KGM2S} 由调用方（探针或生产初始化）
     * 用同一套通量算出后写入，保证"扣掉的量"与"测到的量"是同一个积分。
     */
    public static boolean FW_ZERO_MEAN = false;
    /** ★ 2026-12-10（S-b 诊断）：最近一次调用的 E 分解量（qs, qa, chv, Ts）。 */
    public static double LAST_QS = 0.0, LAST_QA = 0.0, LAST_CHV = 0.0, LAST_TS = 0.0;
    /** ★ 2026-11-27（Q2）：最近一次 freshwaterFluxKgM2S 调用的三项分解。 */
    public static double LAST_P_MMDAY = 0.0, LAST_E_MMDAY = 0.0, LAST_RUNOFF_KGM2S = 0.0;
    /** 全球面积加权平均 P−E（kg/m2/s），由调用方写入；仅当 {@link #FW_ZERO_MEAN} 为真时生效。 */
    public static double FW_MEAN_KGM2S = 0.0;

    @Override public double freshwaterFluxKgM2S(int x, int z, double theta, double sstK) {
        double pMmDay = PrecipField.mmPerDay(x, z, seed, cell, theta, gradStep);
        double[] at = atmo(x, z, theta);
        double ta = at[0], qa = at[1], chv = at[2];
        double eMmDay = Radiation.potentialEvapMmDay(sstK, qa, chv);
        double pMinusE = (pMmDay - eMmDay) / 86400.0;
        // This is a sea-surface flux. Local land bucket overflow has no ocean destination here.
        // ★ 2026-11-27（Q2 水循环闭合取证）：三项分解，探针每次调用后读取。
        LAST_P_MMDAY = pMmDay;
        LAST_E_MMDAY = eMmDay;
        LAST_RUNOFF_KGM2S = 0.0;
        LAST_QS = com.EyeOfHarmonyBuffer.sim.atmos.PrecipField.qSat(sstK);
        LAST_QA = qa;
        LAST_CHV = chv;
        LAST_TS = sstK;
        return FW_ZERO_MEAN ? pMinusE - FW_MEAN_KGM2S : pMinusE;
    }
}
