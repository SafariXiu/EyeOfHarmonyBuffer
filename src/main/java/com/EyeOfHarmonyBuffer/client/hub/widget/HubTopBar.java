package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.HubBalanceState;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.scene.HubContext;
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

    public void draw(HubContext ctx) {
        // 图标键与关闭键在 Z_PANEL 层：画在哪儿就在哪儿命中。
        // 货币/体力被抬到了 Z_FLOAT，命中必须用同一深度平面反投影，否则悬停区域会偏出几十像素。
        float[] panel = ctx.mouseFor(HubTheme.Z_PANEL);
        final float mx = panel[0];
        final float my = panel[1];
        float[] floating = ctx.mouseFor(HubTheme.Z_FLOAT);
        final float fmx = floating[0];
        final float fmy = floating[1];
        float introT = ctx.introT;
        news.update();

        // ⚠ 不变量：层内也必须按层深【升序】提交。
        //   这个界面没有深度缓冲，遮挡完全由"画的先后"决定；z 只影响投影位置与大小。
        //   所以顺序 = 6 → 10 → 14，别按视觉直觉去改。调试期可用
        //   -Deohb.hub.drawOrder=true 让 HubDrawOrderCheck 自动抓倒序。

        // ---- z = Z_NEWS(6)：新闻卡，以及那条从弧带爬过来的排线（逐顶点自带 z，5 → 6）----
        HubDraw.setZ(HubTheme.Z_NEWS);
        HubNewsLink.draw(introT);
        drawNewsCard(HubLayout.DESIGN_W - spec.newsRight);

        // ---- z = Z_PANEL(10)：顶栏其余元素 ----
        HubDraw.setZ(HubTheme.Z_PANEL);
        HubDraw.rect(0f, 0f, HubLayout.DESIGN_W, 2f, HubTheme.LINE_SOFT);
        float sx = HubLayout.SHIFT_X;
        for (int i = 0; i < 3; i++) {
            String icon = i == 0 ? "gearSolid" : (i == 1 ? "mailSolid" : "warningSolid");
            iconButton(spec.iconX0 + sx + i * spec.iconStep, spec.iconY, icon, mx, my);
        }
        drawCloseButton(mx, my);

        // ---- z = Z_FLOAT(14)：浮空层（货币 / 体力），真的浮在更前面（更大的透视、更大的视差）----
        HubDraw.setZ(HubTheme.Z_FLOAT);
        // 只加一次常量锚点；此后这一层就按真实的 Z_FLOAT 参与透视与视差，不再跟随鼠标做任何补偿
        float anchorY = floatLayerAnchorY();
        drawCurrencies(spec.curY + anchorY, fmx, fmy);
        staminaPill(staminaX(), staminaY() + anchorY, spec.staW, spec.staRatio);

        // 还原层深，别把状态漏给同层后续 / 下一帧
        HubDraw.setZ(HubTheme.Z_PANEL);
    }

    /** 这一层（货币、体力条）相对地图平面<b>真的</b>抬了多高，单位是设计空间的"深度"。 */
    private static float floatLayerDepth() {
        return (HubTheme.Z_FLOAT - HubTheme.Z_MAP_PLANE) * HubGlBatch.DEPTH_GAIN;
    }

    /**
     * {@code Z_FLOAT} 层的<b>视觉锚点</b>：一个常量，<b>不是</b>逐帧补偿。
     *
     * <h3>为什么是常量</h3>
     * 原版《终末地》的界面是<b>真 3D</b> 的，这里的复刻也一样：货币和体力条被放在
     * {@code Z_FLOAT}，比地图平面高 {@code 14 × 22 = 308} 设计单位的深度，
     * 所以它们<b>本来就该</b>比下层大一点、并且随视角摆动得更厉害 —— 那是视差，是效果本身。
     *
     * <p>唯一需要定下来的是"基准视角下摆在哪"。投影会把这一层整体推高 {@code h·sinθ}，
     * 若想让它落在作者设计的位置上（而不是被推高 105 像素），就得把这份抬升量
     * <b>一次性</b>记进设计坐标：
     * <pre>
     *   py′ = py + h · tanθ        // 设计空间加 Δy，屏幕上得到 Δy·cosθ，所以是 tan 不是 sin
     * </pre>
     * 之后<b>不再</b>跟着鼠标改。鼠标一晃，它就和一个真浮在 Z_FLOAT 的物体一样自然视差。
     *
     * <h3>反例（曾经的写法，已删）</h3>
     * 原来的 {@code pillLift()/pillShiftX()} 用的是<b>当帧有效倾角</b>和<b>当帧偏航</b>，
     * 等于把视差实时抵消掉：横向被拉回、纵向被拉回，只剩"变大"还留着 ——
     * 于是它横向像 z=14、纵向像 z=0、大小像 z=14，<b>哪一层都不是</b>，
     * 和紧挨着的圆盘边缘（z=0，不摆）之间就会随鼠标横滑 43 像素。那才是"怪"的来源。
     */
    private static float floatLayerAnchorY() {
        return floatLayerDepth() * (float) Math.tan(HubGlBatch.TILT);
    }

    /**
     * 体力条的<b>实时</b>位置：锚在圆盘第二象限 45° 的盘缘上。
     *
     * <p>不能直接用 {@link TopBarSpec#staX}/{@link TopBarSpec#staY}：那两个值是在
     * {@code HubScreen} 构造时从 {@link HubLayout} <b>快照</b>下来的，而 {@code HubLayout.fit()}
     * 每帧都在改 {@code RING_CX}（画布随窗口宽高比变宽时整块内容右移）。
     * 一快照，21:9 这类超宽屏上体力条就会和圆盘错开半个 {@code SHIFT_X}。
     */
    private float staminaX() {
        return HubLayout.RING_CX - HubLayout.RING_R * 0.70710678f - spec.staW * 0.5f;
    }

    private float staminaY() {
        return HubLayout.RING_CY - HubLayout.RING_R * 0.70710678f - spec.staH * 0.5f;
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
