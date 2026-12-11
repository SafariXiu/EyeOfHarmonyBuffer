package com.EyeOfHarmonyBuffer.client.hub;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import com.EyeOfHarmonyBuffer.EyeOfHarmonyBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/**
 * Hub 界面的开合状态与准入判定（纯客户端，不联服务端）。
 *
 * <p>为什么是纯客户端：这是"玩家自己的界面壳"，不承载任何服务端权威数据，
 * 走网络只会增加一条无意义的握手。真正的数据（合成玉/EU）到 P5 才需要同步包。
 */
public final class HubState {

    private HubState() {}

    /** 界面是否处于打开状态（用于避免重复打开与调试输出）。 */
    private static boolean open = false;

    public static boolean isOpen() {
        return open;
    }

    public static void markOpen() {
        open = true;
    }

    public static void markClosed() {
        open = false;
    }

    /**
     * 玩家是否具备呼出权限。
     *
     * <p>P0：{@code requireItem=false}，所有人都能开。
     * 触发物品实装后把配置翻成 true，这里按注册名扫主背包，无需改代码。
     */
    public static boolean hasAccess(Minecraft mc) {
        if (!HubConfig.enabled) {
            return false;
        }
        if (!HubConfig.requireItem) {
            return true;
        }
        EntityPlayer player = mc.thePlayer;
        if (player == null || HubConfig.triggerItem == null || HubConfig.triggerItem.isEmpty()) {
            return false;
        }
        for (ItemStack stack : player.inventory.mainInventory) {
            if (stack == null || stack.getItem() == null) {
                continue;
            }
            Object name = Item.itemRegistry.getNameForObject(stack.getItem());
            if (name != null && HubConfig.triggerItem.equals(name.toString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * ESC 是否应该被改写成"打开 Hub"。
     *
     * <p>只在<b>没有任何界面开着</b>的时候抢 —— 否则箱子、GT 机器、视频设置界面的
     * ESC 都会被我们吃掉，玩家会以为卡死了。
     */
    public static boolean shouldInterceptEscape(Minecraft mc) {
        if (mc == null || mc.currentScreen != null || mc.thePlayer == null || mc.theWorld == null) {
            return false;
        }
        if (mc.thePlayer.isDead || mc.thePlayer.getHealth() <= 0f) {
            return false;
        }
        if (!hasAccess(mc)) {
            return false;
        }
        return true;
    }

    /** 打开界面（不重复创建，已在 Hub 内则忽略）。 */
    public static void openHub(Minecraft mc) {
        if (mc == null || mc.currentScreen instanceof HubScreen) {
            return;
        }
        mc.displayGuiScreen(new HubScreen());
        EyeOfHarmonyBuffer.LOGGER.debug("[EOHB] hub opened (config enabled={})", HubConfig.enabled);
    }
}
