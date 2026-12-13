package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.draw.ArcButtonShape;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubShape;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.spec.ArcButtonSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubDepth;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubMaterial;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.util.StatCollector;

/**
 * 底部两颗环形主按钮。
 *
 * <p>构造与卡片完全一致 —— 都是「形状 + 空隙 + 描边 + 填充」，只是形状不同
 * （{@link ArcButtonShape} 对比卡片的 {@code RoundRectShape} / {@code RoundedQuadShape}）。
 *
 * <p>每颗按钮由<b>两层</b>组成：灰色侧面（更深、外扩并下移）与本体，
 * 两层各自是一颗完整的按钮（都有自己的描边）。
 */
public final class HubArcButtons {

    private final ArcButtonSpec spec;

    public HubArcButtons(ArcButtonSpec spec) {
        this.spec = spec;
    }

    public void draw(float dx, float dy) {
        drawOne(true, "network", "EOHB_Hub_Plan", dx, dy);
        drawOne(false, "chart", "EOHB_Hub_Report", dx, dy);
    }

    private ArcButtonShape shape(boolean left) {
        return new ArcButtonShape(left, spec.rOut, spec.startDeg, spec.gapPx, spec.dipStart, spec.dipDepth);
    }

    /** 一颗完整按钮：描边（悬空 gap）→ 填充。 */
    private void shell(HubShape s, int fill, int ringColor, float gap) {
        s.ring(gap + spec.outlineWidth * 0.5f, spec.outlineWidth, ringColor);
        s.fill(fill);
    }

    private void drawOne(boolean left, String iconId, String labelKey, float dx, float dy) {
        ArcButtonShape face = shape(left);
        boolean hovered = face.contains(dx, dy);
        int accent = hovered ? HubTheme.ACCENT_BRIGHT : HubTheme.ACCENT;

        // 1) 灰色侧面：更深一层、外扩 + 下移，同样是一颗完整按钮
        HubDraw.setDepth(HubDepth.BOTTOM_BTN - 2f);
        shell(face.grow(spec.sideExpand).translate(0f, spec.sideDy), HubTheme.CARD_PLATE, HubTheme.ACCENT,
            spec.sideOutlineGap);

        // 2) 本体：先半透明铺满（带材质网格），再把下沿实心覆盖上去（纯净，不加材质）。
        HubDraw.setDepth(HubDepth.BOTTOM_BTN);
        face.fill(hovered ? HubTheme.BTN_SOFT_HOVER : HubTheme.BTN_SOFT, HubMaterial.GRID);

        float top = face.topAtSplit();
        float bot = face.botAtSplit();
        float cutY = bot - (bot - top) * spec.solidRatio - spec.solidOffset;
        // 实心部分：等高线材质（和左列大卡同一种），盖在半透明段之上
        HubDraw.setLineMask(0f, 1f, 0f, cutY);
        face.fill(hovered ? HubTheme.BTN_SOLID_HOVER : HubTheme.BTN_SOLID, HubMaterial.CONTOUR);
        HubDraw.clearLineMask();

        face.ring(spec.outlineGap + spec.outlineWidth * 0.5f, spec.outlineWidth, accent);

        // 3) 内容：图标永远在远端、文字靠中缝，整组居中
        float[] at = face.at(spec.contentAnchor);
        float ty = (at[1] + at[2]) * 0.5f;
        String label = StatCollector.translateToLocal(labelKey);
        float textW = HubText.textWidth(label, spec.textSize);
        float total = spec.iconSize + spec.contentGap + textW;
        float startX = at[0] - total * 0.5f;

        if (left) {
            HubIcons.draw(iconId, startX + spec.iconSize * 0.5f, ty, spec.iconSize, HubTheme.WHITE);
            HubText.text(label, startX + spec.iconSize + spec.contentGap, ty - spec.textSize * 0.5f, spec.textSize,
                HubTheme.WHITE);
        } else {
            HubText.text(label, startX, ty - spec.textSize * 0.5f, spec.textSize, HubTheme.WHITE);
            HubIcons.draw(iconId, startX + textW + spec.contentGap + spec.iconSize * 0.5f, ty, spec.iconSize,
                HubTheme.WHITE);
        }
    }
}
