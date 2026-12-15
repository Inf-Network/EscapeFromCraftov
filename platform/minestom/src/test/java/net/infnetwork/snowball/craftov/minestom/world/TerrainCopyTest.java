package net.infnetwork.snowball.craftov.minestom.world;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.world.DimensionType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class TerrainCopyTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Stage extends InstanceContainer implements Terrain.Preheating, AutoCloseable {
        private final Terrain.Warmup warmup;

        Stage(Terrain loader, Terrain.Warmup warmup) {
            super(UUID.randomUUID(), DimensionType.OVERWORLD, loader);
            this.warmup = warmup;
            MinecraftServer.getInstanceManager().registerInstance(this);
        }

        @Override public Terrain.Warmup warmup() { return warmup; }
        @Override public void close() { MinecraftServer.getInstanceManager().unregisterInstance(this); }
    }

    // A small uncompressed region with non-uniform light, two palettes and a static sign.
    private static Path region(Path dir, String text) throws IOException {
        var blocks = ListBinaryTag.from(List.of(CompoundBinaryTag.builder().putString("Name", "minecraft:air").build(),
                CompoundBinaryTag.builder().putString("Name", "minecraft:oak_sign").build()));
        var biomes = ListBinaryTag.from(List.of(StringBinaryTag.stringBinaryTag("minecraft:plains"),
                StringBinaryTag.stringBinaryTag("minecraft:desert")));
        byte[] light = new byte[2048];
        light[0] = 42;
        var section = CompoundBinaryTag.builder().putByte("Y", (byte) 4)
                .put("block_states", CompoundBinaryTag.builder().put("palette", blocks).putLongArray("data", new long[]{1}).build())
                .put("biomes", CompoundBinaryTag.builder().put("palette", biomes).putLongArray("data", new long[]{1}).build())
                .putByteArray("SkyLight", light).putByteArray("BlockLight", light).build();
        var entity = CompoundBinaryTag.builder().putString("id", "minecraft:sign").putInt("x", 0).putInt("y", 64)
                .putInt("z", 0).putString("label", text).build();
        var root = CompoundBinaryTag.builder().putString("Status", "minecraft:full")
                .put("sections", ListBinaryTag.from(List.of(section)))
                .put("block_entities", ListBinaryTag.from(List.of(entity))).build();
        var payload = new ByteArrayOutputStream();
        BinaryTagIO.writer().write(root, payload, BinaryTagIO.Compression.NONE);
        var region = ByteBuffer.allocate(4 * 4096);
        region.putInt(0x202).position(8192);
        region.putInt(payload.size() + 1).put((byte) 3).put(payload.toByteArray());
        return Files.write(dir.resolve("r.0.0.mca"), region.array());
    }

    private static String label(Chunk chunk) {
        chunk.lockReadLock();
        try {
            var sign = chunk.getBlock(0, 64, 0);
            assertEquals(Block.OAK_SIGN.stateId(), sign.stateId());
            return sign.nbt().getString("label");
        } finally {
            chunk.unlockReadLock();
        }
    }

    @Test void noWritableSectionStorageCrossesGenerations(@TempDir Path dir) throws IOException {
        region(dir, "one");
        var loader = Terrain.regions(dir);
        try (var base = new Stage(loader, new Terrain.Warmup(null));
             var next = new Stage(loader, new Terrain.Warmup(base))) {
            var old = base.loadChunk(0, 0).join();
            var copy = next.loadChunk(0, 0).join();
            assertFalse(Worlds.copiedTerrain(old));
            assertTrue(Worlds.copiedTerrain(copy));
            assertEquals("one", label(copy));
            var a = old.getSection(4);
            var b = copy.getSection(4);
            assertNotSame(a, b);
            assertNotSame(a.blockPalette(), b.blockPalette());
            assertNotSame(a.biomePalette(), b.biomePalette());
            assertNotSame(a.skyLight(), b.skyLight());
            assertNotSame(a.blockLight(), b.blockLight());
            assertNotSame(a.skyLight().array(), b.skyLight().array());
            assertNotSame(a.blockLight().array(), b.blockLight().array());
            int biome = a.biomePalette().get(0, 0, 0);
            // Exercise the raw section storage underneath the read-only chunk API.
            copy.lockWriteLock();
            try {
                b.blockPalette().set(0, 0, 0, Block.AIR.stateId());
                b.biomePalette().set(0, 0, 0, a.biomePalette().get(1, 0, 0));
                b.skyLight().array()[0] = 0;
                b.blockLight().array()[0] = 0;
            } finally {
                copy.unlockWriteLock();
            }
            assertNotEquals(b.biomePalette().get(0, 0, 0), biome);
            assertEquals(biome, a.biomePalette().get(0, 0, 0));
            assertEquals(Block.OAK_SIGN.stateId(), a.blockPalette().get(0, 0, 0));
            assertEquals(42, a.skyLight().array()[0]);
            assertEquals(42, a.blockLight().array()[0]);
        }
    }

    @Test void sameLengthEditAndCorruptionNeverReuseStaleBytes(@TempDir Path dir) throws IOException {
        Path file = region(dir, "one");
        FileTime time = Files.getLastModifiedTime(file);
        var loader = Terrain.regions(dir);
        try (var base = new Stage(loader, new Terrain.Warmup(null));
             var next = new Stage(loader, new Terrain.Warmup(base))) {
            var old = base.loadChunk(0, 0).join();
            region(dir, "two");
            Files.setLastModifiedTime(file, time);
            var changed = next.loadChunk(0, 0).join();
            assertFalse(Worlds.copiedTerrain(changed));
            assertEquals("one", label(old));
            assertEquals("two", label(changed));
            Files.write(file, new byte[]{0});
            assertThrows(UncheckedIOException.class, () -> loader.loadChunk(next, 0, 0));
            Files.delete(file);
            var missing = loader.loadChunk(next, 0, 0);
            assertFalse(Worlds.copiedTerrain(missing));
            assertTrue(missing.getSection(4).blockPalette().isEmpty());
        }
    }
}
