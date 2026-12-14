package net.infnetwork.snowball.craftov.minestom.world;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Read only the immutable terrain of a template. Each destination chunk owns its position and palettes. */
final class RegionTags {
    private static final BinaryTagIO.Reader READER = BinaryTagIO.reader(8 << 20);
    private static final int LIMIT = 8192;
    // At most 128 KiB per template. A size collision just evicts an older example.
    private final AtomicReferenceArray<byte[]> unfinished = new AtomicReferenceArray<>(16);

    // Parallel loads may borrow the buffer exclusively. Contention costs a temporary allocation.
    private final AtomicReference<byte[]> spare = new AtomicReference<>();
    private volatile @Nullable Example complete;

    // Never reuse the root compound: xPos, zPos and other leading numbers belong to each source record.
    record Data(ListBinaryTag sections, ListBinaryTag entities, CompoundBinaryTag heights) {
        static @Nullable Data project(CompoundBinaryTag root) {
            if (!"minecraft:full".equals(root.getString("Status"))) return null;
            return new Data(root.getList("sections"), root.getList("block_entities"), root.getCompound("Heightmaps"));
        }
    }

    private record Example(byte[] body, Data data) {}

    @Nullable Data read(byte[] bytes, BinaryTagIO.Compression compression) throws IOException {
        if (compression == BinaryTagIO.Compression.ZLIB && bytes.length <= 512) {
            byte[] raw = spare.getAndSet(null);
            if (raw == null) raw = new byte[LIMIT];
            try {
                int length = inflate(bytes, raw);
                int from = length > 0 ? bodyStart(raw, length) : -1;
                if (from >= 0) return small(raw, from, length);
            } finally {
                spare.compareAndSet(null, raw);
            }
        }
        return Data.project(READER.read(new ByteArrayInputStream(bytes), compression));
    }

    private @Nullable Data small(byte[] raw, int from, int length) throws IOException {
        int index = length % unfinished.length();
        byte[] known = unfinished.get(index);
        if (known != null && Arrays.equals(raw, from, length, known, 0, known.length)) return null;
        var last = complete;
        if (last != null && Arrays.equals(raw, from, length, last.body, 0, last.body.length)) return last.data;
        var input = new DataInputStream(new ByteArrayInputStream(raw, 0, length));
        var data = Data.project(READER.read((DataInput) input));
        byte[] body = Arrays.copyOfRange(raw, from, length);
        if (data == null) unfinished.set(index, body);
        else complete = new Example(body, data);
        return data;
    }

    private static int inflate(byte[] bytes, byte[] raw) {
        try (var inflater = new Inflater()) {
            inflater.setInput(bytes);
            int length = inflater.inflate(raw);
            return inflater.finished() ? length : -1;
        } catch (DataFormatException invalid) {
            return -1;
        }
    }

    /** Only skip complete root numeric fields (including coordinates) and empty lists. The
     * first string or compound, including any possible Status string, stays in the exact match. */
    private static int bodyStart(byte[] raw, int length) {
        var in = new DataInputStream(new ByteArrayInputStream(raw, 0, length));
        try {
            if (in.readUnsignedByte() != 10 || !in.readUTF().isEmpty()) return -1;
            while (true) {
                int start = length - in.available();
                int type = in.readUnsignedByte();
                if (type != 3 && type != 4 && type != 9) return start;
                in.readUTF();
                if (type == 9) {
                    if (in.readUnsignedByte() != 0 || in.readInt() != 0) return start;
                } else in.skipNBytes(type == 3 ? 4 : 8);
            }
        } catch (IOException malformed) {
            return -1;
        }
    }
}
