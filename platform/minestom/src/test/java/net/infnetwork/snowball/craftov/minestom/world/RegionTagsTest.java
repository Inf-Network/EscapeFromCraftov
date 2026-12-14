package net.infnetwork.snowball.craftov.minestom.world;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.zip.DeflaterOutputStream;

import static net.kyori.adventure.nbt.BinaryTagIO.Compression.ZLIB;
import static org.junit.jupiter.api.Assertions.*;

final class RegionTagsTest {
    private final RegionTags tags = new RegionTags();

    /** Match the leading coordinate fields and empty tick list in the exported templates. */
    private static byte[] chunk(int x, String status) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(3); out.writeUTF("xPos"); out.writeInt(x);
            out.writeByte(9); out.writeUTF("block_ticks"); out.writeByte(0); out.writeInt(0);
            out.writeByte(4); out.writeUTF("InhabitedTime"); out.writeLong(x * 2L);
            out.writeByte(3); out.writeUTF("zPos"); out.writeInt(-x);
            out.writeByte(10); out.writeUTF("nested");
            out.writeByte(8); out.writeUTF("Status"); out.writeUTF("minecraft:full");
            out.writeByte(0);
            out.writeByte(8); out.writeUTF("Status"); out.writeUTF(status);
            out.writeByte(9); out.writeUTF("block_entities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(3); out.writeUTF("x"); out.writeInt(x);
            out.writeByte(3); out.writeUTF("z"); out.writeInt(-x);
            out.writeByte(0);
            out.writeByte(0);
        }
        return bytes.toByteArray();
    }

    @Test void onlyIdenticalUnfinishedBodiesAreSkipped() throws IOException {
        assertNull(tags.read(chunk(1, "minecraft:void"), ZLIB));
        assertNull(tags.read(chunk(-99, "minecraft:void"), ZLIB));
        // Same length and cache slot as the unfinished record, including the nested full tag.
        for (int x : new int[]{-1, 2, 99}) {
            var full = tags.read(chunk(x, "minecraft:full"), ZLIB);
            assertNotNull(full);
            assertEquals(x, full.entities().getCompound(0).getInt("x"));
            assertEquals(-x, full.entities().getCompound(0).getInt("z"));
            assertSame(full, tags.read(chunk(x, "minecraft:full"), ZLIB));
        }
    }

    @Test void coordinatesMayDifferButTerrainMustMatchExactly() throws IOException {
        var data = CompoundBinaryTag.builder().putInt("xPos", 12).putInt("zPos", -7)
                .putString("Status", "minecraft:full").put("sections", ListBinaryTag.from(java.util.List.of(
                        CompoundBinaryTag.builder().putInt("Y", 2).build()))).build();
        var first = readFull(12, 2);
        assertEquals(RegionTags.Data.project(data), first);
        assertSame(first, readFull(-300, 2));
        assertEquals(3, readFull(-300, 3).sections().getCompound(0).getInt("Y"));
        assertEquals(2, first.sections().getCompound(0).getInt("Y"));
    }

    private RegionTags.Data readFull(int x, int section) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(3); out.writeUTF("xPos"); out.writeInt(x);
            out.writeByte(3); out.writeUTF("zPos"); out.writeInt(-7);
            out.writeByte(8); out.writeUTF("Status"); out.writeUTF("minecraft:full");
            out.writeByte(9); out.writeUTF("sections"); out.writeByte(10); out.writeInt(1);
            out.writeByte(3); out.writeUTF("Y"); out.writeInt(section);
            out.writeByte(0); out.writeByte(0);
        }
        return tags.read(bytes.toByteArray(), ZLIB);
    }

    @Test void concurrentReadersNeverDiscardCompleteChunks() throws Exception {
        try (var workers = Executors.newFixedThreadPool(4)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 300; i++) {
                int x = i;
                futures.add(workers.submit(() -> {
                    String status = switch (x % 3) {
                        case 0 -> "minecraft:full";
                        case 1 -> "minecraft:void";
                        default -> "minecraft:skip";
                    };
                    var result = tags.read(chunk(x, status), ZLIB);
                    if (x % 3 == 0) assertEquals(x, result.entities().getCompound(0).getInt("x"));
                    else assertNull(result);
                    return null;
                }));
            }
            for (var future : futures) future.get();
        }
    }

    @Test void largerAndAlternateEncodingsKeepOriginalPayloadsAndErrors() throws IOException {
        var sample = CompoundBinaryTag.builder().putString("Status", "minecraft:full")
                .put("Heightmaps", CompoundBinaryTag.builder().putByteArray("payload", new byte[16384]).build()).build();
        for (var format : new BinaryTagIO.Compression[]{ZLIB, BinaryTagIO.Compression.NONE, BinaryTagIO.Compression.GZIP}) {
            var out = new ByteArrayOutputStream();
            BinaryTagIO.writer().write(sample, out, format);
            assertEquals(RegionTags.Data.project(sample), tags.read(out.toByteArray(), format));
        }
        var valid = chunk(0, "minecraft:void");
        assertNull(tags.read(valid, ZLIB));
        assertThrows(IOException.class, () -> tags.read(Arrays.copyOf(valid, 10), ZLIB));
    }
}
