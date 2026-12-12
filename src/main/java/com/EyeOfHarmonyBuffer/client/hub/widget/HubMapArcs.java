package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 地图外围装饰，从低到高三层：
 * <ol>
 *   <li><b>暗影大环</b>（z=0）：黑色低透明，给地图压一圈暗影；</li>
 *   <li><b>基准环</b>（z=2）：橙色细整圈，半径 = 地图半径；</li>
 *   <li><b>仪表弧带</b>（z=5）：左右两组，左 3 段、右 2 段。</li>
 * </ol>
 *
 * <p><b>层深是故意的</b>：弧带画在 {@link HubTheme#Z_PANEL}（和底栏/顶栏同级），
 * 让它在视觉上"立"在界面这一层，而不是贴在底层的地图平面上。
 *
 * <p>代价要知道：斜视下深度会变成屏幕位移 —— z=10 会让整圈比地图平面上移 84~105 px、
 * 外扩 24~32 px、放大 6%，所以它<b>不再与圆盘严格同心</b>。这是对着游戏实时调过的结果，
 * 不要再"顺手改回 0"（详见交接说明 §十）。
 *
 * <h3>几何</h3>
 * <ul>
 *   <li>弧带外径 = {@code RING_R + 10}，内径 = 弧带外径 − 10 —— 即<b>贴着地图外缘再外扩一圈</b>；</li>
 *   <li>两段弧的圆心角都是 70°，左弧 145°→215°（左下经西到左上），右弧 325°→35°（右上经东到右下）。</li>
 * </ul>
 *
 * <h3>分段</h3>
 * <ul>
 *   <li>左弧：3 段<b>等长</b>，两段空隙合计占 8%（每段空隙 4%）；</li>
 *   <li>右弧：上段 43%、空隙 5%、下段 52%（非对称，空隙落在 0° 轴<b>上方</b>）。</li>
 * </ul>
 *
 * <p>角度约定：{@code arc} 里 {@code x = cos θ, y = sin θ}，设计空间 y 向下，
 * 所以 0°=正东、90°=正南（下）、180°=正西（左）、270°=正北（上），角度顺时针增大。
 */
public final class HubMapArcs {

    private HubMapArcs() {}

    /** 弧带厚度（设计像素）。 */
    private static final float THICKNESS = 10f;
    /** 弧带外半径：贴着地图外缘再外扩一圈。 */
    private static final float OUTER_RADIUS = HubLayout.RING_R + THICKNESS;

    /** 单侧弧的圆心角。 */
    private static final float SPAN = 70f;
    /** 左弧起始角（左下 145°）。 */
    private static final float LEFT_START = 145f;
    /** 右弧起始角（右上 325°，跨过 0° 到 35°）。 */
    private static final float RIGHT_START = 325f;

    /** 左弧段数。 */
    private static final int LEFT_SEGMENTS = 3;
    /** 左弧空隙合计占比（分给各段之间）。 */
    private static final float LEFT_GAP_TOTAL = 0.08f;
    /** 右弧上段占比。 */
    private static final float RIGHT_TOP_RATIO = 0.43f;
    /** 右弧空隙占比。 */
    private static final float RIGHT_GAP_RATIO = 0.05f;

    /**
     * 弧带颜色：白色半透明（80%）。
     *
     * <p>和顶栏图标同色系 —— 那边是纯白细描边（{@link HubTheme#TEXT}），
     * 但 10px 宽的弧带用纯白会太抢，压到 80% 后观感接近图标的亮度。
     */
    private static final int ARC_COLOR = 0xCCFFFFFF;

    /** 弧带所在的层深（实际值是对着游戏调出来的，别按理论改）。 */
    private static final float ARC_Z = HubTheme.Z_SLOT_FRONT;

    // ==================== 外围暗影大环 ====================

    /** 暗影环外半径：比地图外缘再远 50。 */
    private static final float HALO_OUTER = HubLayout.RING_R + 100f;
    /** 暗影环厚度。 */
    private static final float HALO_THICKNESS = 60f;
    /** 暗影环层深：和地图同平面，压在最底下。 */
    private static final float HALO_Z = 0f;
    /** 暗影环颜色：黑色，只带一点点不透明，作用是给地图压一圈暗影。 */
    private static final int HALO_COLOR = 0x33000000;

    // ==================== 扫掠弧（动态，对向摆动） ====================

    /** 扫掠弧的圆心角。 */
    private static final float SWEEP_SPAN = 30f;
    /** 扫掠弧厚度。 */
    private static final float SWEEP_THICKNESS = 8f;
    /** 扫掠弧外半径。 */
    private static final float SWEEP_OUTER = HubLayout.RING_R - 10f;
    /** 扫掠弧层深：比地图平面高一点，压在暗影环之上。 */
    private static final float SWEEP_Z = 1f;
    /** 扫掠弧颜色：淡黄，alpha 与弧带一致。 */
    private static final int SWEEP_COLOR = (HubTheme.ACCENT & 0x00FFFFFF) | (ARC_COLOR & 0xFF000000);
    /** 摆动幅度（度）：绕各自中心角正负摆动。 */
    private static final float SWEEP_AMPLITUDE = 10f;
    /** 一个完整来回（上端 → 下端 → 回到上端）的周期。 */
    private static final long SWEEP_PERIOD_MS = 10_000L;

    /** 整圈细基准环：半径 = 地图外半径。 */
    private static final float BASE_RING_THICKNESS = 2f;
    /** 基准环的层深：比弧带更靠近地图平面。 */
    private static final float BASE_RING_Z = 2f;

    /**
     * 基准环颜色：主题的告警橙，<b>alpha 直接取自 {@link #ARC_COLOR}</b> ——
     * 调弧带的透明度时基准环会跟着变，两者始终保持同一个不透明度。
     */
    private static final int BASE_RING_COLOR = (HubTheme.DANGER & 0x00FFFFFF) | (ARC_COLOR & 0xFF000000);

    /** 每 360° 的细分段数，决定弧的平滑度。 */
    private static final int TESS = 240;

    public static void draw() {
        float cx = HubLayout.RING_CX;
        float cy = HubLayout.RING_CY;

        // 0) 外围暗影大环：最低层深，先铺在最下面
        HubDraw.setZ(HALO_Z);
        HubDraw.ring(cx, cy, HALO_OUTER, HALO_OUTER - HALO_THICKNESS, HALO_COLOR, TESS);

        // 0.5) 对向摆动的扫掠弧
        drawSweeps(cx, cy);

        // 1) 整圈细基准环：半径就是地图半径，压在地图边缘上
        HubDraw.setZ(BASE_RING_Z);
        HubDraw.ring(cx, cy, HubLayout.RING_R, HubLayout.RING_R - BASE_RING_THICKNESS, BASE_RING_COLOR, TESS);

        // 2) 左右弧带（更高的层深，浮在基准环之上）
        HubDraw.setZ(ARC_Z);
        float rOut = OUTER_RADIUS;
        float rIn = OUTER_RADIUS - THICKNESS;
        drawLeft(cx, cy, rOut, rIn);
        drawRight(cx, cy, rOut, rIn);
    }

    /**
     * 两段对向摆动的扫掠弧。
     *
     * <p>两段都以各自中心（左 180°、右 0°）为基准，绕圆心做 <b>±{@code SWEEP_AMPLITUDE}</b> 的
     * 角度摆动；两段用的是<b>同一个角度增量</b>，但因为它们分居左右，
     * 屏幕上的走向正好相反（左弧往上时右弧往下），这就是"对向"。
     *
     * <p>相位用余弦：t=0 在<b>上端极值</b>，半周期到下端，一个周期回到上端。
     */
    private static void drawSweeps(float cx, float cy) {
        HubDraw.setZ(SWEEP_Z);
        long now = System.nanoTime() / 1_000_000L;
        float phase = (now % SWEEP_PERIOD_MS) / (float) SWEEP_PERIOD_MS;
        float offset = (float) Math.cos(phase * Math.PI * 2.0) * SWEEP_AMPLITUDE;

        float half = SWEEP_SPAN * 0.5f;
        float rOut = SWEEP_OUTER;
        float rIn = SWEEP_OUTER - SWEEP_THICKNESS;
        HubDraw.arc(cx, cy, rOut, rIn, 180f - half + offset, 180f + half + offset, SWEEP_COLOR, TESS);
        HubDraw.arc(cx, cy, rOut, rIn, 0f - half + offset, 0f + half + offset, SWEEP_COLOR, TESS);
    }

    /** 左弧：3 段等长 + 等分空隙。 */
    private static void drawLeft(float cx, float cy, float rOut, float rIn) {
        float gapTotal = SPAN * LEFT_GAP_TOTAL;
        float seg = (SPAN - gapTotal) / LEFT_SEGMENTS;
        float gap = gapTotal / (LEFT_SEGMENTS - 1);
        float a = LEFT_START;
        for (int i = 0; i < LEFT_SEGMENTS; i++) {
            HubDraw.arc(cx, cy, rOut, rIn, a, a + seg, ARC_COLOR, TESS);
            a += seg + (i < LEFT_SEGMENTS - 1 ? gap : 0f);
        }
    }

    /** 右弧：上段 43% / 空隙 5% / 下段 52%。 */
    private static void drawRight(float cx, float cy, float rOut, float rIn) {
        float top = SPAN * RIGHT_TOP_RATIO;
        float gap = SPAN * RIGHT_GAP_RATIO;
        HubDraw.arc(cx, cy, rOut, rIn, RIGHT_START, RIGHT_START + top, ARC_COLOR, TESS);
        HubDraw.arc(cx, cy, rOut, rIn, RIGHT_START + top + gap, RIGHT_START + SPAN, ARC_COLOR, TESS);
    }
}
