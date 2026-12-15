package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Pass wire clicks through the inventory listeners, including their deferred tick. */
final class ShortBagTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Map<Player, Cargo> ACTIVE = new IdentityHashMap<>();
    private static final CargoMenu MENU = new CargoMenu(CATALOG, ACTIVE::get, (p, c) -> fail("lobby save in raid"), p -> false);

    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        MENU.install();
    }

    private int revision;
    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof WindowItemsPacket full && full.windowId() != 0) revision = full.stateId();
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "ShortBag"));
    private final Profile profile = new Profile(player.getUuid(), "ShortBag");
    private final Cargo cargo;

    ShortBagTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        profile.loadout.put(3, new ItemRecord("battery", 1));
        profile.loadout.put(9, new ItemRecord("tape", 2));
        profile.loadout.put(18, new ItemRecord("screws", 3));
        profile.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        profile.loadout.put(Cargo.RIG, new ItemRecord("rig_1", 1));
        profile.loadout.put(Cargo.ARMOR, new ItemRecord("armor_2", 1));
        profile.loadout.put(Cargo.HEAD, new ItemRecord("helmet_2", 1));
        cargo = new Cargo(CATALOG, profile, true);
        ACTIVE.put(player, cargo);
        MENU.render(player, cargo);
    }

    @AfterEach void close() {
        MENU.close(player);
        ACTIVE.remove(player);
    }

    private Inventory open() {
        MENU.open(player, CargoMenu.View.BAG);
        return assertInstanceOf(Inventory.class, player.getOpenInventory());
    }

    private void send(int state, int slot, int button, ClientClickWindowPacket.ClickType type) {
        var packet = new ClientClickWindowPacket(player.getOpenInventory().getWindowId(), state, (short) slot,
                (byte) button, type, Map.of(), ItemStack.Hash.AIR);
        MinecraftServer.getPacketListenerManager().processClientPacket(packet, connection);
    }

    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }

    @Test void followsTheCurrentHintAndHonoursExplicitPreferencesOnOpen() {
        assertEquals(54, open().getSize());
        TerminalLayout.hint(player, true);
        var bag = open();
        assertEquals(27, bag.getSize());
        assertTrue(revision > 0);
        assertTrue(PlainTextComponentSerializer.plainText().serialize(bag.getTitle()).contains("行动背包 3/17"));
        TerminalLayout.hint(player, false);
        assertSame(bag, player.getOpenInventory());
        assertEquals(54, open().getSize());
        StashPage.compact(player, true);
        assertEquals(27, open().getSize());
        StashPage.compact(player, false);
        TerminalLayout.hint(player, true);
        assertEquals(54, open().getSize());
        StashPage.autoRows(player);
        assertEquals(27, open().getSize());
    }

    @Test void upperCellsAndFixedHotbarSlotsCannotSupplyItems() {
        StashPage.compact(player, true);
        var bag = open();
        var before = new CarrySnapshot(cargo);
        for (int i = 0; i < 4; i++) {
            assertEquals(CATALOG.model(cargo.at(Cargo.HEAD - i).id), bag.getItemStack(1 + i * 2).get(DataComponents.ITEM_MODEL));
        }
        for (int i = 0; i < 27; i++) {
            if (i == 18 || i == 22 || i == 24) continue;
            send(revision, i, 0, PICKUP);
            send(revision, i, 1, QUICK_MOVE);
            send(revision, i, 40, SWAP);
        }
        for (int slot : new int[]{27 + 4, 54 + Cargo.KNIFE, 54 + Cargo.TERMINAL}) send(revision, slot, 0, PICKUP);
        tick();
        assertSame(bag, player.getOpenInventory());
        assertTrue(before.matches(cargo));
        assertTrue(cargo.secure().isEmpty());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void lowerCellsTransferOnceAndReturnThroughSecureStorage() {
        TerminalLayout.hint(player, true);
        open();
        for (int raw : new int[]{27, 36, 57}) {
            send(revision, raw, 1, PICKUP);
            send(revision, raw, 0, QUICK_MOVE);
            tick();
        }
        assertEquals(0, cargo.used());
        assertEquals(java.util.List.of("tape", "screws", "battery"), cargo.secure().stream().map(i -> i.id).toList());
        assertEquals(3, cargo.secureUsed());
        assertEquals(7, profile.loadout.size());
        send(revision, 24, 0, PICKUP);
        tick();
        assertEquals(27, player.getOpenInventory().getSize());
        send(revision, 22, 0, PICKUP);
        tick();
        assertEquals(27, player.getOpenInventory().getSize());
        assertEquals("craftov:ui/icon_stash", player.getOpenInventory().getItemStack(22).get(DataComponents.ITEM_MODEL));
    }

    @Test void changedSourceAndClosedWindowInvalidateDeferredClicks() {
        TerminalLayout.hint(player, true);
        var bag = open();
        send(0, 57, 0, PICKUP);
        send(revision + 1, 27, 1, PICKUP);
        tick();
        assertSame(bag, player.getOpenInventory());
        assertTrue(cargo.secure().isEmpty());
        send(revision, 57, 0, PICKUP);
        assertTrue(cargo.move(3, 4));
        assertTrue(cargo.move(9, 3));
        tick();
        assertTrue(cargo.secure().isEmpty());
        assertEquals("tape", cargo.at(3).id);
        send(revision, 57, 0, PICKUP);
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientCloseWindowPacket(
                player.getOpenInventory().getWindowId()), connection);
        tick();
        assertTrue(cargo.secure().isEmpty());
        assertEquals(3, cargo.used());
    }
}
