package com.jhjack.relay.net;

import com.google.gson.Gson;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * 服务端 → 客户端 的 HUD 同步包（内容是一段 JSON）。
 */
public record RelayHudPayload(String json) implements CustomPacketPayload {

    public static final Gson GSON = new Gson();

    public static final CustomPacketPayload.Type<RelayHudPayload> TYPE = new CustomPacketPayload.Type<>(
            Identifier.fromNamespaceAndPath("relay_survival", "hud"));

    public static final StreamCodec<ByteBuf, RelayHudPayload> CODEC = StreamCodec.of(
            (buf, payload) -> ByteBufCodecs.STRING_UTF8.encode(buf, payload.json()),
            buf -> new RelayHudPayload(ByteBufCodecs.STRING_UTF8.decode(buf)));

    public static RelayHudPayload of(HudData data) {
        return new RelayHudPayload(GSON.toJson(data));
    }

    /** 复制一份 HudData（用于给不同玩家发送不同内容，例如只给"该接棒的人"发倒计时提示）。 */
    public static HudData copy(HudData data) {
        return GSON.fromJson(GSON.toJson(data), HudData.class);
    }

    public HudData toData() {
        HudData data = GSON.fromJson(json, HudData.class);
        return data != null ? data : new HudData();
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
