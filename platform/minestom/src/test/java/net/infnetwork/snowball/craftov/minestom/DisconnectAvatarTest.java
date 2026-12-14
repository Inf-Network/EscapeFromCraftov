package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.avatar.MannequinMeta;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class DisconnectAvatarTest {
    private final DisconnectAvatar avatar = new DisconnectAvatar();
    private final UUID source = UUID.randomUUID();

    @Test void recentContactExpiresAtTheConfiguredTickAndDoesNotLeakBetweenSeats() {
        assertEquals(300, DisconnectAvatar.COMBAT_TICKS);
        assertNull(avatar.loss(0, 300, false, null));
        avatar.received(10, source);
        assertEquals(new DisconnectAvatar.Loss("交战中断线", source), avatar.loss(309, 300, false, null));
        assertNull(avatar.loss(310, 300, false, null));
        assertNull(avatar.loss(15, 0, false, null));
        assertNull(new DisconnectAvatar().loss(15, 300, false, null));
    }

    @Test void outgoingContactDoesNotExtendAnOldCreditAndGuardContactClearsIt() {
        avatar.received(20, source);
        avatar.engaged(315);
        assertEquals(source, avatar.loss(319, 300, false, null).credit());
        assertNull(avatar.loss(320, 300, false, null).credit());
        avatar.received(331, source);
        avatar.received(332, null);
        assertNull(avatar.loss(333, 300, false, null).credit());
    }

    @Test void downedDisconnectKeepsTheRecordedSourceEvenWithTheWindowDisabled() {
        avatar.received(90, UUID.randomUUID());
        var loss = new DisconnectAvatar.Loss("倒地后断线", source);
        assertEquals(loss, avatar.loss(91, 300, true, source));
        assertEquals(loss, avatar.loss(700, 0, true, source));
        assertNull(avatar.loss(91, 300, true, null).credit());
    }

    private static final class Connection extends PlayerConnection {
        @Override public void sendPacket(SendablePacket packet) {}
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }

    @Test void identicalMaskedNamesAndLocationsNeverConflateTwoSeatsOrPreviousModels() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var manager = MinecraftServer.getInstanceManager();
        var instance = manager.createInstanceContainer();
        var other = new DisconnectAvatar();
        var at = new Pos(8, 65, 8);
        try {
            instance.loadChunk(at).join();
            var a = new Player(new Connection(), new GameProfile(UUID.randomUUID(), "First"));
            var b = new Player(new Connection(), new GameProfile(UUID.randomUUID(), "Second"));
            avatar.detach(a, "相同名字");
            other.detach(b, "相同名字");
            avatar.show(instance, at);
            other.show(instance, at);
            assertEquals(2, instance.getEntities().size());
            var first = instance.getEntities().stream().filter(avatar::represents).findFirst().orElseThrow();
            var second = instance.getEntities().stream().filter(other::represents).findFirst().orElseThrow();
            assertNotSame(first, second);
            assertEquals(a.getUuid(), DisconnectAvatar.owner(first));
            assertEquals(b.getUuid(), DisconnectAvatar.owner(second));
            assertFalse(other.represents(first));
            assertNull(DisconnectAvatar.owner(a));
            avatar.clear();
            avatar.detach(a, "相同名字");
            avatar.show(instance, at);
            assertFalse(avatar.represents(first));
            assertTrue(other.represents(second));
            assertEquals(1, instance.getEntities().stream().filter(avatar::represents).count());
        } finally {
            avatar.clear();
            other.clear();
            manager.unregisterInstance(instance);
        }
    }

    @Test void aSeatHasOneImmovableModelNoInventoryAndNoReferenceToTheConnection() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var manager = MinecraftServer.getInstanceManager();
        var instance = manager.createInstanceContainer();
        var feet = new Pos(8, 65, 8, 91, 3);
        try {
            instance.loadChunk(feet).join();
            var player = new Player(new Connection(), new GameProfile(UUID.randomUUID(), "Owner"));
            avatar.detach(player, "临时称呼");
            avatar.show(instance, feet);
            avatar.detach(player, "Other");
            avatar.show(instance, feet.add(1, 0, 0));
            assertTrue(avatar.detached());
            assertEquals(1, instance.getEntities().size());
            var model = instance.getEntities().iterator().next();
            assertEquals(EntityType.MANNEQUIN, model.getEntityType());
            assertNotEquals(player.getUuid(), model.getUuid());
            assertEquals(Component.text("临时称呼"), model.getCustomName());
            assertTrue(((MannequinMeta) model.getEntityMeta()).isImmovable());
            assertEquals(feet, model.getPosition());
            assertTrue(instance.getPlayers().isEmpty());
            avatar.clear();
            avatar.clear();
            avatar.show(instance, feet);
            assertFalse(avatar.detached());
            assertTrue(instance.getEntities().isEmpty());
            avatar.detach(player, "Owner");
            avatar.show(instance, feet);
            assertEquals(1, instance.getEntities().size());
            assertNotSame(model, instance.getEntities().iterator().next());
        } finally {
            avatar.clear();
            manager.unregisterInstance(instance);
        }
    }
}
