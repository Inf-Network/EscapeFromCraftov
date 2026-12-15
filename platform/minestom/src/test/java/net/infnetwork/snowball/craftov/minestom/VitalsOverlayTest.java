package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityEquipmentPacket;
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
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static net.minestom.server.component.DataComponents.*;
import static net.minestom.server.entity.EquipmentSlot.HELMET;
import static net.minestom.server.entity.EquipmentSlot.MAIN_HAND;
import static org.junit.jupiter.api.Assertions.*;

final class VitalsOverlayTest {
    private static final String HIT = "craftov:misc/hit";
    private static final String RIM = "craftov:misc/blood_2";

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static ItemStack helmet() {
        return ItemStack.of(Material.IRON_HELMET).with(DAMAGE, 7).withCustomName(Component.text("本人"))
                .withLore(List.of(Component.text("原物品")));
    }

    private static ItemStack wireHead(SendablePacket packet) {
        var bytes = NetworkBuffer.resizableBuffer();
        bytes.write(SetPlayerInventorySlotPacket.SERIALIZER, assertInstanceOf(SetPlayerInventorySlotPacket.class, packet));
        bytes.readIndex(0);
        var slot = bytes.read(SetPlayerInventorySlotPacket.SERIALIZER);
        assertEquals(39, slot.slot());
        return slot.itemStack();
    }

    @Test void fullAndIncrementalSyncKeepTheRevisionCursorAndRealEquipment() {
        var helmet = helmet();
        var cursor = ItemStack.of(Material.APPLE, 4);
        var contents = new ArrayList<>(Collections.nCopies(46, ItemStack.AIR));
        contents.set(5, helmet);
        contents.set(39, cursor);
        var full = new WindowItemsPacket(0, 832, contents, cursor);
        var copy = (WindowItemsPacket) VitalsOverlay.project(full, 19, RIM);
        assertEquals(832, copy.stateId());
        assertSame(cursor, copy.carriedItem());
        assertSame(cursor, copy.items().get(39));
        var dressed = copy.items().get(5);
        assertEquals(RIM, dressed.get(EQUIPPABLE).cameraOverlay());
        assertEquals(helmet, dressed.with(EQUIPPABLE, dressed.get(EQUIPPABLE).withCameraOverlay(null)));
        assertSame(helmet, full.items().get(5));
        var single = new SetSlotPacket(0, 833, (short) 5, helmet);
        assertEquals(new SetSlotPacket(0, 833, (short) 5, dressed), VitalsOverlay.project(single, 19, RIM));
        var worn = new EntityEquipmentPacket(19, Map.of(HELMET, helmet, MAIN_HAND, cursor));
        assertEquals(Map.of(HELMET, dressed, MAIN_HAND, cursor),
                ((EntityEquipmentPacket) VitalsOverlay.project(worn, 19, RIM)).equipments());
        assertNull(worn.equipments().get(HELMET).get(EQUIPPABLE).cameraOverlay());
        assertEquals(dressed, wireHead(VitalsOverlay.project(new SetPlayerInventorySlotPacket(39, helmet), 19, RIM)));
        for (var packet : List.of(new WindowItemsPacket(4, 834, contents, cursor), new SetCursorItemPacket(helmet),
                new SetSlotPacket(4, 835, (short) 5, helmet), new SetSlotPacket(0, 836, (short) 6, helmet),
                new SetPlayerInventorySlotPacket(5, helmet), new SetPlayerInventorySlotPacket(40, cursor))) {
            assertSame(packet, VitalsOverlay.project(packet, 19, RIM));
        }
        assertSame(worn, VitalsOverlay.project(worn, 20, RIM));
    }

    @Test void unknownHeadItemsAndExistingCameraEffectsTakePriority() {
        var head = helmet();
        var other = head.with(EQUIPPABLE, head.get(EQUIPPABLE).withCameraOverlay("craftov:misc/flash_1"));
        for (var item : List.of(ItemStack.of(Material.PAPER), ItemStack.of(Material.IRON_BOOTS), other)) {
            var packet = new SetPlayerInventorySlotPacket(39, item);
            assertEquals(packet, VitalsOverlay.project(packet, 1, HIT));
        }
    }

