package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.atmos.FtorColumn;
import com.EyeOfHarmonyBuffer.sim.atmos.Radiation;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;

/**
 * ★ 2026-12-04（年映射路线）：**年映射不动点**的安全入口。
 *
 * <p>真稳态 = 年映射不动点 `x = M_year(x)`（A0-②：一个稳态、算一次、缓存）。
 * `M_year` 由 {@link AnnualMap#apply} 实现（年初状态 → 下一年年初状态）；
 * 本类负责两件它没做的事：
 * <ol>
 *   <li><b>大气耦合</b>：按 x 的纬向 SST 装 `T_atm`（FtorColumn）与海洋基温，使 map 自带海气耦合；</li>
 *   <li><b>全局量隔离</b>：`AnnualMap.apply` 会把 `SEASONAL_YEARS` 写成 1 且不恢复 —— 这里 try/finally 保护。</li>
 * </ol>
 *
 * <p>无物理常数；判据只用 T 分量（{@link #residualTInf}）。
 */
public final class AnnualNewton {
    private AnnualNewton() {}

    /** 一次年映射（含大气）：x → M(x)。 */
    public static double[] mapYear(OceanGrid g, int worldSeed, SeaSurfaceForcing f, double[] x) {
        int ny = g.ny, nx = g.nx;
        OceanState st = new OceanState(g);
        AnnualMap.unpack(x, st);

        double[] lat = new double[ny], sst = new double[ny];
        double[] tsC = new double[nx * ny], albC = new double[nx * ny];
        boolean[] wetC = new boolean[nx * ny];
        // 1) 先清两个 provider，再算 CHV（与调用历史无关；实测这是确定性的前提）
        Atmosphere.OCEAN_BASE_PROVIDER = null;
        Atmosphere.TATM_PROVIDER = null;
        // ★★ 2026-12-06（M 纯函数化）：**必须在算 chv / FtorColumn 之前清 forcing memo**。
        //   原先只在 apply 之前（下面的 f.clearMemo()）清 ⟹ 大气块读的是上一次求解留下的 memo，
        //   map 的第 1 次调用因此带上最高 9 K 的系统性偏置（实测：清到前面后两次调用逐位相同）。
        f.clearMemo();
        // ★ 生产同款：先建世界辐射状态（云剖面/世界反照率/K_M），否则 OLR 用的是"未建状态"
        com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.buildSelfRadiationState();
        // ★ 2026-12-05（A 方案）：逐格 chv + 含冰反照率 —— 与海表强迫同一口径（旧版用纬向 chv + ALB_SEA，
        //   代入实际状态后柱净不为零 ⟹ ATM=+18.9/-5.7/-30.8，见 工作目录/中期/能量账-修账-2026-12-05.md）。
        for (int j = 0; j < ny; j++) {
            lat[j] = g.latAt(j);
            int zz = (int) Math.round(g.zOf(j));
            double hi = Radiation.iceThicknessM(lat[j]);
            double s = 0.0;
            int n = 0;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                wetC[js] = true;
                tsC[js] = st.t[st.idx(i, j, 0)];
                double aIce = Radiation.seaIceAlbedo(lat[j], tsC[js], hi);
                albC[js] = Radiation.ALB_SEA + st.iceFraction[js] * (aIce - Radiation.ALB_SEA);
                s += tsC[js];
                n++;
            }
            sst[j] = n > 0 ? s / n : Atmosphere.oceanBaseK(lat[j]);
        }

        // 2) 装大气（基温 = x 的纬向 SST；T_atm = 逐格表面通量的纬向柱解，**逐季**）
        //    ★ 2026-12-05：旧版只解一次 dec=0 再复制到四季，与逐季的太阳赤纬/风不一致 ⟹ 季账不闭合。
        Atmosphere.OCEAN_BASE_PROVIDER = AirSeaCoupling.baseProvider(sst.clone(), g);
        double[][] field = new double[4][nx * ny];
        double[] chvS = new double[nx * ny];
        for (int s = 0; s < 4; s++) {
            double theta = 2.0 * Math.PI * s / 4.0;
            double dec = Atmosphere.subsolarLat(theta);
            for (int j = 0; j < ny; j++) {
                int zz = (int) Math.round(g.zOf(j));
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    chvS[j * nx + i] = f.airState((int) Math.round(g.xOf(i)), zz, theta)[2];
                }
            }
            // ★ 2026-12-05（陆面进柱解）：陆面柱净从 LandColumn 的缓存场取（每世界算一次）。
            double[] asrL = LandColumn.season(g, worldSeed, s);
            double[] tsa = FtorColumn.solveCellMean(tsC, chvS, albC, wetC, asrL, nx, ny, lat, dec);
            for (int j = 0; j < ny; j++)
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j)) field[s][j * nx + i] = tsa[j];
        }
        Atmosphere.TATM_PROVIDER = AirSeaCoupling.tatmProvider(field, g);
        f.clearMemo();

        int savedYears = StaticOceanSolver.SEASONAL_YEARS;
        OceanState savedSeed = StaticOceanSolver.MAP_SEED;
        java.util.List<OceanState> savedCap = StaticOceanSolver.MAP_CAPTURE;
        try {
            return AnnualMap.apply(x, g, worldSeed, f);
        } finally {
            StaticOceanSolver.SEASONAL_YEARS = savedYears;
            StaticOceanSolver.MAP_SEED = savedSeed;
            StaticOceanSolver.MAP_CAPTURE = savedCap;
            Atmosphere.TATM_PROVIDER = null;
            f.clearMemo();
        }
    }

    /** R(x) = M(x) − x 的无穷范数，只取 T 分量（pack 的前 n3 个）。 */
    public static double residualTInf(double[] x, double[] mx, OceanGrid g) {
        int n3 = g.nx * g.ny * g.nz;
        double m = 0;
        for (int i = 0; i < n3; i++) m = Math.max(m, Math.abs(mx[i] - x[i]));
        return m;
    }

    /** 同上，T 分量的面积/深度无关 RMS（便于和 rmsT 对照）。 */
    public static double residualTRms(double[] x, double[] mx, OceanGrid g) {
        int n3 = g.nx * g.ny * g.nz;
        double s = 0;
        for (int i = 0; i < n3; i++) { double d = mx[i] - x[i]; s += d * d; }
        return Math.sqrt(s / n3);
    }
}
