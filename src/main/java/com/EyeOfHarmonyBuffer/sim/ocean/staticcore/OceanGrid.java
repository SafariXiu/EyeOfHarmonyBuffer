package com.EyeOfHarmonyBuffer.sim.ocean.staticcore;

import com.EyeOfHarmonyBuffer.sim2.land.GeoContext;
import com.EyeOfHarmonyBuffer.sim.world.PlanetMetric;
import com.EyeOfHarmonyBuffer.sim.world.WorldContract;

/**
 * F5 静态气候解的基础网格：WIDTH_LAPS x 40,000 km（1 圈 = 40,000）、72 x 72 x 15。
 * x 周期、y 墙、LandV3 mask；不依赖 MITgcm。
 */
public final class OceanGrid {

    /**
     * ★ 2026-11-03（阶段 0.5）：144 -> 72。宽度从 2 圈（80,000 km）改回 1 圈（40,000 km）后，
     * 保持格距 555.6 km（5°）不变，必须同时把列数减半——否则 dx 会变成 277.8 km，
     * 而 {@code BarotropicSolver} 的 Laplacian/beta 离散假定 dx=dy，会引入各向异性误差。
     * <p>分辨率与 v7 相同（5°），变的只有【域宽】与【旋度配对】两项，便于 A/B。
     */
    /** x 方向邻居的**唯一入口**（本世界 x 是环形，±1 必须取模）。 */
    public int eastOf(int i) { return (i + 1) % nx; }

    public int westOf(int i) { return (i - 1 + nx) % nx; }

    public static final int NX = 72;
    public static final int NY = 72;
    public static final int NZ = 15;
    /**
     * 口径：x 方向跨几圈赤道。
     * <p>★ 2026-11-03（阶段 0.5）：2.0 -> 1.0。旧值来自 MITgcm 80k 的
     * {@code delX=144*555555.5556}，使海洋箱宽 = 2 圈赤道（80,000 km），
     * 与大气/陆地/降水（40,000 km）不一致；同一块大陆会被复制两遍。
     * <p>1.0 = 行星周长 40,000 km。格距随之变成 dx=277.8 km（2.5°）、dy=555.6 km（5°）——
     * <b>各向异性是过渡态</b>，区域 1° 架构（3D海洋-无限世界架构.md §3）会重新定义。
     */
    public static final double WIDTH_LAPS = 1.0;
    // ★ 2026-11-17 更正（约定 4：历史段落必须自证是历史）：WIDTH_LAPS=1.0 ⟹ 1 圈 = 40,000 km。
    //   旧注释写的 "= 80,000,000（逐位不变）" 是 2026-11-03 阶段 0.5 之前的 2 圈口径，已过期。
    public static final double WIDTH_M = WIDTH_LAPS * PlanetMetric.CIRCUMFERENCE_M;
    public static final double HEIGHT_M = WorldContract.Z_CYCLE;                      // = 40,000,000（一整条经圈）
    public static final double[] DZ = {
        50, 60, 70, 80, 90, 100, 110, 120, 130, 140, 150, 160, 170, 180, 190
    };

    /**
     * ★ 2026-11-04（阶段 3）：是否启用海底地形。
     *
     * <p>false（默认）= 平底 1,800 m、15 层，与阶段 2 逐位相同。
     * <p>true = 每列从 LandV3 的负高程取水深，换 25 层（{@link #DZ_BATHY}），
     * 海底以下的层置干（{@link #wetLayers}）。
     * <p>为什么必须做：`NBATHY` 实测洋底深度中位 4,540 m，平底 1,800 m 把 84–91% 的
     * 洋柱截到不足一半——体积、热容量、MOC 深度全被低估。
     */
    public static boolean BATHY_ON = false;

    /**
     * 阶段 3 对照开关：true（默认）= 用 LandV3 水深截断洋柱；
     * false = 25 层**全柱满深**（只改层数/深度，不改地形）——用来把
     * “深度标度”与“地形掩膜”两项分开。
     */
    public static boolean BATHY_MASK_ON = true;

    /**
     * 25 层：0–1,900 m（现有 15 层，表层 50 m）+ 150…375 m 的 10 层（2,625 m）⟹ 总深 4,525 m。
     * <p>深层厚度按 150→375 m 渐增；这是<b>结构选择</b>（P3c），不是拟合参数。
     */
    public static final double[] DZ_BATHY = {
        50, 60, 70, 80, 90, 100, 110, 120, 130, 140, 150, 160, 170, 180, 190,
        150, 175, 200, 225, 250, 275, 300, 325, 350, 375
    };

