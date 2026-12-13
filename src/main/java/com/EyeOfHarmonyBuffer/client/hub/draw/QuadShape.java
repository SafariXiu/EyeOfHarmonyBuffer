package com.EyeOfHarmonyBuffer.client.hub.draw;

/**
 * 任意四边形形状（左卡的右边缘是贴弧的斜边，不是矩形）。
 *
 * <p><b>偏移必须沿每条边的外法线做</b>，不能"每个角各挪一个分量" ——
 * 对斜边来说那是平移，不是等距偏移：斜得越厉害，偏移后的线越往里插。
 * 这里用 miter（相邻两边法线的角平分线）保证各层之间真正等距。
 *
 * <p>描边不用一条"线"去描，而是画在内外两个偏移多边形之间 —— 四个角正好在
 * miter 点相接，既不重叠也不漏缝。
 */
public final class QuadShape implements HubShape {

    /** 四个角：左上、右上、右下、左下。 */
    private final float[] xs;
    private final float[] ys;

    public QuadShape(float xL, float yTop, float yBot, float xRTop, float xRBot) {
        this(new float[] { xL, xRTop, xRBot, xL }, new float[] { yTop, yTop, yBot, yBot });
    }

    /**
     * 左右两条边都带斜度的四边形（左卡现在两边都贴圆弧）。
     *
     * @param xLTop 左上角 x
     * @param xLBot 左下角 x
     * @param xRTop 右上角 x
     * @param xRBot 右下角 x
     */
    public QuadShape(float xLTop, float xLBot, float yTop, float yBot, float xRTop, float xRBot) {
        this(new float[] { xLTop, xRTop, xRBot, xLBot }, new float[] { yTop, yTop, yBot, yBot });
    }

    private QuadShape(float[] xs, float[] ys) {
        this.xs = xs;
        this.ys = ys;
    }

    @Override
    public void fill(int argb) {
        HubDraw.quad(xs[0], ys[0], xs[3], ys[3], xs[2], ys[2], xs[1], ys[1], argb);
    }

    @Override
    public HubShape grow(float d) {
        float[][] p = offsetPolygon(xs, ys, d);
        return new QuadShape(new float[] { p[0][0], p[1][0], p[2][0], p[3][0] },
            new float[] { p[0][1], p[1][1], p[2][1], p[3][1] });
    }

    @Override
    public HubShape translate(float dx, float dy) {
        float[] nx = new float[4];
        float[] ny = new float[4];
        for (int i = 0; i < 4; i++) {
            nx[i] = xs[i] + dx;
            ny[i] = ys[i] + dy;
        }
        return new QuadShape(nx, ny);
    }

    @Override
    public void ring(float offset, float width, int argb) {
        float[][] inner = offsetPolygon(xs, ys, offset - width * 0.5f);
        float[][] outer = offsetPolygon(xs, ys, offset + width * 0.5f);
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            HubDraw.quad(inner[i][0], inner[i][1], inner[j][0], inner[j][1], outer[j][0], outer[j][1], outer[i][0],
                outer[i][1], argb);
        }
    }

    // ==================== 等距偏移 ====================

    /** 把多边形沿各边外法线偏移 d，顶点走 miter 角平分线。 */
    private static float[][] offsetPolygon(float[] xs, float[] ys, float d) {
        int n = xs.length;
        float cx = 0f;
        float cy = 0f;
        for (int i = 0; i < n; i++) {
            cx += xs[i];
            cy += ys[i];
        }
        cx /= n;
        cy /= n;

        float[][] out = new float[n][2];
        for (int i = 0; i < n; i++) {
            int prev = (i + n - 1) % n;
            int next = (i + 1) % n;
            float[] nPrev = edgeNormal(xs[prev], ys[prev], xs[i], ys[i], cx, cy);
            float[] nNext = edgeNormal(xs[i], ys[i], xs[next], ys[next], cx, cy);

            float bx = nPrev[0] + nNext[0];
            float by = nPrev[1] + nNext[1];
            float len = (float) Math.sqrt(bx * bx + by * by);
            if (len < 1.0e-5f) {
                bx = nPrev[0];
                by = nPrev[1];
                len = 1f;
            }
            bx /= len;
            by /= len;

            // miter 拉伸系数：cos 是角平分线与边法线的夹角余弦，夹角越大拉伸越多
            float cos = bx * nPrev[0] + by * nPrev[1];
            float miter = cos > 0.2f ? d / cos : d;
            out[i][0] = xs[i] + bx * miter;
            out[i][1] = ys[i] + by * miter;
        }
        return out;
    }

    /** 边的外法线（自动翻向远离质心的一侧）。 */
    private static float[] edgeNormal(float x0, float y0, float x1, float y1, float cx, float cy) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1.0e-5f) {
            return new float[] { 0f, 0f };
        }
        float nx = dy / len;
        float ny = -dx / len;
        float mx = (x0 + x1) * 0.5f - cx;
        float my = (y0 + y1) * 0.5f - cy;
        if (nx * mx + ny * my < 0f) {
            nx = -nx;
            ny = -ny;
        }
        return new float[] { nx, ny };
    }
}
