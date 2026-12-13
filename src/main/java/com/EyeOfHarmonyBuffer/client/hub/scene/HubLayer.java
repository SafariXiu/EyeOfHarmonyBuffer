package com.EyeOfHarmonyBuffer.client.hub.scene;

import com.EyeOfHarmonyBuffer.client.hub.draw.HubDraw;

import java.util.List;

/**
 * 一个组：共享同一个<b>层深度</b>（命中平面）与默认绘制深度的若干部件。
 *
 * <p>为什么要有"组"：
 * <ul>
 *   <li><b>命中平面统一</b>：同一组的部件都在同一个深度上，鼠标反投影只算一次</li>
 *   <li><b>整体调优</b>：想整组上移/换层/加动效，只改这一个对象，不用追着各部件改</li>
 *   <li><b>顺序显式</b>：层的先后就是绘制顺序，不再隐含在 HubScreen 的调用次序里</li>
 * </ul>
 */
public final class HubLayer {

    /** 调试用的名字。 */
    public final String name;
    /** 命中平面深度（与绘制时的 z 保持一致，否则点不准）。 */
    public final float z;
    private final List<HubPart> parts;
    /** 开场延迟（秒）。0 表示跟根节点同步。 */
    public final float introDelay;

    public HubLayer(String name, float z, List<HubPart> parts) {
        this(name, z, parts, 0f);
    }

    public HubLayer(String name, float z, List<HubPart> parts, float introDelay) {
        this.name = name;
        this.z = z;
        this.parts = parts;
        this.introDelay = introDelay;
    }

    public void draw(HubContext ctx) {
        if (ctx.introT < introDelay) {
            return;
        }
        HubDraw.setZ(z);
        // 先把坐标取成局部量：ctx.mouseFor(z) 返回的是<b>共享数组</b>，
        // 某个部件若在 draw() 里问了别的深度平面（例如顶栏要按 Z_FLOAT 反投影），
        // 这个数组会被就地覆盖，后面的部件就会拿到错的鼠标坐标。
        float[] m = ctx.mouseFor(z);
        float mx = m[0];
        float my = m[1];
        for (HubPart p : parts) {
            p.draw(ctx, mx, my);
        }
    }

    /**
     * 把按下事件分发给本层的部件（同层内后加的在上，先问）。
     *
     * @param x/y 已是本层平面上的布局坐标
     * @return true 表示已被消费
     */
    public boolean dispatchPress(HubContext ctx, float x, float y) {
        for (int i = parts.size() - 1; i >= 0; i--) {
            if (parts.get(i).onPress(ctx, x, y)) {
                return true;
            }
        }
        return false;
    }
}
