package com.EyeOfHarmonyBuffer.client.hub.map;

/**
 * 地图的<b>纯 CPU 烘焙</b>：把采样快照画成一张 ARGB 像素图。
 *
 * <p>刻意和 {@link HubMapTexture}（GL 上传）分开：
 * <ul>
 *   <li>这个类不碰任何 GL、不碰世界，<b>可以在工作线程跑</b>；</li>
 *   <li>纹理那边只管 gen / bind / texSubImage —— 出问题能一眼分清是"算错了"还是"传错了"。</li>
 * </ul>
 *
 * <h3>画什么</h3>
 * 底：按海拔分层的中性灰阶（水 / 低地 / 高地 / 岩石 / 峰顶）+ 山体晕渲；
 * 线：每 {@value #CONTOUR_INTERVAL} 格一条等高线，每 {@value #INDEX_EVERY} 条加粗成计曲线，
 * 线色<b>随海拔从蓝渐变到黄</b>。
 *
 * <p>线宽由<b>局部坡度</b>决定（{@code grad * 0.55 + 一个像素}）：
 * 坡陡处线自然宽、坡缓处细，不会在陡处糊成一块，也不会在缓处断成虚线。
 */
public final class HubMapBaker {

    private HubMapBaker() {}

    /**
     * 等高线间隔（方块）。
     *
     * <p>这个值直接决定"比例尺"观感：8 格一条会让地图看着像 1:1 的贴身地形；
     * 16 格一条、每 4 条一根计曲线（64 格），才像一张表现"总体起伏"的小比例尺图。
     */
    public static final int CONTOUR_INTERVAL = 8;
    /** 每多少条画一条加粗的计曲线（5 条 = 40 格）。 */
    private static final int INDEX_EVERY = 5;

    // ---- 底色：中性灰阶（水 / 低地 / 高地 / 岩石 / 峰顶）----
    // 不用草绿：底只负责"明暗与层次"，颜色信息全部交给等高线。
    // 保留一点点冷调，避免纯灰发脏。
    private static final int C_WATER_DEEP = 0xFF1A2124;
    private static final int C_WATER_SHALLOW = 0xFF2A3337;
    private static final int C_LOWLAND = 0xFF494D4E;
    private static final int C_UPLAND = 0xFF5C6061;
    private static final int C_ROCK = 0xFF73777A;
    private static final int C_PEAK = 0xFF9A9E9F;

    // ---- 等高线：按海拔取色，低处偏蓝、高处偏黄（三档插值）----
    private static final int C_LINE_LOW = 0xFF2F5FBF;
    private static final int C_LINE_MID = 0xFF3FB0A8;
    private static final int C_LINE_HIGH = 0xFFF2D64B;
    /** 取色跨度下限（格）：地形太平也要有 24 格的色域，否则整片同色。 */
    private static final float MIN_LINE_SPAN = 24f;
    /** 跨度量化步长（格）：按它对齐，避免走一格就整体重新上色。 */
    private static final float LINE_SPAN_QUANT = 16f;

    // ---- 样式 B：分带填灰（等高线之间的区域各填一个灰阶）----
    private static final int C_BAND_LO = 0xFF2C2E2B;
    private static final int C_BAND_HI = 0xFF9A9B94;
    private static final int C_LINE_GRAY = 0xFFD2D2C8;
    private static final int C_LINE_GRAY_INDEX = 0xFFF2F2EE;
    /** 低于这个坡度就不画等高线：平坦地块上"到最近等高线距离"恒为 0，会糊成大色块。 */
    private static final float MIN_SLOPE_FOR_CONTOUR = 0.02f;

