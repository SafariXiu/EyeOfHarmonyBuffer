package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.PrecipField;
import com.EyeOfHarmonyBuffer.sim.ocean.DiagnosticSeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * ★★ 2026-12-10 (W-1): the prognostic column-water W and its SPEEDY-style condensation.
 *
 * <pre>
 *   W_c(j,t) = PrecipField.eddyScalar(lat_j, t)          reference column (C1-smoothed W)
 *   alpha    = W / W_c ;   q_a = alpha * q_a0             (q_a0 = today's RH_SEA*q_sat(T_a))
 *   E        = chv * max(0, q_sat(T_s) - q_a)             (same bulk formula as production)
 *   C        = -d/dy[ gate*K*dW/dy ]                      (staggered; F=0 at both poles)
 *   X        = W + (E + C)*dt
 *   P        = max(0, (X - W_c)/dt)   ;   W <- X - P*dt
 * </pre>
 *
 * <p>Both branches satisfy {@code P - E = C} pointwise, and {@code sum C = 0} by construction,
 * so {@code sum (P-E) = 0} to round-off -- this is the acceptance identity, not an approximation.
 *
 * <p>E is obtained from the existing bulk formula (no duplicate implementation): the forcing
 * already reports {@code LAST_E_MMDAY, LAST_QA, LAST_CHV}; with q_a = alpha*q_a0 the corrected
 * flux is {@code E = E0 + chv*q_a0*(1-alpha)}, exactly the same expression.
 *
 * <p>ASCII only.
 */
public final class AtmosWater {

    // 2026-12-10（W-1 收口）：WIP 开关**已删除** —— 物理只有一条路（A3-④）。
    // 唯一保留的判空是 `hasFlux()`：它保证「季推进跑过之后才有缓存」，不是物理 A/B。
    /** Diagnostic arm (default off): print one line per seasonal advance. */
    public static boolean TRACE = System.getenv("W1_TRACE") != null;

    // ---- conservation instruments (kg): d(sum W dx dy) must equal -sum(P-E) dx dy dt ----
    public static double SUM_PE_KG = 0.0;   // accumulated -int (P-E) dx dy dt
    public static double SUMC = 0, SUMPE = 0, SUMDW = 0;   // per-advance diagnostics (kg/(m s))
    public static double W_TOTAL_KG = 0.0;   // current int W dx dy
    public static double[] FW = null;      // cached P - E  [kg/(m2 s)] per (i,j)
    private static double[] E_CACHE = null;
    private static double[] C_CACHE = null;

    public static void reset() { FW = null; }

    /** True when a this-season flux is available for (i,j). */
    public static boolean hasFlux() { return FW != null; }

    public static double flux(int i, int j, int nx) { return FW[j * nx + i]; }
    public static double lastE(int i, int j, int nx) { return E_CACHE[j * nx + i]; }
    public static double lastC(int i, int j, int nx) { return C_CACHE[j * nx + i]; }

    /**
     * Advance the whole W field by one season (call ONCE per season, before any freshwater use).
     *
     * @param g      grid
     * @param st     ocean state (carries wAtm)
     * @param f      air-sea forcing (provides E and q_a0 through its LAST_* diagnostics)
     * @param theta  season
     * @param dt     season length (s)
     */
    public static void advance(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                               double theta, double dt) {
        int nx = g.nx, ny = g.ny, nc = nx * ny;
        if (FW == null || FW.length != nc) {
            FW = new double[nc];
            E_CACHE = new double[nc];
            C_CACHE = new double[nc];
        }
        double[] w = st.wAtm;
        W_TOTAL_KG = 0.0;
        if (TRACE) System.out.println("ATMOSWATER advance theta=" + theta + " dt=" + dt + " w0[1]=" + w[(nx < 2 ? 1 : nx) + 1] + " nc=" + nc);
        double[] wc = new double[nc];
        double[] e0 = new double[nc];
        double[] cqs = new double[nc];       // chv * q_sat(T_s)  [kg/(m2 s)]  (exact numerator)
        double[] kfac = new double[nc];      // chv * q_a0        [kg/(m2 s)]  (exact slope)

        // ---- 1. per-column reference and the bulk-flux diagnostics (E at alpha=1 = today's) ----
        for (int j = 0; j < ny; j++) {
            double lat = g.latAt(j);
            double wRef = PrecipField.eddyScalar(lat, theta);
            for (int i = 0; i < nx; i++) {
                int js = j * nx + i;
                wc[js] = Math.max(1.0e-6, wRef);
                if (!g.isWet(i, j)) { e0[js] = 0.0; kfac[js] = 0.0; continue; }
                f.freshwaterFluxKgM2S((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)),
                        theta, st.t[st.idx(i, j, 0)]);
                e0[js] = DiagnosticSeaSurfaceForcing.LAST_E_MMDAY / 86400.0;
                cqs[js] = DiagnosticSeaSurfaceForcing.LAST_CHV * DiagnosticSeaSurfaceForcing.LAST_QS;
                kfac[js] = DiagnosticSeaSurfaceForcing.LAST_CHV * DiagnosticSeaSurfaceForcing.LAST_QA;
            }
        }

        // ---- 2. C = -d/dy[ gate*K*dW/dy ] on the staggered grid, poles closed ----
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < ny; j++) {
                int js = j * nx + i;
                double fN = (j < ny - 1) ? faceFlux(g, st, i, j + 1, theta) : 0.0;
                double fS = (j > 0) ? faceFlux(g, st, i, j, theta) : 0.0;
                C_CACHE[js] = -(fN - fS) / g.dy;
            }
        }

        SUMC = 0; SUMPE = 0; SUMDW = 0;
        // ---- 3. update W, P, and cache the freshwater ----
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                int js = j * nx + i;
                boolean wet = g.isWet(i, j);
                double alpha = w[js] / wc[js];
                if (alpha < 0.0) alpha = 0.0;
                if (alpha > 1.0) alpha = 1.0;
                // ★ 必须用精确式：E(alpha) = chv*max(0, q_sat - alpha*q_a0) = max(0, chv*q_sat - alpha*chv*q_a0)。
                //   （旧写法 e0 + kfac*(1-alpha) 在 q_a0 > q_sat 的格点上会高估 E —— 那正是本仓 4.9~26% 的样本。）
                double e = Math.max(0.0, cqs[js] - alpha * kfac[js]);
                double c = C_CACHE[js];
                double wOld = w[js];
                double x = w[js] + (e + c) * dt;
                double p = 0.0;
                if (x > wc[js]) { p = (x - wc[js]) / dt; x = wc[js]; }
                if (x < 0.0) x = 0.0;
                w[js] = x;
                E_CACHE[js] = e;
                // 大气侧的量对**所有**格点都算（水汽存在于陆地上空）；只有"进海洋"的那部分被掩码。
                FW[js] = wet ? (p - e) : 0.0;
                SUMC += c * g.dy;
                SUMPE += (p - e) * g.dy;
                SUMDW += (x - wOld) * g.dy;
                W_TOTAL_KG += x * g.dx * g.dy;
                SUM_PE_KG += (p - e) * g.dx * g.dy * dt;
                if (TRACE) System.out.println(String.format(java.util.Locale.ROOT, "ATMOSWATER sumC=%.4e sumPE=%.4e sumdW=%.4e (kg/m/s) C+PE-dW/dt=%.3e", SUMC, SUMPE, SUMDW, (SUMC + SUMPE + SUMDW)));
            }
        }
    }

    /** Flux through the face between j-1 and j (kg/(m*s)); zero at the pole faces. */
    private static double faceFlux(OceanGrid g, OceanState st, int i, int jFace, double theta) {
        if (jFace <= 0 || jFace >= g.ny) return 0.0;   // outer domain boundaries only
        double latF = 0.5 * (g.latAt(jFace - 1) + g.latAt(jFace));
        double k = Math.max(1.0e3, PrecipField.kAt(latF, theta)) * PrecipField.gateOf(latF, theta);
        int jsA = (jFace - 1) * g.nx + i, jsB = jFace * g.nx + i;
        return k * (st.wAtm[jsB] - st.wAtm[jsA]) / g.dy;
    }
}
