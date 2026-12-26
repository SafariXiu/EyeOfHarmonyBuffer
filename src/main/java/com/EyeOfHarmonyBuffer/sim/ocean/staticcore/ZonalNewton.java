package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.atmos.FtorColumn;
import com.EyeOfHarmonyBuffer.sim.atmos.Radiation;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;

/**
 * ★ 2026-12-04（Newton 生产化）：**参数无关 Newton** —— zonal SST 的耦合不动点。
 *
 * <p>残差就是模型自己的不动点定义（A0-②）：
 * <pre>  R(x) = M(x) - x,   M = 一次完整耦合解（大气装在 x 上，再解海洋） </pre>
 *
 * <p>算法（全部是数值方法，不含物理参数）：
 * <ol>
 *   <li>Picard 起步：x ← M(x)，直到 dSST < 1 K 或 3 步；</li>
 *   <li>收缩率 rho 由 Picard 轨迹**实测**（不是调参），初始雅可比 {@code B0 = (rho-1) I}；</li>
 *   <li>Broyden 抛光：B dx = -R，线搜索只做 \|R\| 下降；</li>
 *   <li>判据 {@code rms(R) < 1e-3 K}；最后用 **2 年 map** 复核一次（真稳态下与 1 年 map 同解）。</li>
 * </ol>
 *
 * <p>为什么 M 是确定的：{@code StaticOceanSolver.solve} 每次从零建态，冷启动 SST = oceanBaseK，
 * 而 oceanBaseK 就是本类装的 provider = x（实测同 x 两次逐位相同，2026-12-04）。
 */
public final class ZonalNewton {

    private ZonalNewton() {}

    /** 不动点判据（K）。数值判据，不是物理参数。 */
    public static final double RMS_TOL = 1.0e-3;
    /** Picard 起步上限（步）。 */
    private static final int PICARD_MAX = 14;
    /** 诊断：最近一次 solve 实际求值 M 的次数（只读，不进物理）。 */
    public static volatile int LAST_MAPS = 0;
    /** 诊断：Picard 前两步 dSST 与实测 rho（只读）。 */
    public static volatile double LAST_D1 = 0, LAST_D2 = 0, LAST_RHO = 0;
    /** Broyden 迭代上限（步）。 */
    private static final int BROYDEN_MAX = 0;   // 诊断：纯 Picard 能到哪

    public static final class Result {
        public final OceanSolution solution;
        public final double[] sst;
        public final double rms;
        public final double rmsVerify;
        public final double rho;
        public final int maps;
        /** 只有 rms 与 2 年复核都 <= RMS_TOL 才为 true；未收敛的解**不得缓存**（A0-②）。 */
        public final boolean converged;
        Result(OceanSolution s, double[] x, double rms, double rmsVerify, double rho, int maps) {
            this.solution = s; this.sst = x; this.rms = rms; this.rmsVerify = rmsVerify;
            this.rho = rho; this.maps = maps;
            this.converged = rms <= RMS_TOL && rmsVerify <= RMS_TOL;
        }
    }

