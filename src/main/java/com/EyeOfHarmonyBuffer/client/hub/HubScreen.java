package com.EyeOfHarmonyBuffer.client.hub;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.map.HubMapView;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubCard;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.StatCollector;
import net.minecraft.world.biome.BiomeGenBase;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/**
 * Hub 主界面（P0 骨架）。
 *
 * <h3>坐标系统：为什么不用 GUI 坐标排版</h3>
 * MC 的 GUI 坐标是 {@code scaledWidth/scaledHeight}（2560x1440 + guiScale=auto 时只有
 * 853x480）。直接在 GUI 坐标里排 1920x1080 的版，会被玩家的 GUI 缩放设置压扁。
 * 所以这里固定 {@link HubLayout#DESIGN_W}x{@link HubLayout#DESIGN_H} 的设计画布，
 * 渲染时整体等比缩放到<b>物理分辨率</b>。
 *
 * <h3>变换推导（只动 modelview，绝不动投影）</h3>
 * 原版 ortho 是 {@code glOrtho(0, scaledWidth, scaledHeight, 0, ...)}，所以
 * 1 个 modelview 单位 = {@code displayWidth / scaledWidth} 个物理像素（记作 g）。
 * 我们想要 1 个设计单位 = n 个物理像素，其中 {@code n = min(dw/DESIGN_W, dh/DESIGN_H)}。
 * 于是 modelview 缩放 {@code s = n / g}，平移量按 GUI 单位给。
 * <b>不覆写投影矩阵</b>是一处刻意的保守选择：Angelica + lwjgl3ify 的兼容层对
 * 立即模式矩阵调用已经验证可用，但没有必要去碰投影，能少一个风险点就少一个。
 *
 * <h3>P0 未做的事（见 hub-design 文档）</h3>
 * 圆形地图、字体图集、发光后处理、入口接线、按下时的视觉反馈。
 */
public class HubScreen extends GuiScreen {

    // ==================== 变换 ====================

    /** 设计单位 -> GUI 单位。 */
    private float scale = 1f;
    /** 设计原点在 GUI 坐标系中的偏移。 */
    private float offX;
    private float offY;
    /** 物理像素 / GUI 单位（guiScale 系数）。 */
    private float guiPerPixel = 1f;

    // ==================== 卡片 ====================

    private final List<HubCard> leftCards = new ArrayList<>();
    private final List<HubCard> rightCards = new ArrayList<>();

    /** 圆形等高线地图。 */
    private final HubMapView mapView = new HubMapView();

    // 鼠标在"各图层布局平面"上的坐标。渲染有倾斜与透视，
    // 每一层看到的画面位置不同，命中检测必须用对应层的反投影结果。
    private final float[] mLayer5 = new float[2];
    private final float[] mLayer6 = new float[2];
    private final float[] mLayer10 = new float[2];
    private final float[] mLayer12 = new float[2];

    // ==================== 右列滚动 ====================

    private float scroll;
    private float scrollVel;
    private boolean dragArmed;
    /** 本次按下是否已经构成拖动（位移超过阈值）。 */
    private boolean dragged;
    /** 按下时命中的右列格子下标，-1 表示没命中；松开时若未拖动则触发它。 */
    private int pendingSlot = -1;
    private int dragAnchorY;
    private float dragAnchorScroll;
    private float scrollAtPrevTick;

    // ==================== 其它 ====================

    /** 打开后的前几 tick 忽略 ESC，防止"打开即关闭"。 */
    private int ignoreCloseTicks = 3;

    /** 开场动效时长（纳秒）与起点。 */
    private static final long INTRO_NANOS = 420_000_000L;
    private long openedAtNanos = System.nanoTime();

    /** 状态行刷新计数（不必每帧读世界）。 */
    private int statusTimer;

    /** 自身绘制耗时统计：用来判断卡顿到底是不是这个界面造成的。 */
    private long frameAccumNanos;
    private int frameCount;

    private String statusBiome = "";
    private String statusHeight = "";
    private String statusHumidity = "";

    public HubScreen() {
        this.openedAtNanos = System.nanoTime();
        for (HubEntry e : HubEntries.left()) {
            leftCards.add(new HubCard(e, true));
        }
        for (HubEntry e : HubEntries.right()) {
            rightCards.add(new HubCard(e, false));
        }
    }

    @Override
    public void initGui() {
        layout();
        HubState.markOpen();
        refreshStatus();
        // 首帧就把地图烘出来，避免打开瞬间是一个空圆
        mapView.update(this.mc);
    }

    @Override
    public void onGuiClosed() {
        HubState.markClosed();
        mapView.close();
        dragArmed = false;
        scrollVel = 0f;
    }

    /**
     * 是否暂停游戏。默认<b>不暂停</b>（见 {@code HubConfig.pauseGame}）。
     *
     * <p>之前默认单人暂停，结果内置服务器跟着停摆、区块不再生成，
     * 看起来像"主线程被卡死"。这个界面本质是覆盖层，不暂停更符合直觉。
     */
    @Override
    public boolean doesGuiPauseGame() {
        return HubConfig.pauseGame && this.mc != null && this.mc.isIntegratedServerRunning();
    }

    // ==================== 变换 ====================

    private void layout() {
        int dw = this.mc.displayWidth;
        int dh = this.mc.displayHeight;
        if (this.width <= 0 || this.height <= 0 || dw <= 0 || dh <= 0) {
            scale = 1f;
            offX = 0f;
            offY = 0f;
            guiPerPixel = 1f;
            return;
        }
        guiPerPixel = (float) dw / (float) this.width;
        float designPerPixel = Math.min((float) dw / HubLayout.DESIGN_W, (float) dh / HubLayout.DESIGN_H);
        scale = designPerPixel / guiPerPixel;
        offX = (this.width - HubLayout.DESIGN_W * scale) * 0.5f;
        offY = (this.height - HubLayout.DESIGN_H * scale) * 0.5f;
    }

