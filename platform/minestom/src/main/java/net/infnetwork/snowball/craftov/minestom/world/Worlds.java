package net.infnetwork.snowball.craftov.minestom.world;

import net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardLayout;
import net.kyori.adventure.key.Key;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.event.instance.AddEntityToInstanceEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.InstanceManager;
import net.minestom.server.instance.SharedInstance;
import net.minestom.server.world.DimensionType;
import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.random.RandomGenerator;

/** One immutable terrain cache per template, with separate players, entities and time for each raid. */
public final class Worlds {
    static final int IDLE_TICKS = 100;
    private static final int UNLOAD_BATCH = 32;
    private static final Pos HOME = new Pos(0.5, 65, 18.5, 180, 0);
    private final InstanceManager manager = MinecraftServer.getInstanceManager();
    private final Map<String, RaidMap> maps;
    private final Map<String, List<SpawnGroup>> landings = new HashMap<>();
    private final Map<String, Template> templates = new HashMap<>();
    private final Instance lobby;

    /** Root contains maps/*.yml and templates/&lt;world&gt;/region, as written by export_maps.py. */
    public Worlds(Path root) {
        maps = RaidMap.load(root);
        Path worlds = root.resolve("templates");
        Path hangar = worlds.resolve("craftov_lobby/region");
        // Recent vanilla clients can discard replacement chunks when the lobby and raid share
        // a dimension key. A distinct lobby forces a clean respawn on each transition.
        lobby = new InstanceContainer(UUID.randomUUID(), DimensionType.OVERWORLD,
                Files.isDirectory(hangar) ? Terrain.regions(hangar) : Terrain.platform(HOME), Key.key("craftov:lobby"));
        manager.registerInstance(lobby);
        lobby.eventNode().addListener(PlayerMoveEvent.class, MapBounds::checkTerrain);
        lobby.setTimeRate(0);
        lobby.setTime(6000);
        try {
            // Load the few landing chunks up front, so bad exports fail before players connect.
            loadLanding(lobby, HOME);
            for (var entry : maps.entrySet()) {
                RaidMap map = entry.getValue();
                Template base = templates.computeIfAbsent(map.template(), name -> {
                    Template terrain = new Template(name, name.isEmpty() ? Terrain.platform(map.exit())
                            : Terrain.regions(worlds.resolve(name).resolve("region")));
                    manager.registerInstance(terrain);
                    return terrain;
                });
                landings.put(entry.getKey(), map.groups().stream().map(group -> new SpawnGroup(group.id(),
                        group.points().stream().map(point -> loadSpawn(base, point)).toList())).toList());
                loadLanding(base, map.exit());
                // An entity entering a cold chunk is registered asynchronously. Warm each distinct
                // container chunk once to prevent a late spawn after the last player has left.
                var crates = map.crates().stream().map(CratePoint::pos)
                        .map(point -> base.loadChunk(point)).toArray(CompletableFuture[]::new);
                CompletableFuture.allOf(crates).join();
            }
            // Keep coordinates only. Retaining a Chunk here would pin its whole generation.
            for (Template base : templates.values()) {
                base.warm = base.getChunks().stream().map(c -> new Pos(c.getChunkX() * 16, 0, c.getChunkZ() * 16)).toList();
                base.warmup = null;
            }
        } catch (RuntimeException e) {
            templates.values().forEach(manager::unregisterInstance);
            manager.unregisterInstance(lobby);
            throw e;
        }
    }

    private static void loadLanding(Instance instance, Pos point) {
        instance.loadChunk(point).join();
        checkLanding(instance, point);
    }

    private static Pos loadSpawn(Instance instance, Pos point) {
        instance.loadChunk(point).join();
        // A published marker can sit in a stair block. Start above its highest step and let
        // physics settle the player, without changing X/Z, yaw or the order of the squad.
        if (instance.getBlock(point).name().endsWith("_stairs")) point = point.add(0, 1, 0);
        checkSpawn(instance, point);
        return point;
    }

    private static void checkSpawn(Instance instance, Pos point) {
        checkLanding(instance, point);
        if (point.y() >= 319 || !instance.getBlock(point.sub(0, 1, 0)).isSolid() || instance.getBlock(point).isSolid()
                || instance.getBlock(point.add(0, 1, 0)).isSolid()) {
            throw new IllegalArgumentException("Unsafe spawn at " + point);
        }
    }

