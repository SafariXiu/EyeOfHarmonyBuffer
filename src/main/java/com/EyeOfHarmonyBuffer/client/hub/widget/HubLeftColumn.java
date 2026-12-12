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
        for (int i = 0; i < cards.size(); i++) {
            float yTop = HubLayout.leftCardY(i);
            float yBot = yTop + HubLayout.CARD_H;
            float right = Math.max(HubLayout.cardRightX(yTop, HubLayout.CARD_RING_GAP),
                HubLayout.cardRightX(yBot, HubLayout.CARD_RING_GAP));
            if (cards.get(i).contains(x, y, HubLayout.LEFT_X, yTop, right - HubLayout.LEFT_X, HubLayout.CARD_H)) {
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

        for (int i = 0; i < cards.size(); i++) {
            HubCard card = cards.get(i);
            float yTop = HubLayout.leftCardY(i);
            // 入场是"闪烁"：到点直接出现，不滑入也不淡入（退场时 introT 倒放，自然反序消失）
            if (intro && introT < HubLayout.introDelayForY(yTop)) {
                continue;
            }
            card.update(hovered == i);

            float yBot = yTop + HubLayout.CARD_H;
            float xRTop = HubLayout.cardRightX(yTop, HubLayout.CARD_RING_GAP);
            float xRBot = HubLayout.cardRightX(yBot, HubLayout.CARD_RING_GAP);
            card.drawHugged(HubLayout.LEFT_X, yTop, yBot, xRTop, xRBot);
        }
    }

}
