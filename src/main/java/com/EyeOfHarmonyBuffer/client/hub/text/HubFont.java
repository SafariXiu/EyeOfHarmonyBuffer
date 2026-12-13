package com.EyeOfHarmonyBuffer.client.hub.text;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * 内嵌字体的 <b>SDF 字形</b>（纯 CPU，不碰 GL）。
 *
 * <p>字体是随 MOD 打包的 <b>HarmonyOS Sans SC</b>（{@code assets/eohb/font/}）。
 * 每个字符只栅格化<b>一次</b>，存成一张<b>有符号距离场</b>：
 *
 * <pre>
 *   位图  ：每个像素是"这里白不白"
 *   距离场：每个像素是"这里离字形边缘有多远"（内部 0.5~1，外部 0~0.5）
 * </pre>
 *
 * <p>好处正是我们需要的：界面里的文字<b>永远在被缩放</b>（透视系数 k 随位置变化、
 * 入场动画整体缩放、鼠标跟随偏航）—— 位图会被重采样、发糊、抖动，而距离场在着色器里
 * 按当前屏幕导数重建边缘，<b>任意缩放都锐利</b>。而且每个字只占图集一格，不按字号分档。
 *
 * <p>许可证：HarmonyOS Sans Fonts License Agreement —— 允许随软件原样嵌入分发，
 * 不得修改字体、不得单独分发，必须保留版权声明与许可证
 * （{@code assets/eohb/font/LICENSE-HarmonyOSSans.txt}）。
 */
public final class HubFont {

    private HubFont() {}

    /** SDF 栅格化用的字号（像素）。字形按它栅格化一次，之后任意缩放。 */
    public static final int RASTER_PX = 48;
    /** 距离场扩散半径（像素）：决定字形边缘能"撑"多远，也决定了可缩放倍数的上限。 */
    private static final int SPREAD = 6;
    /** 图集<b>宽度</b>固定：货架式打包，行宽不变才能"长高而不重新打包"。 */
    private static final int ATLAS_W = 1024;
    /** 图集初始高度；装满后翻倍，直到 {@link #ATLAS_MAX_H}。 */
    private static final int ATLAS_INIT_H = 1024;
    /**
     * 高度上限。1024×4096 ≈ 1000 个汉字 —— 装不下时该字符串会自动回退原版字体，
     * 所以这里只是一个"别无限吃显存"的保险丝。
     */
    private static final int ATLAS_MAX_H = 4096;

    private static boolean tried;
    private static boolean ok;
    private static Font base;

    /** 距离场像素：单通道，0~255。显存占用是 ARGB 的 1/4。 */
    private static byte[] data;
    private static int atlasH = ATLAS_INIT_H;
    private static int penX = 1;
    private static int penY = 1;
    private static int rowHeight;
    private static int version;

    /**
     * 字形缓存：按 char 的高字节分桶（256 × 256 槽），<b>桶按需分配</b>。
     *
     * <p>原来是 {@code HashMap<Character, Glyph>}：每次 {@code get(char)} 都会把 char
     * <b>自动装箱</b>成 Character。Character 只缓存 0..127，而界面里大量中文，
     * 于是"每个字每帧一次分配"（实测约 1.7 KB/帧，全是垃圾）。
     * 换成数组后是两次下标访问，零分配。
     */
    private static final Glyph[][] CACHE = new Glyph[256][];
    private static final Map<String, Float> WIDTH_CACHE = new HashMap<>();
    /** 字偶距缓存：键 = (左字 << 16 | 右字)。 */
    private static final Map<Long, Float> KERN = new HashMap<>();
    private static java.awt.font.FontRenderContext FRC;
    /** 开了 kerning 的字体（AWT 默认<b>不</b>应用字偶距，必须显式打开）。 */
    private static Font kernFont;

    /**
     * 一个字形。所有尺寸都是 <b>em 相对值</b>（除以 {@link #RASTER_PX}），
     * 所以和字号无关 —— 同一个字形可以被任何字号复用。
     */
    public static final class Glyph {

        /** 图集内的像素矩形（左上原点，含 padding）。 */
        public final int u0;
        public final int v0;
        public final int u1;
        public final int v1;
        /** 前进宽度（em 相对）。 */
        public final float advanceEm;
        /** 图集矩形尺寸（em 相对）。 */
        public final float quadWEm;
        public final float quadHEm;
        /** 图集矩形左上角相对"笔位置/文字顶部"的偏移（em 相对，通常为负的 padding）。 */
        public final float offXEm;
        public final float offYEm;

