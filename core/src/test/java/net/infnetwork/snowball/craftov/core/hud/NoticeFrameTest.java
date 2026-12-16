package net.infnetwork.snowball.craftov.core.hud;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

final class NoticeFrameTest {
    private static final HexFormat HEX = HexFormat.of();
    private static final String HEADER = "010000000001";

    @Test void versionOneUsesRgbBigEndianTicksAndUtf8ByteLengths() throws IOException {
        var frame = new NoticeFrame("A🌿", "中!", 0xa1b2c3, 258);
        byte[] bytes = HEX.parseHex("01" + "a1b2c3" + "0102" + "0541f09f8cbf" + "04e4b8ad21");
        assertArrayEquals(bytes, frame.encode());
        assertEquals(frame, NoticeFrame.decode(bytes));
        var minimal = new NoticeFrame("A", "B", 0, 1);
        assertArrayEquals(HEX.parseHex(HEADER + "01410142"), minimal.encode());
        assertEquals(minimal, NoticeFrame.decode(minimal.encode()));
    }

    @Test void maximumFrameFitsBothUnsignedLengthPrefixes() throws IOException {
        String sender = "🌿".repeat(32);
        String message = "🌿".repeat(63) + "中";
        var frame = new NoticeFrame(sender, message, 0xffffff, 1200);
        byte[] bytes = frame.encode();
        assertEquals(391, NoticeFrame.MAX_BYTES);
        assertEquals(NoticeFrame.MAX_BYTES, bytes.length);
        assertArrayEquals(HEX.parseHex("01ffffff04b080"), Arrays.copyOf(bytes, 7));
        assertEquals(255, Byte.toUnsignedInt(bytes[7 + 128]));
        assertEquals(frame, NoticeFrame.decode(bytes));
        assertThrows(IllegalArgumentException.class, () -> new NoticeFrame(sender, "🌿".repeat(64), 0, 1));
        assertThrows(IOException.class, () -> NoticeFrame.decode(Arrays.copyOf(bytes, bytes.length + 1)));
    }

    @Test void rejectsOutOfRangeNumbersBeforeNarrowing() {
        for (int color : new int[]{-1, 0x1000000, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> new NoticeFrame("A", "B", color, 1));
        }
        for (int ticks : new int[]{-1, 0, 1201, 65535, 65537}) {
            assertThrows(IllegalArgumentException.class, () -> new NoticeFrame("A", "B", 0, ticks));
        }
        for (String ticks : new String[]{"0000", "04b1", "ffff"}) {
            reject("01000000" + ticks + "01410142");
        }
    }

    @Test void invalidLabelsCannotBeShortenedOrReplaced() {
        assertThrows(IllegalArgumentException.class, () -> new NoticeFrame("A".repeat(33), "B", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new NoticeFrame("A", "B".repeat(65), 0, 1));
        reject(HEADER + "21" + "41".repeat(33) + "0142");
        reject(HEADER + "0141" + "41" + "42".repeat(65));
        for (String bad : new String[]{null, "\ud800", "X\udc00Y", "\ud800\ud800"}) {
            rejectLocal(bad);
        }
        for (String bad : new String[]{"", "   ", "\u3000\u00a0", "A\nB", "A\rB", "A\tB", "A\u0000B", "A\u0085B",
                "A\u2028B", "A\u2029B", "A§B", "A\ufffdB", "A\u202eB", "A\u200bB", "A\ufeffB"}) {
            rejectLocal(bad);
            rejectWireText(HEX.formatHex(bad.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test void rejectsMalformedUtf8InEitherString() {
        for (String hex : new String[]{"80", "c080", "e228a1", "eda080", "edb080", "e4b8", "f4908080", "ff"}) {
            rejectWireText(hex);
        }
    }

    @Test void rejectsWrongVersionTruncationLengthMismatchAndTrailingBytes() {
        byte[] bytes = new NoticeFrame("队友", "找到 芯片", 0xff4d4d, 100).encode();
        for (int length = 0; length < bytes.length; length++) {
            byte[] prefix = Arrays.copyOf(bytes, length);
            assertThrows(IOException.class, () -> NoticeFrame.decode(prefix));
        }
        reject("00000000000101410142");
        reject("02000000000101410142");
        reject(HEADER + "ff410142");
        reject(HEADER + "0141ff42");
        reject(HEADER + "0141014200");
    }

    private static void rejectLocal(String text) {
        assertThrows(IllegalArgumentException.class, () -> new NoticeFrame(text, "B", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new NoticeFrame("A", text, 0, 1));
    }

    private static void rejectWireText(String hex) {
        String field = HEX.toHexDigits((byte) (hex.length() / 2)) + hex;
        reject(HEADER + field + "0142");
        reject(HEADER + "0141" + field);
    }

    private static void reject(String hex) {
        byte[] bytes = HEX.parseHex(hex);
        assertThrows(IOException.class, () -> NoticeFrame.decode(bytes), hex);
    }
}
