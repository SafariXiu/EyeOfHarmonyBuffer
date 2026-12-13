package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.client.hub.HubEntry;
import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import org.lwjgl.input.Mouse;

import java.util.List;

/**
 * 右侧滚动列：一条<b>贴着地图圆弧的轨道</b>，卡片沿轨道平移，进出视口由蒙版裁掉。
 *
 * <p>把滚动状态（位置/速度/拖动/候选格）全部收在这里，{@code HubScreen} 只负责
 * 把鼠标事件转发进来、把返回的"被点击的入口"拿去激活。
 *
 * <h3>两个容易写错的点</h3>
 * <ol>
 *   <li><b>x 必须按当前实际 y 实时求</b>：滚动是连续的，用行号算会让半行状态脱离轨道</li>
 *   <li><b>蒙版在片元着色器里按布局坐标裁</b>：{@code glScissor} 是屏幕空间的轴对齐矩形，
 *       对不上倾斜后的卡片</li>
 * </ol>
 */
public final class HubRightColumn {

    private static final int COLS = 2;
    /** 拖动超过这个像素差才算"拖"，否则视为点击。 */
    private static final float DRAG_THRESHOLD = 3f;

    private final List<HubCard> cards;

    /** 越界后最多能被拉出多远（设计像素）。 */
    private static final float OVERSCROLL_MAX = 288f;
    /** 回弹速度：每 tick 把剩余越界量收掉的比例（0.40 ≈ 0.5 秒内归位）。 */
    private static final float SPRING = 0.40f;
    /** 惯性衰减：每 tick 速度乘多少（0.80）。 */
    private static final float INERTIA_DECAY = 0.80f;
    /** 松手时"甩出"速度的上限（设计像素 / tick）。 */
    private static final float INERTIA_CAP = 80f;
    /**
     * 以上所有常量都是<b>每 tick（1/20 秒）</b>的语义。
     *
     * <p>连续量现在按真实帧间隔推进（见 {@link #advance}），换算方式：
     * {@code ticks = dt × 20}，然后对"每 tick 乘一个系数"的量取该系数的 {@code ticks} 次方。
     * 这样 20Hz 时代的手感一个字节都不用改。
     */
    private static final float TICKS_PER_SECOND = 20f;
    /** 单帧最多按这么多秒推进：卡顿或暂停回来之后不要一口气跳一大段。 */
    private static final float MAX_FRAME_SECONDS = 0.1f;

    /** 上一帧的时间戳（纳秒）；0 表示还没开始。 */
    private long lastAdvanceNanos;

    private float scroll;
    private float scrollVel;
    /** 拖动过程中每帧的位移，松手时当作"甩出"初速度。 */
    private float dragVel;

    private boolean dragArmed;
    private boolean dragged;
    private int pendingSlot = -1;
    private int dragAnchorY;
    private float dragAnchorScroll;

    /** 调试用：把右列蒙版画成红框（看范围时临时改 true）。 */
    private static final boolean DEBUG_MASK = false;

    public HubRightColumn(List<HubCard> cards) {
        this.cards = cards;
    }

    public float scroll() {
        return scroll;
    }

    // ==================== 度量 ====================

    /** 视口高度：由蒙版下边界反推（蒙版高度 = 视口高度 + 16）。 */
    public float viewportHeight() {
        float available = HubLayout.RIGHT_MASK_BOTTOM - (HubLayout.RIGHT_Y - 8f) - 16f;
        return Math.min(available, Math.max(200f, contentHeight()));
    }

    private float contentHeight() {
        int rows = (cards.size() + COLS - 1) / COLS;
        return rows * (HubLayout.SLOT_H + HubLayout.SLOT_GAP_Y) - HubLayout.SLOT_GAP_Y;
    }

    public float maxScroll() {
        return Math.max(0f, contentHeight() - viewportHeight());
    }

    /** 蒙版左侧留白：容下卡片外侧那圈悬空描边（空隙 7 + 线宽 4 = 11）还有富余。 */
    private static final float MASK_PAD_LEFT = 122f;
    /** 蒙版右侧留白：卡片最外侧描边之外再留一点，别正好切在描边上。 */
    private static final float MASK_PAD_RIGHT = 8f;
    /** 卡片外侧描边比面板多探出的距离（CardSpec.ringGap + ringThickness = 11）。 */
    private static final float RING_OUTSET = 11f;

