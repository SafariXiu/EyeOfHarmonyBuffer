package com.EyeOfHarmonyBuffer.Config;

import net.minecraftforge.common.config.Configuration;

import java.io.File;

/**
 * Hub 界面（ESC 主界面）的配置。
 *
 * <p>只放"玩家可感知的行为开关"，不放布局常量 —— 布局属于设计规格，写在
 * {@code client.hub.HubLayout} 里，改布局不该要玩家改配置文件。
 *
 * <p>沿用本仓库既有惯例：中文分类/键名 + 每个键都有可读注释，注释即文档。
 */
public class HubConfig {

    /** 总开关：关掉后 ESC 恢复原版暂停菜单，界面完全不可达。 */
    public static boolean enabled = true;

    /**
     * 是否必须装备触发物品才能用 ESC 呼出。
     *
     * <p>P0 阶段触发物品尚未实现，默认 {@code false}，让界面可以先跑起来看手感；
     * 物品做出来之后把它翻成 {@code true} 即可，不需要改任何代码。
     */
    public static boolean requireItem = false;

    /** 触发物品的注册名（形如 {@code modid:item_name}）；requireItem 生效时才有意义。 */
    public static String triggerItem = "";

    /**
     * 原版暂停菜单兜底替换。
     *
     * <p>ESC 的拦截走 InputEvent；如果某个模组/版本让 ESC 先建出了 GuiIngameMenu，
     * 由 ClientTick 在渲染前把它换成 Hub 界面，保证"装了就等于换了 ESC 菜单"。
     * 关掉后只保留 InputEvent 这一条路径。
     */
    public static boolean fallbackIntercept = true;

    /** 是否把右侧列的滚轮/拖动惯性打开（关掉则是逐帧跟手，无惯性）。 */
    public static boolean scrollInertia = true;

    /**
     * 背景压暗百分比（0~100）。
     *
     * <p>0 = 完全透明：按下 ESC 时"对着什么就看到什么"，世界画面原样透出来（默认）。
     * 大于 0 时才铺一层近黑底色，并额外画背景网格（网格依赖压暗，否则会像噪点）。
     */
    public static int backdropPercent = 0;

    /** 圆形等高线地图总开关（排查性能/绘制问题时可以先关掉它）。 */
    public static boolean mapEnabled = true;

    /** 不画地图的维度 id，逗号分隔（例如空间站/虚空维度）。 */
    public static String mapDimensionBlacklist = "";

    // ==================== 3D 表现 ====================

    /**
     * 界面俯角（度）。0 = 正对屏幕，越大越像"低头看一块表"。
     * 角度越大：顶部越收、底部越放、图层厚度感越强；过大会明显变形。
     */
    public static int uiTiltDeg = 30;

    /**
     * 相机距离（设计空间）。越小透视越猛（近大远小越明显）。
     * 2000~3000 是比较克制的范围。
     */
    public static int uiCamDist = 2600;

    /**
     * 层次增益：图层号 → 实际深度的放大倍数。
     * 越大，卡片浮得越高、层与层之间拉得越开。
     */
    public static int uiDepthGain = 18;

    /**
     * 地图样式：false = 按海拔分层着色（默认，能读出河谷/台地/山脊）；
     * true = 分带填灰（只有灰阶 + 等高线，更接近小比例尺地形图，但不分水陆）。
     */
    public static boolean mapGrayscale = false;

    /**
     * 打开界面时是否暂停游戏。
     *
     * <p><b>默认 false</b>：这是"覆盖层"式的界面，暂停会让内置服务器一起停摆，
     * 表现就是"世界不再生成区块"，很容易被误判成卡死。想要传统菜单手感就打开它。
     */
    public static boolean pauseGame = false;

    private static Configuration config;

    public static void init(File configFile) {
        if (config == null) {
            config = new Configuration(configFile);
            loadConfig();
        }
    }

    public static void reloadConfig() {
        if (config != null) {
            config.load();
            loadConfig();
        }
    }

    public static void loadConfig() {

        enabled = config
            .get("界面", "启用Hub界面", true, "关闭后按 ESC 恢复原版暂停菜单")
            .getBoolean(true);

        requireItem = config
            .get("界面", "需要触发物品", false,
                "开启后必须装备指定物品才能用 ESC 呼出界面；触发物品尚未实装，P0 阶段请保持关闭")
            .getBoolean(false);

        triggerItem = config
            .get("界面", "触发物品注册名", "", "形如 modid:item_name；需要触发物品开启时才生效")
            .getString();

        fallbackIntercept = config
            .get("界面", "暂停菜单兜底替换", true,
                "ESC 未在 InputEvent 阶段被拦下时，由 ClientTick 在渲染前把原版暂停菜单换成 Hub 界面")
            .getBoolean(true);

        scrollInertia = config
            .get("界面", "滚动惯性", true, "关闭后右侧列滚动为逐帧跟手")
            .getBoolean(true);

        backdropPercent = config
            .get("界面", "背景压暗百分比", 0, "0 = 完全透明，直接看到游戏画面；100 = 全黑。大于 0 时会额外绘制背景网格")
            .setMinValue(0)
            .setMaxValue(100)
            .getInt();

        mapEnabled = config
            .get("界面", "绘制地图", true, "关闭后中央圆盘只画占位，不再采样与烘焙地形")
            .getBoolean(true);

        pauseGame = config
            .get("界面", "打开时暂停游戏", false, "开启后单人打开界面会暂停世界（含区块生成），关闭则世界继续运行")
            .getBoolean(false);

        uiTiltDeg = config
            .get("界面", "界面俯角", 30, "0 = 正对屏幕；越大越像低头看一块表（当前默认 30，可调范围 0~30）")
            .setMinValue(0)
            .setMaxValue(30)
            .getInt();

        uiCamDist = config
            .get("界面", "相机距离", 2600, "越小透视越猛；越大整体越小（建议 1800~3200）")
            .setMinValue(800)
            .setMaxValue(8000)
            .getInt();

        uiDepthGain = config
            .get("界面", "层次增益", 18, "越大图层之间拉得越开、厚度感越强（建议 8~24）")
            .setMinValue(0)
            .setMaxValue(40)
            .getInt();

        mapGrayscale = config
            .get("界面", "地图灰阶分带", false, "true = 只用灰阶分带 + 等高线；false = 按海拔着色（默认）")
            .getBoolean(false);

        mapDimensionBlacklist = config
            .get("界面", "地图排除维度", "", "逗号分隔的维度 id，这些维度不画地形图（例如空间站）")
            .getString();

        if (config.hasChanged()) {
            config.save();
        }
    }
}
