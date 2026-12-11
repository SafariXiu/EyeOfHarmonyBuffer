package com.EyeOfHarmonyBuffer.sim.atmos;

import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

// S2 定常波求解器（辐散 Gill 型，稳态）。设计冻结 351/352/389/390/391/393。
// 几何：2*pi*R = 40,000 km（赤道周长）、pi*R = 20,000 km（极到极）=> R = 6366 km，恰好是一个球。
// 边界：两极 p = 0；x 方向周期（X 无限无周期，取周期 BC 是文档化近似，见 347）。
// 强迫必须取【降水型】L_v*P（393 实测：蒸发型会把辐合放到北太平洋）。
//
// ===== p 的物理身份（文献核实后写死，避免再出现符号混乱）=====
//   p = Phi1 = 第一斜压模的位势振幅，单位 m^2/s^2（**不是 Pa**）。
//   垂直结构 Phi'(z) = Phi1*cos(pi*z/H)：z=0 处 +Phi1、z=H 处 -Phi1、z=H/2（约 500 hPa）为零。
//   所以：  p < 0  <=>  低层（地面）低压，同时高层为高压；中层温度扰动 T'_mid = -(pi*theta0/(gH))*p，p<0 => 暖。
//   低层水平风就是第一模振幅 u,v（Randall Ch.8 明写 u,v 是 lower-tropospheric variables）。
//   三条来源：Gill 1983 ECMWF 讲义 p.349/p.353（phi = -theta 静力关系 => 右端为 -Q）、
//            Randall《General Circulation》Ch.8 式(103)、第一斜压模投影 dPhi1/dt + c^2 D1 = -Q1。
//
// ===== ⚠ 干 c + 纯潜热 = 系统性低估 2~10 倍（尚未解决）=====
// ★★★ 2026-10-14 审计（#3）：本项已**量化**，且为【休眠项】✓（不影响当前产品 ✓）
//   ① 量化（按本类自己的方程 dPhi1/dt + c^2*D1 = -Q1 ⟹ 响应 ∝ Q/c^2 ✓）：
//        效果 A（GMS ⟹ c 变小）：响应 **×3 ~ ×10** ✓（c_moist/c_dry ≈ 0.3~0.6 ✓）
//        效果 B（净辐射 ⟹ Q 变小）：**实测很小** ✗ ——
//          探针 NQNET 实测（8 个热带点）：净柱加热里**潜热远大于辐射** ✓
//          （潜热/辐射 = 2 ~ 329 倍，平均 63.6 ✗；辐射项通常只有几 W/m^2，
//            而**不是**旧注释里说的 -100 W/m^2 ✗）
//        ⟹ ★★ 净结论 = **低估约 3~10 倍** ✓✓（方向与本条原文一致 ✓）
//           详见 待裁决/373（量化）、/374（实测更正 373 的推论 ✓）
//   ② ★ 2026-10-16 更正（原写「休眠：= false ⟹ 本类整体默认关」✗，与代码不符）：
//        ¤StationaryWave.STATIONARY_WAVE_ON = true¤（:78 逐字 ✓）⟹ 本类**已启用** ✓
//        ⟹ 所以「低估 3~10 倍」**已经可能影响门** ⟹ 下面 :30 的复核条件**已经触发** ✗（见 §443/§454）
//        ★ 复核条件：**若将来打开 StationaryWave.STATIONARY_WAVE_ON，必须先解决本项** ✓
//          （选项：改用 QTCM 的 MSE 闭合 M1*div = -F_net ✓，或接受并被知情的低估 ✓）
//   深对流区的有效稳定度是 gross moist stability（GMS, M1），不是干 N^2；M1 远小于干层结，
//   同样加热会产生强得多的环流。若坚持用干 c，则 Q 必须是【净柱加热】
//   （潜热 + 净辐射 + 感热），热带净辐射冷却约 -100 W/m^2，与 3~4 mm/day 的潜热同量级。
//   现在只喂潜热 => 低估。文献里"降水潜热 + 干 c"这条路（Keil et al. 2023, QJRMS）也被接受，
//   但必须同时知道它低估；本求解器当前正是这条路。
//   ⇒ 正确做法是 S1a 的 Radiation 给出净柱加热，或改用 QTCM 的 MSE 闭合（M1*div = -F_net）。
// 数值：数值扰动装配 + 稠密复数消元，已验证到机器精度（391：L2 相对残差 4.974e-15）。
// 默认 OFF => 逐位不变。
public final class StationaryWave {

    private StationaryWave() {}

    /**
     * ⚠⚠ §540（P2-18）：本字段名 `STATIONARY_WAVE_ON` 在全工程有【多份】，语义各不相同、默认值也不一致。
     * **本份的含义是：StationaryWave（定常波 / 环流侧 §405）。** 引用时务必写全类名（如 `StationaryWave.STATIONARY_WAVE_ON`），
     * 不要用静态导入或裸 `STATIONARY_WAVE_ON` —— 那正是「同名不同义」的温床。
     *
     * <p>★ 2026-10-14 审查更正（阶段 2）：原文写「全工程有【6 份】（3 false + 3 true）」，实测已是
     * 【8 份】：false 3 个（HadleyCell / StationaryWave / Vegetation）、true 5 个
     * （ClimlabEBM / SoilMoisture / OceanField / SimTerrain / TalosLandErosion）——
     * 原文漏了 ClimlabEBM 与 TalosLandErosion，计数也已过期 ✗。
     * ⟹ ★ 本条【不再报具体份数】（新增类会让它再次过期 ✗），只保留规则本身 ✓
     */
    // ★★★★★★★★ 2026-10-15 测试启用（工作目录/短期/三个休眠开关的启用 ✓）
    //
    //   本类的【唯一生效点】是 PrecipField:3483：把定常波的辐合场 div(V) 叠进 divU ✓
    //     （为什么需要：divU 原本完全来自 cellPressure，而实测那是个【陆海开关】✗
    //       所有陆地拿到辐合、所有海洋拿到辐散，不是季风/沙漠判别器 ✗）
    //
    //   ⚠ 已知前置（本文件 :18-31 ✓）：「干 c + 纯潜热 = 系统性低估 2~10 倍」✗
    //     净结论 = 低估约 **3~10 倍** ✓（效果 A：GMS ⟹ c 变小 ⟹ 响应 x3~x10 ✓；
    //     效果 B：净辐射那一路实测很小 ✗）。
    //     ⟹ ★★ 它让本类的贡献【偏小】✗（不是方向错 ✗）⟹ 属「保守但不精确」✓。
    //     ⟹ 所以先按【知情的低估】启用并实测 ✓（若要精确，需换 QTCM 的 MSE 闭合 ✓）。
    //
    //   ★★ 实测结果（2026-10-15，探针 NSW ✓，同一采样集开/关对照 ✓）：
    //     · 完整验收 **pass=8 / fail=0** ✓（安全 ✓）
    //     · **但效果极小** ✗：`dWave/divU` = **0.01 ~ 0.09** ✓；降水变化 **< 0.1%** ✗
    //       实测读数（+15/+20/+25/+30/+35 度）：
    //         陆 divU 关 -1.545e-5 / 开 -1.547e-5（差 0.1% ✓）
    //         海 divU 关 +2.524e-6 / 开 +2.541e-6 ✓
    //         陆地 P  关 1.942  / 开 1.943 ✓
    //     · ★★★ **原始动机【尚未达成】**✗：divU 的「陆海二分」依然在
    //       （陆 -1.5e-5 vs 海 +2.5e-6，差 6 倍 ✓，开与关几乎一样 ✗）
    //     ⟹ ★★ 保持 ON ✓（物理上应有的配置 ✓；将来修好 GMS 闭合后其效果会自动到位 ✓），
    //        但**必须记账**：它的量级仍只有应有值的约 **1/10** ✗ —— 前置未解决 ✓。
    public static boolean STATIONARY_WAVE_ON = true;
    public static int NX = 64;
    public static int NPHI = 46;
    public static double DAMPING = 1.0 / (1.5 * 86400.0);
    // ⚠⚠ 2026-10-15：本常量【没有 javadoc】= **没有出处** ✗（铁律 2 ✗）。
    //   它是【干】大气的第一斜压模重力波速 ✓ —— 而深对流区的有效稳定度应是
    //   **GMS（gross moist stability）**✗，其值远小于干层结 ⟹ 本常量使响应偏弱 ✓。
    //   核实（2026-10-15 ✓）：QTCM 官方手册（CSDMS, Qtcm_manv2.3.pdf ✓）的方程是
    //     a1*(d_t + D_T1)T1 + **M_S1 * div** ...  ⟹ M_S1 扮演的正是本处 c^2 的角色 ✓✓
    //   ⟹ 已备好接入点（见下面的 USE_MOIST_STABILITY / M_S1 ✓），
    //     但 **M_S1 的数值【尚未找到有出处的来源】** ✗ ⟹ 见 M_S1 的注释 ✓。
    public static double C_GRAV = 70.0;

