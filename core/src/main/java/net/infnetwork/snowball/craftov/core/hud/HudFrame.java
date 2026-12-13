package net.infnetwork.snowball.craftov.core.hud;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** One private raid display sample. This codec is also compiled into the standalone client. */
public record HudFrame(int ticks, int health, int stamina, int flags, int holdLeft, int holdTotal,
                       int x, int y, int z, int squad, String map, String exit, String bearing,
                       String hint, String compass, List<String> mates) {
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 1024;
    public static final int DOWN = 1, TIRED = 2, HEAVY = 4, BLOCKED = 8;

    public HudFrame {
        mates = List.copyOf(mates);
        if (ticks < 0 || health < 0 || health > 100 || stamina < 0 || stamina > 100
                || flags < 0 || flags > 15 || holdLeft < 0 || holdLeft > holdTotal
                || (holdLeft == 0) != (holdTotal == 0) || squad < 1 || mates.size() > 2) {
            throw new IllegalArgumentException("Invalid HUD sample");
        }
    }

    public boolean has(int flag) { return (flags & flag) != 0; }

    public byte[] encode() {
        var bytes = new ByteArrayOutputStream(160);
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            out.writeInt(ticks);
            out.writeByte(health);
            out.writeByte(stamina);
            out.writeByte(flags);
            out.writeInt(holdLeft);
            out.writeInt(holdTotal);
            out.writeInt(x);
            out.writeInt(y);
            out.writeInt(z);
            out.writeInt(squad);
            for (String text : List.of(map, exit, bearing, hint, compass)) writeText(out, text);
            out.writeByte(mates.size());
            for (String mate : mates) writeText(out, mate);
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return bytes.toByteArray();
    }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        // Bound even unusually long custom map labels before UTF-8 encoding. No formatting codes.
        StringBuilder label = new StringBuilder();
        text.codePoints().limit(32).filter(c -> !Character.isISOControl(c) && c != '§').forEach(label::appendCodePoint);
        byte[] bytes = label.toString().getBytes(StandardCharsets.UTF_8);
        out.writeByte(bytes.length);
        out.write(bytes);
    }

    private static String readText(DataInputStream in) throws IOException {
        int size = in.readUnsignedByte();
        if (size > 128 || size > in.available()) throw new IOException("Invalid HUD label length");
        String label = new String(in.readNBytes(size), StandardCharsets.UTF_8);
        if (label.codePoints().anyMatch(c -> Character.isISOControl(c) || c == '§' || c == 0xfffd)) {
            throw new IOException("Invalid HUD text");
        }
        return label;
    }

    public static HudFrame decode(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("Oversized HUD sample");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readUnsignedByte() != VERSION) throw new IOException("Unknown HUD version");
            int ticks = in.readInt(), hp = in.readUnsignedByte(), stamina = in.readUnsignedByte(), flags = in.readUnsignedByte();
            int left = in.readInt(), total = in.readInt();
            int x = in.readInt(), y = in.readInt(), z = in.readInt(), squad = in.readInt();
            String map = readText(in), exit = readText(in), bearing = readText(in), hint = readText(in), compass = readText(in);
            var mates = switch (in.readUnsignedByte()) {
                case 0 -> List.<String>of();
                case 1 -> List.of(readText(in));
                case 2 -> List.of(readText(in), readText(in));
                default -> throw new IOException("Invalid HUD squad size");
            };
            if (in.available() != 0) throw new IOException("Trailing HUD bytes");
            return new HudFrame(ticks, hp, stamina, flags, left, total, x, y, z, squad, map, exit, bearing, hint, compass, mates);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(invalid);
        }
    }
}
