package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.StashPage;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.IntStream;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Feed the real listener wire slots and revisions, including actions that arrive after a redraw. */
final class ShortCrateMenuTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final CrateMenu MENU = new CrateMenu(CATALOG);
    private static final int HOTBAR = 27 + 27;
    private record Ticket(int id, int revision) {}

    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        MENU.install();
    }

    private int revision;
    private ItemStack projected = ItemStack.AIR;
    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof WindowItemsPacket full && full.windowId() > 0) {
                revision = full.stateId();
                projected = full.carriedItem();
            }
            if (packet instanceof SetSlotPacket slot && slot.windowId() > 0) revision = slot.stateId();
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "ShortCrate"));
    private final Entity source = new Entity(EntityType.INTERACTION);
    private final Cargo bag = new Cargo(CATALOG, new Profile(player.getUuid(), "ShortCrate"), true);
    private final LootPickups pickups = new LootPickups();
    private final List<Integer> picked = new ArrayList<>();
    private final List<CrateMenu.Pickup> modes = new ArrayList<>();
    private final List<Boolean> placed = new ArrayList<>();
    private final Crate box = new Crate(() -> records(37));

    ShortCrateMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        StashPage.compact(player, true);
    }

    @AfterEach void close() { MENU.close(player); }

    private static List<ItemRecord> records(int n) {
        return IntStream.range(0, n).mapToObj(i -> i == 18 ? new ItemRecord("screws", 5)
                : new ItemRecord(i == 36 ? "battery" : "tape", 1)).toList();
    }

    private Ticket ticket() { return new Ticket(player.getOpenInventory().getWindowId(), revision); }
    private ItemStack item(int slot) { return player.getOpenInventory().getItemStack(slot); }
    private void send(Ticket stamp, int slot, ClickType type, int button) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                stamp.id, stamp.revision, (short) slot, (byte) button, type, Map.of(), ItemStack.Hash.AIR), connection);
    }
    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }
    private void click(int slot) { send(ticket(), slot, PICKUP, 0); tick(); }
    private void page(String counter) {
        var window = assertInstanceOf(Inventory.class, player.getOpenInventory());
        assertEquals(27, window.getSize());
        assertTrue(PlainTextComponentSerializer.plainText().serialize(window.getTitle()).endsWith(counter));
        assertTrue(revision > 0);
    }

    private void refresh() { draw(box.view(null, "crate", 0, new Random(1), 0), null); }

    private boolean draw(Crate.View view, CrateCursor.@Nullable Choice resume) {
        var keys = new CrateKeys(bag, null);
        var cursor = new CrateCursor(box, view, bag, keys, null, pickups, ignored -> {}, CATALOG);
        return MENU.loot(player, "物资", view, source, () -> true, (index, mode) -> {
            picked.add(index);
            modes.add(mode);
        }, true, null, (slot, key, bottom) -> {
            if (bottom) assertTrue(keys.swap(view, slot, key));
            else assertTrue(keys.take(box, view, slot, key, pickups, ignored -> {}) > 0);
            picked.add(slot);
            refresh();
        }, new CrateMenu.CursorActions(cursor, resume, result -> {
            placed.add(result.moved());
            draw(box.view(null, "crate", 0, new Random(1), 0), result.remaining());
        }));
    }

    @Test void bothSizesUseTheSmallestPossibleChestAndReserveTheRightControls() {
        for (boolean compact : List.of(false, true)) {
            StashPage.compact(player, compact);
            int limit = compact ? 27 : 54;
            for (int count : new int[]{0, 1, 8, 9, 10, 17, 18, 19, 26, 27, 28, 35, 36, 37, 44, 45, 46, 53, 54, 55, 90}) {
                var records = records(count);
                MENU.preview(player, "预览", records);
                assertEquals(Math.clamp(Math.ceilDiv(count, 9) * 9, 9, limit), player.getOpenInventory().getSize());
                if (count > limit) assertEquals(Material.ARROW, item(limit - 1).material());
                else if (count > 0) assertEquals(Material.PAPER, item(count - 1).material());
                var view = new Crate(() -> records).view(null, "crate", 0, new Random(1), 0);
                MENU.loot(player, "物资", view, source, () -> true, (i, mode) -> fail(), false, null);
                int size = Math.min((count / 9 + 1) * 9, limit);
                assertEquals(size, player.getOpenInventory().getSize());
                assertEquals(Material.HOPPER, item(count >= limit ? limit - 5 : size - 1).material());
                if (count >= limit) assertEquals(Material.ARROW, item(limit - 1).material());
                else if (count > 0) assertEquals(Material.PAPER, item(count - 1).material());
            }
        }
    }

    @Test void shrinkingFromTwoPagesToOneRetiresTheOldTakeAllAndPreviousSlots() {
        var rival = new ArrayList<ItemRecord>();
        while (box.search().size() > 27) assertTrue(box.take(box.revision(), 0, rival));
        refresh();
        click(26);
        page("2/2");
        var old = ticket();
        send(old, 22, PICKUP, 0);
        assertTrue(box.take(box.revision(), 0, rival));
        refresh();
        assertNotEquals(old.id, ticket().id);
        assertEquals(Material.HOPPER, item(26).material());
        assertEquals(Material.PAPER, item(22).material());
        send(old, 18, SWAP, 4);
        send(old, 26, PICKUP, 0);
        tick();
        assertTrue(picked.isEmpty());
        assertNull(bag.at(4));
        click(22);
        assertEquals(List.of(22), picked);
        assertEquals(List.of(CrateMenu.Pickup.CARRY), modes);
    }

    @Test void bottomHotbarSwapNeverIncludesTheCurrentPageOffset() {
        assertTrue(bag.accept(new ItemRecord("battery", 1), -1));
        var original = bag.at(3);
        assertNotNull(original);
        player.getInventory().setItemStack(3, ItemStack.of(Material.PAPER));
        refresh();
        click(26);
        send(ticket(), HOTBAR + 3, SWAP, 4);
        tick();
        assertSame(original, bag.at(4));
        assertNull(bag.at(3));
        assertEquals(List.of(3), picked);
        assertEquals(37, box.search().size());
    }

    @Test void previewUsesEverySlotUntilItOverflowsAndNeverOffersTakeAll() {
        MENU.preview(player, "预览", records(27));
        assertEquals(Material.PAPER, item(26).material());
        MENU.preview(player, "预览", records(37));
        page("1/3");
        assertTrue(item(18).isAir());
        assertTrue(item(22).isAir());
        click(26);
        page("2/3");
        assertEquals("craftov:screws", item(0).get(DataComponents.ITEM_MODEL));
        click(26);
        page("3/3");
        assertTrue(item(26).isAir());
        assertTrue(item(1).isAir());
        assertTrue(item(22).isAir());
        var last = item(0);
        assertEquals("craftov:battery", last.get(DataComponents.ITEM_MODEL));
        click(0);
        assertEquals(last, item(0));
        click(18);
        page("2/3");
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void anOldCompactIdCannotActOnAnotherPageAfterWraparound() {
        MENU.show(player, "库存", records(37), picked::add);
        var first = ticket();
        for (int i = 0; i < 127; i++) click(i % 2 == 0 ? 26 : 18);
        page("2/3");
        assertEquals(first.id, ticket().id);
        assertNotEquals(first.revision, revision);
        send(first, 0, PICKUP, 0);
        send(new Ticket(first.id, 0), 0, PICKUP, 0);
        tick();
        assertTrue(picked.isEmpty());
        click(0);
        click(18);
        click(26);
        assertTrue(item(0).isAir());
        click(26);
        click(0);
        assertEquals(List.of(18, 36), picked);
    }

    @Test void controlsAreNeverSourcesAndLastPageShrinksWithoutRetargetingKeys() {
        refresh();
        click(26);
        page("2/3");
        for (int slot = 18; slot < 27; slot++) {
            send(ticket(), slot, SWAP, 4);
            send(ticket(), slot, QUICK_MOVE, 0);
            send(ticket(), slot, QUICK_MOVE, 1);
        }
        tick();
        assertTrue(picked.isEmpty());
        assertTrue(projected.isAir());
        click(26);
        page("3/3");
        assertEquals(Material.HOPPER, item(22).material());
        var last = ticket();
        send(last, 0, SWAP, 4);
        send(last, 0, SWAP, 5);
        tick();
        page("2/2");
        assertEquals("battery", bag.at(4).id);
        assertNull(bag.at(5));
        assertTrue(item(26).isAir());
        send(last, 0, SWAP, 5);
        send(ticket(), 17, QUICK_MOVE, 0);
        tick();
        assertEquals(List.of(36, 35), picked);
        click(22);
        assertEquals(List.of(36, 35, 0), picked);
        assertEquals(List.of(CrateMenu.Pickup.SECURE, CrateMenu.Pickup.ALL), modes);
    }

    @Test void pageChangeRetiresBothTheSelectedStackAndTheUnfinishedDrag() {
        refresh();
        click(26);
        send(ticket(), 0, QUICK_MOVE, 1);
        tick();
        assertEquals(5, projected.amount());
        var selected = ticket();
        send(selected, -999, QUICK_CRAFT, 0);
        send(selected, HOTBAR + 3, QUICK_CRAFT, 1);
        tick();
        send(selected, 18, PICKUP, 0);
        send(selected, -999, QUICK_CRAFT, 2);
        tick();
        page("1/3");
        assertTrue(projected.isAir());
        send(selected, HOTBAR + 4, PICKUP, 1);
        send(ticket(), -999, QUICK_CRAFT, 2);
        tick();
        assertTrue(placed.isEmpty());
        assertEquals(0, bag.used());
        assertEquals(5, box.search().get(18).amount);
    }

    @Test void nativeDragAndRepeatedSplitsKeepTheAbsoluteSourceOnPageTwo() {
        refresh();
        click(26);
        send(ticket(), 0, QUICK_MOVE, 1);
        tick();
        var selected = ticket();
        send(selected, -999, QUICK_CRAFT, 0);
        send(selected, HOTBAR + 3, QUICK_CRAFT, 1);
        send(selected, HOTBAR + 4, QUICK_CRAFT, 1);
        send(selected, -999, QUICK_CRAFT, 2);
        tick();
        assertEquals(2, bag.at(3).amount);
        assertEquals(2, bag.at(4).amount);
        assertEquals(1, box.search().get(18).amount);
        assertEquals(1, item(0).amount());
        assertEquals(selected.id, ticket().id);
        assertNotEquals(selected.revision, revision);
        send(selected, HOTBAR + 5, PICKUP, 1);
        tick();
        assertNull(bag.at(5));
        click(HOTBAR + 5);
        assertEquals(1, bag.at(5).amount);
        assertEquals(List.of(true, true), placed);
        assertEquals(36, box.search().size());
        assertEquals("tape", box.search().get(18).id);
        page("2/2");
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void revealsOnOtherPagesResyncAndNeverRetargetAHiddenCell() {
        var clock = box.clock(CATALOG, "crate");
        int time = 0;
        while (clock.revealed() < 1) clock.advance(++time, null);
        assertNotNull(box.preview(null, v -> draw(v, null)));
        click(26);
        var hidden = ticket();
        while (clock.revealed() < 2) clock.advance(++time, null);
        assertNotNull(box.preview(null, v -> draw(v, null)));
        assertEquals(hidden.id, ticket().id);
        assertNotEquals(hidden.revision, revision);
        var old = ticket();
        send(old, 0, SWAP, 4);
        while (clock.revealed() < 19) clock.advance(++time, null);
        assertNotNull(box.preview(null, v -> draw(v, null)));
        page("2/3");
        send(old, 0, SWAP, 4);
        send(old, 0, QUICK_MOVE, 1);
        tick();
        assertTrue(picked.isEmpty());
        assertTrue(projected.isAir());
        assertEquals(Material.CLOCK, item(1).material());
        click(0);
        assertEquals(List.of(18), picked);
    }

    @Test void preferenceChangeAndRivalRemovalCancelTheOldPageWithoutLosingPosition() {
        refresh();
        click(26);
        send(ticket(), 0, QUICK_MOVE, 1);
        tick();
        var old = ticket();
        assertEquals(5, projected.amount());
        StashPage.compact(player, false);
        refresh();
        assertEquals(45, player.getOpenInventory().getSize());
        assertTrue(projected.isAir());
        send(old, HOTBAR + 3, PICKUP, 0);
        tick();
        assertEquals(0, bag.used());
        StashPage.compact(player, true);
        refresh();
        page("2/3");
        send(ticket(), 0, QUICK_MOVE, 1);
        tick();
        var rival = new ArrayList<ItemRecord>();
        assertTrue(box.take(box.revision(), 18, rival));
        refresh();
        page("2/2");
        assertTrue(projected.isAir());
        assertEquals(5, rival.getFirst().amount);
        click(0);
        assertEquals(List.of(18), picked);
        assertEquals("tape", box.search().get(18).id);
    }
}
