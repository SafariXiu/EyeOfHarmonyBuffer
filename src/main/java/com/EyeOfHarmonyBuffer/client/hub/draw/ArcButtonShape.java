package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubMaterial;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 环形主按钮的形状：<b>圆环被水平弦切掉上半部分，再在正中竖切一刀</b>。
 *
 * <p>边界四段：水平弦 → 往下塌的过渡段 → 中缝（竖直）→ 外弧（与地图同心）。
 *
 * <p>做成 {@link HubShape} 之后，按钮和卡片共用同一套构造：
 * {@code 形状 → grow(空隙+半线宽) → ring(线宽) → fill()}，
 * 不再有"两套描边各写各的"这个隐患。
 *
 * <p>采样按 <b>x</b>：中缝天然竖直，弧的端点与竖直段严丝合缝。
 */
public final class ArcButtonShape implements HubShape {

    private static final int SEG = 56;

    private final boolean left;
    private final float cx;
    private final float cy;
    private final float rOut;
    private final float startDeg;
    private final float gapPx;
    private final float dipStart;
    private final float dipDepth;

    /** 已向外扩张的量（grow 累积）。 */
    private final float expand;
    private final float dx;
    private final float dy;

    public ArcButtonShape(boolean left, float rOut, float startDeg, float gapPx, float dipStart, float dipDepth) {
        this(left, rOut, startDeg, gapPx, dipStart, dipDepth, 0f, 0f, 0f);
    }

    private ArcButtonShape(boolean left, float rOut, float startDeg, float gapPx, float dipStart, float dipDepth,
        float expand, float dx, float dy) {
        this.left = left;
        this.cx = HubLayout.RING_CX;
        this.cy = HubLayout.RING_CY;
        this.rOut = rOut;
        this.startDeg = startDeg;
        this.gapPx = gapPx;
        this.dipStart = dipStart;
        this.dipDepth = dipDepth;
        this.expand = expand;
        this.dx = dx;
        this.dy = dy;
    }

    // ==================== 几何 ====================

    /**
     * 水平弦的 y。
     *
     * <p>弦是<b>上边</b>，往外偏移要<b>往上</b>走（y 减小）——写成随半径下移会让
     * 上边插进本体里。
     */
    private float chordY() {
        return cy + rOut * (float) Math.sin(Math.toRadians(startDeg)) - expand;
    }

    private float tipX() {
        float r = rOut + expand;
        float d = chordY() - cy;
        return cx - (float) Math.sqrt(Math.max(0f, r * r - d * d));
    }

    private float splitX() {
        return cx - gapPx * 0.5f;
    }

    private float outerY(float x) {
        float r = rOut + expand;
        float d = x - cx;
        return cy + (float) Math.sqrt(Math.max(0f, r * r - d * d));
    }

    /** 上边界：直线段 + 陡降后放平的过渡段。 */
    private float topY(float x) {
        float xTip = tipX();
        float xSplit = splitX();
        float len = xSplit - xTip;
        float xP = xTip + dipStart * len;
        float base = chordY();
        if (x <= xP || len <= 1.0e-3f) {
            return base;
        }
        float span = Math.max(1.0e-3f, xSplit - xP);
        float u = Math.max(0f, Math.min(1f, (x - xP) / span));
        float t = (float) Math.sqrt(u);
        return base + dipDepth * len * (2f * t - t * t);
    }

    // 采样结果的复用缓冲：每次 strip() 覆盖一次。
    // 以前每次 strip 都新造 3 个 float[57] + 1 个 float[][]，而 fill/fill(material)/ring
    // 每帧要给两颗按钮各调一次以上 —— 全是短命对象。
    private static final float[] STRIP_X = new float[SEG + 1];
    private static final float[] STRIP_TOP = new float[SEG + 1];
    private static final float[] STRIP_BOT = new float[SEG + 1];
    private static final float[][] STRIP = { STRIP_X, STRIP_TOP, STRIP_BOT };

    /**
     * 带子：[0]=x、[1]=上边界 y、[2]=下边界 y。
     *
     * <p>返回的是<b>共享数组</b>：调用方必须立刻用完，不能存下来（本类内部都满足）。
     */
    private float[][] strip() {
        float xTip = tipX();
        float xSplit = splitX();
        float span = xSplit - xTip;
        for (int i = 0; i <= SEG; i++) {
            float x = xTip + span * i / (float) SEG;
            STRIP_X[i] = x;
            STRIP_TOP[i] = topY(x);
            STRIP_BOT[i] = outerY(x);
        }
        return STRIP;
    }

