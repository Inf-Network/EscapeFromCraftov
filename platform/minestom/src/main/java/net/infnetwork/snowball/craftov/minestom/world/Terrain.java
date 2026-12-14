package net.infnetwork.snowball.craftov.minestom.world;

import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.DynamicChunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockHandler;
import net.minestom.server.instance.palette.Palette;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.biome.Biome;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Objects;
import java.util.function.IntUnaryOperator;

/** A static chunk source. Minestom's AnvilLoader opens even existing regions in rw mode. */
@FunctionalInterface
interface Terrain extends ChunkLoader {
    void populate(Chunk chunk) throws IOException;

    @Override
    default void saveChunk(Chunk chunk) {
        // Shared terrain has no persistence, even if a caller explicitly requests a save.
    }

    @Override
    default boolean supportsParallelLoading() { return true; }

    @Override
    default Chunk loadChunk(Instance instance, int x, int z) {
        var chunk = new StaticChunk(instance, x, z);
        chunk.lockWriteLock();
        try {
            populate(chunk);
            chunk.setReadOnly(true);
            return chunk;
        } catch (IOException e) {
            throw new UncheckedIOException("Loading chunk " + x + "," + z, e);
        } finally {
            chunk.unlockWriteLock();
        }
    }

    // Instance#setBlock checks readOnly, but direct chunk edits and Instance#setBiome bypass it.
    final class StaticChunk extends DynamicChunk {
        private StaticChunk(Instance instance, int x, int z) {
            super(instance, x, z);
        }

        @Override
        public void setBlock(int x, int y, int z, Block block, BlockHandler.Placement placement, BlockHandler.Destroy destroy) {
            if (!isReadOnly()) super.setBlock(x, y, z, block, placement, destroy);
        }

        @Override
        public void setBiome(int x, int y, int z, RegistryKey<Biome> biome) {
            if (!isReadOnly()) super.setBiome(x, y, z, biome);
        }

        @Override
        public void reset() {
            if (!isReadOnly()) super.reset();
        }
    }

    static Terrain platform(Pos center) {
        byte[] sky = new byte[2048];
        Arrays.fill(sky, (byte) 0xff);
        return chunk -> {
            int x0 = chunk.getChunkX() * 16, z0 = chunk.getChunkZ() * 16;
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    int distance = Math.max(Math.abs(x - center.blockX()), Math.abs(z - center.blockZ()));
                    if (distance > 7) continue;
                    int y = center.blockY();
                    chunk.setBlock(x, y - 1, z, distance <= 1 ? Block.EMERALD_BLOCK : Block.SMOOTH_STONE);
                    if (distance == 7) {
                        chunk.setBlock(x, y, z, Block.GLASS);
                        chunk.setBlock(x, y + 1, z, Block.GLASS);
                    }
                }
            }
            chunk.getSectionAt(center.blockY()).setSkyLight(sky);
        };
    }

    static Terrain regions(Path dir) {
        if (!Files.isDirectory(dir)) throw new IllegalArgumentException("Missing region directory " + dir);
        var tags = new RegionTags();
        return chunk -> {
            int x = chunk.getChunkX(), z = chunk.getChunkZ();
            Path path = dir.resolve("r." + (x >> 5) + "." + (z >> 5) + ".mca");
            if (!Files.isRegularFile(path)) return; // Void outside the built map.
            try (var file = new RandomAccessFile(path.toFile(), "r")) {
                file.seek(4L * ((x & 31) + 32 * (z & 31)));
                int location = file.readInt();
                if (location == 0) return;
                file.seek((location >>> 8) * 4096L);
                int length = file.readInt();
                if (length <= 1 || length > (location & 255) * 4096 - 4) {
                    throw new IOException("Invalid chunk length in " + path);
                }
                var compression = switch (file.readUnsignedByte()) {
                    case 1 -> BinaryTagIO.Compression.GZIP;
                    case 2 -> BinaryTagIO.Compression.ZLIB;
                    case 3 -> BinaryTagIO.Compression.NONE;
                    default -> throw new IOException("Unsupported region compression in " + path);
                };
                byte[] bytes = new byte[length - 1];
                file.readFully(bytes);
                var data = tags.read(bytes, compression);
                if (data != null) decode(chunk, data);
            }
        };
    }

    private static void decode(Chunk chunk, CompoundBinaryTag data) {
        if (!"minecraft:full".equals(data.getString("Status"))) return; // Paper's outer generation ring.
        var biomes = MinecraftServer.getBiomeRegistry();
        for (var tag : data.getList("sections")) {
            var section = (CompoundBinaryTag) tag;
            int y = section.getInt("Y");
            if (y < chunk.getMinSection() || y >= chunk.getMaxSection()) continue;
            var dest = chunk.getSection(y);
            var states = section.getCompound("block_states");
            var blocks = states.getList("palette");
            palette(dest.blockPalette(), states, i -> stateId(blocks.getCompound(i)));
            var climate = section.getCompound("biomes");
            var names = climate.getList("palette");
            palette(dest.biomePalette(), climate, i -> {
                int id = biomes.getId(RegistryKey.unsafeOf(names.getString(i)));
                return id < 0 ? biomes.getId(Biome.PLAINS) : id;
            });
            byte[] sky = section.getByteArray("SkyLight"), light = section.getByteArray("BlockLight");
            if (sky.length == 2048) dest.setSkyLight(sky);
            if (light.length == 2048) dest.setBlockLight(light);
        }
        // Keep static decorations such as the proving ground's signs. Never attach tick handlers.
        for (var tag : data.getList("block_entities")) {
            var entity = (CompoundBinaryTag) tag;
            int x = entity.getInt("x"), y = entity.getInt("y"), z = entity.getInt("z");
            var block = chunk.getBlock(x, y, z);
            var nbt = entity.remove("id").remove("x").remove("y").remove("z").remove("keepPacked");
            chunk.setBlock(x, y, z, block.withNbt(nbt));
        }
        chunk.loadHeightmapsFromNBT(data.getCompound("Heightmaps"));
    }

    private static void palette(Palette target, CompoundBinaryTag data, IntUnaryOperator convert) {
        int size = data.getList("palette").size();
        if (size == 1) {
            target.fill(convert.applyAsInt(0));
        } else if (size > 1) {
            int[] values = new int[size];
            Arrays.setAll(values, convert);
            target.load(values, data.getLongArray("data"));
        }
    }

    private static int stateId(CompoundBinaryTag state) {
        String key = state.getString("Name");
        var block = Objects.requireNonNull(Block.fromKey(key), key);
        var props = state.getCompound("Properties");
        if (props.isEmpty()) return block.stateId();
        var values = new HashMap<String, String>();
        for (String name : props.keySet()) values.put(name, props.getString(name));
        return block.withProperties(values).stateId();
    }
}
