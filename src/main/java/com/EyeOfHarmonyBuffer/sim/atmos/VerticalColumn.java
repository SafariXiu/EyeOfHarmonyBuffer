package com.EyeOfHarmonyBuffer.sim.atmos;

import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

import java.util.HashMap;

/**
 * §500 ★★★★★★★ **完整垂直维度：单柱辐射—对流平衡（RCE）内核。**
 *
 * <p>「甲″」的地基。**不接线任何东西**（纯静态配置 + 实例状态）⇒ 对 `P293` 影响结构上为零。
 *
 * <h3>为什么用【气压坐标】（这是守恒性的前提，不是口味问题）</h3>
 * <pre>
 * 层质量 MASS[k] = (p_edg[k+1] − p_edg[k]) / g    ← 【常数】，不随 T 变
 * ⇒ 温度变化不会改变层质量，柱能量才可能逐位闭合。
 * 几何网格上 ρ 必须由 T 反诊断 ⇒ 每步改一次质量 ⇒ 收支【结构性地】合不上。
 * </pre>
 *
 * <h3>守恒量：`∫(cp*T + L*q) dp/g`（★ 不含 g*z）</h3>
 * <pre>
 * 气压坐标下的湿静力能收支：
 *   ∂/∂t(cpT+Lq) + ∇·(…) + ∂/∂p(ω(cpT+Lq)) = Q_rad + Q_surf
 * 本柱无水平通量，且 ω = 0 于 p_sfc（刚性地表）与 p_top ⇒ 【位势通量项两端都消失】
 * ⇒ dH/dt = Ra + SH + LH − L*P        （H = Σ MASS[k]*(cp*T_k + L*q_k)）
 * ⇒ 凝结会【逐位】守恒 H：q 少 L*dm，T 多 L*dm。
 * </pre>
 *
 * <h3>辐射必须【逐边望远镜化】</h3>
 * <pre>
 * 用层【边界】的通量 + 吸收率 (1−e^{−Δτ})：
 *   F↓(k+1) = F↓(k)*T_k + B_k*(1−T_k),   F↓(TOA) = 0
 *   F↑(k)   = F↑(k+1)*T_k + B_k*(1−T_k), F↑(sfc) = B_s
 * 层净加热 = (F↑(k) − F↑(k+1)) + (F↓(k+1) − F↓(k))
 * ⇒ Σ_k 层净加热 = (B_s − OLR) + F↓_sfc   【严格恒等】
 * 用【层中心】通量做差分则【不望远镜化】，Σ ≠ 边界收支 ⇒ 收支永远合不上。
 * </pre>
 *
 * <h3>四个算子</h3>
 * <ol>
 *   <li><b>灰体双流辐射</b>（Frierson/Held/Zurita-Gotor 2006 的结构）。τ0LW 由
 *       {@link #calibrateTauLW} 标定到模型【已有】的 {@link StationaryWave#olrClear} 闭合 ⇒ 不是自由参数。</li>
 *   <li><b>对流调整</b>（Betts &amp; Miller 1986/2004）。<b>做成【H 守恒】</b>：约定
 *       「对流只沿垂直方向搬运热与水汽、不改变柱湿静力能；降水把水带走」——
 *       这正是质量通量在上下边界为零的必然结果，也是 Betts-Miller 里
 *       "Correction of reference profiles to satisfy enthalpy constraint" 那一条。
 *       <pre>q 松弛到 q_ref ⇒ 变干的部分成为降水 P_conv；其潜热 L*P_conv 全部还给 T
 *       T 松弛到 T_ref ⇒ 只取【形状】，减去质量加权均值使其柱积分为 0</pre></li>
 *   <li><b>大尺度凝结</b>：q &gt; q_s ⇒ 凝结 + 潜热还给 T（H 守恒），凝结物立即降落。</li>
 *   <li><b>地—气体块通量</b>：SH/LH 注入最底层。</li>
 * </ol>
 */
public final class VerticalColumn {

    // ---- 气压网格 ----
    public static final int N = 60;
    /**
     * 柱顶气压（Pa）。5000 Pa ≈ 35 km（含整个平流层）。
     * ⚠ §500 记账：首版用 P_TOP=1000 Pa 且 `p_edg = P_TOP+Δp*s²` —— 那个拉伸把
     * 【顶层】做薄了（Δp(0) = 2Δp/N），顶层质量只有 2.84 kg/m² ⇒ 辐射加热除以它
     * 出现巨大 ΔT ⇒ NaN。**改成【均匀 Δp】**：层质量处处相等 = 最稳、也最利于守恒。
     */
    public static final double P_TOP = 5000.0;
    /** 层边气压 p_edg[0] = P_TOP（顶），p_edg[N] = P_SURF（底）。 */
    public static final double[] P_EDG = new double[N + 1];
    /** 层中心气压。 */
    public static final double[] PC = new double[N];
    /** 层质量 kg/m² —— 【常数】。 */
    public static final double[] MASS = new double[N];
    /** 整柱质量 kg/m²（= p_surf/g）。供 setupOptics 的设计式 `K_M = TAU0_LW*F_WELLMIXED/MASS_TOTAL`。 */
    public static final double MASS_TOTAL;
    static {
        for (int i = 0; i <= N; i++) {
            double s = (double) i / N;
            P_EDG[i] = P_SURF_TOP_LIN(s);
        }
        double mt = 0.0;
        for (int k = 0; k < N; k++) {
            PC[k] = 0.5 * (P_EDG[k] + P_EDG[k + 1]);
            MASS[k] = (P_EDG[k + 1] - P_EDG[k]) / PrecipField.G_ACC;
            mt += MASS[k];
        }
        MASS_TOTAL = mt;
    }
    public static final double THETA_SB = 5.670374419e-8;

    /** 均匀 Δp 的层边气压。 */
    private static double P_SURF_TOP_LIN(double s) {
        return P_TOP + (PrecipField.P_SURF - P_TOP) * s;
    }

    // ---- 辐射配置 ----
    // ★ 2026-11-14（1a 审计）：TAU0_LW 已是【死旋钮】—— setupOptics() 不再用它
    //   （K_W = StationaryWave.OLR_K、K_M = 0，光学厚度 tau = OLR_K*W(p)，零自由参数）。
    //   ⟹ calibrateTauLW() 对 OLR 没有任何影响，二分只会撞边界；不要再调用它做标定。
    public static double TAU0_LW = WorldContract.ATMO_TAU_LW;
    public static double F_WELLMIXED = 0.10;

    /**
     * ★ 2026-11-18（目标「自算辐射接入生产」）：**是否恢复充分混合温室气体项 K_M**。
     *
     * <p>默认 <b>false</b> ⟹ `setupOptics()` 不碰 K_M，与 2026-11-14 之后的行为**逐位相同** ✓。
     * <p>true ⟹ `K_M = TAU0_LW*F_WELLMIXED/MASS_TOTAL`（本类 :100-114 的设计式，零新常数；
     *    TAU0_LW=6 ⇔ Isca 的 ir_tau_eq=6，出处见类头）。水汽项 K_W 不动。
     *
     * <p><b>为什么需要它</b>：只有水汽时 τ≈1.42，288 K 的 OLR=326.8 W/m²（NOLR 实测），
     * 地球晴空约 265；补上本项后 288 K 的 OLR≈277、EBM 平衡温度由 260 K（雪球）升到 275 K（暖支）。
     * <p>⚠ 它会改所有用到 {@link Radiation#components} 的表面温度 ⟹ 全量门 + 重钉后才能翻默认。
     */
    // ★ 2026-12-05（用户裁决）：**固定为真、删除开关**。充分混合温室项是物理，不是可选修正；
    //   留着开关只会让探针（不建自辐射态）与生产（建）跑在两套光路上——那正是口径漂移。
    /**
     * §503 ★★★★★★★ **水汽反馈**：参考柱的水汽路径（kg/m²）。
     *
     * <p>长波光学厚度的物理形式是【质量路径】，不是气压：
     * <pre>
     *   tau(p) = k_m*(p/g) + k_w*W(p),   W(p) = ∫_0^p q dp'/g      ← 柱内【实际】水汽
     * </pre>
     * 旧的固定廓线（只按气压算的四次式）⇒ **柱里水汽变多，光学厚度不变**
     * ⇒ 没有水汽反馈 ⇒ P702 实测 ∂OLR/∂Ts = 6.230（物理期望 2~4，Planck 参照 4.600）。
     *
     * <p>标定：TAU0_LW 仍是【唯一】可标定常数，它约束的是【参考柱】的总光学厚度：
     * <pre>
     *   K_M = TAU0_LW*F_WELLMIXED / MASS_total        （充分混合气体，正比于 p）
     *   K_W = TAU0_LW*(1-F_WELLMIXED) / W_REF         （水汽，正比于实际水汽路径）
     * </pre>
     * ⇒ 在参考柱上总 tau 与旧格式【相同】（olrClear 标定关系不变），
     *   但**只要柱内水汽变了，tau 就跟着变** —— 这才是缺的那条反馈。
     *
     * <p>⚠ 诚实记账：W_REF 是这一条里的建模选择。取 50 kg/m² 的依据是物理量级：
     * 湿热带柱 q_sfc≈20 g/kg、水汽标高≈2 km、气压标高≈8.8 km
     * ⇒ W ≈ 0.020*(101300/9.807)*(2/8.8) ≈ 47 kg/m²。**它不是拟合出来的**；
     * 若将来要标定，应与 TAU0_LW 【联合】标定到 olrClear。
     */
    public static double W_REF = 50.0;