        Glyph(int u0, int v0, int u1, int v1, float advanceEm, float quadWEm, float quadHEm, float offXEm,
            float offYEm) {
            this.u0 = u0;
            this.v0 = v0;
            this.u1 = u1;
            this.v1 = v1;
            this.advanceEm = advanceEm;
            this.quadWEm = quadWEm;
            this.quadHEm = quadHEm;
            this.offXEm = offXEm;
            this.offYEm = offYEm;
        }
    }

    /** 字体是否可用；不可用时调用方应回退到原版 {@code FontRenderer}。 */
    public static boolean ready() {
        ensure();
        return ok;
    }

    public static void ensure() {
        if (tried) {
            return;
        }
        tried = true;
        try (InputStream in = HubFont.class.getResourceAsStream("/assets/eohb/font/HarmonyOS_Sans_SC.ttf")) {
            if (in == null) {
                return;
            }
            base = Font.createFont(Font.TRUETYPE_FONT, in);
            data = new byte[ATLAS_W * atlasH];
            ok = true;
        } catch (Throwable t) {
            ok = false;
        }
    }

    /** 图集数据（单通道距离场，左上原点，行优先）。 */
    public static byte[] atlasData() {
        ensure();
        return data;
    }

    public static int atlasWidth() {
        return ATLAS_W;
    }

    /** 当前图集高度（会随字形增加而翻倍）。 */
    public static int atlasHeight() {
        return atlasH;
    }

    /** 图集版本号（新增字形时递增）。 */
    public static int version() {
        return version;
    }

    /**
     * 取一个字形（与字号无关，全局只栅格化一次）；图集满或字体不可用时返回 {@code null}。
     */
    public static Glyph glyph(char c) {
        if (!ready()) {
            return null;
        }
        Glyph[] bucket = CACHE[c >>> 8];
        if (bucket != null) {
            Glyph hit = bucket[c & 0xFF];
            if (hit != null) {
                return hit;
            }
        }
        Glyph g = rasterizeSdf(c);
        if (g != null) {
            if (bucket == null) {
                bucket = new Glyph[256];
                CACHE[c >>> 8] = bucket;
            }
            bucket[c & 0xFF] = g;
        }
        return g;
    }

