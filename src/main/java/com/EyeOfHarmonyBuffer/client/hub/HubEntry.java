package com.EyeOfHarmonyBuffer.client.hub;

import net.minecraft.client.gui.GuiScreen;
import net.minecraft.util.StatCollector;

import java.util.function.Function;

/**
 * Hub 界面的一个入口（左侧大卡或右侧小格）的<b>数据</b>模型。
 *
 * <p>把"长什么样"和"点了做什么"分开：{@link #iconId} 决定图标，
 * {@link #screenFactory} 决定跳转。绘制在 {@link com.EyeOfHarmonyBuffer.client.hub.widget.HubCard}。
 *
 * <p>为什么用 {@code Function<GuiScreen, GuiScreen>} 而不是反射类名：
 * 1.7.10 的四个原版界面构造器签名各不相同（而且 {@code GuiAchievements} 与
 * {@code GuiAchievement} 是两个完全不同的类），编译期写死比运行期反射安全得多，
 * 也不会因为混淆名变动而挂。
 */
public final class HubEntry {

    /** 入口点下去做什么。 */
    public enum Action {
        /** 未接线（占位）。 */
        NONE,
        /** 打开一个界面（{@link #screenFactory} 负责构造）。 */
        OPEN_SCREEN,
        /** 执行一条指令（跨模组功能的主要接线方式，P5 用）。 */
        RUN_COMMAND
    }

    /** 唯一 id，用于配置与日志。 */
    public final String id;
    /** 语言键（{@code EOHB_Hub_xxx}）。 */
    public final String labelKey;
    /** 图标 id，见 {@link com.EyeOfHarmonyBuffer.client.hub.draw.HubIcons}。 */
    public final String iconId;
    public final Action action;
    /** action 的参数：指令文本等。 */
    public final String actionArg;
    /** OPEN_SCREEN 时用来构造界面；返回 null 表示当前条件不满足（例如多人下的"联机"）。 */
    public final Function<GuiScreen, GuiScreen> screenFactory;

    public HubEntry(String id, String labelKey, String iconId, Action action, String actionArg,
        Function<GuiScreen, GuiScreen> screenFactory) {
        this.id = id;
        this.labelKey = labelKey;
        this.iconId = iconId;
        this.action = action;
        this.actionArg = actionArg;
        this.screenFactory = screenFactory;
    }

    /** 已本地化的显示名；语言文件缺失时回退到 id，避免界面出现裸键名。 */
    public String label() {
        // 占位按钮：没有标签就别把 id 显示出来
        if (labelKey == null || labelKey.isEmpty()) {
            return "";
        }
        String s = StatCollector.translateToLocal(labelKey);
        return s == null || s.isEmpty() || s.equals(labelKey) ? id : s;
    }
}
