package com.EyeOfHarmonyBuffer.client.hub;

import com.EyeOfHarmonyBuffer.client.hub.HubEntry.Action;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiShareToLan;
import net.minecraft.client.gui.achievement.GuiAchievements;
import net.minecraft.client.gui.achievement.GuiStats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 入口注册表（代码注册版）。
 *
 * <p><b>左列 4 张大卡 = 原版暂停菜单的功能入口</b>，全部直接开原版界面：
 * <ul>
 *   <li>进度 → {@code GuiAchievements(parent, statFileWriter)}</li>
 *   <li>统计 → {@code GuiStats(parent, statFileWriter)}</li>
 *   <li>选项 → {@code GuiOptions(parent, gameSettings)}</li>
 *   <li>联机 → {@code GuiShareToLan(parent)}，仅单人可用</li>
 * </ul>
 * 四个都收 parent，所以玩家在子界面按 ESC 会自动回到 Hub，不需要写任何返回逻辑。
 *
 * <p>⚠ 坑：1.7.10 里 {@code GuiAchievement}（单数）是成就<b>弹窗</b>，继承 {@code Gui}；
 * 进度界面是 {@code GuiAchievements}（复数），继承 {@code GuiScreen}。写错会直接崩。
 *
 * <p>右列是<b>完全自定义</b>的入口池，P1 全部 {@link Action#NONE}，P5 再接真实系统。
 */
public final class HubEntries {

    private HubEntries() {}

    private static final List<HubEntry> LEFT = new ArrayList<>();
    private static final List<HubEntry> RIGHT = new ArrayList<>();
    private static boolean initialised = false;

    /** 幂等初始化；在客户端初始化阶段调用。 */
    public static void init() {
        if (initialised) {
            return;
        }
        initialised = true;

        // ---- 左列：原版暂停菜单的四项功能 ----
        LEFT.add(new HubEntry("progress", "EOHB_Hub_Progress", "trophy", Action.OPEN_SCREEN, "",
            parent -> new GuiAchievements(parent, statWriter())));

        LEFT.add(new HubEntry("stats", "EOHB_Hub_Stats", "chart", Action.OPEN_SCREEN, "",
            parent -> new GuiStats(parent, statWriter())));

        LEFT.add(new HubEntry("options", "EOHB_Hub_Options", "gear", Action.OPEN_SCREEN, "",
            parent -> new GuiOptions(parent, Minecraft.getMinecraft().gameSettings)));

        LEFT.add(new HubEntry("lan", "EOHB_Hub_Lan", "network", Action.OPEN_SCREEN, "",
            parent -> Minecraft.getMinecraft().isIntegratedServerRunning() ? new GuiShareToLan(parent) : null));

        // ---- 右列：自定义入口池（P1 占位）----
        RIGHT.add(new HubEntry("map", "EOHB_Hub_Map", "map", Action.NONE, "", null));
        RIGHT.add(new HubEntry("codex", "EOHB_Hub_Codex", "book", Action.NONE, "", null));
        RIGHT.add(new HubEntry("machine", "EOHB_Hub_Machine", "gear", Action.NONE, "", null));
        RIGHT.add(new HubEntry("multiblock", "EOHB_Hub_Multiblock", "hex", Action.NONE, "", null));
        RIGHT.add(new HubEntry("dyson", "EOHB_Hub_Dyson", "orbit", Action.NONE, "", null));
        RIGHT.add(new HubEntry("rbmk", "EOHB_Hub_Rbmk", "atom", Action.NONE, "", null));
        RIGHT.add(new HubEntry("railgun", "EOHB_Hub_Railgun", "arrow", Action.NONE, "", null));
        RIGHT.add(new HubEntry("talos", "EOHB_Hub_Talos", "globe", Action.NONE, "", null));
        RIGHT.add(new HubEntry("recipes", "EOHB_Hub_Recipes", "flask", Action.NONE, "", null));
        RIGHT.add(new HubEntry("config", "EOHB_Hub_Config", "wrench", Action.NONE, "", null));
        RIGHT.add(new HubEntry("warp", "EOHB_Hub_Warp", "portal", Action.NONE, "", null));
        RIGHT.add(new HubEntry("credits", "EOHB_Hub_Credits", "star", Action.NONE, "", null));

        // ---- 8 个空位：占位，P5 接到真实系统前先留出格子 ----
        for (int i = 1; i <= 8; i++) {
            RIGHT.add(new HubEntry("empty" + i, "", "", Action.NONE, "", null));
        }
    }

    private static net.minecraft.stats.StatFileWriter statWriter() {
        return Minecraft.getMinecraft().thePlayer == null ? null : Minecraft.getMinecraft().thePlayer.getStatFileWriter();
    }

    public static List<HubEntry> left() {
        init();
        return Collections.unmodifiableList(LEFT);
    }

    public static List<HubEntry> right() {
        init();
        return Collections.unmodifiableList(RIGHT);
    }

    /** 供界面按 id 取入口（P5 配置化时会用到）。 */
    public static HubEntry byId(String id) {
        init();
        for (HubEntry e : LEFT) {
            if (e.id.equals(id)) {
                return e;
            }
        }
        for (HubEntry e : RIGHT) {
            if (e.id.equals(id)) {
                return e;
            }
        }
        return null;
    }
}