    /** 开场进度 0~1。 */
    private float introProgress() {
        long elapsed = System.nanoTime() - openedAtNanos;
        return Math.min(1f, elapsed / (float) INTRO_NANOS);
    }

    /** 第 index 个元素的分段入场进度（错位入场）。 */
    private float introStep(float t, int index) {
        float local = (t - index * 0.07f) / 0.55f;
        if (local <= 0f) {
            return 0f;
        }
        if (local >= 1f) {
            return 1f;
        }
        return com.EyeOfHarmonyBuffer.client.hub.anim.HubTween.easeOutCubic(local);
    }

    /** 按各图层的深度把鼠标位置反投影回布局平面。每帧调用一次。 */
    private void updateMouseLayers(int mouseGuiX, int mouseGuiY) {
        float bx = toDesignX(mouseGuiX);
        float by = toDesignY(mouseGuiY);
        HubGlBatch.unproject(bx, by, HubTheme.Z_SLOT_FRONT, mLayer5);
        HubGlBatch.unproject(bx, by, HubTheme.Z_BOTTOM_BTN, mLayer6);
        HubGlBatch.unproject(bx, by, HubTheme.Z_PANEL, mLayer10);
        HubGlBatch.unproject(bx, by, HubTheme.Z_LEFT_FRONT, mLayer12);
    }

    /** GUI 单位 -> 设计单位。 */
    private float toDesignX(float guiX) {
        return (guiX - offX) / scale;
    }

    private float toDesignY(float guiY) {
        return (guiY - offY) / scale;
    }

    private int mouseGuiX() {
        return Mouse.getX() * this.width / Math.max(1, this.mc.displayWidth);
    }

    private int mouseGuiY() {
        return this.height - Mouse.getY() * this.height / Math.max(1, this.mc.displayHeight) - 1;
    }

    // ==================== 滚动 ====================

    private float contentHeight() {
        int rows = (rightCards.size() + 1) / 2;
        return rows * (HubLayout.SLOT_H + HubLayout.SLOT_GAP_Y) - HubLayout.SLOT_GAP_Y;
    }

    /**
     * 右列可见高度。
     *
     * <p>不能简单地按"5 行"算：5 行会一直排到 y≈1028，压到底栏的 LOGO 和按钮上。
     * 这里按<b>底栏上沿</b>反推可用高度，超出部分由蒙版裁掉 ——
     * 滚到底时下面的卡片就完全看不见了。
     */
    private float viewportHeight() {
        float full = HubLayout.RIGHT_ROWS_VISIBLE * (HubLayout.SLOT_H + HubLayout.SLOT_GAP_Y)
            - HubLayout.SLOT_GAP_Y;
        float available = HubLayout.BOTTOM_BAR_Y - 34f - HubLayout.RIGHT_Y;
        return Math.min(full, Math.max(200f, available));
    }

    private float maxScroll() {
        return Math.max(0f, contentHeight() - viewportHeight());
    }

    private void clampScroll() {
        float max = maxScroll();
        if (scroll < 0f) {
            scroll = 0f;
            scrollVel = 0f;
        } else if (scroll > max) {
            scroll = max;
            scrollVel = 0f;
        }
    }

    /** 右列视口（设计空间）。 */
    private boolean inRightViewport(float dx, float dy) {
        float x0 = HubLayout.slotRowX(HubLayout.RIGHT_Y + HubLayout.SLOT_H * 0.5f) - 12f;
        float y0 = HubLayout.RIGHT_Y - 8f;
        float x1 = x0 + 2f * HubLayout.SLOT_W + HubLayout.SLOT_GAP_X + 140f;
        float y1 = y0 + viewportHeight() + 16f;
        return dx >= x0 && dx <= x1 && dy >= y0 && dy <= y1;
    }

    // ==================== 每 tick ====================

    @Override
    public void updateScreen() {
        if (ignoreCloseTicks > 0) {
            ignoreCloseTicks--;
        }

        // 拖动：按下时记锚点，松开时把瞬时速度交给惯性
        if (dragArmed) {
            if (Mouse.isButtonDown(0)) {
                int cur = mouseGuiY();
                if (Math.abs(cur - dragAnchorY) > 3) {
                    dragged = true;
                }
                // 这里仍是屏幕像素差 / 设计缩放：拖动是相对量，图层透视只影响"点到哪张卡"，
                // 不影响"拖了多少"，所以保持原换算即可
                scroll = dragAnchorScroll + (dragAnchorY - cur) / scale;
                clampScroll();
            } else {
                dragArmed = false;
                // 没拖动 = 这其实是一次点击（右列格子的激活走这里，不走按下）
                if (!dragged && pendingSlot >= 0 && pendingSlot < rightCards.size()) {
                    activate(rightCards.get(pendingSlot).entry());
                }
                pendingSlot = -1;
                if (HubConfig.scrollInertia) {
                    scrollVel = (scroll - scrollAtPrevTick) * 0.8f;
                    if (Math.abs(scrollVel) < 0.5f) {
                        scrollVel = 0f;
                    }
                }
            }
        }

        if (!dragArmed && scrollVel != 0f) {
            scroll += scrollVel;
            scrollVel *= 0.80f;
            clampScroll();
            if (Math.abs(scrollVel) < 0.05f) {
                scrollVel = 0f;
            }
        }
        scrollAtPrevTick = scroll;

        if (++statusTimer >= 20) {
            statusTimer = 0;
            refreshStatus();
        }

        mapView.update(this.mc);
    }