    private float viewX() {
        // 以首行（贴弧上 x 最小的那一行）为基准，左边多留 72，让卡片左缘的描边不被切
        return HubLayout.slotRowX(HubLayout.RIGHT_Y + HubLayout.SLOT_H * 0.5f) - MASK_PAD_LEFT;
    }

    private float viewY() {
        return HubLayout.RIGHT_Y - 8f;
    }

    /**
     * 视口宽度。<b>右边界必须按"贴弧后最靠右的那一行"算</b>，不能写死"首行 + 固定宽"。
     *
     * <p>右列是贴弧排布的：行越靠近赤道（{@code y = RING_CY}），整行越往右推（最多 71px）。
     * 原来那 140 的余量只够首行 —— 跨赤道那行的第二列会顶出蒙版：
     * 卡片右沿被切 2~3px、外侧那圈悬空描边整条消失。
     */
    private float viewW() {
        float widestRight = HubLayout.slotRowX(HubLayout.RING_CY)
            + 2f * HubLayout.SLOT_W + HubLayout.SLOT_GAP_X + RING_OUTSET;
        return widestRight - viewX() + MASK_PAD_RIGHT;
    }

    private float viewH() {
        return viewportHeight() + 16f;
    }

    /** 某一行的左边界（按该行当前的实际 y）。 */
    private float rowX(float y) {
        return HubLayout.slotRowX(y + HubLayout.SLOT_H * 0.5f);
    }

    private float slotX(int col, float y) {
        return rowX(y) + col * (HubLayout.SLOT_W + HubLayout.SLOT_GAP_X);
    }

    public boolean inViewport(float dx, float dy) {
        float x0 = viewX();
        float y0 = viewY();
        return dx >= x0 && dx <= x0 + viewW() && dy >= y0 && dy <= y0 + viewH();
    }

    /** 命中的格子下标；没命中返回 -1。 */
    public int findSlot(float dx, float dy) {
        int rows = (cards.size() + COLS - 1) / COLS;
        for (int row = 0; row < rows; row++) {
            float y = HubLayout.slotY(row) - scroll;
            for (int col = 0; col < COLS; col++) {
                int idx = row * COLS + col;
                if (idx >= cards.size()) {
                    break;
                }
                if (cards.get(idx)
                    .contains(dx, dy, slotX(col, y), y, HubLayout.SLOT_W, HubLayout.SLOT_H)) {
                    return idx;
                }
            }
        }
        return -1;
    }

    // ==================== 交互 ====================

    /** 在视口内按下：记录拖动锚点与候选格。 */
    public void beginDrag(float dx, float dy, int mouseGuiY) {
        dragArmed = true;
        dragged = false;
        pendingSlot = findSlot(dx, dy);
        dragAnchorY = mouseGuiY;
        dragAnchorScroll = scroll;
        dragVel = 0f;
        scrollVel = 0f;
    }

    public void wheel(boolean up) {
        if (dragArmed) {
            return;
        }
        float dir = up ? -1f : 1f;
        if (HubConfig.scrollInertia) {
            scrollVel += dir * 30f;
        } else {
            scroll = rubber(scroll + dir * 64f);
        }
    }

    /**
     * 每 <b>tick</b>（20Hz）只处理<b>离散事件</b>：拖动结束、点击判定、甩出初速度。
     *
     * <p>连续量（拖动位置、惯性衰减、越界回弹）已经移到 {@link #advance}，按真实帧间隔推进。
     * 以前它们全在这里，于是 60fps 下滚动只有 20fps —— 拖动时内容一格一格地跳。
     *
     * @return 本次松开时判定为点击的入口；没有则返回 null
     */
    public HubEntry tick(int mouseGuiY) {
        HubEntry clicked = null;
        if (!dragArmed || Mouse.isButtonDown(0)) {
            return null;
        }
        // 松开：先确认"到底拖动过没有"，没拖动就当成点击
        if (Math.abs(mouseGuiY - dragAnchorY) > DRAG_THRESHOLD) {
            dragged = true;
        }
        dragArmed = false;
        if (!dragged && pendingSlot >= 0 && pendingSlot < cards.size()) {
            clicked = cards.get(pendingSlot).entry();
        }
        pendingSlot = -1;
        if (HubConfig.scrollInertia) {
            // 松手那一帧 scroll 已经被 advance() 更新到"鼠标所指的位置"，
            // 所以甩出速度必须用拖动过程中记下的最后一帧位移（并夹一下上限，避免猛甩）。
            float v = dragVel;
            scrollVel = v > INERTIA_CAP ? INERTIA_CAP : (v < -INERTIA_CAP ? -INERTIA_CAP : v);
            if (Math.abs(scrollVel) < 0.5f) {
                scrollVel = 0f;
            }
        }
        return clicked;
    }

