package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint;

/**
 * T 的矩阵-free BiCGSTAB（对角/无预条件）。
 * 离散与 AdvectionDiffusionSolver 完全一致：
 *   interior: adv - diff = 0
 *   surface: T = surfaceT
 *   dry: 0
 */
public final class BiCGSTABT {

    private BiCGSTABT() {}
    /** Probe-only: timestamps are assigned by the enclosing seasonal step. */
    public static final class ProcessTrace {
        public int season;
        public final double[][][] delta; // seasonal increments: T transport, T forcing, fixed-row T, S transport, S source
        public final double[][] solvedT, solvedS;
        public final double[][] advT, advS, faceY, topW;
        private void recordAdvection(OceanGrid g, OceanState st, boolean temperature, double dt) {
            double[] tracer=temperature ? st.t : st.s;
            double[] adv=temperature ? advT[season] : advS[season];
            for (int j=1;j<g.ny-1;j++) for(int i=0;i<g.nx;i++) {
                if (!g.isWet(i,j)) continue;
                for (int k=0;k<Math.min(g.nz,g.wetLayers[g.idx(i,j)]);k++) {
                    int q=st.idx(i,j,k);
                    double flux=AdvectionDiffusionSolver.divFlux(g,st,tracer,i,j,k);
                    if (AdvectionDiffusionSolver.ADVECTIVE_FORM)
                        flux-=tracer[q]*AdvectionDiffusionSolver.divU(g,st,i,j,k);
                    adv[q]=-dt*flux;
                    double v=st.vF[q]+st.vEF[q];
                    if (temperature) faceY[season][q]=v;
                    else if (faceY[season][q]!=v) throw new IllegalStateException("T/S face mismatch");
                    if (k==0) {
                        double w=VelocityProjection.surfW(st, i, j);
                        if (temperature) topW[season][q]=w;
                        else if (topW[season][q]!=w) throw new IllegalStateException("T/S top mismatch");
                    }
                }
            }
        }
        public ProcessTrace(int n) {
            advT=new double[4][n]; advS=new double[4][n]; faceY=new double[4][n]; topW=new double[4][n];
            delta=new double[4][5][n]; solvedT=new double[4][n]; solvedS=new double[4][n];
        }
    }
    private static final ThreadLocal<ProcessTrace> TRACE=new ThreadLocal<>();
    public static void traceProcesses(ProcessTrace value) {
        if (value==null) TRACE.remove(); else TRACE.set(value);
    }
    static void traceSeason(double theta) {
        ProcessTrace trace=TRACE.get();
        if (trace!=null) trace.season=(int)Math.round(2*theta/Math.PI);
    }


    /** 最近一次冻结 active-set 固定的格点数（诊断）。 */
    public static int LAST_FROZEN_CELLS = 0;
    /** 最近一次冻结 active-set 实际用了几轮（诊断）。 */
    public static int LAST_FREEZE_PASSES = 0;
    /** 诊断：k=0 行相对 surfaceT 的最大偏差（进入 / 第 1 次迭代后 / 结束）。 */
    public static double LAST_K0_DEV_START = 0.0, LAST_K0_DEV_ITER1 = 0.0, LAST_K0_DEV_END = 0.0;
    /** 最近一次 PDAS 退出时的自由格最大方程残差 max|F|（诊断）。 */
    public static double LAST_MAX_F = 0.0;
    /** 最近一次线性解实际迭代次数 + 退出原因（诊断：cap / tol / breakdown / zero）。 */
    public static int LAST_ITERS = 0;
    public static String LAST_EXIT = "none";
    /** P28 诊断：flux-BC 活动集最近一次固定的列数与活动集轮数。 */
    public static int LAST_FIXED_COLS = 0;
    /** P28 全深度冻结活动集：本轮固定单元总数（表面+内部）。 */
    public static int LAST_FIXED_CELLS = 0;
    public static int LAST_FREEZE_ROUNDS = 0;
    public static double LAST_LIM = 0.0;
    /** 能量门诊断：最近一次 P28 季节 T 求解的精确逐格活动集掩码（仅 ledger ON 时填）。 */
    public static boolean[] LAST_FIXED_CELL_MASK = null;

    private static int idx(OceanGrid g, int i, int j, int k) {
        int ii = i % g.nx; if (ii < 0) ii += g.nx;
        return (k * g.ny + j) * g.nx + ii;
    }

    private static void apply(OceanGrid g, OceanState st, double[] x, double[] surfaceT, double[] out) {
        apply(g, st, x, surfaceT, null, out);
    }

