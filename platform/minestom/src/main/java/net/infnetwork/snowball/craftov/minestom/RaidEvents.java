package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardLayout;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.Guards;
import net.infnetwork.snowball.craftov.minestom.loot.Crates;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/** Random events owned and advanced by one raid. No delayed server task holds on to a retired map. */
final class RaidEvents {
    enum Kind { BLACKOUT, BARRAGE, REINFORCEMENTS, SUPPLY_DROP, BOSS_PATROL, DRONE, OPERATORS, SHIELDS }
    record Planned(Kind kind, long at) {}
    private record Impact(Pos pos, long at) {}
    private static final double RADIUS = 5.5;
    private static final Map<?, ?> RULES = (Map<?, ?>) ContentTables.CONFIG.get("events");
    private static final Particle RED = Particle.DUST.withProperties(TextColor.color(230, 40, 30), 2.2f);
    private static final String[] DIRECTIONS = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
    private final RaidAccess access;
    private final GuardLayout layout;
    private final Guards guards;
    private final RaidExits exits;
    private final Crates crates;
    private final RandomGenerator random;
    private final ArrayDeque<Planned> plan;
    private final ArrayDeque<Impact> impacts = new ArrayDeque<>();
    private final long start;
    private final long end;
    private boolean nightNotice;
    private @Nullable Pos drop;
    private long dropAt;
    // A delivery can outlive its smoke and later deliveries in the same raid.
    private final List<Crates.Drop> deliveries = new ArrayList<>();
    private @Nullable Crates.Drop smoking;
    private @Nullable Pos zone;
    private long warningEnds;
    private long nextImpact;
    private boolean closed;

    RaidEvents(RaidAccess access, GuardLayout layout, Guards guards, RaidExits exits, Crates crates,
               long start, long end, RandomGenerator random) {
        this.access = access;
        this.layout = layout;
        this.guards = guards;
        this.exits = exits;
        this.crates = crates;
        this.start = start;
        this.end = end;
        this.random = random;
        if (access.blocks() != null) access.blocks().onSupportLost(this::supportLost);
        if (!((List<?>) RULES.get("day-only-maps")).contains(access.map())
                && random.nextDouble() < ((Number) RULES.get("night-chance")).doubleValue()) {
            access.world().setTime(18000);
        }
        if (access.world().getTime() == 18000) {
            nightNotice = true;
            guards.night();
        }
        plan = schedule(start, end, (int) RULES.get("per-raid"), !exits.switches.isEmpty(), !layout.bosses().isEmpty(), random);
    }

    static ArrayDeque<Planned> schedule(long start, long end, int count, boolean power, boolean boss, RandomGenerator random) {
        var pool = new ArrayList<>(List.of(Kind.BARRAGE, Kind.REINFORCEMENTS, Kind.SUPPLY_DROP, Kind.DRONE));
        if (power) pool.add(Kind.BLACKOUT);
        if (boss) pool.add(Kind.BOSS_PATROL);
        Collections.shuffle(pool, random);
        var result = new ArrayDeque<Planned>();
        for (int i = 0; i < Math.min(count, pool.size()); i++) {
            double from = .2 + .55 * i / count;
            result.add(new Planned(pool.get(i), start + (long) ((end - start) * random.nextDouble(from, from + .5 / count))));
        }
        return result;
    }

