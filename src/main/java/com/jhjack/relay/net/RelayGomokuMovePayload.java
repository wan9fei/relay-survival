package com.jhjack.relay.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 客户端 → 服务端：在棋盘上点了一格。 */
public record RelayGomokuMovePayload(int id, int row, int col) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<RelayGomokuMovePayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("relay_survival", "gomoku_move"));

    public static final StreamCodec<ByteBuf, RelayGomokuMovePayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RelayGomokuMovePayload::id,
            ByteBufCodecs.VAR_INT, RelayGomokuMovePayload::row,
            ByteBufCodecs.VAR_INT, RelayGomokuMovePayload::col,
            RelayGomokuMovePayload::new);

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
