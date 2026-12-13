package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class ChannelCodecTest {
    @Test void duplicateOrReorderedFragmentsDeliverExactlyOneMessage() {
        var codec = new ChannelCodec();
        String text = "跨服频道".repeat(3000);
        var frames = ChannelCodec.encode("BroadcastRaw", text);
        assertEquals(2, frames.size());
        assertNull(codec.accept(frames.getLast(), 10));
        assertNull(codec.accept(frames.getLast(), 11));
        assertEquals(List.of("BroadcastRaw", text), codec.accept(frames.getFirst(), 12));
        for (byte[] frame : frames) assertNull(codec.accept(frame, 13));
    }

    @Test void staleAndMalformedMessagesCannotComplete() {
        var codec = new ChannelCodec();
        var frames = ChannelCodec.encode("data", "a".repeat(30000));
        assertNull(codec.accept(frames.getFirst(), 0));
        assertNull(codec.accept(frames.getLast(), TimeUnit.SECONDS.toNanos(11)));
        for (String bad : new String[]{"null", "{}", "{\"uid\":false}", "bad json", "[1, 2]"}) {
            assertNull(codec.accept(bad.getBytes(StandardCharsets.UTF_8), 0));
        }
        assertNull(codec.accept(new byte[32768], 0));
        assertThrows(IllegalArgumentException.class, () -> ChannelCodec.encode("x".repeat(600000)));
    }

    @Test void normalTextIsNotParsedAsMarkup() {
        var text = Component.text("<red>欢迎</red>");
        assertEquals(text, ChannelCodec.render(ChannelCodec.serialize(text), ""));
        assertEquals(text, ChannelCodec.render("{", "<red>欢迎</red>"));
    }
}
