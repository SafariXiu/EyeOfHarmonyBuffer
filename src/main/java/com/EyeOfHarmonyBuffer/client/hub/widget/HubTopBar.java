package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.spec.TopBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.util.StatCollector;

/**
 * 顶部栏：三个圆形图标键、两种货币、体力条、新闻卡、关闭键。
 *
 * <p>位置与尺寸来自 {@link TopBarSpec}；面板外观（圆角、描边宽度）来自 {@link HubTheme}。
 * 左锚定的元素跟 {@link HubLayout#SHIFT_X} 一起平移，右锚定的直接贴右边缘。
 */
public final class HubTopBar {

    // 图标键上的告警点
    private static final float NOTIFY_DX = 20f;
    private static final float NOTIFY_DY = -16f;
    private static final float NOTIFY_R = 5.5f;

    // 货币 / 体力：图标与文字的偏移
    private static final float PILL_ICON_DX = 22f;
    private static final float PILL_ICON_DY = 20f;
    private static final float PILL_ICON_SIZE = 26f;
    private static final float PILL_TEXT_DX = 46f;
    private static final float PILL_TEXT_DY = 10f;
    private static final float STAMINA_TEXT_DX = 44f;
    private static final float STAMINA_BAR_DX = 108f;
    private static final float STAMINA_BAR_TRAIL = 148f;
    private static final float STAMINA_BAR_DY = 16f;
    private static final float STAMINA_BAR_H = 8f;
    private static final int STAMINA_SEGMENTS = 10;

    // 新闻卡的内部排版
    private static final float NEWS_TAG_X = 14f;
    private static final float NEWS_TAG_Y = -6f;
    private static final float NEWS_TAG_W = 132f;
    private static final float NEWS_TAG_H = 18f;
    private static final float NEWS_TAG_TEXT_X = 22f;
    private static final float NEWS_TAG_TEXT_Y = -3f;
    private static final float NEWS_TAG_FONT = 13f;
    private static final float NEWS_LINE_X = 18f;
    private static final float NEWS_LINE_Y0 = 30f;
    private static final float NEWS_LINE_STEP = 16f;
    private static final float NEWS_LINE_W = 150f;
    private static final float NEWS_LINE_SHRINK = 26f;
    private static final float NEWS_LINE_H = 6f;
    private static final float NEWS_ART_X = 206f;
    private static final float NEWS_ART_Y = 22f;
    private static final float NEWS_ART_W = 156f;
    private static final float NEWS_ART_H = 72f;
    private static final float NEWS_ART_ICON_X = 284f;
    private static final float NEWS_ART_ICON_Y = 58f;
    private static final float NEWS_ART_ICON_SIZE = 34f;

    // 关闭键的叉
    private static final float CLOSE_CROSS = 6f;
    private static final float CLOSE_CROSS_W = 2f;

    private final TopBarSpec spec;

    public HubTopBar(TopBarSpec spec) {
        this.spec = spec;
    }

    public void draw(float mx, float my, float introT) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        HubDraw.rect(0f, 0f, HubLayout.DESIGN_W, 2f, HubTheme.LINE_SOFT);

        float sx = HubLayout.SHIFT_X;
        for (int i = 0; i < 3; i++) {
            String icon = i == 0 ? "gear" : (i == 1 ? "mail" : "warning");
            iconButton(spec.iconX0 + sx + i * spec.iconStep, spec.iconY, icon, i == 2, mx, my);
        }