    private float screenX(float x) {
        float mx = left ? x : 2f * cx - x;
        return mx + dx;
    }

    /** 中缝处上边界的 y（含着整体平移）。 */
    public float topAtSplit() {
        return topY(splitX()) + dy;
    }

    /** 中缝处下边界的 y（含着整体平移）。 */
    public float botAtSplit() {
        return outerY(splitX()) + dy;
    }

    /**
     * 按长度比例取一点：{@code [0]=屏幕 x, [1]=上边界 y, [2]=下边界 y}。
     *
     * <p>内容排版用 —— 图标与文字要居中在"该处带子的垂直中点"上。
     */
    public float[] at(float ratio) {
        float xTip = tipX();
        float xSplit = splitX();
        float x = xTip + (xSplit - xTip) * Math.max(0f, Math.min(1f, ratio));
        return new float[] { screenX(x), topY(x), outerY(x) };
    }

    // ==================== HubShape ====================

    @Override
    public void fill(int argb) {
        float[][] p = strip();
        for (int i = 0; i < SEG; i++) {
            HubDraw.quad(screenX(p[0][i]), p[1][i] + dy, screenX(p[0][i]), p[2][i] + dy, screenX(p[0][i + 1]),
                p[2][i + 1] + dy, screenX(p[0][i + 1]), p[1][i + 1] + dy, argb);
        }
    }

    /**
     * 带程序化材质的填充（环形主按钮）。
     *
     * <p>材质的局部原点取按钮带子的左上端：左右两颗各有各的原点，互不影响；
     * 逐段四边形都传同一个原点，所以段与段之间不会有接缝。
     */
    @Override
    public void fill(int argb, HubMaterial material) {
        if (material != HubMaterial.GRID && material != HubMaterial.CONTOUR) {
            fill(argb);
            return;
        }
        float[][] p = strip();
        float ox = screenX(tipX());
        float oy = chordY() + dy;
        boolean contour = material == HubMaterial.CONTOUR;
        // 左右两颗的平行线方向不同（参考图：左边竖着、右边右上斜）
        float deg = left ? HubTheme.BTN_CONTOUR_DEG_LEFT : HubTheme.BTN_CONTOUR_DEG_RIGHT;
        for (int i = 0; i < SEG; i++) {
            float ax = screenX(p[0][i]);
            float bx = screenX(p[0][i + 1]);
            float at = p[1][i] + dy;
            float ab = p[2][i] + dy;
            float bt = p[1][i + 1] + dy;
            float bb = p[2][i + 1] + dy;
            if (contour) {
                HubDraw.quadContour(ax, at, ax, ab, bx, bb, bx, bt, ox, oy, deg, argb);
            } else {
                HubDraw.quadGrid(ax, at, ax, ab, bx, bb, bx, bt, ox, oy, argb);
            }
        }
    }

    @Override
    public HubShape grow(float d) {
        return new ArcButtonShape(left, rOut, startDeg, gapPx, dipStart, dipDepth, expand + d, dx, dy);
    }

    @Override
    public HubShape translate(float tx, float ty) {
        return new ArcButtonShape(left, rOut, startDeg, gapPx, dipStart, dipDepth, expand, dx + tx, dy + ty);
    }

    @Override
    public void ring(float offset, float width, int argb) {
        // 描边 = 画在"外扩 offset"那条轮廓上，线宽 width
        ArcButtonShape o = (ArcButtonShape) grow(offset);
        float[][] p = o.strip();
        for (int i = 0; i < SEG; i++) {
            HubDraw.line(o.screenX(p[0][i]), p[1][i] + o.dy, o.screenX(p[0][i + 1]), p[1][i + 1] + o.dy, argb, width);
            HubDraw.line(o.screenX(p[0][i]), p[2][i] + o.dy, o.screenX(p[0][i + 1]), p[2][i + 1] + o.dy, argb, width);
        }
        HubDraw.line(o.screenX(p[0][SEG]), p[1][SEG] + o.dy, o.screenX(p[0][SEG]), p[2][SEG] + o.dy, argb, width);
    }

    /** 命中检测（不含平移，平移只用于侧面板）。 */
    public boolean contains(float x, float y) {
        if (left != (x <= cx)) {
            return false;
        }
        float lx = left ? x : 2f * cx - x;
        float xTip = tipX();
        float xSplit = splitX();
        return lx >= xTip && lx <= xSplit && y >= topY(lx) && y <= outerY(lx);
    }
}