    /**
     * ★ 2026-11-18（AWBC Round 12/13）：**参考柱水汽量是否取【本世界自己的】柱水汽均值**。
     *
     * <p>默认 <b>false</b> ⟹ `W_REF` 保持常量 50（与 2026-11-14 之后**逐位相同**）✓。
     *
     * <p><b>为什么需要它</b>：`setupOptics()` 的 `K_W = TAU0_LW·(1−F)/W_REF` 里，
     * `W_REF` 的定义是"总光学厚度等于 TAU0_LW 的那条参考柱的水汽量"。取混凝土 50 kg/m²
     * 等于让**本世界的大气不透明度由一条不存在于本世界的柱决定**——
     * 实测本世界的柱水汽均值是 **28.9–30.5 kg/m²**（随世界/采样略变），
     * 因此现状大气**偏透明约 1.8 倍**：OLR(288) 从 236.4（自洽）被抬到 254.9（假设）。
     *
     * <p><b>影响</b>：打开后（配合 `KM_WELLMIXED_ON`）自算辐射链才能回到暖支
     * （`NAWBCM3`：T_mean=274.3 K）。**这是把假设换成测量**（A0-⑤），不是调参。
     */
    public static boolean W_REF_FROM_WORLD = true;
    /** ★ 2026-11-30（诊断臂）：把 W_REF 钉回设计值 {@link #W_REF_DESIGN}（默认关）。 */
    public static boolean W_REF_FORCE_DESIGN = false;
    /** 设计值：参考柱水汽量 [kg/m²]（物理量级，见 {@link #W_REF} 的 javadoc）。 */
    public static final double W_REF_DESIGN = 50.0;

    /**
     * 按【本世界】重算 `W_REF`：19 纬（2.5…87.5，每 5°）× 4 季的 `PrecipField.columnWater`
     * 的 cos 加权均值。**只在 {@link #W_REF_FROM_WORLD} 为真时生效**（否则直接返回，零副作用）。
     * <p>世界种子须已由调用方设好（`Atmosphere.setZonalLandSeed`）。
     */
    public static void updateWorldWRef() {
        if (!W_REF_FROM_WORLD) return;
        double s = 0.0, w = 0.0;
        for (double lat = 2.5; lat <= 87.5; lat += 5.0) {
            double latRad = Math.toRadians(lat);
            double cw = 0.0;
            for (int si = 0; si < 4; si++) {
                cw += PrecipField.columnWater(latRad, 2.0 * Math.PI * si / 4.0);
            }
            double wgt = Math.cos(latRad);
            s += (cw / 4.0) * wgt;
            w += wgt;
        }
        if (w > 0.0 && s > 0.0) W_REF = s / w;
    }
    /** 充分混合气体的质量吸收系数（由 TAU0_LW 与 F_WELLMIXED 导出，非独立参数）。 */
    public static double K_M = 0.0;
    /** 水汽的质量吸收系数（由 TAU0_LW、F_WELLMIXED、W_REF 导出，非独立参数）。 */
    public static double K_W = 0.0;

    /** 由 (TAU0_LW, F_WELLMIXED, W_REF) 导出两个吸收系数。轻量，调用于 radiation() 开头。 */
    public static void setupOptics() {
        // ★★★★★★★ §504：模型【自己】早就有这个常数，不该另立一套。
        //   StationaryWave.olrClear 的单层灰体是
        //       OLR = sigma*Ts^4*e^{-k*CWV} + (1-e^{-k*CWV})*sigma*T_ft^4
        //   其中 OLR_K = 0.0667 m^2/kg 【就是水汽的宽带质量吸收系数】—— 与 K_W 同一个物理量。
        //   从 (TAU0_LW, W_REF) 反推出来的是 0.108，比模型自己的值大 1.6 倍
        //   （正是 §503 里手算发现的 ~1.7 倍偏差的来源）。
        //   ⇒ 直接【复用】模型已有的常数；且模型闭合里没有充分混合气体项 ⇒ K_M = 0。
        //   ⇒ 长波光学厚度从此【零新常数】：tau(p) = OLR_K * W(p)。
        K_W = StationaryWave.OLR_K;
        // ★ 2026-11-18（目标「自算辐射进生产」第 ① 步）：恢复【充分混合温室气体】项。
        //   为什么缺：2026-11-14 §504 以「模型闭合里没有充分混合气体项」为由把 K_M 恒置 0，
        //   于是大气只剩水汽吸收 ⟹ τ=OLR_K*CWV≈1.42 ⟹ 288 K 时 OLR=326.8 W/m²（实测 NOLR），
        //   而地球晴空 ~265、全天空 ~240 ⟹ 缺 ~85 W/m²，被 EBM 的 A_OLR/B_OLR 拟合掩盖。
        //   本式【就是本文件 :100-114 记的设计式】，零新常数：
        //     K_M = TAU0_LW*F_WELLMIXED/MASS_TOTAL   （TAU0_LW=6 ⇔ Isca ir_tau_eq=6，有出处）
        //   实测（NOLR）：K_M=5.81e-5 ⟹ 288 K 时 OLR≈277；平衡温度 260 K(雪球) → 275 K(暖支)。
        //   默认 false ⟹ 一字不改（K_M 仍由字段初值 0.0 提供，探针手动赋值照旧生效）。
        // 设计式的**两半**（本类 :100-114）。此前只补 K_M、K_W 仍用 OLR_K，
        // 这等于只恢复了 10% 的那一半：参考柱依然是 τ≈4 而不是设计上的 τ=6。
        K_M = TAU0_LW * F_WELLMIXED / MASS_TOTAL;
        K_W = TAU0_LW * (1.0 - F_WELLMIXED) / W_REF;
        // ★ §504 记账：这里【曾经】无条件写 K_M = 0.0，而 setupOptics() 每个 radiation() 子步都调一次
        //   ⇒ 探针赋的 K_M 立刻被清掉：二分时四个不同 K_M 给出【完全相同】的 OLR=336.621 / tau=5.050，
        //     整列标定结果是废的（是仪器 bug，不是物理结论）。K_M 改由字段初值 0.0 提供，此处不再覆盖。
    }

    /** 柱水汽路径 CWV（kg/m²）—— §504 诊断。 */
    public double cwv() {
        double w = 0.0;
        for (int k = 0; k < N; k++) w += MASS[k] * q[k];
        return w;
    }

    /** Scale the q profile to a target column water path [kg/m²]; research-arm only. */
    public void setColumnWater(double targetKgM2) {
        if (!(targetKgM2 > 0.0)) return;
        double current = cwv();
        if (!(current > 1.0e-12)) return;
        double scale = targetKgM2 / current;
        for (int k = 0; k < N; k++) q[k] *= scale;
    }
    public static double TAU0_SW = 0.22;
    public static double ALBEDO = 0.12;

    /**
     * 实例级反照率覆盖（NaN = 用静态 {@link #ALBEDO}）。
     *
     * <p>★ 2026-11-22（C 项，并行）：静态 ALBEDO 在多线程求解不同纬度时会互相踩；
     * 并行时必须用实例级覆盖。**取值完全相同** ⟹ 结果逐位不变。
     */
    public double albedoOverride = Double.NaN;

    /** 实例级 FIXED_TS 覆盖：-1 = 用静态；0 = 固定用静态；1 = 强制固定地表温度。 */
    public int fixedTsOverride = -1;

    private double alb() { return Double.isNaN(albedoOverride) ? ALBEDO : albedoOverride; }

    private boolean fixedTs() { return fixedTsOverride < 0 ? FIXED_TS : fixedTsOverride != 0; }
    public static double S0 = WorldContract.S0_TSI;
    public static double LW_SFC_EMIS = 1.0;

    // ---- 对流 ----
    public static double TAU_ADJ = 7200.0;
    /**
     * §510 ★★★ Betts-Miller 参考廓线的稳定性权重。
     *
     * <p>**由 0.9 改为 1.0（零自由参数）**，理由两条，互相独立：
     * <ol>
     *   <li><b>物理</b>：Betts &amp; Miller (2004) 逐字写明「系数 0.9 对应【湿虚拟绝热】的斜率，
     *       0.85 是更不稳定的『折中值』」。**0.9 的存在意义是在【忽略虚温】的方案里代偿虚温效应。**
     *       而本内核的 ParcelLift 是【显式】计算 T_v = T*(1+0.608q) 的
     *       ⇒ 取 0.9 就是【重复计账】。取 1.0 = 纯湿伪绝热 = 中性廓线。</li>
     *   <li><b>实测</b>（P707，Ts=300）：W_STAB 越大 Γmax 越小 —— 因为式 (8) 里那个随高度
     *       衰减的偏移 (tRF − tcF) = (1−W_STAB)*(tB − tcF) ≈ +3.2 K（W_STAB=0.9 时）
     *       会额外贡献一个递减率，把 (e) 顶成超绝热：
     *       <pre>0.85 → 10.18 / 0.90 → 9.96 / 0.95 → 9.73 / 1.00 → 9.72 K/km（Γ_d = 9.768）</pre></li>
     * </ol>
     * ⇒ 0.95 与 1.00 都能让 (e) 通过；取 **1.0**，因为它是唯一【不需要辩护】的值。 */
    public static double W_STAB = 1.0;
    public static double RH_B = 0.90, RH_M = 0.70, RH_T = 0.50;