    // ★ 2026-11-12 退役：`SPHERE_ON` 已删除 —— 全仓只有声明、零读取点（死字段）。
    //   球面与否由 `OceanGrid.sphere(...)` 构造器决定，生产端走的是构造器而不是这个开关。

    /**
     * 球面域的高（m）：极到极 = πR = 20,000 km = 2*MAX_D。
     * <p>★ 2026-11-24（S0.5）：原来是字面量 20_000_000.0 —— 与 {@link WorldContract#MAX_D}
     * 的派生关系被写死，PLANET_SCALE 消融实验（守则允许改这一个常数复现旧小世界）时
     * 它**不跟着缩** ⟹ 球面父解的 y 轴与 latOf 会脱钩。改为派生（当前值逐位相同）。
     */
    public static final double HEIGHT_SPHERE_M = 2.0 * WorldContract.MAX_D;

    public final int nx, ny, nz;
    public final double dx, dy;
    public final double[] dz;
    /** 各层【格心】深度（m，从海面算起）；供分层扩散率等使用。 */
    public final double[] zCenter;
    public final boolean[] wet;
    /**
     * 每列的有效层数（阶段 3）：湿层从 k=0 连续到 wetLayers-1，海底以下为干。
     * <p>BATHY_ON=false 时恒为 nz（老行为）。
     */
    public final int[] wetLayers;
    /** 是否球面网格（A0）；false = 旧笛卡尔箱。 */
    public final boolean sphere;
    public final int x0, z0;

    private OceanGrid(int nx, int ny, int nz, double dx, double dy,
                      double[] dz, boolean[] wet, int[] wetLayers, int x0, int z0) {
        this(nx, ny, nz, dx, dy, dz, wet, wetLayers, x0, z0, false);
    }

    /**
     * 探针/落盘恢复：用同一组参数重建网格（不做地形采样，也不改任何既有路径）。
     * <p>为什么要它：生产解每次 JVM 重算 ~11 min，而探针只需要同一个网格 + 状态。
     */
    public static OceanGrid restore(int nx, int ny, int nz, double dx, double dy, double[] dz,
                                    boolean[] wet, int[] wetLayers, int x0, int z0, boolean sphere) {
        return new OceanGrid(nx, ny, nz, dx, dy, dz, wet, wetLayers, x0, z0, sphere);
    }

    static OceanGrid restoreCached(int nx, int ny, int nz, double dx, double dy, double[] dz,
                                   boolean[] wet, int[] layers, int x0, int z0, boolean sphere, boolean periodic) {
        return new OceanGrid(nx, ny, nz, dx, dy, dz, wet, layers, x0, z0, sphere, periodic);
    }

    private OceanGrid(int nx, int ny, int nz, double dx, double dy,
                      double[] dz, boolean[] wet, int[] wetLayers, int x0, int z0,
                      boolean sphere) {
        this(nx, ny, nz, dx, dy, dz, wet, wetLayers, x0, z0, sphere, false);
    }

    private OceanGrid(int nx, int ny, int nz, double dx, double dy,
                      double[] dz, boolean[] wet, int[] wetLayers, int x0, int z0,
                      boolean sphere, boolean periodicFaces) {
        this.nx = nx; this.ny = ny; this.nz = nz;
        this.dx = dx; this.dy = dy; this.dz = dz;
        this.wet = wet; this.wetLayers = wetLayers; this.x0 = x0; this.z0 = z0;
        this.sphere = sphere;
        // Topology belongs to the factory, not to the coincidence of a patch height and origin.
        this.zSeam = periodicFaces;
        this.zCenter = new double[nz];
        double zc = 0.0;
        for (int k = 0; k < nz; k++) { zCenter[k] = zc + 0.5 * dz[k]; zc += dz[k]; }
    }

    /**
     * 阶段 3：按 LandV3 的负高程算每列有效层数（整层法；partial cell 以后再做）。
     * <p>BATHY_ON=false 时直接返回总层数 ⟹ 与阶段 2 逐位相同。
     */
    private static int layersFor(GeoContext geo, int cell, double x, double z, double[] dz) {
        int xM = GeoContext.nearestMetre(x), zM = GeoContext.nearestMetre(z);
        if (geo.landMask(xM, zM)) return 0;
        if (!BATHY_ON || !BATHY_MASK_ON) return dz.length;
        double depth = -geo.elevationM(xM, zM, cell);
        if (!(depth > 0.0)) return 0;
        double cum = 0.0;
        int n = 0;
        for (int k = 0; k < dz.length; k++) {
            cum += dz[k];
            if (cum <= depth) n++; else break;
        }
        return n;
    }

