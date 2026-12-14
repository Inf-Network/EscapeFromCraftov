package net.infnetwork.snowball.craftov.minestom.encounter.ai;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiPredicate;
import java.util.random.RandomGenerator;

/** Raid-local inhabitants. A post keeps its health, even when there are no nearby viewers. */
public final class Guards {
    static final int MAX_ACTIVE = 24;
    static final int SPAWNS_PER_TICK = 2;
    private static final int CHECKS_PER_TICK = 12;
    private static final int DETOUR_STEPS = 6;
    private final RaidAccess access;
    private final Instance world;
    private final GuardLayout layout;
    private final GuardLayout.Rules rules;
    private final RandomGenerator random;
    private final List<Resident> roster = new ArrayList<>();
    private final Map<Entity, Resident> living = new IdentityHashMap<>();
    private final Map<UUID, Arrival> arrivals = new HashMap<>();
    private final List<Player> nearby = new ArrayList<>();
    private final List<Player> eligible = new ArrayList<>();
    private long start = Long.MIN_VALUE;
    private long last = Long.MIN_VALUE;
    private long operatorAt;
    private int attempts;
    private int cursor;
    private boolean closed;
    private boolean night;
    private BiPredicate<Player, Pos> hearing = (player, ear) -> false;
    private @Nullable Scout scout;

    // Minestom still simulates velocity when gravity is off. Only the raid tick moves a resident.
    private static final class Body extends Entity {
        Body(EntityType type) {
            super(type);
            setNoGravity(true);
            setHasPhysics(false);
        }

        @Override protected void movementTick() {}
    }

    // A reconnect keeps the original deadline. Walking back to a spawn never renews protection.
    private static final class Arrival {
        private final long until;
        private @Nullable Pos spawn;

        Arrival(long until, Pos position, List<Pos> spawns) {
            this.until = until;
            for (Pos candidate : spawns) {
                if (candidate.distanceSquared(position) <= 64) {
                    spawn = candidate;
                    break;
                }
            }
        }

        boolean ready(long now, Pos position) {
            if (spawn != null && spawn.distanceSquared(position) > 64) spawn = null;
            return now >= until && spawn == null;
        }
    }

    // The group wakes together on contact, or when its map timer expires.
    private static final class Group {
        private long wake;
        Group(long wake) { this.wake = wake; }
    }

    private static final class Resident {
        private Pos home;
        private @Nullable Pos destination;
        private final double radius;
        private final String name;
        private final String kind;
        private final EntityType type;
        private final Group group;
        private final boolean lookout;
        private final boolean boss;
        private final int grade;
        private double health;
        private @Nullable Entity body;
        private @Nullable UUID focus;
        private long nextHit;
        private long nextThink;
        private double heading;
        private int detourSteps;

        Resident(Pos home, double radius, String kind, String name, int grade, Group group) {
            this.home = home;
            this.radius = radius;
            this.name = name;
            this.kind = kind;
            this.grade = grade;
            this.group = group;
            this.lookout = kind.equals("sniper");
            this.boss = kind.equals("boss");
            this.type = switch (kind) {
                case "patrol" -> EntityType.ZOMBIE;
                case "operator" -> EntityType.DROWNED;
                default -> EntityType.HUSK;
            };
            this.health = switch (kind) {
                case "boss" -> 380;
                case "sniper" -> 80;
                case "shield", "operator" -> 120;
                default -> 100;
            };
        }
    }

    public Guards(RaidAccess access, Path content) {
        this(access, GuardLayout.load(content, access.map()));
    }

    public Guards(RaidAccess access, GuardLayout layout) {
        this(access, layout, ThreadLocalRandom.current());
    }

    Guards(RaidAccess access, GuardLayout layout, RandomGenerator random) {
        this.access = access;
        this.world = access.world();
        this.layout = layout;
        this.rules = GuardLayout.rules(access.tier());
        this.random = random;
        int grade = Math.clamp(rules.tierGear() + layout.gear(), 0, 3);
        if (rules.bosses()) {
            for (var boss : layout.bosses()) {
                if (random.nextDouble() >= boss.chance()) continue;
                Group group = new Group(boss.delay());
                roster.add(new Resident(boss.pos(), 10, "boss", boss.name(), 3, group));
                for (int i = 0; i < boss.guards(); i++) {
                    roster.add(new Resident(boss.pos(), 10, "guard", "指挥官护卫", Math.min(3, grade + 1), group));
                }
            }
        }
        for (var post : layout.posts()) {
            double expected = post.count() * rules.density();
            int count = (int) Math.floor(expected);
            if (random.nextDouble() < expected - count) count++;
            for (int i = 0; i < count; i++) {
                String kind = post.kind();
                if (kind.equals("guard") && rules.tierGear() > 0 && random.nextDouble() < 0.3) kind = "shield";
                String name = switch (kind) {
                    case "sniper" -> "高台哨卫";
                    case "guard" -> "守备队员";
                    case "shield" -> "重装守卫";
                    default -> "巡逻队员";
                };
                roster.add(new Resident(post.pos(), post.radius(), kind, name, grade, new Group(0)));
            }
        }
        operatorAt = rules.delay();
        if (!layout.spawns().isEmpty() && random.nextDouble() < rules.operatorChance()) attempts = 4;
    }