    /** 读取"当前所在的地理信息"：群系 / 海拔 / 湿度（不依赖本模组的气候场）。 */
    private void refreshStatus() {
        if (this.mc == null || this.mc.theWorld == null || this.mc.thePlayer == null) {
            return;
        }
        int bx = (int) Math.floor(this.mc.thePlayer.posX);
        int bz = (int) Math.floor(this.mc.thePlayer.posZ);
        BiomeGenBase biome = this.mc.theWorld.getBiomeGenForCoords(bx, bz);
        if (biome != null) {
            String localized = StatCollector.translateToLocal("biome." + biome.biomeName);
            statusBiome = localized == null || localized.startsWith("biome.") ? biome.biomeName : localized;
            statusHumidity = Math.round(biome.rainfall * 100f) + "%";
        }
        int h = this.mc.theWorld.getHeightValue(bx, bz);
        statusHeight = h + "m";
    }

    // ==================== 绘制 ====================

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        long startedAt = System.nanoTime();
        layout();

        // 1) 世界保持可见：默认完全不铺底色（"对着什么就看到什么"）。
        //    只有配置里把"背景压暗百分比"调大于 0 时才铺近黑层。
        if (HubConfig.backdropPercent > 0) {
            int alpha = Math.min(255, HubConfig.backdropPercent * 255 / 100);
            HubDraw.rect(0f, 0f, this.width, this.height, (alpha & 0xFF) << 24 | 0x00050708);
        }

        // 2) 设计空间
        GL11.glPushMatrix();
        GL11.glTranslatef(offX, offY, 0f);
        GL11.glScalef(scale, scale, 1f);

        updateMouseLayers(mouseX, mouseY);

        // 所有纯色几何收进一个 VBO，整帧一次 draw call
        HubGlBatch.begin(offX, offY, scale, this.width, this.height);

        drawBackdropGrid();
        // 先补一次纹理上传：drawScreen 每帧都跑，不像 updateScreen 那样受暂停影响
        mapView.pump();
        // 地图用自己的 program，画之前让出状态、画完收回来
        HubGlBatch.suspend();
        mapView.draw(this.mc, HubLayout.RING_CX, HubLayout.RING_CY, HubLayout.RING_R, offX, offY, scale, this.width,
            this.height);
        HubGlBatch.resume();
        drawRing();
        updateAndDrawLeft(mLayer12[0], mLayer12[1]);
        drawRightColumn(mLayer5[0], mLayer5[1]);
        drawTopBar(mLayer10[0], mLayer10[1]);
        drawBottomBar(mLayer10[0], mLayer10[1]);
        drawPowerButton(mLayer10[0], mLayer10[1]);
        drawStatusLine();
        drawCloseButton(mLayer10[0], mLayer10[1]);

        HubGlBatch.end();
        // 文字延后输出：字体渲染自带提交，塞不进批处理，统一放到最后画（永远在最上层）
        HubDraw.flushText();

        GL11.glPopMatrix();

        super.drawScreen(mouseX, mouseY, partialTicks);

