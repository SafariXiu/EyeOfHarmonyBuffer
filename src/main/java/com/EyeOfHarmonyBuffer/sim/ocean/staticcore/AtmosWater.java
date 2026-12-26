package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.PrecipField;
import com.EyeOfHarmonyBuffer.sim.ocean.DiagnosticSeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * ★★ 2026-12-10 (W-1): the prognostic column-water W and its condensation.
 *
 * <pre>
 *   W_c(j,t) = PrecipField.eddyScalar(lat_j, t)          reference column (C1-smoothed W)
 *   alpha    = min(1, W / W_c) ;  q_a = alpha * q_a0      (q_a0 = RH_SEA*q_sat(T_a))
 *   E        = chv * max(0, q_sat(T_s) - q_a)            (same bulk formula as production)
 *   (I - dt*L) W* = W_old                                implicit meridional diffusion
 *   x        = W* + dt*E ;   P = max(0, (x - W_c)/dt) ;  W = x - P*dt
 * </pre>
 *
 * <p>★★ 2026-12-11（P22-b）：**把显式扩散 + 事后钳位换成隐式扩散 + 局地凝结**。
 *
 * <p>为什么必须换（实测，探针 {@code PWATER}，1×36×15，一年）：
 * 旧式用一季做一步显式扩散，扩散能在约 2 天内抽干 ~6 kg/m² 的柱；W 冲成负数后被
 * {@code if (x < 0) x = 0} 钳掉，被钳掉的亏空**没有任何账** —— 模型自己的累加器
 * {@code SUM_PE_KG} 一年记到 **+9.166e18 kg**（全球平均 +6065 mm/yr），而 ΔW = 0。
 * 这违反 A0-① 与 A0-⑥-6（"任何 {@code X = 0} 的清理都必须把质量折进收支"）。
 *
 * <p>新式为什么**构造上**同时守恒与保正：
 * <ul>
 *   <li>**隐式扩散**：{@code (I - dt·L)} 是 M 矩阵（对角占优、非对角 ≤0，右端 ≥0）
 *       ⟹ 解非负；且 {@code L} 是面通量的散度，逐面一进一出、极点面通量为 0
 *       ⟹ {@code Σ (W* - W_old) = 0}（代数恒等，不依赖时间步长）；</li>
 *   <li>**局地凝结**：{@code E ≥ 0} 且 {@code P} 只搬走"超过 W_c 的那部分"
 *       ⟹ {@code W = x - P·dt = min(x, W_c) ≥ 0}，**不需要任何钳位**；</li>
 *   <li>于是 {@code P - E - C = -dW/dt} 精确成立，{@code C ≡ (W* - W_old)/dt} 且 {@code Σ C = 0}
 *       ⟹ {@code Σ(P-E) = -ΔW_total}：**这就是验收恒等式**（探针 PWATER 直接量它）。</li>
 * </ul>
 *
 * <p>E 用的是既有 bulk 公式（不重复实现）：forcing 已经给出
 * {@code LAST_E_MMDAY / LAST_QA / LAST_CHV}；以 {@code q_a = alpha*q_a0} 代入即为精确式
 * {@code E = max(0, chv*q_sat - alpha*chv*q_a0)}。
 *
 * <p>ASCII only.
 */
public final class AtmosWater {

    // 2026-12-10（W-1 收口）：WIP 开关**已删除** —— 物理只有一条路（A3-④）。
    // 唯一保留的判空是 `hasFlux()`：它保证「季推进跑过之后才有缓存」，不是物理 A/B。
    /** Diagnostic arm (default off): print one line per seasonal advance. */
    public static boolean TRACE = System.getenv("W1_TRACE") != null;

    // ---- conservation instruments (kg): d(sum W dx dy) must equal -sum(P-E) dx dy dt ----
    public static double SUM_PE_KG = 0.0;   // accumulated integral of (P-E) dt over physical cells
    public static double SUMC, SUMPE, SUMDW;   // kg/(m s); SUMDW is a rate, not an increment
    /** Per-step physical-row totals (kg), independent of the wet-only ocean flux. */
    public static double LAND_P_KG, SEA_P_KG, SEA_E_KG, DELTA_W_KG, CONVERGENCE_KG;
    /** Open-water reference at the same SST/air snapshot, before column humidity scaling. */
    public static double SEA_E_REFERENCE_KG;
    private static double[] P_CACHE;
    public static double precipitation(int i, int j, int nx) { return P_CACHE[j * nx + i]; }

