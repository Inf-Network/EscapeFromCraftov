package net.infnetwork.snowball.craftov.minestom.encounter;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SoundEffectPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Capture the packets for each recipient independently, including old and replacement connections. */
final class PeerAudioTest implements RaidAccess {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Connection extends PlayerConnection {
        final List<SendablePacket> sent = new ArrayList<>();
        boolean fail;
        @Override public void sendPacket(SendablePacket packet) {
            if (fail) throw new IllegalStateException("disconnected");
            sent.add(packet);
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }

    private static final class Actor extends Player {
        boolean packed = true, active = true;
        final Connection sink;
        Actor(Instance world, UUID id, Pos at) {
            super(new Connection(), new GameProfile(id, "PrivatePlayer"));
            instance = world;
            sink = (Connection) getPlayerConnection();
            sink.setPlayer(this);
            setPositionInternal(at, 0);
        }
        List<SoundEffectPacket> sounds() {
            return sink.sent.stream().filter(SoundEffectPacket.class::isInstance).map(SoundEffectPacket.class::cast).toList();
        }
        SoundEffectPacket only(String key) {
            assertEquals(1, sink.sent.size());
            var sound = assertInstanceOf(SoundEffectPacket.class, sink.sent.getFirst());
            assertEquals(key, sound.soundEvent().key().asString());
            assertEquals(Sound.Source.PLAYER, sound.source());
            return sound;
        }
    }

    private final Instance world = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final Instance other = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final List<Player> members = new ArrayList<>();
    private final Actor source = add(0, 0, 0);
    private String tier = "NORMAL";

    private Actor add(double x, double y, double z) {
        var p = new Actor(world, UUID.randomUUID(), new Pos(x, y, z));
        members.add(p);
        return p;
    }

    @AfterEach void close() {
        MinecraftServer.getInstanceManager().unregisterInstance(world);
        MinecraftServer.getInstanceManager().unregisterInstance(other);
    }

    @Override public Instance world() { return world; }
    @Override public String tier() { return tier; }
    @Override public Collection<Player> players() { return members; }
    @Override public boolean active(Player p) { return ((Actor) p).active; }
    @Override public boolean packLoaded(Player p) { return ((Actor) p).packed; }
    @Override public String name(Player p) { return fail(); }
    @Override public String map() { return fail(); }
    @Override public LootCatalog catalog() { return fail(); }
    @Override public boolean allies(UUID a, UUID b) { return fail(); }
    @Override public Cargo inventory(UUID id) { return fail(); }
    @Override public void sync(Player p) { fail(); }
    @Override public boolean downed(UUID id) { return fail(); }
    @Override public void hit(Player p, UUID from, double points, String cause) { fail(); }
    @Override public void cast(Player p, double points, double range) { fail(); }
    @Override public void defeated(Player p, Entity target) { fail(); }
    @Override public void eliminated(UUID id, UUID from, String cause) { fail(); }

    @Test void twoMixesAndOnlyTheActorGetsPrivateFeedback() {
        var close = add(2, 0, 0);
        var plain = add(0, 0, -8);
        plain.packed = false;
        ActionCues.primary(this, source, "k47");
        assertEquals(List.of("craftov:gun.k47.fp"), source.sounds().stream().map(s -> s.soundEvent().key().asString()).toList());
        var a = close.only("craftov:gun.k47.near");
        var b = plain.only("minecraft:entity.firework_rocket.large_blast");
        assertTrue(a.volume() > b.volume());
        assertEquals(-2, a.origin().x(), 1e-6);
        assertEquals(-4, b.origin().z(), 1e-6);
        ActionCues.focus(this, source);
        ActionCues.restored(this, source);
        ActionCues.hit(this, source);
        assertEquals(4, source.sounds().size());
        assertEquals(1, close.sink.sent.size());
        assertEquals(1, plain.sink.sent.size());
    }

    @Test void rangeIsThreeDimensionalWithFiniteGainAtSharedSpawnAndSilenceAtTheBoundary() {
        assertEquals(32, PeerAudio.RANGE);
        var overlap = add(0, 0, 0);
        var inside = add(0, 31, 0);
        var edge = add(0, 32, 0);
        var far = add(24, 0, 24);
        PeerAudio.primary(this, source, "k47");
        var first = overlap.only("craftov:gun.k47.near");
        var last = inside.only("craftov:gun.k47.near");
        assertTrue(Double.isFinite(first.origin().x()) && Double.isFinite(first.origin().y()));
        assertTrue(first.volume() <= 1 && first.volume() > last.volume() && last.volume() > 0);
        assertTrue(edge.sink.sent.isEmpty());
        assertTrue(far.sink.sent.isEmpty());
        assertTrue(source.sink.sent.isEmpty());
    }

    @Test void inactiveTransferredAndReplacementConnectionsCannotHearTheOldSeat() {
        var stale = add(1, 0, 0);
        stale.active = false;
        var foreign = new Actor(other, UUID.randomUUID(), Pos.ZERO);
        var duplicate = new Actor(world, source.getUuid(), Pos.ZERO);
        members.addAll(List.of(foreign, duplicate));
        var spectator = add(1, 0, 1);
        spectator.setGameMode(GameMode.SPECTATOR);
        spectator.sink.sent.clear();
        PeerAudio.primary(this, source, "k47");
        for (var player : members) assertTrue(((Actor) player).sink.sent.isEmpty());
        var listener = add(2, 0, 0);
        PeerAudio.primary(this, foreign, "k47");
        PeerAudio.primary(this, stale, "k47");
        tier = "TRAINING";
        ActionCues.primary(this, source, "k47");
        assertTrue(listener.sink.sent.isEmpty());
        assertEquals(1, source.sounds().size());
    }

    @Test void aClosedListenerDoesNotSuppressAnotherAndOnlyKnownAudioKeysArePublic() {
        var gone = add(1, 0, 0);
        gone.sink.fail = true;
        var listener = add(0, 0, 2);
        PeerAudio.primary(this, source, "private_player");
        listener.only("minecraft:entity.firework_rocket.large_blast");
        listener.sink.sent.clear();
        PeerAudio.primary(this, source, "k47");
        listener.only("craftov:gun.k47.near");
        listener.sink.sent.clear();
        listener.packed = false;
        PeerAudio.primary(this, source, "k47");
        listener.only("minecraft:entity.firework_rocket.large_blast");
    }
}
