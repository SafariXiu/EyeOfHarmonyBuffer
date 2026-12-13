package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Tessellator;
import org.lwjgl.opengl.GL11;

/**
 * Hub 界面的<b>几何</b>原语：所有坐标都是设计空间，调用方不碰 GL。
 *
 * <h3>两条路径</h3>
 * <ul>
 *   <li><b>批处理（默认）</b>：所有纯色图元累积进 {@link HubGlBatch} 的一个 VBO，
 *       每帧只做一次 draw call。这是这套渲染栈上唯一可控的路径。</li>
 *   <li><b>回落（旧路）</b>：批处理着色器编译失败时退回 Tessellator，保证界面不会整体消失。</li>
 * </ul>
 *
 * <p>文字不在这里 —— 它走 {@link HubText} 的队列，在几何画完之后统一输出。
 */
public final class HubDraw {

    private HubDraw() {}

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

    /**
     * 圆角矩形 + <b>材质细网格</b>（网格参数见 {@code HubTheme.CARD_GRID_*}）。
     *
     * <p>网格在片元着色器里程序化生成，不占顶点、不用纹理；回落模式下就是普通圆角矩形。
     */
    public static void roundRectGrid(float x, float y, float w, float h, float radius, int argb) {
        if (w <= 0f || h <= 0f || (argb >>> 24) == 0) {
            return;
        }
        if (HubGlBatch.active()) {
            HubGlBatch.roundRectGrid(x, y, w, h, radius, argb);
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

    /** 圆角描边环 + 左右渐变（左端 leftColor → 右端 rightColor）。 */
    public static void roundRectRingGradient(float x, float y, float w, float h, float radius, float thickness,
        int leftColor, int rightColor) {
        if (w <= 0f || h <= 0f || thickness <= 0f) {
            return;
        }
        if (HubGlBatch.active()) {
            HubGlBatch.roundRectRingGradient(x, y, w, h, radius, thickness, leftColor, rightColor);
            return;
        }
        roundRectRing(x, y, w, h, radius, thickness, leftColor);
    }

    /**
     * 任意四点四边形 + <b>材质网格</b>（局部坐标以 {@code origin} 为原点）。
     *
     * <p>给不走 SDF 的图元用（例如环形主按钮的实心部分）；回落模式下退化成普通四边形。
     */
    public static void quadGrid(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
        float originX, float originY, int argb) {
        if ((argb >>> 24) == 0) {
            return;
        }
        if (HubGlBatch.active()) {
            HubGlBatch.quadGrid(x0, y0, x1, y1, x2, y2, x3, y3, originX, originY, argb);
            return;
        }
        solidQuad(x0, y0, x1, y1, x2, y2, x3, y3, argb);
    }

    /**
     * 任意四点四边形 + <b>等高线</b>材质（局部坐标以 {@code origin} 为原点）。
     *
     * <p>给不走 SDF 的图元用（左列大卡、环形主按钮的实心段）；回落模式下退化成普通四边形。
     */
    public static void quadContour(float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
        float originX, float originY, float angleDeg, int argb) {
        if ((argb >>> 24) == 0) {
            return;
        }
        if (HubGlBatch.active()) {
            HubGlBatch.quadContour(x0, y0, x1, y1, x2, y2, x3, y3, originX, originY, angleDeg, argb);
            return;
        }
        solidQuad(x0, y0, x1, y1, x2, y2, x3, y3, argb);
    }

    /**
     * 四点四边形，<b>每个顶点一个颜色</b>。
     *
     * <p>用于"沿长度方向渐变"的带子：片元的颜色由硬件逐顶点插值，所以一条渐变带
     * 只要 1 个四边形就够，不用切成几十段。（{@link #quad} 是单色，做不到这件事。）
     */
    public static void quadGradient(float x0, float y0, int c0, float x1, float y1, int c1, float x2, float y2, int c2,
        float x3, float y3, int c3) {
        if (!HubGlBatch.active()) {
            // 回落：没有逐顶点插值，就用第一个颜色糊一段，保证不消失
            solidQuad(x0, y0, x1, y1, x2, y2, x3, y3, c0);
            return;
        }
        float z = HubGlBatch.depth();
        HubGlBatch.quadZGradient(x0, y0, z, c0, x1, y1, z, c1, x2, y2, z, c2, x3, y3, z, c3);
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

    /**
     * 三角形，三个顶点各带层深 —— 用来画<b>垂直于界面平面</b>的图元。
     *
     * <p>普通 {@code triangle} 的三个顶点共用当前层深，画出来永远平铺在界面上；
     * 这个版本可以让底边抬到某个 z、顶点压在另一个 z，从而"立"起来。
     */
    public static void triangleZ(float x0, float y0, float z0, float x1, float y1, float z1,
        float x2, float y2, float z2, int argb) {
        HubGlBatch.triangleZ(x0, y0, z0, x1, y1, z1, x2, y2, z2, argb);
    }

    /** 四边形，四个顶点各带层深 + 颜色（画"立着"的渐变面）。 */
    public static void quadZGradient(float x0, float y0, float z0, int c0, float x1, float y1, float z1, int c1,
        float x2, float y2, float z2, int c2, float x3, float y3, float z3, int c3) {
        HubGlBatch.quadZGradient(x0, y0, z0, c0, x1, y1, z1, c1, x2, y2, z2, c2, x3, y3, z3, c3);
    }

    /** 四边形，四个顶点各带层深（画"立着"的粗线用）。 */
    public static void quadZ(float x0, float y0, float z0, float x1, float y1, float z1, float x2, float y2,
        float z2, float x3, float y3, float z3, int argb) {
        HubGlBatch.quadZ(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3, argb);
    }

    /**
     * 设定后续图元的<b>投影深度</b>。文字会读取它，见 {@link HubText}。
     *
     * <p>深度只决定"看起来多远"（抬高多少、放大多少、视差多强），
     * <b>不影响遮挡</b> —— 遮挡由提交顺序决定（见 {@code HubOrder}）。
     */
    public static void setDepth(float depth) {
        HubGlBatch.setDepth(depth);
    }

    /** 当前投影深度（只读）。 */
    public static float depth() {
        return HubGlBatch.depth();
    }

    /**
     * 调试期：本段几何的层深只表示<b>视觉抬升</b>，不参与"提交顺序必须按层深升序"的检查。
     *
     * <p>给同心圆环那种"每个环各自调抬高几像素"的装饰用（见 {@code HubMapArcs}）：
     * 它们的包围盒全部重叠，但形状互不相交，按叠放次序检查只会产生成片误报。
     * 发布版这两个调用是空操作。
     */
    public static void pauseOrderCheck() {
        HubGlBatch.pauseOrderCheck();
    }

    public static void resumeOrderCheck() {
        HubGlBatch.resumeOrderCheck();
    }

    // ==================== 蒙版（片元里按布局坐标裁） ====================
    // 部件不直接摸 HubGlBatch：这一层门面保证"所有图元都经过 HubDraw"，
    // 将来换渲染后端时只需要改这里。

    /** 矩形蒙版（右列视口）。坐标是设计空间。 */
    public static void setMask(float x0, float y0, float x1, float y1) {
        HubGlBatch.setMask(x0, y0, x1, y1);
    }

    /** 半平面蒙版（斜切分界）。{@code dot(p, n) < c} 的部分被丢弃。 */
    public static void setLineMask(float nx, float ny, float px, float py) {
        HubGlBatch.setLineMask(nx, ny, px, py);
    }

    public static void clearLineMask() {
        HubGlBatch.clearLineMask();
    }

    public static void clearMask() {
        HubGlBatch.clearMask();
    }
}
