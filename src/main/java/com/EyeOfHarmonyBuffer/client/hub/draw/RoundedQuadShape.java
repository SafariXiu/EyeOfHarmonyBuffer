package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.theme.HubMaterial;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 带圆角的任意四边形（左列卡片：左右两条边都贴弧的平行四边形）。
 *
 * <p>为什么不能直接用批处理的圆角矩形：那条路是<b>轴对齐</b>的 SDF，
 * 而左卡的左右边缘都随 y 变化（贴圆弧），是斜的。所以这里把四个角换成
 * 二次贝塞尔过渡、展开成<b>多边形</b>，用三角形扇来画；描边则沿多边形外扩
 * （miter），圆角自然跟着走。
 *
 * <p>用贝塞尔而不是真正的圆弧：视觉上没有区别，但实现不需要处理
 * "夹角是否锐角/圆弧走哪一边"这些边界情况，不会在极端斜率下崩。
 */
public final class RoundedQuadShape implements HubShape {

    /** 每个角的过渡段数。6 段在 12px 圆角下已经看不出折线。 */
    private static final int CORNER_SEGMENTS = 6;

    private final float[] xs;
    private final float[] ys;

    /**
     * @param xLTop 左上角 x（贴内圈弧）
     * @param xLBot 左下角 x
     * @param xRTop 右上角 x（贴圆盘弧）
     * @param xRBot 右下角 x
     * @param radius 圆角半径
     */
    public RoundedQuadShape(float xLTop, float xLBot, float yTop, float yBot, float xRTop, float xRBot,
        float radius) {
        // 顺时针：左上 → 右上 → 右下 → 左下
        float[] cx = { xLTop, xRTop, xRBot, xLBot };
        float[] cy = { yTop, yTop, yBot, yBot };
        float[][] p = round(cx, cy, radius);
        this.xs = p[0];
        this.ys = p[1];
    }

    private RoundedQuadShape(float[] xs, float[] ys) {
        this.xs = xs;
        this.ys = ys;
    }

    @Override
    public void fill(int argb) {
        // 凸多边形：从质心拉扇形
        float cx = 0f;
        float cy = 0f;
        for (int i = 0; i < xs.length; i++) {
            cx += xs[i];
            cy += ys[i];
        }
        cx /= xs.length;
        cy /= ys.length;
        for (int i = 0; i < xs.length; i++) {
            int j = (i + 1) % xs.length;
            HubDraw.triangle(cx, cy, xs[i], ys[i], xs[j], ys[j], argb);
        }
    }

    /**
     * 带程序化材质的填充（等高线）。
     *
     * <p>还是从质心拉扇形，只是每个三角形带上"局部坐标"：原点取包围盒左上角，
     * 所有三角形共用它，扇形之间不会有错缝。
     */
    @Override
    public void fill(int argb, HubMaterial material) {
        if (material != HubMaterial.CONTOUR) {
            fill(argb);
            return;
        }
        float cx = 0f;
        float cy = 0f;
        for (int i = 0; i < xs.length; i++) {
            cx += xs[i];
            cy += ys[i];
        }
        cx /= xs.length;
        cy /= ys.length;
        float ox = xs[0];
        float oy = ys[0];
        for (int i = 1; i < xs.length; i++) {
            ox = Math.min(ox, xs[i]);
            oy = Math.min(oy, ys[i]);
        }
        // 每张大卡给一个自己的方向：由包围盒位置推出（稳定、各不相同，±CARD_CONTOUR_TILT）
        float h = ox * 0.0137f + oy * 0.0211f;
        h -= (float) Math.floor(h);
        float deg = (h * 2f - 1f) * HubTheme.CARD_CONTOUR_TILT;
        for (int i = 0; i < xs.length; i++) {
            int j = (i + 1) % xs.length;
            HubDraw.quadContour(cx, cy, xs[i], ys[i], xs[j], ys[j], xs[j], ys[j], ox, oy, deg, argb);
        }
    }

    @Override
    public HubShape grow(float d) {
        return offset(d);
    }

    @Override
    public HubShape translate(float dx, float dy) {
        float[] nx = new float[xs.length];
        float[] ny = new float[ys.length];
        for (int i = 0; i < xs.length; i++) {
            nx[i] = xs[i] + dx;
            ny[i] = ys[i] + dy;
        }
        return new RoundedQuadShape(nx, ny);
    }

