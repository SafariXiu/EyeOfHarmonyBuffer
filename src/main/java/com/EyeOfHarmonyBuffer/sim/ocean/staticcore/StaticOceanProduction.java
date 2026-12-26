package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim.atmos.Atmosphere;
import com.EyeOfHarmonyBuffer.sim.ocean.DiagnosticSeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.ocean.SeaSurfaceForcing;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;
import com.EyeOfHarmonyBuffer.sim2.land.GeoContext;
import com.EyeOfHarmonyBuffer.sim2.land.LandV3;

/** 生产 3D 静态海洋缓存（B）。 */
public final class StaticOceanProduction {
    private StaticOceanProduction() {}

    // P1 runs in a dedicated JVM. Capture the process property once, before any
    // cache lookup. Worker threads must see the same barrier as the probe thread.
    private static final String CANDIDATE = System.getProperty("p1.batch");
    public static String candidateBatch() { return CANDIDATE; }
    public static void requireCacheAccess(String operation) {
        if (CANDIDATE != null) throw new IllegalStateException(
                "P1_CACHE_FORBIDDEN batch=" + CANDIDATE + " operation=" + operation);
    }

    public static boolean ON = true;
    /** Production path uses on-demand OceanRegionCache patches instead of the global sphere. */
    public static boolean REGION_ON = false;

