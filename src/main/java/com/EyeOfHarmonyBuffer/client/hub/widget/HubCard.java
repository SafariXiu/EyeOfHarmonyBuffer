package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubEntry;
import com.EyeOfHarmonyBuffer.client.hub.anim.HubTween;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 一张卡片。两种形态，对应参考图里左右两侧完全不同的几何：
 *
 * <ul>
 *   <li><b>右侧小格</b>：正方形 + 圆角（{@link #drawSquare}），圆角由片元着色器的 SDF 算，带抗锯齿</li>
 *   <li><b>左侧大卡</b>：四边形，右边缘贴着圆盘的弧（{@link #drawHugged}），
 *       越靠上下越往外扩，四张拼起来才像"围着圆"</li>
 * </ul>
 */
public final class HubCard {

    /** 右侧小格圆角半径（设计空间）。 */
    private static final float SQUARE_RADIUS = 12f;
    /** 外侧描边宽度。 */
    private static final float RING_THICKNESS = 4f;

    private final HubEntry entry;
    private final boolean big;
    private final HubTween hover = new HubTween(0f);

    public HubCard(HubEntry entry, boolean big) {
        this.entry = entry;
        this.big = big;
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

    /**
     * 参考图的卡片是<b>两层</b>：
     * <ol>
     *   <li>底层一块不透明的灰板（没有图标）</li>
     *   <li>上层一块白色半透明板，图标与文字画在它上面</li>
     * </ol>
     * 另外整体外面还有一圈「距本体 3px、1px 宽」的圆角描边。
     */
    public void drawSquare(float x, float y, float w, float h) {
        drawSquare(x, y, w, h, 1f, true);
    }

    /**
     * @param withText 是否绘制图标与文字。
     *                 几何会被着色器蒙版裁掉，但文字走 FontRenderer、不受蒙版影响，
     *                 所以必须在调用方按"是否落在蒙版内"过滤，否则会飘在蒙版外面。
     */
    public void drawSquare(float x, float y, float w, float h, float alphaMul, boolean withText) {
        drawSquareBody(x, y, w, h, alphaMul, withText);
    }

    public void drawSquare(float x, float y, float w, float h, float alphaMul) {
        drawSquare(x, y, w, h, alphaMul, true);
    }

    private void drawSquareBody(float x, float y, float w, float h, float alphaMul, boolean withText) {
        if (alphaMul <= 0.01f) {
            return;
        }
        float t = hover.get();
        int plate = withAlpha(blend(HubTheme.CARD_PLATE, HubTheme.CARD_PLATE_HOVER, t), alphaMul);
        int front = withAlpha(blend(HubTheme.CARD_FRONT, HubTheme.CARD_FRONT_HOVER, t), alphaMul);
        int ring = withAlpha(blend(HubTheme.CARD_RING, HubTheme.ACCENT, t), alphaMul);

        HubDraw.setZ(HubTheme.Z_SLOT_PLATE);
        // 描边：距本体 7px、宽 4px（1px 在缩放后经常不足一个像素，等于看不见）
        HubDraw.roundRectRing(x - 7f, y - 7f, w + 14f, h + 14f, SQUARE_RADIUS + 7f, RING_THICKNESS, ring);
        // 底层灰板（比本体略大一点，形成"叠了一层"的厚度）
        HubDraw.roundRect(x - 1.5f, y - 1.5f, w + 3f, h + 3f, SQUARE_RADIUS + 1.5f, plate);

        HubDraw.setZ(HubTheme.Z_SLOT_FRONT);
        HubDraw.roundRect(x, y, w, h, SQUARE_RADIUS, front);

        float cx = x + w * 0.5f;
        HubIcons.draw(entry.iconId, cx, y + h * 0.33f, w * 0.30f, HubTheme.CARD_INK);
        if (withText) {
            HubDraw.textCentered(entry.label(), cx, y + h * 0.62f, HubTheme.FONT_BODY, HubTheme.CARD_INK);
        }
    }

    // ==================== 左侧：贴弧四边形 ====================

    /**
     * @param xL 左边缘
     * @param yTop/yBot 上下边缘
     * @param xRTop/xRBot 右上角/右下角的 x（由圆方程给出，所以右边缘是一条贴着弧的弦）
     */
    public void drawHugged(float xL, float yTop, float yBot, float xRTop, float xRBot) {
        float t = hover.get();
        int plate = blend(HubTheme.CARD_PLATE, HubTheme.CARD_PLATE_HOVER, t);
        int front = blend(HubTheme.CARD_FRONT, HubTheme.CARD_FRONT_HOVER, t);

        // 底层灰板（外扩 2）→ 上层白板（内缩 3），同样的"两层叠放"观感
        HubDraw.setZ(HubTheme.Z_PANEL);
        HubDraw.quad(xL - 2f, yTop - 2f, xL - 2f, yBot + 2f, xRBot + 2f, yBot + 2f, xRTop + 2f, yTop - 2f, plate);
        HubDraw.setZ(HubTheme.Z_LEFT_FRONT);
        float i = 3f;
        HubDraw.quad(xL + i, yTop + i, xL + i, yBot - i, xRBot - i, yBot - i, xRTop - i, yTop + i, front);

        float cx = (xL + (xRTop + xRBot) * 0.5f) * 0.5f;
        float h = yBot - yTop;
        HubIcons.draw(entry.iconId, cx, yTop + h * 0.33f, 46f, HubTheme.CARD_INK);
        HubDraw.textCentered(entry.label(), cx, yTop + h * 0.62f, HubTheme.FONT_TITLE, HubTheme.CARD_INK);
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