    /**
     * ★ 2026-11-03（阶段 2）：任意域 patch（无限世界架构 §2）。
     *
     * <p>与整周网格的唯一区别：<b>不做 x 折叠、不跨 z 周期</b>——世界无限、海陆不周期，
     * patch 必须看到自己位置的真实 LandV3。y 两端暂用墙；sponge 边界在阶段 2b 接入
     * （届时墙只保留在真海岸）。
     */
    public static OceanGrid patch(int worldSeed, int cell, int x0, int z0,
                                  int nx, int ny, double widthM, double heightM) {
        return patch(worldSeed, cell, x0, z0, nx, ny, widthM, heightM, false);
    }

    /**
     * ★ 2026-11-04（阶段 2c）：{@code openY=true} 时 y 两端【不设墙】，保留为湿的 ghost 行：
     * 由 sponge 钉到父、由父 psi 规定穿过边界的输运。真海岸仍然按 LandV3 判干。
     */
    public static OceanGrid patch(int worldSeed, int cell, int x0, int z0,
                                  int nx, int ny, double widthM, double heightM, boolean openY) {
        GeoContext geo = GeoContext.forLegacySeed(com.EyeOfHarmonyBuffer.sim.runtime.SimTerrain.seedOf(worldSeed));
        GeoContext.nearestMetre(x0 + (nx - 0.5) * (widthM / nx));
        GeoContext.nearestMetre(z0 + (ny - 0.5) * (heightM / ny));
        double dx = widthM / nx, dy = heightM / ny;
        boolean[] wet = new boolean[nx * ny];
        int[] wl = new int[nx * ny];
        double[] dz = BATHY_ON ? DZ_BATHY : DZ;
        for (int j = 0; j < ny; j++) {
            double z = z0 + (j + 0.5) * dy;
            for (int i = 0; i < nx; i++) {
                double x = x0 + (i + 0.5) * dx;
                boolean wall = !openY && (j == 0 || j == ny - 1);
                int n = wall ? 0 : layersFor(geo, cell, x, z, dz);
                wl[j * nx + i] = n;
                wet[j * nx + i] = n > 0;
            }
        }
        return new OceanGrid(nx, ny, dz.length, dx, dy, dz, wet, wl, x0, z0);
    }

    /** 测试用：y 墙，其余全湿。 */
    public static OceanGrid allWet(int x0, int z0) {
        boolean[] wet = new boolean[NX * NY];
        int[] wl = new int[NX * NY];
        for (int j = 1; j < NY - 1; j++) {
            for (int i = 0; i < NX; i++) { wet[j * NX + i] = true; wl[j * NX + i] = NZ; }
        }
        return new OceanGrid(NX, NY, NZ, WIDTH_M / NX, HEIGHT_M / NY, DZ, wet, wl, x0, z0);
    }

    /** Full-cycle grids have two guard rows, never extra pressure unknowns. */
    public final boolean zSeam;

    private static void mirrorGuards(int nx, int ny, boolean[] mask, int[] layers) {
        for (int guard : new int[]{0, ny - 1}) {
            int src = guard == 0 ? ny - 2 : 1;
            System.arraycopy(mask, src * nx, mask, guard * nx, nx);
            System.arraycopy(layers, src * nx, layers, guard * nx, nx);
        }
    }

    /** Build a periodic planar fixture without mutating its input geometry. */
    public OceanGrid withPeriodicFaces() {
        if (sphere || ny < 4) throw new IllegalArgumentException("requires planar guard rows");
        if (zSeam) return this;
        boolean[] mask = wet.clone();
        int[] layers = wetLayers.clone();
        mirrorGuards(nx, ny, mask, layers);
        return new OceanGrid(nx, ny, nz, dx, dy, dz.clone(), mask, layers, x0, z0, false, true);
    }

    // Pressure unknowns exist only on physical rows, never on a guard.
    int pressureRow(int j) {
        if (!zSeam) return j;
        return j == 0 ? ny - 2 : j == ny - 1 ? 1 : j;
    }

