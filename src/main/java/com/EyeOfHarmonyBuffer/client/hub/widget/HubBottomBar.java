package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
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

    // 状态行（胶囊）
    //
    //  内部尺寸全部按 <b>胶囊高度</b> 的比例给：改 spec.statusH，字号/竖条/斜纹/按钮一起缩放，
    //  而且竖条高度 = 25% 高度、居中放置，永远不会顶出胶囊。
    /** 左侧竖条：宽（固定像素）/ 长度占高度的比例 / 距左边缘占高度的比例。 */
    private static final float STATUS_BAR_W = 6f;
    private static final float STATUS_BAR_H_RATIO = 0.5f;
    private static final float STATUS_BAR_INSET_RATIO = 0.20f;
    /** 群系/湿度字号、高度数值字号（都占高度的比例）。 */
    private static final float STATUS_FONT_RATIO = 0.28f;
    /** 群系左边的小树图标：边长相对字号的倍数（比字大一点）。 */
    private static final float STATUS_ICON_RATIO = 1.25f;
    private static final float STATUS_NUM_FONT_RATIO = 0.50f;
    /** 斜纹：间距占高度比例、线宽、颜色。 */
    private static final float STATUS_HATCH_PITCH_RATIO = 0.16f;
    /** 斜纹区高度占胶囊高度的比例（0.5 = 一半高，更纤瘦）。 */
    private static final float STATUS_HATCH_H_RATIO = 0.5f;
    private static final float STATUS_HATCH_W = 1.5f;
    private static final int STATUS_HATCH_COLOR = 0x30FFFFFF;
    /**
     * 右侧占位按钮：和胶囊右端的圆<b>同心</b>，半径内缩这个比例（占高度）。
     * 0.08 × 50 = 4px → 外面正好露出一圈胶囊本体。
     */
    private static final float STATUS_BTN_GAP_RATIO = 0.08f;
    /**
     * 斜纹区长度：占"框中线 → 按钮左侧"这段可用宽度的比例。
     * 0.5 = 一半；想更长/更短只改这一个数。
     */
    private static final float STATUS_HATCH_LEN_RATIO = 0.4f;

    private final BottomBarSpec spec;

    public HubBottomBar(BottomBarSpec spec) {
        this.spec = spec;
    }

    public void draw(Minecraft mc, float mx, float my, String biome, String height) {
        drawPlayerCard(mc);
        drawPowerButton(mx, my);
        drawStatusLine(biome, height);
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

    /**
     * 状态条：胶囊形深色底，从左到右 ——
     * 竖黄条 → 群系 + 湿度 → 斜纹条（延伸到框中线）→ 高度大字 → 占位信息按钮。
     */
    private void drawStatusLine(String biome, String height) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float x = spec.statusX + HubLayout.SHIFT_X;
        float y = spec.statusY;
        float w = spec.statusW;
        float h = spec.statusH;
        float radius = h * 0.5f;

        float barInset = h * STATUS_BAR_INSET_RATIO;
        float barH = h * STATUS_BAR_H_RATIO;
        float font = h * STATUS_FONT_RATIO;
        float numFont = h * STATUS_NUM_FONT_RATIO;
        // 右侧按钮与胶囊右端圆同心：半径 = 胶囊半高 − 一圈内缩
        float capR = h * 0.5f;
        float br = capR - h * STATUS_BTN_GAP_RATIO;
        float bx = x + w - capR;
        float by = y + h * 0.5f;

        // 胶囊底
        HubDraw.roundRect(x, y, w, h, radius, HubTheme.PANEL_DARK);
        // 左侧竖条（居中，长度随高度缩放，永远在胶囊内）
        HubDraw.rect(x + barInset, y + (h - barH) * 0.5f, STATUS_BAR_W, barH, HubTheme.ACCENT);

        // 内容区：从竖条右侧一直到按钮左侧，这一段按 STATUS_HATCH_LEN_RATIO 切给斜纹，
        // 剩下的宽度（1 − ratio）自动就是左侧文字区。
        float contentX = x + barInset + STATUS_BAR_W + h * 0.14f;
        // 小树图标（实心，比字体大一圈）
        float iconSize = font * STATUS_ICON_RATIO;
        HubIcons.draw("tree", contentX + iconSize * 0.5f, y + h * 0.5f, iconSize, HubTheme.TEXT);
        float textX = contentX + iconSize + h * 0.10f;
        float textY = y + (h - font) * 0.5f;
        float hatchR = bx - br - h * 0.12f;
        float span = Math.max(0f, hatchR - textX);
        float hatchLen = span * STATUS_HATCH_LEN_RATIO;
        float hatchX = hatchR - hatchLen;

        // 群系名：右边界跟着斜纹左沿走，斜纹一改，文字区自动变
        HubText.setClip(textX, y, hatchX - h * 0.08f, y + h);
        HubText.text(biome, textX, textY, font, HubTheme.TEXT);
        HubText.clearClip();

        // 斜纹条：高度占 STATUS_HATCH_H_RATIO，垂直居中
        float hatchH = h * STATUS_HATCH_H_RATIO;
        drawHatch(hatchX, y + (h - hatchH) * 0.5f, hatchLen, hatchH);

        // 高度大字：贴在斜纹区右端、按钮左边
        float numW = HubText.textWidth(height, numFont);
        HubText.text(height, hatchR - numW - h * 0.12f, y + (h - numFont) * 0.5f, numFont, HubTheme.WHITE);

        // 占位信息按钮（同心圆 + 一个 "i"）
        HubDraw.circle(bx, by, br, 0xFFDDDDDD, 20);
        HubDraw.rect(bx - br * 0.07f, by - br * 0.45f, br * 0.14f, br * 0.55f, 0xFF1A1A1A);
        HubDraw.rect(bx - br * 0.07f, by + br * 0.30f, br * 0.14f, br * 0.14f, 0xFF1A1A1A);
    }

    /** 45° 斜纹：在给定矩形里铺等距细斜线（超出部分由蒙版裁掉）。 */
    private static void drawHatch(float x, float y, float w, float h) {
        if (w <= 0f || h <= 0f) {
            return;
        }
        HubDraw.setMask(x, y, x + w, y + h);
        float pitch = Math.max(2f, h * STATUS_HATCH_PITCH_RATIO);
        for (float sx = x - h; sx < x + w; sx += pitch) {
            HubDraw.line(sx, y + h, sx + h, y, STATUS_HATCH_COLOR, STATUS_HATCH_W);
        }
        HubDraw.clearMask();
    }

    /** MOD 名：整个地图底部的正中、两个黄按钮下方。 */
    private void drawLogo() {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float cx = HubLayout.RING_CX;
        HubText.textCentered("EYE OF HARMONY", cx, spec.logoY, spec.logoSize, HubTheme.TEXT);
        HubText.textCentered("BUFFER", cx, spec.logoY + 26f, spec.logoSubSize, HubTheme.TEXT_DIM);
    }
}
