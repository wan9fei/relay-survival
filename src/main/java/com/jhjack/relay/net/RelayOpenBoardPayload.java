package com.jhjack.relay.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** 服务端 → 客户端：打开**独立的**五子棋棋盘界面（物品栏界面被其它模组改造时的备用入口）。 */
public record RelayOpenBoardPayload() implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<RelayOpenBoardPayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("relay_survival", "open_board"));

    public static final StreamCodec<ByteBuf, RelayOpenBoardPayload> CODEC =
            StreamCodec.unit(new RelayOpenBoardPayload());

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
