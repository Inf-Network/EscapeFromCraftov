package net.infnetwork.snowball.craftov.core.hud;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Independent snapshot of the player's held item. An empty frame clears the entire hand panel. */
public record HandFrame(String name, int remaining, int reserve, String mode, String hint, int tone, int progress) {
    public static final int VERSION = 1, MAX_BYTES = 384;
    public static final int MUTED = 0, GOLD = 1, RED = 2, GREEN = 3;
    public static final HandFrame EMPTY = new HandFrame("", 0, 0, "", "", MUTED, 0);

    public HandFrame {
        if (remaining < 0 || reserve < 0 || tone < MUTED || tone > GREEN || progress < 0 || progress > 32) {
            throw new IllegalArgumentException("Invalid hand HUD values");
        }
        name = label(name, 32);
        mode = label(mode, 8);
        hint = label(hint, 32);
        if (name.isEmpty() && (remaining != 0 || reserve != 0 || !mode.isEmpty() || !hint.isEmpty()
                || tone != MUTED || progress != 0)) {
            throw new IllegalArgumentException("Incomplete hand HUD clear");
        }
    }

    // Normalize before comparing snapshots so discarded label text cannot cause redundant updates.
    private static String label(String text, int limit) {
        var result = new StringBuilder(limit);
        text.codePoints().filter(c -> !Character.isISOControl(c) && c != '§' && c != 0xfffd
                && Character.getType(c) != Character.SURROGATE).limit(limit).forEach(result::appendCodePoint);
        return result.toString();
    }

    public byte[] encode() {
        // Even with four-byte code points the three labels take at most 128, 32 and 128 bytes.
        var bytes = new ByteArrayOutputStream(64);
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            out.writeInt(remaining);
            out.writeInt(reserve);
            out.writeByte(tone);
            out.writeByte(progress);
            writeText(out, name);
            writeText(out, mode);
            writeText(out, hint);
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
        int length = in.readUnsignedByte();
        if (length > in.available()) throw new IOException("Truncated hand HUD label");
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readNBytes(length))).toString();
    }

    public static HandFrame decode(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("Oversized hand HUD sample");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readUnsignedByte() != VERSION) throw new IOException("Unknown hand HUD version");
            int remaining = in.readInt(), reserve = in.readInt();
            int tone = in.readUnsignedByte(), progress = in.readUnsignedByte();
            String name = readText(in), mode = readText(in), hint = readText(in);
            if (in.available() != 0) throw new IOException("Trailing hand HUD bytes");
            var frame = new HandFrame(name, remaining, reserve, mode, hint, tone, progress);
            // Only locally constructed labels may be cleaned or shortened.
            if (!name.equals(frame.name) || !mode.equals(frame.mode) || !hint.equals(frame.hint)) {
                throw new IOException("Invalid hand HUD label");
            }
            return frame;
        } catch (IllegalArgumentException invalid) {
            throw new IOException(invalid);
        }
    }
}
