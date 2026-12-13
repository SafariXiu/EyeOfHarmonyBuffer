package com.EyeOfHarmonyBuffer.client.hub.map;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.util.StatCollector;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;

/**
 * 圆形等高线地图：何时重采、何时烘焙、画成什么样。
 *
 * <h3>为什么烘焙要放到工作线程</h3>
 * 512x512 = 26 万像素，每个像素还要取 4 邻域算坡度。首次执行时 JVM 还没把这些
 * 热点编译出来，跑在解释器里能耗掉<b>秒级</b>时间；如果正好撞上刚进世界、
 * 客户端正在接收区块，表现就是"界面卡住几秒，然后一大堆区块瞬间出现"。
 * 所以：<b>采样留在主线程</b>（要读世界，且只有 1.6 万次查询），
 * <b>烘焙丢到守护线程</b>，只把最终的一次纹理上传留给主线程。
 *
 * <h3>只读承诺</h3>
 * 采样只调用 {@code World.blockExists / getHeightValue / getBlock}：
 * 前两者内部是 {@code chunkExists} 判定，不会触发加载；{@code getBlock} 只在
 * {@code blockExists} 为真时调用。整条链路<b>不加载、不生成、不重建任何区块</b>，
 * 也不改渲染状态以外的世界数据。
 */
public final class HubMapView {

    private static final int MOVE_THRESHOLD = 8;
    private static final int COOLDOWN_TICKS = 20;
    /** 即使玩家不动，也每隔这么多 tick 重采一次（玩家在原地盖东西也要能反映）。 */
    private static final int REFRESH_TICKS = 100;

    private final HubMapTexture texture = new HubMapTexture();
    /** GLSL 330 圆盘渲染器（当前渲染栈下唯一可信的路径）。 */
    private final com.EyeOfHarmonyBuffer.client.hub.gl.HubGlQuad quad = new com.EyeOfHarmonyBuffer.client.hub.gl.HubGlQuad();
    private HubMapData data;
    private int cooldown;

    /** 工作线程产物（volatile：跨线程一次性交接）。 */
    private volatile int[] bakedResult;
    private volatile boolean baking;
    /** 烘焙线程顺手统计的非透明像素数（诊断用）；放在工作线程算，别在主线程扫 26 万像素。 */
    private volatile int bakedVisible;

