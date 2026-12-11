package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.Tessellator;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/**
 * Hub 界面的绘制原语：所有坐标都是<b>设计空间</b>，调用方不碰 GL。
 *
 * <h3>两条路径</h3>
 * <ul>
 *   <li><b>批处理（默认）</b>：所有纯色图元累积进 {@link HubGlBatch} 的一个 VBO，
 *       每帧只做一次 draw call。这是这套渲染栈上唯一可控的路径。</li>
 *   <li><b>回落（旧路）</b>：批处理着色器编译失败时退回 Tessellator，保证界面不会整体消失。</li>
 * </ul>
 *
 * <h3>文字为什么延后</h3>
 * 字体渲染由 {@code FontRenderer} 自己提交，没法塞进我们的 VBO；如果边画边插文字，
 * 每段文字都要把批处理 flush 一次，等于回到逐图元提交。所以文字进队列，
 * 在几何画完之后统一输出（{@link #flushText()}）—— 视觉上文字永远在最上层，
 * 对界面来说正好。
 */
public final class HubDraw {

    private HubDraw() {}

    // ==================== 文字队列 ====================

    private static final List<TextCmd> TEXT = new ArrayList<>();
    private static final float[] PROJ = new float[3];

    private static final class TextCmd {

        final String s;
        final float x;
        final float y;
        final float size;
        final float z;
        final int color;

        TextCmd(String s, float x, float y, float size, float z, int color) {
            this.s = s;
            this.x = x;
            this.y = y;
            this.size = size;
            this.z = z;
            this.color = color;
        }
    }

    /** 输出并清空文字队列。应在几何绘制全部结束之后调用。 */
    public static void flushText() {
        if (TEXT.isEmpty()) {
            return;
        }
        for (TextCmd c : TEXT) {
            drawTextNow(c.s, c.x, c.y, c.size, c.z, c.color);
        }
        TEXT.clear();
    }

    public static void clearText() {
        TEXT.clear();
    }

    // ==================== 纯色图元 ====================

