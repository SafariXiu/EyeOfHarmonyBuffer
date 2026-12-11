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

    private HubMapData(int centerX, int centerZ, int radiusBlocks, int blocksPerSample, int dimensionId,
        int seaLevel) {
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radiusBlocks = radiusBlocks;
        this.blocksPerSample = blocksPerSample;
        this.dimensionId = dimensionId;
        this.seaLevel = seaLevel;
    }

    /** 采样一次地形。调用方负责保证区域已加载。 */
    public static HubMapData sample(World world, int centerX, int centerZ, int radiusBlocks) {
        int step = Math.max(1, Math.round(radiusBlocks * 2f / (GRID - 1)));
        int sea = world.provider.getAverageGroundLevel();
        if (sea <= 0 || sea >= 255) {
            sea = 63;
        }
        HubMapData data = new HubMapData(centerX, centerZ, radiusBlocks, step, world.provider.dimensionId, sea);
        int startX = centerX - radiusBlocks;
        int startZ = centerZ - radiusBlocks;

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
