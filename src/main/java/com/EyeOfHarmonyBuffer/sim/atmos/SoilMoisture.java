package com.EyeOfHarmonyBuffer.sim.atmos;

import com.EyeOfHarmonyBuffer.sim.litho.PlateField;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

import java.util.HashMap;
import java.util.Map;

/**
 * ★ S3 完整形态：**Manabe 土壤湿度桶**（有记忆），给出逐点表面湿润度 {@code beta}。
 *
 * <p><b>为什么必须有它</b>（§404/§405）：{@code moisture() = RH_SEA * qSat(T) * depl}，
 * {@code RH_SEA = 0.80} 是**全球常数** ⇒ 模型里没有「干燥」这个状态。
 * 实测（P601）：撒哈拉 JJA 的 {@code q = 0.018729}，与亚洲的 {@code 0.017259} 几乎一样
 * ⇒ 撒哈拉与亚洲一样湿（观测上差 74 倍）。
 *
 * <p><b>为什么不能用 {@code beta = min(1, P/E_p)}</b>（§357 的循环，P604 直接证实）：
 * 那个 {@code beta} 从本点降水 {@code P} 算，而 {@code P ∝ q·wEff} 本身就要靠 {@code beta} 修
 * ⇒ 循环。实测撒哈拉 {@code beta = 0.4576} **反而高于**亚洲 {@code 0.3991}，完全反了。
 *
 * <p><b>本类怎么破环</b>：{@code beta} 由**土壤湿度 W 的状态**决定，而 W 由
 * {@code dW/dt = P - E - R} 的**积分**决定 ⇒ {@code t} 时刻的 {@code beta} 来自**过去**的 P，不是当前的 P。
 *
 * <p><b>★ 架构关键：记忆是【解出来的】，不是【带在身上】的。</b>
 * 该 ODE 逐列独立、强迫按季节周期 ⇒ 它的**周期稳态解**是一个确定的静态函数
 * {@code W(x, z, theta)}。所以本类**不需要任何可变全局状态**：把 W(θ) 解出来并按列缓存即可。
 * 这拿到「时间步进桶」的全部物理，却不破 §348 的「静态纯函数」契约
 * （可任意顺序调用、多线程安全、跨 seed 无残留）。
 *
 * <p><b>方程（Manabe 1969；与模型已有的常量对齐，零新拟合参数）</b>：
 * <pre>
 *   W' = P - E - R,   W in [0, W_FC]        （W_FC = 田间持水，mm）
 *   R  = 超出 W_FC 的部分（径流）
 *   E  = beta * E_p                          （Manabe：beta 乘在【通量】上）
 *   beta = min(1, W / (WK_OVER_WFC * W_FC))  （Manabe eq.20；WK_OVER_WFC = 0.75 模型已有）
 * </pre>
 *
 * <p><b>为什么要改 q 而不只是改 E</b>：本模型的降水是 {@code P = EPS_C*rho*q*wEff/rho_w}
 * ⇒ 只改 E 改不了 P，必须让近地面 q 也响应表面干湿。物理上近地面空气的水汽由
 * 「局地蒸发 + 平流带来」两部分组成，所以
 * {@code RH_eff = RH_SEA*beta + RH_DRY*(1-beta)}。
 * {@code RH_DRY} 是「完全干表面之上的近地面相对湿度」，沙漠边界层观测值 10~30%（取 0.20）。
 *
 * <p><b>★ §785 更正：本字段现值是 <code>true</code>（<code>:62</code>），不是 false。</b>
 * 原注释写「默认 SOIL_MOISTURE_ON=false ⇒ 逐位不变」，那是**接线前**的状态；默认值后来被翻成 true 而注释未同步，
 * 会让人（包括审计者）误判「土壤湿度没接」。**现状：beta 路径是活的** ——
 * {@code PrecipField:2327-2332} 在 {@code SOIL_MOISTURE_ON && !isSpinningUp()} 时会算 {@code betaAt} 并设好
 * {@code BETA_OVERRIDE}，于是 {@code moisture()} 走 {@code SoilMoisture.rhEff(beta)} 而不是全球常数 0.80。
 * 但请注意 {@code PrecipField:2326} 的兜底值是 {@code betaUsed = 1.0}（最湿）⇒ SOIL_MOISTURE_ON 一旦为 false
 * 就等价于「处处 RH_SEA」。</p>
 */
public final class SoilMoisture {

    private SoilMoisture() {}

    /**
     * ⚠⚠ §540（P2-18）：本字段名 `SOIL_MOISTURE_ON` 在全工程有【多份】，语义各不相同、默认值也不一致。
     * **本份的含义是：SoilMoisture（土壤湿度桶 / S3）。** 引用时务必写全类名（如 `SoilMoisture.SOIL_MOISTURE_ON`），
     * 不要用静态导入或裸 `SOIL_MOISTURE_ON` —— 那正是「同名不同义」的温床。
     *
     * <p>★ 2026-10-14 审查更正（阶段 2）：原文写「全工程有【6 份】（3 false + 3 true）」，
     * 实测已是【8 份】：false 3 个（HadleyCell / StationaryWave / Vegetation）、
     * true 5 个（ClimlabEBM / SoilMoisture / OceanField / SimTerrain / TalosLandErosion）——
     * 原文漏了 ClimlabEBM 与 TalosLandErosion，计数也已过期 ✗。
     * ⟹ ★ 本条【不再报具体份数】（新增类会让它再次过期 ✗），只保留规则本身 ✓
     * （★ 本仓共有 6 份这段警告的副本；本行的这一份是其中之一 ✓）
     */
    // ★★★ §574：默认改为 true（用户裁决）。
    //   文献锚：Manabe 1969 的桶（W_FC=15cm, W_K=0.75·W_FC）与 Isca GMD 2018 §5.4 逐字
    //   「evaporation is proportional to the bucket depth as a fraction of the field capacity」。
    //   为什么必须开：四个参考模式（Isca / SpeedyWeather.jl / PlaSim / MITgcm）一致指出，
    //   陆地上的「沙漠级」干旱只靠两件事 —— (i) 一个会归零的土壤水库，(ii) 陆地反照率高于海洋。
    //   关着时 beta 恒为 1（潜在蒸发）⇒ 源码自己的注释写着「模型里没有『干燥』这个状态」。
    //   代价：每个点都要自旋一次桶（见 SPIN_TOL_REL），会显著变慢。
    public static boolean SOIL_MOISTURE_ON = true;

    /** 田间持水（mm）—— Manabe 桶的标准取值。 */
    public static double W_FC = 150.0;
    /** 「完全干表面之上」的近地面相对湿度（沙漠边界层观测 10~30%）。 */
    public static double RH_DRY = 0.20;

