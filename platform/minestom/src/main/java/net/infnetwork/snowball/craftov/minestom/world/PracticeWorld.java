package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.world.DimensionType;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/** Private, disposable terrain. Opening a gate must never change a second player's course. */
public final class PracticeWorld extends InstanceContainer {
    public static final Pos RANGE = new Pos(14.5, 65, -5.5, 180, 0);
    private final AtomicInteger loading = new AtomicInteger();
    private boolean closing;
    private final MapBounds bounds;

    /** Training has only a switch exit. Never relax the guaranteed exit rule for match maps. */
    public record Course(Path region, Pos spawn, Pos crate, BlockVec lever, ExitLayout.Exit exit,
                         int seconds, MapBounds bounds) {
        public static @Nullable Course load(Path root) throws IOException {
            Path file = root.resolve("maps/training.yml");
            if (!Files.isRegularFile(file)) return null;
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            try (var input = Files.newBufferedReader(file)) {
                Map<String, Object> data = new Yaml(new SafeConstructor(options)).load(input);
                if (Boolean.FALSE.equals(data.get("enabled"))) return null;
                if (!"training".equals(data.get("id")) || !"craftov_tpl_training".equals(data.get("template"))) {
                    throw new IllegalArgumentException("Invalid training template");
                }
                var region = root.resolve("templates/craftov_tpl_training/region");
                var spawn = RaidMap.position(RaidMap.entries(data, "spawns").getFirst());
                var crate = RaidMap.position(RaidMap.entries(data, "containers").getFirst());
                var lever = RaidMap.entries(data, "switches").getFirst();
                var block = RaidMap.position(lever).asBlockVec();
                var row = RaidMap.entries(data, "extracts").getFirst();
                var exit = new ExitLayout.Exit((String) row.get("id"), (String) row.get("name"), RaidMap.position(row),
                        RaidMap.number(row.get("radius")), ExitLayout.Type.SWITCH, 1, 0, 0, 0, (String) row.get("switch"), 0, 1);
                var bounds = MapBounds.read(data.get("bounds"));
                int duration = Math.multiplyExact(60, Integer.parseInt(data.getOrDefault("raid-minutes", 15).toString()));
                if (!Files.isDirectory(region) || duration <= 0 || bounds == null || !bounds.contains(spawn)
                        || !bounds.contains(crate) || !bounds.contains(block) || !bounds.contains(exit.center())
                        || !"SWITCH".equals(row.get("type")) || !exit.switchId().equals(lever.get("id"))) {
                    throw new IllegalArgumentException("Invalid training map");
                }
                return new Course(region, spawn, crate, block, exit, duration, bounds);
            }
        }
    }

    public static long count() {
        return MinecraftServer.getInstanceManager().getInstances().stream().filter(PracticeWorld.class::isInstance).count();
    }

    public PracticeWorld(@Nullable Course course) {
        super(UUID.randomUUID(), DimensionType.OVERWORLD, course == null ? range() : Terrain.regions(course.region));
        bounds = course == null ? new MapBounds(1, -8, 28, 1) : course.bounds;
        eventNode().addListener(PlayerMoveEvent.class, bounds::check);
        setTimeRate(0);
        setTime(3000);
        MinecraftServer.getInstanceManager().registerInstance(this);
    }

    public boolean inside(Pos pos) { return bounds.contains(pos); }

    private static Terrain range() {
        byte[] sky = new byte[2048];
        Arrays.fill(sky, (byte) 0xff);
        return chunk -> {
            int x0 = chunk.getChunkX() * 16, z0 = chunk.getChunkZ() * 16;
            for (int x = Math.max(x0, 0); x < Math.min(x0 + 16, 29); x++) {
                for (int z = Math.max(z0, -42); z < Math.min(z0 + 16, 3); z++) {
                    boolean wall = x == 0 || x == 28 || z == -42 || z == 2;
                    boolean stripe = (z + 8) % 10 == 0 || x == 9 || x == 19;
                    chunk.setBlock(x, 64, z, stripe ? Block.YELLOW_CONCRETE : Block.SMOOTH_STONE);
                    if (wall) for (int y = 65; y <= 68; y++) chunk.setBlock(x, y, z, Block.STONE_BRICKS);
                    else if (z == -9) chunk.setBlock(x, 65, z, Block.POLISHED_ANDESITE);
                }
            }
            chunk.getSectionAt(65).setSkyLight(sky);
        };
    }

    /** Only these private in-memory chunks may change. The loader never writes to region files. */
    public synchronized void change(BlockVec pos, Block block) {
        Chunk chunk = getChunkAt(pos);
        if (chunk == null) throw new IllegalStateException("Unprepared practice chunk");
        chunk.lockWriteLock();
        chunk.setReadOnly(false);
        try {
            setBlock(pos, block, false);
        } finally {
            chunk.setReadOnly(true);
            chunk.unlockWriteLock();
        }
    }

    @Override protected CompletableFuture<Chunk> retrieveChunk(int x, int z) {
        var future = super.retrieveChunk(x, z);
        loading.incrementAndGet();
        future.whenComplete((chunk, error) -> loading.decrementAndGet());
        return future;
    }

    public void close() {
        if (closing) return;
        closing = true;
        retire();
    }

    private void retire() {
        // Cancelled transfers can still be populating chunks or waiting for a lobby transfer.
        if (loading.get() > 0 || getPlayers().stream().anyMatch(Player::isOnline)) {
            scheduleNextTick(ignored -> retire());
            return;
        }
        for (var entity : List.copyOf(getEntities())) if (!(entity instanceof Player)) entity.remove();
        MinecraftServer.getInstanceManager().unregisterInstance(this);
    }
}