    /**
     * ★★★ 是否用【湿静力稳定度 M_S1】代替 {@code C_GRAV^2}（默认 **false** ⟹ 逐位不变 ✓）。
     *
     * <p><b>为什么有它</b>：QTCM 的方程是 {@code a1*(d_t + D_T1)T1 + M_S1*div = ...}
     * （CSDMS 官方手册 Qtcm_manv2.3.pdf ✓）—— 其中 {@code M_S1} 与本类的 {@code c^2}
     * **位置完全相同** ✓ ⟹ 换过去是【结构性的一处替换】✓，不是新物理 ✗。
     *
     * <p>⚠ <b>前提未满足</b>：{@link #M_S1} 的数值**没有找到有出处的来源** ✗（见其注释 ✓）
     * ⟹ 本开关**保持 false** ✗；即使有人置 true，只要 {@code M_S1} 仍是 NaN，
     * {@link #c2Eff()} 会**自动回落到 {@code C_GRAV^2}** ✓（防呆 ✓）。
     */
    public static boolean USE_MOIST_STABILITY = false;

    /**
     * ★ 湿静力稳定度 {@code M_S1}（单位应与 {@code c^2} 同：m^2/s^2 ✓）。
     *
     * <p>★★★★★★★ <b>2026-10-15 结案：本接入点的【前提已被否证】</b> ✗ ——
     * 所以**不必再找这个数值** ✗，字段保留只为记账 ✓。
     *
     * <h4>查证过程（全部有出处 ✓）</h4>
     * <ol>
     *   <li>CSDMS 官方 QTCM 手册（Qtcm_manv2.3.pdf ✓，用 PyMuPDF 提取了 144,394 字符 ✓）
     *       给出了**完整定义**：
     *       <pre>
     *         A.11（MSE 方程）：b_a1(d_t+D_T1)T1 + b_b1(d_t+D_q1)q1 + **M_1*div** = (g/p_T)F_net
     *         A.12：            **M_1 = ∫_{p_t}^{p_s} ∂_p h dp**（= h_sfc - h_top ✓ 基本定理 ✓）
     *         A.13（温度方程）：c_a1(d_t+D_T1)T1 + **M_S1*div** = &lt;Q_c&gt; + ...
     *         p54-55：          **M_1 = M_S1 - M_q1** ｜ M_S1 单位 **K** ｜ M_1 是 gross moist stability
     *       </pre></li>
     *   <li>★ 代入本仓的**量纲桥**（:132/:213：W/m² → m²/s³ ✓，中心值 ~1.0e−3 ✓）：
     *       方程的系数口径是 **m²/s²** ✓，而 A.12 的 {@code ∫∂_p h dp} 正是 m²/s² ✓
     *       ⟹ **{@code h_sfc - h_top} 可以【直接】替换 {@code c^2}** ✓（量纲合法 ✓）。</li>
     *   <li>✗✗ 但数值给出**相反的方向**：正常热带柱 ⟹ {@code h_sfc - h_top} ≈ **1.45e5**，
     *       而 {@code C_GRAV^2 = 4900} ⟹ 比值 **约 30 倍** ⟹ 代入会让本类**弱 30 倍** ✗。</li>
     * </ol>
     *
     * <h4>★ 结论：原前提错在两处</h4>
     * <pre>
     *   ① 「干 c + 纯潜热 ⟹ 低估 3~10 倍」✗ —— 【纯潜热】那半早已修好：
     *      netColumnHeating 现在返回 qLat + qSens + qRad ✓（:440/:462 ✓），
     *      且 QRAD_ASR_MINUS_OLR = F_net = ASR - OLR + LH + SH ✓（§455 ✓）。
     *   ② ★★ 把 {@code c^2} 与 {@code M_1} 当成**同一个量** ✗ —— 它们只是【位置相同】✓：
     *      · {@code c^2} = 重力波速的平方（干第一斜压模 ✓，地球 ~50~70 m/s ✓）
     *      · {@code M_1} = gross moist stability（≈1e5 m²/s² ✓，是【另一个】物理量）✗
     *      而 A.11 原文「acts as an effective stability **in moist regions**」✓
     *      说的是它在湿区使系统更稳 ✓ —— **不是**说换成它环流会更强 ✗。
     * </pre>
     * <p>⟹ 故 {@link #USE_MOIST_STABILITY} **保持 false** ✓（本字段保持 NaN ✓）。
     */
    public static double M_S1 = Double.NaN;

    /**
     * 求解内核用的 {@code c^2}：默认 {@code C_GRAV^2} ✓；
     * 只有在 {@link #USE_MOIST_STABILITY} 为 true **且** {@link #M_S1} 已填时才用 M_S1 ✓。
     * <p>★ 抽成一个函数 ⟹ 内核（:505）与自证诊断（:560/561）**必然同源** ✓。
     */
    static double c2Eff() {
        return (USE_MOIST_STABILITY && !Double.isNaN(M_S1)) ? M_S1 : C_GRAV * C_GRAV;
    }
    /** 潜热换算：1 mm/day 降水 <=> 28.356 W/m^2（= 1 kg m^-2 day^-1 * 2.45e6 J/kg / 86400 s）。 */
    public static final double LV_W = 28.356;

    /**
     * ★★★ 量纲桥：把降水 (mm/day) 换成浅水方程要的【质量源】(m^2/s^3)。
     *
     * <p>推导（三源核实：Gill 1983 ECMWF 讲义、Randall 教科书 Ch.8、以及第一斜压模投影）：
     * <pre>
     *   Q_SW = (g*H / (pi*theta0)) * Qhat_theta            Qhat_theta = 加热率振幅 [K/s]
     *        = (g / (2*theta0)) * Integral[Q_theta dz]     对 sin(pi*z/H) 廓线严格成立
     * </pre>
     *
     * <p>代入 1 mm/day（= 28.356 W/m^2）、H = 16 km、theta0 = 300 K，得
     * {@code Q_SW} 落在 4.6e-4 ~ 1.3e-3 m^2/s^3，中心值约 <b>1.0e-3</b>。
     *
     * <p>⚠ 最大不确定源是 H 与 rho0 的取法（会让系数差 2~7 倍）；这里取区间中心值，
     * 不确定度按 ±1.4 倍计。**这不是拟合出来的，是推导出来的。**
     */
    public static double Q_PER_MMDAY = 1.0e-3;

    /**
     * 强迫的整体乘子（**无量纲**）。1.0 = 物理值 {@link #Q_PER_MMDAY}。
     * ⚠ 历史：这里曾经是 1e-9，而 {@code LV_W=28.356} 被当成量纲桥用 —— 那不是量纲桥，
     * 只是潜热换算（W/m^2 per mm/day）。两者一起用等于把 Q 放大了 28 倍（2026-09 修正）。
     */
    public static double Q_SCALE = 1.0;

    /**
     * ★★★ §406：强迫换成【净柱加热】而不是纯潜热。**默认 false => 逐位不变。**
     *
     * <p><b>为什么必须换</b>（§405 的结构性结论）：`wZm` 是纬向平均，经向差异必须由区域环流提供；
     * 而区域环流的强度由 `Q` 决定。只喂潜热时撒哈拉与亚洲的 `Q` 差不多（潜热都来自降水），
     * **净加热才带正确的经向对比 —— 撒哈拉的净柱加热是【负】的（强辐射冷却 + 弱潜热）。**
     *
     * <p><b>净柱加热的三个分量</b>（全部用模型自己的参数化，零新常数）：
     * <pre>
     *   Q_lat  = LV_W * P                      潜热（W/m^2；LV_W = 28.356 per mm/day）
     *   Q_sens = chv * CP * (Ts - Ta)          感热（正 = 向上 => 大气获得）
     *   Q_rad  = sigma*Ts^4 * (1 - 2*EPS)      净辐射（见下）
     * </pre>
     *
     * <p><b>Q_rad 的推导</b>：模型是单层灰体 —— 地表净长波损失 `EPS*sigma*Ts^4`（= OLR 参数化），
     * 而大气从地表吸收 `sigma*Ts^4`、向太空发射 `EPS*sigma*Ts^4`
     * `=> Q_rad,atm = sigma*Ts^4*(1-EPS) - EPS*sigma*Ts^4 = sigma*Ts^4*(1 - 2*EPS)`。
     * 代入 `EPS = 0.6101`、`Ts = 300 K` 得 **-101 W/m^2**，
     * 与研究报告给出的「热带柱净辐射冷却约 -100 W/m^2」吻合。
     *
     * <p>⚠ `Ts` 用 {@link Radiation#skinTempLand}（带 beta 的皮温解），
     * 因为诊断温度没有蒸发冷却、会偏高（§385 的 P568 实测陆地上 H 是负的）。
     *
     * <p>★★★★★ <b>§456 a″ 配对要求（必读）</b>：本支路的物理前提是**陆地上的 `beta` 来自土壤桶**
     * （{@link SoilMoisture#STATIONARY_WAVE_ON} = true）。
     *
     * <p>为什么：`beta = 1` 是**饱和面**（对海洋是对的），用在陆地上等于「处处湿地」⇒
     * `le = beta*chv*LV*(qSat(Ts)-qa)` 潜热冷却过量 ⇒ 皮温被压到空气**之下** ⇒ `Q_sens` 为负。
     * <b>实测代价</b>（P668，`Q源`+`源季节项` 开，JJA）：
     * <pre>
     *   S3 关 (beta=1.000)：ts-ta = -5.43 K, Q_sens = -179.98 W/m2, F_net = -44.65 / -75.87   <- 处处强下沉
     *   S3 开 (beta=0.252)：ts-ta = -0.74 K, Q_sens =  -40.46 W/m2, F_net = +62.43 / +35.30   <- 两盒都上升
     * </pre>
     * ⇒ **`Q_NET_HEATING = true` 而 `SoilMoisture.SOIL_MOISTURE_ON = false` 是一个【物理上不一致的配置】**，
     * 且它不会报错、只会静默给出一套错的 `F_net`（与 §444「水汽源必须与水汽长波配对」同型：
     * **一个开关的物理前提由另一个开关提供**）。
     *
     * <p>守卫：陆地取到 `beta = 1` 回落时会累加 {@link #betaFallbackLandCalls} 并在首次打印一次
     * 警告。**验收与探针必须断言它为 0**（{@link #betaGuardTripped()}）。
     */
    // ★★★★★ 2026-10-15 用户裁决（甲）：**打开** ✓
    //   目的：验证「反照率 → netColumnHeating → 定常波强迫 → 环流」这条回路能否闭合 ✓
    //   （关闭态的实测结论见 工作目录/短期/强迫到环流无响应.md ✓：
    //     Q_NET_HEATING=false 时 Q = Q_PER_MMDAY*pm，**完全不含反照率** ✗ ⟹ 回路断开 ✓）
    //   ⚠ 本条**已在 stamp() 里**（:509）⟹ 缓存键自动跟着变 ✓
    public static boolean Q_NET_HEATING = true;

