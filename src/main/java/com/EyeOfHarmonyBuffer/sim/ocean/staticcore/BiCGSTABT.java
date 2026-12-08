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
}
