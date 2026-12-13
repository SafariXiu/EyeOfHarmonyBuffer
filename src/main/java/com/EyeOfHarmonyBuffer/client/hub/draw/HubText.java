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

    /**
     * 文字命令池：对象<b>复用</b>，只把 {@link #queued} 前面那段当有效。
     *
     * <p>原来是每帧 {@code QUEUE.add(new Cmd(...))} —— 界面每帧几十条文字，就是几十个短命对象。
     */
    private static final List<Cmd> QUEUE = new ArrayList<>();
    /** QUEUE 里当前有效的条数。 */
    private static int queued;
    private static final float[] PROJ = new float[3];

    /** 当前裁剪矩形（无效时 x0 > x1）。部件画东西前 setClip，画完 clearClip。 */
    private static float clipX0 = 1f;
    private static float clipY0 = 0f;
    private static float clipX1 = 0f;
    private static float clipY1 = 0f;

    private static final class Cmd {

        String s;
        float x;
        float y;
        float size;
        float depth;
        int color;
        /** 入队时的裁剪矩形（随文字一起保存，帧末按它逐像素裁剪）。 */
        float cx0;
        float cy0;
        float cx1;
        float cy1;

        void set(String s, float x, float y, float size, float depth, int color, float cx0, float cy0, float cx1,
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
        if (queued == 0) {
            return;
        }
        boolean gpu = HubFont.ready() && HubTextRenderer.ready();
        if (gpu) {
            HubTextRenderer.begin();
        }
        for (int i = 0; i < queued; i++) {
            Cmd c = QUEUE.get(i);
            boolean emitted = false;
            if (gpu) {
                // 记下写入位置：整串要么全进批、要么整体回退 ——
                // 这样就不必先"预检一遍字形"再"发一遍"（那是每帧两倍的字形查找）。
                int mark = HubTextRenderer.mark();
                HubTextRenderer.setClip(c.cx0, c.cy0, c.cx1, c.cy1);
                emitted = emitGlyphs(c);
                if (!emitted) {
                    HubTextRenderer.rollback(mark);
                }
            }
            if (!emitted) {
                // 图集满 / 生僻字 / 着色器不可用 → 整串退回原版字体，绝不丢字
                drawNow(c.s, c.x, c.y, c.size, c.depth, c.color);
            }
            c.s = null;   // 断掉对字符串的引用，别把临时拼的文案留到下一帧
        }
        if (gpu) {
            HubTextRenderer.draw();
        }
        queued = 0;
    }

    /**
     * 把一串文字拆成字形四边形，坐标是<b>设计空间</b>，投影交给着色器。
     *
     * @return false 表示有字形进不了图集 —— 调用方应回退整串（此时已发出的顶点必须回滚）
     */
    private static boolean emitGlyphs(Cmd c) {
        float advance = 0f;
        char prev = 0;
        int len = c.s.length();
        for (int i = 0; i < len; ) {
            int cp = c.s.codePointAt(i);
            int next = i + Character.charCount(cp);
            HubFont.Glyph g = cp > 0xFFFF ? null : HubFont.glyph((char) cp);
            if (g == null) {
                return false;   // 进不了图集 → 让调用方回滚并整串回退
            }
            // 字偶距：西文的 "AV"、"To" 之类要收紧一点，否则标题会显得松
            if (i > 0) {
                advance += HubFont.kerningEm(prev, (char) cp) * c.size;
            }
            // 距离场与字号无关：矩形按 em 相对值 × 当前字号展开
            float x0 = c.x + advance + g.offXEm * c.size;
            float y0 = c.y + g.offYEm * c.size;
            HubTextRenderer.glyph(x0, y0, x0 + g.quadWEm * c.size, y0 + g.quadHEm * c.size, c.depth, g, c.color);
            advance += g.advanceEm * c.size;
            prev = (char) cp;
            i = next;
        }
        return true;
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
            Cmd c;
            if (queued < QUEUE.size()) {
                c = QUEUE.get(queued);
            } else {
                c = new Cmd();
                QUEUE.add(c);
            }
            c.set(s, x, y, sizePx, HubGlBatch.depth(), argb, clipX0, clipY0, clipX1, clipY1);
            queued++;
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
