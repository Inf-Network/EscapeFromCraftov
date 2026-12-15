package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.PlayerInfoUpdatePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class SquadTabTest {
    @BeforeAll
    static void registries() {
        // Construct real players and encode their packets without starting a server.
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final SquadTab tab = new SquadTab();
    private final Player a = connect("Alpha");
    private final Player b = connect("Bravo");
    private final BiPredicate<Player, Player> separate = (viewer, other) -> false;

    @Test
    void nicknameChangesAreSentOnlyToCurrentViewers() {
        var online = List.of(a, b);
        var label = net.kyori.adventure.text.Component.text("昵称");
        java.util.function.Function<Player, net.kyori.adventure.text.Component> display = p ->
                p == b ? label : net.kyori.adventure.text.Component.text(p.getUsername());
        var first = ((Connection) a.getPlayerConnection()).packets;
        var second = ((Connection) b.getPlayerConnection()).packets;
        tab.names(online, separate, display);
        assertTrue(first.isEmpty());
        assertEquals(1, second.size());
        tab.names(online, (v, t) -> true, display);
        assertEquals(1, first.size());
        var name = assertInstanceOf(PlayerInfoUpdatePacket.class, first.getFirst());
        assertEquals(Set.of(PlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME), name.actions());
        assertEquals(label, name.entries().getFirst().displayName());
        tab.names(online, separate, display);
        assertEquals(2, first.size());
        assertNull(((PlayerInfoUpdatePacket) first.getLast()).entries().getFirst().displayName());
        assertEquals(1, second.size());
        assertNull(b.getDisplayName());
    }

    @Test
    void delayedTransferRefreshChecksTheLiveAudienceAndDoesNotChangeListedFlags() {
        var label = net.kyori.adventure.text.Component.text("昵称");
        var observer = ((Connection) a.getPlayerConnection()).packets;
        var owner = ((Connection) b.getPlayerConnection()).packets;
        tab.names(List.of(a, b), (v, t) -> true, p -> p == b ? label : net.kyori.adventure.text.Component.text(p.getUsername()));
        observer.clear();
        owner.clear();
        tab.repeatLabel(b, separate, label);
        assertTrue(observer.isEmpty());
        assertEquals(1, owner.size());
        tab.repeatLabel(b, (v, t) -> true, label);
        var update = assertInstanceOf(PlayerInfoUpdatePacket.class, observer.getFirst());
        assertEquals(Set.of(PlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME), update.actions());
        assertEquals(1, update.entries().size());
        assertEquals(label, update.entries().getFirst().displayName());
        assertEquals(b.getUuid(), update.entries().getFirst().uuid());
        tab.repeatLabel(b, (v, t) -> true, net.kyori.adventure.text.Component.text("新昵称"));
        assertEquals(1, observer.size());
        tab.quit(b);
        tab.repeatLabel(b, (v, t) -> true, label);
        assertEquals(1, observer.size());
        assertEquals(2, owner.size());
    }

    @Test
    void lobbySeesEveryoneAndSquadsSeeOnlyThemselvesUntilTheyReturn() {
        Player enemy = connect("Charlie");
        Player lobby = connect("Delta");
        List<Player> online = List.of(a, b, enemy, lobby);
        tab.refresh(online, (viewer, other) -> true);
        for (Player viewer : online) assertTrue(updates(viewer).isEmpty());

        Set<Player> squad = Set.of(a, b);
        BiPredicate<Player, Player> visible = (viewer, other) -> viewer == lobby
                || (squad.contains(viewer) && squad.contains(other));
        tab.refresh(online, visible);
        assertEquals(Map.of(enemy.getUuid(), false, lobby.getUuid(), false), updates(a));
        assertEquals(Map.of(enemy.getUuid(), false, lobby.getUuid(), false), updates(b));
        assertEquals(Map.of(a.getUuid(), false, b.getUuid(), false, lobby.getUuid(), false), updates(enemy));
        assertTrue(updates(lobby).isEmpty());
        tab.refresh(online, visible);
        for (Player viewer : online) {
            assertTrue(viewer.isListed());
            assertTrue(updates(viewer).isEmpty());
        }

        tab.refresh(online, (viewer, other) -> viewer == a || visible.test(viewer, other));
        assertEquals(Map.of(enemy.getUuid(), true, lobby.getUuid(), true), updates(a));
        for (Player viewer : List.of(b, enemy, lobby)) assertTrue(updates(viewer).isEmpty());
    }

    @Test
    void reconnectResetsBothDirectionsAndLateQuitDoesNotInvalidateReplacement() {
        tab.refresh(List.of(a, b), separate);
        assertEquals(Map.of(b.getUuid(), false), updates(a));
        assertEquals(Map.of(a.getUuid(), false), updates(b));

        Player next = new Player(new Connection(), new GameProfile(b.getUuid(), b.getUsername()));
        tab.refresh(List.of(a, next), separate);
        assertEquals(Map.of(b.getUuid(), false), updates(a));
        assertEquals(Map.of(a.getUuid(), false), updates(next));
        tab.quit(b);
        tab.refresh(List.of(a, next), separate);
        for (Player viewer : List.of(a, b, next)) assertTrue(updates(viewer).isEmpty());
    }

    @Test
    void quitForgetsBothSidesWithoutSendingAnUnhide() {
        tab.refresh(List.of(a, b), separate);
        updates(a);
        updates(b);
        tab.quit(b);
        tab.quit(b);
        assertTrue(updates(a).isEmpty());
        assertTrue(updates(b).isEmpty());
        tab.refresh(List.of(a, b), separate);
        assertEquals(Map.of(b.getUuid(), false), updates(a));
        assertEquals(Map.of(a.getUuid(), false), updates(b));
    }

    @Test
    void supportsUnlistedLoginDefaultsAndAlwaysShowsSelf() {
        b.setListed(false);
        tab.refresh(List.of(a, b), separate);
        assertTrue(updates(a).isEmpty());
        assertEquals(Map.of(a.getUuid(), false, b.getUuid(), true), updates(b));
        tab.refresh(List.of(a, b), (viewer, other) -> true);
        assertEquals(Map.of(b.getUuid(), true), updates(a));
        assertEquals(Map.of(a.getUuid(), true), updates(b));
        assertFalse(b.isListed());
    }

    @Test
    void splitsLargeChangesAtTheProtocolLimit() {
        List<Player> online = new ArrayList<>();
        online.add(a);
        IntStream.rangeClosed(0, PlayerInfoUpdatePacket.MAX_ENTRIES).forEach(i -> online.add(connect("P" + i)));
        tab.refresh(online, (viewer, other) -> viewer != a);
        assertEquals(2, ((Connection) a.getPlayerConnection()).packets.size());
        assertEquals(online.size() - 1, updates(a).size());
    }

    private static Player connect(String name) {
        return new Player(new Connection(), new GameProfile(UUID.randomUUID(), name));
    }

    private static Map<UUID, Boolean> updates(Player viewer) {
        Connection connection = (Connection) viewer.getPlayerConnection();
        Map<UUID, Boolean> result = new HashMap<>();
        for (SendablePacket packet : connection.packets) {
            var update = assertInstanceOf(PlayerInfoUpdatePacket.class, packet);
            var buffer = NetworkBuffer.resizableBuffer();
            buffer.write(PlayerInfoUpdatePacket.SERIALIZER, update);
            var decoded = buffer.read(PlayerInfoUpdatePacket.SERIALIZER);
            assertEquals(Set.of(PlayerInfoUpdatePacket.Action.UPDATE_LISTED), decoded.actions());
            assertFalse(decoded.entries().isEmpty());
            for (var entry : decoded.entries()) assertNull(result.put(entry.uuid(), entry.listed()));
        }
        connection.packets.clear();
        return result;
    }

    private static final class Connection extends PlayerConnection {
        private final List<SendablePacket> packets = new ArrayList<>();

        @Override public void sendPacket(SendablePacket packet) { packets.add(packet); }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }
}