    /**
     * ★★★★★ **§456 a″：配对守卫的计数器** —— 陆地上取到 `beta = 1` 回落的次数。
     *
     * <p>`beta = 1` 只在**海洋**上是正确的；陆地上它代表「饱和面」，会让潜热冷却过量、
     * `Q_sens` 翻负、`F_net` 全错（见 {@link #Q_NET_HEATING} 的配对要求）。
     * **正常配置（`SoilMoisture.SOIL_MOISTURE_ON = true`）下它恒为 0；探针与验收必须断言 0。**
     */
    public static long betaFallbackLandCalls = 0;
    private static volatile boolean betaWarned = false;

    /** 配对守卫是否被触发过（= 配置不一致）。 */
    public static boolean betaGuardTripped() { return betaFallbackLandCalls > 0; }

    /** 清空守卫计数（探针在每段配置开头调用）。 */
    public static void resetBetaGuard() { betaFallbackLandCalls = 0; betaWarned = false; }

    /** §397 的量纲桥：W/m^2 -> m^2/s^3（子代理三源核实的推荐值）。 */
    public static double Q_WM2_TO_SW = 3.5e-5;

    // ★★★★★★★ 2026-10-11 修复（气候层适配 · 口径分叉）：**与下一行同族，但上一轮审计漏了它**。
    //
    // 【证据】下一行 R_EFF 的注释写「★ 2026-10-08：消除副本」，而本行 OM 是同族的副本却没被消除。
    // 【改前】OM = 7.2921e-5（地球值）；而 WorldContract.OMEGA = 7.2921e-5 * 40（本世界值）。
    // 【用途】:545  fOf[j] = ZERO_F ? 0.0 : 2 * OM * Math.sin(phi);
    //   —— 那是【科氏参数 f】，必须与世界契约同口径，否则 f 小 40 倍 ⟹ 定常波的物理全错 ✗
    //
    // ⚠ 2026-10-16 更正：本类 STATIONARY_WAVE_ON = **true**（:78 逐字 ✓）⟹ 本类**已启用** ✓
    //   （原文写「= false ⟹ 未启用」✗ 是过期注释；本修复本身仍只拆地雷、不改读数。）
    private static final double OM = WorldContract.OMEGA;   // ★ s^-1（地球真值；×40 仅为论文消融实验保留）
    private static final double R_EFF = WorldContract.R_EFF;   // ★ 2026-10-08：消除副本

    private static long cacheKey = Long.MIN_VALUE;
    private static double[] divCache;
    private static int rows;

    public static long solveCount = 0, nodeCount = 0, SOLVE_NANOS = 0;

    // ★ 重入守卫：ensureSolved 内部要调 PrecipField.mmPerDay 来建强迫场（Q = L_v*P），
    //   而 mmPerDay 的接线又会调 ensureSolved => 无限递归。thread-local 标志切断它。
    //   （与 Atmosphere.SST_SUPPRESS 同一类机制；区别是这里只挡【求解自身】的递归，
    //     不影响任何外部调用者。）
    private static final ThreadLocal<Boolean> IN_SOLVE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * ★ 测试钩子（**只给探针用，生产恒为 null/false**）。
     * 为什么需要：mmPerDay 给的是真实降水场，形状复杂、且我们并不知道"哪里有热源"的独立答案，
     * 于是无法判断求解器输出的【符号】对不对。注入一个自造的、已知符号的局地热源，
     * 才能把"符号约定"和"场形状"两件事分开 —— 这是 391 那套自证缺的一环。
     */
    public static double[][] Q_OVERRIDE = null;
    /** 测试钩子：把科氏参数置零（f=0 时算子是实的、且逐波数解耦，便于解析对照）。 */
    public static boolean ZERO_F = false;

    // ================= 闭环（不动点迭代） =================
    // 开环（默认）：Q 取自【种子】降水场，解一次，接一次线。反馈没闭合。
    // 闭环：Q <- P(divU + div(V))，用【上一次迭代】的 div 建强迫，迭代到收敛。
    //   ★ 为什么不能直接用这一次的：建强迫本身要调 mmPerDay，而那会读 divAt；
    //     用同一轮的值就成了自指。用上一轮的值才是标准的不动点迭代。
    //   ★ 为什么默认 false：默认状态不得改变任何现有行为（目标 3）。
    // ★★★★★ 2026-10-15 用户裁决（甲）：**打开** ✓
    //   目的：让「反照率 → 强迫 → 环流 → 降水」整条回路闭合 ✓
    //   为什么必须有它（`:825`/`:882`/`:709` 三处合起来读 ✓）：
    //     · `divPrevField` 只在【多轮】里被设置（:825 ✓）
    //     · 求解期间 `divAt` 读到的是 `divPrevField`（:881 ✓），null 时返回 0（:882 ✓）
    //     · 而 `itMax = CLOSED_LOOP ? LOOP_MAX_ITER : 1`（:709 ✓）
    //   ⟹ CLOSED_LOOP=false 时永远只有一轮 ⟹ divPrevField 永远 null
    //      ⟹ mmPerDay 内部的 divAt 恒为 0 ⟹ 降水永远看不到定常波（实测见 415/416）
    //   ⚠ 代价：迭代最多 LOOP_MAX_ITER(40) 轮 ⟹ 会明显变慢
    //   ⚠ 本条**已在 stamp() 里**（:517）⟹ 缓存键自动跟着变 ✓
    public static boolean CLOSED_LOOP = true;
    public static int LOOP_MAX_ITER = 40;
    /** 收敛判据：相邻两轮 div(V) 的最大相对变化。 */
    // ★★ 2026-10-15 用户裁决（甲的延续）：**收紧到 1e-9** ✓
    //   为什么：实测发现 CLOSED_LOOP=true 后结果与开环【逐位相同】✗ ⟹ 说明
    //   第一轮后 `lastLoopChange < 1e-3` 就 break 了 ✗ ⟹ 等于只有一轮 ✗
    //   ⟹ `divPrevField` 从未在 Q 构建前被设置 ⟹ mmPerDay 内部的 divAt 恒为 0 ✗
    //   收紧容差可以【强制】它真正迭代，从而回答「这个反馈到底多弱」✓
    //   ⚠ 代价：迭代轮数上升 ⟹ 更慢（LOOP_MAX_ITER=40 是上限 ✓）
    public static double LOOP_TOL = 1.0e-9;
    /** 松弛因子 (0,1]：<1 时按下松弛，用来压住正反馈的振荡。 */
    public static double LOOP_RELAX = 1.0;
    public static int lastIterations = 0;
    public static double lastLoopChange = -1;
    /**
     * ★ §352 预登记第 4 门「谱半径 / 最大特征值」的落地形式。
     * 对不动点迭代 {@code div^(n+1) = F(div^(n))}，环路增益
     * {@code g_n = max|div^(n+1)-div^(n)| / max|div^(n)-div^(n-1)|}
     * 就是迭代 Jacobian 的谱半径估计：{@code g < 1} 收缩（收敛），{@code g > 1} 发散。
     * 为什么用这个而不是去算 46x46 复矩阵的特征值：预登记那一门想问的是
     * 「这个耦合系统稳不稳」，而耦合系统的稳定性正是这个 g，不是单个算子矩阵的谱。
     */
    public static double lastLoopGain = -1;
    private static double[] prevDelta;
    private static double maxAbs(double[] a) {
        double m = 0;
        for (double v : a) { double x = Math.abs(v); if (x > m) m = x; }
        return m;
    }

