package com.EyeOfHarmonyBuffer.client.hub;

import com.EyeOfHarmonyBuffer.Config.HubConfig;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiIngameMenu;
import org.lwjgl.input.Keyboard;

/**
 * ESC 拦截（两条路径）与界面驱动。
 *
 * <h3>为什么是两条路径，而不是一个 mixin</h3>
 * 原版 ESC -> 暂停菜单，在 1.7.10 里走 {@code Minecraft.displayInGameMenu()}
 * （SRG {@code func_71385_j}，已从 {@code srg-mcp.srg} 核实）。用 mixin 在 HEAD 取消
 * 是最"干净"的做法，但有两个现实风险：
 * <ol>
 *   <li>mixin 属于 {@code Mixins/} 根包，由 buildscript 自动注入基础 json；该 json
 *       不区分 client/server，而 {@code net.minecraft.client.Minecraft} 在专用服务器上
 *       不存在，{@code required=true} 时可能直接炸服；</li>
 *   <li>ESC 是否确实经由 {@code displayInGameMenu} 需要反编译验证，验证成本不低。</li>
 * </ol>
 * 因此 P0 用<b>纯事件</b>方案：{@link InputEvent.KeyInputEvent} 抢在键盘处理阶段打开
 * 界面（此时原版的 {@code currentScreen == null} 判定会失败，暂停菜单根本不会建出来）；
 * 万一被别的模组抢先，再由 {@link TickEvent.ClientTickEvent} 在渲染前把
 * {@link GuiIngameMenu} 换掉。两条路都不依赖 SRG 名，也完全不碰服务器。
 *
 * <p>mixin 方案作为 P1 的可选优化保留（届时必须先跑一次 runServer 冒烟）。
 */
@SideOnly(Side.CLIENT)
public class HubClientEvents {

    @SubscribeEvent
    public void onKeyInput(InputEvent.KeyInputEvent event) {
        if (!Keyboard.getEventKeyState() || Keyboard.getEventKey() != Keyboard.KEY_ESCAPE) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (HubState.shouldInterceptEscape(mc)) {
            HubState.openHub(mc);
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (!HubConfig.fallbackIntercept) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return;
        }
        // 兜底：原版暂停菜单已经建出来了，在渲染前换成 Hub（ClientTick END 早于本帧渲染）
        if (mc.currentScreen instanceof GuiIngameMenu && HubState.hasAccess(mc)) {
            HubState.openHub(mc);
        }
    }
}
