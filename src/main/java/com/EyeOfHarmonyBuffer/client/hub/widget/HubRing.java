package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 背景网格 + 中央主环。
 *
 * <p>主环按图层表分两层：黄弧在下（z=2）、白弧在上（z=4）——
 * 黄弧是"装饰刻度"，白弧是"边界"，后者压在前者之上。
 */
public final class HubRing {

    private HubRing() {}

    private static final float GRID_STEP = 64f;

    /** 背景网格。只在开启"背景压暗"时画，否则白线叠在真实画面上会像噪点。 */
    public static void drawBackdropGrid() {
        if (HubConfig.backdropPercent <= 0) {
            return;
        }
        for (float x = 0f; x <= HubLayout.DESIGN_W; x += GRID_STEP) {
            HubDraw.line(x, 0f, x, HubLayout.DESIGN_H, HubTheme.GRID, 1f);
        }
        for (float y = 0f; y <= HubLayout.DESIGN_H; y += GRID_STEP) {
            HubDraw.line(0f, y, HubLayout.DESIGN_W, y, HubTheme.GRID, 1f);
        }
    }

    /** 中央主环。 */
    public static void draw() {
        float cx = HubLayout.RING_CX;
        float cy = HubLayout.RING_CY;
        float r = HubLayout.RING_R;
        float band = HubLayout.RING_BAND;

        HubDraw.setZ(HubTheme.Z_ARC_YELLOW);
        HubDraw.ring(cx, cy, r + band, r, HubTheme.RING_DIM, 160);
        HubDraw.arc(cx, cy, r + band, r + band - 2f, 20f, 70f, HubTheme.ACCENT, 60);

        HubDraw.setZ(HubTheme.Z_ARC_WHITE);
        HubDraw.arc(cx, cy, r + band, r + band - 3f, 200f, 340f, HubTheme.RING_BRIGHT, 120);
        HubDraw.arc(cx, cy, r - 2f, r - 4f, 0f, 360f, HubTheme.RING_DIM, 160);
    }
}
