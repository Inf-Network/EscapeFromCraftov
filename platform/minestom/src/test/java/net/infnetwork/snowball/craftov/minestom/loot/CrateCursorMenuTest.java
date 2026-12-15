package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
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

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Run real PLAY handlers against numbered windows without a listener socket. */
final class CrateCursorMenuTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final CrateMenu MENU = new CrateMenu(CATALOG);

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
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "Cursor"));
    private final Entity source = new Entity(EntityType.INTERACTION);
    private final Cargo bag = new Cargo(CATALOG, new Profile(player.getUuid(), "Cursor"), true);
    private final Crate box = new Crate(() -> List.of(new ItemRecord("screws", 3), new ItemRecord("tape", 1)));
    private final List<Boolean> results = new ArrayList<>();
    private final List<LootPickups.Find> finds = new ArrayList<>();
    private final LootPickups pickups = new LootPickups();
    private boolean accessible = true;

    CrateCursorMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
    }

    @AfterEach void close() { MENU.close(player); }

    private boolean show(Crate.View view) {
        return show(view, null);
    }

    private boolean show(Crate.View view, CrateCursor.@Nullable Choice resume) {
        var handoff = new SharedDeposit(box, 4).snapshot(bag);
        var keys = new CrateKeys(bag, handoff);
        var cursor = new CrateCursor(box, view, bag, keys, handoff, pickups, finds::addAll, CATALOG);
        return MENU.loot(player, "物资", view, source, () -> accessible, (i, mode) -> fail(), resume == null, null, null,
                new CrateMenu.CursorActions(cursor, resume, result -> {
                    results.add(result.moved());
                    if (result.remaining() != null) {
                        assertTrue(show(box.view(null, "crate", 0, new Random(1), 0), result.remaining()));
                    }
                }));
    }

    private void send(int version, int slot, boolean select) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                player.getOpenInventory().getWindowId(), version, (short) slot, (byte) (select ? 1 : 0),
                select ? QUICK_MOVE : PICKUP, Map.of(), ItemStack.Hash.AIR), connection);
    }

    private void right(int state, int slot) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                player.getOpenInventory().getWindowId(), state, (short) slot, (byte) 1,
                PICKUP, Map.of(), ItemStack.Hash.AIR), connection);
    }

    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }
    private int bottom() { return player.getOpenInventory().getSize() + 27 + 3; }
    private void open() { assertTrue(show(box.view(null, "crate", 0, new Random(1), 0))); }

    private void quick(int version, int slot, int button) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                player.getOpenInventory().getWindowId(), version, (short) slot, (byte) button,
                QUICK_CRAFT, Map.of(), ItemStack.Hash.AIR), connection);
    }

    private int begin() {
        open();
        send(revision, 0, true);
        tick();
        assertEquals(3, projected.amount());
        int version = revision;
        quick(version, -999, 4);
        quick(version, bottom(), 5);
        quick(version, bottom() + 1, 5);
        tick();
        assertEquals(0, bag.used());
        assertTrue(results.isEmpty());
        assertTrue(player.getInventory().getCursorItem().isAir());
        return version;
    }

    @Test void aSingleReportedCellTakesOneOnRightDragAndNoClientStackEscapesOnClose() {
        open();
        send(revision, 0, true);
        tick();
        int version = revision;
        quick(version, -999, 4);
        quick(version, bottom(), 5);
        quick(version, -999, 6);
        tick();
        assertEquals(1, bag.at(3).amount);
        assertEquals(2, projected.amount());
        assertEquals(2, box.search().getFirst().amount);
        assertTrue(player.getInventory().getCursorItem().isAir());
        MENU.close(player);
        assertTrue(player.getInventory().getCursorItem().isAir());
        for (var item : player.getInventory().getItemStacks()) assertTrue(item.isAir());
    }

    @Test void anOccupiedServerCursorInterruptsTheDragAndIsNeverConsumed() {
        int version = begin();
        player.getInventory().setCursorItem(ItemStack.of(Material.APPLE));
        quick(version, -999, 6);
        tick();
        assertTrue(results.isEmpty());
        assertEquals(Material.APPLE, player.getInventory().getCursorItem().material());
        player.getInventory().setCursorItem(ItemStack.AIR);
        quick(version, -999, 6);
        tick();
        assertEquals(0, bag.used());
        assertEquals(0, box.revision());
    }

    @Test void releaseCommitsOnlyOnceEvenWithRepeatedPackets() {
        int version = begin();
        quick(version, -999, 6);
        quick(version, -999, 6);
        tick();
        assertEquals(List.of(true), results);
        assertEquals(1, bag.at(3).amount);
        assertEquals(1, bag.at(4).amount);
        assertEquals(1, box.search().getFirst().amount);
        assertEquals(1, box.revision());
        assertEquals(1, finds.size());
        assertNotEquals(version, revision);
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void newWindowEvenWithTheSameSelectionCannotInheritAnUnfinishedGesture() {
        int version = begin();
        quick(version, -999, 6);
        MENU.close(player);
        open();
        send(revision, 0, true);
        tick();
        quick(revision, -999, 6);
        tick();
        assertTrue(results.isEmpty());
        assertEquals(0, box.revision());
        assertEquals(0, bag.used());
    }

    @Test void mixedButtonsInvalidStagesAndInterleavedStalePacketsDiscardThePath() {
        int version = begin();
        for (int[] packet : List.of(new int[]{version, -999, 2}, new int[]{version, bottom(), 5},
                new int[]{version, 0, 5}, new int[]{version, -999, 10}, new int[]{version + 1, -999, 6})) {
            quick(packet[0], packet[1], packet[2]);
            quick(version, -999, 6);
            tick();
            assertTrue(results.isEmpty());
            assertEquals(0, bag.used());
            quick(version, -999, 4);
            quick(version, bottom(), 5);
            quick(version, bottom() + 1, 5);
            tick();
        }
        accessible = false;
        quick(version, -999, 6);
        tick();
        assertEquals(0, box.revision());
        assertTrue(results.isEmpty());
    }

    @Test void revealKeepsTheSelectionButRetiresThePreviousPath() {
        int version = begin();
        open();
        assertNotEquals(version, revision);
        quick(revision, -999, 6);
        tick();
        assertTrue(results.isEmpty());
        assertEquals(3, projected.amount());
        assertEquals(0, bag.used());
    }

    @Test void aRemovedSharedSlotCannotTransferItsSuccessorOnRelease() {
        int version = begin();
        var rival = new ArrayList<ItemRecord>();
        assertTrue(box.take(box.revision(), 0, rival));
        quick(version, -999, 6);
        tick();
        assertEquals(List.of(false), results);
        assertEquals(0, bag.used());
        assertEquals(3, rival.getFirst().amount);
        assertEquals("tape", box.search().getFirst().id);
        assertTrue(finds.isEmpty());
    }

    @Test void consecutiveSinglesRejectQueuedAndLateClicksThenCancelOnTheOriginalCell() {
        open();
        var window = player.getOpenInventory();
        int initial = revision;
        send(initial, 0, true);
        tick();
        int first = revision;
        right(first, bottom());
        right(first, bottom() + 1);
        tick();
        assertEquals(List.of(true), results);
        assertEquals(1, bag.at(3).amount);
        assertNull(bag.at(4));
        assertSame(window, player.getOpenInventory());
        assertNotEquals(initial, revision);
        assertNotEquals(first, revision);
        int second = revision;
        right(first, bottom() + 2);
        right(second, bottom() + 1);
        tick();
        assertNotEquals(second, revision);
        assertEquals(1, bag.at(4).amount);
        assertEquals(1, box.search().getFirst().amount);
        assertEquals(1, finds.stream().distinct().count());
        send(revision, 0, false);
        right(revision, bottom() + 2);
        tick();
        right(revision, bottom() + 2);
        tick();
        assertNull(bag.at(5));
        assertEquals(List.of(true, true), results);
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void closeDuringDistributionKeepsTheCommittedPieceAndDropsThePendingClick() {
        open();
        send(revision, 0, true);
        tick();
        right(revision, bottom());
        tick();
        right(revision, bottom() + 1);
        MENU.close(player);
        open();
        tick();
        right(revision, bottom() + 1);
        tick();
        assertEquals(List.of(true), results);
        assertEquals(1, bag.at(3).amount);
        assertNull(bag.at(4));
        assertEquals(2, box.search().getFirst().amount);
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void selectingAndCancellingInvalidateQueuedClicksAndOnlyProjectTheCursor() {
        open();
        int original = revision;
        send(original, 0, true);
        send(original, bottom(), false);
        tick();
        int selected = revision;
        assertEquals(3, projected.amount());
        assertTrue(player.getInventory().getCursorItem().isAir());
        assertNotEquals(original, selected);
        send(selected, 0, false);
        send(selected, bottom(), false);
        tick();
        assertNotEquals(selected, revision);
        send(selected, bottom(), false);
        tick();
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
        assertEquals(0, bag.used());
        assertTrue(results.isEmpty());
        assertEquals(0, box.revision());
    }

    @Test void shiftRightReselectsWithoutExchangingOrDepositingTheCarryStack() {
        assertTrue(bag.accept(new ItemRecord("battery", 1), -1));
        var carried = bag.at(3);
        assertTrue(bag.shareable(3, carried));
        player.getInventory().setItemStack(3, ItemStack.of(Material.PAPER));
        open();
        var original = box.search();
        send(revision, bottom(), false);
        tick();
        int selected = revision;
        send(selected, 0, true);
        send(selected, 1, false); // A queued destination for the old selection must expire.
        tick();
        assertSame(carried, bag.at(3));
        assertEquals(original, box.search());
        assertEquals(0, box.revision());
        assertNotEquals(selected, revision);
        assertTrue(results.isEmpty());
        assertTrue(finds.isEmpty());
        send(revision, 0, true); // Cancel the new source, then select the carry cell again.
        tick();
        send(revision, bottom(), false);
        tick();
        send(revision, 4, true); // Empty padding is never a Shift+right deposit target.
        tick();
        assertSame(carried, bag.at(3));
        assertEquals(original, box.natural(box.search()));
        assertEquals(0, box.revision());
        assertTrue(results.isEmpty());
        assertTrue(finds.isEmpty());
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void shiftRightOnPrivateRewardOnlyChangesSelectionUntilAnOrdinaryClick() {
        var profile = new Profile(player.getUuid(), "Cursor");
        profile.luck.jackpots.put("master_chip", 1000);
        var luck = new PersonalLuck(CATALOG, profile.uuid, "raid", "NORMAL", 0, profile.luck);
        assertTrue(bag.accept(new ItemRecord("battery", 1), -1));
        var carried = bag.at(3);
        assertTrue(bag.shareable(3, carried));
        player.getInventory().setItemStack(3, ItemStack.of(Material.PAPER));
        var view = box.view(luck, "crate", 0, new Random(3), 1);
        assertTrue(show(view));
        var reward = view.items().get(2);
        var publicItems = box.search();
        send(revision, bottom(), false);
        tick();
        for (int slot : new int[]{2, 0, 2}) {
            int old = revision;
            send(old, slot, true);
            tick();
            assertNotEquals(old, revision);
            assertSame(carried, bag.at(3));
            assertEquals(1, bag.used());
            assertEquals(publicItems, box.search());
            assertSame(reward, box.view(luck, "crate", 0, new Random(3), 2).items().get(2));
            assertEquals(1, luck.searches());
            assertTrue(results.isEmpty());
            assertTrue(finds.isEmpty());
        }
        send(revision, bottom() + 1, false);
        tick();
        assertEquals(List.of(true), results);
        assertEquals(reward.uid, bag.at(4).uid);
        assertSame(carried, bag.at(3));
        assertEquals(publicItems, box.search());
        assertEquals(publicItems, box.view(luck, "crate", 0, new Random(3), 3).items());
        assertEquals(List.of(new LootPickups.Find(reward.id, "uid:" + reward.uid)), finds);
        assertEquals(1, luck.searches());
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void closeLostAccessAndAnOccupiedCursorInvalidateDestinationClicks() {
        for (int i = 0; i < 3; i++) {
            open();
            send(revision, 0, true);
            tick();
            send(revision, bottom(), false);
            if (i == 0) MENU.close(player);
            if (i == 1) accessible = false;
            if (i == 2) player.getInventory().setCursorItem(ItemStack.of(Material.PAPER));
            tick();
            assertEquals(0, bag.used());
            assertEquals(3, box.search().getFirst().amount);
            assertTrue(results.isEmpty());
            accessible = true;
            player.getInventory().setCursorItem(ItemStack.AIR);
            MENU.close(player);
        }
    }

    @Test void revealKeepsTheOriginalSelectionButNeverAcceptsAHiddenTargetOrItsDelayedClick() {
        assertTrue(bag.accept(new ItemRecord("battery", 1), -1));
        player.getInventory().setItemStack(3, ItemStack.of(Material.PAPER));
        var clock = box.clock(CATALOG, "crate");
        int time = 0;
        while (clock.revealed() == 0) clock.advance(++time, null);
        assertNotNull(box.preview(null, this::show));
        send(revision, bottom(), false);
        tick();
        int old = revision;
        send(old, 1, false);
        tick();
        assertTrue(results.isEmpty());
        send(old, 1, false);
        while (!clock.ready()) clock.advance(++time, null);
        open();
        tick();
        assertNotEquals(old, revision);
        send(old, 1, false);
        tick();
        assertTrue(results.isEmpty());
        assertEquals("battery", bag.at(3).id);
        send(revision, 1, false);
        tick();
        assertEquals(List.of(true), results);
        assertEquals("tape", bag.at(3).id);
        assertEquals("battery", box.search().get(1).id);
        assertTrue(projected.isAir());
        assertTrue(player.getInventory().getCursorItem().isAir());
    }
}
