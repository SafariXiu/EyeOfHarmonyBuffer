package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;
import com.EyeOfHarmonyBuffer.client.hub.draw.HubText;
import com.EyeOfHarmonyBuffer.client.hub.theme.HubTheme;

/**
 * 新闻卡的轮播：7 条占位新闻 + 卡片下方的指示条 + 页面内的点阵扫描条。
 *
 * <h3>轮播</h3>
 * 每 {@link #DWELL_MS} 换一条，切换用 {@link #SLIDE_MS} 的滑动过渡。
 * 正常前进是"条带左移一格"；从最后一条回到第一条时<b>反向快速回卷</b>——
 * 条带整体右移 6 格，于是屏幕上会依次闪过 6、5…2，最后停在 1。
 *
 * <h3>计时</h3>
 * 所有时间都由 {@link #update()} 里的增量累加，而 {@code update()} 只在界面绘制时被调用，
 * 所以<b>关掉界面自动暂停</b>；{@link #onOpen()} 重置时间基准，重新打开时从停下的进度继续。
 *
 * <h3>扫描条</h3>
 * 横向 {@link #SCAN_BAND_H} 高的点阵带，从页面下沿往上扫；{@link #SCAN_VISIBLE_MS} 走完全程，
 * 剩下的时间藏在页面之外（被蒙版裁掉、看不见）。点阵本身是<b>动态的</b>：
 * 每帧按格子哈希抖动位置/大小/亮度，左右两端逐渐收缩变淡，只有中间约 80% 清晰可见。
 */
public final class HubNewsCarousel {

    /** 占位新闻：{标题, 正文, 补充}。 */
    private static final String[][] NEWS = {
        { "终末地工业简报", "新增两条产线已上线", "今日 08:00 起执行" },
        { "塔罗斯-2 监测", "西侧裂谷出现异常读数", "已派员前往核查" },
        { "源石技艺研究", "第三代萃取流程通过验证", "良品率提升 12%" },
        { "轨道物流通报", "第 4 号货运通道恢复", "运力回到满负荷" },
        { "前线记录", "第 7 号信标重新点亮", "周边威胁等级下降" },
        { "工厂安全通告", "RBMK 冷却回路检修", "预计 6 小时完成" },
        { "协议核心更新", "新增两条自动化配方", "详见配方检索" },
    };

    /** 每条停留时间。 */
    private static final long DWELL_MS = 7000L;
    /** 切换滑动时长。 */
    private static final long SLIDE_MS = 200L;

    /** 扫描条总周期 / 其中可见的时长。 */
    private static final long SCAN_CYCLE_MS = 6000L;
    private static final long SCAN_VISIBLE_MS = 4000L;
    /**
     * 扫描带高度（横向条带）。
     *
     * <p>按页面高度的 ~1/10 给：页面缩到 60 高之后，10px 就占 1/6 了，所以收到 6。
     */
    private static final float SCAN_BAND_H = 9f;
    /** 点阵：格子间距 / 基准点大小 / 基准不透明度。 */
    private static final float DOT_STEP = 3.75f;
    private static final float DOT_SIZE = 1.05f;
    private static final float DOT_ALPHA = 0.30f;
    /** 两端收缩：线段中间 ±{@link #EDGE_IN} 内满强度，到 ±{@link #EDGE_OUT} 收成 0。 */
    private static final float EDGE_IN = 0.40f;
    private static final float EDGE_OUT = 0.50f;
    /** 点阵"沸腾"速度（帧/秒）：越大抖得越欢。 */
    private static final float DOT_FPS = 7f;

    /** 指示条：高度 / 块间距。 */
    private static final float BAR_H = 6f;
    private static final float BAR_GAP = 6f;
    /** 非当前块：灰色半透明；当前块：不透明亮黄。 */
    private static final int BAR_IDLE = 0x66FFFFFF;
    private static final int BAR_ACTIVE = 0xFFFFEF00;

    // ---- 内容排版（相对<b>页面</b>左上角） ----
    private static final float TEXT_X = 18f;
    private static final float TEXT_TITLE_Y = 9f;
    private static final float TEXT_LINE1_Y = 36f;
    private static final float TEXT_LINE2_Y = 55.5f;
    private static final float TEXT_TITLE_SIZE = 21f;
    private static final float TEXT_LINE_SIZE = 16.5f;
    /** 文字最多铺到这里（右边留给缩略图框）。 */
    private static final float TEXT_RIGHT = 294f;

    /** 当前条目。 */
    private int index;
    /** 滑动目标条目。 */
    private int next = 1;
    /** 条带位置（0..6，滑动时是小数）。 */
    private float pos;
    /** 当前条目已停留秒数。 */
    private float dwell;
    /** 滑动进度 0..1；负数表示没在滑。 */
    private float slide = -1f;
    private float slideFrom;
    private float slideTo;
    /** 计时基准 + 累计时钟（秒）。 */
    private long lastNanos;
    private float clock;

    /** 界面打开时调用：重置时间基准，避免把关闭期间的空档算进去。 */
    public void onOpen() {
        lastNanos = System.nanoTime();
    }

    /** 每帧推进一次（只在界面绘制时调用 → 关掉界面自然暂停）。 */
    public void update() {
        long now = System.nanoTime();
        float dt = (now - lastNanos) / 1.0e9f;
        lastNanos = now;
        if (dt < 0f) {
            dt = 0f;
        }
        if (dt > 0.25f) {
            dt = 0.25f;                 // 卡顿时不要把动画一口气跳过去
        }
        clock += dt;

        if (slide >= 0f) {
            slide += dt * 1000f / SLIDE_MS;
            if (slide >= 1f) {
                slide = -1f;
                index = next;
                pos = index;
            } else {
                pos = slideFrom + (slideTo - slideFrom) * ease(slide);
            }
        } else {
            dwell += dt;
            if (dwell * 1000f >= DWELL_MS) {
                dwell = 0f;
                slideFrom = pos;
                next = (index + 1) % NEWS.length;
                slideTo = next;
                slide = 0f;
            }
        }
    }

