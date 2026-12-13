package com.EyeOfHarmonyBuffer.client.hub.gl;

import com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer;

import java.util.HashSet;
import java.util.Set;

/**
 * 调试期不变量检查：<b>提交顺序必须按层深升序</b>。
 *
 * <h3>为什么需要它</h3>
 * 这个界面没有深度缓冲，遮挡完全由"画的先后"决定。层深 {@code z} 只在投影里换位置和大小，
 * <b>不参与</b>遮挡判定。所以一旦"后提交的图元层深更低、却在屏幕上压在前面那个身上"，
 * 遮挡就会画错 —— 而这种错通常藏在两个不重叠的元素之间，肉眼看不见，
 * 直到某天布局一改才露出来。
 *
 * <h3>它怎么判</h3>
 * 每次 {@code setDepth()} 或 {@code flush()} 就把"上一段同层深的几何"封口，扫出它的设计空间包围盒；
 * 一帧结束时两两比较：若 A 先提交、{@code z} 更高、包围盒重叠面积够大，就报一条 warning
 * （同一条只报一次，避免刷屏）。
 *
 * <p>包围盒是<b>保守</b>的：设计空间重叠不等于屏幕上重叠，所以加了重叠面积阈值；
 * 剩下的仍可能是误报，看到 warning 请对着实际画面确认。
 *
 * <h3>开销</h3>
 * 发布版<b>零开销</b>：{@link #ENABLED} 是 {@code static final false}，JIT 会把所有分支整段消掉。
 * 打开方式：{@code -Deohb.hub.drawOrder=true}。
 *
 * <h3>覆盖不到的两种情况</h3>
 * <ul>
 *   <li><b>文字</b>：走 {@code HubText} 的队列，在几何全部画完之后统一输出
 *       （"文字永远在最上层"是刻意的），不参与顺序比较；</li>
 *   <li><b>逐顶点 z 的图元</b>（左列/新闻卡的排线，走 {@code quadZ}）：整段按当时的
 *       "当前层深"记录，不做逐顶点判据。</li>
 * </ul>
 *
 * <p>另有 {@link #pause(int)} / {@link #resume(int, float)}：给"z 只表示视觉抬升"的装饰段用
 * （见 {@code HubMapArcs} —— 同心圆环，包围盒全重叠但形状互不相交，按叠放次序检查只会误报）。
 */
final class HubDrawOrderCheck {

    private static final boolean ENABLED = Boolean.getBoolean("eohb.hub.drawOrder");

    /** 一帧最多记录多少段同层深几何。 */
    private static final int MAX_RUNS = 256;
    /** 重叠面积 / 较小包围盒面积 超过这个值才认定"真的压住了"。 */
    private static final float OVERLAP_RATIO = 0.05f;
    /** 层深判等容差。 */
    private static final float Z_EPS = 1.0e-4f;

    private static final float[] RUN_Z = new float[MAX_RUNS];
    private static final float[] RUN_X0 = new float[MAX_RUNS];
    private static final float[] RUN_Y0 = new float[MAX_RUNS];
    private static final float[] RUN_X1 = new float[MAX_RUNS];
    private static final float[] RUN_Y1 = new float[MAX_RUNS];
    private static int runs;

    private static boolean frameActive;
    private static boolean suspended;
    private static boolean runOpen;
    private static float curDepth;
    private static int curStart;

    private static final Set<String> REPORTED = new HashSet<>();
    private static boolean overflowReported;

    private HubDrawOrderCheck() {}

    /**
     * 一帧开始。{@code startZ} 是 {@code HubGlBatch} 帧首的层深（脏数据会被 {@code begin()} 归零），
     * 必须先开一段，否则"第一个 setDepth 之前就画出去"的几何（背景网格）不会被记录。
     */
    static void frameStart(float startDepth) {
        if (!ENABLED) {
            return;
        }
        frameActive = true;
        suspended = false;
        runs = 0;
        curDepth = startDepth;
        curStart = 0;
        runOpen = true;
    }

    /**
     * 暂停记录：有些图层的 {z} 是<b>视觉抬升</b>而不是叠放次序（典型是 HubMapArcs —— 同心圆环，
     * 每个环独立用 z 调"抬高几像素"，包围盒却全部重叠）。这些区域不参与检查，
     * 否则会有成片的误报，把真正的问题淹掉。
     */
    static void pause(int cursor) {
        if (!ENABLED || !frameActive) {
            return;
        }
        closeRun(cursor);
        runOpen = false;
        suspended = true;
    }