    /**
     * 每<b>帧</b>推进连续量：拖动位置、惯性、越界回弹。
     *
     * <p>为什么必须按帧：这些量直接决定"这一帧画在哪"。跑在 20Hz 的 tick 里时，
     * 60fps 下每 3 帧才动一次，拖动/惯性就是 20fps 的。
     *
     * <p>换算方式：把帧间隔换成"多少个 tick"（{@code ticks = dt × 20}），
     * 那么"每 tick 乘 k"的量在一帧里就是乘 {@code k^ticks}；
     * 而"每 tick 加 v"的量在一帧里加 {@code v·(1 - k^ticks)/(1 - k)}。
     * 所以 20Hz 时代的常量与手感<b>完全没有变</b>。
     *
     * @param mouseGuiY    鼠标在 GUI 坐标下的 y（与 {@link #beginDrag} 用的是同一套坐标）
     * @param designPerGui 设计单位 / GUI 单位（把鼠标位移换算成滚动量）
     */
    public void advance(int mouseGuiY, float designPerGui) {
        long now = System.nanoTime();
        long prev = lastAdvanceNanos;
        lastAdvanceNanos = now;
        if (prev == 0L) {
            return;
        }
        float dt = (now - prev) / 1.0e9f;
        if (dt <= 0f) {
            return;
        }
        if (dt > MAX_FRAME_SECONDS) {
            dt = MAX_FRAME_SECONDS;
        }
        float ticks = dt * TICKS_PER_SECOND;

        if (dragArmed) {
            if (Math.abs(mouseGuiY - dragAnchorY) > DRAG_THRESHOLD) {
                dragged = true;
            }
            // 拖动是"按锚点求绝对位置"，本身与帧率无关；这里只是把它挪到每帧算一次
            float next = rubber(dragAnchorScroll + (dragAnchorY - mouseGuiY) / Math.max(1.0e-4f, designPerGui));
            // 记成"每 tick 的位移"，松手时甩出的力度才和原来一样
            dragVel = (next - scroll) / ticks * 0.8f;
            scroll = next;
            return;
        }

        if (scrollVel != 0f) {
            // 原来每 tick：scroll += v; v *= 0.80
            // 一帧 n 个 tick：位移 = v·(1 + 0.8 + … + 0.8^(n-1)) = v·(1 - 0.8^n) / 0.2
            float q = (float) Math.pow(INERTIA_DECAY, ticks);
            scroll = rubber(scroll + scrollVel * (1f - q) / (1f - INERTIA_DECAY));
            scrollVel *= q;
            if (Math.abs(scrollVel) < 0.05f) {
                scrollVel = 0f;
            }
        }

        // 越界回弹：原来每 tick 把 gap 乘 0.60，一帧 n 个 tick 就是 gap × 0.6^n
        float max = maxScroll();
        float target = scroll < 0f ? 0f : (scroll > max ? max : scroll);
        if (target != scroll) {
            float q = (float) Math.pow(1f - SPRING, ticks);
            scroll += (target - scroll) * (1f - q);
            if (Math.abs(target - scroll) < 0.3f) {
                scroll = target;
            }
        }
    }

    /**
     * 橡皮筋限制：界内原样返回；越界部分在 {@link #OVERSCROLL_MAX} 以内是<b>1:1</b>（拉起来很轻），
     * 超过之后才逐渐变硬并趋近上限，松手后由 {@link #SPRING} 弹回。
     */
    private float rubber(float v) {
        float max = maxScroll();
        if (v < 0f) {
            return -softBound(-v);
        }
        if (v > max) {
            return max + softBound(v - max);
        }
        return v;
    }

    private static float softBound(float over) {
        if (over <= OVERSCROLL_MAX) {
            return over;
        }
        float extra = over - OVERSCROLL_MAX;
        return OVERSCROLL_MAX + extra / (1f + extra / OVERSCROLL_MAX);
    }

    // ==================== 绘制 ====================

