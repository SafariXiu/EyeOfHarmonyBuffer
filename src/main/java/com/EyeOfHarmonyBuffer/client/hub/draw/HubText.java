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

    /** 当前裁剪矩形（无效时 x0 > x1）。部件画东西前 setClip，画完 clearClip。 */
    private static float clipX0 = 1f;
    private static float clipY0 = 0f;
    private static float clipX1 = 0f;
    private static float clipY1 = 0f;

    private static final class Cmd {

        final String s;
        final float x;
        final float y;
        final float size;
        final float depth;
        final int color;
        /** 入队时的裁剪矩形（随文字一起保存，帧末按它逐像素裁剪）。 */
        final float cx0;
        final float cy0;
        final float cx1;
        final float cy1;

        Cmd(String s, float x, float y, float size, float depth, int color, float cx0, float cy0, float cx1,
            float cy1) {
            this.s = s;
            this.x = x;
            this.y = y;
            this.size = size;
            this.depth = depth;
            this.color = color;
            this.cx0 = cx0;
            this.cy0 = cy0;
            this.cx1 = cx1;
            this.cy1 = cy1;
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
                HubTextRenderer.setClip(c.cx0, c.cy0, c.cx1, c.cy1);
                emitGlyphs(c);
            } else {
                drawNow(c.s, c.x, c.y, c.size, c.depth, c.color);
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
            HubTextRenderer.glyph(x0, y0, x0 + g.quadWEm * c.size, y0 + g.quadHEm * c.size, c.depth, g, c.color);
            advance += g.advanceEm * c.size;
            prev = (char) cp;
            i = next;
        }
    }

    /**
     * 设定后续文字的裁剪矩形（设计空间）。用于滚动视口这类需要"逐像素裁掉"的场景。
     *
     * <p>入队时会把这个矩形抄一份存进 {@code Cmd}，所以帧末统一输出时仍然带着它 ——
     * 文字和卡片图标走的是同一条裁剪规则，滚动时边缘一样平滑。
     */
    public static void setClip(float x0, float y0, float x1, float y1) {
        clipX0 = x0;
        clipY0 = y0;
        clipX1 = x1;
        clipY1 = y1;
    }

    public static void clearClip() {
        clipX0 = 1f;
        clipY0 = 0f;
        clipX1 = 0f;
        clipY1 = 0f;
    }

    /** 文字（左上角对齐）。批处理模式下进队列，最后统一输出。 */
    public static void text(String s, float x, float y, float sizePx, int argb) {
        if (s == null || s.isEmpty() || sizePx <= 0f) {
            return;
        }
        if (HubGlBatch.active()) {
            QUEUE.add(new Cmd(s, x, y, sizePx, HubGlBatch.depth(), argb, clipX0, clipY0, clipX1, clipY1));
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
    private static void drawNow(String s, float x, float y, float sizePx, float depth, int argb) {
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
                HubGlBatch.project(x + advance, y, depth, PROJ);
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