    /** 迭代中建强迫时读的【上一次迭代】的场（外部读者永远看不到它）。 */
    private static double[] divPrevField;
    /** p = Phi1 的网格（rows*NX，m^2/s^2）。只累加 m>=1（Qk[0]=0 ⇒ 纬向平均也为 0）。 */
    private static double[] pGrid;

    /** 相对变化 max|b-a| / max|b|。a 为 null（第一轮）时返回 +inf，表示"远未收敛"。 */
    private static double relChange(double[] a, double[] b) {
        if (a == null) return Double.POSITIVE_INFINITY;
        double num = 0, den = 0;
        for (int t = 0; t < b.length; t++) {
            double d = Math.abs(b[t] - a[t]);
            if (d > num) num = d;
            double e = Math.abs(b[t]);
            if (e > den) den = e;
        }
        return den <= 0 ? num : num / den;
    }
    /** 诊断：第 j 行的 f。 */
    public static double fAtRow(int j) { return fOf == null ? 0 : fOf[j]; }

    /**
     * ★★★ **§443：柱长波吸收的水汽依赖系数** `k`（m²/kg）。默认 **0.0**（吸收率恒为 1，逐位不变）。
     *
     * <p>物理：晴空 OLR `= sigma*Ts^4*exp(-k*CWV)`，柱吸收的长波 `= sigma*Ts^4*(1-exp(-k*CWV))`。
     * CWV 大（季风区）⇒ 柱被加热；CWV 小（沙漠）⇒ 长波直接逃逸 ⇒ 柱净冷却。
     * 文献标定：CWV 从 ~10 → ~50 kg/m² 时晴空 OLR 约从 340 → 265 W/m² ⇒ `k ≈ 0.02~0.03`。
     *
     * <p>⚠ 这是**新常数**，取值必须落在文献区间内；且 `k = 0` 时逐位不变。
     */
    public static double WVLW_K = 0.0;

    /**
     * ★★★★★ **§455：柱净辐射改成物理上定义的 `ASR − OLR`。**
     *
     * <p>⚠ <b>§533 修正（P1-10）</b>：本条曾写「默认 **false** ⇒ 逐位不变」，但
     * **实际默认已是 `true`**（§487 用户裁决「按照最物理最正确的方向做」后改的，
     * 见 :230 声明行与 :231-235 的说明）。原「逐位不变」只对 `false` 支成立。
     *
     * <p><b>为什么</b>（§454 实测）：`netColumnHeating` 第 190 行算出净短波 `absSolar`，
     * **只喂给 `skinTempLand`，从未进入加热** ⇒ 净柱辐射里**完全没有短波**，而这一项是
     * **+371.96（亚洲）/ +403.51（撒哈拉）W/m²**。而旧 `qRad = sigma*Ts^4*(1-2*EPS) = -0.2202*sigma*Ts^4`
     * 是一个**纯长波项**（不是 OLR），所以**不能**把 ASR 直接加进去 —— 那样 `Qnet` 会变成
     * +320/+365（量级过大且对比符号反）。
     *
     * <p><b>正确口径</b>（Neelin 的 `F_net`）：`F_net = ASR − OLR + LH + SH`，
     * 三项模型都有（`absSolar` / `qLat` / `qSens`），**缺的只有 `OLR`**。
     *
     * <p><b>`OLR` 的形式是推导出来的，不是拟合的</b>：单层灰体
     * <pre>
     *   OLR = sigma*Ts^4 * exp(-k*CWV) + (1 - exp(-k*CWV)) * sigma*T_ft^4
     * </pre>
     * 干极限 `CWV→0` ⇒ `OLR → sigma*Ts^4`（**只依赖地表温度，水汽无影响**）——
     * 这正是文献对撒哈拉的描述；湿极限 ⇒ `OLR → sigma*T_ft^4`（由大气发射层决定）。
     * `T_ft = ts - GAMMA*H_EFF/2` **用本世界自己的递减率**。
     * 唯一的常数 `k` 由观测锚定（CWV = 10 kg/m² 时晴空 OLR = 340 W/m² ⇒ `k = 0.0667`），
     * 第二个观测点（CWV = 50 ⇒ 265 W/m²）作为**核对**：本式给出 250.7（差 6%，记账）。
     */
    public static boolean QRAD_ASR_MINUS_OLR = true;   // §487：默认改为 true —— 旧式是【已确证的缺陷】
    //  为什么改默认（用户裁决「按照最物理最正确的方向做」）：旧式 qRad = sigma*Ts^4*(1-2*EPS)
    //  是一个**纯长波项**、且**短波（absSolar = 372~404 W/m²）从未接入**（§454）。
    //  新式 qRad = ASR - OLR（olrClear 是推导的单层灰体，唯一常数 OLR_K 由观测锚定）。
    //  ⚠ 2026-10-16 更正：消费方 StationaryWave.STATIONARY_WAVE_ON **= true**（原文写「默认 false」✗）。
    //  （下句的「默认为 true」指的是另一个开关 QRAD_ASR_MINUS_OLR，与前者不是同一件事 ✓。）
    //  生产影响：netColumnHeating **现在确实被消费** ⟹ 【在实践中是无操作】这句已不再成立 ✗。

    /** OLR 的宽带吸收系数（m²/kg）。由观测锚定，**不是拟合目标量**。 */
    public static double OLR_K = 0.0667;

    /**
     * ★★★★★ §575：<b>大气吸收占「到达地表的光束」的比例</b>，用于把【地表吸收短波】
     * 换算成【行星吸收短波 ASR】。
     *
     * <p><b>为什么必须要有它（这是一个已确证的 bug）</b>：原式
     * {@code qRad = absSolar - olrClear(...)} 里的 {@code absSolar} 是
     * {@code insolation × (1 − 地表反照率)}，那是<b>地表吸收的短波</b>；
     * 而 {@code qRad} 是<b>柱净辐射</b>，该用<b>行星 ASR</b>。
     * 两者之间差的正是<b>被大气自己吸收的那一份</b> —— 它算在行星 ASR 里，却从不到达地表。
     *
     * <p><b>两个独立锚（我自己算的，两处都给了原始数）</b>：
     * <pre>
     * 全球（Trenberth et al. 2009 能量收支，本文件 OLR 定标已引同一来源）：
     *   S = 341.3，地表反照率 0.125 ⇒ S(1−αs) = 298.6，ASR = 240
     *   ⇒ A_atm = 1 − 240/298.6 = 0.1962
     * 撒哈拉（GERB 卫星，Alamirew et al. 2018 ACP 18, 1241, Table 2）：
     *   S = 486.8，αs = 0.1875 ⇒ S(1−αs) = 395.5，TOA 净短波 = 314
     *   ⇒ A_atm = 1 − 314/395.5 = 0.2061
     * </pre>
     * 两个独立来源差 5% ⇒ 取 <b>0.20</b>。
     *
     * <p>⚠ 置 0.0 可逐位恢复旧行为（旧行为已确证错误，保留只作 A/B）。
     */
    // ★ 2026-12-05（S-B）：删除 ABS_ATM_FRAC（0.20）。它是“地表=行星×0.8”的旧口径替身；
    //   现在大气吸收份额由柱两流算出（VerticalColumn.swTransfer(...)[1]），不再需要常数。

    private static final ThreadLocal<VerticalColumn> TL_OLR =
            ThreadLocal.withInitial(VerticalColumn::new);

    /**
     * 柱净长波用的 60 层晴空 OLR（与 ClimlabEBM.vcolOlr 同一辐射核）。
     * 2026-11-24 口径审计：单层 olrClear 与 60 层差 ~42 W/m²，柱账本必须用同一个核。
     */
    public static double olrColumn(double ts, double cwv) {
        double q = cwv / (Atmosphere.RHO_AIR * PrecipField.H_MOIST);
        VerticalColumn vc = TL_OLR.get();
        vc.init(ts, q, 1.0, 0.0);
        boolean saved = VerticalColumn.CLOUD_LW_ON;
        VerticalColumn.CLOUD_LW_ON = false;
        try {
            vc.radiation(0.0, 0.0);
            return vc.olr;
        } finally {
            VerticalColumn.CLOUD_LW_ON = saved;
        }
    }

    /** 晴空 OLR（W/m²）：单层灰体，干极限 → sigma*Ts^4，湿极限 → sigma*T_ft^4。 */
    public static double olrClear(double ts, double cwv) {
        double tft = ts - Atmosphere.GAMMA * 0.5 * Atmosphere.H_EFF;
        if (tft < 150.0) tft = 150.0;
        double e = Math.exp(-OLR_K * Math.max(0.0, cwv));
        double sTs = Radiation.SIGMA * ts * ts * ts * ts;
        double sTf = Radiation.SIGMA * tft * tft * tft * tft;
        return sTs * e + sTf * (1.0 - e);
    }

    /** §443 诊断槽：[0]qLat [1]qSens [2]qRad [3]CWV [4]ts [5]ts-ta（默认 null ⇒ 不写）。 */
    public static ThreadLocal<double[]> DIAG_HEAT = null;

