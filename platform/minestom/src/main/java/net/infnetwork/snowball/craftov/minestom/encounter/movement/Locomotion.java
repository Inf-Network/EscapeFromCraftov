package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.kyori.adventure.key.Key;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.attribute.AttributeModifier;
import net.minestom.server.entity.attribute.AttributeOperation;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.network.packet.server.play.EntityPositionSyncPacket;
import net.minestom.server.particle.Particle;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** One instance's footfalls, double taps and server-driven display seats. All state runs on the game tick. */
public final class Locomotion implements AutoCloseable {
    private static final MovementRules.Slide RULE = MovementRules.INSTANCE.slide;
    private static final Key QUIET = Key.key("craftov:silent_walk");
    private final RaidAccess access;
    private final @Nullable Endurance endurance;
    private final Predicate<Player> busy;
    private final Map<UUID, Runner> players = new HashMap<>();
    private final Map<UUID, SlideTrack> tracks = new HashMap<>();
    private long tick = Long.MIN_VALUE;
    private boolean closed;

    /** The private range has no stamina meter or raid sneak modifier. */
    public Locomotion(RaidAccess access, @Nullable Endurance endurance, Predicate<Player> busy) {
        this.access = access;
        this.endurance = endurance;
        this.busy = busy;
    }

    private static final class Seat extends Entity {
        final SlidePath path;
        Seat(SlidePath path) {
            super(EntityType.ITEM_DISPLAY);
            this.path = path;
            setNoGravity(true);
            setHasPhysics(false);
            ((ItemDisplayMeta) getEntityMeta()).setPosRotInterpolationDuration(2);
        }
        @Override protected void movementTick() {}

        void move() {
            // Relative moves are batched until tick end. Never let one arrive after the
            // immediate dismount and removal, even when a seat is interrupted this tick.
            var feet = path.feet();
            refreshPosition(feet, false, false);
            sendPacketToViewers(new EntityPositionSyncPacket(getEntityId(), feet, Vec.ZERO, feet.yaw(), 0, true));
        }
    }

    public static boolean riding(Player player) { return player.getVehicle() instanceof Seat; }

    /** Capture edges before two input packets in one server tick can overwrite each other. */
    public record Input(boolean sprintEnded, boolean pressed, boolean sprint, boolean forward, long nanos) {
        public static Input of(Player player, boolean sprintEnded) {
            var keys = player.inputs();
            return new Input(sprintEnded, keys.shift(), player.isSprinting(), keys.forward() && !keys.backward(), System.nanoTime());
        }
    }

    public void input(Player player, Input input) {
        if (closed || !RULE.enabled || !access.active(player) || riding(player)) return;
        var track = tracks.computeIfAbsent(player.getUuid(), ignored -> new SlideTrack());
        if (input.sprintEnded()) track.sprint(input.nanos());
        else track.sneak(input.pressed(), input.sprint(), input.forward(), input.nanos());
    }

    public void tick(long now) {
        if (closed || now <= tick) return;
        tick = now;
        long nanos = System.nanoTime();
        for (Player player : access.players()) {
            if (!access.active(player)) continue;
            UUID id = player.getUuid();
            Runner runner = players.get(id);
            if (runner == null || runner.player != player) {
                if (runner != null) runner.restore();
                runner = new Runner(player, tracks.computeIfAbsent(id, ignored -> new SlideTrack()));
                players.put(id, runner);
            }
            runner.updated = now;
            runner.advance(nanos);
        }
        var it = players.values().iterator();
        while (it.hasNext()) {
            var runner = it.next();
            if (runner.updated == now) continue;
            it.remove();
            runner.restore();
        }
    }

    /** Hearing can turn a resident, but cannot grant visibility or interrupt the patrol. */
    public boolean heardAt(Player player, Pos ear) {
        var runner = players.get(player.getUuid());
        if (runner == null || runner.player != player || !access.active(player) || access.downed(player.getUuid())) return false;
        var input = player.inputs();
        boolean sliding = runner.seat != null;
        if (!sliding && (runner.silent || !input.forward() && !input.backward() && !input.left() && !input.right())) return false;
        double range = Footsteps.range(sliding ? Footsteps.Kind.SLIDE : player.isSprinting() ? Footsteps.Kind.RUN
                : Footsteps.Kind.WALK, player.isSneaking());
        var feet = player.getPosition().add(0, .1, 0);
        double distance = ear.distance(feet);
        return distance < range && (distance < range * Footsteps.RULE.wall || !Footsteps.occluded(access.blocks(), ear, feet));
    }

    public void interrupt(UUID id) {
        Runner runner = players.get(id);
        if (runner != null) {
            runner.finish(SlidePath.Result.WALL, false);
            runner.quietWalk(false);
            runner.track.resetInput();
        }
    }

    public void disconnect(UUID id) {
        Runner runner = players.remove(id);
        if (runner != null) runner.restore();
        var track = tracks.get(id);
        if (track != null) track.resetInput();
    }

    public void remove(UUID id) {
        disconnect(id);
        tracks.remove(id);
    }

    @Override public void close() {
        closed = true;
        for (var runner : players.values()) runner.restore();
        players.clear();
        tracks.clear();
    }

    private final class Runner {
        final Player player;
        final SlideTrack track;
        final Footsteps walk = new Footsteps();
        final Block.Getter terrain;
        long updated;
        boolean silent;
        @Nullable Seat seat;
        @Nullable AttributeModifier quiet;