        currencyPill(spec.curX0 + sx, spec.curY, HubTheme.ACCENT, "----", mx, my);
        currencyPill(spec.curX1 + sx, spec.curY, HubTheme.DANGER, "----", mx, my);
        staminaPill(spec.staX + sx, spec.staY, spec.staW, spec.staRatio);
        // 白弧 → 新闻卡的排线：画在卡片之前，卡片会把它伸进去的线头压掉
        HubNewsLink.draw(introT);
        drawNewsCard(HubLayout.DESIGN_W - spec.newsRight);
        drawCloseButton(mx, my);
    }

    /** 关闭键（右上角 X）是否命中。 */
    public boolean hitClose(float x, float y) {
        return (x - HubLayout.CLOSE_CX) * (x - HubLayout.CLOSE_CX)
            + (y - HubLayout.CLOSE_CY) * (y - HubLayout.CLOSE_CY) <= HubLayout.CLOSE_R * HubLayout.CLOSE_R;
    }

    private void iconButton(float cx, float cy, String iconId, boolean notify, float mx, float my) {
        boolean hovered = (mx - cx) * (mx - cx) + (my - cy) * (my - cy) <= spec.iconHit * spec.iconHit;
        HubDraw.ring(cx, cy, spec.iconRing, spec.iconRingInner, hovered ? HubTheme.ACCENT : HubTheme.LINE_SOFT, 30);
        HubIcons.draw(iconId, cx, cy, spec.iconGlyph, hovered ? HubTheme.ACCENT : HubTheme.TEXT);
        if (notify) {
            HubDraw.circle(cx + NOTIFY_DX, cy + NOTIFY_DY, NOTIFY_R, HubTheme.DANGER, 12);
            HubDraw.ring(cx + NOTIFY_DX, cy + NOTIFY_DY, NOTIFY_R, NOTIFY_R - 1f, HubTheme.WHITE_10, 12);
        }
    }

    /** 货币：完全透明，只有图标 + 数值（加号属于"充值"入口，我们没有该系统）。 */
    private void currencyPill(float x, float y, int accent, String value, float mx, float my) {
        boolean hovered = mx >= x && mx <= x + spec.curW && my >= y && my <= y + spec.curH;
        HubIcons.draw("hex", x + PILL_ICON_DX, y + PILL_ICON_DY, PILL_ICON_SIZE, accent);
        HubText.text(value, x + PILL_TEXT_DX, y + PILL_TEXT_DY, HubTheme.FONT_BODY,
            hovered ? HubTheme.WHITE : HubTheme.TEXT);
    }

    private void staminaPill(float x, float y, float w, float ratio) {
        HubDraw.rect(x, y, w, spec.curH, HubTheme.PANEL_DARK);
        HubDraw.rectOutline(x, y, w, spec.curH, HubTheme.LINE_SOFT, 1.2f);
        HubIcons.draw("bolt", x + PILL_ICON_DX, y + PILL_ICON_DY, 22f, HubTheme.ACCENT);
        HubText.text("--/--", x + STAMINA_TEXT_DX, y + PILL_TEXT_DY, HubTheme.FONT_BODY, HubTheme.TEXT);

        float step = (w - STAMINA_BAR_TRAIL) / STAMINA_SEGMENTS;
        for (int i = 0; i < STAMINA_SEGMENTS; i++) {
            boolean on = (i / (float) STAMINA_SEGMENTS) < ratio;
            HubDraw.rect(x + STAMINA_BAR_DX + i * step, y + STAMINA_BAR_DY, step - 2f, STAMINA_BAR_H,
                on ? HubTheme.ACCENT : HubTheme.LINE_SOFT);
        }
    }

    private void drawNewsCard(float x) {
        // 降到 Z_NEWS：顶栏其余元素仍在 Z_PANEL，白弧排线的末端要落在卡片这个平面上才接得上
        HubDraw.setZ(HubTheme.Z_NEWS);
        float y = spec.newsY;
        HubDraw.roundRect(x, y, spec.newsW, spec.newsH, HubTheme.PANEL_RADIUS, HubTheme.PANEL_DARK);
        HubDraw.roundRectRing(x, y, spec.newsW, spec.newsH, HubTheme.PANEL_RADIUS, HubTheme.PANEL_RING_W,
            HubTheme.ACCENT);

        HubDraw.rect(x + NEWS_TAG_X, y + NEWS_TAG_Y, NEWS_TAG_W, NEWS_TAG_H, HubTheme.POWER_RED);
        HubText.text(StatCollector.translateToLocal("EOHB_Hub_News"), x + NEWS_TAG_TEXT_X, y + NEWS_TAG_TEXT_Y,
            NEWS_TAG_FONT, HubTheme.WHITE);

        // 三条占位文字（长度递减）
        for (int i = 0; i < 3; i++) {
            HubDraw.rect(x + NEWS_LINE_X, y + NEWS_LINE_Y0 + i * NEWS_LINE_STEP, NEWS_LINE_W - i * NEWS_LINE_SHRINK,
                NEWS_LINE_H, HubTheme.LINE_SOFT);
        }
        HubDraw.rect(x + NEWS_ART_X, y + NEWS_ART_Y, NEWS_ART_W, NEWS_ART_H, HubTheme.WHITE_13);
        HubDraw.rectOutline(x + NEWS_ART_X, y + NEWS_ART_Y, NEWS_ART_W, NEWS_ART_H, HubTheme.LINE_SOFT, 1f);
        HubIcons.draw("hex", x + NEWS_ART_ICON_X, y + NEWS_ART_ICON_Y, NEWS_ART_ICON_SIZE, HubTheme.LINE_SOFT);
        HubDraw.setZ(HubTheme.Z_PANEL);
    }

    private void drawCloseButton(float mx, float my) {
        float cx = HubLayout.CLOSE_CX;
        float cy = HubLayout.CLOSE_CY;
        float r = HubLayout.CLOSE_R;
        boolean hovered = hitClose(mx, my);
        HubDraw.ring(cx, cy, r, r - 2f, hovered ? HubTheme.ACCENT : HubTheme.LINE_SOFT, 32);
        int ink = hovered ? HubTheme.ACCENT : HubTheme.TEXT_DIM;
        HubDraw.line(cx - CLOSE_CROSS, cy - CLOSE_CROSS, cx + CLOSE_CROSS, cy + CLOSE_CROSS, ink, CLOSE_CROSS_W);
        HubDraw.line(cx - CLOSE_CROSS, cy + CLOSE_CROSS, cx + CLOSE_CROSS, cy - CLOSE_CROSS, ink, CLOSE_CROSS_W);
    }
}
