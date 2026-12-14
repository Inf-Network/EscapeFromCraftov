package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise deferred edits against the actual PLAY listener, including changes within one window. */
final class CarryOrderMenuTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Map<Player, Cargo> bags = new HashMap<>();
    private static final Map<Player, Integer> writes = new HashMap<>();
    private static final CargoMenu menu = new CargoMenu(CATALOG, bags::get,
            (p, c) -> writes.merge(p, 1, Integer::sum), p -> false);

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        menu.install();
    }

    private int lastFull = -1, lastSlot = -1;
    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof WindowItemsPacket full && full.windowId() > 0) lastFull = full.stateId();
            if (packet instanceof SetSlotPacket slot && slot.windowId() > 0) lastSlot = slot.stateId();
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "CarryOrder"));
    private final Cargo cargo;

    CarryOrderMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        var p = new Profile(player.getUuid(), "CarryOrder");
        p.loadout.put(3, new ItemRecord("screws", 1));
        p.loadout.put(9, new ItemRecord("screws", 2));
        p.loadout.put(10, new ItemRecord("screws", 3));
        p.loadout.put(Cargo.RIG, new ItemRecord("rig_1", 1));
        cargo = new Cargo(CATALOG, p, false);
        bags.put(player, cargo);
        menu.render(player, cargo);
        menu.open(player, CargoMenu.View.STASH);
    }

    @AfterEach void close() {
        menu.close(player);
        bags.remove(player);
        writes.remove(player);
    }

    private int window() { return player.getOpenInventory().getWindowId(); }
    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }
    private void click(int id, int cell, boolean shift) {
        click(id, 0, cell, shift);
    }

    private void click(int id, int revision, int cell, boolean shift) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                id, revision, (short) cell, (byte) 0, shift ? QUICK_MOVE : PICKUP, Map.of(), ItemStack.Hash.AIR), connection);
    }

    @Test void recycledIdRejectsOldStateAndResendsCurrentRevisionForBothHalves() {
        int id = window();
        assertEquals(0, lastFull);
        for (int i = 0; i < 127; i++) menu.open(player, CargoMenu.View.STASH);
        assertEquals(id, window());
        assertEquals(1, lastFull);
        var page = player.getOpenInventory();
        page.sendSlotRefresh(45, page.getItemStack(45));
        assertEquals(1, lastSlot);
        lastFull = -1;
        click(id, 45, false);
        click(id, 54, true);
        tick();
        assertSame(page, player.getOpenInventory());
        assertEquals(1, lastFull);
        assertNull(writes.get(player));
        click(id, lastFull, 54, true);
        tick();
        assertEquals(1, writes.get(player));
        assertEquals(0, cargo.used());
    }

    @Test void earlierOrdinaryWindowReservesZeroForItsId() {
        var ordinary = new Inventory(InventoryType.CHEST_1_ROW, "ordinary");
        player.openInventory(ordinary);
        assertEquals(1, WindowRevisions.issue(player, ordinary.getWindowId(), true));
        player.closeInventory();
    }

    @Test void countersArePerConnectionAndOnlyWrapThroughPositiveStates() {
        int id = window();
        for (int revision = 1; revision <= 32767; revision++) {
            assertEquals(revision, WindowRevisions.issue(player, id, revision % 2 == 0));
        }
        assertEquals(1, WindowRevisions.issue(player, id, true));
        var other = new Player(new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) {}
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        }, new GameProfile(player.getUuid(), player.getUsername()));
        assertEquals(0, WindowRevisions.issue(other, id, true));
        assertEquals(1, WindowRevisions.issue(other, id, false));
        assertEquals(2, WindowRevisions.issue(other, id, true));
    }

    @Test void changedSiblingOrLegacyExtensionCancelsDeferredBatch() {
        int original = window();
        click(original, 54, true);
        cargo.at(3).extraJson = "{\"old\":true}";
        tick();
        assertNotEquals(original, window());
        click(window(), 54, true);
        assertTrue(cargo.consume(10, cargo.at(10), 1));
        tick();
        assertTrue(cargo.stash().isEmpty());
        assertNull(writes.get(player));
    }

    @Test void replacementOfSameValueCancelsQueuedTidy() {
        click(window(), 45, false);
        var item = cargo.at(9);
        assertTrue(cargo.consume(9, item, 2));
        assertTrue(cargo.placePreset(9, item.copy()));
        tick();
        assertNotSame(item, cargo.at(9));
        assertEquals(2, cargo.at(9).amount);
        assertEquals(3, cargo.at(10).amount);
        assertNull(writes.get(player));
    }

    @Test void closeAndNonemptyCursorPreventMutation() {
        click(window(), 54, true);
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientCloseWindowPacket(window()), connection);
        tick();
        menu.open(player, CargoMenu.View.STASH);
        click(window(), 45, false);
        player.getInventory().setCursorItem(ItemStack.of(Material.PAPER));
        tick();
        assertEquals(Material.PAPER, player.getInventory().getCursorItem().material());
        assertEquals(3, cargo.used());
        assertNull(writes.get(player));
    }

    @Test void oneSavePerChangeAndOldClickCannotDepositReplacement() {
        int original = window();
        click(original, 45, false);
        click(original, 54, true);
        tick();
        assertEquals(5, cargo.at(9).amount);
        assertEquals(1, writes.get(player));
        click(window(), 45, false);
        tick();
        assertEquals(1, writes.get(player));
        click(window(), 26, true); // Stash mirror of pocket 3.
        tick();
        assertEquals(2, writes.get(player));
        assertEquals(0, cargo.used());
        assertEquals(6, cargo.stash().stream().mapToInt(i -> i.amount).sum());
    }
}
