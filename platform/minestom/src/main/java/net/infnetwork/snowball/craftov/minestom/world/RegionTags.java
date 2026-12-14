package net.infnetwork.snowball.craftov.minestom.world;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Recognize repeated, unfinished chunks around a read-only template without building their NBT trees again. */
final class RegionTags {
    private static final BinaryTagIO.Reader READER = BinaryTagIO.reader(8 << 20);
    private static final int LIMIT = 8192;
    // At most 128 KiB per template. A size collision just evicts an older example.
    private final AtomicReferenceArray<byte[]> unfinished = new AtomicReferenceArray<>(16);

    @Nullable CompoundBinaryTag read(byte[] bytes, BinaryTagIO.Compression compression) throws IOException {
        // Only small zlib records are worth probing. Fall back to the original bounded reader
        // for any other encoding, long output, corrupt data, or an unfamiliar root layout.
        if (compression == BinaryTagIO.Compression.ZLIB && bytes.length <= 512) {
            byte[] raw = new byte[LIMIT];
            int length = inflate(bytes, raw);
            if (length > 0) {
                int from = bodyStart(raw, length);
                if (from >= 0) {
                    int index = length % unfinished.length();
                    byte[] known = unfinished.get(index);
                    if (known != null && Arrays.equals(raw, from, length, known, 0, known.length)) return null;
                    var tag = READER.read((DataInput) new DataInputStream(new ByteArrayInputStream(raw, 0, length)));
                    if ("minecraft:full".equals(tag.getString("Status"))) return tag;
                    unfinished.set(index, Arrays.copyOfRange(raw, from, length));
                    return null;
                }
            }
        }
        return READER.read(new ByteArrayInputStream(bytes), compression);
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
