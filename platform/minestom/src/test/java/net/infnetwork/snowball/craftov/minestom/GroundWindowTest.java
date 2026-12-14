package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.packet.server.SendablePacket;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Observe window zero after projection through the actual player connection. */
final class GroundWindowTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @Test void replacementAdvancesRevisionButResyncAndPackChangesKeepIt() {
        var catalog = new LootCatalog();
        var profile = new Profile(UUID.randomUUID(), "CarryView");
        var bag = new Cargo(catalog, profile, true);
        var menu = new CargoMenu(catalog, p -> bag, (p, c) -> fail(), p -> true);
        var sent = new ArrayList<SendablePacket>();
        var connection = new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) { sent.add(packet); }
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        };
        var player = new SquadPlayer(connection, new GameProfile(profile.uuid, "CarryView"), new InventoryIcons(catalog));
        connection.setPlayer(player);
        assertTrue(bag.accept(new ItemRecord("screws", 5), -1));
        menu.render(player, bag);
        var first = assertInstanceOf(SetSlotPacket.class, sent.getLast());
        assertEquals(0, first.windowId());
        assertTrue(first.stateId() > 0);
        var sameIcon = player.getInventory().getItemStack(3);
        assertTrue(bag.consume(3, bag.at(3), 5));
        assertTrue(bag.accept(new ItemRecord("screws", 5), -1));
        menu.render(player, bag);
        assertSame(sameIcon, player.getInventory().getItemStack(3));
        int current = assertInstanceOf(SetSlotPacket.class, sent.getLast()).stateId();
        assertNotEquals(first.stateId(), current);
        player.getInventory().update(player);
        var before = assertInstanceOf(WindowItemsPacket.class, sent.getLast());
        assertEquals(current, before.stateId());
        assertEquals("minecraft:iron_nugget", before.items().get(39).get(DataComponents.ITEM_MODEL));
        player.packLoaded(true);
        var after = assertInstanceOf(WindowItemsPacket.class, sent.getLast());
        assertEquals(current, after.stateId());
        assertEquals("craftov:screws", after.items().get(39).get(DataComponents.ITEM_MODEL));
        player.sendPacket(new SetSlotPacket(0, 0, (short) 0, ItemStack.AIR));
        assertEquals(current, assertInstanceOf(SetSlotPacket.class, sent.getLast()).stateId());
        var other = new WindowItemsPacket(3, 43, List.of(), ItemStack.AIR);
        player.sendPacket(other);
        assertSame(other, sent.getLast());
        menu.render(player, new Cargo(catalog, profile, false));
        player.getInventory().update(player);
        var lobby = assertInstanceOf(WindowItemsPacket.class, sent.getLast());
        assertTrue(lobby.stateId() > 0);
        assertNotEquals(current, lobby.stateId());
    }
}