    // ---- 状态 ----
    public final double[] t = new double[N];
    public final double[] q = new double[N];
    public final double[] z = new double[N];
    public double tSfc, pSfc = PrecipField.P_SURF;
    public double chv = 1.2e-3, beta = 1.0, windSpeed = 6.0;

    // ---- 诊断 ----
    public double olr, asr, lwSfcDown, swSfcDown, sh, lh, ra;
    /**
     * ★ 2026-11-14（1b+2）：柱的**外加热源** [W/m²]（正=进入表面）。
     * 用于纬向耦合时把「海洋热输运辐合」注入柱；单柱独立验证时保持 0（默认，逐位不变）。
     */
    public double qExtraWm2 = 0.0;
    /**
     * ★ 2026-11-14（1b 原型）：柱的**大气经向热输运辐合** [W/m²]（正=进入柱）。
     * 与 qExtraWm2（表面/OHT）分开：这一项按质量**均匀**加在整层大气上。
     * 默认 0 ⟹ 单柱逐位不变。
     */
    public double qAtmExtraWm2 = 0.0;
    /** ★ 2026-11-14（1b 记账）：**同一子步**的地表净通量与 TOA 净额快照（在 surfaceFlux 之后取）。 */
    public double lastSurfNet = 0.0, lastStepAsr = 0.0, lastStepOlr = 0.0;
    /** 本柱当前的总长波光学厚度（§503 诊断：水汽反馈的证据）。 */
    public double lastTauTot;
    /** 辐射子步的 ra 累加器（★ 必须在 step 里清零：radiation() 每调一次都会重算 ra）。 */
    public double raAccum;
    public double precipConv, precipLs;

    // ---- 云长波（2026-11-15 研究臂；默认全关，旧路径逐位不变） ----
    /** 云长波开关。默认 false；云量/云水/光学厚度由调用方显式给出，不在本类藏参数。 */
    public static boolean CLOUD_LW_ON = false;
    /** 云所在层（0=柱顶，N-1=地面）；-1 表示无云。 */
    public int cloudLayer = -1;
    /** 云量 [0,1]、液水路径 [kg/m²]、长波质量吸收系数 [m²/kg]。 */
    public double cloudFrac = 0.0, cloudLwpKgM2 = 0.0, cloudKappaM2Kg = 0.0;

    // Linear deposition onto the two bracketing layer centres: sum(weights)=1 and
    // sum(z*weights)=height inside the grid. The nearest index remains the SW diagnostic.
    private int primary = -1, adjacent = -1;
    private double adjacentWeight;

    void placeCloud(double height) {
        if (!Double.isFinite(height)) throw new IllegalArgumentException("nonfinite cloud height");
        int k = 0;
        while (k < N-1 && z[k] > height) k++;
        primary = k; adjacent = -1; adjacentWeight = 0;
        if (k > 0 && z[k] < height) {
            double above = z[k-1] - height, below = height - z[k];
            if (!(above >= 0 && below > 0)) throw new IllegalStateException("invalid cloud bracket");
            primary = above <= below ? k-1 : k;
            adjacent = primary == k ? k-1 : k;
            adjacentWeight = Math.min(above,below)/(above+below);
        }
        cloudLayer = primary;
    }

    private double cloudTau(int layer) {
        if (!CLOUD_LW_ON || cloudLayer < 0) return 0.0;
        boolean split = primary == cloudLayer && adjacent >= 0;
        if (layer != cloudLayer && (!split || layer != adjacent)) return 0.0;
        double total = Math.max(0.0, cloudKappaM2Kg * cloudLwpKgM2 * cloudFrac);
        if (!split) return total;
        double part = total * adjacentWeight;
        return layer == adjacent ? part : total - part;
    }

    // ---- 云短波（研究臂；默认关） ----
    /** 云短波开关。默认 false；与 CLOUD_LW_ON 独立，便于 A/B。 */
    public static boolean CLOUD_SW_ON = false;
    /**
     * ★★★ 2026-11-29：**已废止，保留字段只为不破坏旧探针**（生产路径不再读它）。
     *
     * <p>为什么废止：`ALPHA_ATM = 0.21` 是**全天空平均**的大气反射，已经包含了云的贡献。
     * 云被显式解析后，正确做法是让云的 rc **替换**掉大气项里属于它的那一份
     * （即 `alphaAtm = ALPHA_ATM − rc`），从而**保持总行星反照率不变**（0.29，与 P1088 标定一致）。
     *
     * <p>实测三种写法：旧值 0.0 ⟹ 云净 +20.5 W/m²；取 0.06 ⟹ +14.3；
     * 取 ALPHA_ATM − rc ⟹ +2.6。前两者都会把标定好的行星反照率改掉（云不再替换，而是叠加在旧口径上），
     * 后者才守住「总反照率 = 0.29」这条已验证的事实。
     */
    public static double CLOUD_ALPHA_CLEAR = 0.0;
    /** 云滴有效半径 [m] / 不对称因子；首版输入，出处待核对（Martin 1994 / Slingo 1989）。 */
    public double cloudReM = 10.0e-6, cloudAsym = 0.85;

    /**
     * 从第 `layer` 层到 TOA 的短波上行透过率（纯吸收，逐层 trSw 连乘）。
     *
     * <p>★ 2026-12-05（B-0 体检）：云替换 `ALPHA_ATM` 时，能离开行星的只是 `rc*trUp`，
     * 不是 `rc`。用全量 rc 会把行星反照率逐格扣掉 0.03–0.05（实测 B0b：0.241→0.212 等）。
     */
    private double swTrAbove(int layer) {
        double t = 1.0;
        for (int k = 0; k < layer; k++) {
            t *= Math.exp(-(tauSwOf(P_EDG[k + 1]) - tauSwOf(P_EDG[k])));
        }
        return t;
    }


    // ==================== 短波线性系数缓存（2026-12-05，S-B/B-1）====================
    /**
     * ★ B-1：按 (lat,dec) 缓存柱两流短波的线性系数。
     *
     * <p>为什么可缓存：短波透过率只依赖气压廓线（tauSwOf(p)）与云（由 lat 决定），
     * 与 ta/qa/地表反照率无关；且对 alb 是一次反射 ⟹ 线性。
     *
     * <pre>
     *   T      = 到达地表的透过率（含云反射与大气吸收）
     *   A_atm  = 大气吸收的份额（= asr(alb=0)/S0mu − T）
     *   地表吸收 = S0mu*T*(1−alb)
     *   柱总吸收 = S0mu*(A_atm + T*(1−alb))
     * </pre>
     *
     * <p>失效：ClimlabEBM.buildSelfRadiationState() 重建云剖面时调用 clearSwTransfer()。
     */
    private static final ThreadLocal<HashMap<Long, double[]>> SW_TRANSFER =
            ThreadLocal.withInitial(HashMap::new);

    /** 清空短波系数缓存（云剖面变化后必须调用）。 */
    public static void clearSwTransfer() {
        SW_TRANSFER.get().clear();
    }

    /** 返回 {T, A_atm}（见 SW_TRANSFER 的说明）。 */
    public static double[] swTransfer(double latDeg, double decDeg) {
        long key = Double.doubleToLongBits(latDeg) * 1000003L + Double.doubleToLongBits(decDeg);
        double[] c = SW_TRANSFER.get().get(key);
        if (c != null) return c;
        double latR = Math.toRadians(latDeg), decR = Math.toRadians(decDeg);
        double s0mu = Math.max(1.0e-6, Radiation.insolation(latR, decR));
        double mu = Math.max(0.05, s0mu / S0);
        VerticalColumn vc = new VerticalColumn();
        vc.init(280.0, PrecipField.qAir(280.0), 1.0, 0.0);
        boolean cl = ClimlabEBM.applyCloud(vc, latDeg);
        boolean saved = CLOUD_SW_ON;
        CLOUD_SW_ON = cl;
        try {
            vc.albedoOverride = 0.0;
            vc.radiation(mu, 0.0);
            double t = vc.swSfcDown / s0mu;
            double aAtm = vc.asr / s0mu - t;
            if (!Double.isFinite(t) || !Double.isFinite(aAtm)) { t = 0.8; aAtm = 0.1; }
            c = new double[]{Math.max(0.0, Math.min(1.0, t)), Math.max(0.0, Math.min(1.0, aAtm))};
        } finally {
            CLOUD_SW_ON = saved;
        }
        SW_TRANSFER.get().put(key, c);
        return c;
    }

    /** 单层云短波反射率（保守散射近似；未计多次反射）。 */
    private double cloudSwR() {
        if (!CLOUD_SW_ON || cloudLayer < 0 || cloudLwpKgM2 <= 0.0 || cloudReM <= 0.0) return 0.0;
        double tau = 3.0 * cloudLwpKgM2
                / (2.0 * PrecipField.RHO_WATER * cloudReM) * Math.max(0.0, cloudFrac);
        double g = Math.max(0.0, Math.min(0.99, cloudAsym));
        return (1.0 - g) * tau / (1.0 + (1.0 - g) * tau);
    }

