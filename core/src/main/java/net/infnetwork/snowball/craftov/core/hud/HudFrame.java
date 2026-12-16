package net.infnetwork.snowball.craftov.core.hud;

import org.jspecify.annotations.Nullable;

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
                       String hint, String compass, List<String> mates, @Nullable Detail detail) {
    public static final int DETAILED = 2;
    public static final int CONDITION = 3;
    public static final int DISCONNECTED = 255, DOWNED = 254;

    /** Durability is -1 for an empty slot. Bits 0..6 are head, chest, abdomen, left/right arm, left/right leg. */
    public record Condition(int helmet, int armor, int headGrade, int bodyGrade, int bleeding, int heavyBleeding,
                            int fractures, boolean painkiller) {
        public Condition {
            if (helmet < -1 || helmet > 100 || armor < -1 || armor > 100
                    || headGrade < 0 || headGrade > 255 || bodyGrade < 0 || bodyGrade > 255
                    || ((bleeding | heavyBleeding | fractures) & ~0x7f) != 0) {
                throw new IllegalArgumentException("Invalid HUD condition");
            }
        }

        private void writeTo(DataOutputStream out) throws IOException {
            out.writeByte(helmet == -1 ? 255 : helmet);
            out.writeByte(armor == -1 ? 255 : armor);
            out.writeByte(headGrade);
            out.writeByte(bodyGrade);
            out.writeByte(bleeding);
            out.writeByte(heavyBleeding);
            out.writeByte(fractures);
            out.writeBoolean(painkiller);
        }

        private static Condition readFrom(DataInputStream in) throws IOException {
            int helmet = in.readUnsignedByte(), armor = in.readUnsignedByte();
            int headGrade = in.readUnsignedByte(), bodyGrade = in.readUnsignedByte();
            int bleeding = in.readUnsignedByte(), heavy = in.readUnsignedByte(), fractures = in.readUnsignedByte();
            // DataInputStream.readBoolean would also accept every reserved nonzero value.
            int painkiller = in.readUnsignedByte();
            if (painkiller > 1) throw new IOException("Invalid HUD painkiller flag");
            return new Condition(helmet == 255 ? -1 : helmet, armor == 255 ? -1 : armor, headGrade, bodyGrade,
                    bleeding, heavy, fractures, painkiller == 1);
        }
    }

    /** Ally states follow the same roster order as the labels in this frame, never a prior sample. */
    public record Detail(String operator, String skill, int cooldown, int duration, List<Integer> health,
                         @Nullable Condition condition) {
        public Detail(String operator, String skill, int cooldown, int duration, List<Integer> health) {
            this(operator, skill, cooldown, duration, health, null);
        }

        public Detail {
            health = List.copyOf(health);
            if (cooldown < 0 || cooldown > duration || duration > 65535 || health.size() > 2
                    || health.stream().anyMatch(n -> n != DISCONNECTED && n != DOWNED && (n < 0 || n > 100))) {
                throw new IllegalArgumentException("Invalid HUD details");
            }
        }
    }

    public HudFrame(int ticks, int health, int stamina, int flags, int holdLeft, int holdTotal,
                    int x, int y, int z, int squad, String map, String exit, String bearing,
                    String hint, String compass, List<String> mates) {
        this(ticks, health, stamina, flags, holdLeft, holdTotal, x, y, z, squad, map, exit, bearing,
                hint, compass, mates, null);
    }

    public HudFrame withDetail(Detail detail) {
        return new HudFrame(ticks, health, stamina, flags, holdLeft, holdTotal, x, y, z, squad, map, exit, bearing,
                hint, compass, mates, detail);
    }

    public static final int VERSION = 1;
    public static final int MAX_BYTES = 1024;
    public static final int DOWN = 1, TIRED = 2, HEAVY = 4, BLOCKED = 8;

    public HudFrame {
        mates = List.copyOf(mates);
        if (ticks < 0 || health < 0 || health > 100 || stamina < 0 || stamina > 100
                || flags < 0 || flags > 15 || holdLeft < 0 || holdLeft > holdTotal
                || detail != null && detail.health().size() != mates.size()
                || (holdLeft == 0) != (holdTotal == 0) || squad < 1 || mates.size() > 2) {
            throw new IllegalArgumentException("Invalid HUD sample");
        }
    }

    public boolean has(int flag) { return (flags & flag) != 0; }

    public byte[] encode() {
        var bytes = new ByteArrayOutputStream(160);
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(detail == null ? VERSION : detail.condition() == null ? DETAILED : CONDITION);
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
            if (detail != null) {
                // The largest v2 frame is 1008 bytes, leaving room for the fixed eight-byte v3 tail.
                writeText(out, detail.operator(), 8);
                writeText(out, detail.skill(), 8);
                out.writeShort(detail.cooldown());
                out.writeShort(detail.duration());
                for (int state : detail.health()) out.writeByte(state);
                if (detail.condition() != null) detail.condition().writeTo(out);
            }
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return bytes.toByteArray();
    }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        writeText(out, text, 32);
    }

    private static void writeText(DataOutputStream out, String text, int limit) throws IOException {
        // Bound even unusually long custom map labels before UTF-8 encoding. No formatting codes.
        StringBuilder label = new StringBuilder();
        text.codePoints().limit(limit).filter(c -> !Character.isISOControl(c) && c != '§').forEach(label::appendCodePoint);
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
            int version = in.readUnsignedByte();
            if (version != VERSION && version != DETAILED && version != CONDITION) throw new IOException("Unknown HUD version");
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
            Detail detail = null;
            if (version == DETAILED || version == CONDITION) {
                String operator = readText(in), skill = readText(in);
                if (operator.codePointCount(0, operator.length()) > 8 || skill.codePointCount(0, skill.length()) > 8) {
                    throw new IOException("Invalid operator label");
                }
                int cooldown = in.readUnsignedShort(), duration = in.readUnsignedShort();
                var states = new java.util.ArrayList<Integer>(mates.size());
                for (int i = 0; i < mates.size(); i++) states.add(in.readUnsignedByte());
                detail = new Detail(operator, skill, cooldown, duration, states,
                        version == CONDITION ? Condition.readFrom(in) : null);
            }
            if (in.available() != 0) throw new IOException("Trailing HUD bytes");
            return new HudFrame(ticks, hp, stamina, flags, left, total, x, y, z, squad, map, exit, bearing, hint, compass, mates, detail);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(invalid);
        }
    }
}