    void syncProjectedFaces(OceanState st) {
        if (!zSeam) return;
        for (int k = 0; k < nz; k++) {
            System.arraycopy(st.vF, st.idx(0, ny - 2, k), st.vF, st.idx(0, 0, k), nx);
            System.arraycopy(st.vF, st.idx(0, 1, k), st.vF, st.idx(0, ny - 1, k), nx);
        }
    }

    /**
     * ★ 2026-12-08（施工第 2 步）：**接缝同步**——把物理周期两端的值写进守卫行。
     *
     * <p>调用点：{@link OceanState#fillDryGhosts()} 末尾（每个 substep 一次，与干格填充同一时机）。
     * <p>为什么不是"周期取模"：187 处循环写的是 `j=1..ny-2`，守卫行只是让它们读到正确的邻居，
     * 结果不写回 ⟹ 不引入额外自由度（见 `工作目录/中期/Z周期化施工计划-2026-12-08.md`）。
     */
    public void syncSeam(OceanState st) {
        if (!zSeam) return;
        int jA = 1, jB = ny - 2;              // 物理两端
        copyRow(st, jB, 0);                   // 行 0 ← 接缝另一侧
        copyRow(st, jA, ny - 1);              // 行 ny-1 ← 另一端
    }

    private void copyRow(OceanState st, int src, int dst) {
        int n2 = nx;
        for (int k = 0; k < nz; k++) {
            int qs = st.idx(0, src, k);
            int qd = st.idx(0, dst, k);
            System.arraycopy(st.t, qs, st.t, qd, n2);
            System.arraycopy(st.s, qs, st.s, qd, n2);
            System.arraycopy(st.u, qs, st.u, qd, n2);
            System.arraycopy(st.v, qs, st.v, qd, n2);
            System.arraycopy(st.w, qs, st.w, qd, n2);
            System.arraycopy(st.uF, qs, st.uF, qd, n2);
            System.arraycopy(st.vF, qs, st.vF, qd, n2);
            System.arraycopy(st.uEF, qs, st.uEF, qd, n2);
            System.arraycopy(st.vEF, qs, st.vEF, qd, n2);
            System.arraycopy(st.wEF, qs, st.wEF, qd, n2);
            System.arraycopy(st.wF, qs, st.wF, qd, n2);
        }
        int js = src * nx, jd = dst * nx;
        System.arraycopy(st.surfaceW, js, st.surfaceW, jd, n2);
        System.arraycopy(st.iceFraction, js, st.iceFraction, jd, n2);
        System.arraycopy(st.iceThickness, js, st.iceThickness, jd, n2);
        System.arraycopy(st.snowThickness, js, st.snowThickness, jd, n2);
        System.arraycopy(st.mixedLayerDepth, js, st.mixedLayerDepth, jd, n2);
        System.arraycopy(st.iceSaltFlux, js, st.iceSaltFlux, jd, n2);
        System.arraycopy(st.snowMeltFlux, js, st.snowMeltFlux, jd, n2);
        System.arraycopy(st.iceFreshThickness, js, st.iceFreshThickness, jd, n2);
        System.arraycopy(st.iceFreshFlux, js, st.iceFreshFlux, jd, n2);
        System.arraycopy(st.iceReturnFreshWater, js, st.iceReturnFreshWater, jd, n2);
        System.arraycopy(st.snowToIceSeason, js, st.snowToIceSeason, jd, n2);
        System.arraycopy(st.iceSurfaceTemp, js, st.iceSurfaceTemp, jd, n2);
        System.arraycopy(st.meltPondArea, js, st.meltPondArea, jd, n2);
        System.arraycopy(st.meltPondDepth, js, st.meltPondDepth, jd, n2);
        // ★ 2026-12-08：**eta 与 psi 也必须同步**。它们虽然是"每季重解"的诊断量，
        //   但自由面/正压的模板会读 j-1 / j+1 ⟹ 守卫行是 0 就等于假墙。
        //   实测：生产窗口第 1 年 j=1 的 eta = 21.8 m（正常 ~1 m），uF 被投影修正到 −7.4e4。
        System.arraycopy(st.eta, js, st.eta, jd, n2);
        System.arraycopy(st.psi, js, st.psi, jd, n2);
        for (int c = 0; c < com.EyeOfHarmonyBuffer.sim.ocean.staticcore.IceThicknessDistribution.NCAT; c++) {
            System.arraycopy(st.itd.area[c], js, st.itd.area[c], jd, n2);
            System.arraycopy(st.itd.volume[c], js, st.itd.volume[c], jd, n2);
            System.arraycopy(st.itd.snow[c], js, st.itd.snow[c], jd, n2);
            System.arraycopy(st.itd.fresh[c], js, st.itd.fresh[c], jd, n2);
        }
    }