    /**
     * 烘焙一张地图。
     *
     * @param size      输出边长（像素），与地图纹理一致
     * @param grayscale true = 分带填灰 + 灰线；false = 海拔灰阶底 + 蓝→黄等高线
     * @return {@code size x size} 的 ARGB 像素，行优先、行 0 = 北
     */
    public static int[] bakePixels(HubMapData data, int size, boolean grayscale) {
        int grid = HubMapData.GRID;
        float[] h = data.smoothedHeight();
        float inv = (float) (grid - 1) / (float) size;

        // 1) 双线性升采样到像素分辨率，并统计高度范围（用于给等高线按海拔取色）
        float[] hs = new float[size * size];
        float hMin = Float.MAX_VALUE;
        float hMax = -Float.MAX_VALUE;
        for (int py = 0; py < size; py++) {
            float gz = py * inv;
            int z0 = Math.min(grid - 1, (int) gz);
            int z1 = Math.min(grid - 1, z0 + 1);
            float tz = gz - z0;
            for (int pxi = 0; pxi < size; pxi++) {
                float gx = pxi * inv;
                int x0 = Math.min(grid - 1, (int) gx);
                int x1 = Math.min(grid - 1, x0 + 1);
                float tx = gx - x0;
                float h00 = h[z0 * grid + x0];
                float h10 = h[z0 * grid + x1];
                float h01 = h[z1 * grid + x0];
                float h11 = h[z1 * grid + x1];
                float top = h00 + (h10 - h00) * tx;
                float bottom = h01 + (h11 - h01) * tx;
                float v = top + (bottom - top) * tz;
                hs[py * size + pxi] = v;
                if (v < hMin) {
                    hMin = v;
                }
                if (v > hMax) {
                    hMax = v;
                }
            }
        }
        if (hMax - hMin < 1f) {
            hMax = hMin + 1f;
        }
        // 等高线色域：按本图高度范围、量化到 16 格、以中值对中
        float lineSpan = Math.max(MIN_LINE_SPAN, Math.round((hMax - hMin) / LINE_SPAN_QUANT) * LINE_SPAN_QUANT);
        float lineLo = (hMin + hMax) * 0.5f - lineSpan * 0.5f;

        // 分带序号的范围：用来把"第几条带"归一化成灰度，保证任何维度都有足够层数
        int bandLo = (int) Math.floor(hMin / CONTOUR_INTERVAL);
        int bandHi = (int) Math.floor(hMax / CONTOUR_INTERVAL);
        if (bandHi <= bandLo) {
            bandHi = bandLo + 1;
        }

        // 2) 逐像素：先铺"带起伏的灰底"，再叠按海拔取色的等高线
        int[] out = new int[size * size];
        float blocksPerPx = (float) (data.radiusBlocks * 2) / (float) size;
        float invBlock = 1f / Math.max(blocksPerPx, 1.0e-4f);
        // 光照方向：左上偏前。用来在纯 2D 地图上造出"斜俯视"的立体感，
        // 不需要真的做透视变换，也能读出高低差。
        final float lightX = -0.50f;
        final float lightY = -0.62f;
        final float lightZ = 0.60f;

        for (int py = 0; py < size; py++) {
            for (int pxi = 0; pxi < size; pxi++) {
                int idx = py * size + pxi;
                float hv = hs[idx];

                float hl = hs[py * size + (pxi > 0 ? pxi - 1 : pxi)];
                float hr = hs[py * size + (pxi < size - 1 ? pxi + 1 : pxi)];
                float hu = hs[(py > 0 ? py - 1 : py) * size + pxi];
                float hd = hs[(py < size - 1 ? py + 1 : py) * size + pxi];
                float dhx = (hr - hl) * 0.5f;
                float dhz = (hd - hu) * 0.5f;
                float grad = (float) Math.sqrt(dhx * dhx + dhz * dhz);

                // 法线 N = (-dh/dx, -dh/dz, 1)，单位化后与光照点乘 —— 地形明暗
                float nx = -dhx * invBlock;
                float nz = -dhz * invBlock;
                float nlen = (float) Math.sqrt(nx * nx + nz * nz + 1f);
                float diffuse = (nx * lightX + nz * lightY + lightZ) / nlen;
                // 灰阶分带只需要轻微晕渲（主信息是带与线）；彩色高程可以给足明暗
                float shade = grayscale ? (0.82f + 0.35f * Math.max(0f, diffuse))
                    : (0.55f + 0.85f * Math.max(0f, diffuse));

                int color;
                if (grayscale) {
                    int band = (int) Math.floor(hv / CONTOUR_INTERVAL);
                    float bandT = (band - bandLo) / (float) (bandHi - bandLo);
                    color = scale(blend(C_BAND_LO, C_BAND_HI, bandT), shade);
                } else {
                    color = scale(hypsometric(hv, data.seaLevel), shade);
                }

                float level = hv / CONTOUR_INTERVAL;
                int nearest = Math.round(level);
                float dist = Math.abs(level - nearest) * CONTOUR_INTERVAL;
                boolean isIndex = Math.floorMod(nearest, INDEX_EVERY) == 0;

                float thickness = grad * 0.55f + blocksPerPx * 0.45f;
                // 上限：即使数据里还有残留断崖，也不能让线宽失控糊成色块
                thickness = Math.min(thickness, blocksPerPx * 2.2f);
                if (isIndex) {
                    thickness *= 1.6f;
                }

                // 平坦处不画线：否则整块平地会被"距离恒为 0"判成一条线，糊成一片亮斑
                if (grad > MIN_SLOPE_FOR_CONTOUR && dist < thickness) {
                    int line;
                    if (grayscale) {
                        line = isIndex ? C_LINE_GRAY_INDEX : C_LINE_GRAY;
                    } else {
                        // 彩色样式：等高线自己扛海拔信息 —— 低处蓝、高处黄
                        line = contourTint(hv, lineLo, lineSpan);
                        if (isIndex) {
                            line = scale(line, 1.3f);
                        }
                    }
                    if (dist < thickness * 0.42f) {
                        color = line;
                    } else {
                        color = blend(color, line, 0.40f);
                    }
                }
                // 整片不透明：圆盘内是"地形图"，世界被挡在外面
                out[idx] = color | 0xFF000000;
            }
        }
        return out;
    }