    /**
     * ★★★ **§7216：把【涡动 MFC】并入桶的强迫**（治「桶用 P 的子集驱动」）。默认 **false**。
     *
     * <p><b>历史（两次改判，都留着）</b>：§7214 判「{@code mfc} 与 {@code rhEff} 无关」；
     * §7215 改判为「严格正比」，并按 `(A+dA)*rh` 实现；**P995 实测把它否证了** ——
     * 50~65 带 {@code q} 涨 43.7% 而 {@code P} 只涨 1.3%，只有「{@code mfc} 与 beta 无关」
     * 才解释得通。§7216 查清根因：{@code PrecipField:2414} 在算完 {@code q} 之后
     * <b>立刻还原了 {@code BETA_OVERRIDE}</b>，而 {@code eddyMfc} 是到 {@code :2509} 才被调用
     * ⇒ {@code mfc} 看到的是常数 {@code RH_SEA} ⇒ <b>§7214 的原话是对的</b>。
     *
     * <p><b>正确形式</b>：{@code P_bucket = A*rh + C}，{@code C} 是**加性常数**（不是并进 A）。
     * 对 {@code rhEff} 仍是仿射；而且自旋本身是**显式欧拉时间积分**（不是闭式解），
     * 预计算仍在年循环之外 ⇒ <b>「逐年纯标量代数」这个性能性质完全不受影响</b>
     * （P995 实测：{@code spinupCount} 与 {@code evalCount} 在开关两侧<b>完全相同</b>）。
     *
     * <p><b>⚠ 覆盖不到的地方（必须记账）</b>：生产 {@code PrecipField:2508-2510} 只取 {@code mfc > 0}
     * （辐合侧），而<b>副热带正是辐散侧</b> ⇒ 本项在副热带恒为 0（P995 实测：副热带 145 点
     * <b>逐位不同 0 点</b>）。副热带真正的供给者是<b>浅对流地板</b>（{@code pFloor}），
     * 而它对 {@code rhEff} 非线性（{@code wStarK} 含立方根、外面还有 {@code max}）
     * ⇒ 无法预算到年循环之外，只能靠改变架构（每步重跑 mmPerDay）解决，
     * 而那条路已被 §466 实测否证（18.1 ms/列且 6 年不收敛）。
     *
     * <p><b>疗效诚实记账（P995 实测）</b>：风暴轴带 50~65 的 {@code beta} 0.1118 -> 0.5023、
     * {@code q} +87.1%，但<b>生产 {@code P} 只 +3.5%</b>（因为那里的 P 有 ~96% 来自
     * <b>涡动 MFC 本身</b>，而它在生产侧<b>不随 beta 变</b>；随 q 变的只有占 ~4% 的大尺度项）。
     * ⇒ <b>对「副热带 -78%」这条主战场基本无疗效</b>。
     *
     * <p><b>默认 false ⇒ 逐位不变</b>（{@code C[kk] = 0.0}，且 {@code A*rh + 0.0} 与 {@code A*rh}
     * 在正数域逐位相同；P995 的 OFF 列在两种实现下逐位一致）。
     */
    // ★★★ 2026-10-18 地质 Phase 1（默认关 ⟹ 逐位不变）
    /** 把土壤质地接进 IFS 的 rsoil 表面阻力路径。默认 <b>false</b>。 */
    public static boolean RS_IFS_ON = false;
    /** IFS rsoil,min = 50 s/m（Cy47r3 Part IV §8.2.3 印刷页 139，有出处）。 */
    public static final double IFS_RSOIL_MIN = 50.0;
    /** 数值护栏：仅防 θ1=θmin 时的除零，<b>不是物理参数</b>（文档无 clamp，取证 Q4）。 */
    private static final double IFS_TEX_EPS = 1e-6;

    public static boolean MFC_IN_BUCKET = false;

    /**
     * ★★★ **§440：表面阻力（canopy / surface resistance）**，单位 s/m。默认 **0**（无阻力）。
     *
     * <p>物理：现在 `E_p` 只有**空气动力学阻力** `r_a = 1/chv`，没有表面阻力。Monteith (1965) 的
     * 标准形式是 `E = rho*(q_sat(T_s) - q_a)/(r_a + r_s)`，即把 `chv` 换成
     * <pre>
     *   chv_eff = chv / (1 + chv*r_s)
     * </pre>
     * 典型量级：`r_a ≈ 80~120 s/m`（|V| = 8 m/s、C_H = 1.3e-3）；完全植被覆盖 50~150 s/m、
     * 稀疏植被 200~500、裸土/结皮 1000~4000。**⇒ 这个乘子能给出 2~25 倍。**
     *
     * <p>★★ 2026-10-16 取证更正（<b>纯注释，零行为影响</b> ✓；出处见 `build/h_lit/VEG_RS_BARE_FORENSICS.md` ✓）：
     * 上句的「裸土/结皮 1000~4000 s/m」**只对应干土** ✓（θ/θsat ≲ 0.2 ✓）；
     * <b>湿润裸土的文献值是 10~50 s/m</b> ✓ —— <b>比任何植被值都低</b> ✓（IFS `rsoil,min = 50 s/m` ✓
     * Cy38r1 Part IV Ch.8 §8.2.2 印刷页 115-116 ✓；van de Griend &amp; Owe 1994 WRR 30(2) 摘要逐字
     * 「≈10 s/m for a wet … several thousand … for a dry top layer」✓）。
     * 且 IFS 的 `(1-veg)` 权重方向与本仓的 `RS_BARE*(1-V)` <b>相反</b> ✗：
     * `θmin = veg*θpwp + (1-veg)*θres`（θres&lt;θpwp ⟹ 越裸阻力越低 ⟹ 蒸发越强 ✓；
     * Balsamo et al. 2011 ECMWF Newsletter 127 逐字「the bare ground evaporation has been **enhanced**
     * over deserts by adopting a **lower** stress threshold than for vegetation」✓）。
     * ⚠ 本仓的加性线性形式 `RS_SURF + RS_BARE*(1-V)` 在可达文献中 <b>NOT FOUND</b> ✗
     * （HESS 19, 3287-3299, 2015 摘要逐字：叶-土阻力是 <b>parallel sum</b> ✓）。
     * ⟹ 结论：`RS_BARE`（当前 0.0 ✓）<b>不宜</b>按本注释的量级设值 ✗；若要用，应改成
     * IFS 的**状态依赖**式 `rsoil = rsoil,min/f2b(θ1)`（式 8.14-8.15 ✓）。详见短期目标 01 ✓。
     *
     * <p><b>为什么需要它（§439 的解析结论）</b>：桶的稳态是 `beta = F(beta)`，
     * `F(beta) = A*rh/(e1 - e2*rh)`，`rh = RH_DRY + (RH_SEA-RH_DRY)*beta`。
     * `F` 单调增且**凹**，`F(0) = 0.20A/e1 > 0`。**双稳（沙漠 / 草原两条支）的必要条件是
     * `F(1) > 1`，即 `P(beta=1) > E_p(beta=1)`**；否则 `F - beta` 从正单调落到负，只有一个交点。
     * 实测（P652）：亚洲 `E_p(1)/P(1) = 4.05`、撒哈拉 `3.15` ⇒ **`F(1) = 0.25 / 0.32 << 1` ⇒ 单稳。**
     * 把 `E_p` 整体乘 `1/(1+chv*r_s)` 之后 `F(1)` 就乘上同一个因子 ⇒ **需要 3~4 倍。**
     *
     * <p>⚠ 记账：本量**等于 0 时逐位不变**；一旦非 0 就是**一个新常数**，取值必须落在文献区间内。
     * 另外它**是否与桶自己的 beta 重复计数**（beta 已经是土壤水分胁迫）需要在下结论时说清：
     * 本项代表的是**表面/冠层**的阻力，与土壤供水胁迫是两个物理环节。
     */
    public static double RS_SURF = 0.0;

