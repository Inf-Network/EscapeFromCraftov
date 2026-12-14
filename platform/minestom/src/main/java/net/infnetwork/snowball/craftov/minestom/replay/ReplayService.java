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

/** The game owns settlement. This tick-thread service only holds a camera and the eventual trip home. */
public final class ReplayService {
    private static final System.Logger LOG = System.getLogger(ReplayService.class.getName());
    private static final int MAX_TRACKS = 64;
    private static final int MAX_ROOMS = 64;
    private final Worlds worlds;
    private final boolean enabled;
    private final Map<Instance, ReplayTrack> recordings = new IdentityHashMap<>();
    private final Map<Player, Session> sessions = new IdentityHashMap<>();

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

    public void begin(Player viewer, RaidAccess access, List<UUID> squad, @Nullable UUID source, String cause, long tick) {
        if (watching(viewer) || sessions.size() >= MAX_ROOMS || viewer.getInstance() != access.world()
                || viewer.isRemoved() || !viewer.isOnline()) return;
        try {
            var track = recordings.get(access.world());
            var clip = track == null ? null : track.cut(tick, source, viewer.getUuid(), snapshot(viewer), cause);
            var session = new Session(viewer, access, List.copyOf(squad), clip, tick);
            sessions.put(viewer, session);
            session.room.enter(access.blocks());
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.WARNING, "Opening replay", error);
            quit(viewer);
        }
    }

    /** Arm the return only after the original write completed successfully. */
    public boolean saved(Player viewer, Runnable home) {
        Session session = sessions.get(viewer);
        if (session == null) return false;
        session.home = home;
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
        final List<UUID> squad;
        final ReplayRoom room;
        final long created;
        ReplayTrack.@Nullable Clip clip;
        @Nullable Runnable home;
        @Nullable Player target;
        int index;
        double time;
        boolean skip, leaving, announced;

        Session(Player viewer, RaidAccess access, List<UUID> squad, ReplayTrack.@Nullable Clip clip, long tick) {
            this.viewer = viewer;
            this.access = access;
            this.squad = squad;
            this.clip = clip;
            this.created = tick;
            this.room = new ReplayRoom(worlds, access.map(), viewer);
            if (clip != null) time = clip.start();
        }

        String hint() {
            if (clip != null) return "击杀回放 · 按 Shift 跳过";
            if (target != null) return "正在观战队友 " + access.name(target) + " · 按 Shift 返回大厅";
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
            if (target == null || !access.active(target)) {
                target = access.players().stream().filter(p -> !p.getUuid().equals(viewer.getUuid())
                        && squad.contains(p.getUuid()) && access.active(p)).findFirst().orElse(null);
                if (target == null) return false;
                room.clearActors();
                viewer.sendMessage(hint());
                room.caption(hint(), BossBar.Color.BLUE, 1);
            }
            room.follow(access, target);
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
