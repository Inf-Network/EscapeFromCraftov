package net.infnetwork.snowball.craftov.client;

import io.netty.buffer.ByteBuf;
import net.infnetwork.snowball.craftov.core.hud.HandFrame;
import net.infnetwork.snowball.craftov.core.hud.NoticeFrame;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;

/** Fixed-width PLAY payloads. The packet already delimits the body, so never prefix an array length. */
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

    record Practice(int mode) implements CustomPacketPayload {
        static final Type<Practice> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "practice"));
        static final StreamCodec<ByteBuf, Practice> CODEC = singleByte(Practice::new, Practice::mode);
        @Override public Type<Practice> type() { return TYPE; }
    }

    record FocusOffer(int version) implements CustomPacketPayload {
        static final Type<FocusOffer> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "focus_offer"));
        static final StreamCodec<ByteBuf, FocusOffer> CODEC = singleByte(FocusOffer::new, FocusOffer::version);
        @Override public Type<FocusOffer> type() { return TYPE; }
    }

    record FocusEnd(int slot) implements CustomPacketPayload {
        static final Type<FocusEnd> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "focus_end"));
        static final StreamCodec<ByteBuf, FocusEnd> CODEC = singleByte(FocusEnd::new, FocusEnd::slot);
        @Override public Type<FocusEnd> type() { return TYPE; }
    }

    record LayoutOffer(int version) implements CustomPacketPayload {
        static final Type<LayoutOffer> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "layout_offer"));
        static final StreamCodec<ByteBuf, LayoutOffer> CODEC = singleByte(LayoutOffer::new, LayoutOffer::version);
        @Override public Type<LayoutOffer> type() { return TYPE; }
    }

    record IconCaps(int version) implements CustomPacketPayload {
        static final Type<IconCaps> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "icons_caps"));
        static final StreamCodec<ByteBuf, IconCaps> CODEC = singleByte(IconCaps::new, IconCaps::version);
        @Override public Type<IconCaps> type() { return TYPE; }
    }

    record LayoutHint(int compact) implements CustomPacketPayload {
        static final Type<LayoutHint> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "layout_hint"));
        static final StreamCodec<ByteBuf, LayoutHint> CODEC = singleByte(LayoutHint::new, LayoutHint::compact);

        LayoutHint {
            if (compact != 0 && compact != 1) throw new IllegalArgumentException("Invalid layout hint");
        }

        @Override public Type<LayoutHint> type() { return TYPE; }
    }

    record HudOffer(int version) implements CustomPacketPayload {
        static final Type<HudOffer> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "hud_offer"));
        static final StreamCodec<ByteBuf, HudOffer> CODEC = singleByte(HudOffer::new, HudOffer::version);
        @Override public Type<HudOffer> type() { return TYPE; }
    }

    record HudAck(int version) implements CustomPacketPayload {
        static final Type<HudAck> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "hud_ack"));
        static final StreamCodec<ByteBuf, HudAck> CODEC = singleByte(HudAck::new, HudAck::version);
        @Override public Type<HudAck> type() { return TYPE; }
    }

    record HudCaps(int version) implements CustomPacketPayload {
        static final Type<HudCaps> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "hud_caps"));
        static final StreamCodec<ByteBuf, HudCaps> CODEC = singleByte(HudCaps::new, HudCaps::version);
        @Override public Type<HudCaps> type() { return TYPE; }
    }

    record ConditionCaps(int version) implements CustomPacketPayload {
        static final Type<ConditionCaps> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "condition_caps"));
        static final StreamCodec<ByteBuf, ConditionCaps> CODEC = singleByte(ConditionCaps::new, ConditionCaps::version);
        @Override public Type<ConditionCaps> type() { return TYPE; }
    }

    record NoticeCaps(int version) implements CustomPacketPayload {
        static final Type<NoticeCaps> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "notice_caps"));
        static final StreamCodec<ByteBuf, NoticeCaps> CODEC = singleByte(NoticeCaps::new, NoticeCaps::version);
        @Override public Type<NoticeCaps> type() { return TYPE; }
    }

    record NoticeDisplay(byte[] bytes) implements CustomPacketPayload {
        static final Type<NoticeDisplay> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "notice"));
        static final StreamCodec<ByteBuf, NoticeDisplay> CODEC = bounded(NoticeFrame.MAX_BYTES, NoticeDisplay::new, NoticeDisplay::bytes);
        @Override public Type<NoticeDisplay> type() { return TYPE; }
    }

    record HandCaps(int version) implements CustomPacketPayload {
        static final Type<HandCaps> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "hand_caps"));
        static final StreamCodec<ByteBuf, HandCaps> CODEC = singleByte(HandCaps::new, HandCaps::version);
        @Override public Type<HandCaps> type() { return TYPE; }
    }

    record HandDisplay(byte[] bytes) implements CustomPacketPayload {
        static final Type<HandDisplay> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "hand"));
        static final StreamCodec<ByteBuf, HandDisplay> CODEC = bounded(HandFrame.MAX_BYTES, HandDisplay::new, HandDisplay::bytes);
        @Override public Type<HandDisplay> type() { return TYPE; }
    }

    record Display(byte[] bytes) implements CustomPacketPayload {
        static final Type<Display> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "hud"));
        static final StreamCodec<ByteBuf, Display> CODEC = bounded(HudFrame.MAX_BYTES, Display::new, Display::bytes);
        @Override public Type<Display> type() { return TYPE; }
    }

    private static <T> StreamCodec<ByteBuf, T> bounded(int limit, Function<byte[], T> decode, Function<T, byte[]> encode) {
        return StreamCodec.of((buf, value) -> buf.writeBytes(encode.apply(value)), buf -> {
            if (buf.readableBytes() > limit) {
                buf.skipBytes(buf.readableBytes());
                return decode.apply(new byte[0]);
            }
            byte[] data = new byte[buf.readableBytes()];
            buf.readBytes(data);
            return decode.apply(data);
        });
    }

    record Account(byte[] bytes) implements CustomPacketPayload {
        static final Type<Account> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "account"));
        static final StreamCodec<ByteBuf, Account> CODEC = fixed(17, Account::new, Account::bytes);

        @Override public Type<Account> type() { return TYPE; }
    }

    record Challenge(byte[] bytes) implements CustomPacketPayload {
        static final Type<Challenge> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "challenge"));
        static final StreamCodec<ByteBuf, Challenge> CODEC = fixed(49, Challenge::new, Challenge::bytes);

        @Override public Type<Challenge> type() { return TYPE; }
    }

    record Proof(byte[] bytes) implements CustomPacketPayload {
        static final Type<Proof> TYPE = new Type<>(Identifier.fromNamespaceAndPath("craftov", "proof"));
        static final StreamCodec<ByteBuf, Proof> CODEC = fixed(64, Proof::new, Proof::bytes);

        @Override public Type<Proof> type() { return TYPE; }
    }

    private static <T> StreamCodec<ByteBuf, T> fixed(int size, Function<byte[], T> decode, Function<T, byte[]> encode) {
        return StreamCodec.of((buf, value) -> {
            byte[] bytes = encode.apply(value);
            if (bytes.length != size) throw new IllegalArgumentException("Invalid payload size");
            buf.writeBytes(bytes);
        }, buf -> {
            if (buf.readableBytes() != size) {
                buf.skipBytes(buf.readableBytes());
                return decode.apply(new byte[0]);
            }
            byte[] bytes = new byte[size];
            buf.readBytes(bytes);
            return decode.apply(bytes);
        });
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
