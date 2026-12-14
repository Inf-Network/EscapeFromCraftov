package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardLayout;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.Guards;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.CrateMenu;
import net.infnetwork.snowball.craftov.minestom.loot.Crates;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.RaidEvents.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

final class RaidEventsTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @Test void plansRespectAvailableFeaturesAndDeadlines() {
        for (int seed = 0; seed < 100; seed++) {
            var plan = RaidEvents.schedule(50, 10050, 2, true, true, new Random(seed));
            assertEquals(2, plan.size());
            assertNotEquals(plan.getFirst().kind(), plan.getLast().kind());
            assertTrue(plan.getFirst().at() >= 2050 && plan.getFirst().at() < 4550);
            assertTrue(plan.getLast().at() >= 4800 && plan.getLast().at() < 7300);
        }
        var plain = RaidEvents.schedule(0, 5000, 9, false, false, new Random(0));
        assertEquals(4, plain.size());
        assertTrue(plain.stream().noneMatch(e -> e.kind() == BLACKOUT || e.kind() == BOSS_PATROL));
        assertTrue(RaidEvents.schedule(0, 5000, 0, true, true, new Random(0)).isEmpty());
        assertEquals("你东北方向 14 米处", RaidEvents.bearing(Pos.ZERO, new Pos(10, 0, -10)));
    }

    private static final class Avatar extends Player {
        Avatar(Instance world) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), "MapVisitor"));
            instance = world;
            setPositionInternal(new Pos(0, 65, 0), 0);
        }
        void lookUp() { setPositionInternal(new Pos(.5, 65, .5, 0, -90), 0); }
    }

    private static final class Session implements RaidAccess, AutoCloseable {
        final Instance world = MinecraftServer.getInstanceManager().createInstanceContainer();
        final LootCatalog catalog = new LootCatalog();
        final Avatar visitor;
        final RaidBlocks blocks = new RaidBlocks(world, Map.of(), Set.of());
        final Guards guards;
        final RaidExits exits;
        final RaidEvents events;
        final ExitLayout.Lever lever = new ExitLayout.Lever("grid", "电闸", new BlockVec(3, 66, 3));
        int hits;

        Session() { this(new Random(33)); }

        Session(Random random) {
            world.setGenerator(region -> region.modifier().fillHeight(64, 65, Block.STONE));
            for (int x = -2; x <= 1; x++) for (int z = -2; z <= 1; z++) world.loadChunk(x, z).join();
            visitor = new Avatar(world);
            var normal = new ExitLayout.Exit("main", "常驻", new Pos(6, 65, 6), 3, ExitLayout.Type.ALWAYS, 5, 0, 0, 0, "", 0, 1);
            var grid = new ExitLayout.Exit("grid", "电闸", new Pos(9, 65, 9), 3, ExitLayout.Type.SWITCH, 5, 0, 0, 0, "grid", 0, 1);
            exits = new RaidExits(new ExitLayout(List.of(normal, grid), Map.of(lever.block(), lever)), 0, new Random(0));
            var layout = GuardLayout.parse(Map.of("bounds", Map.of("min-x", -30, "min-z", -30, "max-x", 30, "max-z", 30),
                    "spawns", List.of(Map.of("x", 10, "y", 65, "z", 10)),
                    "bosses", List.of(Map.of("x", 4, "y", 65, "z", 4, "chance", 1, "guards", 2))));
            guards = new Guards(this, layout);
            var crates = new Crates(world, List.of(), tier(), catalog, new CrateMenu(catalog), id -> fail());
            events = new RaidEvents(this, layout, guards, exits, crates, 0, 50000, random);
        }

        @Override public Instance world() { return world; }
        @Override public RaidBlocks blocks() { return blocks; }
        @Override public String map() { return "proving"; }
        @Override public String tier() { return "SECRET"; }
        @Override public Collection<Player> players() { return List.of(visitor); }
        @Override public boolean active(Player p) { return p == visitor; }
        @Override public boolean downed(UUID id) { return false; }
        @Override public boolean allies(UUID a, UUID b) { return false; }
        @Override public Cargo inventory(UUID id) { return null; }
        @Override public LootCatalog catalog() { return catalog; }
        @Override public void sync(Player p) { fail(); }
        @Override public void cast(Player user, double points, double range) { fail(); }
        @Override public void eliminated(UUID id, UUID source, String cause) { fail(); }
        @Override public void hit(Player victim, UUID source, double points, String cause) {
            if (cause.equals("区域事件")) hits++;
        }
        @Override public void defeated(Player user, Entity npc) { fail(); }
        long count(EntityType type) { return world.getEntities().stream().filter(e -> e.getEntityType() == type).count(); }
        @Override public void close() {
            events.close();
            guards.close();
            for (Entity e : List.copyOf(world.getEntities())) e.remove();
            MinecraftServer.getInstanceManager().unregisterInstance(world);
        }
    }

    @Test void onlyNewDeparturesAreBlocked() {
        try (var session = new Session()) {
            var exits = session.exits;
            assertTrue(exits.pull(session.lever, 10, 5));
            assertTrue(session.events.fire(BLACKOUT, 15));
            assertEquals(110L, exits.departure(session.lever));
            assertEquals(RaidExits.State.OPEN, exits.state(exits.gates.get(1), 110));
            exits.endTick(110);
            assertFalse(exits.pull(session.lever, 111, 5));
            assertEquals(1, exits.outage(3614));
            assertTrue(exits.pull(session.lever, 3615, 5));
        }
    }

    @Test void dropsAndImpactsRespectTheClockAndClose() {
        try (var s = new Session()) {
            assertTrue(s.events.fire(SUPPLY_DROP, 0));
            assertTrue(s.events.fire(BARRAGE, 0));
            for (long t = 0; t < 400; t += 5) s.events.tick(t);
            assertEquals(0, s.hits);
            assertEquals(0, s.count(EntityType.INTERACTION));
            s.events.tick(400);
            s.events.tick(400);
            assertEquals(1, s.count(EntityType.INTERACTION));
            for (long t = 405; t < 1700; t += 5) s.events.tick(t);
            assertTrue(s.hits > 0);
            assertTrue(s.events.fire(SUPPLY_DROP, 1800));
            s.events.close();
            s.events.tick(2200);
            assertEquals(1, s.count(EntityType.INTERACTION));
            assertFalse(s.events.fire(DRONE, 2300));
        }
    }

    private Session centeredDrop() {
        return new Session(new Random(33) {
            @Override public double nextDouble(double origin, double bound) { return (origin + bound) / 2; }
        });
    }

    @Test void dropsUseTheRaidFloorWhenGlassBreaksBeforeOrAfterTheWarning() {
        for (boolean beforeWarning : List.of(true, false)) {
            try (var s = centeredDrop()) {
                var roof = new BlockVec(0, 68, 0);
                s.world.setBlock(roof, Block.GLASS);
                s.visitor.lookUp();
                if (beforeWarning) assertTrue(s.blocks.breakFirst(s.visitor, 5));
                assertTrue(s.events.fire(SUPPLY_DROP, 0));
                s.events.tick(395);
                if (!beforeWarning) assertTrue(s.blocks.breakFirst(s.visitor, 5));
                assertTrue(s.world.getBlock(roof).compare(Block.GLASS));
                assertTrue(s.blocks.getBlock(roof).isAir());
                s.events.tick(400);
                s.events.tick(405);
                assertEquals(1, s.count(EntityType.INTERACTION));
                var crate = s.world.getEntities().stream().filter(e -> e.getEntityType() == EntityType.INTERACTION)
                        .findFirst().orElseThrow().getPosition();
                assertEquals(new Pos(.5, 65, .5), crate);
                assertTrue(s.blocks.getBlock(crate.sub(0, 1, 0)).isSolid());
            }
        }
    }

    @Test void noCrateOrFalseLandingWhenTheLastSupportBreaks() {
        try (var s = centeredDrop()) {
            s.world.setBlock(0, 64, 0, Block.AIR);
            s.world.setBlock(0, 68, 0, Block.GLASS);
            s.visitor.lookUp();
            assertTrue(s.events.fire(SUPPLY_DROP, 0));
            assertTrue(s.blocks.breakFirst(s.visitor, 5));
            s.events.tick(400);
            assertEquals(0, s.count(EntityType.INTERACTION));
            assertEquals(0, s.count(EntityType.ITEM_DISPLAY));
            // The next warning must skip the same unsupported central column immediately.
            assertTrue(s.events.fire(SUPPLY_DROP, 405));
            s.events.tick(805);
            assertEquals(1, s.count(EntityType.INTERACTION));
            var next = s.world.getEntities().stream().filter(e -> e.getEntityType() == EntityType.INTERACTION)
                    .findFirst().orElseThrow().getPosition();
            assertFalse(next.blockX() == 0 && next.blockZ() == 0);
            assertTrue(s.blocks.getBlock(next.sub(0, 1, 0)).isSolid());
        }
    }

    @Test void eventResidentsAndScoutAreOwnedByOneMap() {
        try (var s = new Session(); var other = new Session()) {
            assertTrue(s.events.fire(BOSS_PATROL, 0));
            assertTrue(s.events.fire(REINFORCEMENTS, 0));
            assertTrue(s.events.fire(DRONE, 0));
            assertFalse(s.events.fire(DRONE, 1));
            for (int t = 1; t < 30; t++) s.guards.tick(t);
            assertEquals(1, s.count(EntityType.BEE));
            assertTrue(s.count(EntityType.HUSK) >= 4);
            assertEquals(0, other.world.getEntities().size());
            var scout = s.world.getEntities().stream().filter(e -> e.getEntityType() == EntityType.BEE).findFirst().orElseThrow();
            assertFalse(other.guards.owns(scout));
            assertTrue(s.guards.hit(s.visitor, scout, 24));
            assertEquals(0, s.count(EntityType.ITEM_DISPLAY));
            s.guards.close();
            assertTrue(s.world.getEntities().isEmpty());
        }
    }
}