    /**
     * @param mx/my   Z_SLOT_FRONT 图层上的鼠标坐标
     * @param introT  开场进度 0~1（1 = 已完成）
     */
    public void draw(float mx, float my, float introT) {
        int rows = (cards.size() + COLS - 1) / COLS;
        boolean intro = introT < 1f;
        float vx = viewX();
        float vy = viewY();
        float vw = viewW();
        float vh = viewH();

        int hovered = -1;
        if (!intro && inViewport(mx, my)) {
            hovered = findSlot(mx, my);
        }

        HubDraw.setMask(vx, vy, vx + vw, vy + vh);
        // 文字用同一块矩形做逐像素裁剪（之前是"卡片露头才画"，所以会闪）
        HubText.setClip(vx, vy, vx + vw, vy + vh);
        for (int row = 0; row < rows; row++) {
            float y = HubLayout.slotY(row) - scroll;
            if (y > vy + vh || y + HubLayout.SLOT_H < vy) {
                continue;
            }
            for (int col = 0; col < COLS; col++) {
                int idx = row * COLS + col;
                if (idx >= cards.size()) {
                    break;
                }
                HubCard card = cards.get(idx);
                // 入场是"闪烁"：按行自身的 y 决定出现时机（用未滚动的 y，滚动不影响节奏）
                if (intro && introT < HubLayout.introDelayForY(HubLayout.slotY(row))) {
                    continue;
                }
                card.update(hovered == idx);
                // 文字交给裁剪矩形处理，卡片露出一角也照常绘制
                card.drawSquare(slotX(col, y), y, HubLayout.SLOT_W, HubLayout.SLOT_H, 1f, true);
            }
        }
        HubText.clearClip();
        HubDraw.clearMask();

        // 调试：把蒙版边界画成红框，方便目测调整
        if (DEBUG_MASK) {
            HubDraw.rectOutline(vx, vy, vw, vh, 0xFFFF2222, 2f);
        }

        // 蒙版上下边界外侧各 RULE_GAP 的装饰横线：先画投影（下移 RULE_SHADOW_DY），再画本体
        drawFadingRule(vy - RULE_GAP + RULE_SHADOW_DY, 0f, true, RULE_SHADOW_COLOR);
        drawFadingRule(vy + vh + RULE_GAP + RULE_SHADOW_DY, RULE_BOTTOM_SHIFT_X, false, RULE_SHADOW_COLOR);
        drawFadingRule(vy - RULE_GAP, 0f, true, HubTheme.CARD_FRONT);
        drawFadingRule(vy + vh + RULE_GAP, RULE_BOTTOM_SHIFT_X, false, HubTheme.CARD_FRONT);
    }

    /** 装饰横线离蒙版边界的外扩距离。 */
    private static final float RULE_GAP = 20f;
    /** 横线投影的下移量（设计像素）：比白弧的 ARC_SHADOW_DY 再远 3 个单位。 */
    private static final float RULE_SHADOW_DY = 6f;
    /** 横线投影颜色：半透明黑，和线的渐隐叠加（两端会更淡）。 */
    private static final int RULE_SHADOW_COLOR = 0x55000000;
    /** 底部横线单独的横向偏移（负数 = 左移），不影响顶部那条。 */
    private static final float RULE_BOTTOM_SHIFT_X = -50f;

    // ---- 横线中点上的"双人字"图标 ----
    /** 实心三角的宽、高（底边落在横线中线上）。 */
    private static final float ARROW_SOLID_W = 20f;
    private static final float ARROW_SOLID_H = 13f;
    /** 空心人字（无底边三角）的宽、高、笔画粗。 */
    private static final float ARROW_OPEN_W = 22f;
    private static final float ARROW_OPEN_H = 13f;
    private static final float ARROW_OPEN_STROKE = 4f;
    /** 实心三角与空心人字之间的间隙。 */
    private static final float ARROW_GAP = 5f;
    /** 横线最大总粗细。 */
    private static final float RULE_THICKNESS = 4f;
    /** 两端的不透明度（0~1）。 */
    private static final float RULE_END_ALPHA = 10f / 255f;
    /** 两端「渐入/渐出」占全长的比例：左 0~30%，右 80%~100%。 */
    private static final float RULE_IN = 0.30f;
    private static final float RULE_OUT = 0.80f;

    /** {@link #ruleAlpha} 的折点（含两端）：曲线上只有这三段是线性的。 */
    private static final float[] RULE_KNOTS = { 0f, RULE_IN, RULE_OUT, 1f };