    /** 栅格化一个字符 → 有符号距离场 → 写进图集。 */
    private static Glyph rasterizeSdf(char c) {
        Font f = base.deriveFont(Font.PLAIN, (float) RASTER_PX);

        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g0 = probe.createGraphics();
        g0.setFont(f);
        FontMetrics fm = g0.getFontMetrics();
        int adv = Math.max(1, fm.charWidth(c));
        int asc = fm.getAscent();
        int inkH = Math.max(1, asc + fm.getDescent());
        g0.dispose();

        int cellW = adv + SPREAD * 2;
        int cellH = inkH + SPREAD * 2;
        if (penX + cellW + 1 > ATLAS_W) {
            penX = 1;
            penY += rowHeight + 1;
            rowHeight = 0;
        }
        if (penY + cellH + 1 > atlasH && !grow(cellH)) {
            return null;
        }

        // 1) 位图掩码（白字 + alpha 覆盖度）
        BufferedImage cell = new BufferedImage(cellW, cellH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = cell.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setFont(f);
        g.setColor(Color.WHITE);
        g.drawString(String.valueOf(c), SPREAD, SPREAD + asc);
        g.dispose();

        int[] mask = new int[cellW * cellH];
        for (int y = 0; y < cellH; y++) {
            for (int x = 0; x < cellW; x++) {
                mask[y * cellW + x] = (cell.getRGB(x, y) >>> 24) & 255;
            }
        }

        // 2) 两个距离场：到字形内部的距离、到字形外部的距离
        float[] toInside = distanceField(mask, cellW, cellH, true);
        float[] toOutside = distanceField(mask, cellW, cellH, false);

        // 3) 合成有符号距离场并写进图集（R 通道；其余通道填同样值便于肉眼看 PNG）
        int ox = penX;
        int oy = penY;
        for (int y = 0; y < cellH; y++) {
            for (int x = 0; x < cellW; x++) {
                int i = y * cellW + x;
                // d > 0 表示在字形内部
                float d = toOutside[i] - toInside[i];
                float v = 0.5f + d / (2f * SPREAD);
                if (v < 0f) {
                    v = 0f;
                } else if (v > 1f) {
                    v = 1f;
                }
                data[(oy + y) * ATLAS_W + ox + x] = (byte) Math.round(v * 255f);
            }
        }
        penX += cellW + 1;
        rowHeight = Math.max(rowHeight, cellH);
        version++;

        return new Glyph(ox, oy, ox + cellW, oy + cellH, adv / (float) RASTER_PX, cellW / (float) RASTER_PX,
            cellH / (float) RASTER_PX, -SPREAD / (float) RASTER_PX, -SPREAD / (float) RASTER_PX);
    }

    /**
     * 图集长高：宽度不变，所以<b>已排版的字形全部保持有效</b>，只需要把像素搬过去。
     *
     * @return 是否成功（到上限就失败，调用方据此返回 null → 该字符串回退原版字体）
     */
    private static boolean grow(int needed) {
        int newH = atlasH;
        while (penY + needed + 1 > newH) {
            if (newH >= ATLAS_MAX_H) {
                return false;
            }
            newH = Math.min(ATLAS_MAX_H, newH * 2);
        }
        if (newH == atlasH) {
            return true;
        }
        data = Arrays.copyOf(data, ATLAS_W * newH);
        atlasH = newH;
        version++;
        return true;
    }

    /**
     * 两趟 chamfer 距离变换（3-4 近似）：返回每个像素到"目标集合"的距离（像素）。
     *
     * @param wantInside true = 目标集合是字形内部；false = 目标集合是字形外部
     */
    private static float[] distanceField(int[] mask, int w, int h, boolean wantInside) {
        final float INF = 1.0e9f;
        float[] d = new float[w * h];
        for (int i = 0; i < d.length; i++) {
            boolean inside = mask[i] > 127;
            d[i] = inside == wantInside ? 0f : INF;
        }
        final float SQ = 3f;
        final float DIAG = 4f;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                float v = d[i];
                if (x > 0) {
                    v = Math.min(v, d[i - 1] + SQ);
                }
                if (y > 0) {
                    v = Math.min(v, d[i - w] + SQ);
                    if (x > 0) {
                        v = Math.min(v, d[i - w - 1] + DIAG);
                    }
                    if (x + 1 < w) {
                        v = Math.min(v, d[i - w + 1] + DIAG);
                    }
                }
                d[i] = v;
            }
        }
        for (int y = h - 1; y >= 0; y--) {
            for (int x = w - 1; x >= 0; x--) {
                int i = y * w + x;
                float v = d[i];
                if (x + 1 < w) {
                    v = Math.min(v, d[i + 1] + SQ);
                }
                if (y + 1 < h) {
                    v = Math.min(v, d[i + w] + SQ);
                    if (x + 1 < w) {
                        v = Math.min(v, d[i + w + 1] + DIAG);
                    }
                    if (x > 0) {
                        v = Math.min(v, d[i + w - 1] + DIAG);
                    }
                }
                d[i] = v;
            }
        }
        for (int i = 0; i < d.length; i++) {
            d[i] /= SQ;
        }
        return d;
    }

    /** 设计像素下的文字宽度（与 {@link #glyph} 的度量一致）。 */
    /**
     * 两个字之间的<b>字偶距</b>（em 相对，通常是小的负数）。
     *
     * <p>逐字排版会丢掉 AWT 的 kerning（"AV"、"To" 这类组合会显得松），所以这里用
     * {@code GlyphVector} 实测「第二个字的位置 − 第一个字的名义宽度」，按字符对缓存 ——
     * 每个组合只测一次。中文和空格不参与（CJK 没有 kerning，测了也是 0）。
     */
    public static float kerningEm(char a, char b) {
        if (!ready() || a == ' ' || b == ' ' || a >= 0x2E80 || b >= 0x2E80) {
            return 0f;
        }
        long key = ((long) a << 16) | b;
        Float cached = KERN.get(key);
        if (cached != null) {
            return cached;
        }
        float k = 0f;
        try {
            Font f = kernFont();
            if (f == null) {
                return 0f;
            }
            java.awt.font.TextLayout la = new java.awt.font.TextLayout(String.valueOf(a), f, frc());
            java.awt.font.TextLayout lb = new java.awt.font.TextLayout(String.valueOf(b), f, frc());
            java.awt.font.TextLayout lab = new java.awt.font.TextLayout(new String(new char[] { a, b }), f, frc());
            k = (float) ((lab.getAdvance() - la.getAdvance() - lb.getAdvance()) / RASTER_PX);
        } catch (Throwable ignored) {
            k = 0f;
        }
        if (KERN.size() > 4096) {
            KERN.clear();
        }
        KERN.put(key, k);
        return k;
    }

    /** RASTER_PX 字号 + 显式开启 kerning 的字体；失败返回 null。 */
    private static Font kernFont() {
        if (kernFont == null && base != null) {
            try {
                kernFont = base.deriveFont(Font.PLAIN, (float) RASTER_PX)
                    .deriveFont(java.util.Collections.singletonMap(java.awt.font.TextAttribute.KERNING,
                        java.awt.font.TextAttribute.KERNING_ON));
            } catch (Throwable t) {
                return null;
            }
        }
        return kernFont;
    }

    private static java.awt.font.FontRenderContext frc() {
        if (FRC == null) {
            BufferedImage img = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            FRC = g.getFontRenderContext();
            g.dispose();
        }
        return FRC;
    }

    /** 设计像素下的文字宽度（与字形度量一致，含字偶距）。 */
    public static float textWidth(String s, float sizePx) {
        if (s == null || s.isEmpty()) {
            return 0f;
        }
        if (!ready()) {
            return net.minecraft.client.Minecraft.getMinecraft().fontRenderer.getStringWidth(s) * (sizePx / 8f);
        }
        String key = Math.round(sizePx * 4f) + "|" + s;
        Float cached = WIDTH_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        float w = 0f;
        char prev = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (i > 0) {
                w += kerningEm(prev, ch) * sizePx;
            }
            Glyph g = glyph(ch);
            if (g != null) {
                w += g.advanceEm * sizePx;
            }
            prev = ch;
        }
        // 状态行这类"随位置不断变化"的字符串会一直产生新键，攒太多就清一次
        if (WIDTH_CACHE.size() > 512) {
            WIDTH_CACHE.clear();
        }
        WIDTH_CACHE.put(key, w);
        return w;
    }

    /** 固定 UI 文案用到的字符（含 ASCII）；预热用，避免首帧卡顿并给动态文字省出空间。 */
    private static final String PREWARM = "工业计划简报进度统计选项联机等级湿度群系新闻地图百科机器图鉴多方块"
        + "戴森球轨道炮塔罗斯合成玉体力欢迎使用设置公告通知关闭返回确定取消保存读取退出"
        + "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789 :/+%-()[].,:!?'\"#&*=";

    /** 预热固定文案的字形（幂等，已缓存的会直接跳过）。 */
    public static void prewarm() {
        if (!ready()) {
            return;
        }
        for (int i = 0; i < PREWARM.length(); i++) {
            glyph(PREWARM.charAt(i));
        }
    }

    /** 主动栅格化一批字样然后导出图集（SDF 看图是灰度的）。 */
    public static File dumpSample(File out, String sample) throws Exception {
        ensure();
        if (!ok) {
            return null;
        }
        int done = 0;
        for (int i = 0; i < sample.length(); i++) {
            if (glyph(sample.charAt(i)) != null) {
                done++;
            }
        }
        com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer.LOGGER
            .info("[EOHB][hub] fontdump: 栅格化 {} 个 SDF 字形，图集游标 ({},{})", done, penX, penY);
        return dump(out);
    }

    /** 把图集写成 PNG（灰度 = 距离场）。 */
    public static File dump(File out) throws Exception {
        ensure();
        if (!ok) {
            return null;
        }
        int[] argb = new int[ATLAS_W * atlasH];
        for (int i = 0; i < argb.length; i++) {
            int v = data[i] & 255;
            argb[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        BufferedImage img = new BufferedImage(ATLAS_W, atlasH, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, ATLAS_W, atlasH, argb, 0, ATLAS_W);
        ImageIO.write(img, "png", out);
        return out;
    }
}
