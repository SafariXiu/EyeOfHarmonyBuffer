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
        if (args.length > 0 && "fontdump".equalsIgnoreCase(args[0])) {
            try {
                java.io.File out = new java.io.File(mc.mcDataDir, "hub_font_atlas.png");
                // 先栅格化一批样例（图集是按需填充的），否则导出的是一张空图
                java.io.File f = com.EyeOfHarmonyBuffer.client.hub.text.HubFont.dumpSample(out,
                    "工业计划 工业简报 进度 统计 选项 联机 等级 湿度 群系 新闻 地图 百科 机器图鉴 多方块 戴森球 轨道炮 塔罗斯"
                        + " ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklmnopqrstuvwxyz 0123456789 :/+%-()");
                sender.addChatMessage(new ChatComponentText(
                    f == null ? "[EOHB] 字体未加载（会回退原版字体）" : "[EOHB] 字形图集已输出：" + f.getAbsolutePath()));
            } catch (Throwable t) {
                sender.addChatMessage(new ChatComponentText("[EOHB] 图集导出失败：" + t));
            }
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