    /**
     * 一条装饰横线：长度 = 蒙版宽的 90%、与蒙版居中；
     * 两端是<b>点</b>（粗细 0、不透明度 10/255），到 30%（左）/ 80%（右）恢复正常粗细与不透明度。
     */

    private void drawFadingRule(float cy, float shiftX, boolean up, int baseColor) {
        float vx = viewX();
        float vw = viewW();
        float len = vw * 0.9f;
        float x0 = vx + (vw - len) * 0.5f + shiftX;
        int baseAlpha = (baseColor >>> 24) & 255;
        float hw = RULE_THICKNESS * 0.5f;
        // 强度曲线是"三段线性"（渐入 / 满强度 / 渐出），所以三段梯度四边形就是<b>精确解</b>，
        // 不需要再切成 64 段去逼近：顶点色由硬件插值，粗细也逐顶点插值。
        for (int k = 0; k < RULE_KNOTS.length - 1; k++) {
            float t0 = RULE_KNOTS[k];
            float t1 = RULE_KNOTS[k + 1];
            float a0 = ruleAlpha(t0);
            float a1 = ruleAlpha(t1);
            int ca = Math.round(baseAlpha * a0) << 24 | (baseColor & 0x00FFFFFF);
            int cb = Math.round(baseAlpha * a1) << 24 | (baseColor & 0x00FFFFFF);
            if ((ca >>> 24) == 0 && (cb >>> 24) == 0) {
                continue;
            }
            // 粗细和不透明度用同一条曲线：两端收成点，中段满粗
            float ha = hw * a0;
            float hb = hw * a1;
            float xa = x0 + len * t0;
            float xb = x0 + len * t1;
            HubDraw.quadGradient(xa, cy - ha, ca, xa, cy + ha, ca, xb, cy + hb, cb, xb, cy - hb, cb);
        }

        // 中点上的双人字图标
        int iconColor = baseAlpha << 24 | (baseColor & 0x00FFFFFF);
        drawChevron(x0 + len * 0.5f, cy, up, iconColor);
    }

    /**
     * 横线中点的标记：一个<b>实心三角</b>（底边落在横线中线上，朝外指）+ 一个<b>空心人字</b>
     * （无底边三角）叠在更外侧。
     *
     * @param up true = 朝上（顶部那条线用），false = 朝下
     */
    private static void drawChevron(float cx, float cy, boolean up, int argb) {
        float dir = up ? -1f : 1f;                 // 朝上 = y 变小
        float sw = ARROW_SOLID_W * 0.5f;
        float ow = ARROW_OPEN_W * 0.5f;
        // 实心三角：底边在横线中线上，顶点朝外
        float baseY = cy;
        float apexY = cy + dir * ARROW_SOLID_H;
        if (up) {
            HubDraw.triangle(cx - sw, baseY, cx + sw, baseY, cx, apexY, argb);
        } else {
            HubDraw.triangle(cx - sw, baseY, cx, apexY, cx + sw, baseY, argb);
        }

        // 空心人字：顶点在实心三角外侧再隔一个间隙
        float oApexY = apexY + dir * ARROW_GAP;
        float oBaseY = oApexY - dir * ARROW_OPEN_H;
        stroke(cx, oApexY, cx - ow, oBaseY, ARROW_OPEN_STROKE, argb);
        stroke(cx, oApexY, cx + ow, oBaseY, ARROW_OPEN_STROKE, argb);
    }

    /** 一条粗线段（用四边形画，端点平头）。 */
    private static void stroke(float x0, float y0, float x1, float y1, float width, int argb) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float len = (float) Math.hypot(dx, dy);
        if (len < 1.0e-4f) {
            return;
        }
        float nx = -dy / len * width * 0.5f;
        float ny = dx / len * width * 0.5f;
        HubDraw.quad(x0 + nx, y0 + ny, x1 + nx, y1 + ny, x1 - nx, y1 - ny, x0 - nx, y0 - ny, argb);
    }

    /** 0 = 左端，1 = 右端。返回该处的强度（既当不透明度系数，也当粗细系数）。 */
    private static float ruleAlpha(float t) {
        float k;
        if (t < RULE_IN) {
            k = t / RULE_IN;
        } else if (t > RULE_OUT) {
            k = (1f - t) / (1f - RULE_OUT);
        } else {
            k = 1f;
        }
        return RULE_END_ALPHA + (1f - RULE_END_ALPHA) * Math.max(0f, Math.min(1f, k));
    }

}