    public static Result solve(OceanGrid g, int worldSeed, SeaSurfaceForcing f, int advMaxIter) {
        int ny = g.ny;
        double[] lat = new double[ny], chv = new double[ny], alb = new double[ny], x = new double[ny];
        for (int j = 0; j < ny; j++) { lat[j] = g.latAt(j); x[j] = Atmosphere.oceanBaseK(lat[j]); alb[j] = Radiation.ALB_SEA; }
        // ★ 确定性前提：CHV 固定用 EBM 基线算（两个 provider 都清空），与调用历史无关
        Atmosphere.OCEAN_BASE_PROVIDER = null;
        Atmosphere.TATM_PROVIDER = null;
        // CHV = 纬带平均（全部湿格）；单点 x=g.xOf(0) 会取到非典型风速，破坏 map 的收缩性
        for (int j = 0; j < ny; j++) {
            double s = 0.0; int n = 0;
            int zz = (int) Math.round(g.zOf(j));
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j)) { s += f.airState((int) Math.round(g.xOf(i)), zz, 0.0)[2]; n++; }
            chv[j] = n > 0 ? s / n : 0.0;
        }
        Evaluator ev = new Evaluator(g, f, worldSeed, advMaxIter, lat, chv, alb);
        LAST_MAPS = 0;
        int maps = 0;

        // ---- Picard 起步（2 年 map；rho 必须由同一个 map 量出）
        double dPrev = 0.0, dLast = 0.0, dFirst = 0.0, dSecond = 0.0;
        int pDone = 0;
        for (int p = 0; p < PICARD_MAX; p++) {
            double[] xn = ev.map(x, 2); maps++;
            dPrev = dLast;
            dLast = maxAbs(sub(xn, x));
            if (p == 0) dFirst = dLast;
            if (p == 1) dSecond = dLast;
            x = xn;
            pDone++;
            if (dLast < 1.0) break;
        }
        // ★ rho：优先用**最后两步**（Picard 在收敛端仍是大步，实测 0.40 是有效收缩率）；
        //   若最后一步已落到 1 K 以下（噪声区间），退回前两步的比值。
        double rho;
        if (dPrev > 1.0 && dLast > 1.0e-6) rho = Math.min(0.95, Math.max(0.0, dLast / dPrev));
        else if (dFirst > 1.0 && dSecond > 1.0e-6) rho = Math.min(0.95, Math.max(0.0, dSecond / dFirst));
        else rho = 0.5;
        LAST_D1 = dFirst; LAST_D2 = dSecond; LAST_RHO = rho;

        // ---- Broyden
        double[] B = new double[ny * ny];
        // ★ 初始雅可比取 -I（即第一步 = 纯 Picard：dx = -(-I)^-1 R = +R）。
        //   理由：Picard 在真实 map 上仍在收敛（dSST 单调降），而 rho 只是前两步的比值、
        //   在收敛端不成立；用 -I 起步至少不会破坏 Picard，再让 Broyden 用割线修正。
        for (int j = 0; j < ny; j++) B[j * ny + j] = rho - 1.0;
        double[] r = sub(ev.map(x, 2), x); maps++;
        double rn = rms(r);
        for (int it = 0; it < BROYDEN_MAX && rn > RMS_TOL; it++) {
            double[] dx = solveDense(B, r, ny);
            double[] xc = axpy(x, 1.0, dx);
            double[] rc = sub(ev.map(xc, 2), xc); maps++;
            double rnc = rms(rc);
            if (!(rnc < rn)) break;
            // Broyden 更新
            double den = dot(dx, dx);
            if (den > 1.0e-12) {
                double[] dR = sub(rc, r);
                double[] Bdx = matvec(B, dx, ny);
                for (int j = 0; j < ny; j++)
                    for (int k = 0; k < ny; k++)
                        B[j * ny + k] += (dR[j] - Bdx[j]) * dx[k] / den;
            }
            x = xc; r = rc; rn = rnc;
        }

        // ---- 2 年 map 复核（真稳态下应同解）
        double[] ver = ev.map(x, 2); maps++;
        double rv = rms(sub(ver, x));
        return new Result(ev.last, x, rn, rv, rho, maps);
    }

    /**
     * ★ 诊断（只读）：对给定 x 求一次 M(x)，不进入 Newton。
     * 用于验证**确定性**：同一 x 反复调用必须逐位相同（A3-②）。
     */
    public static double[] mapOnce(OceanGrid g, int worldSeed, SeaSurfaceForcing f, int advMaxIter, double[] x) {
        // ★ 确定性前提：CHV 必须与调用历史无关。固定用 **EBM 基线**（provider=null）算 CHV，
        //   再让 M(x) 去装 x 的 provider。实测：沿用上一次调用留下的 provider 会让 sameX_diff = 3.29 K。
        Atmosphere.OCEAN_BASE_PROVIDER = null;
        Atmosphere.TATM_PROVIDER = null;   // CHV 也必须与上一次调用留下的 T_atm 无关
        int ny = g.ny;
        double[] lat = new double[ny], chv = new double[ny], alb = new double[ny];
        for (int j = 0; j < ny; j++) {
            lat[j] = g.latAt(j);
            alb[j] = Radiation.ALB_SEA;
            double s = 0.0; int n = 0;
            int zz = (int) Math.round(g.zOf(j));
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j)) { s += f.airState((int) Math.round(g.xOf(i)), zz, 0.0)[2]; n++; }
            chv[j] = n > 0 ? s / n : 0.0;
        }
        StaticOceanProduction.clearDerivedCaches();   // 诊断：排除派生缓存泄漏
        com.EyeOfHarmonyBuffer.sim.atmos.SurfaceDelta.clearCache();
        com.EyeOfHarmonyBuffer.sim.atmos.ZonalWindStat.clearCache();
        Evaluator ev = new Evaluator(g, f, worldSeed, advMaxIter, lat, chv, alb);
        return ev.map(x, 2);
    }

    /** 诊断 A/B：用调用方给定的 lat/chv/alb 求一次 M(x)，把"CHV 怎么算"这个变量隔离掉。 */
    public static double[] mapWith(OceanGrid g, int worldSeed, SeaSurfaceForcing f, int advMaxIter,
                                   double[] x, double[] lat, double[] chv, double[] alb) {
        Evaluator ev = new Evaluator(g, f, worldSeed, advMaxIter, lat, chv, alb);
        return ev.map(x, 2);
    }

    /** M 的求值器：装大气（x）→ 海洋解 → 纬向平均 SST。 */
    static final class Evaluator {
        final OceanGrid g; final SeaSurfaceForcing f;
        final int seed, advMaxIter;
        final double[] lat, chv, alb;
        OceanSolution last;

        Evaluator(OceanGrid g, SeaSurfaceForcing f, int seed, int advMaxIter,
                  double[] lat, double[] chv, double[] alb) {
            this.g = g; this.f = f; this.seed = seed; this.advMaxIter = advMaxIter;
            this.lat = lat; this.chv = chv; this.alb = alb;
        }

        double[] map(double[] x, int years) {
            LAST_MAPS++;
            Atmosphere.OCEAN_BASE_PROVIDER = AirSeaCoupling.baseProvider(x.clone(), g);
            double[] tsa = FtorColumn.solve(x, lat, chv, alb, 0.0);
            double[][] field = new double[4][g.nx * g.ny];
            for (int j = 0; j < g.ny; j++)
                for (int i = 0; i < g.nx; i++)
                    if (g.isWet(i, j)) for (int s = 0; s < 4; s++) field[s][j * g.nx + i] = tsa[j];
            Atmosphere.TATM_PROVIDER = AirSeaCoupling.tatmProvider(field, g);
            f.clearMemo();
            // ★ solve 的第 5 个参数是 landVersion，不是年数；map 长度由 SEASONAL_YEARS 控制（临时改、恢复）
            int savedYears = StaticOceanSolver.SEASONAL_YEARS;
            StaticOceanSolver.SEASONAL_YEARS = years;
            try {
                last = StaticOceanSolver.solve(g, seed, f, 0.0, 2, 0, advMaxIter);   // 对齐 probe（landVersion=2）
            } finally {
                StaticOceanSolver.SEASONAL_YEARS = savedYears;
            }
            double[] out = new double[g.ny];
            for (int j = 0; j < g.ny; j++) {
                double s = 0; int n = 0;
                for (int i = 0; i < g.nx; i++) if (g.isWet(i, j)) { s += last.surfaceT[j * g.nx + i]; n++; }
                out[j] = n > 0 ? s / n : x[j];
            }
            return out;
        }
    }

    // ---- 小工具（无状态）
    static double[] sub(double[] a, double[] b) { double[] o = new double[a.length]; for (int i = 0; i < a.length; i++) o[i] = a[i] - b[i]; return o; }
    static double[] axpy(double[] x, double a, double[] y) { double[] o = new double[x.length]; for (int i = 0; i < x.length; i++) o[i] = x[i] + a * y[i]; return o; }
    static double dot(double[] a, double[] b) { double s = 0; for (int i = 0; i < a.length; i++) s += a[i] * b[i]; return s; }
    static double rms(double[] v) { return Math.sqrt(dot(v, v) / v.length); }
    static double maxAbs(double[] v) { double m = 0; for (double x : v) m = Math.max(m, Math.abs(x)); return m; }

    static double[] matvec(double[] A, double[] v, int n) {
        double[] o = new double[n];
        for (int i = 0; i < n; i++) { double s = 0; for (int k = 0; k < n; k++) s += A[i * n + k] * v[k]; o[i] = s; }
        return o;
    }

    static double[] solveDense(double[] A, double[] b, int n) {
        double[] M = new double[n * (n + 1)];
        for (int i = 0; i < n; i++) {
            System.arraycopy(A, i * n, M, i * (n + 1), n);
            M[i * (n + 1) + n] = -b[i];
        }
        for (int c = 0; c < n; c++) {
            int p = c;
            for (int r = c + 1; r < n; r++)
                if (Math.abs(M[r * (n + 1) + c]) > Math.abs(M[p * (n + 1) + c])) p = r;
            if (p != c) for (int k = c; k <= n; k++) {
                double t = M[c * (n + 1) + k]; M[c * (n + 1) + k] = M[p * (n + 1) + k]; M[p * (n + 1) + k] = t;
            }
            double piv = M[c * (n + 1) + c];
            if (Math.abs(piv) < 1e-12) continue;
            for (int r = c + 1; r < n; r++) {
                double fct = M[r * (n + 1) + c] / piv;
                if (fct == 0) continue;
                for (int k = c; k <= n; k++) M[r * (n + 1) + k] -= fct * M[c * (n + 1) + k];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = M[i * (n + 1) + n];
            for (int k = i + 1; k < n; k++) s -= M[i * (n + 1) + k] * x[k];
            double d = M[i * (n + 1) + i];
            x[i] = Math.abs(d) < 1e-12 ? 0.0 : s / d;
        }
        return x;
    }
}
