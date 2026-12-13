package com.EyeOfHarmonyBuffer.client.hub.scene;

import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 一个图层：共享同一条<b>入场延迟</b>与命中平面的一组部件。
 *
 * <h3>两个字段，两个职责</h3>
 * <ul>
 *   <li>{@link #order} —— 先后。场景按它升序提交，越小越先画（= 越靠后）。这是
 *       <b>唯一</b>决定遮挡关系的东西（本界面没有深度缓冲）。</li>
 *   <li>{@link #depth} —— 远近。只进投影；也是本层默认的命中反投影平面。</li>
 * </ul>
 * 以前这两件事共用同一个 {@code z}，于是"调浮多高"会意外改掉遮挡关系。
 *
 * <h3>层内也可以分先后</h3>
 * 一个层可以装多个 {@link Slot}，每个槽自带 {@code order} 与 {@code depth}，
 * 构造时按 order 排好序。顶栏就是这样拆成 新闻卡(depth 6) → 面板(depth 10)
 * → 浮空层(depth 14) 三段的 —— 先后由<b>数据</b>保证，不再依赖语句位置。
 */
public final class HubLayer {

    /** 一个可绘制槽位：自己的先后与深度。 */
    public static final class Slot {

        /** 层内先后，越小越先画。 */
        public final int order;
        /** 本槽的投影深度（覆盖层的默认深度）。 */
        public final float depth;
        public final HubPart part;

        public Slot(int order, float depth, HubPart part) {
            this.order = order;
            this.depth = depth;
            this.part = part;
        }
    }

    /** 调试用的名字。 */
    public final String name;
    /** 图层先后（越小越先画）。 */
    public final int order;
    /** 本层默认深度：既进投影，也当命中反投影的平面。 */
    public final float depth;
    /** 开场延迟（0~1 归一化）。 */
    public final float introDelay;

    private final List<Slot> slots;

    public HubLayer(String name, int order, float depth, float introDelay, Slot... slots) {
        this.name = name;
        this.order = order;
        this.depth = depth;
        this.introDelay = introDelay;
        List<Slot> list = new ArrayList<>(slots.length);
        for (Slot s : slots) {
            list.add(s);
        }
        // 层内按 order 升序，保证"提交顺序 = 先后"
        list.sort(Comparator.comparingInt(s -> s.order));
        this.slots = list;
    }

    /** 便捷构造：单槽图层。 */
    public static Slot slot(int order, float depth, HubPart part) {
        return new Slot(order, depth, part);
    }

    public void draw(HubContext ctx) {
        if (ctx.introT < introDelay) {
            return;
        }
        float[] m = ctx.mouseFor(depth);
        float mx = m[0];
        float my = m[1];
        for (Slot s : slots) {
            // 每个槽自己设深度：层内也可以有深度差（顶栏就在用）
            HubDraw.setDepth(s.depth);
            s.part.draw(ctx, mx, my);
        }
    }

    /**
     * 把按下事件分发给本层的部件（层内<b>后画</b>的在上面，先问）。
     *
     * @param x/y 已是本层平面上的布局坐标
     * @return true 表示已被消费
     */
    public boolean dispatchPress(HubContext ctx, float x, float y) {
        for (int i = slots.size() - 1; i >= 0; i--) {
            if (slots.get(i).part.onPress(ctx, x, y)) {
                return true;
            }
        }
        return false;
    }
}
