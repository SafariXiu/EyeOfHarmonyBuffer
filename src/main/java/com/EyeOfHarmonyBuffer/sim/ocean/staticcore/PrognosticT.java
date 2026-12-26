package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint;

/**
 * ★ 2026-11-03（stage 4）：T 的季节内 prognostic flux-form 输运。
 * <pre>
 *   dT/dt = -div(uT) + KH ∇²_h T + KV ∂²T/∂z² + Q_sw
 * </pre>
 * 表面 k=0 作为 Dirichlet 边界（surfaceT，由 ML/表面通量步给出）。
 * 面通量用已验证的 divFlux（Σ=0）；30×1 天显式步。
 */
public final class PrognosticT {
    /** F-3 临时仪器（-Df3.trace）：打印前 5 个把表层 T 算成 NaN 的格点及其分项。 */
    private static final boolean F3_TRACE = Boolean.getBoolean("f3.trace");
    private static int F3_N = 0;
    public static double LAST_MAX_DT = 0.0;
    /** 本次实际用的子步数（CFL 自适应）。 */
    public static int LAST_STEPS = 0;
    /** 累计的冰点钳制温差（诊断，K·格点）。 */
    public static double LAST_DEFICIT = 0.0;

    /**
     * ★ 2026-11-04（A3）：内部冰点【记账】。默认 false ⟹ 与 2026-11-03 的纯钳制逐位相同。
     *
     * <p>钳制 T→Tf(S) 本身是"凭空加热"：真实海水靠**结冰释放的潜热**补上这份热量。
     * 打开后按
     * <pre>  dm = ρ0 cp (Tf − T) / L_f   [kg/m³]   ⟹   dhi = dm·dz/ρ_ice   [m]（按 1 m² 面积）</pre>
     * 把冰计入 {@code state.iceThickness}（frazil 上浮到表层），并累计潜热。
     * 于是「钳制升高的温度」与「生成冰的潜热」是同一笔账（{@link #LAST_LATENT_J}）。
     *
     * <p>常数（P0，外部出处）：
     * <ul>
     *   <li>{@link #L_FUSION} = 3.3355e5 J/kg —— 水在 0 °C 的熔化潜热
     *       （CRC Handbook of Chemistry and Physics, 94th ed., 6-1；IAPWS-95 同值）；</li>
     *   <li>{@link #RHO_ICE} = 916.8 kg/m³ —— 0 °C 冰的密度（CRC 94th, 6-2）。</li>
     * </ul>
     *
     * <p><b>明写的边界：不做盐析</b>（冰视为"留住自己的盐"）。盐析需要一个冰盐度参数，
     * 按铁律②（不自造常数）不造；生产路径的表面 brine 走 {@code OceanState.iceSaltFlux}，
     * 与本项是两条独立通道。
     */
    public static boolean FREEZE_LEDGER_ON = false;
    /** 诊断/同步耦合实验：跳过 T 的 Tf 钳制，交给后续 phase2 表面步处理冻结。 */
    public static boolean SKIP_FREEZE_CLAMP = Boolean.getBoolean("eoh.p2noclamp");
    public static final double L_FUSION = 3.3355e5;
    public static final double RHO_ICE = 916.8;
    /** 累计内部结冰的等效厚度 [m]（对各格点求和，**不是**面积平均）。 */
    public static double LAST_ICE_MADE = 0.0;
    /** 累计释放的潜热 [J/m²·格点]。 */
    public static double LAST_LATENT_J = 0.0;
    /** 触发过内部结冰的格点次数。 */
    public static int LAST_ICE_CELLS = 0;

    private PrognosticT() {}