    void tick(long now) {
        if (closed || now >= end || now % 5 != 0) return;
        if (nightNotice && now >= start + 280) {
            nightNotice = false;
            announce("夜间行动", null, "minecraft:block.beacon.activate");
        }
        while (!plan.isEmpty() && plan.getFirst().at <= now) {
            var event = plan.removeFirst();
            if (!fire(event.kind, now)) fire(random.nextBoolean() ? Kind.SUPPLY_DROP : Kind.REINFORCEMENTS, now);
        }
        if (drop != null && smoking == null && now >= dropAt) {
            // A roof may have broken during the warning. Keep the announced column, and
            // skip the delivery if the chunk has since unloaded or no support remains.
            drop = surface(drop.blockX(), drop.blockZ());
            smoking = drop == null ? null : crates.drop(drop, random);
            if (smoking == null) drop = null;
            else {
                deliveries.add(smoking);
                guards.alert(drop);
                announce("空投补给箱已落地", drop, "minecraft:block.anvil.land");
            }
        }
        if (drop != null) {
            if (now >= dropAt + 1200) {
                drop = null;
                smoking = null;
            } else {
                effect(Particle.CAMPFIRE_SIGNAL_SMOKE, drop.add(0, .5, 0), 3);
                effect(RED, drop.add(0, 1, 0), 6);
            }
        }
        if (zone != null) {
            if (now >= warningEnds + 600) zone = null;
            else {
                if (now % 10 == 0) for (int i = 0; i < 36; i++) {
                    double angle = Math.PI * i / 18;
                    effect(RED, zone.add(Math.cos(angle) * 16, .3, Math.sin(angle) * 16), 2);
                }
                if (now >= nextImpact) {
                    nextImpact = now + random.nextInt(8, 16);
                    var point = nearby(zone, 0, 16);
                    if (point != null) impacts.addLast(new Impact(point, now + 22));
                }
            }
        }
        while (!impacts.isEmpty() && impacts.getFirst().at <= now) {
            var point = impacts.removeFirst().pos;
            effect(Particle.EXPLOSION_EMITTER, point, 1);
            effect(Particle.LARGE_SMOKE, point, 15);
            impact(access, point);
            guards.alert(point);
        }
    }

    static void impact(RaidAccess access, Pos point) {
        for (Player p : access.players()) {
            if (!access.active(p)) continue;
            double points = areaPoints(p.getPosition(), point);
            if (points > 0) access.hit(p, null, points, "区域事件");
        }
        // Resolve the current occupants on impact, even if the last player has disconnected.
        for (var entity : access.world().getNearbyEntities(point, RADIUS)) {
            if (DisconnectAvatar.owner(entity) == null) continue;
            double points = areaPoints(entity.getPosition(), point);
            if (points > 0) access.detachedAreaHit(entity, points);
        }
    }

    private static double areaPoints(Pos at, Pos point) {
        double distance = at.distance(point);
        return distance <= RADIUS ? 85 * Math.max(.15, 1 - distance / RADIUS) : 0;
    }

    boolean fire(Kind kind, long now) {
        if (closed || now >= end) return false;
        var players = access.players().stream().filter(access::active).toList();
        if (players.isEmpty()) return false;
        var anchor = players.get(random.nextInt(players.size())).getPosition();
        switch (kind) {
            case BLACKOUT -> {
                if (exits.switches.isEmpty()) return false;
                int seconds = (int) RULES.get("blackout-seconds");
                exits.blackout(now + seconds * 20L);
                announce("电网故障 · " + seconds + " 秒内不能启动电闸", null, "minecraft:block.beacon.deactivate");
            }
            case SUPPLY_DROP -> {
                if (drop != null || access.catalog().container("airdrop") == null) return false;
                // Prefer the central 40% of the map. Never synchronously load a distant region.
                double x = layout.minX(), z = layout.minZ();
                for (int i = 0; i < 8 && drop == null; i++) {
                    drop = ground(x + (layout.maxX() - x) * random.nextDouble(.3, .7),
                            z + (layout.maxZ() - z) * random.nextDouble(.3, .7));
                }
                if (drop == null) drop = nearby(anchor, 10, 22);
                if (drop == null) return false;
                dropAt = now + 400;
                announce("空投补给 · 红烟处 20 秒后落地", drop, "craftov:event.siren");
            }
            case BARRAGE -> {
                if (zone != null) return false;
                zone = nearby(anchor, 10, 22);
                if (zone == null) return false;
                nextImpact = warningEnds = now + 400;
                announce("区域预警 · 20 秒后红圈内出现伤害，持续 30 秒", zone, "craftov:event.siren");
            }
            case OPERATORS -> {
                var alive = players.stream().filter(p -> !access.downed(p.getUuid())).toList();
                if (alive.isEmpty()) return false;
                var from = nearby(alive.get(random.nextInt(alive.size())).getPosition(), 25, 40);
                if (from == null) return false;
                guards.operators(from);
            }
            case REINFORCEMENTS, SHIELDS -> {
                var from = layout.spawns().stream().max(Comparator.comparingDouble(anchor::distanceSquared)).orElse(null);
                if (from == null) return false;
                int count = kind == Kind.REINFORCEMENTS ? random.nextInt(3, 5) : 3;
                String role = kind == Kind.SHIELDS ? "shield" : "guard";
                guards.reinforce(from, anchor, count, role);
                announce("敌方增援 · " + count + " 名守卫", from, "minecraft:event.raid.horn");
            }
            case BOSS_PATROL -> {
                if (layout.bosses().isEmpty()) return false;
                var to = exits.gates.get(random.nextInt(exits.gates.size())).exit.center();
                var name = guards.relocate(to);
                if (name == null) return false;
                announce("首领 " + name + " 带护卫转移", to, "minecraft:event.raid.horn");
            }
            case DRONE -> {
                var from = nearby(anchor, 12, 24);
                if (from == null || !guards.launch(from.add(0, 10, 0))) return false;
                announce("侦察无人机升空", from, "minecraft:block.note_block.chime");
            }
        }
        return true;
    }

