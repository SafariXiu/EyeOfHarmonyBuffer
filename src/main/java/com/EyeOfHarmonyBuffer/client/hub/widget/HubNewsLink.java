package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubDepth;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 右侧白弧 → 新闻卡的琥珀色平行排线。
 *
 * <p>和左列那四束同款（同样的粗细、间距、法向偏移），差别只在走向与端点处理：
 * <ul>
 *   <li><b>折线，不是曲线</b>：原版就是两段直线 —— <b>径向段</b>（从白弧里出来）
 *       + <b>斜插段</b>（以 {@link #END_DEG} 插进卡片），折角在最下面那个点。
 *       所以这里不做任何倒圆，拐角交给 {@code drawStrand} 的 miter 处理；</li>
 *   <li><b>起点</b>：圆心 → 折角 的射线与弧带外沿相交后再退 {@link #BAND_INSET}，
 *       于是"在弧带处沿径向离开"是几何自洽的，角度不用手填（约 318°）；</li>
 *   <li><b>爬升</b>：沿折线的弧长把深度从弧带层（{@link HubMapArcs#zBand()}）线性升到
 *       卡片层（{@link HubTheme#Z_NEWS}）—— 这条线是真的"爬"上去的，
 *       两端才各自贴在弧带和卡片的平面上，投影和遮挡才对得上；</li>
 *   <li><b>两端</b>：首端退到白弧内侧，用 {@link #FADE_IN} 渐显（跨过白弧那段正好半透明，
 *       和参考图一样"透出来"变淡）；末端不靠淡出，而是<b>新闻卡对这条线不透明</b>——
 *       绘制时开一块矩形蒙版，只放行卡片下沿以下的像素，切口正好被卡片的 2px 描边盖住。</li>
 * </ul>
 *
 * <p>颜色取参考图实测的金琥珀（{@link HubTheme#LINK_AMBER}），比 {@code DANGER} 更黄。
 */
public final class HubNewsLink {

    private HubNewsLink() {}

    /** 落点在新闻卡宽度上的比例（从卡片左边算）。 */
    private static final float LAND_RATIO = 0.45f;
    /** 起点再往圆心方向退多少：退到白弧内侧，让"跨过白弧"的那段正好落在渐显区里。 */
    private static final float BAND_INSET = 22f;
    /**
     * 末端沿 {@link #END_DEG} 再往卡片内部伸多少。
     *
     * <p>这段<b>不显示</b>（被蒙版裁掉），存在的意义是让 z 在"真正进入卡片"的位置才爬到卡片层——
     * 于是可见的那一段正好是从弧带层爬到卡片层的完整过程。
     */
    private static final float CARD_INSET = 26f;
    /**
     * 斜插段的角度（度，负 = 向右上）。
     *
     * <p>参考图里线是<b>斜着</b>被卡片下沿切断的，不是水平切断。
     */
    private static final float END_DEG = -20f;
    /**
     * 折角到落点的距离（沿斜插段量）。
     *
     * <p>决定了"径向段 / 斜插段"的长度比：太小会变成几乎垂直插进卡片，
     * 太大会让折角低到贴着弧带。40 时两段大约是 73 : 66。
     */
    private static final float KNEE_LEN = 40f;
    /** 采样步长（设计像素）：折线本身只需三个点，采样是为了做透明度/深度的分段渐变。 */
    private static final float STEP = 3.5f;
    /** 首端渐显长度（从白弧里"长"出来）。 */
    private static final float FADE_IN = 30f;

    public static void draw(float introT) {
        float progress = (introT - 0.30f) / 0.25f;
        if (progress <= 0f) {
            return;
        }
        // 新闻卡对这条线<b>不透明</b>：只放行卡片下沿以下的像素。
        // 蒙版是布局空间的矩形，投影后正好压在卡片那条边上，切口与卡片的 2px 描边重合。
        HubDraw.setMask(-200f, cardBottom(), HubLayout.DESIGN_W + 200f, HubLayout.DESIGN_H + 200f);
        HubCardLinks.drawBundle(buildCenterline(), Math.min(1f, progress), HubTheme.LINK_AMBER);
        HubDraw.clearMask();
    }

    /**
     * 生成中心线采样点：{@code {x, y, z, alpha}}。
     *
     * <p>折线顺序：起点（白弧内侧）→ 折角 → 末端（卡片内）。折角一定落在采样点上，
     * 否则 3.5px 的步长会把尖角削成一个倒角。
     */
    private static float[][] buildCenterline() {
        // ---- 落点：卡片下沿、横向 LAND_RATIO 处 ----
        float cardLeft = HubLayout.DESIGN_W - HubLayout.NEWS_RIGHT;
        float landX = cardLeft + HubLayout.NEWS_W * LAND_RATIO;
        float landY = HubLayout.NEWS_TOP + HubLayout.NEWS_H;

        // ---- 斜插段：落点往回收 KNEE_LEN 就是折角，往卡片里伸 CARD_INSET 就是末端 ----
        float ca = (float) Math.cos(Math.toRadians(END_DEG));
        float sa = (float) Math.sin(Math.toRadians(END_DEG));
        float kneeX = landX - ca * KNEE_LEN;
        float kneeY = landY - sa * KNEE_LEN;
        float endX = landX + ca * CARD_INSET;
        float endY = landY + sa * CARD_INSET;

        // ---- 径向段：圆心 → 折角 的射线与弧带外沿相交，再往圆心退 BAND_INSET ----
        // 射线取到"折角"而不是"落点"：折角必须正好是径向段的终点，斜插段才够长。
        float cx = HubLayout.RING_CX;
        float cy = HubLayout.RING_CY;
        float dx = kneeX - cx;
        float dy = kneeY - cy;
        float dist = Math.max(1f, (float) Math.hypot(dx, dy));
        float radius = HubMapArcs.bandOuterRadius() - BAND_INSET;
        float startX = cx + dx / dist * radius;
        float startY = cy + dy / dist * radius;

        // ---- 按弧长采样（折角强制落在点上，保持尖角）----
        float lenA = (float) Math.hypot(kneeX - startX, kneeY - startY);
        float lenB = (float) Math.hypot(endX - kneeX, endY - kneeY);
        int stepsA = Math.max(1, Math.round(lenA / STEP));
        int stepsB = Math.max(1, Math.round(lenB / STEP));
        int steps = stepsA + stepsB;

        float[][] raw = new float[steps + 1][2];
        int k = 0;
        for (int i = 0; i <= stepsA; i++) {
            float t = i / (float) stepsA;
            raw[k][0] = startX + (kneeX - startX) * t;
            raw[k][1] = startY + (kneeY - startY) * t;
            k++;
        }
        for (int i = 1; i <= stepsB; i++) {
            float t = i / (float) stepsB;
            raw[k][0] = kneeX + (endX - kneeX) * t;
            raw[k][1] = kneeY + (endY - kneeY) * t;
            k++;
        }

        float zBand = HubMapArcs.zBand();
        float total = 0f;
        float[] cum = new float[steps + 1];
        for (int i = 1; i <= steps; i++) {
            total += (float) Math.hypot(raw[i][0] - raw[i - 1][0], raw[i][1] - raw[i - 1][1]);
            cum[i] = total;
        }

        float[][] out = new float[steps + 1][4];
        for (int i = 0; i <= steps; i++) {
            float along = total > 1.0e-4f ? cum[i] / total : 0f;
            out[i][0] = raw[i][0];
            out[i][1] = raw[i][1];
            // 沿线的弧长线性爬升：白弧层 → 卡片层。这就是"它得爬上去"的那段。
            out[i][2] = zBand + (HubDepth.NEWS - zBand) * along;
            out[i][3] = ramp(cum[i]);
        }
        return out;
    }

    /** 新闻卡的下沿（蒙版的分界线，也是线的视觉终点）。 */
    private static float cardBottom() {
        return HubLayout.NEWS_TOP + HubLayout.NEWS_H;
    }

    /** 首端渐显：从白弧里"长"出来，跨过白弧那段正好半透明。末端不在这里做——交给蒙版硬切。 */
    private static float ramp(float walked) {
        return walked >= FADE_IN ? 1f : walked / FADE_IN;
    }
}
