package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import java.util.ArrayList;

/**
 * ★ 2026-11-23（平衡解改造）：**一年映射** M(x) 的打包/拆包与推进。
 *
 * <p>为什么需要它：平衡解 = 解 M(x) = x。M 必须是 x 的纯函数 —— 实测已证（BZ 报告）：
 * 删掉「第一年第一季多做一次 Picard」的特判后，同一状态出发两次运行**逐位相同**。
 *
 * <p>状态向量 = {@link StaticOceanSolver#copyPrognostic} 定义的**全部**逐格数组 + ITD/FSD，
 * 按固定顺序打平成一个 double[]（顺序即 pack/unpack 的约定，不能改）。
 */
public final class AnnualMap {
    private AnnualMap() {}

    /** 状态向量长度（对一个给定网格固定）。 */
    public static int size(OceanGrid grid) {
        OceanState a = new OceanState(grid);
        return pack(a).length;
    }

    /** 把状态打平成 double[]（顺序固定）。 */
    public static double[] pack(OceanState st) {
        ArrayList<double[]> parts = new ArrayList<>();
        parts.add(st.t); parts.add(st.s);
        parts.add(st.wAtm);   // W-1: 柱水汽必须随 pack/unpack 往返，否则年映射会把它丢掉
        parts.add(st.u); parts.add(st.v); parts.add(st.w);
        parts.add(st.uBaroclinic); parts.add(st.vBaroclinic);
        parts.add(st.uF); parts.add(st.vF); parts.add(st.wF);
        parts.add(st.eta); parts.add(st.surfaceLayer); parts.add(st.mixedLayerDepth);
        parts.add(st.hTOld); parts.add(st.hTNew);
        parts.add(st.iceFraction); parts.add(st.iceThickness); parts.add(st.snowThickness);
        parts.add(st.iceFreshThickness);
        parts.add(st.meltPondArea); parts.add(st.meltPondDepth);   // iceSurfaceTemp 排除：NaN 哨兵，会污染范数
        parts.add(st.iceU); parts.add(st.iceV);
        parts.add(st.sig1); parts.add(st.sig2); parts.add(st.sig12);
        parts.add(st.iceSaltFlux); parts.add(st.snowMeltFlux); parts.add(st.iceFreshFlux); parts.add(st.psi);
        for (int c = 0; c < st.itd.area.length; c++) { parts.add(st.itd.area[c]); parts.add(st.itd.volume[c]); parts.add(st.itd.snow[c]); parts.add(st.itd.fresh[c]); }
        for (int c = 0; c < st.fsd.area.length; c++) parts.add(st.fsd.area[c]);
        int n = 0;
        for (double[] p : parts) n += p.length;
        n += 1;                       // itd.initialized
        n += 1;                       // fsd.initialized
        double[] out = new double[n];
        int o = 0;
        for (double[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        out[o++] = st.itd.initialized ? 1.0 : 0.0;
        out[o] = st.fsd.initialized ? 1.0 : 0.0;
        return out;
    }

    /* ================= 预后量子集（2026-12-06，待裁决/438 D1） ================= */

    /**
     * ★ 2026-12-06（438 D1）：**只含预报量**的状态向量。
     *
     * <p>为什么需要：`u/v/w/uF/vF/wF/vBaroclinic/psi` 每季都被重算
     * （`BarotropicSolver.update` 覆盖 u,v；`StaticOceanSolver` 清零 vBaroclinic/w 后再算；
     * `VelocityProjection` 由 u,v,w 重算面速度）⟹ `dM/dx` 在这些分量上恒为 0。
     * 把它们放进未知量会让 Jacobian **结构性奇异**，Newton 无解或落到伪解。
     *
     * <p>本方法**不改动** {@link #pack}（老路径与探针逐位不变），只供稳态求解（B 阶段）使用。
     * 成员与顺序：t, s, surfaceLayer, mixedLayerDepth, iceFraction, iceThickness, snowThickness,
     * meltPondArea, meltPondDepth, itd.{area,volume,snow}, fsd.area, itd.initialized, fsd.initialized。
     *
     * <p>不含 `eta`：它每季由 CG 解到 1e-10（诊断量），由 `surfaceLayer` 决定；二者同时进 x 会冗余。
     */
    private static java.util.ArrayList<double[]> prognosticParts(OceanState st) {
        java.util.ArrayList<double[]> parts = new java.util.ArrayList<>();
        parts.add(st.t); parts.add(st.s);
        parts.add(st.wAtm);   // W-1: 大气柱水汽（每纬一列）
        // ★ 2026-12-07（状态向量收紧）：`surfaceLayer` **移出** x。
        //   证据：一年推进后它逐位不变（residualReport 里 max|F| = 0.000000e+00），
        //   且 FreeSurfaceSalinitySolver 每季在 ≤0 时把它重置为 dz0 ⟹ 不是预报量。
        //   留在 x 里只会给 Jacobian 添一整行 0。
        parts.add(st.mixedLayerDepth);
        parts.add(st.iceFraction); parts.add(st.iceThickness); parts.add(st.snowThickness);
        parts.add(st.iceFreshThickness);
        parts.add(st.snowMeltFlux); parts.add(st.iceFreshFlux);   // 季内淡水携带量 → 下一季季初投影
        parts.add(st.meltPondArea); parts.add(st.meltPondDepth);
        for (int c = 0; c < st.itd.area.length; c++) {
            parts.add(st.itd.area[c]); parts.add(st.itd.volume[c]); parts.add(st.itd.snow[c]); parts.add(st.itd.fresh[c]);
        }
        for (int c = 0; c < st.fsd.area.length; c++) parts.add(st.fsd.area[c]);
        return parts;
    }

    /** 预后量子集的长度（含 2 个初始化标志）。 */
    public static int sizePrognostic(OceanState st) {
        int n = 2;
        for (double[] p : prognosticParts(st)) n += p.length;
        return n;
    }

    /** 打包预后量子集。 */
    public static double[] packPrognostic(OceanState st) {
        java.util.ArrayList<double[]> parts = prognosticParts(st);
        int n = 2;
        for (double[] p : parts) n += p.length;
        double[] out = new double[n];
        int o = 0;
        for (double[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        out[o++] = st.itd.initialized ? 1.0 : 0.0;
        out[o] = st.fsd.initialized ? 1.0 : 0.0;
        return out;
    }

    /** 拆包预后量子集（其余诊断场保持 dst 原值，由求解器按需重算）。 */
    public static void unpackPrognostic(double[] x, OceanState dst) {
        java.util.ArrayList<double[]> parts = prognosticParts(dst);
        int o = 0;
        for (double[] p : parts) { System.arraycopy(x, o, p, 0, p.length); o += p.length; }
        dst.itd.initialized = x[o++] != 0.0;
        dst.fsd.initialized = x[o] != 0.0;
    }

    /** 把 double[] 拆回状态（写入 dst）。 */
    public static void unpack(double[] x, OceanState dst) {
        ArrayList<double[]> parts = new ArrayList<>();
        parts.add(dst.t); parts.add(dst.s);
        parts.add(dst.wAtm);   // W-1: 与 pack 同序
        parts.add(dst.u); parts.add(dst.v); parts.add(dst.w);
        parts.add(dst.uBaroclinic); parts.add(dst.vBaroclinic);
        parts.add(dst.uF); parts.add(dst.vF); parts.add(dst.wF);
        parts.add(dst.eta); parts.add(dst.surfaceLayer); parts.add(dst.mixedLayerDepth);
        parts.add(dst.hTOld); parts.add(dst.hTNew);
        parts.add(dst.iceFraction); parts.add(dst.iceThickness); parts.add(dst.snowThickness);
        parts.add(dst.iceFreshThickness);
        parts.add(dst.meltPondArea); parts.add(dst.meltPondDepth);   // iceSurfaceTemp 排除（同上）
        parts.add(dst.iceU); parts.add(dst.iceV);
        parts.add(dst.sig1); parts.add(dst.sig2); parts.add(dst.sig12);
        parts.add(dst.iceSaltFlux); parts.add(dst.snowMeltFlux); parts.add(dst.iceFreshFlux); parts.add(dst.psi);
        for (int c = 0; c < dst.itd.area.length; c++) { parts.add(dst.itd.area[c]); parts.add(dst.itd.volume[c]); parts.add(dst.itd.snow[c]); parts.add(dst.itd.fresh[c]); }
        for (int c = 0; c < dst.fsd.area.length; c++) parts.add(dst.fsd.area[c]);
        int o = 0;
        for (double[] p : parts) { System.arraycopy(x, o, p, 0, p.length); o += p.length; }
        dst.itd.initialized = x[o++] != 0.0;
        dst.fsd.initialized = x[o] != 0.0;
    }

    /**
     * 冷启动预热标记（2026-12-07）。
     *
     * <p><b>为什么需要</b>：实测（WARMUP 探针）同一 `x` 连续调用四次：
     * <pre>
     *   call1 vs call2: 差异 556 566 格、maxAbs 3.44e-3
     *   call2 vs call3: 差异 0（逐位相同）
     *   call3 vs call4: 差异 0（逐位相同）
     * </pre>
     * ⟹ 差异**只出现在第一次调用**，之后逐位稳定。这是 **JIT 预热效应**
     * （第一次调用走解释器/C1，之后走 C2；`Math.sin/exp/...` 的 intrinsic 在两条路径上
     * 允许有 ≤1 ulp 的差别，JLS 允许 `Math` 这样，`StrictMath` 才保证逐位一致）。
     *
     * <p>它**不是隐藏状态**：把缓存换成旁路（MemoSlot）后结果逐位不变；
     * 反过来"清理缓存"只会改变编译时序，让差异恶化到 5.13～7868。
     *
     * <p><b>后果</b>：Newton 在同一 JVM 里反复调 `M`，若不预热，第 1 次与之后所有次
     * 算的不是同一个函数 ⟹ Jacobian 被污染。所以**第一次调用丢弃**，返回第二次的结果。
     * 代价：每个 JVM 多一次 `M`（约 1 分钟），仅一次。
     */
    private static boolean WARMED = false;

    /** 测试用：复位预热标记。 */
    public static void resetWarmup() { WARMED = false; }

    /**
     * 施加一次映射：x --一年--> M(x)。
     *
     * <p>★ 2026-12-07（T2 纯函数性）：整个调用被快照/还原包住；
     * 并且**首次调用自动预热**——见 {@link #WARMED}。
     */
    public static double[] apply(double[] x, OceanGrid grid, int worldSeed, SeaSurfaceForcing f) {
        // ★ 2026-12-08（T3 前置 P2-2d）：**fail fast**。
        // 实测：一个 NaN 格点会被静默扩散到 559,800 / 990,146 个分量，而且不抛异常
        // （T3_GATE CASE 2d）。Newton 线搜索必然经过非物理状态，静默传播会让
        // ‖F‖ 变 NaN、Armijo 只能靠"fcn 非有限"兜底，排查成本从小时级变周级。
        for (int i = 0; i < x.length; i++) {
            if (!Double.isFinite(x[i])) {
                throw new IllegalArgumentException("AnnualMap.apply: non-finite input x[" + i + "]=" + x[i]);
            }
        }
        if (!WARMED) {
            WARMED = true;
            applyOnce(x, grid, worldSeed, f);   // 预热：结果丢弃
        }
        return applyOnce(x, grid, worldSeed, f);
    }

    /**
     * ★ 2026-12-08（T3 前置）：**预后量子集上的年度映射** M_p —— T3 的 x 就定义在这里。
     *
     * <p>证据（probe T3_XDEF，2026-12-08 实测，allWet 72x72x15）：
     * <ol>
     *   <li>把全部非预后量（u, v, w, uF, vF, wF, psi, eta, surfaceLayer, hT*, sig*, iceU, iceV）
     *       扰动 +-1e-2..1e-3 后，M 的预后量输出 **0 处差异**（maxAbsDiff=0.000e+00）；</li>
     *   <li>把 1246 个可变静态还原成原始快照后再调 M，输出与第一次**逐位相同**。</li>
     * </ol>
     * ⟹ x 取 {@link #packPrognostic} 是良定义的，非预后量用 {@code new OceanState(grid)}
     * 的默认值即可，不需要"基座状态"这个隐藏输入。
     *
     * <p>这样 {@code F(x) = applyPrognostic(x) - x} 才是一个有定义的方程。
     */
    public static double[] applyPrognostic(double[] xp, OceanGrid grid, int worldSeed, SeaSurfaceForcing f) {
        OceanState in = new OceanState(grid);
        unpackPrognostic(xp, in);
        double[] y = apply(pack(in), grid, worldSeed, f);
        OceanState out = new OceanState(grid);
        unpack(y, out);
        return packPrognostic(out);
    }


    // ==================================================================================
    // P27-lite（2026-12-14）：解不动点 x = M(x) —— Anderson 加速
    // ==================================================================================
    /**
     * Anderson(m) 加速的不动点求解：x* = M_p(x*)（预后量子集上的年映射）。
     *
     * <p>WHY：A0-② 要求稳态是**解出来的**（不变量 M(x)=x），不是 spin-up 出来的。
     * 现有 `StaticOceanSolver` 是固定点迭代迭代 20 年（maxDT 到 y=6 还 2.96 K）。
     * Anderson 对线性收敛的固定点迭代做向量外推，通常把年数从 ~20 降到 ~5–8。
     *
     * @param x0      初始状态（packPrognostic）
     * @param m       历史深度（Anderson 记忆）
     * @param tolK    收敛判据：max|ΔT| <= tolK（与模型自己的 SEASONAL_CONV_K 同单位）
     * @param verbose 每步打印
     * @return 收敛解 x*
     */
    public static double[] anderson(double[] x0, OceanGrid grid, int worldSeed, SeaSurfaceForcing f,
                                    int maxIter, int m, double tolK, boolean verbose) {
        int n = x0.length;
        double[] x = x0.clone();
        double[] g = applyPrognostic(x, grid, worldSeed, f);
        double[] res = new double[n];
        for (int i = 0; i < n; i++) res[i] = g[i] - x[i];
        double[] stats = residualStats(res, grid);
        if (verbose) System.out.println(String.format(java.util.Locale.ROOT,
                "ANDERSON it=0 maxDT=%.4e maxDS=%.4e maxDh=%.4e", stats[0], stats[1], stats[2]));
        double[][] dR = new double[m][], dG = new double[m][];
        int hist = 0;
        for (int it = 1; it <= maxIter; it++) {
            if (stats[0] <= tolK) break;
            double[] gamma = null;
            if (hist > 0) gamma = solveSmallLS(dR, res, hist);
            double[] xNew = new double[n];
            for (int i = 0; i < n; i++) {
                double v = g[i];
                if (gamma != null) for (int j = 0; j < hist; j++) v -= gamma[j] * dG[j][i];
                xNew[i] = v;
            }
            double[] gNew = applyPrognostic(xNew, grid, worldSeed, f);
            double[] resNew = new double[n];
            for (int i = 0; i < n; i++) resNew[i] = gNew[i] - xNew[i];
            // 历史入队
            if (m > 0) {
                int slot = Math.min(hist, m - 1);
                if (hist >= m) {
                    for (int j = 0; j < m - 1; j++) { dR[j] = dR[j + 1]; dG[j] = dG[j + 1]; }
                    slot = m - 1;
                } else hist++;
                dR[slot] = new double[n]; dG[slot] = new double[n];
                for (int i = 0; i < n; i++) {
                    dR[slot][i] = resNew[i] - res[i];
                    dG[slot][i] = gNew[i] - g[i];
                }
            }
            x = xNew; g = gNew; res = resNew;
            stats = residualStats(res, grid);
            if (verbose) System.out.println(String.format(java.util.Locale.ROOT,
                    "ANDERSON it=%d maxDT=%.4e maxDS=%.4e maxDh=%.4e hist=%d", it, stats[0], stats[1], stats[2], hist));
        }
        return x;
    }

    /** 残差统计：max|ΔT|、max|ΔS|、max|Δ冰厚|（把 res 按 packPrognostic 的布局拆回去）。 */
    public static double[] residualStats(double[] res, OceanGrid grid) {
        OceanState s = new OceanState(grid);
        unpackPrognostic(res, s);
        double mT = 0, mS = 0, mH = 0;
        for (int i = 0; i < s.t.length; i++) {
            mT = Math.max(mT, Math.abs(s.t[i]));
            mS = Math.max(mS, Math.abs(s.s[i]));
        }
        double[] iceT = new double[s.iceThickness.length];
        double[][] vol = new double[1][];
        for (int c = 0; c < s.itd.volume.length; c++) {
            double[] v = s.itd.volume[c];
            for (int i = 0; i < v.length; i++) iceT[i] += Math.abs(v[i]);
        }
        for (double v : iceT) mH = Math.max(mH, v);
        return new double[]{mT, mS, mH};
    }

    /** 最小二乘：min_γ || res − Σ γ_j dR_j ||（正规方程 + 小对角正则；m ≤ 8）。 */
    private static double[] solveSmallLS(double[][] dR, double[] res, int hist) {
        int n = res.length;
        double[][] a = new double[hist][hist];
        double[] b = new double[hist];
        for (int j = 0; j < hist; j++) {
            for (int k = 0; k < hist; k++) {
                double s = 0;
                for (int i = 0; i < n; i++) s += dR[j][i] * dR[k][i];
                a[j][k] = s;
            }
            double s = 0;
            for (int i = 0; i < n; i++) s += dR[j][i] * res[i];
            b[j] = s;
            a[j][j] += 1.0e-12 * Math.max(1.0, Math.abs(a[j][j]));
        }
        // 高斯消元
        for (int col = 0; col < hist; col++) {
            int piv = col;
            for (int r = col + 1; r < hist; r++) if (Math.abs(a[r][col]) > Math.abs(a[piv][col])) piv = r;
            double[] tr = a[col]; a[col] = a[piv]; a[piv] = tr;
            double tb = b[col]; b[col] = b[piv]; b[piv] = tb;
            if (Math.abs(a[col][col]) < 1.0e-300) return null;
            for (int r = col + 1; r < hist; r++) {
                double f = a[r][col] / a[col][col];
                if (f == 0.0) continue;
                for (int c2 = col; c2 < hist; c2++) a[r][c2] -= f * a[col][c2];
                b[r] -= f * b[col];
            }
        }
        double[] x = new double[hist];
        for (int r = hist - 1; r >= 0; r--) {
            double s = b[r];
            for (int c2 = r + 1; c2 < hist; c2++) s -= a[r][c2] * x[c2];
            x[r] = s / a[r][r];
        }
        return x;
    }

    private static double[] applyOnce(double[] x, OceanGrid grid, int worldSeed, SeaSurfaceForcing f) {
        Object[] snap = StaticOceanSolver.snapshotStatics();
        // ★ 2026-12-07（访问模式）：整个一年推进跑在 S 模式下 —— 所有"随状态变"的缓存必须旁路。
        com.EyeOfHarmonyBuffer.sim.world.World.beginSolve();
        try {
            // 2026-12-07（T2-1）：**跨调用缓存必须清**。
            // 生产路径（Fixture.compute）一直在 solve 前调 clearCache；AnnualMap 漏了这一步，
            // 于是第二次调用 M 会复用第一次留下的气候 memo ⟹ 同一 x 给出不同结果（实测 ~1e-8 相对）。
            com.EyeOfHarmonyBuffer.sim.runtime.SimClimate.clearCache();
            // ★ 2026-12-11（P23）：forcing 侧的 memo（含 1-D 边界层状态）也必须在**每次映射前**清，
            //   否则 M(x) 会依赖上一次调用（A6「缓存键漏了输入」；MAPPURE 实测 differing 583455/995330）。
            if (f != null) f.clearMemo();
            // 生产路径（Fixture.compute）在建网格前还做了这三件事；AnnualMap 一直没做。
            com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere.setZonalLandSeed(worldSeed);
            com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere.OCEAN_BASE_PROVIDER = null;
            com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere.TATM_PROVIDER = null;
            OceanState seed = new OceanState(grid);
            unpack(x, seed);
            StaticOceanSolver.SEASONAL_YEARS = 1;
            StaticOceanSolver.MAP_SEED = seed;
            StaticOceanSolver.MAP_CAPTURE = new ArrayList<>();
            StaticOceanSolver.solve(grid, worldSeed, f, 0.0, 1, 0, 5000);
            OceanState out = StaticOceanSolver.MAP_CAPTURE.get(0);
            return pack(out);
        } finally {
            com.EyeOfHarmonyBuffer.sim.world.World.endSolve();
            StaticOceanSolver.restoreStatics(snap);
            com.EyeOfHarmonyBuffer.sim.runtime.SimClimate.clearCache();
        }
    }

    /**
     * T2 的仪器：**打印 F(x) = M(x) − x**（逐预报量、带单位）。
     *
     * <p>直接比较"推进前/推进后"的两个 {@link OceanState}，避免在打包/拆包之间做偏移换算。
     * 只比较**预报量**：诊断量（u/v/w/eta/psi…）每季被重算，把它们算进残差只会稀释范数。
     *
     * <p>单位：M 是一年推进 ⟹ 残差是**每年**的变化（K/yr、PSU/yr、m/yr…）。
     */
    public static String residualReport(OceanState before, OceanState after) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(java.util.Locale.ROOT, "%-34s %14s %14s  %s%n", "block", "max|F|", "rms", "unit"));
        double gMax = 0.0;
        gMax = Math.max(gMax, blk(sb, "t", before.t, after.t, "K/yr"));
        gMax = Math.max(gMax, blk(sb, "s", before.s, after.s, "PSU/yr"));
        gMax = Math.max(gMax, blk(sb, "surfaceLayer", before.surfaceLayer, after.surfaceLayer, "m/yr"));
        gMax = Math.max(gMax, blk(sb, "mixedLayerDepth", before.mixedLayerDepth, after.mixedLayerDepth, "m/yr"));
        gMax = Math.max(gMax, blk(sb, "iceFraction", before.iceFraction, after.iceFraction, "1/yr"));
        gMax = Math.max(gMax, blk(sb, "iceThickness", before.iceThickness, after.iceThickness, "m/yr"));
        gMax = Math.max(gMax, blk(sb, "snowThickness", before.snowThickness, after.snowThickness, "m/yr"));
        gMax = Math.max(gMax, blk(sb, "iceFreshThickness", before.iceFreshThickness, after.iceFreshThickness, "m/yr"));
        gMax = Math.max(gMax, blk(sb, "snowMeltFlux", before.snowMeltFlux, after.snowMeltFlux, "kg/m2/s"));
        gMax = Math.max(gMax, blk(sb, "iceFreshFlux", before.iceFreshFlux, after.iceFreshFlux, "kg/m2/s"));
        gMax = Math.max(gMax, blk(sb, "meltPondArea", before.meltPondArea, after.meltPondArea, "1/yr"));
        gMax = Math.max(gMax, blk(sb, "meltPondDepth", before.meltPondDepth, after.meltPondDepth, "m/yr"));
        for (int c = 0; c < before.itd.area.length; c++) {
            gMax = Math.max(gMax, blk(sb, "itd.area[" + c + "]", before.itd.area[c], after.itd.area[c], "1/yr"));
            gMax = Math.max(gMax, blk(sb, "itd.volume[" + c + "]", before.itd.volume[c], after.itd.volume[c], "m/yr"));
            gMax = Math.max(gMax, blk(sb, "itd.snow[" + c + "]", before.itd.snow[c], after.itd.snow[c], "m/yr"));
            gMax = Math.max(gMax, blk(sb, "itd.fresh[" + c + "]", before.itd.fresh[c], after.itd.fresh[c], "m/yr"));
        }
        for (int c = 0; c < before.fsd.area.length; c++) {
            gMax = Math.max(gMax, blk(sb, "fsd.area[" + c + "]", before.fsd.area[c], after.fsd.area[c], "1/yr"));
        }
        sb.append(String.format(java.util.Locale.ROOT, "%-34s %14.6e%n", "||F||_inf (prognostic)", gMax));
        return sb.toString();
    }

    private static double blk(StringBuilder sb, String name, double[] a, double[] b, String unit) {
        double mx = 0.0, sum2 = 0.0;
        for (int i = 0; i < a.length; i++) {
            double d = b[i] - a[i];
            if (!Double.isFinite(d)) { mx = Double.NaN; break; }
            double ad = Math.abs(d);
            if (ad > mx) mx = ad;
            sum2 += d * d;
        }
        sb.append(String.format(java.util.Locale.ROOT, "%-34s %14.6e %14.6e  %s%n",
                name, mx, Math.sqrt(sum2 / Math.max(1, a.length)), unit));
        return Double.isFinite(mx) ? mx : 0.0;
    }

    /**
     * ★ 2026-11-23（D1 验收③）：世界生成时解一次深层平衡并把偏移套到状态上。
     * 只在 {@link SteadyOperator3D#DEEP_EQ_ON} 时生效；内部跑 7 张 map，
     * 会保存/恢复 MAP_* 全局量，可安全地在其它求解结束后调用。
     *
     * @return 施加的均匀偏移 S* [K]（关闭时返回 0）
     */
    public static double applyDeepEquilibrium(OceanGrid g, int worldSeed, SeaSurfaceForcing f, OceanState st) {
        if (!SteadyOperator3D.DEEP_EQ_ON) return 0.0;
        OceanState savedSeed = StaticOceanSolver.MAP_SEED;
        java.util.List<OceanState> savedCap = StaticOceanSolver.MAP_CAPTURE;
        java.util.List<OceanState> savedSeasons = StaticOceanSolver.MAP_SEASON_CAPTURE;
        boolean savedSnap = StaticOceanSolver.SEASON_SNAP_ON;
        int savedYears = StaticOceanSolver.SEASONAL_YEARS;
        try {
            double[] packed = pack(st);
            double s = SteadyOperator3D.solveDeepEquilibrium(g, packed, worldSeed, f);
            unpack(SteadyOperator3D.withDeepOffset(g, packed, s), st);
            return s;
        } finally {
            StaticOceanSolver.MAP_SEED = savedSeed;
            StaticOceanSolver.MAP_CAPTURE = savedCap;
            StaticOceanSolver.MAP_SEASON_CAPTURE = savedSeasons;
            StaticOceanSolver.SEASON_SNAP_ON = savedSnap;
            StaticOceanSolver.SEASONAL_YEARS = savedYears;
        }
    }
}