package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * P0-21/P0-22 split 年映射内层的 T/S 预条件近似。
 *
 * <p>只做数值线性代数：近似 A^{-1}=-(I+L^{-1}S)（一季线性化，A=J-I，
 * J=B^{-1}S，B=L+S）。L 复用 split 季节 T/S 算子的离散项：
 * 体积通量 adv-divU、水平扩散 khAt、垂直扩散 kvAt、表面 Robin gq（T）；
 * 所有系数直接取自现有算子，不引入物理常数、不改变任何物理状态。
 *
 * <p>S 的守恒算子 L 有常数零空间，这里只用数值 gauges：固定第一个湿格点
 * z_ref=0，求解其余格点；gauge 不改变物理盐度，只消除线性系统的零空间。
 * 求解 L z = r/dt 用矩阵自由 BiCGSTAB；maxIter/tol 仅数值控制。
 */
public final class P28AnnualTSPreconditioner {
    private P28AnnualTSPreconditioner() {}

    public static int LAST_ITERS;
    public static double LAST_RES;
    private static final boolean P_STORAGE = Boolean.getBoolean("eoh.p28.precond.storage");
    private static final boolean P_NOK0 = Boolean.getBoolean("eoh.p28.precond.nok0");

    /** zT 输出：L_T^{-1}(rT/dt)，只对湿格点；调用方负责把 zT 加到 rT 上。 */
    public static void applyT(OceanGrid g, OceanState st, double[] rT, double[] zT,
                              double dt, double[] gqAvg, int maxIter, double tol) {
        solve(g, st, rT, zT, dt, gqAvg, false, maxIter, tol, null, P_STORAGE ? 1.0 : 0.0,
                P_NOK0);
    }

    /** P0-50: inactive/fixed-mask-aware T preconditioner; fixedT true 的分量从 reduced operator 移除。 */
    public static void applyT(OceanGrid g, OceanState st, double[] rT, double[] zT,
                              double dt, double[] gqAvg, int maxIter, double tol,
                              boolean[] fixedT) {
        solve(g, st, rT, zT, dt, gqAvg, false, maxIter, tol, fixedT,
                P_STORAGE ? 1.0 : 0.0, P_NOK0);
    }

    /** P0-78: shifted seasonal operator (A + shiftC/dt) solve for preconditioner composition tests. */
    public static void applyTShift(OceanGrid g, OceanState st, double[] rT, double[] zT,
                                   double dt, double[] gqAvg, int maxIter, double tol,
                                   boolean[] fixedT, double shiftC) {
        solve(g, st, rT, zT, dt, gqAvg, false, maxIter, tol, fixedT, shiftC, P_NOK0);
    }

    /** zS 输出：L_S^{-1}(rS/dt)（固定 ref gauge），调用方负责把 zS 加到 rS 上。 */
    public static void applyS(OceanGrid g, OceanState st, double[] rS, double[] zS,
                              double dt, int maxIter, double tol) {
        solve(g, st, rS, zS, dt, null, true, maxIter, tol, null, 0.0, P_NOK0);
    }

    /**
     * 显式 season T 层的 per-season block preconditioner：
     * 求解 (I + dt*L_s) z = rhs（free 分量；fixedT 分量 z=0）。
     * 与 applyT 的区别是包含 storage 的 I 项且跳过 k=0 的额外对角（与 applyTCells 对齐）。
     */
    public static void applySeasonT(OceanGrid g, OceanState st, double[] rhs, double[] z,
                                    double dt, double[] gq, int maxIter, double tol,
                                    boolean[] fixedT) {
        solve(g, st, rhs, z, dt, gq, false, maxIter, tol, fixedT, 1.0, true);
    }