    private static void checkLanding(Instance instance, Pos point) {
        var chunk = instance.getChunkAt(point);
        if (chunk == null || chunk.getSections().stream().allMatch(section -> section.blockPalette().isEmpty())) {
            throw new IllegalArgumentException("Empty template chunk at " + point);
        }
    }

    public record CratePoint(String type, Pos pos, int zone) {}
    public GuardLayout guards(String map) { return require(map).guards(); }
    public Map<BlockVec, String> doors(String map) { return require(map).doors(); }
    public List<CratePoint> crates(String map) { return require(map).crates(); }
    public Instance lobby() { return lobby; }
    public Pos home() { return HOME; }
    public Set<String> maps() { return maps.keySet(); }
    public @Nullable Pos camera(String map) { return require(map).camera(); }
    public int groups(String map) { return require(map).groups().size(); }
    public List<SpawnGroup> assignSpawns(String map, int squads, RandomGenerator random) {
        require(map);
        return SpawnGroup.deal(landings.get(map), squads, random);
    }
    public List<Pos> spawns(String map) {
        require(map);
        return landings.get(map).stream().flatMap(group -> group.points().stream()).toList();
    }
    public boolean test(String map) { return require(map).test(); }
    public String name(String map) { return require(map).name(); }
    public ExitLayout exits(String map) { return require(map).exits(); }
    public Pos exit(String map) { return require(map).exit(); }
    public double radius(String map) { return require(map).radius(); }
    public int holdSeconds(String map) { return require(map).holdSeconds(); }
    public int duration(String map) { return require(map).duration(); }

    public boolean inside(String map, Pos point) {
        var bounds = require(map).bounds();
        return bounds == null || bounds.contains(point);
    }

    public boolean allows(String map, String tier) {
        RaidMap def = maps.get(map);
        return def != null && (def.tiers().isEmpty() || def.tiers().contains(tier.strip().toUpperCase(Locale.ROOT)));
    }

    public Instance open(String map) {
        RaidMap def = require(map);
        SharedInstance raid = manager.registerSharedInstance(templates.get(def.template()).newRaid());
        // Minestom batches predictable movement by chunk. A shared chunk includes viewers
        // from every linked raid. An explicit rule routes updates to actual entity viewers.
        raid.eventNode().addListener(AddEntityToInstanceEvent.class, event -> {
            var entity = event.getEntity();
            entity.updateViewableRule(viewer -> viewer.getInstance() == entity.getInstance());
        });
        MapBounds bounds = def.bounds();
        raid.eventNode().addListener(PlayerMoveEvent.class, bounds == null ? MapBounds::checkTerrain : bounds::check);
        raid.setTimeRate(0);
        raid.setTime(def.time());
        return raid;
    }

    /** Call after sending the last player home. A transfer may still be loading lobby chunks. */
    public void close(Instance instance) {
        if (!(instance instanceof SharedInstance raid) || !(raid.getInstanceContainer() instanceof Template base)
                || !templates.containsValue(base) || !base.active.contains(raid)) return;
        if (raid.getPlayers().stream().anyMatch(Player::isOnline)) {
            raid.scheduleNextTick(this::close);
            return;
        }
        for (var entity : List.copyOf(raid.getEntities())) {
            if (!(entity instanceof Player)) entity.remove();
        }
        manager.unregisterInstance(raid);
    }

    private RaidMap require(String id) {
        RaidMap map = maps.get(id);
        if (map == null) throw new IllegalArgumentException("Unknown map: " + id);
        return map;
    }

    // Minestom 2026.05.17 only adds to the parent's list. Chunks retain the live view of this
    // list for viewers, so own the list and detach finished raids without unloading other raids.
    private final class Template extends InstanceContainer implements Terrain.Preheating {
        private final String name;
        private final AtomicInteger loading = new AtomicInteger();
        private List<Pos> warm = List.of();
        private volatile Terrain.@Nullable Warmup warmup = new Terrain.Warmup(null);
        private int ticksUntilRefresh;
        private boolean preparing;
        private @Nullable ArrayDeque<Chunk> retiring;

        private final List<SharedInstance> active = new CopyOnWriteArrayList<>();
        private final List<SharedInstance> view = Collections.unmodifiableList(active);

