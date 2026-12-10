package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/**
 * ★ 2026-12-07（T2）：**逐格、逐项的收支账本**（默认 OFF，OFF 时零开销、逐位不变）。
 *
 * <p>与 {@link DeepBudget} 的区别：DeepBudget 是「纬度带 × 深度层」，本类是**每一格**。
 *
 * <h3>为什么必须两种埋点方式并存</h3>
 * <ul>
 *   <li><b>显式项</b>（ML 重写、对流交换、冻结钉扎、Ekman 恢复）：在写点直接记增量；</li>
 *   <li><b>隐式解</b>（垂向扩散 / 平流-扩散 SOR / 自由面）：**没有逐表达式增量**，
 *       内部每次迭代的 {@code st.t[q]=nv} 是迭代值不是物理倾向 ⟹ 只能**在整个求解调用前后做差**。</li>
 * </ul>
 * 前者按行记账、后者按调用记账，两者相加才是完整的逐项账本。
 *
 * <h3>残差</h3>
 * <pre>
 *   R_T[q] = (T_end[q] - T_start[q]) - Σ_terms ACC_T[term][q]
 * </pre>
 * 它是**没有被任何已命名项解释的部分**。若某个物理过程忘了埋点，R 会立刻显现 ⟹ 账本自检。
 */
public final class CellBudget {

    private CellBudget() {}

    /** 总开关。默认 false ⟹ 不分配、不进哈希、不动任何物理量。 */
    public static boolean ON = false;

    // ---------------- 温度项 ----------------
    public static final int T_ADV    = 0;   // 三维平流（显式部分）
    public static final int T_SOLVE  = 1;   // 隐式求解（平流-扩散 / 垂向扩散 / 自由面）净效果
    public static final int T_SRC    = 2;   // 短波穿透源
    public static final int T_ML     = 3;   // 混合层重写 / 夹卷 / 表面松弛
    public static final int T_EKMAN  = 4;   // Ekman 上涌的 ML 水平平流写回
    public static final int T_CONV   = 5;   // 对流调整 / 成对混合
    public static final int T_FRZ    = 6;   // 冻结钉扎 / 内部冻结投影
    public static final int T_ICE    = 7;   // 冰-海热量交换（融冰取热）
    public static final int T_DIFF   = 8;   // 扩散（稳态方程项，在解上求值）
    public static final int NT = 9;

    public static final String[] NAME = {
        "T_ADV", "T_SOLVE", "T_SRC", "T_ML", "T_EKMAN", "T_CONV", "T_FRZ", "T_ICE", "T_DIFF"
    };

    // ---------------- 盐度项（同构） ----------------
    public static final int S_ADV = 0, S_DIFF = 1, S_ML = 2, S_EKMAN = 3,
            S_CONV = 4, S_FRZ = 5, S_ICE = 6, S_SURF = 7, S_CLIP = 8, NS = 9;

    public static final String[] SNAME = {
        "S_ADV", "S_DIFF", "S_ML", "S_EKMAN", "S_CONV", "S_FRZ", "S_ICE", "S_SURF", "S_CLIP"
    };

    // ---------------- 水量项（时间推进，单位 kg/m^2 累计） ----------------
    public static final int W_SURF = 0;   // P - E（含径流），由强迫给出
    public static final int W_ICE  = 1;   // 冰/雪融化或冻结并入的淡水
    public static final int NW = 2;
    public static final String[] WNAME = {"W_SURF", "W_ICE"};

    /** 动量残差：投影后逐格的散度（约束残差，不是收支）。 */
    private static double[] momDiv = new double[0];
    private static double[][] accW = new double[NW][];

    private static double[][] accT = new double[NT][];
    private static double[][] accS = new double[NS][];
    private static double[] snapT, snapS;

    public static void begin(OceanState st) {
        if (!ON) return;
        int n = st.t.length;
        accT = new double[NT][n];
        accS = new double[NS][n];
        snapT = new double[n];
        snapS = new double[n];
        momDiv = new double[n];
        int n2 = st.iceFraction.length;
        accW = new double[NW][n2];
    }

