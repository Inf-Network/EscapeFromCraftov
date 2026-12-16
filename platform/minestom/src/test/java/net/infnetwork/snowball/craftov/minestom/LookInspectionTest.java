package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SetCooldownPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static net.minestom.server.component.DataComponents.ITEM_MODEL;
import static net.minestom.server.component.DataComponents.USE_COOLDOWN;
import static org.junit.jupiter.api.Assertions.assertEquals;

final class LookInspectionTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final List<Integer> ticks = new ArrayList<>();
    private boolean eligible = true, packed = true;
    private final LookInspection inspection = new LookInspection(p -> eligible, p -> packed);

    private Player viewer(UUID id) {
        var player = new Player(new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) {
                if (packet instanceof SetCooldownPacket cooldown) {
                    assertEquals("craftov:inspect", cooldown.cooldownGroup());
                    ticks.add(cooldown.cooldownTicks());
                }
            }
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        }, new GameProfile(id, "Visitor")) {
            @Override public boolean isOnline() { return true; }
        };
        player.setHeldItemSlot((byte) 2);
        player.getInventory().setItemStack(2, ItemStack.of(Material.PAPER)
                .with(ITEM_MODEL, "craftov:knife_starter").with(USE_COOLDOWN, LookInspection.MARKER));
        return player;
    }

    private void press(Player player, int now) {
        inspection.press(player, now);
        inspection.tick(now);
        inspection.tick(now + 1);
    }

    @Test void eligibilityAndModelChangesStopOnlyOnce() {
        var player = viewer(UUID.randomUUID());
        press(player, 1);
        eligible = false;
        inspection.tick(3);
        eligible = true;
        inspection.tick(4);
        assertEquals(List.of(50, 0), ticks);
        press(player, 5);
        player.getInventory().setItemStack(2, player.getItemInMainHand().with(ITEM_MODEL, "craftov:knife_skin/starter_hazard"));
        inspection.tick(7);
        inspection.tick(8);
        assertEquals(List.of(50, 0, 50, 0), ticks);
    }

    @Test void packLossAndAnUnloadedPressNeverResumeOnLoad() {
        var player = viewer(UUID.randomUUID());
        press(player, 1);
        packed = false;
        inspection.tick(3);
        press(player, 4);
        packed = true;
        inspection.tick(6);
        assertEquals(List.of(50, 0), ticks);
    }

    @Test void quitRemovesRunningAndPendingTimersEvenForTheSameUuid() {
        UUID id = UUID.randomUUID();
        var first = viewer(id);
        press(first, 1);
        inspection.press(first, 3);
        inspection.quit(first);
        inspection.tick(4);
        var next = viewer(id);
        press(next, 5);
        inspection.quit(first);
        inspection.switched(next);
        assertEquals(List.of(50, 50, 0), ticks);
    }

    @Test void eachKeyHasItsOwnFrameDeadlineAndACappedQueue() {
        var actions = new ArrayList<Game.Input>();
        var keys = new SwapKeys((p, source, action) -> actions.add(action));
        var player = viewer(UUID.randomUUID());
        keys.press(player);
        keys.tick(2);
        assertEquals(List.of(), actions);
        keys.tick(3);
        assertEquals(List.of(Game.Input.INSPECT), actions);
        keys.press(player);
        keys.frame(player);
        keys.tick(12);
        assertEquals(1, actions.size());
        keys.tick(13);
        assertEquals(2, actions.size());
        for (int i = 0; i < 6; i++) keys.press(player);
        keys.frame(player);
        keys.frame(player);
        assertEquals(6, actions.size());
        keys.press(player);
        keys.frame(player);
        keys.quit(player);
        keys.frame(player);
        keys.tick(40);
        assertEquals(6, actions.size());
    }

    @Test void timeoutDuringContinuousMovementAndNaturalEndDoNotRestart() {
        var player = viewer(UUID.randomUUID());
        inspection.swing(player, 1);
        press(player, 1);
        for (int i = 3; i <= 13; i++) {
            inspection.swing(player, i);
            inspection.tick(i);
        }
        inspection.tick(23);
        assertEquals(List.of(), ticks);
        press(player, 24);
        inspection.tick(75);
        inspection.switched(player);
        assertEquals(List.of(50), ticks);
    }
}