    public static double W_TOTAL_KG = 0.0;   // current int W dx dy
    /** ★ 2026-12-11（P22-b）：**退化保护**的记账量 [kg]。理论上恒为 0（新式构造上不需要钳位）；
     *  非零 = 有不变量被破坏，必须在探针里报出来，绝不能当成"清理"（A0-⑥-6）。 */
    public static double CLAMP_KG = 0.0;
    public static double[] FW = null;      // cached P - E  [kg/(m2 s)] per (i,j)
    private static double[] E_CACHE = null;
    private static double[] C_CACHE = null;
    /** 隐式扩散后的中间场 W*（每季重算）。 */
    private static double[] W_STAR = null;

    public static void reset() { FW = null; }

    /** True when a this-season flux is available for (i,j). */
    public static boolean hasFlux() { return FW != null; }

    public static double flux(int i, int j, int nx) { return FW[j * nx + i]; }

    /** ★ 2026-12-10（一处实现）：**本季的降水** [kg/(m²·s)] = (P−E) + E。降雪必须用它，而不是旧的 mmPerDay。 */
    public static double pKgM2S(int i, int j, int nx) {
        int js = j * nx + i;
        return FW[js] + E_CACHE[js];
    }

    /** `advance` 用的网格；供 `snowfallMperS` 把世界坐标映射回 (i,j)。 */
    public static OceanGrid LAST_GRID = null;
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
        LAST_GRID = g;
        if (FW == null || FW.length != nc) {
            FW = new double[nc];
            P_CACHE = new double[nc];
            E_CACHE = new double[nc];
            C_CACHE = new double[nc];
            W_STAR = new double[nc];
        }
        double[] w = st.wAtm;
        double[] wc = new double[nc];
        double[] cqs = new double[nc];       // chv * q_sat(T_s)  [kg/(m2 s)]  (exact numerator)
        double[] kfac = new double[nc];      // chv * q_a0        [kg/(m2 s)]  (exact slope)
        double[] eArr = new double[nc];

        // ---- 1. per-column reference and the bulk-flux diagnostics (E at alpha=1 = today's) ----
        for (int j = 0; j < ny; j++) {
            double lat = g.latAt(j);
            double wRef = PrecipField.eddyScalar(lat, theta);
            for (int i = 0; i < nx; i++) {
                int js = j * nx + i;
                wc[js] = Math.max(1.0e-6, wRef);
                if (!g.isWet(i, j)) { cqs[js] = 0.0; kfac[js] = 0.0; eArr[js] = 0.0; continue; }
                f.freshwaterFluxKgM2S((int) Math.round(g.xOf(i)), (int) Math.round(g.zOf(j)),
                        theta, st.t[st.idx(i, j, 0)]);
                cqs[js] = DiagnosticSeaSurfaceForcing.LAST_CHV * DiagnosticSeaSurfaceForcing.LAST_QS;
                kfac[js] = DiagnosticSeaSurfaceForcing.LAST_CHV * DiagnosticSeaSurfaceForcing.LAST_QA;
                double alpha = Math.max(0.0, Math.min(1.0, w[js] / wc[js]));
                // 精确式：E(alpha) = max(0, chv*q_sat - alpha*chv*q_a0)
                eArr[js] = Math.max(0.0, cqs[js] - alpha * kfac[js]);
            }
        }