    /**
     * ★ 2026-11-24（S0.3）：**只对求解线程生效的旁路**。
     *
     * <p>为什么需要它：`OceanRegionProduction.compute` 原来在**整段 region 求解期间**
     * （分钟级）把全局 `REGION_ON` 临时置 false，以避免"求解时又去读 region"的递归。
     * 但读者（瓦片生成的其它线程）看到的是同一个全局变量 ⟹ 那几分钟内全世界的海洋采样
     * **静默退回粗父解**，同坐标不同结果（破 A3-② 确定性）。
     *
     * <p>本旁路只影响**设置它的那个线程**：求解线程读父解，其它线程照常读 region（未命中时
     * 会在 region 缓存锁上阻塞到解完，而不是拿到父解）。
     */
    private static final ThreadLocal<Boolean> REGION_BYPASS =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** 求解线程进入"只读父解"模式（必须与 {@link #endRegionBypass()} 成对，建议 try/finally）。 */
    public static void beginRegionBypass() { REGION_BYPASS.set(Boolean.TRUE); }

    /** 退出旁路（remove 而不是置 false，避免线程池里残留）。 */
    public static void endRegionBypass() { REGION_BYPASS.remove(); }

    /** 当前线程是否应当走 region 路径。 */
    public static boolean regionActive() { return REGION_ON && !REGION_BYPASS.get(); }

    /**
     * ★ 2026-11-04（A4）：海气不动点。
     * <p>true 时走 {@link AirSeaCoupling}：首解 → 装 provider → 重解 2 轮（**纯 Picard，无阻尼**）→ 用最终解装 provider。
     *
     * <p>★ <b>2026-11-04（A6，用户裁决方案 A）：默认翻为 true。</b>证据：
     * <ul>
     *   <li>门（`NCOUPLING`，生产路径 + 带地形）：dSST 0.0280 → <b>0.0012 K</b>、冰翻转 1 → <b>0</b>、
     *       `GATE_COUPLING_FIXPOINT=PASS`（含 `tol=1e-3` 必须 FAIL 的有牙自检）；</li>
     *   <li>影响面（`NCOUPLING2`，同 seed 的 OFF/ON 对照）：T/S/SST 差 ≤0.001 K、冰覆盖与冰厚不变，
     *       **只有 h 诊断改变**（平底 193.5→134.7、带地形 271.7→178.0）；</li>
     *   <li>因此以温度/降水为锚的气候门风险低，h 类判据会动——这是翻默认的已知代价，写在交接文档里。</li>
     * </ul>
     * <p>成本：生产首解从 1 次变成 3 次（72×72 + 地形实测 110 s → 241 s）；结果仍进 {@link OceanSolution} 缓存，
     * 每种子的世界只付一次。
     */
    // 2026-11-28 晚**已回退**「解内耦合」：实测 `ta≡SST` 把海洋表面阻尼打掉 8–20 倍
    //   （热带 τ 从 1–4 个月变成 2–9 年，43.75°N/63.75°N 出现 dQ/dT>0 反阻尼）。
    //   大气有热惯性、不能当瞬时从动件；外层不动点（滞后 Ta）是这个模型的正确表述。
    public static boolean COUPLING_ON = true;
    public static int COUPLING_ITERATIONS = 2;

    /**
     * ★ 2026-12-08 改名（原名 `GRID_SPHERE`）：**生产是否启用真实水深**（不是"网格是不是球"）。
     *
     * <p>世界定义 v1 之后**只有一种拓扑**：{@code World.grid()} → {@code OceanGrid.fullCycle}
     * （144×146×15、平面度量、Z 周期、极点在内部）。旧名"GRID_SPHERE"会让人以为还有第二个世界 ⟹
     * 2026-12-08 改名为 {@code PROD_BATHY_ON}。**改名不改行为**：字段值与哈希位置都不变。
     *
     * <p>false = 平底 1,800 m、15 层（同一整周网格，只是不读地形）。
     * <p>true（默认）= 同一网格 + 真实水深（{@code OceanGrid.BATHY_ON = PROD_BATHY_ON && BATHY_DATA_ON}）。
     * <p>⚠ 成本：带地形 + 耦合的生产首解约 10 分钟量级（历史实测 216 s/次 × 3 次）；
     * 性能优化排在物理之后（用户裁决）。
     */
    public static boolean PROD_BATHY_ON = true;
    /**
     * ★ 2026-12-08 改名（原名 `SPHERE_BATHY`）：**是否使用真实水深数据**。
     *
     * <p>与 {@link #PROD_BATHY_ON} 取 AND 得到 {@code OceanGrid.BATHY_ON}；两者默认都 true。
     * 保留两级是因为探针要在"平底 / 真实水深"之间切换而不动世界哈希里的其余项。
     * <p>（原 javadoc 误抄了 `R3_ON` 删除说明，2026-12-08 一并更正。）
     */
    public static boolean BATHY_DATA_ON = true;
    /** 生产格子的 cell 尺寸（与探针一致）。 */
    public static final int CELL = 160_000;
    /** Reserved for certified annual solutions. No certificate producer exists yet. */
    public static java.nio.file.Path CACHE_DIR = null;
    private static java.nio.file.Path experimentRoot;
    private static java.nio.file.Path loadedRoot;

    /** Test-only destination. Never selected by the production cache property. */
    public static synchronized void useExperimentDirectory(java.nio.file.Path directory) throws java.io.IOException {
        requireCacheAccess("experiment");
        if (CACHE_DIR != null) throw new IllegalStateException("OCEAN_STEADY_UNCERTIFIED: conflicting destinations");
        java.nio.file.Path root = directory.toRealPath();
        if (!java.nio.file.Files.isDirectory(root) || root.getParent() == null)
            throw new java.io.IOException("invalid experiment directory");
        experimentRoot = root.resolve("uncertified-candidates");
        if (java.nio.file.Files.isSymbolicLink(experimentRoot)) {
            experimentRoot = null;
            throw new java.io.IOException("linked experiment folder");
        }
    }
    /**
     * ★ 2026-11-11：也接受 JVM 属性 {@code -Deoh.oceancache=<dir>}，这样 MOD 侧不必为了
     * 打开磁盘缓存去碰 {@code sim/}（sim 必须保持零 Minecraft 依赖，探针树才能编它）。
     * 属性在类加载时读一次；MOD 也可以在首次调用前直接用 setter 覆盖。
     */
    static {
        String d = System.getProperty("eoh.oceancache", null);
        if (d != null && !d.trim().isEmpty()) {
            try { CACHE_DIR = java.nio.file.Paths.get(d.trim()); }
            catch (RuntimeException e) { System.out.println("WARN OCEAN_CACHE_DIR_BAD " + d); }
        }
    }
    /** 诊断：最近一次 solution() 的解来自哪里 —— "memory" / "disk" / "compute"。 */
    public static String LAST_CACHE_SOURCE = "none";
    /** 诊断：最近一次落盘的字节数（0 = 没落盘）。 */
    public static long LAST_SAVE_BYTES = 0L;
    private static OceanSolution sol;
    private static int seed = Integer.MIN_VALUE;

    /**
     * ★★ 2026-11-06：缓存键必须含**影响解的开关**，不能只有 seed。
     *
     * <p>实测（分组跑）：NOHT3D 在构建前把 `BarriclinicFlow.OHT_ON` 置 true，单跑 JVM 时它拿到的是
     * “OHT_ON=true 的解”；而在共享 JVM 里，缓存早已被别的探针用 OHT_ON=false 建好 ⟹ 它**复用了错解**，
     * 于是读数与基线不同。NSTEADY6（BATHY_ON/DEEP_KMAX/INTERIOR_FREEZE_ON）、NTHC5、P484 同理。
     *
     * <p>契约：这一串开关只要有一个变了，就必须重建。新增影响解的开关时，务必加进这里。
     */
    private static long flagsHash;
    // Access only under the parent lock. World seed is already a separate cache key.
    private static long activeGeography;
    private static boolean geographyBound;

    static synchronized void prepareGeography() {
        long next = GeoContext.modelFingerprint();
        if (geographyBound && activeGeography != next) {
            LandV3.clearHeightCache();
            invalidate();
        }
        activeGeography = next;
        geographyBound = true;
    }

    /**
     * ★ 2026-11-09（阶段 5 / C3+C4）：对外暴露求解器开关指纹，供气候瓦片/海洋模式指纹折入。
     * 之前它是 private，`SimClimate`/`OceanField` 只折了 11 项局部开关，换网格/换 R3/换耦合
     * 都不会失效旧瓦片。
     */
    public static long solveFlagsHash() {
        long h = 0x5DEECE66DL;
        h = h * 31 + GeoContext.modelFingerprint();
        h = h * 31 + (BaroclinicFlow.OHT_ON ? 1 : 0);
        h = h * 31 + BaroclinicFlow.DEEP_KMAX;
        h = h * 31 + (PROD_BATHY_ON && BATHY_DATA_ON ? 1 : 0);
        h = h * 31 + (OceanGrid.BATHY_MASK_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.INTERIOR_FREEZE_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.INTERIOR_FREEZE_ICE_ON ? 1 : 0);
        // ★ 2026-11-11：用**纯函数**算子步数，不能读 SUBSTEPS 字段——它在 solve() 里被改写，
        //   否则"求解前/求解后"的指纹不同 ⟹ 缓存永远命不中（NCACHEDISK 实测）。
        h = h * 31 + AdvectionDiffusionSolver.substepsFor(StaticOceanSolver.SEASONAL_N);
        h = h * 31 + AdvectionDiffusionSolver.OUTER_MAX;
        h = h * 31 + Double.doubleToLongBits(VelocityProjection.CG_TOL);
        h = h * 31 + (COUPLING_ON ? 1 : 0);
        h = h * 31 + COUPLING_ITERATIONS;
        h = h * 31 + (PROD_BATHY_ON ? 1 : 0);
        h = h * 31 + (BATHY_DATA_ON ? 1 : 0);
        h = h * 31 + CELL;
        // ★ 2026-11-09（阶段 5 / C5+B10）：用实际求解器开关，不再用死 R3_ON。
        h = h * 31 + (R3Momentum.ON ? 1 : 0);
        // ★ 2026-11-09（阶段 5 / C4）：补齐会改解、但旧哈希漏掉的量。
        h = h * 31 + (AdvectionDiffusionSolver.ADVECTIVE_FORM ? 1 : 0);
        h = h * 31 + (BaroclinicFlow.EOS80_ON ? 1 : 0);
        h = h * 31 + (BaroclinicFlow.LOCAL_W_ON ? 1 : 0);
        h = h * 31 + (RediDiffusion.ON ? 1 : 0);
        h = h * 31 + (EddyTransport.ON ? 1 : 0);
        h = h * 31 + (R3Momentum.SGS_ON ? 1 : 0);
        h = h * 31 + Double.doubleToLongBits(R3Momentum.VEL_RELAX);
        h = h * 31 + (StaticOceanSolver.FLUX_BOUNDARY_ON ? 1 : 0);
        h = h * 31 + (StaticOceanSolver.PROGNOSTIC_S_ON ? 1 : 0);
        h = h * 31 + StaticOceanSolver.SEASONAL_N;
        h = h * 31 + StaticOceanSolver.SEASONAL_YEARS;
        h = h * 31 + Double.doubleToLongBits(StaticOceanSolver.SEASONAL_RMS_TOL);
        h = h * 31 + Double.doubleToLongBits(BarotropicSolver.SOR_OMEGA);
        h = h * 31 + Double.doubleToLongBits(BarotropicSolver.BARO_RTOL);
        h = h * 31 + VelocityProjection.V2_MAX_ITER;
        h = h * 31 + (AdvectionDiffusionSolver.EKMAN_UPWELL_ON ? 1 : 0);
        h = h * 31 + (BaroclinicFlow.LOCAL_V_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.CONVECT_ADJUST_ON ? 1 : 0);
        // ★ 2026-11-12（交接文档 §5.2）：A_H 进动量平衡会改解；关时哈希不变（N5）。
        //   开时连带着 Smagorinsky 系数与迭代上限一起折进去（它们都会改解）。
        // ★ 2026-11-12（B1）：冰分数改年平口径会改**世界输出** ⟹ 无条件折进指纹（A3-⑤）。
        h = h * 31 + (StaticOceanSolver.ROUTE_B_AREA_ON ? 2
                : (StaticOceanSolver.ICE_FRACTION_FROM_MEAN ? 1 : 0));
        // 2026-11-20（D1b/B2′）：gate 形状直接改热带风场 ⟹ 无条件进指纹。
        h = h * 31 + Atmosphere.TROPIC_GATE_MODE;
        // ★ 2026-12-07（世界定义 v1）：**世界定义的指纹无条件折入**。
        //   换世界（拓扑/度量/极点 BC/辐照/自由参数）⟹ 缓存键与缓存文件名同时改变。
        //   这是"不会再出现两个口径"的机械保证：不靠人记得改版本号。
        h = h * 31 + com.EyeOfHarmonyBuffer.sim.world.World.hash();
        // Fixed slots: two different flag sets with the same enabled count are not equivalent.
        h = h * 31 + (Atmosphere.EQ_WALKER_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ICE_OPEN_X ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.SURFACE_FLUX_COUPLED ? 1 : 0);
        h = h * 31 + (KppBoundaryLayer.ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.PHASE2 ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ICE_STATE_V2 ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.SNOW_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.LATERAL_MELT_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.LATERAL_MELT_OPEN_WATER ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ICE_EVP_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ICE_DYN_TRANSPORT_SUBCYCLE ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ICE_TRANSPORT_REMAP_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.MELT_POND_CESM_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.D3_ICE_ATMOS_ON ? 1 : 0);
        h = h * 31 + (com.EyeOfHarmonyBuffer.sim.ocean.DiagnosticSeaSurfaceForcing.D3_SNOW_ALBEDO_ON ? 1 : 0);
        h = h * 31 + (IceThicknessDistribution.ITD_REMAP_ON ? 1 : 0);
        h = h * 31 + (IceThicknessDistribution.RIDGING_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ICE_TRANSPORT_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ICE_WIND_DRIFT_ON ? 1 : 0);
        h = h * 31 + (R3Momentum.AH_IN_BALANCE ? 1 : 0);
        h = h * 31 + (VelocityProjection.SOLVER_CG ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.ML_REWRITE_CONSERVATIVE ? 1 : 0);
        h = h * 31 + (PrognosticT.SKIP_FREEZE_CLAMP ? 1 : 0);
        h = h * 31 + (PrognosticT.FREEZE_LEDGER_ON ? 1 : 0);
        h = h * 31 + (VelocityProjection.TRACER_RIGID_LID ? 1 : 0);
        h = h * 31 + Double.doubleToLongBits(AdvectionDiffusionSolver.ICE_DYN_DT);
        h = h * 31 + Double.doubleToLongBits(AdvectionDiffusionSolver.ICE_WIND_DRIFT_FACTOR);
        h = h * 31 + Double.doubleToLongBits(AdvectionDiffusionSolver.ICE_WIND_TURN_DEG);
        h = h * 31 + Double.doubleToLongBits(R3Momentum.SGS_CS);
        h = h * 31 + Double.doubleToLongBits(R3Momentum.AH_TOL);
        h = h * 31 + R3Momentum.AH_ITER_MAX;
        // ★ 2026-11-18（B-C 拆分 / T2）：气压带 B 与纬向平均风表直接决定海表风与 chv ⟹ 必然改解。
        //   无条件折进：它们改了物理（不是"默认关的新开关"），旧解必须失效。
        h = h * 31 + (Atmosphere.BELT_KC_SPLIT ? 1 : 0);
        // 2026-11-20（D1）：外生 U_zm 风表已从风场删除（开关一并删除）⟹ 本项只保留常数位。
        h = h * 31 + 0;
        // ★ 2026-11-11（用户裁决甲）：V2 投影（连续性积分 w + 2D 输运泊松 + 自由面 w）会改解。
        h = h * 31 + (VelocityProjection.PROJECT_V2 ? 1 : 0);
        h = h * 31 + (VelocityProjection.FREE_SURFACE_W ? 1 : 0);
        // Both axes have fixed slots, including the default resolution.
        h = h * 31 + OceanGrid.WORLD_NY;
        h = h * 31 + OceanGrid.WORLD_NX;
        // Never apply an unbudgeted deep-temperature shift after the coupled solve.
        h = h * 31 + 0x50324915L;
        h = h * 31 + com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.WORLD_SEED;
        h = h * 31 + com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.WORLD_CELL;
        h = h * 31 + com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.WORLD_GRAD;
        // Fixed positions: true-only appends would alias different combinations.
        h = h * 31 + (AdvectionDiffusionSolver.BULK_ICE_THERMO_STEP_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.P2_SYNC_T_SURFACE ? 1 : 0);
        h = h * 31 + (PrognosticSalinity.THIN_SURF_FW_ON ? 1 : 0);
        h = h * 31 + (PrognosticSalinity.SALT_DIFF_FLUX_FORM ? 1 : 0);
        h = h * 31 + (StaticOceanSolver.FLUX_BOUNDARY_ON ? 1 : 0);
        h = h * 31 + (AdvectionDiffusionSolver.PROGNOSTIC_T_ON ? 1 : 0);
        h = h * 31 + StaticOceanSolver.PIC_WARM;
        if (AdvectionDiffusionSolver.P2_SYNC_T_SURFACE) {
            h = h * 31 + Math.max(1, Integer.getInteger("eoh.p2chunks",
                    AdvectionDiffusionSolver.substepsFor(StaticOceanSolver.SEASONAL_N)));
            h = h * 31 + (Boolean.getBoolean("eoh.p2snowonce") ? 1 : 0);
        }
        return h;
    }

    /**
     * ★★ 2026-11-05（NREPRO 实测缺陷修复）：作废生产解时，**必须连带作废所有派生缓存**。
     *
     * <p>原来的 invalidate() 只清 sol/seed/ICE_PROVIDER。实测（NREPRO）：同一 JVM、同一 seed、
     * 同一份代码，invalidate() 后重建得到的 T/S 全场校验和**与冷启动不同**：
     *   A cold   = 3060A96E4941FB93
     *   B inval  = 3301ACB6402EB7D2   ← DIFFERENT
     *   C 再跑 P296 后 = 03009C6AB7006398
     * ⟹ 解本身不是“只要 seed 相同就唯一”：大气/土壤/植被/气候的 memo 会顺着强迫管道漏进来。
     *
     * <p>把下面这些一并清掉后（NREPRO2），B 与 A **逐位相同**（3060A96E4941FB93 SAME）。
     * ⟹ 这一组清理就是“冷状态”的完整契约；以后新增缓存，必须加进这里，否则又会出现漂移。
     */
    /**
     * ★★ 2026-11-05：只清**派生缓存**、保留生产解。
     *
     * <p>用途：共享解（一个 JVM 跑多个探针）时，每个探针开始前必须把大气/土壤/植被/气候的
     * memo 清干净——它们会顺着强迫管道影响**探针自己算出来的量**（实测：不清时 NPOLAR 的反照率
     * 0.6253→0.5095、NSTEADY6 深层敏感度 0.0010→0.0241 K、NTHC5 判定翻转）。
     * 而生产解本身（`sol`）**保留**，这正是共享首解省下的那 6 分钟。
     */
    public static synchronized void clearDerivedCaches() {
        Atmosphere.ICE_PROVIDER = null;
        WeatherDerivedCaches.clear();
    }

    private static final class WeatherDerivedCaches {
        static void clear() {
            com.EyeOfHarmonyBuffer.sim.atmos.SoilMoisture.invalidate();
            com.EyeOfHarmonyBuffer.sim.atmos.StationaryWave.invalidate();
            com.EyeOfHarmonyBuffer.sim.atmos.Vegetation.invalidate();
            com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.resetOhtCache();
            com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.resetSelfRadiationState();
            com.EyeOfHarmonyBuffer.sim.atmos.HadleyCell.resetCache();
            com.EyeOfHarmonyBuffer.sim.runtime.SimClimate.clearCache();
            com.EyeOfHarmonyBuffer.sim.runtime.SimTerrain.clearWmtMemo();
        }
    }

    public static synchronized void invalidate() {
        sol = null; seed = Integer.MIN_VALUE; flagsHash = 0;
        loadedRoot = null;
        OceanRegionProduction.invalidate();
        Atmosphere.ICE_PROVIDER = null;
        // ★ 2026-11-09（阶段 5 / C7）：SST_PROVIDER 也必须清，否则热启动≠冷启动，
        //   且旧 provider 会把上一份解带进新配置。
        Atmosphere.SST_PROVIDER = null;
        // ★ 2026-12-03（C 全耦合）：气候基线 provider 也是派生缓存，换种子/配置必须清。
        Atmosphere.OCEAN_BASE_PROVIDER = null;
        Atmosphere.TATM_PROVIDER = null;
        com.EyeOfHarmonyBuffer.sim.atmos.SoilMoisture.invalidate();
        com.EyeOfHarmonyBuffer.sim.atmos.StationaryWave.invalidate();
        com.EyeOfHarmonyBuffer.sim.atmos.Vegetation.invalidate();
        com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.resetOhtCache();
        // ★ 2026-11-18（NIDEM）：自算辐射的世界状态也是【派生缓存】，必须一起作废。
        com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.resetSelfRadiationState();
        com.EyeOfHarmonyBuffer.sim.atmos.HadleyCell.resetCache();
        com.EyeOfHarmonyBuffer.sim.runtime.SimClimate.clearCache();
        com.EyeOfHarmonyBuffer.sim.runtime.SimTerrain.clearWmtMemo();
    }

    /** 只读：最近一次安装的生产解，供诊断探针避免二次求解。 */
    public static synchronized OceanSolution lastSolution() {
        requireCacheAccess("lastSolution");
        return sol;
    }

    public static synchronized OceanSolution solution(int worldSeed) {
        requireCacheAccess("production");
        try {
            return loadOrCompute(worldSeed);
        } catch (RuntimeException failure) {
            invalidate();
            LAST_CACHE_SOURCE = "failed";
            LAST_SAVE_BYTES = 0;
            throw failure;
        }
    }

    static void requireCandidateMode() {
        // Neither the year cap nor the stopping RMS constitutes L1 + L2. Fail before
        // a memory hit, a disk lookup, a new computation or publication to the world.
        if (CACHE_DIR != null) throw new IllegalStateException("OCEAN_STEADY_UNCERTIFIED: missing annual L1/L2");
    }

    private static OceanSolution loadOrCompute(int worldSeed) {
        requireCandidateMode();
        java.nio.file.Path candidateDir = experimentRoot;
        // ★ 2026-11-06：先归一化由 BATHY_DATA_ON 派生的 OceanGrid.BATHY_ON，再算开关指纹。
        //   否则第一次调用（BATHY_ON 还是别人留下的旧值）与构建内部设好的值不一致 ⟹
        //   指纹变化 ⟹ 第二次调用又重建一次（实测多花一整次 400 s）。
        OceanGrid.BATHY_ON = PROD_BATHY_ON && BATHY_DATA_ON;
        prepareGeography();
        long fh = solveFlagsHash();
        final boolean needSolve = (sol == null || seed != worldSeed || flagsHash != fh || !java.util.Objects.equals(loadedRoot,candidateDir));
        if (needSolve) {
            OceanRegionProduction.invalidate();
            Atmosphere.SST_PROVIDER = null;
            Atmosphere.ICE_PROVIDER = null;
            Atmosphere.OCEAN_BASE_PROVIDER = null;
            Atmosphere.TATM_PROVIDER = null;
            Atmosphere.setZonalLandSeed(worldSeed);
            // A cached ocean does not restore the world optics needed by subsequent tiles.
            // Keep the configured radiation context identical on both paths. Its seed
            // convention is separate from the zonal-land seed and needs independent review.
            com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.resetSelfRadiationState();
            com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.resetOhtCache();
            if (com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.SELF_RADIATION_ON)
                com.EyeOfHarmonyBuffer.sim.atmos.ClimlabEBM.buildSelfRadiationState();
        }
        boolean hitDisk = false;
        if (needSolve) {
            // ★ 2026-11-11（§5-2）：先试磁盘缓存；命中就完全跳过求解。
            LAST_CACHE_SOURCE = "compute";
            LAST_SAVE_BYTES = 0L;
            if (candidateDir != null) {
                java.nio.file.Path cacheFile = candidateDir.resolve(
                        OceanSolutionIO.fileName(worldSeed, fh, StaticOceanSolver.SOLVER_VERSION));
                OceanSolution disk = OceanSolutionIO.readExperiment(cacheFile, worldSeed, fh);
                if (disk != null) {
                    sol = disk; seed = worldSeed; flagsHash = fh;
                    loadedRoot = candidateDir;
                    LAST_CACHE_SOURCE = "disk";
                    hitDisk = true;
                }
            }
        } else {
            LAST_CACHE_SOURCE = "memory";
        }
        if (needSolve && !hitDisk) {
            DiagnosticSeaSurfaceForcing raw = new DiagnosticSeaSurfaceForcing(worldSeed, CELL, 12500);
            OceanGrid grid;
            SeaSurfaceForcing f;
            // ★ 2026-12-07（世界定义 v1 · 4→2）：只保留整周网格。
            //   fullCycle 的网格 z **就是**世界 z（0…4·MAX_D），所以抽头直接用 raw，
            //   不再需要 SphereSeaSurfaceForcing 的 z 映射（那个映射只为旧的半球网格存在）。
            //   PROD_BATHY_ON 现在只决定"是否开海底地形"，不再决定网格拓扑。
            OceanGrid.BATHY_ON = PROD_BATHY_ON && BATHY_DATA_ON;
            grid = com.EyeOfHarmonyBuffer.sim.world.World.grid(worldSeed, CELL, 0.0);
            f = raw;
            OceanSolution candidate;
            if (COUPLING_ON) {
                AirSeaCoupling.Result cr = AirSeaCoupling.run(grid, worldSeed, f, 0.0, 0, 5000,
                        Math.max(1, COUPLING_ITERATIONS));
                candidate = cr.solution;
            } else {
                candidate = StaticOceanSolver.solve(grid, worldSeed, f, 0.0, 1, 0, 5000);
            }
            loadedRoot = candidateDir;
            candidate.requirePhysicalDomain();
            sol = candidate;
            seed = worldSeed;
            flagsHash = fh;      // ★ 2026-11-06：缓存键含开关指纹
            // ★ 2026-11-11（§5-2）：落盘（原子写：先写 .tmp 再 rename）。
            if (candidateDir != null && sol != null) {
                try {
                    java.nio.file.Files.createDirectories(candidateDir);
                    java.nio.file.Path saveFile = candidateDir.resolve(
                            OceanSolutionIO.fileName(worldSeed, fh, StaticOceanSolver.SOLVER_VERSION));
                    OceanSolutionIO.write(saveFile, sol, fh);
                    LAST_SAVE_BYTES = java.nio.file.Files.size(saveFile);
                    LAST_CACHE_SOURCE = "compute+saved";
                } catch (java.io.IOException e) {
                    System.out.println("WARN OCEAN_CACHE_WRITE_FAILED " + e);
                } catch (RuntimeException e) {
                    System.out.println("WARN OCEAN_CACHE_WRITE_FAILED " + e);
                }
            }
        }
        // ★★ 2026-11-06（P484 在共享 JVM 里 FAIL 的根因）：冰提供者必须在**每次**返回解时确保装着，
        //   而原来它写在“构建”分支里 ⟹ 缓存命中时不装。
        //   只要有人把 ICE_PROVIDER 置空（OceanField.uninstall()、换世界、clearDerivedCaches），
        //   之后再调 solution() 就永远拿回一个“有解但没有冰”的世界 —— 生产上同样成立（换世界后冰会消失）。
        if (needSolve || Atmosphere.ICE_PROVIDER == null) sol.restoreAtmosphere();
        if ((hitDisk || Atmosphere.ICE_PROVIDER == null) && sol != null) {
            final OceanSolution s = sol;
            Atmosphere.ICE_PROVIDER = new Atmosphere.IceProvider() {
                @Override public double iceFraction(int x, int z) { return iceAt(s, x, z, false); }
                @Override public double iceThickness(int x, int z) { return iceAt(s, x, z, true); }
                @Override public double iceSurfaceTemp(int x, int z) { return iceTempAt(s, x, z); }
            };
        }
        return sol;
    }

    private static double iceTempAt(OceanSolution s, int x, int z) {
        if (regionActive()) return OceanRegionProduction.iceTempAt(x, z, s.key.worldSeed);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return s.state.iceSurfaceTemp[j * g.nx + i];
    }

    private static double iceAt(OceanSolution s, int x, int z, boolean thickness) {
        if (regionActive()) return OceanRegionProduction.iceAt(x, z, s.key.worldSeed, thickness);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return 0.0;
        return thickness ? s.state.iceActualThickness(i,j) : s.state.iceFraction[g.idx(i,j)];
    }

    /**
     * ★ 2026-11-05（P484 判据要问“这里有 3D 水吗”）：该 (x,z) 是否落在 3D 网格的湿格上。
     *
     * <p>为什么要问：chunk 路径的冰是【大气最冷月温度】判据，它对陆地/无 3D 水的格点照样给冰；
     * 而 3D 冰只在湿格里存在（干格 `iceAt` 恒 0）。比较两者前必须先排除“3D 无水的格点”，
     * 否则量到的是**定义域差异**，不是物理矛盾。
     */
    /** ★ 2026-11-05：3D 解的表层流速 (u,v)，供 /talosmap 的洋流箭头用。无 3D 水返回 NaN。 */
    public static synchronized double atU(int x, int z, int worldSeed) {
        if (regionActive()) return OceanRegionProduction.atU(x, z, worldSeed);
        OceanSolution s = solution(worldSeed);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return s.state.u[s.state.idx(i, j, 0)];
    }

    public static synchronized double atV(int x, int z, int worldSeed) {
        if (regionActive()) return OceanRegionProduction.atV(x, z, worldSeed);
        OceanSolution s = solution(worldSeed);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return s.state.v[s.state.idx(i, j, 0)];
    }

    /**
     * ★ 2026-11-06：**逐季**表层水温（K）。si = 季节下标（0..SEASONAL_N-1）。无水/无季节数据返回 NaN。
     * <p>返回**绝对温度**（不减纬带平均）：同纬度两点相减时该项自然抵消。
     */
    public static synchronized double atTSeason(int x, int z, int worldSeed, int si) {
        if (regionActive()) return OceanRegionProduction.atTSeason(x, z, worldSeed, si);
        OceanSolution s = solution(worldSeed);
        double[][] seas = s.surfaceTBySeason;
        if (seas == null || si < 0 || si >= seas.length || seas[si] == null) return Double.NaN;
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return seas[si][j * g.nx + i];
    }

    public static synchronized boolean wetAt(int x, int z, int worldSeed) {
        if (regionActive()) return OceanRegionProduction.wetAt(x, z, worldSeed);
        OceanSolution s = solution(worldSeed);
        OceanGrid g = s.state.grid;
        return g.isWet(indexX(g, x), indexZ(g, z));
    }

    public static synchronized double atT(int x, int z, int worldSeed) {
        if (regionActive()) return OceanRegionProduction.atT(x, z, worldSeed);
        OceanSolution s = solution(worldSeed);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return s.surfaceT[j * g.nx + i];
    }

    /** ★ 2026-11-12（NUPWELL 取证）：3D 解的**表层垂直速度** w（m/s，正 = 向上 = 上升流）。 */
    public static synchronized double atW(int x, int z, int worldSeed) {
        if (regionActive()) return OceanRegionProduction.atW(x, z, worldSeed);
        OceanSolution s = solution(worldSeed);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return s.state.w[s.state.idx(i, j, 0)];
    }

    /** ★ 2026-11-12（NUPWELL 取证）：投影算出的**面**垂直速度 wF（m/s，正 = 向上）。 */
    public static synchronized double atWF(int x, int z, int worldSeed) {
        if (regionActive()) return OceanRegionProduction.atWF(x, z, worldSeed);
        OceanSolution s = solution(worldSeed);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return s.state.wF[s.state.idx(i, j, 0)];
    }

    public static synchronized double atS(int x, int z, int worldSeed) {
        if (regionActive()) return OceanRegionProduction.atS(x, z, worldSeed);
        OceanSolution s = solution(worldSeed);
        OceanGrid g = s.state.grid;
        int i = indexX(g, x), j = indexZ(g, z);
        if (!g.isWet(i, j)) return Double.NaN;
        return s.state.s[s.state.idx(i, j, 0)];
    }

    public static double atAnomaly(int x, int z, int worldSeed) {
        double t = atT(x, z, worldSeed);
        if (!Double.isFinite(t)) return 0.0;
        int zz = z;
        return t - Atmosphere.seaSurfaceTemp(WorldContract.latOf(zz), 0.0);
    }

    private static int indexX(OceanGrid g, int x) {
        return AirSeaCoupling.indexX(g, x);
    }

    private static int indexZ(OceanGrid g, int z) {
        return AirSeaCoupling.indexZ(g, z);
    }
}
