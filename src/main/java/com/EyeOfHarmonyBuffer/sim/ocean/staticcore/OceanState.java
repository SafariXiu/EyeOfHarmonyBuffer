package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

/** F5 静态气候解的 3D 状态。 */
public final class OceanState {

    public final OceanGrid grid;
    public final double[] t;
    public final double[] s;
    public final double[] u;
    public final double[] v;
    public final double[] w;
    /** 热成风斜压 v（不含正压风生流），供 OHT 积分。 */
    public final double[] vBaroclinic;
    /** ★ 2026-11-07（R3）：斜压 u（v1 没有；由 R3 动量平衡给出）。 */
    public final double[] uBaroclinic;
    public final double[] eta;
    /** 表面层厚度 h0（m），由局地 P-E+runoff 演化；h0=dz0+eta。 */
    public final double[] surfaceLayer;
    /** 热混合层厚度 h_T（m）。 */
    public final double[] mixedLayerDepth;
    public final double[] hTOld;
    public final double[] hTNew;
    /**
     * 冰面积分数 aice（0..1）。★ 2026-11-17（海冰 Stage A）语义改为**预报量**：
     * 由冰形成/融化/侧向融化/输运更新；不再每步由 iceThickness/H_ICE_REF 反算。
     * 在 ICE_STATE_V2=false 时仍保持旧诊断口径（逐位不变）。
     */
    public final double[] iceFraction;
    /**
     * 格点平均冰体积 vice（m）。注意：不是冰面厚度；冰面厚度 h_i = vice / max(aice, eps)。
     * 旧代码把它直接当冰面厚度用，是 Stage A 要修正的口径。
     */
    public final double[] iceThickness;
    /**
     * 格点平均雪体积 vsnow（m 雪深，不是水当量）。★ Stage A 新增；Stage B 起参与热力。
     * 雪面厚度 h_s = vsnow / max(aice, eps)。
     */
    public final double[] snowThickness;
    /**
     * ★★ 2026-12-10（W-1，用户裁决 A）：**大气柱水汽 W 的预报态** [kg/m²]，每纬度一列。
     *
     * <p>为什么放在 OceanState：年映射 `M(x)` 的状态向量就是它（`AnnualMap.packPrognostic`），
     * W 必须与 T/S 一起被 Newton 解，否则水收支只能事后补账。
     *
     * <p>初值 0 = **未初始化**；第一次季节步会被 `W ← min(W + (E+C)dt, Wc)` 自动拉到 `Wc`
     * （因为 `(E+C)dt ≫ Wc`），所以不需要额外的初值常数。
     */
    public final double[] wAtm;
    /** 2026-11-22：CESM 融池面积（grid fraction，0..1）。 */
    public final double[] meltPondArea;
    /** 2026-11-22：CESM 融池深度 [m]。 */
    public final double[] meltPondDepth;
    /** 2026-11-21 D3：最近一次冰面能量平衡解出的冰面温度 [K]；NaN = 无冰/未算。 */
    public final double[] iceSurfaceTemp;
    /** Standard 5-category ice thickness distribution (Phase 2c; unused by default). */
    public final IceThicknessDistribution itd;
    /** Numerical floe-size distribution (area weights; Route B). */
    public final FloeSizeDistribution fsd;
    /** EVP 冰速度（2D 格心，m/s）；Stage D2a 只建状态，默认不参与计算。 */
    public final double[] iceU;
    public final double[] iceV;
    /** EVP 应力分量（2D，N/m）：sig1=s11+s22, sig2=s11-s22, sig12。 */
    public final double[] sig1;
    public final double[] sig2;
    public final double[] sig12;
    /**
     * 冰-海盐通量 [kg/(m2 s)]：结冰为负（析盐、浓缩表层），融冰为正。
     * 由 {@code AdvectionDiffusionSolver.updateMixedLayer} 写入，{@code PrognosticSurfaceSalinitySolver} 消费并清零。
     */
    public final double[] iceSaltFlux;
    /** 雪融/冰清理水通量 kg/(m2 s)，由冰步写入；下一季季初 prepareSeasonFreshwater 纳入 FW_SURF 后清零。 */
    public final double[] snowMeltFlux;
    /**
     * ★ 2026-12-11（P21-b）：**走了"淡水通道"的冰-海水量通量** [kg 水/(m²s)]。
     *
     * <p>有的冰不是"融"回海洋的，而是被输运/净空直接倒进 {@link #snowMeltFlux}（淡水通道）：
     * `transportIce` 在面积归零（aNew &lt; 1e-9）时把整格冰当成融水（源码注释自己写明
     * 「实测这一行才是丢冰的主项」）。这条路上**水还了、4 psu 的盐没还** ⟹ 海洋单向少盐。
     *
     * <p>本字段把"水已从淡水通道还、盐还没还"的那部分水记下来，盐度步据此补
     * {@code src += S_ICE·iceReturnWater/(ρ0·h)}。与 {@link #iceSaltFlux}（水+盐成对记账）
     * 合起来才是完整的冰-海交换账。
     *
     * <p>**不进 `AnnualMap.pack`**：它在每个季节被盐度步消费并清零，年映射边界上恒为 0；
     * 把它放进状态向量只会给 Jacobian 添一行常数（待裁决/438 D1 的冗余）。
     */
    public final double[] iceReturnWater;
    /**
     * ★ 2026-12-15（独立雪冰盐状态）：由**雪转成的冰**（fresh/snow ice）体积 [m，格平均]。
     * 雪冰按 0 psu 处理；海水冰仍按 {@link OceanConstants#S_ICE_BULK}。
     * IceThicknessDistribution 的逐档 {@code fresh[c][js]} 是源头，本数组是 syncCell 后的 bulk 镜像。
     */
    public final double[] iceFreshThickness;
    /**
     * 雪冰热力融水通量 [kg/(m²s)]（正 = 淡水进入海洋；负值在物理上不应出现，因为雪冰只能由雪形成）。
     * 按 P4 标准路线在下一季季初进入 FW_WATER → 速度投影（0 psu 淡水），不直接进 S 的盐源；
     * 与 {@link #iceSaltFlux} 的海水冰交换分开记账。
     */
    public final double[] iceFreshFlux;
    /** 本季雪→冰形成的雪冰体积 [m，格平均]；用于从总冰变化里分离雪冰与海水冰通量。 */
    public final double[] snowToIceSeason;
    /**
     * 冰输运清理时进入淡水通道的**雪冰**水量 [kg/(m²s)]（对应海水冰通道 {@link #iceReturnWater}）。
     * 雪冰无盐，因此不参与 S 的 4 psu 盐回流，仅供冰量/盐量守恒账。
     */
    public final double[] iceReturnFreshWater;
    /**
     * ★ 2026-12-16（新物理盐/卤水/融水模型）：独立冰-海交换通量（瞬态，每季消费清零，不入年映射状态）。
     * 由新冰路径算子返回的 {water, salt, enthalpy} 映射写入；不再复用 4 psu 虚拟口径 iceSaltFlux。
     * water: kg 水/(m²s)；salt: kg 盐/(m²s)；enthalpy: J/(m²s)（相对 0°C 液态水）。
     */
    public final double[] bulkIceWaterFlux;
    public final double[] bulkIceSaltFlux;
    public final double[] bulkIceEnthalpyFlux;
    /** 正压流函数 psi (m^2/s)，用于 u=-dpsi/dy, v=dpsi/dx；字段布局保持不变。 */
    public double[] psi;
    /**
     * ★ 2026-11-03（C 网格）：面速度。uF=东面(i+1/2)、vF=北面(j+1/2)、wF=底面(k+1/2，正=向上)。
     * 投影/有限体积输运都读它，不再用格心速度直接做差分。
     */
    public final double[] uF, vF, wF;
    /** Top face, positive upward, owned by this state just like the bottom faces wF. */
    public final double[] surfaceW;
    // Non-null for open-X tiles only. uF stores east faces, never the independent west edge.
    double[] westBoundary;
    double[] inflowTemperature, inflowSalinity; // west, then east; indexed by row and wet layer
    double westFace(int i, int j, int k) {
        return i == 0 && westBoundary != null ? westBoundary[j*grid.nz+k] : uF[idx(grid.westOf(i),j,k)];
    }
    /**
     * ★ 2026-12-09（T1 · 斜通量）：**涡动（GM）面速度**，只进示踪通量，不进动量、不进投影。
     * <p>为什么不加进 uF：GM 的水平散度由 w* 平衡（3D 无散、逐层有散），而 `perLevelProject`
     * 强制**每层水平无散** ⟹ 第二次投影会把 GM 整段抹掉（探针 EDDYDEAD 实测 MAX_AFTER=0）。
     * 分开存面速度后，投影永远碰不到它，示踪输运照常用（flux form，守恒）。
     */
    public final double[] uEF, vEF, wEF;

