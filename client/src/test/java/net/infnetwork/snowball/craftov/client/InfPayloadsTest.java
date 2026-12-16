package net.infnetwork.snowball.craftov.client;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.infnetwork.snowball.craftov.client.InfPayloads.Hello;
import net.infnetwork.snowball.craftov.client.InfPayloads.LayoutHint;
import net.infnetwork.snowball.craftov.client.InfPayloads.LayoutOffer;
import net.infnetwork.snowball.craftov.client.InfPayloads.Practice;
import net.infnetwork.snowball.craftov.client.InfPayloads.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class InfPayloadsTest {
    @Test void noticeCodecBoundsThePrivateStreamIndependently() {
        var bytes = Unpooled.buffer();
        try {
            var caps = new InfPayloads.NoticeCaps(1);
            assertEquals("craftov:notice_caps", caps.type().id().toString());
            InfPayloads.NoticeCaps.CODEC.encode(bytes, caps);
            assertEquals(1, bytes.readableBytes());
            assertEquals(caps, InfPayloads.NoticeCaps.CODEC.decode(bytes));
            var msg = new InfPayloads.NoticeDisplay(new byte[]{1, 2, 3});
            assertEquals("craftov:notice", msg.type().id().toString());
            InfPayloads.NoticeDisplay.CODEC.encode(bytes, msg);
            assertArrayEquals(msg.bytes(), InfPayloads.NoticeDisplay.CODEC.decode(bytes).bytes());
            int limit = net.infnetwork.snowball.craftov.core.hud.NoticeFrame.MAX_BYTES;
            assertEquals(0, InfPayloads.NoticeDisplay.CODEC.decode(bytes.writeZero(limit + 1)).bytes().length);
            assertFalse(bytes.isReadable());
        } finally {
            bytes.release();
        }
    }

    @Test void handCapabilitiesAndSnapshotsNeverConsumeAnOversizedFrame() {
        var bytes = Unpooled.buffer();
        try {
            var caps = new InfPayloads.HandCaps(1);
            assertEquals("craftov:hand_caps", caps.type().id().toString());
            InfPayloads.HandCaps.CODEC.encode(bytes, caps);
            assertEquals(1, bytes.readableBytes());
            assertEquals(caps, InfPayloads.HandCaps.CODEC.decode(bytes));
            var packet = new InfPayloads.HandDisplay(new byte[]{1, 2, 3});
            assertEquals("craftov:hand", packet.type().id().toString());
            InfPayloads.HandDisplay.CODEC.encode(bytes, packet);
            assertArrayEquals(packet.bytes(), InfPayloads.HandDisplay.CODEC.decode(bytes).bytes());
            int limit = net.infnetwork.snowball.craftov.core.hud.HandFrame.MAX_BYTES;
            assertEquals(0, InfPayloads.HandDisplay.CODEC.decode(bytes.writeZero(limit + 1)).bytes().length);
            assertFalse(bytes.isReadable());
        } finally {
            bytes.release();
        }
    }

    @Test void conditionCapabilityIsASingleByteOnItsOwnChannel() {
        var bytes = Unpooled.buffer();
        try {
            var payload = new InfPayloads.ConditionCaps(1);
            assertEquals("craftov:condition_caps", payload.type().id().toString());
            InfPayloads.ConditionCaps.CODEC.encode(bytes, payload);
            assertEquals(1, bytes.readableBytes());
            assertEquals(1, bytes.readUnsignedByte());
        } finally {
            bytes.release();
        }
    }

    @Test void focusMessagesUseRawBytesAndRejectBadLengths() {
        assertEquals("craftov:focus_offer", InfPayloads.FocusOffer.TYPE.id().toString());
        assertEquals("craftov:focus_end", InfPayloads.FocusEnd.TYPE.id().toString());
        var bytes = Unpooled.buffer();
        try {
            InfPayloads.FocusOffer.CODEC.encode(bytes, new InfPayloads.FocusOffer(1));
            assertEquals(1, bytes.readableBytes());
            assertEquals(1, InfPayloads.FocusOffer.CODEC.decode(bytes).version());
            for (int slot : new int[]{0, 1}) {
                InfPayloads.FocusEnd.CODEC.encode(bytes, new InfPayloads.FocusEnd(slot));
                assertEquals(1, bytes.readableBytes());
                assertEquals(slot, InfPayloads.FocusEnd.CODEC.decode(bytes).slot());
            }
            for (int length : new int[]{0, 2, 32}) {
                assertEquals(-1, InfPayloads.FocusOffer.CODEC.decode(bytes.writeZero(length)).version());
                assertFalse(bytes.isReadable());
                assertEquals(-1, InfPayloads.FocusEnd.CODEC.decode(bytes.writeZero(length)).slot());
                assertFalse(bytes.isReadable());
            }
        } finally {
            bytes.release();
        }
    }

    @Test void practiceOnlyAcceptsASingleUnsignedByteAndConsumesMalformedFrames() {
        assertEquals("craftov:practice", Practice.TYPE.id().toString());
        var bytes = Unpooled.buffer();
        try {
            for (int mode : new int[]{0, 1, 2, 255}) {
                Practice.CODEC.encode(bytes, new Practice(mode));
                assertEquals(1, bytes.readableBytes());
                assertEquals(mode, Practice.CODEC.decode(bytes).mode());
                assertFalse(bytes.isReadable());
            }
            assertEquals(-1, Practice.CODEC.decode(bytes).mode());
            bytes.writeByte(1).writeByte(2);
            assertEquals(-1, Practice.CODEC.decode(bytes).mode());
            assertFalse(bytes.isReadable());
        } finally {
            bytes.release();
        }
    }

    @Test void localIconsOnlyAfterAConfirmedPhaseAndOncePerHandshake() {
        var session = new InfSession();
        session.state(2);
        assertFalse(session.reportIcons());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertTrue(session.hello(1));
            assertFalse(session.reportIcons());
            session.state(255);
            assertFalse(session.reportIcons());
            session.state(0);
            assertTrue(session.reportIcons());
            session.state(2);
            assertFalse(session.reportIcons());
            session.reset();
            assertFalse(session.reportIcons());
        }
        for (int version : new int[]{2, 1}) {
            var packet = new InfPayloads.IconCaps(version);
            assertEquals("craftov:icons_caps", packet.type().id().toString());
            ByteBuf buffer = Unpooled.buffer();
            try {
                InfPayloads.IconCaps.CODEC.encode(buffer, packet);
                assertEquals(1, buffer.readableBytes());
                assertEquals(packet, InfPayloads.IconCaps.CODEC.decode(buffer));
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void playChannelsUseOneRawByte() {
        assertEquals("craftov:hello", Hello.TYPE.id().toString());
        assertEquals("craftov:state", State.TYPE.id().toString());
        ByteBuf bytes = Unpooled.buffer();
        try {
            Hello.CODEC.encode(bytes, new Hello(1));
            assertEquals(1, bytes.readableBytes());
            assertEquals(1, bytes.getByte(0));
            assertEquals(new Hello(1), Hello.CODEC.decode(bytes));
            for (int id = 0; id <= 3; id++) {
                bytes.writeByte(id);
                assertEquals(new State(id), State.CODEC.decode(bytes));
                assertFalse(bytes.isReadable());
            }
        } finally {
            bytes.release();
        }
    }

    @Test void layoutUsesOneRawByteAndOnlyTheFitBitCanBeSent() {
        assertEquals("craftov:layout_offer", LayoutOffer.TYPE.id().toString());
        assertEquals("craftov:layout_hint", LayoutHint.TYPE.id().toString());
        ByteBuf bytes = Unpooled.buffer();
        try {
            assertEquals(new LayoutOffer(1), LayoutOffer.CODEC.decode(bytes.writeByte(1)));
            assertFalse(bytes.isReadable());
            for (int value : new int[]{0, 1}) {
                LayoutHint.CODEC.encode(bytes, new LayoutHint(value));
                assertEquals(1, bytes.readableBytes());
                assertEquals(value, bytes.readUnsignedByte());
            }
            for (int invalid : new int[]{-1, 2, 221, 222, 255, 256}) {
                assertThrows(IllegalArgumentException.class, () -> new LayoutHint(invalid));
            }
        } finally {
            bytes.release();
        }
    }

    @Test
    void competitionMessagesAreRawAndRejectMalformedSizes() {
        assertEquals("craftov:challenge", InfPayloads.Challenge.TYPE.id().toString());
        assertEquals("craftov:proof", InfPayloads.Proof.TYPE.id().toString());
        ByteBuf bytes = Unpooled.buffer();
        try {
            byte[] challenge = new byte[49];
            challenge[48] = 42;
            bytes.writeBytes(challenge);
            assertArrayEquals(challenge, InfPayloads.Challenge.CODEC.decode(bytes).bytes());
            assertFalse(bytes.isReadable());
            byte[] proof = new byte[64];
            proof[0] = 11;
            InfPayloads.Proof.CODEC.encode(bytes, new InfPayloads.Proof(proof));
            assertEquals(64, bytes.readableBytes());
            assertArrayEquals(proof, InfPayloads.Proof.CODEC.decode(bytes).bytes());
            for (int length : new int[]{0, 48, 50, 4096}) {
                bytes.writeZero(length);
                assertEquals(0, InfPayloads.Challenge.CODEC.decode(bytes).bytes().length);
                assertFalse(bytes.isReadable());
            }
            assertThrows(IllegalArgumentException.class,
                    () -> InfPayloads.Proof.CODEC.encode(bytes, new InfPayloads.Proof(new byte[63])));
        } finally {
            bytes.release();
        }
    }

    @Test
    void wrongLengthsAreConsumedAndIgnored() {
        for (byte[] body : new byte[][] {{}, {1, 0}, {1, 1}, {1, 2, 3}}) {
            ByteBuf bytes = Unpooled.wrappedBuffer(body);
            try {
                assertEquals(-1, Hello.CODEC.decode(bytes).version());
                assertFalse(bytes.isReadable());
                bytes.readerIndex(0);
                assertEquals(-1, State.CODEC.decode(bytes).phase());
                assertFalse(bytes.isReadable());
                bytes.readerIndex(0);
                assertEquals(-1, LayoutOffer.CODEC.decode(bytes).version());
                assertFalse(bytes.isReadable());
            } finally {
                bytes.release();
            }
        }
    }
}
