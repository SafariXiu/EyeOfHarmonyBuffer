package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.client.hub.HubEntry;
import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.anim.HubTween;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.spec.CardSpec;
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
    private final CardSpec spec;

    private float scroll;
    private float scrollVel;
    private float scrollAtPrevTick;

    private boolean dragArmed;
    private boolean dragged;
    private int pendingSlot = -1;
    private int dragAnchorY;
    private float dragAnchorScroll;

    public HubRightColumn(List<HubCard> cards, CardSpec spec) {
        this.cards = cards;
        this.spec = spec;
    }

    public float scroll() {
        return scroll;
    }

    // ==================== 度量 ====================

    public float viewportHeight() {
        float full = HubLayout.RIGHT_ROWS_VISIBLE * (HubLayout.SLOT_H + HubLayout.SLOT_GAP_Y)
            - HubLayout.SLOT_GAP_Y;
        float available = HubLayout.BOTTOM_BAR_Y - 34f - HubLayout.RIGHT_Y;
        return Math.min(full, Math.max(200f, available));
    }

    private float contentHeight() {
        int rows = (cards.size() + COLS - 1) / COLS;
        return rows * (HubLayout.SLOT_H + HubLayout.SLOT_GAP_Y) - HubLayout.SLOT_GAP_Y;
    }

    public float maxScroll() {
        return Math.max(0f, contentHeight() - viewportHeight());
    }

    private float viewX() {
        return HubLayout.slotRowX(HubLayout.RIGHT_Y + HubLayout.SLOT_H * 0.5f) - 12f;
    }

    private float viewY() {
        return HubLayout.RIGHT_Y - 8f;
    }

    private float viewW() {
        return 2f * HubLayout.SLOT_W + HubLayout.SLOT_GAP_X + 140f;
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
        scrollAtPrevTick = scroll;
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
            scroll += dir * 64f;
            clampScroll();
        }
    }

    /**
     * 每 tick 推进拖动 / 惯性。
     *
     * @param designPerGui 设计单位 / GUI 单位（用于把鼠标位移换算成滚动量）
     * @return 本次松开时判定为点击的入口；没有则返回 null
     */
    public HubEntry tick(int mouseGuiY, float designPerGui) {
        HubEntry clicked = null;

        if (dragArmed) {
            if (Mouse.isButtonDown(0)) {
                if (Math.abs(mouseGuiY - dragAnchorY) > DRAG_THRESHOLD) {
                    dragged = true;
                }
                scroll = dragAnchorScroll + (dragAnchorY - mouseGuiY) / Math.max(1.0e-4f, designPerGui);
                clampScroll();
            } else {
                dragArmed = false;
                if (!dragged && pendingSlot >= 0 && pendingSlot < cards.size()) {
                    clicked = cards.get(pendingSlot).entry();
                }
                pendingSlot = -1;
                if (HubConfig.scrollInertia) {
                    scrollVel = (scroll - scrollAtPrevTick) * 0.8f;
                    if (Math.abs(scrollVel) < 0.5f) {
                        scrollVel = 0f;
                    }
                }
            }
        }

        if (!dragArmed && scrollVel != 0f) {
            scroll += scrollVel;
            scrollVel *= 0.80f;
            clampScroll();
            if (Math.abs(scrollVel) < 0.05f) {
                scrollVel = 0f;
            }
        }
        scrollAtPrevTick = scroll;
        return clicked;
    }

    private void clampScroll() {
        float max = maxScroll();
        if (scroll < 0f) {
            scroll = 0f;
            scrollVel = 0f;
        } else if (scroll > max) {
            scroll = max;
            scrollVel = 0f;
        }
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

        HubGlBatch.setMask(vx, vy, vx + vw, vy + vh);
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
                float k = intro ? introStep(introT, row) : 1f;
                float ox = (1f - k) * 70f;
                card.update(hovered == idx);
                // 文字不受蒙版影响：只有卡片中心仍在视口内才画，否则会飘到蒙版外
                float mid = y + HubLayout.SLOT_H * 0.5f;
                boolean textIn = mid > vy && mid < vy + vh;
                card.drawSquare(slotX(col, y) + ox, y, HubLayout.SLOT_W, HubLayout.SLOT_H, 1f, textIn);
            }
        }
        HubGlBatch.clearMask();

        drawScrollBar();
    }

    private void drawScrollBar() {
        float max = maxScroll();
        if (max <= 0f) {
            return;
        }
        // 用"最靠右的那一行"（圆盘垂直中心处）定位，否则会压在下面的卡片上
        float trackX = HubLayout.slotRowX(HubLayout.RING_CY) + 2f * HubLayout.SLOT_W + HubLayout.SLOT_GAP_X + 30f;
        float trackY = HubLayout.RIGHT_Y;
        float trackH = viewportHeight();
        HubDraw.rect(trackX, trackY, 2f, trackH, HubTheme.LINE_SOFT);
        float thumbH = Math.max(24f, trackH * (viewportHeight() / contentHeight()));
        float thumbY = trackY + (trackH - thumbH) * (scroll / max);
        HubDraw.rect(trackX, thumbY, 2f, thumbH, HubTheme.ACCENT);
    }

    /** 逐行错位的入场进度。 */
    private static float introStep(float t, int index) {
        float local = (t - index * 0.07f) / 0.55f;
        if (local <= 0f) {
            return 0f;
        }
        if (local >= 1f) {
            return 1f;
        }
        return HubTween.easeOutCubic(local);
    }
}
