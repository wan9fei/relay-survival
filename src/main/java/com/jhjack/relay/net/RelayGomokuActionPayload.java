package com.jhjack.relay.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * 客户端 → 服务端：棋盘 UI 上的按钮（结束对局/认输/离开）。
 *
 * @param id     桌号
 * @param action 0=认输 1=离开 2=结束这桌
 */
public record RelayGomokuActionPayload(int id, int action) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<RelayGomokuActionPayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("relay_survival", "gomoku_action"));

    public static final StreamCodec<ByteBuf, RelayGomokuActionPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RelayGomokuActionPayload::id,
            ByteBufCodecs.VAR_INT, RelayGomokuActionPayload::action,
            RelayGomokuActionPayload::new);

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
