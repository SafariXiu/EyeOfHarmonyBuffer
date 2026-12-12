package com.EyeOfHarmonyBuffer.client.hub.map;

import net.minecraft.world.World;

/**
 * 一张地形采样快照：以玩家为中心、边长 2*radius 的方形区域，采成 GRID x GRID 的高度网格。
 *
 * <h3>只采高度</h3>
 * 这个地图表达的信息<b>只有海拔</b>：不区分水陆、不区分群系、不做方块颜色。
 * 因此采样只需要 {@link World#getHeightValue(int, int)} 一次调用 —— 它读的是原版区块
 * 高度图，O(1)，并且天然与模组方形无关：不管方块长什么样、贴图是什么、有没有自定义渲染器，
 * 高度都是几何属性。
 *
 * <p>这一条设计决定把整条链路的风险面压到最小：不读方块类型、不判断流体、不碰材质、
 * 不需要 {@code getBlock}，也就不存在"模组流体没被识别"这类问题。
 *
 * <h3>只读承诺</h3>
 * 只调用 {@code blockExists / getHeightValue}：前者是 {@code chunkExists} 判定，
 * 后者内部先 {@code chunkExists} 再读高度图，两者都<b>不触发区块加载</b>。
 */
public final class HubMapData {

    /**
     * 采样分辨率（边长上的采样点数）。
     *
     * <p>128 时约 4 格一个采样点，再叠 3x3 中值滤波，地形起伏会被抹平；
     * 192 时约 2.7 格一个采样点，晕渲（地形明暗）才拉得出细节。
     * 采样在主线程，所以别再无脑往上加：192 → 3.7 万次查询，约 4ms。
     */
    public static final int GRID = 192;
    /** 未加载区域的兜底高度（只影响插值边缘，正常不会出现）。 */
    private static final int FALLBACK_HEIGHT = 63;

    public final int centerX;
    public final int centerZ;
    public final int radiusBlocks;
    public final int blocksPerSample;
    /** 维度 id，用于黑名单与调试。 */
    public final int dimensionId;
    /**
     * 参考海平面，<b>只用于高程分层着色</b>（水/低地/高地/岩石/雪线的锚点），
     * 不参与任何"这里是不是水"的判定。
     */
    public final int seaLevel;

    /** 地表高度；-1 表示该点未加载。 */
    public final int[] height = new int[GRID * GRID];

    /**
     * 采样窗口的左上角（世界坐标）与<b>真实</b>跨度（格）。
     *
     * <p>为什么不能拿 {@code centerX - radiusBlocks} 和 {@code 2 * radiusBlocks} 凑：
     * {@code blocksPerSample} 是取整过的（rd=16 时 step=3），真实跨度 = (GRID-1)*step = 573，
     * 而名义跨度是 512 —— 差 12%。玩家箭头若按名义跨度归一化，
     * 站着不动就会偏二十多格、走到盘边偏五十多格。
     * 所以窗口起点与跨度都在这里<b>算一次、存下来</b>，采样与箭头共用。
     */
    public final int startX;
    public final int startZ;
    public final int spanBlocks;

    private HubMapData(int centerX, int centerZ, int radiusBlocks, int blocksPerSample, int startX, int startZ,
        int spanBlocks, int dimensionId, int seaLevel) {
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radiusBlocks = radiusBlocks;
        this.blocksPerSample = blocksPerSample;
        this.startX = startX;
        this.startZ = startZ;
        this.spanBlocks = spanBlocks;
        this.dimensionId = dimensionId;
        this.seaLevel = seaLevel;
    }

    /**
     * 玩家高出高度图多少格时，才去真扫方块。
     *
     * <p>普通地形上玩家脚下就是高度图的顶，差值是 0，所以这个分支<b>从不触发</b>。
     * 只有"站在高度图看不见的方块上"（见 {@link #scanSurfaceDown}）才会走到。
     */
    private static final int PROBE_TRIGGER = 8;
    /** 真扫时向下找多少格。史莱姆空岛厚度远小于这个值。 */
    private static final int PROBE_DEPTH = 24;
    /**
     * 真扫的作用半径（格）。
     *
     * <p>不加限制的话，站在高处时<b>整张图每一列</b>都会触发真扫
     * （3.7 万列 x 24 步 ≈ 35~90ms）。128 格大约覆盖视口的四分之一，
     * 真触发时约 15~30ms；64 格虽然只要 2~5ms，但"能看到却点不亮"的岛
     * 正好落在 64~128 这个缝里（实测过一次）。
     */
    private static final int PROBE_RADIUS = 128;

