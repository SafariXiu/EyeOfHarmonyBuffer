package com.EyeOfHarmonyBuffer.client.hub;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.client.hub.anim.HubTween;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import com.EyeOfHarmonyBuffer.client.hub.map.HubMapView;
import com.EyeOfHarmonyBuffer.client.hub.scene.HubContext;
import com.EyeOfHarmonyBuffer.client.hub.scene.HubLayer;
import com.EyeOfHarmonyBuffer.client.hub.scene.HubOrder;
import com.EyeOfHarmonyBuffer.client.hub.scene.HubPart;
import com.EyeOfHarmonyBuffer.client.hub.scene.HubParts;
import com.EyeOfHarmonyBuffer.client.hub.spec.ArcButtonSpec;
import com.EyeOfHarmonyBuffer.client.hub.spec.BottomBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.spec.CardSpec;
import com.EyeOfHarmonyBuffer.client.hub.spec.TopBarSpec;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubDepth;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubMaterial;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubArcButtons;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubBottomBar;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubCard;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubLeftColumn;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubRightColumn;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubBackdrop;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubMapArcs;
import com.EyeOfHarmonyBuffer.client.hub.widget.HubTopBar;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.StatCollector;
import net.minecraft.world.biome.BiomeGenBase;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import java.util.ArrayList;
import java.util.List;