    /** 净柱加热（W/m^2）：潜热 + 感热 + 净辐射。见 {@link #Q_NET_HEATING}。 */
    public static double netColumnHeating(int x, int z, long seed, int cell, double theta, int gradStep, double pMmDay) {
        double lat = WorldContract.latOf(z);
        double k = Atmosphere.kappaMemo(x, z, seed, cell);
        // ★ 感热通量要比的是【同高度的近地面气温】，不是海平面等效温度。
        //   第一版用了海平面温度 => 高原的递减项（青藏 4740 m 约 -31 K）完全丢失
        //   => 亚洲的 T_s - T_a 失真 => Q_net 的经向对比反号（实测亚洲 -80.9 比撒哈拉 -48.1 更冷）。
        //   surfaceTemp 已含 -GAMMA*max(0,elev)*kappa，且尊重 SKIN_TEMP_FROM_ENERGY_BALANCE。
        double ta = Atmosphere.surfaceTemp(x, z, seed, cell, theta);
        double[] u = Atmosphere.windAt(x, z, seed, cell, theta, gradStep);
        double chv = Radiation.bulkCoeff(k, Math.hypot(u[0], u[1]));
        double dec = Atmosphere.subsolarLat(theta);
        // §459：植被/干旱度状态 V 进反照率（步 b 的判据由它满足）。
        // ⚠ V 的输入是**本函数已经收到的** pMmDay —— 不重算降水 ⇒ 没有递归、没有额外 windAt。
        //   代价：每点一次【有界不动点】，且被 Vegetation.MEMO 记住，本配置下只解一次。
        // §462：回调返回【干降水 P_d】。第一版把它当常数（= 传入的 pMmDay，即 V=1 时的降水）
        // ⇒ 只闭合 D_B 通道（文献指定的主导通道，闭式求解，**零次额外 mmPerDay**）。
        // ⚠ RS_BARE / 反照率的【次级】通道尚未进入回调 ⇒ 记账：要迭代它们必须先让 mmPerDay 认 V。
        //
        // ★★ 2026-10-14 审计（#4）：**本条是【休眠项】，不影响当前产品** ✓✓
        //   开关实测（从源码读 ✓）：
        //     ¤StationaryWave.STATIONARY_WAVE_ON = **true**¤（2026-10-16 更正；原文写 false ✗）⟹ 本类已启用
        //     ¤Vegetation.VEGETATION_ON     = **true**¤（2026-10-16 二次更正；原文写 false ✗，
        //       我是照抄了过期注释才写错的 ✗）⟹ vegAt / albedoAdd 的 !VEGETATION_ON 短路**都不生效** ✓
        //   ✗ 无效原文（保留以免后人再抄）：「两个开关都关着 ⇒ 本段代码…一行都不产生效果」
        //   ★★★ 2026-10-16 更正（两处开关都从源码核实过 ✓）：
        //     StationaryWave.STATIONARY_WAVE_ON = **true**（:78 ✓）
        //     Vegetation.VEGETATION_ON        = **true**（Vegetation.java:68 ✓）
        //   ⟹ **两个开关都开着** ⇒ 本段代码在生产里**确实有效果** ✗（原「休眠项」定性作废 ✗）
        //   ⟹ 于是 §462/:447 记的那条**次级通道缺失**是**活的** ✗：
        //      已闭合：D_B 通道（文献指定的主导通道 ✓，`vegAt(..., vv -> pForVeg)` ✓，零额外 mmPerDay ✓）
        //      未闭合：RS_BARE / 反照率的**次级**通道 ✗（`pForVeg` 是**常数** `pMmDay` ⇒
        //              回调看不到 V 对降水的影响 ⟹ 植被↔降水反馈只闭合了一半 ✗）
        //   ★ 待办（真·物理缺口，不是文档）：要迭代次级通道必须先让 `mmPerDay` 认 V（§447 ✓）
        //     ⟹ 需要设计去环（否则递归）⟹ 属 B 类工作，先出数再落地。
        //   ★ 原复核条件（保留原文）：**若将来把 Vegetation.VEGETATION_ON 或
        //     StationaryWave.STATIONARY_WAVE_ON 打开，必须回来先接这条次级通道** ✓
        //     （否则反照率通道会缺失，植被→降水反馈只闭合了一半 ✗）
        final double pForVeg = pMmDay;
        final boolean isLandHere = k > 0.5;
        double qa = PrecipField.Q_FROM_SOURCE
                  ? PrecipField.moistureFromSource(x, z, seed, cell, theta, gradStep, ta, 0.0, k, u[0], u[1])
                  : PrecipField.moisture(ta, 0.0, k);
        // §456 a″：配对守卫 —— 陆地上 beta 必须来自桶，否则 Q_sens / F_net 全错。
        double beta;
        if (SoilMoisture.SOIL_MOISTURE_ON) {
            beta = SoilMoisture.betaAt(x, z, seed, cell, theta, gradStep);
        } else {
            beta = 1.0;
            if (k > 0.5) {
                betaFallbackLandCalls++;
                if (!betaWarned) {
                    betaWarned = true;
                    System.err.println("[StationaryWave] §456 pairing guard: Q_NET_HEATING with"
                        + " SoilMoisture.SOIL_MOISTURE_ON=false fell back to beta=1 on LAND => Q_sens / F_net unusable.");
                }
            }
        }
        // ★★ 2026-12-05（U4，用户裁决「物理正确」）：**雪线属于皮温，不是空气温度**。
        //   旧版先用 ta 算反照率、再解 ts ⟹ 雪线被「空气温度」决定（口径错）。
        //   现在做反照率↔皮温的定点迭代（2 次足够：α 只通过 snowFraction 依赖 ts）。
        double albHere, ts;
        if (isLandHere) {
            double tsIt = ta;
            double albIt = Vegetation.landAlbedo(x, z, seed, cell, tsIt, lat, pForVeg);
            for (int it = 0; it < 2; it++) {
                if (albIt > 0.95) albIt = 0.95;
                tsIt = Radiation.skinTempLand(Radiation.absSolarSurface(lat, dec, albIt), ta, qa, chv, beta);
                albIt = Vegetation.landAlbedo(x, z, seed, cell, tsIt, lat, pForVeg);
            }
            albHere = albIt > 0.95 ? 0.95 : albIt;
            ts = tsIt;
        } else {
            // 海洋分支**逐位不变**（U4 只裁陆面；海面冰反照率仍用表诊断冰厚，留给 U3/U5）。
            albHere = Atmosphere.surfaceAlbedo(x, z, false, ta, lat);
            if (albHere > 0.95) albHere = 0.95;
            ts = Radiation.skinTempLand(Radiation.absSolarSurface(lat, dec, albHere), ta, qa, chv, beta);
        }
        double absSolar = Radiation.absSolarSurface(lat, dec, albHere);   // §7353 单源
        double qLat = LV_W * pMmDay;
        double qSens = chv * Radiation.CP * (ts - ta);
        // ★★★ §443：柱长波吸收的【水汽依赖】（文献 Jalihal & Mikolajewicz 2025 的主导项）。
        //   现状：吸收率恒为 1（`sigma*Ts^4` 全被吸收）⇒ 只依赖地表温度，与柱水汽无关，
        //   而且归因相反（更热的沙漠辐射掉更多 ⇒ 被推成更强的辐射汇）。
        //   宽带吸收率形式：A = 1 - exp(-k*CWV)，CWV = q*rho*H_MOIST（模型自己的 2-D 场）。
        //   WVLW_K = 0 ⇒ A = 1 ⇒ 与接线前【逐位相同】。
        double cwv = qa * Atmosphere.RHO_AIR * PrecipField.H_MOIST;      // kg/m^2
        double qRad;
        if (QRAD_ASR_MINUS_OLR) {
            // §455：物理口径 F_net = ASR_planet - OLR + LH + SH。
            // 2026-11-24 口径审计：absSolar 现在是【地表吸收短波】；柱净辐射要用【行星 ASR】。
            //   gerb 撒哈拉：行星 ASR 312.4 ≈ TOA 净短波 314；地表吸收 = 312.4*0.8 = 249.9。
            // ★ 2026-12-05（S-B）：行星 ASR = 地表吸收 + 大气吸收（同一套柱两流系数）。
            double[] swc = VerticalColumn.swTransfer(Math.toDegrees(lat), Math.toDegrees(dec));
            double s0mu = Math.max(1.0e-6, Radiation.insolation(lat, dec));
            double asrPlanet = absSolar + s0mu * swc[1];
            qRad = asrPlanet - olrColumn(ts, cwv);
        } else {
            double absFrac = (WVLW_K > 0.0) ? (1.0 - Math.exp(-WVLW_K * cwv)) : 1.0;
            qRad = Radiation.SIGMA * ts * ts * ts * ts * (absFrac - 2.0 * Radiation.EPS);
        }
        if (DIAG_HEAT != null) {
            double[] d = DIAG_HEAT.get();
            d[0] = qLat; d[1] = qSens; d[2] = qRad; d[3] = cwv; d[4] = ts; d[5] = ts - ta;
        }
        return qLat + qSens + qRad;
    }
    /** 当前线程是否正在解定常波（供 PrecipField 的接线判断）。 */
    public static boolean isSolving() { return IN_SOLVE.get(); }
    public static double lastResidual = -1;

