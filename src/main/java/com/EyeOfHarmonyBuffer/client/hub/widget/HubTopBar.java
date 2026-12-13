package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.HubBalanceState;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.spec.TopBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.util.StatCollector;

/**
 * 顶部栏：三个圆形图标键、两种货币、体力条、新闻卡、关闭键。
 *
 * <p>位置与尺寸来自 {@link TopBarSpec}；面板外观（圆角、描边宽度）来自 {@link HubTheme}。
 * 左锚定的元素跟 {@link HubLayout#SHIFT_X} 一起平移，右锚定的直接贴右边缘。
 */
public final class HubTopBar {

    // 图标键上的告警点
    /** 图标下方的灰板条：与图标的间隔 / 条厚 / 颜色（= 灰板）。 */
    private static final float ICON_BAR_GAP = 16f;
    private static final float ICON_BAR_H = 8f;
    /** 图标灰板：下移量 + 退层（合计 ≈12.5px，正好是左列大按钮灰板 25px 的一半）。 */
    private static final float ICON_PLATE_DY = 5f;
    private static final float ICON_PLATE_DZ = 1f;

    // 货币 / 体力：图标与文字的偏移
    private static final float PILL_ICON_DX = 22f;
    private static final float PILL_ICON_DY = 20f;
    private static final float PILL_ICON_SIZE = 26f;
    private static final float PILL_TEXT_DX = 46f;
    /** 货币：图标与数值之间的间隙、数值与单位之间的间隙。 */
    private static final float PILL_CONTENT_GAP = 8f;
    private static final float PILL_UNIT_GAP = 4f;
    /** 两块货币之间的固定缝（成对居中时用它撑开）。 */
    private static final float CURRENCY_GAP = 80f;
    private static final float PILL_TEXT_DY = 10f;
    private static final float STAMINA_TEXT_DX = 44f;
    private static final float STAMINA_BAR_DX = 108f;
    private static final float STAMINA_BAR_TRAIL = 148f;
    private static final float STAMINA_BAR_DY = 16f;
    private static final float STAMINA_BAR_H = 8f;
    private static final int STAMINA_SEGMENTS = 10;

    // 新闻卡的内部排版
    //
    //  结构：一层半透明深色面板 → 外侧黄色描边（左亮右淡的渐变）
    //        内容区 = 内侧缩（黄 8*S + 边距 16*S），只是"显示范围"，不单独铺底色
    //
    /** 黄色描边宽度（最外层）。 */
    private static final float NEWS_RING_W = 12f;
    /** 新闻卡面板底色：半透明深色，不透明度 50%（其它面板仍用 PANEL_DARK）。 */
    private static final int NEWS_PANEL = 0x80121512;
    /** 内容相对面板的内缩：黄描边 12 + 边距 24。 */
    private static final float NEWS_FRAME_W = 24f;
    private static final float NEWS_PAGE_INSET = NEWS_FRAME_W + NEWS_RING_W;
    /** 描边中线所在矩形的圆角；面板用它的外沿半径。 */
    private static final float NEWS_RING_RADIUS = 39f;
    private static final float NEWS_OUTER_RADIUS = NEWS_RING_RADIUS + NEWS_RING_W * 0.5f;
    /** 红色标签与新闻栏上方描边的间隙；标签整块挂在卡片外面。 */
    private static final float NEWS_TAG_GAP = 1.5f;
    /** 标签整体再往下压的补偿量：抵消画布顶部的裁切。 */
    private static final float NEWS_TAG_DOWN = 4f;
    private static final float NEWS_TAG_W = 198f;
    private static final float NEWS_TAG_H = 27f;
    /** 标签内文字相对标签左上角的偏移。 */
    private static final float NEWS_TAG_TEXT_DX = 12f;
    private static final float NEWS_TAG_TEXT_DY = 4.5f;
    private static final float NEWS_TAG_FONT = 19.5f;
    /** 缩略图框：相对内容区左上角。 */
    private static final float NEWS_ART_X = 306f;
    private static final float NEWS_ART_Y = 12f;
    private static final float NEWS_ART_W = 174f;
    private static final float NEWS_ART_H = 66f;
    private static final float NEWS_ART_ICON_X = 393f;
    private static final float NEWS_ART_ICON_Y = 45f;
    private static final float NEWS_ART_ICON_SIZE = 36f;

