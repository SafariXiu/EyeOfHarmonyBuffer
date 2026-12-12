package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.spec.ArcButtonSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.util.StatCollector;

/**
 * 底部两颗环形主按钮。
 *
 * <p>形状（左按钮为例，右按钮镜像）：
 * <ol>
 *   <li><b>上边</b>：从远端尖角起，<b>水平直线</b>走到 {@code dipStart}（默认 70%）处</li>
 *   <li><b>下弯弧</b>：从那里起，四分之一椭圆过渡到内端，终点比直线低 {@code dipDepth}
 *       （默认 10%）。起点水平、终点竖直，所以接得上中缝</li>
 *   <li><b>中缝</b>：竖直线</li>
 *   <li><b>外弧</b>：与地图同心的外圆</li>
 * </ol>
 *
 * <p>采样按 <b>x</b> 而不是按角度：中缝天然竖直，弧的端点和竖直段也能严丝合缝对上。
 */
public final class HubArcButtons {

    private static final int SEG = 56;

    private final ArcButtonSpec spec;

    public HubArcButtons(ArcButtonSpec spec) {
        this.spec = spec;
    }

    private float cx() {
        return HubLayout.RING_CX;
    }

    private float cy() {
        return HubLayout.RING_CY;
    }

    public void draw(float dx, float dy) {
        drawOne(true, "network", "EOHB_Hub_Plan", dx, dy);
        drawOne(false, "chart", "EOHB_Hub_Report", dx, dy);
    }

    // ==================== 几何 ====================

    /**
     * 水平弦的 y。
     *
     * <p>弦是形状的<b>上边</b>，所以往外偏移时应该<b>往上</b>走（y 减小）。
     * 早先写成 {@code (rOut + expand) * sin} 会让弦随半径一起往下移 ——
     * 结果外弧（下边）偏对了、弦却压进本体里。
     */
    private float chordY(float expand) {
        return cy() + spec.rOut * (float) Math.sin(Math.toRadians(spec.startDeg)) - expand;
    }

    /** 远端尖角（左侧）的 x：弦与外圆的交点。 */
    private float tipX(float expand) {
        float r = spec.rOut + expand;
        float dy = chordY(expand) - cy();
        return cx() - (float) Math.sqrt(Math.max(0f, r * r - dy * dy));
    }

    /** 中缝（左侧）的 x。 */
    private float splitX() {
        return cx() - spec.gapPx * 0.5f;
    }

    /** 外圆在 x 处的下半部分 y。 */
    private float outerY(float x, float expand) {
        float r = spec.rOut + expand;
        float d = x - cx();
        return cy() + (float) Math.sqrt(Math.max(0f, r * r - d * d));
    }

    /**
     * 上边界在 x 处的 y：直线段 + <b>往下塌</b>的过渡段。
     *
     * <p>过渡段的斜率是<b>先很陡、然后越来越缓</b>：到 70% 处几乎垂直往下掉，
     * 到中缝前已经放平。用二次贝塞尔表达，控制点放在
     * {@code (xP, yEnd)} —— 起点切线竖直、终点切线水平。
     */
    private float topY(float x, float expand) {
        float xTip = tipX(expand);
        float xSplit = splitX();
        float len = xSplit - xTip;
        float xP = xTip + spec.dipStart * len;
        float base = chordY(expand);
        if (x <= xP || len <= 1.0e-3f) {
            return base;
        }
        float span = Math.max(1.0e-3f, xSplit - xP);
        float u = Math.max(0f, Math.min(1f, (x - xP) / span));
        float t = (float) Math.sqrt(u);
        float drop = spec.dipDepth * len;
        // (2t - t²) 是"起点斜率无穷大、终点斜率 0"的缓动
        return base + drop * (2f * t - t * t);
    }

    /** 生成一条带：[0]=上边界 y、[1]=下边界 y，x 从远端到中缝。 */
    private float[][] strip(float expand) {
        float xTip = tipX(expand);
        float xSplit = splitX();
        float[] top = new float[SEG + 1];
        float[] bot = new float[SEG + 1];
        float[] xs = new float[SEG + 1];
        for (int i = 0; i <= SEG; i++) {
            float x = xTip + (xSplit - xTip) * i / (float) SEG;
            xs[i] = x;
            top[i] = topY(x, expand);
            bot[i] = outerY(x, expand);
        }
        return new float[][] { xs, top, bot };
    }

    /** 镜像到右侧（以圆心竖轴为镜）。 */
    private float mirrorX(boolean left, float x) {
        return left ? x : 2f * cx() - x;
    }

    private void fillStrip(boolean left, float[][] p, float oy, int argb) {
        float[] xs = p[0];
        float[] top = p[1];
        float[] bot = p[2];
        for (int i = 0; i < SEG; i++) {
            HubDraw.quad(mirrorX(left, xs[i]), top[i] + oy, mirrorX(left, xs[i]), bot[i] + oy,
                mirrorX(left, xs[i + 1]), bot[i + 1] + oy, mirrorX(left, xs[i + 1]), top[i + 1] + oy, argb);
        }
    }