    /** 缓出：200ms 里前段快、末段稳。 */
    private static float ease(float t) {
        float m = 1f - t;
        return 1f - m * m * m;
    }

    /**
     * 画整块内容。
     *
     * @param x    页面左上角（已经缩进黑框和黄框内侧）
     * @param barX 指示条左端 / {@code barY} 指示条上沿 / {@code barW} 指示条总宽
     */
    public void draw(float x, float y, float w, float h, float barX, float barY, float barW) {
        // 1) 滑动的内容：按条带位置画 7 条，裁到文字区
        HubText.setClip(x, y, x + TEXT_RIGHT, y + h);
        for (int i = 0; i < NEWS.length; i++) {
            float ix = x + (i - pos) * w;
            if (ix >= x + TEXT_RIGHT || ix + w <= x) {
                continue;
            }
            drawItem(NEWS[i], ix, y);
        }
        HubText.clearClip();

        // 2) 扫描条（裁在内容区内，越界就像右边栏那样被蒙版丢掉）
        drawScan(x, y, w, h);

        // 3) 指示条（在卡片外侧下方）
        drawBar(barX, barY, barW);
    }

    private static void drawItem(String[] item, float ix, float y) {
        HubText.text(item[0], ix + TEXT_X, y + TEXT_TITLE_Y, TEXT_TITLE_SIZE, HubTheme.WHITE);
        HubText.text(item[1], ix + TEXT_X, y + TEXT_LINE1_Y, TEXT_LINE_SIZE, HubTheme.TEXT_DIM);
        HubText.text(item[2], ix + TEXT_X, y + TEXT_LINE2_Y, TEXT_LINE_SIZE, HubTheme.TEXT_DIM);
    }

    /** 动态点阵扫描带：从页面下沿往上走，两端收缩，走完藏进蒙版。 */
    private void drawScan(float x, float y, float w, float h) {
        float cycle = SCAN_CYCLE_MS / 1000f;
        float visible = SCAN_VISIBLE_MS / 1000f;
        float t = (clock % cycle) / visible;
        if (t >= 1f) {
            return;                      // 末尾 2 秒：已经在页面上方，看不见
        }
        float bandTop = y + h - t * (h + SCAN_BAND_H);
        int frame = (int) Math.floor(clock * DOT_FPS);

        HubDraw.setMask(x, y, x + w, y + h);
        int row = 0;
        for (float gy = 0f; gy < SCAN_BAND_H; gy += DOT_STEP) {
            float stagger = (row & 1) == 0 ? 0f : DOT_STEP * 0.5f;
            int col = 0;
            for (float gx = stagger; gx < w; gx += DOT_STEP) {
                float u = gx / w;
                float edge = 1f - smoothstep(EDGE_IN, EDGE_OUT, Math.abs(u - 0.5f));
                if (edge <= 0.02f) {
                    col++;
                    continue;
                }
                float h1 = hash(col * 1.3f, row * 7.7f + frame * 3.1f);
                float h2 = hash(col * 5.1f + 11f, row * 2.3f + frame * 1.7f);
                float h3 = hash(col * 2.7f + 3f, row * 9.1f + frame * 5.3f);
                float size = DOT_SIZE * (0.55f + 0.9f * h1) * edge;
                if (size < 0.25f) {
                    col++;
                    continue;
                }
                float alpha = DOT_ALPHA * edge * (0.35f + 0.65f * h2);
                int color = ((int) (alpha * 255f) << 24) | 0x00FFFFFF;
                float jx = (h3 - 0.5f) * 2.7f;
                float jy = (h2 - 0.5f) * 2.1f;
                HubDraw.rect(x + gx + jx, bandTop + gy + jy, size, size, color);
                col++;
            }
            row++;
        }
        HubDraw.clearMask();
    }

    /** 指示条：7 块等宽 + 等距 4px 缝，当前块亮黄不透明。 */
    private void drawBar(float barX, float barY, float barW) {
        float blockW = (barW - BAR_GAP * (NEWS.length - 1)) / NEWS.length;
        int active = Math.round(pos);
        for (int i = 0; i < NEWS.length; i++) {
            float bx = barX + i * (blockW + BAR_GAP);
            HubDraw.rect(bx, barY, blockW, BAR_H, i == active ? BAR_ACTIVE : BAR_IDLE);
        }
    }

    /**
     * 便宜哈希：0..1。
     *
     * <p>原来用 {@code Math.sin} 做伪随机——扫描带一帧约有 420 个点、每点 3 次，
     * 就是一帧 1200 多次三角函数。这里换成整数位运算，分布一样、开销几乎为零。
     */
    private static float hash(float x, float y) {
        int ix = (int) (x * 64f);
        int iy = (int) (y * 64f);
        int h = ix * 73856093 ^ iy * 19349663;
        h ^= h >>> 13;
        h *= 0x5bd1e995;
        h ^= h >>> 15;
        return (h & 0xFFFF) / 65535f;
    }

    private static float smoothstep(float a, float b, float x) {
        float t = Math.max(0f, Math.min(1f, (x - a) / (b - a)));
        return t * t * (3f - 2f * t);
    }
}