    /** 诊断：打印该格点第一次出现 NaN 时的各项（默认 -1 关）。 */
    public static int DBG_I = -1, DBG_J = -1, DBG_K = -1;
    /** 单格点年热账追踪（默认 -1 关）：0=ADV,1=ADV_V,2=DIFF_H,3=DIFF_V,4=SRC,5=REDI（K）。 */
    public static int TRACE_Q = -1;
    /**
     * ★ 2026-12-06（A3 诊断臂，**默认关**）：逐 substep 记录 ΣT。
     * <p>用途：定位"同输入两次年映射结果不同"发生在第一季的哪一个子步。关掉时只多一次布尔判断。
     */
    public static boolean STEP_TRACE = false;
    public static final double[] STEP_SUM = new double[4096];
    public static int STEP_N = 0;
    public static final double[] TRACE_SUM = new double[6];
    /** ML/ice temperature contribution at TRACE_Q (K per year). */
    static double TRACE_ML = 0.0;
    public static void traceReset() {
        java.util.Arrays.fill(TRACE_SUM, 0.0);
        TRACE_ML = 0.0;
    }

    public static double run(OceanGrid g, OceanState st, double[] surfaceT, double[] src,
                             double seasonSeconds, int substeps) {
        return run(g, st, surfaceT, src, seasonSeconds, substeps, SKIP_FREEZE_CLAMP);
    }

    /** 同步 T/表面方案用：跳过 Tf 钳制，把冻结/潜热交给紧随其后的 phase2 表面步。 */
    public static double runSkipFreezeClamp(OceanGrid g, OceanState st, double[] surfaceT, double[] src,
                                            double seasonSeconds, int substeps) {
        return run(g, st, surfaceT, src, seasonSeconds, substeps, true);
    }