    /** Driven only by the raid's tick thread. No independent tasks survive the match. */
    public void tick(long now) {
        if (closed || now <= last || (roster.isEmpty() && attempts == 0 && scout == null)) return;
        if (!world.isRegistered()) {
            close();
            return;
        }
        if (start == Long.MIN_VALUE) start = now;
        last = now;
        nearby.clear();
        eligible.clear();
        for (Player player : access.players()) {
            if (!present(player)) continue;
            nearby.add(player);
            Arrival arrival = arrivals.get(player.getUuid());
            if (arrival == null) {
                arrival = new Arrival(now + rules.grace(), player.getPosition(), layout.spawns());
                arrivals.put(player.getUuid(), arrival);
            }
            if (arrival.ready(now, player.getPosition()) && !access.downed(player.getUuid())) {
                eligible.add(player);
            }
        }
        if (scout != null && now % 4 == 0) scout.advance(now);
        if (nearby.isEmpty() && living.isEmpty()) return;
        if (attempts > 0 && now - start >= operatorAt && !nearby.isEmpty()) addVisitors(now - start);
        int budget = SPAWNS_PER_TICK;
        int checks = Math.min(CHECKS_PER_TICK, roster.size());
        for (int i = 0; !closed && i < checks; i++) {
            if (cursor >= roster.size()) cursor = 0;
            Resident npc = roster.get(cursor++);
            if (npc.health <= 0 || now < npc.nextThink) continue;
            npc.nextThink = now + 4;
            if (npc.body != null && !owns(npc.body)) detach(npc);
            double range = (npc.lookout ? rules.lookoutSight() : rules.sight()) * (night ? .5 : 1);
            // Distant reinforcements advance as markers. Materialize them only inside the
            // ordinary activation budget, with no chunk requests along the way.
            if (npc.destination != null && npc.body == null && !within(npc.home, range)) {
                var delta = npc.destination.sub(npc.home).asVec();
                if (delta.length() <= 2) npc.destination = null;
                else npc.home = npc.home.add(delta.normalize().mul(1.2));
            }
            if (!within(npc.home, range + (npc.body == null ? 0 : 10))) {
                detach(npc);
                continue;
            }
            if (npc.body == null) {
                if (budget == 0 || living.size() >= MAX_ACTIVE) continue;
                budget--;
                if (!spawn(npc)) {
                    npc.nextThink = now + 20;
                    continue;
                }
            }
            think(npc, npc.body, now, range);
        }
    }

    private boolean present(Player player) {
        return player.isOnline() && !player.isRemoved() && player.getInstance() == world && access.active(player);
    }

    private boolean within(Pos pos, double radius) {
        for (Player p : nearby) if (pos.distanceSquared(p.getPosition()) <= radius * radius) return true;
        return false;
    }

    private void addVisitors(long elapsed) {
        attempts--;
        operatorAt = elapsed + 300;
        Pos chosen = null;
        int count = 0;
        for (Pos spawn : layout.spawns()) {
            if (!within(spawn, 50) && random.nextInt(++count) == 0) chosen = spawn;
        }
        if (chosen == null) return;
        attempts = 0;
        int grade = Math.clamp(rules.tierGear() + layout.gear() + 1, 0, 3);
        for (int i = 1; i <= 3; i++) {
            roster.add(new Resident(chosen, 6, "operator", "敌对干员 · 夜鸮-" + i, grade, new Group(0)));
        }
    }

