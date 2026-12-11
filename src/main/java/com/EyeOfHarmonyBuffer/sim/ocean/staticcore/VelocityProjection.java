package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * C 网格面速度的离散无散投影（2026-11-09 标准重建）。
 *
 * <p>方程：{@code L phi = div(u)}，修正 {@code uF -= dphi/dx}、{@code vF -= dphi/dy}、
 * {@code wF -= dphi/dz}；{@code L = -laplacian} 为 SPD。
 *
 * <p>★ 与旧版的差别（B3/B1/B2 的修复）：
 * <ol>
 *   <li><b>3D 湿掩膜统一</b>：算子 {@code applyL}、未知量集、预条件、散度诊断全部用
 *       {@code wet(i,j,k)}（层湿判），不再混用 2D 列判 {@code isWetRaw}。旧版算子按 2D
 *       列判、修正按 3D 层判 ⟹ 邻列更浅的面被计入耦合却施加零通量，算子非对称，
 *       有地形时"越投越差"，海床面还会被修正成非零（实测 net -68.8 Sv）。</li>
 *   <li><b>按连通分量减均值</b>：Neumann 相容性要求每个连通分量的 {@code sum(div*dz)=0}；
 *       旧版只减全局均值，多盆地会静默爆炸（B1）。</li>
 *   <li><b>投影后重封海床</b>：{@code wF[i,j,wetLayers-1] = 0} 在修正之后再执行一次；
 *       干格一侧的 {@code phi} 取本格值（零梯度），修正自然为零。</li>
 *   <li><b>CG 收敛判据</b>：记录相对残差与 {@code LAST_CONVERGED}，不收敛时打印一次
 *       {@code WARN}（ASCII），不再静默返回。</li>
 * </ol>
 *
 * <p>诊断（B4 要求的五个量）：{@link #LAST_DIV_BEFORE}、{@link #LAST_DIV_AFTER}、
 * {@link #LAST_SEABED_MAX}、{@link #LAST_COMPONENTS}；逐列 {@code sum(div*dz)/H} 与
 * {@code cov(T,div)} 在探针侧计算。
 */
public final class VelocityProjection {
    public static double LAST_DIV_BEFORE = 0.0, LAST_DIV_AFTER = 0.0;
    /**
     * ★★ 2026-12-11（F-3d，A0-①）：**投影失败阈值** [s⁻¹]。
     *
     * <p>生产散度正常在 1e-9 量级（GATE_CONT 的门就是 1e-9）。这里取 1e-3 —— 比正常大 **6 个数量级**，
     * 只可能在"投影根本没解"时触发。
     *
     * <p>为什么必须抛而不是 WARN：实测（NANTRACE，2026-12-11）有一次投影返回
     * `conv=true / it=0 / res=0`，却留下 `divAfter=0.222 s⁻¹` 与 `uF=2.09e6 m/s`。
     * 那个假 uF 一路进 CFL/冰输运，把 T 推成 1e297 → NaN（整行坏）。
     * A0-① 不允许"声称收敛但没收敛"：解不出来就要响亮地失败。
     */
    public static double PROJ_DIV_FAIL = 1.0e-3;

    /** 投影结果自检：散度没压下去就抛。 */
    private static void checkDivAfter(OceanGrid g, OceanState st, String tag) {
        double divAfter = maxDiv(g, st);
        LAST_DIV_AFTER = divAfter;
        // ★★ 2026-12-11（F-3e）：**无散但巨大**的模态。散度检查看不见它（div 可以是 1e-16），
        //   但它同样是"投影失败"：实测 uF=−2.09e6 m/s 而 div≡0（整行、平滑）。
        //   流速超过 10 m/s（正常量级 0.1）⟹ 抛，不许流给 CFL/冰输运。
        if (g.nx >= 3) {
            //   ※ 只查**内部行**（j=1..ny-2）：与物理循环同口径。守卫行 j=0 / ny-1 是
            //     接缝镜像（syncSeam 从内部拷过去），设计上不做约束 ⟹ 它们的大小没有物理含义。
            //   ※ nx<3 的网格（单列世界/探针）x 方向退化：eastOf(0)=0 自环 ⟹ 横向散度恒 0，
            //     uF 在那里是纯规范量、没有物理意义 ⟹ 不参与本检查。
            double mWet = 0.0; int qBad = -1;
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int q0 = st.idx(i, j, 0);
                    double m = Math.abs(st.uF[q0]);
                    if (!Double.isFinite(m)) { qBad = q0; mWet = m; break; }
                    if (m > mWet) { mWet = m; qBad = q0; }
                }
            if (!(mWet <= 10.0)) {
                throw new IllegalStateException(String.format(java.util.Locale.ROOT,
                    "PROJECTION_NULL_MODE stage=%s max|uF|wet=%.4e > 1e1  divAfter=%.3e at q=%d (i=%d j=%d nx=%d ny=%d nz=%d) "
                    + "(投影输出了无散但非法量级的速度：A0-1)", tag, mWet, divAfter, qBad,
                    qBad % g.nx, (qBad / g.nx) % g.ny, g.nx, g.ny, g.nz));
            }
        }
        if (Boolean.getBoolean("f3.utrace")) {
            double mWet = 0.0, mAll = 0.0;
            int qWet = -1;
            for (int j = 0; j < g.ny; j++)
                for (int i = 0; i < g.nx; i++) {
                    int q = st.idx(i, j, 0);
                    double m0 = Math.abs(st.uF[q]);
                    mAll = Math.max(mAll, m0);
                    if (g.isWet(i, j) && m0 > mWet) { mWet = m0; qWet = q; }
                }
            int iB = 143, jB = 114;
            int qB = st.idx(iB, jB, 0);
            System.out.println(String.format(java.util.Locale.ROOT,
                "F3ROW j=114 uF@i=0,1,2,141,142,143: %.3e %.3e %.3e %.3e %.3e %.3e",
                st.uF[st.idx(0, 114, 0)], st.uF[st.idx(1, 114, 0)], st.uF[st.idx(2, 114, 0)],
                st.uF[st.idx(141, 114, 0)], st.uF[st.idx(142, 114, 0)], st.uF[st.idx(143, 114, 0)]));
            System.out.println(String.format(java.util.Locale.ROOT,
                "F3P %-8s divAfter=%.3e max|uF|wet=%.4e max|uF|all=%.4e | at(143,114): wet=%b div=%.3e uF=%.4e vF=%.4e u=%.4e",
                tag, divAfter, mWet, mAll, g.isWet(iB, jB), faceDiv(g, st, iB, jB, 0), st.uF[qB], st.vF[qB], st.u[qB]));
        }
        if (!(divAfter <= PROJ_DIV_FAIL)) {
            double muF = 0.0;
            int qBad = -1;
            for (int q = 0; q < st.uF.length; q++) {
                double m = Math.max(Math.abs(st.uF[q]), Math.abs(st.vF[q]));
                if (!Double.isFinite(m)) { qBad = q; muF = m; break; }
                if (m > muF) { muF = m; qBad = q; }
            }
            throw new IllegalStateException(String.format(java.util.Locale.ROOT,
                "PROJECTION_NOT_CONVERGED stage=%s divAfter=%.4e > %.1e  it=%d res=%.3e  max|uF|=%.4e at q=%d "
                + "(-- 投影声称收敛但散度没消除：A0-1 不许假成功)", tag, divAfter, PROJ_DIV_FAIL,
                LAST_CG_ITER, LAST_RES, muF, qBad));
        }
    }

    /**
     * ★ P4 实验（delta，仅 scratch 副本）：逐列表面淡水通量 [kg/(m2 s)]，把 k=0 的散度约束
     * 从「连通块均值」改成「逐列 fw/(rho*dz0)」，使 SURF_W = fw/rho（Roullet & Madec 2000 式(2) natural）。
     * <p>null ⟹ 与生产逐位相同。**不得进生产**：这是路线判定实验。
     */
    public static double[] FW_SURF = null;

    /** ★ P4 实验诊断（delta）：与投影**同一算子**（面散度 v2HDiv）的列积分。 */
    public static double colDivFace(OceanGrid g, OceanState st, int i, int j) {
        int wl = g.wetLayers[g.idx(i, j)];
        double s = 0.0;
        for (int k = 0; k < wl; k++) s += v2HDiv(g, st, i, j, k) * g.dz[k];
        return s;
    }

    /** ★ P4 实验诊断（delta）：k 层的面散度（与 SURF_W 同源）。 */
    public static double levelDivFace(OceanGrid g, OceanState st, int i, int j, int k) {
        return v2HDiv(g, st, i, j, k);
    }
    /** 2026-11-20（审计修复，**默认 ON**）：投影后逐行除去净经向体积输运（见 {@link #closeMeridional}）。 */
    public static boolean CLOSE_MERIDIONAL = true;
    /** 面速度是否已被投影（divFlux/diagAdv 据此切换分支）。 */
    public static boolean FACES_READY = false;
    /** MAC X1 branch: default false; parent flux fixed, pressure gauge. */
    public static boolean OPEN_X = true;
    public static OceanParent OPEN_PARENT = null;
    /** ★ 2026-11-11：MG 每次投影的 cycle 上限（默认 500 = 历史值，逐位不变）。 */
    public static int MG_MAX_CYCLES = 500;
    /** Sweeps at the coarsest MG level (default 80 = historical). Raise to test the stall. */
    public static int MG_COARSE_SWEEPS = 80;
    /**
     * Coarse wet-mask rule. false (default, historical) = a coarse cell is wet if ANY of its
     * 4 fine children is wet; true = only if ALL are wet.
     * SUSPECT #1 for the MG stall: the OR rule lets the coarse operator include cells that are
     * dry on the fine grid, so the coarse correction solves a different problem and the V-cycle
     * reaches a fixed point that is not the solution (residual bit-identical at 200/500/1000/2000
     * cycles).
     */
    public static boolean MG_COARSE_MASK_ALL = false;
    /**
     * ★ 2026-11-11：投影主求解器二选一。false（默认）= 水平多重网格（历史路径，逐位不变）；
     * true = CG + **垂直线 Thomas 预条件**（{@link #solvePoisson}）。
     *
     * <p>为什么可能更好：本算子的各向异性极端（dx≈2.8e5 m ⟹ 1/dx²≈1.3e-11；
     * dz≈150 m ⟹ 1/dz²≈4.4e-5，相差 3×10⁶）。这种算子几乎"逐列解耦"，
     * 垂直线预条件近似精确逆 ⟹ CG 应收敛很快；而 MG 的粗化只粗化 i/j，
     * 粗网上的水平耦合更弱，残差在 4.0e-7 处**停滞**（实测 500/1000/2000 cycle 逐位相同）。
     *
     * <p>★ <b>2026-11-11 用户裁决：翻为 true（默认开）。</b>
     * 理由：MG 在 500/1000/2000 cycle 下残差**逐位相同**（4.008e-7）＝停滞，
     * 投影后 max|div| 只剩 2.21e-9，而 GATE_CONT 的门是 1e-9 ⟹ 永远过不了；
     * 这不是物理，是求解器。
     * 证据（NPROJSOLV）：CG 5514 步收敛到 8.78e-11，投影后 max|div| <b>2.06e-12</b>。
     * 代价：每次投影 16.9 s → 35.7 s（×2.1），首解变慢 ⟹ 基线重钉时要记进耗时。
     * <p>关掉（=false）回到 MG，与改动前逐位相同。
     */
    public static boolean SOLVER_CG = false;
    /**
     * ★ 2026-11-11：CG 的**自己的**迭代上限（不受调用方 {@code project(g, st, maxIter)} 的低值截断）。
     *
     * <p>为什么必须单列：生产调用点传的是 {@code project(g, st, 3000)}，而实测 CG 需要 **5514 步**
     * 才能把 max|div| 压到 2.06e-12。翻默认后第一次跑生产路径，CG 被 3000 截断 ⟹
     * 只做了一半，max|div| 反而退化到 **3.07e-07**（比 MG 的 2.2e-09 还差）。
     * 这就是"开关翻了但没接线到底"——A0-④ 的多因。
     */
    public static int CG_MAX_ITER = 20000;
    /**
     * 2026-11-11: WALL-CLOCK BUDGET for one projection [ms]. 0 = unlimited (historical).
     * WHY (thread dump 2026-11-11): on production states CG can burn the whole 20000-iteration
     * cap on a single pathological projection, so a 4-year spin-up never finished. A capped
     * projection returns the current phi plus WARN PROJ_BUDGET, so one bad season cannot
     * stall a whole solve.
     */
    public static long PROJ_BUDGET_MS = 0L;
    /** True when the last projection stopped because of the budget (not because it converged). */
    public static boolean LAST_BUDGET_HIT = false;
    /** One ASCII log line per projection (offsets iters/res/conv/divAfter/ms). Default off. */
    public static boolean PROJ_VERBOSE = false;
    /**
     * ★ 2026-11-11：**混合求解器**（MG 给初值 → CG 抛光）。默认 false。
     * <p>目标：把每次投影从 35.7 s 压回 10 s 量级，同时保住 max|div| ~1e-11。
     */
    public static boolean SOLVER_HYBRID = false;
    public static int HYBRID_MG_CYCLES = 200;
    public static int HYBRID_CG_ITER = 2000;
    public static int LAST_CG_ITER = 0;
    public static double LAST_RES = 0.0;
    /** 最后一次投影是否达到相对容差。 */
    public static boolean LAST_CONVERGED = false;
    /** 最后一次投影识别到的 3D 湿格连通分量数。 */
    public static int LAST_COMPONENTS = 0;
    /** 最后一次投影后海床面 max|wF| [m/s]；正确时应为 0。 */
    public static double LAST_SEABED_MAX = 0.0;

    /**
     * CG 相对收敛容差（相对初残差 r0）。默认 1e-6；可用 {@code -Deoh.cgtol=...} 覆盖。
     * <p>★ 该值进 configStamp（见 StaticOceanProduction.solveFlagsHash）。
     */
    public static double CG_TOL = Double.parseDouble(System.getProperty("eoh.cgtol", "1e-5"));

    private VelocityProjection() {}

    // ------------------------------------------------------------------
    // 3D 湿掩膜与索引
    // ------------------------------------------------------------------

    /** 3D 湿判：列湿且 k < wetLayers。与修正循环、未知量集完全同源。 */
    static boolean wet(OceanGrid g, int i, int j, int k) {
        return g.isWet(i, j, k);
    }

    static int q(OceanGrid g, int i, int j, int k) {
        int ii = i % g.nx;
        if (ii < 0) ii += g.nx;
        return (k * g.ny + j) * g.nx + ii;
    }

    /** 预计算 3D 湿掩膜：CG 内层循环只查数组，避免每次 isWet 的取模/边界开销。 */
    static boolean[] wetMask(OceanGrid g) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        boolean[] w = new boolean[nx * ny * nz];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) w[(k * ny + j) * nx + i] = true;
            }
        return w;
    }

    static boolean at(boolean[] w, OceanGrid g, int i, int j, int k) {
        if (j < 0 || j >= g.ny || k < 0 || k >= g.nz) return false;
        int ii = i % g.nx;
        if (ii < 0) ii += g.nx;
        return w[(k * g.ny + j) * g.nx + ii];
    }

    // ------------------------------------------------------------------
    // 面散度
    // ------------------------------------------------------------------

    /**
     * ★ 2026-12-08（A0-⑥-5 唯一实现）：**散度只有这一个函数**。
     *
     * <p>此前仓库里有三套散度（faceDiv 3-D / perLevelProject 内联 2-D / v2HDiv 2-D），
     * 其中 v2HDiv 与 applyLcos 会在 j=1 / ny-2 把经向面**置零**（半球网格的"极点面"），
     * 而 perLevelProject 不置零 ⟹ 在 guard-row 全周期网格上，那两行其实是**赤道接缝**，
     * 置零等于在赤道放墙，深度积分那一级于是永远无法在接缝处把散度消掉（实测残留 11.5）。
     *
     * <p>规则：置零只在 ¦!g.zSeam¦（半周期、极点面）时成立；全周期网格用真实周期面。
     *
     * <p>@param mode DIV_3D（含 w，验收用）或 DIV_H（只水平，求解器用）
     */
    public static final int DIV_3D = 0, DIV_H = 1;

    public static double div(OceanGrid g, OceanState st, int i, int j, int k, int mode) {
        int qq = st.idx(i, j, k);
        double cj = Math.max(1.0e-6, g.cosLat(j));
        double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(g.ny - 1, j + 1)));
        double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
        if (!g.zSeam) {                 // 半周期：j=1 / ny-2 是极点面（墙）
            if (j == 1) cs = 0.0;
            if (j == g.ny - 2) cn = 0.0;
        }
        double h = (st.uF[qq] - st.uF[st.idx(g.westOf(i), j, k)]) / (g.dx * cj)
                 + (cn * st.vF[qq] - cs * st.vF[st.idx(i, j - 1, k)]) / (g.dy * cj);
        if (mode == DIV_H) return h;
        double wT = (k > 0) ? st.wF[st.idx(i, j, k - 1)]
                : (FREE_SURFACE_W && SURF_W != null ? SURF_W[j * g.nx + i] : 0.0);
        return h + (wT - st.wF[qq]) / g.dz[k];
    }

    static double faceDiv(OceanGrid g, OceanState st, int i, int j, int k) {
        return div(g, st, i, j, k, DIV_3D);
    }

    /** 全湿域的 max|div|（3D 层判；与修正循环同一掩膜）。 */
    public static double maxDiv(OceanGrid g, OceanState st) {
        double mx = 0.0;
        int ai = -1, aj = -1, ak = -1;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    double d = Math.abs(faceDiv(g, st, i, j, k));
                    if (d > mx) { mx = d; ai = i; aj = j; ak = k; }
                }
            }
        // ★ 2026-12-08（诊断）：顺手记下 argmax 的格点 —— 大散度在哪，比"有多大"更重要。
        LAST_DIV_AT = ai < 0 ? "-" : (ai + "," + aj + "," + ak);
        return mx;
    }

    /** ★ 2026-12-08（诊断）：最近一次 maxDiv 的 argmax 格点 "i,j,k"。 */
    public static String LAST_DIV_AT = "-";
    /** 投影前那次 maxDiv 的 argmax（由 projectV2 在算完 LAST_DIV_BEFORE 后立刻抄下）。 */
    public static String DIV_BEFORE_AT = "-";

    // ------------------------------------------------------------------
    // 垂直三对角预条件（按每个可能的 wetLayers 预生成）
    // ------------------------------------------------------------------

    private static double[][] tcAa, tcCp, tcM;
    private static double[] tcBb0;
    private static double[] tcRef;

    private static void ensureThomas(OceanGrid g) {
        if (tcRef == g.dz) return;
        int nz = g.nz;
        tcAa = new double[nz + 1][nz];
        tcCp = new double[nz + 1][nz];
        tcM = new double[nz + 1][nz];
        tcBb0 = new double[nz + 1];
        for (int wl = 1; wl <= nz; wl++) {
            double[] aa = tcAa[wl], cp = tcCp[wl], m = tcM[wl];
            double bb0 = 0.0;
            for (int k = 0; k < wl; k++) {
                double dz = g.dz[k];
                double dzu = (k > 0) ? 0.5 * (g.dz[k - 1] + dz) : dz;
                double dzd = (k + 1 < wl) ? 0.5 * (dz + g.dz[k + 1]) : dz;
                double bb = (1.0 / dzu + 1.0 / dzd) / dz;
                double a = (k > 0) ? -1.0 / (dzu * dz) : 0.0;
                double c = (k + 1 < wl) ? -1.0 / (dzd * dz) : 0.0;
                if (k == 0) {
                    bb0 = bb;
                    cp[0] = c / bb;
                } else {
                    m[k] = bb - a * cp[k - 1];
                    cp[k] = c / m[k];
                }
                aa[k] = a;
            }
            tcBb0[wl] = bb0;
        }
        tcRef = g.dz;
    }

    /** 垂直三对角预条件：M = 垂直部分 −∂²/∂z²（Neumann），逐列 Thomas。 */
    private static void precondition(OceanGrid g, boolean[] wet, double[] r, double[] z) {
        if ("diag".equalsIgnoreCase(System.getProperty("eoh.pcond", ""))) {
            System.arraycopy(r, 0, z, 0, r.length);
            return;
        }
        int nx = g.nx, ny = g.ny;
        ensureThomas(g);
        double[] dd = new double[g.nz], dp = new double[g.nz], xx = new double[g.nz];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                if (wl <= 0) continue;
                double[] aa = tcAa[wl], cp = tcCp[wl], m = tcM[wl];
                double bb0 = tcBb0[wl];
                for (int k = 0; k < wl; k++) dd[k] = r[q(g, i, j, k)];
                dp[0] = dd[0] / bb0;
                for (int k = 1; k < wl; k++) dp[k] = (dd[k] - aa[k] * dp[k - 1]) / m[k];
                xx[wl - 1] = dp[wl - 1];
                for (int k = wl - 2; k >= 0; k--) xx[k] = dp[k] - cp[k] * xx[k + 1];
                for (int k = 0; k < wl; k++) z[q(g, i, j, k)] = xx[k];
            }
    }

    // ------------------------------------------------------------------
    // 算子 A = −∇²（SPD；干格/边界取本格值 = Neumann）
    // ------------------------------------------------------------------

    private static void applyL(OceanGrid g, boolean[] wet, double[] phi, double[] out) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx2 = g.dx * g.dx, dy2 = g.dy * g.dy;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    double c = phi[qq];
                    int iE = (i + 1 == nx) ? 0 : i + 1;
                    int iW = (i == 0) ? nx - 1 : i - 1;
                    double pe = at(wet, g, iE, j, k) ? phi[q(g, iE, j, k)] : c;
                    double pw = at(wet, g, iW, j, k) ? phi[q(g, iW, j, k)] : c;
                    double pn = at(wet, g, i, j + 1, k) ? phi[q(g, i, j + 1, k)] : c;
                    double ps = at(wet, g, i, j - 1, k) ? phi[q(g, i, j - 1, k)] : c;
                    double pu = at(wet, g, i, j, k - 1) ? phi[q(g, i, j, k - 1)] : c;
                    double pd = at(wet, g, i, j, k + 1) ? phi[q(g, i, j, k + 1)] : c;
                    double dz = g.dz[k];
                    double dzu = (k > 0) ? 0.5 * (g.dz[k - 1] + dz) : dz;
                    double dzd = (k + 1 < wl) ? 0.5 * (dz + g.dz[k + 1]) : dz;
                    double vert = ((pu - c) / dzu - (c - pd) / dzd) / dz;
                    // REP-METRIC: spherical Laplacian.
                    double cjL = Math.max(1.0e-6, g.cosLat(j));
                    double cnL = (j == ny - 2) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
                    double csL = (j == 1) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
                    out[qq] = -((pe + pw - 2.0 * c) / (dx2 * cjL * cjL)
                              + (cnL * (pn - c) - csL * (c - ps)) / (dy2 * cjL)
                              + vert);
                }
            }
    }

    // ------------------------------------------------------------------
    // 连通分量（3D 六邻接；x 周期）
    // ------------------------------------------------------------------

    private static int labelComponents(OceanGrid g, boolean[] wet, int[] comp) {
        int nx = g.nx, ny = g.ny, nz = g.nz, n = nx * ny * nz;
        java.util.Arrays.fill(comp, -1);
        int[] stack = new int[n];
        int nc = 0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int s0 = q(g, i, j, k);
                    if (comp[s0] >= 0) continue;
                    nc++;
                    int top = 0;
                    stack[top++] = s0;
                    comp[s0] = nc - 1;
                    while (top > 0) {
                        int c = stack[--top];
                        int kk = c / (nx * ny);
                        int jj = (c / nx) % ny;
                        int ii = c % nx;
                        int[] di = {1, -1, 0, 0, 0, 0};
                        int[] dj = {0, 0, 1, -1, 0, 0};
                        int[] dk = {0, 0, 0, 0, 1, -1};
                        for (int t = 0; t < 6; t++) {
                            int i2 = ii + di[t], j2 = jj + dj[t], k2 = kk + dk[t];
                            if (j2 < 1 || j2 >= ny - 1 || k2 < 0 || k2 >= nz) continue;
                            int s2 = q(g, i2, j2, k2);
                            if (comp[s2] >= 0 || !wet[s2]) continue;
                            comp[s2] = nc - 1;
                            stack[top++] = s2;
                        }
                    }
                }
            }
        return nc;
    }

    // ------------------------------------------------------------------
    // 泊松求解（CG + 垂直三对角预条件）
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 正压（2D）投影：先去掉深度积分散度，降低 3D 算子的条件数
    // ------------------------------------------------------------------

    private static void apply2D(OceanGrid g, boolean[] wet2, double[] phi, double[] out) {
        int nx = g.nx, ny = g.ny;
        double dx2 = g.dx * g.dx, dy2 = g.dy * g.dy;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!wet2[c]) continue;
                int iE = (i + 1 == nx) ? 0 : i + 1;
                int iW = (i == 0) ? nx - 1 : i - 1;
                double cc = phi[c];
                double pe = wet2[j * nx + iE] ? phi[j * nx + iE] : cc;
                double pw = wet2[j * nx + iW] ? phi[j * nx + iW] : cc;
                double pn = wet2[(j + 1) * nx + i] ? phi[(j + 1) * nx + i] : cc;
                double ps = wet2[(j - 1) * nx + i] ? phi[(j - 1) * nx + i] : cc;
                // REP-METRIC: spherical Laplacian (2D).
                // ★★ 2026-12-11（F-3f，条件数）：用与全仓其它地方一致的**极区下限 0.05**。
                //   原来这里是 1e-6 ⟹ 极区算子系数比赤道大 1e6 倍、矩阵元素跨 1e12 量级
                //   ⟹ Jacobi-PCG 要 ~1000 次迭代（实测 72×72 也要 679–749 次）。
                //   0.05 不是新常数：AdvectionDiffusionSolver/DeepBudget 等处的面积权用的就是它。
                double cj = Math.max(0.05, g.cosLat(j));
                double cn = (j == ny - 2) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(j + 1));
                double cs = (j == 1) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(j - 1));
                out[c] = -((pe + pw - 2.0 * cc) / (dx2 * cj * cj)
                         + (cn * (pn - cc) - cs * (cc - ps)) / (dy2 * cj));
            }
    }

    /** 2D 子求解器诊断。 */
    public static int LAST_2D_ITER = 0;
    public static double LAST_2D_REL = 0.0;

    /** 2D 泊松：L2 Φ = b（Neumann；x 周期、y 墙），按 2D 连通分量减均值。 */
    private static double[] solve2D(OceanGrid g, double[] b, int maxIter) {
        int nx = g.nx, ny = g.ny, n2 = nx * ny;
        boolean[] wet2 = new boolean[n2];
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++) wet2[j * nx + i] = g.isWet(i, j);

        int[] comp = new int[n2];
        java.util.Arrays.fill(comp, -1);
        int[] stack = new int[n2];
        int nc = 0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int s0 = j * nx + i;
                if (!wet2[s0] || comp[s0] >= 0) continue;
                nc++;
                int top = 0;
                stack[top++] = s0;
                comp[s0] = nc - 1;
                while (top > 0) {
                    int c = stack[--top];
                    int jj = c / nx, ii = c % nx;
                    int[] di = {1, -1, 0, 0};
                    int[] dj = {0, 0, 1, -1};
                    for (int t = 0; t < 4; t++) {
                        int i2 = ii + di[t], j2 = jj + dj[t];
                        if (j2 < 1 || j2 >= ny - 1) continue;
                        int iw = i2 % nx;
                        if (iw < 0) iw += nx;
                        int s2 = j2 * nx + iw;
                        if (!wet2[s2] || comp[s2] >= 0) continue;
                        comp[s2] = nc - 1;
                        stack[top++] = s2;
                    }
                }
            }
        double[] csum = new double[Math.max(1, nc)];
        double[] ccnt = new double[Math.max(1, nc)];
        for (int c = 0; c < n2; c++) {
            if (comp[c] < 0) continue;
            csum[comp[c]] += b[c];
            ccnt[comp[c]] += 1.0;
        }
        double[] cmean = new double[Math.max(1, nc)];
        for (int c = 0; c < nc; c++) cmean[c] = ccnt[c] > 0 ? csum[c] / ccnt[c] : 0.0;

        double[] phi = new double[n2], r = new double[n2], p = new double[n2], ap = new double[n2];
        double r0 = 0.0;
        for (int c = 0; c < n2; c++) {
            if (comp[c] < 0) continue;
            r[c] = b[c] - cmean[comp[c]];
            p[c] = r[c];
            r0 += g.cellAreaM2(c / nx) * r[c] * r[c];
        }
        r0 = Math.sqrt(r0);
        if (r0 <= 0.0) return phi;
        double rz = r0 * r0;
        int it2 = 0;
        double rel2 = 1.0;
        for (; it2 < maxIter; it2++) {
            apply2D(g, wet2, p, ap);
            double pap = 0.0;
            for (int c = 0; c < n2; c++) pap += g.cellAreaM2(c / nx) * p[c] * ap[c];
            if (Math.abs(pap) < 1e-300) break;
            double alpha = rz / pap;
            double rn = 0.0;
            for (int c = 0; c < n2; c++) {
                if (comp[c] < 0) continue;
                phi[c] += alpha * p[c];
                r[c] -= alpha * ap[c];
                rn += g.cellAreaM2(c / nx) * r[c] * r[c];
            }
            rel2 = Math.sqrt(rn) / r0;
            if (rel2 <= 1e-8) break;
            double beta = rn / rz;
            rz = rn;
            for (int c = 0; c < n2; c++) {
                if (comp[c] < 0) continue;
                p[c] = r[c] + beta * p[c];
            }
        }
        LAST_2D_ITER = it2;
        LAST_2D_REL = rel2;
        return phi;
    }

    public static double[] solvePoisson(OceanGrid g, OceanState st, double[] div,
                                        double mean, int maxIter) {
        return solvePoissonSeeded(g, st, div, mean, maxIter, null);
    }

    /**
     * ★ 2026-11-11（混合求解器）：CG 可以**从给定的 phi0 出发**。
     * <p>为什么要它：MG 500 cycle 只要 17 s 就能把残差压到 4e-7（水平模态大体对了），
     * 而纯 CG 要 5514 步 / 36 s 才收敛。先用 MG 给出 φ₀、再用 CG 抛光，应当既快又准。
     * <p>phi0 == null 时与旧行为**逐位相同**（r = b - A·0 = b）。
     */
    public static double[] solvePoissonSeeded(OceanGrid g, OceanState st, double[] div,
                                              double mean, int maxIter, double[] phi0) {
        int nx = g.nx, ny = g.ny, nz = g.nz, n = nx * ny * nz;
        boolean[] wet = wetMask(g);
        int[] comp = new int[n];
        int nc = labelComponents(g, wet, comp);
        LAST_COMPONENTS = nc;

        // 每个连通分量的体积加权均值（Neumann 相容性）
        double[] cSum = new double[Math.max(1, nc)];
        double[] cVol = new double[Math.max(1, nc)];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    cSum[comp[qq]] += div[qq] * g.dz[k];
                    cVol[comp[qq]] += g.dz[k];
                }
            }
        double[] cMean = new double[Math.max(1, nc)];
        for (int c = 0; c < nc; c++) cMean[c] = cVol[c] > 0 ? cSum[c] / cVol[c] : 0.0;

        double[] phi = new double[n], r = new double[n], z = new double[n];
        double[] p = new double[n], ap = new double[n];
        double r0 = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    r[qq] = -(div[qq] - cMean[comp[qq]]);
                    r0 += r[qq] * r[qq] * g.dz[k];
                }
            }
        r0 = Math.sqrt(r0);
        // ★ 2026-11-11：给定初值时，残差要减去 A·phi0（A = -∇²，与 applyL 同源）。
        if (phi0 != null && r0 > 0.0) {
            System.arraycopy(phi0, 0, phi, 0, n);
            applyL(g, wet, phi, ap);
            r0 = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[j * nx + i];
                    for (int k = 0; k < wl; k++) {
                        int qq = q(g, i, j, k);
                        r[qq] -= ap[qq];
                        r0 += r[qq] * r[qq] * g.dz[k];
                    }
                }
            r0 = Math.sqrt(r0);
        }
        boolean dbg = System.getProperty("eoh.projdebug") != null;
        if (dbg) {
            int[] csize = new int[Math.max(1, nc)];
            double[] csum = new double[Math.max(1, nc)];
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[j * nx + i];
                    for (int k = 0; k < wl; k++) {
                        int qq = q(g, i, j, k);
                        csize[comp[qq]]++;
                        csum[comp[qq]] += r[qq] * g.dz[k];
                    }
                }
            for (int c = 0; c < nc; c++)
                System.out.println("DBG comp=" + c + " n=" + csize[c] + " sumR=" + csum[c]);
        }
        if (r0 <= 0.0) {
            LAST_CG_ITER = 0;
            LAST_RES = 0.0;
            LAST_CONVERGED = true;
            return phi;
        }

        precondition(g, wet, r, z);
        double rz = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    p[qq] = z[qq];
                    rz += r[qq] * z[qq] * g.dz[k];
                }
            }

        boolean converged = false;
        boolean budgetHit = false;
        final long tProj = System.currentTimeMillis();
        double rn = r0;
        int it = 0;
        for (; it < maxIter; it++) {
            if (PROJ_BUDGET_MS > 0L && (it & 31) == 0
                    && System.currentTimeMillis() - tProj > PROJ_BUDGET_MS) {
                budgetHit = true;
                break;
            }
            applyL(g, wet, p, ap);
            double pap = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[j * nx + i];
                    for (int k = 0; k < wl; k++) {
                        int qq = q(g, i, j, k);
                        pap += p[qq] * ap[qq] * g.dz[k];
                    }
                }
            if (Math.abs(pap) < 1e-300) break;
            double alpha = rz / pap;
            rn = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[j * nx + i];
                    for (int k = 0; k < wl; k++) {
                        int qq = q(g, i, j, k);
                        phi[qq] += alpha * p[qq];
                        r[qq] -= alpha * ap[qq];
                        rn += r[qq] * r[qq] * g.dz[k];
                    }
                }
            rn = Math.sqrt(rn);
            LAST_RES = rn;
            if (dbg && it < 5) System.out.println("DBG it=" + it + " rz=" + rz + " pap=" + pap
                    + " alpha=" + alpha + " rel=" + (rn / r0));
            if (dbg && (it % 500 == 0)) System.out.println("DBG cg it=" + it + " rel=" + (rn / r0));
            if (rn <= CG_TOL * r0) { converged = true; break; }
            precondition(g, wet, r, z);
            double rzNew = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[j * nx + i];
                    for (int k = 0; k < wl; k++) {
                        int qq = q(g, i, j, k);
                        rzNew += r[qq] * z[qq] * g.dz[k];
                    }
                }
            double beta = (Math.abs(rz) < 1e-300) ? 0.0 : rzNew / rz;
            rz = rzNew;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[j * nx + i];
                    for (int k = 0; k < wl; k++) {
                        int qq = q(g, i, j, k);
                        p[qq] = z[qq] + beta * p[qq];
                    }
                }
        }
        LAST_CG_ITER = it;
        LAST_CONVERGED = converged;
        LAST_BUDGET_HIT = budgetHit;
        if (budgetHit) {
            System.out.println("WARN PROJ_BUDGET it=" + it + " ms="
                    + (System.currentTimeMillis() - tProj) + " res=" + LAST_RES + " r0=" + r0);
        } else if (!converged) {
            System.out.println("WARN PROJ_NOT_CONVERGED it=" + it
                    + " res2=" + LAST_RES + " r0=" + r0);
        }
        if (PROJ_VERBOSE) {
            System.out.println("PROJ it=" + it + " conv=" + converged + " budget=" + budgetHit
                    + " ms=" + (System.currentTimeMillis() - tProj) + " res=" + LAST_RES);
        }
        return phi;
    }

    // ------------------------------------------------------------------
    // 投影入口
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 水平多重网格（3D 算子；只粗化 i/j，z 保持）
    // ------------------------------------------------------------------

    static final class LV {
        final int nx, ny, nz;
        final double dx, dy;
        final double[] dz;
        final boolean[] wet;
        double[] phi, rhs, res;

        LV(int nx, int ny, int nz, double dx, double dy, double[] dz, boolean[] wet) {
            this.nx = nx; this.ny = ny; this.nz = nz;
            this.dx = dx; this.dy = dy; this.dz = dz; this.wet = wet;
            int n = nx * ny * nz;
            phi = new double[n]; rhs = new double[n]; res = new double[n];
        }

        int idx(int i, int j, int k) { return (k * ny + j) * nx + i; }

        boolean w(int i, int j, int k) {
            if (j < 0 || j >= ny || k < 0 || k >= nz) return false;
            int ii = i % nx;
            if (ii < 0) ii += nx;
            return wet[(k * ny + j) * nx + ii];
        }
    }

    static LV[] buildLevels(OceanGrid g, boolean[] wetFine) {
        java.util.ArrayList<LV> list = new java.util.ArrayList<>();
        list.add(new LV(g.nx, g.ny, g.nz, g.dx, g.dy, g.dz, wetFine));
        while (true) {
            LV cur = list.get(list.size() - 1);
            if (cur.nx <= 18 || cur.ny <= 9) break;
            int cnx = (cur.nx + 1) / 2, cny = (cur.ny + 1) / 2;
            boolean[] cw = new boolean[cnx * cny * cur.nz];
            for (int ck = 0; ck < cur.nz; ck++)
                for (int cj = 0; cj < cny; cj++)
                    for (int ci = 0; ci < cnx; ci++) {
                        int nWet = 0, nCh = 0;
                        for (int dj = 0; dj < 2; dj++)
                            for (int di = 0; di < 2; di++) {
                                int fi = 2 * ci + di, fj = 2 * cj + dj;
                                if (fi < cur.nx && fj < cur.ny) {
                                    nCh++;
                                    if (cur.w(fi, fj, ck)) nWet++;
                                }
                            }
                        boolean any = nWet > 0;
                        cw[(ck * cny + cj) * cnx + ci] =
                                MG_COARSE_MASK_ALL ? (nCh > 0 && nWet == nCh) : any;
                    }
            list.add(new LV(cnx, cny, cur.nz, cur.dx * 2.0, cur.dy * 2.0, cur.dz, cw));
        }
        return list.toArray(new LV[0]);
    }

    static double applyLV(LV L, double[] p, int i, int j, int k) {
        int q = L.idx(i, j, k);
        double c = p[q];
        int iE = (i + 1 == L.nx) ? 0 : i + 1;
        int iW = (i == 0) ? L.nx - 1 : i - 1;
        double pe = L.w(iE, j, k) ? p[L.idx(iE, j, k)] : c;
        double pw = L.w(iW, j, k) ? p[L.idx(iW, j, k)] : c;
        double pn = L.w(i, j + 1, k) ? p[L.idx(i, j + 1, k)] : c;
        double ps = L.w(i, j - 1, k) ? p[L.idx(i, j - 1, k)] : c;
        double pu = L.w(i, j, k - 1) ? p[L.idx(i, j, k - 1)] : c;
        double pd = L.w(i, j, k + 1) ? p[L.idx(i, j, k + 1)] : c;
        double dz = L.dz[k];
        double dzu = (k > 0) ? 0.5 * (L.dz[k - 1] + dz) : dz;
        double dzd = (k + 1 < L.nz) ? 0.5 * (dz + L.dz[k + 1]) : dz;
        double vert = ((pu - c) / dzu - (c - pd) / dzd) / dz;
        return -((pe + pw - 2.0 * c) / (L.dx * L.dx)
                + (pn + ps - 2.0 * c) / (L.dy * L.dy) + vert);
    }

    /**
     * 垂直线 Thomas 平滑器（每个 i,j 列解一条三对角）。
     *
     * <p>水平对角进三对角、水平非对角进 RHS；垂直 Neumann 的头尾不加鬼项。
     * 这样垂直硬方向被精确解，水平软方向交给 MG 粗化。
     */
    static void gs(LV L, int sweeps) {
        double ax = 1.0 / (L.dx * L.dx), ay = 1.0 / (L.dy * L.dy);
        double[] bb = new double[L.nz], aa = new double[L.nz], cc = new double[L.nz];
        double[] cp = new double[L.nz], dp = new double[L.nz], dd = new double[L.nz], xx = new double[L.nz];
        for (int s = 0; s < sweeps; s++)
            for (int j = 0; j < L.ny; j++)
                for (int i = 0; i < L.nx; i++) {
                    int lo = -1, hi = -1;
                    for (int k = 0; k < L.nz; k++)
                        if (L.w(i, j, k)) { if (lo < 0) lo = k; hi = k; }
                    if (lo < 0) continue;
                    int iE = (i + 1 == L.nx) ? 0 : i + 1;
                    int iW = (i == 0) ? L.nx - 1 : i - 1;
                    for (int k = lo; k <= hi; k++) {
                        double dh = 0.0, oh = 0.0;
                        if (L.w(iE, j, k)) { dh += ax; oh -= ax * L.phi[L.idx(iE, j, k)]; }
                        if (L.w(iW, j, k)) { dh += ax; oh -= ax * L.phi[L.idx(iW, j, k)]; }
                        if (L.w(i, j + 1, k)) { dh += ay; oh -= ay * L.phi[L.idx(i, j + 1, k)]; }
                        if (L.w(i, j - 1, k)) { dh += ay; oh -= ay * L.phi[L.idx(i, j - 1, k)]; }
                        double dz = L.dz[k];
                        double dzu = (k > lo) ? 0.5 * (L.dz[k - 1] + dz) : dz;
                        double dzd = (k < hi) ? 0.5 * (dz + L.dz[k + 1]) : dz;
                        bb[k] = (1.0 / dzu + 1.0 / dzd) / dz + dh;
                        if (k == lo) bb[k] -= 1.0 / (dzu * dz);
                        if (k == hi) bb[k] -= 1.0 / (dzd * dz);
                        aa[k] = (k > lo) ? -1.0 / (dzu * dz) : 0.0;
                        cc[k] = (k < hi) ? -1.0 / (dzd * dz) : 0.0;
                        dd[k] = L.rhs[L.idx(i, j, k)] - oh;
                    }
                    // 正则化：纯 Neumann 列的三对角在极点/单列时奇异（最后一行 den≈0 ⟹ NaN）。
                    // 1e-12 相对于垂直系数（~1e-4）可忽略，只去掉零空间除零。
                    for (int k = lo; k <= hi; k++) bb[k] += 1.0e-12;
                    cp[lo] = cc[lo] / bb[lo];
                    for (int k = lo + 1; k <= hi; k++) {
                        double den = bb[k] - aa[k] * cp[k - 1];
                        cp[k] = cc[k] / den;
                    }
                    dp[lo] = dd[lo] / bb[lo];
                    for (int k = lo + 1; k <= hi; k++) {
                        double den = bb[k] - aa[k] * cp[k - 1];
                        dp[k] = (dd[k] - aa[k] * dp[k - 1]) / den;
                    }
                    xx[hi] = dp[hi];
                    for (int k = hi - 1; k >= lo; k--) xx[k] = dp[k] - cp[k] * xx[k + 1];
                    // 2026-11-11 ROOT-CAUSE FIX (-Deoh.gsmean=true): the per-column vertical
                    // system is pure Neumann (singular, null space = constants). The 1e-12
                    // regularisation makes its fixed point satisfy (A + 1e-12 I) phi = rhs, so the
                    // residual under A is pinned at 1e-12*||phi|| -- measured 4.6206656763E-7 vs
                    // 1e-12*462066.5711 = 4.620665711E-7 (7 digits). Pinning the column mean to
                    // zero removes that drift without changing A.
                    if (Boolean.getBoolean("eoh.gsmean")) {
                        double ms = 0.0, vs = 0.0;
                        for (int k = lo; k <= hi; k++) {
                            double w = L.dz[k];
                            ms += xx[k] * w; vs += w;
                        }
                        if (vs > 0.0) {
                            double mm = ms / vs;
                            for (int k = lo; k <= hi; k++) xx[k] -= mm;
                        }
                    }
                    for (int k = lo; k <= hi; k++) L.phi[L.idx(i, j, k)] = xx[k];
                }
    }

    static void residual(LV L) {
        for (int k = 0; k < L.nz; k++)
            for (int j = 0; j < L.ny; j++)
                for (int i = 0; i < L.nx; i++) {
                    if (!L.w(i, j, k)) continue;
                    int q = L.idx(i, j, k);
                    L.res[q] = L.rhs[q] - applyLV(L, L.phi, i, j, k);
                }
    }

    static double resNorm(LV L) {
        double s = 0.0;
        for (int k = 0; k < L.nz; k++)
            for (int j = 0; j < L.ny; j++)
                for (int i = 0; i < L.nx; i++) {
                    if (!L.w(i, j, k)) continue;
                    double r = L.res[L.idx(i, j, k)];
                    s += r * r * L.dz[k];
                }
        return Math.sqrt(s);
    }

    /** 2026-11-11: remove the true Neumann null space (one constant PER CONNECTED COMPONENT). */
    private static void removeComponentMean(OceanGrid g, boolean[] wet, int[] comp, int nc, double[] phi) {
        double[] s = new double[Math.max(1, nc)];
        double[] v = new double[Math.max(1, nc)];
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * g.nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    s[comp[qq]] += phi[qq] * g.dz[k];
                    v[comp[qq]] += g.dz[k];
                }
            }
        for (int c = 0; c < nc; c++) if (v[c] > 0) s[c] /= v[c];
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * g.nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    phi[qq] -= s[comp[qq]];
                }
            }
    }

    static void restrict(LV F, LV C) {
        java.util.Arrays.fill(C.rhs, 0.0);
        for (int ck = 0; ck < C.nz; ck++)
            for (int cj = 0; cj < C.ny; cj++)
                for (int ci = 0; ci < C.nx; ci++) {
                    if (!C.w(ci, cj, ck)) continue;
                    double sum = 0.0;
                    for (int dj = 0; dj < 2; dj++)
                        for (int di = 0; di < 2; di++) {
                            int fi = 2 * ci + di, fj = 2 * cj + dj;
                            if (fi < F.nx && fj < F.ny && F.w(fi, fj, ck))
                                sum += F.res[F.idx(fi, fj, ck)];
                        }
                    C.rhs[C.idx(ci, cj, ck)] = 0.25 * sum;
                }
    }

    static void prolongAdd(LV C, LV F) {
        final boolean bi = Boolean.getBoolean("eoh.biprol");
        for (int k = 0; k < F.nz; k++)
            for (int j = 0; j < F.ny; j++)
                for (int i = 0; i < F.nx; i++) {
                    if (!F.w(i, j, k)) continue;
                    if (!bi) {
                        F.phi[F.idx(i, j, k)] += C.phi[C.idx(i / 2, j / 2, k)];
                        continue;
                    }
                    // 2026-11-11: BILINEAR injection (controlled test -Deoh.biprol=true).
                    // 0th-order injection adds a piecewise-CONSTANT correction, which is exactly
                    // orthogonal to the "vertically uniform, horizontally smooth" near-null mode
                    // (ax/az ~ 3e-7) that the V-cycle fails to reduce.
                    int ci = i / 2, cj = j / 2;
                    int ciA = ((i & 1) == 0) ? ci - 1 : ci;
                    int ciB = ((i & 1) == 0) ? ci : ci + 1;
                    int cjA = ((j & 1) == 0) ? cj - 1 : cj;
                    int cjB = ((j & 1) == 0) ? cj : cj + 1;
                    // C.w() wraps i modulo nx, but C.idx() does NOT: clamp first or the
                    // bilinear stencil reads the wrong cell / throws (hit 2026-11-11).
                    if (ciA < 0) ciA += C.nx;
                    if (ciB >= C.nx) ciB -= C.nx;
                    if (!C.w(ciB, cj, k)) ciB = ci;
                    if (!C.w(ciA, cj, k)) ciA = ci;
                    if (!C.w(ci, cjB, k)) cjB = cj;
                    if (!C.w(ci, cjA, k)) cjA = cj;
                    double v =
                        0.25 * (C.phi[C.idx(ciA, cjA, k)] + C.phi[C.idx(ciB, cjA, k)]
                              + C.phi[C.idx(ciA, cjB, k)] + C.phi[C.idx(ciB, cjB, k)]);
                    F.phi[F.idx(i, j, k)] += v;
                }
    }

    static void vcycle(LV[] L, int l) {
        LV A = L[l];
        // 2026-11-11 controlled test (-Deoh.mgnocoarse=true): pure smoother, NO coarse correction.
        // Decides whether the coarse-grid correction helps or actively hurts (phi grows 15%/cycle
        // while the residual stalls, so the correction lands in the operator's near-null space).
        if (l == 0 && Boolean.getBoolean("eoh.mgnocoarse")) { gs(A, 200); return; }
        // 2026-11-11: coarsest-level sweep count made configurable (default 80 = historical).
        // Suspect #3 for the MG stall: on the coarsest grid gs() only relaxes VERTICAL lines,
        // so the remaining horizontal error is never solved there -> the V-cycle correction is
        // wrong and the fine-grid residual plateaus (measured 4.007974070799588E-7 at
        // 200/500/1000/2000 cycles, bit-identical).
        if (l == L.length - 1) { gs(A, MG_COARSE_SWEEPS); return; }
        gs(A, 2);
        residual(A);
        LV C = L[l + 1];
        java.util.Arrays.fill(C.phi, 0.0);
        restrict(A, C);
        vcycle(L, l + 1);
        prolongAdd(C, A);
        gs(A, 2);
    }

    static double[] solveMG(OceanGrid g, double[] div, int maxIter) {
        int n = g.nx * g.ny * g.nz;
        boolean[] wet = wetMask(g);
        int[] comp = new int[n];
        int nc = labelComponents(g, wet, comp);
        LAST_COMPONENTS = nc;
        double[] csum = new double[Math.max(1, nc)];
        double[] cvol = new double[Math.max(1, nc)];
        for (int k = 0; k < g.nz; k++)
            for (int j = 0; j < g.ny; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j, k)) continue;
                    int q = q(g, i, j, k);
                    csum[comp[q]] += div[q] * g.dz[k];
                    cvol[comp[q]] += g.dz[k];
                }
        double[] cmean = new double[Math.max(1, nc)];
        for (int c = 0; c < nc; c++) cmean[c] = cvol[c] > 0 ? csum[c] / cvol[c] : 0.0;
        double[] rhs = new double[n];
        for (int k = 0; k < g.nz; k++)
            for (int j = 0; j < g.ny; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j, k)) continue;
                    int q = q(g, i, j, k);
                    // A phi = -div'（A=-∇²）⟹ rhs 取负；旧 CG 版同样是 -(div-mean)。
                    // ★ P4 实验：k=0 的约束改成逐列淡水体积通量 fw/(rho*dz0) ⟹ SURF_W = fw/rho。
                    if (k == 0 && FW_SURF != null && j * g.nx + i < FW_SURF.length) {
                        double tgt = -FW_SURF[j * g.nx + i] / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                        rhs[q] = -(div[q] - tgt);
                    } else {
                        rhs[q] = -(div[q] - cmean[comp[q]]);
                    }
                }
        // 诊断：div/rhs 入口是否已 NaN（seed 0 的极点列）
        outer:
        for (int k = 0; k < g.nz; k++)
            for (int j = 0; j < g.ny; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j, k)) continue;
                    int qq = q(g, i, j, k);
                    if (!Double.isFinite(div[qq]) || !Double.isFinite(rhs[qq])) {
                        System.out.println("MG_DIV_NAN i=" + i + " j=" + j + " k=" + k
                                + " div=" + div[qq] + " rhs=" + rhs[qq]);
                        break outer;
                    }
                }
        LV[] L = buildLevels(g, wet);
        L[0].rhs = rhs;
        residual(L[0]);
        double r0 = resNorm(L[0]);
        if (r0 <= 0.0) {
            LAST_CG_ITER = 0; LAST_RES = 0.0; LAST_CONVERGED = true;
            return L[0].phi;
        }
        // ★ 2026-11-11：上限从硬编码 500 改成可配置（默认仍是 500 ⟹ 逐位不变）。
        //   实测 seed 0 生产配置每季都停在 500 cycle（WARN PROJ_MG_NOT_CONVERGED，
        //   res/r0 ≈ 3e-2），投影后 max|div| 只剩 4.6e-9，而门是 1e-9 ⟹ GATE_CONT 的
        //   FAIL 是"迭代器被截断"，不是物理。要给更多 cycle 由该字段控制。
        int maxCyc = Math.min(maxIter, MG_MAX_CYCLES);
        int cyc = 0;
        double rn = r0;
        for (; cyc < maxCyc; cyc++) {
            vcycle(L, 0);
            if (Boolean.getBoolean("eoh.gsmeancomp")) removeComponentMean(g, wet, comp, nc, L[0].phi);
            residual(L[0]);
            rn = resNorm(L[0]);
            // 2026-11-11 trace: is phi actually changing from cycle to cycle?
            if (Boolean.getBoolean("eoh.mgtrace") && cyc < 4) {
                double pn = 0.0;
                for (int j = 1; j < g.ny - 1; j++)
                    for (int i = 0; i < g.nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int wl = g.wetLayers[j * g.nx + i];
                        for (int k = 0; k < wl; k++) {
                            int qq = q(g, i, j, k);
                            pn += L[0].phi[qq] * L[0].phi[qq] * g.dz[k];
                        }
                    }
                System.out.println("MGTRACE cyc=" + cyc + " res=" + rn
                        + " phiNorm=" + Math.sqrt(pn) + " r0=" + r0);
            }
            if (rn <= CG_TOL * r0) break;
        }
        LAST_CG_ITER = cyc;
        LAST_RES = rn;
        LAST_CONVERGED = rn <= CG_TOL * r0;
        if (!LAST_CONVERGED) {
            System.out.println("WARN PROJ_MG_NOT_CONVERGED cycles=" + cyc
                    + " res=" + rn + " r0=" + r0);
        }
        return L[0].phi;
    }

    /** 从格心速度初始化面速度；投影后原地修改 uF/vF/wF。返回投影前 max|div|。 */

    // ==================================================================================
    // 2026-11-11: PROJECTION V2 -- continuity-integrated w + one 2D Poisson per surface.
    //
    // WHY (handoff 5-2b, 7 eliminations recorded in NDEEPBUDGET note 7.16): the 3D Poisson
    // operator is 3e6 times stiffer vertically than horizontally, so the multigrid cannot see
    // the horizontally-smooth modes and stalls at 4.0e-07 (and CG crawls). The physics does
    // NOT require a 3D Poisson: for a hydrostatic fluid the vertical velocity is DETERMINED by
    // continuity once the horizontal flow is fixed:
    //
    //     du/dx + dv/dy + dw/dz = 0   =>   w(top of k) = w(bottom of k) - hdiv(k)*dz(k)
    //
    // with w = 0 on the seabed. The ONLY remaining global constraint is that the
    // depth-integrated flow be non-divergent (rigid lid):
    //
    //     grad^2 phi = S/H,   S = sum_k hdiv(k)*dz(k),   (u,v) -= (dphi/dx, dphi/dy)
    //
    // which is a pure 2D problem on an isotropic grid (dx = dy = 277.8 km) => well conditioned.
    // No anisotropy, no multigrid, no iteration in the vertical.
    // ==================================================================================

    /** Master switch for the V2 projection. Default false => the historical path runs. */
    public static boolean PROJECT_V2 = Boolean.parseBoolean(
            System.getProperty("eoh.projv2", "true"));   // A/B hook: -Deoh.projv2=false
    /**
     * 2026-11-11 用户裁决【甲】：让顶层格的上界面携带**自由面垂直速度** w(eta)，使 3D 散度真正闭合。
     * 理由：rigid-lid 与"深度均匀校正"在变深度洋盆里数学上不相容（laplacian(phi)=S/H 的 Neumann
     * 相容性要求 Σ(S/H)=0，而只有 ΣS=0 恒成立）。剩下的那一项就是 d(eta)/dt——物理量，不是求解器误差。
     * 模型本来就有 SteadyFreeSurfaceSolver 在处理 eta；把它接进面速度才是自洽的。
     */
    public static boolean FREE_SURFACE_W = true;
    /** 每个 (i,j) 的自由面垂直速度 [m/s]，由 V2 投影按列精确给出。 */
    private static double[] SURF_W = null;
    /** Free-surface vertical velocity at (i,j) [m/s]; 0 when the free-surface option is off. */
    /** REP-L: rigid-lid tracer test -- when true, surfW() returns 0 everywhere. */
    public static boolean TRACER_RIGID_LID = false;
    public static double surfW(int i, int j, int nx) {
        if (TRACER_RIGID_LID) return 0.0;
        if (!FREE_SURFACE_W || SURF_W == null) return 0.0;
        return SURF_W[j * nx + i];
    }
    /** 2D CG iteration cap and reported figures for the V2 path. */
    public static int V2_MAX_ITER = 20000;
    public static int V2_ITER = 0;
    public static double V2_RES = 0.0;
    public static boolean V2_CONVERGED = false;

    private static void v2FaceFromCells(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    st.uF[qq] = g.isWet(g.eastOf(i), j, k) ? 0.5 * (st.u[qq] + st.u[q(g, i + 1, j, k)]) : 0.0;
                    st.vF[qq] = g.isWet(i, j + 1, k) ? 0.5 * (st.v[qq] + st.v[q(g, i, j + 1, k)]) : 0.0;
                }
            }
    }

    /** Test accessor (scratch): expose the projection's own divergence for isolated operator checks. */
    public static double v2HDivTest(OceanGrid g, OceanState st, int i, int j, int k) {
        return v2HDiv(g, st, i, j, k);
    }

    private static double v2HDiv(OceanGrid g, OceanState st, int i, int j, int k) {
        // 2026-12-08：统一到 div(..., DIV_H)（含「半周期才把极点面置零」的规则）。
        return div(g, st, i, j, k, DIV_H);
    }

    /**
     * V2 projection. Returns max|div| before the correction (same contract as {@link #project}).
     */
    /** REP-E20: L_cos p = -[(pE+pW-2p)/(dx^2 cos) + (cn(pN-p) - cs(p-pS))/(dy^2 cos)], p=0 at dry neighbours. */
    static void applyLcos(OceanGrid g, boolean[] wet2, double[] src, double[] dst, int nx, int ny, int n2) {
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!wet2[c]) { dst[c] = 0.0; continue; }
                int iE = g.eastOf(i), iW = g.westOf(i);
                double cc = src[c];
                double pe = wet2[j * nx + iE] ? src[j * nx + iE] : cc;
                double pw = wet2[j * nx + iW] ? src[j * nx + iW] : cc;
                double pn = wet2[(j + 1) * nx + i] ? src[(j + 1) * nx + i] : cc;
                double ps = wet2[(j - 1) * nx + i] ? src[(j - 1) * nx + i] : cc;
                // ★★ 2026-12-11（F-3f，条件数）：用与全仓其它地方一致的**极区下限 0.05**。
                //   原来这里是 1e-6 ⟹ 极区算子系数比赤道大 1e6 倍、矩阵元素跨 1e12 量级
                //   ⟹ Jacobi-PCG 要 ~1000 次迭代（实测 72×72 也要 679–749 次）。
                //   0.05 不是新常数：AdvectionDiffusionSolver/DeepBudget 等处的面积权用的就是它。
                double cj = Math.max(0.05, g.cosLat(j));
                // E21: operator must match v2HDiv EXACTLY, otherwise the correction cannot cancel
                // the divergence. 2026-12-08: the pole-face zeroing applies ONLY to the half-cycle
                // grid; on the guard-row window j=1 / ny-2 are the equator seam, not poles.
                double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
                double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
                if (!g.zSeam) {
                    if (j == ny - 2) cn = 0.0;
                    if (j == 1) cs = 0.0;
                }
                dst[c] = -((pe + pw - 2.0 * cc) / (g.dx * g.dx * cj)
                         + (cn * (pn - cc) - cs * (cc - ps)) / (g.dy * g.dy * cj));
            }
    }

    /**
     * IC(0) precond: solve (LLᵀ) z = r with the incomplete Cholesky factors of THIS operator.
     * <p>只使用 {@link #perLevelProject} 已经建好的那套系数（同一个离散算子），不引入任何外部数据。
     * <p>周期回卷边（x 的 i=0/nx-1、zSeam 的 j=1/ny-2）在 IC(0) 的定义里就是被丢弃的填充。
     */
    private static void icPrecond(OceanGrid g, boolean[] wetK, double[] icL,
                                  double[] tmp, double[] out, double[] r, int nx, int ny) {
        for (int j = 1; j < ny - 1; j++) {
            double cj = Math.max(0.05, g.cosLat(j));
            double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
            double cE = 1.0 / (g.dx * g.dx * cj);
            double cS = cs / (g.dy * g.dy * cj);
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!wetK[c]) { tmp[c] = 0.0; continue; }
                double v = r[c];
                int iW = (i == 0) ? -1 : i - 1;
                if (iW >= 0 && wetK[j * nx + iW] && icL[j * nx + iW] > 0.0)
                    v -= (cE / icL[j * nx + iW]) * tmp[j * nx + iW];
                if (j > 1 && wetK[(j - 1) * nx + i] && icL[(j - 1) * nx + i] > 0.0)
                    v -= (cS / icL[(j - 1) * nx + i]) * tmp[(j - 1) * nx + i];
                tmp[c] = v / icL[c];
            }
        }
        for (int j = ny - 2; j >= 1; j--) {
            double cj = Math.max(0.05, g.cosLat(j));
            double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
            double cE = 1.0 / (g.dx * g.dx * cj);
            double cN = cn / (g.dy * g.dy * cj);
            for (int i = nx - 1; i >= 0; i--) {
                int c = j * nx + i;
                if (!wetK[c]) { out[c] = 0.0; continue; }
                double v = tmp[c];
                int iE = (i == nx - 1) ? -1 : i + 1;
                if (iE >= 0 && wetK[j * nx + iE])
                    v -= (cE / icL[c]) * out[j * nx + iE];
                if (j < ny - 2 && wetK[(j + 1) * nx + i])
                    v -= (cN / icL[c]) * out[(j + 1) * nx + i];
                out[c] = v / icL[c];
            }
        }
    }

    /** E42: per-level 2D projection. REP_PCG proved maxDiv goes 2.1e-6 -> 1.7e-18 on this grid
     *  with a Jacobi-preconditioned CG in the area metric. Each level is solved on its own mask,
     *  so the depth-uniform limitation of the column formulation disappears. */
    /**
     * ★ 2026-12-08（诊断臂，默认关）：逐层打印 CG 迭代数/收敛标志/修正后的层内最大散度。
     * <p>用途：定位「perLevelProject 之后仍有 div=44」是哪一层、是不是没收敛。
     * <p>只打印，不参与计算；生产保持 false。
     */
    public static boolean PERLEVEL_DIAG = Boolean.getBoolean("eoh.perlevel_diag");
    /** F-3f 临时仪器计数。 */
    private static int F3_K = 0;

    static void perLevelProject(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny, n2 = nx * ny;
        double[] lapIn = new double[n2], lapOut = new double[n2];
        double[] div = new double[n2], phi = new double[n2], rr = new double[n2];
        double[] zz = new double[n2], pp = new double[n2], ap = new double[n2], diag = new double[n2];
        boolean[] wetK = new boolean[n2];
        boolean firstLevel = true;
        for (int k = 0; k < g.nz; k++) {
            boolean any = false;
            java.util.Arrays.fill(wetK, false);
            // ★★ 2026-12-11（F-3f，收敛加速）：**不再每层把 phi 清零**。
            //   相邻层的散度场高度相关 ⟹ 用上一层的解当初值，迭代数通常降一个量级。
            //   初值为 0 只对第 0 层成立（phi 初始全 0），之后沿用。纯数值加速，不改结果。
            if (k == 0) java.util.Arrays.fill(phi, 0.0);
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j, k)) { wetK[j * nx + i] = true; any = true; }
            if (!any) continue;
            for (int j = 1; j < ny - 1; j++) {
                // ★★ 2026-12-11（F-3f，条件数）：用与全仓其它地方一致的**极区下限 0.05**。
                //   原来这里是 1e-6 ⟹ 极区算子系数比赤道大 1e6 倍、矩阵元素跨 1e12 量级
                //   ⟹ Jacobi-PCG 要 ~1000 次迭代（实测 72×72 也要 679–749 次）。
                //   0.05 不是新常数：AdvectionDiffusionSolver/DeepBudget 等处的面积权用的就是它。
                double cj = Math.max(0.05, g.cosLat(j));
                double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
                double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
                double cx = 1.0 / (g.dx * g.dx * cj);
                double cyN = cn / (g.dy * g.dy * cj);
                double cyS = cs / (g.dy * g.dy * cj);
                for (int i = 0; i < nx; i++) {
                    int c = j * nx + i;
                    if (!wetK[c]) continue;
                    div[c] = div(g, st, i, j, k, DIV_H);   // 2026-12-08: 统一实现
                    diag[c] = 2.0 * cx + cyN + cyS;
                }
            }
            // ★ 2026-12-08（Neumann 相容性）：**按连通块去均值**再解。
            //   闭合块上 lap(phi)=div 有解的必要条件是每块 Σ(area*div)=0；不去均值 ⟹ RHS 不相容
            //   ⟹ CG 发散（实测 k=6 的残差从 2.5e17 涨到 3.8e19，div 残留 1.2e-2）。
            //   与 projectV2 里 comp2/cmean 的处理同源。
            int nComp = 0;
            int[] comp = new int[n2];
            java.util.Arrays.fill(comp, -1);
            int[] stackL = new int[n2];
            for (int c0 = 0; c0 < n2; c0++) {
                if (!wetK[c0] || comp[c0] >= 0) continue;
                int top = 0; stackL[top++] = c0; comp[c0] = nComp;
                while (top > 0) {
                    int cc = stackL[--top];
                    int jj = cc / nx, ii = cc % nx;
                    for (int dd = 0; dd < 4; dd++) {
                        int i2 = ii + (dd == 0 ? 1 : dd == 1 ? -1 : 0);
                        int j2 = jj + (dd == 2 ? 1 : dd == 3 ? -1 : 0);
                        if (g.zSeam) { if (j2 < 1) j2 = ny - 2; else if (j2 > ny - 2) j2 = 1; }
                        else if (j2 < 1 || j2 > ny - 2) continue;
                        int iw = ((i2 % nx) + nx) % nx;
                        int c2 = j2 * nx + iw;
                        if (!wetK[c2] || comp[c2] >= 0) continue;
                        comp[c2] = nComp; stackL[top++] = c2;
                    }
                }
                nComp++;
            }
            double[] csumD = new double[Math.max(1, nComp)];
            double[] careaD = new double[Math.max(1, nComp)];
            for (int c = 0; c < n2; c++) {
                if (!wetK[c]) continue;
                double ar = g.cellAreaM2(c / nx);
                csumD[comp[c]] += ar * div[c];
                careaD[comp[c]] += ar;
            }
            // ★ F-3f：k=0 的淡水约束也要按块去均值（见下面的用点）。
            double[] csumT = new double[Math.max(1, nComp)];
            if (k == 0 && FW_SURF != null) {
                for (int c = 0; c < n2; c++) {
                    if (!wetK[c] || c >= FW_SURF.length) continue;
                    csumT[comp[c]] += g.cellAreaM2(c / nx) * (-FW_SURF[c] / (AdvectionDiffusionSolver.RHO0 * g.dz[0]));
                }
            }
            for (int c = 0; c < n2; c++) {
                if (!wetK[c]) continue;
                double mean = careaD[comp[c]] > 0.0 ? csumD[comp[c]] / careaD[comp[c]] : 0.0;
                // ★ P4 实验：k=0 用逐列淡水体积通量作为散度约束（其余层仍用均值）。
                //
                // ★★ 2026-12-11（F-3f，A0-②）：**还必须按连通块去均值**。
                //   Neumann 问题 lap(phi)=rhs 在每个封闭块上可解的必要条件是 Σ(area·rhs)=0。
                //   逐列淡水 tgt 的块内面积平均通常 **不为零**（海洋盆地上空有净 E−P），
                //   于是右端不相容 ⟹ CG 发散（实测 k=0：rz 从 3.3e9 涨到 5.3e24，4000 次用满）。
                //   去掉块均值 = 让"净增减"由自由面/回流水承担，只保留**空间分布**（降水落在哪）。
                //   这不是调参：水量在块内必须守恒，A0-⑥-6。
                if (k == 0 && FW_SURF != null && c < FW_SURF.length) {
                    double tgt = -FW_SURF[c] / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                    double tgtMean = careaD[comp[c]] > 0.0 ? csumT[comp[c]] / careaD[comp[c]] : 0.0;
                    rr[c] = -(div[c] - (tgt - tgtMean));
                } else {
                    rr[c] = -(div[c] - mean);
                }
                zz[c] = rr[c] / diag[c];
                pp[c] = zz[c];
            }
            // ★★ 2026-12-11（F-3f，A0-②）：**对最终 RHS 整体做块内去均值**。
            //   Neumann 问题可解的充要条件是每块 Σ(area·rhs)=0。上面虽然分别去过 div 与 tgt 的均值，
            //   但两者相减后的**和**仍可能非零（截断/权重口径差），迭代几百步后就被放大成发散
            //   （实测：前 6 步 rz 3.3e9→1.6e8 稳定下降，之后翻到 6.6e20）。
            //   这一步把相容性**精确**做到机器精度，是标准做法，不是调参。
            {
                double[] sR = new double[Math.max(1, nComp)];
                double[] aR = new double[Math.max(1, nComp)];
                for (int c = 0; c < n2; c++) {
                    if (!wetK[c]) continue;
                    double ar = g.cellAreaM2(c / nx);
                    sR[comp[c]] += ar * rr[c];
                    aR[comp[c]] += ar;
                }
                for (int c = 0; c < n2; c++) {
                    if (!wetK[c]) continue;
                    if (aR[comp[c]] > 0.0) rr[c] -= sR[comp[c]] / aR[comp[c]];
                    zz[c] = rr[c] / diag[c];
                    pp[c] = zz[c];
                }
            }
            // ★★ 2026-12-11（F-3f）：初值非零时，残差必须是**真实残差** r = rhs − L(φ0)。
            if (!firstLevel) {
                for (int j = 1; j < ny - 1; j++) {
                    // ★★ 2026-12-11（F-3f，条件数）：用与全仓其它地方一致的**极区下限 0.05**。
                //   原来这里是 1e-6 ⟹ 极区算子系数比赤道大 1e6 倍、矩阵元素跨 1e12 量级
                //   ⟹ Jacobi-PCG 要 ~1000 次迭代（实测 72×72 也要 679–749 次）。
                //   0.05 不是新常数：AdvectionDiffusionSolver/DeepBudget 等处的面积权用的就是它。
                double cj = Math.max(0.05, g.cosLat(j));
                    double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
                    double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
                    for (int i = 0; i < nx; i++) {
                        int c = j * nx + i;
                        if (!wetK[c]) continue;
                        int iE = g.eastOf(i), iW = g.westOf(i);
                        int jN = (g.zSeam && j == ny - 2) ? 1 : j + 1;
                        int jS = (g.zSeam && j == 1) ? ny - 2 : j - 1;
                        double pc = phi[c];
                        double pe = wetK[j * nx + iE] ? phi[j * nx + iE] : pc;
                        double pw = wetK[j * nx + iW] ? phi[j * nx + iW] : pc;
                        double pn = wetK[jN * nx + i] ? phi[jN * nx + i] : pc;
                        double ps = wetK[jS * nx + i] ? phi[jS * nx + i] : pc;
                        double lphi = -((pe + pw - 2.0 * pc) / (g.dx * g.dx * cj)
                                      + (cn * (pn - pc) - cs * (pc - ps)) / (g.dy * g.dy * cj));
                        rr[c] -= lphi;
                        zz[c] = rr[c] / diag[c];
                        pp[c] = zz[c];
                    }
                }
            }
            // ★ 2026-12-11（F-3f）：IC(0) 试过并回滚 —— 实测比 Jacobi 更慢（2576 vs 679 次）。
            //   原因：干格邻居使算子对角小于 diag[]（零通量方向不贡献），周期回卷边又被 IC(0)
            //   丢弃 ⟹ 因子与真实算子不匹配。要做得对，必须按"有效邻居"建对角。
            //   这里回到 Jacobi（已验证：679 次、217 s/季），速度问题另立专项。
            double[] icL = null;
            if (false) {
                for (int j = 1; j < ny - 1; j++) {
                    double cj = Math.max(0.05, g.cosLat(j));
                    double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
                    double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
                    double cE = 1.0 / (g.dx * g.dx * cj);
                    double cS = cs / (g.dy * g.dy * cj);
                    for (int i = 0; i < nx; i++) {
                        int c = j * nx + i;
                        if (!wetK[c]) continue;
                        double d = diag[c];
                        int iW = (i == 0) ? -1 : i - 1;   // 周期回卷边：IC(0) 按定义丢弃该填充
                        if (iW >= 0 && wetK[j * nx + iW] && icL[j * nx + iW] > 0.0) {
                            double t = cE / icL[j * nx + iW];
                            d -= t * t;
                        }
                        // 南邻：zSeam 时 j=1 的南邻是 ny-2（在排序中**之后**）⟹ IC(0) 按定义丢弃该填充。
                        if (j > 1 && wetK[(j - 1) * nx + i] && icL[(j - 1) * nx + i] > 0.0) {
                            double t = cS / icL[(j - 1) * nx + i];
                            d -= t * t;
                        }
                        icL[c] = Math.sqrt(Math.max(d, 1.0e-30 * Math.max(diag[c], 1.0e-30)));
                    }
                }
            }
            for (int c = 0; c < n2; c++) if (wetK[c]) { zz[c] = rr[c] / diag[c]; pp[c] = zz[c]; }
            double rz = 0.0;
            for (int c = 0; c < n2; c++) if (wetK[c]) rz += g.cellAreaM2(c / nx) * rr[c] * zz[c];
            double rz0 = rz;
            if (Boolean.getBoolean("f3.utrace") && F3_K < 3) {
                // ★ F-3f 临时仪器：CG 之前的实际输入（rz0 为什么是 3.3e9）。
                F3_K++;
                double mU = 0.0, mD = 0.0, mDiag = 0.0, mZ = 0.0;
                for (int c = 0; c < n2; c++) {
                    if (!wetK[c]) continue;
                    int ii = c % nx, jj = c / nx;
                    mU = Math.max(mU, Math.abs(st.uF[st.idx(ii, jj, k)]));
                    mD = Math.max(mD, Math.abs(div[c]));
                    mDiag = Math.max(mDiag, Math.abs(diag[c]));
                    mZ = Math.max(mZ, Math.abs(zz[c]));
                }
                System.out.println(String.format(java.util.Locale.ROOT,
                        "F3CGIN k=%d max|uF|=%.4e max|div|=%.4e max|diag|=%.4e max|zz|=%.4e rz0=%.3e",
                        k, mU, mD, mDiag, mZ, rz0));
            }
            int it = 0;
            boolean conv = false;
            // ★ 2026-12-08（guard-row 窗口）：层内泊松必须**跨接缝周期**，否则 j=1 / ny-2 是假墙，
            //   域封闭而 Σdiv≠0 ⟹ 方程不相容 ⟹ CG 永远不收敛（实测：每层 4000 次用满、conv=false，
            //   k=4 残留 div=44.27）。半周期网格（zSeam=false）保持原来的墙 ⟹ 逐位不变。
            final boolean wrapJ = g.zSeam;
            // ★★ 2026-12-11（F-3f）：**双精度分辨极限**。若 RHS 本身已在 1e-14 量级
            //   （散度门是 1e-9，比它宽 5 个数量级），这层已经无散，再迭代只是在解舍入噪声
            //   —— 实测 rz0=3.9e-18 时 CG 会把残差"解"到 6e-8 并永不收敛。
            //   这是数值底线，不是物理容差。
            double rrMax = 0.0;
            for (int c = 0; c < n2; c++) if (wetK[c]) rrMax = Math.max(rrMax, Math.abs(rr[c]));
            if (rrMax <= 1.0e-14) { conv = true; }
            for (; it < 4000 && !conv; it++) {
                // ap = -laplacian(p)
                for (int j = 1; j < ny - 1; j++) {
                    // ★★ 2026-12-11（F-3f，条件数）：用与全仓其它地方一致的**极区下限 0.05**。
                //   原来这里是 1e-6 ⟹ 极区算子系数比赤道大 1e6 倍、矩阵元素跨 1e12 量级
                //   ⟹ Jacobi-PCG 要 ~1000 次迭代（实测 72×72 也要 679–749 次）。
                //   0.05 不是新常数：AdvectionDiffusionSolver/DeepBudget 等处的面积权用的就是它。
                double cj = Math.max(0.05, g.cosLat(j));
                    double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
                    double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
                    for (int i = 0; i < nx; i++) {
                        int c = j * nx + i;
                        if (!wetK[c]) { ap[c] = 0.0; continue; }
                        int iE = g.eastOf(i), iW = g.westOf(i);
                        int jN = (wrapJ && j == ny - 2) ? 1 : j + 1;
                        int jS = (wrapJ && j == 1) ? ny - 2 : j - 1;
                        double pc = pp[c];
                        double pe = wetK[j * nx + iE] ? pp[j * nx + iE] : pc;
                        double pw = wetK[j * nx + iW] ? pp[j * nx + iW] : pc;
                        double pn = wetK[jN * nx + i] ? pp[jN * nx + i] : pc;
                        double ps = wetK[jS * nx + i] ? pp[jS * nx + i] : pc;
                        ap[c] = -((pe + pw - 2.0 * pc) / (g.dx * g.dx * cj)
                                + (cn * (pn - pc) - cs * (pc - ps)) / (g.dy * g.dy * cj));
                    }
                }
                double pap = 0.0;
                for (int c = 0; c < n2; c++) if (wetK[c]) pap += g.cellAreaM2(c / nx) * pp[c] * ap[c];
                if (Math.abs(pap) < 1.0e-300) break;
                double alpha = rz / pap;
                if (Boolean.getBoolean("f3.utrace") && k == 0 && it < 6) {
                    System.out.println(String.format(java.util.Locale.ROOT,
                            "F3CG it=%d rz=%.4e pap=%.4e alpha=%.4e", it, rz, pap, alpha));
                }
                double rn2 = 0.0;
                for (int c = 0; c < n2; c++) if (wetK[c]) {
                    phi[c] += alpha * pp[c];
                    rr[c] -= alpha * ap[c];
                    zz[c] = rr[c] / diag[c];
                    rn2 += g.cellAreaM2(c / nx) * rr[c] * zz[c];
                }
                // ★★ 2026-12-11（F-3f，收敛速度）：容差按**物理口径**给，不是按"越紧越好"。
                //   实测：解到 rz/rz0=1e-22（残差 1e-11 相对）要 ~1000 次迭代，而投影后的
                //   divAfterMax 仍是 1.7e-8（比 1e-9 的门宽 17 倍）—— 差距来自离散误差，
                //   不是 φ 没解够。再往下解只是浪费 CPU（每层 1000 次 × 15 层 × 每季多次投影）。
                //   1e-12（残差 1e-6 相对）已经远低于离散误差，属于"解到不需要再解"。
                if (Math.abs(rn2) <= 1.0e-12 * Math.abs(rz0)) { conv = true; break; }
                double beta = rn2 / rz;
                rz = rn2;
                for (int c = 0; c < n2; c++) if (wetK[c]) pp[c] = zz[c] + beta * pp[c];
            }
            // ★★ 2026-12-11（F-3e，A0-①）：CG 没收敛就**不许**把 φ 交出去。
            //   旧行为：跑满 4000 次照样 apply ⟹ 交出一个巨大的无散速度场
            //   （实测 max|uF|=2.1e6 m/s，而散度 1e-16 —— 散度检查完全看不见）。
            //   ※ rz0==0 是"该层本来就无散、无事可做"（CG 在第一次 |pap|<1e-300 就 break，
            //     conv 保持 false）—— 这是**收敛**，不是失败。只有"有残差却没压下去"才算失败。
            if (!conv && rz0 != 0.0) {
                throw new IllegalStateException(String.format(java.util.Locale.ROOT,
                    "PERLEVEL_CG_NOT_CONVERGED k=%d it=%d rz=%.3e rz0=%.3e "
                    + "(-- 层内投影没解出来；不许把未收敛的 phi 交给下游)", k, it, rz, rz0));
            }
            // apply the correction at this level only, and only on faces whose two sides are wet
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    int c = j * nx + i;
                    if (!wetK[c]) continue;
                    int iE = g.eastOf(i);
                    int jNc = (wrapJ && j == ny - 2) ? 1 : j + 1;
                    double pe = wetK[j * nx + iE] ? phi[j * nx + iE] : phi[c];
                    double pn = wetK[jNc * nx + i] ? phi[jNc * nx + i] : phi[c];
                    if (g.isWet(iE, j, k)) st.uF[st.idx(i, j, k)] -= (pe - phi[c]) / g.dx;
                    if (g.isWet(i, j + 1, k)) st.vF[st.idx(i, j, k)] -= (pn - phi[c]) / g.dy;
                }
            firstLevel = false;
            if (PERLEVEL_DIAG) {
                // 2026-12-08：连通块数在 CG 之前已经算过（用于去均值），这里直接复用。
                double dmax = 0.0; int di = -1, dj = -1; int nWet = 0;
                for (int j = 1; j < ny - 1; j++) {
                    // ★★ 2026-12-11（F-3f，条件数）：用与全仓其它地方一致的**极区下限 0.05**。
                //   原来这里是 1e-6 ⟹ 极区算子系数比赤道大 1e6 倍、矩阵元素跨 1e12 量级
                //   ⟹ Jacobi-PCG 要 ~1000 次迭代（实测 72×72 也要 679–749 次）。
                //   0.05 不是新常数：AdvectionDiffusionSolver/DeepBudget 等处的面积权用的就是它。
                double cj = Math.max(0.05, g.cosLat(j));
                    double cn = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
                    double cs = 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
                    for (int i = 0; i < nx; i++) {
                        if (!wetK[j * nx + i]) continue;
                        nWet++;
                        double d = Math.abs(div(g, st, i, j, k, DIV_H));
                        if (d > dmax) { dmax = d; di = i; dj = j; }
                    }
                }
                System.out.println("PERLEVEL k=" + k + " iters=" + it + " conv=" + conv
                        + " wet=" + nWet + " comps=" + nComp + " r0=" + rz0
                        + " rz=" + rz + " divAfterMax=" + dmax + " at=" + di + "," + dj);
            }
        }
    }

    public static double projectV2(OceanGrid g, OceanState st, int maxIter) {
        return projectV2(g, st, maxIter, true);
    }

    /**
     * ★ 2026-12-09（T1）：`rebuildFaces=false` 供「GM 已加到面速度之后」的第二次投影使用。
     * <p>WHY: 入口的 {@link #v2FaceFromCells} 用**格心**速度重写 uF/vF/wF，会把
     * {@link com.EyeOfHarmonyBuffer.sim.ocean.staticcore.EddyTransport#apply} 刚加上的 GM 增量整段抹掉；
     * 探针 `EDDYDEAD` 实测 MAX_AFTER_REPROJECT = 0.000000e+00（即 GM 在生产里是空操作）。
     */
    public static double projectV2(OceanGrid g, OceanState st, int maxIter, boolean rebuildFaces) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        int n2 = nx * ny;
        if (rebuildFaces) v2FaceFromCells(g, st);
        sealSeabed(g, st);
        perLevelProject(g, st);   // E42: each level made divergence-free
        if (Boolean.getBoolean("f3.utrace")) {
            double m = 0.0;
            for (int q = 0; q < st.uF.length; q++) m = Math.max(m, Math.abs(st.uF[q]));
            System.out.println(String.format(java.util.Locale.ROOT,
                    "F3PV2 afterPerLevel max|uF|=%.4e", m));
        }
        LAST_DIV_BEFORE = maxDiv(g, st);
        DIV_BEFORE_AT = LAST_DIV_AT;   // 2026-12-08 诊断：投影前散度最大的格点

        // ---- depth-integrated divergence S(i,j) and column depth H(i,j) ----
        double[] S = new double[n2];
        double[] H = new double[n2];
        boolean[] wet2 = new boolean[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                if (wl <= 0) continue;
                wet2[j * nx + i] = true;
                double s = 0.0, h = 0.0;
                for (int k = 0; k < wl; k++) {
                    s += v2HDiv(g, st, i, j, k) * g.dz[k];
                    h += g.dz[k];
                }
                S[j * nx + i] = s;
                H[j * nx + i] = h;
            }

        // ---- 2D CG on L phi = -S/H, L = -laplacian (SPD, Neumann, x periodic) ----
        int nC = 0;
        int[] comp2 = new int[n2];
        java.util.Arrays.fill(comp2, -1);
        {
            int[] stack = new int[n2];
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    int s0 = j * nx + i;
                    if (!wet2[s0] || comp2[s0] >= 0) continue;
                    int top = 0;
                    stack[top++] = s0;
                    comp2[s0] = nC;
                    while (top > 0) {
                        int c = stack[--top];
                        int jj = c / nx, ii = c % nx;
                        int[] di = {1, -1, 0, 0};
                        int[] dj = {0, 0, 1, -1};
                        for (int t = 0; t < 4; t++) {
                            int i2 = ii + di[t], j2 = jj + dj[t];
                            if (j2 < 1 || j2 >= ny - 1) continue;
                            int iw = ((i2 % nx) + nx) % nx;
                            int s2 = j2 * nx + iw;
                            if (!wet2[s2] || comp2[s2] >= 0) continue;
                            comp2[s2] = nC;
                            stack[top++] = s2;
                        }
                    }
                    nC++;
                }
        }
        int ncUse = Math.max(1, nC);
        double[] csum = new double[ncUse];
        double[] ccnt = new double[ncUse];
        for (int c = 0; c < n2; c++) {
            if (comp2[c] < 0) continue;
            // compatibility of div(H grad phi) = S requires sum(S) = 0 (holds exactly by
            // telescoping over a closed basin); S/H was WRONG here and left a per-column
            // imbalance that leaked into the top cell (measured divAfter 4.18e-07).
            csum[comp2[c]] += S[c];
            ccnt[comp2[c]] += 1.0;
        }
        double[] cmean = new double[ncUse];
        for (int c = 0; c < nC; c++) cmean[c] = ccnt[c] > 0 ? csum[c] / ccnt[c] : 0.0;

        double[] phi = new double[n2], r2 = new double[n2], p2 = new double[n2], ap2 = new double[n2];
        // REP-E20: matched pair, solved properly.  REP_PROJ2 verified  D_col = H * L_cos(phi),
        // so cancelling D_col = -S needs L_cos phi = -S/H  (E18 had -S, i.e. H times too large).
        // The system is singular up to one constant PER CONNECTED COMPONENT, so the right-hand side
        // must be made compatible in the AREA metric, per component.  Solver: CG with the same area
        // inner product everywhere (REP_CG: 1178 iterations to 9.5e-11 on this operator).
        for (int c = 0; c < n2; c++) {
            if (comp2[c] < 0) continue;
            // ★ P4 实验：列积分散度的目标不是 0，而是表面淡水体积通量 T=-fw/rho
            //   （R&M 式(2) natural）。perLevelProject 若已给出该目标，这里 S-T≈0 ⟹ 不再修正。
            double tgtCol = 0.0;
            if (FW_SURF != null && c < FW_SURF.length) {
                tgtCol = -FW_SURF[c] / AdvectionDiffusionSolver.RHO0;
            }
            r2[c] = -(S[c] - tgtCol) / (H[c] > 0.0 ? H[c] : 1.0);
        }
        double[] mSum = new double[ncUse], mArea = new double[ncUse];
        for (int c = 0; c < n2; c++) {
            if (comp2[c] < 0) continue;
            double ar = g.cellAreaM2(c / nx);
            mSum[comp2[c]] += ar * r2[c];
            mArea[comp2[c]] += ar;
        }
        for (int c = 0; c < n2; c++) {
            if (comp2[c] < 0) continue;
            r2[c] -= mArea[comp2[c]] > 0.0 ? mSum[comp2[c]] / mArea[comp2[c]] : 0.0;
            p2[c] = r2[c];
        }
        double r0sq = 0.0;
        for (int c = 0; c < n2; c++) if (comp2[c] >= 0) r0sq += g.cellAreaM2(c / nx) * r2[c] * r2[c];
        double r0 = Math.sqrt(r0sq);
        int it = 0, cap = Math.max(V2_MAX_ITER, maxIter);
        boolean conv = r0 < 1.0e-30;
        double rn = r0, rz = r0sq;
        for (; it < cap && !conv; it++) {
            applyLcos(g, wet2, p2, ap2, nx, ny, n2);
            double pap = 0.0;
            for (int c = 0; c < n2; c++) if (comp2[c] >= 0) pap += g.cellAreaM2(c / nx) * p2[c] * ap2[c];
            if (Math.abs(pap) < 1.0e-300) break;
            double alpha = rz / pap;
            double rnsq = 0.0;
            for (int c = 0; c < n2; c++) {
                if (comp2[c] < 0) continue;
                phi[c] += alpha * p2[c];
                r2[c] -= alpha * ap2[c];
                rnsq += g.cellAreaM2(c / nx) * r2[c] * r2[c];
            }
            rn = Math.sqrt(rnsq);
            if (rn <= 1.0e-10 * r0) { conv = true; break; }
            double beta = rnsq / rz;
            rz = rnsq;
            for (int c = 0; c < n2; c++) if (comp2[c] >= 0) p2[c] = r2[c] + beta * p2[c];
        }
        V2_ITER = it;
        V2_RES = rn;
        V2_CONVERGED = conv;

        // ---- apply the depth-uniform horizontal correction ----
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!wet2[c]) continue;
                int iE = g.eastOf(i);
                double pE = wet2[j * nx + iE] ? phi[j * nx + iE] : phi[c];
                double pN = wet2[(j + 1) * nx + i] ? phi[(j + 1) * nx + i] : phi[c];
                int wl = g.wetLayers[c];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    st.uF[qq] -= (pE - phi[c]) / g.dx;
                    st.vF[qq] -= (pN - phi[c]) / g.dy;
                }
            }

        // ---- w by exact upward integration of the corrected horizontal divergence ----
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!wet2[c]) continue;
                int wl = g.wetLayers[c];
                double w = 0.0;                       // seabed: zero normal flow
                st.wF[q(g, i, j, wl - 1)] = 0.0;
                for (int k = wl - 2; k >= 0; k--) {
                    // wF[k-1] = wF[k] - hdiv(k)*dz(k)  (w positive up, wF[k] = bottom face of k)
                    w -= v2HDiv(g, st, i, j, k + 1) * g.dz[k + 1];
                    st.wF[q(g, i, j, k)] = w;
                }
                if (SURF_W == null || SURF_W.length != nx * ny) SURF_W = new double[nx * ny];
                // surface face: w(top of k=0) = wF[0] - hdiv(0)*dz(0)  -- the free-surface velocity
                SURF_W[c] = w - v2HDiv(g, st, i, j, 0) * g.dz[0];
            }
        sealSeabed(g, st);
        // REP-H2: mask EVERY face by BOTH sides (V2 path; faces owned by dry cells were stale).
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                for (int k = 0; k < nz; k++) {
                    int qq = q(g, i, j, k);
                    if (!(g.isWet(i, j, k) && g.isWet(g.eastOf(i), j, k))) st.uF[qq] = 0.0;
                    if (!(g.isWet(i, j, k) && g.isWet(i, j + 1, k))) st.vF[qq] = 0.0;
                    if (!(g.isWet(i, j, k) && g.isWet(i, j, k + 1))) st.wF[qq] = 0.0;
                }
        recomputeVerticalVelocity(g, st);
        LAST_SEABED_MAX = seabedMax(g, st);
        LAST_DIV_AFTER = maxDiv(g, st);
        LAST_CONVERGED = LAST_DIV_AFTER <= 1.0e-9;
        FACES_READY = true;
        trapFaces(g, st, "project_v2");
        return LAST_DIV_BEFORE;
    }

    /**
     * ★ 2026-12-08（**诊断臂，默认关**）：面速度 |uF| 超过阈值时打印位置 + 调用栈，并只报一次。
     *
     * <p>用途：定位"谁把 uF 写成 −2.3e19"（生产窗口第 1 年、j=105 南极点邻域；见 T1T2 核对 §12.5）。
     * <p>0 = 关（生产配置）。探针里设 {@code VelocityProjection.FACE_TRAP = 1.0} 即可打开。
     * <p>按 A3-④：只读/只打印、默认关、不进 configStamp、**不得作为生产配置**。
     */
    public static double FACE_TRAP = 0.0;

    private static double maxAbsOf(double[] a) {
        double m = 0.0;
        for (double v : a) if (Double.isFinite(v) && Math.abs(v) > m) m = Math.abs(v);
        return m;
    }

    static void trapFaces(OceanGrid g, OceanState st, String where) {
        double thr = FACE_TRAP;
        if (!(thr > 0.0)) return;
        for (int q = 0; q < st.uF.length; q++) {
            if (Math.abs(st.uF[q]) > thr) {
                int nx = g.nx, ny = g.ny;
                int i = q % nx, rest = q / nx, j = rest % ny, k = rest / ny;
                System.out.println("FACE_TRAP divBeforeAt=" + DIV_BEFORE_AT + " (lastMaxDivAt=" + LAST_DIV_AT + ")");
                if (!DIV_BEFORE_AT.equals("-")) {
                    String[] pp = DIV_BEFORE_AT.split(",");
                    try {
                        int di = Integer.parseInt(pp[0]), dj = Integer.parseInt(pp[1]), dk = Integer.parseInt(pp[2]);
                        int dq = st.idx(di, dj, dk);
                        System.out.println("DIV_MAX_CELL i=" + di + " j=" + dj + " k=" + dk
                                + " lat=" + Math.toDegrees(g.latAt(dj))
                                + " wet=" + g.isWet(di, dj, dk)
                                + " wl=" + g.wetLayers[g.idx(di, dj)]
                                + " dz=" + g.dz[dk]
                                + " u=" + st.u[dq] + " v=" + st.v[dq] + " w=" + st.w[dq]
                                + " uF_e=" + st.uF[dq] + " uF_w=" + st.uF[st.idx(di - 1, dj, dk)]
                                + " vF_n=" + st.vF[dq] + " vF_s=" + st.vF[st.idx(di, dj - 1, dk)]
                                + " eta=" + st.eta[di + dj * g.nx]);
                    } catch (RuntimeException ignore) { }
                }
                System.out.println("FACE_TRAP where=" + where + " i=" + i + " j=" + j + " k=" + k
                        + " uF=" + st.uF[q] + " vF=" + st.vF[q] + " u=" + st.u[q] + " v=" + st.v[q]
                        + " divBefore=" + LAST_DIV_BEFORE + " divAfter=" + LAST_DIV_AFTER
                        + " v2iter=" + V2_ITER + " v2res=" + V2_RES + " v2conv=" + V2_CONVERGED
                        + " cgIter=" + LAST_CG_ITER + " conv=" + LAST_CONVERGED
                        + " maxU=" + maxAbsOf(st.u) + " maxV=" + maxAbsOf(st.v));
                int bi = q % g.nx, bb = q / g.nx, bj = bb % g.ny, bk = bb / g.ny;
                int jm = Math.max(0, bj - 1), jp = Math.min(g.ny - 1, bj + 1);
                System.out.println("FACE_TRAP faces uF_e=" + st.uF[st.idx(bi, bj, bk)]
                        + " uF_w=" + st.uF[st.idx(bi - 1, bj, bk)]
                        + " vF_n=" + st.vF[st.idx(bi, bj, bk)]
                        + " vF_s=" + st.vF[st.idx(bi, jm, bk)]
                        + " wet_s=" + g.isWet(bi, jm, bk)
                        + " wet_c=" + g.isWet(bi, bj, bk)
                        + " eta=" + st.eta[bi + bj * g.nx]
                        + " psi_s=" + st.psi[bi + jm * g.nx]);
                new Exception("FACE_TRAP").printStackTrace();
                FACE_TRAP = 0.0;   // 只报一次
                return;
            }
        }
    }
    /**
     * ★★★ 2026-11-20（审计修复，默认 ON）：**逐行除去净经向体积输运**。
     *
     * <p>投影的 v 修正是 `(pN − phi)/dy`（沿 y 的差分）；沿一整圈 x 求和 = `∂/∂y(Σφ)`，一般不为 0，
     * 于是每个纬度圈被加进一条"全海盆一起往北/往南"的净输运（实测 +31.3° = +140.7 Sv）。
     * 闭合海盆里它必须为 0（只能由 E−P 平衡，1e-4 Sv 量级）⟹ 这里把它的纬向平均扣掉。
     *
     * <p>纯约束、无新常数。同时在面速度 `vF` 上做同样的扣除，避免面/心不一致。
     */
