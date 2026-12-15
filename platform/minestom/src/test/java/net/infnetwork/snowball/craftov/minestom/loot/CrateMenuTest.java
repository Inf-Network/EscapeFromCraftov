package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercise the real PLAY packet listeners without starting a server or opening a socket. */
final class CrateMenuTest {
    private static CrateMenu menu;

    @BeforeAll
    static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        menu = new CrateMenu(new LootCatalog());
        menu.install();
    }

    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {}
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "CrateTest"));
    private final List<Integer> takes = new ArrayList<>();
    private final ItemRecord bandage = new ItemRecord("bandage", 2);

    CrateMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
    }

    @Test
    void rendersSnapshotAndConsumesEachIndexOnlyOnceOnNextTick() {
        var source = new ArrayList<>(List.of(new ItemRecord("gold_bar", 0), bandage));
        menu.show(player, "物资", source, takes::add);
        bandage.amount = 1;
        source.clear();
        assertTrue(item(0).isAir());
        assertEquals("craftov:bandage", item(1).get(DataComponents.ITEM_MODEL));
        assertEquals(2, item(1).amount());
        assertEquals(3, item(1).maxStackSize());
        assertEquals(2, item(1).get(DataComponents.LORE).size());
        click(0);
        click(1);
        send(window(), 1, PICKUP, 1);
        assertTrue(takes.isEmpty());
        tick();
        assertEquals(List.of(1), takes);
        assertTrue(item(1).isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test
    void lastSlotOfFullChestIsLootAndRedrawInvalidatesOtherQueuedClicks() {
        menu.show(player, "物资", Collections.nCopies(54, bandage), index -> {
            takes.add(index);
            menu.show(player, "剩余物资", List.of(bandage), takes::add);
        });
        assertEquals("craftov:bandage", item(53).get(DataComponents.ITEM_MODEL));
        click(53);
        click(0);
        tick();
        assertEquals(List.of(53), takes);
        assertFalse(item(0).isAir());
        click(0);
        tick();
        assertEquals(List.of(53, 0), takes);
    }

    @Test void addingAPrivateAwardPreservesOnlyTheSamePhysicalLayout() {
        for (boolean compact : new boolean[]{true, false}) {
            int cap = compact ? 26 : 53;
            int page = compact ? 18 : 45;
            assertTrue(new CrateLayout(compact, 1, true, 0).allowsAppend(new CrateLayout(compact, 2, true, 0)));
            for (int boundary : new int[]{8, 17, cap, page * 2}) {
                var layout = new CrateLayout(compact, boundary, true, 0);
                assertFalse(layout.allowsAppend(new CrateLayout(compact, boundary + 1, true, 0)));
            }
            var second = new CrateLayout(compact, cap + 1, true, page);
            assertTrue(second.allowsAppend(new CrateLayout(compact, cap + 2, true, page)));
            assertFalse(second.allowsAppend(new CrateLayout(compact, cap + 2, true, 0)));
            assertFalse(second.allowsAppend(new CrateLayout(!compact, cap + 2, true, page)));
        }
    }

    @Test void firstDiscoveryAndPersonalRewardCanShareTheOriginalWindow() {
        var crate = new Crate(() -> List.of(new ItemRecord("screws", 1)));
        var catalog = new LootCatalog();
        var clock = crate.clock(catalog, "crate");
        var source = new net.minestom.server.entity.Entity(net.minestom.server.entity.EntityType.INTERACTION);
        var scan = crate.preview(null, v -> menu.loot(player, "物资", v, source, () -> true,
                (i, mode) -> takes.add(i), false, null));
        assertNotNull(scan);
        assertFalse(scan.firstDisplay());
        assertEquals("craftov:ui/search_active", item(0).get(DataComponents.ITEM_MODEL));
        assertTrue(item(1).isAir());
        var original = player.getOpenInventory();
        int time = 0;
        while (!clock.ready()) clock.advance(++time, null);
        var id = UUID.randomUUID();
        var luck = new net.infnetwork.snowball.craftov.profile.Profile(id, "Ada").luck;
        luck.jackpots.put("master_chip", 1000);
        var personal = new PersonalLuck(catalog, id, "test", "NORMAL", 0, luck);
        var complete = crate.open(personal, "crate", 0, new java.util.Random(1), 0,
                v -> menu.loot(player, "物资", v, source, () -> true, (i, mode) -> takes.add(i), true, null));
        assertTrue(complete.firstDisplay());
        assertSame(original, player.getOpenInventory());
        assertEquals("craftov:screws", item(0).get(DataComponents.ITEM_MODEL));
        assertEquals("craftov:master_chip", item(1).get(DataComponents.ITEM_MODEL));
        assertEquals("craftov:ui/info_take_all", item(8).get(DataComponents.ITEM_MODEL));
        assertFalse(scan.transfer(0, record -> fail()));
        click(1);
        tick();
        assertEquals(List.of(1), takes);
        menu.close(player);
    }

    @Test void sameLengthAfterRemovingAnEntryAndAddingAPrivateAwardStillInvalidatesTheWindow() {
        var crate = new Crate(() -> List.of(bandage, new ItemRecord("screws", 1)));
        var catalog = new LootCatalog();
        var clock = crate.clock(catalog, "crate");
        int tick = 0;
        while (clock.revealed() == 0) clock.advance(++tick, null);
        var source = new net.minestom.server.entity.Entity(net.minestom.server.entity.EntityType.INTERACTION);
        var preview = crate.preview(null, v -> menu.loot(player, "物资", v, source, () -> true, (i, mode) -> takes.add(i), true, null));
        int old = window();
        click(1);
        tick();
        assertTrue(takes.isEmpty());
        assertEquals(1, preview.collect(0, false, item -> item.amount));
        while (!clock.ready()) clock.advance(++tick, null);
        var id = UUID.randomUUID();
        var luck = new net.infnetwork.snowball.craftov.profile.Profile(id, "Ada").luck;
        luck.jackpots.put("master_chip", 1000);
        var personal = new PersonalLuck(catalog, id, "test", "NORMAL", 0, luck);
        var complete = crate.open(personal, "crate", 0, new java.util.Random(1), 0,
                v -> menu.loot(player, "物资", v, source, () -> true, (i, mode) -> takes.add(i), true, null));
        assertEquals(2, complete.items().size());
        assertNotEquals(old, window());
        assertEquals("craftov:screws", item(0).get(DataComponents.ITEM_MODEL));
        menu.close(player);
    }

    @Test void onlyShiftLeftOnARevealedLootCellSelectsSecureStorage() {
        var box = new Crate(() -> List.of(bandage, new ItemRecord("screws", 1)));
        var modes = new ArrayList<CrateMenu.Pickup>();
        var source = new net.minestom.server.entity.Entity(net.minestom.server.entity.EntityType.INTERACTION);
        var view = box.view(null, "crate", 0, new java.util.Random(1), 0);
        menu.loot(player, "物资", view, source, () -> true, (i, mode) -> modes.add(mode), false, null);
        send(window(), 8, QUICK_MOVE, 0);
        send(window(), 0, QUICK_MOVE, 1);
        send(window(), 1, QUICK_MOVE, 0);
        tick();
        assertEquals(List.of(CrateMenu.Pickup.SECURE), modes);
        assertFalse(item(0).isAir());
        assertFalse(item(8).isAir());
        menu.close(player);
    }

    @Test
    void emptyPreviewHasNoSelectableItems() {
        menu.preview(player, "仓库", List.of());
        assertEquals(9, player.getOpenInventory().getSize());
        click(0);
        tick();
        assertTrue(item(0).isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test
    void previewOmitsTakeHintAndAllowsNavigationOnly() {
        menu.preview(player, "库存", Collections.nCopies(55, bandage));
        ItemStack before = item(0);
        assertEquals(1, before.get(DataComponents.LORE).size());
        click(0);
        tick();
        assertEquals(before, item(0));
        click(53);
        tick();
        assertEquals(Material.ARROW, item(45).material());
        assertTrue(item(10).isAir());
        send(window(), 0, PICKUP, 1);
        tick();
        assertEquals(before, item(0));
        click(45);
        tick();
        assertEquals(Material.ARROW, item(53).material());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test
    void paginationPreservesOriginalIndicesAndOldWindowsCannotSelect() {
        menu.show(player, "库存", Collections.nCopies(56, bandage), takes::add);
        int old = window();
        click(53);
        tick();
        send(old, 0, PICKUP, 0);
        send(window(), 10, PICKUP, 1);
        tick();
        assertEquals(List.of(55), takes);
        click(45);
        tick();
        click(53);
        tick();
        assertTrue(item(10).isAir());
    }

    @Test
    void closeAndReplacementInvalidateQueuedClicksWithoutClosingUnrelatedMenus() {
        menu.show(player, "物资", List.of(bandage), takes::add);
        click(0);
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientCloseWindowPacket(window()), connection);
        assertNull(player.getOpenInventory());
        tick();
        menu.show(player, "物资", List.of(bandage), takes::add);
        click(0);
        menu.close(player);
        assertNull(player.getOpenInventory());
        menu.show(player, "物资", List.of(bandage), takes::add);
        click(0);
        menu.preview(player, "仓库", List.of(bandage));
        tick();
        assertTrue(takes.isEmpty());
        Inventory other = new Inventory(InventoryType.CHEST_1_ROW, "其他");
        player.openInventory(other);
        menu.close(player);
        assertSame(other, player.getOpenInventory());
    }

    @Test
    void rejectsSwapsShiftsDropsAndDragsInBothHalves() {
        menu.show(player, "物资", List.of(bandage), takes::add);
        ItemStack before = item(0);
        ItemStack held = ItemStack.of(Material.DIAMOND);
        player.getInventory().setItemStack(0, held);
        int id = window();
        int bottom = player.getOpenInventory().getSize() + 27;
        send(id, 0, SWAP, 0);
        send(id, 0, SWAP, 40);
        send(id, 0, THROW, 0);
        send(id, 0, QUICK_MOVE, 0);
        send(id, 0, PICKUP_ALL, 0);
        send(id, bottom, QUICK_MOVE, 0);
        click(bottom);
        player.getInventory().setCursorItem(held);
        send(id, -999, QUICK_CRAFT, 0);
        send(id, 0, QUICK_CRAFT, 1);
        send(id, bottom, QUICK_CRAFT, 1);
        send(id, -999, QUICK_CRAFT, 2);
        click(0);
        tick();
        assertTrue(takes.isEmpty());
        assertEquals(before, item(0));
        assertEquals(held, player.getInventory().getCursorItem());
        assertEquals(held, player.getInventory().getItemStack(0));
    }

    private int window() { return player.getOpenInventory().getWindowId(); }
    private ItemStack item(int slot) { return player.getOpenInventory().getItemStack(slot); }
    private void click(int slot) { send(window(), slot, PICKUP, 0); }
    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }

    private void send(int id, int slot, ClickType type, int button) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                id, 0, (short) slot, (byte) button, type, Map.of(), ItemStack.Hash.AIR), connection);
    }
}
