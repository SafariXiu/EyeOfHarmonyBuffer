package com.EyeOfHarmonyBuffer.client.hub.scene;

/**
 * 界面里的一个"部件"：能画自己，可选地能判断命中。
 *
 * <p>部件不关心自己在哪一层、第几个被画 —— 那些是 {@link HubLayer} 与场景编排的事。
 * 这样同一套部件可以被摆到不同位置、换一个层做整体调优。
 */
public interface HubPart {

    /**
     * 绘制。
     *
     * @param mx/my 鼠标在<b>本层平面</b>上的布局坐标（由 {@link HubLayer} 反投影得到）
     */
    void draw(HubContext ctx, float mx, float my);

    /**
     * 按下事件（左键）。
     *
     * <p>部件<b>自己</b>判断命中并执行动作，场景层只按绘制顺序的<b>逆序</b>询问，
     * 第一个返回 true 的消费掉这次按下 —— 也就是"视觉上最上层优先"。
     *
     * @return true 表示已消费
     */
    default boolean onPress(HubContext ctx, float mx, float my) {
        return false;
    }
}