    /** Frozen, source-free annual transport approximation D = sum_s dt L_s.
     * The advective-form surface W cancels exactly between divFlux and t divU. */
    static void annualTransport(OceanGrid g, OceanState[] states, double dt, double[] x, double[] y) {
        if (!AdvectionDiffusionSolver.ADVECTIVE_FORM || !VelocityProjection.FACES_READY || g.zSeam)
            throw new IllegalStateException("annual salt PC requires advective-form wall grid with faces");
        java.util.Arrays.fill(y,0);
        for (OceanState st:states) {
            for (int j=1;j<g.ny-1;j++) for(int i=0;i<g.nx;i++) {
                if (!g.isWet(i,j)) continue;
                for (int k=0;k<Math.min(g.nz,g.wetLayers[g.idx(i,j)]);k++) {
                    int q=st.idx(i,j,k);
                    double adv=AdvectionDiffusionSolver.divFlux(g,st,x,i,j,k)
                            -x[q]*AdvectionDiffusionSolver.divU(g,st,i,j,k);
                    double h=AdvectionDiffusionSolver.horizontalDiffusionLapFlux(g,st,x,i,j,k,x[q]);
                    double v=AdvectionDiffusionSolver.verticalDiffusionLapFlux(g,st,x,i,j,k,x[q]);
                    y[q]+=dt*(adv-h-v);
                }
            }
        }
    }