    public static double run(OceanGrid g, OceanState st, double[] surfaceT, double[] src,
                             double seasonSeconds, int substeps, boolean skipClamp) {
        // ★ 2026-11-17（P3 第 5c）：KPP 打开时走【逐列隐式】垂向扩散（显式版实测不稳定：
        //   dt·Kt/dz² ≈ 10，见交接文档 §20）。默认 OFF 时**根本不进这个分支**，
        //   下面的原实现一个字节都没动 ⟹ 逐位不变（NIDEM 7FDE43B7C67DA7B2 为证）。
        if (KppBoundaryLayer.ON && KppBoundaryLayer.isReady()) {
            return runImplicitVertical(g, st, surfaceT, src, seasonSeconds, substeps, skipClamp);
        }
        int nx = g.nx, ny = g.ny, nz = g.nz, n3 = nx * ny * nz;
        // ★ 2026-11-07（R3）：显式通量平流必须满足 CFL；w 来自连续方程时尤其关键。
        // ★ 只在 R3 路径上自适应：v1 fallback 必须逐位不变（v1 的 CFL 本来就在 0.2 以内，
        //   但 need=31>30 会把 30 子步抬到 31，改变 v1 的解 —— 不能用）。
        // 2026-11-11: LOCAL_V_ON produces a genuinely 3D flow whose vertical velocity can violate
        // the explicit CFL at the default substep count (measured 1.577 > 1). Adapt whenever the
        // LOCAL velocity is on; the default path stays bit-identical.
        // ★★ 2026-12-11（F-3，数值稳定性）：CFL 自适应子步**无条件生效**。
        //   旧写法只在 R3 动量打开时才算 CFL，而 R3 生产上默认关 ⟹ 显式平流固定 30 子步，
        //   一旦 |u|/dx+|v|/dy+|w|/dz 超过 CFL_MAX/dt 就指数放大。实测（NANTRACE，赤道 j≈5-7）：
        //   T 在几万秒内从 ~300 K 涨到 1e297 ⟹ lapH=Infinity ⟹ 整行 NaN ⟹ 投影把 uF 放大到 2e6 m/s。
        //   这是 CFL 违反，不是参数问题：dt 必须由 max(|uF|/dx+|vF|/dy+|wF|/dz) 决定。
        int steps = AdvectionDiffusionSolver.cflSteps(g, st, seasonSeconds, substeps);
        LAST_STEPS = steps;
        double dt = seasonSeconds / steps;
        // ★ 2026-11-11（深层收支仪器）：记下本次的显式 CFL 数；>1 表示格式本身不稳定。
        if (DeepBudget.ON) {
            double cfl = AdvectionDiffusionSolver.cflRate(g, st) * dt;
            if (cfl > DeepBudget.LAST_CFL) {
                DeepBudget.LAST_CFL = cfl;
            }
        }
        double[] adv = new double[n3];
        double[] tn = new double[n3];
        // Redi isopycnal diffusion (computed once per call: operator split).
        double[] redi = new double[n3];
        if (RediDiffusion.ON) RediDiffusion.tendency(g, st, st.t, redi);
        double maxd = 0.0;
        for (int step = 0; step < steps; step++) {
            st.fillDryGhosts();
            if (STEP_TRACE) {
                double _s = 0.0;
                for (int _i = 0; _i < n3; _i++) _s += st.t[_i];
                if (STEP_N < STEP_SUM.length) STEP_SUM[STEP_N] = _s;
                STEP_N++;
            }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double d = AdvectionDiffusionSolver.divTemperature(g, st, i, j, k);
                        if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                            d -= st.t[q] * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                        }
                        adv[q] = d;
                    }
                }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    // ★ 2026-11-11（深层收支仪器）：每列算一次纬度带与面积权，默认关时零成本。
                    final int bandJ = DeepBudget.ON ? DeepBudget.band(g, j) : 0;
                    final double cosJ = DeepBudget.ON ? Math.max(0.05, g.cosLat(j)) : 1.0;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        if (k == 0) {
                            // 2026-12-02 (S7 / F2): cell 0 participates (no SST Dirichlet).
                            // The surface layer then conserves heat like every other layer.
                            double t0 = st.t[q];
                            double tw0 = g.isWet(g.westOf(i), j, 0) ? st.t[st.idx(g.westOf(i), j, 0)] : t0;
                            double te0 = g.isWet(g.eastOf(i), j, 0) ? st.t[st.idx(g.eastOf(i), j, 0)] : t0;
                            double ts0 = g.isWet(i, j - 1, 0) ? st.t[st.idx(i, j - 1, 0)] : t0;
                            double tnn0 = g.isWet(i, j + 1, 0) ? st.t[st.idx(i, j + 1, 0)] : t0;
                            double aj0 = g.cellAreaM2(j);
                            double an0 = 0.5 * (aj0 + g.cellAreaM2(Math.min(g.ny - 1, j + 1)));
                            double as0 = 0.5 * (aj0 + g.cellAreaM2(Math.max(0, j - 1)));
                            double kh0 = AdvectionDiffusionSolver.khAt(g, 0);
                            double lapH0 = kh0 * ((aj0 * (te0 - t0) / g.dx - aj0 * (t0 - tw0) / g.dx) / (aj0 * g.dx)
                                               + (an0 * (tnn0 - t0) / g.dy - as0 * (t0 - ts0) / g.dy) / (aj0 * g.dy));
                            double lapZ0 = 0.0;
                            if (1 < g.wetLayers[g.idx(i, j)]) {
                                double t1 = st.t[st.idx(i, j, 1)];
                                double km = 0.5 * (AdvectionDiffusionSolver.kvAt(g, st, i, j, 0)
                                                 + AdvectionDiffusionSolver.kvAt(g, st, i, j, 1));
                                double dzm = 0.5 * (g.dz[0] + g.dz[1]);
                                lapZ0 = km * (t1 - t0) / (dzm * g.dz[0]);
                            }
                            double srcK = (src == null ? 0.0 : src[q]);
                            tn[q] = t0 + dt * (-adv[q] + lapH0 + lapZ0 + srcK + redi[q]);
                            if (F3_TRACE && !Double.isFinite(tn[q]) && F3_N < 5) {
                                F3_N++;
                                System.out.println(String.format(java.util.Locale.ROOT,
                                    "F3T i=%d j=%d t0=%.4e adv=%.4e lapH=%.4e lapZ=%.4e src=%.4e redi=%.4e dt=%.4e",
                                    i, j, t0, adv[q], lapH0, lapZ0, srcK, redi[q], dt));
                            }
                            continue;
                        }
                        double t = st.t[q], dz = g.dz[k];
                        double tw = g.isWet(g.westOf(i), j, k) ? st.t[st.idx(g.westOf(i), j, k)] : t;
                        double te = g.isWet(g.eastOf(i), j, k) ? st.t[st.idx(g.eastOf(i), j, k)] : t;
                        double ts = g.isWet(i, j - 1, k) ? st.t[st.idx(i, j - 1, k)] : t;
                        double tnn = g.isWet(i, j + 1, k) ? st.t[st.idx(i, j + 1, k)] : t;
                        double tup = st.t[st.idx(i, j, k - 1)];
                        // A3: below the seabed -> zero gradient (dry cells do not participate).
                        double tdn = (k + 1 < g.wetLayers[g.idx(i, j)]) ? st.t[st.idx(i, j, k + 1)] : t;
                        // 2026-12-02 (S7 / F3): horizontal diffusion on FACE AREAS.
                        double aj = g.cellAreaM2(j);
                        double an = 0.5 * (aj + g.cellAreaM2(Math.min(g.ny - 1, j + 1)));
                        double as = 0.5 * (aj + g.cellAreaM2(Math.max(0, j - 1)));
                        double khk = AdvectionDiffusionSolver.khAt(g, k);
                        double lapH = khk * ((aj * (te - t) / g.dx - aj * (t - tw) / g.dx) / (aj * g.dx)
                                           + (an * (tnn - t) / g.dy - as * (t - ts) / g.dy) / (aj * g.dy));
                        // 2026-12-02 (S7 / F1): vertical diffusion in FLUX form (shared face flux).
                        double lapZ;
                        {
                            double kC = AdvectionDiffusionSolver.kvAt(g, st, i, j, k);
                            double fTop = 0.0, fBot = 0.0;
                            if (k > 0) {
                                double kUp = AdvectionDiffusionSolver.kvAt(g, st, i, j, k - 1);
                                double km = 0.5 * (kC + kUp), dzm = 0.5 * (dz + g.dz[k - 1]);
                                fTop = km * (tup - t) / dzm;
                            }
                            if (k + 1 < g.wetLayers[g.idx(i, j)]) {
                                double kDn = AdvectionDiffusionSolver.kvAt(g, st, i, j, k + 1);
                                double km = 0.5 * (kC + kDn), dzm = 0.5 * (dz + g.dz[k + 1]);
                                fBot = km * (t - tdn) / dzm;
                            }
                            lapZ = (fTop - fBot) / dz;
                        }
                        double cv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
                        // ★ 2026-11-17（P3 第 5 步，回退）：面式 KPP 扩散**不能**用显式步。
                        //   实测（NKPPPROD）：Kt~0.3 m²/s、dz=50 m、dt=8.6e4 s ⟹ dt·Kt/dz² ≈ 10 ≫ 1
                        //   ⟹ 全部湿格 NaN。现有 cflSteps 只算平流，不含扩散。
                        //   正确做法是**逐列隐式（三对角）**：原型见 probe\NKPPCOL 的 Thomas 求解。
                        //   在隐式版接上之前，ON 路径不接生产。
                        if (q == TRACE_Q) {
                            TRACE_SUM[0] += -adv[q] * dt;
                            TRACE_SUM[1] += -AdvectionDiffusionSolver.advVerticalPart(g, st, st.t, i, j, k) * dt;
                            TRACE_SUM[2] += lapH * dt;
                            TRACE_SUM[3] += lapZ * dt;
                            TRACE_SUM[4] += (src == null ? 0.0 : src[q]) * dt;
                            TRACE_SUM[5] += redi[q] * dt;
                        }
                        double v = t + dt * (-adv[q] + lapH + lapZ + (src == null ? 0.0 : src[q]) + redi[q]);
                        if (i == DBG_I && j == DBG_J && k == DBG_K && !Double.isFinite(v)) {
                            int q0 = st.idx(i, j, 0);
                            System.out.println(String.format(java.util.Locale.ROOT,
                                "DBG_T step=%d t=%.4f adv=%.3e lapH=%.3e lapZ=%.3e cv=%.3e src=%.3e redi=%.3e dt=%.3e s0=%.4f h=%.2f k0t=%.4f",
                                step, t, adv[q], lapH, lapZ,
                                AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz),
                                src == null ? 0.0 : src[q], redi[q], dt,
                                st.s[q0], st.mixedLayerDepth[j * g.nx + i], st.t[q0]));
                            System.out.println(String.format(java.util.Locale.ROOT,
                                "DBG_FACES ready=%s uF=%.3e uW=%.3e vF=%.3e vS=%.3e wF=%.3e wTop=%.3e",
                                VelocityProjection.FACES_READY,
                                st.uF[q], st.uF[st.idx(g.westOf(i), j, k)],
                                st.vF[q], st.vF[st.idx(i, j - 1, k)],
                                st.wF[q], k > 0 ? st.wF[st.idx(i, j, k - 1)] : 0.0));
                        }
                        // ★ 2026-11-11（深层收支仪器）：逐项记账（只读，不改 v）。默认关。
                        //   只记【湿层】：海底以下的干格是 ghost，没有对应的体积权重，
                        //   记进去会让账本不闭合（实测极带虚高 +3 K/yr 就是这么来的）。
                        if (DeepBudget.ON && k < g.wetLayers[g.idx(i, j)]) {
                            double wv = dt * dz * cosJ;
                            DeepBudget.add(bandJ, DeepBudget.T_ADV, k, -adv[q] * wv);
                            DeepBudget.add(bandJ, DeepBudget.T_ADV_V, k,
                                    -AdvectionDiffusionSolver.advVerticalPart(g, st, st.t, i, j, k) * wv);
                            DeepBudget.add(bandJ, DeepBudget.T_DIFF_H, k, lapH * wv);
                            DeepBudget.add(bandJ, DeepBudget.T_DIFF_V, k, lapZ * wv);
                            DeepBudget.add(bandJ, DeepBudget.T_SRC, k, (src == null ? 0.0 : src[q]) * wv);
                            DeepBudget.add(bandJ, DeepBudget.T_REDI, k, redi[q] * wv);
                        }
                        // ★ 2026-11-09（阶段 2）：max|ΔT| 只统计平流/扩散变化，
                        //   不把冻结钳制算进去——否则物理约束会触发数值兜底（已删）。
                        double dAdv = Math.abs(v - t);
                        // ★ 2026-11-03（stage 3 接入 progn T）：T≥Tf(S)，子步内钳制。
                        // ★ 2026-11-04（A3）：钳制同时做【潜热记账】（{@link #FREEZE_LEDGER_ON}）。
                        double tf = FreezingPoint.kelvin(st.s[q]);
                        if (!skipClamp && v < tf) {
                            double deficit = tf - v;
                            LAST_DEFICIT += deficit;
                            AdvectionDiffusionSolver.SurfaceAudit obs = AdvectionDiffusionSolver.surfaceAudit();
                            if (obs != null && k < g.wetLayers[js]) {
                                double heat = deficit * dz * g.cellAreaM2(j) * OceanConstants.RHO_REF * OceanConstants.C_OCEAN;
                                obs.explicitClampJ += heat;
                                if (step == 0) obs.firstClampJ += heat;
                            }
                            if (DeepBudget.ON && k < g.wetLayers[g.idx(i, j)])
                                DeepBudget.add(bandJ, DeepBudget.T_FRZ_LOOP, k, deficit * dz * cosJ);
                            if (FREEZE_LEDGER_ON) {
                                double massIce = AdvectionDiffusionSolver.RHO0
                                        * AdvectionDiffusionSolver.CP_SEA * deficit / L_FUSION;   // kg/m³
                                double dhi = massIce * dz / RHO_ICE;                              // m
                                st.iceThickness[js] += dhi;
                                LAST_ICE_MADE += dhi;
                                LAST_LATENT_J += AdvectionDiffusionSolver.RHO0
                                        * AdvectionDiffusionSolver.CP_SEA * deficit * dz;
                                LAST_ICE_CELLS++;
                            }
                            v = tf;
                        }
                        tn[q] = v;
                        maxd = Math.max(maxd, dAdv);
                    }
                }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        st.t[q] = tn[q];
                    }
                }
        }
        LAST_MAX_DT = maxd;
        return maxd;
    }

    /**
     * ★ 2026-11-17（P3 第 5c）：**显式平流/水平扩散 + 隐式垂向扩散**（逐列三对角）。
     *
     * <p>为什么必须隐式：显式版在 KPP 的 Kt（~0.3 m²/s）下 `dt·Kt/dz² ≈ 10`，实测全部湿格 NaN
     * （交接文档 §20）。隐式无此限制，且是海洋模式的标准做法。
     *
     * <p>方程（每个子步、每列）：`(T*-T)/dt = -adv + KH∇²_h + S + Redi` 取显式；
     * 垂向 `∂/∂z(Kt ∂T/∂z)` 取【新时刻】：
     * <pre>
     *   (1 + dt·(kup+kdn))·T_k − dt·kup·T_{k−1} − dt·kdn·T_{k+1} = T*_k
     *   kup = Kt_{k−1/2}/(dz_k·dz̄),  kdn = Kt_{k+1/2}/(dz_k·dz̄)
     * </pre>
     * 边界：k=0 是 Dirichlet（surfaceT），海底零通量；系数与 {@code probe\NKPPCOL} 的 Thomas 版逐项一致。
     *
     * <p>⚠ 本路径**不做** DeepBudget 记账与冻结记账（{@code FREEZE_LEDGER_ON}），只做 T≥Tf 钳制；
     * 打开 KPP 时这些诊断会缺项，已在交接文档记账。
     */
    private static double runImplicitVertical(OceanGrid g, OceanState st, double[] surfaceT,
                                              double[] src, double seasonSeconds, int substeps,
                                              boolean skipClamp) {
        int nx = g.nx, ny = g.ny, nz = g.nz, n3 = nx * ny * nz;
        // ★★ 2026-12-11（F-3，数值稳定性）：CFL 自适应子步**无条件生效**。
        //   旧写法只在 R3 动量打开时才算 CFL，而 R3 生产上默认关 ⟹ 显式平流固定 30 子步，
        //   一旦 |u|/dx+|v|/dy+|w|/dz 超过 CFL_MAX/dt 就指数放大。实测（NANTRACE，赤道 j≈5-7）：
        //   T 在几万秒内从 ~300 K 涨到 1e297 ⟹ lapH=Infinity ⟹ 整行 NaN ⟹ 投影把 uF 放大到 2e6 m/s。
        //   这是 CFL 违反，不是参数问题：dt 必须由 max(|uF|/dx+|vF|/dy+|wF|/dz) 决定。
        int steps = AdvectionDiffusionSolver.cflSteps(g, st, seasonSeconds, substeps);
        LAST_STEPS = steps;
        double dt = seasonSeconds / steps;
        double[] adv = new double[n3];
        double[] tn = new double[n3];
        double[] redi = new double[n3];
        if (RediDiffusion.ON) RediDiffusion.tendency(g, st, st.t, redi);
        int stride = nz + 1;
        double[] a = new double[nz], b = new double[nz], c = new double[nz], r = new double[nz];
        double[] cp = new double[nz], rp = new double[nz], sol = new double[nz];
        double maxd = 0.0;
        for (int step = 0; step < steps; step++) {
            st.fillDryGhosts();
            if (STEP_TRACE) {
                double _s = 0.0;
                for (int _i = 0; _i < n3; _i++) _s += st.t[_i];
                if (STEP_N < STEP_SUM.length) STEP_SUM[STEP_N] = _s;
                STEP_N++;
            }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double d = AdvectionDiffusionSolver.divTemperature(g, st, i, j, k);
                        if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                            d -= st.t[q] * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                        }
                        adv[q] = d;
                    }
                }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                    int base = js * stride;
                    double t0 = surfaceT[js];
                    // (1) explicit part WITHOUT the vertical diffusion
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        if (k == 0) { tn[q] = t0; continue; }
                        double t = st.t[q];
                        double tw = g.isWet(g.westOf(i), j, k) ? st.t[st.idx(g.westOf(i), j, k)] : t;
                        double te = g.isWet(g.eastOf(i), j, k) ? st.t[st.idx(g.eastOf(i), j, k)] : t;
                        double ts = g.isWet(i, j - 1, k) ? st.t[st.idx(i, j - 1, k)] : t;
                        double tnn = g.isWet(i, j + 1, k) ? st.t[st.idx(i, j + 1, k)] : t;
                        double lapH = AdvectionDiffusionSolver.khAt(g, k)
                                * ((tw + te - 2.0 * t) / (g.dx * g.dx)
                                 + (ts + tnn - 2.0 * t) / (g.dy * g.dy));
                        tn[q] = t + dt * (-adv[q] + lapH + (src == null ? 0.0 : src[q]) + redi[q]);
                    }
                    // (2) implicit vertical diffusion, k = 1..wl-1
                    int m = wl - 1;
                    if (m > 0) {
                        for (int k = 1; k < wl; k++) {
                            double dzu = 0.5 * (g.dz[k - 1] + g.dz[k]);
                            double dzd = (k + 1 < wl) ? 0.5 * (g.dz[k] + g.dz[k + 1]) : g.dz[k];
                            double kup = KppBoundaryLayer.KT_FACE[base + k] / (g.dz[k] * dzu);
                            double kdn = (k + 1 < wl)
                                    ? KppBoundaryLayer.KT_FACE[base + k + 1] / (g.dz[k] * dzd) : 0.0;
                            int ix = k - 1;
                            a[ix] = -dt * kup;
                            c[ix] = -dt * kdn;
                            b[ix] = 1.0 + dt * (kup + kdn);
                            double rhs = tn[st.idx(i, j, k)];
                            if (k == 1) rhs += dt * kup * t0;
                            r[ix] = rhs;
                        }
                        boolean ok = Math.abs(b[0]) > 1.0e-30;
                        if (ok) {
                            cp[0] = c[0] / b[0];
                            rp[0] = r[0] / b[0];
                            for (int k2 = 1; k2 < m; k2++) {
                                double mm = b[k2] - a[k2] * cp[k2 - 1];
                                if (!(Math.abs(mm) > 1.0e-30)) { ok = false; break; }
                                cp[k2] = c[k2] / mm;
                                rp[k2] = (r[k2] - a[k2] * rp[k2 - 1]) / mm;
                            }
                        }
                        if (ok) {
                            sol[m - 1] = rp[m - 1];
                            for (int k2 = m - 2; k2 >= 0; k2--) sol[k2] = rp[k2] - cp[k2] * sol[k2 + 1];
                            for (int k = 1; k < wl; k++) tn[st.idx(i, j, k)] = sol[k - 1];
                        }
                    }
                }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        double v = tn[q];
                        if (k > 0) {
                            double tf = FreezingPoint.kelvin(st.s[q]);
                        if (!skipClamp && v < tf) {
                            // Below, tn is written rather than v. This is potential, NOT delivered heat.
                            AdvectionDiffusionSolver.SurfaceAudit obs = AdvectionDiffusionSolver.surfaceAudit();
                            if (obs != null) obs.implicitRejectedClampJ += (tf-v) * g.dz[k]
                                    * g.cellAreaM2(j) * OceanConstants.RHO_REF * OceanConstants.C_OCEAN;
                            v = tf;
                        }
                        }
                        if (!Double.isFinite(v)) v = st.t[q];
                        maxd = Math.max(maxd, Math.abs(v - st.t[q]));
                    }
                    for (int k = 0; k < wl; k++) st.t[st.idx(i, j, k)] = tn[st.idx(i, j, k)];
                }
        }
        LAST_MAX_DT = maxd;
        return maxd;
    }
}