    /**
     * 所有实心图元最终都汇到这里：批处理可用就进 VBO，否则退回 Tessellator。
     * 四个点按顺序构成四边形。
     */
    private static void solidQuad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
        int argb) {
        if ((argb >>> 24) == 0) {
            return;
        }
        if (HubGlBatch.active()) {
            HubGlBatch.quad(x0, y0, x1, y1, x2, y2, x3, y3, argb);
            return;
        }
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setColor(argb);
        t.addVertex(x0, y0, 0.0D);
        t.addVertex(x1, y1, 0.0D);
        t.addVertex(x2, y2, 0.0D);
        t.addVertex(x3, y3, 0.0D);
        t.draw();
        t.setColorRGBA(255, 255, 255, 255);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    private static void setColor(int argb) {
        float a = (argb >>> 24 & 255) / 255f;
        float r = (argb >> 16 & 255) / 255f;
        float g = (argb >> 8 & 255) / 255f;
        float b = (argb & 255) / 255f;
        Tessellator.instance.setColorRGBA_F(r, g, b, a);
    }

    /** 实心矩形。 */
    public static void rect(float x, float y, float w, float h, int argb) {
        if (w <= 0f || h <= 0f) {
            return;
        }
        solidQuad(x, y, x, y + h, x + w, y + h, x + w, y, argb);
    }

    /** 矩形描边（内描边）。 */
    public static void rectOutline(float x, float y, float w, float h, int argb, float thickness) {
        if (w <= 0f || h <= 0f || thickness <= 0f) {
            return;
        }
        float t = Math.min(thickness, Math.min(w, h) * 0.5f);
        rect(x, y, w, t, argb);
        rect(x, y + h - t, w, t, argb);
        rect(x, y + t, t, h - 2f * t, argb);
        rect(x + w - t, y + t, t, h - 2f * t, argb);
    }

    /** 平行四边形（上边右移 skew，下边左移 skew）。 */
    public static void skewRect(float x, float y, float w, float h, float skew, int argb) {
        if (w <= 0f || h <= 0f) {
            return;
        }
        solidQuad(x + skew, y, x, y + h, x + w, y + h, x + w - skew, y, argb);
    }

    /** 平行四边形描边。 */
    public static void skewRectOutline(float x, float y, float w, float h, float skew, int argb, float thickness) {
        if (w <= 0f || h <= 0f || thickness <= 0f) {
            return;
        }
        float top = y;
        float bottom = y + h;
        // 上边
        solidQuad(x + skew, top, x + skew + thickness, top, x + w - skew + thickness, top, x + w - skew, top, argb);
        // 下边
        solidQuad(x, bottom - thickness, x + thickness, bottom - thickness, x + w, bottom - thickness, x + w - thickness,
            bottom - thickness, argb);
        // 左边（斜）
        solidQuad(x + skew, top, x, bottom, x + thickness, bottom, x + skew + thickness, top, argb);
        // 右边（斜）
        solidQuad(x + w - skew - thickness, top, x + w - skew, top, x + w, bottom, x + w - thickness, bottom, argb);
    }

    /**
     * 圆角矩形。批处理模式下走片元着色器的 SDF（带抗锯齿），
     * 回落时退化成直角矩形。
     */
    public static void roundRect(float x, float y, float w, float h, float radius, int argb) {
        if (w <= 0f || h <= 0f || (argb >>> 24) == 0) {
            return;
        }
        if (HubGlBatch.active()) {
            HubGlBatch.roundRect(x, y, w, h, radius, argb);
            return;
        }
        rect(x, y, w, h, argb);
    }

    /** 圆角描边环（真描边：批处理下由片元着色器按距离场裁出 ±thickness/2 的一圈）。 */
    public static void roundRectRing(float x, float y, float w, float h, float radius, float thickness, int argb) {
        if (w <= 0f || h <= 0f || thickness <= 0f || (argb >>> 24) == 0) {
            return;
        }
        if (HubGlBatch.active()) {
            HubGlBatch.roundRectOutline(x, y, w, h, radius, thickness, argb);
            return;
        }
        rectOutline(x, y, w, h, argb, thickness);
    }

    /** 圆角矩形描边：画外圈再叠内圈（颜色叠加，够用且只有 2 次提交）。 */
    public static void roundRectOutline(float x, float y, float w, float h, float radius, int borderColor,
        float thickness, int fillColor) {
        if (w <= 0f || h <= 0f) {
            return;
        }
        roundRect(x, y, w, h, radius, borderColor);
        if (thickness > 0f) {
            roundRect(x + thickness, y + thickness, w - 2f * thickness, h - 2f * thickness,
                Math.max(0f, radius - thickness), fillColor);
        }
    }

    /** 任意四点四边形。 */
    public static void quad(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3, int argb) {
        solidQuad(x0, y0, x1, y1, x2, y2, x3, y3, argb);
    }

    /** 三角形。 */
    public static void triangle(float x0, float y0, float x1, float y1, float x2, float y2, int argb) {
        solidQuad(x0, y0, x1, y1, x2, y2, x2, y2, argb);
    }

    /** 线段（用细四边形实现）。 */
    public static void line(float x0, float y0, float x1, float y1, int argb, float thickness) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1.0e-4f) {
            return;
        }
        float nx = -dy / len * thickness * 0.5f;
        float ny = dx / len * thickness * 0.5f;
        solidQuad(x0 + nx, y0 + ny, x0 - nx, y0 - ny, x1 - nx, y1 - ny, x1 + nx, y1 + ny, argb);
    }

    /** 圆弧环带（角度单位：度；0 度指向 +X，顺时针）。 */
    public static void arc(float cx, float cy, float rOuter, float rInner, float startDeg, float endDeg, int argb,
        int segments) {
        if ((argb >>> 24) == 0 || rOuter <= 0f || segments < 1) {
            return;
        }
        float rIn = Math.max(0f, Math.min(rInner, rOuter));
        float sweep = endDeg - startDeg;
        int steps = Math.max(1, (int) Math.ceil(segments * Math.abs(sweep) / 360f));
        float prevCos = (float) Math.cos(Math.toRadians(startDeg));
        float prevSin = (float) Math.sin(Math.toRadians(startDeg));
        for (int i = 1; i <= steps; i++) {
            double angle = Math.toRadians(startDeg + sweep * i / (double) steps);
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            solidQuad(cx + prevCos * rOuter, cy + prevSin * rOuter, cx + prevCos * rIn, cy + prevSin * rIn,
                cx + cos * rIn, cy + sin * rIn, cx + cos * rOuter, cy + sin * rOuter, argb);
            prevCos = cos;
            prevSin = sin;
        }
    }

    /** 整圆环。 */
    public static void ring(float cx, float cy, float rOuter, float rInner, int argb, int segments) {
        arc(cx, cy, rOuter, rInner, 0f, 360f, argb, segments);
    }

    /** 实心圆。 */
    public static void circle(float cx, float cy, float radius, int argb, int segments) {
        arc(cx, cy, radius, 0f, 0f, 360f, argb, segments);
    }

    // ==================== 贴图圆盘（保留，作为退回路径） ====================

    public static void circleTextured(float cx, float cy, float radius, int textureId, int segments, int tint) {
        if (radius <= 0f || textureId <= 0 || segments < 3) {
            return;
        }
        HubGlBatch.suspend();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        boolean blendWasOn = GL11.glIsEnabled(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setColor(tint);
        float uc = 0.5f;
        float vc = 0.5f;
        float ur = 0.5f;
        float vr = 0.5f;
        float prevCos = 1f;
        float prevSin = 0f;
        for (int i = 1; i <= segments; i++) {
            double a = Math.toRadians(360.0 * i / segments);
            float dx = (float) Math.cos(a);
            float dy = (float) Math.sin(a);
            t.addVertexWithUV(cx, cy, 0.0D, uc, vc);
            t.addVertexWithUV(cx + prevCos * radius, cy + prevSin * radius, 0.0D, uc + prevCos * ur, vc + prevSin * vr);
            t.addVertexWithUV(cx + dx * radius, cy + dy * radius, 0.0D, uc + dx * ur, vc + dy * vr);
            t.addVertexWithUV(cx, cy, 0.0D, uc, vc);
            prevCos = dx;
            prevSin = dy;
        }
        t.draw();
        t.setColorRGBA(255, 255, 255, 255);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        if (!blendWasOn) {
            GL11.glDisable(GL11.GL_BLEND);
        }
        HubGlBatch.resume();
    }

    // ==================== 文字 ====================

    /** 文字（左上角对齐）。批处理模式下进队列，最后统一输出。 */
    public static void text(String s, float x, float y, float sizePx, int argb) {
        if (s == null || s.isEmpty() || sizePx <= 0f) {
            return;
        }
        if (HubGlBatch.active()) {
            TEXT.add(new TextCmd(s, x, y, sizePx, HubGlBatch.z(), argb));
            return;
        }
        drawTextNow(s, x, y, sizePx, 0f, argb);
    }

    /** 设定后续图元与文字所在的图层深度。 */
    public static void setZ(float z) {
        HubGlBatch.setZ(z);
    }

    private static void drawTextNow(String s, float x, float y, float sizePx, float z, int argb) {
        // 文字进不了 VBO，所以就按着色器同一套变换在 CPU 端投影一次：
        // 位置跟着倾斜走、字号按透视系数缩放，视觉上才和几何是一个平面上的东西。
        if (HubGlBatch.enabled()) {
            HubGlBatch.project(x, y, z, PROJ);
            x = PROJ[0];
            y = PROJ[1];
            sizePx *= PROJ[2];
        }
        FontRenderer font = font();
        float scale = sizePx / 8f;
        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0f);
        GL11.glScalef(scale, scale, 1f);
        font.drawString(s, 0, 0, argb);
        GL11.glPopMatrix();
    }

    public static void textCentered(String s, float cx, float y, float sizePx, int argb) {
        text(s, cx - textWidth(s, sizePx) * 0.5f, y, sizePx, argb);
    }

    public static void textRight(String s, float rx, float y, float sizePx, int argb) {
        text(s, rx - textWidth(s, sizePx), y, sizePx, argb);
    }

    public static void textInBox(String s, float x, float boxY, float boxH, float sizePx, int argb) {
        text(s, x, boxY + (boxH - sizePx) * 0.5f, sizePx, argb);
    }

    public static void textCenteredInBox(String s, float boxX, float boxY, float boxW, float boxH, float sizePx,
        int argb) {
        text(s, boxX + (boxW - textWidth(s, sizePx)) * 0.5f, boxY + (boxH - sizePx) * 0.5f, sizePx, argb);
    }

    public static float textWidth(String s, float sizePx) {
        if (s == null || s.isEmpty()) {
            return 0f;
        }
        return font().getStringWidth(s) * (sizePx / 8f);
    }

    private static FontRenderer font() {
        return Minecraft.getMinecraft().fontRenderer;
    }
}
