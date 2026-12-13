package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.theme.HubMaterial;

/**
 * 一个<b>可派生</b>的形状。
 *
 * <p>卡片的组成不是"几个手画的矩形"，而是"一个形状 + 若干层派生壳"：
 * <pre>
 *   形状本身          → 面板
 *   形状下移 N        → 侧面（灰板）
 *   形状外扩 gap      → 空隙（不画，露出背景）
 *   形状外扩 gap+w/2  → 描边
 * </pre>
 * 这些关系由形状自己算，调用方只声明"要什么"，不再散落一堆 +7f / -1.5f。
 *
 * <p>左右两列的区别被完全收进实现里：右列是 {@link RoundRectShape}（走 SDF，
 * 一条指令就能描边），左列是 {@link RoundedQuadShape}（斜四边形 + 圆角，描边沿多边形外扩）。
 * 卡片渲染代码对两者完全一致。
 */
public interface HubShape {

    /** 填充本形状。 */
    void fill(int argb);

    /**
     * 带<b>程序化材质</b>的填充。
     *
     * <p>默认退化成普通填充：材质是片元着色器按"局部坐标"生成的，形状得能提供这个坐标。
     * 已实现：{@link RoundRectShape}（细网格）、{@link ArcButtonShape}（细网格 / 等高线）、
     * {@link RoundedQuadShape}（等高线）。
     */
    default void fill(int argb, HubMaterial material) {
        fill(argb);
    }

    /** 向外扩张 d（负值向内），返回新形状。 */
    HubShape grow(float d);

    /** 平移。 */
    HubShape translate(float dx, float dy);

    /**
     * 在本形状外侧 offset 处画一圈宽 width 的描边（中线距本形状 offset）。
     *
     * <p>offset 通常取"空隙 + width/2"，这样描边与本体之间正好留出 offset - width/2 的空。
     */
    void ring(float offset, float width, int argb);
}