    private @Nullable Pos nearby(Pos base, double min, double max) {
        for (int i = 0; i < 6; i++) {
            double angle = random.nextDouble(Math.PI * 2);
            double distance = random.nextDouble(min, max);
            var p = ground(base.x() + Math.cos(angle) * distance, base.z() + Math.sin(angle) * distance);
            if (p != null) return p;
        }
        return null;
    }

    private @Nullable Pos ground(double x, double z) {
        if (x < layout.minX() || z < layout.minZ() || x > layout.maxX() || z > layout.maxZ()) return null;
        return surface((int) Math.floor(x), (int) Math.floor(z));
    }

    private @Nullable Pos surface(int bx, int bz) {
        var chunk = access.world().getChunk(bx >> 4, bz >> 4);
        if (chunk == null) return null;
        return support(bx, chunk.worldSurfaceHeightmap().getHeight(bx & 15, bz & 15), bz, chunk.getMinSection() * 16);
    }

    private void supportLost(BlockVec cell) {
        for (var it = deliveries.iterator(); it.hasNext();) {
            var box = it.next();
            if (!box.position().sub(0, 1, 0).sameBlock(cell)) continue;
            var chunk = access.world().getChunkAt(cell);
            // Start below the lost support, never at the shared template roof.
            Pos next = chunk == null ? null : support(cell.blockX(), cell.blockY() - 1, cell.blockZ(), chunk.getMinSection() * 16);
            box.relocate(next, access.players());
            if (box == smoking) {
                drop = next;
                if (next == null) smoking = null;
            }
            if (next == null) it.remove();
        }
    }

    private @Nullable Pos support(int bx, int y, int bz, int bottom) {
        var blocks = access.blocks();
        Block.Getter terrain = blocks == null ? access.world() : blocks;
        // Only descend through air, never through fluid or a non-solid obstruction.
        while (y >= bottom && terrain.getBlock(bx, y, bz).isAir()) y--;
        if (y < bottom || !terrain.getBlock(bx, y, bz).isSolid() || !terrain.getBlock(bx, y + 1, bz).isAir()) return null;
        return new Pos(bx + .5, y + 1, bz + .5);
    }

    static String bearing(Pos from, Pos to) {
        double x = to.x() - from.x(), z = to.z() - from.z();
        long distance = Math.round(Math.hypot(x, z));
        if (distance < 6) return "你所在的位置";
        int index = Math.floorMod((int) Math.round(Math.atan2(x, -z) * 4 / Math.PI), 8);
        return "你" + DIRECTIONS[index] + "方向 " + distance + " 米处";
    }

    private void effect(Particle type, Pos at, int count) {
        var packet = new ParticlePacket(type, true, true, at, new Vec(.2, .4, .2), .02f, count);
        for (Player p : access.players()) if (access.active(p)) p.sendPacket(packet);
    }

    private void announce(String label, @Nullable Pos at, String sound) {
        for (Player p : access.players()) if (access.active(p)) {
            p.sendMessage("【局内事件】" + label + (at == null ? "" : " · " + bearing(p.getPosition(), at)));
            p.playSound(Sound.sound(Key.key(sound), Sound.Source.MASTER, .8f, 1f));
        }
    }

    void close() {
        closed = true;
        plan.clear();
        impacts.clear();
        zone = drop = null;
        smoking = null;
        deliveries.clear();
        if (access.blocks() != null) access.blocks().onSupportLost(null);
    }
}
