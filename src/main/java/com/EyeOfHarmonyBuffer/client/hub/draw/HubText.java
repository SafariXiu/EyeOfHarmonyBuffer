package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/**
 * 文字：队列 + CPU 端投影输出。
 *
 * <h3>为什么要队列</h3>
 * 字体由 {@code FontRenderer} 自己提交，塞不进 {@link HubGlBatch} 的 VBO。
 * 如果边画几何边插文字，每段文字都得 flush 一次批处理 —— 等于回到逐图元提交。
 * 所以文字先进队列，等几何全部画完再统一输出（{@link #flushText()}）。
 * 副作用正好是我们想要的：文字永远在几何之上。
 *
 * <h3>为什么要 CPU 投影</h3>
 * 几何在顶点着色器里做倾斜 + 透视，文字进不了那条流水线。若直接按设计坐标画，
 * 文字会留在"未倾斜的平面"上、和图标错位。所以这里用同一套公式（{@code HubGlBatch.project}）
 * 在 CPU 端算一次位置与字号，保证文字和所在的层严丝合缝。
 *
 * <p><b>注意</b>：投影公式在着色器、{@code project}、{@code unproject} 三处各有一份，
 * 必须同步修改（改相机模型时踩过这个坑）。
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
        for (Cmd c : QUEUE) {
            drawNow(c.s, c.x, c.y, c.size, c.z, c.color);
        }
        QUEUE.clear();
    }

    public static void clearText() {
        QUEUE.clear();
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

    private static void drawNow(String s, float x, float y, float sizePx, float z, int argb) {
        // 按着色器同一套变换在 CPU 端投影：位置跟着倾斜走、字号按透视系数缩放
        if (HubGlBatch.enabled()) {
            HubGlBatch.project(x, y, z, PROJ);
            x = PROJ[0];
            y = PROJ[1];
            sizePx *= PROJ[2];
        }
        float scale = sizePx / 8f;
        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0f);
        GL11.glScalef(scale, scale, 1f);
        font().drawString(s, 0, 0, argb);
        GL11.glPopMatrix();
    }

    private static FontRenderer font() {
        return Minecraft.getMinecraft().fontRenderer;
    }
}
