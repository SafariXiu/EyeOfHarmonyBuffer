package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;

/**
 * ★ 2026-11-02（方案 B 第一步）：S 的季节内 prognostic flux-form 输运。
 * <p>放弃稳态奇异系统（S=const 零空间 + 全局 corr），改为显式时间步：
 * <pre>
 *   dS/dt = -div(uS) + KH ∇²_h S + KV ∂²S/∂z² + 表面 E−P/冰盐
 * </pre>
 * 面通量用 {@link AdvectionDiffusionSolver#divFlux}（已验证 Σ=0），
 * 表面淡水通量按混合层厚度 h 稀释（不是 dz0）。
 * <p>守恒性：内部面通量严格抵消；总量只随 E−P/冰盐变化（物理上就该变）。
 */
public final class PrognosticSalinity {
    /**
     * ★ 2026-12-10（S-a）：垂向扩散用**通量形式**（默认开）。
     *
     * <p>为什么是「修」不是「调」：{@code kvAt} 通过 MLD 随 (i,j) 变化，格心拉普拉斯形式
     * 在零通量边界下不满足 {@code Σ lap·dV = 0}（实测 S_DIFF=+8.9 / 年，凭空造盐）。
     * 通量形式是同一连续算子的正确离散，不含任何新参数。false 分支仅供 A/B。
     */
    public static boolean SALT_DIFF_FLUX_FORM = true;
    /** ★ 2026-12-10（P19 对账）：默认关；同时记「实际 fw」与「记进 S_SURF 的 src·dz」。 */
    public static boolean TRACE_S = false;
    /** ★ P4 实验（delta）：冰析盐（真盐通量），与淡水场分开。 */
    static double[] fwB = null;
    /** ★ 2026-12-11（P21-b）：走了淡水通道、盐还没还的水量 [kg/(m²s)]（见 OceanState.iceReturnWater）。 */
    static double[] fwRet = null;
    /** 新物理冰模型独立通量：水量 kg/(m²s)、真盐 kg/(m²s)，每季消费清零。 */
    static double[] bulkWaterF = null, bulkSaltF = null;
    public static double TRACE_FW_DT = 0, TRACE_SRC_DZ = 0;
    public static long TRACE_N = 0;

    public static double LAST_TOTAL0 = 0.0, LAST_TOTAL1 = 0.0;
    /**
     * ★ 2026-12-06（A3 诊断臂，**默认关**）：逐 substep 记录平流项的全球柱积分与当时的开关态。
     * <p>关掉时只有一次布尔判断，逐位不变、不进 configStamp。
     * <p>用途：定位"平流通量在末态守恒、但全年积分不为零"的矛盾。
     */
    public static boolean ADV_DIAG = false;
    public static final double[] ADV_DIAG_SUM = new double[256];
    public static final boolean[] ADV_DIAG_FACES = new boolean[256];
    public static final double[] ADV_DIAG_SURFW = new double[256];
    public static int ADV_DIAG_N = 0;
    /** Salt budget decomposition (units: psu * m, same weighting as total()). */
    public static double LAST_D_ADV = 0.0, LAST_D_DIFF = 0.0, LAST_D_SURF = 0.0, LAST_D_CLIP = 0.0;
    /** Redi（涡致）项的贡献：原先**没有被任何分项累计**，导致四项之和永远对不上总变化。 */
    public static double LAST_D_REDI = 0.0;
    public static int LAST_CLIP_LO = 0, LAST_CLIP_HI = 0;
    /** 本次实际用的子步数（CFL 自适应）。 */
    public static int LAST_STEPS = 0;
    /** 表面淡水只作用在表层 dz0（造强盐度盖）。默认关（代码曾误置 true；2026-11-09 修正）。 */
    public static boolean THIN_SURF_FW_ON = false;

    private PrognosticSalinity() {}

