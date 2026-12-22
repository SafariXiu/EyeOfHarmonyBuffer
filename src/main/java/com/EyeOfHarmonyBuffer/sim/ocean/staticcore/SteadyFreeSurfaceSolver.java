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
    /** Legacy probe compatibility only; production no longer uses a post-hoc row correction. */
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
        int n2 = nx * ny;
        double hTotal = 0.0;
        for (double z : g.dz) hTotal += z;

        double[] phi = new double[n2];
        int[] itOut = new int[1];
        double[] relOut = new double[1];
        // Single Neumann pressure pass.  (An alternating potential-pass / row-mean removal
        // loop was tested and oscillated; the harmonic constraint needs a face-consistent
        // free-surface discretization, not a cell-level alternating projection.)
        applyPotentialPass(g, st, phi, itOut, relOut);
        double maxNet = maxRowNetV(g, st);
        System.out.println(String.format(java.util.Locale.ROOT,
                "FS_DBG cg it=%d rel=%.3e maxNetV=%.6e Sv",
                itOut[0], relOut[0], maxNet / 1.0e6));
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
        return new Result(itOut[0], relOut[0], etaMin, etaMax);
    }

    /** One Neumann pressure-projection pass; applies du/dv to cell velocities. */
    private static void applyPotentialPass(OceanGrid g, OceanState st, double[] phi,
                                           int[] itOut, double[] relOut) {
        int nx = g.nx, ny = g.ny;
        double dx = g.dx, dy = g.dy;
        int n2 = nx * ny;
        java.util.Arrays.fill(phi, 0.0);
        buildFacesFromCells(g, st);
        double[] src = new double[n2];
        for (int j = 1; j < ny - 1; j++) {
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int iE = g.eastOf(i), iW = g.westOf(i);
                int q0 = st.idx(i, j, 0);
                double cj = Math.max(1.0e-6, g.cosLat(j));
                double cn = (j == ny - 2) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(j + 1));
                double cs = (j == 1) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(j - 1));
                double uE = g.isWet(iE, j, 0) ? st.uF[q0] : 0.0;
                double uW = g.isWet(iW, j, 0) ? st.uF[st.idx(iW, j, 0)] : 0.0;
                double vN = (j + 1 <= ny - 2 && g.isWet(i, j + 1, 0)) ? st.vF[q0] : 0.0;
                double vS = (j - 1 >= 1 && g.isWet(i, j - 1, 0)) ? st.vF[st.idx(i, j - 1, 0)] : 0.0;
                double div = (uE - uW) / (dx * cj)
                           + (cn * vN - cs * vS) / (dy * cj);
                src[j * nx + i] = -div;
            }
        }
        // Neumann potential: each connected wet component needs its own area-weighted mean removed.
        int[] comp = new int[n2];
        java.util.Arrays.fill(comp, -1);
        int nComp = 0;
        int[] stack = new int[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int s0 = j * nx + i;
                if (!g.isWet(i, j) || comp[s0] >= 0) continue;
                int top = 0; stack[top++] = s0; comp[s0] = nComp;
                while (top > 0) {
                    int c = stack[--top];
                    int jj = c / nx, ii = c % nx;
                    int iw = g.westOf(ii), ie = g.eastOf(ii);
                    int[] cand = {
                        jj * nx + iw, jj * nx + ie,
                        (jj - 1 >= 1) ? (jj - 1) * nx + ii : -1,
                        (jj + 1 <= ny - 2) ? (jj + 1) * nx + ii : -1
                    };
                    for (int cc : cand) {
                        if (cc < 0) continue;
                        int j2 = cc / nx;
                        if (!g.isWet(cc % nx, j2) || comp[cc] >= 0) continue;
                        comp[cc] = nComp; stack[top++] = cc;
                    }
                }
                nComp++;
            }
        double[] cSum = new double[nComp], cArea = new double[nComp];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!g.isWet(i, j)) continue;
                double ar = g.cellAreaM2(j);
                cSum[comp[c]] += ar * src[c];
                cArea[comp[c]] += ar;
            }
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!g.isWet(i, j)) continue;
                if (cArea[comp[c]] > 0) src[c] -= cSum[comp[c]] / cArea[comp[c]];
            }

        double[] rr = new double[n2], zz = new double[n2];
        double[] pp = new double[n2], ap = new double[n2];
        double[] aw = new double[ny], bw = new double[ny];
        double[] cnw = new double[ny], csw = new double[ny];
        double[] areaW = new double[ny];
        for (int j = 0; j < ny; j++) {
            double cj = Math.max(1.0e-6, g.cosLat(j));
            cnw[j] = (j == ny - 2) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(Math.min(ny - 1, j + 1)));
            csw[j] = (j == 1) ? 0.0 : 0.5 * (g.cosLat(j) + g.cosLat(Math.max(0, j - 1)));
            aw[j] = 1.0 / (dx * dx * cj * cj);
            bw[j] = 1.0 / (dy * dy * cj);
            areaW[j] = g.cellAreaM2(j);
        }
        double[] diagC = new double[n2];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int c = j * nx + i;
                double dg = aw[j] * ((g.isWet(g.westOf(i), j) ? 1 : 0)
                                    + (g.isWet(g.eastOf(i), j) ? 1 : 0))
                          + bw[j] * (cnw[j] * ((j + 1 <= ny - 2 && g.isWet(i, j + 1)) ? 1 : 0)
                                   + csw[j] * ((j - 1 >= 1 && g.isWet(i, j - 1)) ? 1 : 0));
                diagC[c] = Math.max(dg, 1.0e-30);
            }
        double b2 = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!g.isWet(i, j)) { rr[c] = 0.0; continue; }
                rr[c] = src[c];
                b2 += areaW[j] * rr[c] * rr[c];
            }
        double rz = 0.0;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                int c = j * nx + i;
                if (!g.isWet(i, j)) continue;
                zz[c] = rr[c] / diagC[c];
                pp[c] = zz[c];
                rz += areaW[j] * rr[c] * zz[c];
            }
        int it = 0;
        if (!Double.isFinite(b2+rz)) throw new ArithmeticException("non-finite free-surface input");
        double rel = b2==0 ? 0 : 1;
        double b2s = Math.max(1.0e-300, b2);
        for (; b2>0 && it < 2000; it++) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    int c = j * nx + i;
                    if (!g.isWet(i, j)) { ap[c] = 0.0; continue; }
                    int iW = g.westOf(i), iE = g.eastOf(i);
                    double wv = g.isWet(iW, j) ? pp[j * nx + iW] : pp[c];
                    double ev = g.isWet(iE, j) ? pp[j * nx + iE] : pp[c];
                    double sv = (j - 1 >= 1 && g.isWet(i, j - 1)) ? pp[(j - 1) * nx + i] : pp[c];
                    double nv = (j + 1 <= ny - 2 && g.isWet(i, j + 1)) ? pp[(j + 1) * nx + i] : pp[c];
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
            if (!Double.isFinite(rel)) throw new ArithmeticException("non-finite free-surface residual");
            if (rel < 1.0e-10) break;
            double rzN = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int c = j * nx + i;
                    zz[c] = rr[c] / diagC[c];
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
        itOut[0] = it; relOut[0] = rel;
        if (!DIAG_NO_ETA_VEL) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int iW = g.westOf(i), iE = g.eastOf(i);
                    int wl = g.wetLayers[g.idx(i, j)];
                    double cj = Math.max(1.0e-6, g.cosLat(j));
                    for (int k = 0; k < wl; k++) {
                        int qq = st.idx(i, j, k);
                        if (g.isWet(iE, j, k))
                            st.uF[qq] -= (phi[j * nx + iE] - phi[j * nx + i]) / (dx * cj);
                        if (j + 1 <= ny - 2 && g.isWet(i, j + 1, k))
                            st.vF[qq] -= (phi[(j + 1) * nx + i] - phi[j * nx + i]) / dy;
                    }
                }
            // Face velocities are the conserved object; rebuild cell velocities from them.
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int iW = g.westOf(i), iE = g.eastOf(i);
                    int wl = g.wetLayers[g.idx(i, j)];
                    for (int k = 0; k < wl; k++) {
                        int qq = st.idx(i, j, k);
                        double ue = g.isWet(iE, j, k) ? st.uF[qq] : 0.0;
                        double uw = g.isWet(iW, j, k) ? st.uF[st.idx(iW, j, k)] : 0.0;
                        double vn = (j + 1 <= ny - 2 && g.isWet(i, j + 1, k)) ? st.vF[qq] : 0.0;
                        double vs = (j - 1 >= 1 && g.isWet(i, j - 1, k)) ? st.vF[st.idx(i, j - 1, k)] : 0.0;
                        st.u[qq] = 0.5 * (ue + uw);
                        st.v[qq] = 0.5 * (vn + vs);
                    }
                }
        }
    }

    private static void buildFacesFromCells(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int iE = g.eastOf(i), wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    st.uF[q] = g.isWet(iE, j, k) ? 0.5 * (st.u[q] + st.u[st.idx(iE, j, k)]) : 0.0;
                    st.vF[q] = (j + 1 <= ny - 2 && g.isWet(i, j + 1, k))
                            ? 0.5 * (st.v[q] + st.v[st.idx(i, j + 1, k)]) : 0.0;
                }
            }
    }


    private static double maxRowNetV(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny;
        double maxNet = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            double net = 0.0;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                double ar = g.dx * g.cosLat(j);
                for (int k = 0; k < wl; k++) {
                    double v = st.v[st.idx(i, j, k)];
                    if (Double.isFinite(v)) net += v * ar * g.dz[k];
                }
            }
            if (Math.abs(net) > Math.abs(maxNet)) maxNet = net;
        }
        return maxNet;
    }

    private static void subtractRowMeanV(OceanGrid g, OceanState st) {
        int nx = g.nx, ny = g.ny;
        for (int j = 1; j < ny - 1; j++) {
            double net = 0.0, area = 0.0;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                double ar = g.dx * g.cosLat(j);
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    if (!Double.isFinite(st.v[q])) continue;
                    net += st.v[q] * ar * g.dz[k];
                    area += ar * g.dz[k];
                }
            }
            if (area <= 0.0) continue;
            double vbar = net / area;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    if (Double.isFinite(st.v[q])) st.v[q] -= vbar;
                }
            }
        }
    }
}
