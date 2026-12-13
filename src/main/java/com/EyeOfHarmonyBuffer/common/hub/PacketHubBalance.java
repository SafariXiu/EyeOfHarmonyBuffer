package com.EyeOfHarmonyBuffer.common.hub;

import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** 服务端 -> 客户端：下发两个余额（原始十进制字符串，格式化留给客户端）。 */
public class PacketHubBalance implements IMessage, IMessageHandler<PacketHubBalance, IMessage> {

    private String eu = "0";
    private String ou = "0";

    public PacketHubBalance() {}

    public PacketHubBalance(String eu, String ou) {
        this.eu = eu == null ? "0" : eu;
        this.ou = ou == null ? "0" : ou;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(eu.length());
        buf.writeBytes(eu.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        buf.writeInt(ou.length());
        buf.writeBytes(ou.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        int len = buf.readInt();
        byte[] b = new byte[len];
        buf.readBytes(b);
        eu = new String(b, java.nio.charset.StandardCharsets.UTF_8);
        len = buf.readInt();
        b = new byte[len];
        buf.readBytes(b);
        ou = new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public IMessage onMessage(final PacketHubBalance message, MessageContext ctx) {
        if (ctx.side.isClient()) {
            com.EyeOfHarmonyBuffer.client.hub.HubBalanceState.apply(message.eu, message.ou);
        }
        return null;
    }
}