/**
 * Hub 主界面：变换、事件路由、帧编排。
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
        ArcButtonSpec.defaults());
    private final HubTopBar topBar = new HubTopBar(TopBarSpec.defaults());
    private final HubBottomBar bottomBar = new HubBottomBar(
        BottomBarSpec.defaults());

    private final List<HubLayer> layers = new ArrayList<>();
    /** 命中顺序：按 z 从高到低（绘制顺序的逆序不一定等于层高顺序）。 */
    private final List<HubLayer> hitOrder = new ArrayList<>();

    // ==================== 其它 ====================

    /** 打开后的前几 tick 忽略 ESC，防止"打开即关闭"。 */
    private int ignoreCloseTicks = 3;

    /** 入场时长（纳秒）：按下 ESC 到这个面板完全就位。 */
    private static final long INTRO_NANOS = 500_000_000L;
    /** 退场时长（纳秒）：卷回去并缩回中心。 */
    private static final long OUTRO_NANOS = 500_000_000L;

    /** "翻手腕"这个姿态动画占入场时间的比例，剩下的时间给逐模块闪烁。 */
    private static final float INTRO_POSE_PART = 0.62f;
    /** 入场起手的额外俯仰角（度）：叠在基础 30° 上，85° 时几乎侧立。 */
    private static final float INTRO_PITCH_DEG = 55f;
    /** 入场起手的缩放：<b>0 = 真正缩成一个点</b>，然后在动画过程中舒展开。 */
    private static final float INTRO_SCALE = 0f;
    /** 回弹强度：1.70 是经典值。 */
    private static final float INTRO_BACK = 1.7f;

    private long openedAtNanos = System.nanoTime();
    /** 是否正在退场。 */
    private boolean closing;
    /** 退场结束后是"退出到标题"还是"直接关界面"。 */
    private boolean closeToTitle;
    private long closeStartNanos;

    /** 状态行刷新计数（不必每帧读世界）。 */
    private int statusTimer;

    /** 自身绘制耗时统计：用来判断卡顿到底是不是这个界面造成的。 */
    private long frameAccumNanos;
    private int frameCount;
    /** 仪表累计：顶点 / draw call / 字形，随上面那个 120 帧窗口一起结算。 */
    private long statVertices;
    private long statFlushes;
    private long statGlyphs;
    /**
     * 最近 120 帧的自绘耗时（纳秒）。
     *
     * <p>只看平均值会被"偶发卡顿"带偏：如果 p50 是 80 µs、max 是 20 ms，那"平均 560 µs"
     * 就不是"每帧都在算"，而是"偶尔被别的东西卡住"（GC、CPU 抢占、驱动等待）。
     */
    private final long[] frameSamples = new long[120];
    private int frameSampleIdx;
    /** 整个界面生命周期（本次打开）的累计，关闭时一次性打一行 INFO。 */
    private long sessionNanos;
    private long sessionFrames;
    private long sessionVertices;
    private long sessionFlushes;
    private long sessionGlyphs;

    private String statusBiome = "";
    private String statusHeight = "";

    public HubScreen() {
        this.openedAtNanos = System.nanoTime();
        CardSpec cardSpec = CardSpec.defaults();
        // 左列只有上面两张（进度 / 统计）带等高线材质；选项与联机是纯色卡
        CardSpec bareSpec = cardSpec.withMaterial(HubMaterial.NONE);
        for (HubEntry e : HubEntries.left()) {
            boolean textured = !"options".equals(e.id) && !"lan".equals(e.id);
            leftCards.add(new HubCard(e, textured ? cardSpec : bareSpec));
        }
        CardSpec rightSpec = CardSpec.rightColumn();
        for (HubEntry e : HubEntries.right()) {
            rightCards.add(new HubCard(e, rightSpec));
        }
        rightColumn = new HubRightColumn(rightCards);
        leftColumn = new HubLeftColumn(leftCards);

        // 图层在这里注册。两个字段各管一件事：
        //   order —— 先后（遮挡全靠它，见 HubOrder）
        //   depth —— 远近（只进投影，见 HubDepth）
        // 每层可以装多个 part，各自带 order/depth：顶栏就是这么拆成新闻卡/面板/浮空层三段的。
        layers.add(layerAt("mapArcs", HubOrder.MAP_ARCS, HubDepth.MAP_PLANE, HubLayout.RING_CY,
            HubLayer.slot(0, HubDepth.MAP_PLANE, HubParts.of((ctx, mx, my) -> {
                // 这一层的深度是"抬高几像素"（同心圆环），不是叠放次序，所以不参与顺序检查
                HubDraw.pauseOrderCheck();
                HubMapArcs.draw();
                HubDraw.resumeOrderCheck();
            }))));

        layers.add(layer("left", HubOrder.LEFT, HubDepth.LEFT_FRONT,
            HubLayer.slot(0, HubDepth.LEFT_FRONT, HubParts.of((ctx, mx, my) -> leftColumn.draw(mx, my, ctx.introT),
                (ctx, mx, my) -> {
                    int i = leftColumn.findCard(mx, my);
                    if (i < 0) {
                        return false;
                    }
                    activate(leftCards.get(i).entry());
                    return true;
                }))));

        layers.add(layer("right", HubOrder.RIGHT, HubDepth.SLOT_FRONT,
            HubLayer.slot(0, HubDepth.SLOT_FRONT, HubParts.of((ctx, mx, my) -> rightColumn.draw(mx, my, ctx.introT),
                (ctx, mx, my) -> {
                    if (!rightColumn.inViewport(mx, my)) {
                        return false;
                    }
                    rightColumn.beginDrag(mx, my, ctx.mouseGuiY);
                    return true;
                }))));

        layers.add(layerAt("buttons", HubOrder.BUTTONS, HubDepth.BOTTOM_BTN, HubLayout.BOTTOM_BAR_Y - 140f,
            HubLayer.slot(0, HubDepth.BOTTOM_BTN, HubParts.of((ctx, mx, my) -> buttons.draw(mx, my)))));

        // 顶栏三段：新闻卡(6) → 面板元素(10) → 浮空层(14)。
        // 一个图层里混三种深度 —— 先后交给 order、远近交给 depth，互不干扰。
        layers.add(layerAt("top", HubOrder.TOP, HubDepth.PANEL, 0f,
            HubLayer.slot(0, HubDepth.NEWS, HubParts.of((ctx, mx, my) -> topBar.drawNewsLayer(ctx))),
            HubLayer.slot(1, HubDepth.PANEL, HubParts.of((ctx, mx, my) -> topBar.drawPanelLayer(ctx),
                (ctx, mx, my) -> {
                    if (!topBar.hitClose(mx, my)) {
                        return false;
                    }
                    requestClose(false);
                    return true;
                })),
            HubLayer.slot(2, HubDepth.FLOAT, HubParts.of((ctx, mx, my) -> topBar.drawFloatLayer(ctx)))));

        layers.add(layerAt("bottom", HubOrder.BOTTOM, HubDepth.PANEL, HubLayout.BOTTOM_BAR_Y,
            HubLayer.slot(0, HubDepth.PANEL, HubParts.of(
                (ctx, mx, my) -> bottomBar.draw(ctx.mc, mx, my, statusBiome, statusHeight),
                (ctx, mx, my) -> {
                    if (!bottomBar.hitPower(mx, my)) {
                        return false;
                    }
                    requestClose(true);
                    return true;
                }))));

        // 提交顺序 = order 升序。这个界面没有深度缓冲，后画的必然覆盖先画的，
        // 所以 order 就是遮挡关系；depth 只进投影，完全不参与排序。
        // （List.sort 是稳定排序，同 order 时保持注册顺序。）
        layers.sort((a, b) -> Integer.compare(a.order, b.order));

        // 命中顺序 = 绘制顺序的逆序：画得最晚的（视觉最上面）先响应。
        // 以前是"按 depth 降序"，那只是碰巧和逆序相等 —— left/top/bottom 三层 depth 相同，
        // 稳定排序让它们保持注册顺序，于是最下面画的 bottom 反而最后被问。
        hitOrder.clear();
        for (int i = layers.size() - 1; i >= 0; i--) {
            hitOrder.add(layers.get(i));
        }
    }

    /** 无入场延迟的图层。 */
    private static HubLayer layer(String name, int order, float depth,
        HubLayer.Slot... slots) {
        return new HubLayer(name, order, depth, 0f, slots);
    }

    /**
     * 带入场延迟的图层：{@code introY} 决定它在"从上到下"序列里的位置。
     *
     * <p>{@link HubLayer#draw} 里就是一句 {@code introT < introDelay 则不画}，
     * 所以入场时到点直接出现（闪烁、不淡入），退场时倒着消失。
     */
    private static HubLayer layerAt(String name, int order, float depth, float introY,
        HubLayer.Slot... slots) {
        return new HubLayer(name, order, depth, HubLayout.introDelayForY(introY), slots);
    }

    @Override
    public void initGui() {
        layout();
        // 整块界面右移半个右列格宽（视觉配平用；投影里统一处理，所有元素自动跟随）
        HubGlBatch.UI_SHIFT_X = 84f;      // 固定半个"原"右列格宽，不随格子尺寸变化
        HubState.markOpen();
        topBar.onOpen();
        // 预热固定文案的字形：首帧不掉帧，也给玩家名/群系名留出图集空间
        com.EyeOfHarmonyBuffer.client.hub.text.HubFont.prewarm();
        refreshStatus();
        // 打开就拉一次余额，避免首帧显示 0e0
        com.EyeOfHarmonyBuffer.common.hub.HubBalanceNetwork.INSTANCE.sendToServer(
            new com.EyeOfHarmonyBuffer.common.hub.PacketHubBalanceRequest());
        // 首帧就把地图烘出来，避免打开瞬间是一个空圆
        mapView.update(this.mc);
    }

    @Override
    public void onGuiClosed() {
        // 本次打开期间的汇总：一行 INFO，配合 JFR 录制对时间轴用
        if (sessionFrames > 0) {
            com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer.LOGGER.info(
                "[EOHB][hub] session: {} frames, {} us/frame, {} verts/frame, {} flushes/frame, {} glyphs/frame, {} calls/s",
                sessionFrames, sessionNanos / sessionFrames / 1000L, sessionVertices / sessionFrames,
                sessionFlushes / sessionFrames, sessionGlyphs / sessionFrames,
                sessionFrames * 1000L * Math.max(1L, sessionNanos / 1_000_000_000L));
        }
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

    /**
     * 入场/退场进度 0~1。
     *
     * <p>入场时从 0 涨到 1；一旦开始关闭，就从 1 <b>倒放</b>回 0 ——
     * 所有"还没到点就不画"的判断天然变成逆序消失，不需要为退场写第二套逻辑。
     */
    private float introProgress() {
        if (closing) {
            long e = System.nanoTime() - closeStartNanos;
            return Math.max(0f, 1f - e / (float) OUTRO_NANOS);
        }
        long elapsed = System.nanoTime() - openedAtNanos;
        return Math.min(1f, elapsed / (float) INTRO_NANOS);
    }

    /**
     * 入场/退场的整体姿态：<b>旋转为主、缩放为辅</b>。
     *
     * <p>想象把手腕翻过来看表：面板一开始几乎侧立（基础 30° + 55° = 85°），
     * 一路"卷"到正常视角，冲过头一点点再回弹；同时从很小长到正常大小。
     * 退场时 {@code introT} 倒放，同一套曲线把面板卷回去。
     *
     * <p>两个量都写进管线最后一环（{@link HubGlBatch}），所有元素自动参与。
     */
    private static void applyIntroPose(float t) {
        float p = Math.min(1f, Math.max(0f, t) / INTRO_POSE_PART);
        float e = HubTween.easeOutBack(p, INTRO_BACK);
        // e: 0 → 1（中途会超过 1，就是"弹"一下）
        // 注意：写 INTRO_PITCH，不能写 VIEW_PITCH —— 后者是鼠标跟随专用的
        HubGlBatch.INTRO_PITCH = (float) Math.toRadians(INTRO_PITCH_DEG) * (1f - e);
        float s = INTRO_SCALE + (1f - INTRO_SCALE) * e;
        HubGlBatch.VIEW_SCALE = Math.max(0f, Math.min(1.08f, s));
    }

    /** 请求关闭：进入退场状态，结束后才真正离开界面。 */
    private void requestClose(boolean toTitle) {
        if (closing) {
            return;
        }
        closing = true;
        closeToTitle = toTitle;
        closeStartNanos = System.nanoTime();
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

        // 退场动画播完才真正离开：这段时间保持绘制，但不接受任何输入
        if (closing && System.nanoTime() - closeStartNanos >= OUTRO_NANOS) {
            closing = false;
            if (closeToTitle) {
                quitToTitle();
            } else {
                this.mc.displayGuiScreen(null);
            }
            return;
        }
        if (closing) {
            return;
        }

        // 右列每 tick 只处理"松开 / 点击判定 / 甩出初速度"；拖动与惯性走 drawScreen 的 advance()
        HubEntry clicked = rightColumn.tick(mouseGuiY());
        if (clicked != null) {
            activate(clicked);
        }

        if (++statusTimer >= 20) {
            statusTimer = 0;
            refreshStatus();
            // 两个余额都在服务端账本里，每秒问一次（打开时 initGui 已经问过一次）
            com.EyeOfHarmonyBuffer.common.hub.HubBalanceNetwork.INSTANCE.sendToServer(
                new com.EyeOfHarmonyBuffer.common.hub.PacketHubBalanceRequest());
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
        }
        // 用玩家自己的 Y：没有争议（getHeightValue 会跳过 lightOpacity == 0 的方块，
        // 在史莱姆岛那类地形上会报成树冠高度）
        statusHeight = (int) Math.floor(this.mc.thePlayer.posY) + "m";
    }

    // ==================== 绘制 ====================

    // ==================== 视角跟随鼠标 ====================

    /** 最大俯仰角（度）：鼠标在屏幕上下边缘时达到。 */
    private static final float VIEW_PITCH_MAX_DEG = 3f;
    /** 最大偏航角（度）。 */
    private static final float VIEW_YAW_MAX_DEG = 4f;

    /**
     * 让整个界面随鼠标轻微"转"一点 —— 鼠标越靠边，转得越多。
     *
     * <p>只写两个静态字段：{@link HubGlBatch#VIEW_PITCH} / {@link HubGlBatch#VIEW_YAW}。
     * 投影会把它叠加到基础倾角上，于是<b>所有</b>图元（几何、文字、地图圆盘、命中反投影）
     * 自动跟随 —— 以后往界面里加东西不需要各自处理，这是整条管线的最后一环。
     *
     * <p>方向：
     * <ul>
     *   <li>鼠标往上 → 俯仰减小 → 顶边抬起、底边下沉（像抬头看）；</li>
     *   <li>鼠标往左 → 偏航为正 → 左侧靠近观察者（透视下左侧上抬、右侧下沉）。</li>
     * </ul>
     */
    private void applyViewFollow(int mouseX, int mouseY) {
        float nx = clampUnit(mouseX / (float) Math.max(1, this.width) * 2f - 1f);
        float ny = clampUnit(mouseY / (float) Math.max(1, this.height) * 2f - 1f);
        HubGlBatch.VIEW_PITCH = (float) Math.toRadians(VIEW_PITCH_MAX_DEG * ny);
        HubGlBatch.VIEW_YAW = (float) Math.toRadians(-VIEW_YAW_MAX_DEG * nx);
    }

    private static float clampUnit(float v) {
        return v < -1f ? -1f : (v > 1f ? 1f : v);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        long startedAt = System.nanoTime();
        layout();
        // 右列的拖动/惯性/回弹必须按<b>真实帧间隔</b>推进：
        // 以前它们跟 tick 一起跑，60fps 下滚动只有 20fps，拖动一格一格跳。
        if (!closing) {
            rightColumn.advance(mouseGuiY(), scale);
        }
        // 视角跟随 / 整体缩放必须在 begin() 之前写入：uniform 是在 begin 里上传的
        applyViewFollow(mouseX, mouseY);
        float introT = introProgress();
        applyIntroPose(introT);

        // 1) 世界保持可见：默认完全不铺底色（"对着什么就看到什么"）。
        //    只有配置里把"背景压暗百分比"调大于 0 时才铺近黑层。
        if (HubConfig.backdropPercent > 0) {
            int alpha = Math.min(255, HubConfig.backdropPercent * 255 / 100);
            // 颜色取自 HubTheme.BACKDROP 的 RGB，alpha 由配置决定
            HubDraw.rect(0f, 0f, this.width, this.height, (alpha & 0xFF) << 24 | (HubTheme.BACKDROP & 0x00FFFFFF));
        }

        // 2) 设计空间
        GL11.glPushMatrix();
        GL11.glTranslatef(offX, offY, 0f);
        GL11.glScalef(scale, scale, 1f);

        HubContext ctx = new HubContext(
            this.mc, mouseX, mouseY, toDesignX(mouseX), toDesignY(mouseY), introT, scale, offX, offY, this.width,
            this.height);

        // 所有纯色几何收进一个 VBO，整帧一次 draw call
        HubGlBatch.begin(offX, offY, scale, this.width, this.height);

        // 背景 → 地图 → 主环 → 左右两列 → 顶栏 → 底栏
        HubBackdrop.drawGrid();
        mapView.pump();
        HubGlBatch.suspend();
        mapView.draw(this.mc, HubLayout.RING_CX, HubLayout.RING_CY, HubLayout.RING_R, offX, offY, scale, this.width,
            this.height);
        HubGlBatch.resume();

        // 按层的先后绘制（层内共享一个深度平面，鼠标坐标由 ctx 反投影）
        for (HubLayer layer : layers) {
            layer.draw(ctx);
        }

        HubGlBatch.end();
        // 文字延后输出：字体渲染自带提交，塞不进批处理，统一放到最后画（永远在最上层）
        HubText.flushText();

        GL11.glPopMatrix();

        super.drawScreen(mouseX, mouseY, partialTicks);

        // 自身耗时统计：每 120 帧打一次平均，用于判断卡顿归属
        long frameNanos = System.nanoTime() - startedAt;
        frameSamples[frameSampleIdx] = frameNanos;
        if (++frameSampleIdx >= frameSamples.length) {
            frameSampleIdx = 0;
        }
        frameAccumNanos += frameNanos;
        sessionNanos += frameNanos;
        sessionFrames++;
        sessionVertices += HubGlBatch.frameVertices;
        sessionFlushes += HubGlBatch.frameFlushes;
        sessionGlyphs += com.EyeOfHarmonyBuffer.client.hub.text.HubTextRenderer.glyphsThisFrame();
        statVertices += HubGlBatch.frameVertices;
        statFlushes += HubGlBatch.frameFlushes;
        statGlyphs += com.EyeOfHarmonyBuffer.client.hub.text.HubTextRenderer.glyphsThisFrame();
        if (++frameCount >= 120) {
            // 这四个数就是"这一帧干了多少活"的完整画像：
            //   时间 —— 本界面自绘耗时；顶点 —— CPU 侧规模；flush —— draw call 数；字形 —— 文字规模
            long[] sorted = frameSamples.clone();
            java.util.Arrays.sort(sorted);
            long p50 = sorted[sorted.length / 2] / 1000L;
            long p90 = sorted[(int) (sorted.length * 0.9)] / 1000L;
            long max = sorted[sorted.length - 1] / 1000L;
            com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer.LOGGER.debug(
                "[EOHB][hub] ui draw avg {} us/frame (p50 {} / p90 {} / max {}), {} verts, {} flushes, {} glyphs",
                frameAccumNanos / frameCount / 1000L, p50, p90, max, statVertices / frameCount,
                statFlushes / frameCount, statGlyphs / frameCount);
            frameAccumNanos = 0L;
            frameCount = 0;
            statVertices = 0L;
            statFlushes = 0L;
            statGlyphs = 0L;
        }
    }
    // ==================== 输入 ====================

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (closing) {
            return;
        }
        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (ignoreCloseTicks > 0) {
                return;
            }
            requestClose(false);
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
        if (closing) {
            return;
        }

        int gw = Math.max(1, this.mc.displayWidth);
        int gh = Math.max(1, this.mc.displayHeight);
        int mouseGuiX = Mouse.getX() * this.width / gw;
        int mouseGuiY = this.height - Mouse.getY() * this.height / gh - 1;
        HubContext ctx = new HubContext(
            this.mc, mouseGuiX, mouseGuiY, toDesignX(mouseGuiX), toDesignY(mouseGuiY), 1f, scale, offX, offY,
            this.width, this.height);

        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) {
            float[] slot = ctx.mouseFor(HubDepth.SLOT_FRONT);
            if (rightColumn.inViewport(slot[0], slot[1])) {
                rightColumn.wheel(wheel > 0);
            }
        }

        if (Mouse.getEventButtonState() && Mouse.getEventButton() == 0) {
            // 按 z 从高到低问每个层，第一个消费掉的生效 —— 加部件不用改这里
            for (HubLayer layer : hitOrder) {
                float[] m = ctx.mouseFor(layer.depth);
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
