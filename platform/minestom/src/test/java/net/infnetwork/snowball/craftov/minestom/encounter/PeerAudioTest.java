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
    private final PeerAudio mix = new PeerAudio(this);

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
        ActionCues.primary(this, source, "k47", false);
        mix.primary(source, "k47", false, 0);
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

    @Test void distanceBandsAreContinuousAndRetainTheOriginalArrivalTicks() {
        var overlap = add(0, 0, 0);
        var close = add(0, 20, 0);
        var blend = add(26, 0, 0);
        var edge = add(0, 32, 0);
        var mid = add(0, 0, 70);
        var distant = add(54, 0, 72);
        var far = add(0, -110, 0);
        var silent = add(0, 0, 640);
        mix.primary(source, "k47", false, 10);
        var first = overlap.only("craftov:gun.k47.near");
        assertTrue(Double.isFinite(first.origin().x()) && Double.isFinite(first.origin().y()));
        assertEquals(1, first.volume());
        assertTrue(close.sink.sent.isEmpty());
        mix.tick(11);
        assertTrue(close.only("craftov:gun.k47.near").volume() < first.volume());
        assertTrue(blend.sink.sent.isEmpty());
        mix.tick(12);
        blend(blend, "near", "mid", 26);
        assertTrue(edge.only("craftov:gun.k47.mid").volume() > 0);
        assertTrue(mid.sink.sent.isEmpty());
        mix.tick(14);
        mid.only("craftov:gun.k47.mid");
        assertTrue(distant.sink.sent.isEmpty());
        mix.tick(15);
        blend(distant, "mid", "far", 90);
        assertTrue(far.sink.sent.isEmpty());
        mix.tick(16);
        far.only("craftov:gun.k47.far");
        mix.tick(1000);
        assertTrue(silent.sink.sent.isEmpty());
        assertTrue(source.sink.sent.isEmpty());
        assertEquals(2, blend.sink.sent.size());
    }

    private static void blend(Actor viewer, String a, String b, double distance) {
        var sounds = viewer.sounds();
        assertEquals(List.of("craftov:gun.k47." + a, "craftov:gun.k47." + b),
                sounds.stream().map(s -> s.soundEvent().key().asString()).toList());
        assertEquals(sounds.getFirst().origin(), sounds.getLast().origin());
        assertEquals(sounds.getFirst().volume(), sounds.getLast().volume(), .00001);
        assertEquals(1 / (1 + Math.pow(distance / 30, 1.5)),
                Math.hypot(sounds.getFirst().volume(), sounds.getLast().volume()), .00001);
    }

    @Test void recipientsAreRecheckedAtArrivalAndOnlyOneFallbackIsPlayed() {
        var departed = add(26, 0, 0);
        var declined = add(26, 0, 0);
        var late = add(26, 0, 0);
        late.packed = false;
        var spectator = add(26, 0, 0);
        mix.primary(source, "k47", false, 10);
        departed.active = false;
        var replacement = new Actor(world, departed.getUuid(), departed.getPosition());
        members.add(replacement);
        spectator.setGameMode(GameMode.SPECTATOR);
        spectator.sink.sent.clear();
        declined.packed = false;
        late.packed = true;
        mix.tick(12);
        assertTrue(departed.sounds().isEmpty());
        assertTrue(replacement.sounds().isEmpty());
        assertTrue(spectator.sounds().isEmpty());
        declined.only("minecraft:entity.firework_rocket.large_blast");
        blend(late, "near", "mid", 26);
    }

    @Test void queueDoesNotSurviveAnExitOrRedirectToALaterSeat() {
        var a = add(60, 0, 0);
        var b = add(80, 0, 0);
        mix.primary(source, "k47", false, 1);
        mix.remove(a.getUuid());
        mix.tick(10);
        assertTrue(a.sounds().isEmpty());
        assertEquals(2, b.sounds().size());
        b.sink.sent.clear();
        mix.primary(source, "k47", false, 20);
        mix.remove(source.getUuid());
        mix.tick(30);
        mix.primary(source, "k47", false, 40);
        mix.clear();
        mix.tick(50);
        mix.primary(source, "k47", false, 60);
        source.active = false;
        mix.tick(70);
        assertTrue(a.sounds().isEmpty());
        assertTrue(b.sounds().isEmpty());
    }

    @Test void quietMixKeepsTwoBandsAndNoLongDistanceTail() {
        var near = add(0, 0, 4);
        var mid = add(32, 0, 0);
        var far = add(0, 0, 90);
        ActionCues.primary(this, source, "k47", true);
        mix.primary(source, "k47", true, 0);
        assertEquals("craftov:gun.k47.fp_s", source.sounds().getFirst().soundEvent().key().asString());
        near.only("craftov:gun.k47.near_s");
        mix.tick(100);
        mid.only("craftov:gun.k47.mid_s");
        assertTrue(far.sounds().isEmpty());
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
        mix.primary(source, "k47", false, 0);
        for (var player : members) assertTrue(((Actor) player).sink.sent.isEmpty());
        var listener = add(2, 0, 0);
        mix.primary(foreign, "k47", false, 0);
        mix.primary(stale, "k47", false, 0);
        tier = "TRAINING";
        ActionCues.primary(this, source, "k47", false);
        mix.primary(source, "k47", false, 0);
        assertTrue(listener.sink.sent.isEmpty());
        assertEquals(1, source.sounds().size());
    }

    @Test void aClosedListenerDoesNotSuppressAnotherAndOnlyKnownAudioKeysArePublic() {
        var gone = add(1, 0, 0);
        gone.sink.fail = true;
        var listener = add(0, 0, 2);
        mix.primary(source, "private_player", false, 0);
        listener.only("minecraft:entity.firework_rocket.large_blast");
        listener.sink.sent.clear();
        mix.primary(source, "k47", false, 0);
        listener.only("craftov:gun.k47.near");
        listener.sink.sent.clear();
        listener.packed = false;
        mix.primary(source, "k47", false, 0);
        listener.only("minecraft:entity.firework_rocket.large_blast");
    }
}