        private Template(String name, ChunkLoader loader) {
            super(UUID.randomUUID(), DimensionType.OVERWORLD, loader);
            this.name = name;
        }

        @Override public Terrain.@Nullable Warmup warmup() { return warmup; }

        // A cancelled transfer can leave loads in flight after the last shared instance is gone.
        @Override protected CompletableFuture<Chunk> retrieveChunk(int x, int z) {
            CompletableFuture<Chunk> future = super.retrieveChunk(x, z);
            loading.incrementAndGet();
            future.whenComplete((chunk, error) -> loading.decrementAndGet());
            return future;
        }

        @Override public void tick(long time) {
            super.tick(time);
            if (retiring != null) {
                for (int i = 0; i < UNLOAD_BATCH && !retiring.isEmpty(); i++) unloadChunk(retiring.removeFirst());
                if (retiring.isEmpty()) manager.unregisterInstance(this);
            } else if (ticksUntilRefresh > 0 && !preparing && loading.get() == 0) {
                ticksUntilRefresh--;
                if (ticksUntilRefresh == 0 && getChunks().size() > warm.size()) refresh();
            }
        }

        // ChunkViewKey includes the live shared list in its hash. Repeatedly reloading coordinates in
        // the same tracker would accumulate viewer entries. Rotate the tracker with the terrain instead.
        private void refresh() {
            Template next = null;
            try {
                next = new Template(name, getChunkLoader());
                next.warm = warm;
                next.warmup = new Terrain.Warmup(this);
                manager.registerInstance(next);
                preparing = true;
                warmReplacement(next);
            } catch (RuntimeException error) {
                failRefresh(next, error);
            }
        }

        private void warmReplacement(Template next) {
            CompletableFuture.allOf(warm.stream().map(next::loadChunk).toArray(CompletableFuture[]::new))
                    .thenRun(() -> {
                        for (var entry : maps.entrySet()) {
                            RaidMap map = entry.getValue();
                            if (!map.template().equals(name)) continue;
                            for (Pos spawn : spawns(entry.getKey())) checkSpawn(next, spawn);
                            checkLanding(next, map.exit());
                        }
                    })
                    .whenComplete((ignored, error) -> MinecraftServer.getSchedulerManager()
                            .scheduleNextTick(() -> finishRefresh(next, error)));
        }

        private void failRefresh(@Nullable Template next, Throwable error) {
            preparing = false;
            // An idle template will not see another detach event to restart its countdown.
            if (active.isEmpty() && ticksUntilRefresh == 0) ticksUntilRefresh = IDLE_TICKS;
            if (next != null) {
                next.warmup = null;
                if (next.isRegistered()) next.retire();
            }
            MinecraftServer.getExceptionManager().handleException(error);
        }

        private void finishRefresh(Template next, @Nullable Throwable error) {
            next.warmup = null;
            if (error != null) {
                failRefresh(next, error);
                return;
            }
            preparing = false;
            // A new match can reuse the current generation while the replacement warms up.
            boolean swap = active.isEmpty() && ticksUntilRefresh == 0 && loading.get() == 0
                    && templates.replace(name, this, next);
            (swap ? this : next).retire();
        }

        private void retire() {
            // A synchronous failure submitting one load can leave earlier loads still populating
            // this generation. Take the unload snapshot only once those chunks have arrived.
            if (loading.get() != 0) {
                scheduleNextTick(ignored -> retire());
                return;
            }
            retiring = new ArrayDeque<>(getChunks());
        }

        private SharedInstance newRaid() {
            return new SharedInstance(UUID.randomUUID(), this) {
                // Also detach when a caller unregisters the instance through Minestom directly.
                @Override
                protected void setRegistered(boolean registered) {
                    super.setRegistered(registered);
                    if (!registered && active.remove(this) && active.isEmpty()) ticksUntilRefresh = IDLE_TICKS;
                }
            };
        }

        @Override protected void addSharedInstance(SharedInstance raid) {
            ticksUntilRefresh = 0;
            active.add(raid);
        }
        @Override public List<SharedInstance> getSharedInstances() { return view; }
        @Override public boolean hasSharedInstances() { return !active.isEmpty(); }
    }

    /** Distinguish a verified terrain copy from a fresh decode without retaining either instance. */
    public static boolean copiedTerrain(Chunk chunk) {
        return chunk instanceof Terrain.StaticChunk terrain && terrain.copied();
    }
}
