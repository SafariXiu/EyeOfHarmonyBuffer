package com.EyeOfHarmonyBuffer.client.hub;

import net.minecraft.client.Minecraft;
import net.minecraft.command.ICommand;
import net.minecraft.command.ICommandSender;
import net.minecraft.util.ChatComponentText;

import java.util.Arrays;
import java.util.List;

/**
 * 客户端指令 {@code /eohbhub}：调试期手动打开 Hub 界面。
 *
 * <p>存在的理由：触发物品还没实装，{@code requireItem} 一开就没法进界面；
 * 有个指令就能在任何存档里验收界面本身。
 */
public class CommandHub implements ICommand {

    @Override
    public String getCommandName() {
        return "eohbhub";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/eohbhub [mapdump]";
    }

    @Override
    public List getCommandAliases() {
        return Arrays.asList("hubui");
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return true;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null) {
            sender.addChatMessage(new ChatComponentText("[EOHB] 尚未进入世界，无法打开 Hub 界面。"));
            return;
        }
        if (args.length > 0 && "mapdump".equalsIgnoreCase(args[0])) {
            com.EyeOfHarmonyBuffer.client.hub.map.HubMapDebug.dump(mc);
            sender.addChatMessage(new ChatComponentText("[EOHB] 地图诊断已输出到日志与 hub_map_dump.png"));
            return;
        }
        HubState.openHub(mc);
    }

    @Override
    public List addTabCompletionOptions(ICommandSender sender, String[] args) {
        return null;
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return false;
    }

    @Override
    public int compareTo(Object o) {
        return 0;
    }
}