    // p 是复数：p = curP + i*curPi。391 的复空间推导要求【全程】保留虚部。
    // 只留实部 => 强迫与解的相位被丢掉，场会被镜像（E127，2026-09 P580 抓到）。
    private static double[] curP, curPi;
    private static double[] qGrid;          // rows*NX，求解时实际吃的强迫（诊断用）
    public static double lastForcing = -1;  // max|Q|（诊断用）
    /** ★ 2026-10-15 诊断：上一次 ensureSolved 实际跑了【几轮】不动点迭代（判定预热是否必要）。 */
    public static int lastIters = -1;
    /** ★ 2026-10-15 诊断：上一次的收敛改变量（与 LOOP_TOL 比较）。 */
    public static double lastLoopChangeV = -1;
    private static double dy_, kk_;
    private static double[] fOf, Uy;

    private static long stamp() {
        long h = 1125899906842597L;
        h = h * 31 + NX; h = h * 31 + NPHI;
        h = h * 31 + Double.doubleToLongBits(DAMPING);
        h = h * 31 + Double.doubleToLongBits(C_GRAV);
        // 2026-10-15：湿稳定度开关也折入指纹 ✓（未启用时【不折】⟹ 逐位不变 ✓）
        h = h * 31 + (USE_MOIST_STABILITY ? 1 : 0);
        if (USE_MOIST_STABILITY) h = h * 31 + Double.doubleToLongBits(M_S1);
        h = h * 31 + Double.doubleToLongBits(Q_SCALE);
        h = h * 31 + Double.doubleToLongBits(Q_PER_MMDAY);
        h = h * 31 + (Q_NET_HEATING ? 1 : 0);
        h = h * 31 + Double.doubleToLongBits(Q_WM2_TO_SW);
        h = h * 31 + (ZERO_F ? 1 : 0);      // ★ 忘了它 => 改了 ZERO_F 却命中旧缓存（探针会读到假结果）
        h = h * 31 + (CLOSED_LOOP ? 1 : 0); // 闭环解与开环解不同 => 必须进缓存键
        h = h * 31 + LOOP_MAX_ITER;
        h = h * 31 + Double.doubleToLongBits(LOOP_TOL);
        h = h * 31 + Double.doubleToLongBits(LOOP_RELAX);
        // ★★★★★ 2026-10-15 审计抓到（与 :511 的 ZERO_F 是【同一族】缺陷 ✗）：
        //   `Q_NET_HEATING = true` 时，强迫 Q 直接由 `Radiation.netColumnHeating` 算出
        //   ⇒ **任何影响地表反照率的量都会改 Q** ⇒ 必须进缓存键 ✗
        //   ⚠ 症状（实测 ✓）：改了 `Radiation.SEA_ICE_ALBEDO_ON` 后，
        //     `netColumnHeating` 明确变了（29.6% 格点、最大 114 W/m²），
        //     但 `divAt` **逐位不变** ✗ —— 因为缓存键没变、求解器直接复用旧场 ✓。
        //   ★ 这就是 :511 注释警告的那种「探针读到假结果」✗。
        h = h * 31 + (Radiation.SEA_ICE_ALBEDO_ON ? 1 : 0);
        h = h * 31 + Double.doubleToLongBits(Radiation.ALB_SNOW_BB_COLD);
        h = h * 31 + Double.doubleToLongBits(Radiation.ALB_SNOW_BB_MELT);
        h = h * 31 + Double.doubleToLongBits(Radiation.PART_VIS);
        h = h * 31 + (Radiation.ATM_REFLECT ? 1 : 0);
        h = h * 31 + (Radiation.SKIN_TEMP_FROM_ENERGY_BALANCE ? 1 : 0);
        h = h * 31 + Double.doubleToLongBits(Radiation.ALB_SEA);
        h = h * 31 + Double.doubleToLongBits(Radiation.ALB_LAND);
        h = h * 31 + Double.doubleToLongBits(Radiation.ALB_SNOW);
        h = h * 31 + Double.doubleToLongBits(Radiation.ALB_LAND_ADD);
        return h;
    }

    // p'（复数）。中心差分；两端单侧，系数必须是 1/dy（不是 1/(2dy)）—— 391 抓到过。
    private static double[] pPrimeAt(int j) {
        double[] o = new double[2];
        if (j <= 0) { o[0] = curP[1] / dy_; o[1] = curPi[1] / dy_; return o; }
        if (j >= rows - 1) { o[0] = -curP[rows - 2] / dy_; o[1] = -curPi[rows - 2] / dy_; return o; }
        o[0] = (curP[j + 1] - curP[j - 1]) / (2 * dy_);
        o[1] = (curPi[j + 1] - curPi[j - 1]) / (2 * dy_);
        return o;
    }

    // v（复数）：A*v + f*u = -p'，消去 u 得 v = (-A*p' + i*k*f*p)/(A^2+f^2)，A = eps + i*k*U。
    private static double[] vAt(int j) {
        int jc = j < 0 ? 0 : (j > rows - 1 ? rows - 1 : j);
        boolean edge = (jc <= 0 || jc >= rows - 1);
        double pjr = edge ? 0.0 : curP[jc], pji = edge ? 0.0 : curPi[jc];
        double[] pp = pPrimeAt(jc);
        double ar = DAMPING, ai = kk_ * Uy[jc], fr = fOf[jc];
        double dr = ar * ar - ai * ai + fr * fr, di = 2 * ar * ai;
        double m2 = dr * dr + di * di;
        double nr = -(ar * pp[0] - ai * pp[1]) - kk_ * fr * pji;
        double ni = -(ar * pp[1] + ai * pp[0]) + kk_ * fr * pjr;
        double[] out = new double[2];
        out[0] = (nr * dr + ni * di) / m2;
        out[1] = (ni * dr - nr * di) / m2;
        return out;
    }

    // 连续方程残差（复数）：A*p + c^2*(i*k*u + v') + Q = 0。
    // ★ qre/qim 必须【分开传】：原来只传实部 => 解的是余弦型强迫，任意相位的 Q 全错（E127）。
    private static double[] resid(int j, double[] qre, double[] qim) {
        double pjr = curP[j], pji = curPi[j];
        double[] pp = pPrimeAt(j);
        double ar = DAMPING, ai = kk_ * Uy[j], fr = fOf[j];
        double dr = ar * ar - ai * ai + fr * fr, di = 2 * ar * ai;
        double m2 = dr * dr + di * di;
        // u = (-A*i*k*p - f*p')/(A^2+f^2)，A*i*k*p = i*k*(ar+i*ai)*(pjr+i*pji)
        double nur = kk_ * (ar * pji + ai * pjr) - fr * pp[0];
        double nui = -kk_ * (ar * pjr - ai * pji) - fr * pp[1];
        double ur = (nur * dr + nui * di) / m2, ui = (nui * dr - nur * di) / m2;
        double[] vm = vAt(j - 1), vp = vAt(j + 1);
        double vpr = (vp[0] - vm[0]) / (2 * dy_), vpi = (vp[1] - vm[1]) / (2 * dy_);
        double c2 = c2Eff();   // 2026-10-15：默认 = C_GRAV^2（逐位不变 ✓）；见 c2Eff 的注释 ✓
        double[] out = new double[2];
        out[0] = (ar * pjr - ai * pji) + c2 * (0.0 - kk_ * ui + vpr) + qre[j];
        out[1] = (ar * pji + ai * pjr) + c2 * (kk_ * ur + vpi) + qim[j];
        return out;
    }

    /** 求解时实际吃的强迫网格（rows*NX，行优先，诊断/自证用）。 */
    public static double[] qGridCopy() { return qGrid == null ? null : qGrid.clone(); }
    /** 解出的 div(V) 网格（rows*NX，行优先，诊断/自证用）。 */
    public static double[] divGridCopy() { return divCache == null ? null : divCache.clone(); }
    /** 解出的 p = Phi1 网格（rows*NX，m^2/s^2，诊断/自证用）。p<0 = 低层低压。 */
    public static double[] pGridCopy() { return pGrid == null ? null : pGrid.clone(); }

