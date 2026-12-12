package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.spec.TopBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.util.StatCollector;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;

/**
 * 顶部栏：三个圆形图标键、两种货币、体力条、新闻卡、关闭键。
 *
 * <p>位置与尺寸全部来自 {@link TopBarSpec}。左锚定的元素跟 {@link HubLayout#SHIFT_X}
 * 一起平移（超宽屏时整块内容居中），右锚定的两个直接贴右边缘。
 */
public final class HubTopBar {

    private final TopBarSpec spec;

    public HubTopBar(TopBarSpec spec) {
        this.spec = spec;
    }

    public void draw(float mx, float my) {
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
            HubDraw.circle(cx + 20f, cy - 16f, 5.5f, HubTheme.DANGER, 12);
            HubDraw.ring(cx + 20f, cy - 16f, 5.5f, 4.5f, 0x40FFFFFF, 12);
        }
    }

    /** 货币：完全透明，只有图标 + 数值（加号属于"充值"入口，我们没有该系统）。 */
    private void currencyPill(float x, float y, int accent, String value, float mx, float my) {
        boolean hovered = mx >= x && mx <= x + spec.curW && my >= y && my <= y + spec.curH;
        HubIcons.draw("hex", x + 22f, y + 20f, 26f, accent);
        HubText.text(value, x + 46f, y + 10f, HubTheme.FONT_BODY, hovered ? 0xFFFFFFFF : HubTheme.TEXT);
    }

    private void staminaPill(float x, float y, float w, float ratio) {
        HubDraw.rect(x, y, w, spec.curH, HubTheme.PANEL_DARK);
        HubDraw.rectOutline(x, y, w, spec.curH, HubTheme.LINE_SOFT, 1.2f);
        HubIcons.draw("bolt", x + 22f, y + 20f, 22f, HubTheme.ACCENT);
        HubText.text("--/--", x + 44f, y + 10f, HubTheme.FONT_BODY, HubTheme.TEXT);
        float bx = x + 108f;
        float bw = w - 148f;
        for (int i = 0; i < 10; i++) {
            boolean on = (i / 10f) < ratio;
            HubDraw.rect(bx + i * (bw / 10f), y + 16f, bw / 10f - 2f, 8f, on ? HubTheme.ACCENT : HubTheme.LINE_SOFT);
        }
    }

    private void drawNewsCard(float x) {
        float y = spec.newsY;
        HubDraw.roundRect(x, y, spec.newsW, spec.newsH, 6f, HubTheme.PANEL_DARK);
        HubDraw.roundRectRing(x, y, spec.newsW, spec.newsH, 6f, 2f, HubTheme.ACCENT);

        HubDraw.rect(x + 14f, y - 6f, 132f, 18f, HubTheme.POWER_RED);
        HubText.text(StatCollector.translateToLocal("EOHB_Hub_News"), x + 22f, y - 3f, 13f, 0xFFFFFFFF);

        for (int i = 0; i < 3; i++) {
            HubDraw.rect(x + 18f, y + 30f + i * 16f, 150f - i * 26f, 6f, HubTheme.LINE_SOFT);
        }
        HubDraw.rect(x + 206f, y + 22f, 156f, 72f, 0x22FFFFFF);
        HubDraw.rectOutline(x + 206f, y + 22f, 156f, 72f, HubTheme.LINE_SOFT, 1f);
        HubIcons.draw("hex", x + 284f, y + 58f, 34f, HubTheme.LINE_SOFT);
    }

    private void drawCloseButton(float mx, float my) {
        float cx = HubLayout.CLOSE_CX;
        float cy = HubLayout.CLOSE_CY;
        float r = HubLayout.CLOSE_R;
        boolean hovered = hitClose(mx, my);
        HubDraw.ring(cx, cy, r, r - 2f, hovered ? HubTheme.ACCENT : HubTheme.LINE_SOFT, 32);
        float k = 6f;
        HubDraw.line(cx - k, cy - k, cx + k, cy + k, hovered ? HubTheme.ACCENT : HubTheme.TEXT_DIM, 2f);
        HubDraw.line(cx - k, cy + k, cx + k, cy - k, hovered ? HubTheme.ACCENT : HubTheme.TEXT_DIM, 2f);
    }
}