    /** 诊断：solveAtmosphere 内所有内部步的平均降水/蒸发通量 [kg/m²/s]。 */
    public double lastPFluxKgM2S = 0.0, lastEFluxKgM2S = 0.0;
    /** Diagnostic: per-step q-budget residual [kg/m²] and its time mean [kg/m²/s]. */
    public double lastWBudgetResidual = 0.0, lastWBudgetResidualMean = 0.0;
    /** Last-atmosphere water/TOA closure residuals at solveAtmosphere return. */
    public double lastWaterResidual = 0.0, lastToaResidual = 0.0;
    /** If false, solveAtmosphere never returns early on the dry threshold (smooth residual). */
    public static boolean DRY_EXIT = true;
    /** Last-step precipitation/evaporation mass [kg/m2] (instantaneous, not spin-up average). */
    public double lastPStepKgM2 = 0.0, lastEStepKgM2 = 0.0;
    public double dHdtMeasured;
    /** 本步的 dt（s）。★ precipConv/precipLs 是【每步质量】不是通量，算收支时必须除以 dt。 */
    public double lastDt = 1.0;
    /** 首次出现非有限值的步号与层号（-1 = 从未出现）。 */
    public long firstBadStep = -1;
    public int firstBadLayer = -1;

    public VerticalColumn() {}

    /** 用地面条件初始化（初值不重要，RCE 会忘掉它）。 */
    public void init(double tSfcK, double qSfcKgKg, double betaIn, double wind) {
        primary = adjacent = -1; adjacentWeight = 0;
        tSfc = tSfcK; beta = betaIn; windSpeed = wind;
        // ⚠ §500 记账：首版初值是【干绝热】p^κ ⇒ 顶层 80 K，辐射立刻炸。
        // 改用【等温标高估 z + 模型自己的线性递减率 + 200 K 底】，再夹到饱和以内。
        double hScale = ParcelLift.R_D * tSfcK / PrecipField.G_ACC;
        for (int k = 0; k < N; k++) {
            double pr = PC[k] / pSfc;
            double zGuess = -hScale * Math.log(pr);
            t[k] = Math.max(200.0, tSfcK - Atmosphere.GAMMA * zGuess);
            double qsK = ParcelLift.qs(t[k], PC[k]);
            double qg = qSfcKgKg * pr * pr * pr;
            q[k] = (qg < qsK) ? qg : qsK;
        }
        diagnoseGeopotential();
    }

    /** 静力积分求层中心位势高度（用于 g*z 与对流层顶判据）。 */
    public void diagnoseGeopotential() {
        double zz = 0.0;
        for (int k = N - 1; k >= 0; k--) {
            double tv = t[k] * (1.0 + 0.608 * q[k]);
            double dz = ParcelLift.R_D * tv / PrecipField.G_ACC
                      * Math.log(P_EDG[k + 1] / P_EDG[k]);
            z[k] = zz + 0.5 * dz;
            zz += dz;
        }
    }

    /** 柱湿静力能 H = Σ MASS*(cp*T + L*q)，J/m²。**不含 g*z**（见类注释）。 */
    public double columnEnergy() {
        double H = 0.0;
        for (int k = 0; k < N; k++) H += MASS[k] * (Radiation.CP * t[k] + Radiation.LV * q[k]);
        return H;
    }

    // ==================== 算子 1：灰体双流辐射（逐边望远镜化）====================

    private double tauOf(double pPa) {
        double s = pPa / pSfc;
        return TAU0_LW * (F_WELLMIXED * s + (1.0 - F_WELLMIXED) * s * s * s * s);
    }
    private double tauSwOf(double pPa) {
        double s = pPa / pSfc;
        return TAU0_SW * s * s * s;
    }

    /** 计算辐射：逐层加热写入 t[]，并给出 OLR/ASR/地面辐射。`cosZenith` 用于短波。 */
    /** 只算下行长波；与 {@link #radiation} 的 fDn 递推逐位相同，供地表残差用。 */
    public double lwDown() {
        double[] b = new double[N];
        for (int k = 0; k < N; k++) b[k] = THETA_SB * Math.pow(t[k], 4.0);
        setupOptics();
        double[] tauE = new double[N + 1];
        tauE[0] = 0.0;
        for (int k = 0; k < N; k++) {
            double dTau = MASS[k] * (K_M + K_W * q[k]);
            dTau += cloudTau(k);
            tauE[k + 1] = tauE[k] + dTau;
        }
        double f = 0.0;
        for (int k = 0; k < N; k++) {
            double tr = Math.exp(-(tauE[k + 1] - tauE[k]));
            f = f * tr + b[k] * (1.0 - tr);
        }
        lastTauTot = tauE[N];
        lwSfcDown = f;
        return f;
    }