    /** 沿边界描一圈：上边（直+弧）→ 中缝 → 外弧。{@code oy} 是整体纵向偏移。 */
    private void strokeStrip(boolean left, float[][] p, float oy, int argb, float width) {
        float[] xs = p[0];
        float[] top = p[1];
        float[] bot = p[2];
        for (int i = 0; i < SEG; i++) {
            HubDraw.line(mirrorX(left, xs[i]), top[i] + oy, mirrorX(left, xs[i + 1]), top[i + 1] + oy, argb, width);
            HubDraw.line(mirrorX(left, xs[i]), bot[i] + oy, mirrorX(left, xs[i + 1]), bot[i + 1] + oy, argb, width);
        }
        HubDraw.line(mirrorX(left, xs[SEG]), top[SEG] + oy, mirrorX(left, xs[SEG]), bot[SEG] + oy, argb, width);
    }

    // ==================== 绘制 ====================

    private void drawOne(boolean left, String iconId, String labelKey, float dx, float dy) {
        boolean hovered = contains(left, dx, dy);

        // 1) 灰色侧面：同形状、外扩 + 下移，画在更深一层。
        //    描边和本体一样遵守"空隙 + 半个线宽"：中线在 sideOutlineGap + 线宽/2 处，
        //    这样描边与灰板之间才留得出可见的空档。
        HubDraw.setZ(HubTheme.Z_BOTTOM_BTN - 2f);
        fillStrip(left, strip(spec.sideExpand), spec.sideDy, HubTheme.CARD_PLATE);
        strokeStrip(left, strip(spec.sideExpand + spec.sideOutlineGap + spec.outlineWidth * 0.5f), spec.sideDy,
            HubTheme.ACCENT, spec.outlineWidth);

        // 2) 本体（半透明橄榄金）
        HubDraw.setZ(HubTheme.Z_BOTTOM_BTN);
        float[][] body = strip(0f);
        fillStrip(left, body, 0f, hovered ? HubTheme.BTN_SOFT_HOVER : HubTheme.BTN_SOFT);

        // 内容锚点：长度上 contentAnchor 处、该处带子的垂直中点
        float[] xs = body[0];
        int ai = Math.max(1, Math.min(SEG - 1, Math.round(SEG * spec.contentAnchor)));
        float anchorX = mirrorX(left, xs[ai]);
        float tx = anchorX;
        float ty = (body[1][ai] + body[2][ai]) * 0.5f;

        // 3) 底部实心亮金：分界线<b>水平</b>，且从<b>底边</b>往上量 solidRatio。
        //    底部这一截不透明，往上都是半透明。
        float topAtSplit = body[1][SEG];
        float botAtSplit = body[2][SEG];
        float cutY = botAtSplit - (botAtSplit - topAtSplit) * spec.solidRatio - spec.solidOffset;
        HubGlBatch.setLineMask(0f, 1f, 0f, cutY);
        fillStrip(left, body, 0f, hovered ? HubTheme.BTN_SOLID_HOVER : HubTheme.BTN_SOLID);
        HubGlBatch.clearLineMask();

        // 4) 外描边
        // 本体描边同样退开 outlineGap，留出镂空
        strokeStrip(left, strip(spec.outlineGap + spec.outlineWidth * 0.5f), 0f,
            hovered ? HubTheme.ACCENT_BRIGHT : HubTheme.ACCENT, spec.outlineWidth);

        // 图标 + 间距 + 文字，作为一"组"整体居中
        String label = StatCollector.translateToLocal(labelKey);
        float textW = HubText.textWidth(label, spec.textSize);
        float total = spec.iconSize + spec.contentGap + textW;
        float startX = tx - total * 0.5f;

        // 图标永远在<b>远端</b>、文字靠近中缝。
        // 左按钮远端在左，右按钮远端在右，所以右按钮的顺序是反的 —— 两颗看起来才是镜像对称的。
        if (left) {
            HubIcons.draw(iconId, startX + spec.iconSize * 0.5f, ty, spec.iconSize, 0xFFFFFFFF);
            HubText.text(label, startX + spec.iconSize + spec.contentGap, ty - spec.textSize * 0.5f, spec.textSize,
                0xFFFFFFFF);
        } else {
            HubText.text(label, startX, ty - spec.textSize * 0.5f, spec.textSize, 0xFFFFFFFF);
            HubIcons.draw(iconId, startX + textW + spec.contentGap + spec.iconSize * 0.5f, ty, spec.iconSize,
                0xFFFFFFFF);
        }
    }

    /** 命中：在正确的半边、x 在两端之内、y 在上边界与外弧之间。 */
    private boolean contains(boolean left, float x, float y) {
        boolean isLeft = x <= cx();
        if (isLeft != left) {
            return false;
        }
        float lx = left ? x : 2f * cx() - x;
        float xTip = tipX(0f);
        float xSplit = splitX();
        if (lx < xTip || lx > xSplit) {
            return false;
        }
        return y >= topY(lx, 0f) && y <= outerY(lx, 0f);
    }
}
