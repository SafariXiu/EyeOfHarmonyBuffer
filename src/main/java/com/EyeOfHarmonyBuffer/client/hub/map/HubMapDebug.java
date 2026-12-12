package com.EyeOfHarmonyBuffer.client.hub.map;

import com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * 地图诊断：把一次烘焙的结果原样落盘成 PNG。
 *
 * <p>存在的理由：地图"画不出来"有三种完全不同的可能 —— 采样没数据、烘焙没出线、
 * 上传/绘制失败。光看游戏画面分不出来，但把 {@code int[]} 写成图片就一目了然：
 * <ul>
 *   <li>PNG 是全透明 → 烘焙没出线（阈值/数据问题）</li>
 *   <li>PNG 有线条但游戏里看不到 → 上传或绘制问题</li>
 * </ul>
 *
 * <p>命令行：{@code /eohbhub mapdump}
 */
public final class HubMapDebug {

    private HubMapDebug() {}

    /** 在像素数组上打一个红十字，标出玩家所在的采样格点。 */
    private static void markPlayer(int[] pixels, int cx, int cz) {
        HubMapData data = lastData;
        if (data == null) {
            return;
        }
        int size = HubMapTexture.SIZE;
        int grid = HubMapData.GRID;
        int startX = data.startX;
        int startZ = data.startZ;
        int i = Math.max(0, Math.min(grid - 1, Math.round((cx - startX) / (float) data.blocksPerSample)));
        int j = Math.max(0, Math.min(grid - 1, Math.round((cz - startZ) / (float) data.blocksPerSample)));
        int px = Math.round(i * (size - 1) / (float) (grid - 1));
        int py = Math.round(j * (size - 1) / (float) (grid - 1));
        int red = 0xFFFF2020;
        for (int d = -14; d <= 14; d++) {
            int x = px + d;
            int y = py + d;
            if (x >= 0 && x < size) {
                pixels[py * size + x] = red;
            }
            if (y >= 0 && y < size) {
                pixels[y * size + px] = red;
            }
        }
    }

    /** 最近一次采样的数据，给 {@link #markPlayer} 用（单线程，够用）。 */
    private static HubMapData lastData;

    /** 打印"地图在玩家这一列到底采到了多少高度"，和 column 日志对照用。 */
    private static void logPlayerSample(HubMapData data, int cx, int cz) {
        int grid = HubMapData.GRID;
        int startX = data.startX;
        int startZ = data.startZ;
        int i = Math.max(0, Math.min(grid - 1, Math.round((cx - startX) / (float) data.blocksPerSample)));
        int j = Math.max(0, Math.min(grid - 1, Math.round((cz - startZ) / (float) data.blocksPerSample)));
        EyeOfHarmonyBuffer.LOGGER.info("[EOHB][hub] mapdump player-sample @({},{}) -> y={} (格点 i={},j={}, step={})", cx,
            cz, data.height[j * grid + i], i, j, data.blocksPerSample);
    }

