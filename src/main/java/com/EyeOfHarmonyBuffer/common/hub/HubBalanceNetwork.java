package com.EyeOfHarmonyBuffer.common.hub;

import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;

/**
 * Hub 顶部两个货币的余额同步通道。
 *
 * <p>两个余额（无线 EU / 源石能量）都是<b>服务端</b>的静态账本，客户端读不到，
 * 所以打开界面时问一次，之后每秒刷新一次。
 */
public final class HubBalanceNetwork {

    public static final SimpleNetworkWrapper INSTANCE = NetworkRegistry.INSTANCE.newSimpleChannel("EOHB|HubBalance");

    private HubBalanceNetwork() {}

    public static void init() {
        INSTANCE.registerMessage(PacketHubBalance.class, PacketHubBalance.class, 0, Side.CLIENT);
        INSTANCE.registerMessage(PacketHubBalanceRequest.class, PacketHubBalanceRequest.class, 1, Side.SERVER);
    }
}
