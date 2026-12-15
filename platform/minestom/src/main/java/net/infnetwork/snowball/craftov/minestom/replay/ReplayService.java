package net.infnetwork.snowball.craftov.minestom.replay;

import net.infnetwork.snowball.craftov.core.replay.ReplayTiming;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** The game owns settlement. This tick-thread service only holds a camera and the eventual trip home. */
public final class ReplayService {
    private static final System.Logger LOG = System.getLogger(ReplayService.class.getName());
    private static final int MAX_TRACKS = 64;
    private static final int MAX_ROOMS = 64;
    private final Worlds worlds;
    private final boolean enabled;
    private final Map<Instance, ReplayTrack> recordings = new IdentityHashMap<>();
    private final Map<Player, Session> sessions = new IdentityHashMap<>();
    // Only the tick thread increments this counter. Incoming chat reads it without touching sessions.
    private volatile long followSequence;

    public long chatSequence() { return followSequence; }

    public ReplayService(Worlds worlds, boolean enabled) {
        this.worlds = worlds;
        this.enabled = enabled;
    }

    private static ReplayTrack.Actor snapshot(Entity entity) {
        return new ReplayTrack.Actor(entity.getPosition(), entity.getPose());
    }

    public void record(RaidAccess access, Iterable<Entity> guards, long tick) {
        if (!enabled || tick % ReplayTiming.STEP != 0) return;
        Instance world = access.world();
        if (recordings.size() >= MAX_TRACKS && !recordings.containsKey(world)) return;
        var actors = new HashMap<UUID, ReplayTrack.Actor>();
        for (Player player : access.players()) {
            if (actors.size() >= ReplayTrack.ACTORS) break;
            if (access.active(player)) actors.put(player.getUuid(), snapshot(player));
        }
        for (Entity entity : guards) {
            if (actors.size() >= ReplayTrack.ACTORS) break;
            if (!entity.isRemoved() && entity.getInstance() == world) actors.put(entity.getUuid(), snapshot(entity));
        }
        recordings.computeIfAbsent(world, ignored -> new ReplayTrack()).sample(tick, actors);
    }

    public void hit(Instance world, long tick, UUID source, UUID victim, @Nullable String guard) {
        var track = recordings.get(world);
        if (track != null) track.hit(tick, source, victim, guard);
    }

    public void forget(Instance world) { recordings.remove(world); }
    public boolean watching(@Nullable Player viewer) { return sessions.containsKey(viewer); }

    public void begin(Player viewer, RaidAccess access, List<UUID> squad, @Nullable UUID source, String cause, long tick,
                      Function<Player, @Nullable String> seatName) {
        if (watching(viewer) || sessions.size() >= MAX_ROOMS || viewer.getInstance() != access.world()
                || viewer.isRemoved() || !viewer.isOnline()) return;
        try {
            var track = recordings.get(access.world());
            var clip = track == null ? null : track.cut(tick, source, viewer.getUuid(), snapshot(viewer), cause);
            var labels = new SpectatorLabels(viewer.getUuid(), squad, seatName);
            var session = new Session(viewer, access, labels, clip, tick);
            sessions.put(viewer, session);
            session.room.enter(access.blocks());
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Opening replay", error);
            quit(viewer);
        }
    }

    /** Arm the return only after the original write completed successfully. */
    public boolean saved(Player viewer, @Nullable Component summary, Runnable home) {
        Session session = sessions.get(viewer);
        if (session == null) return false;
        if (session.home != null) return true;
        session.summary = summary;
        session.home = home;
        return true;
    }

    /** Follow only a validated live seat. A recording must never grant a live chat audience. */
    public @Nullable Player followedPlayer(Player viewer, long sentAt) {
        var session = sessions.get(viewer);
        if (session == null || session.leaving || session.clip != null || session.home == null
                || session.firstFollow == 0 || session.firstFollow > sentAt) return null;
        var target = session.currentTarget();
        return target == null ? null : target.player();
    }

    /** Only the original connection, while actually following a current squadmate. */
    public boolean receipt(Player viewer) {
        var session = sessions.get(viewer);
        if (session == null || session.leaving || session.summary == null || session.currentTarget() == null) return false;
        viewer.sendMessage(session.summary);
        return true;
    }

    public void quit(Player viewer) {
        var session = sessions.remove(viewer);
        if (session == null) return;
        try {
            session.room.close(worlds);
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Closing replay", error);
        }
    }