    /**
     * 等高线按海拔取色：{@link #C_LINE_LOW 蓝} → {@link #C_LINE_MID 青} → {@link #C_LINE_HIGH 黄}。
     *
     * <p>色域对齐到<b>本图的实际高度范围</b>，而不是固定相对海平面 ——
     * 后者的实测问题是：地形全在 60~80 时，整张图都落在色标最下面一成，全是蓝的，
     * 完全没有区分度。改成按本图范围后，起伏总能吃满蓝→黄。
     *
     * <p>为了不让"走一步就重新上色"，范围<b>量化到 16 格一档</b>并以中值对中：
     * 只有跨过 16 格边界时整体色标才会重排。
     */
    private static int contourTint(float h, float lo, float span) {
        float t = (h - lo) / span;
        if (t < 0f) {
            t = 0f;
        } else if (t > 1f) {
            t = 1f;
        }
        return t < 0.5f ? blend(C_LINE_LOW, C_LINE_MID, t * 2f) : blend(C_LINE_MID, C_LINE_HIGH, (t - 0.5f) * 2f);
    }

    /**
     * 样式 A：按海拔分层着色（水 → 低地 → 高地 → 岩石 → 峰顶），现在是<b>中性灰阶</b>。
     *
     * <p>底只表达"明暗与层次"（叠加晕渲后读得出河谷/台地/山脊），
     * 高程信息由等高线的蓝→黄渐变承担。
     * 只依赖高度，所以换任何维度、任何模组地形都成立。
     */
    private static int hypsometric(float h, float sea) {
        float d = h - sea;
        if (d < 0f) {
            return blend(C_WATER_SHALLOW, C_WATER_DEEP, Math.min(1f, -d / 18f));
        }
        if (d < 8f) {
            return C_LOWLAND;
        }
        if (d < 26f) {
            return blend(C_LOWLAND, C_UPLAND, (d - 8f) / 18f);
        }
        if (d < 52f) {
            return blend(C_UPLAND, C_ROCK, (d - 26f) / 26f);
        }
        return blend(C_ROCK, C_PEAK, Math.min(1f, (d - 52f) / 40f));
    }

    /** 两色线性插值（保持不透明）。 */
    private static int blend(int a, int b, float t) {
        if (t <= 0f) {
            return a | 0xFF000000;
        }
        if (t >= 1f) {
            return b | 0xFF000000;
        }
        int r = clamp255((int) ((a >> 16 & 255) + ((b >> 16 & 255) - (a >> 16 & 255)) * t));
        int g = clamp255((int) ((a >> 8 & 255) + ((b >> 8 & 255) - (a >> 8 & 255)) * t));
        int bl = clamp255((int) ((a & 255) + ((b & 255) - (a & 255)) * t));
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    /** 按系数缩放 RGB（保持不透明）。 */
    private static int scale(int color, float k) {
        int r = clamp255((int) ((color >> 16 & 255) * k));
        int g = clamp255((int) ((color >> 8 & 255) * k));
        int b = clamp255((int) ((color & 255) * k));
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }
}
