package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.text.HubFont;
import com.EyeOfHarmonyBuffer.client.hub.text.HubTextRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/**
 * 文字：队列 + <b>字形即几何</b>。
 *
 * <h3>为什么要队列</h3>
 * 文字要在几何全部画完之后统一输出（这样它永远压在最上层，且能合成一次提交）。
 *
 * <h3>现在的渲染方式</h3>
 * 首选 {@link HubTextRenderer}：把每个字形当成<b>带 UV 的三角形</b>送进 VBO，
 * 投影在顶点着色器里完成 —— 文字和卡片、弧带走的是同一条 3D 流水线，
 * 倾斜、透视、视角跟随、入场姿态全部自动一致，<b>不可能再相对漂移</b>。
 *
 * <p>字体来自 {@link HubFont}（内嵌 HarmonyOS Sans SC，按需栅格化成图集）。
 * 字体或着色器不可用时，自动回退到原版 {@code FontRenderer} 的逐字投影路径。
 */
public final class HubText {

    private HubText() {}

    private static final List<Cmd> QUEUE = new ArrayList<>();
    private static final float[] PROJ = new float[3];

    private static final class Cmd {

        final String s;
        final float x;
        final float y;
        final float size;
        final float z;
        final int color;

        Cmd(String s, float x, float y, float size, float z, int color) {
            this.s = s;
            this.x = x;
            this.y = y;
            this.size = size;
            this.z = z;
            this.color = color;
        }
    }

    /** 输出并清空队列。应在几何绘制全部结束之后调用。 */
    public static void flushText() {
        if (QUEUE.isEmpty()) {
            return;
        }
        boolean gpu = HubFont.ready() && HubTextRenderer.ready();
        if (gpu) {
            HubTextRenderer.begin();
        }
        for (Cmd c : QUEUE) {
            // 任何字进不了图集（图集满 / 生僻字）→ 整串回退原版字体，绝不丢字
            if (gpu && canEmit(c)) {
                emitGlyphs(c);
            } else {
                drawNow(c.s, c.x, c.y, c.size, c.z, c.color);
            }
        }
        if (gpu) {
            HubTextRenderer.draw();
        }
        QUEUE.clear();
    }

    /** 这一串是否**全部**字形都在图集里（顺带完成按需栅格化）。 */
    private static boolean canEmit(Cmd c) {
        for (int i = 0; i < c.s.length(); i++) {
            char ch = c.s.charAt(i);
            if (ch > 0xFFFF || HubFont.glyph(ch) == null) {
                return false;
            }
        }
        return true;
    }

    /** 把一串文字拆成字形四边形，坐标是<b>设计空间</b>，投影交给着色器。 */
    private static void emitGlyphs(Cmd c) {
        float advance = 0f;
        char prev = 0;
        int len = c.s.length();
        for (int i = 0; i < len; ) {
            int cp = c.s.codePointAt(i);
            int next = i + Character.charCount(cp);
            HubFont.Glyph g = cp > 0xFFFF ? null : HubFont.glyph((char) cp);
            // 字偶距：西文的 "AV"、"To" 之类要收紧一点，否则标题会显得松
            if (i > 0 && cp <= 0xFFFF) {
                advance += HubFont.kerningEm(prev, (char) cp) * c.size;
            }
            if (g == null) {
                // 理论上不会走到：canEmit 已经拦过一次。真到了这里就跳过这一格。
                advance += c.size * 0.5f;
                i = next;
                continue;
            }
            // 距离场与字号无关：矩形按 em 相对值 × 当前字号展开
            float x0 = c.x + advance + g.offXEm * c.size;
            float y0 = c.y + g.offYEm * c.size;
            HubTextRenderer.glyph(x0, y0, x0 + g.quadWEm * c.size, y0 + g.quadHEm * c.size, c.z, g, c.color);
            advance += g.advanceEm * c.size;
            prev = (char) cp;
            i = next;
        }
    }

    /** 文字（左上角对齐）。批处理模式下进队列，最后统一输出。 */
    public static void text(String s, float x, float y, float sizePx, int argb) {
        if (s == null || s.isEmpty() || sizePx <= 0f) {
            return;
        }
        if (HubGlBatch.active()) {
            QUEUE.add(new Cmd(s, x, y, sizePx, HubGlBatch.z(), argb));
            return;
        }
        drawNow(s, x, y, sizePx, 0f, argb);
    }

    public static void textCentered(String s, float cx, float y, float sizePx, int argb) {
        text(s, cx - textWidth(s, sizePx) * 0.5f, y, sizePx, argb);
    }

    /** 设计像素下的文字宽度（优先用内嵌字体的度量）。 */
    public static float textWidth(String s, float sizePx) {
        return HubFont.textWidth(s, sizePx);
    }

    /**
     * 回退路径：用原版 {@code FontRenderer} 逐字绘制，每个字单独投影。
     *
     * <p>只有在内嵌字体或字形着色器不可用时才会走到这里。
     */
    private static void drawNow(String s, float x, float y, float sizePx, float z, int argb) {
        if (!HubGlBatch.enabled()) {
            float scale = sizePx / 8f;
            GL11.glPushMatrix();
            GL11.glTranslatef(x, y, 0f);
            GL11.glScalef(scale, scale, 1f);
            font().drawString(s, 0, 0, argb);
            GL11.glPopMatrix();
            return;
        }
        float advance = 0f;
        int len = s.length();
        for (int i = 0; i < len; ) {
            int cp = s.codePointAt(i);
            int next = i + Character.charCount(cp);
            String glyph = s.substring(i, next);
            float w = fallbackWidth(glyph, sizePx);
            if (w > 0.001f && !glyph.trim().isEmpty()) {
                HubGlBatch.project(x + advance, y, z, PROJ);
                float scale = sizePx * PROJ[2] / 8f;
                GL11.glPushMatrix();
                GL11.glTranslatef(PROJ[0], PROJ[1], 0f);
                GL11.glScalef(scale, scale, 1f);
                font().drawString(glyph, 0, 0, argb);
                GL11.glPopMatrix();
            }
            advance += w;
            i = next;
        }
    }

    private static float fallbackWidth(String s, float sizePx) {
        return font().getStringWidth(s) * (sizePx / 8f);
    }

    private static FontRenderer font() {
        return Minecraft.getMinecraft().fontRenderer;
    }
}
