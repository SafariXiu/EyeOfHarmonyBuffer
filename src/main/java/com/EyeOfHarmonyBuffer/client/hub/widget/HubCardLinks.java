package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 左列卡片 → 左侧白色弧带的<b>连接排线</b>。
 *
 * <h3>每束 4 根，各走各的路</h3>
 * 不能"先算一条中线再沿法向偏移" —— 那样四根线的拐点是同一个，弧带前那一折会把内侧的线
 * 挤成一团甚至打结。这里每根线都有自己的完整路径：
 * <ul>
 *   <li>出发：沿<b>灰板右边缘的法向</b>垂直离开（灰板边缘是贴弧的斜线，所以不是水平）；</li>
 *   <li>到达：落到<b>自己的角度</b>上（{@code Δθ = 垂直偏移 / 半径}），沿该点径向垂直插入。</li>
 * </ul>
 *
 * <h3>单根线的五段式</h3>
 * <ol>
 *   <li>板外渐显：从灰板外 {@link #PLATE_CLEARANCE} 起，{@link #FADE_IN} 距离内由全透明转实心
 *       —— 于是排线<b>永远不接触</b>灰板，看起来是垂直悬停在板外；</li>
 *   <li>下降：边走边把深度从灰板层降到弧带层；</li>
 *   <li>径向直插：沿径向走 {@link #GAP} 像素；</li>
 *   <li>穿过弧带外沿；</li>
 *   <li>带内渐隐：向<b>圆心方向</b>再走 {@link #INSIDE}（到弧带中线为止）。</li>
 * </ol>
 *
 * <p>渲染：整条折线按 miter 生成左右两列偏移点，再逐段铺四边形 —— 这样拐弯处是连续的，
 * 不会出现"每小段各画一个矩形"造成的那种断缝。
 */
public final class HubCardLinks {

    private HubCardLinks() {}

    private static final int STRANDS = 4;
    private static final float STRAND_WIDTH = 6f;
    /** 相邻两根线中心间距（= 线宽 + 空隙 4px）。 */
    private static final float STRAND_GAP = STRAND_WIDTH + 4f;
    /** 渐隐段的长度：从全透明到实心（比之前更长，过渡更柔）。 */
    private static final float FADE_IN = 24f;
    /** 从灰板外沿到<b>拐点</b>（开始下降处）的总长度：渐隐段 + 实心段。 */
    private static final float RUN = 38f;
    private static final float PLATE_CLEARANCE = 3f;
    /** 灰板比正面多出来的宽度（{@code CardSpec.sideExpand}），起点要按灰板算。 */
    private static final float PLATE_OUTSET = 2f;
    /** 降到弧带层时，离弧带外沿还留的距离。 */
    private static final float GAP = 15f;
    /** 弧带里的渐隐长度（到弧带中部为止）。 */
    private static final float INSIDE = 5f;
    private static final float STEP = 4f;
    /** 生长动画占入场进度的比例。 */
    private static final float LINK_SPAN = 0.25f;
    /** miter 拉伸上限：超过就退化成斜切，避免尖角戳出很远。 */
    private static final float MITER_LIMIT = 3f;

    public static void draw(float dx, float dy, float introT) {
        for (int i = 0; i < 4; i++) {
            float cardDelay = HubLayout.introDelayForY(HubLayout.leftCardY(i) + dy);
            float progress = (introT - cardDelay) / LINK_SPAN;
            if (progress <= 0f) {
                continue;
            }
            drawBundle(i, dx, dy, Math.min(1f, progress));
        }
    }

    private static void drawBundle(int card, float dx, float dy, float progress) {
        float yTop = HubLayout.leftCardY(card);
        float yMid = yTop + HubLayout.CARD_H * 0.5f;
        float xR = HubLayout.cardRightX(yMid, HubLayout.CARD_RING_GAP) + dx;
        float yC = yMid + dy;
        float theta = targetAngle(card, yC);

        // 起点方向：<b>水平</b>离开灰板（灰板右边缘是竖边，它的垂线就是水平线）。
        float ux = 1f;
        float uy = 0f;

        float zPlate = HubTheme.Z_LEFT_BACK;
        float zBand = HubMapArcs.zBand();
        float radius = HubMapArcs.bandOuterRadius();

        float xStartBase = xR + ux * (PLATE_OUTSET + PLATE_CLEARANCE);

        // ===== 先算<b>中心线</b>（束中线，off = 0）=====
        double rad0 = Math.toRadians(theta);
        float rx = (float) Math.cos(rad0);
        float ry = (float) Math.sin(rad0);
        float px = HubLayout.RING_CX + rx * radius;
        float py = HubLayout.RING_CY + ry * radius;
        float xStart = xStartBase;

        // 中心线的关键点：起点 → (拐点) → 离弧带 GAP 处 → 弧带外沿 → 带内
        float cornerX = Float.NaN;
        if (Math.abs(ry) > 0.02f) {
            float t = (yC - HubLayout.RING_CY) / ry;
            if (t > 0f && t <= radius - GAP) {
                cornerX = HubLayout.RING_CX + rx * t;
            }
        }
        if (!Float.isNaN(cornerX)) {
            cornerX = Math.max(cornerX, xStart + FADE_IN);
        }

        float cxs = px + rx * GAP;
        float cys = py + ry * GAP;
        float[][] center = buildCenterline(xStart, yC, cornerX, cxs, cys, px, py, rx, ry, zPlate, zBand);

        // ===== 四根线 = 中心线的平行偏移 =====
        for (int s = 0; s < STRANDS; s++) {
            float off = (s - (STRANDS - 1) * 0.5f) * STRAND_GAP;
            drawStrand(offsetCurve(center, off), progress);
        }
    }

    /**
     * 中心线：起点 → 拐点（可选）→ 离弧带 GAP 处 → 弧带外沿 → 带内渐隐点。
     *
     * <p>拐点被替换成一小段二次贝塞尔（半径约 {@link #FILLET}），这样后面做平行偏移时
     * 内侧的线不会在尖角处挤在一起。
     */
    private static float[][] buildCenterline(float xStart, float yC, float cornerX, float cxs, float cys, float px,
        float py, float rx, float ry, float zPlate, float zBand) {
        java.util.List<float[]> pts = new java.util.ArrayList<>();
        pts.add(new float[] { xStart, yC, zPlate, 0f });
        pts.add(new float[] { xStart + FADE_IN * 0.5f, yC, zPlate, 0f });
        pts.add(new float[] { xStart + FADE_IN, yC, zPlate, 1f });

        if (!Float.isNaN(cornerX)) {
            // 水平段 → 拐点 → 径向段，中间垫一段贝塞尔
            float tIn = Math.min(FILLET, Math.max(1f, (cornerX - xStart - FADE_IN) * 0.5f));
            float tOut = Math.min(FILLET, Math.max(GAP * 0.5f, (float) Math.hypot(cxs - cornerX, cys - yC) * 0.5f));
            float ax = cornerX - tIn;
            float bx = cornerX + rx * tOut;
            float by = yC + ry * tOut;
            int seg = 8;
            for (int i = 1; i <= seg; i++) {
                float u = i / (float) seg;
                float m = 1f - u;
                float x = m * m * ax + 2f * m * u * cornerX + u * u * bx;
                float y = m * m * yC + 2f * m * u * yC + u * u * by;
                float z = zPlate + (zBand - zPlate) * u;
                pts.add(new float[] { x, y, z, 1f });
            }
        }
        pts.add(new float[] { cxs, cys, zBand, 1f });
        pts.add(new float[] { px, py, zBand, 1f });
        pts.add(new float[] { px - rx * INSIDE, py - ry * INSIDE, zBand, 0f });
        return pts.toArray(new float[0][]);
    }

    /**
     * 把中心线整体偏移 {@code d}（沿每点法向）。
     *
     * <p>四根线因此<b>处处平行</b>：起点处法向是竖直的（4 根按 y 分开），
     * 弧带处法向沿切线（4 根沿弧分开）—— 两端都垂直于各自的走向，中间自然过渡。
     */
    private static float[][] offsetCurve(float[][] center, float d) {
        int n = center.length;
        float[][] out = new float[n][4];
        for (int i = 0; i < n; i++) {
            float[] prev = i > 0 ? segNormal(center[i - 1], center[i]) : null;
            float[] next = i < n - 1 ? segNormal(center[i], center[i + 1]) : null;
            float ax = (prev != null ? prev[0] : next[0]) + (next != null ? next[0] : prev[0]);
            float ay = (prev != null ? prev[1] : next[1]) + (next != null ? next[1] : prev[1]);
            float len = (float) Math.hypot(ax, ay);
            if (len < 1.0e-4f) {
                float[] fb = prev != null ? prev : next;
                ax = fb[0];
                ay = fb[1];
                len = 1f;
            }
            float ref = prev != null ? prev[0] * ax / len + prev[1] * ay / len : 1f;
            float miter = ref > 1f / MITER_LIMIT ? 1f / ref : MITER_LIMIT;
            float nx = ax / len * miter;
            float ny = ay / len * miter;
            out[i][0] = center[i][0] + nx * d;
            out[i][1] = center[i][1] + ny * d;
            out[i][2] = center[i][2];
            out[i][3] = center[i][3];
        }
        return out;
    }

    /** 拐点处贝塞尔的切点长度。 */
    private static final float FILLET = 26f;

    /** 第 i 张卡对应左侧弧带的哪个位置（0° 基准的绝对角度）。 */
    private static float targetAngle(int card, float cardCenterY) {
        float[] lower = HubMapArcs.leftSegment(0);
        float[] middle = HubMapArcs.leftSegment(1);
        float[] upper = HubMapArcs.leftSegment(2);
        switch (card) {
            case 0:
                return (upper[0] + upper[1]) * 0.5f;
            case 2:
                return clamp(angleForY(cardCenterY) + 10f, middle[0], middle[1]);
            case 3:
                return (lower[0] + lower[1]) * 0.5f;
            default:
                return clamp(angleForY(cardCenterY), middle[0], middle[1]);
        }
    }

    private static float angleForY(float y) {
        float r = HubMapArcs.bandOuterRadius();
        float dy = (y - HubLayout.RING_CY) / r;
        dy = Math.max(-1f, Math.min(1f, dy));
        return (float) (180.0 - Math.toDegrees(Math.asin(dy)));
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /**
     * 画一根：整条折线先生成左右两列 miter 偏移点，再逐段铺四边形。
     *
     * <p>用"每小段各画一个矩形"会在拐弯处留缝；左右两列共用折点就不会。
     */
    private static void drawStrand(float[][] pts, float progress) {
        int n = pts.length;
        float total = 0f;
        for (int i = 0; i < n - 1; i++) {
            total += (float) Math.hypot(pts[i + 1][0] - pts[i][0], pts[i + 1][1] - pts[i][1]);
        }
        float limit = total * progress;
        float hw = STRAND_WIDTH * 0.5f;

        // 每个折点的 miter 法向
        float[] nx = new float[n];
        float[] ny = new float[n];
        for (int i = 0; i < n; i++) {
            float[] prev = i > 0 ? segNormal(pts[i - 1], pts[i]) : null;
            float[] next = i < n - 1 ? segNormal(pts[i], pts[i + 1]) : null;
            float ax = (prev != null ? prev[0] : next[0]) + (next != null ? next[0] : prev[0]);
            float ay = (prev != null ? prev[1] : next[1]) + (next != null ? next[1] : prev[1]);
            float len = (float) Math.hypot(ax, ay);
            if (len < 1.0e-4f) {
                float[] fb = prev != null ? prev : next;
                ax = fb[0];
                ay = fb[1];
                len = 1f;
            }
            ax /= len;
            ay /= len;
            // miter 拉伸：角平分线与边法线的夹角越小，伸得越长
            float ref = prev != null ? prev[0] * ax + prev[1] * ay : 1f;
            float miter = ref > 1f / MITER_LIMIT ? 1f / ref : MITER_LIMIT;
            nx[i] = ax * miter;
            ny[i] = ay * miter;
        }

        float walked = 0f;
        for (int seg = 0; seg < n - 1 && walked < limit; seg++) {
            float[] a = pts[seg];
            float[] b = pts[seg + 1];
            float len = (float) Math.hypot(b[0] - a[0], b[1] - a[1]);
            if (len < 1.0e-4f) {
                continue;
            }
            float visible = Math.min(1f, (limit - walked) / len);
            int steps = Math.max(1, Math.round(len / STEP));
            for (int k = 0; k < steps; k++) {
                float t0 = k / (float) steps;
                if (t0 >= visible) {
                    break;
                }
                float t1 = Math.min((k + 1) / (float) steps, visible);
                // 两端都用折点处的 miter 偏移点，段与段之间自然接上
                float ax0 = a[0] + (b[0] - a[0]) * t0;
                float ay0 = a[1] + (b[1] - a[1]) * t0;
                float ax1 = a[0] + (b[0] - a[0]) * t1;
                float ay1 = a[1] + (b[1] - a[1]) * t1;
                float nx0 = nx[seg] + (nx[seg + 1] - nx[seg]) * t0;
                float ny0 = ny[seg] + (ny[seg + 1] - ny[seg]) * t0;
                float nx1 = nx[seg] + (nx[seg + 1] - nx[seg]) * t1;
                float ny1 = ny[seg] + (ny[seg + 1] - ny[seg]) * t1;
                float az = a[2] + (b[2] - a[2]) * t0;
                float bz = a[2] + (b[2] - a[2]) * t1;
                float aa = a[3] + (b[3] - a[3]) * t0;
                float ba = a[3] + (b[3] - a[3]) * t1;
                int color = withAlpha(HubTheme.CARD_LINK, (aa + ba) * 0.5f);
                if ((color >>> 24) == 0) {
                    continue;
                }
                HubDraw.quadZ(ax0 + nx0 * hw, ay0 + ny0 * hw, az, ax1 + nx1 * hw, ay1 + ny1 * hw, bz,
                    ax1 - nx1 * hw, ay1 - ny1 * hw, bz, ax0 - nx0 * hw, ay0 - ny0 * hw, az, color);
            }
            walked += len;
        }
    }

    private static float[] segNormal(float[] a, float[] b) {
        float dx = b[0] - a[0];
        float dy = b[1] - a[1];
        float len = (float) Math.hypot(dx, dy);
        if (len < 1.0e-4f) {
            return new float[] { 0f, 1f };
        }
        return new float[] { -dy / len, dx / len };
    }

    private static int withAlpha(int argb, float mul) {
        int a = Math.round(((argb >>> 24) & 255) * Math.max(0f, Math.min(1f, mul)));
        return (a << 24) | (argb & 0x00FFFFFF);
    }
}