    /**
     * 一年离散成多少个 theta（沿季节积分）。
     *
     * <p>★★★★★ §7526：<b>24 -> 12</b>（性能）。依据（P1572 实测，两臂各 24 个全冷点）：
     * <pre>
     *   NTHETA | dt(天) | 建气候瓦片 ms/点 | 收敛   | 未收敛 | 平均年数
     *     24   |  15.2  |         671.3    | 2016   |    0   |   4.2
     *     12   |  30.4  |         459.6    | 2013   |    3   |   3.9
     * </pre>
     * ⟹ <b>快 32%，而收敛只从 100% 降到 99.85%（3/2016 未收敛）</b>。
     *
     * <p>⚠ 「未收敛」<b>不是崩溃</b>：那时 {@code spinup} 用跑满 {@code MAX_YEARS} 的状态返回
     * （一个退化的解）。3/2016 = 0.15% 的格子会拿到退化解。
     *
     * <p>⚠ 原依据（{@code :333}）是「双半球 144 点，NTHETA=24：收敛 123/144 -> 144/144」。
     * 本次在 2016 点上复测，24 给 100%、12 给 99.85% ⟹ **24 的余量比 12 大，但 12 仍够**。
     *
     * <p>⚠ 它<b>改数值</b> ⟹ 按 §7498 预登记纪律，<b>必须跑 22 支套件</b>。
     */
    public static int NTHETA = 12;
    /** 自旋上限（年）。周期稳态通常 1~3 年就够。 */
    public static int MAX_YEARS = 60;
    /** 收敛判据：|W(2pi) - W(0)| / W_FC。 */
    public static double SPIN_TOL = 1.0e-4;
    /**
     * ★★★ §573：<b>无量纲</b>自旋收敛判据 = 年际差 / 年振幅。
     *
     * <p><b>为什么必须有无量纲判据</b>：强季风气候的土壤桶是【极限环】不是不动点 ——
     * 它有巨大的季节循环，年际差永远到不了 {@link #SPIN_TOL} 那个绝对值。
     * 实测（P905）：亚洲在 {@code MAX_YEARS=60} 撞顶，resid = 1.06e-1，
     * 换算成水量是 0.016 m × 1.06e-1 ≈ 1.7 mm/yr 的年际差 —— 物理上早已可忽略。
     *
     * <p>⚠ 这是<b>数值</b>判据、<b>不是物理常数</b>（同 {@code BLQ_SMOOTH_K} 的先例）。
     * 取 1e-2 = 年际差小于年振幅的 1%。
     */
    public static double SPIN_TOL_REL = 1.0e-2;
    /** 自旋初值（相对 W_FC）。 */
    public static double W_INIT_FRAC = 0.5;

    /** 诊断。 */
    public static long spinupCount = 0, evalCount = 0, SPINUP_NANOS = 0;
    /**
     * ★★★★★ §7525：<b>spinup 收敛统计</b>（供探针量 NTHETA 等离散化参数的影响）。
     *
     * <p>为什么要它：{@code NTHETA}（一年离散成多少个 theta）是**已验证过的**参数
     * （{@code :333} 逐字「双半球 144 点，NTHETA=24：收敛 123/144 -> 144/144」），
     * 而它**直接决定 spinup 的成本**（每个 theta 一次 {@code skinTempLand} = 60 次气柱辐射）。
     * 要判断「能否降 NTHETA」，**必须能测收敛率**，否则只能靠猜。
     *
     * <p>口径：{@code SPINUP_TOTAL} 计总次数；{@code SPINUP_NOT_CONVERGED} 计
     * 「跑满 {@code MAX_YEARS} 仍不满足 {@code SPIN_TOL/SPIN_TOL_REL}」的次数。
     * {@code SPINUP_YEARS_SUM} 是收敛年限之和（用于看平均年限）。
     */
    public static long SPINUP_TOTAL = 0, SPINUP_NOT_CONVERGED = 0, SPINUP_YEARS_SUM = 0;

    /** 复位收敛统计（探针用）。 */
    public static void resetSpinupStats() { SPINUP_TOTAL = 0; SPINUP_NOT_CONVERGED = 0; SPINUP_YEARS_SUM = 0; }
    /** §466：自旋返回的年均植被盖度 V̄（SOIL_MOISTURE_ON=false 时恒为 1.0）。 */
    public static double lastV = 1.0;
    /** §466：两 pass 之间 V̄ 的变化量（<0 = 只有一遍）。这是【准静态一拍滞后】的度量。 */
    public static double lastVResid = -1.0;
    /** §466：pass 1 实际被用到的次数（= rsTot 真的被 V 改过的次数）。 */
    public static long refreshUsed = 0;
    /** §467：每个 pass 的 V̄ 序列（诊断双稳 vs 唯一不动点）。 */
    public static final double[] V_HIST = new double[12];
    public static int vHistN = 0;
    public static double lastSpinYears = -1, lastSpinResid = -1;
    /** 诊断：最近一次自旋的【归一化】残差 = 年际差 / 年振幅（无量纲）。 */
    public static double lastSpinRelResid = -1;

    /**
     * ★★★★★ §7567（2026-09-27）：**【径流不再丢弃】** —— 最近一次求解里，桶循环中被
     * {@code if (cur > 1.0) cur = 1.0;} 截掉的那部分之和，单位是 {@link #W_FC} 的分数（每年）。
     *
     * <h3>为什么它必须存在</h3>
     * <p>桶模型的收支是 {@code W' = P − E − R}（类头逐字），而实现里 {@code R} 只被【截断】——
     * 那部分水【永久消失】。对整个水循环而言，那是一条【单向的断头路】。
     *
     * <h3>它同时是【河道的物理判据】</h3>
     * <p>河道 = 「坡面无法再吸收的水必须沿坡面流走」。而「无法吸收」的判据就是本量 {@code > 0}
     * —— 它是【产流的定义】，因此【零阈值】。且它随 {@code P} 与 {@code beta} 变，
     * 于是【湿的地方产流多 ⇒ 河网密】（用户要的纬度依赖）。
     *
     * <h3>为什么它是【纯加法】（零行为变化）</h3>
     * <p>本字段只【读取】{@code cur − 1.0} 并累加；{@code cur = 1.0} 的截断行为【逐字未改】。
     * 因此 {@code w[]}、{@code beta}、以及所有下游量【逐位不变】。
     */
    public static double runoffFrac = 0.0;

    /** Read-only ledger of the last bucket year for the calling thread, in mm. */
    public static final class BucketBudget {
        public double rain, evaporation, unmetEvaporation, overflow, lowerClip, storageChange;
        // Optional audit receives copies, never the active solver arrays.
        public boolean captureCoefficients;
        public double[] a,c,e1,e2;
        public double days,startFrac,endFrac;
        public java.util.function.Consumer<BucketBudget> onPass;
        public long seed;
        public int x,z,pass,years;
        public boolean stopped,lake;
        public double startMm,endMm,priorStartMm,maxCycleMm,relativeCycle;
    }
    private static final ThreadLocal<BucketBudget> BUCKET_TRACE = new ThreadLocal<>();
    public static void observeBucket(BucketBudget trace) {
        if (trace == null) BUCKET_TRACE.remove(); else BUCKET_TRACE.set(trace);
    }

