package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.spec.BottomBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.util.StatCollector;

/**
 * 底部：玩家卡、电源键、MOD 名、状态行。
 *
 * <p>位置与尺寸来自 {@link BottomBarSpec}；面板外观来自 {@link HubTheme}。
 * 环形主按钮不在这里（见 {@link HubArcButtons}）。
 */
public final class HubBottomBar {

    // 玩家卡内部排版
    private static final float AVATAR_X = 20f;
    private static final float AVATAR_Y = 12f;
    private static final float AVATAR_ICON = 40f;
    private static final float NAME_DX = 130f;
    private static final float NAME_DY = 14f;
    private static final float LEVEL_DX = 132f;
    private static final float LEVEL_DY = 44f;
    private static final float LEVEL_LABEL_DX = 200f;
    private static final float LEVEL_LABEL_DY = 46f;
    private static final float XP_DX = 130f;
    private static final float XP_DY = 88f;
    private static final float XP_W = 300f;
    private static final float XP_H = 6f;
    private static final float UID_DY = 98f;

    // 电源键图标
    private static final float POWER_ARC_R = 13f;
    private static final float POWER_ARC_INNER = 10.5f;
    private static final float POWER_BAR_W = 5f;
    private static final float POWER_BAR_H = 12f;
    private static final float POWER_BAR_DY = -15f;

    // 状态行
    private static final float STATUS_PAD = 16f;
    private static final float STATUS_PAD_Y = 8f;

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

    /**
     * 左下角两个部件的整体下移量：<b>半个玩家卡高度</b>。
     *
     * <p>画和命中检测都用它，保证点到的地方就是看到的地方。
     */
    private float bottomLeftDrop() {
        return spec.playerH * 0.5f;
    }

    /** 电源键（退出存档）是否命中。 */
    public boolean hitPower(float x, float y) {
        float y0 = HubLayout.POWER_Y + bottomLeftDrop();
        return x >= HubLayout.POWER_X && x <= HubLayout.POWER_X + HubLayout.POWER_W && y >= y0
            && y <= y0 + HubLayout.POWER_H;
    }

    private void drawPlayerCard(Minecraft mc) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float x = spec.playerX + HubLayout.SHIFT_X;
        float top = HubLayout.BOTTOM_BAR_Y + spec.playerTopGap + bottomLeftDrop();

        HubDraw.roundRect(x, top, spec.playerW, spec.playerH, HubTheme.PANEL_RADIUS, HubTheme.PANEL_DARK);
        HubDraw.roundRectRing(x, top, spec.playerW, spec.playerH, HubTheme.PANEL_RADIUS, HubTheme.PANEL_RING_W,
            HubTheme.ACCENT);

        // 头像框：暂无立绘，红框 + 星形占位
        float ax = x + AVATAR_X;
        float ay = top + AVATAR_Y;
        HubDraw.roundRect(ax, ay, spec.avatarSize, spec.avatarSize, HubTheme.PANEL_RADIUS, HubTheme.AVATAR_BG);
        HubDraw.roundRectRing(ax, ay, spec.avatarSize, spec.avatarSize, HubTheme.PANEL_RADIUS, HubTheme.PANEL_RING_W,
            HubTheme.POWER_RED);
        HubIcons.draw("star", ax + spec.avatarSize * 0.5f, ay + spec.avatarSize * 0.5f, AVATAR_ICON,
            HubTheme.POWER_RED);

        if (mc.thePlayer == null) {
            return;
        }
        HubText.text(mc.thePlayer.getCommandSenderName(), x + NAME_DX, top + NAME_DY, HubTheme.FONT_TITLE,
            HubTheme.TEXT);
        HubText.text(String.valueOf(mc.thePlayer.experienceLevel), x + LEVEL_DX, top + LEVEL_DY,
            HubTheme.FONT_NUMBER, HubTheme.ACCENT);
        HubText.text(StatCollector.translateToLocal("EOHB_Hub_Level"), x + LEVEL_LABEL_DX, top + LEVEL_LABEL_DY,
            HubTheme.FONT_SMALL, HubTheme.TEXT_DIM);

        float xp = Math.min(1f, mc.thePlayer.experience);
        HubDraw.rect(x + XP_DX, top + XP_DY, XP_W, XP_H, HubTheme.LINE_SOFT);
        HubDraw.rect(x + XP_DX, top + XP_DY, XP_W * xp, XP_H, HubTheme.ACCENT);

        HubText.text("UID: " + uid(mc), x + XP_DX, top + UID_DY, HubTheme.FONT_SMALL, HubTheme.TEXT_DIM);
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
        float y = HubLayout.POWER_Y + bottomLeftDrop();
        float w = HubLayout.POWER_W;
        float h = HubLayout.POWER_H;
        boolean hovered = hitPower(mx, my);

        HubDraw.roundRect(x, y, w, h, HubTheme.PANEL_RADIUS, hovered ? HubTheme.POWER_RED : HubTheme.POWER_BG);
        HubDraw.roundRectRing(x, y, w, h, HubTheme.PANEL_RADIUS, HubTheme.PANEL_RING_W,
            hovered ? HubTheme.WHITE : HubTheme.POWER_RED);

        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        int ink = hovered ? HubTheme.WHITE : HubTheme.POWER_RED;
        HubDraw.arc(cx, cy + 1f, POWER_ARC_R, POWER_ARC_INNER, -60f, 240f, ink, 48);
        HubDraw.rect(cx - POWER_BAR_W * 0.5f, cy + POWER_BAR_DY, POWER_BAR_W, POWER_BAR_H, ink);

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
        HubText.text(line, x + STATUS_PAD, spec.statusY + STATUS_PAD_Y, HubTheme.FONT_BODY, HubTheme.TEXT);
    }

    /** MOD 名：整个地图底部的正中、两个黄按钮下方。 */
    private void drawLogo() {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float cx = HubLayout.RING_CX;
        HubText.textCentered("EYE OF HARMONY", cx, spec.logoY, spec.logoSize, HubTheme.TEXT);
        HubText.textCentered("BUFFER", cx, spec.logoY + 26f, spec.logoSubSize, HubTheme.TEXT_DIM);
    }
}
