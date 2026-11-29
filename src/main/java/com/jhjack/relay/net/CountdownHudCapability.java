package com.jhjack.relay.net;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Registration advertises support for the countdown fields of the existing JSON HUD payload. */
public record CountdownHudCapability() implements CustomPacketPayload {
    public static final Type<CountdownHudCapability> TYPE = new Type<>(Identifier.fromNamespaceAndPath("relay_survival", "countdown_hud_v1"));
    public static final StreamCodec<ByteBuf, CountdownHudCapability> CODEC = StreamCodec.unit(new CountdownHudCapability());
    @Override public Type<CountdownHudCapability> type() { return TYPE; }
}
