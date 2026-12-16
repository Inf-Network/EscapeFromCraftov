package net.infnetwork.snowball.craftov.core.hud;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** One private squad notice with an RGB text color and a lifetime in game ticks. */
public record NoticeFrame(String sender, String message, int color, int ticks) {
    public static final int VERSION = 1;
    private static final int SENDER_LIMIT = 32, MESSAGE_LIMIT = 64;
    // Six header bytes, two length prefixes, and at most 128 and 255 UTF-8 bytes.
    public static final int MAX_BYTES = 6 + 2 + SENDER_LIMIT * 4 + 255;

    public NoticeFrame {
        if (color < 0 || color > 0xffffff || ticks < 1 || ticks > 1200) {
            throw new IllegalArgumentException("Invalid HUD notice color or lifetime");
        }
        checkText(sender, SENDER_LIMIT);
        checkText(message, MESSAGE_LIMIT);
    }

    private static void checkText(String text, int limit) {
        if (text == null) throw new IllegalArgumentException("Missing HUD notice text");
        boolean blank = true;
        int count = 0;
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            int type = Character.getType(c);
            if (++count > limit || Character.isISOControl(c) || c == '§' || c == 0xfffd
                    || type == Character.SURROGATE || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                throw new IllegalArgumentException("Invalid HUD notice text");
            }
            if (!Character.isSpaceChar(c)) blank = false;
            i += Character.charCount(c);
        }
        // A message of 64 supplementary characters fits the code point limit but overflows a u8.
        if (blank || text.getBytes(StandardCharsets.UTF_8).length > 255) {
            throw new IllegalArgumentException("Blank or oversized HUD notice text");
        }
    }

    public byte[] encode() {
        var bytes = new ByteArrayOutputStream(64);
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            out.writeByte(color >>> 16);
            out.writeByte(color >>> 8);
            out.writeByte(color);
            out.writeShort(ticks);
            writeText(out, sender);
            writeText(out, message);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return bytes.toByteArray();
    }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeByte(bytes.length);
        out.write(bytes);
    }

    private static String readText(DataInputStream in) throws IOException {
        byte[] bytes = new byte[in.readUnsignedByte()];
        in.readFully(bytes);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    public static NoticeFrame decode(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("Oversized HUD notice");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readUnsignedByte() != VERSION) throw new IOException("Unknown HUD notice version");
            int color = in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            int ticks = in.readUnsignedShort();
            String sender = readText(in), message = readText(in);
            if (in.available() != 0) throw new IOException("Trailing HUD notice bytes");
            return new NoticeFrame(sender, message, color, ticks);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(invalid);
        }
    }
}
