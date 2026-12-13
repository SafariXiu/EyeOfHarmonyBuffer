package com.EyeOfHarmonyBuffer.client.hub.widget;

import com.EyeOfHarmonyBuffer.client.hub.HubLayout;

import java.util.List;

/**
 * 左侧四张大卡：右边缘贴着地图圆弧的四边形，开场时从左滑入。
 *
 * <p>几何上的唯一难点是"宽度随高度变化"——右边缘的 x 由圆方程给出，
 * 所以命中检测也必须用同一条公式，不能用固定宽度。
 */
public final class HubLeftColumn {


    private final List<HubCard> cards;

    public HubLeftColumn(List<HubCard> cards) {
        this.cards = cards;
    }

    /** 命中的卡片下标；没命中返回 -1。 */
    public int findCard(float x, float y) {
        float dx = HubLayout.leftColumnDx();
        float dy = HubLayout.LEFT_COLUMN_DY;
        for (int i = 0; i < cards.size(); i++) {
            float yTop = HubLayout.leftCardY(i) + dy;
            float yBot = yTop + HubLayout.CARD_H;
            if (y < yTop || y > yBot) {
                continue;
            }
            // 上下两条边是直线：按 y 在两端之间插值，就得到该高度上的左右边界
            float t = (y - yTop) / HubLayout.CARD_H;
            float width = HubLayout.leftCardWidth();
            float rTop = HubLayout.cardRightX(HubLayout.leftCardY(i), HubLayout.CARD_RING_GAP) + dx;
            float rBot = HubLayout.cardRightX(HubLayout.leftCardY(i) + HubLayout.CARD_H, HubLayout.CARD_RING_GAP) + dx;
            float right = rTop + (rBot - rTop) * t;
            float left = right - width;
            if (x >= left && x <= right) {
                return i;
            }
        }
        return -1;
    }

    /**
     * @param introT 开场进度 0~1
     */
    public void draw(float mx, float my, float introT) {
        boolean intro = introT < 1f;
        int hovered = intro ? -1 : findCard(mx, my);

        // 整列纯平移：先按原坐标算贴合圆弧的几何，再整体搬过去
        float dx = HubLayout.leftColumnDx();
        float dy = HubLayout.LEFT_COLUMN_DY;

        for (int i = 0; i < cards.size(); i++) {
            HubCard card = cards.get(i);
            float yTop = HubLayout.leftCardY(i);
            float yBot = yTop + HubLayout.CARD_H;
            // 入场是"闪烁"：到点直接出现，不滑入也不淡入（退场时 introT 倒放，自然反序消失）
            if (intro && introT < HubLayout.introDelayForY(yTop + dy)) {
                continue;
            }
            card.update(hovered == i);

            // 四张卡统一宽度，排成等宽平行四边形阵列
            float width = HubLayout.leftCardWidth();
            // 左右两条边都贴着同一条圆弧的等距偏移 → 视觉上是个平行四边形
            float xRTop = HubLayout.cardRightX(yTop, HubLayout.CARD_RING_GAP) + dx;
            float xRBot = HubLayout.cardRightX(yBot, HubLayout.CARD_RING_GAP) + dx;
            float xLTop = xRTop - width;
            float xLBot = xRBot - width;
            card.drawHugged(xLTop, xLBot, yTop + dy, yBot + dy, xRTop, xRBot);
        }

        // 卡片 → 左侧弧带的连接排线（画在卡片之后，板内的尾巴才能显出渐隐）
        HubCardLinks.draw(dx, dy, introT);
    }

}