    private boolean spawn(Resident npc) {
        // Only use chunks already loaded by players. Entity.setInstance then registers synchronously.
        if (!world.isChunkLoaded(npc.home)) return false;
        // Try the authored cell first, then visit every cell of the 5x5 neighborhood once.
        for (int i = 0; i < 25; i++) {
            int cell = (12 + i * 7) % 25;
            Pos p = new Pos(npc.home.blockX() + cell % 5 - 1.5, npc.home.blockY(), npc.home.blockZ() + cell / 5 - 1.5);
            if (!walkable(p) || occupiedByOther(p, null)) continue;
            Entity entity = new Body(npc.type);
            entity.set(DataComponents.CUSTOM_NAME, Component.text(npc.name));
            entity.setCustomNameVisible(npc.boss);
            var added = entity.setInstance(world, p);
            if (added == null) return false; // An instance listener cancelled the spawn.
            added.getNow(null);
            if (entity.isRemoved() || entity.getInstance() != world) return false;
            npc.body = entity;
            npc.heading = random.nextDouble(2 * Math.PI);
            npc.detourSteps = 0;
            living.put(entity, npc);
            return true;
        }
        return false;
    }

    private boolean occupiedByOther(Pos pos, @Nullable Entity self) {
        for (Player player : nearby) if (pos.distanceSquared(player.getPosition()) < 2.25) return true;
        for (Entity body : living.keySet()) if (body != self && pos.distanceSquared(body.getPosition()) < 0.81) return true;
        return false;
    }

    private boolean walkable(Pos p) {
        if (p.x() < layout.minX() || p.z() < layout.minZ() || p.x() > layout.maxX() || p.z() > layout.maxZ()
                || !world.isChunkLoaded(p)) return false;
        int x = p.blockX(), y = p.blockY(), z = p.blockZ();
        var blocks = access.blocks();
        Block.Getter terrain = blocks == null ? world : blocks;
        return terrain.getBlock(x, y - 1, z).isSolid() && terrain.getBlock(x, y, z).isAir()
                && terrain.getBlock(x, y + 1, z).isAir();
    }

    private void think(Resident npc, Entity body, long now, double range) {
        Pos pos = body.getPosition();
        boolean asleep = now - start < npc.group.wake;
        double best = asleep ? Math.min(rules.wake(), range) : range;
        best *= best;
        Player target = null;
        for (Player player : eligible) {
            double distance = pos.distanceSquared(player.getPosition());
            if (distance > best || !access.clear(body, player)) continue;
            target = player;
            best = distance;
        }
        if (target == null) {
            npc.focus = null;
            if (!asleep && !npc.lookout && !eligible.isEmpty()) {
                if (npc.destination != null) {
                    if (pos.distanceSquared(npc.destination) < 4) npc.destination = null;
                    else if (npc.detourSteps == 0) {
                        npc.heading = Math.atan2(npc.destination.z() - pos.z(), npc.destination.x() - pos.x());
                    }
                }
                double dx = Math.cos(npc.heading) * .4, dz = Math.sin(npc.heading) * .4;
                Pos step = pos.add(dx, 0, dz);
                if ((npc.destination == null && step.distanceSquared(npc.home) > npc.radius * npc.radius) || !walkable(step) || occupiedByOther(step, body)) {
                    npc.heading = random.nextDouble(2 * Math.PI);
                    // Keep a new direction long enough to clear a block before steering back.
                    if (npc.destination != null) npc.detourSteps = DETOUR_STEPS;
                } else {
                    if (npc.detourSteps > 0) npc.detourSteps--;
                    if (npc.destination != null) npc.home = step;
                    body.refreshPosition(step.withLookAt(step.add(dx, 0, dz)));
                }
            }
            // Sound changes the facing only. Keep the normal sight and reaction checks above.
            if (!asleep && !eligible.isEmpty()) {
                var ear = body.getPosition().add(0, body.getEyeHeight(), 0);
                for (var player : eligible) {
                    if (!hearing.test(player, ear)) continue;
                    body.refreshPosition(body.getPosition().withLookAt(player.getPosition()));
                    break;
                }
            }
            return;
        }
        npc.group.wake = 0;
        npc.detourSteps = 0;
        body.refreshPosition(pos.withLookAt(target.getPosition()));
        if (!target.getUuid().equals(npc.focus)) {
            npc.focus = target.getUuid();
            // The lightweight guard has a single reaction clock. Give a sprinting vanguard
            // the extra acquisition time once, never again while the guard retains focus.
            boolean elusive = target.isSprinting() && access.operator(target.getUuid()) == Operator.VANGUARD;
            npc.nextHit = now + (elusive ? Math.round(rules.reaction() * 1.5) : rules.reaction());
        } else if (now >= npc.nextHit && present(target) && !access.downed(target.getUuid())) {
            npc.nextHit = now + 40;
            if (random.nextDouble() < rules.accuracy()) {
                double points = (12 + npc.grade * 2) * rules.damage() * (npc.boss ? 1.15 : 1);
                access.guardHit(target, body, points, npc.name);
            }
        }
    }

    public void hearing(BiPredicate<Player, Pos> hearing) { this.hearing = hearing; }
    public void night() { night = true; }