    /** 动量残差：投影后的散度（**覆盖**写，因为它是"当前解"的约束残差，不是累计量）。 */
    /** 填充次数（验证动量残差是否真的写进去了）。 */
    public static long MOM_FILLS = 0;

    /** 水量项：逐格累计（kg/m^2）。 */
    public static void addW(int term, int js, double kgm2) {
        if (ON && kgm2 != 0.0) accW[term][js] += kgm2;
    }

    public static String reportW() {
        if (!ON) return "water: off";
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < NW; k++) {
            double s = 0.0;
            for (double v : accW[k]) s += v;
            sb.append(String.format(java.util.Locale.ROOT, "%-10s %14.6e kg/m2%n", WNAME[k], s));
        }
        return sb.toString();
    }

    /**
     * 动量残差：**保留全年最坏的一次**（绝对值最大），而不是最后一次覆盖。
     *
     * <p>原因：投影一年调用十几次，最后一次往往发生在所有清理之后、散度本来就接近 0，
     * 覆盖写会把真正有意义的峰值抹掉（实测：覆盖写永久得到 0）。
     */
    public static void setMomDiv(int q, double v) {
        if (!ON) return;
        MOM_FILLS++;
        if (Math.abs(v) > Math.abs(momDiv[q])) momDiv[q] = v;
    }

    /** 只读：投影后散度的最大值（供探针判门；`ON=false` 时返回 0）。 */
    public static double momDivMax() {
        if (!ON) return 0.0;
        double m = 0.0;
        for (double v : momDiv) m = Math.max(m, Math.abs(v));
        return m;
    }

    public static String reportMom() {
        if (!ON) return "mom: off";
        double mx = 0.0, s2 = 0.0, sum = 0.0;
        for (double v : momDiv) { mx = Math.max(mx, Math.abs(v)); s2 += v * v; sum += v; }
        return String.format(java.util.Locale.ROOT,
                "R_mom(div)  max=%.6e  rms=%.6e  sum=%.6e  (n=%d)", mx, Math.sqrt(s2 / momDiv.length), sum, momDiv.length);
    }

    /** 显式项：记一格一个增量。 */
    public static void addT(int term, int q, double dT) {
        if (ON && dT != 0.0) accT[term][q] += dT;
    }

    public static void addS(int term, int q, double dS) {
        if (ON && dS != 0.0) accS[term][q] += dS;
    }

    /** 隐式解：在调用前拍快照。 */
    public static void snap(OceanState st) {
        if (!ON) return;
        if (snapT.length != st.t.length) { snapT = new double[st.t.length]; snapS = new double[st.s.length]; }
        System.arraycopy(st.t, 0, snapT, 0, st.t.length);
        System.arraycopy(st.s, 0, snapS, 0, st.s.length);
    }

    /** 隐式解：在调用后把差值记到指定项。 */
    public static void commit(OceanState st, int termT, int termS) {
        if (!ON) return;
        for (int q = 0; q < st.t.length; q++) {
            double d = st.t[q] - snapT[q];
            if (d != 0.0) accT[termT][q] += d;
            double e = st.s[q] - snapS[q];
            if (e != 0.0) accS[termS][q] += e;
        }
    }

    /** 逐格残差（需由调用方给出推进前后的 T/S 快照）。 */
    public static double[][] residual(double[] t0, double[] t1, double[] s0, double[] s1) {
        int n = t0.length;
        double[] rt = new double[n], rs = new double[n];
        for (int q = 0; q < n; q++) {
            double sumT = 0.0, sumS = 0.0;
            for (int k = 0; k < NT; k++) sumT += accT[k][q];
            for (int k = 0; k < NS; k++) sumS += accS[k][q];
            rt[q] = (t1[q] - t0[q]) - sumT;
            rs[q] = (s1[q] - s0[q]) - sumS;
        }
        return new double[][]{rt, rs};
    }

    public static double[] termSum(int term) {
        double[] out = new double[accT[term].length];
        System.arraycopy(accT[term], 0, out, 0, out.length);
        return out;
    }

    /**
     * ★ 2026-12-07：**稳态方程残差**（逐格）。
     *
     * <p>温度在本模型里是**每季直接解稳态**的（{@code AdvectionDiffusionSolver.solve} 的 SOR），
     * 不是时间推进 ⟹ 它的残差**不能**写成 {@code (T1-T0) - Σ倾向}，
     * 而必须是**方程各项在解上的值**：{@code adv + diff = 0}。
     *
     * <p>这就是 A0-② 说的"残差"，与冰/ML 那类时间推进变量的残差**是不同的量**，不可互相比较。
     */
    public static double[] steadyResidualT() {
        double[] r = new double[accT[T_ADV].length];
        for (int q = 0; q < r.length; q++) r[q] = accT[T_ADV][q] + accT[T_DIFF][q];
        return r;
    }

    /**
     * ★ 2026-12-10（S-a）：取盐度某一项的逐格增量（**未加权**）。
     *
     * <p>调用方必须自己乘 dz·area 才是「盐量」；{@link #reportS()} 只是未加权求和，
     * 不能用来判守恒（实测：守恒的格式其未加权和也不为零）。
     */
    public static double[] termSumS(int term) {
        double[] out = new double[accS[term].length];
        System.arraycopy(accS[term], 0, out, 0, out.length);
        return out;
    }
    /**
     * 盐度分项全球和（**未加权**）。
     *
     * <p>⚠ **不能判守恒**：守恒格式的未加权和同样不为零（实测：通量式垂向扩散未加权
     * S_DIFF=1.07，加权 1.7e-13）。判守恒用 {@link #reportS(OceanGrid, OceanState)}。
     */
    public static String reportS() {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < NS; k++) {
            double s = 0.0;
            for (double v : accS[k]) s += v;
            sb.append(String.format(java.util.Locale.ROOT, "%-10s %14.6e%n", SNAME[k], s));
        }
        return sb.toString();
    }

    /**
     * ★ 2026-12-10（P17）：盐度分项全球和，**按 dz·cellArea 加权**（单位 psu·m³）。
     *
     * <p>判守恒只能用这个：逐层望远镜求和 + 面积权之后，守恒格式应为 0（舍入级）。
     */
    public static String reportS(OceanGrid g, OceanState st) {
        StringBuilder sb = new StringBuilder();
        for (int term = 0; term < NS; term++) {
            double sum = 0.0;
            for (int j = 1; j < g.ny - 1; j++) {
                double ar = g.cellAreaM2(j);
                for (int i = 0; i < g.nx; i++) {
                    if (!g.isWet(i, j)) continue;
                    int wl = g.wetLayers[g.idx(i, j)];
                    for (int k = 0; k < wl; k++)
                        sum += accS[term][st.idx(i, j, k)] * g.dz[k] * ar;
                }
            }
            sb.append(String.format(java.util.Locale.ROOT, "%-10s %14.6e%n", SNAME[term], sum));
        }
        return sb.toString();
    }
    public static String report(double[][] res) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(java.util.Locale.ROOT, "%-10s %14s%n", "term", "sum"));
        for (int k = 0; k < NT; k++) {
            double s = 0.0;
            for (double v : accT[k]) s += v;
            sb.append(String.format(java.util.Locale.ROOT, "%-10s %14.6e%n", NAME[k], s));
        }
        double mT = 0.0, mS = 0.0;
        for (double v : res[0]) mT = Math.max(mT, Math.abs(v));
        for (double v : res[1]) mS = Math.max(mS, Math.abs(v));
        sb.append(String.format(java.util.Locale.ROOT, "R_T max=%.6e   R_S max=%.6e%n", mT, mS));
        return sb.toString();
    }
}
