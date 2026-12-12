package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubEntry;
import com.EyeOfHarmonyBuffer.client.hub.anim.HubTween;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubShape;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.draw.QuadShape;
import com.EyeOfHarmonyBuffer.client.hub.draw.RoundRectShape;
import com.EyeOfHarmonyBuffer.client.hub.spec.CardSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 一张卡片。
 *
 * <p><b>左右两列是同一套构造</b>，区别只在"形状"这一层：
 * 右列是 {@link RoundRectShape}（圆角正方形），左列是 {@link QuadShape}
 * （右边缘贴着地图弧的四边形）。面板、侧面、空隙、描边全部由形状派生出来，
 * 不再逐层手写坐标。
 *
 * <p>侧面画在<b>更深一层</b>，描边与面板同层 —— 描边是面板的装饰，跟面板一起走，
 * 所以空隙处处相等；侧面靠深度差产生"厚度"。
 */
public final class HubCard {

    private final HubEntry entry;
    private final boolean big;
    private final CardSpec spec;
    private final HubTween hover = new HubTween(0f);

    public HubCard(HubEntry entry, boolean big, CardSpec spec) {
        this.entry = entry;
        this.big = big;
        this.spec = spec;
    }

    public HubEntry entry() {
        return entry;
    }

    public boolean big() {
        return big;
    }

    public void update(boolean hovered) {
        hover.to(hovered ? 1f : 0f, 140);
    }

    public boolean contains(float px, float py, float x, float y, float w, float h) {
        return px >= x && px <= x + w && py >= y && py <= y + h;
    }

    // ==================== 右侧：圆角正方形 ====================

    public void drawSquare(float x, float y, float w, float h) {
        drawSquare(x, y, w, h, 1f, true);
    }

    public void drawSquare(float x, float y, float w, float h, float alphaMul) {
        drawSquare(x, y, w, h, alphaMul, true);
    }

    /**
     * @param withText 是否绘制图标与文字。几何会被着色器蒙版裁掉，但文字走 FontRenderer、
     *                 不受蒙版影响，所以必须在调用方按"是否落在蒙版内"过滤。
     */
    public void drawSquare(float x, float y, float w, float h, float alphaMul, boolean withText) {
        if (alphaMul <= 0.01f) {
            return;
        }
        HubShape face = new RoundRectShape(x, y, w, h, spec.radius);
        paint(face, alphaMul, HubTheme.Z_SLOT_PLATE, HubTheme.Z_SLOT_FRONT);

        float cx = x + w * 0.5f;
        HubIcons.draw(entry.iconId, cx, y + h * spec.iconYRatio, w * spec.iconRatio, HubTheme.CARD_INK);
        if (withText) {
            HubText.textCentered(entry.label(), cx, y + h * spec.labelYRatio, HubTheme.FONT_BODY, HubTheme.CARD_INK);
        }
    }

    // ==================== 左侧：贴弧四边形 ====================

    public void drawHugged(float xL, float yTop, float yBot, float xRTop, float xRBot) {
        HubShape face = new QuadShape(xL, yTop, yBot, xRTop, xRBot);
        paint(face, 1f, HubTheme.Z_PANEL, HubTheme.Z_LEFT_FRONT);

        float cx = (xL + (xRTop + xRBot) * 0.5f) * 0.5f;
        float h = yBot - yTop;
        HubIcons.draw(entry.iconId, cx, yTop + h * spec.iconYRatio, spec.huggedIconSize, HubTheme.CARD_INK);
        HubText.textCentered(entry.label(), cx, yTop + h * spec.labelYRatio, HubTheme.FONT_TITLE, HubTheme.CARD_INK);
    }

    // ==================== 统一的构造 ====================

    /**
     * 一张卡片 = <b>两颗同样的按钮</b>叠在一起。
     *
     * <p>灰板不是"面板的影子"，它是一颗完整的按钮 —— 同样有形状、空隙、描边、填充，
     * 只是画在更深一层、并整体平移。所以两层的构造代码完全是同一个 {@link #shell}。
     */
    private void paint(HubShape face, float alphaMul, float zSide, float zFace) {
        float t = hover.get();
        int side = withAlpha(blend(HubTheme.CARD_PLATE, HubTheme.CARD_PLATE_HOVER, t), alphaMul);
        int front = withAlpha(blend(HubTheme.CARD_FRONT, HubTheme.CARD_FRONT_HOVER, t), alphaMul);
        int ring = withAlpha(blend(HubTheme.CARD_RING, HubTheme.ACCENT, t), alphaMul);

        // 下层：同样的构造，更深一层、整体平移
        HubDraw.setZ(zSide);
        shell(face.grow(spec.sideExpand)
            .translate(spec.sideDx, spec.sideDy), side, ring, alphaMul);

        // 上层
        HubDraw.setZ(zFace);
        shell(face, front, ring, alphaMul);
    }

    /**
     * 一颗按钮的完整构造：<b>外描边 → 填充 → 贴边细边</b>。
     *
     * <p>描边中线在形状外扩 {@code ringGap + 厚度/2} 处，所以它与形状之间正好空出 ringGap。
     */
    private void shell(HubShape shape, int fillColor, int ringColor, float alphaMul) {
        shape.ring(spec.ringGap + spec.ringThickness * 0.5f, spec.ringThickness, ringColor);
        shape.fill(fillColor);
        shape.ring(spec.borderWidth * 0.5f, spec.borderWidth, withAlpha(HubTheme.CARD_BORDER, alphaMul));
    }

    /** 缩放整体透明度（保留色相）。 */
    public static int withAlpha(int color, float mul) {
        int a = clamp255((int) ((color >>> 24 & 0xFF) * mul));
        return a << 24 | (color & 0x00FFFFFF);
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    public static int blend(int a, int b, float t) {
        if (t <= 0f) {
            return a;
        }
        if (t >= 1f) {
            return b;
        }
        int aa = (int) ((a >>> 24 & 0xFF) + ((b >>> 24 & 0xFF) - (a >>> 24 & 0xFF)) * t);
        int ar = (int) ((a >> 16 & 0xFF) + ((b >> 16 & 0xFF) - (a >> 16 & 0xFF)) * t);
        int ag = (int) ((a >> 8 & 0xFF) + ((b >> 8 & 0xFF) - (a >> 8 & 0xFF)) * t);
        int ab = (int) ((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        return (aa & 0xFF) << 24 | (ar & 0xFF) << 16 | (ag & 0xFF) << 8 | (ab & 0xFF);
    }
}
