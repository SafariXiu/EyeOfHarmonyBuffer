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

        double[] lat = new double[ny], chv = new double[ny], alb = new double[ny], sst = new double[ny];
        // 1) 先清两个 provider，再算 CHV（与调用历史无关；实测这是确定性的前提）
        Atmosphere.OCEAN_BASE_PROVIDER = null;
        Atmosphere.TATM_PROVIDER = null;
        // ★ 生产同款：先建世界辐射状态（云剖面/世界反照率/K_M），否则 OLR 用的是"未建状态"
        com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.buildSelfRadiationState();
        for (int j = 0; j < ny; j++) {
            lat[j] = g.latAt(j);
            alb[j] = Radiation.ALB_SEA;
            double s = 0.0; int n = 0;
            int zz = (int) Math.round(g.zOf(j));
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                s += st.t[st.idx(i, j, 0)];
                n++;
            }
            sst[j] = n > 0 ? s / n : Atmosphere.oceanBaseK(lat[j]);
            double w = 0.0; int m = 0;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                w += f.airState((int) Math.round(g.xOf(i)), zz, 0.0)[2];
                m++;
            }
            chv[j] = m > 0 ? w / m : 0.0;
        }

        // 2) 装大气（基温 = x 的纬向 SST；T_atm = FtorColumn）
        Atmosphere.OCEAN_BASE_PROVIDER = AirSeaCoupling.baseProvider(sst.clone(), g);
        double[] tsa = FtorColumn.solve(sst, lat, chv, alb, 0.0);
        double[][] field = new double[4][nx * ny];
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) for (int s = 0; s < 4; s++) field[s][j * nx + i] = tsa[j];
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