/**
     * REP-E8 (2026-11-29): rebuild wF and SURF_W from the current face field so that every column
     * closes. Must be called AFTER everything that touches vF (notably closeMeridional), otherwise
     * the tracers see the pre-correction vertical velocity and the column leaks heat.
     */
    public static void recomputeVerticalVelocity(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[c];
                if (wl <= 0) continue;
                double w = 0.0;
                st.wF[q(g, i, j, wl - 1)] = 0.0;
                for (int k = wl - 2; k >= 0; k--) {
                    w -= v2HDiv(g, st, i, j, k + 1) * g.dz[k + 1];
                    st.wF[q(g, i, j, k)] = w;
                }
                if (SURF_W == null || SURF_W.length != nx * ny) SURF_W = new double[nx * ny];
                SURF_W[c] = w - v2HDiv(g, st, i, j, 0) * g.dz[0];
            }
    }

    public static void closeMeridional(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        for (int j = 1; j < ny - 1; j++) {
            double net = 0.0, area = 0.0;   // 体积输运 (m3/s) 与断面积 (m2) —— 必须按 dz 加权
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = st.idx(i, j, k);
                    if (!Double.isFinite(st.v[qq])) continue;
                    net += st.v[qq] * g.dx * g.dz[k];
                    area += g.dx * g.dz[k];
                }
            }
            if (area <= 0.0) continue;
            double vbar = net / area;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = st.idx(i, j, k);
                    if (Double.isFinite(st.v[qq])) st.v[qq] -= vbar;
                    if (Double.isFinite(st.vF[qq])) st.vF[qq] -= vbar;
                }
            }
        }
        // REP-K: the meridional correction can re-open the pole face -> re-mask both-side wetness.
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                for (int k = 0; k < nz; k++) {
                    int qq = q(g, i, j, k);
                    if (!(g.isWet(i, j, k) && g.isWet(i, j + 1, k))) st.vF[qq] = 0.0;
                }
        // REP-E8: vF changed above -> rebuild the vertical velocities so the columns still close.
        recomputeVerticalVelocity(g, st);
    }

    /** 调用计数（2026-12-07：验证投影是否真的跑到）。 */
    public static long CALLS = 0;

    /**
     * ★ 2026-12-07（T2 账本）：把投影后的**逐格散度**记进账本，并刷新全局诊断。
     *
     * <p>必须放在 {@link #project} 的**各条返回路径**上——因为 {@code project} 会把工作
     * 委派给 {@code projectV2} / {@code OpenXMACBridge} 后**提前返回**，
     * 老路径底部那段（{@code LAST_DIV_AFTER} 所在处）在 V2 下根本不执行
     * （实测：project 调用 18 次，而老路径的 {@code LAST_DIV_AFTER} 始终是初值 0.0）。
     */
    private static void fillMomDiv(OceanGrid g, OceanState st) {
        LAST_DIV_AFTER = maxDiv(g, st);
        if (!CellBudget.ON) return;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++)
                    CellBudget.setMomDiv(st.idx(i, j, k), faceDiv(g, st, i, j, k));
            }
    }

    public static double project(OceanGrid g, OceanState st, int maxIter) {
        return project(g, st, maxIter, true);
    }

    /** 见 {@link #projectV2(OceanGrid, OceanState, int, boolean)}：rebuildFaces=false 保住面速度上的 GM 增量。 */
    public static double project(OceanGrid g, OceanState st, int maxIter, boolean rebuildFaces) {
        CALLS++;
        // ★ 2026-12-08（guard-row 窗口的假墙修复）：**投影前先把守卫行同步成接缝另一侧**。
        //   否则 j=1 / ny-2 的散度模板会读到守卫行里尚未初始化的 0，等于在赤道上放了一堵假墙。
        //   实测（生产窗口第 1 年，FACE_TRAP）：phi 被推到 1e18，uF/vF 出 −9.6e17 / +9.6e17
        //   （格心 u/v 只有 1e−6/1e−4）⟹ 随后冰输运 CFL 6.6e20、nSub 饱和到 Integer.MAX_VALUE，
        //   那一年永远跑不完。半周期网格（zSeam=false）走不到这一行 ⟹ 逐位不变。
        //   与 BarotropicSolver:165 的 psi 守卫同步是同一类修复（那里只修了 psi）。
        if (g.zSeam) st.fillDryGhosts();
        if (OPEN_X && OPEN_PARENT != null) {
            double rOpen = OpenXMACBridge.project(g, st, OPEN_PARENT, maxIter, 1.0e-8);
            fillMomDiv(g, st);
            return rOpen;
        }
        if (PROJECT_V2) {
            double rV2 = projectV2(g, st, maxIter, rebuildFaces);
            fillMomDiv(g, st);
            checkDivAfter(g, st, "v2");
            return rV2;
        }
        int nx = g.nx, ny = g.ny, nz = g.nz, n = nx * ny * nz;
        double dx = g.dx, dy = g.dy;

        // 1) 面速度由格心速度重建（仅在两侧都是 3D 湿格时；否则零通量）
        //    2026-12-09（T1）：X 邻居改走 eastOf（回卷）；rebuildFaces=false 时整段跳过（保住 GM 增量）。
        if (rebuildFaces)
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                int ie = g.eastOf(i);
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    st.uF[qq] = g.isWet(ie, j, k) ? 0.5 * (st.u[qq] + st.u[q(g, ie, j, k)]) : 0.0;
                    st.vF[qq] = g.isWet(i, j + 1, k) ? 0.5 * (st.v[qq] + st.v[q(g, i, j + 1, k)]) : 0.0;
                    st.wF[qq] = g.isWet(i, j, k + 1) ? 0.5 * (st.w[qq] + st.w[q(g, i, j, k + 1)]) : 0.0;
                }
            }
        // 2) 海底面封口（投影前）
        sealSeabed(g, st);

        // 2c) openY patch 的 ghost 行：面速度直接取父/本行值（不参与投影）
        for (int i = 0; i < nx; i++) {
            if (!g.isWet(i, 0)) continue;
            for (int k = 0; k < nz; k++) {
                int qq = q(g, i, 0, k);
                st.uF[qq] = st.u[qq];
                st.vF[qq] = st.v[qq];
                st.wF[qq] = 0.0;
            }
        }

        // 3) 面散度
        double[] div = new double[n];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) div[q(g, i, j, k)] = faceDiv(g, st, i, j, k);
            }
        LAST_DIV_BEFORE = maxDiv(g, st);

        // 3b) 正压分裂：先用 2D 泊松去掉深度积分的散度（条件数 ~1e4）。
        double[] b2 = new double[nx * ny];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                double s = 0.0, hh = 0.0;
                for (int k = 0; k < wl; k++) {
                    s += div[q(g, i, j, k)] * g.dz[k];
                    hh += g.dz[k];
                }
                // 修正是深度均匀的：深度积分散度变化 = -H·laplacian(phi)。
                // 要抵消 s 需 laplacian(phi) = s/H；apply2D = -laplacian ⟹ RHS = -s/H。
                b2[j * nx + i] = -s / Math.max(1.0, hh);
            }
        // 2D 正压分裂暂关（旧实现的应用层有未解 bug）；全 3D 交给下面的 MG。
        double[] phi2 = new double[nx * ny];
        if (System.getProperty("eoh.projdebug") != null) {
            double maxB = 0.0, maxPhi = 0.0;
            for (int c = 0; c < nx * ny; c++) {
                maxB = Math.max(maxB, Math.abs(b2[c]));
                maxPhi = Math.max(maxPhi, Math.abs(phi2[c]));
            }
            System.out.println("DBG2 maxB2=" + maxB + " maxPhi2=" + maxPhi
                    + " it2=" + LAST_2D_ITER + " rel2=" + LAST_2D_REL);
        }
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int iE = (i + 1 == nx) ? 0 : i + 1;
                double c = phi2[js];
                double pe = g.isWet(iE, j) ? phi2[j * nx + iE] : c;
                double pn = g.isWet(i, j + 1) ? phi2[(j + 1) * nx + i] : c;
                int wl = g.wetLayers[js];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    // 经验判定：面速度朝向与 u=-dphi/dx 的符号约定相反（见 PROJTEST 的
                    // sBefore/pred/sAfterCol 三点对比），故此处用 +。
                    double cjm = Math.max(1.0e-6, g.cosLat(j));
                    st.uF[qq] += (pe - c) / (dx * cjm);
                    st.vF[qq] += (pn - c) / dy;
                }
            }
        // 重新计算剩余（斜压）散度
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) div[q(g, i, j, k)] = faceDiv(g, st, i, j, k);
            }
        if (System.getProperty("eoh.projdebug") != null) {
            double maxCol = 0.0;
            int bi = -1, bj = -1;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[j * nx + i];
                    double s = 0.0;
                    for (int k = 0; k < wl; k++) s += div[q(g, i, j, k)] * g.dz[k];
                    if (Math.abs(s) > maxCol) {
                        maxCol = Math.abs(s);
                        bi = i;
                        bj = j;
                    }
                }
            System.out.println("DBG2 maxColDivAfter2D=" + maxCol);
            if (bi >= 0) {
                int js = bj * nx + bi;
                double c = phi2[js];
                int iE = (bi + 1 == nx) ? 0 : bi + 1;
                int iW = (bi == 0) ? nx - 1 : bi - 1;
                double pe = phi2[bj * nx + iE], pw = phi2[bj * nx + iW];
                double pn = phi2[(bj + 1) * nx + bi], ps = phi2[(bj - 1) * nx + bi];
                double lap2 = (pe + pw - 2.0 * c) / (dx * dx) + (pn + ps - 2.0 * c) / (dy * dy);
                int wl = g.wetLayers[js];
                double hh = 0.0;
                for (int k = 0; k < wl; k++) hh += g.dz[k];
                double sBefore = -b2[js] * hh;
                double sAfterCol = 0.0;
                for (int k = 0; k < wl; k++) sAfterCol += div[q(g, bi, bj, k)] * g.dz[k];
                System.out.println("DBG2 col i=" + bi + " j=" + bj
                        + " sBefore=" + sBefore + " b2=" + b2[js]
                        + " lap2=" + lap2 + " sAfterCol=" + sAfterCol
                        + " maxCol=" + maxCol
                        + " pred=" + (sBefore - hh * lap2));
            }
        }

        // 4) 解 L phi = div（按连通分量减均值）
        double[] phi;
        if (SOLVER_HYBRID) {
            int mgSave = MG_MAX_CYCLES;
            MG_MAX_CYCLES = Math.min(HYBRID_MG_CYCLES, mgSave);
            double[] phi0 = solveMG(g, div, MG_MAX_CYCLES);
            MG_MAX_CYCLES = mgSave;
            phi = solvePoissonSeeded(g, st, div, 0.0, HYBRID_CG_ITER, phi0);
        } else if (SOLVER_CG) {
            phi = solvePoisson(g, st, div, 0.0, Math.max(maxIter, CG_MAX_ITER));
        } else {
            phi = solveMG(g, div, maxIter);
        }

        // 5) 修正面速度（只修正 3D 湿格；干格一侧零梯度）
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    double c = phi[qq];
                    int iE = (i + 1 == nx) ? 0 : i + 1;
                    double pe = g.isWet(iE, j, k) ? phi[q(g, iE, j, k)] : c;
                    double pn = g.isWet(i, j + 1, k) ? phi[q(g, i, j + 1, k)] : c;
                    double pb = g.isWet(i, j, k + 1) ? phi[q(g, i, j, k + 1)] : c;
                    double dzd = (k + 1 < wl) ? 0.5 * (g.dz[k] + g.dz[k + 1]) : g.dz[k];
                    double cjm2 = Math.max(1.0e-6, g.cosLat(j));
                    st.uF[qq] -= (pe - c) / (dx * cjm2);
                    st.vF[qq] -= (pn - c) / dy;
                    st.wF[qq] -= (c - pb) / dzd;
                }
            }

        // 6) 投影后再封一次：海床面、以及朝干格的面（零通量）
        sealSeabed(g, st);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * nx + i];
                for (int k = 0; k < wl; k++) {
                    int qq = q(g, i, j, k);
                    if (!g.isWet(g.eastOf(i), j, k)) st.uF[qq] = 0.0;
                    if (!g.isWet(i, j + 1, k)) st.vF[qq] = 0.0;
                }
            }

        LAST_SEABED_MAX = seabedMax(g, st);
        LAST_DIV_AFTER = maxDiv(g, st);
        // ★ 2026-12-07（T2 账本）：动量是**约束**（投影把散度压到零），不是收支。
        //   这里记的是「压完还剩多少散度」，逐格。
        if (CellBudget.ON) {
            for (int jj = 1; jj < g.ny - 1; jj++)
                for (int ii = 0; ii < g.nx; ii++) {
                    if (!g.isWet(ii, jj)) continue;
                    int wll = g.wetLayers[g.idx(ii, jj)];
                    for (int kk = 0; kk < wll; kk++)
                        CellBudget.setMomDiv(st.idx(ii, jj, kk), faceDiv(g, st, ii, jj, kk));
                }
        }
        LAST_CONVERGED = LAST_DIV_AFTER <= 1.0e-9;
        checkDivAfter(g, st, "legacy");
        FACES_READY = true;
        if (CLOSE_MERIDIONAL) closeMeridional(g, st);
        trapFaces(g, st, "project");
        return LAST_DIV_BEFORE;
    }

    /** 仅供诊断探针：对给定 phi 应用一次 A = −∇²（同一 3D 掩膜）。 */
    public static double[] applyForTest(OceanGrid g, double[] phi) {
        boolean[] wet = wetMask(g);
        double[] out = new double[phi.length];
        applyL(g, wet, phi, out);
        return out;
    }

    private static void sealSeabed(OceanGrid g, OceanState st) {
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * g.nx + i];
                if (wl <= 0) continue;
                st.wF[q(g, i, j, wl - 1)] = 0.0;
            }
    }

    private static double seabedMax(OceanGrid g, OceanState st) {
        double mx = 0.0;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[j * g.nx + i];
                if (wl <= 0) continue;
                mx = Math.max(mx, Math.abs(st.wF[q(g, i, j, wl - 1)]));
            }
        return mx;
    }
}
