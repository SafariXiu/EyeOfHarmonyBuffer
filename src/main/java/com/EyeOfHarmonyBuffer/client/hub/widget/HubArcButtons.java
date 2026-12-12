package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.spec.ArcButtonSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.util.StatCollector;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;

/**
 * 底部两个环形主按钮（工业计划 / 工业简报）。
 *
 * <p>几何与尺寸全部来自 {@link ArcButtonSpec}；本类只负责"按规格画"。
 * 圆心与地图<b>共圆心</b>（{@link HubLayout#RING_CX}），且随画布宽度自适应，
 * 所以每次都实时读取，不能缓存成常量。
 *
 * <p>分层（与右侧卡片同款）：灰色底板（低两个图层）→ 半透明橄榄金 →
 * 斜切实心亮金 → 绕底板的黄色描边。
 */
public final class HubArcButtons {

    private final ArcButtonSpec spec;

    public HubArcButtons(ArcButtonSpec spec) {
        this.spec = spec;
    }

    private float mid() {
        return (spec.a0 + spec.a1) * 0.5f;
    }

    /** 中间缺口换算成角度（按环带中径）。 */
    private float gapDeg() {
        return (float) Math.toDegrees(spec.gapPx / ((spec.rOut + spec.rIn) * 0.5f));
    }

    public void draw(float dx, float dy) {
        float edge = gapDeg() * 0.5f;
        // 角度顺时针增长：左半段在 90°~126°，右半段在 54°~90°
        drawOne(mid() + edge, spec.a1, "network", "EOHB_Hub_Plan", dx, dy);
        drawOne(spec.a0, mid() - edge, "chart", "EOHB_Hub_Report", dx, dy);
    }

    private boolean hit(float x, float y, float a0, float a1) {
        float cx = HubLayout.RING_CX;
        float cy = HubLayout.RING_CY;
        float dx = x - cx;
        float dy = y - cy;
        float r = (float) Math.sqrt(dx * dx + dy * dy);
        if (r < spec.rIn || r > spec.rOut) {
            return false;
        }
        float ang = (float) Math.toDegrees(Math.atan2(dy, dx));
        if (ang < 0f) {
            ang += 360f;
        }
        return ang >= a0 && ang <= a1;
    }

    private void drawOne(float a0, float a1, String iconId, String labelKey, float dx, float dy) {
        boolean hovered = hit(dx, dy, a0, a1);
        float cx = HubLayout.RING_CX;
        float cy = HubLayout.RING_CY;

        float midAng = (float) Math.toRadians((a0 + a1) * 0.5f);
        float rMid = (spec.rOut + spec.rIn) * 0.5f;
        float tx = cx + (float) Math.cos(midAng) * rMid;
        float ty = cy + (float) Math.sin(midAng) * rMid;

        // 1) 灰色底板（低两个图层，透视下才真的"托在下面"）
        HubDraw.setZ(HubTheme.Z_BOTTOM_BTN - 2f);
        HubDraw.arc(cx, cy, spec.rOut + spec.plateExpand, spec.rIn - spec.plateExpand, a0, a1, HubTheme.CARD_PLATE,
            96);

        // 2) 上层半透明橄榄金
        HubDraw.setZ(HubTheme.Z_BOTTOM_BTN);
        HubDraw.arc(cx, cy, spec.rOut, spec.rIn, a0, a1, hovered ? HubTheme.BTN_SOFT_HOVER : HubTheme.BTN_SOFT, 96);

        // 3) 下沿实心亮金：半平面蒙版切斜线
        HubGlBatch.setLineMask(spec.cutSlope, 1f, tx, ty + spec.cutBelow);
        HubDraw.arc(cx, cy, spec.rOut, spec.rIn, a0, a1, hovered ? HubTheme.BTN_SOLID_HOVER : HubTheme.BTN_SOLID, 96);
        HubGlBatch.clearLineMask();

        // 4) 绕灰色底板的黄色描边
        outline(a0, a1, spec.outlineGap, spec.outlineWidth, hovered ? HubTheme.ACCENT_BRIGHT : HubTheme.ACCENT);

        HubIcons.draw(iconId, tx - 92f, ty, 44f, 0xFFFFFFFF);
        HubText.textCentered(StatCollector.translateToLocal(labelKey), tx + 34f, ty - HubTheme.FONT_TITLE * 0.5f,
            HubTheme.FONT_TITLE, 0xFFFFFFFF);
    }

    /** 扇形环带描边：内外两条弧 + 两端径向封口。 */
    private void outline(float a0, float a1, float gap, float thickness, int argb) {
        float cx = HubLayout.RING_CX;
        float cy = HubLayout.RING_CY;
        float rOut = spec.rOut + spec.plateExpand + gap;
        float rIn = spec.rIn - spec.plateExpand - gap;
        HubDraw.arc(cx, cy, rOut + thickness * 0.5f, rOut - thickness * 0.5f, a0, a1, argb, 96);
        HubDraw.arc(cx, cy, rIn + thickness * 0.5f, rIn - thickness * 0.5f, a0, a1, argb, 96);
        for (float a : new float[] { a0, a1 }) {
            double rad = Math.toRadians(a);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            HubDraw.line(cx + cos * rIn, cy + sin * rIn, cx + cos * rOut, cy + sin * rOut, argb, thickness);
        }
    }
}
