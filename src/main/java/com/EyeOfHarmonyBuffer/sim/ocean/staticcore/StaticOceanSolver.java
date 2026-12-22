package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * F5 静态气候解流水线：LandV3 -> Stommel -> T/S 平流扩散 -> 结果。
 *
 * <p>★ 2026-11-02（甲：季节循环）：不再只解一个相位。按 {@link #SEASONAL_N} 个相位
 * 依次求稳态（热启动：保留上一季的 T/S/h），最后输出**年平均场**。
 * <p>★ 2026-11-02（KT + 多年）：h 由 Kraus–Turner 卷吸方程时间积分（见
 * {@code AdvectionDiffusionSolver}），不再用"B&lt;0 就 h=hLimit"的瞬时整柱对流；
 * 并按年循环至 {@link #SEASONAL_CONV_K} 收敛（{@link #SEASONAL_YEARS} 为上限）。
 *
 * <p>生产默认不调用；只生成一次，后续走缓存。
 */
public final class StaticOceanSolver {

    /**
     * 缓存换代：v4 季节循环；v5 稳态短波源 + 海冰；v6 KT 卷吸 + 多年循环 + 分层 KV；
     * v7 prognostic S/T + C 网格投影；v8（2026-11-03）域宽 2 圈 -> 1 圈（40,000 km）+ 旋度配对修正。
     */
    /**
     * 解算器版本 —— 折进缓存键与缓存文件名。
     *
     * <p>★ 2026-12-07（世界定义 v1 · v9 → v10）：
     * <ul>
     *   <li>生产网格改为 {@code fullCycle}（144×146×15，z 轴 == 世界 z，赤道接缝用 guard row）；</li>
     *   <li>{@code northSign} 改为取该行自己的 z ⟹ 下行支（{@code MAX_D<z<3·MAX_D}）的
     *       科氏方向与 Ekman 抽吸符号**反转**（实测旧写法 7/11 采样行是错的）。</li>
     * </ul>
     * 两者都改变解 ⟹ 必须让所有 v9 缓存失效。</p>
     */
    public static final int SOLVER_VERSION = 20;  // Correct barotropic grid spacing, RHS and velocity reconstruction.

    /**
     * 季节采样数：4 = 季（默认）；12 = 月。
     * <p>⚠ 2026-11-02 实测：12 月 + 3D 盐度 + 冰盐析会累积到 S=215 psu / MOC=1272 Sv；
     * 根因是"整柱对流 → 单季结冰 3 m → 盐析通量过大"。在修好这个链之前，默认用 4 季。
     */
    public static int SEASONAL_N = 4;

    // ------------------------------------------------------------------
    // T2 pure-function support (2026-12-07): M(x) must not leak global state
    // ------------------------------------------------------------------

    /**
     * Snapshot ALL mutable (non-final) static fields of this class.
     *
     * WHY reflection instead of a hand-written list: this class has 49 mutable statics.
     * A hand-written list misses one sooner or later -- that is exactly how SEASONAL_YEARS
     * leaked (M(x) sets it to 1 and never restores it, so every later production solve
     * silently runs 1 year while believing it runs 20). Reflection cannot miss.
     */
    public static Object[] snapshotStatics() {
        java.lang.reflect.Field[] fs = StaticOceanSolver.class.getDeclaredFields();
        java.util.ArrayList<Object> vals = new java.util.ArrayList<>();
        for (java.lang.reflect.Field f : fs) {
            int m = f.getModifiers();
            if (!java.lang.reflect.Modifier.isStatic(m) || java.lang.reflect.Modifier.isFinal(m)) continue;
            try { f.setAccessible(true); vals.add(f.get(null)); } catch (Throwable e) { vals.add(null); }
        }
        return vals.toArray();
    }

    /** Write a {@link #snapshotStatics()} snapshot back. Field order is the same by construction. */
    public static void restoreStatics(Object[] snap) {
        if (snap == null) return;
        java.lang.reflect.Field[] fs = StaticOceanSolver.class.getDeclaredFields();
        int i = 0;
        for (java.lang.reflect.Field f : fs) {
            int m = f.getModifiers();
            if (!java.lang.reflect.Modifier.isStatic(m) || java.lang.reflect.Modifier.isFinal(m)) continue;
            if (i >= snap.length) break;
            try { f.setAccessible(true); f.set(null, snap[i]); } catch (Throwable e) { /* never mask the primary exception */ }
            i++;
        }
    }

    /** Do two snapshots agree (arrays compared by value)? */
    public static boolean staticsEqual(Object[] a, Object[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (!java.util.Arrays.deepEquals(new Object[]{a[i]}, new Object[]{b[i]})) return false;
        }
        return true;
    }

    /**
     * ★ 2026-11-12（交接文档 §11.3 B1，用户批准）：收尾时把 {@code iceFraction} 与冰厚统一到年平口径。
     *
     * <p>问题：收尾循环把 {@code iceThickness} 换成年平均，但 {@code iceFraction} 停在最后一季
     * ⟹ 存出去的状态混两个时间口径，而世界（{@code Atmosphere.ICE_PROVIDER}）读的是 iceFraction。
     *
     * <p>实测（NICECAL，1 年、全湿格 6466）：只有 **2 格**不同 —— 冰厚普遍 > H_ICE_REF=0.5 m
     * ⟹ 分数早已饱和成 1，所以这是口径修复而不是改解。
     *
     * <p><b>默认 true</b>（用户 2026-11-12 批准改默认）；置 false 逐位回到旧口径。
     * 会改变世界输出 ⟹ 已折进 {@code solveFlagsHash()}（A3-⑤），旧缓存不会命中。
     */
    public static boolean ICE_FRACTION_FROM_MEAN = Boolean.parseBoolean(
            System.getProperty("eoh.icefrommean", "true"));
    /** Route B: annual iceFraction is an independent area mean; default off. */
    public static boolean ROUTE_B_AREA_ON = false;
    /**
     * ★ 2026-11-23（BZ）：**已删除 `PIC_FIRST`**。
     *
     * <p>原值 2，只在「run 的第一年第一季」生效（其余季用 {@link #PIC_WARM}=1）。
     * 实测后果：同一状态出发，**run 的第 2 年**与**新 run 第 1 年**差 **2.13 K** ——
     * 年映射因此不是状态的函数，平衡态求解（M(x)=x）无法建立。
     * 删掉特判后两次运行**逐位相同**（max|dT| = 0）。
     * <p>⚠ 这会改变全部气候结果（首季少一次 Picard）。
     */
    /** 之后每季的 Picard 次数（热启动）。 */
    public static int PIC_WARM = 1;

    /** 诊断（2026-12-06）：每季 T 稳态解的最终残差 [K/s] 与是否走了 fallback。只记录，不参与任何计算。 */
    public static final double[] LAST_T_RES = new double[64];
    public static final boolean[] LAST_T_FALLBACK = new boolean[64];
    public static int LAST_T_RES_N = 0;

    /**
     * 多年循环的最大年数。
     * <p>★ 2026-11-02 实测（seed 0，4 季/年，KT + 分层 KV + 冰）：
     * 跑 2 年会进入**雪球态**——T=270.65..287.29 K、冰盖 6636/7946（83.5%）、
     * 平均冰厚 22.45 m、h 均值 1008 m、MOC=359.9 Sv。
     * 机理：深层仍可整柱不稳定 → KT 的 ΔT 被 0.05 下限放大 → h 仍会跳到 hLimit；
     *      冰反照率正反馈再把整个海洋冻住。这是**真发现**，但默认不能跑成雪球。
     * ⟹ 默认 1 年；2+ 年作为诊断开关（SEASONAL_YEARS=2/3）。
     */
    /**
     * ★★★★★ 2026-11-23（平衡解改造）：多年循环的**安全上限**（不再是"跑满 N 年"）。
     *
     * <p>真正的停止由 {@link #SEASONAL_RMS_TOL} 决定：面积加权 RMS_T < 1e-3 K/年。
     * 实测从初值 0.375 K/年出发、比值 ≈0.90/年 ⟹ 约 **60 年**收敛；
     * 上限只是防止病态世界无限跑（150 年是 2.5 倍余量）。
     *
     * <p>历史：2026-11-20 曾把 20 当"上限"，但当时用的是**不会收敛的判据**
     * （逐点 maxDT 停在 1.8 K、全球热含量停在 1.4e-4）⟹ 每次都撞 20 年帽。
     */
    public static int SEASONAL_YEARS = 20;
    //
    // ★ 2026-11-23（CD 报告，重要）：判据已改成面积加权 RMS_T（见 SEASONAL_RMS_TOL），
    //   但实测它**到不了 1e-3**：RMS_T 从 0.375 降到 y=20 的 0.104 之后**回升并平台在 0.11**。
    //   ⟹ 这套模型**没有年映射的不动点**（年际变率下限约 0.11 K RMS），
    //   所以"迭代到判据"不成立，20 年仍是**临时**上限（与旧成本相同，不是回归）。
    //   下一步必须先定位这个 0.11 K 的年际振荡来源，再谈真正的稳态。

    /**
     * ★ 2026-11-17（B1）：深层稳态 —— 每年结束后，对 {@code zCenter >= DEEP_STEADY_Z0} 的层
     * 解【稳态平流-扩散】BVP（逐列），把解写回状态。**默认关；关时逐位不变**（不进
     * {@code solveFlagsHash}，因为开关只在 {@link #solve} 的年循环末尾执行，且 ON 时也会改解）。
     *
     * <p>方程（逐列、定常、无源）：{@code d/dz(w·T − K·dT/dz) = 0}，用模型自己的
     * {@code w}（迎风）与 {@code K = AdvectionDiffusionSolver.kvAt}，不引任何新常数。
     * 上边界取 z0 以上那一层的年均值（Dirichlet），海底零通量。
     *
     * <p>物理含义（必须知道）：零通量边界 + 无源 ⟹ 稳态通量恒为 0 ⟹
     * {@code w·T = K·dT/dz}，即"平流-扩散平衡"的指数剖面；若深层 w→0，解退化为**等温**
     * （温度 = 上边界值）。这不是 bug，是方程的解。
     *
     * <p>⛔ <b>2026-11-17 实测否决（交接文档 §25）：两条验收门都 FAIL，且错在前提而非实现。</b>
     * 单元测试（合成柱、w=0）给出等温解到 5.7e-14 ⟹ 求解器正确；但真实状态下
     * 等温值是 z0 以上那层（≈280.7 K），比时间步进的冷深层（274.8 K）**暖 5.9 K**，
     * 写回后反而让深层漂移从 0.027 放大到 <b>0.209 K/yr</b>，且 68% 的列矩阵病态被跳过。
     * ⟹ 本方法**保留为可复现该否定的仪器**，默认 false，不作为生产路径；
     * 根因见 §24（本模型没有深水形成）与 §25.5。
     */
    public static boolean DEEP_STEADY_ON = false;

    /**
     * ★ 2026-11-23（稳态改造，第 2 步）：**把深层稳态当【初值】做一次**，而不是每年补丁。
     *
     * <p>为什么：实测 ¤DEEP_STEADY_ON=true¤（每年结束后替换深层）会让第 2 年 ¤maxDT¤
     * 从 5.7 K 突跳到 **32.2 K**，而深层漂移只从 3.4%/年 提到 5%/年。硬替换的时机错了。
     *
     * <p>本开关在**进入年循环之前**调用一次 {@link #applyDeepSteady}：
     * 深层从一个定常解出发，之后由正常时间推进接管 ⟹ 不会有突跳。
     * 默认 **false**（不改变现有结果）；用探针打开验证后再决定是否翻默认。
     */
    public static boolean DEEP_STEADY_INIT_ON = false;

    /**
     * ★ 2026-11-23（平衡解改造，第 3 步的钩子）：**年映射实验用的初值**。
     *
     * <p>非 null 时 {@code solve} 在冷启动/父热启动之后用它覆盖 T,S —— 
     * 目的是验证「一年映射 M(x) 是不是状态的纯函数」。
     * 默认 null ⟹ 生产行为完全不变。
     */
    public static OceanState MAP_SEED = null;

    /**
     * 年映射实验：在 solve **开始时**清掉派生量缓存（土壤/植被/驻波/EBM/Hadley/...）。
     * 默认 false ⟹ 生产行为不变。A/B 两次对照必须**同时**打开或同时关闭。
     */
    public static boolean CLEAR_CACHES_AT_SOLVE_START = false;

    /** 年映射实验用的快照容器：每年【4 个季节走完、年度平均之前】存一份预后场全量拷贝。null = 不存。 */
    public static java.util.List<OceanState> MAP_CAPTURE = null;

    /** 年映射实验用的**逐季**快照（每个季节走完抓一份，用来二分定位分叉点）。null = 不存。 */
    public static java.util.List<OceanState> MAP_SEASON_CAPTURE = null;

    /**
     * 把 src 的**预后场**拷进 dst（年映射的状态向量）。
     *
     * <p>纳入：t / s / 冰厚 / 冰密集度 / 雪厚 / 混合层深 / eta / psi。
     * 其余（u,v,w,uF,vF,wF,冰速,应力）在模型里每季由 T,S 与冰**诊断**得到，不进状态向量。
     * 若实测证明还需要它们，再往这里加（下一轮就靠这个测试决定）。
     */
    public static void copyPrognostic(OceanState src, OceanState dst) {
        System.arraycopy(src.t, 0, dst.t, 0, src.t.length);
        System.arraycopy(src.s, 0, dst.s, 0, src.s.length);
        int n2 = Math.min(src.iceThickness.length, dst.iceThickness.length);
        System.arraycopy(src.iceThickness, 0, dst.iceThickness, 0, n2);
        System.arraycopy(src.iceFraction, 0, dst.iceFraction, 0, n2);
        System.arraycopy(src.snowThickness, 0, dst.snowThickness, 0, n2);
        System.arraycopy(src.iceFreshThickness, 0, dst.iceFreshThickness, 0, n2);
        System.arraycopy(src.mixedLayerDepth, 0, dst.mixedLayerDepth, 0, n2);
        System.arraycopy(src.wAtm, 0, dst.wAtm, 0, n2);   // ★ 2026-12-10（W-1）：W 是预报量，必须随状态走
        System.arraycopy(src.eta, 0, dst.eta, 0, n2);
        int np = Math.min(src.psi.length, dst.psi.length);
        System.arraycopy(src.psi, 0, dst.psi, 0, np);
        // ★ 2026-11-23（实测发现）：**冰的分布状态也必须进状态向量** ——
        //   第一版只拷 t,s,冰厚/密集度,MLD,eta,psi，一年映射仍不纯（max|diff|=150）。
        //   ITD/FSD 是逐类别数组，是冰的"记忆"，漏了它们映射必然不是函数。
        int idt = Math.min(src.itd.area.length, dst.itd.area.length);
        for (int c = 0; c < idt; c++) {
            System.arraycopy(src.itd.area[c], 0, dst.itd.area[c], 0, src.itd.area[c].length);
            System.arraycopy(src.itd.volume[c], 0, dst.itd.volume[c], 0, src.itd.volume[c].length);
            System.arraycopy(src.itd.snow[c], 0, dst.itd.snow[c], 0, src.itd.snow[c].length);
            System.arraycopy(src.itd.fresh[c], 0, dst.itd.fresh[c], 0, src.itd.fresh[c].length);
        }
        dst.itd.initialized = src.itd.initialized;
        int ifs = Math.min(src.fsd.area.length, dst.fsd.area.length);
        for (int c = 0; c < ifs; c++)
            System.arraycopy(src.fsd.area[c], 0, dst.fsd.area[c], 0, src.fsd.area[c].length);
        dst.fsd.initialized = src.fsd.initialized;
        // ★ 2026-11-23（补全）：**所有**逐格数组都拷 —— 尤其是混合层卷吸的历史项
        //   hTOld/hTNew（实测 MLD 差 150 m 就是它）以及 surfaceLayer / 冰速 / 应力。
        //   只拷"看起来重要"的字段是错的：状态的定义应当由【代码是否读它跨步】决定。
        int nn = Math.min(src.t.length, dst.t.length);
        System.arraycopy(src.u, 0, dst.u, 0, nn);
        System.arraycopy(src.v, 0, dst.v, 0, nn);
        System.arraycopy(src.w, 0, dst.w, 0, nn);
        System.arraycopy(src.uBaroclinic, 0, dst.uBaroclinic, 0, nn);
        System.arraycopy(src.vBaroclinic, 0, dst.vBaroclinic, 0, nn);
        System.arraycopy(src.uF, 0, dst.uF, 0, nn);
        System.arraycopy(src.vF, 0, dst.vF, 0, nn);
        System.arraycopy(src.wF, 0, dst.wF, 0, nn);
        int m2 = Math.min(src.eta.length, dst.eta.length);
        System.arraycopy(src.surfaceLayer, 0, dst.surfaceLayer, 0, m2);
        System.arraycopy(src.hTOld, 0, dst.hTOld, 0, m2);
        System.arraycopy(src.hTNew, 0, dst.hTNew, 0, m2);
        System.arraycopy(src.meltPondArea, 0, dst.meltPondArea, 0, m2);
        System.arraycopy(src.meltPondDepth, 0, dst.meltPondDepth, 0, m2);
        System.arraycopy(src.iceSurfaceTemp, 0, dst.iceSurfaceTemp, 0, m2);
        System.arraycopy(src.iceU, 0, dst.iceU, 0, m2);
        System.arraycopy(src.iceV, 0, dst.iceV, 0, m2);
        System.arraycopy(src.sig1, 0, dst.sig1, 0, m2);
        System.arraycopy(src.sig2, 0, dst.sig2, 0, m2);
        System.arraycopy(src.sig12, 0, dst.sig12, 0, m2);
        System.arraycopy(src.iceSaltFlux, 0, dst.iceSaltFlux, 0, m2);
        System.arraycopy(src.snowMeltFlux, 0, dst.snowMeltFlux, 0, m2);
        System.arraycopy(src.iceFreshFlux, 0, dst.iceFreshFlux, 0, m2);
        System.arraycopy(src.iceReturnFreshWater, 0, dst.iceReturnFreshWater, 0, m2);
        System.arraycopy(src.snowToIceSeason, 0, dst.snowToIceSeason, 0, m2);
    }
    /** 深层稳态的起始深度（m）；该深度以上不动。 */
    public static double DEEP_STEADY_Z0 = 1000.0;
    /** 诊断：最近一次 applyDeepSteady 成功写入的列数 / 因病态被跳过的列数。 */
    public static int LAST_DEEP_COLS = 0, LAST_DEEP_SKIP = 0;

    /**
     * ★ 2026-11-17（A）：逐季快照诊断（**默认关**）。每个季节记录每纬度带的
     * 表层 σ / 500 m σ / 冰厚 / 该季冰析盐 [kg/m²]，用于判"冬季卤水脉冲够不够"。
     * 关时不分配、不采样、不影响任何数值。
     */
    public static boolean SEASON_SNAP_ON = false;
    /** [nseas][3]：表层位密；未开启时为 null。 */
    public static double[][] LAST_SEAS_SIGMA = null;
    /** [nseas][3]：500 m 位密。 */
    public static double[][] LAST_SEAS_SIGMA500 = null;
    /** [nseas][3]：平均冰厚（m）。 */
    public static double[][] LAST_SEAS_ICE = null;
    /** [nseas][3]：该季冰析盐（虚拟淡水通量积分，kg/m²；负 = 析盐加盐）。 */
    public static double[][] LAST_SEAS_BRINE = null;

    /**
     * ★ 2026-12-10（诊断臂，默认关）：逐季记录**指定一列**的 T_surf / h / 冰 / 前 5 层 T。
     *
     * <p>只往 {@link #CELL_TRACE_LOG} 写字符串，不参与任何计算；默认 false ⟹ 逐位不变、不进 configStamp。
     * <p>用途：定位 P14 的「j=20 单侧阈值跳变」（1.6e-4 K 输入 ⟹ +1.17 K 输出）发生在**哪一季**。
     * <p>探针用法见 `tools/talos-probe/probe/L0BKINK.java` 的 `EOH_CELLTRACE=1`。
     */
    public static boolean CELL_TRACE_ON = false;
    public static int CELL_TRACE_I = 0;
    public static int CELL_TRACE_J = 20;
    public static final java.util.ArrayList<String> CELL_TRACE_LOG = new java.util.ArrayList<>();

    /** 采一个季节的快照（只在 SEASON_SNAP_ON 时由季循环调用）。 */
    /** 见 {@link #CELL_TRACE_ON}：只拼一行 ASCII，不返回、不改状态。 */
    private static void cellTrace(OceanGrid g, OceanState st, int si, int yr, double[] snap, String tag) {
        int js = CELL_TRACE_J * g.nx + CELL_TRACE_I;
        if (js < 0 || js >= st.mixedLayerDepth.length) return;
        double ts = (snap != null) ? snap[js] : st.t[st.idx(CELL_TRACE_I, CELL_TRACE_J, 0)];
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(java.util.Locale.ROOT,
                "CELLTRACE %s yr=%d si=%d Tsurf=%.8f h=%.3f ice=%.5f a=%.5f",
                tag, yr, si, ts, st.mixedLayerDepth[js], st.iceThickness[js], st.iceFraction[js]));
        for (int k = 0; k < Math.min(5, g.nz); k++)
            sb.append(String.format(java.util.Locale.ROOT, " T%d=%.5f", k,
                    st.t[st.idx(CELL_TRACE_I, CELL_TRACE_J, k)]));
        CELL_TRACE_LOG.add(sb.toString());
    }

    static void snapshotSeason(OceanGrid g, OceanState st, int si, int nseas, double seasonSeconds) {
        if (!SEASON_SNAP_ON) return;
        if (LAST_SEAS_SIGMA == null || LAST_SEAS_SIGMA.length != nseas) {
            LAST_SEAS_SIGMA = new double[nseas][3];
            LAST_SEAS_SIGMA500 = new double[nseas][3];
            LAST_SEAS_ICE = new double[nseas][3];
            LAST_SEAS_BRINE = new double[nseas][3];
        }
        int nx = g.nx, ny = g.ny;
        double[] cnt = new double[3];
        for (int j = 1; j < ny - 1; j++) {
            double al = Math.abs(Math.toDegrees(g.latAt(j)));
            int b = al < 30.0 ? 0 : al < 60.0 ? 1 : 2;
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[j * nx + i]);
                if (wl < 3) continue;
                int js = j * nx + i;
                int k5 = 0;
                while (k5 < wl - 1 && g.zCenter[k5] < 500.0) k5++;
                int q0 = st.idx(i, j, 0);
                LAST_SEAS_SIGMA[si][b] += 1027.8 * (1.0 - com.EyeOfHarmonyBuffer.sim.ocean.Thermohaline.ALPHA * (st.t[q0] - 285.0)
                        + com.EyeOfHarmonyBuffer.sim.ocean.Thermohaline.BETA * (st.s[q0] - 35.0));
                int q5 = st.idx(i, j, k5);
                LAST_SEAS_SIGMA500[si][b] += 1027.8 * (1.0 - com.EyeOfHarmonyBuffer.sim.ocean.Thermohaline.ALPHA * (st.t[q5] - 285.0)
                        + com.EyeOfHarmonyBuffer.sim.ocean.Thermohaline.BETA * (st.s[q5] - 35.0));
                LAST_SEAS_ICE[si][b] += st.iceThickness[js];
                LAST_SEAS_BRINE[si][b] += st.iceSaltFlux[js] * seasonSeconds;
                cnt[b]++;
            }
        }
        for (int b = 0; b < 3; b++) {
            if (cnt[b] <= 0) continue;
            LAST_SEAS_SIGMA[si][b] /= cnt[b];
            LAST_SEAS_SIGMA500[si][b] /= cnt[b];
            LAST_SEAS_ICE[si][b] /= cnt[b];
            LAST_SEAS_BRINE[si][b] /= cnt[b];
        }
    }

    /* ================= A3：逐季收支残差诊断（2026-12-06，默认关） ================= */

    /**
     * ★ 2026-12-06（A3）：逐季收支残差诊断（**默认关**）。
     *
     * <p>关掉时：不分配、不采样、不打印 ⟹ 逐位不变，且**不进 configStamp**（A3-④ 诊断臂口径）。
     *
     * <p>开启后每季记录：全球与 15° 带的柱积分净加热 [W/m²]（正 = 海洋得热）、max|ΔT|、
     * 盐度体积加权 rms 变化、冰体积变化。**四季求和 = 年映射的 ΔH**，可与 AUDIT19 独立交叉校验。
     *
     * <p>为什么放在季循环而不是 {@code solveFluxBoundary}：T 在该函数之外还会被
     * 「盐度步之后的冰点重钳」（FREEZE_SURFACE_ON，见本文件季循环内）改动；只测函数内部会漏这一项。
     */
    public static boolean SEASON_RES_DIAG = false;
    /** [nseas][6]：15° 带柱积分净加热（W/m²，按湿面积归一；正 = 海洋得热）。 */
    public static double[][] LAST_SEAS_DH = null;
    /** [nseas][6]：15° 带 max|ΔT|（K）。 */
    public static double[][] LAST_SEAS_DTMAX = null;
    /** [nseas]：全球柱积分净加热（W/m²）。 */
    public static double[] LAST_SEAS_DH_G = null;
    /** [nseas]：盐度体积加权 rms 变化（psu）。 */
    public static double[] LAST_SEAS_DS_RMS = null;
    /** [nseas]：冰体积变化（km³）。 */
    public static double[] LAST_SEAS_ICEVOL = null;
    private static double[] SEAS_T0 = null, SEAS_S0 = null;
    private static double SEAS_ICE0 = 0.0, SEAS_A0 = 0.0, SEAS_N0 = 0.0;

    /** 季初快照（只在 {@link #SEASON_RES_DIAG} 时由季循环调用）。 */
    static void seasonResBegin(OceanGrid g, OceanState st, int si, int nseas) {
        if (!SEASON_RES_DIAG) return;
        if (SEAS_T0 == null || SEAS_T0.length != st.t.length) {
            SEAS_T0 = new double[st.t.length];
            SEAS_S0 = new double[st.s.length];
        }
        if (LAST_SEAS_DH == null || LAST_SEAS_DH.length != nseas) {
            LAST_SEAS_DH = new double[nseas][6];
            LAST_SEAS_DTMAX = new double[nseas][6];
            LAST_SEAS_DH_G = new double[nseas];
            LAST_SEAS_DS_RMS = new double[nseas];
            LAST_SEAS_ICEVOL = new double[nseas];
        }
        System.arraycopy(st.t, 0, SEAS_T0, 0, st.t.length);
        System.arraycopy(st.s, 0, SEAS_S0, 0, st.s.length);
        for (int b = 0; b < 6; b++) { LAST_SEAS_DH[si][b] = 0.0; LAST_SEAS_DTMAX[si][b] = 0.0; }
        LAST_SEAS_DH_G[si] = 0.0; LAST_SEAS_DS_RMS[si] = 0.0; LAST_SEAS_ICEVOL[si] = 0.0;
        double iv = 0.0, aw = 0.0, nn = 0.0;
        for (int j = 1; j < g.ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                iv += ar * st.iceThickness[j * g.nx + i];
                aw += ar; nn += ar;
            }
        }
        SEAS_ICE0 = iv; SEAS_A0 = aw; SEAS_N0 = nn;
    }

    /** 季末结算（只在 {@link #SEASON_RES_DIAG} 时由季循环调用）。 */
    static void seasonResEnd(OceanGrid g, OceanState st, int si, int nseas, double seasonSeconds) {
        if (!SEASON_RES_DIAG || SEAS_T0 == null || LAST_SEAS_DH == null) return;
        int nx = g.nx, ny = g.ny;
        double rhoCp = 4.0e6;
        double[] area = new double[6];
        double dSsum = 0.0, dSnow = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            int b = Math.min(5, (int) (Math.abs(Math.toDegrees(g.latAt(j))) / 15.0));
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int js = j * nx + i;
                int wl = Math.min(g.wetLayers[js], g.nz);
                double colT = 0.0, dmax = 0.0, ss = 0.0;
                // T 按全柱 k=0..nz-1 求和（与 AUDIT19 的口径一致，便于交叉校验）；
                for (int k = 0; k < g.nz; k++) {
                    int q = st.idx(i, j, k);
                    double d = st.t[q] - SEAS_T0[q];
                    colT += g.dz[k] * d;
                    if (Math.abs(d) > dmax) dmax = Math.abs(d);
                }
                // 盐只统计湿层（干层的 S 没有物理意义）。
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    double ds = st.s[q] - SEAS_S0[q];
                    ss += ds * ds;
                }
                double dh = ar * rhoCp * colT / seasonSeconds;
                LAST_SEAS_DH[si][b] += dh;
                LAST_SEAS_DH_G[si] += dh;
                if (dmax > LAST_SEAS_DTMAX[si][b]) LAST_SEAS_DTMAX[si][b] = dmax;
                dSsum += ar * ss; dSnow += ar * wl;
                area[b] += ar;
            }
        }
        for (int b = 0; b < 6; b++) if (area[b] > 0.0) LAST_SEAS_DH[si][b] /= area[b];
        if (SEAS_A0 > 0.0) LAST_SEAS_DH_G[si] /= SEAS_A0;
        LAST_SEAS_DS_RMS[si] = dSnow > 0.0 ? Math.sqrt(dSsum / dSnow) : 0.0;
        double iv = 0.0;
        for (int j = 1; j < ny - 1; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < nx; i++) if (g.isWet(i, j)) iv += ar * st.iceThickness[j * nx + i];
        }
        LAST_SEAS_ICEVOL[si] = (iv - SEAS_ICE0) / 1.0e9;
    }

    /**
     * ★ 2026-11-03：S 初值用物理纬向剖面（高纬淡、副热带咸）。
     * 默认关；A/B 用 NSINIT=1。这不是拟合：高纬表层淡（~34）是海洋气候学的基本事实，
     * 缺了它高纬盐度层结为零，冬季整柱对流（h=1739 m）。
     */
    public static boolean S_PROFILE_INIT_ON = true;
    /** 调试：逐季打印高纬（|lat|>60）平均 h。 */
    public static boolean DEBUG_SEASON_H = false;

    /** 表层盐度纬向剖面（psu）：热带 34.8 / 副热带 35.5 / 中纬 35.0 / 高纬 34.3–34.0。 */
    static double sProfile(double latDeg) {
        double a = Math.abs(latDeg);
        if (a < 15.0) return 34.8;
        if (a < 30.0) return 35.5;
        if (a < 45.0) return 35.0;
        if (a < 60.0) return 34.3;
        return 34.0;
    }
    /** 收敛判据：相邻两年年平均 T 的最大差 [K]。 */
    public static double SEASONAL_CONV_K = 0.05;
    /** ★ 2026-11-07（R3 诊断）：最近一次 solve 的年际 max|dT| 与实际跑了几年。 */
    public static double LAST_MAX_DT = 0.0;
    /**
     * ★ 2026-11-20（收敛判据，用户问题后的结论）：0 = 旧判据（逐点 maxDT < {@link #SEASONAL_CONV_K}）；
     * 1 = **统计判据**：全球热含量年变化率 `|dH/H| < SEASONAL_CONV_REL`。
     *
     * <p>为什么需要：40 年实测（`NLONG40`）显示赤道海洋存在 **1.8–3.2 K 的年际振荡**（极限环），
     * 逐点 `maxDT → 0` 永远不成立；但**全球热含量**是振荡不敏感的量，用它才能判定「统计稳态」。
     */
    public static int SEASONAL_CONV_MODE = 1;   // ★ 2026-11-20 用户裁决：生产用统计判据
    /** 统计判据的相对阈值（每年 |dH/H|）。1e-4 对应全球热含量 1e4 年才翻倍量级。 */
    public static double SEASONAL_CONV_REL = 1.0e-4;

    /**
     * ★★★★★ 2026-11-23（平衡解改造）：**稳态判据 = 面积加权 RMS_T < 本值（K/年）**。
     *
     * <p>实测（CB/CA 报告）：初值 0.375 K/年 → 14 年 0.111 → 比值 ≈0.90/年；
     * 到 1e-3 约需 60 年（≈18 min）。这取代了旧的"跑满 N 年"上限。
     */
    public static double SEASONAL_RMS_TOL = 1.0e-3;
    /** 最近一次的年映射残差 RMS_T（K/年）。 */
    public static double LAST_RMS_T = Double.NaN;
    /** 年际 max|ΔT| 所在格点（q 索引；-1 = 未计算）。用于定位漂移源。 */
    public static int LAST_MAX_DT_Q = -1;
    /** 最近一年的逐格 |ΔT|（年际残差；诊断用）。 */
    public static double[] LAST_RESID = new double[0];
    /**
     * ★ 2026-12-04（Newton 前置）：**有符号**的年际 ΔT（K/年，与 {@link #LAST_RESID} 同一遍填充）。
     * LAST_RESID 取绝对值（供 |ΔT| 判据），这里保留符号，供柱热存储倾向 / 海洋侧残差用。
     */
    public static double[] LAST_RESID_SIGNED = new double[0];
    public static int LAST_YEARS_RUN = 0;
    /** ★ 2026-11-09：年际 max|dS|。 */
    public static double LAST_MAX_DS = 0.0;

    public static double LAST_RESID_T = 0.0, LAST_RESID_S = 0.0;
    /** 最近一年的全球热含量相对变化（{@link #SEASONAL_CONV_MODE}=1 时用）。 */
    public static double LAST_CONV_REL = Double.NaN;
    /** Dimensionless year-over-year state residual: maxDT / annual amplitude. */
    public static double LAST_REL_DT = 0.0;
    public static int LAST_REL_DT_Q = -1;
    /** Diagnostic annual-map hooks; null = production cold start. */
    public static OceanState INITIAL_STATE_OVERRIDE = null;
    public static OceanState LAST_STATE = null;

    /**
     * ★ 2026-12-04（Newton 前置，只读）：**年平柱热存储倾向** [W/m²]（正 = 海洋增暖）。
     *
     * <pre>  dH/dt(i,j) = rho * cp * sum_k dz_k * dT_k / yearSeconds </pre>
     *
     * <p>与 {@link #LAST_RESID_SIGNED} 同源（最近一次 solve 的年际 ΔT）。稳态时它为 0；
     * Newton 的海洋侧残差就是它（或它的面积平均）。干格返回 NaN。
     * 不引入任何新常数（rho、cp、dz 都来自既有的 {@link AdvectionDiffusionSolver} / {@link OceanGrid}）。
     */
    /**
     * ★ 2026-12-04（Newton 残差修正）：**表层**（k=0）热存储倾向 [W/m²]，正 = 表层增暖。
     *
     * <p>为什么不用整柱：整柱 `dH/dt` 含深层调整，SST 控制不了它（实测 Newton 为此推 8 K）。
     * 表层收支 `Q + div_surf = dH_surf/dt` 才以 SST 为控制量。仍无新常数（dz[0]、rho、cp 均既有）。
     */
    public static double[] topLayerHeatTendencyWm2(OceanGrid g, OceanState st, double yearSeconds) {
        double[] out = new double[g.nx * g.ny];
        if (LAST_RESID_SIGNED.length < g.nx * g.ny * g.nz || yearSeconds <= 0.0) {
            java.util.Arrays.fill(out, Double.NaN);
            return out;
        }
        double rhoCp = AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA;
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++)
                out[j * g.nx + i] = g.isWet(i, j)
                        ? rhoCp * g.dz[0] * LAST_RESID_SIGNED[st.idx(i, j, 0)] / yearSeconds
                        : Double.NaN;
        return out;
    }

    public static double[] columnHeatTendencyWm2(OceanGrid g, OceanState st, double yearSeconds) {
        double[] out = new double[g.nx * g.ny];
        if (LAST_RESID_SIGNED.length < g.nx * g.ny * g.nz || yearSeconds <= 0.0) {
            java.util.Arrays.fill(out, Double.NaN);
            return out;
        }
        double rhoCp = AdvectionDiffusionSolver.RHO0 * AdvectionDiffusionSolver.CP_SEA;
        for (int j = 0; j < g.ny; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) { out[j * g.nx + i] = Double.NaN; continue; }
                double s = 0.0;
                for (int k = 0; k < g.nz; k++) s += g.dz[k] * LAST_RESID_SIGNED[st.idx(i, j, k)];
                out[j * g.nx + i] = rhoCp * s / yearSeconds;
            }
        return out;
    }
    /** 逐年年平均 T（气候平均门用；每项长度 n3）。 */
    public static final java.util.ArrayList<double[]> YEAR_T_MEAN = new java.util.ArrayList<>();
    /** Per-year trace of PrognosticT terms at PrognosticT.TRACE_Q (diagnostic). */
    public static final java.util.ArrayList<double[]> YEAR_TRACE = new java.util.ArrayList<>();
    /** 逐年全球热/盐/冰总量（面积加权；收支诊断用）。 */
    public static final java.util.ArrayList<Double> YEAR_HEAT = new java.util.ArrayList<>();
    /** Diagnostic-only: initial volume-weighted heat before the year loop (YEAR_OHC). */
    public static double YEAR_HEAT_INIT = Double.NaN;
    public static final java.util.ArrayList<Double> YEAR_SALT = new java.util.ArrayList<>();
    public static final java.util.ArrayList<Double> YEAR_ICE = new java.util.ArrayList<>();
    /**
     * ★ 2026-12-02（P0-7 D，诊断臂，默认关）：冰量账本。
     *
     * <p>生产路径的每一次 {@code solve} 都是**一年**一次（{@code AirSeaCoupling} 逐年调用），
     * 而每次 solve 结束时会把状态写成年平均（{@link #SEASONAL_YEARS} 之外的收尾循环）。
     * 那一步**不是物理通量**，所以冰的收支必须把「年内物理」与「年均写回」分开记：
     * <pre>
     *   physics = PRE - START     （这一年的物理过程净造冰/融冰）
     *   reset   = MEAN - PRE      （年末把冰换成 4 季年平均时的增减）
     * </pre>
     * <p>口径与 {@link #YEAR_ICE} 相同：Σ h_ice·cos(lat)，湿格、j=1..ny-2。只读，不改任何物理量。
     */
    public static boolean DIAG_ICE_LEDGER = false;
    /** 每次 solve 的年初冰量 [m]（cos 加权厚和）。 */
    public static final java.util.ArrayList<Double> LEDGER_ICE_START = new java.util.ArrayList<>();
    /** 每次 solve 的年末、年平均**之前**的冰量 [m]。 */
    public static final java.util.ArrayList<Double> LEDGER_ICE_PRE = new java.util.ArrayList<>();
    /** 每次 solve 的 4 季年平均冰量 [m]（= 写回状态的冰量）。 */
    public static final java.util.ArrayList<Double> LEDGER_ICE_MEAN = new java.util.ArrayList<>();

    /** 每次 solve 结束时的分项计数器快照（与 {@link AdvectionDiffusionSolver} 的 LAST_* 一一对应）。 */
    public static final java.util.ArrayList<double[]> LEDGER_ICE_TERMS = new java.util.ArrayList<>();

    /** 记一笔分项快照（只在 DIAG_ICE_LEDGER 打开时被调用）。 */
    static void snapshotTerms() {
        LEDGER_ICE_TERMS.add(new double[]{
                AdvectionDiffusionSolver.LAST_SURF_FREEZE_M,
                AdvectionDiffusionSolver.LAST_CONDUCTION_GROW_M,
                AdvectionDiffusionSolver.LAST_DEFICIT_GROW_M,
                AdvectionDiffusionSolver.LAST_NUCLEATION_M,
                AdvectionDiffusionSolver.LAST_SNOW_ICE_KG / 917.0,
                AdvectionDiffusionSolver.LAST_SURFACE_MELT_M,
                AdvectionDiffusionSolver.LAST_BASAL_MELT_M,
                AdvectionDiffusionSolver.LAST_CLAMP_MELT_M,
                AdvectionDiffusionSolver.LAST_LATERAL_MELT_KG / 917.0
        });
    }

    /** cos 加权冰厚和 [m]（与 {@link #YEAR_ICE} 同口径：湿格、j=1..ny-2）。 */
    public static double iceTilde(OceanGrid grid, OceanState st) {
        double s = 0.0;
        for (int j = 1; j < grid.ny - 1; j++)
            for (int i = 0; i < grid.nx; i++)
                if (grid.isWet(i, j)) s += st.iceThickness[j * grid.nx + i] * Math.max(0.05, grid.cosLat(j));
        return s;
    }
    /** 逐年上层（z<2000 m）与深层（z>=2000 m）的热量（面积加权；深层慢漂诊断）。 */
    /**
     * ★ 2026-12-08（**诊断臂**，默认 false ⟹ 逐位不变）：每年打印**绝对热含量**
     * {@code YEAR_HEAT}（口径 K·m·Σcos，与 dx·dy 差一个常数因子）。
     *
     * <p>用途：判 "REP_ENERGYBOOK 的 TOA_ALL 是真账错，还是状态还在升温"。
     * 由 {@code dOHC/dt = ΔH·ρcp/(Σw·Δt)} 换算成 W/m² 后与 TOA_ALL 对比。
     * <p>不得作为生产配置（A3-④）。
     */
    public static boolean YEAR_OHC = false;
    /** Σ_wet cosLat（与 YEAR_HEAT 同权重），供 dOHC/dt 换算。 */
    public static double sumWOf(OceanGrid g) {
        double s = 0;
        for (int j = 1; j < g.ny - 1; j++) {
            double w = Math.max(0.05, g.cosLat(j));
            for (int i = 0; i < g.nx; i++) if (g.isWet(i, j)) s += w;
        }
        return s;
    }

    /**
     * ★ 2026-12-08（SFC 口径修复用）：**每年快照** {@code Σ QCELL_J·area} [J]。
     * 只在 {@code AdvectionDiffusionSolver.QCELL_DIAG} 打开时填充（诊断臂）。
     * 与 {@code YEAR_HEAT} 逐年对齐，才能把"交付的热"与"升温"按**同一年**比。
     */
    public static final java.util.ArrayList<Double> YEAR_QCELL = new java.util.ArrayList<>();
    /**
     * ★ 2026-12-08（SFC 账对齐）：每年的**瞬时**全球热含量（同口径 `Σ t·dz·cos`）。
     * 与 {@link #YEAR_HEAT}（用年均 {@code tMean}）并列，用来判断"账不闭合"是不是
     * "年均 vs 瞬时"造成的。诊断臂；不改变任何状态。
     */
    public static final java.util.ArrayList<Double> YEAR_INST = new java.util.ArrayList<>();
    /**
     * ★ 2026-12-08（SFC 账对齐 / 与盐同一类 bug）：**按湿层截断**的年热含量。
     *
     * <p>为什么需要：{@link #YEAR_HEAT} 的累加循环是 `for (k = 0; k < nz; k++)`，**没有**按
     * `wetLayers` 截断 ⟹ 海底以下的干格（幽灵值=最湿层）也被当成海洋热含量，且按满 dz 计权。
     * 一根 5 层水柱会按 25 层计 ⟹ 热含量被系统性放大，**年增量也被放大**。
     *
     * <p>本条**不改** YEAR_HEAT（它是当前收敛判据 LAST_CONV_REL 的来源，动它会改门）；
     * 只并列一个正确口径用于对账。
     */
    public static final java.util.ArrayList<Double> YEAR_HEAT_WET = new java.util.ArrayList<>();
    /** 旧口径（把海底以下的干格也计入）的年度热含量，**只用于对照**，不参与任何判据。 */
    public static final java.util.ArrayList<Double> YEAR_HEAT_LEGACY = new java.util.ArrayList<>();
    public static final java.util.ArrayList<Double> YEAR_INST_WET = new java.util.ArrayList<>();
    public static final java.util.ArrayList<Double> YEAR_HEAT_UP = new java.util.ArrayList<>();
    public static final java.util.ArrayList<Double> YEAR_HEAT_DEEP = new java.util.ArrayList<>();
    /** 逐年 |ΔT| 的年际残差分位数（p50/p90/p99；气候定常的稳健判据）。 */
    public static final java.util.ArrayList<Double> YEAR_RESID_P50 = new java.util.ArrayList<>();
    public static final java.util.ArrayList<Double> YEAR_RESID_P90 = new java.util.ArrayList<>();
    public static final java.util.ArrayList<Double> YEAR_RESID_P99 = new java.util.ArrayList<>();

    /** 表面通量边界（A）；默认 true。 */
    public static boolean FLUX_BOUNDARY_ON = true;
    /** 诊断：每季末检查 T/S/u/v/w/h/ice 是否有限（默认关，零开销路径不变）。 */
    public static boolean DEBUG_FINITE = false;
    /** F-3 临时仪器计数。 */
    private static int F3_U_N = 0;
    /** F-3 进度计时起点。 */
    private static long F3_T0 = 0L;

    // ===== PROF1（2026-12-14，临时）：分阶段计时，仅 -Deoh.prof1=true 时生效 =====
    //   一季实测 ~290 s，而算术量级只有 ~0.1 s —— 差 100 倍，必须先量出来再谈优化。
    //   定位并修好后删除。
    private static final long[] PROF_ACC = new long[24];
    private static final long[] PROF_T0 = new long[24];
    private static final String[] PROF_NAME = new String[24];
    /** PROF1：phase2 子步总数（用于算每子步平均成本）。 */
    public static long PROF_SUB = 0L;
    private static boolean profOn() { return Boolean.getBoolean("eoh.prof1"); }
    public static void profStart(int i) { if (profOn()) PROF_T0[i] = System.nanoTime(); }
    public static void profStop(int i) { if (profOn()) PROF_ACC[i] += System.nanoTime() - PROF_T0[i]; }
    public static void profDump(String tag) {
        if (!profOn()) return;
        StringBuilder sb = new StringBuilder("PROF " + tag);
        for (int i = 0; i < 24; i++)
            if (PROF_NAME[i] != null) sb.append(String.format(java.util.Locale.ROOT, " %s=%.1fs", PROF_NAME[i], PROF_ACC[i] / 1e9));
        sb.append(" substeps=").append(PROF_SUB);
        System.out.println(sb);
        System.out.flush();
    }
    static {
        PROF_NAME[0] = "freeSurf"; PROF_NAME[1] = "flux"; PROF_NAME[2] = "salt";
        PROF_NAME[3] = "overflow"; PROF_NAME[4] = "fw"; PROF_NAME[5] = "mom";
        PROF_NAME[6] = "T"; PROF_NAME[7] = "phase2"; PROF_NAME[8] = "phase1";
        PROF_NAME[9] = "surfT"; PROF_NAME[10] = "qAir"; PROF_NAME[11] = "windAt"; PROF_NAME[12] = "ablStep";
        PROF_NAME[13] = "sw"; PROF_NAME[14] = "netFlux"; PROF_NAME[15] = "thermo"; PROF_NAME[16] = "sync";
        PROF_NAME[17] = "atmo"; PROF_NAME[18] = "surfT2"; PROF_NAME[19] = "wind2"; PROF_NAME[20] = "ablFor";
        PROF_NAME[21] = "albedo"; PROF_NAME[22] = "asr"; PROF_NAME[23] = "residual";
    }

    /**
     * ★ 2026-11-02（方案 B）：S 用季节内 prognostic flux-form（30 天 / 30 步），
     * 替代稳态 SOR+全局总盐 corr。默认关，A/B 用环境变量 NPROGS=1。
     */
    public static boolean PROGNOSTIC_S_ON = true;

    private StaticOceanSolver() {}

    /**
     * ★ 2026-11-07（R3）：动量来源二选一。
     * <p>R3 = 稳态 3D 动量平衡（Coriolis + 压力梯度 + A_V），给出局地斜压 u/v；
     * 关 = v1 的 Stommel + 行均匀热成风（逐位不变）。
     */
    static void applyMomentum(OceanGrid g, OceanState st) {
        if (R3Momentum.ON) R3Momentum.applyToState(g, st);
        else BaroclinicFlow.apply(g, st);
    }

    public static OceanSolution solve(int worldSeed, int cell, int x0, int z0,
                                      SeaSurfaceForcing forcing, double theta,
                                      int landVersion, int season) {
        return solve(worldSeed, cell, x0, z0, forcing, theta, landVersion, season, 50000);
    }

    public static OceanSolution solve(int worldSeed, int cell, int x0, int z0,
                                      SeaSurfaceForcing forcing, double theta,
                                      int landVersion, int season, int advMaxIter) {
        // 2026-12-07 世界定义 v1 / 4→2：整周网格没有 z 起点（它总是覆盖 0…4·MAX_D），
        // z0 在此路径上不再有意义，保留形参只为不动调用方签名。
        return solve(com.EyeOfHarmonyBuffer.sim.world.World.grid(worldSeed, cell, x0), worldSeed, forcing, theta,
            landVersion, season, advMaxIter);
    }

    /**
     * ★ 2026-11-03（阶段 2）：在【任意域】上求解 —— 区域 patch 的入口。
     *
     * <p>域由 {@code grid} 给出：绝对 x/z、真实 LandV3（不折叠）。默认路径
     * {@link #solve(int,int,int,int,SeaSurfaceForcing,double,int,int,int)} 只是用它构造
     * 40,000 km 全球箱并转调本方法，所以旧路径逐位不变。
     */
    public static OceanSolution solve(OceanGrid grid, int worldSeed,
                                      SeaSurfaceForcing forcing, double theta,
                                      int landVersion, int season, int advMaxIter) {
        return solve(grid, worldSeed, forcing, theta, landVersion, season, advMaxIter, null, 0);
    }

    /**
     * ★ 2026-11-03（阶段 2b）：带父状态 + sponge 的 patch 入口。
     *
     * <p>{@code parent == null} 时与旧路径逐位相同。sponge 只改外圈 {@code spongeCells}
     * 个湿格（y 两端；x 侧等阶段 2c 打开开边界后再生效），中心区完全由本域方程决定。
     */
    public static OceanSolution solve(OceanGrid grid, int worldSeed,
                                      SeaSurfaceForcing forcing, double theta,
                                      int landVersion, int season, int advMaxIter,
                                      OceanParent parent, int spongeCells) {
        return solve(grid, worldSeed, forcing, theta, landVersion, season, advMaxIter,
            parent, spongeCells, null);
    }

    /**
     * ★ 2026-11-04（阶段 3）：深层源水团初始化（两段式的第二段）。
     *
     * <p>物理依据：深水在高纬形成；深层 T/S 应由【源水团】决定，而不是由局地表面线性降到冰点。
     * {@code hHL} 用模型自己的高纬平均混合层深度（不是新常数）。
     */
    public static final class DeepInit {
        public final double tDeep, sDeep, hHL;
        public DeepInit(double tDeep, double sDeep, double hHL) {
            this.tDeep = tDeep;
            this.sDeep = sDeep;
            this.hHL = Math.max(1.0, hHL);
        }
    }

    public static OceanSolution solve(OceanGrid grid, int worldSeed,
                                      SeaSurfaceForcing forcing, double theta,
                                      int landVersion, int season, int advMaxIter,
                                      OceanParent parent, int spongeCells, DeepInit deepInit) {
        VelocityProjection.OPEN_PARENT = parent;
        SeaSurfaceForcing periodic = new PeriodicSeaSurfaceForcing(forcing);
        int nx = grid.nx, ny = grid.ny, nz = grid.nz;
        int n3 = nx * ny * nz, n2 = nx * ny;
        // 2026-12-09（T1 计时）：给 YEAR_PROGRESS 加累计秒数——否则整段日志没有时间戳，
        // 「一个模式年多少钱」只能靠文件 mtime 猜（T3_PROD2 的口径事故就是这么来的）。
        final long tSolve0 = System.currentTimeMillis();

        double[] fallback = new double[n2];
        for (int j = 0; j < ny; j++) {
            double lat = grid.latAt(j);
            for (int i = 0; i < nx; i++) fallback[j * nx + i] = Atmosphere.oceanBaseK(lat);
        }
        double[] surfaceT = fallback.clone();

        OceanState st = new OceanState(grid);
        // ★ 2026-11-20（D1b/B1）：把本季 SST 的纬向梯度交给大气，供「沃克环流」自算赤道风。
        //   直接读 st（不经过 SST_PROVIDER —— 求解时它是被抑制的，否则递归）。
        if (Atmosphere.EQ_WALKER_ON) {
            final OceanGrid gg = grid;
            final OceanState ss = st;
            Atmosphere.WALKER_PROVIDER = new Atmosphere.WalkerSstProvider() {
                @Override public double dSstDxAt(int x, int z) {
                    int i = gg.iOf(x), j = gg.jOf(z);
                    if (!gg.isWet(i, j)) return 0.0;
                    // 2026-11-20（D1b 标定步 1）：用 ±2 格的宽差分代替 ±1（纯数值平滑，无新常数）。
                    int im = (i - 2 + 2 * gg.nx) % gg.nx, ip = (i + 2) % gg.nx;
                    int q0 = ss.idx(i, j, 0);
                    double tm = gg.isWet(im, j) ? ss.t[ss.idx(im, j, 0)] : ss.t[q0];
                    double tp = gg.isWet(ip, j) ? ss.t[ss.idx(ip, j, 0)] : ss.t[q0];
                    return (tp - tm) / (4.0 * gg.dx);
                }
            };
        }
        // ★ 2026-11-23（BY 报告）：MAP_SEED 的作用点必须放在**冷启动之后**，
        // ★ 2026-11-11（深层收支仪器）：清零并算体积权重；ON=false 时只是几个空数组。
        DeepBudget.begin(grid);
        // 冷启动：★ 2026-11-02 修正输入 —— 深层不能也取表层气候值。
        // 旧版把 oceanBaseK 赋给所有深度 ⟹ 深层天生是暖的 ⟹ 高纬表层(冷)比深层密 ⟹
        // 密度判据永远找不到稳定界面 ⟹ h 顶到全深度；OHT 的深层暖支也把符号带反。
        // 这里用一条**无自由参数**的线性剖面：表层 = oceanBaseK，底层 = 海水冰点。
        // 冰点是物理量（FreezingPoint，UNESCO 1983），不是调参。
        double deepT = com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint.referenceKelvin();
        double hTotal = 0.0;
        for (int k = 0; k < nz; k++) hTotal += grid.dz[k];
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++) {
                if (!grid.isWet(i, j)) continue;
                double ts = fallback[j * nx + i];
                double dep = 0.0;
                for (int k = 0; k < nz; k++) {
                    int q = st.idx(i, j, k);
                    double frac = Math.min(1.0, (dep + 0.5 * grid.dz[k]) / hTotal);
                    st.t[q] = ts + (deepT - ts) * frac;
                    if (st.s[q] == 0.0) {
                        if (S_PROFILE_INIT_ON) {
                            double latDeg = Math.toDegrees(grid.latAt(j));
                            double sSurf = sProfile(latDeg);
                            st.s[q] = sSurf + (34.9 - sSurf) * frac;
                        } else {
                            st.s[q] = 35.0;
                        }
                    }
                    dep += grid.dz[k];
                }
            }

        // ★ 2026-11-03（阶段 2b）：有父状态时用【父】热启动。
        //   区域模式的标准做法：边界与初值都取父，避免 patch 从解析剖面冷启动
        //   产生的 1 年瞬态污染 P2 收敛测试。不存在自造参数：只是换初值。
        if (parent != null) {
            for (int j = 0; j < ny; j++)
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    double x = grid.xOf(i), z = grid.zOf(j);
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double pt = parent.temperatureK(x, z, k);
                        if (Double.isFinite(pt)) st.t[q] = pt;
                        double ps = parent.salinityPsu(x, z, k);
                        if (Double.isFinite(ps)) st.s[q] = ps;
                        double pu = parent.uMs(x, z, k);
                        if (Double.isFinite(pu)) st.u[q] = pu;
                        double pv = parent.vMs(x, z, k);
                        if (Double.isFinite(pv)) st.v[q] = pv;
                    }
                }
        }

        // ★ 2026-11-23（年映射实验）：用外部给定的状态覆盖初值 —— **必须放在冷启动/父热启动之后**。
        //   （第一版放在冷启动之前，结果被冷启动覆盖 ⟹ B 其实一直是冷启动，
        //     因此前几轮的"映射不纯"结论全部作废，见 BZ 报告。）
        if (CLEAR_CACHES_AT_SOLVE_START) StaticOceanProduction.clearDerivedCaches();
        if (MAP_SEED != null) copyPrognostic(MAP_SEED, st);

        // ★ 2026-11-04（阶段 3）：深层源水团初始化（在父热启动之后应用；只由调用方显式开启）。
        if (deepInit != null) {
            for (int j = 0; j < ny; j++)
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    int wl = grid.wetLayers[grid.idx(i, j)];
                    double ts = st.t[st.idx(i, j, 0)];
                    double ss = st.s[st.idx(i, j, 0)];
                    double dep = 0.0;
                    for (int k = 0; k < wl; k++) {
                        double zc = dep + 0.5 * grid.dz[k];
                        double frac = Math.min(1.0, zc / deepInit.hHL);
                        int q = st.idx(i, j, k);
                        st.t[q] = ts + (deepInit.tDeep - ts) * frac;
                        st.s[q] = ss + (deepInit.sDeep - ss) * frac;
                        dep += grid.dz[k];
                    }
                }
            st.fillDryGhosts();
        }

        if (INITIAL_STATE_OVERRIDE != null) copyState(INITIAL_STATE_OVERRIDE, st);
        if (AdvectionDiffusionSolver.SURFACE_FLUX_COUPLED) {
            // ★ 2026-11-20（P2）：液态海水不得低于冰点。
            //   冷启动剖面与父热启动都可能给出过冷水（实测 patch 极点初值 252.5 K = 冰点下 18.8 K），
            //   耦合表面步会把它一次性折成 12.7 m 冰 —— 那是初值伪影，不是物理。
            //   默认关 ⟹ 逐位不变。
            for (int j = 0; j < ny; j++)
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    int wl = grid.wetLayers[grid.idx(i, j)];
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        double tfq = com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint.kelvin(st.s[q]);
                        if (st.t[q] < tfq) st.t[q] = tfq;
                    }
                }
        }
        int nseas = Math.max(1, SEASONAL_N);
        int years = Math.max(1, SEASONAL_YEARS);
        // ★ 2026-11-09（阶段 3 / A5）：一季 = 一年/nseas，而不是固定 30 天。
        //   旧版 4×30=120 天/年，热/盐/冰年少积分 3.04×。
        AdvectionDiffusionSolver.SEASON_SECONDS =
                WorldContract.DAYS_PER_YEAR * 86400.0 / nseas;
        AdvectionDiffusionSolver.SUBSTEPS = AdvectionDiffusionSolver.substepsFor(nseas);
        YEAR_T_MEAN.clear();
        YEAR_TRACE.clear();
        YEAR_HEAT.clear();
        YEAR_SALT.clear();
        YEAR_ICE.clear();
        YEAR_HEAT_UP.clear();
        YEAR_QCELL.clear();
        YEAR_INST.clear();
        YEAR_HEAT_WET.clear();
        YEAR_INST_WET.clear();
        YEAR_HEAT_LEGACY.clear();
        YEAR_HEAT_DEEP.clear();
        YEAR_RESID_P50.clear();
        YEAR_RESID_P90.clear();
        YEAR_RESID_P99.clear();
        // ★★ 2026-11-06（用户裁决：开分季 SST 出口）：保留**最后一年**的逐季表层 T。
        //   为什么必需：P292 的自洽判据要问“上升流”，而上升流是**季节**现象；
        //   原来 OceanSolution 只存年均 SST'，季节信号被抹平（NUPWELL 四版实测 corr≈0）。
        //   只存字段、不参与任何计算 ⇒ 年均路径逐位不变。
        double[][] seasSurf = new double[nseas][];
        double[] tSum = new double[n3], sSum = new double[n3];
        double[] tMinYear = new double[n3], tMaxYear = new double[n3];
        double[] hSum = new double[n2], etaSum = new double[n2], iceSum = new double[n2];
        double[] iceAreaSum = new double[n2];
        double[] iceFreshSum = new double[n2];
        double[] tMean = new double[n3], sMean = new double[n3], prevT = new double[n3], prevS = new double[n3];
        /** 年映射平衡判据用：上一年年初的 T（算 RMS_T = 面积加权均方根的年际变化）。 */
        double[] yearT0 = st.t.clone();
        double[] hMean = new double[n2], etaMean = new double[n2], iceMean = new double[n2];
        double[] iceAreaMean = new double[n2];
        double[] iceFreshMean = new double[n2];

        AdvectionDiffusionSolver.Result adv = null;
        double sBudget = 0.0;
        BarotropicSolver.Result baro = null;
        double maxDT = 0.0;
        int yearsRun = 0;
        // ★ 2026-11-23（稳态改造第 2 步）：深层稳态当**初值**做一次。
        //   放在年循环之前 ⟹ 之后由正常推进接管，不会像「年度补丁」那样造成 32 K 突跳。
        if (DEEP_STEADY_INIT_ON) {
            applyDeepSteady(grid, st);
            System.out.println("DEEP_STEADY_INIT cols=" + LAST_DEEP_COLS + " skip=" + LAST_DEEP_SKIP);
        }
        if (YEAR_OHC) {
            double initH = 0.0;
            for (int j = 1; j < ny - 1; j++) {
                double w = Math.max(0.05, grid.cosLat(j));
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    int wl = Math.min(nz, grid.wetLayers[grid.idx(i, j)]);
                    for (int k = 0; k < wl; k++) {
                        int q = st.idx(i, j, k);
                        initH += st.t[q] * grid.dz[k] * w;
                    }
                }
            }
            YEAR_HEAT_INIT = initH;
            System.out.println("YEAR_HEAT_INIT " + initH);
        }

        // ★ 2026-11-02（KT + 多年）：h 现在是卷吸方程的时间积分，深层通风是多年过程。
        // 单跑一年到不了气候平衡；按年循环，直到相邻两年的年平均 T 收敛。
        for (int yr = 0; yr < years; yr++) {
            if (DIAG_ICE_LEDGER) LEDGER_ICE_START.add(iceTilde(grid, st));
            java.util.Arrays.fill(tSum, 0.0);
            java.util.Arrays.fill(sSum, 0.0);
            java.util.Arrays.fill(tMinYear, Double.POSITIVE_INFINITY);
            java.util.Arrays.fill(tMaxYear, Double.NEGATIVE_INFINITY);
            PrognosticT.traceReset();
            java.util.Arrays.fill(hSum, 0.0);
            java.util.Arrays.fill(etaSum, 0.0);
            java.util.Arrays.fill(iceSum, 0.0);
            java.util.Arrays.fill(iceAreaSum, 0.0);
            for (int si = 0; si < nseas; si++) {
                double th = (nseas == 1) ? theta : (2.0 * Math.PI * si / nseas);
                // ★★ 2026-12-10（W-1）：把预报的柱水汽 W 推进一季 —— 必须在任何淡水通量被用之前，
                //   因为 P/E 都由这次推进给出（`AtmosWater` 是唯一实现）。
                AtmosWater.advance(grid, st, periodic, th, AdvectionDiffusionSolver.SEASON_SECONDS);
                seasonResBegin(grid, st, si, nseas);   // A3 诊断臂（默认关）
                baro = BarotropicSolver.update(grid, st, periodic, th, parent);
                if (DEBUG_FINITE) { String b = firstNonFinite(grid, st); if (b != null) System.out.println("NONFINITE_STAGE baro yr=" + yr + " si=" + si + " " + b); }
                // update() 覆盖了 u/v，但 vBaroclinic/w 仍是上一季的 ⟹ 先清掉。
                java.util.Arrays.fill(st.vBaroclinic, 0.0);
                java.util.Arrays.fill(st.w, 0.0);
                if (parent != null) OceanSponge.apply(grid, st, parent, spongeCells, !OceanSponge.OPEN_X);
                st.fillDryGhosts();
                if (Boolean.getBoolean("f3.utrace") && F3_U_N < 8) {
                    // ★ F-3 临时仪器：哪一季、哪个格点第一次把 |uF| 推过 10 m/s。
                    outer:
                    for (int q = 0; q < st.uF.length; q++) {
                        if (Math.abs(st.uF[q]) > 10.0 || Math.abs(st.u[q]) > 10.0
                                || !Double.isFinite(st.uF[q]) || !Double.isFinite(st.u[q])) {
                            int i = q % nx, j = (q / nx) % ny, k = q / (nx * ny);
                            int q0 = st.idx(i, j, 0);
                            F3_U_N++;
                            System.out.println(String.format(java.util.Locale.ROOT,
                                "F3U yr=%d si=%d i=%d j=%d k=%d uF=%.4e u=%.4e v=%.4e w=%.4e T0=%.3f S0=%.3f h=%.3f",
                                yr, si, i, j, k, st.uF[q], st.u[q], st.v[q], st.w[q],
                                st.t[q0], st.s[q0], st.mixedLayerDepth[j * nx + i]));
                            break outer;
                        }
                    }
                }
                profStart(0);
                SteadyFreeSurfaceSolver.solve(grid, st, periodic, th);
                profStop(0);
                traceWF(grid, st, "postFreeSurface", yr, si);
                if (Boolean.getBoolean("f3.utrace")) {
                    double mU = 0.0, mF = 0.0;
                    int qU = -1;
                    for (int q = 0; q < st.uF.length; q++) {
                        if (Math.abs(st.u[q]) > mU) mU = Math.abs(st.u[q]);
                        if (Math.abs(st.uF[q]) > mF) { mF = Math.abs(st.uF[q]); qU = q; }
                    }
                    System.out.println(String.format(java.util.Locale.ROOT,
                            "F3FS yr=%d si=%d max|u|=%.4e max|uF|=%.4e at q=%d", yr, si, mU, mF, qU));
                }
                if (DEBUG_FINITE) { String b = firstNonFinite(grid, st); if (b != null) System.out.println("NONFINITE_STAGE freeSurf yr=" + yr + " si=" + si + " " + b); }
                // ★ 2026-11-23（BZ 报告，平衡解改造）：**删除"第一年第一季多做一次 Picard"的特判**。
                //   实测：这个特判让年映射不是状态的纯函数 —— 从同一状态出发，
                //   "run 的第 2 年"与"新 run 第 1 年"的 T 差 2.13 K；把两者设为相等后
                //   两次运行**逐位相同**（max|dT| = 0）。
                //   平衡解求解要求 M(x) 只依赖 x，所以迭代次数必须由状态/判据决定，不能由年份决定。
                if (SALT_TRACE) System.out.println("SALT_TRACE pre_T  yr=" + yr + " si=" + si + " " + saltTotal(grid, st));
                int pics = PIC_WARM;
                for (int pic = 0; pic < pics; pic++) {
                    if (FLUX_BOUNDARY_ON) {
                        traceWF(grid, st, "preSolveFlux", yr, si);
                        profStart(1);
                        adv = AdvectionDiffusionSolver.solveFluxBoundary(grid, st, periodic, th,
                            advMaxIter, AdvectionDiffusionSolver.OUTER_MAX);
                        profStop(1);
                        traceWF(grid, st, "postSolveFlux", yr, si);
                        for (int j = 0; j < ny; j++)
                            for (int i = 0; i < nx; i++)
                                if (grid.isWet(i, j)) surfaceT[j * nx + i] = st.t[st.idx(i, j, 0)];
                        // ★ 2026-11-17（A）：快照必须在【盐度步消费 iceSaltFlux 之前】。
                        if (SEASON_SNAP_ON) snapshotSeason(grid, st, si, nseas,
                                AdvectionDiffusionSolver.SEASON_SECONDS);
                    } else {
                        surfaceT = SurfaceTemperatureSolver.solve(grid, periodic, th, fallback, st);
                        AdvectionDiffusionSolver.init(grid, st, surfaceT);
                        double tRes = BiCGSTABT.solve(grid, st, surfaceT, advMaxIter, 1.0e-6);
                        boolean tFallback = false;
                        if (!Double.isFinite(tRes) || tRes > 1.0) {
                            adv = AdvectionDiffusionSolver.solve(grid, st, surfaceT,
                                Math.max(advMaxIter, 5000));
                            tRes = adv.residual;
                            tFallback = true;
                        } else {
                            adv = new AdvectionDiffusionSolver.Result(0, tRes);
                        }
                        // 诊断（2026-12-06）：记录每季 T 稳态解的最终残差与是否走了 fallback。只记录，不参与计算。
                        if (LAST_T_RES_N < LAST_T_RES.length) { LAST_T_RES[LAST_T_RES_N] = tRes; LAST_T_FALLBACK[LAST_T_RES_N] = tFallback; }
                        LAST_T_RES_N++;
                    }
                    // ★ 2026-12-07（T2 账本）：T 是**稳态解**，在解上逐格求 adv/diff 得方程残差。
                    //   放在这里 ⟹ 无论走 BiCGSTAB 还是 SOR fallback，都只求一次，不重复记账。
                    AdvectionDiffusionSolver.evaluateSteadyTerms(grid, st);
                    if (SALT_TRACE) System.out.println("SALT_TRACE pre_S  yr=" + yr + " si=" + si + " " + saltTotal(grid, st));
                    // 3D 盐度：默认稳态 SOR；PROGNOSTIC_S_ON 时走季节内 flux-form 时间步。
                    AdvectionDiffusionSolver.Result sR;
                    if (DEBUG_FINITE) { String b = firstNonFinite(grid, st); if (b != null) System.out.println("NONFINITE_STAGE T yr=" + yr + " si=" + si + " " + b); }
                    if (PROGNOSTIC_S_ON) {
                        profStart(2);
                        double dSalt = PrognosticSalinity.run(grid, st, periodic, th,
                                AdvectionDiffusionSolver.SEASON_SECONDS, AdvectionDiffusionSolver.SUBSTEPS);
                        profStop(2);
                        sR = new AdvectionDiffusionSolver.Result(0, Math.abs(dSalt));
                    } else {
                        sR = AdvectionDiffusionSolver.solveSalinity(grid, st,
                            periodic, th, Math.min(advMaxIter, 80));
                    }
                    if (SALT_TRACE) System.out.println("SALT_TRACE post_S yr=" + yr + " si=" + si + " " + saltTotal(grid, st));
                    sBudget = sR.residual;
                    // ★ 2026-11-18（S4）：密度水沿坡下沉（Campin & Goosse 1999）。
                    //   必须在 T/S 都更新之后、且用当季时长；ON=false 时这段是零副作用。
                    // 2026-12-01（用户裁决：不再做 A/B）：溢流是唯一路径。
                    profStart(3);
                    DenseOverflow.apply(grid, st, AdvectionDiffusionSolver.SEASON_SECONDS);
                    profStop(3);
                    traceWF(grid, st, "postDenseOverflow", yr, si);
                    if (DEBUG_FINITE) { String b = firstNonFinite(grid, st); if (b != null) System.out.println("NONFINITE_STAGE S yr=" + yr + " si=" + si + " " + b); }
                    // ★ 2026-11-03（stage 3 步序）：盐度改变了 S ⟹ 表层 Tf 变了，重钳。
                    if (AdvectionDiffusionSolver.FREEZE_SURFACE_ON) {
                        for (int j = 1; j < ny - 1; j++)
                            for (int i = 0; i < nx; i++) {
                                if (!grid.isWet(i, j)) continue;
                                int q0 = st.idx(i, j, 0);
                                double tf = FreezingPoint.kelvin(st.s[q0]);
                                // ★ 2026-11-18（A3）：这一句**把水加热到冰点却从不记账** ⟹ 账本少一笔正项。
                                double tOld = st.t[q0];
                                if (tOld < tf) {
                                    st.t[q0] = tf;
                                    if (DeepBudget.ON) DeepBudget.add(DeepBudget.band(grid, j), DeepBudget.T_ML, 0,
                                            (tf - tOld) * grid.dz[0] * Math.max(0.05, grid.cosLat(j)));
                                }
                            }
                    }
                    if (SALT_TRACE) System.out.println("SALT_TRACE end    yr=" + yr + " si=" + si + " " + saltTotal(grid, st));
                    if (Boolean.getBoolean("f3.seasontrace")) {
                        // ★ F-3 临时仪器：逐季峰值，用来定位 T 从哪一季开始失稳。
                        double tMax = 0.0, sMax = 0.0, uMax = 0.0, hMax = 0.0, gMax = 0.0;
                        for (int j = 1; j < ny - 1; j++)
                            for (int i = 0; i < nx; i++) {
                                if (!grid.isWet(i, j)) continue;
                                int wl = Math.min(nz, grid.wetLayers[grid.idx(i, j)]);
                                double prev = Double.NaN;
                                for (int k = 0; k < wl; k++) {
                                    int q = st.idx(i, j, k);
                                    tMax = Math.max(tMax, Math.abs(st.t[q]));
                                    sMax = Math.max(sMax, Math.abs(st.s[q]));
                                    uMax = Math.max(uMax, Math.abs(st.uF[q]));
                                    if (k == 0) hMax = Math.max(hMax, st.mixedLayerDepth[j * nx + i]);
                                    if (!Double.isNaN(prev)) gMax = Math.max(gMax, Math.abs(st.t[q] - prev) / grid.dz[k]);
                                    prev = st.t[q];
                                }
                            }
                        profDump("yr=" + yr + " si=" + si);
                        if (F3_T0 == 0L) F3_T0 = System.currentTimeMillis();
                        System.out.println(String.format(java.util.Locale.ROOT,
                                "F3S yr=%d si=%d t=%.1fs maxT=%.4e maxS=%.4e maxUF=%.4e maxH=%.4e maxDTdz=%.4e",
                                yr, si, (System.currentTimeMillis() - F3_T0) / 1000.0,
                                tMax, sMax, uMax, hMax, gMax));
                    }
                    applyMomentum(grid, st);
                    WaterMassTransformation.applyG1(grid, st, forcing, th, 40);
                    traceWF(grid, st, "postMomentum", yr, si);
                    if (parent != null) OceanSponge.apply(grid, st, parent, spongeCells, !OceanSponge.OPEN_X);
                    st.fillDryGhosts();
                }
                if (DEBUG_FINITE) {
                    String bad = firstNonFinite(grid, st);
                    if (bad != null) System.out.println("NONFINITE yr=" + yr + " si=" + si + " " + bad);
                }
                if (DEBUG_SEASON_H) {
                    double hh = 0.0;
                    int hn = 0;
                    for (int j = 1; j < ny - 1; j++) {
                        double lat = Math.toDegrees(grid.latAt(j));
                        if (Math.abs(lat) < 60.0) continue;
                        for (int i = 0; i < nx; i++) {
                            if (!grid.isWet(i, j)) continue;
                            hh += st.mixedLayerDepth[j * nx + i];
                            hn++;
                        }
                    }
                    System.out.println("SEASONH si=" + si + " hiLatH=" + (hn > 0 ? hh / hn : 0.0));
                }
                traceWF(grid, st, "postSeasonEnd", yr, si);
                seasonResEnd(grid, st, si, nseas, AdvectionDiffusionSolver.SEASON_SECONDS);   // A3 诊断臂（默认关）
                // ★ 2026-11-06：存下**本季**的表层 T（每年覆盖 ⇒ 最后年的值即收敛后的年循环）。
                {
                    double[] snap = new double[n2];
                    for (int j = 0; j < ny; j++)
                        for (int i = 0; i < nx; i++)
                            if (grid.isWet(i, j)) snap[j * nx + i] = st.t[st.idx(i, j, 0)];
                    if (AdvectionDiffusionSolver.ICE_TRACE) {
                        for (int jj = 1; jj < ny - 1; jj++) {
                            if (Math.abs(Math.toDegrees(grid.latAt(jj))
                                    - AdvectionDiffusionSolver.ICE_TRACE_LAT) >= 1.0) continue;
                            for (int ii = 0; ii < nx; ii++) {
                                if (!grid.isWet(ii, jj)) continue;
                                int js2 = jj * nx + ii;
                                if (st.iceThickness[js2] <= 0.0) continue;
                                System.out.println(String.format(java.util.Locale.ROOT,
                                    "ICESNAP si=%d yr=%d i=%d T0=%.3f ice=%.3f hML=%.1f",
                                    si, yr, ii, snap[js2], st.iceThickness[js2], st.mixedLayerDepth[js2]));
                            }
                        }
                    }
                    seasSurf[si] = snap;
                    if (CELL_TRACE_ON) cellTrace(grid, st, si, yr, snap, "season");
                    // ★ 2026-11-23（年映射二分）：每季末抓一份预后场快照。
                    if (MAP_SEASON_CAPTURE != null) {
                        OceanState ss2 = new OceanState(grid);
                        copyPrognostic(st, ss2);
                        MAP_SEASON_CAPTURE.add(ss2);
                    }
                }
                // 年度累加
                for (int j = 0; j < ny; j++)
                    for (int i = 0; i < nx; i++) {
                        if (!grid.isWet(i, j)) continue;
                        int js = j * nx + i;
                        hSum[js] += st.mixedLayerDepth[js];
                        etaSum[js] += st.eta[js];
                        iceSum[js] += st.iceThickness[js];
                        iceAreaSum[js] += st.iceFraction[js];
                        iceFreshSum[js] += st.iceFreshThickness[js];
                        for (int k = 0; k < nz; k++) {
                            int q = st.idx(i, j, k);
                            double tv = st.t[q];
                            tSum[q] += tv;
                            sSum[q] += st.s[q];
                            if (tv < tMinYear[q]) tMinYear[q] = tv;
                            if (tv > tMaxYear[q]) tMaxYear[q] = tv;
                        }
                    }
            }
            // ★★ 2026-12-10（P1 修）：年映射的抓取点**移到 solve 的返回处**（见 LAST_STATE 之前）。
            //   旧抓取点在这里（季节循环后、年度平均/对流/重诊之前）⟹ M(x) 给的是**瞬时值**，
            //   而生产缓存 sol.state 是**处理完之后**的状态 ⟹ 两者不是同一个对象（P1）。
            if (DIAG_ICE_LEDGER) LEDGER_ICE_PRE.add(iceTilde(grid, st));
            // 年度平均
            for (int j = 0; j < ny; j++)
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    int js = j * nx + i;
                    hMean[js] = hSum[js] / nseas;
                    etaMean[js] = etaSum[js] / nseas;
                    iceMean[js] = iceSum[js] / nseas;
                    iceAreaMean[js] = iceAreaSum[js] / nseas;
                    iceFreshMean[js] = iceFreshSum[js] / nseas;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        tMean[q] = tSum[q] / nseas;
                        sMean[q] = sSum[q] / nseas;
                    }
                }
            if (DIAG_ICE_LEDGER) {
                double mt = 0.0;
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++)
                        if (grid.isWet(i, j)) mt += iceMean[j * nx + i] * Math.max(0.05, grid.cosLat(j));
                LEDGER_ICE_MEAN.add(mt);
            }
            if (yr > 0) {
                double maxRel = 0.0;
                int maxRelQ = -1;
                for (int q = 0; q < n3; q++) {
                    double diff = Math.abs(tMean[q] - prevT[q]);
                    double amp = tMaxYear[q] - tMinYear[q];
                    double rel = amp > 1.0e-6 ? diff / amp : diff;
                    if (rel > maxRel) { maxRel = rel; maxRelQ = q; }
                }
                LAST_REL_DT = maxRel;
                LAST_REL_DT_Q = maxRelQ;
            }
            // ★ 2026-11-17（B1）：每年的年均算完之后，可选地把深层替换成稳态解。
            if (DEEP_STEADY_ON) applyDeepSteady(grid, st);
            YEAR_T_MEAN.add(tMean.clone());
            double[] tr = PrognosticT.TRACE_SUM.clone();
            double[] trMl = {PrognosticT.TRACE_ML};
            YEAR_TRACE.add(new double[]{tr[0], tr[1], tr[2], tr[3], tr[4], tr[5], trMl[0]});
            double yearHeat = 0.0, yearSalt = 0.0, yearIce = 0.0;
            double yearHeatUp = 0.0, yearHeatDeep = 0.0;
            double instHeat = 0.0, instHeatWet = 0.0, meanHeatWet = 0.0;
            double yearHeatAll = 0.0;
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    int js = j * nx + i;
                    double w = Math.max(0.05, grid.cosLat(j));   // 2026-12-07: 几何唯一入口（PLANE ⟹ 1）
                    // ★ 2026-12-08（修 bug，N6「查到了就修复」）：热含量**只数湿层**。
                    //   旧循环跑到 nz，把海底以下的干格（幽灵值=最湿层）按满 dz 计入 ⟹
                    //   5 层水柱按 25 层算，热含量与年增量一起被放大，convRel 被稀释。
                    int wlk0 = Math.min(nz, grid.wetLayers[grid.idx(i, j)]);
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double hqAll = tMean[q] * grid.dz[k] * w;
                        yearHeatAll += hqAll;                       // 旧口径（对照）
                        yearSalt += sMean[q] * grid.dz[k] * w;      // 盐：本批不动
                        if (k < wlk0) {
                            yearHeat += hqAll;                      // 修正口径
                            if (grid.zCenter[k] < 2000.0) yearHeatUp += hqAll; else yearHeatDeep += hqAll;
                        }
                    }
                    yearIce += iceMean[js] * w;
                    // ★ 2026-12-08：干格（海底以下）不是海洋，两个累计都只数湿层。
                    int wlk = Math.min(nz, grid.wetLayers[grid.idx(i, j)]);
                    for (int k = 0; k < wlk; k++) {
                        int qk = st.idx(i, j, k);
                        instHeat += st.t[qk] * grid.dz[k] * w;
                        instHeatWet += st.t[qk] * grid.dz[k] * w;
                        meanHeatWet += tMean[qk] * grid.dz[k] * w;
                    }
                }
            YEAR_HEAT.add(yearHeat);
            YEAR_HEAT_LEGACY.add(yearHeatAll);
            YEAR_INST.add(instHeat);
            YEAR_INST_WET.add(instHeatWet);
            YEAR_HEAT_WET.add(meanHeatWet);
            if (AdvectionDiffusionSolver.QCELL_DIAG && AdvectionDiffusionSolver.QCELL_J != null) {
                double qsum = 0.0;
                for (int j2 = 1; j2 < ny - 1; j2++) {
                    double ar = grid.cellAreaM2(j2);
                    for (int i2 = 0; i2 < nx; i2++) {
                        if (!grid.isWet(i2, j2)) continue;
                        double v = AdvectionDiffusionSolver.QCELL_J[j2 * nx + i2];
                        if (Double.isFinite(v)) qsum += v * ar;
                    }
                }
                YEAR_QCELL.add(qsum);
            }
            if (YEAR_OHC) {
                System.out.println("YEAR_HEAT y=" + yearsRun + " heat=" + yearHeat
                        + " up=" + yearHeatUp + " deep=" + yearHeatDeep + " sumW=" + sumWOf(grid));
            }
            YEAR_HEAT_UP.add(yearHeatUp);
            YEAR_HEAT_DEEP.add(yearHeatDeep);
            YEAR_SALT.add(yearSalt);
            YEAR_ICE.add(yearIce);
            maxDT = 0.0;
            double maxDS = 0.0;
            LAST_MAX_DT_Q = -1;
            if (yr > 0) {
                double[] dts = new double[n3];
                LAST_RESID = new double[n3];
                LAST_RESID_SIGNED = new double[n3];
                int m = 0;
                for (int j = 1; j < ny - 1; j++)
                    for (int i = 0; i < nx; i++) {
                        if (!grid.isWet(i, j)) continue;
                        for (int k = 0; k < nz; k++) {
                            int q = st.idx(i, j, k);
                            double dT = Math.abs(tMean[q] - prevT[q]);
                            dts[m++] = dT;
                            LAST_RESID[q] = dT;
                            LAST_RESID_SIGNED[q] = tMean[q] - prevT[q];
                            if (dT > maxDT) { maxDT = dT; LAST_MAX_DT_Q = q; }
                            maxDS = Math.max(maxDS, Math.abs(sMean[q] - prevS[q]));
                        }
                    }
                java.util.Arrays.sort(dts, 0, m);
                YEAR_RESID_P50.add(m > 0 ? dts[(int) (0.50 * (m - 1))] : 0.0);
                YEAR_RESID_P90.add(m > 0 ? dts[(int) (0.90 * (m - 1))] : 0.0);
                YEAR_RESID_P99.add(m > 0 ? dts[(int) (0.99 * (m - 1))] : 0.0);
            }
            yearsRun = yr + 1;
            // ★ 2026-11-11：封存这一年的逐项热量账（默认关时是空操作）。
            //   必须在 yr==0 也执行，否则 1 年跑不出账本。
            DeepBudget.closeYear(grid, st);
            // ★ 2026-11-23（物理自洽第一诊断）：账本预测的温度变化 vs 实际变化。
            //   账本 = 逐项热收支（K·m/年），除以体积即「按账本这一年该变多少 K」；
            //   实际 = tAll 的年际差。两者相等 ⟹ 离散收支闭合（没有未记账的热源）。
            //   纯诊断：DeepBudget.ON=false 时一行都不执行。
            if (DeepBudget.ON) {
                int yl = DeepBudget.years() - 1;
                double totVol = 0.0;
                for (int bb = 0; bb < DeepBudget.NB; bb++)
                    for (int kk2 = 0; kk2 < grid.nz; kk2++) totVol += DeepBudget.volume(bb, kk2);
                double predT = totVol > 0.0 ? DeepBudget.residualSum(yl) / totVol : Double.NaN;
                double actT = yl > 0 ? DeepBudget.tAll(yl) - DeepBudget.tAll(yl - 1) : Double.NaN;
                System.out.println("DEEPBUDGET y=" + yearsRun
                        + " predT=" + predT + " actT=" + actT
                        + " tDeep=" + DeepBudget.tDeep(yl) + " tAll=" + DeepBudget.tAll(yl));
            }
            LAST_MAX_DT = maxDT;
            LAST_MAX_DS = maxDS;
            if (yr > 0 && Boolean.getBoolean("eoh.debugresid") && LAST_MAX_DT_Q >= 0) {
                int q = LAST_MAX_DT_Q;
                int kk = q / n2, rr = q % n2, jj = rr / grid.nx, ii = rr % grid.nx;
                int qs = jj * grid.nx + ii;
                System.out.println("RESID_Q y=" + (yr + 1) + " q=" + q
                        + " i=" + ii + " j=" + jj + " k=" + kk
                        + " lat=" + grid.latAt(jj) + " T=" + st.t[q] + " S=" + st.s[q]
                        + " iceA=" + st.iceFraction[qs]
                        + " h=" + st.iceActualThickness(ii, jj)
                        + " snow=" + st.snowThickness[qs]
                        + " Tprev=" + prevT[q] + " Tnow=" + tMean[q]
                        + " Sprev=" + prevS[q] + " Snow=" + sMean[q]
                        + " mld=" + st.mixedLayerDepth[qs]
                        + " wF=" + st.wF[q] + " uF=" + st.uF[q] + " vF=" + st.vF[q]);
            }
            // ★ 2026-11-10（套件并入 DEEPGATE）：12 年 spin-up 中途不打印会被
            //   rerun_acceptance.ps1 的 1800 s 空闲看门狗判 TIMEOUT。逐年一行 ~4 分钟。
            if (SEASONAL_YEARS > 1) {
                // ★ 2026-11-23（C 项，纯诊断）：把四个收敛指标一起打出来 ——
                //   convRel  = |ΔH/H|          （生产判据，全球总量，太松）
                //   relDT    = max|ΔT年均| / 季节振幅   （**物理上最像"稳态"的那个**，已在算但没用于收敛）
                //   upRel / deepRel = 上层(z<2000m) / 深层(z>=2000m) 热含量的年相对变化
                //   用来回答"到底哪一层在漂"。此行**不改变任何计算**。
                double upRel = Double.NaN, deepRel = Double.NaN;
                int nh = YEAR_HEAT_UP.size();
                if (nh >= 2) {
                    double u1 = YEAR_HEAT_UP.get(nh - 1), u0 = YEAR_HEAT_UP.get(nh - 2);
                    upRel = Math.abs(u1 - u0) / Math.max(1.0e-12, Math.abs(u1));
                    double d1 = YEAR_HEAT_DEEP.get(nh - 1), d0 = YEAR_HEAT_DEEP.get(nh - 2);
                    deepRel = Math.abs(d1 - d0) / Math.max(1.0e-12, Math.abs(d1));
                    // 2026-11-25: LAST_CONV_REL was declared but never assigned (dead NaN diagnostic).
                    // Its documented definition is |ΔH/H| over the whole column: fill it from the
                    // per-year heat contents that are already being tracked.
                    double h1 = u1 + d1, h0 = u0 + d0;
                    LAST_CONV_REL = Math.abs(h1 - h0) / Math.max(1.0e-12, Math.abs(h1));
                }
                if (YEAR_HEAT_LEGACY.size() >= 2) {
                    int nl = YEAR_HEAT_LEGACY.size();
                    double a1 = YEAR_HEAT_LEGACY.get(nl - 2), a2 = YEAR_HEAT_LEGACY.get(nl - 1);
                    System.out.println("YEAR_PROGRESS_LEGACY y=" + yearsRun + " convRelLegacy="
                            + (Math.abs(a2 - a1) / Math.max(1.0e-12, Math.abs(a2))));
                }
                System.out.println("YEAR_PROGRESS y=" + yearsRun
                        + " tSec=" + ((System.currentTimeMillis() - tSolve0) / 1000)
                        + " maxDT=" + maxDT + " maxDS=" + maxDS
                        + " convRel=" + LAST_CONV_REL
                        + " relDT=" + LAST_REL_DT
                        + " rmsT=" + LAST_RMS_T
                        + " upRel=" + upRel
                        + " deepRel=" + deepRel);
            }
            LAST_RESID_T = maxDT;
            LAST_RESID_S = maxDS;
            LAST_YEARS_RUN = yearsRun;
            System.arraycopy(tMean, 0, prevT, 0, n3);
            System.arraycopy(sMean, 0, prevS, 0, n3);
            // ★★★★★ 2026-11-23（平衡解改造，A 路线）：**判据换成面积加权 RMS_T**。
            //
            //   为什么不用旧的两种判据：
            //   · 逐点 maxDT：被少数年际振荡格点支配（实测长期停在 1.8 K），永远不收敛；
            //   · 全球热含量 |dH/H|：被深层拖着，平台在 1.4e-4（要 ~50 年），且对局部不敏感。
            //   · 面积加权 RMS_T = sqrt( Σ w·(ΔT)² / Σ w )：与"整体是否稳态"一致，
            //     实测从 0.375 K 稳定降到 0.111 K（14 年），是本世界真正会收敛的量。
            double rms = 0.0, sw = 0.0;
            for (int j = 1; j < ny - 1; j++) {
                double w = Math.max(0.05, grid.cosLat(j));
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    for (int k = 0; k < nz; k++) {
                        int q = st.idx(i, j, k);
                        double d = st.t[q] - yearT0[q];
                        rms += w * d * d;
                        sw += w;
                    }
                }
            }
            rms = sw > 0.0 ? Math.sqrt(rms / sw) : 0.0;
            LAST_RMS_T = rms;
            System.arraycopy(st.t, 0, yearT0, 0, n3);   // 下一年的参照 = 今年年末状态
            if (yr >= 1 && rms < SEASONAL_RMS_TOL) {
                LAST_YEARS_RUN = yearsRun;
                break;
            }
        }

        // 最后一年平均写入状态
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++) {
                if (!grid.isWet(i, j)) continue;
                int js = j * nx + i;
                st.mixedLayerDepth[js] = hMean[js];
                st.eta[js] = etaMean[js];
                // ★ 2026-11-14（C1b 回滚）：状态 = 年平均（与 T/S 同口径），否则 iceFraction 与冰厚不自洽（P484 实测 FAIL）。
                //   年均不是「丢冰」：它是把耦合轨迹做年平均；真正的缺口是【融冰没记淡水 + 表面融冰没触发】（C1a/C0）。
                st.iceThickness[js] = iceMean[js];
                st.iceFreshThickness[js] = iceFreshMean[js];
                if (ROUTE_B_AREA_ON) {
                    st.iceFraction[js] = Math.min(1.0, Math.max(0.0, iceAreaMean[js]));
                } else if (ICE_FRACTION_FROM_MEAN) {
                    st.iceFraction[js] = Math.min(1.0, Math.max(0.0, iceMean[js])
                            / com.EyeOfHarmonyBuffer.sim.atmos.Radiation.H_ICE_REF);
                }
                // A-2: same guard on the final annual-mean writeback.
                if (st.iceThickness[js] <= 1.0e-9) { st.iceThickness[js] = 0.0; st.iceFraction[js] = 0.0; }
                for (int k = 0; k < nz; k++) {
                    int q = st.idx(i, j, k);
                    st.t[q] = tMean[q];
                    st.s[q] = sMean[q];
                }
            }
        // ★ 2026-12-11（P21-c）：上面把冰厚写成**年平均**（`st.iceThickness = iceMean`），
        //   但 ITD 档位还停在最后一季 ⟹ 下一年第一次 `syncToState` 会用档位把年平均**覆盖回去**
        //   （实测 ICESALT：季初 bulk 59.37 vs 档位 64.13，差 4.76 m = 季节振幅；账本首季 gap 同值）。
        //   把档位按比例对齐到 bulk（保持厚度分布形状）；纯账目修正，不引入任何新常数。
        if (AdvectionDiffusionSolver.PHASE2) {
            st.itd.reconcileToBulk(st);
            st.itd.alignFreshToBulk(st);
        }
        // ★ 2026-11-02：h 用最终年平均 T/S 重诊（逐季平均的 h 与 T/S 不自洽）。
        // ★ 2026-11-11：收尾先做一次对流调整，再重诊 h（保证报出的状态静力稳定）。
        AdvectionDiffusionSolver.convectiveAdjust(grid, st);
        AdvectionDiffusionSolver.diagnoseMixedLayer(grid, st);
        if (DIAG_ICE_LEDGER) snapshotTerms();
        // 用年平均 T/S 重算流场：先清零斜压场，再把 u/v 重置为正压基态
        java.util.Arrays.fill(st.vBaroclinic, 0.0);
        java.util.Arrays.fill(st.w, 0.0);
        baro = BarotropicSolver.update(grid, st, periodic, (nseas == 1) ? theta : 0.0, parent);
        traceWF(grid, st, "yearEndPostBaro", -1, -1);
        if (AdvectionDiffusionSolver.FREEZE_SURFACE_ON) {
            for (int j = 1; j < ny - 1; j++)
                for (int i = 0; i < nx; i++) {
                    if (!grid.isWet(i, j)) continue;
                    int q0 = st.idx(i, j, 0);
                    double tf = FreezingPoint.kelvin(st.s[q0]);
                    // ★ 2026-11-18（A3）：年末这次"加热到冰点"同样没记账，一并补上（只动账本）。
                    double tOld = st.t[q0];
                    if (tOld < tf) {
                        st.t[q0] = tf;
                        if (DeepBudget.ON) DeepBudget.add(DeepBudget.band(grid, j), DeepBudget.T_ML, 0,
                                (tf - tOld) * grid.dz[0] * Math.max(0.05, grid.cosLat(j)));
                    }
                }
        }
        applyMomentum(grid, st);
        WaterMassTransformation.applyG1(grid, st, forcing, (nseas == 1) ? theta : 0.0, 40);
        traceWF(grid, st, "yearEndPostMomentum", -1, -1);
        if (AdvectionDiffusionSolver.EKMAN_UPWELL_ON) {
            AdvectionDiffusionSolver.applyEkmanFlow(grid, st, periodic, 0.0);
        }
        if (parent != null) OceanSponge.apply(grid, st, parent, spongeCells, !OceanSponge.OPEN_X);
        st.fillDryGhosts();

        // ★ 2026-11-04（A6）：内部冰点投影进生产路径。
        //   球面+地形生产配置实测有 19 个格点在年平均后仍低于 Tf（GATE_NOHT_T_GE_TF=FAIL）——
        //   与 A3 在稳态路径收掉的 4 格同类：PrognosticT 子步内钳制，但年平均/后续 S 更新会留下残差。
        //   投影只钉温度并记账（INTERIOR_FREEZE_ICE_ON 默认关：把亏损记成表面冰会失控，A3 已实测否决）。
        if (AdvectionDiffusionSolver.INTERIOR_FREEZE_ON) {
            AdvectionDiffusionSolver.applyInteriorFreezing(grid, st);
            st.fillDryGhosts();   // 投影改了海底格 ⟹ 干格拷贝同步，避免读到投影前的旧值
        }

        if (CELL_TRACE_ON) cellTrace(grid, st, -1, -1, null, "final");
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++)
                if (grid.isWet(i, j)) surfaceT[j * nx + i] = st.t[st.idx(i, j, 0)];
        // 2026-11-20（D1b/B1）：解完立刻撤掉沃克入口，避免影响后续世界侧调用。
        Atmosphere.WALKER_PROVIDER = null;
        traceWF(grid, st, "yearEndFinal", -1, -1);

        // ★ 2026-11-04（A6）：键带网格身份（sphere/维度/bathyMask）——换网格不再命中旧解。
        OceanCacheKey key = OceanCacheKey.of(grid, worldSeed, landVersion, SOLVER_VERSION, season);
        double psiMin = 0.0, psiMax = 0.0;
        for (int j = 0; j < ny; j++) {
            for (int i = 0; i < nx; i++) {
                if (!grid.isWet(i, j)) continue;
                double p = st.psi[grid.idx(i, j)];
                if (p < psiMin) psiMin = p;
                if (p > psiMax) psiMax = p;
            }
        }
        // ★ 2026-11-03：口径统一——MOC = max|ψ(y,z)| × 湿段宽度（BaroclinicFlow.LAST_MOC）。
        // 旧式用【正压】2D ψ 的 (max−min)/1e6，漏了湿宽且混用了正压/斜压两套 ψ ⟹ 报告 0.1 Sv（实际 141）。
        // ★ 2026-11-04（A2）：宽度改 cos 加权 + 按【最宽盆地】取（BaroclinicFlow 里有完整说明）。
        // 同相上界见 LAST_MOC_ZONAL；盆地无关的 ψ 峰值见 LAST_PSI_MAX。
        double mocSv = R3Momentum.ON ? R3Momentum.LAST_MOC_SV : BaroclinicFlow.LAST_MOC;
        LAST_STATE = st;
        // ★★ 2026-12-10（P1 修）：M(x) 抓的就是**本方法返回的那个状态**（与缓存同一对象、同一时刻）。
        //   验收：M(x) 的每个变量与 sol.state 逐位相同。
        if (MAP_CAPTURE != null) {
            OceanState snap = new OceanState(grid);
            copyPrognostic(st, snap);
            MAP_CAPTURE.add(snap);
        }
        return new OceanSolution(key, st, surfaceT,
            baro.iterations, adv == null ? 0 : adv.iterations,
            baro.residual, adv == null ? 0.0 : adv.residual,
            psiMin, psiMax, mocSv,
            sBudget, sBudget, seasSurf);
    }


    /** ★ 2026-11-27（P1 盐收支取证）：逐 stage 打印总盐。默认 false ⟹ 逐位不变。 */
    public static boolean SALT_TRACE = false;

    /** 体积加权总盐 Σ area*dz*S（psu*m^3 的量级），只用于诊断。 */
    public static double saltTotal(OceanGrid g, OceanState st) {
        double s = 0;
        for (int j = 0; j < g.ny; j++) {
            double ar = g.cellAreaM2(j);
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(g.nz, g.wetLayers[g.idx(i, j)]);
                for (int k = 0; k < wl; k++) s += ar * g.dz[k] * st.s[st.idx(i, j, k)];
            }
        }
        return s;
    }

    /** Copy a full OceanState into another state on the same grid (diagnostic annual map). */
    public static void copyState(OceanState src, OceanState dst) {
        if (src.grid.nx != dst.grid.nx || src.grid.ny != dst.grid.ny || src.grid.nz != dst.grid.nz) {
            throw new IllegalArgumentException("state grid mismatch");
        }
        System.arraycopy(src.t, 0, dst.t, 0, src.t.length);
        System.arraycopy(src.s, 0, dst.s, 0, src.s.length);
        System.arraycopy(src.u, 0, dst.u, 0, src.u.length);
        System.arraycopy(src.v, 0, dst.v, 0, src.v.length);
        System.arraycopy(src.w, 0, dst.w, 0, src.w.length);
        System.arraycopy(src.vBaroclinic, 0, dst.vBaroclinic, 0, src.vBaroclinic.length);
        System.arraycopy(src.uBaroclinic, 0, dst.uBaroclinic, 0, src.uBaroclinic.length);
        System.arraycopy(src.eta, 0, dst.eta, 0, src.eta.length);
        System.arraycopy(src.surfaceLayer, 0, dst.surfaceLayer, 0, src.surfaceLayer.length);
        System.arraycopy(src.mixedLayerDepth, 0, dst.mixedLayerDepth, 0, src.mixedLayerDepth.length);
        System.arraycopy(src.hTOld, 0, dst.hTOld, 0, src.hTOld.length);
        System.arraycopy(src.hTNew, 0, dst.hTNew, 0, src.hTNew.length);
        System.arraycopy(src.iceFraction, 0, dst.iceFraction, 0, src.iceFraction.length);
        System.arraycopy(src.iceThickness, 0, dst.iceThickness, 0, src.iceThickness.length);
        System.arraycopy(src.snowThickness, 0, dst.snowThickness, 0, src.snowThickness.length);
        System.arraycopy(src.iceFreshThickness, 0, dst.iceFreshThickness, 0, src.iceFreshThickness.length);
        System.arraycopy(src.iceU, 0, dst.iceU, 0, src.iceU.length);
        System.arraycopy(src.iceV, 0, dst.iceV, 0, src.iceV.length);
        System.arraycopy(src.sig1, 0, dst.sig1, 0, src.sig1.length);
        System.arraycopy(src.sig2, 0, dst.sig2, 0, src.sig2.length);
        System.arraycopy(src.sig12, 0, dst.sig12, 0, src.sig12.length);
        System.arraycopy(src.iceSaltFlux, 0, dst.iceSaltFlux, 0, src.iceSaltFlux.length);
        System.arraycopy(src.snowMeltFlux, 0, dst.snowMeltFlux, 0, src.snowMeltFlux.length);
        System.arraycopy(src.iceFreshFlux, 0, dst.iceFreshFlux, 0, src.iceFreshFlux.length);
        System.arraycopy(src.iceReturnFreshWater, 0, dst.iceReturnFreshWater, 0, src.iceReturnFreshWater.length);
        System.arraycopy(src.snowToIceSeason, 0, dst.snowToIceSeason, 0, src.snowToIceSeason.length);
        System.arraycopy(src.psi, 0, dst.psi, 0, src.psi.length);
        System.arraycopy(src.uF, 0, dst.uF, 0, src.uF.length);
        System.arraycopy(src.vF, 0, dst.vF, 0, src.vF.length);
        System.arraycopy(src.wF, 0, dst.wF, 0, src.wF.length);
        for (int c = 0; c < IceThicknessDistribution.NCAT; c++) {
            System.arraycopy(src.itd.area[c], 0, dst.itd.area[c], 0, src.itd.area[c].length);
            System.arraycopy(src.itd.volume[c], 0, dst.itd.volume[c], 0, src.itd.volume[c].length);
            System.arraycopy(src.itd.snow[c], 0, dst.itd.snow[c], 0, src.itd.snow[c].length);
            System.arraycopy(src.itd.fresh[c], 0, dst.itd.fresh[c], 0, src.itd.fresh[c].length);
        }
        dst.itd.initialized = src.itd.initialized;
    }

    /** 定位第一个非有限格（DEBUG_FINITE 用；默认路径零开销）。 */
    // ==================================================================================
    // B1：深层稳态（逐列、定常、平流-扩散；见 DEEP_STEADY_ON 的 javadoc）
    // ==================================================================================
    /** 公开给探针（与 {@code zonalGrad} 同理：让探针测的就是生产用的那份实现）。 */
    public static void applyDeepSteady(OceanGrid g, OceanState st) {
        LAST_DEEP_COLS = 0;
        LAST_DEEP_SKIP = 0;
        int nx = g.nx, ny = g.ny, nz = g.nz;
        double[] A = new double[nz * nz];
        double[] b = new double[nz];
        double[] x = new double[nz];
        for (int j = 1; j < ny - 1; j++)
            for (int i = 0; i < nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = Math.min(nz, g.wetLayers[g.idx(i, j)]);
                int k0 = -1;
                for (int k = 0; k < wl; k++) if (g.zCenter[k] >= DEEP_STEADY_Z0) { k0 = k; break; }
                if (k0 <= 0 || wl - k0 < 2) continue;
                int m = wl - k0;
                java.util.Arrays.fill(A, 0.0);
                java.util.Arrays.fill(b, 0.0);
                for (int a = 0; a < m; a++) {
                    int k = k0 + a;
                    addFace(A, b, m, a, +1.0, g, st, i, j, k - 1, k, k0);              // F_top
                    addFace(A, b, m, a, -1.0, g, st, i, j, k, (k + 1 < wl) ? k + 1 : -1, k0); // -F_bot
                }
                if (!solveDense(A, b, x, m)) { LAST_DEEP_SKIP++; continue; }
                boolean ok = true;
                for (int a = 0; a < m; a++) if (!Double.isFinite(x[a]) || x[a] < 200.0 || x[a] > 400.0) ok = false;
                if (!ok) { LAST_DEEP_SKIP++; continue; }      // 病态列：保持原值，不污染状态
                for (int a = 0; a < m; a++) {
                    int k = k0 + a;
                    double tf = com.EyeOfHarmonyBuffer.sim.ocean.FreezingPoint.kelvin(st.s[st.idx(i, j, k)]);
                    st.t[st.idx(i, j, k)] = Math.max(tf, x[a]);
                }
                LAST_DEEP_COLS++;
            }
    }

    /**
     * 把一个面（cell lo 与 hi 之间）的【向上】通量加入平衡式：F = w·T_up − K·(T_lo−T_hi)/dzd。
     * hi &lt; 0 表示海底面（绝热 ⟹ 通量为 0）。lo &lt; k0 时 T_lo 是 Dirichlet，移到右端项。
     */
    private static void addFace(double[] A, double[] b, int m, int row, double sign,
                                OceanGrid g, OceanState st, int i, int j, int lo, int hi, int k0) {
        if (hi < 0) return;
        if (lo < 0) return;
        double wlo = st.w[st.idx(i, j, lo)], whi = st.w[st.idx(i, j, hi)];
        double w = 0.5 * (wlo + whi);
        double dzd = 0.5 * (g.dz[lo] + g.dz[hi]);
        double kk = 0.5 * (AdvectionDiffusionSolver.kvAt(g, st, i, j, lo)
                         + AdvectionDiffusionSolver.kvAt(g, st, i, j, hi));
        double cLo, cHi;
        if (w > 0.0) { cLo = -kk / dzd; cHi = w + kk / dzd; }
        else         { cLo = w - kk / dzd; cHi = kk / dzd; }
        if (lo >= k0) A[row * m + (lo - k0)] += sign * cLo;
        else b[row] -= sign * cLo * st.t[st.idx(i, j, lo)];
        A[row * m + (hi - k0)] += sign * cHi;
    }

    /** 小规模稠密解（带部分主元）；奇异时返回 false，调用方保持原值。 */
    private static boolean solveDense(double[] A, double[] b, double[] x, int m) {
        for (int c = 0; c < m; c++) {
            int piv = c;
            double best = Math.abs(A[c * m + c]);
            for (int r = c + 1; r < m; r++) {
                double v = Math.abs(A[r * m + c]);
                if (v > best) { best = v; piv = r; }
            }
            if (!(best > 1.0e-30)) return false;
            if (piv != c) {
                for (int k2 = 0; k2 < m; k2++) {
                    double tmp = A[c * m + k2]; A[c * m + k2] = A[piv * m + k2]; A[piv * m + k2] = tmp;
                }
                double tb = b[c]; b[c] = b[piv]; b[piv] = tb;
            }
            for (int r = c + 1; r < m; r++) {
                double f = A[r * m + c] / A[c * m + c];
                if (f == 0.0) continue;
                for (int k2 = c; k2 < m; k2++) A[r * m + k2] -= f * A[c * m + k2];
                b[r] -= f * b[c];
            }
        }
        for (int r = m - 1; r >= 0; r--) {
            double s = b[r];
            for (int c = r + 1; c < m; c++) s -= A[r * m + c] * x[c];
            x[r] = s / A[r * m + r];
        }
        return true;
    }

    private static String firstNonFinite(OceanGrid g, OceanState st) {
        for (int j = 1; j < g.ny - 1; j++)
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    if (!Double.isFinite(st.t[q]) || !Double.isFinite(st.s[q])
                            || !Double.isFinite(st.u[q]) || !Double.isFinite(st.v[q])
                            || !Double.isFinite(st.w[q]))
                        return "i=" + i + " j=" + j + " k=" + k + " wl=" + wl
                                + " t=" + st.t[q] + " s=" + st.s[q]
                                + " u=" + st.u[q] + " v=" + st.v[q] + " w=" + st.w[q]
                                + " h=" + st.mixedLayerDepth[j * g.nx + i];
                }
                int js = j * g.nx + i;
                if (!Double.isFinite(st.mixedLayerDepth[js]) || !Double.isFinite(st.iceThickness[js])
                        || !Double.isFinite(st.eta[js]))
                    return "i=" + i + " j=" + j + " surface h=" + st.mixedLayerDepth[js]
                            + " ice=" + st.iceThickness[js] + " eta=" + st.eta[js];
            }
        return null;
    }

    /** DEFAULT-OFF diagnostic only: where does wF become nonzero? eoh.wf.trace=true */
    private static void traceWF(OceanGrid g, OceanState st, String where, int yr, int si) {
        if (!Boolean.getBoolean("eoh.wf.trace")) return;
        double maxW = 0.0, maxWF = 0.0, sumDeepWF = 0.0, sumDeepW = 0.0, maxWFTz = 0.0;
        double maxNetV = 0.0, maxNetVF = 0.0;
        int jNetV = -1, jNetVF = -1;
        int nDeep = 0;
        for (int j = 1; j < g.ny - 1; j++) {
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                double depth = 0.0;
                for (int k = 0; k < wl; k++) {
                    depth += g.dz[k];
                    int q = st.idx(i, j, k);
                    double w = st.w[q], wf = st.wF[q];
                    if (!Double.isFinite(w) || !Double.isFinite(wf)) continue;
                    maxW = Math.max(maxW, Math.abs(w));
                    maxWF = Math.max(maxWF, Math.abs(wf));
                if (depth > 1000.0) {
                        sumDeepWF += Math.abs(wf);
                        sumDeepW += Math.abs(w);
                        nDeep++;
                        if (k + 1 < wl) {
                            double gt = (st.t[q] - st.t[st.idx(i, j, k + 1)]) / g.dz[k];
                            maxWFTz = Math.max(maxWFTz, Math.abs(wf * gt));
                        }
                    }
                }
            }
        }
        for (int j = 1; j < g.ny - 1; j++) {
            double netV = 0.0, netVF = 0.0;
            for (int i = 0; i < g.nx; i++) {
                if (!g.isWet(i, j)) continue;
                int wl = g.wetLayers[g.idx(i, j)];
                for (int k = 0; k < wl; k++) {
                    int q = st.idx(i, j, k);
                    double cf = 0.5 * (g.cosLat(j) + g.cosLat(Math.min(g.ny - 1, j + 1)));
                    if (Double.isFinite(st.v[q])) netV += st.v[q] * g.dx * g.cosLat(j) * g.dz[k];
                    if (Double.isFinite(st.vF[q])) netVF += st.vF[q] * g.dx * cf * g.dz[k];
                }
            }
            if (Math.abs(netV) > Math.abs(maxNetV)) { maxNetV = netV; jNetV = j; }
            if (Math.abs(netVF) > Math.abs(maxNetVF)) { maxNetVF = netVF; jNetVF = j; }
        }
        double dWF = nDeep > 0 ? sumDeepWF / nDeep : 0.0;
        double dW = nDeep > 0 ? sumDeepW / nDeep : 0.0;
        System.out.println(String.format(java.util.Locale.ROOT,
                "WFTRACE where=%s yr=%d si=%d max|w|=%.3e max|wF|=%.3e deepMean|w|=%.3e deepMean|wF|=%.3e max|wFTz|=%.3e",
                where, yr, si, maxW, maxWF, dW, dWF, maxWFTz));
        System.out.println(String.format(java.util.Locale.ROOT,
                "WFTRACE-TRANSPORT where=%s yr=%d si=%d maxNetV=%.3f Sv (j=%d) maxNetVF=%.3f Sv (j=%d)",
                where, yr, si, maxNetV / 1.0e6, jNetV, maxNetVF / 1.0e6, jNetVF));
    }
}
