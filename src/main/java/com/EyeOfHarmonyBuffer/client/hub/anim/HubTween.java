package com.EyeOfHarmonyBuffer.client.hub.anim;

/**
 * 极简补间：一个 float 从当前值平滑过渡到目标值。
 *
 * <p>刻意不做成"全功能动画系统"：P0 只需要 hover 抬升、开场淡入这类
 * 单值过渡，写法越少越好。基于真实时间（{@code System.nanoTime}），
 * 所以掉帧时动画不会拖长，也不依赖世界 tick。
 */
public final class HubTween {

    private float from;
    private float to;
    private long startNanos;
    private long durationNanos;
    private float current;

    public HubTween(float initial) {
        this.from = initial;
        this.to = initial;
        this.current = initial;
        this.durationNanos = 1L;
        this.startNanos = System.nanoTime() - 1L;
    }

    /** 以 durationMs 毫秒过渡到目标值；durationMs <= 0 视为瞬切。 */
    public void to(float target, int durationMs) {
        if (Float.compare(target, this.to) == 0) {
            return;
        }
        this.from = this.current;
        this.to = target;
        if (durationMs <= 0) {
            this.current = target;
            this.from = target;
            this.durationNanos = 1L;
            this.startNanos = System.nanoTime() - 1L;
            return;
        }
        this.durationNanos = durationMs * 1_000_000L;
        this.startNanos = System.nanoTime();
    }

    /** 当前值（每次调用都会推进时间）。 */
    public float get() {
        long elapsed = System.nanoTime() - startNanos;
        if (elapsed >= durationNanos) {
            current = to;
            return current;
        }
        float t = (float) elapsed / (float) durationNanos;
        current = from + (to - from) * easeOutCubic(t);
        return current;
    }

    public float target() {
        return to;
    }

    /** 缓出三次：起步快、收尾稳，适合卡片 hover。 */
    public static float easeOutCubic(float t) {
        float inv = 1f - t;
        return 1f - inv * inv * inv;
    }

    /**
     * 缓出 + <b>过冲</b>（easeOutBack）：先冲过目标再回弹，收尾带一点"弹"。
     *
     * <p>返回值会短暂超过 1（约 1.1），用它驱动角度或缩放就会产生回弹。
     * {@code k} 控过冲幅度：1.70 是经典值，越大弹得越狠。
     */
    public static float easeOutBack(float t, float k) {
        float inv = t - 1f;
        return 1f + (k + 1f) * inv * inv * inv + k * inv * inv;
    }
}