    private static final int MEMO_MAX = 1_000_000;
    /** (x,z) -> W(θ) 的 NTHETA 个采样（相对 W_FC）。 */
    private static final ThreadLocal<HashMap<Long, double[]>> MEMO =
            ThreadLocal.withInitial(HashMap::new);
    // One entry per cell context: actual saturation overflow differs from P-E by storage.
    private static final class AnnualWater {
        final long seed;
        final int cell, gradStep;
        final double net, overflow;
        AnnualWater(long seed, int cell, int gradStep, double net, double overflow) {
            this.seed = seed; this.cell = cell; this.gradStep = gradStep;
            this.net = net; this.overflow = overflow;
        }
    }
    private static final ThreadLocal<HashMap<Long, AnnualWater>> RUNOFF =
            ThreadLocal.withInitial(HashMap::new);
    /** 自旋中标志：切断「解 W -> 调 mmPerDay -> 又要 beta -> 再解 W」的递归。 */
    private static final ThreadLocal<Boolean> IN_SPINUP = ThreadLocal.withInitial(() -> Boolean.FALSE);
    /**
     * ★★★★★ 2026-10-12（待裁决/343）：**湖面标志** —— 让 {@code spinup} 对湖泊使用
     * <b>水面</b>的反照率与拖曳系数，而不是陆面的。
     *
     * <p><b>缺陷</b>（用户指出的）：{@code lakeEvapMmPerDay} 复用陆地的 {@code spinup}，而后者用
     * <pre>
     *   chv      = Radiation.bulkCoeff(k, sp)                       // k = 大陆度
     *   absSolar = Radiation.absSolarSurface(lat, dec,
     *                  Radiation.albedo(k &gt; 0.5, tQ))               // k&gt;0.5 ⟹ 陆地；tQ 见 §C（2026-10-19）
     * </pre>
     * 而湖在内陆 ⟹ {@code k ≈ 1} ⟹ 湖面被当作<b>陆地</b>：
     * <pre>
     *   反照率：用 ALB_LAND = 0.20   ，而水面应为 ALB_SEA = 0.06（★ 差 3.3 倍）
     *   拖曳  ：用 CD_LND   = 3.0e-3 ，而水面应为 CD_OCN  = 1.3e-3（★ 差 2.3 倍）
     * </pre>
     *
     * <p><b>两个错误方向相反</b>（反照率高 ⟹ 吸收太阳少 ⟹ E 偏小 ⟹ 湖偏大；
     * 拖曳大 ⟹ 交换强 ⟹ E 偏大 ⟹ 湖偏小）⟹ <b>必须实测净效应</b>，不能拍脑袋。
     *
     * <p><b>为什么用这两个常量</b>：湖<b>就是</b>水面 ⟹ 仓内已有的水面常量
     * {@code ALB_SEA} / {@code CD_OCN} 正是其语义 ⟹ ★ <b>零新参数</b>。
     *
     * <p>★ 回滚：置 {@code false} ⟹ 逐位回到「湖按陆面处理」。
     */
    public static volatile boolean LAKE_WATER_SURFACE = true;
    /** 湖面标志（仅 {@link #lakeEvapMmPerDay} 期间为 true）。 */
    private static final ThreadLocal<Boolean> LAKE_SURFACE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static boolean isSpinningUp() { return IN_SPINUP.get(); }

    public static void clearMemo() { MEMO.get().clear(); RUNOFF.get().clear(); }

    /** ★ 2026-11-05：只清径流缓存（provider 装/卸时大气变了，缓存必须失效）。 */
    public static void clearRunoff() { RUNOFF.get().clear(); }

    /** ★ 2026-11-05：A/B 开关（-Deoh.runoffmemo=false 关掉解内缓存），默认开。 */
    public static boolean RUNOFF_MEMO = Boolean.parseBoolean(System.getProperty("eoh.runoffmemo", "true"));
    public static int memoSize() { return MEMO.get().size(); }

    private static long key(int x, int z) { return ((long) x << 32) | (z & 0xFFFFFFFFL); }

    /**
     * ⚠⚠ **§440：清空 beta 记忆。**
     *
     * <p><b>为什么必须有</b>：`MEMO` 原来只按 `(x, z)` 作键，且**没有任何失效入口**。
     * 我第一版把 `RS_SURF` 接进 `spinup` 后，A/B（P653）在 r_s = 0/50/100/200/400 上给出**完全相同**的
     * beta 与 P —— 因为第一次自旋的结果被无条件复用了。**这正是 D58 那条教训的又一次重演**
     * （「改了结果就必须让缓存失效」），而且这次是**我自己**犯的。
     */
    public static void invalidate() { MEMO.get().clear(); RUNOFF.get().clear(); }

    /**
     * ★ 2026-10-17（地质子系统，消费者 A 的接线第一步）：**逐点质地覆盖**。
     *
     * <p>由调用方在自旋前设置；<b>{@code null} = 不启用</b> ⟹ 行为与接线前<b>逐位相同</b>。
     * 机制照搬本仓已有的 {@code PrecipField.BETA_OVERRIDE} ThreadLocal 模式。
     *
     * <p>⚠ 为什么要它：{@code Radiation.WK_OVER_WFC} 是 {@code static final}（0.75），
     * 而 IFS 的质地类给的是 θcap/θpwp ⟹ 用<b>比值 θpwp/θcap</b> 得到逐点 wk，
     * <b>不动那个编译期常量</b>（改动面最小）。
     *
     * <p>⚠ 目前<b>还没有任何调用方设置它</b>（setter 需要自旋时的 (x,z)），
     * ⟹ 生产读数不变。
     */
    public static final ThreadLocal<com.EyeOfHarmonyBuffer.sim.litho.GeologyField.TextureClass> TEXTURE_OVERRIDE =
            new ThreadLocal<>();

    /** beta = min(1, W / (WK_OVER_WFC * W_FC))（Manabe eq.20）。W 与返回均为相对 W_FC 的分数。 */
    public static double betaOfFrac(double wFrac) {
        // ★ 逐点质地覆盖（null = 关闭 ⟹ 与接线前逐位相同）
        com.EyeOfHarmonyBuffer.sim.litho.GeologyField.TextureClass tex = TEXTURE_OVERRIDE.get();
        double wk = (tex == null) ? Radiation.WK_OVER_WFC
                                  : (com.EyeOfHarmonyBuffer.sim.litho.GeologyField.thetaPwp(tex)
                                     / com.EyeOfHarmonyBuffer.sim.litho.GeologyField.thetaCap(tex));
        if (wk <= 0) return 1.0;
        double b = wFrac / wk;
        return b < 0.0 ? 0.0 : (b > 1.0 ? 1.0 : b);
    }

    /** 近地面有效相对湿度：局地蒸发（beta 权重）+ 平流（1-beta 权重）。 */
    public static double rhEff(double beta) {
        return PrecipField.RH_SEA * beta + RH_DRY * (1.0 - beta);
    }

    /**
     * beta 与大陆度连续混合：海洋（kappa=0）恒 beta=1，深海内陆（kappa=1）取桶值。
     *
     * 为什么必须有：Manabe 桶是【陆地】参数化。第一版把 beta 用到海洋点上，
     * 实测北太平洋 beta=0.000（本该 1）—— 因为海洋上 E_p 大、P 小，桶自己把自己抽干了。
     * 用模型已有的惯用写法（与 annualSeaLevelTemp 的 (1-k)*sstAnom 同构），零新常数。
     */
    public static double blend(double betaBucket, double kappa) {
        double k = Atmosphere.clamp01(kappa);
        return 1.0 - k * (1.0 - betaBucket);
    }