    /** 6 带长波 + 同款短波；只在 BAND_LW=true 时被调用（默认关，旧路径逐位不变）。 */
    private void radiationBands(double cosZenith, double dtRad) {
        double[] bb = new double[N];
        double[] tr = new double[N];
        double[] fDn = new double[N + 1], fUp = new double[N + 1];
        double[] fDnT = new double[N + 1], fUpT = new double[N + 1];
        for (int band = 0; band < RadBands.BANDS.length; band++) {
            for (int k = 0; k < N; k++) {
                double tK = t[k], pMb = PC[k];
                double tau = MASS[k] * (RadBands.kappa(RadBands.H2O, band, tK, pMb) * q[k]
                        + RadBands.kappa(RadBands.CO2, band, tK, pMb) * CO2_VMR
                        + RadBands.kappa(RadBands.O3, band, tK, pMb) * o3Vmr(z[k]) * O3_SCALE);
                tau += cloudTau(k);
                tr[k] = Math.exp(-tau);
                bb[k] = RadBands.planckBand(band, tK);
            }
            double bS = RadBands.planckBand(band, tSfc);
            fDn[0] = 0.0;
            for (int k = 0; k < N; k++) fDn[k + 1] = fDn[k] * tr[k] + bb[k] * (1.0 - tr[k]);
            fUp[N] = bS;
            for (int k = N - 1; k >= 0; k--) fUp[k] = fUp[k + 1] * tr[k] + bb[k] * (1.0 - tr[k]);
            for (int k = 0; k <= N; k++) { fDnT[k] += fDn[k]; fUpT[k] += fUp[k]; }
        }
        olr = fUpT[0];
        lwSfcDown = fDnT[N];
        // 短波：与 radiation() 同款（纯吸收 + 一次地表反射）
        double mu = Math.max(0.05, cosZenith);
        double[] sDn = new double[N + 1], sUp = new double[N + 1];
        double rc = cloudSwR();
        boolean cloudSw = CLOUD_SW_ON && rc > 0.0;
        double alphaAtm = Radiation.ATM_REFLECT ? Radiation.ALPHA_ATM : 0.0;
        // ★★★ 2026-11-29（口径修正）：`ALPHA_ATM = 0.21` 是**全天空平均**的大气反射（含云）。
        //   云被显式解析后，大气这一项只该保留**晴空**部分（Rayleigh + 气溶胶 ≈ 0.06），
        //   云按 rc 再叠加 —— 这样「云的总行星反照率随云量上升」才成立（云才净冷却，与地球一致）。
        //   旧值 0.0 让云短波完全消失 ⟹ 云净加热 +20 W/m²（实测）；
        //   「alphaAtm − rc」的守恒写法又让云短波中性 ⟹ 云仍净加热 +2.6。两者都不对。
        // ★ 2026-12-05（B-0 体检）：替换量必须是【能到 TOA 的那一份】⟹ rc*trUp。
        //   R2（晴空 0.06 + 云叠加）实测使全球反照率 0.305→0.206（多吸收 33.5 W/m²）⟹ 需先修云量/云光学，暂缓。
        if (cloudSw) alphaAtm = Math.max(0.0, Math.min(1.0, alphaAtm - rc * swTrAbove(cloudLayer)));
        sDn[0] = S0 * mu * (1.0 - alphaAtm);
        for (int k = 0; k < N; k++) {
            double trSw = Math.exp(-(tauSwOf(P_EDG[k + 1]) - tauSwOf(P_EDG[k])));
            sDn[k + 1] = sDn[k] * trSw;
            if (CLOUD_SW_ON && k == cloudLayer && rc > 0.0) sDn[k + 1] *= (1.0 - rc);
        }
        sUp[N] = alb() * sDn[N];
        for (int k = N - 1; k >= 0; k--) {
            double trSw = Math.exp(-(tauSwOf(P_EDG[k + 1]) - tauSwOf(P_EDG[k])));
            double up = sUp[k + 1] * trSw;
            if (CLOUD_SW_ON && k == cloudLayer && rc > 0.0) {
                up = sUp[k + 1] * trSw * (1.0 - rc) + sDn[k] * rc;
            }
            sUp[k] = up;
        }
        swSfcDown = sDn[N];
        asr = sDn[0] - sUp[0];
        if (O3_SW) {
            double F = S0 * mu * UV_FRACTION;
            for (int k = 0; k < N; k++) {
                double nO3 = MASS[k] * o3Vmr(z[k]) / M_O3 * N_A;
                double tau = SIGMA_O3_UV * nO3;
                double abs = F * (1.0 - Math.exp(-tau));
                t[k] += abs * dtRad / (MASS[k] * Radiation.CP);
                raAccum += abs;
                F *= Math.exp(-tau);
            }
        }
        for (int k = 0; k < N; k++) {
            double net = (fUpT[k + 1] - fUpT[k]) + (fDnT[k] - fDnT[k + 1])
                       + (sDn[k] - sDn[k + 1]) + (sUp[k + 1] - sUp[k]);
            raAccum += net;
            t[k] += net * dtRad / (MASS[k] * Radiation.CP);
        }
    }
    public void radiation(double cosZenith, double dtRad) {
        if (BAND_LW) { radiationBands(cosZenith, dtRad); return; }
        double[] b = new double[N];
        for (int k = 0; k < N; k++) b[k] = THETA_SB * Math.pow(t[k], 4.0);
        double bS = LW_SFC_EMIS * THETA_SB * Math.pow(tSfc, 4.0);

        // 层透射率（长波）
        double[] tr = new double[N];
        // §503 水汽反馈：光学厚度 = k_m*Δp/g + k_w*q*Δp/g = MASS[k]*(K_M + K_W*q[k])
        //   MASS[k] 已是 kg/m²，故两项都是无量纲光程。
        setupOptics();
        double[] tauE = new double[N + 1];
        tauE[0] = 0.0;
        for (int k = 0; k < N; k++) {
            double dTau = MASS[k] * (K_M + K_W * q[k]);
            dTau += cloudTau(k);
            tauE[k + 1] = tauE[k] + dTau;
        }
        for (int k = 0; k < N; k++) tr[k] = Math.exp(-(tauE[k + 1] - tauE[k]));
        lastTauTot = tauE[N];

        // 下行：从 TOA 往下
        double[] fDn = new double[N + 1];
        fDn[0] = 0.0;
        for (int k = 0; k < N; k++) fDn[k + 1] = fDn[k] * tr[k] + b[k] * (1.0 - tr[k]);
        // 上行：从地面往上
        double[] fUp = new double[N + 1];
        fUp[N] = bS;
        for (int k = N - 1; k >= 0; k--) fUp[k] = fUp[k + 1] * tr[k] + b[k] * (1.0 - tr[k]);
        olr = fUp[0];
        lwSfcDown = fDn[N];

        // 短波（纯吸收，地面反照率一次反射）
        double mu = Math.max(0.05, cosZenith);
        double[] sDn = new double[N + 1];
        // ★★★★★ §7357b：大气/云反射（与 Radiation.ATM_REFLECT 同一个开关、同一个常数）。
        //   本类原来写 sDn[0] = S0*mu —— 那等于假设大气不反射任何短波 ⟹
        //   行星反照率 = ALBEDO = 0.12（P1073 实测 asr=403.55 / sDn[0]=415.4 ⟹ 只有 2.85%）
        //   而观测是 0.30（Goosse §2.1.6）。这里让大气先反射 (1 - ALPHA_ATM)，剩下的再到地表反射一次。
        //   ★ 下游【自动继承】：sDn[k+1] 由 sDn[k] 递推（:263）⟹ sDn[N] / swSfcDown / sUp / asr 全部随之修正。
        double rc = cloudSwR();
        boolean cloudSw = CLOUD_SW_ON && rc > 0.0;
        double alphaAtm = Radiation.ATM_REFLECT ? Radiation.ALPHA_ATM : 0.0;
        // ★★★ 2026-11-29（口径修正）：`ALPHA_ATM = 0.21` 是**全天空平均**的大气反射（含云）。
        //   云被显式解析后，大气这一项只该保留**晴空**部分（Rayleigh + 气溶胶 ≈ 0.06），
        //   云按 rc 再叠加 —— 这样「云的总行星反照率随云量上升」才成立（云才净冷却，与地球一致）。
        //   旧值 0.0 让云短波完全消失 ⟹ 云净加热 +20 W/m²（实测）；
        //   「alphaAtm − rc」的守恒写法又让云短波中性 ⟹ 云仍净加热 +2.6。两者都不对。
        // ★ 2026-12-05（B-0 体检）：替换量必须是【能到 TOA 的那一份】⟹ rc*trUp。
        //   R2（晴空 0.06 + 云叠加）实测使全球反照率 0.305→0.206（多吸收 33.5 W/m²）⟹ 需先修云量/云光学，暂缓。
        if (cloudSw) alphaAtm = Math.max(0.0, Math.min(1.0, alphaAtm - rc * swTrAbove(cloudLayer)));
        sDn[0] = S0 * mu * (1.0 - alphaAtm);
        // ★ 2026-11-14（1b 审计）：**不再除以 mu**。本柱的 cosZenith 是【日平均】insolation/S0，
        //   几何路径（1/mu）已经包含在日平均里；再除一次 mu 等于重复计算太阳高度角
        //   ⟹ 冬季 mu=0.078 时地表短波只剩 5 W/m²（应为 ~70），是极地冬季过冷与 82 W/m² 记账差的来源。
        for (int k = 0; k < N; k++) {
            sDn[k + 1] = sDn[k] * Math.exp(-(tauSwOf(P_EDG[k + 1]) - tauSwOf(P_EDG[k])));
            if (CLOUD_SW_ON && k == cloudLayer && rc > 0.0) sDn[k + 1] *= (1.0 - rc);
        }
        double[] sUp = new double[N + 1];
        sUp[N] = alb() * sDn[N];
        for (int k = N - 1; k >= 0; k--) {
            double trSw = Math.exp(-(tauSwOf(P_EDG[k + 1]) - tauSwOf(P_EDG[k])));
            double up = sUp[k + 1] * trSw;
            if (CLOUD_SW_ON && k == cloudLayer && rc > 0.0) {
                up = sUp[k + 1] * trSw * (1.0 - rc) + sDn[k] * rc;
            }
            sUp[k] = up;
        }
        swSfcDown = sDn[N];
        asr = sDn[0] - sUp[0];
        if (O3_SW) {
            double F = S0 * mu * UV_FRACTION;
            for (int k = 0; k < N; k++) {
                double nO3 = MASS[k] * o3Vmr(z[k]) / M_O3 * N_A;
                double tau = SIGMA_O3_UV * nO3;
                double abs = F * (1.0 - Math.exp(-tau));
                t[k] += abs * dtRad / (MASS[k] * Radiation.CP);
                raAccum += abs;
                F *= Math.exp(-tau);
            }
        }

        // 逐层净加热（望远镜化：Σ = (B_s − OLR) + F↓_sfc + (ASR − 地面净短波)）
        for (int k = 0; k < N; k++) {
            // ★ §501 记账：首版写成 (fUp[k]-fUp[k+1]) + (fDn[k+1]-fDn[k]) —— 长波散度的【符号反了】。
            //   层 k 跨边 k（上）与 k+1（下）：上行在 k+1 进、在 k 出 ⇒ fUp[k+1]−fUp[k]；
            //                                    下行在 k 进、在 k+1 出 ⇒ fDn[k]−fDn[k+1]。
            //   反号后柱子在被【该加热的地方冷却】：实测 ra = +2046 W/m²、dH/dt = +743 W/m²（都不可能）。
            //   短波那两项本来就是对的（下行 k→k+1、上行 k+1→k）。
            double net = (fUp[k + 1] - fUp[k]) + (fDn[k] - fDn[k + 1])
                       + (sDn[k] - sDn[k + 1]) + (sUp[k + 1] - sUp[k]);
            raAccum += net;
            t[k] += net * dtRad / (MASS[k] * Radiation.CP);
        }
        // ★ §501: 不在这里写 ra —— raAccum 是 4 个子步的【和】，而每步只施加了 net*dt/4。
        //   交给 step() 在子步循环后做 ra = raAccum/4（dt 加权平均），否则 ra 会被放大 4 倍。
    }

    // ==================== 算子 2：对流调整（做成 H 守恒）====================