    // 关闭键的叉
    private static final float CLOSE_CROSS = 6f;
    private static final float CLOSE_CROSS_W = 2f;

    private final TopBarSpec spec;

    /** 新闻轮播：7 条内容 + 指示条 + 扫描条。 */
    private final HubNewsCarousel news = new HubNewsCarousel();

    public HubTopBar(TopBarSpec spec) {
        this.spec = spec;
    }

    public void draw(float mx, float my, float introT) {
        news.update();
        HubDraw.setZ(HubTheme.Z_PANEL);
        HubDraw.rect(0f, 0f, HubLayout.DESIGN_W, 2f, HubTheme.LINE_SOFT);

        float sx = HubLayout.SHIFT_X;
        for (int i = 0; i < 3; i++) {
            String icon = i == 0 ? "gearSolid" : (i == 1 ? "mailSolid" : "warningSolid");
            iconButton(spec.iconX0 + sx + i * spec.iconStep, spec.iconY, icon, mx, my);
        }

        // 货币 + 体力：原版里这三件是<b>最高层</b>（浮在所有元素之上）。
        // 抬到 Z_FLOAT 后投影会额外抬高 ~100px，这里把那段位移补回去，
        // 让它们"层最高"但视觉上仍落在按地图算出来的位置。
        HubDraw.setZ(HubTheme.Z_FLOAT);
        float lift = pillLift();
        drawCurrencies(spec.curY + lift, mx, my);
        staminaPill(spec.staX, spec.staY + lift, spec.staW, spec.staRatio);
        HubDraw.setZ(HubTheme.Z_PANEL);
        // 白弧 → 新闻卡的排线：画在卡片之前，卡片会把它伸进去的线头压掉
        HubNewsLink.draw(introT);
        drawNewsCard(HubLayout.DESIGN_W - spec.newsRight);
        drawCloseButton(mx, my);
    }

    /**
     * z 抬升带来的屏幕位移补偿。
     *
     * <p>层深每高 1 单位，屏幕抬升 {@code DEPTH_GAIN × sin(tilt)}（当前配置 ≈ 7.5px）。
     * 这三件抬到 {@link HubTheme#Z_FLOAT} 后会被多抬约 105px，补回去才对得上地图。
     */
    private static float pillLift() {
        return (HubTheme.Z_FLOAT - HubTheme.Z_MAP_PLANE) * HubGlBatch.DEPTH_GAIN
            * (float) Math.sin(HubGlBatch.TILT);
    }

    /** 界面打开时调用：重置轮播计时（关掉界面期间不计时）。 */
    public void onOpen() {
        news.onOpen();
    }

    /** 关闭键（右上角 X）是否命中。 */
    public boolean hitClose(float x, float y) {
        return (x - HubLayout.CLOSE_CX) * (x - HubLayout.CLOSE_CX)
            + (y - HubLayout.CLOSE_CY) * (y - HubLayout.CLOSE_CY) <= HubLayout.CLOSE_R * HubLayout.CLOSE_R;
    }

    private void iconButton(float cx, float cy, String iconId, float mx, float my) {
        boolean hovered = (mx - cx) * (mx - cx) + (my - cy) * (my - cy) <= spec.iconHit * spec.iconHit;
        // 灰板：同一形状、整体下移（距离 = 左列大按钮灰板的一半）、退一层
        float z = HubGlBatch.z();
        HubDraw.setZ(z - ICON_PLATE_DZ);
        HubIcons.draw(iconId, cx, cy + ICON_PLATE_DY, spec.iconGlyph, HubTheme.CARD_PLATE);
        HubDraw.setZ(z);
        HubIcons.draw(iconId, cx, cy, spec.iconGlyph, hovered ? HubTheme.ACCENT : HubTheme.TEXT);
        // 图标正下方 8px 处一条等长的灰板条（颜色/透明度和灰板一致）
        float half = spec.iconGlyph * 0.5f;
        HubDraw.rect(cx - half, cy + half + ICON_BAR_GAP, spec.iconGlyph, ICON_BAR_H, HubTheme.CARD_PLATE);

    }