        Runner(Player player, SlideTrack track) {
            this.player = player;
            this.track = track;
            var blocks = access.blocks();
            terrain = blocks == null ? access.world() : blocks;
        }

        void advance(long nanos) {
            boolean down = access.downed(player.getUuid());
            quietWalk(endurance != null && Footsteps.RULE.enabled && !down);
            boolean invalid = down || player.isDead() || player.getGameMode() == GameMode.SPECTATOR
                    || player.isFlying() || player.isFlyingWithElytra() || player.getEntityMeta().isSwimming();
            if (seat != null) {
                if (invalid || seat.isRemoved() || player.getVehicle() != seat || seat.getInstance() != access.world()) {
                    finish(SlidePath.Result.WALL, false);
                } else move(seat);
                return;
            }
            var at = player.getPosition();
            boolean sprint = player.isSprinting();
            track.sample(at, sprint, sprint ? player.getAttributeValue(Attribute.MOVEMENT_SPEED) : 0, tick, nanos);
            var block = terrain.getBlock(at);
            silent = invalid || player.getVehicle() != null || block.isLiquid() || "true".equals(block.getProperty("waterlogged"));
            boolean ground = !silent && SlidePath.grounded(terrain, at);
            if (track.requested() && ground && player.getGameMode() != GameMode.CREATIVE
                    && player.inputs().forward() && !player.inputs().backward() && track.moving()
                    && player.getOpenInventory() == null && !busy.test(player) && !climbing(block)) {
                if (!track.cooled(tick)) player.sendMessage("滑铲冷却中，请先冲刺一会儿。");
                else if (endurance != null && !endurance.canSlide(player.getUuid())) player.sendMessage("体力不足或超载，无法滑铲。");
                else if (begin(at)) {
                    walk.step(at, true, true, false);
                    return;
                }
            }
            var kind = walk.step(at, ground, silent, sprint);
            if (kind != null) Footsteps.play(access, player, at, kind);
        }

        private boolean climbing(Block block) {
            var tag = Block.staticRegistry().getTag(Key.key("climbable"));
            return tag != null && tag.contains(block.defaultState());
        }

        private void quietWalk(boolean on) {
            if (on == (quiet != null)) return;
            var attribute = player.getAttribute(Attribute.SNEAKING_SPEED);
            if (!on) {
                if (attribute.modifiers().contains(quiet)) attribute.removeModifier(quiet);
                quiet = null;
            } else if (attribute.modifiers().stream().noneMatch(m -> m.id().equals(QUIET))) {
                quiet = new AttributeModifier(QUIET, Footsteps.RULE.speed - .3, AttributeOperation.ADD_VALUE);
                attribute.addModifier(quiet);
            }
        }

        private boolean begin(Pos at) {
            if (!access.world().isChunkLoaded(at)) return false;
            var next = new Seat(new SlidePath(at, track.heading(), track.pace(tick)));
            var added = next.setInstance(access.world(), next.path.feet());
            if (added == null) return false;
            added.getNow(null);
            if (next.isRemoved() || next.getInstance() != access.world()) return false;
            seat = next;
            next.addPassenger(player);
            player.setSneaking(false);
            player.setSprinting(false);
            if (endurance != null) endurance.slide(player.getUuid(), tick, RULE.cost);
            Footsteps.play(access, player, at, Footsteps.Kind.SLIDE);
            dust(next.path.feet(), 10);
            return true;
        }

        private void move(Seat current) {
            if (player.isSneaking()) player.setSneaking(false);
            if (player.isSprinting()) player.setSprinting(false);
            var keys = player.inputs();
            var path = current.path;
            var result = path.advance(terrain, pos -> access.world().isChunkLoaded(pos) && access.inside(pos),
                    keys.left(), keys.right(), keys.jump());
            if (result == SlidePath.Result.MOVED || result == SlidePath.Result.STOP) {
                current.move();
                if (endurance != null) endurance.slide(player.getUuid(), tick, MovementRules.INSTANCE.sprintDrain * RULE.drain);
                if (path.ticks() % 3 == 0) dust(path.feet(), 4);
            }
            if (result != SlidePath.Result.MOVED) finish(result, true);
        }

        private void dust(Pos at, int count) {
            var floor = terrain.getBlock(at.sub(0, .01, 0));
            if (floor.isAir()) return;
            var packet = new ParticlePacket(Particle.BLOCK.withBlock(floor), false, false,
                    at.add(at.direction().mul(.5)).add(0, .05, 0), new Vec(.25, .03, .25), 0, count);
            for (var other : access.players()) if (access.active(other) && other.getPosition().distanceSquared(at) <= 32 * 32) other.sendPacket(packet);
        }

        private void finish(SlidePath.Result result, boolean carry) {
            var old = seat;
            if (old == null) return;
            seat = null;
            track.ended(tick);
            boolean rider = player.getVehicle() == old;
            if (rider) old.removePassenger(player);
            if (!old.isRemoved()) old.remove();
            if (!rider || !carry || !access.active(player)) return;
            player.setSneaking(player.inputs().shift());
            var at = old.path.feet().withView(player.getPosition());
            player.teleport(at);
            if (result != SlidePath.Result.WALL) player.setVelocity(old.path.momentum(result).withY(player.getVelocity().y()));
            walk.step(at, true, true, false);
        }

        void restore() {
            finish(SlidePath.Result.WALL, false);
            quietWalk(false);
            track.resetInput();
        }
    }
}
