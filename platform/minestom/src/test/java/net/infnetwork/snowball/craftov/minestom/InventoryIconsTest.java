package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.CrateMenu;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SetCursorItemPacket;
import net.minestom.server.network.packet.server.play.SetPlayerInventorySlotPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.ClientLink.Phase.*;
import static net.minestom.server.component.DataComponents.*;
import static org.junit.jupiter.api.Assertions.*;

/** Capture outgoing inventory packets from independent viewers of the same server stacks. */
final class InventoryIconsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final InventoryIcons ICONS = new InventoryIcons(CATALOG);
    private static final Map<String, String> FALLBACK = Map.of(
            "ui/search_active", "clock", "ui/search_hidden", "gray_stained_glass_pane", "ui/info_take_all", "hopper",
            "tape", "string", "screws", "iron_nugget", "quantum_cpu", "amethyst_shard");

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Viewer extends PlayerConnection {
        private final List<SendablePacket> sent = new ArrayList<>();
        private final ClientLink link = new ClientLink();
        private final SquadPlayer player;

        Viewer(UUID id) {
            player = new SquadPlayer(this, new GameProfile(id, "IconTest"), ICONS);
            setPlayer(player);
            setClientState(ConnectionState.PLAY);
            setServerState(ConnectionState.PLAY);
        }

        @Override public void sendPacket(SendablePacket packet) { sent.add(packet); }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }

        WindowItemsPacket window() { return assertInstanceOf(WindowItemsPacket.class, sent.getLast()); }

        ItemStack cursor(ItemStack original) {
            player.sendPacket(new SetCursorItemPacket(original));
            return assertInstanceOf(SetCursorItemPacket.class, sent.getLast()).itemStack();
        }
    }

    private static ItemStack stack(String model) {
        return ItemStack.of(Material.PAPER, 3).with(ITEM_MODEL, model)
                .withCustomName(Component.text("物资")).withLore(List.of(Component.text("数量 3")))
                .with(ENCHANTMENT_GLINT_OVERRIDE, true);
    }

    @Test void requiresVersionOneAndARecognizedStateOnThisConnection() {
        for (byte[] invalid : List.of(new byte[0], new byte[]{0}, new byte[]{2}, new byte[]{-1}, new byte[]{1, 0})) {
            assertFalse(ClientLink.supported(invalid));
        }
        assertTrue(ClientLink.supported(new byte[]{1}));
        var viewer = new Viewer(UUID.randomUUID());
        var player = viewer.player;
        var link = viewer.link;
        var item = stack("craftov:tape");
        link.offer(player);
        link.enableIcons(player, 1);
        assertEquals("minecraft:string", viewer.cursor(item).get(ITEM_MODEL));
        link.update(player, ENTRY);
        link.accept(player);
        link.enableIcons(player, 1);
        link.update(player, RAID);
        assertEquals("minecraft:string", viewer.cursor(item).get(ITEM_MODEL), "never queue an early capability");
        link.enableIcons(player, 1);
        assertEquals("craftov_enhancement:tape", viewer.cursor(item).get(ITEM_MODEL));
        assertFalse(link.drawsHud(player, 1));
        link.acknowledge(1, 1);
        link.stopHud(player);
        link.update(player, LOBBY);
        assertEquals("craftov_enhancement:tape", viewer.cursor(item).get(ITEM_MODEL));
        var next = new Viewer(player.getUuid());
        next.link.accept(next.player);
        next.link.acknowledge(1, 1);
        next.link.capabilities(2);
        assertEquals("minecraft:string", next.cursor(item).get(ITEM_MODEL));
        next.player.packLoaded(true);
        assertSame(item, next.cursor(item), "a new connection needs its own icons capability");
    }

    @Test void onlyRecognizedIconVersionsUpgradeAndAnOlderFallbackCannotDowngrade() {
        for (byte[] invalid : List.of(new byte[0], new byte[]{0}, new byte[]{3}, new byte[]{-1}, new byte[]{2, 1})) {
            assertEquals(0, ClientLink.iconVersion(invalid));
        }
        assertEquals(1, ClientLink.iconVersion(new byte[]{1}));
        assertEquals(2, ClientLink.iconVersion(new byte[]{2}));
        assertFalse(ClientLink.supported(new byte[]{2}), "hello stays on v1");
        var viewer = new Viewer(UUID.randomUUID());
        var player = viewer.player;
        var gold = stack("craftov:gold_bar");
        viewer.link.enableIcons(player, 2);
        viewer.link.accept(player);
        assertEquals("minecraft:gold_ingot", viewer.cursor(gold).get(ITEM_MODEL));
        viewer.link.enableIcons(player, 1);
        assertEquals("minecraft:gold_ingot", viewer.cursor(gold).get(ITEM_MODEL));
        viewer.sent.clear();
        viewer.link.enableIcons(player, 2);
        assertEquals(1, viewer.sent.size());
        viewer.sent.clear();
        viewer.link.enableIcons(player, 1);
        viewer.link.enableIcons(player, 2);
        viewer.link.enableIcons(player, 3);
        assertTrue(viewer.sent.isEmpty());
        assertEquals(gold.with(ITEM_MODEL, "craftov_enhancement:gold_bar"), viewer.cursor(gold));
        var next = new Viewer(player.getUuid());
        next.link.accept(next.player);
        assertEquals("minecraft:gold_ingot", next.cursor(gold).get(ITEM_MODEL));
    }

    @Test void expandedIconsCoverOnlyTheShippedLootAndControls() {
        var viewer = new Viewer(UUID.randomUUID());
        var player = viewer.player;
        viewer.link.accept(player);
        viewer.link.enableIcons(player, 2);
        viewer.sent.clear();
        viewer.link.enableIcons(player, 1);
        assertTrue(viewer.sent.isEmpty());
        var loot = new ArrayList<String>();
        CATALOG.forEachModel((model, category) -> {
            if (category == LootCatalog.Category.VALUABLE || category == LootCatalog.Category.COLLECTIBLE) loot.add(model);
        });
        assertEquals(43, loot.size());
        for (boolean packed : List.of(false, true, false)) {
            player.packLoaded(packed);
            for (String id : loot) {
                var item = stack(id);
                assertEquals(item.with(ITEM_MODEL, id.replace("craftov:", "craftov_enhancement:")), viewer.cursor(item));
            }
            for (var key : FALLBACK.keySet()) {
                assertEquals("craftov_enhancement:" + key, viewer.cursor(stack("craftov:" + key)).get(ITEM_MODEL));
            }
            for (String id : List.of("craftov:ui/terminal", "craftov:bandage", "craftov:future", "other:gold_bar")) {
                var item = stack(id);
                assertEquals(packed ? item : ICONS.project(item), viewer.cursor(item));
            }
        }
    }

    @Test void onlySixPathsChangeAcrossPackTransitionsAndViewers() {
        var inf = new Viewer(UUID.randomUUID());
        var ordinary = new Viewer(UUID.randomUUID());
        var paths = List.copyOf(FALLBACK.keySet());
        var items = new ArrayList<>(paths.stream().map(path -> stack("craftov:" + path)).toList());
        items.add(stack("craftov:gold_bar"));
        items.add(stack("craftov:ui/search_active_alt"));
        items.add(stack("other:tape"));
        items.add(ItemStack.AIR);
        var shared = new WindowItemsPacket(13, 109, items, items.getFirst());
        inf.link.accept(inf.player);
        inf.link.enableIcons(inf.player, 1);
        for (boolean packed : List.of(false, true, false)) {
            ordinary.player.packLoaded(packed);
            inf.player.packLoaded(packed);
            inf.player.sendPacket(shared);
            ordinary.player.sendPacket(shared);
            var projected = inf.window();
            assertEquals(13, projected.windowId());
            assertEquals(109, projected.stateId());
            assertEquals(projected.items().getFirst(), projected.carriedItem());
            if (packed) assertSame(shared, ordinary.window());
            for (int i = 0; i < paths.size(); i++) {
                String path = paths.get(i);
                var original = stack("craftov:" + path);
                assertEquals(original, shared.items().get(i));
                assertEquals(original.with(ITEM_MODEL, "craftov_enhancement:" + path), projected.items().get(i));
                assertEquals(packed ? original : original.with(ITEM_MODEL, "minecraft:" + FALLBACK.get(path)),
                        ordinary.window().items().get(i));
            }
            assertEquals(packed ? "craftov:gold_bar" : "minecraft:gold_ingot", projected.items().get(6).get(ITEM_MODEL));
            assertEquals(packed ? "craftov:ui/search_active_alt" : "minecraft:paper", projected.items().get(7).get(ITEM_MODEL));
            assertSame(items.get(8), projected.items().get(8));
            assertSame(ItemStack.AIR, projected.items().get(9));
        }
    }

    @Test void individualUpdatesAndCursorOnlyChangesPreservePacketCoordinates() {
        var viewer = new Viewer(UUID.randomUUID());
        viewer.player.packLoaded(true);
        viewer.link.accept(viewer.player);
        viewer.link.enableIcons(viewer.player, 1);
        var source = stack("craftov:screws");
        var expected = source.with(ITEM_MODEL, "craftov_enhancement:screws");
        viewer.player.sendPacket(new SetSlotPacket(5, 912, (short) 11, source));
        assertEquals(new SetSlotPacket(5, 912, (short) 11, expected), viewer.sent.getLast());
        viewer.player.sendPacket(new SetPlayerInventorySlotPacket(6, source));
        assertEquals(new SetPlayerInventorySlotPacket(6, expected), viewer.sent.getLast());
        assertEquals(expected, viewer.cursor(source));
        var unchanged = List.of(stack("craftov:gold_bar"));
        viewer.player.sendPacket(new WindowItemsPacket(3, 443, unchanged, source));
        assertEquals(new WindowItemsPacket(3, 443, unchanged, expected), viewer.window());
        var other = new WindowItemsPacket(3, 445, unchanged, ItemStack.AIR);
        viewer.player.sendPacket(other);
        assertSame(other, viewer.sent.getLast());
    }

    @Test void lateCapabilityRefreshesTheExistingCrateAndCarryOnlyOnce() {
        var viewer = new Viewer(UUID.randomUUID());
        var player = viewer.player;
        viewer.link.accept(player);
        player.packLoaded(true);
        var carried = stack("craftov:tape");
        player.getInventory().setItemStack(3, carried);
        var record = new ItemRecord("quantum_cpu", 1);
        new CrateMenu(CATALOG).preview(player, "物资", List.of(record));
        var window = player.getOpenInventory();
        assertNotNull(window);
        var original = window.getItemStack(0);
        window.update(player);
        var before = viewer.window();
        assertEquals("craftov:quantum_cpu", before.items().getFirst().get(ITEM_MODEL));
        viewer.sent.clear();
        viewer.link.enableIcons(player, 1);
        var after = viewer.window();
        assertEquals(2, viewer.sent.size());
        var carry = assertInstanceOf(WindowItemsPacket.class, viewer.sent.getFirst());
        assertEquals(0, carry.windowId());
        assertEquals(carried.with(ITEM_MODEL, "craftov_enhancement:tape"), carry.items().get(39));
        assertEquals(before.windowId(), after.windowId());
        assertEquals(before.stateId(), after.stateId());
        assertEquals(original.with(ITEM_MODEL, "craftov_enhancement:quantum_cpu"), after.items().getFirst());
        assertSame(window, player.getOpenInventory());
        assertSame(original, window.getItemStack(0));
        assertSame(carried, player.getInventory().getItemStack(3));
        assertEquals("quantum_cpu", record.id);
        assertEquals(1, record.amount);
        viewer.sent.clear();
        viewer.link.accept(player);
        viewer.link.enableIcons(player, 1);
        viewer.link.enableIcons(player, 1);
        assertTrue(viewer.sent.isEmpty());
        player.closeInventory();
    }
}
