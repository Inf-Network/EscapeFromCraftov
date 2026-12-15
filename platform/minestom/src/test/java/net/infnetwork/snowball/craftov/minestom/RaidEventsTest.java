package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardLayout;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.Guards;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.CrateMenu;
import net.infnetwork.snowball.craftov.minestom.loot.Crates;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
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
    private static CrateMenu menu;

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        menu = new CrateMenu(new LootCatalog());
        menu.install();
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
            getPlayerConnection().setPlayer(this);
            getPlayerConnection().setClientState(ConnectionState.PLAY);
            getPlayerConnection().setServerState(ConnectionState.PLAY);
            setPositionInternal(new Pos(0, 65, 0), 0);
        }
        void clickFirst() {
            var packet = new ClientClickWindowPacket(getOpenInventory().getWindowId(), 0, (short) 0, (byte) 0,
                    ClientClickWindowPacket.ClickType.PICKUP, Map.of(), ItemStack.Hash.AIR);
            MinecraftServer.getPacketListenerManager().processClientPacket(packet, getPlayerConnection());
        }
        void move(Pos pos) { setPositionInternal(pos, 0); }
        void lookUp() { setPositionInternal(new Pos(.5, 65, .5, 0, -90), 0); }
    }

    private static final class Session implements RaidAccess, AutoCloseable {
        final Instance world;
        final LootCatalog catalog = new LootCatalog();
        final Avatar visitor;
        final RaidBlocks blocks;
        final Guards guards;
        final RaidExits exits;
        final RaidEvents events;
        final Crates crates;
        final Cargo bag = new Cargo(catalog, new Profile(), true);
        int searches, takes;
        final ExitLayout.Lever lever = new ExitLayout.Lever("grid", "电闸", new BlockVec(3, 66, 3));
        int hits, offlineHits;
        boolean disconnected;

        Session() { this(new Random(33)); }

        Session(Random random) { this(random, MinecraftServer.getInstanceManager().createInstanceContainer()); }

        Session(Random random, Instance world) {
            this.world = world;
            if (world instanceof InstanceContainer) {
                world.setGenerator(region -> region.modifier().fillHeight(64, 65, Block.STONE));
                for (int x = -2; x <= 1; x++) for (int z = -2; z <= 1; z++) world.loadChunk(x, z).join();
            }
            blocks = new RaidBlocks(world, Map.of(), Set.of());
            visitor = new Avatar(world);
            var normal = new ExitLayout.Exit("main", "常驻", new Pos(6, 65, 6), 3, ExitLayout.Type.ALWAYS, 5, 0, 0, 0, "", 0, 1);
            var grid = new ExitLayout.Exit("grid", "电闸", new Pos(9, 65, 9), 3, ExitLayout.Type.SWITCH, 5, 0, 0, 0, "grid", 0, 1);
            exits = new RaidExits(new ExitLayout(List.of(normal, grid), Map.of(lever.block(), lever)), 0, new Random(0));
            var layout = GuardLayout.parse(Map.of("bounds", Map.of("min-x", -30, "min-z", -30, "max-x", 30, "max-z", 30),
                    "spawns", List.of(Map.of("x", 10, "y", 65, "z", 10)),
                    "bosses", List.of(Map.of("x", 4, "y", 65, "z", 4, "chance", 1, "guards", 2))));
            guards = new Guards(this, layout);
            crates = new Crates(world, List.of(), tier(), catalog, menu, id -> searches++);
            events = new RaidEvents(this, layout, guards, exits, crates, 0, 50000, random);
        }

        void search(Entity hit) {
            crates.search(visitor, hit, bag, null, null, () -> blocks.reachable(
                    visitor.getPosition().add(0, visitor.getEyeHeight(), 0),
                    hit.getPosition().add(0, hit.getBoundingBox().height() / 2, 0)), () -> takes++);
        }

        @Override public Instance world() { return world; }
        @Override public RaidBlocks blocks() { return blocks; }
        @Override public String map() { return "proving"; }
        @Override public String tier() { return "SECRET"; }
        @Override public Collection<Player> players() { return disconnected ? List.of() : List.of(visitor); }
        @Override public boolean active(Player p) { return !disconnected && p == visitor; }
        @Override public void detachedAreaHit(Entity target, double points) {
            assertEquals(visitor.getUuid(), DisconnectAvatar.owner(target));
            assertEquals(85, points);
            offlineHits++;
        }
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
            menu.close(visitor);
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

    @Test void queuedImpactFindsTheModelThatReplacedTheLastPlayerDuringTheDelay() {
        try (var s = new Session(new Random(33) {
            @Override public double nextDouble(double bound) { return 0; }
            @Override public double nextDouble(double origin, double bound) { return origin; }
        })) {
            assertTrue(s.events.fire(BARRAGE, 0));
            s.events.tick(400);
            s.visitor.move(new Pos(10.5, 65, .5));
            var avatar = new DisconnectAvatar();
            avatar.detach(s.visitor, "测试");
            s.disconnected = true;
            avatar.show(s.world, s.visitor.getPosition());
            s.events.tick(420);
            assertEquals(0, s.offlineHits);
            s.events.tick(425);
            assertEquals(1, s.offlineHits);
            assertEquals(0, s.hits);
            avatar.clear();
            s.events.tick(450);
            assertEquals(1, s.offlineHits);
        }
    }

    private static Random centered() {
        return new Random(33) {
            @Override public double nextDouble(double origin, double bound) { return (origin + bound) / 2; }
        };
    }

    private Session centeredDrop() { return new Session(centered()); }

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

    private static Entity only(Session s, EntityType type) {
        assertEquals(1, s.count(type));
        return s.world.getEntities().stream().filter(e -> e.getEntityType() == type).findFirst().orElseThrow();
    }

    @Test void landedDropFollowsSuccessiveSupportsEvenAfterSmokeStops() {
        try (var s = centeredDrop()) {
            s.world.setBlock(0, 66, 0, Block.GLASS);
            s.world.setBlock(0, 69, 0, Block.GLASS);
            assertTrue(s.events.fire(SUPPLY_DROP, 0));
            s.events.tick(400);
            Entity hit = only(s, EntityType.INTERACTION);
            Entity model = only(s, EntityType.ITEM_DISPLAY);
            assertEquals(70, hit.getPosition().blockY());
            s.visitor.move(new Pos(.5, 66.5, .5, 0, -90));
            assertTrue(s.blocks.breakFirst(s.visitor, 5));
            s.events.tick(405);
            assertEquals(new Pos(.5, 67, .5), hit.getPosition());
            assertEquals(hit.getPosition().add(0, .5, 0), model.getPosition());
            s.events.tick(1600);
            s.visitor.move(new Pos(.5, 67, .5, 0, 90));
            assertTrue(s.blocks.breakFirst(s.visitor, 5));
            s.events.tick(1605);
            assertSame(hit, only(s, EntityType.INTERACTION));
            assertSame(model, only(s, EntityType.ITEM_DISPLAY));
            assertEquals(new Pos(.5, 65, .5), hit.getPosition());
            assertEquals(hit.getPosition().add(0, .5, 0), model.getPosition());
            assertEquals(Block.GLASS, s.world.getBlock(0, 69, 0));
            assertEquals(Block.GLASS, s.world.getBlock(0, 66, 0));
        }
    }

    private static void breakBelow(Session s, int y) {
        var breaker = new Avatar(s.world);
        breaker.move(new Pos(.5, y + 1, .5, 0, 90));
        assertTrue(s.blocks.breakFirst(breaker, 5));
    }

    @Test void fallKeepsNearbySearchAndLootButInvalidatesOutOfReachClicks() {
        try (var s = centeredDrop()) {
            for (int y : List.of(67, 68, 69)) s.world.setBlock(0, y, 0, Block.GLASS);
            assertTrue(s.events.fire(SUPPLY_DROP, 0));
            s.events.tick(400);
            var hit = only(s, EntityType.INTERACTION);
            s.visitor.move(hit.getPosition());
            s.search(hit);
            var scanning = s.visitor.getOpenInventory();
            assertNotNull(scanning);
            assertEquals("craftov:ui/search_active", scanning.getItemStack(0).get(DataComponents.ITEM_MODEL));
            s.crates.tick(401);
            assertSame(scanning, s.visitor.getOpenInventory());
            assertEquals(0, s.searches);
            assertEquals(0, s.takes);
            breakBelow(s, 69);
            assertSame(scanning, s.visitor.getOpenInventory());
            for (int i = 402; i <= 1200; i++) s.crates.tick(i);
            assertEquals(1, s.searches);
            var open = s.visitor.getOpenInventory();
            assertNotNull(open);
            breakBelow(s, 68);
            assertSame(open, s.visitor.getOpenInventory());
            s.visitor.clickFirst();
            MinecraftServer.getSchedulerManager().processTick();
            assertEquals(1, s.takes);
            var remaining = s.visitor.getOpenInventory().getItemStacks();
            s.visitor.clickFirst();
            breakBelow(s, 67);
            assertNull(s.visitor.getOpenInventory());
            MinecraftServer.getSchedulerManager().processTick();
            assertEquals(1, s.takes);
            s.search(hit);
            assertNull(s.visitor.getOpenInventory());
            s.visitor.move(hit.getPosition());
            s.search(hit);
            assertArrayEquals(remaining, s.visitor.getOpenInventory().getItemStacks());
            assertEquals(1, s.searches);
        }
    }

    @Test void sharedTerrainKeepsSeparateBoxesAndCancelsOnlyOutOfRangeSearchers() {
        var manager = MinecraftServer.getInstanceManager();
        var base = manager.createInstanceContainer();
        base.loadChunk(0, 0).join();
        base.setBlock(0, 64, 0, Block.STONE);
        base.setBlock(0, 69, 0, Block.GLASS);
        try (var first = new Session(centered(), manager.createSharedInstance(base));
             var other = new Session(centered(), manager.createSharedInstance(base))) {
            for (var session : List.of(first, other)) {
                assertTrue(session.events.fire(SUPPLY_DROP, 0));
                session.events.tick(400);
                var hit = only(session, EntityType.INTERACTION);
                session.visitor.move(hit.getPosition());
                session.search(hit);
            }
            breakBelow(first, 69);
            var moved = only(first, EntityType.INTERACTION);
            assertEquals(65, moved.getPosition().blockY());
            assertEquals(70, only(other, EntityType.INTERACTION).getPosition().blockY());
            assertEquals(Block.GLASS, base.getBlock(0, 69, 0));
            // Re-entering range alone must not silently resume a cancelled search.
            first.visitor.move(moved.getPosition());
            for (int i = 401; i <= 1200; i++) {
                first.crates.tick(i);
                other.crates.tick(i);
            }
            assertEquals(0, first.searches);
            assertNull(first.visitor.getOpenInventory());
            assertEquals(1, other.searches);
            assertNotNull(other.visitor.getOpenInventory());
            first.search(moved);
            for (int i = 1201; i <= 2000; i++) first.crates.tick(i);
            assertEquals(1, first.searches);
        } finally {
            manager.unregisterInstance(base);
        }
    }

    @Test void aLaterDropDoesNotReplaceTheEarlierSupportSubscription() {
        try (var s = centeredDrop()) {
            s.world.setBlock(0, 69, 0, Block.GLASS);
            assertTrue(s.events.fire(SUPPLY_DROP, 0));
            s.events.tick(400);
            s.events.tick(1600);
            assertTrue(s.events.fire(SUPPLY_DROP, 1605));
            s.events.tick(2005);
            assertEquals(2, s.count(EntityType.INTERACTION));
            breakBelow(s, 69);
            s.events.tick(2010);
            assertEquals(2, s.count(EntityType.INTERACTION));
            for (Entity entity : s.world.getEntities()) {
                if (entity.getEntityType() == EntityType.INTERACTION) assertEquals(65, entity.getPosition().y());
                if (entity.getEntityType() == EntityType.ITEM_DISPLAY) assertEquals(65.5, entity.getPosition().y());
            }
        }
    }

    @Test void farSearchStopsAndAnUnsupportedDeliveryIsRetiredOnlyInItsRaid() {
        try (var s = centeredDrop(); var other = centeredDrop()) {
            for (var session : List.of(s, other)) {
                session.world.setBlock(0, 64, 0, Block.AIR);
                session.world.setBlock(0, 69, 0, Block.GLASS);
                assertTrue(session.events.fire(SUPPLY_DROP, 0));
                session.events.tick(400);
            }
            var hit = only(s, EntityType.INTERACTION);
            s.visitor.move(hit.getPosition());
            s.search(hit);
            breakBelow(s, 69);
            for (int i = 401; i <= 1200; i++) s.crates.tick(i);
            assertTrue(hit.isRemoved());
            assertNull(s.visitor.getOpenInventory());
            assertEquals(0, s.searches);
            assertEquals(0, s.count(EntityType.ITEM_DISPLAY));
            assertEquals(0, s.count(EntityType.INTERACTION));
            assertEquals(70, only(other, EntityType.INTERACTION).getPosition().blockY());
            assertEquals(70.5, only(other, EntityType.ITEM_DISPLAY).getPosition().y());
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
