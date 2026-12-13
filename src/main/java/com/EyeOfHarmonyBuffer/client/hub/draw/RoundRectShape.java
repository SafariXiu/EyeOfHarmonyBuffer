package com.EyeOfHarmonyBuffer.client.hub.draw;

import com.EyeOfHarmonyBuffer.client.hub.theme.HubMaterial;

/**
 * 圆角矩形形状。
 *
 * <p>"长大 d"就是圆角半径也加 d —— 这样各层之间是真正等距的（不是简单缩放），
 * 描边绕着圆角也不会变形。
 */
public final class RoundRectShape implements HubShape {

    private final float x;
    private final float y;
    private final float w;
    private final float h;
    private final float r;

    public RoundRectShape(float x, float y, float w, float h, float r) {
        this.x = x;
        this.y = y;
        this.w = w;
        this.h = h;
        this.r = r;
    }

    @Override
    public void fill(int argb) {
        HubDraw.roundRect(x, y, w, h, r, argb);
    }

    @Override
    public void fill(int argb, HubMaterial material) {
        if (material == HubMaterial.GRID) {
            HubDraw.roundRectGrid(x, y, w, h, r, argb);
            return;
        }
        fill(argb);
    }

    @Override
    public HubShape grow(float d) {
        return new RoundRectShape(x - d, y - d, w + d * 2f, h + d * 2f, r + d);
    }

    @Override
    public HubShape translate(float dx, float dy) {
        return new RoundRectShape(x + dx, y + dy, w, h, r);
    }

    @Override
    public void ring(float offset, float width, int argb) {
        // 圆角矩形有距离场，描边是一条指令、且带抗锯齿
        HubDraw.roundRectRing(x - offset, y - offset, w + offset * 2f, h + offset * 2f, r + offset, width, argb);
    }
}