    private static SquadPlayer spawn(String name, List<SendablePacket> sent) {
        var connection = new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) { sent.add(packet); }
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        };
        var player = new SquadPlayer(connection, new GameProfile(UUID.randomUUID(), name), new InventoryIcons(new LootCatalog()));
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        return player;
    }

    @Test void onlyTheWearerSeesTheRimAndRemovalRestoresTheLatestSlotEvenAfterASwap() {
        var manager = MinecraftServer.getInstanceManager();
        var world = manager.createInstanceContainer();
        var home = manager.createInstanceContainer();
        var sent = new ArrayList<SendablePacket>();
        var seen = new ArrayList<SendablePacket>();
        var player = spawn("Runner", sent);
        var peer = spawn("Peer", seen);
        try {
            var pos = new Pos(.5, 65, .5);
            for (var instance : List.of(world, home)) {
                instance.viewDistance(2);
                Transfers.load(instance, pos, 3).join();
            }
            player.setInstance(world, pos).join();
            peer.setInstance(world, pos.add(2, 0, 0)).join();
            player.getInventory().addViewer(player);
            player.packLoaded(true);
            peer.packLoaded(true);
            sent.clear();
            seen.clear();
            player.vitalsOverlay(HIT);
            player.vitalsOverlay(HIT);
            assertEquals(1, sent.size());
            var blank = wireHead(sent.getFirst());
            assertEquals("craftov:ui/blank", blank.get(ITEM_MODEL));
            assertTrue(blank.get(TOOLTIP_DISPLAY).hideTooltip());
            assertEquals(HIT, blank.get(EQUIPPABLE).cameraOverlay());
            assertTrue(player.getHelmet().isAir());
            assertTrue(seen.isEmpty());
            player.vitalsOverlay(RIM);
            var replacement = helmet();
            player.setHelmet(replacement);
            assertEquals(RIM, wireHead(sent.getLast()).get(EQUIPPABLE).cameraOverlay());
            assertEquals(replacement, player.getHelmet());
            player.getInventory().update(player);
            var full = assertInstanceOf(WindowItemsPacket.class, sent.getLast());
            assertEquals(RIM, full.items().get(5).get(EQUIPPABLE).cameraOverlay());
            var other = seen.stream().filter(EntityEquipmentPacket.class::isInstance).map(EntityEquipmentPacket.class::cast)
                    .filter(packet -> packet.entityId() == player.getEntityId()).findFirst().orElseThrow();
            var worn = other.equipments().get(HELMET).get(EQUIPPABLE);
            assertTrue(worn == null || worn.cameraOverlay() == null);
            player.vitalsOverlay(null);
            assertEquals(replacement, wireHead(sent.getLast()));
            player.vitalsOverlay(RIM);
            player.setHelmet(ItemStack.AIR);
            assertEquals(RIM, wireHead(sent.getLast()).get(EQUIPPABLE).cameraOverlay());
            sent.clear();
            assertTrue(player.packLoaded(false));
            assertTrue(wireHead(sent.getFirst()).isAir());
            var refresh = sent.stream().filter(WindowItemsPacket.class::isInstance).map(WindowItemsPacket.class::cast)
                    .filter(window -> window.windowId() == 0).findFirst().orElseThrow();
            assertTrue(refresh.items().get(5).isAir());
            player.packLoaded(true);
            player.vitalsOverlay(HIT);
            player.setInstance(home, pos).join();
            player.getInventory().update(player);
            assertTrue(assertInstanceOf(WindowItemsPacket.class, sent.getLast()).items().get(5).isAir());
            assertTrue(player.getHelmet().isAir());
        } finally {
            if (peer.getInstance() != null) peer.remove();
            if (player.getInstance() != null) player.remove();
            manager.unregisterInstance(home);
            manager.unregisterInstance(world);
        }
    }
}