        // ---- 2. 隐式经向扩散： (I - dt*L) W* = W_old  （逐列三对角，极点面通量 = 0）----
        //   L  = d/dy[ gate*K*dW/dy ]（交错面）；矩阵是 M 矩阵 ⟹ W* ≥ 0，且行和 = 0 ⟹ Σ(W*-W_old)=0。
        double[] a = new double[ny], b = new double[ny], c = new double[ny], r = new double[ny];
        double[] cp = new double[ny], dp = new double[ny], sol = new double[ny];
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < ny; j++) {
                double rn = (j < ny - 1) ? dt * kFace(g, j + 1, theta) / (g.dy * g.dy) : 0.0;
                double rs = (j > 0)      ? dt * kFace(g, j, theta)     / (g.dy * g.dy) : 0.0;
                a[j] = -rs;
                b[j] = 1.0 + rs + rn;
                c[j] = -rn;
                r[j] = w[j * nx + i];
            }
            boolean ok = true;
            double den = b[0];
            if (!(Math.abs(den) > 1.0e-30)) ok = false;
            if (ok) {
                cp[0] = c[0] / den; dp[0] = r[0] / den;
                for (int j = 1; j < ny; j++) {
                    double m = b[j] - a[j] * cp[j - 1];
                    if (!(Math.abs(m) > 1.0e-30)) { ok = false; break; }
                    cp[j] = c[j] / m;
                    dp[j] = (r[j] - a[j] * dp[j - 1]) / m;
                }
            }
            if (ok) {
                sol[ny - 1] = dp[ny - 1];
                for (int j = ny - 2; j >= 0; j--) sol[j] = dp[j] - cp[j] * sol[j + 1];
            } else {
                // 三对角退化（不可能出现：对角恒 >1）—— 退化为不扩散，且把差额记账。
                System.arraycopy(r, 0, sol, 0, ny);
            }
            for (int j = 0; j < ny; j++) {
                double v = sol[j];
                if (v < 0.0) {
                    if (j > 0 && j < ny - 1) CLAMP_KG -= v * g.cellAreaM2(j);
                    v = 0.0;
                }
                W_STAR[j * nx + i] = v;
            }
        }

        // ---- 3. 局地凝结与蒸发：x = W* + dt*E；P 只搬走超过 W_c 的部分 ----
        SUMC = 0; SUMPE = 0; SUMDW = 0; W_TOTAL_KG = 0.0;
        LAND_P_KG = SEA_P_KG = SEA_E_KG = DELTA_W_KG = CONVERGENCE_KG = 0;
        SEA_E_REFERENCE_KG = 0;
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                int js = j * nx + i;
                boolean wet = g.isWet(i, j);
                double ws = W_STAR[js];
                double wOld = w[js];
                double e = eArr[js];
                double x = ws + e * dt;
                double p = 0.0;
                if (x > wc[js]) { p = (x - wc[js]) / dt; x = wc[js]; }
                if (x < 0.0) {
                    if (j > 0 && j < ny - 1) CLAMP_KG -= x * g.cellAreaM2(j);
                    x = 0.0;
                }
                w[js] = x;
                E_CACHE[js] = e;
                C_CACHE[js] = (ws - wOld) / dt;          // 实现出来的收敛项（面通量散度）
                // 大气侧的量对**所有**格点都算（水汽存在于陆地上空）；只有"进海洋"的那部分被掩码。
                FW[js] = wet ? (p - e) : 0.0;
                P_CACHE[js] = p;
                if (j == 0 || j == ny - 1) continue;
                double area = g.cellAreaM2(j);
                if (wet) {
                    SEA_P_KG += p * area * dt;
                    SEA_E_KG += e * area * dt;
                    SEA_E_REFERENCE_KG += Math.max(0, cqs[js] - kfac[js]) * area * dt;
                } else LAND_P_KG += p * area * dt;
                DELTA_W_KG += (x - wOld) * area;
                CONVERGENCE_KG += (ws - wOld) * area;
                SUMC += C_CACHE[js] * g.dy;
                SUMPE += (p - e) * g.dy;
                SUMDW += (x - wOld) * g.dy / dt;
                W_TOTAL_KG += x * area;
                SUM_PE_KG += (p - e) * area * dt;
            }
        }
        if (TRACE) System.out.printf(java.util.Locale.ROOT,
                "ATMOSWATER oceanP=%g oceanE=%g landP=%g deltaW=%g convergence=%g residualKg=%g%n",
                SEA_P_KG, SEA_E_KG, LAND_P_KG, DELTA_W_KG, CONVERGENCE_KG,
                DELTA_W_KG + SEA_P_KG - SEA_E_KG + LAND_P_KG - CONVERGENCE_KG);
        if (Boolean.getBoolean("f3.watertrace")) {
            // ★ F-3 临时仪器：P/E/FW 的量级（FW 直接进投影的 k=0 约束）。
            double fwMax = 0.0, eMax = 0.0, wMax = 0.0, cMax = 0.0;
            for (int js = 0; js < nc; js++) {
                fwMax = Math.max(fwMax, Math.abs(FW[js]));
                eMax = Math.max(eMax, Math.abs(E_CACHE[js]));
                wMax = Math.max(wMax, Math.abs(w[js]));
                cMax = Math.max(cMax, Math.abs(C_CACHE[js]));
            }
            System.out.println(String.format(java.util.Locale.ROOT,
                    "F3W theta=%.2f maxFW=%.4e maxE=%.4e maxC=%.4e maxW=%.4e (FW/E/C kg/m2/s, W kg/m2)",
                    theta, fwMax, eMax, cMax, wMax));
        }
    }

    /** 面扩散率 [m²/s]（含掩码），与旧 {@code faceFlux} 用的 k 完全相同。 */
    private static double kFace(OceanGrid g, int jFace, double theta) {
        double latF = 0.5 * (g.latAt(jFace - 1) + g.latAt(jFace));
        return Math.max(1.0e3, PrecipField.kAt(latF, theta)) * PrecipField.gateOf(latF, theta);
    }
}