    public OceanState(OceanGrid grid) {
        this.grid = grid;
        int n = grid.nx * grid.ny * grid.nz;
        t = new double[n];
        s = new double[n];
        u = new double[n];
        v = new double[n];
        w = new double[n];
        vBaroclinic = new double[n];
        uBaroclinic = new double[n];
        uF = new double[n];
        vF = new double[n];
        wF = new double[n];
        surfaceW = new double[grid.nx * grid.ny];
        uEF = new double[n];
        vEF = new double[n];
        wEF = new double[n];
        eta = new double[grid.nx * grid.ny];
        surfaceLayer = new double[grid.nx * grid.ny];
        mixedLayerDepth = new double[grid.nx * grid.ny];
        hTOld = new double[grid.nx * grid.ny];
        hTNew = new double[grid.nx * grid.ny];
        iceFraction = new double[grid.nx * grid.ny];
        iceThickness = new double[grid.nx * grid.ny];
        snowThickness = new double[grid.nx * grid.ny];
        meltPondArea = new double[grid.nx * grid.ny];
        meltPondDepth = new double[grid.nx * grid.ny];
        iceSurfaceTemp = new double[grid.nx * grid.ny];
        java.util.Arrays.fill(iceSurfaceTemp, Double.NaN);
        wAtm = new double[grid.nx * grid.ny];   // W-1: prognostic column water [kg/m2], 0 = not initialised
        itd = new IceThicknessDistribution(grid);
        fsd = new FloeSizeDistribution(grid);
        iceU = new double[grid.nx * grid.ny];
        iceV = new double[grid.nx * grid.ny];
        sig1 = new double[grid.nx * grid.ny];
        sig2 = new double[grid.nx * grid.ny];
        sig12 = new double[grid.nx * grid.ny];
        iceSaltFlux = new double[grid.nx * grid.ny];
        snowMeltFlux = new double[grid.nx * grid.ny];
        iceReturnWater = new double[grid.nx * grid.ny];
        iceFreshThickness = new double[grid.nx * grid.ny];
        iceFreshFlux = new double[grid.nx * grid.ny];
        snowToIceSeason = new double[grid.nx * grid.ny];
        iceReturnFreshWater = new double[grid.nx * grid.ny];
        bulkIceWaterFlux = new double[grid.nx * grid.ny];
        bulkIceSaltFlux = new double[grid.nx * grid.ny];
        bulkIceEnthalpyFlux = new double[grid.nx * grid.ny];
        for (int j = 0; j < grid.ny; j++) {
            for (int i = 0; i < grid.nx; i++) {
                surfaceLayer[j * grid.nx + i] = grid.dz[0];
                mixedLayerDepth[j * grid.nx + i] = grid.dz[0];
            }
        }
        psi = new double[grid.nx * grid.ny];
    }