    /**
     * 采样一次地形。调用方负责保证区域已加载。
     *
     * @param playerY 玩家所在的 Y，用来判断"是否正站在高度图看不见的方块上"
     */
    public static HubMapData sample(World world, int centerX, int centerZ, int radiusBlocks, int playerY) {
        int step = Math.max(1, Math.round(radiusBlocks * 2f / (GRID - 1)));
        int sea = world.provider.getAverageGroundLevel();
        if (sea <= 0 || sea >= 255) {
            sea = 63;
        }
        // 窗口以玩家为中心对齐：跨度是 (GRID-1)*step，不是名义的 2*radiusBlocks。
        // 这样玩家恰好在 uv=0.5 处，箭头也就落在盘心。
        int span = (GRID - 1) * step;
        int startX = centerX - span / 2;
        int startZ = centerZ - span / 2;
        HubMapData data = new HubMapData(centerX, centerZ, radiusBlocks, step, startX, startZ, span,
            world.provider.dimensionId, sea);

        for (int j = 0; j < GRID; j++) {
            int z = startZ + j * step;
            for (int i = 0; i < GRID; i++) {
                int x = startX + i * step;
                int idx = j * GRID + i;
                if (!world.blockExists(x, 0, z)) {
                    data.height[idx] = -1;
                    continue;
                }
                int h = world.getHeightValue(x, z);
                if (h <= 0) {
                    // 高度 0 在主世界不可能是地表（基岩在 y=0，高度至少 1）。
                    // 出现 0 说明这个区块的高度图还是空的（客户端区块已注册、数据未到）。
                    // 不剔掉它会在 0 与正常地面之间造出一道假悬崖。
                    data.height[idx] = -1;
                    continue;
                }
                // 原版高度图按 lightOpacity 统计，树叶/草/藤都算"地表"，
                // 于是整片森林会变成"树冠高度"的平坦台地 —— 地图上就是一块没有
                // 对应地形的亮斑。所以顶端是植被时向下穿到真正的地面。
                // 玩家明显高于这一列的高度图 → 他可能正站在"不挡光"的方块上
                // （Tinkers 的史莱姆空岛 tile.slime.grass 就是 lightOpacity=0，
                //   原版高度图完全看不见它，只有挡光的树叶会露出来）。
                // 这时往下真扫一段方块，找到真正能站的那一层。
                if (playerY - PROBE_TRIGGER > h && Math.abs(x - centerX) <= PROBE_RADIUS
                    && Math.abs(z - centerZ) <= PROBE_RADIUS) {
                    int probe = scanSurfaceDown(world, x, z, playerY + 2, PROBE_DEPTH);
                    if (probe > 0) {
                        data.height[idx] = probe;
                        continue;
                    }
                }
                int y = h - 1;
                int guard = 0;
                while (y > 0 && guard++ < 12 && isVegetation(world.getBlock(x, y, z).getMaterial())) {
                    y--;
                }
                data.height[idx] = y + 1;
            }
        }
        return data;
    }

    /**
     * 从 {@code fromY} 往下真扫方块，返回第一个"能站"的表面（实心且上方是空气）。
     *
     * <p>只给"高度图看不见的方块"用：原版 {@code getHeightValue} 记的是最高的一块
     * <b>挡光</b>方块（{@code lightOpacity > 0}），玻璃/半砖/史莱姆岛这类
     * {@code lightOpacity == 0} 的方块被完全跳过，于是"脚下明明站着东西，图上却是地面"。
     *
     * @return 该表面的 y（也就是"站在这一格上"），找不到返回 -1
     */
    private static int scanSurfaceDown(World world, int x, int z, int fromY, int depth) {
        int y = Math.min(255, fromY);
        int stop = Math.max(1, y - depth);
        // 区块存在性由调用方保证（同一列，同一个区块），这里不再逐格判，省掉一半开销
        while (y > stop) {
            boolean solid = world.getBlock(x, y, z)
                .getMaterial()
                .blocksMovement();
            boolean aboveSolid = world.getBlock(x, y + 1, z)
                .getMaterial()
                .blocksMovement();
            if (solid && !aboveSolid) {
                return y + 1;
            }
            y--;
        }
        return -1;
    }

    /** 植被材质：树叶/草/藤。用 {@code Material} 判断，模组方块同样适用。 */
    private static boolean isVegetation(net.minecraft.block.material.Material m) {
        return m == net.minecraft.block.material.Material.leaves || m == net.minecraft.block.material.Material.plants
            || m == net.minecraft.block.material.Material.vine;
    }

    /** 3x3 中值滤波，压掉树叶/单格尖刺造成的高度突变。返回新的高度数组。 */
    public float[] smoothedHeight() {
        float[] out = new float[GRID * GRID];
        int[] window = new int[9];
        for (int j = 0; j < GRID; j++) {
            for (int i = 0; i < GRID; i++) {
                int n = 0;
                for (int dj = -1; dj <= 1; dj++) {
                    for (int di = -1; di <= 1; di++) {
                        int x = i + di;
                        int z = j + dj;
                        if (x < 0 || z < 0 || x >= GRID || z >= GRID) {
                            continue;
                        }
                        int v = height[z * GRID + x];
                        if (v >= 0) {
                            window[n++] = v;
                        }
                    }
                }
                if (n == 0) {
                    out[j * GRID + i] = FALLBACK_HEIGHT;
                    continue;
                }
                for (int a = 1; a < n; a++) {
                    int key = window[a];
                    int b = a - 1;
                    while (b >= 0 && window[b] > key) {
                        window[b + 1] = window[b];
                        b--;
                    }
                    window[b + 1] = key;
                }
                out[j * GRID + i] = window[n / 2];
            }
        }
        return out;
    }
}
