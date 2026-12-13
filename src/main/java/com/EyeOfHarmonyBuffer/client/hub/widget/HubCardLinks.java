package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubDepth;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 左列卡片 → 左侧白色弧带的<b>连接排线</b>。
 *
 * <h3>一条中心线 + 四根平行偏移</h3>
 * 先算一条<b>束中线</b>，再沿每点法向等距偏移出 {@link #STRANDS} 根（线宽 {@link #STRAND_WIDTH}、
 * 间距 {@link #STRAND_GAP}）。折点处用"相邻两段法向的平均"当法向并按 miter 拉伸，
 * 拉伸上限 {@link #MITER_LIMIT} —— 转角再尖，内侧的线也不会自交。
 *
 * <h3>中心线的五段</h3>
 * <ol>
 *   <li>板外渐显：从灰板外 {@link #PLATE_CLEARANCE} 起，{@link #FADE_IN} 距离内由全透明转实心
 *       —— 于是排线<b>永远不接触</b>灰板，看起来是悬停在板外；</li>
 *   <li>水平段：走到肘部（{@link #RUN}），四根线<b>共用同一个 x</b>，整束一起拐弯；</li>
 *   <li>斜段：一边接近弧带一边把深度从灰板层降到弧带层；</li>
 *   <li>径向直插：在离弧带 {@link #GAP} 处拐向径向，穿过弧带外沿；</li>
 *   <li>带内渐隐：向<b>圆心方向</b>再走 {@link #INSIDE}（到弧带中线为止）。</li>
 * </ol>
 *
 * <h3>绘制</h3>
 * <ul>
 *   <li><b>不透明段</b>：整段一个四边形，两端都用折点的 miter 边 —— 相邻两段共用同一条边，
 *       接缝既不会缺口也不会重叠；</li>
 *   <li><b>渐隐段</b>（一定落在直线上）：按 {@link #STEP} 细分，逐段插值透明度；</li>
 *   <li>生长动画：沿中心线长度方向推进，进度由入场时间换算。</li>
 * </ul>
 */
public final class HubCardLinks {

    private HubCardLinks() {}

    private static final int STRANDS = 4;
    private static final float STRAND_WIDTH = 2.5f;
    /** 相邻两根线中心间距（= 线宽 + 空隙 2px）。 */
    private static final float STRAND_GAP = STRAND_WIDTH + 2f;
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
            drawCardBundle(i, dx, dy, Math.min(1f, progress));
        }
    }

    /**
     * 画第 {@code card} 张卡的整束（自己算落点角度）。
     *
     * <p>可与别处复用的通用入口是 {@link #drawBundle(float[][], float, int)}。
     */
    private static void drawCardBundle(int card, float dx, float dy, float progress) {
        float yTop = HubLayout.leftCardY(card);
        float yMid = yTop + HubLayout.CARD_H * 0.5f;
        float xR = HubLayout.cardRightX(yMid, HubLayout.CARD_RING_GAP) + dx;
        float yC = yMid + dy;
        float theta = targetAngle(yC);

        // 起点方向：<b>水平</b>离开灰板（灰板右边缘是竖边，它的垂线就是水平线）。
        float ux = 1f;
        float uy = 0f;

        float zPlate = HubDepth.LEFT_BACK;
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

        // 中心线的关键点：起点 → 肘部 → 离弧带 GAP 处 → 弧带外沿 → 带内
        //
        // 这里<b>不做</b> L 形（水平 + 径向）：落点在卡片上方/下方时，水平线与径向线的交点
        // 会落在圆盘内部（弧带另一侧），路径就变成"冲过弧带再折回来"。一律走斜线，
        // 折角保持尖角（靠 miter 上限收住），不做倒圆。
        float cxs = px + rx * GAP;
        float cys = py + ry * GAP;
        float[][] center = buildCenterline(xStart, yC, cxs, cys, px, py, rx, ry, zPlate, zBand);

        // ===== 四根线 = 中心线的平行偏移 =====
        for (int s = 0; s < STRANDS; s++) {
            float off = (s - (STRANDS - 1) * 0.5f) * STRAND_GAP;
            drawStrand(offsetCurve(center, off), progress, HubTheme.CARD_LINK);
        }
    }

    /**
     * 中心线：起点 → 肘部 → 离弧带 {@link #GAP} 处 → 弧带外沿 → 带内渐隐点。
     *
     * <p>这里<b>保持尖角</b>：转角那一下"折"是设计的一部分，靠 {@link #MITER_LIMIT} 限制偏移，
     * 不做倒圆。
     */
    private static float[][] buildCenterline(float xStart, float yC, float cxs, float cys, float px, float py, float rx,
        float ry, float zPlate, float zBand) {
        java.util.List<float[]> pts = new java.util.ArrayList<>();
        pts.add(new float[] { xStart, yC, zPlate, 0f });
        pts.add(new float[] { xStart + FADE_IN * 0.5f, yC, zPlate, 0f });
        pts.add(new float[] { xStart + FADE_IN, yC, zPlate, 1f });
        // 肘部：四根线共用同一个 x（水平段长度 RUN），之后才拐向各自的落点。
        // 这样整束线看起来是"一起拐弯"，而不是每根各斜一个角度。
        pts.add(new float[] { xStart + RUN, yC, zPlate, 1f });
        pts.add(new float[] { cxs, cys, zBand, 1f });
        pts.add(new float[] { px, py, zBand, 1f });
        pts.add(new float[] { px - rx * INSIDE, py - ry * INSIDE, zBand, 0f });
        // 保持尖角（转角的"折"是设计的一部分），偏移曲线靠 miter 限制避免自交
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

    /**
     * 第 i 张卡的落点角度：<b>一律取"弧带上与卡片中心同高的那个点"</b>。
     *
     * <p>之前是"连各自弧段的中点"，而弧段中点的 y 与卡片高度无关 —— 于是有的排带往上、
     * 有的往下，四条束的方向各不相同，看起来就散。改成同高落点之后四条束都是<b>水平</b>的，
     * 只有末端那一小段径向折角，正是原版那种"小幅弯折"的整齐观感。
     *
     * <p>落点若正好落在弧段的空隙里，就吸附到最近的弧段内。
     */
    private static float targetAngle(float cardCenterY) {
        float a = angleForY(cardCenterY);
        float best = a;
        float bestGap = Float.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            float[] seg = HubMapArcs.leftSegment(i);
            float snapped = clamp(a, seg[0], seg[1]);
            float gap = Math.abs(snapped - a);
            if (gap < bestGap) {
                bestGap = gap;
                best = snapped;
            }
        }
        return best;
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
     * 对外复用：给一条中心线，画成一束平行排线（和左列同样的粗细/间距/miter 规则）。
     *
     * @param center 中心线点，每点 {x, y, z, alpha}
     * @param color  线条颜色（alpha 会再乘上各点的 alpha）
     */
    public static void drawBundle(float[][] center, float progress, int color) {
        if (progress <= 0f) {
            return;
        }
        for (int s = 0; s < STRANDS; s++) {
            float off = (s - (STRANDS - 1) * 0.5f) * STRAND_GAP;
            drawStrand(offsetCurve(center, off), Math.min(1f, progress), color);
        }
    }

    private static void drawStrand(float[][] pts, float progress, int color) {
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
            boolean fading = Math.abs(a[3] - b[3]) > 0.001f;

            if (!fading) {
                // 不透明段：<b>整段一个四边形</b>，两端都用折点的 miter 边 ——
                // 相邻两段共用同一条边，接缝不会有缺口或重叠（这就是之前"折叠"的来源）。
                float az = a[2];
                float bz = b[2];
                float ex = a[0] + (b[0] - a[0]) * visible;
                float ey = a[1] + (b[1] - a[1]) * visible;
                float ez = a[2] + (b[2] - a[2]) * visible;
                float n0x = nx[seg];
                float n0y = ny[seg];
                float n1x = visible >= 1f ? nx[seg + 1] : nx[seg];
                float n1y = visible >= 1f ? ny[seg + 1] : ny[seg];
                int c1 = withAlpha(color, a[3]);
                if ((c1 >>> 24) != 0) {
                    HubDraw.quadZ(a[0] + n0x * hw, a[1] + n0y * hw, az, ex + n1x * hw, ey + n1y * hw, ez,
                        ex - n1x * hw, ey - n1y * hw, ez, a[0] - n0x * hw, a[1] - n0y * hw, az, c1);
                }
            } else {
                // 渐隐段（一定在直线上的那几段）：细分出平滑的透明度梯度
                int steps = Math.max(1, Math.round(len / STEP));
                for (int k = 0; k < steps; k++) {
                    float t0 = k / (float) steps;
                    if (t0 >= visible) {
                        break;
                    }
                    float t1 = Math.min((k + 1) / (float) steps, visible);
                    float ax0 = a[0] + (b[0] - a[0]) * t0;
                    float ay0 = a[1] + (b[1] - a[1]) * t0;
                    float ax1 = a[0] + (b[0] - a[0]) * t1;
                    float ay1 = a[1] + (b[1] - a[1]) * t1;
                    float az = a[2] + (b[2] - a[2]) * t0;
                    float bz = a[2] + (b[2] - a[2]) * t1;
                    float aa = a[3] + (b[3] - a[3]) * t0;
                    float ba = a[3] + (b[3] - a[3]) * t1;
                    int c2 = withAlpha(color, (aa + ba) * 0.5f);
                    if ((c2 >>> 24) == 0) {
                        continue;
                    }
                    float mx = nx[seg];
                    float my = ny[seg];
                    HubDraw.quadZ(ax0 + mx * hw, ay0 + my * hw, az, ax1 + mx * hw, ay1 + my * hw, bz,
                        ax1 - mx * hw, ay1 - my * hw, bz, ax0 - mx * hw, ay0 - my * hw, az, c2);
                }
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
