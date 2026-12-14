package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.ItemEntity;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.event.EventDispatcher;
import net.minestom.server.event.instance.AddEntityToInstanceEvent;
import net.minestom.server.event.item.PickupItemEvent;
import net.minestom.server.instance.EntityTracker;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Drive real item registration and pickup events, then interleave seat changes before the tick. */
final class GroundHandoffTest implements RaidAccess {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Pos HERE = new Pos(4, 65, 4);
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final Instance world = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final Map<UUID, Cargo> bags = new HashMap<>();
    private final Map<UUID, Player> online = new HashMap<>();
    private final Set<UUID> down = new HashSet<>();
    private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
    private final GroundHandoff ground = new GroundHandoff(this, queued::add,
            icon -> icon.with(DataComponents.ITEM_MODEL, "minecraft:iron_nugget"), p -> ((Actor) p).loaded);
    private final Actor a = new Actor("First"), b = new Actor("Second"), c = new Actor("Third");

    private final class Actor extends Player {
        Pos pos = HERE;
        boolean loaded;
        final List<ItemStack> icons = new ArrayList<>();
        Actor(String name) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), name));
            instance = world;
            getPlayerConnection().setPlayer(this);
            online.put(getUuid(), this);
            bags.put(getUuid(), new Cargo(CATALOG, new Profile(getUuid(), name), true));
        }
        @Override public Pos getPosition() { return pos; }
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof EntityMetaDataPacket data) {
                var entry = data.entries().get(MetadataDef.ItemEntity.ITEM.index());
                if (entry != null && entry.value() instanceof ItemStack icon) icons.add(icon);
            }
        }
        Cargo bag() { return bags.get(getUuid()); }
        void give(String key, int count) { assertTrue(bag().accept(new ItemRecord(key, count), -1)); }
        void touch(ItemEntity item) {
            var event = new PickupItemEvent(this, item);
            EventDispatcher.call(event);
            assertTrue(event.isCancelled());
        }
    }

    GroundHandoffTest() { world.loadChunk(HERE).join(); }
    @Override public Instance world() { return world; }
    @Override public String map() { return "proving"; }
    @Override public String tier() { return "NORMAL"; }
    @Override public LootCatalog catalog() { return CATALOG; }
    @Override public Collection<Player> players() { return online.values(); }
    @Override public boolean active(Player p) { return online.get(p.getUuid()) == p; }
    @Override public boolean downed(UUID id) { return down.contains(id); }
    @Override public boolean allies(UUID a, UUID b) { return false; }
    @Override public Cargo inventory(UUID id) { return bags.get(id); }
    @Override public void sync(Player player) { assertTrue(active(player)); }
    @Override public void hit(Player p, UUID id, double points, String reason) { fail(); }
    @Override public void cast(Player p, double points, double range) { fail(); }
    @Override public void defeated(Player p, Entity entity) { fail(); }
    @Override public void eliminated(UUID id, UUID source, String cause) { fail(); }

    private void drain() { while (!queued.isEmpty()) queued.remove().run(); }
    private ItemEntity onlyDrop() {
        assertEquals(1, world.getEntities().size());
        return assertInstanceOf(ItemEntity.class, world.getEntities().iterator().next());
    }
    @AfterEach void close() {
        ground.close();
        drain();
        for (var viewer : List.of(b, c)) {
            world.getEntityTracker().unregister(viewer, EntityTracker.Target.ENTITIES, null);
        }
        assertTrue(world.getEntities().isEmpty());
        MinecraftServer.getInstanceManager().unregisterInstance(world);
    }

    @Test void oneOrAllDebitsExactlyOnceAndPickupUsesTheRecordNotItsIcon() {
        a.give("screws", 5);
        ground.drop(a, 3, false);
        var one = onlyDrop();
        assertFalse(one.isMergeable());
        assertEquals(1, one.getItemStack().amount());
        assertEquals(4, a.bag().at(3).amount);
        ground.tick(19);
        b.touch(one);
        drain();
        assertNull(b.bag().at(3));
        ground.tick(20);
        one.setItemStack(ItemStack.of(Material.PAPER, 42));
        b.touch(one);
        c.touch(one);
        b.touch(one);
        drain();
        assertTrue(one.isRemoved());
        assertEquals("screws", b.bag().at(3).id);
        assertEquals(1, b.bag().at(3).amount);
        assertNull(c.bag().at(3));
        ground.drop(a, 3, true);
        ground.drop(a, 3, true);
        assertNull(a.bag().at(3));
        assertEquals(4, onlyDrop().getItemStack().amount());
    }

    @Test void partialThenFullAndContestedPickupConserveTheRemainder() {
        a.give("screws", 5);
        b.give("screws", 4);
        for (int i = 0; i < 4; i++) b.give("tape", 5);
        ground.drop(a, 3, true);
        ItemEntity item = onlyDrop();
        ground.tick(20);
        b.touch(item);
        b.touch(item);
        drain();
        assertEquals(5, b.bag().at(3).amount);
        assertEquals(4, item.getItemStack().amount());
        c.touch(item);
        a.touch(item);
        drain();
        assertEquals(4, c.bag().at(3).amount);
        assertNull(a.bag().at(3));
        assertTrue(item.isRemoved());
    }

    @Test void oneStackProjectsItsCurrentQuantityToEachConnectionAcrossPackChanges() {
        a.give("screws", 5);
        b.give("screws", 4);
        for (int i = 0; i < 4; i++) b.give("tape", 5);
        ground.drop(a, 3, true);
        var drop = onlyDrop();
        var plain = drop.getItemStack();
        assertEquals("minecraft:iron_nugget", plain.get(DataComponents.ITEM_MODEL));
        var packed = plain.with(DataComponents.ITEM_MODEL, "craftov:screws");
        // Manual additions alone cannot be enumerated for quantity broadcasts. The
        // instance tracker resolves the viewer IDs back to the two connections.
        for (var viewer : List.of(b, c)) {
            world.getEntityTracker().register(viewer, HERE.add(1024, 0, 0), EntityTracker.Target.ENTITIES, null);
        }
        b.loaded = true;
        assertTrue(drop.addViewer(b));
        assertTrue(drop.addViewer(c));
        assertEquals(packed, b.icons.getLast());
        assertEquals(List.of(plain), c.icons);
        ground.tick(20);
        b.touch(drop);
        drain();
        assertSame(drop, world.getEntityById(drop.getEntityId()));
        assertEquals(plain.withAmount(4), drop.getItemStack());
        assertEquals(packed.withAmount(4), b.icons.getLast());
        assertEquals(List.of(plain, plain.withAmount(4)), c.icons);
        int sent = b.icons.size();
        c.loaded = true;
        ground.packChanged(c);
        assertEquals(packed.withAmount(4), c.icons.getLast());
        assertEquals(sent, b.icons.size());
        c.loaded = false;
        ground.packChanged(c);
        assertEquals(plain.withAmount(4), c.icons.getLast());
        assertTrue(drop.removeViewer(b));
        ground.packChanged(b);
        assertEquals(sent, b.icons.size());
        assertTrue(drop.addViewer(b));
        assertEquals(packed.withAmount(4), b.icons.getLast());
        c.touch(drop);
        drain();
        assertEquals(4, c.bag().at(3).amount);
        sent = b.icons.size();
        ground.packChanged(b);
        assertEquals(sent, b.icons.size());
    }

    @Test void cancelledSpawnAndChangedSourceLeaveNoGroundCopy() {
        a.give("screws", 4);
        world.eventNode().addListener(AddEntityToInstanceEvent.class, event -> {
            if (a.bag().at(3).amount == 4) event.setCancelled(true);
            else assertTrue(a.bag().move(3, 4));
        });
        ground.drop(a, 3, true);
        assertEquals(4, a.bag().at(3).amount);
        assertTrue(a.bag().consume(3, a.bag().at(3), 1));
        ground.drop(a, 3, true);
        assertEquals(3, a.bag().at(4).amount);
        assertTrue(world.getEntities().isEmpty());
    }

    @Test void equalLookingReplacementDuringRegistrationCannotBeTaken() {
        a.give("screws", 5);
        var original = a.bag().at(3);
        world.eventNode().addListener(AddEntityToInstanceEvent.class, event -> {
            assertTrue(a.bag().consume(3, original, 5));
            a.give("screws", 5);
        });
        ground.drop(a, 3, true);
        assertNotSame(original, a.bag().at(3));
        assertEquals(5, a.bag().at(3).amount);
        assertTrue(world.getEntities().isEmpty());
    }

    @Test void aPublicRecordKeepsItsActualConditionAndMayReturnToItsOwner() {
        a.give("medkit_s", 1);
        var original = a.bag().at(3);
        original.dura = 8.5;
        ground.drop(a, 3, false);
        var drop = onlyDrop();
        assertNull(a.bag().at(3));
        original.dura = 1.0;
        ground.tick(20);
        a.touch(drop);
        drain();
        assertTrue(drop.isRemoved());
        assertEquals(8.5, a.bag().at(3).dura);
    }

    @Test void protectedStockAndBoundItemsCannotBecomePublic() {
        var profile = new Profile(a.getUuid(), "First");
        profile.secure.add(new ItemRecord("screws", 3));
        bags.put(a.getUuid(), new Cargo(CATALOG, profile, true));
        assertTrue(a.bag().unprotect(0));
        ground.drop(a, 3, false);
        assertEquals(3, a.bag().at(3).amount);
        for (Consumer<ItemRecord> bind : List.<Consumer<ItemRecord>>of(
                i -> i.uid = "personal", i -> i.test = true, i -> i.kit = true,
                i -> i.insured = "owner:raid", i -> i.insuredAs = i.copy(),
                i -> i.extraJson = "{\"legacy\":true}", i -> i.contents = List.of(new ItemRecord("battery", 1)))) {
            b.give("screws", 1);
            var item = b.bag().at(3);
            bind.accept(item);
            ground.drop(b, 3, true);
            assertSame(item, b.bag().at(3));
            assertTrue(b.bag().consume(3, item, 1));
        }
        assertTrue(world.getEntities().isEmpty());
    }

    @Test void invalidOrStaleContactsCannotChangeTheBagAndCloseInvalidatesQueuedEvents() {
        a.give("screws", 2);
        down.add(a.getUuid());
        ground.drop(a, 3, true);
        assertEquals(2, a.bag().at(3).amount);
        down.clear();
        ground.drop(a, 3, true);
        var item = onlyDrop();
        ground.tick(20);
        b.touch(item);
        c.touch(item);
        online.remove(b.getUuid());
        down.add(c.getUuid());
        drain();
        assertTrue(onlyDrop().isPickable());
        down.clear();
        c.touch(item);
        c.pos = HERE.add(4, 0, 0);
        drain();
        c.pos = HERE;
        c.touch(item);
        ground.close();
        drain();
        assertTrue(item.isRemoved());
        assertEquals(0, b.bag().used() + c.bag().used());
    }

    @Test void uncollectedStacksExpireAndReplayedContactsCannotReviveThem() {
        a.give("screws", 2);
        ground.drop(a, 3, true);
        var item = onlyDrop();
        ground.tick(5999);
        b.touch(item);
        ground.tick(6000);
        drain();
        assertTrue(item.isRemoved());
        assertEquals(0, b.bag().used());
    }
}
