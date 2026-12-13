package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlQuad;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.spec.BottomBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubDepth;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.util.StatCollector;
import org.lwjgl.opengl.GL11;

/**
 * 底部：玩家卡、电源键、MOD 名、状态行。
 *
 * <p>位置与尺寸来自 {@link BottomBarSpec}；面板外观来自 {@link HubTheme}。
 * 环形主按钮不在这里（见 {@link HubArcButtons}）。
 */
public final class HubBottomBar {

    // 玩家卡内部排版
    /** 玩家卡描边宽度：和新闻卡（12）一致。 */
    private static final float PLAYER_RING_W = 12f;
    /** 卡片外轮廓圆角：和新闻卡同一个做法——描边是<b>最外层</b>，面板缩到描边内侧。 */
    private static final float PLAYER_RADIUS = 30f;
    /**
     * 灰板（阴影仓）：和左列卡片完全同一套参数 ——
     * 同形外扩 {@link #PLAYER_PLATE_GROW}、向下平移 {@link #PLAYER_PLATE_DY}、退一层 {@link #PLAYER_PLATE_DZ}。
     * 屏幕上的总错位 = dy + Δz × 每层抬升（≈7.5px）= 25px，和左列按钮一致。
     */
    private static final float PLAYER_PLATE_GROW = 2f;
    private static final float PLAYER_PLATE_DY = 5f;
    private static final float PLAYER_PLATE_DZ = 1f;
    /** 头像距卡片左边界。 */
    private static final float AVATAR_INSET = 45f;
    /** 头像与右侧文字列的距离（文字列 x = 头像右沿 + 这个值）。 */
    private static final float AVATAR_TEXT_GAP = 15f;
    private static final float AVATAR_ICON = 26f;
    /** 文字列纵向排布：名字 / 等级 / 经验条 / UID（都是相对卡片上沿）。 */
    private static final float NAME_DY = 12f;
    private static final float LEVEL_DY = 40f;
    /** "等级"两个字的左边距：紧跟在数字右侧，宽度随等级位数自动变。 */
    private static final float LEVEL_LABEL_GAP = 10f;
    private static final float XP_DY = 82f;
    private static final float XP_W = 300f;
    private static final float XP_H = 6f;
    private static final float UID_DY = 90f;

    // 电源键：红色斜纹 + 白色半透明符号
    /** 斜纹间距 / 线宽 / 常态色 / 悬停色（常态比 POWER_RED 更暗）。 */
    private static final float POWER_HATCH_PITCH = 7f;
    private static final float POWER_HATCH_W = 3f;
    private static final int POWER_HATCH = 0xFFB22820;
    private static final int POWER_HATCH_HOVER = 0xFFFF7A5E;
    /** 电源符号：白色 50% 不透明；悬停时提亮。 */
    private static final int POWER_INK = 0x80FFFFFF;
    private static final int POWER_INK_HOVER = 0xE6FFFFFF;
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
        HubDraw.setDepth(HubDepth.PANEL);
        float x = spec.playerX + HubLayout.SHIFT_X;
        float top = HubLayout.BOTTOM_BAR_Y + spec.playerTopGap + bottomLeftDrop();

        // 灰板：同形外扩 2、向下 10、退一层 —— 与左列卡片同一套
        HubDraw.setDepth(HubDepth.PANEL - PLAYER_PLATE_DZ);
        HubDraw.roundRect(x - PLAYER_PLATE_GROW, top - PLAYER_PLATE_GROW + PLAYER_PLATE_DY,
            spec.playerW + PLAYER_PLATE_GROW * 2f, spec.playerH + PLAYER_PLATE_GROW * 2f,
            PLAYER_RADIUS + PLAYER_PLATE_GROW, HubTheme.CARD_PLATE);
        HubDraw.setDepth(HubDepth.PANEL);

        // 面板缩进到描边内侧（和新闻卡同构）：描边成为卡片的最外轮廓，圆角也统一到 PLAYER_RADIUS
        HubDraw.roundRect(x + PLAYER_RING_W, top + PLAYER_RING_W, spec.playerW - PLAYER_RING_W * 2f,
            spec.playerH - PLAYER_RING_W * 2f, PLAYER_RADIUS - PLAYER_RING_W, HubTheme.PANEL_DARK);
        // 描边：厚度和新闻卡一致（12），外沿就是卡片外轮廓；渐变方向相反 —— 左边淡出、右边完整
        HubDraw.roundRectRingGradient(x + PLAYER_RING_W * 0.5f, top + PLAYER_RING_W * 0.5f,
            spec.playerW - PLAYER_RING_W, spec.playerH - PLAYER_RING_W,
            PLAYER_RADIUS - PLAYER_RING_W * 0.5f, PLAYER_RING_W,
            HubTheme.ACCENT & 0x00FFFFFF, HubTheme.ACCENT);

