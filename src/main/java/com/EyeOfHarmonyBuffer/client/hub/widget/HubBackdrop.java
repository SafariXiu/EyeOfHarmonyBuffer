package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 全屏背景网格。
 *
 * <p>只在开启"背景压暗"时才画：不压暗时世界透过界面可见，白线叠在真实画面上会像噪点。
 *
 * <p><b>地图周围曾经有一圈装饰</b>（环带、黄弧、白弧、内描边），2026-12-13 全部删除。
 * 原因是它们属于"飘在盘外的装饰"：在 30° 斜视下，深度 z 会被投影成屏幕位移
 * （z=2 即 18 像素），只要和地图不在同一平面就一定对不齐；而盘外没有底色衬托，
 * 半透明环带又会被世界穿透，看起来像"偏移的画错了"。
 *
 * <p>以后要重新设计地图外圈，请遵守两条：
 * <ol>
 *   <li>必须画在 {@link HubTheme#Z_MAP_PLANE} 上（和圆盘同平面），厚度用固定 XY 偏移表达；</li>
 *   <li>盘外的元素要自带底色，否则会和背后的世界混在一起。</li>
 * </ol>
 */
public final class HubBackdrop {

    private HubBackdrop() {}

    private static final float GRID_STEP = 64f;

    /** 背景网格。 */
    public static void drawGrid() {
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
}
