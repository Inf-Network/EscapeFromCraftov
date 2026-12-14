package net.infnetwork.snowball.craftov.core.hud;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class HudFrameTest {
    private static final HudFrame FRAME = new HudFrame(11999, 71, 94, HudFrame.TIRED, 4, 60,
            -40, 65, 3, 2, "锈港", "北门", "↑ 前方 1米", "余 1 人", "↖ ↑", List.of("A 23m", "B 断线"));

    @Test void extendedFramesStayAtomicAndBoundedWhileLegacyFramesStayVersionOne() throws IOException {
        var extra = new HudFrame.Detail("掠影", "掠步", 17, 40, List.of(54, HudFrame.DOWNED));
        var enhanced = FRAME.withDetail(extra);
        byte[] encoded = enhanced.encode();
        assertEquals(2, encoded[0]);
        assertEquals(1, FRAME.encode()[0]);
        assertNull(HudFrame.decode(FRAME.encode()).detail());
        assertEquals(enhanced, HudFrame.decode(encoded));
        for (int length = 0; length < encoded.length; length++) {
            byte[] shortFrame = Arrays.copyOf(encoded, length);
            assertThrows(IOException.class, () -> HudFrame.decode(shortFrame));
        }
        encoded[encoded.length - 1] = 110;
        assertThrows(IOException.class, () -> HudFrame.decode(encoded));
        assertThrows(IllegalArgumentException.class, () -> FRAME.withDetail(new HudFrame.Detail("", "", 0, 0, List.of())));
        assertThrows(IllegalArgumentException.class, () -> new HudFrame.Detail("", "", 41, 40, List.of()));
        String longName = "🌿".repeat(60);
        var large = new HudFrame(0, 1, 1, 0, 0, 0, 0, 0, 0, 1, longName, longName, longName, longName, longName,
                List.of(longName, longName), new HudFrame.Detail(longName, longName, 0, 30, List.of(1, HudFrame.DISCONNECTED)));
        assertTrue(large.encode().length <= HudFrame.MAX_BYTES);
        assertEquals(8, HudFrame.decode(large.encode()).detail().skill().codePoints().count());
    }

    @Test
    void roundTripAndStrictBoundaries() throws IOException {
        byte[] bytes = FRAME.encode();
        assertEquals(FRAME, HudFrame.decode(bytes));
        assertTrue(bytes.length < HudFrame.MAX_BYTES);
        for (int n = 0; n < bytes.length; n++) {
            byte[] shortFrame = Arrays.copyOf(bytes, n);
            assertThrows(IOException.class, () -> HudFrame.decode(shortFrame));
        }
        assertThrows(IOException.class, () -> HudFrame.decode(Arrays.copyOf(bytes, bytes.length + 1)));
        assertThrows(IOException.class, () -> HudFrame.decode(new byte[HudFrame.MAX_BYTES + 1]));
        for (int offset : new int[]{0, 1, 5, 6, 7, 8, 12, 32}) {
            byte[] broken = bytes.clone();
            broken[offset] = -1;
            assertThrows(IOException.class, () -> HudFrame.decode(broken));
        }
    }

    @Test
    void longMapLabelsAndEmbeddedFormattingCannotEscapeTheirRow() throws IOException {
        String name = "§\n\t" + "🌿".repeat(100);
        HudFrame frame = new HudFrame(0, 0, 0, 0, 0, 0, 0, 0, 0, 1, name, name, name, name, name, List.of(name, name));
        assertTrue(frame.encode().length <= HudFrame.MAX_BYTES);
        assertEquals("🌿".repeat(29), HudFrame.decode(frame.encode()).map());
    }
}
