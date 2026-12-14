package bench;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.IdentityHashMap;

/** A fixed-width, in-memory tick trace for one paired leg. No disk writes until shutdown. */
final class TickLog {
    private static final int PLAYERS = 8;
    private static final int HEADER = 24;
    private static final int STRIDE = HEADER + PLAYERS * 16;
    private final ByteBuffer data = ByteBuffer.allocate(STRIDE * 5000);
    private final String prefix = "pb" + System.getProperty("paired.tag");
    private final IdentityHashMap<Object, Integer> worlds = new IdentityHashMap<>();
    private final int[] seen = new int[PLAYERS + 2];
    private int ticks, offset, entities;

    void begin(int online) {
        offset = ticks++ * STRIDE;
        if (offset >= data.capacity()) throw new IllegalStateException("Tick trace full");
        data.putLong(offset, System.currentTimeMillis());
        data.putLong(offset + 8, System.nanoTime());
        data.putInt(offset + 16, online);
        entities = 0;
    }

    // Return true once per occupied world so both adapters count its entities only once.
    boolean player(String name, Object world, boolean raid, double x, double y, double z) {
        int i = name.charAt(name.length() - 1) - '0';
        if (i < 0 || i >= PLAYERS || !name.startsWith(prefix) || name.length() != prefix.length() + 1) return false;
        int id = worlds.computeIfAbsent(world, ignored -> worlds.size() + 1);
        int pos = offset + HEADER + 16 * i;
        data.putInt(pos, raid ? id : -id);
        data.putInt(pos + 4, millimeters(x));
        data.putInt(pos + 8, millimeters(y));
        data.putInt(pos + 12, millimeters(z));
        if (seen[id] == ticks) return false;
        seen[id] = ticks;
        return true;
    }

    private static int millimeters(double coordinate) {
        if (!Double.isFinite(coordinate)) throw new IllegalArgumentException("Invalid position");
        return Math.toIntExact(Math.round(coordinate * 1000));
    }

    void entities(int count) { entities += count; }
    void end() { data.putInt(offset + 20, entities); }

    void save() {
        try (var out = Files.newOutputStream(Path.of("paired-ticks.bin"), StandardOpenOption.CREATE_NEW)) {
            out.write(data.array(), 0, ticks * STRIDE);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