    /**
     * 诊断（A-1）：冰析盐的**累计虚拟盐通量** [kg/m²]（\sum iceSaltFlux·dt，跨季节累加）。
     * 包内可见 + 公开 getter：它不是开关，不该出现在 A7 的总表里。
     */
    static double ICE_SALT_SUM = 0.0;
    /** ★ 2026-12-10（P4 归因）：冰盐通量的**面积加权**累计 [kg 盐]，用于预测全球盐变化。 */
    public static double ICE_SALT_MASS = 0.0;
    /** ★ 2026-12-10（盐漂相位）：冰盐通量的**面积加权绝对值**累计 [kg 盐]。
     *  net/gross 的比值说明「季节内析盐-还盐」抵消了多少：接近 1 ⟹ 几乎没有循环；接近 0 ⟹ 大循环小残差。 */
    public static double ICE_SALT_ABS = 0.0;
    /** 逐列累计（kg/m²），布局 js = j*nx+i；供探针按纬度带统计。 */
    static double[] ICE_SALT_COL = new double[0];

    /** 探针可读：全场合计 [kg/m²]。 */
    public static double iceSaltSum() { return ICE_SALT_SUM; }

    /** 探针可读：某一列累计的冰析盐（虚拟淡水通量，正=融冰加淡水）[kg/m²]。 */
    public static double iceSaltAt(int js) {
        return (js >= 0 && js < ICE_SALT_COL.length) ? ICE_SALT_COL[js] : 0.0;
    }

    /**
     * ★ 2026-12-11（P21 账本）：冰-海交换给**海洋**的累计盐变化 [psu·m³，面积加权，正 = 海洋得盐]。
     *
     * <p>与 {@link #ICE_SALT_MASS}（淡水口径，kg 水）配对使用，构成闭合的盐账：
     * <pre>
     *   ΔS_ocean = Σ srcIce·dt·dz·A                     （本值）
     *   ΔS_ice   = −S_ice · ICE_SALT_MASS                 （冰按 bulk 4 psu 收盐）
     *   ΔS_ocean + ΔS_ice = −Σ (s·fw·dt)                 （剩下的"淡水浓缩项"，与冰质量不平衡同源）
     * </pre>
     * 这三行就是 P21 验收的仪器：前两行可量、第三行给出**可归因**的残差，
     * 而不是一个匿名的"盐漂"。
     */
    public static double ICE_SALT_OCEAN = 0.0;

    /**
     * ★ 2026-12-11（P21 / CICE #706）：冰-海交换的**有效盐度** {@code s − S_ice}。
     *
     * <p>为什么不再是 {@code s}：盐是冰体积上的示踪物（CICE 科学手册，D1），冰不是纯淡水。
     * <ul>
     *   <li>结冰（fw &lt; 0）：海洋失去淡水 ⟹ 浓缩效应 {@code −s·fw}；但只把 {@code S_ice·|fw|} 的盐
     *       交给冰 ⟹ 净 {@code −(s − S_ice)·fw}（= 盐水浓缩，而 4 psu 的盐随冰走）；</li>
     *   <li>融冰（fw &gt; 0）：海洋收回的是 **S_ice psu 的水**，不是 0 psu 的纯淡水 ⟹ 同样只差
     *       {@code (s − S_ice)}。旧写法（只用 s）等价于"冰盐度为 0，融冰还回纯淡水"，
     *       于是同一份 brine 被按 35 psu 记了一次析出、又按 35 psu 记了一次归还。</li>
     * </ul>
     *
     * <p>结冰且源水比冰还淡（{@code s < S_ice}）时，冰不可能比源水更咸 ⟹ 取 {@code sIce = s}
     * （净效应 0）。融冰不受此限：冰按自己的 bulk 盐度还盐。
     */
    static double iceExchangeSalinity(double s, double fwIce) {
        double sIce = OceanConstants.S_ICE_BULK;
        if (fwIce < 0.0 && s < sIce) sIce = s;
        return s - sIce;
    }

