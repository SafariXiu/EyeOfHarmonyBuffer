package com.EyeOfHarmonyBuffer.client.hub;

/**
 * Hub 界面的<b>设计空间</b>与布局常量 —— 全界面唯一的位置真相。
 *
 * <p>为什么要有设计空间：MC 的 GUI 坐标是 {@code scaledWidth/scaledHeight}
 * （2560x1440 + guiScale=auto 时只有 853x480），直接在 GUI 坐标里排版会让
 * 排版随玩家的 GUI 缩放设置变形。这里固定一个 1920x1080 的设计画布，
 * 渲染时整体等比缩放到物理分辨率（见 {@link HubScreen} 的变换推导）。
 *
 * <p>尺寸口径统一为<b>设计空间像素</b>，与参考图的 2560x1440 像素按 0.75 缩放对应
 * （例如参考图中央圆盘圆心约 (1178,691)、半径约 672，这里折算成 (883,518)、504）。
 *
 * <p>P0 只用到其中一部分常量；上下留白/分栏间距等会在 P1 校准。
 */
public final class HubLayout {

    private HubLayout() {}

    // ==================== 设计画布 ====================

    public static final int DESIGN_W = 1920;
    public static final int DESIGN_H = 1080;

    // ==================== 中央圆盘 ====================

    /** 圆盘圆心 X。 */
    public static final float RING_CX = 883f;
    /** 圆盘圆心 Y。 */
    public static final float RING_CY = 518f;
    /** 圆盘外半径（地图裁切半径）。 */
    public static final float RING_R = 504f;
    /** 外环带宽。 */
    public static final float RING_BAND = 26f;

    // ==================== 左侧 4 张大卡 ====================

    public static final float LEFT_X = 50f;
    public static final float LEFT_Y = 150f;
    public static final float CARD_W = 438f;
    public static final float CARD_H = 138f;
    public static final float CARD_GAP = 22f;
    /** 左卡右边缘与圆盘外缘之间的留白。 */
    public static final float CARD_RING_GAP = 46f;

    // ==================== 右侧列（5 行 x 2 格） ====================

    public static final float RIGHT_Y = 132f;
    /** 右侧是正方形格子。 */
    public static final float SLOT_W = 168f;
    public static final float SLOT_H = 168f;
    /** 右列与圆盘的留白。 */
    public static final float SLOT_RING_GAP = 58f;
    public static final float SLOT_GAP_X = 14f;
    public static final float SLOT_GAP_Y = 16f;
    /** 可见行数（参考图视口固定 5 行）。 */
    public static final int RIGHT_ROWS_VISIBLE = 5;

    // ==================== 顶部 / 底部 ====================

    public static final float TOP_BAR_H = 96f;
    public static final float BOTTOM_BAR_Y = 900f;

    /** 退出存档（电源键）左上角与尺寸。 */
    public static final float POWER_X = 36f;
    public static final float POWER_Y = 916f;
    public static final float POWER_W = 58f;
    public static final float POWER_H = 58f;

    /** 关闭按钮（右上角 X）中心。 */
    public static final float CLOSE_CX = 1856f;
    public static final float CLOSE_CY = 44f;
    public static final float CLOSE_R = 18f;

    // ==================== 便捷计算 ====================

    /**
     * 左卡右边缘的 x：贴着圆盘外缘，越往上下越往外扩。
     *
     * <p>参考图里左边四张卡的右边缘不是直线，而是沿着圆盘的弧 —— 中间最窄、上下最宽。
     * 用圆方程直接算每张卡上下两个角的 x，就能得到"贴着弧"的四边形。
     */
    public static float cardRightX(float y, float gap) {
        float radius = RING_R + RING_BAND;
        float dy = y - RING_CY;
        if (Math.abs(dy) >= radius) {
            return RING_CX - radius - gap;
        }
        return RING_CX - (float) Math.sqrt(radius * radius - dy * dy) - gap;
    }

    /** 第 i 张左卡的上边缘。 */
    public static float leftCardY(int index) {
        return LEFT_Y + index * (CARD_H + CARD_GAP);
    }

    /**
     * 右列每行的左边界：同样贴着圆盘右缘。
     *
     * <p>参考图里右侧那两列并不是竖直排的 —— 每行的 x 会随圆盘的弧偏移，
     * 和左边四张卡是同一个道理，只是方向相反。
     */
    public static float slotRowX(float yCenter) {
        float radius = RING_R + RING_BAND;
        float dy = yCenter - RING_CY;
        if (Math.abs(dy) >= radius) {
            return RING_CX + radius + SLOT_RING_GAP;
        }
        return RING_CX + (float) Math.sqrt(radius * radius - dy * dy) + SLOT_RING_GAP;
    }

    /** 右侧第 row 行、第 col 列的左上角 X（row 为屏幕行，含贴弧偏移）。 */
    public static float slotX(int col, int row) {
        return slotRowX(slotY(row) + SLOT_H * 0.5f) + col * (SLOT_W + SLOT_GAP_X);
    }

    /** 右侧第 row 行、第 col 列的左上角 Y（row 为屏幕行，不含滚动偏移）。 */
    public static float slotY(int row) {
        return RIGHT_Y + row * (SLOT_H + SLOT_GAP_Y);
    }
}
