package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.spec.BottomBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.util.StatCollector;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;

/**
 * 底部：玩家卡、电源键、MOD 名、状态行。
 *
 * <p>位置与尺寸来自 {@link BottomBarSpec}；环形主按钮不在这里（见 {@link HubArcButtons}）。
 */
public final class HubBottomBar {

    private final BottomBarSpec spec;

    public HubBottomBar(BottomBarSpec spec) {
        this.spec = spec;
    }

    public void draw(Minecraft mc, float mx, float my, String biome, String height, String humidity) {
        drawPlayerCard(mc);
        drawPowerButton(mx, my);
        drawStatusLine(biome, height, humidity);
        drawLogo();
    }

    /** 电源键（退出存档）是否命中。 */
    public boolean hitPower(float x, float y) {
        return x >= HubLayout.POWER_X && x <= HubLayout.POWER_X + HubLayout.POWER_W && y >= HubLayout.POWER_Y
            && y <= HubLayout.POWER_Y + HubLayout.POWER_H;
    }

    private void drawPlayerCard(Minecraft mc) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float x = spec.playerX + HubLayout.SHIFT_X;
        float top = HubLayout.BOTTOM_BAR_Y + spec.playerTopGap;

        HubDraw.roundRect(x, top, spec.playerW, spec.playerH, 6f, HubTheme.PANEL_DARK);
        HubDraw.roundRectRing(x, top, spec.playerW, spec.playerH, 6f, 2f, HubTheme.ACCENT);

        // 头像框：暂无立绘，用红框 + 星形占位
        float ax = x + 20f;
        float ay = top + 12f;
        HubDraw.roundRect(ax, ay, spec.avatarSize, spec.avatarSize, 6f, 0xB3401410);
        HubDraw.roundRectRing(ax, ay, spec.avatarSize, spec.avatarSize, 6f, 2f, HubTheme.POWER_RED);
        HubIcons.draw("star", ax + spec.avatarSize * 0.5f, ay + spec.avatarSize * 0.5f, 40f, HubTheme.POWER_RED);

        if (mc.thePlayer == null) {
            return;
        }
        HubText.text(mc.thePlayer.getCommandSenderName(), x + 130f, top + 14f, HubTheme.FONT_TITLE, HubTheme.TEXT);
        HubText.text(String.valueOf(mc.thePlayer.experienceLevel), x + 132f, top + 44f, HubTheme.FONT_NUMBER,
            HubTheme.ACCENT);
        HubText.text(StatCollector.translateToLocal("EOHB_Hub_Level"), x + 200f, top + 46f, HubTheme.FONT_SMALL,
            HubTheme.TEXT_DIM);

        float barX = x + 130f;
        float barY = top + 88f;
        float barW = 300f;
        HubDraw.rect(barX, barY, barW, 6f, HubTheme.LINE_SOFT);
        HubDraw.rect(barX, barY, barW * Math.min(1f, mc.thePlayer.experience), 6f, HubTheme.ACCENT);

        HubText.text("UID: " + uid(mc), x + 130f, top + 98f, HubTheme.FONT_SMALL, HubTheme.TEXT_DIM);
    }

    /** 原版没有数字 UID，用 UUID 前 12 位大写代替。 */
    private static String uid(Minecraft mc) {
        if (mc.thePlayer == null) {
            return "----";
        }
        String s = mc.thePlayer.getUniqueID().toString().replace("-", "");
        return s.substring(0, Math.min(12, s.length())).toUpperCase();
    }

    private void drawPowerButton(float mx, float my) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float x = HubLayout.POWER_X;
        float y = HubLayout.POWER_Y;
        float w = HubLayout.POWER_W;
        float h = HubLayout.POWER_H;
        boolean hovered = hitPower(mx, my);

        HubDraw.roundRect(x, y, w, h, 6f, hovered ? HubTheme.POWER_RED : HubTheme.POWER_BG);
        HubDraw.roundRectRing(x, y, w, h, 6f, 2f, hovered ? 0xFFFFFFFF : HubTheme.POWER_RED);

        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        int ink = hovered ? 0xFFFFFFFF : HubTheme.POWER_RED;
        HubDraw.arc(cx, cy + 1f, 13f, 10.5f, -60f, 240f, ink, 48);
        HubDraw.rect(cx - 2.5f, cy - 15f, 5f, 12f, ink);

        if (hovered) {
            HubText.text(StatCollector.translateToLocal("EOHB_Hub_QuitSave"), x + w + 12f,
                cy - HubTheme.FONT_BODY * 0.5f, HubTheme.FONT_BODY, HubTheme.POWER_RED);
        }
    }

    private void drawStatusLine(String biome, String height, String humidity) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float x = spec.statusX + HubLayout.SHIFT_X;
        HubDraw.rect(x, spec.statusY, spec.statusW, spec.statusH, HubTheme.PANEL_DARK);
        String line = biome + "   " + height + "   " + StatCollector.translateToLocal("EOHB_Hub_Humidity") + " "
            + humidity;
        HubText.text(line, x + 16f, spec.statusY + 8f, HubTheme.FONT_BODY, HubTheme.TEXT);
    }

    /** MOD 名：整个地图底部的正中、两个黄按钮下方。 */
    private void drawLogo() {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float cx = HubLayout.RING_CX;
        HubText.textCentered("EYE OF HARMONY", cx, spec.logoY, spec.logoSize, HubTheme.TEXT);
        HubText.textCentered("BUFFER", cx, spec.logoY + 26f, spec.logoSubSize, HubTheme.TEXT_DIM);
    }
}