    /**
     * 烘焙用的<b>常驻</b>守护线程。
     *
     * <p>以前每次重采都 {@code new Thread(...)}：玩家一动就是一秒一个新线程（还要连带
     * 一份线程栈），线程死了就扔。这里用一个单线程池，任务排队、线程复用；
     * 优先级调到最低，别和渲染线程抢 CPU。
     */
    private static final java.util.concurrent.ExecutorService BAKER =
        java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
            Thread t = new Thread(runnable, "EOHB-HubMap-Bake");
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
            return t;
        });

    /** 维度黑名单的解析结果缓存：{@code update()} 每 tick 都问一次，原来每读一次就 split 一次。 */
    private static String blacklistKey;
    private static int[] blacklistDims = new int[0];
    /** 是否已有可画的像素（纹理上传完成）。 */
    private boolean hasPixels;
    private long lastBakeMs = -1L;
    private boolean loggedFirst;
    /** 上次采样时的世界时间，用于静止刷新。 */
    private long lastSampleTime;
    /** 当前维度是否在地图黑名单里。 */
    private boolean dimensionBlocked;

    public static int viewRadiusBlocks(Minecraft mc) {
        if (mc == null || mc.gameSettings == null) {
            return 12 * 16;
        }
        int chunks = Math.max(4, Math.min(16, mc.gameSettings.renderDistanceChunks));
        return chunks * 16;
    }

    public void close() {
        quad.close();
        texture.delete();
        data = null;
        bakedResult = null;
        hasPixels = false;
        cooldown = 0;
        lastSampleTime = 0L;
    }

    /** 每 tick 调用。 */
    public void update(Minecraft mc) {
        if (!HubConfig.mapEnabled) {
            return;
        }
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            return;
        }
        if (cooldown > 0) {
            cooldown--;
        }

        pump();

        if (isDimensionBlocked(mc)) {
            dimensionBlocked = true;
            return;
        }
        dimensionBlocked = false;

        if (baking || cooldown > 0) {
            return;
        }

        int cx = (int) Math.floor(mc.thePlayer.posX);
        int cz = (int) Math.floor(mc.thePlayer.posZ);
        long now = mc.theWorld.getTotalWorldTime();
        boolean need = data == null || Math.abs(cx - data.centerX) > MOVE_THRESHOLD
            || Math.abs(cz - data.centerZ) > MOVE_THRESHOLD
            || now - lastSampleTime >= REFRESH_TICKS;
        if (!need) {
            return;
        }

        lastSampleTime = now;
        data = HubMapData.sample(mc.theWorld, cx, cz, viewRadiusBlocks(mc),
            (int) Math.floor(mc.thePlayer.posY));
        if (!loggedFirst) {
            loggedFirst = true;
            int valid = 0;
            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (int v : data.height) {
                if (v >= 0) {
                    valid++;
                    min = Math.min(min, v);
                    max = Math.max(max, v);
                }
            }
            EyeOfHarmonyBuffer.LOGGER.debug(
                "[EOHB][hub] map sample @({},{}) dim={} r={} valid={}/{} h=[{},{}]", cx, cz, data.dimensionId,
                data.radiusBlocks, valid, data.height.length, valid == 0 ? -1 : min, valid == 0 ? -1 : max);
        }
        startBake(data);
        cooldown = COOLDOWN_TICKS;
    }

    /**
     * 把工作线程烘焙好的像素上传到纹理。
     *
     * <p><b>同时从 {@code updateScreen} 与 {@code drawScreen} 调用</b>：前者在单人暂停时的
     * 调用路径依赖原版实现细节（不一定每 tick 都跑），而 {@code drawScreen} 一定每帧都跑。
     * 两边都调一次就不会出现"烘焙好了但永远传不上去、界面一直停在占位图"。
     */
    public void pump() {
        int[] done = bakedResult;
        if (done == null) {
            return;
        }
        bakedResult = null;
        texture.upload(done);
        hasPixels = true;
        EyeOfHarmonyBuffer.LOGGER.debug("[EOHB][hub] map baked in {}ms (async), tex={}, visible={}/{}", lastBakeMs,
            texture.id(), bakedVisible, done.length);
    }

    /**
     * 维度黑名单：某些维度（空间站、纯虚空、特殊玩法图）画地形图没有意义，
     * 或者地形数据对它们不成立。配置里用逗号分隔的维度 id 排除。
     */
    private boolean isDimensionBlocked(Minecraft mc) {
        String list = HubConfig.mapDimensionBlacklist;
        if (list == null || list.trim().isEmpty()) {
            return false;
        }
        if (!list.equals(blacklistKey)) {
            blacklistKey = list;
            blacklistDims = parseBlacklist(list);
        }
        int dim = mc.theWorld.provider.dimensionId;
        for (int blocked : blacklistDims) {
            if (blocked == dim) {
                return true;
            }
        }
        return false;
    }

    /** "0, -1, 7" -> {0, -1, 7}；写错的项直接忽略，不影响其它维度。 */
    private static int[] parseBlacklist(String list) {
        String[] parts = list.split(",");
        int[] out = new int[parts.length];
        int n = 0;
        for (String part : parts) {
            String s = part.trim();
            if (s.isEmpty()) {
                continue;
            }
            try {
                out[n++] = Integer.parseInt(s);
            } catch (NumberFormatException ignored) {
                // 配置写错就忽略这一项
            }
        }
        int[] trimmed = new int[n];
        System.arraycopy(out, 0, trimmed, 0, n);
        return trimmed;
    }

    private void startBake(HubMapData snapshot) {
        baking = true;
        BAKER.execute(() -> {
            long t0 = System.nanoTime();
            try {
                int[] pixels = HubMapBaker.bakePixels(snapshot, HubMapTexture.SIZE, HubConfig.mapGrayscale);
                int visible = 0;
                for (int p : pixels) {
                    if ((p >>> 24) != 0) {
                        visible++;
                    }
                }
                bakedVisible = visible;
                lastBakeMs = (System.nanoTime() - t0) / 1_000_000L;
                bakedResult = pixels;
            } catch (Throwable t) {
                EyeOfHarmonyBuffer.LOGGER.error("[EOHB][hub] map bake failed", t);
            } finally {
                baking = false;
            }
        });
    }

    /**
     * 画圆盘 + 玩家箭头。
     *
     * @param cx/cy/radius 设计空间下的圆心与半径
     * @param offX/offY/scale/frameW/frameH 设计空间 -> GUI 的变换（由 HubScreen 传入）
     */
    public void draw(Minecraft mc, float cx, float cy, float radius, float offX, float offY, float scale, float frameW,
        float frameH) {
        if (!HubConfig.mapEnabled) {
            return;
        }
        if (dimensionBlocked) {
            return;
        }
        if (!hasPixels || data == null || !texture.ready()) {
            // 明确画一个"还没好"的占位，避免让人误以为是地形太平台
            HubDraw.circle(cx, cy, radius, 0x40101512, 64);
            HubText.textCentered(StatCollector.translateToLocal("EOHB_Hub_MapLoading"), cx,
                cy - HubTheme.FONT_BODY * 0.5f, HubTheme.FONT_BODY, HubTheme.TEXT_DIM);
            return;
        }
        // 视口开窗：把"玩家在纹理里的位置"摆到 uv = 0.5
        // —— 于是箭头钉在盘心不动，移动由地图平移来表达。
        // 两次重采之间最多漂 8 格（MOVE_THRESHOLD），uv 略微越界，
        // 由纹理的 GL_CLAMP 兜住，落在圆盘最外圈、被暗角盖掉。
        float span = Math.max(1f, data.spanBlocks);
        float fx = (float) ((mc.thePlayer.posX - data.startX) / span);
        float fz = (float) ((mc.thePlayer.posZ - data.startZ) / span);
        float u0 = fx - 0.5f;
        float v0 = fz - 0.5f;
        float u1 = fx + 0.5f;
        float v1 = fz + 0.5f;


        if (quad.ready()) {
            // GLSL 路径：圆形裁切与边缘抗锯齿都在片元着色器里完成
            quad.drawDisc(cx, cy, radius, texture.id(), 0xFFFFFFFF, offX, offY, scale, frameW, frameH, u0, v0, u1, v1);
        } else {
            // 着色器不可用时的退路（已知在这套渲染栈下很可能不可见）
            HubDraw.circleTextured(cx, cy, radius, texture.id(), 128, 0xFFFFFFFF);
        }
        // 圆盘由 HubGlQuad 画，它的 uZ 固定是 0；箭头走 HubGlBatch，用的是 currentZ。
        // currentZ 是跨帧残留的静态量（begin() 不重置它），于是箭头会带着上一帧
        // 某个部件的层深被"抬"起来：p.z = z * DEPTH_GAIN，屏幕抬升 = p.z * sin(倾角) ——
        // 30° 倾角、层深 12 时就是 84 像素，表现为"箭头不在中心、严重偏北"。
        // 所以画标记前必须显式归零，画完再还原。
        float prevZ = com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch.depth();
        HubDraw.setDepth(0f);
        drawPlayerMarker(mc, cx, cy);
        HubDraw.setDepth(prevZ);
    }

    /**
     * 玩家箭头：<b>位置钉死在盘心</b>，只表达朝向。
     *
     * <p>地图那边用 uv 开窗把"玩家在纹理里的位置"摆到 uv=0.5，
     * 所以这里不再需要任何世界坐标换算 —— 换算越少，越不会偏。
     */
    private void drawPlayerMarker(Minecraft mc, float cx, float cy) {
        if (data == null || mc.thePlayer == null) {
            return;
        }
        float sx = cx;
        float sy = cy;

        double yaw = Math.toRadians(mc.thePlayer.rotationYaw);
        float dirX = (float) -Math.sin(yaw);
        float dirY = (float) Math.cos(yaw);
        float perpX = -dirY;
        float perpY = dirX;

        float len = 24f;
        float wid = 12f;
        float tipX = sx + dirX * len;
        float tipY = sy + dirY * len;
        float b1X = sx - dirX * len * 0.6f + perpX * wid;
        float b1Y = sy - dirY * len * 0.6f + perpY * wid;
        float b2X = sx - dirX * len * 0.6f - perpX * wid;
        float b2Y = sy - dirY * len * 0.6f - perpY * wid;

        HubDraw.triangle(tipX, tipY, b1X, b1Y, b2X, b2Y, 0xCC000000);
        float k = 0.72f;
        HubDraw.triangle(sx + (tipX - sx) * k, sy + (tipY - sy) * k, sx + (b1X - sx) * k, sy + (b1Y - sy) * k,
            sx + (b2X - sx) * k, sy + (b2Y - sy) * k, HubTheme.ACCENT);
    }
}