    /**
     * 货币：完全透明，只有图标 + 数值。
     * 货币：完全透明，只有图标 + 数值 + 单位。
     *
     * <p><b>从左往右排</b>：图标位置固定，数值接在图标后、单位再接在数值后 ——
     * 和玩家栏里"等级"两个字的做法完全一样，所以单位永远跟着数值走，不会钉在某个位置。
     *
     * @param x 图标左沿
     */
    /**
     * 两个货币：<b>整组在中轴上居中</b>，两块各自从左往右排（图标 → 数值 → 单位）。
     *
     * <p>宽度按当帧的文字实时算，所以数值位数变化时整组会重新居中、两块对称地各让一半；
     * 中间那道缝恒定（{@link #CURRENCY_GAP}）。
     */
    private void drawCurrencies(float y, float mx, float my) {
        String eu = HubBalanceState.euText();
        String ou = HubBalanceState.ouText();
        float w0 = currencyWidth(eu, "EU");
        float w1 = currencyWidth(ou, "OU");
        float total = w0 + CURRENCY_GAP + w1;
        float x0 = HubLayout.RING_CX - total * 0.5f;
        currencyPill(x0, y, false, HubTheme.ACCENT, eu, "EU", mx, my);
        currencyPill(x0 + w0 + CURRENCY_GAP, y, true, HubTheme.DANGER, ou, "OU", mx, my);
    }

    /** 一块货币的完整宽度（图标 + 缝 + 数值 + 缝 + 单位）。 */
    private static float currencyWidth(String value, String unit) {
        return PILL_ICON_SIZE + PILL_CONTENT_GAP + HubText.textWidth(value, HubTheme.FONT_BODY) + PILL_UNIT_GAP
            + HubText.textWidth(unit, HubTheme.FONT_SMALL);
    }

    private void currencyPill(float x, float y, boolean orundum, int accent, String value, String unit, float mx,
        float my) {
        float valueW = HubText.textWidth(value, HubTheme.FONT_BODY);
        float unitW = HubText.textWidth(unit, HubTheme.FONT_SMALL);
        float iconR = PILL_ICON_SIZE * 0.5f;
        float iconCx = x + iconR;
        float valueX = x + PILL_ICON_SIZE + PILL_CONTENT_GAP;
        float unitX = valueX + valueW + PILL_UNIT_GAP;
        boolean hovered = mx >= x && mx <= unitX + unitW && my >= y && my <= y + spec.curH;
        int ink = hovered ? HubTheme.WHITE : HubTheme.TEXT;
        if (orundum) {
            // 源石：金色六边形外壳 + 橙色缺口方块（双色，单独入口）
            HubIcons.drawOrundum(iconCx, y + PILL_ICON_DY, PILL_ICON_SIZE, HubTheme.GOLD, accent);
        } else {
            // 无线 EU：闪电 + 断开圆环
            HubIcons.draw("euEnergy", iconCx, y + PILL_ICON_DY, PILL_ICON_SIZE, accent);
        }
        HubText.text(value, valueX, y + PILL_TEXT_DY, HubTheme.FONT_BODY, ink);
        // 单位比数值小一号、颜色压暗，紧跟在数值右端
        HubText.text(unit, unitX, y + PILL_TEXT_DY + (HubTheme.FONT_BODY - HubTheme.FONT_SMALL) * 0.5f,
            HubTheme.FONT_SMALL, HubTheme.TEXT_DIM);
    }
    /** 体力条：<b>胶囊形</b>（和状态行同一种形态），内容垂直居中。 */
    private void staminaPill(float x, float y, float w, float ratio) {
        float h = spec.staH;
        float radius = h * 0.5f;
        HubDraw.roundRect(x, y, w, h, radius, HubTheme.PANEL_DARK);
        HubDraw.roundRectRing(x, y, w, h, radius, 1.2f, HubTheme.LINE_SOFT);
        HubIcons.draw("bolt", x + PILL_ICON_DX, y + h * 0.5f, 22f, HubTheme.ACCENT);
        HubText.text("--/--", x + STAMINA_TEXT_DX, y + (h - HubTheme.FONT_BODY) * 0.5f, HubTheme.FONT_BODY,
            HubTheme.TEXT);

        float step = (w - STAMINA_BAR_TRAIL) / STAMINA_SEGMENTS;
        for (int i = 0; i < STAMINA_SEGMENTS; i++) {
            boolean on = (i / (float) STAMINA_SEGMENTS) < ratio;
            HubDraw.rect(x + STAMINA_BAR_DX + i * step, y + (h - STAMINA_BAR_H) * 0.5f, step - 2f, STAMINA_BAR_H,
                on ? HubTheme.ACCENT : HubTheme.LINE_SOFT);
        }
    }