    /**
     * 解一列的周期稳态 {@code W(θ)}（返回相对 W_FC 的分数，长度 NTHETA）。
     *
     * <p>做法：按 theta 等距步进一年，重复多年直到 W 的年周期重复。
     * 每一步都用【当前 W】给出的 beta 去算 P 与 E ⇒ 记忆天然破环。
     */
    /** Annual local bucket overflow (kg/m²/s), not a routed freshwater delivery. */
    public static double runoffKgM2SAt(int x, int z, long seed, int cell, int gradStep) {
        if (!com.EyeOfHarmonyBuffer.sim.litho.PlateField.isLandWithCell(x, z, seed, cell)) {
            return 0.0;
        }
        // ★ 2026-11-05（性能，逐位不变）：**SST_PROVIDER 未装**的时间窗 = 一次海洋解内部，
        //   此时大气状态不动，而 spinup 内部自己扫一整年 theta（结果不含调用者的 theta）⟹
        //   同一 (x,z) 重复 spinup 是纯浪费。JFR 实测 spinup 占 **18.96%** 的样本。
        //   缓存只在“provider 未装”窗口内命中；OceanField.install/uninstall 会清空它。
        // ★ 2026-11-05（性能，第二次）：只取一次 ThreadLocal。
        //   JFR 复采发现 `ThreadLocalMap.getEntryAfterMiss` 占 **8.18%** —— 那是本方法
        //   每次调用都 `RUNOFF.get()`（命中路径两次、未命中路径三次）导致的探针链。
        //   把哈希表引用取到局部变量复用 ⟹ 同一张表、同一个值，逐位不变。
        HashMap<Long, AnnualWater> runoffMap = RUNOFF.get();
        AnnualWater result = runoffMap.get(key(x, z));
        if (!RUNOFF_MEMO || Atmosphere.SST_PROVIDER != null || result == null
                || result.seed != seed || result.cell != cell || result.gradStep != gradStep) {
            spinup(x, z, seed, cell, gradStep);
            result = runoffMap.get(key(x, z));
        }
        return result.overflow / (WorldContract.DAYS_PER_YEAR * 86400.0);
    }

    /** Net P minus water-limited evaporation, including the annual storage change (mm). */
    public static double netAnnualMm(int x, int z, long seed, int cell, int gradStep) {
        spinup(x, z, seed, cell, gradStep);
        return RUNOFF.get().get(key(x, z)).net;
    }

