package com.EyeOfHarmonyBuffer.client.hub.scene;

import com.EyeOfHarmonyBuffer.client.hub.gl.HubGlBatch;
import net.minecraft.client.Minecraft;

/**
 * 一帧的绘制上下文：把"这一帧是什么状态"打包传给所有部件。
 *
 * <p>它解决两件事：
 * <ol>
 *   <li><b>鼠标坐标按图层反投影</b>：界面有倾斜 + 透视，每个深度平面上的
 *       "同一点"对应的布局坐标都不同。部件不再自己算，统一问 {@link #mouseFor(float)}。</li>
 *   <li><b>变量收口</b>：mc / 开场进度 / 设计画布到 GUI 的变换，都由这里带，避免一路传参。</li>
 * </ol>
 */
public final class HubContext {

    public final Minecraft mc;
    /** 鼠标在 GUI 坐标下的原始位置（拖动等"相对量"交互用得到）。 */
    public final int mouseGuiX;
    public final int mouseGuiY;
    /** 鼠标在"未投影的设计平面"上的坐标。 */
    public final float designMouseX;
    public final float designMouseY;
    /** 开场进度 0~1。 */
    public final float introT;

    /** 设计空间 -> GUI 单位。 */
    public final float scale;
    public final float offX;
    public final float offY;
    /** GUI 尺寸（用于着色器的 NDC 换算）。 */
    public final float frameW;
    public final float frameH;

    private float cachedZ = Float.NaN;
    private final float[] cached = new float[2];

    public HubContext(Minecraft mc, int mouseGuiX, int mouseGuiY, float designMouseX, float designMouseY, float introT,
        float scale, float offX, float offY, float frameW, float frameH) {
        this.mc = mc;
        this.mouseGuiX = mouseGuiX;
        this.mouseGuiY = mouseGuiY;
        this.designMouseX = designMouseX;
        this.designMouseY = designMouseY;
        this.introT = introT;
        this.scale = scale;
        this.offX = offX;
        this.offY = offY;
        this.frameW = frameW;
        this.frameH = frameH;
    }

    /**
     * 鼠标在某个深度平面上的布局坐标。
     *
     * <p>返回的是<b>共享数组</b>：调用方应立刻用完，不要持有引用。
     */
    public float[] mouseFor(float z) {
        if (z != cachedZ) {
            HubGlBatch.unproject(designMouseX, designMouseY, z, cached);
            cachedZ = z;
        }
        return cached;
    }
}