        // 头像框：竖直居中、距左边界 15 —— 底 → 皮肤脸 → 红框（框最后画，压住贴图边缘）
        float ax = x + AVATAR_INSET;
        float ay = top + (spec.playerH - spec.avatarSize) * 0.5f;
        HubDraw.roundRect(ax, ay, spec.avatarSize, spec.avatarSize, HubTheme.PANEL_RADIUS, HubTheme.AVATAR_BG);
        drawAvatarFace(mc, ax, ay, spec.avatarSize);
        HubDraw.roundRectRing(ax, ay, spec.avatarSize, spec.avatarSize, HubTheme.PANEL_RADIUS, HubTheme.PANEL_RING_W,
            HubTheme.POWER_RED);

        if (mc.thePlayer == null) {
            return;
        }
        // 文字统一排成一列：头像右沿 + 15
        float textX = ax + spec.avatarSize + AVATAR_TEXT_GAP;
        HubText.text(mc.thePlayer.getCommandSenderName(), textX, top + NAME_DY, HubTheme.FONT_TITLE,
            HubTheme.TEXT);

        // 等级：用原版经验等级；"等级"两字跟在数字右边，位置随位数自动走
        String level = String.valueOf(mc.thePlayer.experienceLevel);
        HubText.text(level, textX, top + LEVEL_DY, HubTheme.FONT_NUMBER, HubTheme.ACCENT);
        float levelW = HubText.textWidth(level, HubTheme.FONT_NUMBER);
        HubText.text(StatCollector.translateToLocal("EOHB_Hub_Level"), textX + levelW + LEVEL_LABEL_GAP,
            top + LEVEL_DY + (HubTheme.FONT_NUMBER - HubTheme.FONT_SMALL) * 0.5f, HubTheme.FONT_SMALL,
            HubTheme.TEXT_DIM);

        float xp = Math.min(1f, mc.thePlayer.experience);
        HubDraw.rect(textX, top + XP_DY, XP_W, XP_H, HubTheme.LINE_SOFT);
        HubDraw.rect(textX, top + XP_DY, XP_W * xp, XP_H, HubTheme.ACCENT);