    /** Betts & Miller (2004) 温度参考廓线。 */
    public double[] bettsMillerTRef(double tTopK) {
        double[] tRef = new double[N];
        // ★ 2026-11-22（C 项，试过并撤回）：曾改用 liftConvection（LNB 后即停），
        //   实测**零收益** —— 这些柱子里没有 LFC（iLfc<0），循环照样跑满 1000 层。
        //   ⟹ 回到原 lift；结论见 工作目录/中期/BH-C项-lift提前停止为零收益-2026-11-22.md。
        ParcelLift.Result r = ParcelLift.lift(tSfc, q[N - 1]);   // ★ 地面层是 N-1（k=0 是柱顶）
        // ★★★★★ 2026-11-22（C 项，性能）：冻结层改为在**下面已经积分好的** tc[] 上插值求交点。
        //   原实现 levelOfT(273.15) 每步做 60 次二分 × 每次 50 步 RK4 = **3000 步 RK4**，
        //   实测占 step() 的 ~1/3（JFR：levelOfT 189 样本 / lift 244 / bettsMillerTRef 242）。
        //   注：tc[] 在 LCL 以下用干绝热、以上用湿伪绝热 —— 与原 levelOfT 全程用湿绝热略有差别，
        //   只有当冻结层落在 LCL 以下时才会不同（实测中纬/热带都在 LCL 以上）。
        double pF;
        // ★ §508：对流顶不再用 levelOfT(tTopK)（那含一个猜的常数 tTopK = 200 K），
        //   改用 §498 已【验证过】的气块抬升导出的 LNB（零自由参数）。
        //   无对流（LNB = NaN）时回落到冻结层。
        double tcB = tSfc;
        // ★ §505 性能：原来对【每一层】都从 LCL 重新积分一次伪绝热（60 次 × 50 步 RK4）
        //   ⇒ 每步 1.2 万次 dTdlnp，是全部开销的主项。改成【自下而上单次扫描】：每层只走 1 步 RK4。
        //   顺带修正：LCL 以下的层改用【干绝热】（原来沿用 tLcl，把近地面参考值压到 tSfc 之下
        //   ⇒ 与「近地面 Γ 只有 1~2 K/km」的过稳现象一致）。
        double[] tc = new double[N];
        double pp = r.pLcl, tt = r.tLcl;
        for (int k = N - 1; k >= 0; k--) {
            if (PC[k] > r.pLcl) tc[k] = tSfc * Math.pow(PC[k] / pSfc, ParcelLift.R_D / Radiation.CP);
            else { tt = ParcelLift.rk4T(tt, pp, PC[k]); tc[k] = tt; pp = PC[k]; }
        }
        // 冻结层：在 tc[]/PC[] 上找 273.15 K 的交点（零额外积分）
        pF = freezingLevelFrom(tc);
        double pT = Double.isNaN(r.pLnb) ? pF : r.pLnb;
        lastCloudTopPa = pT;
        double tcF = ParcelLift.moistAdiabatT(r.tLcl, r.pLcl, pF, 50);
        double tRF = tcB + W_STAB * (tcF - tcB);          // 式 (7)：斜率缩放
        for (int k = 0; k < N; k++) {
            double pk = PC[k];
            if (pk >= pF) {
                tRef[k] = tcB + W_STAB * (tc[k] - tcB);
            } else {
                double y = (pF - pk) / Math.max(1.0, (pF - pT));
                if (y > 1.0) y = 1.0; if (y < 0.0) y = 0.0;
                tRef[k] = tc[k] + (tRF - tcF) * (1.0 - y * y);   // 式 (8)
            }
        }
        // ⚠⚠ §509 **等温帽已【撤回】**（实测否证，见下）。
        //   曾加：p < p_T 的层令 tRef 保持 p_T 处的值（等温），依据是「灰体辐射平衡上层等温」。
        //   它确实改善了 (e)（Γmax 失败裕度 0.8% → 0.3%，2/3 通过），但
        //   【把 (c) 从 2.357【带内,单调】打成 0.943【带外,非单调】】。
        //   §508 曾把 (c) 的回归归因于「K_M 未重标定」——**§509 实测证伪**：
        //     重标定 K_M 1.4453e-04 → 1.6641e-04 之后 (c) 仍是 1.026【带外,非单调】。
        //   ⇒ 回归来自等温帽【本身】：p_T 取自 LNB，而 LNB 随 Ts 变化极强
        //     （288 K 浅对流 / 312 K 深对流）⇒ 给上层温度结构引入强 Ts 依赖 ⇒ 扭曲 ∂OLR/∂Ts。
        //   ⇒ 撤回，但【保留】另一处独立改动：对流顶 p_T 改用导出的 LNB（消掉猜的 200 K 常数）。
        return tRef;
    }

    /**
     * ★★★ 2026-11-30（打断循环）：**用本柱自己的 T 廓线**算出的参考柱水汽（kg/m²）。
     *
     * <p>为什么必须这样：原来柱的湿度取自 `PrecipField.columnWater`，而它依赖 `zonalSlTemp`
     * ⟹ **旧解析气候** ⟹ 新大气的水汽由旧气候给定（P3 一换气候就自相矛盾）。
     * 改成由柱自己的 T + 模型自己的 RH 闭合（Betts & Miller）导出，才谈得上本世界自洽。
     */
    public double qRefColumnWater() {
        double s = 0.0;
        for (int k = 0; k < N; k++) s += MASS[k] * qRef(k);
        return s;
    }

    /** Betts & Miller 湿度参考廓线：RH 在 (950,550,200) hPa 上取 (RH_B,RH_M,RH_T)。 */
    public double qRef(int k) {
        double a = 95000.0, m = 55000.0, tp = 20000.0, pp = PC[k], rh;
        if (pp >= a) rh = RH_B;
        else if (pp >= m) rh = RH_B + (RH_M - RH_B) * (a - pp) / (a - m);
        else if (pp >= tp) rh = RH_M + (RH_T - RH_M) * (m - pp) / (m - tp);
        else rh = RH_T;
        return rh * ParcelLift.qs(t[k], pp);
    }

    /**
     * 在已积分好的湿/干绝热廓线 {@code tc[]} 上求 273.15 K 的交点压力（Pa）。
     *
     * <p>★ 2026-11-22（C 项）：取代原 {@code levelOfT(273.15)} —— 后者每步 60 次二分 ×
     * 每次 50 步 RK4 = 3000 步 RK4，是 step() 的三大热点之一（JFR 实测）。
     * 本方法**零额外积分**：廓线已经在调用方算好，这里只做一次线性插值。
     *
     * <p>{@code PC[N-1]} 是地面（最大 p），{@code PC[0]} 是柱顶。
     */
    private double freezingLevelFrom(double[] tc) {
        for (int k = N - 1; k > 0; k--) {
            double tHi = tc[k], tLo = tc[k - 1];
            if ((tHi - 273.15) * (tLo - 273.15) <= 0.0 && tHi != tLo) {
                double w = (tHi - 273.15) / (tHi - tLo);
                double lnp = Math.log(PC[k]) + w * (Math.log(PC[k - 1]) - Math.log(PC[k]));
                return Math.exp(lnp);
            }
        }
        return tc[N - 1] < 273.15 ? pSfc : P_TOP;
    }

    /**
     * 对流调整。**返回值单位是【每步质量 kg/m²】，不是通量 kg/(m²·s)。**
     *
     * <p>★ §531 修正（审计面 1，P1-11）：本 javadoc 原写「kg/m²/s」，与实现不符 ——
     * {@code pConv = Σ(-dq·MASS)}，而 {@code dq = (dt/TAU_ADJ)·(qRef-q)}，即已含 dt。
     * 同文件的字段注释与 {@link #budgetTerms()}（那里除 {@code lastDt}）才是对的。
     * <b>三处曾互斥；现以「每步质量」为唯一口径。</b>
     *
     * <p>**柱 H 逐位不变**。
     */
    public double convectiveAdjust(double dt, double tTopK) {
        double[] tRef = bettsMillerTRef(tTopK);
        double a = dt / TAU_ADJ;
        double[] dq = new double[N];
        double[] dT = new double[N];
        double available = 0.0, demand = 0.0, hSum = 0.0, mSum = 0.0;
        // ⚠⚠ §506 **已被实测否证，故回退**：曾把对流限制在云顶 p_T 以下
        //   （理由：Betts & Miller 只在云顶以下有定义，且 y>=1 时 tRef 渐近干绝热）。
        //   实测后果【远比原病更糟】：Γmax 21.24 K/km（超绝热）、Ts=312 直接 NaN、
        //   收支门从 1.107e-09 崩到 5.756（BROKEN）。
        //   物理原因：云顶以上只剩辐射，而【灰体辐射平衡对该廓线本身是不稳定的】——
        //   对流调整正是让它稳定的那个算子。关掉它 = 把柱子交给一个不稳定的平衡。
        //   ⇒ 保留原写法（逐层调整）。这条否证已记账。
        boolean[] adj = new boolean[N];
        for (int k = 0; k < N; k++) {
            adj[k] = !CONV_TO_CLOUD_TOP || PC[k] >= lastCloudTopPa;
            if (!adj[k]) { dq[k] = 0.0; dT[k] = 0.0; continue; }
            dq[k] = a * (qRef(k) - q[k]);
            if (dq[k] < 0.0) available += -dq[k] * MASS[k];
            else             demand    +=  dq[k] * MASS[k];
            dT[k] = a * (tRef[k] - t[k]);
            hSum += dT[k] * MASS[k] * Radiation.CP;
            mSum += MASS[k];
        }
        // ★ §501：对流【不能凭空造水】。变湿的那部分必须由变干的那部分供给。
        //   首版让 dq>0 的层直接加水 ⇒ 那些层白拿了 L*dq*MASS 的能量 ⇒ 收支差恰好 ≈ L*P。
        //   现在把加湿按 available/demand 缩放 ⇒ Σ dq_k*MASS_k = −available + demand*scale = −pConv 严格成立。
        double scale = 1.0;
        if (demand > available && demand > 0.0) scale = available / demand;
        double pConv = available - demand * scale;
        for (int k = 0; k < N; k++) if (adj[k]) q[k] += (dq[k] > 0.0) ? dq[k] * scale : dq[k];
        // 潜热：把降水的潜热【全部】还给柱子（使 H 守恒）
        double lat = Radiation.LV * pConv;
        // T 形状项：减掉质量加权均值 ⇒ 柱积分为 0 ⇒ H 守恒
        // ★ §501 记账：首版写成 hSum/mSum，单位是 J/kg 不是 K（多带了一个 cp≈1004）
        //   ⇒ 每层被一次性加上 ~+50 K ⇒ 4~6 步内 NaN。守恒性当时【是对的】
        //   （Σ MASS*cp*(dT−bias) = hSum − bias*mSum = 0），所以收支代数看不出这个错。
        double bias = hSum / (mSum * Radiation.CP);
        for (int k = 0; k < N; k++) if (adj[k]) t[k] += dT[k] - bias;
        // 潜热按层质量均匀分配（零柱积分之外的唯一选择是均匀；不影响 H）
        double latPerMass = lat / mSum;
        for (int k = 0; k < N; k++) if (adj[k]) t[k] += latPerMass / Radiation.CP;
        return pConv;
    }

