package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.world.Worlds.CratePoint;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Observe the real display metadata at each connection, including the first spawn and re-tracking. */
final class CrateVisualTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Pos AT = new Pos(2.5, 65, 3.5);
    private static final int ITEM = MetadataDef.ItemDisplay.DISPLAYED_ITEM.index();
    private final Instance world = MinecraftServer.getInstanceManager().createInstanceContainer();

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @AfterEach void close() {
        MinecraftServer.getInstanceManager().unregisterInstance(world);
    }

    private static final class Visitor extends Player {
        final List<EntityMetaDataPacket> updates = new ArrayList<>();
        boolean loaded;

        Visitor(Instance world, UUID id) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(id, "Visitor"));
            instance = world;
            getPlayerConnection().setPlayer(this);
        }

        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof EntityMetaDataPacket data && data.entries().containsKey(ITEM)) updates.add(data);
        }

        ItemStack item() { return (ItemStack) updates.getLast().entries().get(ITEM).value(); }
    }

    private Crates scene(CratePoint... points) {
        world.loadChunk(AT).join();
        return new Crates(world, List.of(points), "NORMAL", CATALOG, new CrateMenu(CATALOG),
                id -> fail("display triggered a search"), (p, items) -> fail(), p -> ((Visitor) p).loaded);
    }

    private CrateVisual visual() {
        assertEquals(1, world.getEntities().stream().filter(e -> e.getEntityType() == EntityType.INTERACTION).count());
        var displays = world.getEntities().stream().filter(e -> e.getEntityType() == EntityType.ITEM_DISPLAY).toList();
        assertEquals(1, displays.size());
        return assertInstanceOf(CrateVisual.class, displays.getFirst());
    }

    @Test void mixedViewersAndRejoinsNeverMutateTheSharedMetadata() {
        var crates = scene(new CratePoint("test_carry", AT, 0));
        var display = visual();
        var plain = new Visitor(world, UUID.randomUUID());
        var packed = new Visitor(world, UUID.randomUUID());
        packed.loaded = true;
        assertTrue(display.addViewer(packed));
        assertTrue(display.addViewer(plain));
        assertEquals("craftov:container/locker", packed.item().get(DataComponents.ITEM_MODEL));
        assertEquals(ItemStack.of(Material.CHEST), plain.item());
        assertEquals(1, plain.updates.size());
        var meta = (ItemDisplayMeta) display.getEntityMeta();
        assertEquals(ItemStack.of(Material.CHEST), meta.getItemStack());
        assertEquals(ItemDisplayMeta.DisplayContext.FIXED, meta.getDisplayContext());
        assertEquals(1.2f, meta.getViewRange());
        int sent = packed.updates.size();
        plain.loaded = true;
        crates.packChanged(plain);
        assertEquals(packed.item(), plain.item());
        assertEquals(sent, packed.updates.size());
        assertEquals(1, plain.updates.getLast().entries().size());
        assertEquals(display.getEntityId(), plain.updates.getLast().entityId());
        plain.loaded = false;
        crates.packChanged(plain);
        assertEquals(ItemStack.of(Material.CHEST), plain.item());
        assertTrue(display.removeViewer(packed));
        crates.packChanged(packed);
        assertEquals(sent, packed.updates.size());
        assertTrue(display.addViewer(packed));
        assertEquals("craftov:container/locker", packed.item().get(DataComponents.ITEM_MODEL));
        assertTrue(display.removeViewer(packed));
        var rejoined = new Visitor(world, packed.getUuid());
        assertTrue(display.addViewer(rejoined));
        crates.packChanged(packed);
        assertEquals(1, rejoined.updates.size());
        assertEquals(ItemStack.of(Material.CHEST), rejoined.item());
        display.removeViewer(plain);
        display.removeViewer(rejoined);
    }

    @Test void movingAnEventCrateKeepsOneDisplayAndRemovalStopsRefreshes() {
        var crates = scene();
        var drop = crates.drop(AT, new Random(3));
        assertNotNull(drop);
        var viewer = new Visitor(world, UUID.randomUUID());
        viewer.loaded = true;
        var display = visual();
        display.addViewer(viewer);
        assertEquals("craftov:container/airdrop", viewer.item().get(DataComponents.ITEM_MODEL));
        drop.relocate(AT.sub(0, 2, 0), List.of(viewer));
        assertSame(display, visual());
        assertEquals(AT.sub(0, 1.5, 0), display.getPosition());
        drop.relocate(null, List.of(viewer));
        assertTrue(display.isRemoved());
        assertTrue(world.getEntities().isEmpty());
        viewer.updates.clear();
        crates.packChanged(viewer);
        display.refresh(viewer);
        assertTrue(viewer.updates.isEmpty());
    }

    @Test void prefilledSalvageKeepsItsOriginalVanillaDisplay() {
        var crates = scene();
        crates.leave(AT, "遗留物资", List.of(new ItemRecord("screws", 1)));
        var display = visual();
        var viewer = new Visitor(world, UUID.randomUUID());
        viewer.loaded = true;
        display.addViewer(viewer);
        crates.packChanged(viewer);
        assertEquals(1, viewer.updates.size());
        assertEquals(ItemStack.of(Material.CHEST), viewer.item());
        assertEquals(AT.add(0, .25, 0), display.getPosition());
        assertEquals(.65, ((ItemDisplayMeta) display.getEntityMeta()).getScale().x(), .001);
        display.removeViewer(viewer);
    }
}
