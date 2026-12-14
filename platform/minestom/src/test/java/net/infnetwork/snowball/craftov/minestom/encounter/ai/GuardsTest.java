package net.infnetwork.snowball.craftov.minestom.encounter.ai;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.CrateMenu;
import net.infnetwork.snowball.craftov.minestom.loot.Crates;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.infnetwork.snowball.craftov.minestom.encounter.movement.Locomotion;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class GuardsTest {
    private static final Pos POST = new Pos(4.5, 65, 5.5);
    private static final Path CONTENT = Path.of("../../build/world-content");
    private final InstanceContainer world = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final Session raid = new Session(world);

    @BeforeAll static void registries() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @AfterEach void cleanup() {
        MinecraftServer.getInstanceManager().unregisterInstance(world);
    }

    private static final class Avatar extends Player {
        Avatar(Instance world) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), "Walker"));
            instance = world;
            move(POST.add(7, 0, 0));
        }
        void move(Pos next) { setPositionInternal(next, 0); }
    }

    private static final class Session implements RaidAccess {
        private Crates crates;
        private final List<List<ItemRecord>> drops = new ArrayList<>();
        @Override public Crates crates() { return crates; }
        @Override public void remains(Entity npc, String name, String kind, int grade, int baseGrade, List<ItemRecord> carried) {
            assertSame(world, npc.getInstance());
            assertFalse(npc.isRemoved());
            drops.add(carried);
        }
        private final Instance world;
        private final Avatar player;
        private String tier = "CONFIDENTIAL";
        private boolean downed;
        private int contacts;
        @Override public void guardContact(Player source) {
            assertSame(player, source);
            contacts++;
        }
        private RaidBlocks blocks;
        @Override public RaidBlocks blocks() { return blocks; }
        private Operator operator;
        @Override public Operator operator(UUID id) { return operator; }
        private boolean active = true;
        private int hits;
        private int defeated;
        Session(Instance world) {
            this.world = world;
            player = new Avatar(world);
        }
        @Override public Instance world() { return world; }
        @Override public String map() { return "proving"; }
        @Override public String tier() { return tier; }
        @Override public Collection<Player> players() { return List.of(player); }
        @Override public boolean active(Player p) { return p == player && active; }
        @Override public boolean downed(UUID id) { return downed; }
        @Override public boolean allies(UUID a, UUID b) { return false; }
        @Override public Cargo inventory(UUID id) { return null; }
        @Override public LootCatalog catalog() { throw new AssertionError(); }
        @Override public void sync(Player player) { fail(); }
        @Override public void cast(Player user, double points, double range) { fail(); }
        @Override public void eliminated(UUID id, UUID source, String cause) { fail(); }
        @Override public void hit(Player victim, UUID source, double points, String cause) {
            assertSame(player, victim);
            assertNull(source);
            assertTrue(points > 0 && Double.isFinite(points));
            assertTrue(cause.codePoints().anyMatch(Character::isIdeographic));
            hits++;
        }
        @Override public void defeated(Player user, Entity npc) {
            assertSame(player, user);
            assertSame(world, npc.getInstance());
            defeated++;
        }
    }

    private void floor(boolean wall) {
        world.setGenerator(unit -> {
            unit.modifier().fillHeight(64, 65, Block.STONE);
            if (wall) unit.modifier().fill(new Pos(7, 65, 0), new Pos(8, 69, 16), Block.STONE);
        });
        world.loadChunk(0, 0).join();
    }

    private Guards group(int count) {
        var post = new GuardLayout.Post(POST, "sniper", count, 4);
        return new Guards(raid, new GuardLayout(List.of(post), List.of(), List.of(), 0, 0, 0, 15, 15), new Random(4));
    }

    private Guards rivals() {
        raid.blocks = new RaidBlocks(world, Map.of(), Set.of());
        var catalog = new LootCatalog();
        raid.crates = new Crates(world, List.of(), raid.tier, catalog, new CrateMenu(catalog), ignored -> fail());
        return new Guards(raid, new GuardLayout(List.of(), List.of(), List.of(), 0, 0, 0, 15, 15), new Random(4) {
            @Override public double nextDouble(double min, double max) { return 0; }
        });
    }

    private List<Entity> operators() {
        return world.getEntities().stream().filter(e -> e.getEntityType() == EntityType.DROWNED)
                .sorted(java.util.Comparator.comparingInt(Entity::getEntityId)).toList();
    }

    private void corridor() {
        floor(false);
        for (int x = 0; x < 16; x++) for (int z : new int[]{3, 4, 6, 7}) {
            for (int y = 65; y <= 67; y++) world.setBlock(x, y, z, Block.STONE);
        }
        raid.player.move(POST.add(0, 0, 6));
    }

    @Test void aFailedDetourAroundASquadmateDoesNotRetireTheCrate() {
        corridor();
        var guards = rivals();
        guards.operators(POST);
        // Materialize the squad before the crate lands. The forward follower blocks the only route.
        for (int now = 0; now < 10; now++) guards.tick(now);
        var leader = operators().getFirst();
        var blocker = operators().stream().filter(e -> e.getPosition().x() > POST.x()).findFirst().orElseThrow();
        var drop = raid.crates.drop(POST.add(6, 0, 0), new Random(19));
        for (int now = 10; now <= 48; now++) guards.tick(now);
        assertEquals(1, leader.getPosition().distance(blocker.getPosition()));
        assertTrue(guards.hit(raid.player, blocker, 200));
        assertTrue(raid.drops.getFirst().isEmpty());
        for (int now = 49; now <= 220; now++) guards.tick(now);
        assertTrue(leader.getPosition().distance(drop.position()) <= 2.8, leader.getPosition().toString());
        assertTrue(guards.hit(raid.player, leader, 200));
        assertEquals(3, raid.drops.getLast().size());
        assertEquals(1, world.getChunks().size());
        guards.close();
    }

    private static final class ObservedRoll extends Random {
        boolean generated;
        ObservedRoll() { super(19); }
        @Override public int nextInt(int bound) { generated = true; return super.nextInt(bound); }
    }

    @Test void aLostFloorRequiresARealLandingAndAFreshSearch() {
        floor(false);
        var guards = rivals();
        var roll = new ObservedRoll();
        var floor = POST.sub(0, 1, 0).asBlockVec();
        world.setBlock(floor, Block.AIR);
        world.setBlock(floor.sub(0, 1, 0), Block.STONE);
        raid.blocks.cover(floor, true);
        raid.crates.drop(POST.add(0, 0, 1), roll);
        guards.operators(POST);
        for (int now = 0; now < 76; now++) guards.tick(now);
        var leader = operators().getFirst();
        assertTrue(leader.getPosition().sameBlock(POST));
        raid.blocks.cover(floor, false);
        guards.tick(76);
        assertTrue(leader.getPosition().sameBlock(floor), leader.getPosition().toString());
        for (int now = 77; now < 156; now++) guards.tick(now);
        assertFalse(roll.generated);
        for (int now = 156; now <= 168; now++) guards.tick(now);
        assertTrue(roll.generated);
        assertTrue(guards.hit(raid.player, leader, 200));
        assertEquals(3, raid.drops.getFirst().size());
        guards.close();
    }

    @Test void temporaryHeadCoverMovesTheSearcherAndNeverResumesItsOldClock() {
        floor(false);
        var guards = rivals();
        var roll = new ObservedRoll();
        raid.crates.drop(POST.add(0, 0, 1), roll);
        guards.operators(POST);
        for (int now = 0; now < 76; now++) guards.tick(now);
        var leader = operators().getFirst();
        var head = POST.add(0, 1, 0).asBlockVec();
        raid.blocks.cover(head, true);
        guards.tick(76);
        var next = leader.getPosition();
        assertEquals(1, POST.distance(next));
        assertTrue(raid.blocks.getBlock(next.sub(0, 1, 0)).isSolid());
        assertTrue(raid.blocks.getBlock(next).isAir());
        assertTrue(raid.blocks.getBlock(next.add(0, 1, 0)).isAir());
        raid.blocks.cover(head, false);
        for (int now = 77; now < 156; now++) guards.tick(now);
        assertFalse(roll.generated);
        for (int now = 156; now < 200; now++) guards.tick(now);
        assertTrue(roll.generated);
        assertEquals(1, world.getChunks().size());
        guards.close();
    }

    @Test void briefObstructionBetweenSearcherAndCrateRestartsTheSearch() {
        corridor();
        var guards = rivals();
        var roll = new ObservedRoll();
        raid.crates.drop(POST.add(2, 0, 0), roll);
        guards.operators(POST);
        for (int now = 0; now < 76; now++) guards.tick(now);
        var wall = POST.add(1, 0, 0).asBlockVec();
        raid.blocks.cover(wall, true);
        raid.blocks.cover(wall.add(0, 1, 0), true);
        for (int now = 76; now < 108; now++) guards.tick(now);
        raid.blocks.cover(wall, false);
        raid.blocks.cover(wall.add(0, 1, 0), false);
        for (int now = 108; now < 188; now++) guards.tick(now);
        assertFalse(roll.generated);
        for (int now = 188; now < 230; now++) guards.tick(now);
        assertTrue(roll.generated);
        guards.close();
    }

    @Test void aDistantSearcherWithNoSafeNeighbourWaitsForSpaceWithoutRolling() {
        corridor();
        var guards = rivals();
        var roll = new ObservedRoll();
        raid.player.move(POST.add(100, 0, 0));
        raid.crates.drop(POST, roll);
        guards.operators(POST);
        for (int now = 0; now < 76; now++) guards.tick(now);
        for (int x = -1; x <= 1; x++) raid.blocks.cover(POST.add(x, 1, 0).asBlockVec(), true);
        for (int now = 76; now < 136; now++) guards.tick(now);
        assertFalse(roll.generated);
        raid.blocks.cover(POST.add(0, 1, 0).asBlockVec(), false);
        for (int now = 136; now < 216; now++) guards.tick(now);
        assertFalse(roll.generated);
        for (int now = 216; now <= 228; now++) guards.tick(now);
        assertTrue(roll.generated);
        assertTrue(operators().isEmpty());
        assertEquals(1, world.getChunks().size());
        guards.close();
    }

    @Test void distantLeaderSearchesOnceAndKeepsActualLootAcrossTwoActivations() {
        floor(false);
        var guards = rivals();
        var crate = raid.crates.drop(POST, new Random(19));
        var expected = new LootCatalog().roll("airdrop", raid.tier, 1, new Random(19));
        assertTrue(expected.size() > 3);
        var catalog = new LootCatalog();
        var ranked = new ArrayList<>(expected);
        ranked.sort(java.util.Comparator.comparingLong(catalog::gearValue).reversed());
        raid.player.move(POST.add(100, 0, 0));
        guards.operators(POST);
        for (int now = 0; now < 80; now++) guards.tick(now);
        assertTrue(operators().isEmpty());
        assertTrue(raid.drops.isEmpty());
        for (int now = 80; now < 200; now++) guards.tick(now);
        assertTrue(operators().isEmpty());
        assertTrue(raid.drops.isEmpty());
        raid.player.move(POST.add(7, 0, 0));
        for (int now = 200; now < 210; now++) guards.tick(now);
        var old = operators();
        assertEquals(3, old.size());
        raid.player.move(POST.add(100, 0, 0));
        guards.tick(220);
        assertTrue(operators().isEmpty());
        assertTrue(raid.drops.isEmpty());
        raid.player.move(POST.add(7, 0, 0));
        for (int now = 230; now < 240; now++) guards.tick(now);
        assertFalse(guards.hit(raid.player, old.getFirst(), 200));
        for (var body : operators()) {
            assertTrue(guards.hit(raid.player, body, 200));
            assertFalse(guards.hit(raid.player, body, 200));
        }
        assertEquals(3, raid.defeated);
        assertEquals(List.of(0, 0, 3), raid.drops.stream().map(List::size).sorted().toList());
        var collected = new ArrayList<>(raid.drops.stream().flatMap(List::stream).toList());
        assertEquals(ranked.subList(0, 3).stream().map(i -> i.id).toList(), collected.stream().map(i -> i.id).toList());
        while (crate.available(world)) collected.addAll(crate.collect(world, POST));
        assertEquals(expected.stream().map(i -> i.id + "/" + i.amount).sorted().toList(),
                collected.stream().map(i -> i.id + "/" + i.amount).sorted().toList());
        assertEquals(1, world.getChunks().size());
        guards.close();
        assertEquals(3, raid.drops.size());
    }

    @Test void interruptedLeaderCannotTakeAnythingAndFollowersContinueAlone() {
        floor(false);
        var guards = rivals();
        var drop = raid.crates.drop(POST, new Random(27));
        guards.operators(POST);
        for (int now = 0; now < 80; now++) guards.tick(now);
        assertTrue(guards.hit(raid.player, operators().getFirst(), 200));
        assertTrue(raid.drops.getFirst().isEmpty());
        for (int now = 80; now <= 215; now++) guards.tick(now);
        for (var body : operators()) assertTrue(guards.hit(raid.player, body, 200));
        assertTrue(raid.drops.get(1).size() + raid.drops.get(2).size() > 3);
        var expected = new LootCatalog().roll("airdrop", raid.tier, 1, new Random(27));
        int remaining = drop.collect(world, POST).size();
        assertEquals(expected.size(), remaining + raid.drops.stream().mapToInt(List::size).sum());
        assertFalse(drop.available(world));
        guards.close();
    }

    @Test void beingHitRestartsTheFullSearchAfterTheChaseWindow() {
        floor(true); // Break sight before insertion grace expires at tick 240.
        var guards = rivals();
        var rolls = new java.util.concurrent.atomic.AtomicInteger();
        raid.crates.drop(POST, new Random(31) {
            @Override public int nextInt(int bound) { rolls.incrementAndGet(); return super.nextInt(bound); }
        });
        guards.operators(POST);
        for (int now = 0; now <= 76; now++) guards.tick(now);
        var leader = operators().getFirst();
        assertTrue(guards.hit(raid.player, leader, 1));
        assertEquals(1, raid.contacts);
        for (int now = 77; now < 76 + 120 + 80; now++) guards.tick(now);
        assertEquals(0, rolls.get());
        guards.tick(276);
        assertTrue(rolls.get() > 0);
        assertTrue(guards.hit(raid.player, leader, 200));
        assertEquals(3, raid.drops.getFirst().size());
        guards.close();
    }

    @Test void anUnreachableGoalHasAFixedPlanningBudgetAndNoPartialPath() {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var path = RivalPath.find(POST, POST.add(90, 0, 0), (from, to) -> true, pos -> {
            attempts.incrementAndGet();
            return false;
        });
        assertTrue(path.isEmpty());
        assertEquals(256, attempts.get());
    }

    @Test void routeSkipsBodiesAndUnreachableCratesThenDetoursWithoutLoadingTerrain() {
        floor(true);
        var guards = rivals();
        raid.crates.leave(POST, "遗留物资", List.of(new ItemRecord("gold_crown", 1)));
        var behindWall = raid.crates.drop(POST.add(4, 0, 0), new Random(1));
        var reachable = raid.crates.drop(POST.add(0, 0, 9), new Random(2));
        assertSame(behindWall, raid.crates.nearest(world, POST, Set.of()));
        assertSame(reachable, raid.crates.nearest(world, POST, Set.of(behindWall)));
        assertNull(raid.crates.nearest(world, POST.add(0, 96, 0), Set.of()));
        world.setBlock(4, 65, 8, Block.STONE);
        world.setBlock(4, 66, 8, Block.STONE);
        guards.operators(POST);
        for (int now = 0; now < 235; now++) guards.tick(now);
        var group = operators();
        assertEquals(3, group.size());
        var leader = group.getFirst();
        assertTrue(leader.getPosition().distance(reachable.position()) <= 2.8, leader.getPosition().toString());
        for (var body : group) assertTrue(body.getPosition().distance(leader.getPosition()) <= 3);
        assertTrue(guards.hit(raid.player, leader, 200));
        assertEquals(3, raid.drops.getFirst().size());
        assertEquals(1, world.getChunks().size());
        assertEquals(3, behindWall.collect(world, behindWall.position()).size());
        guards.close();
        guards.tick(500);
        assertEquals(1, raid.drops.size());
    }

    @Test void dropsCannotBeCollectedAcrossInstancesOrAtAStaleLandingPoint() {
        floor(false);
        var guards = rivals();
        var other = MinecraftServer.getInstanceManager().createInstanceContainer();
        try {
            var drop = raid.crates.drop(POST, new Random(9));
            assertNull(raid.crates.nearest(other, POST, Set.of()));
            assertTrue(drop.collect(other, POST).isEmpty());
            drop.relocate(POST.add(6, 0, 0), List.of());
            assertTrue(drop.collect(world, POST).isEmpty());
            assertEquals(3, drop.collect(world, drop.position()).size());
            drop.relocate(null, List.of());
            assertNull(raid.crates.nearest(world, POST, Set.of()));
            assertTrue(drop.collect(world, drop.position()).isEmpty());
        } finally {
            guards.close();
            MinecraftServer.getInstanceManager().unregisterInstance(other);
        }
    }

    private Entity onlyGuard() {
        assertEquals(1, world.getEntities().size());
        return world.getEntities().iterator().next();
    }

    @Test void holdingForwardAtAWallIsSilentButAnActualStrideTurnsTheLookout() {
        floor(true);
        raid.blocks = new RaidBlocks(world, Map.of(), Set.of());
        var guards = group(1);
        try (var movement = new Locomotion(raid, null, p -> false)) {
            guards.hearing(movement::heardAt);
            var runner = raid.player;
            var wall = new Pos(8.3, 65, 5.5, 90, 0);
            runner.move(wall);
            runner.inputs().refresh(true, false, false, false, false, false, true);
            runner.setSprinting(true);
            movement.tick(0);
            guards.tick(0);
            var lookout = onlyGuard();
            var facing = lookout.getPosition();
            var ear = POST.add(0, lookout.getEyeHeight(), 0);
            for (int tick = 1; tick <= 300; tick++) {
                movement.tick(tick);
                guards.tick(tick);
            }
            assertFalse(movement.heardAt(runner, ear));
            assertEquals(facing, lookout.getPosition());
            runner.setSprinting(false);
            runner.inputs().refresh(false, false, false, false, false, false, false);
            runner.move(wall.add(0, 0, 1));
            movement.tick(301);
            assertFalse(movement.heardAt(runner, ear));
            runner.move(wall.add(0, 0, 2));
            movement.tick(302);
            assertTrue(movement.heardAt(runner, ear));
            movement.tick(304);
            guards.tick(304);
            assertNotEquals(facing, lookout.getPosition());
            assertEquals(0, raid.hits);
            movement.tick(306);
            assertFalse(movement.heardAt(runner, ear));
            runner.setSneaking(true);
            runner.move(wall);
            movement.tick(307);
            assertFalse(movement.heardAt(runner, ear));
            runner.setSneaking(false);
            runner.move(wall.add(0, 0, 2));
            movement.tick(308);
            assertTrue(movement.heardAt(runner, ear));
            movement.disconnect(runner.getUuid());
            assertFalse(movement.heardAt(runner, ear));
        } finally { guards.close(); }
    }

    @Test void reinforcementKeepsItsDetourThenResumesApproachingTheDestination() {
        floor(true); // The far wall keeps the visitor out of sight during movement.
        world.setBlock(3, 65, 5, Block.STONE);
        world.setBlock(3, 66, 5, Block.STONE);
        var from = new Pos(1.5, 65, 5.5);
        var destination = new Pos(6.5, 65, 5.5);
        var layout = new GuardLayout(List.of(), List.of(), List.of(), 0, 0, 0, 15, 15);
        var guards = new Guards(raid, layout, new Random(4) {
            @Override public double nextDouble(double bound) { return Math.PI / 2; }
        });
        guards.reinforce(from, destination, 1, "guard");
        boolean sidestepped = false;
        for (int now = 0; now <= 500; now++) {
            guards.tick(now);
            var pos = onlyGuard().getPosition();
            assertTrue(world.getBlock(pos).isAir());
            if (pos.z() > from.z() + 1) sidestepped = true;
            if (pos.distanceSquared(destination) < 4) {
                assertTrue(sidestepped);
                guards.close();
                return;
            }
        }
        fail("Reinforcement did not pass the obstacle: " + onlyGuard().getPosition());
    }

    @Test void noTemplateOrUnloadedChunkDoesNotCreateEntitiesOrRequestTerrain() {
        var practice = new Guards(raid, Path.of("no-export"));
        practice.tick(300);
        assertTrue(world.getEntities().isEmpty());
        var squad = group(2);
        squad.tick(400);
        assertTrue(world.getEntities().isEmpty());
        assertTrue(world.getChunks().isEmpty());
        squad.close();
    }

    @Test void activationRetainsHealthAndCreditsExactlyOneKill() {
        floor(false);
        var guards = group(1);
        guards.tick(1);
        Entity body = onlyGuard();
        assertTrue(guards.owns(body));
        assertFalse(guards.hit(raid.player, body, Double.NaN));
        assertFalse(guards.hit(raid.player, body, -1));
        assertTrue(guards.hit(raid.player, body, 60));
        raid.player.move(POST.add(200, 0, 0));
        guards.tick(10);
        assertTrue(body.isRemoved());
        raid.player.move(POST.add(7, 0, 0));
        guards.tick(20);
        Entity next = onlyGuard();
        assertNotSame(body, next);
        assertFalse(guards.hit(raid.player, body, 20));
        assertTrue(guards.hit(raid.player, next, 20));
        assertFalse(guards.hit(raid.player, next, 20));
        assertEquals(1, raid.defeated);
        guards.tick(400);
        assertTrue(world.getEntities().isEmpty());
        guards.close();
    }

    @Test void onlyActivePlayersTakeVirtualDamageAfterGraceAndReaction() {
        floor(false);
        var guards = group(1);
        for (int tick = 0; tick < 268; tick++) guards.tick(tick);
        assertEquals(0, raid.hits);
        for (int tick = 268; tick < 500; tick++) guards.tick(tick);
        assertTrue(raid.hits > 0);
        int hits = raid.hits;
        raid.downed = true;
        assertFalse(guards.hit(raid.player, onlyGuard(), 200));
        for (int tick = 500; tick < 750; tick++) guards.tick(tick);
        assertEquals(hits, raid.hits);
        raid.active = false;
        guards.tick(800);
        assertTrue(world.getEntities().isEmpty());
        guards.close();
    }

    @Test void sprintingVanguardDelaysOnlyTheFirstReaction() {
        floor(false);
        raid.operator = Operator.VANGUARD;
        raid.player.setSprinting(true);
        var guards = group(1);
        for (int tick = 0; tick < 282; tick++) guards.tick(tick);
        assertEquals(0, raid.hits);
        for (int tick = 282; tick < 500; tick++) guards.tick(tick);
        assertTrue(raid.hits > 0);
        guards.close();
    }

    @Test void solidBlocksStopDamage() {
        floor(true);
        var guards = group(1);
        for (int tick = 0; tick < 600; tick++) guards.tick(tick);
        assertEquals(0, raid.hits);
        assertTrue(guards.owns(onlyGuard()));
        guards.close();
    }

    @Test void perTickAndResidentLimitsAndCloseAreIndependentOfPlayerCount() {
        floor(false);
        var guards = group(40);
        guards.tick(0);
        guards.tick(0);
        assertEquals(Guards.SPAWNS_PER_TICK, world.getEntities().size());
        for (int tick = 1; tick < 100; tick++) guards.tick(tick);
        assertEquals(Guards.MAX_ACTIVE, world.getEntities().size());
        guards.close();
        guards.close();
        guards.tick(200);
        assertTrue(world.getEntities().isEmpty());
    }

    @Test void birthAreaIsSafeUntilThePlayerMovesAway() {
        floor(false);
        Pos spawn = raid.player.getPosition();
        var post = new GuardLayout.Post(POST, "sniper", 1, 4);
        var layout = new GuardLayout(List.of(post), List.of(), List.of(spawn), 0, 0, 0, 15, 15);
        var guards = new Guards(raid, layout, new Random(4));
        for (int tick = 0; tick < 600; tick++) guards.tick(tick);
        assertEquals(0, raid.hits);
        raid.player.move(POST.add(-3, 0, 0));
        for (int tick = 600; tick < 900; tick++) guards.tick(tick);
        assertTrue(raid.hits > 0);
        int before = raid.hits;
        raid.player.move(spawn);
        for (int tick = 900; tick < 1200; tick++) guards.tick(tick);
        assertTrue(raid.hits > before);
        guards.close();
    }

    @Test void bossAndEscortsRespectDifficultyChanceAndWakeTime() {
        floor(false);
        world.loadChunk(1, 0).join();
        raid.player.move(POST.add(20, 0, 0));
        var layout = new GuardLayout(List.of(), List.of(
                new GuardLayout.Boss(POST, "试验场教官", 2, 1, 600),
                new GuardLayout.Boss(POST, "不出现", 2, 0, 0)), List.of(), 0, 0, 0, 31, 15);
        raid.tier = "NORMAL";
        var normal = new Guards(raid, layout, new Random(4));
        normal.tick(0);
        assertTrue(world.getEntities().isEmpty());
        normal.close();
        raid.tier = "SECRET";
        var secret = new Guards(raid, layout, new Random(4));
        for (int i = 0; i < 600; i++) secret.tick(i);
        assertEquals(3, world.getEntities().size());
        assertEquals(1, world.getEntities().stream().filter(Entity::isCustomNameVisible).count());
        assertEquals(0, raid.hits);
        for (int i = 600; i < 800; i++) secret.tick(i);
        assertTrue(raid.hits > 0);
        secret.close();
    }

    @Test void distantVisitorsOnlyAppearAfterDelayAndApproach() {
        floor(false);
        raid.player.move(POST.add(70, 0, 0));
        var layout = new GuardLayout(List.of(), List.of(), List.of(POST), 0, 0, 0, 100, 15);
        var guards = new Guards(raid, layout, new Random(4) {
            @Override public double nextDouble() { return 0.1; }
        });
        guards.tick(0);
        guards.tick(1199);
        assertTrue(world.getEntities().isEmpty());
        guards.tick(1200);
        assertTrue(world.getEntities().isEmpty());
        raid.player.move(POST.add(7, 0, 0));
        for (int i = 1201; i < 1220; i++) guards.tick(i);
        assertEquals(3, world.getEntities().size());
        for (var npc : world.getEntities()) assertEquals(EntityType.DROWNED, npc.getEntityType());
        guards.close();
    }

    @Test void exportedPostsHaveRoomOnTheirOwnFloor() {
        assumeTrue(Files.isDirectory(CONTENT));
        var worlds = new Worlds(CONTENT);
        for (String id : List.of("proving", "rustport", "chiyuan")) {
            var layout = worlds.guards(id);
            assertEquals(GuardLayout.load(CONTENT, id), layout);
            var session = new Session(worlds.open(id));
            try {
                for (var post : layout.posts()) {
                    var isolated = new GuardLayout(List.of(post), List.of(), List.of(), layout.gear(),
                            layout.minX(), layout.minZ(), layout.maxX(), layout.maxZ());
                    var guards = new Guards(session, isolated, new Random(3));
                    session.player.move(post.pos().add(6, 0, 0));
                    for (int x : new int[]{-2, 2}) for (int z : new int[]{-2, 2}) {
                        session.world.loadChunk(post.pos().add(x, 0, z)).join();
                    }
                    int before = session.world.getChunks().size();
                    for (int i = 0; i < 20; i++) guards.tick(i);
                    assertEquals(post.count(), session.world.getEntities().size(), id + " " + post);
                    assertEquals(before, session.world.getChunks().size());
                    for (Entity npc : session.world.getEntities()) {
                        assertEquals(post.pos().blockY(), npc.getPosition().blockY());
                        assertTrue(session.world.getChunkAt(npc.getPosition()).isReadOnly());
                    }
                    guards.close();
                }
            } finally {
                worlds.close(session.world);
            }
        }
    }

    @Test void exportedPostCountsAndRaidIsolation() {
        assumeTrue(Files.isDirectory(CONTENT));
        int[] expected = {9, 32, 47};
        int index = 0;
        for (String id : List.of("proving", "rustport", "chiyuan")) {
            var layout = GuardLayout.load(CONTENT, id);
            assertEquals(expected[index++], layout.posts().stream().mapToInt(GuardLayout.Post::count).sum());
        }
        var worlds = new Worlds(CONTENT);
        var a = new Session(worlds.open("proving"));
        var b = new Session(worlds.open("proving"));
        var first = new Guards(a, worlds.guards(a.map()));
        var second = new Guards(b, worlds.guards(b.map()));
        try {
            a.player.move(new Pos(47.5, 65, 21.5));
            b.player.move(a.player.getPosition());
            for (var post : worlds.guards("proving").posts()) a.world.loadChunk(post.pos()).join();
            for (int i = 0; i < 60; i++) {
                first.tick(i);
                second.tick(i);
            }
            var npc = a.world.getEntities().stream().filter(Entity::isCustomNameVisible).findFirst().orElseThrow();
            assertEquals(EntityType.HUSK, npc.getEntityType());
            assertFalse(second.owns(npc));
            assertFalse(second.hit(b.player, npc, 400));
            assertFalse(first.hit(b.player, npc, 400));
            assertTrue(first.hit(a.player, npc, 379));
            assertTrue(first.hit(a.player, npc, 1));
            assertEquals(1, a.defeated);
            first.close();
            assertTrue(a.world.getEntities().isEmpty());
            assertFalse(b.world.getEntities().isEmpty());
        } finally {
            first.close();
            second.close();
            worlds.close(a.world);
            worlds.close(b.world);
        }
    }
}
