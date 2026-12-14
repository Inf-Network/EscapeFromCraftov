package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.MinecraftServer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryOpenEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.server.SendablePacket;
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

/** Exercise the real inventory event, with no tick between opening and closing a replacement. */
final class ConditionVisibilityTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final TerminalMenu terminal = new TerminalMenu(null, null, p -> false, null);
    private final List<SendablePacket> sent = new ArrayList<>();
    private final Player player = player();
    private int clicks;

    private Player player() {
        var connection = new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) { sent.add(packet); }
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        };
        var user = new Player(connection, new GameProfile(UUID.randomUUID(), "PageTest"));
        connection.setPlayer(user);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        return user;
    }

    private record Screen(TerminalDialog page, String token) {}

    private Screen open() {
        var page = new TerminalDialog(null, "伤势详情");
        page.button("刷新状态", "", () -> clicks++);
        var dialog = (Dialog.MultiAction) page.build("返回", () -> fail());
        terminal.showLive(player, page, dialog, () -> true);
        assertTrue(terminal.showing(player, page));
        var command = (DialogAction.RunCommand) dialog.actions().getFirst().action();
        return new Screen(page, command.command().substring("/cv ui ".length()));
    }

    @Test void fastReplacementRevokesTheButtonBeforeTheFirstRefresh() {
        var old = open();
        assertTrue(player.openInventory(new Inventory(InventoryType.CHEST_1_ROW, "搜箱")));
        player.closeInventory();
        sent.clear();
        terminal.press(player, old.token());
        assertEquals(0, clicks);
        assertTrue(sent.isEmpty());
        assertFalse(terminal.showing(player, old.page()));
        assertFalse(player.eventNode().hasListener(InventoryOpenEvent.class));
    }

    @Test void refreshCannotResumeAfterTheWindowClosesOrDismissANewerDialog() {
        var old = open();
        assertTrue(player.openInventory(new Inventory(InventoryType.CHEST_1_ROW, "搜箱")));
        player.closeInventory();
        assertFalse(terminal.showing(player, old.page()));
        var fresh = open();
        sent.clear();
        assertFalse(terminal.showing(player, old.page()));
        terminal.press(player, old.token());
        assertTrue(sent.isEmpty());
        assertTrue(terminal.showing(player, fresh.page()));
        terminal.press(player, fresh.token());
        assertEquals(1, clicks);
        assertFalse(player.eventNode().hasListener(InventoryOpenEvent.class));
    }

    @Test void aNewPageCanOpenBeforeTheOldTimerChecksItsIdentity() {
        var old = open();
        assertTrue(player.openInventory(new Inventory(InventoryType.CHEST_1_ROW, "搜箱")));
        player.closeInventory();
        var next = open();
        assertFalse(terminal.showing(player, old.page()));
        terminal.press(player, old.token());
        assertTrue(terminal.showing(player, next.page()));
        terminal.press(player, next.token());
        assertEquals(1, clicks);
        assertFalse(player.eventNode().hasListener(InventoryOpenEvent.class));
    }

    @Test void onlyTheOwnerWindowRetiresThePageAndCleanupDoesNotCloseIt() {
        var old = open();
        var other = player();
        assertTrue(other.openInventory(new Inventory(InventoryType.CHEST_1_ROW, "其他玩家")));
        assertTrue(terminal.showing(player, old.page()));
        other.closeInventory();
        var window = new Inventory(InventoryType.CHEST_1_ROW, "搜箱");
        assertTrue(player.openInventory(window));
        sent.clear();
        terminal.press(player, old.token());
        assertSame(window, player.getOpenInventory());
        assertTrue(sent.isEmpty());
        assertEquals(0, clicks);
        player.closeInventory();
        open();
        terminal.forget(player);
        assertFalse(player.eventNode().hasListener(InventoryOpenEvent.class));
    }
}
