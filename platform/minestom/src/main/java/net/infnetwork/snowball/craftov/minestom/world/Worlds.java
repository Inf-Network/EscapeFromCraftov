package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.InstanceManager;
import net.minestom.server.instance.SharedInstance;
import net.minestom.server.world.DimensionType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/** One immutable terrain cache per template, with separate players, entities and time for each raid. */
public final class Worlds {
    private static final Pos HOME = new Pos(0.5, 65, 18.5, 180, 0);
    private final InstanceManager manager = MinecraftServer.getInstanceManager();
    private final Map<String, RaidMap> maps;
    private final Map<String, Template> templates = new HashMap<>();
    private final Instance lobby;

    /** Root contains maps/*.yml and templates/&lt;world&gt;/region, as written by export_maps.py. */
    public Worlds(Path root) {
        maps = RaidMap.load(root);
        Path worlds = root.resolve("templates");
        Path hangar = worlds.resolve("craftov_lobby/region");
        lobby = manager.createInstanceContainer(Files.isDirectory(hangar)
                ? Terrain.regions(hangar) : Terrain.platform(HOME));
        lobby.eventNode().addListener(PlayerMoveEvent.class, MapBounds::checkTerrain);
        lobby.setTimeRate(0);
        lobby.setTime(6000);
        try {
            // Load the few landing chunks up front, so bad exports fail before players connect.
            loadLanding(lobby, HOME);
            for (RaidMap map : maps.values()) {
                Template base = templates.computeIfAbsent(map.template(), name -> {
                    Template terrain = new Template(name.isEmpty() ? Terrain.platform(map.exit())
                            : Terrain.regions(worlds.resolve(name).resolve("region")));
                    manager.registerInstance(terrain);
                    return terrain;
                });
                for (Pos spawn : map.spawns()) loadLanding(base, spawn);
                loadLanding(base, map.exit());
                // An entity entering a cold chunk is registered asynchronously. Warm each distinct
                // container chunk once to prevent a late spawn after the last player has left.
                var crates = map.crates().stream().map(CratePoint::pos)
                        .map(point -> base.loadChunk(point)).toArray(java.util.concurrent.CompletableFuture[]::new);
                java.util.concurrent.CompletableFuture.allOf(crates).join();
            }
        } catch (RuntimeException e) {
            templates.values().forEach(manager::unregisterInstance);
            manager.unregisterInstance(lobby);
            throw e;
        }
    }

    private static void loadLanding(Instance instance, Pos point) {
        var chunk = instance.loadChunk(point).join();
        if (chunk.getSections().stream().allMatch(section -> section.blockPalette().isEmpty())) {
            throw new IllegalArgumentException("Empty template chunk at " + point);
        }
    }

    public record CratePoint(String type, Pos pos, int zone) {}
    public List<CratePoint> crates(String map) { return require(map).crates(); }
    public Instance lobby() { return lobby; }
    public Pos home() { return HOME; }
    public Set<String> maps() { return maps.keySet(); }
    public int groups(String map) { return spawns(map).size(); }
    public List<Pos> spawns(String map) { return require(map).spawns(); }
    public Pos exit(String map) { return require(map).exit(); }
    public double radius(String map) { return require(map).radius(); }
    public int holdSeconds(String map) { return require(map).holdSeconds(); }
    public int duration(String map) { return require(map).duration(); }

    public boolean allows(String map, String tier) {
        RaidMap def = maps.get(map);
        return def != null && (def.tiers().isEmpty() || def.tiers().contains(tier.strip().toUpperCase(Locale.ROOT)));
    }

    public Instance open(String map) {
        RaidMap def = require(map);
        SharedInstance raid = manager.registerSharedInstance(templates.get(def.template()).newRaid());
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
    private static final class Template extends InstanceContainer {
        private final List<SharedInstance> active = new CopyOnWriteArrayList<>();
        private final List<SharedInstance> view = Collections.unmodifiableList(active);

        private Template(ChunkLoader loader) {
            super(UUID.randomUUID(), DimensionType.OVERWORLD, loader);
        }

        private SharedInstance newRaid() {
            return new SharedInstance(UUID.randomUUID(), this) {
                // Also detach when a caller unregisters the instance through Minestom directly.
                @Override
                protected void setRegistered(boolean registered) {
                    super.setRegistered(registered);
                    if (!registered) active.remove(this);
                }
            };
        }

        @Override protected void addSharedInstance(SharedInstance raid) { active.add(raid); }
        @Override public List<SharedInstance> getSharedInstances() { return view; }
        @Override public boolean hasSharedInstances() { return !active.isEmpty(); }
    }
}
