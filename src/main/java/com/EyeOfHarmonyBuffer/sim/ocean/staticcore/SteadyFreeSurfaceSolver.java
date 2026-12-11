package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;

/**
 * B2-steady 的第一块：由稳态连续性解自由水面 eta。
 *
 * <p>当前 u/v 来自风生 psi，先算其散度 D0；再解势流修正 phi：
 *   ∇²phi = Fw/(rho H) - D0
 * 使总散度满足稳态连续性。然后由 r*u' = -g*grad(eta) 得
 *   eta = -r*phi/g
 * 这是稳态线性自由水面近似，不含时间步/重力波 CFL。
 */
public final class SteadyFreeSurfaceSolver {
    /**
     * ★★★ 2026-11-20（审计修复，**默认 ON**）：free-surface 求解后**逐行除去净经向体积输运**。
     *
     * <p>为什么必须有：`dv = ∂φ/∂y` 加在每一层，而 `Σ_i dv_i = ∂/∂y(∮φ dx)` 一般不为 0，
     * 会在每个纬度圈上造出一条全海盆的净输运（实测 +31.3° = +140.7 Sv）。闭合海盆里它必须为 0。
     *
     * <p>这不是新物理、没有新常数：只把 velocity 的纬向平均（= 那条假输运）扣掉。
     */
    public static boolean CLOSE_MERIDIONAL = true;

    public static final double RHO = 1027.8;
    public static final double G = 9.81;
    public static final double R_FRICTION = 1.0 / (4.0 * 86400.0);
    public static final double ALPHA = 1.7e-4;
    public static final double BETA = 7.6e-4;
    public static final double T_REF = 288.0;
    public static final double S_REF = 35.0;
    public static final double SOR = 0.2;
    /** DIAG (scratch only): skip adding the eta-driven velocity, to test whether it breaks 3D divergence. */
    public static boolean DIAG_NO_ETA_VEL = false;

    public static final class Result {
        public final int iterations;
        public final double residual;
        public final double etaMin, etaMax;
        Result(int it, double res, double mn, double mx) {
            iterations = it; residual = res; etaMin = mn; etaMax = mx;
        }
    }

    private SteadyFreeSurfaceSolver() {}

