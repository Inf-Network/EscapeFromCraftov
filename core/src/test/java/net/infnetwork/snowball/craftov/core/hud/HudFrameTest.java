package net.infnetwork.snowball.craftov.core.hud;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class HudFrameTest {
    private static final HudFrame FRAME = new HudFrame(11999, 71, 94, HudFrame.TIRED, 4, 60,
            -40, 65, 3, 2, "锈港", "北门", "↑ 前方 1米", "余 1 人", "↖ ↑", List.of("A 23m", "B 断线"));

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