    private static double[] spinup(int x, int z, long seed, int cell, int gradStep) {
        int N = NTHETA;
        BucketBudget trace = BUCKET_TRACE.get();
        double finalNet = 0, finalOverflow = 0;
        // ---------- 第一步：每季一次性预计算，之后全是代数 ----------
        // 关键：P 与 E_p 都对 rhEff(beta) 【仿射】，而 A / e1 / e2 与 beta 无关：
        //   P   = EPS_C*rho*qSat(tQ)*depl/rho_w * wEff * rhEff  ==  A  * rhEff
        //   E_p = chv*(qSat(ts) - rhEff*qSat(ta)*depl)/rho_w    ==  e1 - e2*rhEff
        // => 每列只需 N 次昂贵求值（windAt/kappaMemo），自旋的年循环是纯标量代数。
        //    （第一版每季都重跑 mmPerDay，18.1 ms/列且 6 年都收不敛 —— 那是白花的。）
        double[] A = new double[N], e1 = new double[N], e2 = new double[N];
        // ★ §7216：与 rhEff 【无关】的那部分降水（目前只有涡动 MFC）—— 必须是**加性常数**，
        //   不能并入 A。理由见 MFC_IN_BUCKET 的 javadoc：「并入 A」等于假设它 ∝ rhEff，
        //   而 §7216 实测它【不】随 beta 变（P995：50-65 带 q +43.7% 而 P 只 +1.3%）。
        double[] C = new double[N];
        double lat = WorldContract.latOf(z);
        double k = Atmosphere.kappaMemo(x, z, seed, cell);
        // ★ 2026-10-19（选项 C）：海拔只算一次（与 theta 无关）。口径见 PrecipField.PRECIP_USE_SURFACE_T。
        final double elev = PlateField.elevationWithCell(x, z, seed, cell);
        double depl = 1.0;                       // 由 upwindElev 给出，见下
        double hUp = 0.0;
        // ★ §466：pass 循环。Vegetation 关闭（或 RS_BARE=0）时 passes=1 且 rsTot==RS_SURF
        //   ⇒ 下面每一句算式都与接线前【逐位相同】。
        //   为什么是 pass 而不是迭代：§464 实测一次桶自旋 4.378 ms/点，迭代会被性能否证；
        //   这里 pass=1 只多算一次 A/e1/e2 块（evalCount +N），spinupCount【不变】。
        // ★★★ 2026-10-18（地质 Phase 1）：质地 -> IFS rsoil 的**设计已定**，实现暂缓（见下）。
        //   IFS 原文（Cy47r3 Part IV §8.2.3 印刷页 139，式 8.15-8.17）：
        //     rsoil = rsoil_min * f2b(fliq*theta1)，1/f2b = (theta1-theta_min)/(theta_cap-theta_min)
        //     theta_min = veg*theta_pwp + (1-veg)*theta_res
        //   代数等价式：rsoil = rsoil_min*(theta_cap-theta_min)/(fliq*theta1-theta_min)
        //   theta_cap/theta_min：IFS Table 8.9（印刷页 153）；fliq=1（本仓无冻土）
        //   ⚠ 文档【无 clamp】（取证 Q4 NOT FOUND）：theta1→theta_min+ 时 rsoil→∞ ⟹ 需数值护栏（非物理参数）
        //   ✗ 为什么暂缓实现：theta1 必须用【桶的实际含水量 w[kk]】，而它只在 pass 循环内可得；
        //     在循环外只能用占位值（那会是个假实现）。正确的落点是把 rsoil 的更新移进 pass 循环
        //     （与 :488 的 rsTot 更新同处），并先出数确认量级与性能，再谈默认关的开关。
        double rsTot = RS_SURF;
        int passes = 1;
        if (Vegetation.VEGETATION_ON && Vegetation.RS_BARE > 0.0) passes = 1 + Math.max(0, Vegetation.RS_PASS);
        double[] w = null;
        double resid = Double.NaN;
        int years = 0;
        double vBarFirst = -1.0, vBar = 1.0;
        for (int pass = 0; pass < passes; pass++) {
        for (int kk = 0; kk < N; kk++) {
            double theta = 2.0 * Math.PI * kk / (double) N;
            double[] u = Atmosphere.windAt(x, z, seed, cell, theta, gradStep);
            double sp = Math.hypot(u[0], u[1]);
            hUp = PrecipField.upwindElev(x, z, seed, cell, u[0], u[1]);
            depl = PrecipField.depletion(hUp, k);
            double tSl = Atmosphere.annualSeaLevelTemp(lat, k, 0.0)
                       + Atmosphere.seasonalAnomaly(lat, k, theta);
            // ★ 2026-10-19（选项 C）：与 mmPerDay 用**同一个开关**。spinup 的 tSl 用 sstAnom=0
            //   （刻意的气候自旋口径）⟹ 这里只减海拔递减，等价于「sstAnom=0 的 surfaceTemp」，
            //   不把 SST 异常偷带进桶的自旋。OFF 时 tQ == tSl（逐位不变）。
            double tQ = PrecipField.PRECIP_USE_SURFACE_T
                      ? tSl - Atmosphere.GAMMA * Math.max(0.0, elev) * k
                      : tSl;
            double divU = diverge(x, z, seed, cell, theta, gradStep);
            double wEff = PrecipField.wEff(lat, theta, divU);
            double qsTQ = PrecipField.qSat(tQ);           // ★ 2026-10-19：tQ（含海拔递减）
            // ★★★★★ 待裁决/343：湖面用【水面】拖曳（CD_OCN），而不是陆面（CD_LND）。
            final boolean waterSurf = LAKE_WATER_SURFACE && LAKE_SURFACE.get();
            double chv = Radiation.bulkCoeff(waterSurf ? 0.0 : k, sp);
            // ★ E_p 必须在【解出的皮温】上求值 —— 那才是能量限制（Radiation 原文如此）。
            //   第一版直接用 tSl，等于只有空气动力学需求、没有能量上限 => E_p 偏大
            //   => 桶把陆地全抽干（实测亚洲 beta=0.113，解析式 0.2A/(Ep-0.6A)=0.103 吻合）。
            //   E_p 取 beta=1（潜在表面）=> 与 beta 无关 => 下面的仿射分解仍然成立。
            double qa1 = PrecipField.RH_SEA * qsTQ * depl;
            double dec = Atmosphere.subsolarLat(theta);
            // ★★★★★ 待裁决/343：湖面反照率用 ALB_SEA（水面），而不是 ALB_LAND（陆面）。
            double absSolar = Radiation.absSolarSurface(lat, dec,
                    // ★ 2026-10-15：带纬度（海冰/雪反照率需要 ✓）；开关关时逐位不变 ✓
                    waterSurf ? Radiation.ALB_SEA : Atmosphere.surfaceAlbedo((int) x, (int) z, k > 0.5, tQ, lat));   // §7353 单源
            // §440：Monteith 表面阻力 —— chv -> chv/(1+chv*r_s)。RS_SURF = 0 时 chvE == chv（逐位不变）。
            // §466：状态依赖的裸地阻力 —— rsTot = RS_SURF + RS_BARE*(1-V̄)，V̄ 由【上一 pass】给出。
            // ★★★ 2026-10-18 地质 Phase 1：把质地接进 IFS 的 rsoil（表面阻力），不是 Manabe 分母。
            //   IFS Cy47r3 Part IV §8.2.3 印刷页 139 式 8.15-8.17；θcap/θmin 取 Table 8.9 印刷页 153。
            //   数值已先出数：θ1=0.2~0.6 时 rsoil 落在 17~200 s/m（物理量级）。
            //   ⚠ 文档无 clamp（取证 Q4 NOT FOUND）⟹ θ1 夹到 θmin+EPS：此时 chvE->0（干土不蒸发），
            //     这是「无自由参数的物理边界」，不是标定值；EPS 仅防除零（非物理参数）。
            if (RS_IFS_ON) {
                double wBar = 0.0;
                for (int kq = 0; kq < N; kq++) wBar += w[kq];
                wBar /= N;
                double th1 = betaOfFrac(wBar);
                com.EyeOfHarmonyBuffer.sim.litho.GeologyField.TextureClass tc =
                        com.EyeOfHarmonyBuffer.sim.litho.GeologyField.textureClassAt(x, z, seed, cell);
                double tcCap = com.EyeOfHarmonyBuffer.sim.litho.GeologyField.thetaCap(tc);
                double tcPwp = com.EyeOfHarmonyBuffer.sim.litho.GeologyField.thetaPwp(tc);
                double tcRes = com.EyeOfHarmonyBuffer.sim.litho.GeologyField.thetaRes(tc);
                double tcVeg = Vegetation.VEGETATION_ON ? 1.0 : 0.0;
                double tcMin = tcVeg * tcPwp + (1.0 - tcVeg) * tcRes;
                double tcDen = Math.max(th1 - tcMin, IFS_TEX_EPS);
                rsTot += IFS_RSOIL_MIN * Math.max(0.0, tcCap - tcMin) / tcDen;
            }
            //   RS_BARE=0（默认）⇒ rsTot==RS_SURF ⇒ 逐位不变。
            double chvE = (rsTot > 0.0) ? chv / (1.0 + chv * rsTot) : chv;
            double tsPot = Radiation.skinTempLand(absSolar, tQ, qa1, chvE, 1.0);
            double qsTs = PrecipField.qSat(tsPot);
            A[kk]  = (wEff <= 0.0) ? 0.0
                   : PrecipField.EPS_C * Atmosphere.RHO_AIR * qsTQ * depl / PrecipField.RHO_WATER
                     * wEff * 86400.0 * 1000.0;       // mm/day per unit rhEff
            // ★ §7216（默认 OFF ⇒ 逐位不变）：把涡动 MFC 作为【加性常数】并入桶的强迫。
            //   ① 生产路径里 mfc 是在 BETA_OVERRIDE 被【还原之后】才调的（PrecipField:2414 还原、
            //      :2509 才调用）⇒ mfc 看到的是常数 RH_SEA ⇒ **mfc 与 beta 无关**（§7214 原话正确）。
            //   ② 所以正确形式是 P = A*rh + C，不是 (A+dA)*rh（§7215 曾按后者实现，被 P995 否证）。
            //   ③ 取 mfc 时仍显式清空 BETA_OVERRIDE —— 与生产调用点的状态【逐字对齐】，
            //      不依赖「此刻恰好是 null」这个巧合。
            C[kk] = 0.0;
            if (MFC_IN_BUCKET) {
                Double savedBo = PrecipField.BETA_OVERRIDE.get();
                PrecipField.BETA_OVERRIDE.remove();
                double mfc = PrecipField.eddyMfc(lat, theta);
                if (savedBo != null) PrecipField.BETA_OVERRIDE.set(savedBo);
                if (mfc > 0.0) {                       // 生产同样只取辐合侧（PrecipField:2510）
                    C[kk] = mfc * depl * PrecipField.depletionCol(hUp, k)
                          / PrecipField.RHO_WATER * 86400.0 * 1000.0;
                }
            }
            e1[kk] = chvE * qsTs / PrecipField.RHO_WATER * 86400.0 * 1000.0;
            e2[kk] = chvE * qsTQ * depl / PrecipField.RHO_WATER * 86400.0 * 1000.0;
            evalCount++;
        }
        // ---------- 第二步：自旋（纯代数） ----------
        w = new double[N];
        for (int kk = 0; kk < N; kk++) w[kk] = W_INIT_FRAC;
        double dtDays = WorldContract.DAYS_PER_YEAR / (double) N;
        double relResid = -1;
        boolean converged = false;
        int passStart=years;
        double previousStart=Double.NaN;
        for (; years < MAX_YEARS; years++) {
            double[] prev = w.clone();
            // ★ §7247：状态取【年末】而不是 w[0]。
            //   w[kk] 是在推进【之后】赋值的（见下方 w[kk] = cur），所以
            //   w[kk] 对应 theta = (kk+1)*dt：w[0] 是 theta=dt，而 w[N-1] 才是
            //   theta = N*dt = 2pi = 年末 = 下一年年初。原先取 w[0] 等于让「年推进」
            //   退化成【单步】（只用 A[0]/e1[0]/e2[0]，步长 365.25/N = 15.21875 天），
            //   与本方法 javadoc「按 theta 等距步进一年」直接矛盾，且 MAX_YEARS 名义 60 年
            //   实际只推进了 60 步。
            //   实测（P1023/P1024，双半球 144 点，NTHETA=24）：收敛 123/144 -> 144/144；
            //   收敛解对 MAX_YEARS in {20,60,240} 逐位不敏感；与 F^24 二分根一致到 5.5e-12。
            double cur = w[N - 1];
            double runYear = 0.0;                                  // ★ §7567 本年累积的饱和产流
            double netYear = 0.0;                                  // 年净水量 P-E，mm/year
            double rain = 0, evaporation = 0, unmet = 0, start = cur;
            if (trace != null) {
                trace.startFrac=start;
                trace.priorStartMm=previousStart*W_FC; trace.startMm=start*W_FC;
                previousStart=start;
            }
            for (int kk = 0; kk < N; kk++) {
                double beta = betaOfFrac(cur);
                double rh = PrecipField.RH_SEA * beta + RH_DRY * (1.0 - beta);
                double pMm = A[kk] * rh + C[kk];
                double epMm = Math.max(0.0, e1[kk] - e2[kk] * rh);
                // Integrate water amounts, not rates. Evaporation can spend only the
                // initial store plus precipitation in this step; unmet demand is not a flux.
                double supplied = pMm * dtDays;
                double available = cur * W_FC + supplied;
                double demand = beta * epMm * dtDays;
                if (!(available >= 0.0 && Double.isFinite(available) && demand >= 0.0 && Double.isFinite(demand)))
                    throw new IllegalStateException("invalid soil water budget at " + x + "," + z);
                double actual = Math.min(demand, available);
                netYear += supplied - actual;
                cur = (available - actual) / W_FC;
                if (trace != null) {
                    rain += supplied;
                    evaporation += actual;
                    unmet += demand - actual;
                }
                if (cur > 1.0) { runYear += cur - 1.0; cur = 1.0; }
                w[kk] = cur;
            }
            // ★ 收敛判据看【整年】的最大变化，不是只看 theta=0（第一版只看 w[0]，会假收敛）
            resid = 0;
            double wMax = -1.0e30, wMin = 1.0e30;
            for (int kk = 0; kk < N; kk++) {
                resid = Math.max(resid, Math.abs(w[kk] - prev[kk]));
                if (w[kk] > wMax) wMax = w[kk];
                if (w[kk] < wMin) wMin = w[kk];
            }
            runoffFrac = runYear;                                  // ★ §7567 保留最后一年的（= 收敛后的）
            if (trace != null) {
                trace.rain = rain; trace.evaporation = evaporation;
                trace.unmetEvaporation = unmet;
                trace.overflow = runYear * W_FC; trace.lowerClip = 0;
                trace.storageChange = (cur - start) * W_FC;
                trace.endMm=cur*W_FC;
                trace.endFrac=cur;
            }
            finalNet = netYear;
            finalOverflow = runYear * W_FC;
            // ★★★ §573：改用【无量纲】判据。强季风气候是极限环 ⇒ 绝对残差永不收敛。
            //   振幅退化（恒定桶）时 relResid 回落到 resid 本身 ⇒ 与旧行为一致。
            double amp = wMax - wMin;
            relResid = (amp > 1.0e-6) ? (resid / amp) : resid;
            if (resid < SPIN_TOL || relResid < SPIN_TOL_REL) { years++; converged = true; break; }
        }
        // ★ §7525：记收敛统计（供探针量 NTHETA 等离散化参数的影响）
        SPINUP_TOTAL++;
        SPINUP_YEARS_SUM += years;
        if (!converged) SPINUP_NOT_CONVERGED++;
        if (trace != null) {
            trace.seed=seed; trace.x=x; trace.z=z; trace.pass=pass; trace.years=years-passStart;
            trace.stopped=converged; trace.lake=LAKE_SURFACE.get();
            trace.maxCycleMm=resid*W_FC; trace.relativeCycle=relResid;
            if (trace.captureCoefficients) {
                trace.a=A.clone(); trace.c=C.clone(); trace.e1=e1.clone(); trace.e2=e2.clone();
                trace.days=dtDays;
            }
            if (trace.onPass!=null) trace.onPass.accept(trace);
        }
        // ★ §466：用【收敛后的状态】算 V —— 输入 P 就用年循环里已经算出来的那个量（§465）。
        //   零额外自旋：这里只是把 A[kk]*rh 与闭式解再走一遍（纯标量）。
        if (Vegetation.VEGETATION_ON) {
            double sv = 0;
            for (int kk = 0; kk < N; kk++) {
                double beta = betaOfFrac(w[kk]);
                double rh = PrecipField.RH_SEA * beta + RH_DRY * (1.0 - beta);
                sv += Vegetation.vStarClosed(A[kk] * rh);
            }
            vBar = sv / N;
            if (vBarFirst < 0.0) vBarFirst = vBar;
            if (pass < V_HIST.length) V_HIST[pass] = vBar;
            if (pass + 1 > vHistN) vHistN = pass + 1;
            if (pass < passes - 1) {
                rsTot = RS_SURF + Vegetation.RS_BARE * (1.0 - vBar);
                refreshUsed++;
            }
        }
        lastSpinYears = years;
        lastSpinResid = resid;
        lastSpinRelResid = relResid;
        }   // end pass（§466）
        // A lake evaporation query must never replace a soil bucket at the same coordinate.
        if (!LAKE_SURFACE.get()) {
            RUNOFF.get().put(key(x, z), new AnnualWater(seed, cell, gradStep, finalNet, finalOverflow));
        }
        lastV = vBar;
        lastVResid = (vBarFirst < 0.0) ? -1.0 : Math.abs(vBar - vBarFirst);
        // ★★★★★★★★ 2026-10-11（待裁决/304 §三，V2）：把【水面潜在蒸发的年均值】一并带出去。
        //   为什么是 e1：e1[kk] = chvE*qSat(tsPot)/rho_w*86400*1000，而
        //   tsPot = Radiation.skinTempLand(absSolar, tQ, qa1, chvE, 1.0) 是【潜在水面】的皮温
        //   ⟹ e1 就是「水面潜在蒸发 mm/day」，且与 beta 无关（仿射分解的前提）。
        //   ⚠ 为什么不用 surfaceTempK 现搭一套：那会撞上「同名不同口径」——
        //     surfaceTempK 含海拔直减、而 qa 由海平面等效温度算出 ⟹ qSat(ts)-qa 常为负 ⟹ E_p=0
        //     （2026-10-11 实测：p50 = 165 mm/yr、10% 的点恰为 0，明显偏低）。
        //   ✅ 2026-10-19（选项 C）：qa1 与 tsPot **两侧同时**换成 tQ（含海拔递减）⟹ 口径重新配对，
        //     上面那条「一冷一暖」的失配不再发生；OFF 时 tQ == tSl，逐位回到历史。
        //   存放：w[NTHETA]（数组尾多一格）⟹ 不动物理、不动插值（插值只用 [0, NTHETA)）。
        //   ★★ 但它【不是蒸发本身】：桶里的实际蒸发是 epMm = e1 - e2*rh（SoilMoisture:376）。
        //      e1 只是【饱和项】。2026-10-11 实测：只用 e1 会得到 E p50 = 7851 mm/yr（偏高 4~8 倍）。
        //      水面 = beta 1 ⟹ rh = RH_SEA（rhEff(1) = RH_SEA）⟹ 正确形式：
        //          E_water(mm/day) = e1 - RH_SEA * e2
        double eBar = 0.0;
        for (int kk = 0; kk < N; kk++) eBar += Math.max(0.0, e1[kk] - PrecipField.RH_SEA * e2[kk]);
        double[] out = new double[N + 1];
        System.arraycopy(w, 0, out, 0, N);
        out[N] = eBar / N;
        return out;
    }