    private void drawNewsCard(float x) {
        // 降到 Z_NEWS：顶栏其余元素仍在 Z_PANEL，白弧排线的末端要落在卡片这个平面上才接得上
        HubDraw.setZ(HubTheme.Z_NEWS);
        float y = spec.newsY;
        float w = spec.newsW;
        float h = spec.newsH;
        float px = x + NEWS_PAGE_INSET;
        float py = y + NEWS_PAGE_INSET;
        float pw = w - NEWS_PAGE_INSET * 2f;
        float ph = h - NEWS_PAGE_INSET * 2f;

        // 1) 面板<b>缩进到黄描边内侧</b>：黑色永远不会顶到黄描边外面。
        //    （之前面板铺满整张卡，黄描边又是"右端淡到全透明"的渐变 —— 右侧没有黄色压着，
        //      面板自己的边和圆角就露在轮廓上，看起来像"黑框超出黄框"。
        //      这不是缩放的问题：两层的半径本来是同心同外沿的，纯粹是黑色画到了黄不该盖住的地方。）
        float panelInset = NEWS_RING_W;
        HubDraw.roundRect(x + panelInset, y + panelInset, w - panelInset * 2f, h - panelInset * 2f,
            NEWS_OUTER_RADIUS - panelInset, NEWS_PANEL);
        // 2) 外侧黄色描边：左边最亮，越往右越淡，到右边缘收没
        HubDraw.roundRectRingGradient(x + NEWS_RING_W * 0.5f, y + NEWS_RING_W * 0.5f, w - NEWS_RING_W,
            h - NEWS_RING_W, NEWS_RING_RADIUS, NEWS_RING_W, HubTheme.ACCENT, HubTheme.ACCENT & 0x00FFFFFF);

        // 红色标签：<b>挂在卡片外面</b>，底边距黄色描边外沿 NEWS_TAG_GAP（=1px），左边与描边对齐
        float tagX = x + NEWS_RING_W * 0.5f;
        float tagY = y - NEWS_TAG_GAP - NEWS_TAG_H + NEWS_TAG_DOWN;
        HubDraw.rect(tagX, tagY, NEWS_TAG_W, NEWS_TAG_H, HubTheme.POWER_RED);
        HubText.text(StatCollector.translateToLocal("EOHB_Hub_News"), tagX + NEWS_TAG_TEXT_DX,
            tagY + NEWS_TAG_TEXT_DY, NEWS_TAG_FONT, HubTheme.WHITE);

        HubDraw.rect(px + NEWS_ART_X, py + NEWS_ART_Y, NEWS_ART_W, NEWS_ART_H, HubTheme.WHITE_13);
        HubDraw.rectOutline(px + NEWS_ART_X, py + NEWS_ART_Y, NEWS_ART_W, NEWS_ART_H, HubTheme.LINE_SOFT, 1f);
        HubIcons.draw("hex", px + NEWS_ART_ICON_X, py + NEWS_ART_ICON_Y, NEWS_ART_ICON_SIZE, HubTheme.LINE_SOFT);
        // 轮播内容（滑动）+ 页面内的点阵扫描条 + 卡片外侧的指示条
        news.draw(px, py, pw, ph, px, y + h + 3f, pw);
        HubDraw.setZ(HubTheme.Z_PANEL);
    }

    private void drawCloseButton(float mx, float my) {
        float cx = HubLayout.CLOSE_CX;
        float cy = HubLayout.CLOSE_CY;
        float r = HubLayout.CLOSE_R;
        boolean hovered = hitClose(mx, my);
        HubDraw.ring(cx, cy, r, r - 2f, hovered ? HubTheme.ACCENT : HubTheme.LINE_SOFT, 32);
        int ink = hovered ? HubTheme.ACCENT : HubTheme.TEXT_DIM;
        HubDraw.line(cx - CLOSE_CROSS, cy - CLOSE_CROSS, cx + CLOSE_CROSS, cy + CLOSE_CROSS, ink, CLOSE_CROSS_W);
        HubDraw.line(cx - CLOSE_CROSS, cy + CLOSE_CROSS, cx + CLOSE_CROSS, cy - CLOSE_CROSS, ink, CLOSE_CROSS_W);
    }
}