    // ==================== 算子 3/4 ====================

    /**
     * 大尺度凝结。**返回值单位同为【每步质量 kg/m²】**（见 {@link #convectiveAdjust} 的 §531 说明）。
     * 要得到通量必须除以 {@code lastDt}。**柱 H 逐位不变**。
     */
    public double largeScaleCondense() {
        double pLs = 0.0;
        for (int k = 0; k < N; k++) {
            double qsK = ParcelLift.qs(t[k], PC[k]);
            if (q[k] > qsK) {
                double dm = (q[k] - qsK) * MASS[k];
                pLs += dm;
                t[k] += Radiation.LV * dm / (MASS[k] * Radiation.CP);
                q[k] = qsK;
            }
        }
        return pLs;
    }

    /** §511 表面能量平衡残差（W/m²）—— 这是【独立】判据。 */
    public double lastSfcResid;
    /**
     * §512 为 true 时【不解】表面能量平衡，tSfc 保持 init() 给的值。
     * 用途：拿【模型自己的】地面温度/比湿驱动气柱，从而与 §498 的 ParcelLift 结果直接可比。
     * 默认 false ⇒ 不改任何现有行为。
     */
    public static boolean FIXED_TS = false;
    /**
     * ★ 2026-11-14（长波 A 方案）：true = 6 带长波（HITRAN+MT_CKD 谱学核）；
     * false（默认）= 原单带灰体，逐位不变。
     */
    public static boolean BAND_LW = false;
    /**
     * ★ 2026-11-14：O3 紫外吸收（Hartley 带）的平流层加热。默认关 ⟹ 旧路径逐位不变。
     * 常数（物理谱学，非地球气候表）：200–310 nm 占 TSI 的 1.5%；带平均 σ(O3)=1e-21 m²。
     */
    public static boolean O3_SW = false;
    /**
     * ★ 2026-11-14：把对流调整限制在**云顶以下**（p >= pT）。默认 false ⟹ 旧行为逐位不变。
     * 6 带模型里平流层必须由辐射控制；全层调整会把平流层按在冷参考上（冷顶陷阱）。
     */
    public static boolean CONV_TO_CLOUD_TOP = false;
    /** 最近一次 bettsMillerTRef 算出的云顶气压 [Pa]。 */
    public double lastCloudTopPa = 0.0;
    public static final double UV_FRACTION = 0.015;
    public static final double SIGMA_O3_UV = 1.0e-21;
    public static final double M_O3 = 0.0479982;
    public static final double N_A = 6.02214076e23;
    /** 世界大气成分设定（显式声明，不是地球观测表）。 */
    public static final double CO2_VMR = 420.0e-6;
    /** O3 吸收缩放（诊断用；1.0 = 世界设定廓线）。 */
    public static double O3_SCALE = 1.0;
    public static final double CH4_VMR = 1.9e-6;
    public static final double N2O_VMR = 0.33e-6;
    /** O3 固定廓线（世界设定）：对流层 30 ppb + 平流层 25 km 峰值 8 ppm。 */
    public static double o3Vmr(double zM) {
        double trop = 30.0e-9;
        double strat = 8.0e-6 * Math.exp(-Math.pow((zM - 25000.0) / 8000.0, 2.0));
        return trop + strat;
    }

    /**
     * §511 ★★★★★★★ **诊断地面温度**：解表面能量平衡。
     *
     * <pre>
     *   (1-a)*SW_down + LW_down - eps*sigma*Ts^4 - SH(Ts) - LH(Ts) = 0
     * </pre>
     * 在此之前 tSfc 是【外部给定的输入】⇒ 表面能量平衡【从未闭合】(目标第 (1) 条的一半)。
     * 解出来之后：Ts 是【输出】，于是 OLR(Ts) 也变成【预测】而非输入 ⇒ (c) 从构造性变成独立判据。
     *
     * <p>sfcNet(Ts) 对 Ts 单调递减（-sigma*Ts^4、-SH、-LH 三项都递减）⇒ 二分必收敛且唯一。
     */
    public void solveSurfaceT() {
        double lo = 150.0, hi = 400.0;
        for (int i = 0; i < 80; i++) {
            double m = 0.5 * (lo + hi);
            if (sfcNet(m) < 0.0) hi = m; else lo = m;
        }
        tSfc = 0.5 * (lo + hi);
        lastSfcResid = sfcNet(tSfc);
    }

    /**
     * ★★★ 2026-11-30：**给定柱水汽总量的 RCE**（「湿度由气候给」的正确做法）。
     *
     * <p>为什么需要：单柱 RCE 会把水汽降水掉（比气候干 2–5 倍）；而用单步 `step()` 推进又
     * **不收敛** ⟹ 实测 `(asr−olr) − surfNet` 逐带差 50–335 W/m²（`lastToaResidual`）。
     *
     * <p>做法：每步 `step()` 之后把 `q` **按比例钉回** `cwvTarget`（不覆盖形状），
     * 迭代到 `|dH/dt| < tol`。收敛时柱既满足收支闭合，又保有气候给的湿度总量。
     *
     * @return 实际用掉的子步数
     */
    public int solveAtmosphereFixedQ(double cwvTarget, double dt, double cosZenith, double tTopK,
                                     double tol, int maxSteps) {
        int used = 0;
        for (; used < maxSteps; used++) {
            step(dt, cosZenith, tTopK);
            double W = cwv();
            if (W > 1.0e-9 && cwvTarget > 0.0) {
                double fac = cwvTarget / W;
                for (int k = 0; k < N; k++) q[k] *= fac;
                // ★★ 守恒：钉回水汽必须付潜热（按「从表层蒸发」记账），否则柱凭空得能。
                //   实测不记账时 (asr−olr) − surfNet 逐带差 50–344 W/m²。
                t[N - 1] -= Radiation.LV * (cwvTarget - W) / (MASS[N - 1] * Radiation.CP);
            }
            if (Math.abs(dHdtMeasured) < tol) { used++; break; }
        }
        return used;
    }

    /** 表面净通量 [W/m²]（含 qExtraWm2）——供时间步进/诊断用。 */
    public double surfaceNetWm2(double ts) { return sfcNet(ts); }

    private double sfcNet(double ts) {
        double swNet = (1.0 - alb()) * swSfcDown;
        double lwNet = lwSfcDown - LW_SFC_EMIS * THETA_SB * ts * ts * ts * ts;
        double shv = chv * Radiation.CP * windSpeed * (ts - t[N - 1]);
        double qsS = ParcelLift.qs(ts, pSfc);
        // ★ 2026-11-22（口径修正）：β 必须乘【整个通量】，不是只乘饱和比湿。
        //   旧式 lh ∝ (β·q_sat − q)：β=0.25 时 0.25q_sat − 0.8q_sat < 0 ⟹ 被下面的 <0 夹断 ⟹ **干表面蒸发恒为 0**，
        //   与 {@link Radiation#residual}（那里写的是 β·max(0, q_sat − q_a)）**两套口径不一致**。
        //   新式与 Radiation 一致：E = β·chv·L·|V|·max(0, q_sat − q_a)。
        double lhv = beta * chv * Radiation.LV * windSpeed * Math.max(0.0, qsS - q[N - 1]);
        return swNet + lwNet - shv - lhv + qExtraWm2;   // ★ 2026-11-14：外加热源（OHT 辐合）
    }

    /** 地—气通量 W/m²（正 = 进入大气）。 */
    public void surfaceFlux() {
        double qsS = ParcelLift.qs(tSfc, pSfc);
        sh = chv * Radiation.CP * windSpeed * (tSfc - t[N - 1]);
        // 同 sfcNet：β 乘整个通量（与 Radiation 口径一致，见那里的注释）。
        lh = beta * chv * Radiation.LV * windSpeed * Math.max(0.0, qsS - q[N - 1]);
    }

    // ==================== 时间推进 ====================