    public void reinforce(Pos from, Pos destination, int count, String kind) {
        int grade = Math.clamp(rules.tierGear() + layout.gear(), 0, 3);
        for (int i = 0; i < count; i++) {
            String name = switch (kind) {
                case "shield" -> "重装守卫";
                case "operator" -> "敌对干员";
                default -> "增援守卫";
            };
            var npc = new Resident(from, 8, kind, name, grade, new Group(0));
            npc.destination = destination;
            roster.add(npc);
        }
    }

    public @Nullable String relocate(Pos destination) {
        for (var boss : roster) {
            if (!boss.boss || boss.health <= 0) continue;
            for (var member : roster) {
                if (member.group != boss.group || member.health <= 0) continue;
                detach(member);
                member.home = destination;
                member.group.wake = 0;
            }
            return boss.name;
        }
        return null;
    }

    public void alert(Pos point) {
        for (var npc : roster) {
            if (npc.health > 0 && npc.home.distanceSquared(point) <= 40 * 40) npc.group.wake = 0;
        }
    }

    public boolean launch(Pos pos) {
        if (closed || scout != null || !world.isChunkLoaded(pos)) return false;
        scout = new Scout(pos);
        return true;
    }

    private final class Scout {
        private final Body body = new Body(EntityType.BEE);
        private final Body model = new Body(EntityType.ITEM_DISPLAY);
        private long next;
        private double health = 24;

        Scout(Pos origin) {
            body.setInvisible(true);
            body.setSilent(true);
            var meta = (ItemDisplayMeta) model.getEntityMeta();
            meta.setItemStack(ItemStack.of(Material.PAPER)
                    .with(DataComponents.ITEM_MODEL, "craftov:fx/drone"));
            meta.setPosRotInterpolationDuration(4);
            body.setInstance(world, origin);
            model.setInstance(world, origin);
        }

        void advance(long now) {
            if (eligible.isEmpty()) return;
            var current = body.getPosition();
            Player closest = null;
            for (var p : eligible) {
                if (closest == null || current.distanceSquared(p.getPosition()) < current.distanceSquared(closest.getPosition())) closest = p;
            }
            var end = closest.getPosition().add(0, 8, 0);
            var delta = end.sub(current).asVec();
            if (delta.length() > 1) {
                var step = current.add(delta.normalize().mul(.9));
                if (world.isChunkLoaded(step) && world.getBlock(step).isAir()) {
                    body.refreshPosition(step);
                    model.refreshPosition(step);
                }
            }
            if (now >= next && current.distanceSquared(end) <= 12 * 12 && access.clear(body, closest)) {
                next = now + 120;
                alert(closest.getPosition());
                closest.sendMessage("侦察无人机发现了你，附近的守卫已警觉。");
            }
        }

        void close() {
            if (!body.isRemoved()) body.remove();
            if (!model.isRemoved()) model.remove();
        }
    }

    /** Only materialized guards have a point of view to record. */
    public Iterable<Entity> bodies() { return java.util.Collections.unmodifiableSet(living.keySet()); }

    public boolean owns(Entity target) {
        return !closed && (living.containsKey(target) || scout != null && scout.body == target) && target.getInstance() == world && !target.isRemoved();
    }

    public boolean hit(Player source, Entity target, double points) {
        if (!owns(target) || !Double.isFinite(points) || points <= 0 || !present(source) || access.downed(source.getUuid())) {
            return false;
        }
        if (scout != null && scout.body == target) {
            if ((scout.health -= points) <= 0) {
                scout.close();
                scout = null;
                source.sendMessage("侦察无人机已停机。");
            }
            return true;
        }
        Resident npc = living.get(target);
        npc.group.wake = 0;
        Arrival arrival = arrivals.get(source.getUuid());
        if (arrival != null) arrival.spawn = null;
        npc.health -= points;
        if (npc.health <= 0) {
            living.remove(target);
            npc.body = null;
            try {
                access.defeated(source, target, npc.boss);
                access.remains(target, npc.name, npc.kind, npc.grade, Math.clamp(rules.tierGear() + layout.gear(), 0, 3));
            } finally {
                target.remove();
            }
        }
        return true;
    }

    private void detach(Resident npc) {
        Entity body = npc.body;
        if (body == null) return;
        npc.focus = null;
        npc.body = null;
        living.remove(body);
        if (!body.isRemoved() && body.getInstance() == world) body.remove();
    }

    public void close() {
        if (closed) return;
        closed = true;
        if (scout != null) scout.close();
        scout = null;
        for (Resident npc : roster) detach(npc);
        roster.clear();
        nearby.clear();
        eligible.clear();
        arrivals.clear();
    }
}
