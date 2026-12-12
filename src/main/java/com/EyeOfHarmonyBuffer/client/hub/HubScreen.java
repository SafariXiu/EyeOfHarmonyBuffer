package com.EyeOfHarmonyBuffer.client.hub;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.map.HubMapView;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import com.EyeOfHarmonyBuffer.client.hub.scene.HubParts;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubArcButtons;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubBottomBar;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubCard;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubLeftColumn;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubRightColumn;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubRing;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubTopBar;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.StatCollector;
import net.minecraft.world.biome.BiomeGenBase;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;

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

    /** 右列：滚动状态、轨道布局、蒙版绘制全部由它自己管。 */
    private final HubRightColumn rightColumn;
    /** 左列：贴弧四边形、错位入场、命中检测。 */
    private final HubLeftColumn leftColumn;

    /**
     * 绘制顺序 = 层的先后。每层共享一个深度平面，命中检测也用同一个平面反投影。
     *
     * <p>想整组调（换层、加延迟、整体上移），只动这里的一行。
     */
    private final HubArcButtons buttons = new HubArcButtons(
        com.EyeOfHarmonyBuffer.client.hub.spec.ArcButtonSpec.defaults());
    private final HubTopBar topBar = new HubTopBar(com.EyeOfHarmonyBuffer.client.hub.spec.TopBarSpec.defaults());
    private final HubBottomBar bottomBar = new HubBottomBar(
        com.EyeOfHarmonyBuffer.client.hub.spec.BottomBarSpec.defaults());

    private final List<com.EyeOfHarmonyBuffer.client.hub.scene.HubLayer> layers = new ArrayList<>();
    /** 命中顺序：按 z 从高到低（绘制顺序的逆序不一定等于层高顺序）。 */
    private final List<com.EyeOfHarmonyBuffer.client.hub.scene.HubLayer> hitOrder = new ArrayList<>();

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
        com.EyeOfHarmonyBuffer.client.hub.spec.CardSpec cardSpec = com.EyeOfHarmonyBuffer.client.hub.spec.CardSpec
            .defaults();
        for (HubEntry e : HubEntries.left()) {
            leftCards.add(new HubCard(e, true, cardSpec));
        }
        for (HubEntry e : HubEntries.right()) {
            rightCards.add(new HubCard(e, false, cardSpec));
        }
        rightColumn = new HubRightColumn(rightCards, cardSpec);
        leftColumn = new HubLeftColumn(leftCards);

        // 绘制顺序（下层 → 上层）。命中检测按 z 从高到低问，见 hitOrder。
        layers.add(layer("ring", HubTheme.Z_ARC_WHITE, HubParts.of((ctx, mx, my) -> HubRing.draw())));

        layers.add(layer("left", HubTheme.Z_LEFT_FRONT, HubParts.of((ctx, mx, my) -> leftColumn.draw(mx, my, ctx.introT),
            (ctx, mx, my) -> {
                int i = leftColumn.findCard(mx, my);
                if (i < 0) {
                    return false;
                }
                activate(leftCards.get(i).entry());
                return true;
            })));

        layers.add(layer("right", HubTheme.Z_SLOT_FRONT, HubParts.of((ctx, mx, my) -> rightColumn.draw(mx, my, ctx.introT),
            (ctx, mx, my) -> {
                if (!rightColumn.inViewport(mx, my)) {
                    return false;
                }
                rightColumn.beginDrag(mx, my, ctx.mouseGuiY);
                return true;
            })));

        layers.add(layer("buttons", HubTheme.Z_BOTTOM_BTN,
            HubParts.of((ctx, mx, my) -> buttons.draw(mx, my))));

        layers.add(layer("top", HubTheme.Z_PANEL, HubParts.of((ctx, mx, my) -> topBar.draw(mx, my),
            (ctx, mx, my) -> {
                if (!topBar.hitClose(mx, my)) {
                    return false;
                }
                this.mc.displayGuiScreen(null);
                return true;
            })));

        layers.add(layer("bottom", HubTheme.Z_PANEL,
            HubParts.of((ctx, mx, my) -> bottomBar.draw(ctx.mc, mx, my, statusBiome, statusHeight, statusHumidity),
                (ctx, mx, my) -> {
                    if (!bottomBar.hitPower(mx, my)) {
                        return false;
                    }
                    quitToTitle();
                    return true;
                })));

        // 命中顺序：按图层深度从高到低，保证"看得见的最上面"先响应
        hitOrder.addAll(layers);
        hitOrder.sort((a, b) -> Float.compare(b.z, a.z));
    }

    private static com.EyeOfHarmonyBuffer.client.hub.scene.HubLayer layer(String name, float z,
        com.EyeOfHarmonyBuffer.client.hub.scene.HubPart part) {
        return new com.EyeOfHarmonyBuffer.client.hub.scene.HubLayer(name, z,
            java.util.Collections.singletonList(part));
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

    /** 保存并退出到标题（单人）/ 断开连接（多人）—— 与原版暂停菜单同一条路径。 */
    private void quitToTitle() {
        if (this.mc.theWorld != null) {
            this.mc.theWorld.sendQuittingDisconnectingPacket();
        }
        this.mc.loadWorld(null);
        this.mc.displayGuiScreen(new GuiMainMenu());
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
        // 先按窗口宽高比确定设计画布宽度（圆盘居中、右锚定元素贴右边缘），再算等比缩放
        HubLayout.fit((float) this.width / Math.max(1f, (float) this.height));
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



    // ==================== 每 tick ====================

    @Override
    public void updateScreen() {
        if (ignoreCloseTicks > 0) {
            ignoreCloseTicks--;
        }

        // 右列自己推进拖动/惯性；松开时若判定为点击，把入口交回来激活
        HubEntry clicked = rightColumn.tick(mouseGuiY(), scale);
        if (clicked != null) {
            activate(clicked);
        }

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

        com.EyeOfHarmonyBuffer.client.hub.scene.HubContext ctx = new com.EyeOfHarmonyBuffer.client.hub.scene.HubContext(
            this.mc, mouseX, mouseY, toDesignX(mouseX), toDesignY(mouseY), introProgress(), scale, offX, offY,
            this.width, this.height);

        // 所有纯色几何收进一个 VBO，整帧一次 draw call
        HubGlBatch.begin(offX, offY, scale, this.width, this.height);

        // 背景 → 地图 → 主环 → 左右两列 → 顶栏 → 底栏
        HubRing.drawBackdropGrid();
        mapView.pump();
        HubGlBatch.suspend();
        mapView.draw(this.mc, HubLayout.RING_CX, HubLayout.RING_CY, HubLayout.RING_R, offX, offY, scale, this.width,
            this.height);
        HubGlBatch.resume();

        // 按层的先后绘制（层内共享一个深度平面，鼠标坐标由 ctx 反投影）
        for (com.EyeOfHarmonyBuffer.client.hub.scene.HubLayer layer : layers) {
            layer.draw(ctx);
        }

        HubGlBatch.end();
        // 文字延后输出：字体渲染自带提交，塞不进批处理，统一放到最后画（永远在最上层）
        HubText.flushText();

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
        com.EyeOfHarmonyBuffer.client.hub.scene.HubContext ctx = new com.EyeOfHarmonyBuffer.client.hub.scene.HubContext(
            this.mc, mouseGuiX, mouseGuiY, toDesignX(mouseGuiX), toDesignY(mouseGuiY), 1f, scale, offX, offY,
            this.width, this.height);

        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            float[] slot = ctx.mouseFor(HubTheme.Z_SLOT_FRONT);
            if (rightColumn.inViewport(slot[0], slot[1])) {
                rightColumn.wheel(wheel > 0);
            }
        }

        if (Mouse.getEventButtonState() && Mouse.getEventButton() == 0) {
            // 按 z 从高到低问每个层，第一个消费掉的生效 —— 加部件不用改这里
            for (com.EyeOfHarmonyBuffer.client.hub.scene.HubLayer layer : hitOrder) {
                float[] m = ctx.mouseFor(layer.z);
                if (layer.dispatchPress(ctx, m[0], m[1])) {
                    return;
                }
            }
        }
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