    public int idx(int i, int j) {
        int ii = i % nx;
        if (ii < 0) ii += nx;
        return j * nx + ii;
    }

    public boolean isWet(int i, int j) {
        if (j < 0 || j >= ny) return false;
        // ★ 2026-11-05（性能，逐位不变）：绝大多数调用点的 i 已在 [0,nx) ⟹ 走免取模快路径。
        //   JFR 复采（优化后）里 isWet 仍占 19.2%，主要成本就是 idx() 的 i % nx（负数取模）。
        if (i >= 0 && i < nx) return wet[j * nx + i];
        int ii = i % nx;
        if (ii < 0) ii += nx;
        return wet[j * nx + ii];
    }

    /**
     * ★ 2026-11-05（性能，逐位不变）：调用者**保证** 0 <= i < nx 时的湿判据。
     *
     * <p>为什么单开一个：`isWet` 内部走 `idx()`，那里有 `i % nx`（**负数取模**）。
     * JFR 调用链实测 `isWet` 占 **34.9%** 的样本（applyL 20.9% + 平流 10.0% + 自由面 3.1%），
     * 而热循环里的 i 本来就落在 [0,nx) ⟹ 取模是纯浪费。
     * <p>判据与 `isWet` 完全一致（同一张 wet 表、同一套 j 边界规则），只是省掉环绕。
     */
    public boolean isWetRaw(int i, int j) {
        return USE_WETRAW ? (j >= 0 && j < ny && wet[j * nx + i]) : isWet(i, j);
    }

    /** ★ 2026-11-05：A/B 开关（-Deoh.wetraw=false 关掉快路径），默认开。 */
    public static boolean USE_WETRAW = Boolean.parseBoolean(System.getProperty("eoh.wetraw", "true"));

    /** 阶段 3：3D 湿判据（k >= wetLayers 的层是海底以下的干格）。 */
    public boolean isWet(int i, int j, int k) {
        if (j < 0 || j >= ny || k < 0 || k >= nz) return false;
        return k < wetLayers[idx(i, j)];
    }

    /** 该列的有效层数（0 = 陆地/墙）。 */
    public int wetLayers(int i, int j) {
        if (j < 0 || j >= ny) return 0;
        return wetLayers[idx(i, j)];
    }

    /** 该列的洋底深度（m）= 湿层厚度之和。 */
    public double columnDepthM(int i, int j) {
        int n = wetLayers(i, j);
        double d = 0.0;
        for (int k = 0; k < n; k++) d += dz[k];
        return d;
    }

    public double xOf(int i) { return x0 + (i + 0.5) * dx; }
    public double zOf(int j) { return z0 + (j + 0.5) * dy; }

    /** 世界坐标 → 列下标（x 周期回卷）。2026-11-20（D1b）：沃克风需要按 (x,z) 查 SST 梯度。 */
    public int iOf(double x) {
        int i = (int) Math.floor((x - x0) / dx);
        i %= nx;
        return i < 0 ? i + nx : i;
    }
    /** 世界坐标 → 行下标（z 夹边）。 */
    public int jOf(double z) {
        int j = (int) Math.floor((z - z0) / dy);
        return Math.max(0, Math.min(ny - 1, j));
    }

    /**
     * 行 j 的纬度（rad）。
     * <p>球面：+90°（z=0，北极）→ −90°（z=20,000 km，南极），单调；
     * <p>笛卡尔：沿用 {@link WorldContract#latOf(int)}（与旧路径逐位相同）。
     */
    public double latAt(int j) {
        if (sphere) return Math.PI / 2.0 - (zOf(j) / HEIGHT_SPHERE_M) * Math.PI;
        return WorldContract.latOf((int) Math.round(zOf(j)));
    }

    /**
     * ★ 2026-12-07（用户裁决：极点是线、X 无限无周期）：**几何度量的唯一入口**。
     *
     * <p>`WorldGeometry.PLANE = true` 时返回 <b>1.0</b>（均匀平面度量）：面积、散度、泊松算子、
     * 纬向平均、极区钳位全部随之变成均匀权重，且极点不再有奇点。
     * <p>历史球面值保留在 `else` 分支**仅供回退取证**（A3-④：生产不得回退）。
     * <p>⚠ 物理里需要的 `cos φ`（太阳高度、β）**不走这里**，它们直接算 `Math.cos(latAt)`。
     */
    public double cosLat(int j) {
        return com.EyeOfHarmonyBuffer.sim.world.WorldGeometry.PLANE ? 1.0 : Math.cos(latAt(j));
    }