    public static Result solve(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta) {
        int nx = g.nx, ny = g.ny;
        double dx = g.dx, dy = g.dy;
        double hTotal = 0.0;
        for (double z : g.dz) hTotal += z;
        double[] src = new double[nx * ny];
        double mean = 0.0;
        double areaSum = 0.0;
        int n = 0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int uE = st.idx(g.eastOf(i), j, 0), uW = st.idx(g.westOf(i), j, 0);
                int vN = st.idx(i, j + 1, 0), vS = st.idx(i, j - 1, 0);
                // REP-METRIC: spherical divergence.
                double cj = Math.max(1.0e-6, g.cosLat(j));
                double cn = (j == ny - 2) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(j + 1));
                double cs = (j == 1) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(j - 1));
                double div = (st.u[uE] - st.u[uW]) / (2.0 * dx * cj)
                           + (cn * st.v[vN] - cs * st.v[vS]) / (2.0 * dy * cj);
                // ★ P4 实验（delta）：淡水不再从自由面的水平散度注入 —— 改由表面体积通量
                //   (VelocityProjection.FW_SURF_KGM2S) 施加，故这里只保留风生/正压散度。
                src[j * nx + i] = -div;
                double ar = g.cellAreaM2(j);
                mean += ar * src[j * nx + i];
                n += 1;
                areaSum += ar;
            }
        }
        if (areaSum > 0) mean /= areaSum;
        // 周期 x 的泊松可解性：去掉源的平均。
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++)
                if (g.isWet(i, j)) src[j * nx + i] -= mean;

        double[] phi = new double[nx * ny];
        // ★ 2026-11-29（S2）：自由面泊松换 PCG —— 球面算子 + 面积加权内积 + 对角预条件。
        //   原 SOR 在球面算子上 5000 次只到 res≈1.4e-2，到不了 1e-6，更到不了 1e-10。
        double[] rr = new double[nx * ny], zz = new double[nx * ny];
        double[] pp = new double[nx * ny], ap = new double[nx * ny];
        double[] aw = new double[ny], bw = new double[ny];
        double[] cnw = new double[ny], csw = new double[ny];
        double[] areaW = new double[ny], diagW = new double[ny];
        for (int j = 0; j < ny; j++) {
            double cj = Math.max(1.0e-6, g.cosLat(j));
            cnw[j] = (j == ny - 2) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
            csw[j] = (j == 1) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
            aw[j] = 1.0 / (dx * dx * cj * cj);
            bw[j] = 1.0 / (dy * dy * cj);
            areaW[j] = g.cellAreaM2(j);
            diagW[j] = 2.0 * aw[j] + bw[j] * (cnw[j] + csw[j]);
        }
        double b2 = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!g.isWet(i, j)) { phi[c] = 0.0; rr[c] = 0.0; continue; }
                rr[c] = src[c];
                b2 += areaW[j] * rr[c] * rr[c];
            }
        double rz = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!g.isWet(i, j)) continue;
                zz[c] = rr[c] / diagW[j];
                pp[c] = zz[c];
                rz += areaW[j] * rr[c] * zz[c];
            }
        int it = 0;
        double rel = 1.0;
        double b2s = Math.max(1.0e-300, b2);
        for (; it < 2000; it++) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    int c = j * nx + i;
                    if (!g.isWet(i, j)) { ap[c] = 0.0; continue; }
                    double wv = pp[j * nx + (g.westOf(i))];
                    double ev = pp[j * nx + (g.eastOf(i))];
                    double sv = pp[(j - 1) * nx + i];
                    double nv = pp[(j + 1) * nx + i];
                    ap[c] = aw[j] * (2.0 * pp[c] - ev - wv)
                          + bw[j] * ((cnw[j] + csw[j]) * pp[c] - cnw[j] * nv - csw[j] * sv);
                }
            double pap = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int c = j * nx + i;
                    pap += areaW[j] * pp[c] * ap[c];
                }
            if (Math.abs(pap) < 1.0e-300) break;
            double alpha = rz / pap;
            double rn2 = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int c = j * nx + i;
                    phi[c] += alpha * pp[c];
                    rr[c] -= alpha * ap[c];
                    rn2 += areaW[j] * rr[c] * rr[c];
                }
            rel = Math.sqrt(rn2 / b2s);
            if (rel < 1.0e-10) break;
            double rzN = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int c = j * nx + i;
                    zz[c] = rr[c] / diagW[j];
                    rzN += areaW[j] * rr[c] * zz[c];
                }
            double beta = rzN / rz;
            rz = rzN;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int c = j * nx + i;
                    pp[c] = zz[c] + beta * pp[c];
                }
        }
        double res = rel;
        System.out.println("FS_DBG cg it=" + it + " rel=" + rel);
        System.out.flush();
        double etaMin = 1e30, etaMax = -1e30;
        double etaSum = 0.0; int etaN = 0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q = j * nx + i;
                double dT = st.t[st.idx(i, j, 0)] - T_REF;
                double dS = st.s[st.idx(i, j, 0)] - S_REF;
                double etaSteric = hTotal * (ALPHA * dT - BETA * dS);
                double eta = -R_FRICTION * phi[q] / G + etaSteric;
                st.eta[q] = eta;
                etaSum += eta; etaN++;
                int uE = st.idx(g.eastOf(i), j, 0), uW = st.idx(g.westOf(i), j, 0);
                int vN = st.idx(i, j + 1, 0), vS = st.idx(i, j - 1, 0);
                double du = (phi[g.idx(g.eastOf(i), j)] - phi[g.idx(g.westOf(i), j)]) / (2.0 * dx);
                double dv = (phi[g.idx(i, j + 1)] - phi[g.idx(i, j - 1)]) / (2.0 * dy);
                for (int k = 0; k < g.nz; k++) {
                    int qq = st.idx(i, j, k);
                    if (!DIAG_NO_ETA_VEL) {
                        st.u[qq] += du;
                        st.v[qq] += dv;
                    }
                }
            }
        }
        // ★★★ 2026-11-20（用户裁决：这是修复，默认 ON）：**经向体积闭合**。
        //   本循环把 dv = ∂φ/∂y 加到每一层；沿一整圈 x 求和时 Σ_i dv_i = ∂/∂y(∮φ dx) 一般不为 0，
        //   于是每个纬度圈都被加进一条「全海盆一起往北/往南」的净输运（实测 +31.3° 达 +140.7 Sv）。
        //   闭合海盆里这条净输运必须为 0（只能由 E−P 平衡，量级 1e-4 Sv）⟹ 逐行扣掉它的纬向平均。
        if (CLOSE_MERIDIONAL) {
            for (int j = 1; j < ny - 1; j++) {
                double net = 0.0, area = 0.0;
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 0; k < g.nz; k++) {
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
                    for (int k = 0; k < g.nz; k++) {
                        int qq = st.idx(i, j, k);
                        if (Double.isFinite(st.v[qq])) st.v[qq] -= vbar;
                    }
                }
            }
        }
        double etaMean = etaN > 0 ? etaSum / etaN : 0.0;
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int q = j * nx + i;
                st.eta[q] -= etaMean;
                etaMin = Math.min(etaMin, st.eta[q]);
                etaMax = Math.max(etaMax, st.eta[q]);
            }
        }
        return new Result(it, res, etaMin, etaMax);
    }
}