    public void shutdown() {
        recordings.clear();
        for (Player player : List.copyOf(sessions.keySet())) quit(player);
    }

    public void tick(long now) {
        for (var session : List.copyOf(sessions.values())) {
            try {
                if (session.advance(now)) continue;
            } catch (RuntimeException error) {
                LOG.log(System.Logger.Level.WARNING, "Advancing replay", error);
            }
            Player viewer = session.viewer;
            quit(viewer);
            if (session.home != null && viewer.isOnline() && !viewer.isRemoved()) session.home.run();
        }
    }

    public boolean command(Player viewer, String command) {
        var session = sessions.get(viewer);
        if (session == null) return false;
        if (command.equals("leave")) session.leaving = true;
        else viewer.sendMessage(session.hint());
        return true;
    }

    public void sneak(Player viewer, Instance source) {
        var session = sessions.get(viewer);
        if (session == null || viewer.getInstance() != source || !session.room.present()) return;
        if (session.clip != null) session.skip = true;
        else session.leaving = true;
    }

    private final class Session {
        final Player viewer;
        final RaidAccess access;
        final SpectatorLabels labels;
        final ReplayRoom room;
        final long created;
        ReplayTrack.@Nullable Clip clip;
        @Nullable Runnable home;
        @Nullable Component summary;
        SpectatorLabels.@Nullable Target target;
        int index;
        double time;
        long firstFollow;
        boolean skip, leaving, announced;

        Session(Player viewer, RaidAccess access, SpectatorLabels labels, ReplayTrack.@Nullable Clip clip, long tick) {
            this.viewer = viewer;
            this.access = access;
            this.labels = labels;
            this.clip = clip;
            this.created = tick;
            this.room = new ReplayRoom(worlds, access.map(), viewer);
            if (clip != null) time = clip.start();
        }

        private SpectatorLabels.@Nullable Target currentTarget() {
            return target != null && room.present() ? labels.current(access, target.player()) : null;
        }

        String hint() {
            if (clip != null) return "击杀回放 · 按 Shift 跳过";
            if (target != null) {
                var current = currentTarget();
                return current == null ? "正在切换队友视角" : current.hint();
            }
            return "阵亡 · 等待结算";
        }

        boolean advance(long now) {
            if (!room.present()) return false;
            if (home == null) {
                if (now - created < 400) return true;
                viewer.kick(Component.text("结算仍在保存，请稍后重新连接。"));
                return false;
            }
            if (leaving) return false;
            if (clip != null) {
                if (!skip && now - created < ReplayTiming.DELAY_TICKS) return true;
                if (!skip && time <= clip.end() + ReplayTiming.TAIL_TICKS) {
                    if (!announced) viewer.sendMessage(hint());
                    announced = true;
                    if (now % 3 == 0) room.caption(hint(), BossBar.Color.YELLOW,
                            (float) Math.clamp((clip.end() - time) / (clip.end() - clip.start()), 0, 1));
                    play(clip);
                    return true;
                }
                clip = null;
                room.clearActors();
            }
            if (!access.world().isRegistered()) return false;
            var current = target == null ? null : labels.current(access, target.player());
            if (current == null) current = labels.next(access);
            if (current == null) return false;
            boolean switched = target == null || current.player() != target.player();
            if (switched) room.clearActors();
            room.follow(access, current.player());
            if (switched || !current.name().equals(target.name())) {
                boolean firstTarget = target == null;
                target = current;
                room.following(current);
                if (firstTarget) firstFollow = ++followSequence;
                // Switching seats or refreshing a nickname must not repeat the receipt.
                if (firstTarget && summary != null) viewer.sendMessage(summary);
                if (switched) viewer.sendMessage(current.hint());
            }
            return true;
        }

        private void play(ReplayTrack.Clip clip) {
            var shots = clip.shots();
            boolean hit = false;
            while (index + 1 < shots.size() && shots.get(index + 1).tick() <= time) {
                hit |= shots.get(++index).impact();
            }
            var from = shots.get(index);
            var to = shots.get(Math.min(index + 1, shots.size() - 1));
            double mix = from == to ? 0 : (time - from.tick()) / (to.tick() - from.tick());
            room.play(ReplayTrack.mix(from.camera().pos(), to.camera().pos(), mix),
                    ReplayTrack.mix(from.victim().pos(), to.victim().pos(), mix), from.victim().pose(), hit, time >= clip.end());
            time = ReplayTiming.next(time, clip.end());
        }
    }
}