        // 自身耗时统计：每 120 帧打一次平均，用于判断卡顿归属
        frameAccumNanos += System.nanoTime() - startedAt;
        if (++frameCount >= 120) {
            com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer.LOGGER
                .debug("[EOHB][hub] ui draw avg {} us/frame", frameAccumNanos / frameCount / 1000L);
            frameAccumNanos = 0L;
            frameCount = 0;
        }
    }

    /** 背景网格：参考图外圈有大量淡网格与十字标记，这里用低成本的方式给一点"面板感"。 */
    private void drawBackdropGrid() {
        // 完全透明时不画网格：白线直接叠在真实画面上会像噪点
        if (HubConfig.backdropPercent <= 0) {
            return;
        }
        float step = 64f;
        for (float x = 0f; x <= HubLayout.DESIGN_W; x += step) {
            HubDraw.line(x, 0f, x, HubLayout.DESIGN_H, HubTheme.GRID, 1f);
        }
        for (float y = 0f; y <= HubLayout.DESIGN_H; y += step) {
            HubDraw.line(0f, y, HubLayout.DESIGN_W, y, HubTheme.GRID, 1f);
        }
    }

    /** 中央主环（P0 只有环，地图在 P2 填进圆盘）。 */
    private void drawRing() {
        float r = HubLayout.RING_R;
        // 黄弧在下层、白弧在上层（按图层表：黄 2 / 白 4）
        HubDraw.setZ(HubTheme.Z_ARC_YELLOW);
        HubDraw.ring(HubLayout.RING_CX, HubLayout.RING_CY, r + HubLayout.RING_BAND, r, HubTheme.RING_DIM, 160);
        HubDraw.arc(HubLayout.RING_CX, HubLayout.RING_CY, r + HubLayout.RING_BAND, r + HubLayout.RING_BAND - 2f, 20f,
            70f, HubTheme.ACCENT, 60);

        HubDraw.setZ(HubTheme.Z_ARC_WHITE);
        HubDraw.arc(HubLayout.RING_CX, HubLayout.RING_CY, r + HubLayout.RING_BAND, r + HubLayout.RING_BAND - 3f, 200f,
            340f, HubTheme.RING_BRIGHT, 120);
        HubDraw.arc(HubLayout.RING_CX, HubLayout.RING_CY, r - 2f, r - 4f, 0f, 360f, HubTheme.RING_DIM, 160);
    }

    private void updateAndDrawLeft(float dx, float dy) {
        float t = introProgress();
        boolean intro = t < 1f;

        int hovered = -1;
        if (!intro) {
            for (int i = 0; i < leftCards.size(); i++) {
                float yTop = HubLayout.leftCardY(i);
                float yBot = yTop + HubLayout.CARD_H;
                float right = Math.max(HubLayout.cardRightX(yTop, HubLayout.CARD_RING_GAP),
                    HubLayout.cardRightX(yBot, HubLayout.CARD_RING_GAP));
                if (leftCards.get(i).contains(dx, dy, HubLayout.LEFT_X, yTop, right - HubLayout.LEFT_X,
                    HubLayout.CARD_H)) {
                    hovered = i;
                }
            }
        }

        for (int i = 0; i < leftCards.size(); i++) {
            HubCard card = leftCards.get(i);
            float k = intro ? introStep(t, i) : 1f;
            float ox = (1f - k) * -70f;
            card.update(hovered == i);
            float yTop = HubLayout.leftCardY(i);
            float yBot = yTop + HubLayout.CARD_H;
            float xRTop = HubLayout.cardRightX(yTop, HubLayout.CARD_RING_GAP) + ox;
            float xRBot = HubLayout.cardRightX(yBot, HubLayout.CARD_RING_GAP) + ox;
            card.drawHugged(HubLayout.LEFT_X + ox, yTop, yBot, xRTop, xRBot);
        }
    }

    private void drawRightColumn(float dx, float dy) {
        int cols = 2;
        int rows = (rightCards.size() + cols - 1) / cols;

        float vx = HubLayout.slotRowX(HubLayout.RIGHT_Y + HubLayout.SLOT_H * 0.5f) - 12f;
        float vy = HubLayout.RIGHT_Y - 8f;
        float vw = 2f * HubLayout.SLOT_W + HubLayout.SLOT_GAP_X + 140f;
        float vh = viewportHeight() + 16f;

        float introT = introProgress();
        boolean intro = introT < 1f;

        int hovered = -1;
        if (!intro && inRightViewport(dx, dy)) {
            for (int row = 0; row < rows; row++) {
                float y = HubLayout.slotY(row) - scroll;
                for (int col = 0; col < cols; col++) {
                    int idx = row * cols + col;
                    if (idx >= rightCards.size()) {
                        break;
                    }
                    float rowX = HubLayout.slotRowX(y + HubLayout.SLOT_H * 0.5f);
                    if (rightCards.get(idx)
                        .contains(dx, dy, rowX + col * (HubLayout.SLOT_W + HubLayout.SLOT_GAP_X), y, HubLayout.SLOT_W,
                            HubLayout.SLOT_H)) {
                        hovered = idx;
                    }
                }
            }
        }

        // 右列的蒙版：用布局坐标在片元着色器里裁，跟着 3D 变换走
        HubGlBatch.setMask(vx, vy, vx + vw, vy + vh);
        for (int row = 0; row < rows; row++) {
            float y = HubLayout.slotY(row) - scroll;
            if (y > vy + vh || y + HubLayout.SLOT_H < vy) {
                continue;
            }
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                if (idx >= rightCards.size()) {
                    break;
                }
                HubCard card = rightCards.get(idx);
                float k = intro ? introStep(introT, row) : 1f;
                float ox = (1f - k) * 70f;
                card.update(hovered == idx);
                // x 必须按"当前实际 y"实时算：滚动是连续的，用行号算会让半行状态脱离轨道
                float rowX = HubLayout.slotRowX(y + HubLayout.SLOT_H * 0.5f);
                // 文字不受蒙版影响，只有卡片中心仍在视口内才画，否则会飘到蒙版外面
                float mid = y + HubLayout.SLOT_H * 0.5f;
                boolean textIn = mid > vy && mid < vy + vh;
                card.drawSquare(rowX + col * (HubLayout.SLOT_W + HubLayout.SLOT_GAP_X) + ox, y, HubLayout.SLOT_W,
                    HubLayout.SLOT_H, 1f, textIn);
            }
        }
        HubGlBatch.clearMask();

        // 滚动条指示（P1 换成参考图那种贴着圆弧的样式）
        float max = maxScroll();
        if (max > 0f) {
            // 用"最靠右的那一行"（即圆盘垂直中心处）来定位，否则会压在下面的卡片上
            float trackX = HubLayout.slotRowX(HubLayout.RING_CY) + 2f * HubLayout.SLOT_W + HubLayout.SLOT_GAP_X + 30f;
            float trackY = HubLayout.RIGHT_Y;
            float trackH = viewportHeight();
            HubDraw.rect(trackX, trackY, 2f, trackH, HubTheme.LINE_SOFT);
            float thumbH = Math.max(24f, trackH * (viewportHeight() / contentHeight()));
            float thumbY = trackY + (trackH - thumbH) * (scroll / max);
            HubDraw.rect(trackX, thumbY, 2f, thumbH, HubTheme.ACCENT);
        }
    }

    // ==================== 顶部 ====================

    private void drawTopBar(float dx, float dy) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        HubDraw.rect(0f, 0f, HubLayout.DESIGN_W, 2f, HubTheme.LINE_SOFT);

        // 左上三个图标键：设置 / 邮件 / 通知（第三个带橙色告警点）
        iconButton(300f, 46f, "gear", false, HubTheme.TEXT, dx, dy);
        iconButton(388f, 46f, "mail", false, HubTheme.TEXT, dx, dy);
        iconButton(476f, 46f, "warning", true, HubTheme.TEXT, dx, dy);

        // 顶部两种货币（P5 接真实账本：合成玉 / 无线 EU）
        currencyPill(790f, 26f, 196f, HubTheme.ACCENT, "----", dx, dy);
        currencyPill(1002f, 26f, 196f, HubTheme.DANGER, "----", dx, dy);

        // 体力/能量条（参考图 188/360 的位置）
        staminaPill(752f, 84f, 250f, 0.52f);

        // 右上新闻卡：外壳 + 标签，内容留白给 P5 的公告接口
        drawNewsCard();
    }

    /** 顶部圆形图标键。 */
    private void iconButton(float cx, float cy, String iconId, boolean notify, int color, float dx, float dy) {
        boolean hovered = (dx - cx) * (dx - cx) + (dy - cy) * (dy - cy) <= 30f * 30f;
        HubDraw.ring(cx, cy, 28f, 25f, hovered ? HubTheme.ACCENT : HubTheme.LINE_SOFT, 30);
        HubIcons.draw(iconId, cx, cy, 26f, hovered ? HubTheme.ACCENT : color);
        if (notify) {
            HubDraw.circle(cx + 20f, cy - 16f, 5.5f, HubTheme.DANGER, 12);
            HubDraw.ring(cx + 20f, cy - 16f, 5.5f, 4.5f, 0x40FFFFFF, 12);
        }
    }

    /**
     * 货币显示：<b>完全透明</b>，只有图标 + 数值（参考图里这两栏没有底板的）。
     *
     * <p>加号是"充值/补充"的入口，我们没有这个系统，所以不画。
     */
    private void currencyPill(float x, float y, float w, int accent, String value, float dx, float dy) {
        boolean hovered = dx >= x && dx <= x + w && dy >= y && dy <= y + 40f;
        HubIcons.draw("hex", x + 22f, y + 20f, 26f, accent);
        HubDraw.text(value, x + 46f, y + 10f, HubTheme.FONT_BODY, hovered ? 0xFFFFFFFF : HubTheme.TEXT);
    }

    /** 体力条：闪电 + 数值 + 10 段刻度 + 加号。 */
    private void staminaPill(float x, float y, float w, float ratio) {
        HubDraw.rect(x, y, w, 40f, HubTheme.PANEL_DARK);
        HubDraw.rectOutline(x, y, w, 40f, HubTheme.LINE_SOFT, 1.2f);
        HubIcons.draw("bolt", x + 22f, y + 20f, 22f, HubTheme.ACCENT);
        HubDraw.text("--/--", x + 44f, y + 10f, HubTheme.FONT_BODY, HubTheme.TEXT);
        float bx = x + 108f;
        float bw = w - 148f;
        for (int i = 0; i < 10; i++) {
            boolean on = (i / 10f) < ratio;
            HubDraw.rect(bx + i * (bw / 10f), y + 16f, bw / 10f - 2f, 8f, on ? HubTheme.ACCENT : HubTheme.LINE_SOFT);
        }
        // 加号同理不画（没有补充系统）
    }

    /** 右上新闻卡：外壳与标签先做，内容（标题/配图/动作）留给 P5 的公告接口。 */
    private void drawNewsCard() {
        float x = 1420f;
        float y = 16f;
        float w = 380f;
        float h = 108f;
        HubDraw.roundRect(x, y, w, h, 6f, HubTheme.PANEL_DARK);
        HubDraw.roundRectRing(x, y, w, h, 6f, 2f, HubTheme.ACCENT);

        HubDraw.rect(x + 14f, y - 6f, 132f, 18f, HubTheme.POWER_RED);
        HubDraw.text(StatCollector.translateToLocal("EOHB_Hub_News"), x + 22f, y - 3f, 13f, 0xFFFFFFFF);

        for (int i = 0; i < 3; i++) {
            HubDraw.rect(x + 18f, y + 30f + i * 16f, 150f - i * 26f, 6f, HubTheme.LINE_SOFT);
        }
        HubDraw.rect(x + 206f, y + 22f, 156f, 72f, 0x22FFFFFF);
        HubDraw.rectOutline(x + 206f, y + 22f, 156f, 72f, HubTheme.LINE_SOFT, 1f);
        HubIcons.draw("hex", x + 284f, y + 58f, 34f, HubTheme.LINE_SOFT);
    }

    // ==================== 底部 ====================

    // ==================== 环形主按钮 ====================
    // 这两个按钮是<b>和大地图共圆心</b>的一段圆环、中间一分为二。
    // 共圆心是硬要求：按钮圆弧边与地图弧处处等距，看似"托在地图下方"。
    // 也正因为共圆心，屏幕下方的那一段天然就是"中间低、两端高"。
    private static final float BTN_CX = HubLayout.RING_CX;
    private static final float BTN_CY = HubLayout.RING_CY;
    /**
     * 环带的中线是<b>椭圆</b>，不是正圆。
     *
     * <p>参考图里整个环是扁的（水平半轴 > 垂直半轴），所以按钮的弧"中间平、两端收"。
     * 用正圆画会太圆、太拱。
     */
    /** 外缘比地图内圈再退 18，形成一圈留白。 */
    private static final float BTN_R_OUT = HubLayout.RING_R - 18f;
    /** 环带厚度。 */
    private static final float BTN_R_IN = BTN_R_OUT - 104f;
    /** 整条环带的角度范围（以正下方 90° 为中点）。 */
    private static final float BTN_A0 = 54f;
    private static final float BTN_A1 = 126f;
    private static final float BTN_MID = (BTN_A0 + BTN_A1) * 0.5f;
    /** 灰色底板比黄色上层外扩的量。 */
    private static final float PLATE_EXPAND = 4f;
    /** 中间缺口 20px 对应的角度（半径取环带中径）。 */
    private static final float BTN_GAP_DEG = (float) Math.toDegrees(20.0 / (BTN_R_OUT + BTN_R_IN) * 2.0);

    private void drawBottomBar(float dx, float dy) {
        float y = HubLayout.BOTTOM_BAR_Y;
        drawPlayerCard(y);
        // 主按钮在 Z_BOTTOM_BTN 层，命中要用该层的反投影坐标
        // 角度顺时针增长：左半段（工业计划）在 90°~126°，右半段（工业简报）在 54°~90°
        float edge = BTN_GAP_DEG * 0.5f;
        drawArcButton(BTN_MID + edge, BTN_A1, "network", "EOHB_Hub_Plan", mLayer6[0], mLayer6[1]);
        drawArcButton(BTN_A0, BTN_MID - edge, "chart", "EOHB_Hub_Report", mLayer6[0], mLayer6[1]);
        drawLogo();
    }

    /** 圆环扇段内是否命中。 */
    private boolean hitArc(float x, float y, float a0, float a1) {
        float dx = x - BTN_CX;
        float dy = y - BTN_CY;
        float r = (float) Math.sqrt(dx * dx + dy * dy);
        if (r < BTN_R_IN || r > BTN_R_OUT) {
            return false;
        }
        float ang = (float) Math.toDegrees(Math.atan2(dy, dx));
        if (ang < 0f) {
            ang += 360f;
        }
        return ang >= a0 && ang <= a1;
    }

    /**
     * 环形按钮：一条圆环扇段。
     *
     * <p>绘制 = 填充扇段 + 外缘高亮弧；文字与图标放在扇段的"角度中点、半径中点"处，
     * 不做字形旋转（参考图里文字也是水平的）。
     */
    /**
     * 环形按钮，结构与右侧卡片一致：<b>灰色底板 → 上层 → 外侧描边</b>。
     *
     * <p>上层是半透明黄，但在"文字下方约 7px"处切成<b>不透明黄</b> ——
     * 这条水平分界线用批处理的片元蒙版实现（按布局坐标裁，跟着 3D 变换走），
     * 所以它在屏幕上永远是水平的一条，不受倾斜影响。
     */
    private void drawArcButton(float a0, float a1, String iconId, String labelKey, float dx, float dy) {
        HubDraw.setZ(HubTheme.Z_BOTTOM_BTN);
        boolean hovered = hitArc(dx, dy, a0, a1);

        float midAng = (float) Math.toRadians((a0 + a1) * 0.5f);
        float rMid = (BTN_R_OUT + BTN_R_IN) * 0.5f;
        float cx = BTN_CX + (float) Math.cos(midAng) * rMid;
        float cy = BTN_CY + (float) Math.sin(midAng) * rMid;

        // 1) 灰色底板：<b>比上层低两个图层</b>，透视下才会真的"托在下面"。
        //    之前底板和上层都画在 Z_BOTTOM_BTN，共面 → 看不出层次。
        HubDraw.setZ(HubTheme.Z_BOTTOM_BTN - 2f);
        HubDraw.arc(BTN_CX, BTN_CY, BTN_R_OUT + PLATE_EXPAND, BTN_R_IN - PLATE_EXPAND, a0, a1, HubTheme.CARD_PLATE,
            96);

        // 2) 上层：压暗的橄榄金（不是高饱和亮黄 —— 那是我们和参考图最大的色差）
        HubDraw.setZ(HubTheme.Z_BOTTOM_BTN);
        HubDraw.arc(BTN_CX, BTN_CY, BTN_R_OUT, BTN_R_IN, a0, a1, hovered ? HubTheme.BTN_SOFT_HOVER : HubTheme.BTN_SOFT,
            96);

        // 3) 下沿实心亮金：用半平面蒙版切一条<b>斜线</b>（参考图是斜切，不是水平切）
        float cutY = cy + 14f;
        // 法线 (0.30, 1)：保留线以下的一侧，于是左厚右薄，形成左下角的亮金楔形
        com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch.setLineMask(0.30f, 1f, cx, cutY);
        HubDraw.arc(BTN_CX, BTN_CY, BTN_R_OUT, BTN_R_IN, a0, a1,
            hovered ? HubTheme.BTN_SOLID_HOVER : HubTheme.BTN_SOLID, 96);
        com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch.clearLineMask();

        // 4) 黄色描边：距灰色底板 7px、宽 4px，内外弧 + 两端径向封口
        drawArcOutline(a0, a1, 7f, 4f, hovered ? HubTheme.ACCENT_BRIGHT : HubTheme.ACCENT);

        // 图标与文字：白
        HubIcons.draw(iconId, cx - 92f, cy, 44f, 0xFFFFFFFF);
        HubDraw.textCentered(StatCollector.translateToLocal(labelKey), cx + 34f, cy - HubTheme.FONT_TITLE * 0.5f,
            HubTheme.FONT_TITLE, 0xFFFFFFFF);
    }

    /**
     * 扇形环带的描边：内外两条弧 + 两端径向短线，围成一圈闭合的框。
     *
     * <p>基准是<b>灰色底板</b>的外缘（底板比黄色上层外扩 4），不是黄色上层 ——
     * 所以这一圈是"包住整个按钮（含底板）"的，与底板之间留 7。
     */
    private void drawArcOutline(float a0, float a1, float gap, float thickness, int argb) {
        float rOut = BTN_R_OUT + PLATE_EXPAND + gap;
        float rIn = BTN_R_IN - PLATE_EXPAND - gap;
        HubDraw.arc(BTN_CX, BTN_CY, rOut + thickness * 0.5f, rOut - thickness * 0.5f, a0, a1, argb, 96);
        HubDraw.arc(BTN_CX, BTN_CY, rIn + thickness * 0.5f, rIn - thickness * 0.5f, a0, a1, argb, 96);
        for (float a : new float[] { a0, a1 }) {
            double rad = Math.toRadians(a);
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            HubDraw.line(BTN_CX + cos * rIn, BTN_CY + sin * rIn, BTN_CX + cos * rOut, BTN_CY + sin * rOut, argb,
                thickness);
        }
    }

    private void drawPlayerCard(float y) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float x = 120f;
        float top = y + 8f;
        float w = 470f;
        float h = 118f;
        HubDraw.roundRect(x, top, w, h, 6f, HubTheme.PANEL_DARK);
        HubDraw.roundRectRing(x, top, w, h, 6f, 2f, HubTheme.ACCENT);

        // 头像框：暂无立绘，用红框 + 星形占位
        float ax = x + 20f;
        float ay = top + 12f;
        HubDraw.roundRect(ax, ay, 92f, 92f, 6f, 0xB3401410);
        HubDraw.roundRectRing(ax, ay, 92f, 92f, 6f, 2f, HubTheme.POWER_RED);
        HubIcons.draw("star", ax + 46f, ay + 46f, 40f, HubTheme.POWER_RED);

        if (this.mc.thePlayer == null) {
            return;
        }
        HubDraw.text(this.mc.thePlayer.getCommandSenderName(), x + 130f, top + 14f, HubTheme.FONT_TITLE,
            HubTheme.TEXT);
        HubDraw.text(String.valueOf(this.mc.thePlayer.experienceLevel), x + 132f, top + 44f, HubTheme.FONT_NUMBER,
            HubTheme.ACCENT);
        HubDraw.text(StatCollector.translateToLocal("EOHB_Hub_Level"), x + 200f, top + 46f, HubTheme.FONT_SMALL,
            HubTheme.TEXT_DIM);

        float barX = x + 130f;
        float barY = top + 88f;
        float barW = 300f;
        HubDraw.rect(barX, barY, barW, 6f, HubTheme.LINE_SOFT);
        HubDraw.rect(barX, barY, barW * Math.min(1f, this.mc.thePlayer.experience), 6f, HubTheme.ACCENT);

        HubDraw.text("UID: " + uid(), x + 130f, top + 98f, HubTheme.FONT_SMALL, HubTheme.TEXT_DIM);
    }

    /** 玩家 UID：原版没有数字 UID，用 UUID 前 12 位大写代替。 */
    private String uid() {
        if (this.mc.thePlayer == null) {
            return "----";
        }
        String s = this.mc.thePlayer.getUniqueID().toString().replace("-", "");
        return s.substring(0, Math.min(12, s.length())).toUpperCase();
    }

    /**
     * MOD 名：整个地图底部的<b>正中</b>、两个黄按钮下方，不与之重叠。
     *
     * <p>按钮外缘在正下方最低到 y = RING_CY + BTN_R_OUT ≈ 1004，
     * 所以文字从 1010 开始排，水平居中于地图圆心。
     */
    private void drawLogo() {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float cx = HubLayout.RING_CX;
        // 下移 40 并放大主标：26 号字底缘已到 1072，
        // 所以去掉分隔线、副标压到最底部（设计画布高 1080，再往下就出画了）。
        float y = 1042f;
        HubDraw.textCentered("EYE OF HARMONY", cx, y, 26f, HubTheme.TEXT);
        // 副标贴在设计画布最下沿（1080），再往下就出画了
        HubDraw.textCentered("BUFFER", cx, y + 26f, 10f, HubTheme.TEXT_DIM);
    }

    /**
     * 退出存档（右下角电源键）：红色斜切方块 + 电源图标。
     *
     * <p>行为与原版暂停菜单的"保存并退出到标题"完全一致 —— 单人保存后退回主菜单，
     * 多人断开连接后退回主菜单。原版 {@code GuiIngameMenu} 走的就是这三步，
     * 这里照抄，不自己发明流程。
     */
    private void drawPowerButton(float dx, float dy) {
        float x = HubLayout.POWER_X;
        float y = HubLayout.POWER_Y;
        float w = HubLayout.POWER_W;
        float h = HubLayout.POWER_H;
        HubDraw.setZ(HubTheme.Z_PANEL);
        boolean hovered = dx >= x && dx <= x + w && dy >= y && dy <= y + h;

        // 正方形，不再斜切
        HubDraw.roundRect(x, y, w, h, 6f, hovered ? HubTheme.POWER_RED : HubTheme.POWER_BG);
        HubDraw.roundRectRing(x, y, w, h, 6f, 2f, hovered ? 0xFFFFFFFF : HubTheme.POWER_RED);

        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        int ink = hovered ? 0xFFFFFFFF : HubTheme.POWER_RED;
        HubDraw.arc(cx, cy + 1f, 13f, 10.5f, -60f, 240f, ink, 48);
        HubDraw.rect(cx - 2.5f, cy - 15f, 5f, 12f, ink);

        if (hovered) {
            String label = StatCollector.translateToLocal("EOHB_Hub_QuitSave");
            HubDraw.text(label, x + w + 12f, cy - HubTheme.FONT_BODY * 0.5f, HubTheme.FONT_BODY, HubTheme.POWER_RED);
        }
    }

    /** 保存并退出到标题（单人）/ 断开连接（多人），与原版暂停菜单同一条路径。 */
    private void quitToTitle() {
        if (this.mc.theWorld != null) {
            this.mc.theWorld.sendQuittingDisconnectingPacket();
        }
        this.mc.loadWorld(null);
        this.mc.displayGuiScreen(new GuiMainMenu());
    }

    /** 状态行：群系 / 海拔 / 湿度（替代参考图的"探索等级"）。 */
    private void drawStatusLine() {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float x = 380f;
        float y = 862f;
        HubDraw.rect(x - 16f, y - 8f, 560f, 40f, HubTheme.PANEL_DARK);
        String line = statusBiome + "   " + statusHeight + "   " + HubThemeText();
        HubDraw.text(line, x, y, HubTheme.FONT_BODY, HubTheme.TEXT);
    }

    private String HubThemeText() {
        return StatCollector.translateToLocal("EOHB_Hub_Humidity") + " " + statusHumidity;
    }

    private void drawCloseButton(float dx, float dy) {
        HubDraw.setZ(HubTheme.Z_PANEL);
        float cx = HubLayout.CLOSE_CX;
        float cy = HubLayout.CLOSE_CY;
        float r = HubLayout.CLOSE_R;
        boolean hovered = (dx - cx) * (dx - cx) + (dy - cy) * (dy - cy) <= r * r;
        HubDraw.ring(cx, cy, r, r - 2f, hovered ? HubTheme.ACCENT : HubTheme.LINE_SOFT, 32);
        float k = 6f;
        HubDraw.line(cx - k, cy - k, cx + k, cy + k, hovered ? HubTheme.ACCENT : HubTheme.TEXT_DIM, 2f);
        HubDraw.line(cx - k, cy + k, cx + k, cy - k, hovered ? HubTheme.ACCENT : HubTheme.TEXT_DIM, 2f);
    }

    // ==================== 裁剪（设计空间 -> 物理 scissor） ====================

    private void beginClip(float x, float y, float w, float h) {
        int gx = Math.round(offX + x * scale);
        int gy = Math.round(offY + y * scale);
        int gw = Math.round(w * scale);
        int gh = Math.round(h * scale);
        int fx = Math.round(gx * guiPerPixel);
        int fy = Math.round(gy * guiPerPixel);
        int fw = Math.round(gw * guiPerPixel);
        int fh = Math.round(gh * guiPerPixel);
        int flipped = this.mc.displayHeight - fy - fh;
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(fx, flipped, Math.max(0, fw), Math.max(0, fh));
    }

    private void endClip() {
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
    }

    // ==================== 输入 ====================

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (ignoreCloseTicks > 0) {
                return;
            }
            this.mc.displayGuiScreen(null);
            return;
        }
        // P0：其余按键一律吞掉，避免 E 开背包、数字键切物品穿透到游戏
    }

    /**
     * 鼠标输入统一在这里处理。
     *
     * <p>刻意<b>不</b>覆写 {@code mouseClicked}：1.7.10 里它的 {@code throws} 签名在不同
     * 反编译目标之间有分歧，用事件轮询可以完全绕开这个不确定性。
     */
    @Override
    public void handleMouseInput() {
        super.handleMouseInput();

        int gw = Math.max(1, this.mc.displayWidth);
        int gh = Math.max(1, this.mc.displayHeight);
        int mouseGuiX = Mouse.getX() * this.width / gw;
        int mouseGuiY = this.height - Mouse.getY() * this.height / gh - 1;
        updateMouseLayers(mouseGuiX, mouseGuiY);

        int wheel = Mouse.getEventDWheel();
        if (wheel != 0 && inRightViewport(mLayer5[0], mLayer5[1]) && !dragArmed) {
            float dir = wheel > 0 ? -1f : 1f;
            if (HubConfig.scrollInertia) {
                scrollVel += dir * 30f;
            } else {
                scroll += dir * 64f;
                clampScroll();
            }
        }

        if (Mouse.getEventButtonState() && Mouse.getEventButton() == 0) {
            if (inRightViewport(mLayer5[0], mLayer5[1])) {
                dragArmed = true;
                dragged = false;
                pendingSlot = findRightSlot(mLayer5[0], mLayer5[1]);
                dragAnchorY = mouseGuiY;
                dragAnchorScroll = scroll;
                scrollAtPrevTick = scroll;
                scrollVel = 0f;
                return;
            }
            float px = mLayer10[0];
            float py2 = mLayer10[1];
            if ((px - HubLayout.CLOSE_CX) * (px - HubLayout.CLOSE_CX)
                + (py2 - HubLayout.CLOSE_CY) * (py2 - HubLayout.CLOSE_CY) <= HubLayout.CLOSE_R * HubLayout.CLOSE_R) {
                this.mc.displayGuiScreen(null);
                return;
            }
            if (px >= HubLayout.POWER_X && px <= HubLayout.POWER_X + HubLayout.POWER_W && py2 >= HubLayout.POWER_Y
                && py2 <= HubLayout.POWER_Y + HubLayout.POWER_H) {
                quitToTitle();
                return;
            }
            float lx = mLayer12[0];
            float ly = mLayer12[1];
            for (int i = 0; i < leftCards.size(); i++) {
                float yTop = HubLayout.leftCardY(i);
                float yBot = yTop + HubLayout.CARD_H;
                float right = Math.max(HubLayout.cardRightX(yTop, HubLayout.CARD_RING_GAP),
                    HubLayout.cardRightX(yBot, HubLayout.CARD_RING_GAP));
                if (leftCards.get(i).contains(lx, ly, HubLayout.LEFT_X, yTop, right - HubLayout.LEFT_X,
                    HubLayout.CARD_H)) {
                    activate(leftCards.get(i).entry());
                    return;
                }
            }
        }
    }

    /** 命中的右列格子下标（含当前滚动偏移）；没命中返回 -1。 */
    private int findRightSlot(float dx, float dy) {
        int cols = 2;
        int rows = (rightCards.size() + cols - 1) / cols;
        for (int row = 0; row < rows; row++) {
            float y = HubLayout.slotY(row) - scroll;
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                if (idx >= rightCards.size()) {
                    break;
                }
                float rowX = HubLayout.slotRowX(y + HubLayout.SLOT_H * 0.5f);
                if (rightCards.get(idx)
                    .contains(dx, dy, rowX + col * (HubLayout.SLOT_W + HubLayout.SLOT_GAP_X), y, HubLayout.SLOT_W,
                        HubLayout.SLOT_H)) {
                    return idx;
                }
            }
        }
        return -1;
    }

    /**
     * 激活一个入口。
     *
     * <p>{@code OPEN_SCREEN} 走 {@link HubEntry#screenFactory}（编译期就定好构造器，
     * 不用反射）；工厂返回 null 表示当前条件不满足（例如多人下的"联机"）。
     */
    private void activate(HubEntry entry) {
        if (entry.screenFactory != null) {
            GuiScreen next = entry.screenFactory.apply(this);
            if (next != null) {
                this.mc.displayGuiScreen(next);
                return;
            }
            if (this.mc.thePlayer != null) {
                this.mc.thePlayer.addChatMessage(
                    new net.minecraft.util.ChatComponentText(StatCollector.translateToLocal("EOHB_Hub_LanUnavailable")));
            }
        }
        com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer.LOGGER
            .info("[EOHB][hub] activate id={} action={} arg={}", entry.id, entry.action, entry.actionArg);
    }
}
