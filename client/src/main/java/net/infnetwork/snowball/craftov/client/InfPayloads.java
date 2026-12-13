package net.infnetwork.snowball.craftov.client;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.function.IntFunction;
import java.util.function.ToIntFunction;

/** PLAY messages have one raw unsigned byte after the channel identifier, with no length prefix. */
final class InfPayloads {
    private InfPayloads() {}

    record Hello(int version) implements CustomPacketPayload {
        static final Type<Hello> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "hello"));
        static final StreamCodec<ByteBuf, Hello> CODEC = singleByte(Hello::new, Hello::version);

        @Override public Type<Hello> type() { return TYPE; }
    }

    record State(int phase) implements CustomPacketPayload {
        static final Type<State> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "state"));
        static final StreamCodec<ByteBuf, State> CODEC = singleByte(State::new, State::phase);

        @Override public Type<State> type() { return TYPE; }
    }

    private static <T> StreamCodec<ByteBuf, T> singleByte(IntFunction<T> decode, ToIntFunction<T> encode) {
        return StreamCodec.of((buf, value) -> buf.writeByte(encode.applyAsInt(value)), buf -> {
            if (buf.readableBytes() == 1) return decode.apply(buf.readUnsignedByte());
            // Consume the whole payload so a malformed extension cannot disconnect a vanilla session.
            buf.skipBytes(buf.readableBytes());
            return decode.apply(-1);
        });
    }
}
