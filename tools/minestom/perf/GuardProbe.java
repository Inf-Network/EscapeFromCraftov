package net.infnetwork.snowball.craftov.minestom.encounter.ai;

import net.minestom.server.MinecraftServer;
import net.minestom.server.ServerFlag;
import net.minestom.server.entity.EntityType;
import net.minestom.server.event.entity.EntitySpawnEvent;
import net.minestom.server.event.instance.InstanceRegisterEvent;
import net.minestom.server.event.instance.InstanceUnregisterEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.server.ServerTickMonitorEvent;
import net.minestom.server.instance.SharedInstance;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Observe only the first, eight-player Rustport raid. Never create entities or request chunks. */
public final class GuardProbe {
    private final GuardLayout layout;
    private final GuardLayout.Rules rules = GuardLayout.rules("NORMAL");
    private final int[] groups;
    private final Set<Integer> bodies = ConcurrentHashMap.newKeySet();
    private volatile SharedInstance raid;
    private boolean started;
    private int ticks, fullTicks, peakViewers;
    private double regular = Double.POSITIVE_INFINITY, lookout = Double.POSITIVE_INFINITY;
    private int inRangeTicks, loadedTicks;

    private GuardProbe() throws IOException {
        try (var reader = Files.newBufferedReader(Path.of(System.getenv("CRAFTOV_CONTENT"), "maps", "rustport.yml"))) {
            Map<String, Object> map = new Yaml().load(reader);
            layout = GuardLayout.parse(map);
            groups = ((List<?>) map.get("spawns")).stream().mapToInt(row -> ((Number) ((Map<?, ?>) row).get("group")).intValue()).toArray();
        }
    }

    public static void install() throws IOException { new GuardProbe().listen(); }

    private void listen() {
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(InstanceRegisterEvent.class, e -> {
            if (!started && e.getInstance() instanceof SharedInstance first) {
                started = true;
                raid = first;
            }
        });
        events.addListener(InstanceUnregisterEvent.class, e -> {
            if (e.getInstance() == raid) raid = null;
        });
        events.addListener(PlayerSpawnEvent.class, e -> {
            if (e.getInstance() != raid) return;
            var p = e.getPlayer();
            int group = -1;
            for (int i = 0; i < groups.length; i++) {
                var spawn = layout.spawns().get(i);
                if (spawn.x() == p.getPosition().x() && spawn.z() == p.getPosition().z()) group = groups[i];
            }
            System.out.println("guard spawn " + group + " " + e.getInstance().viewDistance() + " "
                    + p.effectiveViewDistance() + " " + ServerFlag.ENTITY_VIEW_DISTANCE);
        });
        events.addListener(EntitySpawnEvent.class, e -> {
            if (e.getSpawnInstance() != raid) return;
            var type = e.getEntity().getEntityType();
            if (type == EntityType.ZOMBIE || type == EntityType.HUSK || type == EntityType.DROWNED) {
                bodies.add(e.getEntity().getEntityId());
                System.out.println("guard body " + e.getEntity().getEntityId());
            }
        });
        events.addListener(ServerTickMonitorEvent.class, e -> {
            var current = raid;
            if (current != null && !current.getPlayers().isEmpty()) observe(current);
        });
    }

    private void observe(SharedInstance current) {
        ticks++;
        if (current.getPlayers().size() == 8) fullTicks++;
        double factor = current.getTime() == 18000 ? .5 : 1;
        double range = factor * rules.sight(), far = factor * rules.lookoutSight();
        boolean inside = false, loaded = false;
        // Include every authored post, even if this raid rolled zero residents there.
        for (var post : layout.posts()) {
            boolean high = post.kind().equals("sniper");
            double reach = high ? far : range;
            for (var player : current.getPlayers()) {
                double d = post.pos().distanceSquared(player.getPosition());
                if (high) lookout = Math.min(lookout, d);
                else regular = Math.min(regular, d);
                if (d <= reach * reach) {
                    inside = true;
                    loaded |= current.isChunkLoaded(post.pos());
                }
            }
        }
        if (inside) inRangeTicks++;
        if (loaded) loadedTicks++;
        for (int id : bodies) {
            var entity = current.getEntityById(id);
            if (entity != null) peakViewers = Math.max(peakViewers, entity.getViewers().size());
        }
        if (ticks % 20 == 0 || inRangeTicks == 1 && inside) {
            System.out.printf(Locale.ROOT, "guard sample %d %d %d %.2f %.2f %.2f %.2f %d %d %d %d%n",
                    ticks, fullTicks, current.getTime(), range, Math.sqrt(regular), far, Math.sqrt(lookout),
                    inRangeTicks, loadedTicks, bodies.size(), peakViewers);
        }
    }
}
