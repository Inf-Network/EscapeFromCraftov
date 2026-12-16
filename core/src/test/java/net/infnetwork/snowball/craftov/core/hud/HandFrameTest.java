package net.infnetwork.snowball.craftov.core.hud;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

final class HandFrameTest {
    private static final HexFormat HEX = HexFormat.of();
    private static final String HEADER = "01" + "00000000" + "00000000" + "00" + "00";

    @Test void versionOneUsesBigEndianCountsAndUtf8ByteLengths() throws IOException {
        var frame = new HandFrame("A🌿", 0x01020304, 0x11223344, "单", "OK", HandFrame.GREEN, 32);
        byte[] expected = HEX.parseHex("01" + "01020304" + "11223344" + "03" + "20"
                + "0541f09f8cbf" + "03e58d95" + "024f4b");
        assertArrayEquals(expected, frame.encode());
        assertEquals(frame, HandFrame.decode(expected));
        assertArrayEquals(new int[]{0, 1, 2, 3}, new int[]{HandFrame.MUTED, HandFrame.GOLD, HandFrame.RED, HandFrame.GREEN});
    }

    @Test void onlyACompleteClearMayOmitTheName() throws IOException {
        byte[] clear = HEX.parseHex(HEADER + "000000");
        assertArrayEquals(clear, HandFrame.EMPTY.encode());
        assertEquals(HandFrame.EMPTY, HandFrame.decode(clear));
        for (int offset : new int[]{4, 8, 9, 10}) {
            byte[] invalid = clear.clone();
            invalid[offset] = 1;
            assertThrows(IOException.class, () -> HandFrame.decode(invalid));
        }
        rejectLabels("00014100");
        rejectLabels("00000141");
        assertThrows(IllegalArgumentException.class, () -> new HandFrame("", 1, 0, "", "", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new HandFrame("\n§", 0, 0, "", "提示", 0, 0));
    }

    @Test void localLabelsAreCleanedBeforeComparisonWithoutSplittingCodePoints() throws IOException {
        String longLabel = "🌿".repeat(100);
        var frame = new HandFrame(longLabel, Integer.MAX_VALUE, Integer.MAX_VALUE, longLabel, longLabel, HandFrame.GOLD, 0);
        assertEquals("🌿".repeat(32), frame.name());
        assertEquals("🌿".repeat(8), frame.mode());
        assertEquals(frame.name(), frame.hint());
        byte[] bytes = frame.encode();
        assertEquals(302, bytes.length);
        assertEquals(384, HandFrame.MAX_BYTES);
        assertEquals(frame, HandFrame.decode(bytes));

        var clean = new HandFrame("物\n品", 0, 0, "单§次", "余\u0085量\ud800\ufffd", HandFrame.RED, 1);
        assertEquals(new HandFrame("物品", 0, 0, "单次", "余量", HandFrame.RED, 1), clean);
        assertEquals(clean, HandFrame.decode(clean.encode()));
    }

    @Test void invalidNumbersCannotWrapOnTheWire() {
        assertThrows(IllegalArgumentException.class, () -> new HandFrame("A", -1, 0, "", "", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new HandFrame("A", 0, -1, "", "", 0, 0));
        for (int tone : new int[]{-1, 4, 256}) {
            assertThrows(IllegalArgumentException.class, () -> new HandFrame("A", 0, 0, "", "", tone, 0));
        }
        for (int progress : new int[]{-1, 33, 256}) {
            assertThrows(IllegalArgumentException.class, () -> new HandFrame("A", 0, 0, "", "", 0, progress));
        }
        byte[] bytes = HEX.parseHex(HEADER + "01410000");
        for (int offset : new int[]{0, 1, 5, 9, 10}) {
            byte[] invalid = bytes.clone();
            invalid[offset] = (byte) switch (offset) {
                case 0 -> 2;
                case 9 -> 4;
                case 10 -> 33;
                default -> 128;
            };
            assertThrows(IOException.class, () -> HandFrame.decode(invalid));
        }
    }

    @Test void wireLabelsAreRejectedRatherThanSilentlyNormalized() {
        rejectLabels("21" + "41".repeat(33) + "0000");
        rejectLabels("014109" + "41".repeat(9) + "00");
        rejectLabels("01410021" + "41".repeat(33));
        for (String bad : new String[]{"0100", "010a", "027f41", "02c285", "02c2a7", "03efbfbd",
                "0180", "02c080", "03eda080", "02e58d", "04f4908080"}) {
            rejectLabels(bad + "0000");
            rejectLabels("0141" + bad + "00");
            rejectLabels("014100" + bad);
        }
    }

    private static void rejectLabels(String hex) {
        byte[] bytes = HEX.parseHex(HEADER + hex);
        assertThrows(IOException.class, () -> HandFrame.decode(bytes), hex);
    }

    @Test void rejectsTruncationInvalidLengthsAndTrailingBytes() {
        byte[] bytes = new HandFrame("物品", 10, 20, "单次", "提示", HandFrame.MUTED, 0).encode();
        for (int length = 0; length < bytes.length; length++) {
            byte[] prefix = Arrays.copyOf(bytes, length);
            assertThrows(IOException.class, () -> HandFrame.decode(prefix));
        }
        rejectLabels("ff410000");
        assertThrows(IOException.class, () -> HandFrame.decode(Arrays.copyOf(bytes, bytes.length + 1)));
        assertThrows(IOException.class, () -> HandFrame.decode(Arrays.copyOf(bytes, HandFrame.MAX_BYTES + 1)));
    }
}
