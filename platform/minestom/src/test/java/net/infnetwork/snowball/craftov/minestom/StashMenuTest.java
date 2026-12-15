package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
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
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Use real window IDs and defer successful completion to exercise stale clicks during I/O. */
final class StashMenuTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Map<Player, Cargo> bags = new HashMap<>();
    private static final Map<Player, Profile> owners = new HashMap<>();
    private static final Map<Player, List<Trade>> pending = new HashMap<>();
    private static final CargoMenu menu = new CargoMenu(CATALOG, bags::get,
            (p, cargo) -> cargo.saveLobby(owners.get(p)), p -> false);

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        menu.stash(owners::get, (player, order, done) -> pending.get(player).add(order));
        menu.install();
    }

    private int carryState, panelState;
    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof WindowItemsPacket full && full.windowId() != 0) panelState = full.stateId();
            if (packet instanceof WindowItemsPacket full && full.windowId() == 0) carryState = full.stateId();
            if (packet instanceof SetSlotPacket slot && slot.windowId() == 0) carryState = slot.stateId();
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new SquadPlayer(connection, new GameProfile(UUID.randomUUID(), "StashTest"), new InventoryIcons(CATALOG));
    private final Profile profile = new Profile(player.getUuid(), "StashTest");
    private final List<Trade> submitted = new ArrayList<>();
    private final Cargo bag;

    StashMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        for (int i = 0; i < 24; i++) profile.stash.add(new ItemRecord("tape", 1));
        profile.stash.add(new ItemRecord("pack_1", 1));
        profile.stash.add(new ItemRecord("screws", 1));
        bag = new Cargo(CATALOG, profile, false);
        owners.put(player, profile);
        bags.put(player, bag);
        pending.put(player, submitted);
        menu.open(player, CargoMenu.View.STASH);
    }

    @AfterEach void close() {
        menu.close(player);
        bags.remove(player);
        owners.remove(player);
        pending.remove(player);
    }

    @Test void evenAnEmptyCategoryShowsOnlyTheStashNotTheRestOfTheAccount() {
        profile.money = 999999;
        profile.secure.add(new ItemRecord("gold_bar", 1));
        profile.mailbox.add(new ItemRecord("battery", 1));
        profile.claims.add(new Profile.Claim(new ItemRecord("pack_1", 1), Long.MAX_VALUE));
        profile.loadout.put(3, new ItemRecord("screws", 1));
        var stash = profile.stash;
        bags.put(player, new Cargo(CATALOG, profile, false));
        menu.open(player, CargoMenu.View.STASH);
        click(3);
        var window = assertInstanceOf(Inventory.class, player.getOpenInventory());
        assertTrue(window.getItemStack(9).isAir());
        var plain = PlainTextComponentSerializer.plainText();
        assertEquals("仓库 26/120 · ◈1.41万", plain.serialize(window.getTitle()));
        assertEquals("仓库总价值 ◈14,100", plain.serialize(window.getItemStack(49).get(DataComponents.CUSTOM_NAME)));
        assertSame(stash, profile.stash);
        assertEquals(999999, profile.money);
        assertEquals(1, profile.claims.size());
        assertTrue(submitted.isEmpty());
    }

    @Test void selectionFollowsIdentitiesAcrossPagesTabsAndSortsAndOnlyOneOrderLeaves() {
        click(9, true, false);
        assertTrue(picked(9));
        click(53);
        click(47);
        click(10);
        assertTrue(picked(10));
        click(6);
        assertTrue(picked(9));
        click(46);
        click(0);
        assertEquals("craftov:pack_1", model(9));
        assertTrue(picked(10));
        assertFalse(picked(11));
        int old = window();
        send(old, 48, false, false);
        send(old, 48, false, false);
        tick();
        assertTrue(submitted.isEmpty());
        assertEquals("craftov:ui/info_sell_confirm", model(48));
        send(old, 48, false, false);
        int armed = window();
        send(armed, 48, false, false);
        send(armed, 48, false, false);
        tick();
        click(48);
        click(9, false, true);
        assertEquals(1, submitted.size());
        assertTrue(submitted.getFirst().result().message().contains("◈413"));
        assertEquals(26, profile.stash.size());
        assertEquals(26, bag.stash().size());
        assertNull(bag.at(Cargo.PACK));
    }

    @Test void timeoutSurvivesNavigationAndTheNextClickOnlyRearms() {
        click(9, true, true);
        click(48);
        click(53);
        assertEquals("craftov:ui/info_sell_confirm", model(48));
        for (int i = 1; i < StashActions.CONFIRM_TICKS; i++) tick();
        assertEquals("craftov:ui/icon_sell", model(48));
        click(48);
        assertTrue(submitted.isEmpty());
        assertEquals("craftov:ui/info_sell_confirm", model(48));
        click(47, false, true);
        click(48);
        assertTrue(submitted.isEmpty());
        click(45);
        assertFalse(picked(9));
    }

    @Test void rightClickStillEquipsAndInventoryChangesCancelTheQuote() {
        click(47);
        click(9);
        click(48);
        click(53);
        click(9, false, true);
        assertEquals("pack_1", bag.at(Cargo.PACK).id);
        assertEquals("craftov:ui/icon_sell", model(48));
        click(48);
        assertTrue(submitted.isEmpty());
        click(42);
        assertNull(bag.at(Cargo.PACK));
        assertEquals("craftov:ui/icon_sell", model(48));
        click(45);
        assertTrue(picked(9));
        click(9);
        assertFalse(picked(9));
    }

    @Test void closingOrReplacingAWindowDoesNotConfirmQueuedSales() {
        click(9, true, false);
        click(48);
        send(window(), 48, false, false);
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientCloseWindowPacket(window()), connection);
        tick();
        menu.open(player, CargoMenu.View.STASH);
        assertFalse(picked(9));
        click(9, true, false);
        click(48);
        send(window(), 48, false, false);
        bags.put(player, new Cargo(CATALOG, profile, false));
        tick();
        assertTrue(submitted.isEmpty());
    }

    private Cargo partial(Profile owner) {
        owner.loadout.clear();
        owner.loadout.put(3, new ItemRecord("screws", 4));
        for (int slot = 4; slot <= 7; slot++) owner.loadout.put(slot, new ItemRecord("tape", 5));
        owner.stash.clear();
        owner.stash.add(new ItemRecord("screws", 5));
        owner.stash.add(new ItemRecord("screws", 5));
        var shown = new Cargo(CATALOG, owner, false);
        owners.put(player, owner);
        bags.put(player, shown);
        menu.open(player, CargoMenu.View.STASH);
        return shown;
    }

    @Test void delayedStackClickMustStillMatchTheSourceAndTheLoadout() {
        for (int i = 0; i < 7; i++) {
            var shown = partial(profile);
            send(window(), 9, false, false);
            switch (i) {
                case 0 -> profile.stash.set(0, profile.stash.getFirst().copy());
                case 1 -> profile.stash.getFirst().amount--;
                case 2 -> shown.stash().getFirst().extraJson = "{\"bound\":true}";
                case 3 -> profile.loadout.put(3, profile.loadout.get(3).copy());
                case 4 -> shown.at(3).amount--;
                case 5 -> menu.open(player, CargoMenu.View.STASH);
                case 6 -> menu.close(player);
            }
            tick();
            assertTrue(submitted.isEmpty());
            assertEquals(4, profile.loadout.get(3).amount);
            assertEquals(5, shown.stash().getFirst().amount);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void partialTopUpPublishesBothSidesOnceOrRestoresTheOriginals(boolean fail, @TempDir Path root) throws Exception {
        var id = player.getUuid();
        var file = root.resolve("minestom-data/players/" + id + ".json");
        var blocked = file.resolveSibling(file.getFileName() + ".unsaved");
        try (var store = ProfileStore.open(root, 5000)) {
            var owner = store.load(id, "StashTest").join();
            var shown = partial(owner);
            store.save(owner).join();
            var before = Files.readAllBytes(file);
            var stash = owner.stash;
            var loadout = owner.loadout;
            var other = stash.getLast();
            int page = window();
            send(page, 9, false, false);
            send(page, 10, false, false);
            tick();
            send(page, 9, false, true);
            tick();
            assertEquals(1, submitted.size());
            Trade order = submitted.getFirst();
            assertTrue(order.result().message().contains("已取出 1 件，原叠剩余 4 件"));
            assertEquals(4, owner.loadout.get(3).amount);
            assertEquals(5, owner.stash.getFirst().amount);
            if (fail) {
                Files.createFile(blocked);
                assertThrows(CompletionException.class, () -> order.commit(owner, store, this).join());
                assertArrayEquals(before, Files.readAllBytes(file));
                assertSame(stash, owner.stash);
                assertSame(loadout, owner.loadout);
            } else {
                order.commit(owner, store, this).join();
                assertEquals(5, owner.loadout.get(3).amount);
                assertEquals(4, owner.stash.getFirst().amount);
            }
            assertThrows(CompletionException.class, () -> order.commit(owner, store, this).join());
            assertSame(other, owner.stash.getLast());
            assertEquals(4, shown.at(3).amount);
            assertEquals(5, shown.stash().getFirst().amount);
            if (fail) {
                assertThrows(CompletionException.class, () -> store.load(id, "StashTest").join());
                assertTrue(assertThrows(IOException.class, store::close).getMessage().contains(id.toString()));
            }
        }
        if (fail) Files.delete(blocked);
        try (var reopened = ProfileStore.open(root, 5000)) {
            var saved = reopened.load(id, "StashTest").join();
            assertEquals(fail ? 4 : 5, saved.loadout.get(3).amount);
            assertEquals(fail ? 5 : 4, saved.stash.getFirst().amount);
            assertEquals(5, saved.stash.getLast().amount);
        }
    }

    private Cargo packed() {
        var pack = new ItemRecord("pack_2", 1);
        pack.contents = List.of(new ItemRecord("screws", 3));
        profile.stash.set(0, pack);
        profile.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        profile.loadout.put(18, new ItemRecord("tape", 1));
        var shown = new Cargo(CATALOG, profile, false);
        bags.put(player, shown);
        menu.open(player, CargoMenu.View.STASH);
        return shown;
    }

    @Test void deferredCarrierClickRejectsReplacedGearAndInPlaceEditsToEitherTree() {
        for (int i = 0; i < 4; i++) {
            var shown = packed();
            send(window(), 9, false, true);
            switch (i) {
                case 0 -> shown.at(18).amount++;
                case 1 -> shown.stash().getFirst().contents.getFirst().extraJson = "{\"old\":1}";
                case 2 -> profile.stash.getFirst().contents.getFirst().amount++;
                case 3 -> profile.loadout.put(18, profile.loadout.get(18).copy());
            }
            tick();
            assertTrue(submitted.isEmpty());
            assertEquals("pack_1", shown.at(Cargo.PACK).id);
            assertEquals("pack_1", profile.loadout.get(Cargo.PACK).id);
        }
    }

    @Test void duplicatePackedSwapsStageOnceWithoutPublishingBeforeSave() {
        var shown = packed();
        int id = window();
        send(id, 9, false, false);
        send(id, 9, false, true);
        tick();
        send(id, 9, false, true);
        tick();
        assertEquals(1, submitted.size());
        assertEquals("pack_1", shown.at(Cargo.PACK).id);
        assertEquals("pack_1", profile.loadout.get(Cargo.PACK).id);
        assertEquals("pack_2", profile.stash.getFirst().id);
    }

    @Test void mailboxGearUsesTheSameDeferredTransactionAndRejectsOldContents() {
        var shown = packed();
        menu.open(player, CargoMenu.View.MAIL);
        int first = window();
        send(first, 42, false, false);
        shown.at(18).extraJson = "{\"old\":true}";
        tick();
        assertTrue(submitted.isEmpty());
        assertNotNull(shown.at(Cargo.PACK));
        assertEquals(first, window());

        shown = packed();
        menu.open(player, CargoMenu.View.MAIL);
        int current = window();
        send(first, 42, false, false);
        send(current, 42, false, false);
        send(current, 42, false, true);
        tick();
        assertEquals(1, submitted.size());
        assertTrue(submitted.getFirst().result().changed());
        assertEquals(current, window());
        assertNotNull(shown.at(Cargo.PACK));
        assertNotNull(profile.loadout.get(Cargo.PACK));
        assertEquals(26, profile.stash.size());
    }

    private void shiftPack(int state) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                0, state, (short) 8, (byte) 0, QUICK_MOVE, Map.of(), ItemStack.Hash.AIR), connection);
    }

    @Test void windowZeroRejectsQueuedAndLateShiftsEvenWhenTheReplacementLooksIdentical() {
        var original = packed();
        menu.close(player);
        menu.render(player, original);
        int previous = carryState;
        shiftPack(previous);
        profile.loadout.get(18).uid = "new-owner";
        var replacement = new Cargo(CATALOG, profile, false);
        bags.put(player, replacement);
        menu.render(player, replacement);
        tick();
        assertTrue(submitted.isEmpty());
        int next = carryState;
        shiftPack(previous);
        shiftPack(0);
        tick();
        assertTrue(submitted.isEmpty());
        assertTrue(next > 0 && previous > 0);
        assertNotEquals(previous, next);
        assertEquals(next, carryState);
        assertEquals("new-owner", replacement.at(18).uid);
        shiftPack(next);
        tick();
        assertEquals(1, submitted.size());
        assertTrue(submitted.getFirst().result().changed());
    }

    @Test void swapHandPricesOnlyTheDisplayedEntryAndCancelsAnArmedSale() {
        var quoted = new ArrayList<StashListing>();
        var returns = new ArrayList<Runnable>();
        var local = new CargoMenu(CATALOG, bags::get, (p, cargo) -> fail(), p -> false);
        local.stash(owners::get, (p, trade, redraw) -> fail());
        local.pricing((player, source, back) -> {
            quoted.add(source);
            returns.add(back);
            player.closeInventory();
        });
        local.install();
        local.open(player, CargoMenu.View.STASH);
        click(6);
        click(53);
        assertEquals("craftov:screws", model(9));
        click(9, true, false);
        click(48);
        assertEquals("craftov:ui/info_sell_confirm", model(48));
        int prior = window();
        for (int slot : new int[]{45, 50, 54, 9, 9}) {
            MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                    prior, 0, (short) slot, (byte) 40, SWAP, Map.of(), ItemStack.Hash.AIR), connection);
        }
        tick();
        assertEquals(1, quoted.size());
        assertEquals(25, quoted.getFirst().index());
        assertTrue(quoted.getFirst().matches(profile));
        returns.getFirst().run();
        assertTrue(picked(9));
        assertEquals("craftov:screws", model(9));
        assertEquals("craftov:ui/icon_sell", model(48));
        assertEquals(26, profile.stash.size());
        local.close(player);
    }

    @Test void compactPagesKeepTheAnchorAndSelectionButNeverAnArmedSale() {
        click(25);
        assertEquals(27, player.getOpenInventory().getSize());
        assertTrue(panelState > 0);
        click(26);
        click(0, true, false);
        assertTrue(picked(0));
        click(21);
        assertEquals("minecraft:lime_dye", model(21));
        click(8);
        assertEquals(54, player.getOpenInventory().getSize());
        assertTrue(picked(27));
        assertEquals("craftov:ui/icon_sell", model(48));
        click(25);
        assertTrue(picked(0));
        click(26);
        assertEquals("craftov:pack_1", model(0));
        assertEquals("craftov:screws", model(1));
        click(17);
        click(17);
        assertEquals("craftov:pack_1", model(0));
        click(17);
        click(4);
        assertEquals("craftov:pack_1", model(0));
        assertTrue(player.getOpenInventory().getItemStack(1).isAir());
        assertTrue(submitted.isEmpty());
        assertEquals(26, profile.stash.size());
    }

    @Test void compactCarrierSwapsStillCheckTheVisibleTreeAndRetireBeforeSaving() {
        var shown = packed();
        click(25);
        send(window(), 0, false, true);
        profile.stash.getFirst().contents.getFirst().amount++;
        tick();
        assertTrue(submitted.isEmpty());
        profile.stash.getFirst().contents.getFirst().amount--;
        send(window(), 0, false, true);
        send(window(), 0, false, true);
        send(window(), 8, false, false);
        tick();
        assertEquals(1, submitted.size());
        assertEquals(27, player.getOpenInventory().getSize());
        assertEquals("pack_1", shown.at(Cargo.PACK).id);
        assertEquals("pack_2", profile.stash.getFirst().id);
    }

    @Test void compactPickerHasNoCarryActionsAndBothSubpagesReturnToCompactStash() {
        var shown = partial(profile);
        click(25);
        click(17);
        int picker = window();
        click(27 + 27 + 3);
        click(27 + 27 + 3, true, false);
        click(0, true, false);
        assertEquals(picker, window());
        assertEquals(4, shown.at(3).amount);
        assertEquals(2, shown.stash().size());
        click(17);
        click(23);
        assertEquals(27, player.getOpenInventory().getSize());
        assertEquals("minecraft:hopper", model(21));
        click(22);
        assertEquals(27, player.getOpenInventory().getSize());
        click(24);
        assertEquals(27, player.getOpenInventory().getSize());
        assertEquals("minecraft:black_stained_glass_pane", model(3));
        click(22);
        assertEquals(27, player.getOpenInventory().getSize());
        click(0);
        assertEquals(1, submitted.size());
    }

    @Test void securePagesLeaveTheLastRowFreeAndClampAfterRemoval() {
        for (boolean small : new boolean[]{true, false}) {
            int capacity = small ? 18 : 45;
            for (int n : new int[]{0, 1, capacity, capacity + 1, 90, 10000}) {
                var first = CargoMenu.SecurePage.of(n, n, -1, small);
                var last = CargoMenu.SecurePage.of(n, n, Integer.MAX_VALUE, small);
                assertEquals(0, first.index());
                assertEquals(capacity, first.size());
                assertEquals(Math.max(1, Math.ceilDiv(n, capacity)), last.pages());
                assertEquals(last.pages() - 1, last.index());
            }
        }
    }

    @Test void hugeLegacyStackKeepsTheExactCapacityOnTheCompactButton() {
        var item = new ItemRecord("screws", 50000);
        profile.secure.add(item);
        var shown = new Cargo(CATALOG, profile, false);
        bags.put(player, shown);
        menu.open(player, CargoMenu.View.STASH);
        click(25);
        click(24);
        var window = assertInstanceOf(Inventory.class, player.getOpenInventory());
        var plain = PlainTextComponentSerializer.plainText();
        assertEquals("安全箱 9999+/3 · 超容", plain.serialize(window.getTitle()));
        assertEquals("安全箱 · 10000/3 格", plain.serialize(window.getItemStack(24).get(DataComponents.CUSTOM_NAME)));
        assertEquals(50000, shown.secure().getFirst().amount);
        assertTrue(submitted.isEmpty());
    }

    @Test void shortSecureLastCellIsAnItemAndOldPagesCannotRemoveTheNextOne() {
        for (int i = 0; i < 19; i++) profile.secure.add(new ItemRecord("legacy_" + i, 1));
        var shown = new Cargo(CATALOG, profile, false);
        bags.put(player, shown);
        menu.open(player, CargoMenu.View.STASH);
        click(25);
        click(24);
        assertTrue(panelState > 0);
        assertEquals("minecraft:barrier", model(17));
        int old = window();
        click(26);
        send(old, 17, false, false);
        tick();
        assertEquals(19, shown.secure().size());
        click(0);
        assertEquals("legacy_18", shown.mailbox().getFirst().id);
        assertTrue(player.getOpenInventory().getItemStack(18).isAir());
        assertTrue(player.getOpenInventory().getItemStack(26).isAir());
        click(17);
        assertEquals("legacy_17", shown.mailbox().getLast().id);
        assertEquals(17, shown.secure().size());
        assertEquals(2, shown.mailbox().size());
    }

    @Test void compactMailboxGearUsesTheOriginalSaveBarrier() {
        var shown = packed();
        click(25);
        click(23);
        assertEquals("craftov:pack_1", model(16));
        send(window(), 16, false, false);
        shown.at(18).extraJson = "{\"different\":true}";
        tick();
        assertTrue(submitted.isEmpty());
        shown = packed();
        click(23);
        send(window(), 16, false, false);
        send(window(), 16, false, true);
        tick();
        assertEquals(1, submitted.size());
        assertTrue(submitted.getFirst().result().changed());
        assertNotNull(shown.at(Cargo.PACK));
        assertNotNull(profile.loadout.get(Cargo.PACK));
    }

    private int window() { return player.getOpenInventory().getWindowId(); }
    private String model(int slot) { return player.getOpenInventory().getItemStack(slot).get(DataComponents.ITEM_MODEL); }
    private boolean picked(int slot) { return Boolean.TRUE.equals(player.getOpenInventory().getItemStack(slot).get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)); }
    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }
    private void click(int slot) { click(slot, false, false); }
    private void click(int slot, boolean shift, boolean right) { send(window(), slot, shift, right); tick(); }
    private void send(int window, int slot, boolean shift, boolean right) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                window, panelState, (short) slot, (byte) (right ? 1 : 0), shift ? QUICK_MOVE : PICKUP, Map.of(), ItemStack.Hash.AIR), connection);
    }
}