    /**
     * ★★★★★★★★ <b>水面潜在蒸发的【年均值】（mm/day）</b> —— 取自土壤桶自旋里的 {@code e1}。
     *
     * <p>这是「湖面年蒸发」的正确口径：{@code e1[kk] = chvE*qSat(tsPot)/rho_w*86400*1000}，
     * 其中 {@code tsPot = Radiation.skinTempLand(absSolar, tQ, qa1, chvE, 1.0)} 是
     * <b>能量平衡解出的【潜在水面】皮温</b>（{@code SoilMoisture:327}）。
     *
     * <p>年蒸发（mm/yr）= 本值 x 365.25。配套：{@code SimClimate.annualPrecipMmPerYear}。
     * <p><b>为什么必须用它而不是自己搭</b>：见 {@code spinup} 返回处的注释（同名不同口径）。
     */
    public static double lakeEvapMmPerDay(int x, int z, long seed, int cell, int gradStep) {
        if (!SOIL_MOISTURE_ON) return Double.NaN;
        HashMap<Long, double[]> m = MEMO.get();
        // ★★★★★ 待裁决/343：memo 的 key 必须含【所有影响结果的输入】。
        //   原 key 只有 坐标 ^ RS_SURF ⟹ 改 LAKE_WATER_SURFACE 不会失效 ⟹
        //   实测（LakeSurf）：开/关两组读数【完全相同】（湖 5380 / 湿地 33342）—— 就是被它挡住的。
        //   ⚠ 注意 :541 的 betaAt（陆地桶）【不】加这一项 —— 它不走湖面分支。
        long kk = key(x, z) ^ (Double.doubleToLongBits(RS_SURF) * 0x9E3779B97F4A7C15L)
                ^ (LAKE_WATER_SURFACE ? 0x5A5A5A5A5A5A5A5AL : 0L);
        if (m.size() > MEMO_MAX) m.clear();
        double[] w = m.get(kk);
        if (w == null) {
            IN_SPINUP.set(Boolean.TRUE);
        // ★ 2026-10-17 消费者 A：默认关（GEOLOGY_ON=false）⟹ 不设置 ⟹ 逐位不变
        if (com.EyeOfHarmonyBuffer.sim.litho.GeologyField.GEOLOGY_ON) {
            TEXTURE_OVERRIDE.set(com.EyeOfHarmonyBuffer.sim.litho.GeologyField.textureClassAt(x, z, seed, cell));
        }
            LAKE_SURFACE.set(Boolean.TRUE);   // ★ 待裁决/343：湖面 = 水面
            try { w = spinup(x, z, seed, cell, gradStep); }
            finally { TEXTURE_OVERRIDE.remove(); IN_SPINUP.set(Boolean.FALSE); LAKE_SURFACE.set(Boolean.FALSE); }
            m.put(kk, w); }
        return w[NTHETA];
    }