    static void resume(int cursor, float depth) {
        if (!ENABLED || !frameActive) {
            return;
        }
        suspended = false;
        curDepth = depth;
        curStart = cursor;
        runOpen = true;
    }

    /** {@code HubGlBatch.setDepth()} 调用：封存上一段，开始一段新的。 */
    static void depthChanged(float depth, int cursor) {
        if (!ENABLED || !frameActive || suspended) {
            return;
        }
        closeRun(cursor);
        curDepth = depth;
        curStart = cursor;
        runOpen = true;
    }

    /** {@code HubGlBatch.flush()} 之前调用：这一批顶点写完了，先封口；之后 DATA 从 0 重新写。 */
    static void beforeFlush(int cursor) {
        if (!ENABLED || !frameActive || suspended) {
            return;
        }
        closeRun(cursor);
        curStart = 0;
        runOpen = true;
    }

    static void frameEnd() {
        if (!ENABLED || !frameActive) {
            return;
        }
        frameActive = false;
        runOpen = false;
        for (int i = 0; i < runs; i++) {
            for (int j = i + 1; j < runs; j++) {
                if (RUN_Z[j] >= RUN_Z[i] - Z_EPS) {
                    continue;
                }
                float ix0 = Math.max(RUN_X0[i], RUN_X0[j]);
                float iy0 = Math.max(RUN_Y0[i], RUN_Y0[j]);
                float ix1 = Math.min(RUN_X1[i], RUN_X1[j]);
                float iy1 = Math.min(RUN_Y1[i], RUN_Y1[j]);
                if (ix1 <= ix0 || iy1 <= iy0) {
                    continue;
                }
                float inter = (ix1 - ix0) * (iy1 - iy0);
                float areaI = (RUN_X1[i] - RUN_X0[i]) * (RUN_Y1[i] - RUN_Y0[i]);
                float areaJ = (RUN_X1[j] - RUN_X0[j]) * (RUN_Y1[j] - RUN_Y0[j]);
                float smaller = Math.min(areaI, areaJ);
                if (smaller <= 0f || inter / smaller < OVERLAP_RATIO) {
                    continue;
                }
                String key = key(RUN_Z[i], RUN_X0[i], RUN_Y0[i], RUN_X1[i], RUN_Y1[i]) + "|"
                    + key(RUN_Z[j], RUN_X0[j], RUN_Y0[j], RUN_X1[j], RUN_Y1[j]);
                if (!REPORTED.add(key)) {
                    continue;
                }
                EyeOfHarmonyBuffer.LOGGER.warn(
                    "[EOHB][hub] 层深倒序：先画的 z={} [{}..{}]x[{}..{}] 被后画的 z={} [{}..{}]x[{}..{}] 压住"
                        + "（重叠 {}%，实际遮挡会是错的）",
                    RUN_Z[i], RUN_X0[i], RUN_Y0[i], RUN_X1[i], RUN_Y1[i],
                    RUN_Z[j], RUN_X0[j], RUN_Y0[j], RUN_X1[j], RUN_Y1[j],
                    Math.round(inter / smaller * 100f));
            }
        }
    }

    private static void closeRun(int end) {
        if (!runOpen) {
            return;
        }
        runOpen = false;
        int stride = HubGlBatch.FLOATS_PER_VERT;
        if (end <= curStart) {
            return;
        }
        float x0 = Float.MAX_VALUE;
        float y0 = Float.MAX_VALUE;
        float x1 = -Float.MAX_VALUE;
        float y1 = -Float.MAX_VALUE;
        for (int i = curStart; i < end; i += stride) {
            float x = HubGlBatch.DATA[i];
            float y = HubGlBatch.DATA[i + 1];
            if (x < x0) {
                x0 = x;
            }
            if (x > x1) {
                x1 = x;
            }
            if (y < y0) {
                y0 = y;
            }
            if (y > y1) {
                y1 = y;
            }
        }
        if (runs >= MAX_RUNS) {
            if (!overflowReported) {
                overflowReported = true;
                EyeOfHarmonyBuffer.LOGGER.warn(
                    "[EOHB][hub] 层深顺序检查：单帧超过 {} 段，后面的不再记录（该帧结果不完整）", MAX_RUNS);
            }
            return;
        }
        RUN_Z[runs] = curDepth;
        RUN_X0[runs] = x0;
        RUN_Y0[runs] = y0;
        RUN_X1[runs] = x1;
        RUN_Y1[runs] = y1;
        runs++;
    }

    private static String key(float z, float x0, float y0, float x1, float y1) {
        return z + ":" + Math.round(x0) + "," + Math.round(y0) + "," + Math.round(x1) + "," + Math.round(y1);
    }
}
