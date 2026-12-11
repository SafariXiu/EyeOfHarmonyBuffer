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

    public static void dump(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            EyeOfHarmonyBuffer.LOGGER.warn("[EOHB][hub] mapdump: 还没有进入世界");
            return;
        }
        int cx = (int) Math.floor(mc.thePlayer.posX);
        int cz = (int) Math.floor(mc.thePlayer.posZ);
        int radius = HubMapView.viewRadiusBlocks(mc);

        HubMapData data = HubMapData.sample(mc.theWorld, cx, cz, radius);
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

        try {
            File out = new File(mc.mcDataDir, "hub_map_dump.png");
            BufferedImage img = new BufferedImage(HubMapTexture.SIZE, HubMapTexture.SIZE, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, HubMapTexture.SIZE, HubMapTexture.SIZE, pixels, 0, HubMapTexture.SIZE);
            ImageIO.write(img, "png", out);
            EyeOfHarmonyBuffer.LOGGER.info("[EOHB][hub] mapdump -> {}", out.getAbsolutePath());
        } catch (Throwable t) {
            EyeOfHarmonyBuffer.LOGGER.error("[EOHB][hub] mapdump 写文件失败", t);
        }
    }
}