    /** 同 {@link #apply}，但 k&gt;=1 的方程带稳态源项 src [K/s]（穿透短波）。 */
    private static void apply(OceanGrid g, OceanState st, double[] x, double[] surfaceT,
                              double[] src, double[] out) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) {
                    for (int k = 0; k < nz; k++) out[idx(g, i, j, k)] = 0.0;
                    continue;
                }
                for (int k = 0; k < nz; k++) {
                    int q = idx(g, i, j, k);
                    double t = x[q];
                    if (k == 0) {
                        // ★ 2026-12-03（修 bug）：k=0 是恒等行——**只返回 t**。
                        //   把 surfaceT 写进算子会让 A 变成仿射，Krylov 方向被常数污染
                        //   （实测：首迭代把 k=0 推飞 49 K，收敛态仍差 6.9 K）。边界值进右端 b。
                        out[q] = t;
                        continue;
                    }
                    double tw = g.isWet(g.westOf(i), j, k) ? x[idx(g, g.westOf(i), j, k)] : t;
                    double te = g.isWet(g.eastOf(i), j, k) ? x[idx(g, g.eastOf(i), j, k)] : t;
                    double ts = g.isWet(i, j - 1, k) ? x[idx(g, i, j - 1, k)] : t;
                    double tn = g.isWet(i, j + 1, k) ? x[idx(g, i, j + 1, k)] : t;
                    double tup = x[idx(g, i, j, k - 1)];
                    double tdn = (k + 1 < g.wetLayers[g.idx(i, j)]) ? x[idx(g, i, j, k + 1)] : t;
                    double u = st.u[q], v = st.v[q];
                    double advX = u >= 0 ? u * (t - tw) / dx : u * (te - t) / dx;
                    double advY = v >= 0 ? v * (t - ts) / dy : v * (tn - t) / dy;
                    double adv = advX + advY
                            + AdvectionDiffusionSolver.advZ(st, i, j, k, t, g.dz[k]);
                    double dz = g.dz[k];
                    double cv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
                    double diff = AdvectionDiffusionSolver.khAt(g, k) * (tw + te - 2.0 * t) / (dx * dx)
                                + AdvectionDiffusionSolver.khAt(g, k) * (ts + tn - 2.0 * t) / (dy * dy)
                                + cv * (tup + tdn - 2.0 * t);
                    out[q] = adv - diff;
                }
            }
        }
    }

    /** active-set：fixed 的格点行改为 x = tf（Dirichlet），其余正常。 */
    private static void applyMasked(OceanGrid g, OceanState st, double[] x, double[] surfaceT,
                                    double[] src, boolean[] fixed, double[] tf, double[] out) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) {
                    for (int k = 0; k < nz; k++) out[idx(g, i, j, k)] = 0.0;
                    continue;
                }
                for (int k = 0; k < nz; k++) {
                    int q = idx(g, i, j, k);
                    double t = x[q];
                    if (fixed[q]) { out[q] = t; continue; }   // 恒等行（b 里放 tf）
                    if (k == 0) { out[q] = t; continue; }      // 恒等行（b 里放 surfaceT）
                    double tw = g.isWet(g.westOf(i), j, k) ? x[idx(g, g.westOf(i), j, k)] : t;
                    double te = g.isWet(g.eastOf(i), j, k) ? x[idx(g, g.eastOf(i), j, k)] : t;
                    double ts = g.isWet(i, j - 1, k) ? x[idx(g, i, j - 1, k)] : t;
                    double tn = g.isWet(i, j + 1, k) ? x[idx(g, i, j + 1, k)] : t;
                    double tup = x[idx(g, i, j, k - 1)];
                    double tdn = (k + 1 < g.wetLayers[g.idx(i, j)]) ? x[idx(g, i, j, k + 1)] : t;
                    double u = st.u[q], v = st.v[q];
                    double advX = u >= 0 ? u * (t - tw) / dx : u * (te - t) / dx;
                    double advY = v >= 0 ? v * (t - ts) / dy : v * (tn - t) / dy;
                    double adv = advX + advY
                            + AdvectionDiffusionSolver.advZ(st, i, j, k, t, g.dz[k]);
                    double dz = g.dz[k];
                    double cv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
                    double diff = AdvectionDiffusionSolver.khAt(g, k) * (tw + te - 2.0 * t) / (dx * dx)
                                + AdvectionDiffusionSolver.khAt(g, k) * (ts + tn - 2.0 * t) / (dy * dy)
                                + cv * (tup + tdn - 2.0 * t);
                    out[q] = adv - diff;
                }
            }
        }
    }

    /** 带 mask 的 BiCGSTAB（与 {@link #solve} 同算法）；tol 为【相对残差】‖r‖/‖r0‖。 */
    private static double solveMasked(OceanGrid g, OceanState st, double[] surfaceT,
                                      double[] src, int maxIter, double relTol,
                                      boolean[] fixed, double[] tf) {
        int n = g.nx * g.ny * g.nz;
        double[] x = st.t.clone();
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], v = new double[n], s = new double[n], t = new double[n];
        double[] ax = new double[n];
        applyMasked(g, st, x, surfaceT, src, fixed, tf, ax);
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < g.nz; k++) {
                    int q = idx(g, i, j, k);
                    double bq = fixed[q] ? tf[q]
                            : ((k == 0) ? surfaceT[j * g.nx + i] : (src == null ? 0.0 : src[q]));
                    r[q] = bq - ax[q];
                }
            }
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double r0 = norm(g, r);
        LAST_ITERS = 0;
        LAST_EXIT = "cap";
        if (r0 < 1.0e-300) { System.arraycopy(x, 0, st.t, 0, n); LAST_EXIT = "zero"; return 0.0; }
        double lim = relTol * r0;
        // ★ 2026-12-03：停滞退出。实测 mask 系统在 rel 1e-6 上常常到不了（800 次打满、24 s/次），
        //   但残差早已在 1e-6 绝对量级。连续 25 次无改进就停，避免 PDAS 每轮白烧。
        double best = r0;
        int stall = 0;
        for (int it = 0; it < maxIter; it++) {
            LAST_ITERS = it + 1;
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1.0e-300) { LAST_EXIT = "breakdown"; break; }
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * v[q]);
            applyMasked(g, st, p, surfaceT, src, fixed, tf, v);
            double den = dot(g, rhat, v);
            if (Math.abs(den) < 1.0e-300) { LAST_EXIT = "breakdown"; break; }
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * v[q];
            if (norm(g, s) < lim) {
                for (int q = 0; q < n; q++) { x[q] += alpha * p[q]; r[q] = 0.0; }
                LAST_EXIT = "tol";
                break;
            }
            applyMasked(g, st, s, surfaceT, src, fixed, tf, t);
            double tt = dot(g, t, t);
            if (tt < 1.0e-300) { LAST_EXIT = "breakdown"; break; }
            omega = dot(g, t, s) / tt;
            for (int q = 0; q < n; q++) {
                x[q] += alpha * p[q] + omega * s[q];
                r[q] = s[q] - omega * t[q];
            }
            rho = rho1;
            double rn = norm(g, r);
            if (rn < lim) { LAST_EXIT = "tol"; break; }
            if (rn < best * 0.999) { best = rn; stall = 0; } else if (++stall > 100) { LAST_EXIT = "stall"; break; }
        }
        System.arraycopy(x, 0, st.t, 0, n);
        return norm(g, r) / r0;
    }

    /**
     * ★ 2026-12-03（semismooth Newton + 线搜索）：带内部冰点约束 `T ≥ Tf(S)` 的 T 解。
     *
     * <p>互补函数 `φ_q = min(T_q − Tf_q, c_q·λ_q)`，`λ = A·T − b`，`c_q = 1/diag(A)_q`（纯数值尺度）。
     * 每步按 `φ` 的符号取活跃集（活跃 ⟹ 该行换成恒等、b=Tf），解 masked 系统得到试探步，
     * 再对 `‖φ‖∞` 做 **Armijo 回溯线搜索**——这是治 mask 来回翻的关键（无物理参数）。
     *
     * <p>潜热/盐析记账仍留给调用方（ML/冰）。返回最终的 `‖φ‖∞`（K）。
     */
    public static double solveWithFreezing(OceanGrid g, OceanState st, double[] surfaceT,
                                           double[] src, int maxIter, double relTol) {
        int n = g.nx * g.ny * g.nz;
        boolean[] fixed = new boolean[n];
        double[] tf = new double[n];
        double[] ax = new double[n];
        double[] tOld = new double[n];
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < nz(g); k++) {
                    int q = st.idx(i, j, k);
                    tf[q] = FreezingPoint.kelvin(st.s[q]);
                }
            }
        double mOld = merit(g, st, surfaceT, src, tf, ax);
        int pass = 0;
        double rel = mOld;
        for (; pass < 40 && mOld > 1.0e-8; pass++) {
            // 1) 由 φ 的符号定活跃集（ax 来自上一次 merit 调用：λ = A·T − b）
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 1; k < nz(g); k++) {
                        int q = st.idx(i, j, k);
                        double bq = (src == null ? 0.0 : src[q]);
                        double lam = ax[q] - bq;
                        double c = 1.0 / Math.max(diagAt(g, st, i, j, k), 1.0e-30);
                        fixed[q] = (st.t[q] - tf[q] - c * lam) < 0.0;
                    }
                }
            // 2) 试探步
            System.arraycopy(st.t, 0, tOld, 0, n);
            rel = solveMasked(g, st, surfaceT, src, maxIter, relTol, fixed, tf);
            double mTrial = merit(g, st, surfaceT, src, tf, ax);
            // 3) Armijo 回溯（无物理参数：1e-4 是标准充分下降常数）
            double alpha = 1.0;
            int ls = 0;
            while (mTrial > (1.0 - 1.0e-4 * alpha) * mOld && ls < 10) {
                alpha *= 0.5;
                for (int q = 0; q < n; q++) st.t[q] = tOld[q] + alpha * (st.t[q] - tOld[q]);
                mTrial = merit(g, st, surfaceT, src, tf, ax);
                ls++;
            }
            if (!(mTrial < mOld)) {           // 无线搜索下降 ⟹ 停（已是最优点附近）
                System.arraycopy(tOld, 0, st.t, 0, n);
                break;
            }
            mOld = mTrial;
        }
        LAST_FREEZE_PASSES = pass + 1;
        LAST_MAX_F = mOld;
        int cnt = 0;
        for (int q = 0; q < n; q++) if (fixed[q]) cnt++;
        LAST_FROZEN_CELLS = cnt;
        return rel;
    }

    /** 对角元 diag(A)_q（与 solvePreconditioned 同式；纯数值，用于 PDAS 的尺度 c）。 */
    static double diagAt(OceanGrid g, OceanState st, int i, int j, int k) {
        int q = idx(g, i, j, k);
        double dz = g.dz[k];
        double cv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
        double d = 4.0 * AdvectionDiffusionSolver.khAt(g, k) / (g.dx * g.dx)
                + 4.0 * AdvectionDiffusionSolver.khAt(g, k) / (g.dy * g.dy) + 2.0 * cv
                + Math.abs(st.u[q]) / g.dx + Math.abs(st.v[q]) / g.dy
                + AdvectionDiffusionSolver.advZDiag(st, i, j, k, dz);
        return Math.max(d, 1.0e-30);
    }

    /** 互补函数残差 ‖φ‖∞（K）；同时把 A·T 写进 ax 供下一步定活跃集。 */
    static double merit(OceanGrid g, OceanState st, double[] surfaceT, double[] src,
                        double[] tf, double[] ax) {
        apply(g, st, st.t, surfaceT, src, ax);
        double m = 0.0;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 1; k < nz(g); k++) {
                    int q = idx(g, i, j, k);
                    double bq = (src == null ? 0.0 : src[q]);
                    double lam = ax[q] - bq;
                    double c = 1.0 / diagAt(g, st, i, j, k);
                    double phi = Math.min(st.t[q] - tf[q], c * lam);
                    double ap = Math.abs(phi);
                    if (ap > m) m = ap;
                }
            }
        return m;
    }

    /**
     * 诊断：把当前状态代进算子，返回 F = A·T − b（与 {@link #apply} 同式，供探针定位残差来源）。
     * 纯只读，不改状态。
     */
    public static void residualField(OceanGrid g, OceanState st, double[] surfaceT,
                                     double[] src, double[] out) {
        apply(g, st, st.t, surfaceT, src, out);
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < g.nz; k++) {
                    int q = idx(g, i, j, k);
                    double bq = (k == 0) ? surfaceT[j * g.nx + i] : (src == null ? 0.0 : src[q]);
                    out[q] -= bq;   // F = A·T − b
                }
            }
    }

    private static int nz(OceanGrid g) { return g.nz; }

    /** 右预条件 BiCGSTAB：M=diag(A)。 */
    public static double solvePreconditioned(OceanGrid g, OceanState st, double[] surfaceT,
                                             int maxIter, double tol) {
        int n = g.nx * g.ny * g.nz;
        double[] x = st.t.clone();
        double[] r = new double[n], rhat = new double[n], p = new double[n];
        double[] v = new double[n], s = new double[n], t = new double[n];
        double[] z = new double[n], z2 = new double[n], diag = new double[n], ax = new double[n];
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) { for (int k=0;k<nz;k++) diag[idx(g,i,j,k)] = 1.0; continue; }
                for (int k = 0; k < nz; k++) {
                    int q = idx(g, i, j, k);
                    if (k == 0) { diag[q] = 1.0; continue; }
                    double dz = g.dz[k];
                    double cv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
                    diag[q] = 4.0 * AdvectionDiffusionSolver.khAt(g, k) / (dx * dx)
                            + 4.0 * AdvectionDiffusionSolver.khAt(g, k) / (dy * dy) + 2.0 * cv
                            + Math.abs(st.u[q]) / dx + Math.abs(st.v[q]) / dy
                            + AdvectionDiffusionSolver.advZDiag(st, i, j, k, dz);
                }
            }
        apply(g, st, x, surfaceT, ax);
        for (int q = 0; q < n; q++) r[q] = -ax[q];
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        if (norm(g, r) < tol) return norm(g, r);
        for (int it = 0; it < maxIter; it++) {
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * v[q]);
            for (int q = 0; q < n; q++) z[q] = p[q] / diag[q];
            apply(g, st, z, surfaceT, v);
            double den = dot(g, rhat, v);
            if (Math.abs(den) < 1e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * v[q];
            if (norm(g, s) < tol) {
                for (int q = 0; q < n; q++) { x[q] += alpha * z[q]; r[q] = 0.0; }
                break;
            }
            for (int q = 0; q < n; q++) z2[q] = s[q] / diag[q];
            apply(g, st, z2, surfaceT, t);
            double tt = dot(g, t, t);
            if (tt < 1e-300) break;
            omega = dot(g, t, s) / tt;
            for (int q = 0; q < n; q++) {
                x[q] += alpha * z[q] + omega * z2[q];
                r[q] = s[q] - omega * t[q];
            }
            rho = rho1;
            if (norm(g, r) < tol) break;
        }
        System.arraycopy(x, 0, st.t, 0, n);
        return norm(g, r);
    }
    static double dot(OceanGrid g, double[] a, double[] b) {
        double s = 0.0;
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j))
                    for (int k = 0; k < g.nz; k++) {
                        int q = idx(g, i, j, k);
                        s += a[q] * b[q];
                    }
        return s;
    }

    static double norm(OceanGrid g, double[] a) { return Math.sqrt(dot(g, a, a)); }

    public static double solve(OceanGrid g, OceanState st, double[] surfaceT, int maxIter, double tol) {
        return solve(g, st, surfaceT, null, maxIter, tol);
    }

    /** 带稳态源项 src [K/s] 的版本（k&gt;=1；k=0 仍是 Dirichlet 面）。 */
    public static double solve(OceanGrid g, OceanState st, double[] surfaceT,
                               double[] src, int maxIter, double tol) {
        int n = g.nx * g.ny * g.nz;
        double[] x = st.t.clone();
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], v = new double[n], s = new double[n], t = new double[n];
        double[] ax = new double[n];
        LAST_K0_DEV_START = k0Dev(g, x, surfaceT);
        LAST_K0_DEV_ITER1 = -1.0;
        apply(g, st, x, surfaceT, src, ax);
        // r = b − A·x（b：k=0 取 surfaceT，内部取 src；A 只含线性部分）
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < g.nz; k++) {
                    int q = idx(g, i, j, k);
                    double bq = (k == 0) ? surfaceT[j * g.nx + i]
                            : (src == null ? 0.0 : src[q]);
                    r[q] = bq - ax[q];
                }
            }
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double r0 = norm(g, r);
        if (r0 < tol) return r0;
        for (int it = 0; it < maxIter; it++) {
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * v[q]);
            apply(g, st, p, surfaceT, src, v);
            double den = dot(g, rhat, v);
            if (Math.abs(den) < 1e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * v[q];
            double sNorm = norm(g, s);
            if (sNorm < tol) {
                for (int q = 0; q < n; q++) { x[q] += alpha * p[q]; r[q] = 0.0; }
                break;
            }
            apply(g, st, s, surfaceT, src, t);
            double tt = dot(g, t, t);
            if (tt < 1e-300) break;
            omega = dot(g, t, s) / tt;
            for (int q = 0; q < n; q++) {
                x[q] += alpha * p[q] + omega * s[q];
                r[q] = s[q] - omega * t[q];
            }
            rho = rho1;
            if (it == 0) LAST_K0_DEV_ITER1 = k0Dev(g, x, surfaceT);
            if (norm(g, r) < tol) break;
        }
        LAST_K0_DEV_END = k0Dev(g, x, surfaceT);
        System.arraycopy(x, 0, st.t, 0, n);
        return norm(g, r);
    }

    /** k=0 行相对 surfaceT 的最大偏差（诊断）。 */
    static double k0Dev(OceanGrid g, double[] x, double[] surfaceT) {
        double mx = 0.0;
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j)) {
                    double d = Math.abs(x[idx(g, i, j, 0)] - surfaceT[j * g.nx + i]);
                    if (d > mx) mx = d;
                }
        return mx;
    }

    // ==================================================================================
    // P28 步骤 2：**通量边界**的稳态 T 求解（不动旧路径）
    // ==================================================================================
    /** P28 稳态算子的 k=0 行：正常的平流+扩散方程（表面通量进右端 b，不进 A）。 */
    /** 测试钩子（P28）：以指定的 fixed 掩码应用带通量边界的算子（不改状态）。 */
    public static double[] applyFluxBCForTest(OceanGrid g, OceanState st, double[] x,
                                              boolean[] fixed, double[] slope) {
        boolean[] prev = FIXED.get();
        FIXED.set(fixed);
        try {
            double[] out = new double[x.length];
            applyFluxBC(g, st, x, out, slope, null);
            return out;
        } finally {
            FIXED.set(prev);
        }
    }

    /** P28 消元：固定列（结冰面 k=0）在算子中取 0；其余照常。 */
    private static double fx(boolean[] fixed, int i, int j, int k, double[] x, OceanGrid g, int nx2) {
        if (k != 0 || fixed == null || !fixed[j * nx2 + i]) return x[idx(g, i, j, k)];
        return 0.0;
    }

    /** P28 步骤 5：活动集版（已被 AHC 取代，保留兼容）。 */
    private static final ThreadLocal<boolean[]> FIXED = ThreadLocal.withInitial(() -> null);

    /**
     * ★★ P28 步骤 5（AHC，表观热容法）：结冰不是"硬钉在 Tf"，而是在冰点附近把**热容放大**。
     *
     * <p>文献：表观/有效热容法（Fraunhofer MESHFREE 的 c_app = c_V + ℓ·H′(T−T*)；
     * 糊状带 c_eff = c_s + L/(T2−T1) + c_l）。硬 Dirichlet 活动集会让算子非光滑、
     * BiCGSTAB 发散（实测热带 T 炸到 2722 K）；放大热容则保持光滑。
     */
    public static double AHC_BAND_K = 0.5;

    /** 带内放大倍数：1 + (ρ_i L_f / ΔT) / (ρ_w c_p)。ΔT=0.5 K 时约 150 倍。 */
    static double ahcFactor(double t, double tf) {
        if (AHC_BAND_K <= 0.0) return 1.0;
        double d = Math.abs(t - tf);
        if (d >= 0.5 * AHC_BAND_K) return 1.0;
        double lat = com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.RHO_ICE
                * com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.L_FUSION / AHC_BAND_K;
        double capw = AdvectionDiffusionSolver.RHO0
                * com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.C_OCEAN;
        return 1.0 + lat / capw;
    }

    private static void applyFluxBC(OceanGrid g, OceanState st, double[] x, double[] out,
                                    double[] surfFluxSlopeWm2K) {
        applyFluxBC(g, st, x, out, surfFluxSlopeWm2K, null);
    }

    private static void applyFluxBC(OceanGrid g, OceanState st, double[] x, double[] out,
                                    double[] surfFluxSlopeWm2K, double[] tfCol) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double dx = g.dx, dy = g.dy;
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) {
                    for (int k = 0; k < nz; k++) out[idx(g, i, j, k)] = 0.0;
                    continue;
                }
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                boolean[] fixed = FIXED.get();
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double t = x[q];
                    if (k == 0 && fixed != null && fixed[j * nx + i]) { out[q] = t; continue; }
                    // ★★ P28：**消元** —— 固定邻居不进 Krylov（取 0）；其贡献在 b 里补回
                    double tw = g.isWet(g.westOf(i), j, k) ? fx(fixed, g.westOf(i), j, k, x, g, nx) : t;
                    double te = g.isWet(g.eastOf(i), j, k) ? fx(fixed, g.eastOf(i), j, k, x, g, nx) : t;
                    double ts = g.isWet(i, j - 1, k) ? fx(fixed, i, j - 1, k, x, g, nx) : t;
                    double tn = g.isWet(i, j + 1, k) ? fx(fixed, i, j + 1, k, x, g, nx) : t;
                    double u = st.u[q], v = st.v[q];
                    double advX = u >= 0 ? u * (t - tw) / dx : u * (te - t) / dx;
                    double advY = v >= 0 ? v * (t - ts) / dy : v * (tn - t) / dy;
                    double adv = advX + advY
                            + AdvectionDiffusionSolver.advZ(st, i, j, k, t, g.dz[k]);
                    double dz = g.dz[k];
                    double diff = AdvectionDiffusionSolver.khAt(g, k) * (tw + te - 2.0 * t) / (dx * dx)
                                + AdvectionDiffusionSolver.khAt(g, k) * (ts + tn - 2.0 * t) / (dy * dy);
                    if (k + 1 < wl) {
                        double cv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
                        double tdn = x[idx(g, i, j, k + 1)];
                        // k=0 的顶面是**通量边界**（在 b 里），所以这里只有向下的那条边；
                        // 其余层是正常的两侧扩散。
                        diff += (k == 0) ? cv * (tdn - t) : cv * (x[idx(g, i, j, k - 1)] + tdn - 2.0 * t);
                    } else if (k > 0) {
                        double cv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
                        diff += cv * (x[idx(g, i, j, k - 1)] - t);   // 海底零通量
                    }
                    if (k == 0 && surfFluxSlopeWm2K != null) {
                        double cap = AdvectionDiffusionSolver.RHO0
                                * com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.C_OCEAN * g.dz[0];
                        // ★★ 2026-12-14：**AHC 遗留已删** —— 算子必须与右端一致：
                        //   右端 b = (Q0 − g·T0)/cap（无 f2），算子就只能是 −g·T/cap。
                        //   之前算子带 ahcFactor（T 接近 Tf 时 ÷150）⟹ 两边不一致 ⟹ BiCGSTAB 停滞、
                        //   高温区被推高（exit=cap、T 450–540 K 的直接原因）。
                        out[q] = adv - diff - surfFluxSlopeWm2K[j * nx + i] * t / cap;
                    } else {
                        out[q] = adv - diff;
                    }
                }
                for (int k = wl; k < nz; k++) out[idx(g, i, j, k)] = 0.0;
            }
        }
    }

    /**
     * ★★ P28（2026-12-14）：**守恒的稳态 T 算子** —— 与 {@code PrognosticT.run} 同一条离散。
     *
     * <p>为什么必须换：原 applyFluxBC 是"格心 + 本格 kv/dz²"的简化算子，
     * 跨混合层底（KV=9.65e-4 vs KV_DEEP=1e-4）时两侧通量不相等，
     * 实测无任何表面通量也能凭空造/毁 ~1e17 W 的热。生产 PrognosticT 用的是
     * **面通量形式**（divFlux 平流、面积加权水平扩散、共享面 km/dzm 垂向扩散），
     * 稳态算子必须逐项同式，否则既破坏热收支，也不可能与时间步进做 A/B。
     *
     * <p>约定：A·x = b。
     * <ul>
     *   <li>内部行：A·T = div(uT) − T·divU − KH∇²_hT − ∂_z(k ∂_zT) − src（= −tendency）</li>
     *   <li>自由表面行：再加 Robin 线性化项 −g·T/cap，右端 b=(Q0−g·T0)/cap</li>
     *   <li>结冰固定行：A·T = T（恒等），右端 b=Tf</li>
     * </ul>
     *
     * <p>★ 注意：src 现在进入算子（与 PrognosticT 一致），不再放右端。
     * 旧路径完全不动；只改 P28 的 solveFluxBC / solveFluxBCFreeze。
     */
    private static void applySteadyT(OceanGrid g, OceanState st, double[] x,
                                     boolean[] fixed, double[] surfFluxSlopeWm2K, double[] out) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        java.util.Arrays.fill(out, 0.0);
        double[] xf = x;
        if (g.zSeam) {
            // 全周期窗口：j=0 / j=ny-1 是接缝守卫行，T 的取值必须等于对侧物理行。
            // （速度场/层结字段由调用方在求解前同步；这里只镜像未知量 T。）
            xf = x.clone();
            for (int i = 0; i < nx; i++)
                for (int k = 0; k < nz; k++) {
                    xf[idx(g, i, 0, k)] = xf[idx(g, i, ny - 2, k)];
                    xf[idx(g, i, ny - 1, k)] = xf[idx(g, i, 1, k)];
                }
        }
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double t = xf[q];
                    if (k == 0 && fixed != null && fixed[js]) { out[q] = t; continue; }
                    // 1) 平流：与 PrognosticT 完全一致（面通量 divFlux + ADVECTIVE_FORM 修正）
                    double adv = AdvectionDiffusionSolver.divFlux(g, st, xf, i, j, k);
                    if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                        adv -= t * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                    }
                    // 2) 水平扩散：PrognosticT 的面面积加权形式
                    double tw = g.isWet(g.westOf(i), j, k) ? xf[idx(g, g.westOf(i), j, k)] : t;
                    double te = g.isWet(g.eastOf(i), j, k) ? xf[idx(g, g.eastOf(i), j, k)] : t;
                    double ts = g.isWet(i, j - 1, k) ? xf[idx(g, i, j - 1, k)] : t;
                    double tn = g.isWet(i, j + 1, k) ? xf[idx(g, i, j + 1, k)] : t;
                    double aj = g.cellAreaM2(j);
                    double an = 0.5 * (aj + g.cellAreaM2(Math.min(ny - 1, j + 1)));
                    double as = 0.5 * (aj + g.cellAreaM2(Math.max(0, j - 1)));
                    double khk = AdvectionDiffusionSolver.khAt(g, k);
                    double lapH = khk * ((aj * (te - t) / g.dx - aj * (t - tw) / g.dx) / (aj * g.dx)
                                       + (an * (tn - t) / g.dy - as * (t - ts) / g.dy) / (aj * g.dy));
                    // 3) 垂向扩散：共享面 km/dzm 的通量形式（与 PrognosticT 相同）
                    double lapZ;
                    if (k == 0) {
                        lapZ = 0.0;
                        if (1 < wl) {
                            double km = 0.5 * (AdvectionDiffusionSolver.kvAt(g, st, i, j, 0)
                                             + AdvectionDiffusionSolver.kvAt(g, st, i, j, 1));
                            double dzm = 0.5 * (g.dz[0] + g.dz[1]);
                            lapZ = km * (xf[idx(g, i, j, 1)] - t) / (dzm * g.dz[0]);
                        }
                    } else {
                        double dz = g.dz[k];
                        double kC = AdvectionDiffusionSolver.kvAt(g, st, i, j, k);
                        double kUp = AdvectionDiffusionSolver.kvAt(g, st, i, j, k - 1);
                        double kmT = 0.5 * (kC + kUp);
                        double dzmT = 0.5 * (dz + g.dz[k - 1]);
                        double fTop = kmT * (xf[idx(g, i, j, k - 1)] - t) / dzmT;
                        double fBot = 0.0;
                        if (k + 1 < wl) {
                            double kDn = AdvectionDiffusionSolver.kvAt(g, st, i, j, k + 1);
                            double kmB = 0.5 * (kC + kDn);
                            double dzmB = 0.5 * (dz + g.dz[k + 1]);
                            fBot = kmB * (t - xf[idx(g, i, j, k + 1)]) / dzmB;
                        }
                        lapZ = (fTop - fBot) / dz;
                    }
                    // 注意：源项 src 必须留在右端 b（Krylov 算子必须齐次！
                    // 若把它塞进 A·x，A(p) 会多出常数项，BiCGSTAB 立即停滞——实测 exit=maxiter。
                    double val = adv - lapH - lapZ;
                    if (k == 0 && surfFluxSlopeWm2K != null) {
                        double cap = AdvectionDiffusionSolver.RHO0
                                * com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.C_OCEAN * g.dz[0];
                        val -= surfFluxSlopeWm2K[js] * t / cap;
                    }
                    out[q] = val;
                }
            }
        }
    }

    /** 测试钩子（P28）：返回守恒稳态 T 算子的 A·x（不改状态）。 */
    public static double[] applySteadyTForTest(OceanGrid g, OceanState st, double[] x,
                                               boolean[] fixed, double[] slope) {
        double[] out = new double[x.length];
        applySteadyT(g, st, x, fixed, slope, out);
        return out;
    }

    /**
     * ★★ P28 步骤 2：稳态 T，**表面是 Neumann 通量**（不是 Dirichlet）。
     *
     * <p>方程：`0 = −∇·(uT) + ∇·(K∇T) + src + surfFlux/(ρ c_p Δz₀)·δ(k=0)`
     * <p>与旧 {@link #solve} 的区别只有一处：k=0 从"恒等行 + 右端 surfaceT"改成
     * "正常方程行 + 右端通量源"。旧路径完全不动。
     *
     * @param surfFluxWm2 每列的**开阔水净热通量** [W/m²]（由
     *        {@code AdvectionDiffusionSolver.openWaterSurfaceFluxWm2} 给出，与 ML 块同源）
     */
    public static double solveFluxBC(OceanGrid g, OceanState st, double[] src,
                                     double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                     int maxIter, double tol) {
        int n = g.nx * g.ny * g.nz;
        double[] x = st.t.clone();
        double[] b = new double[n];
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * g.nx + i;
                for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++) {
                    int q = idx(g, i, j, k);
                    double v = (src == null ? 0.0 : src[q]);
                    if (k == 0) {
                        // ★★ P28：**线性化 Robin 边界** Q(T) ≈ Q0 + g(T−T0)，g = dQ/dT（<0 才有负反馈）
                        double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                        double cap = AdvectionDiffusionSolver.RHO0
                                * com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.C_OCEAN * g.dz[0];
                        v += (surfFluxWm2[js] - gslope * st.t[st.idx(i, j, 0)]) / cap;
                    }
                    b[q] = v;
                }
            }
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], vv = new double[n], s = new double[n], tq = new double[n];
        double[] ax = new double[n];
        applySteadyT(g, st, x, null, surfFluxSlopeWm2K, ax);
        for (int q = 0; q < n; q++) r[q] = b[q] - ax[q];
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double r0 = norm(g, r), rn = r0;
        int it = 0;
        for (; it < maxIter && rn > tol; it++) {
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * vv[q]);
            applySteadyT(g, st, p, null, surfFluxSlopeWm2K, vv);
            double den = dot(g, rhat, vv);
            if (Math.abs(den) < 1e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * vv[q];
            if (norm(g, s) < tol) {
                for (int q = 0; q < n; q++) x[q] += alpha * p[q];
                rn = norm(g, s);
                break;
            }
            applySteadyT(g, st, s, null, surfFluxSlopeWm2K, tq);
            double tt = dot(g, tq, tq);
            if (tt < 1e-300) break;
            omega = dot(g, tq, s) / tt;
            for (int q = 0; q < n; q++) r[q] = s[q] - omega * tq[q];
            for (int q = 0; q < n; q++) x[q] += alpha * p[q] + omega * s[q];
            rho = rho1;
            rn = norm(g, r);
        }
        LAST_ITERS = it;
        LAST_MAX_F = rn;
        LAST_EXIT = (rn <= tol) ? "converged" : "maxiter";
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j))
                    for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++)
                        st.t[idx(g, i, j, k)] = x[idx(g, i, j, k)];
        if (g.zSeam) g.syncSeam(st);
        return rn;
    }

    // ==================================================================================
    // P28 步骤 3：稳态盐度（Picard：冻结源项 -> 解线性系统 -> 重算源）
    // ==================================================================================
    private static void applySalt(OceanGrid g, OceanState st, double[] x, double[] out) {
        applyFluxBC(g, st, x, out, null);
    }

    /** 稳态盐度：0 = -div(uS) + div(K grad S) + srcIce + srcRet + S*divU|k=0（源项由调用方冻结给出）。 */

    // ==================================================================================
    // P28 步骤 5：带**冻结约束**的稳态 T（活动集：开水面 Robin / 结冰面 Dirichlet=Tf）
    // ==================================================================================
    /**
     * @param tfCol 每列的冰点 [K]（由 S 决定）
     * @param iceRatePerS 输出：结冰面每列"海洋被迫吸走"的等效冰生成率 [m/s]（可为 0）
     */
    public static double solveFluxBCFreeze(OceanGrid g, OceanState st, double[] src,
                                           double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                           double[] tfCol, double[] iceRatePerS,
                                           int maxIter, double tol) {
        int nx = g.nx, ny = g.ny;
        boolean[] fixed = new boolean[nx * ny];
        double rn = 0;
        LAST_FREEZE_ROUNDS = 0;
        // ★★ 2026-12-14：非线性线性化点必须在整个活动集内固定（旧代码每次 core 都用
        //   更新后的 st.t 重算 Robin 常数，等于偷偷换了 Q0/gT0，活动集来回跳）。
        double[] tLin = st.t.clone();
        double[] axFree = new double[g.nx * g.ny * g.nz];
        // ★★ 活动集（**双向**：不只会加冻结列，也会把“放开了会变暖”的错误固定列放回自由水面）
        for (int outer = 0; outer < 20; outer++) {
            LAST_FREEZE_ROUNDS = outer + 1;
            rn = solveFluxBCCore(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCol, fixed, tLin, maxIter, tol);
            // 对当前解用【自由表面算子】算残差 RR = b_free − A_free·T。
            // 固定列把 x 钉在 Tf；若 RR>0，则放开它会被推向 Tf 以上 ⟹ 该约束无效，必须解冻。
            applySteadyT(g, st, st.t, null, surfFluxSlopeWm2K, axFree);
            int changed = 0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int q0 = st.idx(i, j, 0);
                    if (fixed[js]) {
                        double cap = AdvectionDiffusionSolver.RHO0
                                * com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.C_OCEAN * g.dz[0];
                        double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                        double bFree = (src == null ? 0.0 : src[q0])
                                + (surfFluxWm2[js] - gslope * tLin[q0]) / cap;
                        double rr = bFree - axFree[q0];
                        // 用近似对角把残差换成“放开后会高几 K”：>0.02 K 才解冻（避免求解器噪声翻面）。
                        double kv0 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 0);
                        double diagApprox = Math.abs(gslope) / cap;
                        if (1 < Math.min(g.nz, g.wetLayers[g.idx(i, j)])) {
                            double kv1 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 1);
                            diagApprox += 0.5 * (kv0 + kv1) / (0.5 * (g.dz[0] + g.dz[1]) * g.dz[0]);
                        }
                        double kh0 = AdvectionDiffusionSolver.khAt(g, 0);
                        diagApprox += 2.0 * kh0 / (g.dx * g.dx) + 2.0 * kh0 / (g.dy * g.dy);
                        diagApprox = Math.max(diagApprox, 1.0e-30);
                        if (rr > 0.02 * diagApprox) { fixed[js] = false; changed++; }
                    } else {
                        if (st.t[q0] < tfCol[js] - 1.0e-6) { fixed[js] = true; changed++; }
                    }
                }
            if (changed == 0) break;
        }
        int fixedCount = 0;
        for (boolean f : fixed) if (f) fixedCount++;
        LAST_FIXED_COLS = fixedCount;
        // ★★ 2026-12-14：结冰面的潜热源必须从【互补残差】给出，而不是“Tf 处的开阔水通量”。
        //   固定列把 T 钉在 Tf；自由算子在该点的残差 rr = b_free − A_free·T 即该列若不钉住
        //   会继续降温的速率。要维持 T=Tf，必须由结冰释放潜热 λ = −rr·cap（W/m²）。
        //   旧式 max(0,−q)/ρL 漏掉了海洋输运/扩散的贡献，且把 Tf 处的通量当成全部。
        if (iceRatePerS != null) {
            java.util.Arrays.fill(iceRatePerS, 0.0);
            applySteadyT(g, st, st.t, null, surfFluxSlopeWm2K, axFree);
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    if (!fixed[js]) continue;
                    int q0 = st.idx(i, j, 0);
                    double cap = AdvectionDiffusionSolver.RHO0
                            * OceanConstants.C_OCEAN * g.dz[0];
                    double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                    double bFree = (src == null ? 0.0 : src[q0])
                            + (surfFluxWm2[js] - gslope * tLin[q0]) / cap;
                    double rr = bFree - axFree[q0];
                    double lambda = Math.max(0.0, -rr * cap);       // W/m²，正=冻结释放给海洋
                    iceRatePerS[js] = lambda / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                }
        }
        return rn;
    }

    /**
     * ★★ P28 冰-海耦合入口（2026-12-15）：强制保留已有冰列的 Dirichlet 约束，其余列用双向活动集。
     * 输出每列的 Q_extra（保持 Tf 时海洋内部需要的面热通量）与 Q_lat（冰-海潜热通量）。
     *
     * @param iceMask    季节开始已有冰的列（true = 强制固定，不允许本轮解冻）
     * @param qExtraOut  输出：Q_extra [W/m²]，>0 = 需从表面向海洋输入热量（没有表面通量时的自由残差）
     * @param qLatOut    输出：Q_lat [W/m²]，>0 = 潜热向海洋释放（结冰/冰生长），<0 = 融冰吸热
     * @param fixedOut   输出：本轮最终固定列掩码（含已有冰列与新冻结列）
     */
    public static double solveFluxBCFreezeCoupled(OceanGrid g, OceanState st, double[] src,
                                                  double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                                  double[] tfCol, boolean[] iceMask,
                                                  double[] qExtraOut, double[] qLatOut,
                                                  boolean[] fixedOut, int maxIter, double tol) {
        int nx = g.nx, ny = g.ny;
        boolean[] fixed = (iceMask == null) ? new boolean[nx * ny] : iceMask.clone();
        double rn = 0;
        LAST_FREEZE_ROUNDS = 0;
        double[] tLin = st.t.clone();
        double[] axFree = new double[g.nx * g.ny * g.nz];
        double[] axNoSurf = new double[g.nx * g.ny * g.nz];
        for (int outer = 0; outer < 20; outer++) {
            LAST_FREEZE_ROUNDS = outer + 1;
            rn = solveFluxBCCore(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCol, fixed, tLin, maxIter, tol);
            applySteadyT(g, st, st.t, null, surfFluxSlopeWm2K, axFree);
            int changed = 0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int q0 = st.idx(i, j, 0);
                    boolean mandatory = iceMask != null && iceMask[js];
                    if (fixed[js]) {
                        if (mandatory) continue;
                        double cap = AdvectionDiffusionSolver.RHO0
                                * OceanConstants.C_OCEAN * g.dz[0];
                        double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                        double bFree = (src == null ? 0.0 : src[q0])
                                + (surfFluxWm2[js] - gslope * tLin[q0]) / cap;
                        double rr = bFree - axFree[q0];
                        double kv0 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 0);
                        double diagApprox = Math.abs(gslope) / cap;
                        if (1 < Math.min(g.nz, g.wetLayers[g.idx(i, j)])) {
                            double kv1 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 1);
                            diagApprox += 0.5 * (kv0 + kv1)
                                    / (0.5 * (g.dz[0] + g.dz[1]) * g.dz[0]);
                        }
                        double kh0 = AdvectionDiffusionSolver.khAt(g, 0);
                        diagApprox += 2.0 * kh0 / (g.dx * g.dx) + 2.0 * kh0 / (g.dy * g.dy);
                        diagApprox = Math.max(diagApprox, 1.0e-30);
                        if (rr > 0.02 * diagApprox) { fixed[js] = false; changed++; }
                    } else {
                        if (st.t[q0] < tfCol[js] - 1.0e-6) { fixed[js] = true; changed++; }
                    }
                }
            if (changed == 0) break;
        }
        int fixedCount = 0;
        for (boolean b : fixed) if (b) fixedCount++;
        LAST_FIXED_COLS = fixedCount;
        applySteadyT(g, st, st.t, null, null, axNoSurf);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                if (fixedOut != null) fixedOut[js] = fixed[js];
                if (!fixed[js]) continue;
                int q0 = st.idx(i, j, 0);
                double cap = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * g.dz[0];
                double qExtra = (axNoSurf[q0] - (src == null ? 0.0 : src[q0])) * cap;
                double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                double qOpenTf = surfFluxWm2[js] + gslope * (tfCol[js] - tLin[q0]);
                double qLat = qExtra - qOpenTf;
                if (qExtraOut != null) qExtraOut[js] = qExtra;
                if (qLatOut != null) qLatOut[js] = qLat;
            }
        return rn;
    }

    /**
     * ★★ P28（2026-12-15）：带**全深度**冰点约束的稳态 T（表面 Robin + 逐格 T≥Tf 活动集）。
     *
     * <p>为什么要有全深度：只约束 k=0 时，完整的 P28 动量/淡水对齐后实测出现 100+ 个内部格点
     * T<Tf（最坏 -19.8 K），因为 Production 的 PrognosticT 每个子步都在全深度钳制 T≥Tf；
     * 新稳态 T 若只在表面冻结，就不是同一个约束系统。这里把 k=0 的冰面约束和 k>=1 的
     * 内部冰点约束一起做活动集。对固定内部格点，用自由算子的残差给出维持 Tf 必需的潜热源
     *   H = (A_free·Tf - src - storage(T_prev/dt) - frac*(q+iceW-gq*tLin)/capMl)·rho0·c·dz  [W/m²]
     * 只累计 H>0 的部分，并换算成当季 frazil 冰体积，交给调用方的冰模块记账（不静默丢热）。
     * （选项 2 后内部行同样含 frac 表面通量项，表面是否固定不再门控内部 RHS。）
     *
     * <p>surface iceMask 列仍强制固定；内部格点没有强制掩码，全部双向活动集。
     *
     * @param interiorFrazilOut 每列当季因内部过冷结冰生成的冰体积 [m，格平均]（可 null）
     * @param dt                季节长度 [s]（用于潜热→冰厚度；<=0 时不计 frazil）
     */
    public static double solveFluxBCFreezeAll(OceanGrid g, OceanState st, double[] src,
                                               double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                               double[] tfCol, boolean[] iceMask,
                                               double[] qExtraOut, double[] qLatOut,
                                               boolean[] fixedOut, double[] interiorFrazilOut,
                                               double dt, int maxIter, double tol) {
        return solveFreezeAllGeneral(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCol, iceMask,
                qExtraOut, qLatOut, fixedOut, interiorFrazilOut, null, null, dt, maxIter, tol);
    }

    /**
     * ★★ P28 季节 T 储存版：
     *   (T − T_prev)/dt = −adv + lapH + lapZ + src + Q_surf/cap·δ(k=0)
     * ⟹ (A_steady + I/dt)·T = src + Q_surf_const/cap + T_prev/dt。
     * 冻结/冰面活动集与全深度 Tf 约束逻辑与 {@link #solveFluxBCFreezeAll} 相同；
     * 固定行仍为 T=Tf，其所需潜热/表面热通量按季节方程的自由残差计算。
     */
    public static double solveSeasonalTFreezeAll(OceanGrid g, OceanState st, double[] src,
                                                 double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                                 double[] tfCol, boolean[] iceMask,
                                                 double[] prevT, double[] qExtraOut, double[] qLatOut,
                                                 boolean[] fixedOut, double[] interiorFrazilOut,
                                                 double dt, int maxIter, double tol) {
        return solveFreezeAllGeneral(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCol, iceMask,
                qExtraOut, qLatOut, fixedOut, interiorFrazilOut, null, prevT, dt, maxIter, tol);
    }

    /**
     * 季节 T 稳态解 + 冰-海界面通量（2026-12-16 通量耦合第 1 版）：
     * iceOceanFluxWm2[js] 是冰盖列从冰侧稳态导热算出的底部通量（网格平均 W/m²，正=进入海洋）。
     * 自由冰列把该通量作为表面通量的一部分；固定（冻结）冰列的 qLat = qExtra - qOpen - qCond。
     */
    public static double solveSeasonalTFreezeAllFlux(OceanGrid g, OceanState st, double[] src,
                                                     double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                                     double[] tfCol, boolean[] iceMask,
                                                     double[] prevT, double[] qExtraOut, double[] qLatOut,
                                                     boolean[] fixedOut, double[] interiorFrazilOut,
                                                     double[] iceOceanFluxWm2, double dt,
                                                     int maxIter, double tol) {
        return solveFreezeAllGeneral(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCol, iceMask,
                qExtraOut, qLatOut, fixedOut, interiorFrazilOut, iceOceanFluxWm2,
                prevT, dt, maxIter, tol);
    }

    private static double solveFreezeAllGeneral(OceanGrid g, OceanState st, double[] src,
                                                double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                                double[] tfCol, boolean[] iceMask,
                                                double[] qExtraOut, double[] qLatOut,
                                                boolean[] fixedOut, double[] interiorFrazilOut,
                                                double[] iceOceanFluxWm2,
                                                double[] prevT, double dt, int maxIter, double tol) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        int n = nx * ny * nz;
        boolean[] fixedCell = new boolean[n];
        double[] tfCell = new double[n];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                tfCell[st.idx(i, j, 0)] = tfCol[js];
                for (int k = 1; k < wl; k++) tfCell[st.idx(i, j, k)] = FreezingPoint.kelvin(st.s[st.idx(i, j, k)]);
                if (iceMask != null && iceMask[js]) fixedCell[st.idx(i, j, 0)] = true;
            }
        double rn = 0;
        LAST_FREEZE_ROUNDS = 0;
        double[] tLin = st.t.clone();
        double[] axFree = new double[n];
        double[] axNoSurf = new double[n];
        boolean outerMask = AdvectionDiffusionSolver.P28_TMASK_OUTER_ON;
        int outerSlot = AdvectionDiffusionSolver.P28_TMASK_OUTER_SLOT;
        if (outerMask) {
            boolean[] inM = AdvectionDiffusionSolver.P28_TMASK_OUTER_IN[outerSlot];
            for (int q = 0; q < n; q++) fixedCell[q] = inM[q];
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    if (iceMask != null && iceMask[js]) fixedCell[st.idx(i, j, 0)] = true;
                }
        }
        final boolean[] outerInputMask = outerMask ? fixedCell.clone() : null;
        // outerMask 已经由外层给定固定 T 活动集，不能再走 T mask tape 的 baseT/baseRes
        // 重放路径：实测该路径给记录/重放一致的“假小残差”但 Newton 残差下降慢 10×；
        // 关掉 T mask tape 后与 lockh=false 的真实地图 FD 导数逐位同结果（19.4→0.54/4 步）。
        boolean tmaskOn = !outerMask && !Boolean.getBoolean("eoh.p28.notmask");
        boolean noFreeze = Boolean.getBoolean("eoh.p28.notfreeze");
        boolean taddonly = Boolean.getBoolean("eoh.p28.taddonly");
        int viLastChanged = -1, viRounds = 0;
        boolean activeConverged = false;
        boolean tapeReplay = AdvectionDiffusionSolver.P28_HBRANCH_REPLAY && tmaskOn;
        boolean tapeRecord = AdvectionDiffusionSolver.P28_HBRANCH_RECORD && tmaskOn;
        int tkey = AdvectionDiffusionSolver.P28_CTX_SEASON * 64 + AdvectionDiffusionSolver.P28_CTX_TITER;
        if (tapeReplay) {
            int[] mask = (AdvectionDiffusionSolver.P28_TMASK_MAP == null) ? null
                    : AdvectionDiffusionSolver.P28_TMASK_MAP.get(tkey);
            if (mask == null)
                throw new IllegalStateException("P28 T active-set tape miss season="
                        + AdvectionDiffusionSolver.P28_CTX_SEASON + " titer=" + AdvectionDiffusionSolver.P28_CTX_TITER);
            for (int q = 0; q < n; q++) fixedCell[q] = mask[q] != 0;
            if (Boolean.getBoolean("eoh.p28.tdebug")) {
                int fc = 0; for (boolean b : fixedCell) if (b) fc++;
                System.out.println("P28TMASK P s=" + AdvectionDiffusionSolver.P28_CTX_SEASON + " ti="
                        + AdvectionDiffusionSolver.P28_CTX_TITER + " key=" + tkey + " fixed=" + fc);
            }
            LAST_FREEZE_ROUNDS = 1;
            if (P28EnergyLedger.ON) LAST_FIXED_CELL_MASK = fixedCell.clone();
            double[] baseT = (AdvectionDiffusionSolver.P28_TVEC_MAP == null) ? null
                    : AdvectionDiffusionSolver.P28_TVEC_MAP.get(tkey);
            double[] baseRes = (AdvectionDiffusionSolver.P28_TRES_MAP == null) ? null
                    : AdvectionDiffusionSolver.P28_TRES_MAP.get(tkey);
            if (baseT == null || baseRes == null)
                throw new IllegalStateException("P28 T vector tape miss season="
                        + AdvectionDiffusionSolver.P28_CTX_SEASON + " titer=" + AdvectionDiffusionSolver.P28_CTX_TITER);
            rn = solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                    fixedCell, tLin, prevT, dt, maxIter, tol, iceOceanFluxWm2, 1.0e-14,
                    baseT, baseRes, null);
            applyTCells(g, st, st.t, null, surfFluxSlopeWm2K, prevT, dt, axFree);
            applyTCells(g, st, st.t, null, null, prevT, dt, axNoSurf);
            for (int q = 0; q < n; q++) fixedCell[q] = mask[n + q] != 0;
        } else {
        int[] lastMaskUsed = null;
        boolean viUpdate = Boolean.getBoolean("eoh.p28.viupdate");
        double viZtol = Double.parseDouble(System.getProperty("eoh.p28.viztol", "1.0e-8"));
        boolean rslsExplicit = Boolean.getBoolean("eoh.p28.rslsExplicit");
        for (int outer = 0; outer < 40; outer++) {
            LAST_FREEZE_ROUNDS = outer + 1;
            if (P28EnergyLedger.ON) LAST_FIXED_CELL_MASK = fixedCell.clone();
            if (tapeRecord) {
                lastMaskUsed = new int[n];
                for (int q = 0; q < n; q++) lastMaskUsed[q] = fixedCell[q] ? 1 : 0;
            }
            if (rslsExplicit && !outerMask) {
                double[] tOldEx = st.t.clone();
                rn = solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                        fixedCell, tLin, prevT, dt, maxIter, tol, iceOceanFluxWm2);
                double[] tRed = st.t.clone();
                double[] axTmp = new double[n];
                double mOld = freeMerit(g, st, tOldEx, src, surfFluxWm2, surfFluxSlopeWm2K,
                        tfCell, tLin, prevT, dt, iceOceanFluxWm2, iceMask, axTmp);
                double[] trial = tOldEx.clone();
                double[] best = null;
                double bestM = mOld;
                double alpha = 1.0;
                for (int ls = 0; ls < 12; ls++) {
                    for (int j = 1; j < ny - 1; j++)
                        for (int i = 0; i < nx; i++) {
                            if (!g.isWet(i, j)) continue;
                            int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                            for (int k = 0; k < wl; k++) {
                                int q = st.idx(i, j, k);
                                if (fixedCell[q]) trial[q] = tfCell[q];
                                else trial[q] = Math.max(tfCell[q],
                                        tOldEx[q] + alpha * (tRed[q] - tOldEx[q]));
                            }
                        }
                    double m = freeMerit(g, st, trial, src, surfFluxWm2, surfFluxSlopeWm2K,
                            tfCell, tLin, prevT, dt, iceOceanFluxWm2, iceMask, axTmp);
                    if (Double.isFinite(m) && m < bestM) { bestM = m; best = trial.clone(); }
                    if (best != null && bestM < mOld) break;
                    alpha *= 0.5;
                }
                if (best != null) {
                    System.arraycopy(best, 0, st.t, 0, n);
                    if (g.zSeam) g.syncSeam(st);
                }
                double[] tAcc = st.t.clone();
                double[] res = new double[n];
                solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                        null, tLin, prevT, dt, 0, 1.0, iceOceanFluxWm2,
                        -1.0, tAcc, null, res);
                int changedEx = 0;
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                        int js = j * nx + i;
                        for (int k = 0; k < wl; k++) {
                            int q = st.idx(i, j, k);
                            double F = -res[q];
                            boolean act = tAcc[q] <= tfCell[q] + 1.0e-8 && F > 0.0;
                            if (k == 0 && iceMask != null && iceMask[js]) act = true;
                            if (act != fixedCell[q]) { fixedCell[q] = act; changedEx++; }
                        }
                    }
                viLastChanged = changedEx;
                viRounds = outer + 1;
                if (changedEx == 0) {
                    // active set 不变：用该 mask 再做一次 reduced solve，保证最终 T 是 reduced 解。
                    rn = solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                            fixedCell, tLin, prevT, dt, maxIter, tol, iceOceanFluxWm2);
                    activeConverged = true;
                    if (Boolean.getBoolean("eoh.p28.rslsExplicitDbg")) {
                        int fcEx = 0;
                        for (boolean b : fixedCell) if (b) fcEx++;
                        System.out.println("P28RSLSX s=" + AdvectionDiffusionSolver.P28_CTX_SEASON
                                + " rounds=" + (outer + 1) + " fixed=" + fcEx
                                + " merit=" + bestM);
                    }
                    break;
                }
                continue;
            }
            boolean rsls = Boolean.getBoolean("eoh.p28.rsls");
            double[] tOldR = rsls ? st.t.clone() : null;
            boolean[] clipMask = null;
            rn = solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                    fixedCell, tLin, prevT, dt, maxIter, tol, iceOceanFluxWm2);
            if (rsls && Boolean.parseBoolean(
                    System.getProperty("eoh.p28.rslsline", "true"))) {
                double[] tNew = st.t.clone();
                double[] d = new double[n];
                for (int q = 0; q < n; q++) d[q] = tNew[q] - tOldR[q];
                double[] axTmp = new double[n];
                double[] trial = new double[n];
                double mOld = freeMerit(g, st, tOldR, src, surfFluxWm2,
                        surfFluxSlopeWm2K, tfCell, tLin, prevT, dt, iceOceanFluxWm2,
                        iceMask, axTmp);
                double bestM = mOld;
                double[] best = null;
                boolean[] clipTrial = new boolean[n];
                boolean[] bestClip = null;
                double alpha = 1.0;
                for (int ls = 0; ls < 8; ls++) {
                    System.arraycopy(tOldR, 0, trial, 0, n);
                    java.util.Arrays.fill(clipTrial, false);
                    for (int j = 1; j < ny - 1; j++)
                        for (int i = 0; i < nx; i++) {
                            if (!g.isWet(i, j)) continue;
                            int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                            for (int k = 0; k < wl; k++) {
                                int q = idx(g, i, j, k);
                                double v = tOldR[q] + alpha * d[q];
                                if (v < tfCell[q]) clipTrial[q] = true;
                                trial[q] = Math.max(tfCell[q], v);
                            }
                        }
                    double m = freeMerit(g, st, trial, src, surfFluxWm2,
                            surfFluxSlopeWm2K, tfCell, tLin, prevT, dt, iceOceanFluxWm2,
                            iceMask, axTmp);
                    if (m < bestM) {
                        bestM = m;
                        best = trial.clone();
                        bestClip = clipTrial.clone();
                        break;
                    }
                    alpha *= 0.5;
                }
                if (best != null) System.arraycopy(best, 0, st.t, 0, n);
                clipMask = bestClip;
            }
            applyTCells(g, st, st.t, null, surfFluxSlopeWm2K, prevT, dt, axFree);
            applyTCells(g, st, st.t, null, null, prevT, dt, axNoSurf);
            if (noFreeze) break; // 诊断：冻结 T 活动集，只保留 iceMask 强制列
            boolean[] viPrevMask = (Boolean.getBoolean("eoh.p28.vidbg") && outer >= 38)
                    ? fixedCell.clone() : null;
            int changed = 0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                    int q0 = st.idx(i, j, 0);
                    boolean mandatory = iceMask != null && iceMask[js];
                    if (clipMask != null && clipMask[q0] && !fixedCell[q0]) {
                        fixedCell[q0] = true;
                        changed++;
                    }
                    double iceW = (iceOceanFluxWm2 == null) ? 0.0 : iceOceanFluxWm2[js];
                    double hMl = mlDepth(g, st, i, j);
                    double capMl = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * hMl;
                    // 表面：保留原有双向活动集/强制冰列逻辑；Q 已按 ML 分摊
                    if (fixedCell[q0]) {
                        if (!mandatory && !taddonly) {
                            double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                            double bFree = (src == null ? 0.0 : src[q0])
                                    + (surfFluxWm2[js] + iceW - gslope * tLin[q0]) / capMl
                                    + storagePrev(prevT, dt, q0);
                            double rr = bFree - axFree[q0];
                            double kv0 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 0);
                            double diagApprox = Math.abs(gslope) / capMl;
                            if (prevT != null && dt > 0.0) diagApprox += 1.0 / dt;
                            if (1 < wl) {
                                double kv1 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 1);
                                diagApprox += 0.5 * (kv0 + kv1)
                                        / (0.5 * (g.dz[0] + g.dz[1]) * g.dz[0]);
                            }
                            double kh0 = AdvectionDiffusionSolver.khAt(g, 0);
                            diagApprox += 2.0 * kh0 / (g.dx * g.dx) + 2.0 * kh0 / (g.dy * g.dy);
                            diagApprox = Math.max(diagApprox, 1.0e-30);
                            if (Boolean.getBoolean("eoh.p28.maskdiag")
                                    && AdvectionDiffusionSolver.P28_CTX_SEASON
                                            == Integer.getInteger("eoh.p28.maskdiag.season", 1)
                                    && q0 == Integer.getInteger("eoh.p28.maskdiag.q", 44))
                                System.out.println("P28MASKDIAG S surf q=" + q0
                                        + " T=" + st.t[q0] + " Tf=" + tfCol[js]
                                        + " rr=" + rr + " diag=" + diagApprox
                                        + " free=" + (rr > 0.02 * diagApprox));
                            if (rr > (viUpdate ? 0.0 : 0.02 * diagApprox)) { fixedCell[q0] = false; changed++; }
                        }
                    } else if (st.t[q0] < tfCol[js] - 1.0e-6) {
                        fixedCell[q0] = true; changed++;
                    } else if ((rsls || viUpdate)
                            && st.t[q0] <= tfCol[js] + (viUpdate ? viZtol : 1.0e-6)) {
                        // PETSc-VI 语义：投影到 bound 且 F>0（rr<0）即为 active。
                        // RSLS 投影后 T 可能正好等于 Tf，旧条件只看 T<Tf 会漏掉 active。
                        double gslope = (surfFluxSlopeWm2K == null) ? 0.0
                                : surfFluxSlopeWm2K[js];
                        double bFree = (src == null ? 0.0 : src[q0])
                                + (surfFluxWm2[js] + iceW - gslope * tLin[q0]) / capMl
                                + storagePrev(prevT, dt, q0);
                        double rr = bFree - axFree[q0];
                        double kv0 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 0);
                        double diagApprox = Math.abs(gslope) / capMl;
                        if (prevT != null && dt > 0.0) diagApprox += 1.0 / dt;
                        if (1 < wl) {
                            double kv1 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 1);
                            diagApprox += 0.5 * (kv0 + kv1)
                                    / (0.5 * (g.dz[0] + g.dz[1]) * g.dz[0]);
                        }
                        double kh0 = AdvectionDiffusionSolver.khAt(g, 0);
                        diagApprox += 2.0 * kh0 / (g.dx * g.dx)
                                + 2.0 * kh0 / (g.dy * g.dy);
                        diagApprox = Math.max(diagApprox, 1.0e-30);
                        if (viUpdate ? rr < 0.0 : rr <= 0.02 * diagApprox) {
                            fixedCell[q0] = true; changed++;
                        }
                    }
                    if (Boolean.getBoolean("eoh.p28.maskdiag")
                            && AdvectionDiffusionSolver.P28_CTX_SEASON
                                    == Integer.getInteger("eoh.p28.maskdiag.season", 1)
                            && q0 == Integer.getInteger("eoh.p28.maskdiag.q", 44)
                            && !fixedCell[q0])
                        System.out.println("P28MASKDIAG S free q=" + q0
                                + " T=" + st.t[q0] + " Tf=" + tfCol[js]);
                    // 内部：T≥Tf(S) 双向活动集。若表面是开水面，ML 内的
                    // 大气通量按同一权重进入自由算子/右端；冰列（表面固定）没有这项。
                    double dep = g.dz[0];
                    for (int k = 1; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        if (clipMask != null && clipMask[q] && !fixedCell[q]) {
                            fixedCell[q] = true;
                            changed++;
                        }
                        double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                        dep += frac * g.dz[k];
                        if (fixedCell[q]) {
                            double axUse = axFree[q];
                            double bFree = (src == null ? 0.0 : src[q])
                                    + storagePrev(prevT, dt, q);
                            if (frac > 0.0) {
                                double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                                bFree += frac * (surfFluxWm2[js] + iceW - gslope * tLin[q0]) / capMl;
                            }
                            double rr = bFree - axUse;
                            double dg = diagAt(g, st, i, j, k)
                                    + ((prevT != null && dt > 0.0) ? 1.0 / dt : 0.0);
                            if (Boolean.getBoolean("eoh.p28.maskdiag")
                                    && AdvectionDiffusionSolver.P28_CTX_SEASON
                                            == Integer.getInteger("eoh.p28.maskdiag.season", 1)
                                    && q == Integer.getInteger("eoh.p28.maskdiag.q", 44))
                                System.out.println("P28MASKDIAG I fix q=" + q
                                        + " T=" + st.t[q] + " Tf=" + tfCell[q]
                                        + " rr=" + rr + " dg=" + dg
                                        + " free=" + (rr > 0.0));
                            if (!taddonly && rr > 0.0) { fixedCell[q] = false; changed++; }
                        } else if (st.t[q] < tfCell[q] - 1.0e-6) {
                            fixedCell[q] = true; changed++;
                        } else if ((rsls || viUpdate)
                                && st.t[q] <= tfCell[q] + (viUpdate ? viZtol : 1.0e-6)) {
                            double axUse = axFree[q];
                            double bFree = (src == null ? 0.0 : src[q])
                                    + storagePrev(prevT, dt, q);
                            if (frac > 0.0) {
                                double gslope = (surfFluxSlopeWm2K == null) ? 0.0
                                        : surfFluxSlopeWm2K[js];
                                bFree += frac * (surfFluxWm2[js] + iceW
                                        - gslope * tLin[q0]) / capMl;
                            }
                            double rr = bFree - axUse;
                            if (rr < 0.0) { fixedCell[q] = true; changed++; }
                        }
                        if (Boolean.getBoolean("eoh.p28.maskdiag")
                                && AdvectionDiffusionSolver.P28_CTX_SEASON
                                        == Integer.getInteger("eoh.p28.maskdiag.season", 1)
                                && q == Integer.getInteger("eoh.p28.maskdiag.q", 44)
                                && !fixedCell[q])
                            System.out.println("P28MASKDIAG I free q=" + q
                                    + " T=" + st.t[q] + " Tf=" + tfCell[q]);
                    }
                }
            viLastChanged = changed;
            viRounds = outer + 1;
            if (viPrevMask != null) {
                int cnt = 0;
                StringBuilder sb = new StringBuilder();
                for (int q = 0; q < n; q++)
                    if (viPrevMask[q] != fixedCell[q]) {
                        cnt++;
                        if (cnt <= 8) sb.append(" [q=").append(q).append(' ')
                                .append(viPrevMask[q] ? "fix->free" : "free->fix")
                                .append(" T=").append(st.t[q])
                                .append(" tf=").append(tfCell[q]).append(']');
                    }
                System.out.println("P28VICHG outer=" + outer + " s="
                        + AdvectionDiffusionSolver.P28_CTX_SEASON + " cnt=" + cnt + sb);
            }
            if (outerMask) {
                boolean[] outM = AdvectionDiffusionSolver.P28_TMASK_OUTER_OUT[outerSlot];
                for (int q = 0; q < n; q++) outM[q] = fixedCell[q];
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int js = j * nx + i;
                        if (iceMask != null && iceMask[js]) outM[st.idx(i, j, 0)] = true;
                    }
                System.arraycopy(outerInputMask, 0, fixedCell, 0, n);
                break;
            }
            if (changed == 0) { activeConverged = true; break; }
        }
        if (!activeConverged && !outerMask && !noFreeze
                && Boolean.getBoolean("eoh.p28.feasiblefallback")) {
            // 防循环兜底（诊断臂，默认关）：从当前 mask 重解，
            // 然后只加不减地把仍低于 Tf 的自由格固定，
            // 直到一次解对所有自由格都满足 T>=Tf（恰好一致的 mask）。
            rn = solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                    fixedCell, tLin, prevT, dt, maxIter, tol, iceOceanFluxWm2);
            for (int rr2 = 0; rr2 < 40; rr2++) {
                int added = 0;
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++) {
                        if (!g.isWet(i, j)) continue;
                        int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                        for (int k = 0; k < wl; k++) {
                            int q = st.idx(i, j, k);
                            if (!fixedCell[q] && st.t[q] < tfCell[q] - 1.0e-6) {
                                fixedCell[q] = true;
                                added++;
                            }
                        }
                    }
                if (added == 0) { activeConverged = true; break; }
                rn = solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                        fixedCell, tLin, prevT, dt, maxIter, tol, iceOceanFluxWm2);
            }
            viLastChanged = activeConverged ? 0 : -1;
            if (Boolean.getBoolean("eoh.p28.vidbg"))
                System.out.println("P28FALLBACK s=" + AdvectionDiffusionSolver.P28_CTX_SEASON
                        + " converged=" + activeConverged);
        }
        if (tapeRecord) {
            int[] outMask = new int[n];
            int[] solveMask = new int[n];
            for (int q = 0; q < n; q++) {
                solveMask[q] = (lastMaskUsed != null && lastMaskUsed[q] != 0) ? 1 : 0;
                outMask[q] = fixedCell[q] ? 1 : 0;
            }
            // Base residual r_base = b - A*T_base for the mask actually used in the
            // last linear solve; replay subtracts it so T_base is reproduced exactly
            // at same state while the O(eps) residual still carries the derivative.
            boolean[] solveMaskB = new boolean[n];
            for (int q = 0; q < n; q++) solveMaskB[q] = solveMask[q] != 0;
            double[] rBase = new double[n];
            int svIters = LAST_ITERS; double svMaxF = LAST_MAX_F, svLim = LAST_LIM;
            String svExit = LAST_EXIT;
            solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                    solveMaskB, tLin, prevT, dt, 0, tol, iceOceanFluxWm2, 1.0,
                    st.t, null, rBase);
            LAST_ITERS = svIters; LAST_MAX_F = svMaxF; LAST_LIM = svLim; LAST_EXIT = svExit;
            int[] mask = new int[2 * n];
            for (int q = 0; q < n; q++) {
                mask[q] = solveMask[q];
                mask[n + q] = outMask[q];
            }
            if (AdvectionDiffusionSolver.P28_TMASK_MAP == null)
                AdvectionDiffusionSolver.P28_TMASK_MAP = new java.util.HashMap<>();
            AdvectionDiffusionSolver.P28_TMASK_MAP.put(tkey, mask);
            if (AdvectionDiffusionSolver.P28_TVEC_MAP == null)
                AdvectionDiffusionSolver.P28_TVEC_MAP = new java.util.HashMap<>();
            if (AdvectionDiffusionSolver.P28_TLIM_MAP == null)
                AdvectionDiffusionSolver.P28_TLIM_MAP = new java.util.HashMap<>();
            AdvectionDiffusionSolver.P28_TVEC_MAP.put(tkey, st.t.clone());
            if (AdvectionDiffusionSolver.P28_TRES_MAP == null)
                AdvectionDiffusionSolver.P28_TRES_MAP = new java.util.HashMap<>();
            AdvectionDiffusionSolver.P28_TRES_MAP.put(tkey, rBase);
            if (Boolean.getBoolean("eoh.p28.tdebug")) {
                int fc = 0; for (int q = 0; q < n; q++) if (mask[q] != 0) fc++;
                System.out.println("P28TMASK R s=" + AdvectionDiffusionSolver.P28_CTX_SEASON + " ti="
                        + AdvectionDiffusionSolver.P28_CTX_TITER + " key=" + tkey + " fixed=" + fc + " rn=" + rn
                        + " lim=" + LAST_LIM);
            }
        }
        }
        if (Boolean.getBoolean("eoh.p28.vidbg")) {
            int fcv = 0;
            for (boolean b : fixedCell) if (b) fcv++;
            System.out.println("P28VI s=" + AdvectionDiffusionSolver.P28_CTX_SEASON
                    + " ti=" + AdvectionDiffusionSolver.P28_CTX_TITER
                    + " rounds=" + viRounds + " lastChanged=" + viLastChanged
                    + " fixed=" + fcv + " converged=" + (viLastChanged == 0)
                    + " outerMask=" + outerMask);
        }
        if (AdvectionDiffusionSolver.P28_TMASK_CAPTURE_ON
                && AdvectionDiffusionSolver.P28_TMASK_CAPTURE_NEXT != null) {
            boolean[] cap = AdvectionDiffusionSolver.P28_TMASK_CAPTURE_NEXT[
                    AdvectionDiffusionSolver.P28_TMASK_CAPTURE_SLOT];
            if (cap != null && cap.length == n)
                System.arraycopy(fixedCell, 0, cap, 0, n);
        }
        int fixedCols = 0, fixedCells = 0;
        for (boolean b : fixedCell) if (b) fixedCells++;
        applyTCells(g, st, st.t, null, null, prevT, dt, axNoSurf);
        applyTCells(g, st, st.t, null, surfFluxSlopeWm2K, prevT, dt, axFree);
        if (interiorFrazilOut != null) java.util.Arrays.fill(interiorFrazilOut, 0.0);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q0 = st.idx(i, j, 0);
                if (fixedCell[q0]) fixedCols++;
                if (fixedOut != null) fixedOut[js] = fixedCell[q0];
                double cap = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * g.dz[0];
                double qExtra = (axNoSurf[q0] - (src == null ? 0.0 : src[q0])
                        - storagePrev(prevT, dt, q0)) * cap;
                if (fixedCell[q0]) {
                    double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                    double qOpenTf = surfFluxWm2[js] + gslope * (tfCol[js] - tLin[q0]);
                    if (qExtraOut != null) qExtraOut[js] = qExtra;
                    if (qLatOut != null) qLatOut[js] = qExtra - qOpenTf
                            - (iceOceanFluxWm2 == null ? 0.0 : iceOceanFluxWm2[js]);
                }
                if (interiorFrazilOut != null && dt > 0.0) {
                    int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                    double hMl = mlDepth(g, st, i, j);
                    double capMl = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * hMl;
                    double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                    double dep = g.dz[0];
                    double latentWm2 = 0.0;
                    for (int k = 1; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                        dep += frac * g.dz[k];
                        if (!fixedCell[q]) continue;
                        // 选项2之后：内部固定行的自由方程同样含 frac 表面通量项，
                        // 所以无论表面是否固定都按 axFree - src - storage - bExtra 计算。
                        double bExtra = frac > 0.0
                                ? frac * (surfFluxWm2[js]
                                        + (iceOceanFluxWm2 == null ? 0.0 : iceOceanFluxWm2[js])
                                        - gslope * tLin[q0]) / capMl : 0.0;
                        double qv = (axFree[q] - (src == null ? 0.0 : src[q])
                                - storagePrev(prevT, dt, q) - bExtra)
                                * AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * g.dz[k];
                        if (qv > 0.0) latentWm2 += qv;
                    }
                    if (latentWm2 > 0.0) {
                        interiorFrazilOut[js] += latentWm2 * dt
                                / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                    }
                }
            }
        LAST_FIXED_COLS = fixedCols;
        LAST_FIXED_CELLS = fixedCells;
        ProcessTrace trace=TRACE.get();
        if (trace!=null && prevT!=null) {
            double[][] d=trace.delta[trace.season];
            System.arraycopy(st.t,0,trace.solvedT[trace.season],0,n);
            trace.recordAdvection(g,st,true,dt);
            applyTCells(g,st,st.t,null,null,null,0,d[0]);
            for (int j=1;j<ny-1;j++) for (int i=0;i<nx;i++) {
                if (!g.isWet(i,j)) continue;
                int js=j*nx+i, q0=st.idx(i,j,0);
                double ml=mlDepth(g,st,i,j), top=0;
                double flux=surfFluxWm2[js]+(iceOceanFluxWm2==null?0:iceOceanFluxWm2[js])
                        +(surfFluxSlopeWm2K==null?0:surfFluxSlopeWm2K[js])*(st.t[q0]-tLin[q0]);
                for (int k=0;k<Math.min(nz,g.wetLayers[g.idx(i,j)]);k++) {
                    int q=st.idx(i,j,k);
                    double frac=Math.max(0,Math.min(g.dz[k],ml-top))/g.dz[k]; top+=g.dz[k];
                    d[0][q]*=-dt;
                    d[1][q]=fixedCell[q]?0:dt*((src==null?0:src[q])+frac*flux
                            /(AdvectionDiffusionSolver.RHO0*OceanConstants.C_OCEAN*ml));
                    // Fixed rows replace, rather than supplement, the free transport equation.
                    d[2][q]=fixedCell[q]?st.t[q]-prevT[q]-d[0][q]:0;
                }
            }
        }
        int cdj = Integer.getInteger("eoh.p28.coldebug", -1);
        if (cdj >= 0 && cdj < ny && g.isWet(0, cdj)) {
            int cjs = cdj * nx;
            int cq0 = st.idx(0, cdj, 0);
            int cwl = Math.min(nz, g.wetLayers[g.idx(0, cdj)]);
            int cfc = 0;
            StringBuilder cf = new StringBuilder();
            for (int ck = 0; ck < cwl; ck++) {
                boolean f = fixedCell[st.idx(0, cdj, ck)];
                if (f) { cfc++; cf.append(ck).append(','); }
            }
            System.out.println("P28COL s=" + AdvectionDiffusionSolver.P28_CTX_SEASON
                    + " ti=" + AdvectionDiffusionSolver.P28_CTX_TITER
                    + " j=" + cdj + " fixed=" + cfc + " layers=[" + cf + "]"
                    + " T0=" + st.t[cq0] + " Tf=" + tfCell[cq0]
                    + " q=" + surfFluxWm2[cjs]
                    + " iceW=" + (iceOceanFluxWm2 == null ? 0.0 : iceOceanFluxWm2[cjs])
                    + " qExtra=" + (qExtraOut == null ? 0.0 : qExtraOut[cjs])
                    + " qLat=" + (qLatOut == null ? 0.0 : qLatOut[cjs])
                    + " intFrazil=" + (interiorFrazilOut == null ? 0.0 : interiorFrazilOut[cjs]));
        }
        return rn;
    }

    /**
     * 显式 season T 残差评估（新 RSLS solver 专用，默认路径不调用）：
     * 给定当前 T（st.t）、activeMask 与上一季 T（prevT），按与 solveFreezeAllGeneral
     * 相同的自由算子/源项计算 F = A*T - b，并返回：
     *   residualOut[q] = active ? (T - Tf) : F
     *   freeResidualOut[q] = F（所有湿格；用于 KKT active 重建）
     *   tfCellOut/tfCol、qExtra/qLat/fixed/interiorFrazil（与旧 solver 结尾同式）。
     * 默认路径不设置 P28_EXPLICIT_T_ON，因此此方法不改变旧行为。
     */
    public static void evaluateExplicitSeasonT(OceanGrid g, OceanState st, double[] src,
                                               double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                               double[] tfCol, boolean[] activeMask,
                                               double[] prevT, double dt,
                                               double[] iceOceanFluxWm2,
                                               double[] qExtraOut, double[] qLatOut,
                                               boolean[] fixedOut, double[] interiorFrazilOut,
                                               double[] residualOut, double[] freeResidualOut,
                                               double[] tfCellOut) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        int n = nx * ny * nz;
        double[] tfCell = new double[n];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                tfCell[st.idx(i, j, 0)] = tfCol[js];
                for (int k = 1; k < wl; k++)
                    tfCell[st.idx(i, j, k)] = FreezingPoint.kelvin(st.s[st.idx(i, j, k)]);
            }
        boolean[] fixedCell = new boolean[n];
        for (int q = 0; q < n; q++) fixedCell[q] = activeMask != null && activeMask[q];
        double[] tLin = st.t.clone();
        double[] res = new double[n];
        solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell,
                null, tLin, prevT, dt, 0, 1.0, iceOceanFluxWm2, -1.0,
                st.t.clone(), null, res);
        if (residualOut != null) java.util.Arrays.fill(residualOut, 0.0);
        if (freeResidualOut != null) java.util.Arrays.fill(freeResidualOut, 0.0);
        if (tfCellOut != null) java.util.Arrays.fill(tfCellOut, 0.0);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    // 统一量纲：自由行 F=A*T-b 为 K/s，乘 dt 得到 K 当量的季节残差，
                    // 与 active 行的 T-Tf（K）可直接放进同一个残差/范数。
                    double F = -res[q] * dt; // res = b - A*T
                    if (freeResidualOut != null) freeResidualOut[q] = F;
                    if (tfCellOut != null) tfCellOut[q] = tfCell[q];
                    if (residualOut != null)
                        residualOut[q] = fixedCell[q] ? (st.t[q] - tfCell[q]) : F;
                }
            }
        int fixedCols = 0, fixedCells = 0;
        for (boolean b : fixedCell) if (b) fixedCells++;
        double[] axNoSurf = new double[n], axFree = new double[n];
        applyTCells(g, st, st.t, null, null, prevT, dt, axNoSurf);
        applyTCells(g, st, st.t, null, surfFluxSlopeWm2K, prevT, dt, axFree);
        if (interiorFrazilOut != null) java.util.Arrays.fill(interiorFrazilOut, 0.0);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int q0 = st.idx(i, j, 0);
                if (fixedCell[q0]) fixedCols++;
                if (fixedOut != null) fixedOut[js] = fixedCell[q0];
                double cap = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * g.dz[0];
                double qExtra = (axNoSurf[q0] - (src == null ? 0.0 : src[q0])
                        - storagePrev(prevT, dt, q0)) * cap;
                if (fixedCell[q0]) {
                    double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                    double qOpenTf = surfFluxWm2[js] + gslope * (tfCol[js] - tLin[q0]);
                    if (qExtraOut != null) qExtraOut[js] = qExtra;
                    if (qLatOut != null) qLatOut[js] = qExtra - qOpenTf
                            - (iceOceanFluxWm2 == null ? 0.0 : iceOceanFluxWm2[js]);
                }
                if (interiorFrazilOut != null && dt > 0.0) {
                    int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                    double hMl = mlDepth(g, st, i, j);
                    double capMl = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * hMl;
                    double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                    double dep = g.dz[0];
                    double latentWm2 = 0.0;
                    for (int k = 1; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                        dep += frac * g.dz[k];
                        if (!fixedCell[q]) continue;
                        double bExtra = frac > 0.0
                                ? frac * (surfFluxWm2[js]
                                        + (iceOceanFluxWm2 == null ? 0.0 : iceOceanFluxWm2[js])
                                        - gslope * tLin[q0]) / capMl : 0.0;
                        double qv = (axFree[q] - (src == null ? 0.0 : src[q])
                                - storagePrev(prevT, dt, q) - bExtra)
                                * AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * g.dz[k];
                        if (qv > 0.0) latentWm2 += qv;
                    }
                    if (latentWm2 > 0.0) {
                        interiorFrazilOut[js] += latentWm2 * dt
                                / (OceanConstants.RHO_ICE * OceanConstants.L_FUSION);
                    }
                }
            }
        LAST_FIXED_COLS = fixedCols;
        LAST_FIXED_CELLS = fixedCells;
    }

    /** 混合层厚度 [m]（与生产 ML 块同一诊断 h；已限定在柱深内）。 */
    private static double mlDepth(OceanGrid g, OceanState st, int i, int j) {
        int js = j * g.nx + i;
        return Math.max(g.dz[0], Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
    }

    /** 全深度固定行版本：与 {@link #applySteadyT} 同式，但 fixedCell 可为任意层。
     *  表面通量按 ML 厚度分摊到 ML 覆盖的层（生产 phase2 的同权形式）。
     *  选项 2 后表面固定只固定 k=0 行；ML 内层仍按 frac 接收表面 Robin 项，不再按表面是否固定门控。
     */
    private static void applyTCells(OceanGrid g, OceanState st, double[] x,
                                    boolean[] fixedCell, double[] surfFluxSlopeWm2K,
                                    double[] prevT, double dt, double[] out) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        java.util.Arrays.fill(out, 0.0);
        double[] xf = x;
        if (g.zSeam) {
            xf = x.clone();
            for (int i = 0; i < nx; i++)
                for (int k = 0; k < nz; k++) {
                    xf[idx(g, i, 0, k)] = xf[idx(g, i, ny - 2, k)];
                    xf[idx(g, i, ny - 1, k)] = xf[idx(g, i, 1, k)];
                }
        }
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                int q0 = idx(g, i, j, 0);
                double hMl = mlDepth(g, st, i, j);
                double capMl = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * hMl;
                double dep = 0.0;
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                    dep += frac * g.dz[k];
                    double t = xf[q];
                    if (fixedCell != null && fixedCell[q]) { out[q] = t; continue; }
                    double adv = AdvectionDiffusionSolver.divFlux(g, st, xf, i, j, k);
                    if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                        adv -= t * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                    }
                    double tw = g.isWet(g.westOf(i), j, k) ? xf[idx(g, g.westOf(i), j, k)] : t;
                    double te = g.isWet(g.eastOf(i), j, k) ? xf[idx(g, g.eastOf(i), j, k)] : t;
                    double ts = g.isWet(i, j - 1, k) ? xf[idx(g, i, j - 1, k)] : t;
                    double tn = g.isWet(i, j + 1, k) ? xf[idx(g, i, j + 1, k)] : t;
                    double aj = g.cellAreaM2(j);
                    double an = 0.5 * (aj + g.cellAreaM2(Math.min(ny - 1, j + 1)));
                    double as = 0.5 * (aj + g.cellAreaM2(Math.max(0, j - 1)));
                    double khk = AdvectionDiffusionSolver.khAt(g, k);
                    double lapH = khk * ((aj * (te - t) / g.dx - aj * (t - tw) / g.dx) / (aj * g.dx)
                                       + (an * (tn - t) / g.dy - as * (t - ts) / g.dy) / (aj * g.dy));
                    double lapZ;
                    if (k == 0) {
                        lapZ = 0.0;
                        if (1 < wl) {
                            double km = 0.5 * (AdvectionDiffusionSolver.kvAt(g, st, i, j, 0)
                                             + AdvectionDiffusionSolver.kvAt(g, st, i, j, 1));
                            double dzm = 0.5 * (g.dz[0] + g.dz[1]);
                            lapZ = km * (xf[idx(g, i, j, 1)] - t) / (dzm * g.dz[0]);
                        }
                    } else {
                        double dz = g.dz[k];
                        double kC = AdvectionDiffusionSolver.kvAt(g, st, i, j, k);
                        double kUp = AdvectionDiffusionSolver.kvAt(g, st, i, j, k - 1);
                        double kmT = 0.5 * (kC + kUp);
                        double dzmT = 0.5 * (dz + g.dz[k - 1]);
                        double fTop = kmT * (xf[idx(g, i, j, k - 1)] - t) / dzmT;
                        double fBot = 0.0;
                        if (k + 1 < wl) {
                            double kDn = AdvectionDiffusionSolver.kvAt(g, st, i, j, k + 1);
                            double kmB = 0.5 * (kC + kDn);
                            double dzmB = 0.5 * (dz + g.dz[k + 1]);
                            fBot = kmB * (t - xf[idx(g, i, j, k + 1)]) / dzmB;
                        }
                        lapZ = (fTop - fBot) / dz;
                    }
                    double val = adv - lapH - lapZ;
                    if (surfFluxSlopeWm2K != null && frac > 0.0) {
                        // 与生产 ML 块同权：Q 均摊到 ML 内各层，Robin 斜率同样乘 frac。
                        // 选项2：表面是否被 active-set/冰固定不再改变内部层通量（只固定表面行）。
                        val -= frac * surfFluxSlopeWm2K[js] * xf[q0] / capMl;
                    }
                    if (prevT != null && dt > 0.0) val += t / dt;
                    out[q] = val;
                }
            }
    }

    /**
     * P28 能量门：在最终季节 T 上把自由格 T 方程逐项积分成能量 [J]。
     * 只做诊断；不改变任何状态。表式与 {@link #applyTCells} 逐项同源：
     *   (T-prevT)/dt = -adv + lapH + lapZ + src + frac*(q + gq*(T-tLin))/capMl。
     * 固定格（表面冰列/内部 Tf）不满足这个方程，只将其储能单独记为 fixed storage。
     * 调用方必须传入最终求解所用的 prevT、tLin、fixed 以及同一个 dt。
     */
    public static void budgetSeasonalT(OceanGrid g, OceanState st, double[] src,
                                       double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                       double[] prevT, double[] tLin, boolean[] fixedCell,
                                       double dt, double[] iceOceanFluxWm2, double[] qExtraWm2) {
        if (!P28EnergyLedger.ON || prevT == null || dt <= 0.0) return;
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double[] xf = st.t;
        if (g.zSeam) {
            xf = st.t.clone();
            for (int i = 0; i < nx; i++)
                for (int k = 0; k < nz; k++) {
                    xf[idx(g, i, 0, k)] = xf[idx(g, i, ny - 2, k)];
                    xf[idx(g, i, ny - 1, k)] = xf[idx(g, i, 1, k)];
                }
        }
        double rhoCp = AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA;
        double advJ = 0.0, diffHJ = 0.0, diffVJ = 0.0, srcJ = 0.0, surfJ = 0.0;
        double storageFreeJ = 0.0, storageFixedJ = 0.0;
        double fAdvJ = 0.0, fDiffHJ = 0.0, fDiffVJ = 0.0, fSrcJ = 0.0, fSurfJ = 0.0;
        double sAdvJ = 0.0, sDiffHJ = 0.0, sDiffVJ = 0.0, sSrcJ = 0.0, sSurfJ = 0.0, sStoreJ = 0.0;
        double dAdvJ = 0.0, dDiffHJ = 0.0, dDiffVJ = 0.0, dSrcJ = 0.0, dSurfJ = 0.0, dStoreJ = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                int q0 = idx(g, i, j, 0);
                boolean surfFixed = fixedCell != null && fixedCell[q0];
                double tSurf = xf[q0];
                double hMl = mlDepth(g, st, i, j);
                double capMl = rhoCp * hMl;
                double dep = 0.0;
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                    dep += frac * g.dz[k];
                    double t = xf[q];
                    double aj = g.cellAreaM2(j);
                    double vol = rhoCp * g.dz[k] * aj;
                    double storage = (t - prevT[q]) * vol;
                    boolean isFixed = fixedCell != null && fixedCell[q];
                    if (isFixed) storageFixedJ += storage;
                    double adv = AdvectionDiffusionSolver.divFlux(g, st, xf, i, j, k);
                    if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                        adv -= t * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                    }
                    double tw = g.isWet(g.westOf(i), j, k) ? xf[idx(g, g.westOf(i), j, k)] : t;
                    double te = g.isWet(g.eastOf(i), j, k) ? xf[idx(g, g.eastOf(i), j, k)] : t;
                    double ts = g.isWet(i, j - 1, k) ? xf[idx(g, i, j - 1, k)] : t;
                    double tn = g.isWet(i, j + 1, k) ? xf[idx(g, i, j + 1, k)] : t;
                    double an = 0.5 * (aj + g.cellAreaM2(Math.min(ny - 1, j + 1)));
                    double as = 0.5 * (aj + g.cellAreaM2(Math.max(0, j - 1)));
                    double khk = AdvectionDiffusionSolver.khAt(g, k);
                    double lapH = khk * ((aj * (te - t) / g.dx - aj * (t - tw) / g.dx) / (aj * g.dx)
                                       + (an * (tn - t) / g.dy - as * (t - ts) / g.dy) / (aj * g.dy));
                    double lapZ;
                    if (k == 0) {
                        lapZ = 0.0;
                        if (1 < wl) {
                            double km = 0.5 * (AdvectionDiffusionSolver.kvAt(g, st, i, j, 0)
                                             + AdvectionDiffusionSolver.kvAt(g, st, i, j, 1));
                            double dzm = 0.5 * (g.dz[0] + g.dz[1]);
                            lapZ = km * (xf[idx(g, i, j, 1)] - t) / (dzm * g.dz[0]);
                        }
                    } else {
                        double dz = g.dz[k];
                        double kC = AdvectionDiffusionSolver.kvAt(g, st, i, j, k);
                        double kUp = AdvectionDiffusionSolver.kvAt(g, st, i, j, k - 1);
                        double kmT = 0.5 * (kC + kUp);
                        double dzmT = 0.5 * (dz + g.dz[k - 1]);
                        double fTop = kmT * (xf[idx(g, i, j, k - 1)] - t) / dzmT;
                        double fBot = 0.0;
                        if (k + 1 < wl) {
                            double kDn = AdvectionDiffusionSolver.kvAt(g, st, i, j, k + 1);
                            double kmB = 0.5 * (kC + kDn);
                            double dzmB = 0.5 * (dz + g.dz[k + 1]);
                            fBot = kmB * (t - xf[idx(g, i, j, k + 1)]) / dzmB;
                        }
                        lapZ = (fTop - fBot) / dz;
                    }
                    double advTerm = -adv * vol * dt;
                    double diffHTerm = lapH * vol * dt;
                    double diffVTerm = lapZ * vol * dt;
                    double srcTerm = src == null ? 0.0 : src[q] * vol * dt;
                    double surfTerm = 0.0;
                    if (surfFixed && k == 0) {
                        // 表面固定列的 Dirichlet 边界有效热通量由求解器 qExtra 给出；必须计入该列顶层的能量账。
                        if (qExtraWm2 != null) {
                            surfTerm = qExtraWm2[js] * aj * dt;
                        }
                    } else if (surfFluxSlopeWm2K != null && frac > 0.0) {
                        // 选项2：表面固定只影响 k=0 的约束行；ML 内层仍按 frac 接收表面通量。
                        double qflux = surfFluxWm2[js] + (iceOceanFluxWm2 == null ? 0.0 : iceOceanFluxWm2[js])
                                + surfFluxSlopeWm2K[js]
                                * (tSurf - (tLin == null ? tSurf : tLin[q0]));
                        surfTerm = frac * qflux / capMl * vol * dt;
                    }
                    if (isFixed) {
                        if (surfFixed) {
                            if (k == 0) {
                                sAdvJ += advTerm;
                                sDiffHJ += diffHTerm;
                                sDiffVJ += diffVTerm;
                                sSrcJ += srcTerm;
                                sSurfJ += surfTerm;
                                sStoreJ += storage;
                            } else {
                                dAdvJ += advTerm;
                                dDiffHJ += diffHTerm;
                                dDiffVJ += diffVTerm;
                                dSrcJ += srcTerm;
                                dSurfJ += surfTerm;
                                dStoreJ += storage;
                            }
                        } else {
                            fAdvJ += advTerm;
                            fDiffHJ += diffHTerm;
                            fDiffVJ += diffVTerm;
                            fSrcJ += srcTerm;
                            fSurfJ += surfTerm;
                        }
                    } else {
                        advJ += advTerm;
                        diffHJ += diffHTerm;
                        diffVJ += diffVTerm;
                        srcJ += srcTerm;
                        surfJ += surfTerm;
                        storageFreeJ += storage;
                    }
                }
            }
        P28EnergyLedger.addOceanProcess(advJ, diffHJ, diffVJ, srcJ, surfJ,
                storageFreeJ, storageFixedJ);
        P28EnergyLedger.addOceanProcessFixed(fAdvJ, fDiffHJ, fDiffVJ, fSrcJ, fSurfJ,
                storageFixedJ - sStoreJ - dStoreJ);
        P28EnergyLedger.addOceanProcessFixedSurface(sAdvJ, sDiffHJ, sDiffVJ, sSrcJ, sSurfJ,
                sStoreJ);
        P28EnergyLedger.addOceanProcessFixedSurfaceDeep(dAdvJ, dDiffHJ, dDiffVJ, dSrcJ, dSurfJ,
                dStoreJ);
    }

    /** (T−T_prev)/dt 的源侧项；prevT==null 时退化为稳态。 */
    private static double storagePrev(double[] prevT, double dt, int q) {
        return (prevT != null && dt > 0.0) ? prevT[q] / dt : 0.0;
    }

    /** 全深度固定行的 T 线性求解（surface Robin 线性化与 free 行相同；可选季节储存）。 */
    /**
     * 投影 merit（Benson-Munson reduced-space active set 形式）：
     * F = A_free(T) - b_free；F_Omega_i = F_i if T_i>Tf_i else min(F_i,0)。
     * 仅数值诊断/候选；不改变物理方程。
     */
    private static double freeMerit(OceanGrid g, OceanState st, double[] T,
                                    double[] src, double[] surfFluxWm2,
                                    double[] surfFluxSlopeWm2K, double[] tfCell,
                                    double[] tLin, double[] prevT, double dt,
                                    double[] iceOceanFluxWm2, boolean[] iceMask,
                                    double[] ax) {
        applyTCells(g, st, T, null, surfFluxSlopeWm2K, prevT, dt, ax);
        double merit = 0.0;
        int nx = g.nx, ny = g.ny, nz = g.nz;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                int q0 = idx(g, i, j, 0);
                double hMl = mlDepth(g, st, i, j);
                double capMl = AdvectionDiffusionSolver.RHO0
                        * OceanConstants.C_OCEAN * hMl;
                double gslope = (surfFluxSlopeWm2K == null) ? 0.0
                        : surfFluxSlopeWm2K[js];
                double iceW = (iceOceanFluxWm2 == null) ? 0.0 : iceOceanFluxWm2[js];
                double dep = 0.0;
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                    dep += frac * g.dz[k];
                    double b = (src == null ? 0.0 : src[q]);
                    if (prevT != null && dt > 0.0) b += prevT[q] / dt;
                    if (frac > 0.0)
                        b += frac * (surfFluxWm2[js] + iceW - gslope * tLin[q0]) / capMl;
                    double F = ax[q] - b;
                    double x = T[q] - tfCell[q];
                    if (q == q0 && iceMask != null && iceMask[js]) continue;
                    double fOmega = x > 1.0e-9 ? F : Math.min(F, 0.0);
                    merit += fOmega * fOmega;
                }
            }
        return merit;
    }

    private static double solveFluxBCCoreCells(OceanGrid g, OceanState st, double[] src,
                                               double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                               double[] tfCell, boolean[] fixedCell, double[] tLin,
                                               double[] prevT, double dt, int maxIter, double tol,
                                               double[] iceOceanFluxWm2) {
        return solveFluxBCCoreCells(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCell, fixedCell,
                tLin, prevT, dt, maxIter, tol, iceOceanFluxWm2, -1.0, null, null, null);
    }

    private static double solveFluxBCCoreCells(OceanGrid g, OceanState st, double[] src,
                                               double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                               double[] tfCell, boolean[] fixedCell, double[] tLin,
                                               double[] prevT, double dt, int maxIter, double tol,
                                               double[] iceOceanFluxWm2, double absLimOverride,
                                               double[] xInit, double[] rhsOffset, double[] residualOut) {
        int nx = g.nx, ny = g.ny;
        int n = g.nx * g.ny * g.nz;
        double[] x = (xInit != null) ? xInit.clone() : st.t.clone();
        double[] b = new double[n];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                int q0 = idx(g, i, j, 0);
                double hMl = mlDepth(g, st, i, j);
                double capMl = AdvectionDiffusionSolver.RHO0 * OceanConstants.C_OCEAN * hMl;
                double dep = 0.0;
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double frac = Math.max(0.0, Math.min(g.dz[k], hMl - dep)) / g.dz[k];
                    dep += frac * g.dz[k];
                    double v = (src == null ? 0.0 : src[q]);
                    if (fixedCell != null && fixedCell[q]) {
                        v = tfCell[q];
                    } else {
                        if (prevT != null && dt > 0.0) v += prevT[q] / dt;
                        if (frac > 0.0) {
                            double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                            v += frac * (surfFluxWm2[js] + (iceOceanFluxWm2 == null ? 0.0 : iceOceanFluxWm2[js])
                                    - gslope * tLin[q0]) / capMl;
                        }
                    }
                    b[q] = v;
                }
            }
        if (rhsOffset != null)
            for (int q = 0; q < n; q++) b[q] -= rhsOffset[q];
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], vv = new double[n], s = new double[n], tq = new double[n];
        double[] ax = new double[n];
        applyTCells(g, st, x, fixedCell, surfFluxSlopeWm2K, prevT, dt, ax);
        for (int q = 0; q < n; q++) r[q] = b[q] - ax[q];
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double rn = norm(g, r);
        double r0 = rn;
        double lim = (absLimOverride > 0.0) ? absLimOverride : tol * Math.max(1.0, r0);
        LAST_LIM = lim;
        int it = 0;
        double best = rn; int stall = 0;
        for (; it < maxIter && rn > lim; it++) {
            if (rn < best * 0.9999) { best = rn; stall = 0; } else if (++stall > 100) break;
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1.0e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * vv[q]);
            applyTCells(g, st, p, fixedCell, surfFluxSlopeWm2K, prevT, dt, vv);
            double den = dot(g, rhat, vv);
            if (Math.abs(den) < 1.0e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * vv[q];
            if (norm(g, s) < lim) {
                for (int q = 0; q < n; q++) x[q] += alpha * p[q];
                rn = norm(g, s);
                break;
            }
            applyTCells(g, st, s, fixedCell, surfFluxSlopeWm2K, prevT, dt, tq);
            double tt = dot(g, tq, tq);
            if (tt < 1.0e-300) break;
            omega = dot(g, tq, s) / tt;
            for (int q = 0; q < n; q++) r[q] = s[q] - omega * tq[q];
            for (int q = 0; q < n; q++) x[q] += alpha * p[q] + omega * s[q];
            rho = rho1;
            rn = norm(g, r);
        }
        LAST_ITERS = it;
        LAST_MAX_F = rn;
        LAST_EXIT = (rn <= lim) ? "converged" : "cap";
        if (residualOut != null) {
            double[] axFin = new double[n];
            applyTCells(g, st, x, fixedCell, surfFluxSlopeWm2K, prevT, dt, axFin);
            for (int q = 0; q < n; q++) residualOut[q] = b[q] - axFin[q];
        }
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j))
                    for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++)
                        st.t[idx(g, i, j, k)] = x[idx(g, i, j, k)];
        if (g.zSeam) g.syncSeam(st);
        return rn;
    }

    /** P28 测试/耦合入口：给定固定的表面 Dirichlet 掩码，解一次通量边界 T 系统。 */
    public static double solveFluxBCWithMask(OceanGrid g, OceanState st, double[] src,
                                             double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                             boolean[] fixedMask, double[] tfCol,
                                             int maxIter, double tol) {
        return solveFluxBCCore(g, st, src, surfFluxWm2, surfFluxSlopeWm2K, tfCol,
                fixedMask, st.t.clone(), maxIter, tol);
    }

    /** 解一次（活动集固定后），fixed 列的 k=0 行是 Dirichlet=tfCol。 */
    private static double solveFluxBCCore(OceanGrid g, OceanState st, double[] src,
                                          double[] surfFluxWm2, double[] surfFluxSlopeWm2K,
                                          double[] tfCol, boolean[] fixed, double[] tLin,
                                          int maxIter, double tol) {
        int nx = g.nx, ny = g.ny;
        int n = g.nx * g.ny * g.nz;
        double[] x = st.t.clone();
        double[] b = new double[n];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double v = (src == null ? 0.0 : src[q]);
                    if (k == 0) {
                        if (fixed[js]) {
                            v = tfCol[js];    // 结冰面：Dirichlet（活动集，恒等行）
                        } else {
                            // 自由表面：Robin 线性化的常数项；固定邻居的列保留在算子中，
                            // 由恒等行 x=tf 耦合（不再做手工消元——两套写法必须严格等价，
                            // 旧消元还漏了垂向耦合与变系数面通量）。
                            double gslope = (surfFluxSlopeWm2K == null) ? 0.0 : surfFluxSlopeWm2K[js];
                            double cap = AdvectionDiffusionSolver.RHO0
                                    * com.EyeOfHarmonyBuffer.sim.ocean.staticcore.OceanConstants.C_OCEAN * g.dz[0];
                            v += (surfFluxWm2[js] - gslope * tLin[st.idx(i, j, 0)]) / cap;
                        }
                    }
                    b[q] = v;
                }
            }
        // 复用 solveFluxBC 的 Krylov 主体：临时把 b 塞进一个私有字段不优雅，
        // 这里直接内联一次 BiCGSTAB（与 solveFluxBC 同构）。
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], vv = new double[n], s = new double[n], tq = new double[n];
        double[] ax = new double[n];
        applySteadyT(g, st, x, fixed, surfFluxSlopeWm2K, ax);
        for (int q = 0; q < n; q++) r[q] = b[q] - ax[q];
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double rn = norm(g, r);
        double r0 = rn;
        double lim = tol * Math.max(1.0, r0);   // 相对容差（与已验证的 solveMasked 同口径）
        int it = 0;
        double best = rn; int stall = 0;
        for (; it < maxIter && rn > lim; it++) {
            // 2026-12-14（P28 冰+速度）：原 0.999/25 在非对称平流占优时过早判停滞（实测 77 次后 cap，
            // 但残差仅 1e-7）；把停滞判据放宽到 0.9999/100，让 BiCGSTAB 有更多机会压到 1e-8。
            if (rn < best * 0.9999) { best = rn; stall = 0; } else if (++stall > 100) break;
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * vv[q]);
            applySteadyT(g, st, p, fixed, surfFluxSlopeWm2K, vv);
            double den = dot(g, rhat, vv);
            if (Math.abs(den) < 1e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * vv[q];
            if (norm(g, s) < lim) {
                for (int q = 0; q < n; q++) x[q] += alpha * p[q];
                rn = norm(g, s);
                break;
            }
            applySteadyT(g, st, s, fixed, surfFluxSlopeWm2K, tq);
            double tt = dot(g, tq, tq);
            if (tt < 1e-300) break;
            omega = dot(g, tq, s) / tt;
            for (int q = 0; q < n; q++) r[q] = s[q] - omega * tq[q];
            for (int q = 0; q < n; q++) x[q] += alpha * p[q] + omega * s[q];
            rho = rho1;
            rn = norm(g, r);
        }
        LAST_ITERS = it; LAST_MAX_F = rn; LAST_EXIT = (rn <= lim) ? "converged" : "cap";
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j))
                    for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++)
                        st.t[idx(g, i, j, k)] = x[idx(g, i, j, k)];
        if (g.zSeam) g.syncSeam(st);
        return rn;
    }

    // ==================================================================================
    // P28 完整耦合：守恒稳态盐度（与 PrognosticSalinity 同一条离散）
    // ==================================================================================
    /** A·S = div(uS) − S·divU − KH∇²_hS − ∂_z(KV∂_zS)（与 PrognosticSalinity 逐项同式）。 */
    private static void applySteadyS(OceanGrid g, OceanState st, double[] x, double[] out) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        java.util.Arrays.fill(out, 0.0);
        double[] xf = x;
        if (g.zSeam) {
            xf = x.clone();
            for (int i = 0; i < nx; i++)
                for (int k = 0; k < nz; k++) {
                    xf[idx(g, i, 0, k)] = xf[idx(g, i, ny - 2, k)];
                    xf[idx(g, i, ny - 1, k)] = xf[idx(g, i, 1, k)];
                }
        }
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    double s = xf[q];
                    double adv = AdvectionDiffusionSolver.divFlux(g, st, xf, i, j, k);
                    if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                        adv -= s * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                    }
                    double lapH, lapZ;
                    if (PrognosticSalinity.SALT_DIFF_FLUX_FORM) {
                        lapH = AdvectionDiffusionSolver.horizontalDiffusionLapFlux(g, st, xf, i, j, k, s);
                        lapZ = AdvectionDiffusionSolver.verticalDiffusionLapFlux(g, st, xf, i, j, k, s);
                    } else {
                        double sw = g.isWet(g.westOf(i), j, k) ? xf[idx(g, g.westOf(i), j, k)] : s;
                        double se = g.isWet(g.eastOf(i), j, k) ? xf[idx(g, g.eastOf(i), j, k)] : s;
                        double ss = g.isWet(i, j - 1, k) ? xf[idx(g, i, j - 1, k)] : s;
                        double sn = g.isWet(i, j + 1, k) ? xf[idx(g, i, j + 1, k)] : s;
                        double sup = (k > 0) ? xf[idx(g, i, j, k - 1)] : s;
                        double sdn = (k + 1 < wl) ? xf[idx(g, i, j, k + 1)] : s;
                        lapH = AdvectionDiffusionSolver.khAt(g, k)
                                * ((sw + se - 2.0 * s) / (g.dx * g.dx)
                                 + (ss + sn - 2.0 * s) / (g.dy * g.dy));
                        double kv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (g.dz[k] * g.dz[k]);
                        lapZ = kv * (sup + sdn - 2.0 * s);
                    }
                    out[q] = adv - lapH - lapZ;
                }
            }
        }
    }

    /** 解守恒稳态 S（源项由调用方冻结给出，单位 psu/s）。 */
    public static double solveSteadySFlux(OceanGrid g, OceanState st, double[] srcPsuPerS,
                                          int maxIter, double tol) {
        int n = g.nx * g.ny * g.nz;
        if (g.zSeam) g.syncSeam(st);
        double[] x = st.s.clone();
        double[] b = new double[n];
        if (srcPsuPerS != null) System.arraycopy(srcPsuPerS, 0, b, 0, n);
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], vv = new double[n], s = new double[n], tq = new double[n];
        double[] ax = new double[n];
        applySteadyS(g, st, x, ax);
        for (int q = 0; q < n; q++) r[q] = b[q] - ax[q];
        // 只保留物理格点的残差；干格/守卫行不进 norm（与 T 求解器同口径）
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++) {
                if (g.isWet(i, j)) continue;
                for (int k = 0; k < g.nz; k++) r[idx(g, i, j, k)] = 0.0;
            }
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double rn = norm(g, r);
        double r0 = rn;
        double lim = tol * Math.max(1.0, r0);
        int it = 0;
        for (; it < maxIter && rn > lim; it++) {
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1.0e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * vv[q]);
            applySteadyS(g, st, p, vv);
            double den = dot(g, rhat, vv);
            if (Math.abs(den) < 1.0e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * vv[q];
            if (norm(g, s) < lim) {
                for (int q = 0; q < n; q++) x[q] += alpha * p[q];
                rn = norm(g, s);
                break;
            }
            applySteadyS(g, st, s, tq);
            double tt = dot(g, tq, tq);
            if (tt < 1.0e-300) break;
            omega = dot(g, tq, s) / tt;
            for (int q = 0; q < n; q++) r[q] = s[q] - omega * tq[q];
            for (int q = 0; q < n; q++) x[q] += alpha * p[q] + omega * s[q];
            rho = rho1;
            rn = norm(g, r);
        }
        LAST_ITERS = it;
        LAST_MAX_F = rn;
        LAST_EXIT = (rn <= lim) ? "converged" : "maxiter";
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j))
                    for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++)
                        st.s[idx(g, i, j, k)] = x[idx(g, i, j, k)];
        if (g.zSeam) g.syncSeam(st);
        return rn;
    }

    /** 季节储存项：在 applySteadyS 上加 S/dt（只加物理湿层）。 */
    private static void applySeasonalS(OceanGrid g, OceanState st, double[] x, double dt, double[] out) {
        applySteadyS(g, st, x, out);
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    out[q] += x[q] / dt;
                }
            }
    }

    /**
     * ★★ B（2026-12-14）：带季节储存的隐式盐度步：
     *   (S − S_prev)/dt = −adv + lapH + lapZ + src
     * ⟹ (A_transport + I/dt)·S = src + S_prev/dt。
     * 这样全球常数盐度零空间被 I/dt 消去，季节内净冰盐源由储存项吸收；盐守恒闭合。
     */
    public static double solveSeasonalSFlux(OceanGrid g, OceanState st, double[] prevS,
                                            double[] srcPsuPerS, double dt,
                                            int maxIter, double tol) {
        int n = g.nx * g.ny * g.nz;
        if (g.zSeam) g.syncSeam(st);
        double[] x = st.s.clone();
        double[] b = new double[n];
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = idx(g, i, j, k);
                    b[q] = (srcPsuPerS == null ? 0.0 : srcPsuPerS[q])
                            + (prevS == null ? 0.0 : prevS[q] / dt);
                }
            }
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], vv = new double[n], s = new double[n], tq = new double[n];
        double[] ax = new double[n];
        applySeasonalS(g, st, x, dt, ax);
        for (int q = 0; q < n; q++) r[q] = b[q] - ax[q];
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double rn = norm(g, r);
        double r0 = rn;
        double lim = tol * Math.max(1.0, r0);
        int it = 0;
        for (; it < maxIter && rn > lim; it++) {
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1.0e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * vv[q]);
            applySeasonalS(g, st, p, dt, vv);
            double den = dot(g, rhat, vv);
            if (Math.abs(den) < 1.0e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * vv[q];
            if (norm(g, s) < lim) {
                for (int q = 0; q < n; q++) x[q] += alpha * p[q];
                rn = norm(g, s);
                break;
            }
            applySeasonalS(g, st, s, dt, tq);
            double tt = dot(g, tq, tq);
            if (tt < 1.0e-300) break;
            omega = dot(g, tq, s) / tt;
            for (int q = 0; q < n; q++) r[q] = s[q] - omega * tq[q];
            for (int q = 0; q < n; q++) x[q] += alpha * p[q] + omega * s[q];
            rho = rho1;
            rn = norm(g, r);
        }
        LAST_ITERS = it;
        LAST_MAX_F = rn;
        LAST_EXIT = (rn <= lim) ? "converged" : "maxiter";
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j))
                    for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++)
                        st.s[idx(g, i, j, k)] = x[idx(g, i, j, k)];
        if (g.zSeam) g.syncSeam(st);
        ProcessTrace trace=TRACE.get();
        if (trace!=null) {
            double[][] d=trace.delta[trace.season];
            System.arraycopy(st.s,0,trace.solvedS[trace.season],0,n);
            trace.recordAdvection(g,st,false,dt);
            applySteadyS(g,st,st.s,d[3]);
            for (int q=0;q<n;q++) {
                d[3][q]*=-dt;
                d[4][q]=srcPsuPerS==null?0:dt*srcPsuPerS[q];
            }
        }
        return rn;
    }

    public static double solveSteadyS(OceanGrid g, OceanState st, double[] srcPsuPerS,
                                      int maxIter, double tol) {
        int n = g.nx * g.ny * g.nz;
        double[] x = st.s.clone();
        double[] r = new double[n], rhat = new double[n];
        double[] p = new double[n], vv = new double[n], s = new double[n], tq = new double[n];
        double[] ax = new double[n];
        applySalt(g, st, x, ax);
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++) {
                    int q = idx(g, i, j, k);
                    r[q] = (srcPsuPerS == null ? 0.0 : srcPsuPerS[q]) - ax[q];
                }
            }
        System.arraycopy(r, 0, rhat, 0, n);
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        double rn = norm(g, r);
        int it = 0;
        for (; it < maxIter && rn > tol; it++) {
            double rho1 = dot(g, rhat, r);
            if (Math.abs(rho) < 1e-300) break;
            double beta = (rho1 / rho) * (alpha / omega);
            for (int q = 0; q < n; q++) p[q] = r[q] + beta * (p[q] - omega * vv[q]);
            applySalt(g, st, p, vv);
            double den = dot(g, rhat, vv);
            if (Math.abs(den) < 1e-300) break;
            alpha = rho1 / den;
            for (int q = 0; q < n; q++) s[q] = r[q] - alpha * vv[q];
            if (norm(g, s) < tol) {
                for (int q = 0; q < n; q++) x[q] += alpha * p[q];
                rn = norm(g, s);
                break;
            }
            applySalt(g, st, s, tq);
            double tt = dot(g, tq, tq);
            if (tt < 1e-300) break;
            omega = dot(g, tq, s) / tt;
            for (int q = 0; q < n; q++) r[q] = s[q] - omega * tq[q];
            for (int q = 0; q < n; q++) x[q] += alpha * p[q] + omega * s[q];
            rho = rho1;
            rn = norm(g, r);
        }
        LAST_ITERS = it;
        LAST_MAX_F = rn;
        LAST_EXIT = (rn <= tol) ? "converged" : "maxiter";
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                if (g.isWet(i, j))
                    for (int k = 0; k < Math.min(g.nz, g.wetLayers[g.idx(i, j)]); k++)
                        st.s[idx(g, i, j, k)] = Math.max(0.0, Math.min(50.0, x[idx(g, i, j, k)]));
        return rn;
    }

}
