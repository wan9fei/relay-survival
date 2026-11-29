package com.jhjack.relay.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * 服务端 → 客户端：五子棋棋盘状态（只发给这一桌的玩家与观众）。
 *
 * @param id       桌号
 * @param myColor  0=观战 / 1=黑 / 2=白
 * @param turn     当前该谁走（1 黑 / 2 白）
 * @param lastRow  最后一手行（-1 = 还没有）
 * @param lastCol  最后一手列
 * @param board    棋盘：225 个字符，'0' 空 / '1' 黑 / '2' 白
 * @param status   状态文字
 * @param finished 是否结束
 */
public record RelayGomokuPayload(int id, int myColor, int turn, int lastRow, int lastCol,
                                 String board, String status, boolean finished,
                                 String blackName, String whiteName) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<RelayGomokuPayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("relay_survival", "gomoku"));

    public static final StreamCodec<ByteBuf, RelayGomokuPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, RelayGomokuPayload::id,
            ByteBufCodecs.VAR_INT, RelayGomokuPayload::myColor,
            ByteBufCodecs.VAR_INT, RelayGomokuPayload::turn,
            ByteBufCodecs.VAR_INT, RelayGomokuPayload::lastRow,
            ByteBufCodecs.VAR_INT, RelayGomokuPayload::lastCol,
            ByteBufCodecs.STRING_UTF8, RelayGomokuPayload::board,
            ByteBufCodecs.STRING_UTF8, RelayGomokuPayload::status,
            ByteBufCodecs.BOOL, RelayGomokuPayload::finished,
            ByteBufCodecs.STRING_UTF8, RelayGomokuPayload::blackName,
            ByteBufCodecs.STRING_UTF8, RelayGomokuPayload::whiteName,
            RelayGomokuPayload::new);

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