    public static double run(OceanGrid g, OceanState st, SeaSurfaceForcing f, double theta,
                             double seasonSeconds, int substeps) {
        // ★ 2026-11-17（P3 第 5d）：KPP 打开时盐度也必须用同一套面系数 + 隐式垂向扩散，
        //   否则"打开 KPP"只混温度、盐度不混（半个混合层）。默认 OFF 不进此分支。
        if (KppBoundaryLayer.ON && KppBoundaryLayer.isReady()) {
            return runImplicitVertical(g, st, f, theta, seasonSeconds, substeps);
        }
        int nx = g.nx, ny = g.ny, nz = g.nz, n3 = nx * ny * nz;
        // ★ 2026-11-07（R3）：同 PrognosticT —— 显式通量平流按 CFL 自适应子步。
        // ★ 只在 R3 路径上自适应（v1 fallback 逐位不变）。
        // ★★ 2026-12-11（F-3）：与 PrognosticT 同一条规矩 —— CFL 自适应子步无条件生效。
        int steps = AdvectionDiffusionSolver.cflSteps(g, st, seasonSeconds, substeps);
        LAST_STEPS = steps;
        double dt = seasonSeconds / steps;
        double[] fw = new double[nx * ny];
        // ★ 2026-12-15（P4 标准路线）：优先读每季一次共享 FW_WATER（prepareSeasonFreshwater）；
        //   它已经含 P−E+runoff − 落雪 + 上一季雪/冰清理水 + 雪冰热力融水，并已扣全球均值。
        //   非 FLUX_BOUNDARY 的旧路径没有 prepare，退回 effectiveFreshwater + 本地扣均值。
        double[] fwPrepared = AdvectionDiffusionSolver.FW_SURF_SEASON;
        if (fwPrepared != null && fwPrepared.length == nx * ny) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j)) fw[j * nx + i] = fwPrepared[j * nx + i];
        } else {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    fw[js] = AdvectionDiffusionSolver.effectiveFreshwaterKgM2S(f, st, i, j, theta);
                }
            // ★ 2026-11-09（盐收支）：去掉 E−P 的全球面积加权平均 = 河流回流。
            //   刚性盖 Boussinesq 用虚拟盐通量，全球 E−P 不平衡会逐年积盐
            //   （实测 6 年 S 33.7→48.3）。冰盐通量不参与均值，保留季节循环。
            double sumFw = 0.0, areaW = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    double w = Math.max(0.05, g.cosLat(j));   // 2026-12-07: 几何唯一入口（PLANE ⟹ 1）
                    sumFw += fw[j * nx + i] * w;
                    areaW += w;
                }
            double fwMean = areaW > 0 ? sumFw / areaW : 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j)) fw[j * nx + i] -= fwMean;
        }
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                if (ICE_SALT_COL.length != nx * ny) ICE_SALT_COL = new double[nx * ny];
                ICE_SALT_SUM += st.iceSaltFlux[js] * seasonSeconds;
                ICE_SALT_MASS += st.iceSaltFlux[js] * g.cellAreaM2(j) * seasonSeconds;
                ICE_SALT_ABS += Math.abs(st.iceSaltFlux[js]) * g.cellAreaM2(j) * seasonSeconds;
                ICE_SALT_COL[js] += st.iceSaltFlux[js] * seasonSeconds;
                if (fwB == null) fwB = new double[nx * ny];
                if (fwRet == null) fwRet = new double[nx * ny];
                if (bulkWaterF == null) { bulkWaterF = new double[nx * ny]; bulkSaltF = new double[nx * ny]; }
                bulkWaterF[js] = st.bulkIceWaterFlux[js];
                bulkSaltF[js] = st.bulkIceSaltFlux[js];
                st.bulkIceWaterFlux[js] = 0.0;
                st.bulkIceSaltFlux[js] = 0.0;
                fwB[js] = st.iceSaltFlux[js];
                if (Boolean.getBoolean("p4.nobrine")) fwB[js] = 0.0;   // ★ 实验臂：只关冰盐
                st.iceSaltFlux[js] = 0.0;
                // ★ 2026-12-11（P21-b）：水已走淡水通道、盐还没还的那部分（aNew<1e-9 的冰净空）。
                fwRet[js] = st.iceReturnWater[js];
                st.iceReturnWater[js] = 0.0;
                st.iceReturnFreshWater[js] = 0.0;   // 雪冰清理水与海水冰清理水同走淡水通道
            }
        LAST_TOTAL0 = total(g, st);
        // ★★ 2026-12-10（P4）：表面盐通量改用**参考盐度 S_REF**，使它对全球盐总量中性。
        // 旧写法 src = -s*fw/(rho*h) 用**局地** s => 全球积分 = -sum(s*fw)/rho0 != 0（只要 s 有空间结构），
        // 表面淡水项就会**凭空造盐/毁盐** —— 这正是 P4「虚拟盐通量」的真问题，
        // 也是 W-1 把 P 场改对后盐漂被放大 4.7 倍的机制（问题链 §9.64）。
        // 换成 S_REF 后：全球积分 = -S_REF*sum(fw)/rho0 = 0（W-1 已保证 ∮(P-E)=0）⟹ 构造性守恒。
        // S_REF 由本世界**初始盐总量/湿体积**给出（零新常数，不是拍的 35 psu）。
        S_REF = (volumeWet(g) > 0.0) ? LAST_TOTAL0 / volumeWet(g) : 35.0;
        LAST_D_ADV = 0.0; LAST_D_DIFF = 0.0; LAST_D_SURF = 0.0; LAST_D_CLIP = 0.0; LAST_D_REDI = 0.0;
        LAST_CLIP_LO = 0; LAST_CLIP_HI = 0;
        double[] adv = new double[n3];
        double[] ns = new double[n3];
        double[] redi = new double[n3];
        if (RediDiffusion.ON) RediDiffusion.tendency(g, st, st.s, redi);
        for (int step = 0; step < steps; step++) {
            st.fillDryGhosts();
            double advStepSum = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double d = AdvectionDiffusionSolver.divFlux(g, st, st.s, i, j, k);
                        if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                            d -= st.s[q] * AdvectionDiffusionSolver.divU(g, st, i, j, k);
                        }
                        adv[q] = d;
                        // A3 诊断臂（默认关）：逐 substep 记录平流项的全球柱积分（m^3·psu/s）。
                        if (ADV_DIAG && k < g.wetLayers[g.idx(i, j)]) {
                            advStepSum += -d * g.dz[k] * g.cellAreaM2(j);
                        }
                    }
                }
            if (ADV_DIAG && ADV_DIAG_N < ADV_DIAG_SUM.length) {
                ADV_DIAG_SUM[ADV_DIAG_N] = advStepSum;
                ADV_DIAG_FACES[ADV_DIAG_N] = VelocityProjection.FACES_READY;
                ADV_DIAG_SURFW[ADV_DIAG_N] = VelocityProjection.surfW(1, 30, nx);
                ADV_DIAG_N++;
            }
            double maxd = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int js = j * nx + i;
                    // ★ 2026-12-08（T1T2 对照 P3）：干格不许进累加器（total() 只数 k < wetLayers）。
                    int wl = g.wetLayers[js];
                    double hMl = Math.max(g.dz[0], st.mixedLayerDepth[js]);
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double s = st.s[q], dz = g.dz[k];
                        double sw = g.isWet(g.westOf(i), j, k) ? st.s[st.idx(g.westOf(i), j, k)] : s;
                        double se = g.isWet(g.eastOf(i), j, k) ? st.s[st.idx(g.eastOf(i), j, k)] : s;
                        double ss = g.isWet(i, j - 1, k) ? st.s[st.idx(i, j - 1, k)] : s;
                        double sn = g.isWet(i, j + 1, k) ? st.s[st.idx(i, j + 1, k)] : s;
                        double sup = (k > 0) ? st.s[st.idx(i, j, k - 1)] : s;
                        double sdn = (k + 1 < nz) ? st.s[st.idx(i, j, k + 1)] : s;
                        double lapH;
                        if (SALT_DIFF_FLUX_FORM) {
                            lapH = AdvectionDiffusionSolver.horizontalDiffusionLapFlux(g, st, i, j, k, s);
                        } else {
                            lapH = AdvectionDiffusionSolver.khAt(g, k)
                                    * ((sw + se - 2.0 * s) / (g.dx * g.dx)
                                     + (ss + sn - 2.0 * s) / (g.dy * g.dy));
                        }
                        // ★ 2026-12-10（S-a）：垂向扩散改通量形式（守恒）；旧写法保留做 A/B。
                        double lapZ;
                        if (SALT_DIFF_FLUX_FORM) {
                            lapZ = AdvectionDiffusionSolver.verticalDiffusionLapFlux(g, st, i, j, k, s);
                        } else {
                            double kv = AdvectionDiffusionSolver.kvAt(g, st, i, j, k) / (dz * dz);
                            lapZ = kv * (sup + sdn - 2.0 * s);
                        }
                        // ★ 表面 E−P/冰盐按混合层厚度均摊（所有 z<h 的层同源），
                        // 不再只堆在 k=0 —— 后者在 30 天里把表层 S 打到 20/49（实测）。
                        double src = 0.0;
                        // ★ 2026-12-07（T2 账本）：水量项（P−E，含径流）。逐格累计，kg/m^2。
                        CellBudget.addW(CellBudget.W_SURF, js, fw[js] * dt);
                        // ★ P4 实验：表面盐源只保留冰析盐；淡水稀释由 ∇·u 携带。
                        // ★ 2026-12-11（P21）：冰盐是【示踪物】⟹ 冰-海交换的盐度是 (s − S_ice)，
                        //   不是 s（旧写法等于假设冰是纯淡水）。见 iceExchangeSalinity 的推导。
                        double srcIce = 0.0;
                        if (THIN_SURF_FW_ON) {
                            if (k == 0) srcIce = -iceExchangeSalinity(s, fwB[js]) * fwB[js]
                                    / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                        } else if (g.zCenter[k] < hMl) {
                            srcIce = -iceExchangeSalinity(s, fwB[js]) * fwB[js]
                                    / (AdvectionDiffusionSolver.RHO0 * hMl);
                        }
                        // ★ 2026-12-11（P21-b）：淡水通道还水的**盐**（4 psu）—— 水那边由 ∇·u 承担。
                        double srcRet = 0.0;
                        if (THIN_SURF_FW_ON) {
                            if (k == 0) srcRet = OceanConstants.S_ICE_BULK * fwRet[js]
                                    / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                        } else if (g.zCenter[k] < hMl) {
                            srcRet = OceanConstants.S_ICE_BULK * fwRet[js]
                                    / (AdvectionDiffusionSolver.RHO0 * hMl);
                        }
                        double srcBulk = 0.0;
                        if (THIN_SURF_FW_ON) {
                            if (k == 0) srcBulk = (1000.0 * bulkSaltF[js] - s * bulkWaterF[js])
                                    / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                        } else if (g.zCenter[k] < hMl) {
                            srcBulk = (1000.0 * bulkSaltF[js] - s * bulkWaterF[js])
                                    / (AdvectionDiffusionSolver.RHO0 * hMl);
                        }
                        src = srcIce + srcRet + srcBulk;
                        if (k == 0) src += s * AdvectionDiffusionSolver.divU(g, st, i, j, 0);
                        if (TRACE_S) {
                            TRACE_SRC_DZ += src * dt * dz;
                            if (k == 0) { TRACE_FW_DT += fw[js] * dt; TRACE_N++; }
                        }
                        double vRaw = s + dt * (-adv[q] + lapH + lapZ + src + redi[q]);
                        // ★ 2026-11-27（P1 盐收支取证）：**加面积权重**，否则三项与 total() 不可比。
                        // ★ 2026-12-08（T1T2 对照 P3）：累加器只数湿层。
                        //   原来跑 k < nz，干格的扩散倾向被记进分项、却永远不进 total()：
                        //   球面上 93% 的盐变化被记成"未归因"（2026-12-07 实测）。
                        //   只动累加器、不动状态（st.s 的写在下面 ns[q]）⟹ 求解行为逐位不变。
                        double ar = g.cellAreaM2(j);
                        boolean accWet = k < wl;
                        if (accWet) {
                            LAST_D_ADV += (-adv[q]) * dt * dz * ar;
                            LAST_D_DIFF += (lapH + lapZ) * dt * dz * ar;
                            LAST_D_SURF += src * dt * dz * ar;
                            ICE_SALT_OCEAN += (srcIce + srcRet) * dt * dz * ar;   // P21：冰支给出的盐变化（账本配对用）
                            LAST_D_REDI += redi[q] * dt * dz * ar;
                        }
                        double v = vRaw;
                        if (v < 0.0) { if (accWet) LAST_D_CLIP += (0.0 - vRaw) * dz; LAST_CLIP_LO++; v = 0.0; }
                        if (v > 50.0) { if (accWet) LAST_D_CLIP += (50.0 - vRaw) * dz; LAST_CLIP_HI++; v = 50.0; }
                        // ★ 2026-12-07（T2 账本）：盐度是**时间推进**（不是稳态解）⟹ 逐格逐项累计。
                        //   这里与上面那三个 LAST_D_* 全球累加器同源，保证口径一致。
                        if (accWet) {
                            CellBudget.addS(CellBudget.S_ADV, q, -adv[q] * dt);
                            CellBudget.addS(CellBudget.S_DIFF, q, (lapH + lapZ) * dt);
                            CellBudget.addS(CellBudget.S_SURF, q, src * dt);
                            CellBudget.addS(CellBudget.S_CLIP, q, v - vRaw);
                        }
                        maxd = Math.max(maxd, Math.abs(v - s));
                        ns[q] = v;
                    }
                }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        st.s[q] = ns[q];
                    }
                }
            if (!Double.isFinite(maxd)) break;
        }
        LAST_TOTAL1 = total(g, st);
        return LAST_TOTAL1 - LAST_TOTAL0;
    }

    /**
     * ★ 2026-12-10（P4，**已回退、仅作诊断**）：本世界初始盐总量/湿体积（≈35 psu）。
     *
     * <p>P4 曾把表面盐通量由 `−s·fw` 改为 `−S_REF·fw`（让全球积分构造性中性）。
     * **实测不支持**：两门 3-D 耦合探针的 `maxDS` 都变大（35.7 vs 28.9、21.2 vs 11.8；非受控 A/B）。
     * 机理：局地 `s` 提供**自阻尼**（淡水多处盐降更多），换成常数后该负反馈消失。
     * ⟹ **物理路径恢复为局地 `s`**；`S_REF` 只留给探针做「预测 vs 实测」对账。
     * 证据：`工作目录/中期/W-1-实施设计-2026-12-10.md` §9.72。
     */
    public static double S_REF = 35.0;

    /** 湿格总体积（m³，含面积权重）。P4 的参考盐度用它做分母。 */
    private static double volumeWet(OceanGrid g) {
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) sum += g.dz[k] * ar;
            }
        }
        return sum;
    }

    private static double total(OceanGrid g, OceanState st) {
        // ★ 2026-11-27（P1）：口径改为「湿格 + 面积权重」，与逐项累加一致。
        //   旧版把干格的陈旧 S 也算进去（k 跑到 nz），所以"总变化"从来和分项对不上。
        double sum = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) sum += st.s[st.idx(i, j, k)] * g.dz[k] * ar;
            }
        }
        return sum;
    }

    /**
     * ★ 2026-11-17（P3 第 5d）：盐度的【显式平流/水平扩散 + 隐式垂向扩散】。
     *
     * <p>与 {@code PrognosticT.runImplicitVertical} 同一套面系数（{@code KppBoundaryLayer.KT_FACE}），
     * 边界改成"上下都零通量"（盐度没有 Dirichlet 条件；表面淡水汇以显式源项进入混合层）。
     *
     * <p>⚠ 与 T 版同样的记账缺口：本路径不累计 {@code LAST_D_ADV/D_DIFF/D_SURF} 分项
     * （只保留总盐 {@code LAST_TOTAL0/1}），打开 KPP 时这些诊断会缺项。
     */
    private static double runImplicitVertical(OceanGrid g, OceanState st, SeaSurfaceForcing f,
                                              double theta, double seasonSeconds, int substeps) {
        int nx = g.nx, ny = g.ny, nz = g.nz, n3 = nx * ny * nz;
        // ★★ 2026-12-11（F-3）：与 PrognosticT 同一条规矩 —— CFL 自适应子步无条件生效。
        int steps = AdvectionDiffusionSolver.cflSteps(g, st, seasonSeconds, substeps);
        LAST_STEPS = steps;
        double dt = seasonSeconds / steps;
        double[] fw = new double[nx * ny];
        // ★ 2026-12-15（P4 标准路线）：同上，使用每季共享 FW_WATER；旧路径退回局部计算。
        double[] fwPrepared = AdvectionDiffusionSolver.FW_SURF_SEASON;
        if (fwPrepared != null && fwPrepared.length == nx * ny) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j)) fw[j * nx + i] = fwPrepared[j * nx + i];
        } else {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    fw[j * nx + i] = AdvectionDiffusionSolver.effectiveFreshwaterKgM2S(f, st, i, j, theta);
                }
            double sumFw = 0.0, areaW = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    double w = Math.max(0.05, g.cosLat(j));   // 2026-12-07: 几何唯一入口（PLANE ⟹ 1）
                    sumFw += fw[j * nx + i] * w;
                    areaW += w;
                }
            double fwMean = areaW > 0 ? sumFw / areaW : 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++)
                    if (g.isWet(i, j)) fw[j * nx + i] -= fwMean;
        }
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                if (ICE_SALT_COL.length != nx * ny) ICE_SALT_COL = new double[nx * ny];
                ICE_SALT_SUM += st.iceSaltFlux[js] * seasonSeconds;
                ICE_SALT_MASS += st.iceSaltFlux[js] * g.cellAreaM2(j) * seasonSeconds;
                ICE_SALT_ABS += Math.abs(st.iceSaltFlux[js]) * g.cellAreaM2(j) * seasonSeconds;
                ICE_SALT_COL[js] += st.iceSaltFlux[js] * seasonSeconds;
                if (fwB == null) fwB = new double[nx * ny];
                if (fwRet == null) fwRet = new double[nx * ny];
                if (bulkWaterF == null) { bulkWaterF = new double[nx * ny]; bulkSaltF = new double[nx * ny]; }
                bulkWaterF[js] = st.bulkIceWaterFlux[js];
                bulkSaltF[js] = st.bulkIceSaltFlux[js];
                st.bulkIceWaterFlux[js] = 0.0;
                st.bulkIceSaltFlux[js] = 0.0;
                fwB[js] = st.iceSaltFlux[js];
                if (Boolean.getBoolean("p4.nobrine")) fwB[js] = 0.0;   // ★ 实验臂：只关冰析盐
                st.iceSaltFlux[js] = 0.0;
                // ★ 2026-12-11（P21-b）：水已走淡水通道、盐还没还的那部分（aNew<1e-9 的冰净空）。
                fwRet[js] = st.iceReturnWater[js];
                st.iceReturnWater[js] = 0.0;
                st.iceReturnFreshWater[js] = 0.0;
            }
        LAST_TOTAL0 = total(g, st);
        double[] adv = new double[n3];
        double[] ns = new double[n3];
        double[] redi = new double[n3];
        if (RediDiffusion.ON) RediDiffusion.tendency(g, st, st.s, redi);
        int stride = nz + 1;
        double[] a = new double[nz], b = new double[nz], c = new double[nz], r = new double[nz];
        double[] cp = new double[nz], rp = new double[nz], sol = new double[nz];
        for (int step = 0; step < steps; step++) {
            st.fillDryGhosts();
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double d = AdvectionDiffusionSolver.divFlux(g, st, st.s, i, j, k);
                        if (AdvectionDiffusionSolver.ADVECTIVE_FORM) {
                            d -= st.s[q] * AdvectionDiffusionSolver.divU(g, st, i, j, k);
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
                    double hMl = Math.max(g.dz[0], st.mixedLayerDepth[js]);
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        double s = st.s[q];
                        double sw = g.isWet(g.westOf(i), j, k) ? st.s[st.idx(g.westOf(i), j, k)] : s;
                        double se = g.isWet(g.eastOf(i), j, k) ? st.s[st.idx(g.eastOf(i), j, k)] : s;
                        double ss = g.isWet(i, j - 1, k) ? st.s[st.idx(i, j - 1, k)] : s;
                        double sn = g.isWet(i, j + 1, k) ? st.s[st.idx(i, j + 1, k)] : s;
                        double lapH = AdvectionDiffusionSolver.khAt(g, k)
                                * ((sw + se - 2.0 * s) / (g.dx * g.dx)
                                 + (ss + sn - 2.0 * s) / (g.dy * g.dy));
                        double src = 0.0;
                        // ★ P4 实验：表面盐源只保留冰析盐；淡水稀释由 ∇·u 携带。
                        if (THIN_SURF_FW_ON) {
                            if (k == 0) src = -iceExchangeSalinity(s, fwB[js]) * fwB[js]
                                    / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                        } else if (g.zCenter[k] < hMl) {
                            src = -iceExchangeSalinity(s, fwB[js]) * fwB[js]
                                    / (AdvectionDiffusionSolver.RHO0 * hMl);
                        }
                        // ★ 2026-12-11（P21-b）：淡水通道还水的盐（KPP 诊断臂，与 run 同源）。
                        double srcRet = 0.0;
                        if (THIN_SURF_FW_ON) {
                            if (k == 0) srcRet = OceanConstants.S_ICE_BULK * fwRet[js]
                                    / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                        } else if (g.zCenter[k] < hMl) {
                            srcRet = OceanConstants.S_ICE_BULK * fwRet[js]
                                    / (AdvectionDiffusionSolver.RHO0 * hMl);
                        }
                        double srcBulk2 = 0.0;
                        if (THIN_SURF_FW_ON) {
                            if (k == 0) srcBulk2 = (1000.0 * bulkSaltF[js] - s * bulkWaterF[js])
                                    / (AdvectionDiffusionSolver.RHO0 * g.dz[0]);
                        } else if (g.zCenter[k] < hMl) {
                            srcBulk2 = (1000.0 * bulkSaltF[js] - s * bulkWaterF[js])
                                    / (AdvectionDiffusionSolver.RHO0 * hMl);
                        }
                        src += srcRet + srcBulk2;
                        if (k == 0) src += s * AdvectionDiffusionSolver.divU(g, st, i, j, 0);
                        ns[q] = s + dt * (-adv[q] + lapH + src + redi[q]);
                    }
                    if (wl > 0) {
                        for (int k = 0; k < wl; k++) {
                            double dz = g.dz[k];
                            double dzu = (k > 0) ? 0.5 * (dz + g.dz[k - 1]) : dz;
                            double dzd = (k + 1 < wl) ? 0.5 * (dz + g.dz[k + 1]) : dz;
                            double kup = (k > 0) ? KppBoundaryLayer.KT_FACE[base + k] / (dz * dzu) : 0.0;
                            double kdn = (k + 1 < wl) ? KppBoundaryLayer.KT_FACE[base + k + 1] / (dz * dzd) : 0.0;
                            a[k] = -dt * kup;
                            c[k] = -dt * kdn;
                            b[k] = 1.0 + dt * (kup + kdn);
                            r[k] = ns[st.idx(i, j, k)];
                        }
                        boolean ok = Math.abs(b[0]) > 1.0e-30;
                        if (ok) {
                            cp[0] = c[0] / b[0];
                            rp[0] = r[0] / b[0];
                            for (int k = 1; k < wl; k++) {
                                double mm = b[k] - a[k] * cp[k - 1];
                                if (!(Math.abs(mm) > 1.0e-30)) { ok = false; break; }
                                cp[k] = c[k] / mm;
                                rp[k] = (r[k] - a[k] * rp[k - 1]) / mm;
                            }
                        }
                        if (ok) {
                            sol[wl - 1] = rp[wl - 1];
                            for (int k = wl - 2; k >= 0; k--) sol[k] = rp[k] - cp[k] * sol[k + 1];
                            for (int k = 0; k < wl; k++) ns[st.idx(i, j, k)] = sol[k];
                        }
                    }
                }
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        double v = ns[q];
                        if (!Double.isFinite(v)) v = st.s[q];
                        if (v < 0.0) v = 0.0;
                        if (v > 50.0) v = 50.0;
                        st.s[q] = v;
                    }
                }
        }
        LAST_TOTAL1 = total(g, st);
        return LAST_TOTAL1 - LAST_TOTAL0;
    }
}
