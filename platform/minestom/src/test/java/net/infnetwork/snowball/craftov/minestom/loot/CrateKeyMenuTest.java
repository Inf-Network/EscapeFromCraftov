package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Run real PLAY handlers against numbered windows without a listener socket. */
final class CrateKeyMenuTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final CrateMenu MENU = new CrateMenu(CATALOG);

    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        MENU.install();
    }

    private int revision, syncs;
    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof WindowItemsPacket full && full.windowId() > 0) {
                revision = full.stateId();
                syncs++;
            }
            if (packet instanceof SetSlotPacket slot && slot.windowId() > 0) revision = slot.stateId();
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "Keys"));
    private final Entity source = new Entity(EntityType.INTERACTION);
    private final List<Integer> picked = new ArrayList<>();
    private boolean accessible = true;

    CrateKeyMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
    }

    @AfterEach void close() { MENU.close(player); }

    private boolean show(Crate.View view) {
        return MENU.loot(player, "物资", view, source, () -> accessible, (i, mode) -> fail(), true, null,
                (i, key, bottom) -> {
                    assertFalse(bottom);
                    assertEquals(4, key);
                    picked.add(i);
                });
    }

    private void open(int size) {
        var box = new Crate(() -> Collections.nCopies(size, new ItemRecord("tape", 1)));
        assertTrue(show(box.view(null, "crate", 0, new Random(1), 0)));
    }

    private int id() { return player.getOpenInventory().getWindowId(); }
    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }
    private void press(int state, int slot, int button) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(id(), state,
                (short) slot, (byte) button, SWAP, Map.of(), ItemStack.Hash.AIR), connection);
    }

    @Test void closingOrLosingAccessOrPickingUpACursorCancelsQueuedKey() {
        open(1);
        press(revision, 0, 4);
        MENU.close(player);
        tick();
        open(1);
        press(revision, 0, 4);
        accessible = false;
        tick();
        accessible = true;
        press(revision, 0, 4);
        player.getInventory().setCursorItem(ItemStack.of(Material.PAPER));
        tick();
        assertEquals(Material.PAPER, player.getInventory().getCursorItem().material());
        assertTrue(picked.isEmpty());
    }

    @Test void navigationAndTakeAllCannotBeNumberedAndPageOffsetIsAppliedOnce() {
        open(56);
        int first = id();
        for (int slot : new int[]{45, 49, 53}) press(revision, slot, 4);
        tick();
        assertTrue(picked.isEmpty());
        assertEquals(first, id());
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(id(), revision,
                (short) 53, (byte) 0, PICKUP, Map.of(), ItemStack.Hash.AIR), connection);
        tick();
        assertNotEquals(first, id());
        press(revision, 2, 4);
        tick();
        assertEquals(List.of(47), picked);
    }

    @Test void newlyRevealedCellCannotConsumeAnOlderKeyOnTheSameWindow() {
        var box = new Crate(() -> List.of(new ItemRecord("screws", 1), new ItemRecord("tape", 1)));
        var clock = box.clock(CATALOG, "crate");
        int t = 0;
        while (clock.revealed() < 1) clock.advance(++t, null);
        assertNotNull(box.preview(null, this::show));
        int old = revision, first = id();
        press(old, 1, 4);
        while (!clock.ready()) clock.advance(++t, null);
        assertNotNull(box.open(null, "crate", 0, new Random(2), 0, this::show));
        assertEquals(first, id());
        assertNotEquals(old, revision);
        press(old, 1, 4);
        tick();
        assertTrue(picked.isEmpty());
        press(revision, 1, 4);
        tick();
        assertEquals(List.of(1), picked);
    }

    @Test void reusedWindowIdRejectsBothZeroAndOlderPositiveRevisions() {
        open(1);
        int original = id();
        assertEquals(0, revision);
        for (int cycle = 1; cycle <= 2; cycle++) {
            for (int n = 0; n < 127; n++) {
                MENU.close(player);
                open(1);
            }
            assertEquals(original, id());
            assertEquals(cycle, revision);
            int before = syncs;
            for (int old = 0; old < cycle; old++) press(old, 0, 4);
            tick();
            assertTrue(picked.isEmpty());
            assertTrue(syncs > before);
            assertEquals(cycle, revision);
        }
        press(revision, 0, 4);
        tick();
        assertEquals(List.of(0), picked);
    }
}