    /** 一步。返回本步的 dH/dt 实测值（W/m²）。 */
    public double step(double dt, double cosZenith, double tTopK) {
        lastDt = dt;
        double w0 = cwv();
        double h0 = columnEnergy();
        // §511：先取辐射通量（swSfcDown / lwSfcDown 与 Ts 无关，见 radiation() 的下行扫描）
        radiation(cosZenith, 0.0);
        if (!fixedTs()) solveSurfaceT();        // §511 解表面能量平衡 ⇒ tSfc 成为【诊断量】
        raAccum = 0.0;
        for (int s = 0; s < 4; s++) radiation(cosZenith, dt / 4.0);
        ra = raAccum / 4.0;      // ★ dt 加权平均（见 radiation() 末尾的记账）
        // ★ 2026-11-14：大气经向热输运辐合 —— 按质量均匀加热整层（W/m² 的柱加热）。
        if (qAtmExtraWm2 != 0.0) {
            double mt = 0.0;
            for (int k = 0; k < N; k++) mt += MASS[k];
            double dTx = qAtmExtraWm2 * dt / (mt * Radiation.CP);
            for (int k = 0; k < N; k++) t[k] += dTx;
        }
        surfaceFlux();
        // ★ 2026-11-14（1b）：同一子步快照 —— 用与 sh/lh 同一时刻的场算地表净额，
        //   避免「step 末尾的对流/凝结改了 t[N-1]，再调 surfaceNetWm2」造成口径错位。
        lastSurfNet = sfcNet(tSfc);
        lastStepAsr = asr;
        lastStepOlr = olr;
        double dT0 = sh * dt / (MASS[N - 1] * Radiation.CP);
        double dq0 = lh * dt / (MASS[N - 1] * Radiation.LV);
        t[N - 1] += dT0; q[N - 1] += dq0;
        precipConv = convectiveAdjust(dt, tTopK);
        precipLs = largeScaleCondense();
        diagnoseGeopotential();
        double h1 = columnEnergy();
        dHdtMeasured = (h1 - h0) / dt;
        lastWBudgetResidual = (cwv() - w0) - (lh * dt / Radiation.LV - (precipConv + precipLs));
        if (firstBadStep < 0) {
            if (!isFinite(h0) || !isFinite(h1)) { firstBadStep = -1; }
            for (int k = 0; k < N; k++) if (!isFinite(t[k]) || !isFinite(q[k])) { firstBadLayer = k; break; }
        }
        return dHdtMeasured;
    }

    private static boolean isFinite(double v) { return !Double.isNaN(v) && !Double.isInfinite(v); }

    /** 供探针调用：报告第一个非有限层。 */
    public void markBad(long n) { if (firstBadLayer >= 0 && firstBadStep < 0) firstBadStep = n; }

    /** 收支残差（W/m²）：dH/dt − (Ra + SH + LH − L*P)。**这才是真判据**。 */
    public double budgetResidual() {
        // ★ §501 记账（这一条是【实测逼出来的】）：H = ∫(cp*T + L*q) dp/g 的收支里【没有 −L*P】。
        //   凝结把 L 释放给空气、凝结物落下时【不带潜热走】⇒ 降水对 H 是零贡献。
        //   证据：P=0 的中纬海洋情形残差 = −1.097e-08（机器精度），
        //         而有降水的三个情形残差【恰好等于 L*P】（30.29/30.29、54.01/54.01、82.43/82.43）
        //         ⇒ 是我多减了一项，不是代码漏了能量。
        //   （−L*P 属于【干静力能】收支 / 地表收支，不属于湿静力能收支。）
        double rhs = ra + sh + lh + qAtmExtraWm2;
        return dHdtMeasured - rhs;
    }

    /** 收支各项，便于打印。 */
    public double[] budgetTerms() {
        return new double[]{dHdtMeasured, ra, sh + lh, Radiation.LV * (precipConv + precipLs) / lastDt,
                            budgetResidual()};   // [3] 仅作诊断显示，不参与残差
    }

    /**
     * ★ 2026-11-14（1b 季节循环）：**固定地表温度**下把【大气】解到平衡。
     * 判据是柱收支 residual=0（不是 TOA：TOA 净额正是驱动地表温度变化的通量 F）。
     */
    public int solveAtmosphere(double dt, double cosZenith, double tTopK, double tol, int maxSteps) {
        // ★ 2026-11-15：P/E 诊断必须覆盖 solveAtmosphere 的**全部内部步**。
        //   旧口径只取最后一个内部步的 precip/lh，而 W 是外层步首尾采样的
        //   ⟹ 单步 P-E 与年储水变化对不上（NGRIDBAND: P-E=0.225，dW/day=0.0038）。
        //   这里只累加诊断量，不改变 step() 的物理或 last-step 字段。
        double pAccum = 0.0, eAccum = 0.0, dtAccum = 0.0, wbAccum = 0.0;
        double wPrev = cwv();
        int drySteps = 0;
        for (int n = 1; n <= maxSteps; n++) {
            step(dt, cosZenith, tTopK);
            double pStep = precipConv + precipLs;
            double eStep = lh * dt / Radiation.LV;
            lastPStepKgM2 = pStep;
            lastEStepKgM2 = eStep;
            double wNow = cwv();
            // Dry polar RCE: P=E=0 and W is stationary.  This is a legal
            // equilibrium (polar desert), not a failure to reach P=E with E>0.
            if (pStep < 1.0e-4 && eStep < 1.0e-4) drySteps++; else drySteps = 0;
            if (DRY_EXIT && n > 10 && drySteps >= 50) {
                lastPFluxKgM2S = 0.0;
                lastEFluxKgM2S = 0.0;
                lastWBudgetResidualMean = wbAccum / dtAccum;
                lastWaterResidual = 0.0;
                lastToaResidual = (asr - olr) - lastSurfNet;
                return n;
            }
            wPrev = wNow;
            pAccum += precipConv + precipLs;
            eAccum += lh * dt;
            dtAccum += dt;
            wbAccum += lastWBudgetResidual;
            // ★ 2026-11-14 记账更正：budgetResidual 是【内部一致性】（恒 ~1e-10，不是收敛指标）；
            //   固定 Ts 时大气平衡的判据是 **|dH/dt| → 0**（等价于 TOA → 地表净额 F）。
            double pMean = pAccum / dtAccum;
            double eMean = eAccum / (Radiation.LV * dtAccum);
            lastWaterResidual = pMean - eMean;
            lastToaResidual = (asr - olr) - lastSurfNet;
            if (n > 10 && Math.abs(dHdtMeasured) < tol
                    && Math.abs(lastWaterResidual) < 1.0e-6
                    && Math.abs(lastToaResidual) < 2.0) {
                lastPFluxKgM2S = pMean;
                lastEFluxKgM2S = eMean;
                lastWBudgetResidualMean = wbAccum / dtAccum;
                return n;
            }
        }
        lastPFluxKgM2S = pAccum / dtAccum;
        lastEFluxKgM2S = eAccum / (Radiation.LV * dtAccum);
        lastWBudgetResidualMean = wbAccum / dtAccum;
        lastWaterResidual = lastPFluxKgM2S - lastEFluxKgM2S;
        lastToaResidual = (asr - olr) - lastSurfNet;
        return -maxSteps;
    }

    /** 解到 RCE。返回步数（≤0 表示没收敛）。 */
    public int solveRCE(double dt, double cosZenith, double tTopK, double tol, int maxSteps) {
        for (int n = 1; n <= maxSteps; n++) {
            step(dt, cosZenith, tTopK);
            // ★ 2026-11-14（1a 审计）：判据改为【TOA 闭合】。
            //   dHdtMeasured 的噪声地板实测 ~0.2~1.6 W/m²，旧式 |dHdt|<tol(0.05) 永远达不到
            //   （即使已到平衡，仍返回 -maxSteps）。稳态的物理判据是 asr≈olr；
            //   地表净通量已解到 ~1e-12，不需再判。tol 现在表示 TOA 闭合容差 [W/m²]。
            if (n > 30 && Math.abs(asr - olr) < tol) return n;
        }
        return -maxSteps;
    }

    /**
     * 标定 `TAU0_LW`：使本内核的 OLR 匹配模型【已有】的 {@link StationaryWave#olrClear} 闭合。
     * ⇒ 不是把 OLR 拟合到地球数据，而是让它与模型自己的辐射闭合一致。
     */
    public static double calibrateTauLW(double tSfcK, double qSfc, double cwv, double tTopK,
                                        double cosZenith, double lo, double hi, int iters) {
        double save = TAU0_LW, best = 0.5 * (lo + hi);
        for (int i = 0; i < iters; i++) {
            double m = 0.5 * (lo + hi);
            TAU0_LW = m; best = m;
            VerticalColumn c = new VerticalColumn();
            c.init(tSfcK, qSfc, 1.0, 6.0);
            // ★ 1a：600 s/6000 步到不了 RCE；TOA 闭合地板实测 ~0.6 W/m² ⟹ 标定用 1.0 容差，避免每轮空跑 20000 步。
        c.solveRCE(7200.0, cosZenith, tTopK, 1.0, 20000);
            double target = StationaryWave.olrClear(tSfcK, cwv);
            // ★ 2026-11-14（1a）：原方向反了 —— OLR 随 tau 增大而【减小】。
            //   OLR > target ⟹ 需要更多吸收 ⟹ 增大 tau（lo=m），不是减小。
            if (c.olr > target) lo = m; else hi = m;
        }
        TAU0_LW = save;
        return best;
    }
}