    /**
     * 描边：内外各偏移半线宽，把两条轮廓之间的环形带切成四边形。
     *
     * <p>以前是 {@code offset(a)} 与 {@code offset(b)} 各造一个完整形状再读坐标：
     * 一次 ring() 会顺手产生 2 个形状、2 个 {@code float[n][2]}、约 110 个 {@code float[2]}
     * —— 而左列四张卡每帧要 ring 4 次。现在两条轮廓直接算进帧内复用的暂存区。
     */
    @Override
    public void ring(float offset, float width, int argb) {
        int n = xs.length;
        ensureScratch(n);
        offsetPolygon(xs, ys, offset - width * 0.5f, SCRATCH_IN_X, SCRATCH_IN_Y);
        offsetPolygon(xs, ys, offset + width * 0.5f, SCRATCH_OUT_X, SCRATCH_OUT_Y);
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            HubDraw.quad(SCRATCH_IN_X[i], SCRATCH_IN_Y[i], SCRATCH_IN_X[j], SCRATCH_IN_Y[j], SCRATCH_OUT_X[j],
                SCRATCH_OUT_Y[j], SCRATCH_OUT_X[i], SCRATCH_OUT_Y[i], argb);
        }
    }

    private RoundedQuadShape offset(float d) {
        int n = xs.length;
        ensureScratch(n);
        offsetPolygon(xs, ys, d, SCRATCH_IN_X, SCRATCH_IN_Y);
        float[] nx = new float[n];
        float[] ny = new float[n];
        System.arraycopy(SCRATCH_IN_X, 0, nx, 0, n);
        System.arraycopy(SCRATCH_IN_Y, 0, ny, 0, n);
        return new RoundedQuadShape(nx, ny);
    }

    // ==================== 偏移暂存区 ====================
    // 渲染只在渲染线程跑，帧内复用即可；容量按最长的多边形一次要到。

    private static float[] SCRATCH_IN_X = new float[0];
    private static float[] SCRATCH_IN_Y = new float[0];
    private static float[] SCRATCH_OUT_X = new float[0];
    private static float[] SCRATCH_OUT_Y = new float[0];
    /** 单个法线的输出槽（避免 edgeNormal 每次 new float[2]）。 */
    private static final float[] NORMAL = new float[2];

    private static void ensureScratch(int n) {
        if (SCRATCH_IN_X.length >= n) {
            return;
        }
        SCRATCH_IN_X = new float[n];
        SCRATCH_IN_Y = new float[n];
        SCRATCH_OUT_X = new float[n];
        SCRATCH_OUT_Y = new float[n];
    }

    // ==================== 圆角 ====================

    /**
     * 把四个角换成二次贝塞尔过渡。
     *
     * <p>每个角：沿两条边各退 {@code t = r / tan(θ/2)} 得到两个切点，
     * 以角点作控制点画一段贝塞尔 —— 曲线在这两点上与边相切，所以和直边衔接是光滑的。
     */
    private static float[][] round(float[] cx, float[] cy, float r) {
        int n = cx.length;
        float[] xs = new float[n * (CORNER_SEGMENTS + 1)];
        float[] ys = new float[n * (CORNER_SEGMENTS + 1)];
        int k = 0;
        for (int i = 0; i < n; i++) {
            int prev = (i + n - 1) % n;
            int next = (i + 1) % n;
            float v1x = cx[prev] - cx[i];
            float v1y = cy[prev] - cy[i];
            float v2x = cx[next] - cx[i];
            float v2y = cy[next] - cy[i];
            float l1 = (float) Math.hypot(v1x, v1y);
            float l2 = (float) Math.hypot(v2x, v2y);
            if (l1 < 1.0e-4f || l2 < 1.0e-4f || r <= 0.01f) {
                xs[k] = cx[i];
                ys[k] = cy[i];
                k++;
                continue;
            }
            v1x /= l1;
            v1y /= l1;
            v2x /= l2;
            v2y /= l2;
            float cos = Math.max(-1f, Math.min(1f, v1x * v2x + v1y * v2y));
            float theta = (float) Math.acos(cos);              // 两边的夹角
            float half = theta * 0.5f;
            if (half < 0.02f || half > 1.55f) {
                xs[k] = cx[i];
                ys[k] = cy[i];
                k++;
                continue;
            }
            float t = r / (float) Math.tan(half);
            t = Math.min(t, Math.min(l1, l2) * 0.5f);          // 别让相邻角的过渡重叠
            float ax = cx[i] + v1x * t;
            float ay = cy[i] + v1y * t;
            float bx = cx[i] + v2x * t;
            float by = cy[i] + v2y * t;
            for (int s = 0; s <= CORNER_SEGMENTS; s++) {
                float u = s / (float) CORNER_SEGMENTS;
                float m = 1f - u;
                xs[k] = m * m * ax + 2f * m * u * cx[i] + u * u * bx;
                ys[k] = m * m * ay + 2f * m * u * cy[i] + u * u * by;
                k++;
            }
        }
        return new float[][] { xs, ys };
    }

    // ==================== 等距偏移（miter） ====================

    private static void offsetPolygon(float[] xs, float[] ys, float d, float[] outX, float[] outY) {
        int n = xs.length;
        float cx = 0f;
        float cy = 0f;
        for (int i = 0; i < n; i++) {
            cx += xs[i];
            cy += ys[i];
        }
        cx /= n;
        cy /= n;

        for (int i = 0; i < n; i++) {
            int prev = (i + n - 1) % n;
            int next = (i + 1) % n;
            edgeNormal(xs[prev], ys[prev], xs[i], ys[i], cx, cy, NORMAL);
            float npx = NORMAL[0];
            float npy = NORMAL[1];
            edgeNormal(xs[i], ys[i], xs[next], ys[next], cx, cy, NORMAL);
            float nnx = NORMAL[0];
            float nny = NORMAL[1];
            float bx = npx + nnx;
            float by = npy + nny;
            float len = (float) Math.hypot(bx, by);
            if (len < 1.0e-5f) {
                bx = npx;
                by = npy;
                len = 1f;
            }
            bx /= len;
            by /= len;
            float cos = bx * npx + by * npy;
            float miter = cos > 0.2f ? d / cos : d;
            outX[i] = xs[i] + bx * miter;
            outY[i] = ys[i] + by * miter;
        }
    }

    /** 边的外法线，写进 {@code out}（不分配）。退化边给 0,0。 */
    private static void edgeNormal(float x0, float y0, float x1, float y1, float cx, float cy, float[] out) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1.0e-5f) {
            out[0] = 0f;
            out[1] = 0f;
            return;
        }
        float nx = dy / len;
        float ny = -dx / len;
        float mx = (x0 + x1) * 0.5f - cx;
        float my = (y0 + y1) * 0.5f - cy;
        if (nx * mx + ny * my < 0f) {
            nx = -nx;
            ny = -ny;
        }
        out[0] = nx;
        out[1] = ny;
    }
}