    /**
     * 符号 + 量纲自证：注入一个**正**的高斯热源，断言
     *   (i)   中心 div &lt; 0（热源 => 上升 => 低层辐合）
     *   (ii)  中心 p   &lt; 0（热源 => 低层低压）
     *   (iii) |div(中心)|*c^2/Q(中心) 落在文献区间 [0.90, 1.05]
     *         （文献：Randall Ch.8 / Gill 1983；独立 β 平面数值解给 0.9906，
     *           β=0 时与解析 -1/c^2 吻合 0.9%；热源尺度 250~2000 km 时该比值 0.997~0.910）
     * 返回 {divCenter, pCenter, qCenter, 比值, 通过标志, Q_有效(已去纬向平均), 逐点收支残差}。
     * ⚠ 会覆盖缓存（内部 invalidate()），调用方之后必须重新 ensureSolved。
     */
    public static double[] signSelfCheck() {
        int rowsL = NPHI + 2;
        double[][] q = new double[rowsL][NX];
        int j0 = rowsL / 2, i0 = NX / 2;
        for (int j = 1; j < rowsL - 1; j++)
            for (int i = 0; i < NX; i++) {
                double di = i - i0;
                if (di > NX / 2.0) di -= NX;
                if (di < -NX / 2.0) di += NX;
                double dj = j - j0;
                // ★ 半宽必须落在文献测过的 250~2000 km 内。网格 dx=625 km、dy_=425 km，
                //   取 sigma_x=1.41 格=884 km、sigma_y=2.24 格=953 km => 对应文献的 ~0.97。
                //   一开始我用了 sigma~4.3e3 km（远超文献范围），比值掉到 0.61，那不是求解器的问题。
                q[j][i] = Math.exp(-(di * di / 2.0 + dj * dj / 5.0));
            }
        double[][] savedQ = Q_OVERRIDE;
        boolean savedF = ZERO_F, savedE = STATIONARY_WAVE_ON;
        Q_OVERRIDE = q; ZERO_F = false; STATIONARY_WAVE_ON = true;
        invalidate();
        ensureSolved(1L, 0, 0.0, 500_000);
        double dc = divCache[j0 * NX + i0], pc = pGrid[j0 * NX + i0], qc = q[j0][i0];
        // ★ 逐点恒等式实际是 eps*p + c^2*div = -(Q - Qbar)，因为 Qk[0]（纬向平均）被抹掉了。
        //   拿【原始 Q】当分母会得到偏低的比值 —— 我一开始就是这么算的：
        //     c^2*div = -0.6140、eps*p = -0.1902，和 = -0.8042；而 Qbar = 12.53/64 = 0.1958
        //     => Q - Qbar = 0.8042  【精确吻合】。是我的分母错了，不是求解器错了。
        double qbar = 0;
        for (int i = 0; i < NX; i++) qbar += q[j0][i];
        qbar /= NX;
        double qEff = qc - qbar;
        Q_OVERRIDE = savedQ; ZERO_F = savedF; STATIONARY_WAVE_ON = savedE;
        invalidate();   // 清掉自证用的场，避免污染调用方
        double c2d = c2Eff();   // 2026-10-15：与求解内核【同源】✓（否则自证会误判 ✗）
        double ratio = Math.abs(dc) * c2d / qEff;
        double budget = c2d * dc + DAMPING * pc + qEff;   // 必须 ~0
        double pass = (dc < 0 && pc < 0 && ratio > 0.90 && ratio < 1.05
                       && Math.abs(budget) < 1e-9 * qEff) ? 1.0 : 0.0;
        return new double[]{dc, pc, qc, ratio, pass, qEff, budget};
    }
    public static int gridRows() { return rows; }

    static double[][] solveDense(double[][][] A, double[][] b, int n) {
        for (int c = 0; c < n; c++) {
            int piv = c; double best = -1;
            for (int r = c; r < n; r++) {
                double m = A[r][c][0] * A[r][c][0] + A[r][c][1] * A[r][c][1];
                if (m > best) { best = m; piv = r; }
            }
            double[][][] tt = { A[c] }; A[c] = A[piv]; A[piv] = tt[0];
            double[] bt = b[c]; b[c] = b[piv]; b[piv] = bt;
            double ar = A[c][c][0], ai = A[c][c][1], m2 = ar * ar + ai * ai;
            for (int r = c + 1; r < n; r++) {
                double xr = A[r][c][0], xi = A[r][c][1];
                double fr = (xr * ar + xi * ai) / m2, fi = (xi * ar - xr * ai) / m2;
                for (int cc = c; cc < n; cc++) {
                    double vr = A[c][cc][0], vi = A[c][cc][1];
                    A[r][cc][0] -= fr * vr - fi * vi;
                    A[r][cc][1] -= fr * vi + fi * vr;
                }
                b[r][0] -= fr * b[c][0] - fi * b[c][1];
                b[r][1] -= fr * b[c][1] + fi * b[c][0];
            }
        }
        double[][] x = new double[n][2];
        for (int r = n - 1; r >= 0; r--) {
            double sr = b[r][0], si = b[r][1];
            for (int cc = r + 1; cc < n; cc++) {
                double vr = A[r][cc][0], vi = A[r][cc][1];
                sr -= vr * x[cc][0] - vi * x[cc][1];
                si -= vr * x[cc][1] + vi * x[cc][0];
            }
            double ar = A[r][r][0], ai = A[r][r][1], m2 = ar * ar + ai * ai;
            x[r][0] = (sr * ar + si * ai) / m2;
            x[r][1] = (si * ar - sr * ai) / m2;
        }
        return x;
    }

