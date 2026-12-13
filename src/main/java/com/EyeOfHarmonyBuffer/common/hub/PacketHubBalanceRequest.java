package com.EyeOfHarmonyBuffer.common.hub;

import com.EyeOfHarmonyBuffer.common.misc.OrundumEnergyService;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import gregtech.common.misc.WirelessNetworkManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;

import java.util.UUID;

/** 客户端 -> 服务端：请求自己的两个余额。 */
public class PacketHubBalanceRequest implements IMessage, IMessageHandler<PacketHubBalanceRequest, IMessage> {

    public PacketHubBalanceRequest() {}

    @Override
    public void toBytes(ByteBuf buf) {}

    @Override
    public void fromBytes(ByteBuf buf) {}

    @Override
    public IMessage onMessage(PacketHubBalanceRequest message, MessageContext ctx) {
        if (!ctx.side.isServer()) {
            return null;
        }
        EntityPlayerMP player = ctx.getServerHandler().playerEntity;
        if (player == null) {
            return null;
        }
        UUID id = player.getUniqueID();
        // 两本账都是"有队伍按队伍、没有按个人"：GT 的无线 EU 与 Orundum 服务内部都已做这个换算
        String eu = WirelessNetworkManager.getUserEU(id).toString();
        String ou = OrundumEnergyService.getOrundumForUser(id).toString();
        return new PacketHubBalance(eu, ou);
    }
}
