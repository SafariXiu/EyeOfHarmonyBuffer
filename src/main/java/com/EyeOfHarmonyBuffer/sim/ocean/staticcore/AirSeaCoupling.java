package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * ★ 2026-11-04（A4 起步）：海气不动点环。
 *
 * <p>把「大气看 SST'/冰 → 算通量 → 海洋求解 → 新 SST'/冰」写成一个可复用的环，
 * 而不是每个探针各写一遍（NFIXPOINT / NFIXPOINT2 是探针版）。
 *
 * <pre>
 *   relT, relF  ← 首解（无 provider）
 *   repeat:
 *      install providers from (relT, relF)
 *      solve ocean  → next
 *      measure dSST and ice-state flips
 *      relT = (1−α)·relT + α·next.T ;  relF = (1−α)·relF + α·next.F   (α = {@link #ALPHA})
 * </pre>
 *
 * <p><b>{@link #ICE_LAG_ON}</b>：冰态改用**上一轮**的值（滞后一格，不做阻尼）。
 * 这是"冰滞后"的一个**无参数**实现（只换状态时序、不引入时间尺度）；
 * 冰-反照率双稳态是否因此消失，由 {@code NCOUPLE} 实测判定。
 *
 * <p>α 是**数值阻尼**，不是物理常数；默认 0.5（与 NFIXPOINT2 相同）。
 * 环本身不改任何方程，只决定"大气看到什么"。
 */
public final class AirSeaCoupling {
    private AirSeaCoupling() {}

    /** 数值阻尼系数（对耦合变量，不是物理参数）。 */
    public static double ALPHA = 0.5;
    /** true：大气读到的是【上一轮】的冰态（滞后一格）；false：读阻尼后的当前值。 */
    public static boolean ICE_LAG_ON = false;

    /** 最近一次 {@link #run} 的结果（探针/门的入口）。 */
    public static Result LAST = null;

    /**
     * ★ A4 门：海气不动点是否收敛。判据全部是**不等式**（浮点里"相等"不可测）。
     * <ol>
     *   <li>{@code dSST 均值 < tolK}（默认 0.1 K，与交接文档的耦合残差判据一致；这是**容差**不是物理常数）；</li>
     *   <li>冰翻转格数**逐轮不增**（单调）；</li>
     *   <li>dSST 最大值有限。</li>
     * </ol>
     * <p>★ 为了证明这个门"有牙"：把 {@code tolK} 收紧到 1e-3 时，本机实测的 0.0036 K 会 FAIL。
     */
    public static boolean gatePass(double tolK) {
        if (LAST == null || LAST.iterations < 1) return false;
        if (!(LAST.dSstMean < tolK)) return false;
        for (int i = 1; i < LAST.iterations; i++)
            if (LAST.flipsIt[i] > LAST.flipsIt[i - 1]) return false;
        return Double.isFinite(LAST.dSstMax);
    }

    /** 门的判据文字（写进探针输出，避免"门是黑箱"）。 */
    public static String gateText(double tolK) {
        if (LAST == null) return "no run";
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(java.util.Locale.ROOT, "mean=%.4f<%.4f=%s",
                LAST.dSstMean, tolK, LAST.dSstMean < tolK));
        StringBuilder f = new StringBuilder();
        for (int i = 0; i < LAST.iterations; i++) {
            if (i > 0) f.append("->");
            f.append(LAST.flipsIt[i]);
        }
        sb.append(" flips=").append(f);
        return sb.toString();
    }

    public static final class Result {
        public OceanSolution solution;
        /** 与上一轮相比的 SST 变化 [K]。 */
        public double dSstMean, dSstMax;
        /** 与上一轮相比，冰覆盖跨过 0.5 的格点数（"整格翻转"的计数）。 */
        public int iceFlips;
        /** 有效湿格数。 */
        public int wetCells;
        /** 最坏格（dSST 最大）的位置与两个状态。 */
        public int worstI, worstJ;
        public double worstTs0, worstTs1, worstF0, worstF1;
        public int iterations;
        /** 逐轮统计（长度 = iterations）。 */
        public double[] dSstMeanIt, dSstMaxIt;
        public int[] flipsIt;
    }

    public static int indexX(OceanGrid g, int x) {
        double xx = ((x % (long) OceanGrid.WIDTH_M) + OceanGrid.WIDTH_M) % OceanGrid.WIDTH_M;
        return Math.max(0, Math.min(g.nx - 1, (int) Math.floor(xx / g.dx)));
    }

    /**
     * 世界 z → 行号。★ 2026-11-04（A6 球面）：球面网格的 y 是【纬度轴】（0 = 北极、20,000 km = 南极），
     * 必须先把世界 z 还原成纬度再取行；否则高纬会错一整段（A1 同类坑）。
     */
    public static int indexZ(OceanGrid g, int z) {
        if (g.sphere) {
            double latDeg = Math.toDegrees(WorldContract.latOf(z));
            int j = (int) Math.floor((90.0 - latDeg) / 180.0 * g.ny);
            return Math.max(0, Math.min(g.ny - 1, j));
        }
        double zz = ((z % (long) OceanGrid.HEIGHT_M) + OceanGrid.HEIGHT_M) % OceanGrid.HEIGHT_M;
        return Math.max(1, Math.min(g.ny - 2, (int) Math.floor(zz / g.dy)));
    }

    /** 球面网格上"该行的参考 SST"用的纬度：由行号反推，而不是把网格 z 当世界 z。 */
    static double refLatOf(OceanGrid g, int j) {
        return g.sphere ? g.latAt(j)
                : WorldContract.latOf((int) Math.round(g.zOf(j)));
    }

    /**
     * 跑不动点环。{@code iterations} 次重解（首解不计）。
     * <p>结束时**卸下 provider**（与 {@code StaticOceanProduction} 的纪律一致：解中不装）。
     */
    public static Result run(int seed, int cell, SeaSurfaceForcing forcing,
                             double theta, int season, int advMaxIter, int iterations) {
        return run(OceanGrid.landV3(seed, cell, 0, 0), seed, forcing, theta, season, advMaxIter, iterations);
    }

    /** ★ 2026-12-03（C）：纬向平均年平 SST 表（干行用邻行插值填充）。 */
    public static double[] zonalMeanSST(double[] t, OceanGrid g) {
        double[] z = new double[g.ny];
        for (int j = 0; j < g.ny; j++) {
            double s = 0.0;
            int n = 0;
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j)) { s += t[j * g.nx + i]; n++; }
            z[j] = n > 0 ? s / n : Double.NaN;
        }
        for (int j = 0; j < g.ny; j++)
            if (Double.isNaN(z[j])) {
                int a = j - 1, b = j + 1;
                while (a >= 0 && Double.isNaN(z[a])) a--;
                while (b < g.ny && Double.isNaN(z[b])) b++;
                if (a >= 0 && b < g.ny) z[j] = 0.5 * (z[a] + z[b]);
                else if (a >= 0) z[j] = z[a];
                else if (b < g.ny) z[j] = z[b];
                else z[j] = 273.15;
            }
        return z;
    }

    /** 把纬向平均表包成 Atmosphere 的基线 provider（latRad → 线性插值；stamp 用 FNV-1a）。 */
    public static Atmosphere.OceanBaseProvider baseProvider(final double[] z, final OceanGrid g) {
        long st = 1469598103934665603L;
        for (double v : z) { st ^= Double.doubleToLongBits(v); st *= 1099511628211L; }
        final long stamp = st;
        return new Atmosphere.OceanBaseProvider() {
            @Override public double oceanBaseK(double latRad) {
                double fj = (90.0 - Math.toDegrees(latRad)) / 180.0 * (g.ny - 1);
                int j0 = (int) Math.floor(fj);
                if (j0 < 0) j0 = 0;
                if (j0 > g.ny - 2) j0 = Math.max(0, g.ny - 2);
                int j1 = Math.min(g.ny - 1, j0 + 1);
                double a = Math.max(0.0, Math.min(1.0, fj - j0));
                return z[j0] * (1.0 - a) + z[j1] * a;
            }
            @Override public long stamp() { return stamp; }
        };
    }

    /** ★ 2026-11-04（A6）：任意网格（球面/笛卡尔）上的同一个环。 */
    public static Result run(OceanGrid grid, int seed, SeaSurfaceForcing forcing,
                             double theta, int season, int advMaxIter, int iterations) {
        Atmosphere.SST_PROVIDER = null;
        Atmosphere.ICE_PROVIDER = null;
        OceanSolution cur = StaticOceanSolver.solve(grid, seed, forcing, theta, 1, season, advMaxIter);
        OceanGrid g = cur.state.grid;
        final int n2 = g.nx * g.ny;
        final double[] relT = new double[n2];
        final double[] relF = new double[n2];
        final double[] relH = new double[n2];
        final double[] relTs = new double[n2];
        final boolean[] wet = new boolean[n2];
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++) {
                int js = j * g.nx + i;
                wet[js] = g.isWet(i, j);
                relT[js] = wet[js] ? cur.surfaceT[js] : 0.0;
                relF[js] = wet[js] ? Math.max(0.0, cur.state.iceFraction[js]) : 0.0;
                relH[js] = wet[js] ? cur.state.iceActualThickness(i, j) : 0.0;
                relTs[js] = wet[js] ? cur.state.iceSurfaceTemp[js] : Double.NaN;
            }

        // ★ 2026-12-03（C 全耦合）：第一次解（EBM 基线）→ 用它算纬向平均 SST，换成海洋基线。
        //   之后每次迭代都用上一轮解更新（见循环末尾）。
        Atmosphere.OCEAN_BASE_PROVIDER = baseProvider(zonalMeanSST(relT, g), g);

        final Result r = new Result();
        r.solution = cur;
        r.dSstMeanIt = new double[iterations];
        r.dSstMaxIt = new double[iterations];
        r.flipsIt = new int[iterations];
        r.wetCells = 0;
        for (int js = 0; js < n2; js++) if (wet[js]) r.wetCells++;

        for (int it = 1; it <= iterations; it++) {
            final double[] fUsed = new double[n2];
            for (int js = 0; js < n2; js++) fUsed[js] = relF[js];
            Atmosphere.SST_PROVIDER = new Atmosphere.SstProvider() {
                @Override public double anomalyAt(int x, int z) {
                    int i = indexX(g, x), j = indexZ(g, z);
                    if (!g.isWet(i, j)) return 0.0;
                    int js = j * g.nx + i;
                    // 2026-12-02（P1-1）：距平必须相对【大气实际用的基温】oceanBaseK（EBM），
                    // 而不是 seaSurfaceTemp（ZonalTables 地球表）——两者差 ~8 K，
                    // 用错基 ⟹ 耦合环"收敛"了但大气仍比海洋冷 8 K。
                    //
                    // ★★ 2026-12-03（P0-7 负反馈，CICE/Icepack 架构）：**大气在冰上看到的是 T_sfc**。
                    //   旧式对所有湿格都返回 SST ⟹ 冰上大气看到 271.3 K 的"暖海面"，比冰面（250–270 K）暖
                    //   ⟹ 融冰 ⟹ 反照率掉 ⟹ 暖支正反馈。按冰分数 a 混合：T_atm = (1−a)·SST + a·T_sfc。
                    //   无新参数：a 与 T_sfc 都来自冰模型；T_sfc 缺失（无冰/未算）时退化回 SST。
                    double aIce = Math.max(0.0, Math.min(1.0, fUsed[js]));
                    double tSfc = Double.isFinite(relTs[js]) ? relTs[js] : relT[js];
                    double tAtm = (1.0 - aIce) * relT[js] + aIce * tSfc;
                    return tAtm - Atmosphere.oceanBaseK(refLatOf(g, j));
                }
                @Override public double anomalyAt(int x, int z, double th) { return anomalyAt(x, z); }
            };
            Atmosphere.ICE_PROVIDER = new Atmosphere.IceProvider() {
                @Override public double iceFraction(int x, int z) {
                    int i = indexX(g, x), j = indexZ(g, z);
                    return g.isWet(i, j) ? fUsed[j * g.nx + i] : 0.0;
                }
                @Override public double iceThickness(int x, int z) {
                    int i = indexX(g, x), j = indexZ(g, z);
                    return g.isWet(i, j) ? relH[j * g.nx + i] : 0.0;
                }
                @Override public double iceSurfaceTemp(int x, int z) {
                    int i = indexX(g, x), j = indexZ(g, z);
                    return g.isWet(i, j) ? relTs[j * g.nx + i] : Double.NaN;
                }
            };
            // ★★ 2026-11-28（修 bug，A3-④ 直接改对）：**换 provider 之后必须清掉 forcing 的记忆化。**
            //   否则本轮 atmo() 命中的是上一轮缓存的大气 ⟹ 海气耦合名义 2 轮、实际开环。
            //   实测（5 年、同 seed）：不清 8.893 m；清 0.500 m（未耦合基线 8.236 m）。
            forcing.clearMemo();
            OceanSolution next = StaticOceanSolver.solve(grid, seed, forcing, theta, 1, season, advMaxIter);

            double sum = 0.0, mx = 0.0;
            int n = 0, flips = 0, mi = -1, mj = -1;
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * g.nx + i;
                    double d = Math.abs(next.surfaceT[js] - cur.surfaceT[js]);
                    sum += d; n++;
                    if (d > mx) { mx = d; mi = i; mj = j; }
                    double f0 = cur.state.iceFraction[js];
                    double f1 = next.state.iceFraction[js];
                    if ((f0 > 0.5 && f1 <= 0.5) || (f0 <= 0.5 && f1 > 0.5)) flips++;
                }
            r.iterations = it;
            r.dSstMean = n > 0 ? sum / n : 0.0;
            r.dSstMax = mx;
            r.iceFlips = flips;
            r.dSstMeanIt[it - 1] = r.dSstMean;
            r.dSstMaxIt[it - 1] = mx;
            r.flipsIt[it - 1] = flips;
            if (mi >= 0) {
                int js = mj * g.nx + mi;
                r.worstI = mi; r.worstJ = mj;
                r.worstTs0 = cur.surfaceT[js];
                r.worstTs1 = next.surfaceT[js];
                r.worstF0 = cur.state.iceFraction[js];
                r.worstF1 = next.state.iceFraction[js];
            }
            for (int js = 0; js < n2; js++) {
                if (!wet[js]) continue;
                relH[js] = next.state.iceActualThickness(js % g.nx, js / g.nx);
                if (Double.isFinite(next.state.iceSurfaceTemp[js])) {
                    relTs[js] = next.state.iceSurfaceTemp[js];
                }
                double fNew = Math.max(0.0, next.state.iceFraction[js]);
                relT[js] = (1.0 - ALPHA) * relT[js] + ALPHA * next.surfaceT[js];
                if (ICE_LAG_ON) {
                    // 真滞后一格：下一轮大气看到的是【本轮开始时那个解】的冰态（不追新、不阻尼）。
                    relF[js] = Math.max(0.0, cur.state.iceFraction[js]);
                } else {
                    relF[js] = (1.0 - ALPHA) * relF[js] + ALPHA * fNew;
                }
            }
            cur = next;
            // ★ 2026-12-03（C）：用本轮解更新气候基线（下一轮大气看到的是它）
            Atmosphere.OCEAN_BASE_PROVIDER = baseProvider(zonalMeanSST(next.surfaceT, g), g);
        }
        Atmosphere.SST_PROVIDER = null;
        Atmosphere.ICE_PROVIDER = null;
        // ★ 2026-12-03（C）：OCEAN_BASE_PROVIDER **故意保留**——世界在解缓存之后仍要读它；
        //   由 StaticOceanProduction.invalidate() 负责清空。
        r.solution = cur;
        LAST = r;
        return r;
    }
}