    // 解一次并按 seed 缓存。强迫取自 PrecipField.mmPerDay（降水型，393 定案）。
    // 成本：NX*NPHI 次 mmPerDay（粗网格）+ NX 次 ~46x46 稠密复数消元，一次约秒级。
    public static synchronized void ensureSolved(long seed, int cell, double theta, int gradStep) {
        long key = seed * 1000003L + stamp();
        if (cacheKey == key && divCache != null) return;
        long t0 = System.nanoTime();
        IN_SOLVE.set(Boolean.TRUE);
        try {
        rows = NPHI + 2;
        double dyTot = R_EFF * Math.PI;
        dy_ = dyTot / (rows - 1);
        double lx = 2 * Math.PI * R_EFF;
        fOf = new double[rows]; Uy = new double[rows];
        double[] phiOf = new double[rows];
        for (int j = 0; j < rows; j++) {
            double phi = -Math.PI / 2 + Math.PI * j / (rows - 1);
            phiOf[j] = phi;
            fOf[j] = ZERO_F ? 0.0 : 2 * OM * Math.sin(phi);
            Uy[j] = 0.0;
        }
        // ★ 闭环：把「建强迫 + 求解」整体放进不动点迭代。开环时 itMax = 1 => 与原路径逐位相同。
        divPrevField = null;                       // 每换一次缓存键都从种子态起步（可复现）
        double[] prevSol = null;
        prevDelta = null;
        double[] paccOut = null;                   // pacc 声明在循环内 => 发布要经这个外层引用
        int iters = 0;
        int itMax = CLOSED_LOOP ? LOOP_MAX_ITER : 1;
        for (iters = 1; iters <= itMax; iters++) {
        double[][] Q = new double[rows][NX];
        if (Q_OVERRIDE != null) {
            // 测试钩子：用自造强迫替换降水场。
            for (int j = 0; j < rows && j < Q_OVERRIDE.length; j++)
                for (int i = 0; i < NX && i < Q_OVERRIDE[j].length; i++) Q[j][i] = Q_OVERRIDE[j][i];
        } else {
            for (int j = 1; j < rows - 1; j++) {
                int z = WorldContract.zOfLat(Math.toDegrees(phiOf[j]));
                for (int i = 0; i < NX; i++) {
                    int x = (int) Math.round(lx * i / NX);
                    double pm = PrecipField.mmPerDay(x, z, seed, cell, theta, gradStep);
                    if (Q_NET_HEATING) {
                        Q[j][i] = Q_WM2_TO_SW * netColumnHeating(x, z, seed, cell, theta, gradStep, pm) * Q_SCALE;
                    } else {
                        Q[j][i] = Q_PER_MMDAY * pm * Q_SCALE;
                    }
                    nodeCount++;
                }
            }
        }
        double[][][] Qk = new double[NX][rows][2];
        for (int m = 0; m < NX; m++)
            for (int j = 0; j < rows; j++) {
                double sr = 0, si = 0;
                for (int i = 0; i < NX; i++) {
                    double a = -2 * Math.PI * m * i / NX;
                    sr += Q[j][i] * Math.cos(a);
                    si += Q[j][i] * Math.sin(a);
                }
                Qk[m][j][0] = sr / NX; Qk[m][j][1] = si / NX;
            }
        for (int j = 0; j < rows; j++) { Qk[0][j][0] = 0.0; Qk[0][j][1] = 0.0; }   // 去掉平均：距平强迫
        // ★ 用局部累加器：闭环有多轮，divCache 必须【收敛后一次性发布】，
        //   否则别的线程会在迭代中途读到半成品场。
        double[] acc = new double[rows * NX];
        double[] pacc = new double[rows * NX];
        curP = new double[rows];
        curPi = new double[rows];
        qGrid = new double[rows * NX];
        for (int j = 0; j < rows; j++) for (int i = 0; i < NX; i++) qGrid[j * NX + i] = Q[j][i];
        int n = rows - 2;
        double maxResid = 0, maxQ = 0;
        // ★ m 只走到 NX/2：实序列的 DFT 满足 Qk[NX-m] = conj(Qk[m])，负波数那一半是冗余的。
        //   而且原来对 m > NX/2 直接拿 2*pi*m/lx 当波数【是错的波数】（真波数应为负）——E127 一并修掉。
        //   重建时成对取 2*Re(...)；NX 为偶数时 m = NX/2 是 Nyquist，权重 1、只取实部（响应必须是实的）。
        //   副作用：解算量减半（32 次而非 63 次稠密消元）。
        int mh = NX / 2;
        for (int m = 1; m <= mh; m++) {
            kk_ = 2 * Math.PI * m / lx;
            double[] Fkre = new double[rows], Fkim = new double[rows];
            for (int j = 0; j < rows; j++) { Fkre[j] = Qk[m][j][0]; Fkim[j] = Qk[m][j][1]; }
            double w = (NX % 2 == 0 && m == mh) ? 1.0 : 2.0;
            double[][][] A = new double[n][n][2];
            double[][] b = new double[n][2];
            // ★ 关键：装配【矩阵】时必须用【零强迫】。
            //   否则 A[r][c] = resid(e_c) = L[r][c] + Q[r]  =>  A = L + Q 外积 1（秩 1 污染），
            //   解得 L x + Q*(sum_c x_c) = -Q，多出一项。
            //   该项只在 sum_c x_c == 0 时恰好为零 —— 正弦靶子（整周期求和 ~0）正好落在这个特例上，
            //   所以探针的自证通过了；真实强迫不满足 => 污染发作，表现为「解随强迫非线性饱和」。
            double[] zeroQ = new double[rows];
            for (int c = 0; c < n; c++) {
                java.util.Arrays.fill(curP, 0.0);
                java.util.Arrays.fill(curPi, 0.0);
                curP[c + 1] = 1.0;
                for (int r = 0; r < n; r++) { double[] rr = resid(r + 1, zeroQ, zeroQ); A[r][c][0] = rr[0]; A[r][c][1] = rr[1]; }
            }
            java.util.Arrays.fill(curP, 0.0);
            java.util.Arrays.fill(curPi, 0.0);
            for (int r = 0; r < n; r++) { double[] rr = resid(r + 1, Fkre, Fkim); b[r][0] = -rr[0]; b[r][1] = -rr[1]; }
            double[][] x = solveDense(A, b, n);
            // ★ 虚部必须一起装回去。原来只取 x[..][0] => 用的是 Re(p)，场被镜像（E127）。
            for (int j = 1; j <= rows - 2; j++) { curP[j] = x[j - 1][0]; curPi[j] = x[j - 1][1]; }
            for (int j = 1; j < rows - 1; j++) {
                double pjr = curP[j], pji = curPi[j];
                double[] pp = pPrimeAt(j);
                double ar = DAMPING, ai = kk_ * Uy[j], fr = fOf[j];
                double dr = ar * ar - ai * ai + fr * fr, di = 2 * ar * ai;
                double m2 = dr * dr + di * di;
                double nur = kk_ * (ar * pji + ai * pjr) - fr * pp[0];
                double nui = -kk_ * (ar * pjr - ai * pji) - fr * pp[1];
                double ur = (nur * dr + nui * di) / m2, ui = (nui * dr - nur * di) / m2;
                double[] vm = vAt(j - 1), vp = vAt(j + 1);
                double vpr = (vp[0] - vm[0]) / (2 * dy_), vpi = (vp[1] - vm[1]) / (2 * dy_);
                double divr = -kk_ * ui + vpr;
                double divi = kk_ * ur + vpi;
                for (int i = 0; i < NX; i++) {
                    double a = 2 * Math.PI * m * i / NX;
                    // ★ 逆变换必须写全：只加 divr*cos 就是「只取实部」=> 相位错（E127）。
                    acc[j * NX + i] += w * (divr * Math.cos(a) - divi * Math.sin(a));
                    pacc[j * NX + i] += w * (pjr * Math.cos(a) - pji * Math.sin(a));
                }
            }
            // 残差扫【全部】内点（原来只看 rows/2 一行），并统计强迫幅度。
            for (int j = 1; j < rows - 1; j++) {
                double[] rr = resid(j, Fkre, Fkim);
                maxResid = Math.max(maxResid, Math.hypot(rr[0], rr[1]));
                maxQ = Math.max(maxQ, Math.hypot(Fkre[j], Fkim[j]));
            }
        }
        lastResidual = maxResid;
        lastForcing = maxQ;
        lastIters = iters;   // ★ 2026-10-15 诊断：实际跑了几轮（判定「预热求解」是否必要）
        // ---- 不动点迭代的收敛判定 ----
        if (LOOP_RELAX < 1.0 && prevSol != null)
            for (int t = 0; t < acc.length; t++) acc[t] = prevSol[t] + LOOP_RELAX * (acc[t] - prevSol[t]);
        lastLoopChange = relChange(prevSol, acc);
        lastLoopChangeV = lastLoopChange;   // ★ 2026-10-15 诊断
        // §352 第 4 门：环路增益 = 本轮增量 / 上轮增量
        double[] delta = new double[acc.length];
        for (int t = 0; t < acc.length; t++) delta[t] = acc[t] - (prevSol == null ? 0.0 : prevSol[t]);
        if (prevDelta != null) {
            double den = maxAbs(prevDelta);
            lastLoopGain = den <= 0 ? 0.0 : maxAbs(delta) / den;
        } else lastLoopGain = -1;
        prevDelta = delta;
        prevSol = acc;
        divPrevField = acc;                        // 下一轮建强迫时读它（仅求解线程可见）
        paccOut = pacc;
        if (lastLoopChange < LOOP_TOL) break;
        }
        lastIterations = iters > itMax ? itMax : iters;
        divCache = prevSol;                        // ★ 收敛后才对外发布
        pGrid = paccOut;
        cacheKey = key;
        solveCount++;
        SOLVE_NANOS += System.nanoTime() - t0;
        } finally { IN_SOLVE.set(Boolean.FALSE); }
    }

    /**
     * z -> 纬度栅格行号（0..rows-1）。
     * ★⚠ {@code WorldContract.latOf} 返回的是【弧度】，不是度（这是 WorldContract 的约定，
     *   Atmosphere 全链路都按弧度用）。这里曾经多写了一次 {@code Math.toRadians} ——
     *   E128（2026-09 抓到）：那让纬度缩小 57.3 倍，于是【所有中高纬查询都读到赤道那一行】，
     *   而输出看起来"平滑合理"，没有任何异常。抽成函数 + {@link #selfCheckMapping()} 是唯一守卫。
     */
    private static double fjOf(int z) {
        double latRad = WorldContract.latOf(z);
        return (latRad + Math.PI / 2) / Math.PI * (rows - 1);
    }

    /** x -> 经度栅格列号（0..NX-1，线性，可越界；调用方取模）。 */
    private static double fxOf(int x) {
        return x / (2 * Math.PI * R_EFF) * NX;
    }

    /**
     * 自证：把求解器网格的每个节点 (j,i) 换成世界坐标 (x,z)，再经 {@link #fjOf}/{@link #fxOf}
     * 映射回来，必须还原成 (j,i)。返回最大偏差（单位：格）。健康值 &lt; 0.01；
     * E128 那种量纲错误会让它变成几百甚至上千。
     */
    public static double selfCheckMapping() {
        if (rows <= 0) return -1;
        double lx = 2 * Math.PI * R_EFF, worst = 0;
        for (int j = 1; j < rows - 1; j++) {
            double phiDeg = Math.toDegrees(-Math.PI / 2 + Math.PI * j / (rows - 1));
            int z = WorldContract.zOfLat(phiDeg);
            worst = Math.max(worst, Math.abs(fjOf(z) - j));
            for (int i = 0; i < NX; i++) {
                int x = (int) Math.round(lx * i / NX);
                double d = Math.abs(fxOf(x) - i);
                d = Math.min(d, Math.abs(d - NX));
                worst = Math.max(worst, d);
            }
        }
        return worst;
    }

    // 该点的定常波辐合 div(V)（1/s）。未启用或未解时返回 0。
    public static double divAt(int x, int z) {
        // ★ 求解期间（含闭环建强迫的那一段）必须读【上一次迭代】的场：
        //   读 divCache 就成了自指，读 0 就退回开环。
        double[] src = IN_SOLVE.get() ? divPrevField : divCache;
        if (!STATIONARY_WAVE_ON || src == null) return 0.0;
        double fx = fxOf(x);
        double fj = fjOf(z);
        int i0 = (int) Math.floor(fx), j0 = (int) Math.floor(fj);
        double tx = fx - i0, tj = fj - j0;
        int i0m = ((i0 % NX) + NX) % NX, i1m = (((i0 + 1) % NX) + NX) % NX;
        int j0m = j0 < 0 ? 0 : (j0 > rows - 2 ? rows - 2 : j0);
        int j1m = j0m + 1;
        double v00 = src[j0m * NX + i0m], v10 = src[j0m * NX + i1m];
        double v01 = src[j1m * NX + i0m], v11 = src[j1m * NX + i1m];
        return (v00 * (1 - tx) + v10 * tx) * (1 - tj) + (v01 * (1 - tx) + v11 * tx) * tj;
    }

    public static synchronized void invalidate() { cacheKey = Long.MIN_VALUE; divCache = null; divPrevField = null; }
}