    /**
     * 打印采样网格里最高的 5 列（世界坐标 + 高度）。
     *
     * <p>地图上出现"不知道是什么的亮斑/凸起"时，直接飞到这个坐标看方块就行 ——
     * 比盯着图猜快得多。
     */
    private static void logPeaks(HubMapData data) {
        int grid = HubMapData.GRID;
        int n = 5;
        int[] bestIdx = new int[n];
        int[] bestVal = new int[n];
        for (int i = 0; i < data.height.length; i++) {
            int v = data.height[i];
            if (v <= bestVal[n - 1]) {
                continue;
            }
            int pos = n - 1;
            while (pos > 0 && bestVal[pos - 1] < v) {
                bestVal[pos] = bestVal[pos - 1];
                bestIdx[pos] = bestIdx[pos - 1];
                pos--;
            }
            bestVal[pos] = v;
            bestIdx[pos] = i;
        }
        int startX = data.startX;
        int startZ = data.startZ;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (bestVal[i] <= 0) {
                continue;
            }
            int gx = bestIdx[i] % grid;
            int gz = bestIdx[i] / grid;
            sb.append("  [")
                .append(i)
                .append("] y=")
                .append(bestVal[i])
                .append(" @(")
                .append(startX + gx * data.blocksPerSample)
                .append(", ")
                .append(startZ + gz * data.blocksPerSample)
                .append(")\n");
        }
        EyeOfHarmonyBuffer.LOGGER.info("[EOHB][hub] mapdump peaks:\n{}", sb.toString());
    }

    /**
     * 把"玩家脚下这一列"的真实方块逐个打出来，用来核对高度图和肉眼是否一致。
     *
     * <p>存在的理由：原版 {@code getHeightValue} 记的是"最高的一块<b>挡光</b>方块"
     * （{@code lightOpacity > 0}）。玻璃、半砖、地毯以及不少模组方块的光照不透明度是 0，
     * 高度图会直接跳过它们 —— 于是"脚下明明站着东西，地图上却什么都没有"。
     * 这行日志就是用来一眼确认这种情形的。
     */
    private static void logPlayerColumn(Minecraft mc, int cx, int cz) {
        try {
            int hv = mc.theWorld.getHeightValue(cx, cz);
            StringBuilder sb = new StringBuilder();
            int found = 0;
            for (int y = 255; y > 0 && found < 6; y--) {
                net.minecraft.block.Block b = mc.theWorld.getBlock(cx, y, cz);
                net.minecraft.block.Block above = mc.theWorld.getBlock(cx, y + 1, cz);
                if (b.getMaterial()
                    .blocksMovement() && !above.getMaterial()
                        .blocksMovement()) {
                    sb.append("  y=")
                        .append(y)
                        .append("  ")
                        .append(b.getUnlocalizedName())
                        .append("  lightOpacity=")
                        .append(b.getLightOpacity())
                        .append('\n');
                    found++;
                }
            }
            EyeOfHarmonyBuffer.LOGGER.info(
                "[EOHB][hub] column @({},{}) 玩家Y={} heightValue={} 实际可站立表面（自顶向下）:\n{}", cx, cz,
                (int) Math.floor(mc.thePlayer.posY), hv, sb.length() == 0 ? "  (无)" : sb.toString());
        } catch (Throwable t) {
            EyeOfHarmonyBuffer.LOGGER.error("[EOHB][hub] column dump failed", t);
        }
    }

    public static void dump(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            EyeOfHarmonyBuffer.LOGGER.warn("[EOHB][hub] mapdump: 还没有进入世界");
            return;
        }
        int cx = (int) Math.floor(mc.thePlayer.posX);
        int cz = (int) Math.floor(mc.thePlayer.posZ);
        int radius = HubMapView.viewRadiusBlocks(mc);
        logPlayerColumn(mc, cx, cz);

        HubMapData data = HubMapData.sample(mc.theWorld, cx, cz, radius, (int) Math.floor(mc.thePlayer.posY));
        lastData = data;
        int valid = 0;
        int unloaded = 0;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int v : data.height) {
            if (v < 0) {
                unloaded++;
                continue;
            }
            valid++;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }

        int[] pixels = HubMapTexture.bakePixels(data, HubMapTexture.SIZE,
            com.EyeOfHarmonyBuffer.Config.HubConfig.mapGrayscale);
        int visible = 0;
        for (int p : pixels) {
            if ((p >>> 24) != 0) {
                visible++;
            }
        }

        EyeOfHarmonyBuffer.LOGGER.info(
            "[EOHB][hub] mapdump @({},{}) r={} valid={} unloaded={} h=[{},{}] visible={}/{}", cx, cz, radius, valid,
            unloaded, valid == 0 ? -1 : min, valid == 0 ? -1 : max, visible, pixels.length);
        logPeaks(data);
        logPlayerSample(data, cx, cz);

        try {
            File out = new File(mc.mcDataDir, "hub_map_dump.png");
            BufferedImage img = new BufferedImage(HubMapTexture.SIZE, HubMapTexture.SIZE, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, HubMapTexture.SIZE, HubMapTexture.SIZE, pixels, 0, HubMapTexture.SIZE);
            // 在玩家所在的格点上打一个红十字：这样"图上某块亮斑"和"我站的位置"
            // 是否对得上，一眼就能看出来，不用再靠猜坐标。
            markPlayer(pixels, cx, cz);
            img.setRGB(0, 0, HubMapTexture.SIZE, HubMapTexture.SIZE, pixels, 0, HubMapTexture.SIZE);
            ImageIO.write(img, "png", out);
            EyeOfHarmonyBuffer.LOGGER.info("[EOHB][hub] mapdump -> {} (红十字 = 你的位置)", out.getAbsolutePath());
        } catch (Throwable t) {
            EyeOfHarmonyBuffer.LOGGER.error("[EOHB][hub] mapdump 写文件失败", t);
        }
    }
}
