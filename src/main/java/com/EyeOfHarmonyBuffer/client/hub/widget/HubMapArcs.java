package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubDepth;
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
 *   <li>两段弧的圆心角都是 90°，左弧 125°→215°（左下经西到左上），右弧 305°→35°（右上经东到右下）。</li>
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
    private static final float SPAN = 90f;
    /**
     * 左弧起始角：125° → 215°。
     *
     * <p>实际中心是 170°：比"严格以 180° 居中"（起点 135°）偏 10°。改这里之前先对图。
     */
    private static final float LEFT_START = 125f;
    /**
     * 右弧起始角：305° → 395°（= 35°）。
     *
     * <p>实际中心是 350°：比"严格以 0° 居中"（起点 315°）偏 10°。
     */
    private static final float RIGHT_START = 305f;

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
    private static final float ARC_Z = HubDepth.SLOT_FRONT;
    /**
     * 白弧的投影下移量（设计像素）。
     *
     * <p>刻意只用 XY 平移、<b>不动层深</b>：Δz=1 就等于 7.5px，对 10px 宽的弧太远，
     * 而且会随 tilt/depthGain 配置变化；用像素平移则距离恒定。
     */
    private static final float ARC_SHADOW_DY = 3f;
    /** 投影颜色：半透明黑。调 alpha 就是调浓淡。 */
    private static final int ARC_SHADOW_COLOR = 0x55000000;

    // ==================== 最外层整圈细圆 ====================

    /** 最外层圆的半径。 */
    private static final float OUTER_CIRCLE_R = HubLayout.RING_R + 400f;
    /** 线宽。 */
    private static final float OUTER_CIRCLE_STROKE = 2f;
    /** 层深：和地图同平面。 */
    private static final float OUTER_CIRCLE_Z = 0f;
    /** 颜色继承大空心弧（白），不透明度同样取自 {@link #ARC_COLOR}。 */
    private static final int OUTER_CIRCLE_COLOR = ARC_COLOR;

    // ==================== 大号空心环 ====================

    /** 大环外半径。 */
    private static final float BIG_OUTER = HubLayout.RING_R + 500f;
    /** 大环径向厚度。 */
    private static final float BIG_THICKNESS = 200f;
    /** 空心环的描边粗细。 */
    private static final float BIG_STROKE = 2f;
    /** 大环层深。 */
    private static final float BIG_Z = 0f;
    /** 大环颜色（和弧带同色）。 */
    private static final int BIG_COLOR = ARC_COLOR;
    /** 每段大弧的圆心角。 */
    private static final float BIG_SPAN = 60f;

    // ==================== 大弧上的两个空心小圆 ====================

    /** 小圆直径。 */
    private static final float DOT_DIAMETER = 20f;
    /** 小圆描边粗细。 */
    private static final float DOT_STROKE = 4f;
    /** 距大弧端点的角度（往里）。 */
    private static final float DOT_INSET = 15f;
    /**
     * 小圆颜色：亮黄，<b>alpha 直接取自大空心弧</b>（{@link #BIG_COLOR}）。
     *
     * <p>这样以后调大空心弧的透明度，小圆会跟着变，两者始终保持一致。
     */
    private static final int DOT_COLOR = (HubTheme.ACCENT_BRIGHT & 0x00FFFFFF) | (BIG_COLOR & 0xFF000000);

    // ==================== 外围暗影大环 ====================

    /** 暗影环外半径：比地图外缘再远 50。 */
    private static final float HALO_OUTER = HubLayout.RING_R + 100f;
    /** 暗影环厚度。 */
    private static final float HALO_THICKNESS = 60f;
    /** 暗影环层深：和地图同平面，压在最底下。 */
    private static final float HALO_Z = 0f;
    /** 暗影环颜色：黑色，只带一点点不透明，作用是给地图压一圈暗影。 */
    private static final int HALO_COLOR = 0x33000000;

    // ==================== 地图中心的金色信标 ====================

    /** 光柱是<b>空心圆柱</b>：没有上下底面、内部是空的，但<b>侧面的曲面要看得见</b>。 */
    private static final float BEACON_R = 2.5f;
    /**
     * 信标"立起来"的高度（z 单位）：1 单位 ≈ 7.5px。
     *
     * <p>取 18 ≈ 屏幕 135px —— 比浮空层（{@code Z_FLOAT = 14}，≈105px）再高出一截，
     * 符合"柱子要比那三个图标更高"的要求。
     */
    private static final float BEACON_Z = 27f;
    /** 底边颜色（金黄、偏实）与顶边颜色（同色全透明）—— 由下往上渐隐。 */
    /** 柱面着色：掠射的左右缘暗、正对镜头的中间亮，顶端统一透明。 */
    private static final int BEACON_EDGE = 0x3DFFEF00;
    private static final int BEACON_MID = 0xE6FFEF00;
    private static final int BEACON_TOP = 0x00FFEF00;

    // ---- 柱体中段的环形结构（俯视图是个缺两个口的圆环，平躺在 4/5 高度上）----
    /** 环所在高度：柱体高度的 4/5。 */
    private static final float BEACON_RING_AT = 0.8f;
    /** 环外半径 / 线宽 / 缺口角度（上下各一个缺口）。 */
    private static final float BEACON_RING_R = 92f;
    private static final float BEACON_RING_W = 5f;
    private static final float BEACON_RING_GAP = 11f;
    /** 环颜色：<b>透明白</b>。 */
    private static final int BEACON_RING_COLOR = 0xA6FFFFFF;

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
    private static final long SWEEP_PERIOD_MS = 20_000L;

    // ==================== 立起来的倒三角 ×6 ====================

    /** 三角形边长（设计像素）。 */
    private static final float TRI_SIDE = 40f;
    /** 空心三角形的边线厚度。 */
    private static final float TRI_EDGE = 3f;
    /** 三角形所在半径：贴着地图外缘。 */
    private static final float TRI_RADIUS = HubLayout.RING_R;
    /**
     * 底边两个角的层深（"立起来"的高度）。
     *
     * <p>顶点压在 z=0、底边抬到 z=这个值：30° 倾角下每 1 单位层深约等于 9 屏幕像素。
     * 取 {@code 40 × 0.866 / 9 ≈ 3.85}，正好让边长 40 的三角形在屏幕上也是等边。
     * 想要更高更"立"就加大这个值。
     */
    private static final float TRI_RAISE_Z = 3.85f;
    /** 第一个三角形的角度：左扫掠弧的上端（165°+30°=195°）。 */
    private static final float TRI_START = 195f;
    /** 相邻三角形的角度间隔：6 个正好 60° 一个。 */
    private static final float TRI_STEP = 60f;
    /** 数量。 */
    private static final int TRI_COUNT = 6;
    /** 颜色：亮黄，不透明。 */
    private static final int TRI_COLOR = 0xFFFFEF00;

    /**
     * 1 单位层深对应的屏幕像素数（{@code depthGain 18 × sin 30°} = 9）。
     *
     * <p>画"立着"的图元时，一切长度都要先在屏幕像素空间里算再换算回 z，
     * 否则按像素当 z 用会被放大 9 倍。
     */
    private static final float PX_PER_Z = 9f;

    /** 整圈细基准环：半径 = 地图外半径。 */
    private static final float BASE_RING_THICKNESS = 2f;
    /** 基准环的层深：比弧带更靠近地图平面。 */
    private static final float BASE_RING_Z = 2f;

    /**
     * 基准环颜色：主题的告警橙，<b>alpha 直接取自 {@link #ARC_COLOR}</b> ——
     * 调弧带的透明度时基准环会跟着变，两者始终保持同一个不透明度。
     */
    private static final int BASE_RING_COLOR = (HubTheme.DANGER & 0x00FFFFFF) | (ARC_COLOR & 0xFF000000);

    // ==================== 准星装饰 ×4（立着的"+"） ====================

    /** 中间留空的边长（屏幕像素）。 */
    private static final float SIGHT_GAP = 6f;
    /** 每条臂的长度（屏幕像素）。 */
    private static final float SIGHT_ARM = 10f;
    /** 臂的粗细（设计像素）。 */
    private static final float SIGHT_WIDTH = 4f;
    /** 准星中心所在半径：比地图外缘小 20。 */
    private static final float SIGHT_RADIUS = HubLayout.RING_R - 20f;
    /** 四个位置（度）：15 / 165 / 195 / 345 —— 两两成 30° 对称。 */
    private static final float[] SIGHT_ANGLES = { 15f, 165f, 195f, 345f };
    /** 层深：和扫掠弧同级。 */
    private static final float SIGHT_Z = 1f;
    /** 颜色：中性灰 + 较低不透明度 —— 比白弧暗一档，退到装饰层里。 */
    private static final int SIGHT_COLOR = 0xA6C0C0C0;

    /** 每 360° 的细分段数，决定弧的平滑度。 */
    private static final int TESS = 240;

    // ==================== 对外暴露的弧带几何（左列连接线要用） ====================

    /** 弧带外半径。 */
    public static float bandOuterRadius() {
        return OUTER_RADIUS;
    }

    /** 弧带径向厚度。 */
    public static float bandThickness() {
        return THICKNESS;
    }

    /** 弧带所在的层深（连接线要降到这一层）。 */
    public static float zBand() {
        return ARC_Z;
    }

    /** 左侧弧带第 {@code i} 段（0 = 最下面）的起止角，返回 {start, end}。 */
    public static float[] leftSegment(int i) {
        float gapTotal = SPAN * LEFT_GAP_TOTAL;
        float seg = (SPAN - gapTotal) / LEFT_SEGMENTS;
        float gap = gapTotal / (LEFT_SEGMENTS - 1);
        float start = LEFT_START + i * (seg + gap);
        return new float[] { start, start + seg };
    }

    public static void draw() {
        float cx = HubLayout.RING_CX;
        float cy = HubLayout.RING_CY;

        // 摆动量：扫掠弧、倒三角、大环共用同一个值 → 完全同步
        float swing = sweepOffset();

        // 0) 最外层整圈细圆
        HubDraw.setDepth(OUTER_CIRCLE_Z);
        HubDraw.ring(cx, cy, OUTER_CIRCLE_R, OUTER_CIRCLE_R - OUTER_CIRCLE_STROKE, OUTER_CIRCLE_COLOR, TESS);

        // 0.1) 两段大号空心弧
        drawBigRing(cx, cy, swing);

        // 0.15) 大弧端头内侧的两个空心小圆（随后者一起摆动）
        drawDots(cx, cy, swing);

        // 0.2) 外围暗影大环
        HubDraw.setDepth(HALO_Z);
        HubDraw.ring(cx, cy, HALO_OUTER, HALO_OUTER - HALO_THICKNESS, HALO_COLOR, TESS);

        // 0.5) 对向摆动的扫掠弧 + 跟随同步摆动的倒三角
        drawSweeps(cx, cy, swing);
        drawTriangles(cx, cy, swing);

        // 0.6) 立着的准星（静止，不随摆动/角度旋转）
        drawSights();

        // 0.7) 地图中心的金色信标：一块立起来的正方形，向上渐隐
        drawBeacon(cx, cy);

        // 1) 整圈细基准环：半径就是地图半径，压在地图边缘上
        HubDraw.setDepth(BASE_RING_Z);
        HubDraw.ring(cx, cy, HubLayout.RING_R, HubLayout.RING_R - BASE_RING_THICKNESS, BASE_RING_COLOR, TESS);

        // 2) 左右弧带（更高的层深，浮在基准环之上）
        HubDraw.setDepth(ARC_Z);
        float rOut = OUTER_RADIUS;
        float rIn = OUTER_RADIUS - THICKNESS;
        // 2.0) 投影：整段弧的圆心下移 ARC_SHADOW_DY（纯平移，形状不变形）
        drawLeft(cx, cy + ARC_SHADOW_DY, rOut, rIn, ARC_SHADOW_COLOR);
        drawRight(cx, cy + ARC_SHADOW_DY, rOut, rIn, ARC_SHADOW_COLOR);
        // 2.1) 本体
        drawLeft(cx, cy, rOut, rIn, ARC_COLOR);
        drawRight(cx, cy, rOut, rIn, ARC_COLOR);
    }

    /**
     * 两段大号空心弧：和扫掠弧同构（左以 180° 为中心、右以 0° 为中心，各 {@code BIG_SPAN} 度），
     * 但更粗（{@link #BIG_THICKNESS}）且只画 2px 描边。
     *
     * <p>摆动量和扫掠弧共用（同步）。
     */
    private static void drawBigRing(float cx, float cy, float offset) {
        HubDraw.setDepth(BIG_Z);
        float rOut = BIG_OUTER;
        float rIn = BIG_OUTER - BIG_THICKNESS;
        float half = BIG_SPAN * 0.5f;
        drawBigArc(cx, cy, rOut, rIn, 180f - half + offset, 180f + half + offset);
        drawBigArc(cx, cy, rOut, rIn, -half + offset, half + offset);
    }

    /**
     * 两个空心小圆：坐在外层细圆上，角度取自大弧的端头。
     *
     * <p>大弧以 0° 为中心、宽 {@code BIG_SPAN}，所以两端是 {@code ±BIG_SPAN/2}；
     * 各往里收 {@code DOT_INSET} 度。半径直接用 {@code OUTER_CIRCLE_R} ——
     * 改任何一边的常量，小圆都会自动跟着走。
     */
    private static void drawDots(float cx, float cy, float offset) {
        HubDraw.setDepth(OUTER_CIRCLE_Z);
        float rOut = DOT_DIAMETER * 0.5f;
        float rIn = rOut - DOT_STROKE;
        float fromEnd = BIG_SPAN * 0.5f - DOT_INSET;
        // 右弧（中心 0°）的上下端 + 左弧（中心 180°）的镜像位置，共 4 个
        dot(cx, cy, -fromEnd + offset, rOut, rIn);
        dot(cx, cy, fromEnd + offset, rOut, rIn);
        dot(cx, cy, 180f - fromEnd + offset, rOut, rIn);
        dot(cx, cy, 180f + fromEnd + offset, rOut, rIn);
    }

    private static void dot(float cx, float cy, float deg, float rOut, float rIn) {
        // 圆心严格落在外层圆上：极坐标半径 = OUTER_CIRCLE_R
        double a = Math.toRadians(deg);
        float x = cx + (float) Math.cos(a) * OUTER_CIRCLE_R;
        float y = cy + (float) Math.sin(a) * OUTER_CIRCLE_R;
        HubDraw.ring(x, y, rOut, rIn, DOT_COLOR, 32);
    }

    /**
     * 地图中心的金色信标。
     *
     * <p>四个顶点各带 z：底边压在界面平面上（z=0）、顶边抬到 {@link #BEACON_Z}，
     * 于是它"立"在圆盘中心；颜色上底边实、顶边全透明，做出光柱往上消散的感觉。
     */
    private static void drawBeacon(float cx, float cy) {
        // 柱面：左右各半条带，横向"边缘暗 → 中线亮"，纵向由下往上渐隐 —— 看上去就是个圆管。
        float x0 = cx - BEACON_R;
        float x1 = cx + BEACON_R;
        HubDraw.quadZGradient(x0, cy, 0f, BEACON_EDGE, cx, cy, 0f, BEACON_MID,
            cx, cy, BEACON_Z, BEACON_TOP, x0, cy, BEACON_Z, BEACON_TOP);
        HubDraw.quadZGradient(cx, cy, 0f, BEACON_MID, x1, cy, 0f, BEACON_EDGE,
            x1, cy, BEACON_Z, BEACON_TOP, cx, cy, BEACON_Z, BEACON_TOP);

        // 中段环：俯视是"缺两个口的圆"，平躺在这个高度上；
        // 摆动量直接取 sweepOffset()（和地图上那几段扫掠弧、倒三角、大环共用同一个相位/幅度），
        // 所以整张界面的动态是同步的 —— ±10°、余弦、20 秒一个来回。
        HubDraw.setDepth(BEACON_Z * BEACON_RING_AT);
        float spin = sweepOffset();
        float half = BEACON_RING_GAP * 0.5f;
        HubDraw.arc(cx, cy, BEACON_RING_R, BEACON_RING_R - BEACON_RING_W, 90f + half + spin, 270f - half + spin,
            BEACON_RING_COLOR, 64);
        HubDraw.arc(cx, cy, BEACON_RING_R, BEACON_RING_R - BEACON_RING_W, 270f + half + spin, 450f - half + spin,
            BEACON_RING_COLOR, 64);
        HubDraw.setDepth(0f);
    }

    /** 一段空心大弧：外沿 + 内沿两条 2px 弧，两端加径向封口，中间留空。 */
    private static void drawBigArc(float cx, float cy, float rOut, float rIn, float from, float to) {
        HubDraw.arc(cx, cy, rOut, rOut - BIG_STROKE, from, to, BIG_COLOR, TESS);
        HubDraw.arc(cx, cy, rIn + BIG_STROKE, rIn, from, to, BIG_COLOR, TESS);
        bigCap(cx, cy, rOut, rIn, from);
        bigCap(cx, cy, rOut, rIn, to);
    }

    /** 大弧端头的径向封口（从内沿到外沿的一条 2px 线）。 */
    private static void bigCap(float cx, float cy, float rOut, float rIn, float deg) {
        double a = Math.toRadians(deg);
        float cos = (float) Math.cos(a);
        float sin = (float) Math.sin(a);
        HubDraw.line(cx + cos * rIn, cy + sin * rIn, cx + cos * rOut, cy + sin * rOut, BIG_COLOR, BIG_STROKE);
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
    private static void drawSweeps(float cx, float cy, float offset) {
        HubDraw.setDepth(SWEEP_Z);
        float half = SWEEP_SPAN * 0.5f;
        float rOut = SWEEP_OUTER;
        float rIn = SWEEP_OUTER - SWEEP_THICKNESS;
        HubDraw.arc(cx, cy, rOut, rIn, 180f - half + offset, 180f + half + offset, SWEEP_COLOR, TESS);
        HubDraw.arc(cx, cy, rOut, rIn, 0f - half + offset, 0f + half + offset, SWEEP_COLOR, TESS);
    }

    /**
     * 当前摆动量（度）。t=0 在上端极值，一个周期 10 秒。
     *
     * <p>扫掠弧和倒三角共用同一个值，所以两者**同步**摆动。
     */
    private static float sweepOffset() {
        long now = System.nanoTime() / 1_000_000L;
        float phase = (now % SWEEP_PERIOD_MS) / (float) SWEEP_PERIOD_MS;
        return (float) Math.cos(phase * Math.PI * 2.0) * SWEEP_AMPLITUDE;
    }

    /**
     * 6 个"立起来"的倒三角（60° 一个），挂在 {@code TRI_RADIUS} 上，随扫掠弧同步摆动。
     *
     * <p>几何：底边两个角抬到 {@code z = TRI_RAISE_Z}，下方尖角压在 {@code z = 0}，
     * 所以它垂直于界面平面立着，屏幕上是"上面两个角、下面一个尖"的倒三角。
     */
    private static void drawTriangles(float cx, float cy, float offset) {
        HubDraw.setDepth(SWEEP_Z);
        float half = TRI_SIDE * 0.5f;
        for (int i = 0; i < TRI_COUNT; i++) {
            double rad = Math.toRadians(TRI_START + i * TRI_STEP + offset);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            float ax = cx + cos * TRI_RADIUS;
            float ay = cy + sin * TRI_RADIUS;
            // 底边沿圆周切线 → 三角形的正面（法线）指着圆心；
            // 随着摆动角变化，切向也跟着转，所以它会一直"扭头"对着中心
            drawStandingTriangle(ax, ay, -sin, cos, half);
        }
    }

    /**
     * 一个立着的空心倒三角。
     *
     * <p>画法：<b>外三角 3 点 + 内三角 3 点</b>，围成 3 个四边形。这样拐角天然斜接 ——
     * 不会像"三条独立粗线"那样在角上留缺口或互相压盖。
     *
     * <p>所有长度都在<b>屏幕像素</b>空间里算：竖直方向用 {@code z * PX_PER_Z} 当量。
     * 绝不能把像素直接当 z 用 —— z 会再乘 {@code depthGain × sin(tilt)} = 9，
     * 5px 的厚度会被放大成 45px（之前那个"糊成一坨"就是这个原因）。
     */
    private static void drawStandingTriangle(float ax, float ay, float bx, float by, float half) {
        // (u, v) = (沿底边方向的偏移, z 的屏幕像素当量)：两轴同尺度，几何才是屏幕上看到的样子
        float[] l = {-half, TRI_RAISE_Z * PX_PER_Z};
        float[] r = {half, TRI_RAISE_Z * PX_PER_Z};
        float[] t = {0f, 0f};
        float cu = (l[0] + r[0] + t[0]) / 3f;
        float cv = (l[1] + r[1] + t[1]) / 3f;
        // 等边三角形：顶点到重心 = 2 × 内切圆半径；向内侵蚀 d 时，
        // 每个顶点沿角平分线朝重心移动 2d，内三角就整体内缩 d。
        // 顶点到重心的距离（等边：边长/√3）；边厚过大时内三角会翻面，这里夹一下
        float toCentroid = (float) (TRI_SIDE / Math.sqrt(3.0));
        float inside = Math.min(TRI_EDGE * 2f, toCentroid * 0.85f);
        float[] li = inset(l, cu, cv, inside);
        float[] ri = inset(r, cu, cv, inside);
        float[] ti = inset(t, cu, cv, inside);
        triQuad(l, r, ri, li, ax, ay, bx, by);
        triQuad(r, t, ti, ri, ax, ay, bx, by);
        triQuad(t, l, li, ti, ax, ay, bx, by);
    }

    /** 把点 p 沿 (cu,cv) 方向移动 dist（屏幕像素当量）。 */
    private static float[] inset(float[] p, float cu, float cv, float dist) {
        float dx = cu - p[0];
        float dy = cv - p[1];
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1.0e-4f) {
            return new float[] {p[0], p[1]};
        }
        float k = dist / len;
        return new float[] {p[0] + dx * k, p[1] + dy * k};
    }

    /** 外点 a→b 与对应内点 b'→a' 围成的四边形：(u,v) 换算回 (x, z) 后提交。 */
    private static void triQuad(float[] a, float[] b, float[] bIn, float[] aIn, float ox, float oy, float bx, float by) {
        HubDraw.quadZ(
            ox + bx * a[0], oy + by * a[0], a[1] / PX_PER_Z,
            ox + bx * b[0], oy + by * b[0], b[1] / PX_PER_Z,
            ox + bx * bIn[0], oy + by * bIn[0], bIn[1] / PX_PER_Z,
            ox + bx * aIn[0], oy + by * aIn[0], aIn[1] / PX_PER_Z,
            TRI_COLOR);
    }

    /**
     * 四个立着的"+"准星：中间留空 {@link #SIGHT_GAP}，四条臂各 {@link #SIGHT_ARM} 长、{@link #SIGHT_WIDTH} 粗。
     *
     * <p><b>为什么是"立着"的</b>：整块牌子躺在 <b>x-z 平面</b>里（法线朝 ±y），也就是<b>正面朝南</b>、
     * 垂直于界面平面。左右臂的长度沿 x、粗细沿 z；上下臂的长度沿 z、粗细沿 x ——
     * z 投影到屏幕就是竖直方向，所以看起来是一个正方的"+"，而且四个都一样（不随角度旋转）。
     *
     * <p>臂长按<b>屏幕像素</b>给：z 与像素的换算取自当前的倾角/层深（{@link #pxPerZ()}），
     * 所以改配置里的 tilt / depthGain 时，准星仍然是方的。
     */
    private static void drawSights() {
        HubDraw.setDepth(SIGHT_Z);
        float ppz = pxPerZ();
        float half = SIGHT_WIDTH * 0.5f;
        float in = SIGHT_GAP * 0.5f;
        float out = in + SIGHT_ARM;
        for (float deg : SIGHT_ANGLES) {
            double rad = Math.toRadians(deg);
            float px = HubLayout.RING_CX + (float) Math.cos(rad) * SIGHT_RADIUS;
            float py = HubLayout.RING_CY + (float) Math.sin(rad) * SIGHT_RADIUS;
            // 左右臂：长度沿 x，粗细沿 z —— 和上下臂处在同一个 x-z 平面里（正面对着南）
            float halfZ = half / ppz;
            HubDraw.quadZ(px + in, py, SIGHT_Z - halfZ, px + out, py, SIGHT_Z - halfZ,
                px + out, py, SIGHT_Z + halfZ, px + in, py, SIGHT_Z + halfZ, SIGHT_COLOR);
            HubDraw.quadZ(px - out, py, SIGHT_Z - halfZ, px - in, py, SIGHT_Z - halfZ,
                px - in, py, SIGHT_Z + halfZ, px - out, py, SIGHT_Z + halfZ, SIGHT_COLOR);
            // 上下臂：长度沿 z（投影后即屏幕竖直），粗细沿 x
            float zIn = in / ppz;
            float zOut = out / ppz;
            HubDraw.quadZ(px - half, py, SIGHT_Z + zIn, px + half, py, SIGHT_Z + zIn,
                px + half, py, SIGHT_Z + zOut, px - half, py, SIGHT_Z + zOut, SIGHT_COLOR);
            HubDraw.quadZ(px - half, py, SIGHT_Z - zOut, px + half, py, SIGHT_Z - zOut,
                px + half, py, SIGHT_Z - zIn, px - half, py, SIGHT_Z - zIn, SIGHT_COLOR);
        }
    }

    /** 1 单位 z 在屏幕上竖直移动多少像素。按当前 tilt / depthGain 现算（{@link #PX_PER_Z} 是旧值）。 */
    private static float pxPerZ() {
        float k = HubGlBatch.DEPTH_GAIN * (float) Math.sin(HubGlBatch.TILT);
        return k < 0.5f ? 0.5f : k;
    }

    /** 左弧：3 段等长 + 等分空隙。{@code color} 让本体和投影共用这一段绘制代码。 */
    private static void drawLeft(float cx, float cy, float rOut, float rIn, int color) {
        float gapTotal = SPAN * LEFT_GAP_TOTAL;
        float seg = (SPAN - gapTotal) / LEFT_SEGMENTS;
        float gap = gapTotal / (LEFT_SEGMENTS - 1);
        float a = LEFT_START;
        for (int i = 0; i < LEFT_SEGMENTS; i++) {
            HubDraw.arc(cx, cy, rOut, rIn, a, a + seg, color, TESS);
            a += seg + (i < LEFT_SEGMENTS - 1 ? gap : 0f);
        }
    }

    /** 右弧：上段 43% / 空隙 5% / 下段 52%。 */
    private static void drawRight(float cx, float cy, float rOut, float rIn, int color) {
        float top = SPAN * RIGHT_TOP_RATIO;
        float gap = SPAN * RIGHT_GAP_RATIO;
        HubDraw.arc(cx, cy, rOut, rIn, RIGHT_START, RIGHT_START + top, color, TESS);
        HubDraw.arc(cx, cy, rOut, rIn, RIGHT_START + top + gap, RIGHT_START + SPAN, color, TESS);
    }
}