    /** 该列单元的真实面积（m²）：球面 = dx*dy*cos(lat)。 */
    public double cellAreaM2(int j) { return dx * dy * cosLat(j); }

    /**
     * ★ 2026-11-04（A0）：全球球面网格。
     * <p>y = 0–20,000 km（北极 → 南极），x = 40,000 km 周期；极点两行干。
     * <p>陆地/水深在对应的真实纬度上采样（用 {@link WorldContract#zOfLat(double)} 把
     * 纬度映射回世界 z），所以海陆与大气/陆地场一致。
     */
    /**
     * ★ 2026-12-08 改名（原名 `SPHERE_NX/SPHERE_NY`）：**世界窗口的分辨率**。
     *
     * <p>世界只有一种拓扑（{@link #fullCycle}）：144 列 × 144 个物理纬行（+2 守卫行）× 15 层。
     * 旧名带 "sphere"，会让人以为这里还有一个球面世界；2026-12-08 改名为 WORLD_NX/NY。
     * 默认 144×72 与历史逐位一致；改这两个值只用于分辨率实验（缓存键会变）。
     */
    public static int WORLD_NX = 144;
    public static int WORLD_NY = 72;

    /**
     * ★ 2026-12-07（P3 几何底座，**探针专用**）：**一整个 Z 周期窗口**。
     *
     * <p>为什么要它：用户裁决「极点是线、X 无限无周期」。旧的**半周期**网格（已删除，曾名
     * `OceanGrid.sphere`）把两个极点放在上下两条边界上、只能当墙；**整周期窗口里两个极点变成
     * 内部的两条线**，赤道落在周期的接缝上（z=0 ≡ z=Z_CYCLE），这才谈得上"极点去墙"。
     *
     * <p>★ 关键简化：整周期窗口里**网格 z 就是世界 z**（0…40,000 km），
     * 因此 terrain/水深直接用 `PlateField(x, z)` 采样，**不需要** `zOfLat` 的任何支映射。
     *
     * 物理行 1..2*WORLD_NY。两端守卫复制对侧湿格、有效层数与状态，不另行采样地形。
     */
    public static OceanGrid fullCycle(int worldSeed, int cell, double x0M) {
        GeoContext geo = GeoContext.forLegacySeed(com.EyeOfHarmonyBuffer.sim.runtime.SimTerrain.seedOf(worldSeed));
        int originX = GeoContext.nearestMetre(x0M);
        final int nxs = WORLD_NX;
        final int nPhys = 2 * WORLD_NY;          // 物理周期 = 144 行
        final int nys = nPhys + 2;                // ★ guard-row：j=0 与 j=ny-1 是接缝守卫
        double dx = WIDTH_M / nxs;
        double dy = HEIGHT_M / nPhys;             // 277.78 km（物理行距）
        int z0i = -(int) Math.round(dy);          // 让 j=0 落在接缝另一侧（zOf 可为负，latOf 自动回卷）
        boolean[] wet = new boolean[nxs * nys];
        int[] wl = new int[nxs * nys];
        double[] dz = BATHY_ON ? DZ_BATHY : DZ;
        for (int j = 1; j <= nPhys; j++) {
            double z = z0i + (j + 0.5) * dy;
            for (int i = 0; i < nxs; i++) {
                double x = x0M + (i + 0.5) * dx;
                // ★ 极点**不置干**：极点在平面公式里是一条线（折叠），不是墙。
                int n = layersFor(geo, cell, x, z, dz);
                wl[j * nxs + i] = n;
                wet[j * nxs + i] = n > 0;
            }
        }
        mirrorGuards(nxs, nys, wet, wl);
        return new OceanGrid(nxs, nys, dz.length, dx, dy, dz, wet, wl,
                originX, z0i, false, true);
    }

    public int wetCount() {
        int n = 0;
        for (boolean b : wet) if (b) n++;
        return n;
    }

    @Override public String toString() {
        return "OceanGrid(" + nx + "x" + ny + "x" + nz
            + ", " + (WIDTH_M / 1000) + "x" + (HEIGHT_M / 1000) + " km"
            + ", wet=" + wetCount() + ")";
    }
}
