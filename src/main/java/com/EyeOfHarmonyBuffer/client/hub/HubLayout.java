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
 * <p>所有量都随画布宽度自适应，见 {@link #fit(float)}。
 */
public final class HubLayout {

    private HubLayout() {}

    // ==================== 设计画布 ====================

    /**
     * 设计画布高度固定，宽度<b>随窗口宽高比自适应</b>。
     *
     * <p>为什么不固定 1920：在 21:9 / 32:9 上会左右空出大片，而右锚定的元素
     * （关闭键、新闻卡）离右边缘越来越远。让宽度跟着比例走，圆盘重新居中，
     * 右锚定元素自然贴住右边缘。
     *
     * <p>下限保持 1920（4:3 等窄屏只做上下留边，不压缩横向排版）；
     * 上限 2880 防止超宽屏把元素拉得太散。
     */
    public static float DESIGN_W = 1920f;
    public static final float DESIGN_H = 1080f;

    /** 自适应宽度的允许范围。 */
    public static final float DESIGN_W_MIN = 1920f;
    public static final float DESIGN_W_MAX = 2560f;

    /**
     * 整块内容的水平平移量。
     *
     * <p>界面是"以圆盘为核心"的整体装配：左边距 50、右边距 99，本身不是左右对称的。
     * 画布变宽时如果只让圆盘跟着变，左右留白会不对称、左卡还会被拉宽。
     * 所以这里把<b>整块内容</b>平移一半的增量，留白左右均分，所有相对关系不变。
     */
    public static float SHIFT_X = 0f;

    // ==================== 中央圆盘 ====================

    /**
     * 圆盘圆心 X。不是画布正中：右侧要给一列卡片留位置，所以整体左移 77。
     * 由 {@link #fit(float)} 随画布宽度重算。
     */
    public static float RING_CX = 883f;
    /** 圆盘圆心 Y。 */
    public static final float RING_CY = 518f;
    /** 圆盘外半径（地图裁切半径）。 */
    public static final float RING_R = 504f;
    /** 外环带宽。 */
    public static final float RING_BAND = 26f;

    // ==================== 左侧 4 张大卡 ====================

    public static float LEFT_X = 50f;
    public static final float LEFT_Y = 150f;
    public static final float CARD_H = 138f;
    /**
     * 相邻卡的<b>布局</b>间距。
     *
     * <p>不等于视觉间距：上一层卡片的侧面往下探 {@code sideDy + sideExpand = 12}，
     * 下一层卡片的描边又往上探 {@code ringGap + ringThickness = 11}，
     * 所以视觉间距 = {@code CARD_GAP - 23}。取 43 正好让肉眼看到 20px。
     */
    public static final float CARD_GAP = 43f;
    /** 左卡右边缘与圆盘外缘之间的留白。 */
    public static final float CARD_RING_GAP = 46f;

    // ==================== 右侧列（5 行 x 2 格） ====================

    /** 右列首行的上沿（给新闻卡腾地方，整体下移了 50）。 */
    public static final float RIGHT_Y = 238f;
    /** 右列<b>蒙版</b>（可见区）的下边界：和 RIGHT_Y 一起下移，视口高度保持不变。 */
    public static final float RIGHT_MASK_BOTTOM = 970f;
    /** 右侧是正方形格子。 */
    public static final float SLOT_W = 130f;
    public static final float SLOT_H = 130f;
    /** 右列与圆盘的留白。 */
    public static final float SLOT_RING_GAP = 58f;
    public static final float SLOT_GAP_X = 16f;
    public static final float SLOT_GAP_Y = 20f;

    // ==================== 顶部 / 底部 ====================

    public static final float BOTTOM_BAR_Y = 900f;

    /** 退出存档（电源键）左上角与尺寸。 */
    public static float POWER_X = 36f;
    public static final float POWER_Y = 916f;
    public static final float POWER_W = 58f;
    public static final float POWER_H = 58f;

    // ---- 右上角新闻卡（顶栏用它定位，关闭键也相对它定位）----
    /** 新闻卡右边缘距画布右边的距离。 */
    public static final float NEWS_RIGHT = 753f;
    /** 新闻卡上边缘距画布顶的距离（连同红色标签、关闭键一起由它定位）。 */
    public static final float NEWS_TOP = 25f;
    public static final float NEWS_W = 570f;
    public static final float NEWS_H = 162f;

    /**
     * 关闭按钮（右上角 X）中心：新闻卡右侧 50；纵向 = 卡片上沿 + 20，再往下<b>半个卡宽</b>
     * （{@code NEWS_H / 2}——横长竖宽，所以"半个宽度"是 54）→ y = 90。
     */
    public static float CLOSE_CX = 1856f;
    public static final float CLOSE_CY = NEWS_TOP + 20f + NEWS_H * 0.5f;
    public static final float CLOSE_R = 18f;

    // ==================== 自适应 ====================

    /**
     * 按窗口宽高比调整设计画布宽度，并重算所有右锚定/居中量。
     *
     * @param aspect 窗口宽 / 窗口高（物理像素，与 GUI 缩放无关）
     */
    public static void fit(float aspect) {
        float w = aspect * DESIGN_H;
        w = Math.max(DESIGN_W_MIN, Math.min(DESIGN_W_MAX, w));
        DESIGN_W = w;
        // 整块内容平移一半增量：左右留白均分，内部所有相对位置保持不变
        SHIFT_X = (w - 1920f) * 0.5f;
        RING_CX = 883f + SHIFT_X;
        LEFT_X = 50f + SHIFT_X;
        POWER_X = 36f + SHIFT_X;
        // 关闭键跟着新闻卡走（不参与平移）：卡片右边缘 = w − NEWS_RIGHT + NEWS_W
        CLOSE_CX = w - NEWS_RIGHT + NEWS_W + 50f;
    }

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

    // ==================== 左列整体偏移 ====================

    /** 左列整体下移量：半个卡高。 */
    public static final float LEFT_COLUMN_DY = CARD_H * 0.5f;

    /**
     * 左列整体左移量：<b>半个"选项"卡的宽度</b>（左列第 3 张，索引 2）。
     *
     * <p>宽度随高度变化（右边缘贴圆盘弧），所以取那张卡**垂直中点**处的宽度作基准。
     * 注意它依赖 {@link #RING_CX}，自适应宽高比之后会变，所以每次现算，不缓存。
     */
    /**
     * 左列卡片的<b>统一宽度</b>：取圆盘赤道处（y = {@code RING_CY}）的名义宽度。
     *
     * <p>右边缘贴弧、左边缘 = 右边缘 − 这个宽度，所以四张卡是<b>完全一致的等宽平行四边形</b>。
     * 若改成"每张取自己中点处的宽度"，上下两张会明显更宽、往外凸，视觉上不成阵列。
     */
    public static float leftCardWidth() {
        return cardRightX(RING_CY, CARD_RING_GAP) - LEFT_X;
    }

    /** 左列整体左移量：四分之一统一卡宽。 */
    public static float leftColumnDx() {
        return -leftCardWidth() * 0.25f;
    }

    /**
     * 入场时"从上到下逐个闪出"的归一化延迟（0~1）。
     *
     * <p>直接由屏幕 y 决定：y 越大越晚。整个界面因此天然形成一条从上往下的扫描线，
     * 以后新增模块只要给出自己的 y 就自动排队，不用手工调时间轴。
     */
    public static float introDelayForY(float y) {
        float t = y / DESIGN_H;
        if (t < 0f) {
            t = 0f;
        } else if (t > 1f) {
            t = 1f;
        }
        // 0.02 起步（最上面的元素也留一点点时间给缩放），最底部落在 0.87
        return 0.02f + t * 0.85f;
    }

    /** 第 i 张左卡的上边缘。 */
    public static float leftCardY(int index) {
        return LEFT_Y + index * (CARD_H + CARD_GAP);
    }

    /**
     * 右列每行的左边界：贴着圆盘右缘。
     *
     * <p>参考图里右侧那两列并不是竖直排的 —— 每行的 x 会随圆盘的弧偏移，
     * 和左边四张卡是同一个道理，只是方向相反。
     *
     * <p>参数是<b>滚动后的当前行中心 y</b>：贴弧是"活"的，所以滚动时整列会横向扭动 ——
     * 这是刻意的观感，不是 bug（想改成冻结每行 x 会破坏贴弧）。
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
