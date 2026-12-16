package net.infnetwork.snowball.craftov.core.hud;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class HudFrameTest {
    private static final HudFrame FRAME = new HudFrame(11999, 71, 94, HudFrame.TIRED, 4, 60,
            -40, 65, 3, 2, "锈港", "北门", "↑ 前方 1米", "余 1 人", "↖ ↑", List.of("A 23m", "B 断线"));

    @Test void conditionAppendsEightBytesWithoutChangingEitherLegacyFormat() throws IOException {
        // Fixed wire fixtures catch a coordinated encoder/decoder change that a round trip would miss.
        var base = new HudFrame(1, 100, 75, 3, 2, 20, -2, 64, 0, 1, "M", "E", "N", "", "", List.of("A", "B"));
        var states = List.of(1, HudFrame.DOWNED);
        var v2 = base.withDetail(new HudFrame.Detail("O", "S", 3, 40, states));
        var condition = new HudFrame.Condition(-1, 0, 255, 128, 0x41, 2, 127, true);
        var v3 = base.withDetail(new HudFrame.Detail("O", "S", 3, 40, states, condition));
        String common = "00000001644b030000000200000014fffffffe000000400000000000000001"
                + "014d0145014e00000201410142";
        String detail = "014f01530003002801fe";
        assertWire(base, "01" + common);
        assertWire(v2, "02" + common + detail);
        assertWire(v3, "03" + common + detail + "ff00ff8041027f01");
        assertArrayEquals(v2.encode(), base.withDetail(new HudFrame.Detail("O", "S", 3, 40, states, null)).encode());
        assertNull(HudFrame.decode(v2.encode()).detail().condition());
    }

    private static void assertWire(HudFrame frame, String hex) throws IOException {
        byte[] expected = HexFormat.of().parseHex(hex);
        assertArrayEquals(expected, frame.encode());
        assertEquals(frame, HudFrame.decode(expected));
    }

    @Test void worstCaseConditionFitsTheOriginalLimit() throws IOException {
        String label = "🌿".repeat(32), shortLabel = "🌿".repeat(8);
        var condition = new HudFrame.Condition(100, -1, 0, 255, 127, 127, 127, false);
        var detail = new HudFrame.Detail(shortLabel, shortLabel, 65535, 65535,
                List.of(HudFrame.DISCONNECTED, HudFrame.DOWNED), condition);
        var largest = new HudFrame(1, 100, 100, 15, 0, 0, 0, 0, 0, 1, label, label, label, label, label,
                List.of(label, label), detail);
        byte[] encoded = largest.encode();
        assertEquals(1024, HudFrame.MAX_BYTES);
        assertEquals(1016, encoded.length);
        assertEquals(0, encoded[encoded.length - 1]);
        assertEquals(largest, HudFrame.decode(encoded));
        assertThrows(IOException.class, () -> HudFrame.decode(Arrays.copyOf(encoded, HudFrame.MAX_BYTES + 1)));
    }

    @Test void versionThreeRequiresExactlyOneValidCondition() throws IOException {
        var condition = new HudFrame.Condition(0, 100, 128, 254, 0, 0, 0, false);
        var solo = new HudFrame(0, 0, 0, 0, 0, 0, 0, 0, 0, 1, "", "", "", "", "", List.of(),
                new HudFrame.Detail("", "", 0, 0, List.of(), condition));
        byte[] bytes = solo.encode();
        assertEquals(HudFrame.CONDITION, bytes[0]);
        assertEquals(solo, HudFrame.decode(bytes));
        for (int n = 0; n < bytes.length; n++) {
            byte[] truncated = Arrays.copyOf(bytes, n);
            assertThrows(IOException.class, () -> HudFrame.decode(truncated));
        }
        assertThrows(IOException.class, () -> HudFrame.decode(Arrays.copyOf(bytes, bytes.length + 1)));
        for (int version : new int[]{1, 2, 4}) rejectByte(bytes, 0, version);
        int start = bytes.length - 8;
        for (int i : new int[]{0, 1}) {
            rejectByte(bytes, start + i, 101);
            rejectByte(bytes, start + i, 254);
        }
        for (int i : new int[]{4, 5, 6}) rejectByte(bytes, start + i, 128);
        for (int value : new int[]{2, 128, 255}) rejectByte(bytes, start + 7, value);
    }

    private static void rejectByte(byte[] bytes, int index, int value) {
        byte[] invalid = bytes.clone();
        invalid[index] = (byte) value;
        assertThrows(IOException.class, () -> HudFrame.decode(invalid), "offset " + index + " value " + value);
    }

    @Test void conditionRejectsOutOfRangeValuesBeforeNarrowing() {
        for (int value : new int[]{-2, 101, 255}) {
            assertThrows(IllegalArgumentException.class, () -> new HudFrame.Condition(value, 0, 0, 0, 0, 0, 0, false));
            assertThrows(IllegalArgumentException.class, () -> new HudFrame.Condition(0, value, 0, 0, 0, 0, 0, false));
        }
        for (int value : new int[]{-1, 256}) {
            assertThrows(IllegalArgumentException.class, () -> new HudFrame.Condition(0, 0, value, 0, 0, 0, 0, false));
            assertThrows(IllegalArgumentException.class, () -> new HudFrame.Condition(0, 0, 0, value, 0, 0, 0, false));
        }
        for (int value : new int[]{-1, 128, 256}) {
            assertThrows(IllegalArgumentException.class, () -> new HudFrame.Condition(0, 0, 0, 0, value, 0, 0, false));
            assertThrows(IllegalArgumentException.class, () -> new HudFrame.Condition(0, 0, 0, 0, 0, value, 0, false));
            assertThrows(IllegalArgumentException.class, () -> new HudFrame.Condition(0, 0, 0, 0, 0, 0, value, false));
        }
    }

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