        HubText.text("UID: " + uid(mc), textX, top + UID_DY, HubTheme.FONT_SMALL, HubTheme.TEXT_DIM);
    }

    /** 头像用的贴图四边形（静态，避免每次打开界面都新建一份着色器程序）。 */
    private static final HubGlQuad AVATAR_QUAD = new HubGlQuad();

    /**
     * 把玩家皮肤的脸贴到头像框里。
     *
     * <p>皮肤的脸固定在图集 (8,8)-(16,16)（宽永远是 64）；但<b>高度可能是 64 或旧的 32</b>，
     * 所以 v 要按实际纹理高度换算，否则旧皮肤会贴到帽子那一行去。皮肤还不可用时退回星形占位。
     */
    private void drawAvatarFace(Minecraft mc, float ax, float ay, float size) {
        int texId = skinTextureId(mc);
        if (texId <= 0 || !AVATAR_QUAD.ready()) {
            HubIcons.draw("star", ax + size * 0.5f, ay + size * 0.5f, AVATAR_ICON, HubTheme.POWER_RED);
            return;
        }
        float texH = textureHeight(texId);
        // 先冲刷批次，否则这张贴图会被后画的批几何（红框等）盖住
        HubGlBatch.flush();
        AVATAR_QUAD.drawRect(ax + 2f, ay + 2f, size - 4f, size - 4f, texId, 0xFFFFFFFF,
            8f / 64f, 8f / texH, 16f / 64f, 16f / texH);
    }

    /** 玩家皮肤的 GL 纹理 id；拿不到返回 0。 */
    private static int skinTextureId(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) {
            return 0;
        }
        ITextureObject tex = mc.getTextureManager().getTexture(mc.thePlayer.getLocationSkin());
        return tex == null ? 0 : tex.getGlTextureId();
    }

    /**
     * 皮肤纹理高度（64 或旧的 32）。
     *
     * <p>纹理尺寸在它的生命周期里不会变，所以按纹理 id 缓存：原来每帧都要
     * {@code glBindTexture + glGetTexLevelParameteri}（一次驱动状态回读，还有两次绑定），
     * 换来一个永远相同的常数。
     */
    private static int cachedTexHId = -1;
    private static float cachedTexH = 64f;

    private static float textureHeight(int glId) {
        if (glId == cachedTexHId) {
            return cachedTexH;
        }
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int height;
        try {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, glId);
            height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        }
        cachedTexHId = glId;
        cachedTexH = height > 0 ? height : 64f;
        return cachedTexH;
    }

    /** UID 只随玩家变化，按 UUID 缓存（原来是每帧 4 次字符串分配）。 */
    private static java.util.UUID cachedUidPlayer;
    private static String cachedUid = "----";

    /** 原版没有数字 UID，用 UUID 前 12 位大写代替。 */
    private static String uid(Minecraft mc) {
        if (mc.thePlayer == null) {
            return "----";
        }
        java.util.UUID id = mc.thePlayer.getUniqueID();
        if (!id.equals(cachedUidPlayer)) {
            String s = id.toString().replace("-", "");
            cachedUid = s.substring(0, Math.min(12, s.length())).toUpperCase();
            cachedUidPlayer = id;
        }
        return cachedUid;
    }

    private void drawPowerButton(float mx, float my) {
        HubDraw.setDepth(HubDepth.PANEL);
        float x = HubLayout.POWER_X;
        float y = HubLayout.POWER_Y + bottomLeftDrop();
        float w = HubLayout.POWER_W;
        float h = HubLayout.POWER_H;
        boolean hovered = hitPower(mx, my);

        // 无描边、无实底：整块就是一片<b>红色斜纹</b>（方向和状态条相反），上面压白色半透明电源符号
        drawHatch(x, y, w, h, POWER_HATCH_PITCH, POWER_HATCH_W,
            hovered ? POWER_HATCH_HOVER : POWER_HATCH, false);

        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        int ink = hovered ? POWER_INK_HOVER : POWER_INK;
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
        HubDraw.setDepth(HubDepth.PANEL);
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
        drawStatusHatch(hatchX, y + (h - hatchH) * 0.5f, hatchLen, hatchH);

        // 高度大字：贴在斜纹区右端、按钮左边
        float numW = HubText.textWidth(height, numFont);
        HubText.text(height, hatchR - numW - h * 0.12f, y + (h - numFont) * 0.5f, numFont, HubTheme.WHITE);

        // 占位信息按钮（同心圆 + 一个 "i"）
        HubDraw.circle(bx, by, br, 0xFFDDDDDD, 20);
        HubDraw.rect(bx - br * 0.07f, by - br * 0.45f, br * 0.14f, br * 0.55f, 0xFF1A1A1A);
        HubDraw.rect(bx - br * 0.07f, by + br * 0.30f, br * 0.14f, br * 0.14f, 0xFF1A1A1A);
    }

    /** 状态条的斜纹：密度/线宽/颜色都用状态条那套常量，方向为左下 → 右上。 */
    private static void drawStatusHatch(float x, float y, float w, float h) {
        drawHatch(x, y, w, h, Math.max(2f, h * STATUS_HATCH_PITCH_RATIO), STATUS_HATCH_W,
            STATUS_HATCH_COLOR, true);
    }

    /**
     * 45° 斜纹：在给定矩形里铺等距斜线（超出部分由蒙版裁掉）。
     *
     * @param rising true = 左下→右上（状态条）；false = 左上→右下（电源键，方向相反）
     */
    private static void drawHatch(float x, float y, float w, float h, float pitch, float thickness, int argb,
        boolean rising) {
        if (w <= 0f || h <= 0f || pitch <= 0f) {
            return;
        }
        HubDraw.setMask(x, y, x + w, y + h);
        for (float sx = x - h; sx < x + w; sx += pitch) {
            if (rising) {
                HubDraw.line(sx, y + h, sx + h, y, argb, thickness);
            } else {
                HubDraw.line(sx, y, sx + h, y + h, argb, thickness);
            }
        }
        HubDraw.clearMask();
    }

    /** MOD 名：整个地图底部的正中、两个黄按钮下方。 */
    private void drawLogo() {
        HubDraw.setDepth(HubDepth.PANEL);
        float cx = HubLayout.RING_CX;
        HubText.textCentered("EYE OF HARMONY", cx, spec.logoY, spec.logoSize, HubTheme.TEXT);
        HubText.textCentered("BUFFER", cx, spec.logoY + spec.logoSubDy, spec.logoSubSize, HubTheme.TEXT_DIM);
    }
}