    private static void solve(OceanGrid g, OceanState st, double[] r, double[] z,
                              double dt, double[] gqAvg, boolean salinity,
                              int maxIter, double tol, boolean[] fixedT, double shiftC,
                              boolean skipK0) {
        int n = g.nx * g.ny * g.nz;
        java.util.Arrays.fill(z, 0.0);
        if (!(dt > 0.0)) { LAST_ITERS = 0; LAST_RES = 0.0; return; }
        int ref = -1;
        if (salinity) {
            outer:
            for (int j = 1; j < g.ny - 1; j++)
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    ref = st.idx(i, j, 0);
                    break outer;
                }
        }
        double[] b = new double[n];
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    b[q] = (fixedT != null && fixedT[q]) ? 0.0 : r[q] / dt;
                }
            }
        if (salinity && ref >= 0) b[ref] = 0.0;
        double[] x = new double[n], rr = b.clone(), rhat = rr.clone();
        double[] v = new double[n], p = new double[n], s = new double[n], t = new double[n];
        double bn = norm(rr);
        if (bn <= 0.0) { LAST_ITERS = 0; LAST_RES = 0.0; return; }
        double lim = tol * bn;
        double rho = 1.0, alpha = 1.0, omega = 1.0;
        int it = 0;
        double rn = bn;
        while (it < maxIter && rn > lim) {
            double rhoNew = dot(rhat, rr);
            if (Math.abs(rhoNew) < 1.0e-300) break;
            if (it == 0) { System.arraycopy(rr, 0, p, 0, n); }
            else {
                double beta = (rhoNew / rho) * (alpha / omega);
                for (int q = 0; q < n; q++) p[q] = rr[q] + beta * (p[q] - omega * v[q]);
            }
            applyL(g, st, p, gqAvg, salinity, ref, v, fixedT, dt, shiftC, skipK0);
            double den = dot(rhat, v);
            if (Math.abs(den) < 1.0e-300) break;
            alpha = rhoNew / den;
            for (int q = 0; q < n; q++) s[q] = rr[q] - alpha * v[q];
            if (norm(s) <= lim) {
                for (int q = 0; q < n; q++) x[q] += alpha * p[q];
                rn = norm(s);
                break;
            }
            applyL(g, st, s, gqAvg, salinity, ref, t, fixedT, dt, shiftC, skipK0);
            double tt = dot(t, t);
            if (tt < 1.0e-300) break;
            omega = dot(t, s) / tt;
            if (omega == 0.0) break;
            for (int q = 0; q < n; q++) {
                x[q] += alpha * p[q] + omega * s[q];
                rr[q] = s[q] - omega * t[q];
            }
            rho = rhoNew;
            rn = norm(rr);
            it++;
        }
        LAST_ITERS = it;
        LAST_RES = rn;
        if (Double.isFinite(rn)) System.arraycopy(x, 0, z, 0, n);
    }

    private static void applyL(OceanGrid g, OceanState st, double[] x, double[] gqAvg,
                               boolean salinity, int ref, double[] out, boolean[] fixedT,
                               double dt, double shiftC, boolean skipK0) {
        int nx = g.nx, ny = g.ny, nz = g.nz;
        java.util.Arrays.fill(out, 0.0);
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    if (fixedT != null && fixedT[q]) { out[q] = x[q]; continue; }
                    if (salinity && q == ref) { out[q] = x[q]; continue; }
                    double t = x[q];
                    double adv = AdvectionDiffusionSolver.divFlux(g, st, x, i, j, k);
                    if (AdvectionDiffusionSolver.ADVECTIVE_FORM)
                        adv -= t * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                    double lapH, lapZ;
                    if (!salinity || PrognosticSalinity.SALT_DIFF_FLUX_FORM) {
                        lapH = AdvectionDiffusionSolver.horizontalDiffusionLapFlux(
                                g, st, x, i, j, k, t);
                        lapZ = AdvectionDiffusionSolver.verticalDiffusionLapFlux(
                                g, st, x, i, j, k, t);
                    } else {
                        double sw = g.isWet(g.westOf(i), j, k)
                                ? x[st.idx(g.westOf(i), j, k)] : t;
                        double se = g.isWet(g.eastOf(i), j, k)
                                ? x[st.idx(g.eastOf(i), j, k)] : t;
                        double ss = g.isWet(i, j - 1, k)
                                ? x[st.idx(i, j - 1, k)] : t;
                        double sn = g.isWet(i, j + 1, k)
                                ? x[st.idx(i, j + 1, k)] : t;
                        double sup = (k > 0) ? x[st.idx(i, j, k - 1)] : t;
                        double sdn = (k + 1 < wl) ? x[st.idx(i, j, k + 1)] : t;
                        lapH = AdvectionDiffusionSolver.khAt(g, k)
                                * ((sw + se - 2.0 * t) / (g.dx * g.dx)
                                 + (ss + sn - 2.0 * t) / (g.dy * g.dy));
                        double kv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k)
                                / (g.dz[k] * g.dz[k]);
                        lapZ = kv * (sup + sdn - 2.0 * t);
                    }
                    double val = adv - lapH - lapZ;
                    if (salinity) {
                        int js = j * nx + i;
                        double fwB = st.iceSaltFlux[js];
                        double newWater = st.bulkIceWaterFlux[js];
                        double hMl = Math.max(g.dz[0], st.mixedLayerDepth[js]);
                        double hSrc = PrognosticSalinity.THIN_SURF_FW_ON
                                ? g.dz[0] : hMl;
                        boolean hit = PrognosticSalinity.THIN_SURF_FW_ON
                                ? (k == 0) : (g.zCenter[k] < hMl);
                        double dSrc = 0.0;
                        if (hit) {
                            double sCur = st.s[q];
                            boolean iceBranch = !(fwB < 0.0
                                    && sCur < OceanConstants.S_ICE_BULK);
                            double dIce = (iceBranch ? -fwB : 0.0)
                                    / (OceanConstants.RHO_REF * hSrc);
                            double dBulk = -newWater / (OceanConstants.RHO_REF * hSrc);
                            dSrc = dIce + dBulk;
                        }
                        if (k == 0)
                            dSrc += AdvectionDiffusionSolver.divU(g, st, i, j, 0);
                        val -= dSrc * x[q];
                    }
                    if (!salinity && gqAvg != null) {
                        int js = j * nx + i;
                        double hMl = Math.max(g.dz[0],
                                Math.min(st.mixedLayerDepth[js], g.columnDepthM(i, j)));
                        double capMl = AdvectionDiffusionSolver.RHO0
                                * OceanConstants.C_OCEAN * hMl;
                        double dep = 0.0;
                        for (int kk = 0; kk <= k; kk++) {
                            double frac = Math.max(0.0,
                                    Math.min(g.dz[kk], hMl - dep)) / g.dz[kk];
                            dep += frac * g.dz[kk];
                            if (kk == k) val -= frac * gqAvg[js]
                                    * x[st.idx(i, j, 0)] / capMl;
                        }
                    }
                    if (!salinity && k == 0 && !skipK0) {
                        double kv0 = AdvectionDiffusionSolver.kvAt(g, st, i, j, 0);
                        val += kv0 * x[q] / (0.5 * g.dz[0] * g.dz[0]);
                    }
                    if (!salinity && shiftC != 0.0 && dt > 0.0) val += shiftC * t / dt;
                    out[q] = val;
                }
            }
    }

    private static double dot(double[] a, double[] b) {
        double s = 0.0;
        for (int i = 0; i < a.length; i++) s += a[i] * b[i];
        return s;
    }

    private static double norm(double[] a) { return Math.sqrt(dot(a, a)); }
}
