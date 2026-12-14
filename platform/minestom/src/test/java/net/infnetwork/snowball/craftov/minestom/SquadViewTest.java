package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.TeamsPacket;
import net.minestom.server.network.packet.server.play.TeamsPacket.NameTagVisibility;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Round trip real team packets and check the original metadata alongside each recipient's copy. */
final class SquadViewTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Connection extends PlayerConnection {
        private final List<SendablePacket> packets = new ArrayList<>();
        @Override public void sendPacket(SendablePacket packet) { packets.add(packet); }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }

    private final Instance world = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final Instance other = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final Visitor a = new Visitor("Alpha"), b = new Visitor("Bravo"), enemy = new Visitor("Rival");
    private final List<UUID> members = List.of(a.getUuid(), b.getUuid());
    private final SquadView view = new SquadView(a, world, 1, members, true, true);

    private final class Visitor extends Player {
        Instance instance = world;
        Visitor(String name) { super(new Connection(), new GameProfile(UUID.randomUUID(), name)); }
        @Override public Instance getInstance() { return instance; }
        List<SendablePacket> sent() { return ((Connection) getPlayerConnection()).packets; }
    }

    @AfterEach void close() {
        MinecraftServer.getInstanceManager().unregisterInstance(world);
        MinecraftServer.getInstanceManager().unregisterInstance(other);
    }

    private static TeamsPacket.CreateTeamAction created(SendablePacket packet, int expectedColor) {
        var buffer = NetworkBuffer.resizableBuffer();
        var team = assertInstanceOf(TeamsPacket.class, packet);
        var action = assertInstanceOf(TeamsPacket.CreateTeamAction.class, team.action());
        buffer.write(TeamsPacket.SERIALIZER, team);
        // The bundled decoder treats palette indices as RGB. Check the actual wire value.
        assertEquals(team.teamName(), buffer.read(NetworkBuffer.STRING));
        assertEquals((byte) 0, buffer.read(NetworkBuffer.BYTE));
        buffer.read(NetworkBuffer.COMPONENT);
        buffer.read(NetworkBuffer.BYTE);
        assertEquals(action.nameTagVisibility().ordinal(), buffer.read(NetworkBuffer.VAR_INT));
        buffer.read(NetworkBuffer.VAR_INT);
        assertEquals(expectedColor, buffer.read(NetworkBuffer.VAR_INT));
        buffer.readIndex(0);
        var decoded = (TeamsPacket.CreateTeamAction) buffer.read(TeamsPacket.SERIALIZER).action();
        assertEquals(action.entities(), decoded.entities());
        return action;
    }

    private static EntityMetaDataPacket flags(Entity target, int value) {
        return new EntityMetaDataPacket(target.getEntityId(), Map.of(0, Metadata.Byte((byte) value), 4, Metadata.Boolean(true)));
    }

    private static int flags(EntityMetaDataPacket packet) { return Byte.toUnsignedInt((byte) packet.entries().get(0).value()); }

    @Test void samePacketIsPrivateAndAllOtherBitsSurvive() {
        var rival = new SquadView(enemy, world, 2, List.of(enemy.getUuid()), true, true);
        view.show(b);
        rival.show(b);
        var mate = created(a.sent().getFirst(), 11);
        assertEquals(NameTagVisibility.ALWAYS, mate.nameTagVisibility());
        assertEquals(NamedTextColor.AQUA, mate.teamColor());
        assertEquals(List.of("Bravo"), mate.entities());
        assertEquals(NameTagVisibility.NEVER, created(enemy.sent().getFirst(), 15).nameTagVisibility());
        for (int original = 0; original <= 255; original++) {
            var shared = flags(b, original);
            var projected = view.project(shared);
            assertEquals(original | 0x40, flags(projected));
            assertSame(shared.entries().get(4), projected.entries().get(4));
            assertSame(shared, rival.project(shared));
            assertEquals(original, flags(shared));
        }
        assertFalse(b.isGlowing());
        assertNull(b.getTeam());
        assertNull(b.getDisplayName());
        assertTrue(b.sent().isEmpty());
    }

    @Test void neverHighlightsSelfForeignWorldOrTheSameRosterInAPrivateRoom() {
        view.show(a);
        b.instance = other;
        view.show(b);
        a.instance = other;
        view.show(b);
        assertTrue(a.sent().isEmpty());
        assertEquals(0, flags(view.project(flags(a, 0))));
        assertEquals(0, flags(view.project(flags(b, 0))));
        a.instance = b.instance = world;
        view.show(b);
        view.initialFlags(b, (byte) 0);
        assertEquals(64, flags((EntityMetaDataPacket) a.sent().getLast()));
        a.sent().clear();
        b.instance = other;
        view.initialFlags(b, (byte) 0);
        a.instance = other;
        view.initialFlags(b, (byte) 0);
        assertTrue(a.sent().isEmpty());
        assertEquals(8, flags(view.project(flags(b, 8))));
    }

    @Test void trackingReentryAndQuitAreIdempotent() {
        view.show(b);
        view.show(b);
        assertEquals(1, a.sent().size());
        view.hide(b.getEntityId());
        view.hide(b.getEntityId());
        assertEquals(2, a.sent().size());
        assertInstanceOf(TeamsPacket.RemoveTeamAction.class, ((TeamsPacket) a.sent().getLast()).action());
        assertEquals(2, flags(view.project(flags(b, 2))));
        view.show(b);
        view.show(enemy);
        assertEquals(4, a.sent().size());
        assertEquals(NameTagVisibility.NEVER, created(a.sent().getLast(), 15).nameTagVisibility());
        view.clear();
        view.clear();
        view.show(b);
        assertEquals(6, a.sent().size());
        assertEquals(0, flags(view.project(flags(b, 0))));
    }

    @Test void independentSwitchesAndColourCycle() {
        var onlyName = new SquadView(a, world, 10, members, false, true);
        onlyName.show(b);
        var name = created(a.sent().getLast(), 6);
        assertEquals(NameTagVisibility.ALWAYS, name.nameTagVisibility());
        assertEquals(NamedTextColor.GOLD, name.teamColor());
        assertEquals(8, flags(onlyName.project(flags(b, 8))));
        onlyName.clear();
        var onlyGlow = new SquadView(a, world, 3, members, true, false);
        onlyGlow.show(b);
        var glow = created(a.sent().getLast(), 13);
        assertEquals(NameTagVisibility.NEVER, glow.nameTagVisibility());
        assertEquals(NamedTextColor.LIGHT_PURPLE, glow.teamColor());
        assertEquals(72, flags(onlyGlow.project(flags(b, 8))));
    }

    @Test void anonymousAvatarsStayUnnamedEvenBeforeTheFirstRefresh() {
        var model = new Entity(EntityType.MANNEQUIN);
        var packet = new EntityMetaDataPacket(model.getEntityId(), Map.of(2, Metadata.OptComponent(Component.text("Secret")),
                3, Metadata.Boolean(true), 0, Metadata.Byte((byte) 2)));
        view.mannequin(model.getEntityId());
        var hidden = view.project(packet);
        assertEquals(2, flags(hidden));
        assertNull(hidden.entries().get(2).value());
        assertEquals(false, hidden.entries().get(3).value());
        assertEquals(Component.text("Secret"), packet.entries().get(2).value());
        view.refreshAvatars(ignored -> fail("unregistered model"));
        assertFalse(view.hasAvatars());
    }
}
