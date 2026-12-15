package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static net.minestom.server.network.packet.client.play.ClientClickWindowPacket.ClickType.*;
import static org.junit.jupiter.api.Assertions.*;

/** Pass real window packets through the PLAY listeners, without a socket or world. */
final class CargoMenuTest {
    private static final Map<Player, Cargo> current = new HashMap<>();
    private static final LootCatalog catalog = new LootCatalog();
    private static final CargoMenu menu = new CargoMenu(catalog, current::get, (p, c) -> {}, p -> true);

    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        menu.install();
    }

    private final PlayerConnection connection = new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {}
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    };
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "CargoTest"));
    private final Profile profile = new Profile(player.getUuid(), "CargoTest");

    CargoMenuTest() {
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
    }

    private Cargo open() {
        Cargo cargo = new Cargo(catalog, profile, false);
        current.put(player, cargo);
        menu.render(player, cargo);
        menu.open(player, CargoMenu.View.STASH);
        return cargo;
    }

    @Test void theMarkerFollowsOnlyThePaidSnapshotOfThisDeployment() {
        profile.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        var cargo = new Cargo(catalog, profile, true);
        var item = cargo.at(Cargo.PACK);
        item.uid = "mine";
        var policy = new DeploymentPolicy(catalog);
        policy.insure(cargo, player.getUuid(), "raid");
        assertTrue(cargo.insured(item));
        assertNull(profile.loadout.get(Cargo.PACK).insured);
        assertFalse(new Cargo(catalog, profile, false).insured(item));
        assertFalse(new Cargo(catalog, profile, true).insured(item));
        var other = new Cargo(catalog, profile, true);
        policy.insure(other, UUID.randomUUID(), "raid");
        assertFalse(other.insured(item));
        var next = new Cargo(catalog, profile, true);
        policy.insure(next, player.getUuid(), "next");
        assertFalse(next.insured(item));
        item.uid = "replacement";
        assertFalse(cargo.insured(item));
        item.uid = "mine";
        item.insuredAs = null;
        assertFalse(cargo.insured(item));
    }

    @Test void obsoleteClicksCannotTakeTheReplacementInTheSameCell() {
        profile.stash.add(new ItemRecord("bandage", 1));
        profile.stash.add(new ItemRecord("splint", 1));
        Cargo cargo = open();
        int first = window();
        click(first, 9);
        click(first, 9);
        tick();
        assertNotEquals(first, window());
        click(first, 9);
        tick();
        assertEquals("bandage", cargo.at(3).id);
        assertEquals(1, cargo.stash().size());
        assertEquals("splint", cargo.stash().getFirst().id);
        assertTrue(player.getInventory().getCursorItem().isAir());
    }

    @Test void closedOrReplacedCargoCannotReceiveQueuedEdits() {
        profile.stash.add(new ItemRecord("bandage", 1));
        Cargo cargo = open();
        click(window(), 9);
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientCloseWindowPacket(window()), connection);
        tick();
        assertEquals(1, cargo.stash().size());
        menu.open(player, CargoMenu.View.STASH);
        click(window(), 9);
        current.remove(player);
        tick();
        assertEquals(1, cargo.stash().size());
        assertNull(cargo.at(3));
    }

    @Test void pageAndTabResolveOriginalIndicesAndRejectPredictedInventoryChanges() {
        for (int i = 0; i < 24; i++) profile.stash.add(new ItemRecord("bandage", 1));
        profile.stash.add(new ItemRecord("laptop", 1));
        Cargo cargo = open();
        send(9, SWAP, 0);
        send(9, THROW, 1);
        send(9, QUICK_MOVE, 0);
        send(9, PICKUP_ALL, 0);
        tick();
        assertEquals(25, cargo.stash().size());
        click(window(), 53);
        tick();
        assertEquals("craftov:laptop", player.getOpenInventory().getItemStack(9).get(DataComponents.ITEM_MODEL));
        click(window(), 6);
        tick();
        click(window(), 9);
        tick();
        assertEquals(24, cargo.stash().size());
        assertTrue(cargo.stash().stream().allMatch(x -> x.id.equals("bandage")));
        assertEquals("laptop", cargo.at(3).id);
        click(window(), 54 + 27 + 3);
        tick();
        assertEquals(25, cargo.stash().size());
        assertNull(cargo.at(3));
    }

    private int window() { return player.getOpenInventory().getWindowId(); }
    private void tick() { MinecraftServer.getSchedulerManager().processTick(); }
    private void click(int window, int slot) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                window, 0, (short) slot, (byte) 0, PICKUP, Map.of(), ItemStack.Hash.AIR), connection);
    }
    private void send(int slot, ClientClickWindowPacket.ClickType type, int button) {
        MinecraftServer.getPacketListenerManager().processClientPacket(new ClientClickWindowPacket(
                window(), 0, (short) slot, (byte) button, type, Map.of(), ItemStack.Hash.AIR), connection);
    }
}