    /** 与 {@code PrecipField.mmPerDay} 同源的散度（中央差分，步长同 UPWIND 口径）。
     *  ★ §7303：【外层】步长跟 `PrecipField.DIV_OUTER_STEP`（默认 0 = 逐位不变）。 */
    private static double diverge(int x, int z, long seed, int cell, double theta, int gradStep) {
        int os = (PrecipField.DIV_OUTER_STEP > 0) ? PrecipField.DIV_OUTER_STEP : gradStep;
        double[] ux = Atmosphere.windAt(x + os, z, seed, cell, theta, gradStep);
        double[] uw = Atmosphere.windAt(x - os, z, seed, cell, theta, gradStep);
        double[] un = Atmosphere.windAt(x, z + os, seed, cell, theta, gradStep);
        double[] us = Atmosphere.windAt(x, z - os, seed, cell, theta, gradStep);
        return (ux[0] - uw[0]) / (2.0 * os) + (un[1] - us[1]) / (2.0 * os);
    }

    /**
     * 潜在蒸发 {@code E_p}（mm/day）—— 用**皮温 = 海平面等效温度**的空气动力学式
     * {@code E_p = rho*C_D(k)*|V|*(qSat(T_s) - q_a)/rho_w}。
     *
     * <p>注意：这里用解析式而**不是** {@code Radiation.skinTempLand} 的二分皮温 ——
     * 自旋里每列要算 NTHETA*年数 次，二分 60 次的代价不可接受；
     * 而 {@code SKIN_TEMP_FROM_ENERGY_BALANCE} 默认关时生产本来就用诊断温度。
     */
    static double potentialEvapMmDay(int x, int z, long seed, int cell, double theta, int gradStep) {
        double lat = WorldContract.latOf(z);
        double k = Atmosphere.kappaMemo(x, z, seed, cell);
        double qa = PrecipField.moisture(Atmosphere.annualSeaLevelTemp(lat, k, 0.0)
                    + Atmosphere.seasonalAnomaly(lat, k, theta), 0.0, k);
        double[] u = Atmosphere.windAt(x, z, seed, cell, theta, gradStep);
        double sp = Math.hypot(u[0], u[1]);
        double chv = Radiation.bulkCoeff(k, sp);
        double ts = Atmosphere.annualSeaLevelTemp(lat, k, 0.0) + Atmosphere.seasonalAnomaly(lat, k, theta);
        return Radiation.potentialEvapMmDay(ts, qa, chv);
    }

    /**
     * 逐点表面湿润度 {@code beta}。首次访问该列时解周期稳态并缓存。
     * <b>自旋中调用会直接返回 NaN</b>（调用方应当已经设好 BETA_OVERRIDE）。
     */
    public static double betaAt(int x, int z, long seed, int cell, double theta, int gradStep) {
        if (!SOIL_MOISTURE_ON || isSpinningUp()) return 1.0;
        HashMap<Long, double[]> m = MEMO.get();
        // §440：把 RS_SURF 折进键（RS_SURF = 0 时 doubleToLongBits(0.0) = 0 ⇒ 键与历史【逐位相同】）。
        long kk = key(x, z) ^ (Double.doubleToLongBits(RS_SURF) * 0x9E3779B97F4A7C15L);
        // ★ 2026-10-19（选项 C）：本开关改了 spinup 的温度链 ⇒ ON 时键必须不同，
        //   否则同 JVM 换开关会读到旧 β。OFF 时键与历史【逐位相同】。
        if (PrecipField.PRECIP_USE_SURFACE_T) kk ^= 0x7A160L;
        // ⚠ 2026-12-07 实测：对 soil memo 做"旁路"反而把差异从 1e-8 放大到 5.13 ——
        //   因为 betaAt 的记忆化**同时承担语义**：spinup 期间嵌套调用返回 1.0，
        //   旁路后每次调用都开一次 spinup 窗口 ⟹ 嵌套短路模式改变 ⟹ 物理改变。
        //   ⟹ 这个缓存不能"旁路"，只能"按状态指纹重建"或"整体重设计"。已回滚。
        if (m.size() > MEMO_MAX) m.clear();
        double[] w = m.get(kk);
        if (w == null) {
            long t0 = System.nanoTime();
            IN_SPINUP.set(Boolean.TRUE);
        // ★ 2026-10-17 消费者 A：默认关（GEOLOGY_ON=false）⟹ 不设置 ⟹ 逐位不变
        if (com.EyeOfHarmonyBuffer.sim.litho.GeologyField.GEOLOGY_ON) {
            TEXTURE_OVERRIDE.set(com.EyeOfHarmonyBuffer.sim.litho.GeologyField.textureClassAt(x, z, seed, cell));
        }
            try {
                w = spinup(x, z, seed, cell, gradStep);
            } finally {
                TEXTURE_OVERRIDE.remove();
                IN_SPINUP.set(Boolean.FALSE);
            }
            SPINUP_NANOS += System.nanoTime() - t0;
            spinupCount++;
            m.put(kk, w);
        }
        // 线性插值到连续 theta
        double ph = theta / (2.0 * Math.PI);
        ph -= Math.floor(ph);
        double f = ph * NTHETA;
        int i0 = (int) Math.floor(f);
        double t = f - i0;
        int i1 = (i0 + 1) % NTHETA;
        double wv = w[i0] * (1.0 - t) + w[i1] * t;
        return blend(betaOfFrac(wv), Atmosphere.kappaMemo(x, z, seed, cell));
    }
}
