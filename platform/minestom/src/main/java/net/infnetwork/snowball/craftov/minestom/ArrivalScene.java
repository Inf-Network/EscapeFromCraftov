package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.avatar.MannequinMeta;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.instance.Instance;
import org.jspecify.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/** A first deployment gets a terrain-only view. Skipping cannot start play before the other squads. */
final class ArrivalScene {
    static final int DURATION = 130;
    static final int LAND = DURATION + 4;
    private static final System.Logger LOG = System.getLogger(ArrivalScene.class.getName());
    private final Map<Player, Flight> active = new IdentityHashMap<>();
    private final Worlds worlds;
    private final Transfers transfers;
    private final LongSupplier clock;
    private final boolean enabled;

    ArrivalScene(Worlds worlds, Transfers transfers, LongSupplier clock, boolean enabled) {
        this.worlds = worlds;
        this.transfers = transfers;
        this.clock = clock;
        this.enabled = enabled;
    }

    record Path(Pos start, Pos end) {
        static Path approach(Pos origin, Pos target) {
            // Keep the entire approach inside the landing chunks even on a two-chunk client.
            // The original map camera gives the bearing and height, never a view into a live raid.
            double dx = origin.x() - target.x(), dz = origin.z() - target.z();
            double factor = 22 / Math.max(22, Math.hypot(dx, dz));
            double rise = Math.clamp(origin.y() - target.y(), 8, 58);
            var high = target.add(dx * factor, rise, dz * factor);
            var direction = target.sub(high).asVec();
            Pos start = high.withDirection(direction);
            return new Path(start, target);
        }

        Pos frame(long elapsed) {
            if (elapsed <= 0) return start;
            if (elapsed >= DURATION) return end;
            double t = (double) elapsed / DURATION;
            double horizontal = smooth(t);
            double height = smooth(t * t);
            double yaw = ((end.yaw() - start.yaw()) % 360 + 540) % 360 - 180;
            return new Pos(start.x() + (end.x() - start.x()) * horizontal,
                    start.y() + (end.y() - start.y()) * height,
                    start.z() + (end.z() - start.z()) * horizontal,
                    (float) (start.yaw() + yaw * smooth(t / .9)),
                    (float) (start.pitch() + (end.pitch() - start.pitch()) * smooth((t - .35) / .55)));
        }

        private static double smooth(double fraction) {
            double t = Math.clamp(fraction, 0, 1);
            return t * t * (3 - 2 * t);
        }
    }

    static void cleanup(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Clearing an entry camera effect", error);
        }
    }

    private static final class Flight {
        final Player player;
        final long start;
        final Runnable land;
        final boolean invisible;
        final boolean floating;
        @Nullable Instance room;
        @Nullable Entity camera;
        @Nullable Path path;
        boolean skipped;
        boolean attached;

        Flight(Player player, long start, Runnable land) {
            this.player = player;
            this.start = start;
            this.land = land;
            invisible = player.isInvisible();
            floating = player.hasNoGravity();
        }

        void enter(long now) {
            if (room == null || player.getInstance() != room || path == null) return;
            player.setNoGravity(true);
            player.setInvisible(true);
            // Only remove the projection. Landing renders the original seat's durable cargo.
            player.getInventory().clear();
            if (!skipped && now < start + DURATION) {
                camera = new Entity(EntityType.MANNEQUIN);
                camera.setInvisible(true);
                camera.setSilent(true);
                camera.setNoGravity(true);
                ((MannequinMeta) camera.getEntityMeta()).setDescription(null);
                var load = camera.setInstance(room, path.frame(now - start));
                if (!load.isDone()) throw new IllegalStateException("Unprepared entry view");
                load.getNow(null);
            }
        }

        void update(long now) {
            if (room == null || player.getInstance() != room || path == null) return;
            if (camera != null && !skipped && !camera.isRemoved()) {
                camera.refreshPosition(path.frame(now - start));
                if (!attached || (now - start) % 10 == 0) {
                    attached = true;
                    player.spectate(camera);
                }
            }
            if ((now - start) % 10 == 0) {
                long seconds = Math.ceilDiv(start + LAND - now, 20L);
                String hint = skipped ? "等待全队落地" : "正在进场 · Shift 跳过镜头";
                player.sendActionBar(Component.text(hint + " · " + seconds + " 秒", NamedTextColor.GOLD));
            }
        }

        void skip() {
            skipped = true;
            if (attached && player.isOnline() && !player.isRemoved()) {
                cleanup(() -> {
                    player.stopSpectating();
                    attached = false;
                });
            }
            var old = camera;
            camera = null;
            if (old != null && !old.isRemoved()) cleanup(old::remove);
        }
    }

    boolean begin(Player player, SeatLifecycle life, long start, String map, Pos spawn, Runnable land) {
        if (!enabled || clock.getAsLong() >= start + LAND) return false;
        Pos origin = worlds.camera(map);
        if (origin == null) return false;
        if (active.containsKey(player)) return true;
        var flight = new Flight(player, start, land);
        active.put(player, flight);
        try {
            var room = worlds.open(map);
            flight.room = room;
            room.eventNode().addListener(PlayerMoveEvent.class, event -> event.setCancelled(true));
            var path = Path.approach(origin, spawn);
            flight.path = path;
            transfers.go(player, room, spawn, List.of(path.start()), () -> {
                if (active.get(player) != flight) return;
                try {
                    long now = clock.getAsLong();
                    if (player.getInstance() == room && life.enteredView(now)) flight.enter(now);
                } catch (RuntimeException error) {
                    fallback(flight, error);
                }
            }, error -> fallback(flight, error));
        } catch (RuntimeException error) {
            fallback(flight, error);
        }
        return true;
    }

    private void fallback(Flight flight, Throwable error) {
        if (active.get(flight.player) != flight) return;
        LOG.log(System.Logger.Level.WARNING, "Holding the deployment without a camera", error);
        flight.skip();
    }

    boolean watching(Player player) { return active.containsKey(player); }

    void skip(Player player, Instance source) {
        var flight = active.get(player);
        if (flight != null && flight.room == source && player.getInstance() == source) flight.skip();
    }

    void tick(long now) {
        if (active.isEmpty()) return;
        for (var flight : List.copyOf(active.values())) {
            Player player = flight.player;
            if (!player.isOnline() || player.isRemoved()) {
                cancel(player);
            } else if (now >= flight.start + LAND) {
                cancel(player);
                flight.land.run();
            } else {
                try {
                    flight.update(now);
                } catch (RuntimeException error) {
                    fallback(flight, error);
                }
            }
        }
    }

    void cancel(Player player) {
        Flight flight = active.remove(player);
        if (flight == null) return;
        transfers.cancel(player);
        flight.skip();
        if (player.isOnline() && !player.isRemoved()) {
            cleanup(() -> player.setNoGravity(flight.floating));
            cleanup(() -> player.setInvisible(flight.invisible));
            cleanup(() -> player.sendActionBar(Component.empty()));
        }
        if (flight.room != null) cleanup(() -> worlds.close(flight.room));
    }

    void shutdown() {
        for (var player : List.copyOf(active.keySet())) cancel(player);
    }
}