    public int idx(int i, int j, int k) {
        return (k * grid.ny + j) * grid.nx + (i % grid.nx + grid.nx) % grid.nx;
    }

    /**
     * 阶段 3：海底以下的干格取上一层（wetLayers-1）的值，u/v/w 置 0。
     * <p>这样垂直扩散在海底自动零通量（零梯度），平流面由 wF=0 封住。
     */
    public void fillDryGhosts() {
        int nx = grid.nx, ny = grid.ny, nz = grid.nz;
        for (int j = 0; j < ny; j++)
            for (int i = 0; i < nx; i++) {
                int wl = grid.wetLayers[grid.idx(i, j)];
                if (wl <= 0) continue;
                int ql = idx(i, j, wl - 1);
                double tl = t[ql], sl = s[ql];
                for (int k = wl; k < nz; k++) {
                    int q = idx(i, j, k);
                    t[q] = tl; s[q] = sl;
                    u[q] = 0.0; v[q] = 0.0; w[q] = 0.0;
                }
            }
        // ★ 2026-12-08（guard-row 全周期）：接缝守卫行必须在**每次**填完干格后同步一次，
        //   否则算子首尾两步不对称（见 Z周期化施工计划 §4.1）。非 guard-row 网格上是空操作。
        grid.syncSeam(this);
    }

    public double surfaceT(int i, int j) { return t[idx(i, j, 0)]; }
    public double surfaceS(int i, int j) { return s[idx(i, j, 0)]; }

    /** 冰面厚度 h_i（m）：iceThickness 是格点体积，必须除以冰面积。 */
    public double iceActualThickness(int i, int j) {
        int q = j * grid.nx + i;
        double a = iceFraction[q];
        return a > 1.0e-6 ? iceThickness[q] / a : 0.0;
    }

    /**
     * ★ 2026-12-11（P21 / 裁决 445）：**冰盐储量** [psu·kg/m²] = S_ICE_BULK × ρ_ice × 冰体积。
     *
     * <p>口径：bulk（CICE 默认 4 psu，出处见 {@link OceanConstants#S_ICE_BULK}）。盐是冰体积上的
     * **示踪物**（CICE 科学手册 D1）⟹ 它随冰体积一起生成/输运/融化，不是每步现算的虚拟淡水通量。
     *
     * <p>★ 2026-12-15：海冰盐量只来自**海水冰**；雪→冰形成的雪冰（{@link #iceFreshThickness}）
     * 按 0 psu 处理，因此冰盐 = S_ICE_BULK × ρ_ice ×（总冰体积 − 雪冰体积），不再直接乘总冰厚。
     * 来源：冰厚/雪冰体积是预报量，冰盐仍由这两个状态派生；不引入第三条与体积线性相关的冗余状态。
     *
     * <p>⚠ 结冰时若源水比 4 psu 还淡，冰盐度取源水盐度（见
     * {@code PrognosticSalinity.iceExchangeSalinity}）；本 accessor 用的是 bulk 上限，
     * 在该极端格点上会**高估**冰盐。本世界表层盐 ≈34 psu，不触发。
     */
    public double iceSalt(int i, int j) {
        int q = j * grid.nx + i;
        double seaIce = Math.max(0.0, iceThickness[q] - Math.max(0.0, iceFreshThickness[q]));
        return OceanConstants.S_ICE_BULK * OceanConstants.RHO_ICE * seaIce;
    }

    /** 雪面厚度 h_s（m）：snowThickness 是格点雪体积。 */
    public double snowDepth(int i, int j) {
        int q = j * grid.nx + i;
        double a = iceFraction[q];
        return a > 1.0e-6 ? snowThickness[q] / a : 0.0;
    }
}
