package net.infnetwork.snowball.craftov.minestom.replay;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityPose;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.core.replay.ReplayTiming.*;

/** One raid's rolling samples. No Player, inventory, world or skin references survive in a clip. */
final class ReplayTrack {
    static final int ACTORS = 64;
    static final int FRAMES = KEEP_TICKS / STEP + 1;
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private final ArrayDeque<Hit> hits = new ArrayDeque<>();

    record Actor(Pos pos, EntityPose pose) {}
    private record Frame(long tick, Map<UUID, Actor> actors) {}
    private record Hit(long tick, UUID source, UUID victim, @Nullable String guard) {}
    record Shot(long tick, Actor camera, Actor victim, boolean impact) {}
    record Clip(List<Shot> shots) {
        long start() { return shots.getFirst().tick(); }
        long end() { return shots.getLast().tick(); }
    }

    void sample(long tick, Map<UUID, Actor> actors) {
        if (actors.size() > ACTORS) throw new IllegalArgumentException("Too many actors");
        while (!frames.isEmpty() && (tick - frames.getFirst().tick > KEEP_TICKS || frames.size() >= FRAMES)) {
            frames.removeFirst();
        }
        frames.addLast(new Frame(tick, Map.copyOf(actors)));
        while (!hits.isEmpty() && tick - hits.getFirst().tick > KEEP_TICKS) hits.removeFirst();
    }

    void hit(long tick, UUID source, UUID victim, @Nullable String guard) {
        if (hits.size() == 256) hits.removeFirst();
        hits.addLast(new Hit(tick, source, victim, guard));
    }

    @Nullable Clip cut(long tick, @Nullable UUID source, UUID victim, Actor last, String cause) {
        if (source == null) {
            for (var it = hits.descendingIterator(); it.hasNext();) {
                Hit hit = it.next();
                if (!hit.victim.equals(victim)) continue;
                if (cause.equals(hit.guard)) source = hit.source;
                break;
            }
            if (source == null) return null;
        }
        if (source.equals(victim)) return null;
        var impacts = new ArrayDeque<Long>();
        for (Hit hit : hits) {
            if (tick - hit.tick <= WINDOW_TICKS && hit.source.equals(source) && hit.victim.equals(victim)) {
                impacts.add(hit.tick);
            }
        }
        if (impacts.isEmpty()) return null;
        long end = impacts.getLast();
        var shots = new ArrayList<Shot>();
        for (Frame frame : frames) {
            if (frame.tick < tick - WINDOW_TICKS || frame.tick > end) continue;
            Actor camera = frame.actors.get(source), target = frame.actors.get(victim);
            // Never interpolate across a disconnect or disclose events after the last hit.
            if (camera == null || target == null) {
                shots.clear();
                continue;
            }
            boolean impact = false;
            while (!impacts.isEmpty() && impacts.getFirst() <= frame.tick) {
                impacts.removeFirst();
                impact = true;
            }
            shots.add(new Shot(frame.tick, camera, target, impact));
        }
        if (shots.isEmpty() || end - shots.getLast().tick > STEP) return null;
        Shot tail = shots.getLast();
        if (tail.tick != end) shots.add(new Shot(end, tail.camera, tick == end ? last : tail.victim, true));
        return shots.size() < 2 ? null : new Clip(List.copyOf(shots));
    }

    static Pos mix(Pos from, Pos to, double ratio) {
        float turn = (to.yaw() - from.yaw()) % 360;
        if (turn > 180) turn -= 360;
        if (turn < -180) turn += 360;
        return new Pos(from.x() + (to.x() - from.x()) * ratio, from.y() + (to.y() - from.y()) * ratio,
                from.z() + (to.z() - from.z()) * ratio, from.yaw() + (float) (turn * ratio),
                from.pitch() + (float) ((to.pitch() - from.pitch()) * ratio));
    }

    int frames() { return frames.size(); }
    int hits() { return hits.size(); }
}
