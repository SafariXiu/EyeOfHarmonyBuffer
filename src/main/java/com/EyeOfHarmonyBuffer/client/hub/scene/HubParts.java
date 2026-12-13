package com.EyeOfHarmonyBuffer.client.hub.scene;

/**
 * 部件的小工具：用 lambda 组装 {@link HubPart}，避免每个部件都写一个匿名类。
 *
 * <p>两个回调各自独立：只要"能画"就传一个 {@link PartDraw}；
 * 需要响应按下时再传 {@link PartPress}。
 */
public final class HubParts {

    private HubParts() {}

    public interface PartDraw {

        void draw(HubContext ctx, float mx, float my);
    }

    public interface PartPress {

        /** @return true 表示这次按下已被消费，后续层不再处理 */
        boolean press(HubContext ctx, float mx, float my);
    }

    public static HubPart of(PartDraw body) {
        return new HubPart() {

            @Override
            public void draw(HubContext ctx, float mx, float my) {
                body.draw(ctx, mx, my);
            }
        };
    }

    public static HubPart of(PartDraw body, PartPress pressBody) {
        return new HubPart() {

            @Override
            public void draw(HubContext ctx, float mx, float my) {
                body.draw(ctx, mx, my);
            }

            @Override
            public boolean onPress(HubContext ctx, float mx, float my) {
                return pressBody.press(ctx, mx, my);
            }
        };
    }
}
