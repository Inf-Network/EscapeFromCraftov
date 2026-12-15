package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.network.IdentityWire;
import net.infnetwork.snowball.craftov.core.network.IdentityWire.Channel;
import net.infnetwork.snowball.craftov.core.network.IdentityWire.Identity;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class BridgeMuteTest {
    private static final Identity MEMBER = new Identity("member", "", false);
    private static final Identity STAFF = new Identity("staff", "&a[Test]", true, Channel.STAFF.bit());
    private static final Identity MUTED = new Identity("staff", "", true, Channel.STAFF.bit() | IdentityWire.MUTED);
    private static final String WAIT = "群组身份尚未确认或已过期，暂时无法发言，请稍后重试。";
    private static final String DENIED = "当前无法发言。";

    private static final class Visitor extends Player {
        private final List<String> lines = new ArrayList<>();
        private final List<List<String>> sent = new ArrayList<>();
        private byte[] request;
        private Worlds worlds;

        Visitor(String name) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)), name));
        }

        @Override public Instance getInstance() { return worlds == null ? null : worlds.lobby(); }
        @Override public Pos getPosition() { return worlds == null ? Pos.ZERO : worlds.home(); }
        @Override public void sendMessage(Component line) { lines.add(PlainTextComponentSerializer.plainText().serialize(line)); }
        @Override public void sendPluginMessage(String channel, byte[] packet) {
            if (channel.equals(IdentityWire.CHANNEL)) request = packet;
            if (channel.equals(LobbyNetwork.UP)) sent.add(new ChannelCodec().accept(packet, 0));
        }
    }

    @TempDir Path root;
    private Map<String, String> env;
    private IdentityWire wire;
    private NetworkIdentity bridge;
    private long now;

    @BeforeAll static void initialize() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @BeforeEach void setup() throws Exception {
        var key = Files.write(root.resolve("key"), new SecureRandom().generateSeed(32));
        wire = new IdentityWire(key, "craftov-test");
        env = Map.of("CRAFTOV_BRIDGE_FILE", key.toString(), "CRAFTOV_NETWORK_CHAT", "true",
                "CRAFTOV_FORWARDING_FILE", Files.writeString(root.resolve("forwarding"), UUID.randomUUID().toString()).toString(),
                "CRAFTOV_PORT", "27161", "CRAFTOV_CONTENT", root.toString());
        bridge = new NetworkIdentity(env, () -> now);
    }

    private byte[] reply(Visitor player, Identity identity) {
        return wire.reply(wire.readRequest(player.request).orElseThrow(), identity);
    }

    @Test void noBridgeLeavesLocalChatOpenWithoutGrantingPrivileges() throws Exception {
        var plain = new NetworkIdentity(Map.of());
        var player = new Visitor("Local");
        plain.refresh(player);
        assertNull(player.request);
        assertNull(plain.chatRefusal(player));
        assertFalse(plain.admin(player));
        assertFalse(plain.allowed(player, Channel.STAFF));
        assertTrue(plain.status(player).contains("使用普通玩家权限"));
    }

    @Test void refreshingDoesNotExtendOrInterruptTheLastSignedSnapshot() {
        var player = new Visitor("Refresh");
        bridge.refresh(player);
        assertEquals(WAIT, bridge.chatRefusal(player));
        now = TimeUnit.SECONDS.toNanos(5);
        assertTrue(bridge.accept(player, reply(player, STAFF)));
        now = TimeUnit.SECONDS.toNanos(20);
        bridge.refresh(player);
        now = TimeUnit.SECONDS.toNanos(30) - 1;
        assertNull(bridge.chatRefusal(player));
        assertTrue(bridge.admin(player));
        assertTrue(bridge.allowed(player, Channel.STAFF));
        assertEquals("[Test] ", bridge.prefix(player));
        now++;
        assertEquals(WAIT, bridge.chatRefusal(player));
        assertFalse(bridge.admin(player));
        assertFalse(bridge.allowed(player, Channel.STAFF));
        assertEquals("", bridge.prefix(player));
        assertTrue(bridge.accept(player, reply(player, MUTED)));
        assertEquals(DENIED, bridge.chatRefusal(player));
        now = TimeUnit.SECONDS.toNanos(40);
        bridge.refresh(player);
        assertEquals(DENIED, bridge.chatRefusal(player));
        now = TimeUnit.SECONDS.toNanos(50);
        assertEquals(WAIT, bridge.chatRefusal(player));
        now = TimeUnit.SECONDS.toNanos(70);
        assertFalse(bridge.accept(player, reply(player, MEMBER)), "the pending request also expires at 30 seconds");
        assertEquals(WAIT, bridge.chatRefusal(player));
        bridge.refresh(player);
        assertTrue(bridge.accept(player, reply(player, MEMBER)));
        assertNull(bridge.chatRefusal(player));
    }

    @Test void onlyTheLatestRequestOnThisConnectionCanRestorePosting() {
        var old = new Visitor("Returning");
        bridge.refresh(old);
        assertTrue(bridge.accept(old, reply(old, MEMBER)));
        bridge.refresh(old);
        byte[] late = reply(old, STAFF);
        bridge.quit(old);
        var current = new Visitor("Returning");
        assertEquals(old.getUuid(), current.getUuid());
        bridge.refresh(current);
        assertFalse(bridge.accept(old, late));
        assertFalse(bridge.accept(current, late));
        assertEquals(WAIT, bridge.chatRefusal(old));
        assertEquals(WAIT, bridge.chatRefusal(current));
        byte[] replaced = reply(current, MEMBER);
        bridge.refresh(current);
        assertFalse(bridge.accept(current, replaced));
        byte[] invalid = reply(current, STAFF);
        invalid[invalid.length - 1] ^= 1;
        assertFalse(bridge.accept(current, invalid));
        assertEquals(WAIT, bridge.chatRefusal(current));
        assertTrue(bridge.accept(current, reply(current, MUTED)));
        assertFalse(bridge.accept(current, reply(current, MEMBER)));
        assertEquals(DENIED, bridge.chatRefusal(current));
    }

    private static void inbound(Game game, Visitor via, String... fields) {
        for (byte[] frame : ChannelCodec.encode(fields)) game.social(via, LobbyNetwork.DOWN, frame);
    }

    private static void refresh(Game game) {
        for (int i = 0; i < 400; i++) game.tick();
    }

    @Test @Timeout(25) void channelAndLocalDeliveryRespectBothMutesAndCurrentPermissions() throws Exception {
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, new PackService(), accounts, catalog, env);
        var a = new Visitor("Speaker");
        var b = new Visitor("Peer");
        var scheduler = MinecraftServer.getSchedulerManager();
        try {
            for (var player : List.of(a, b)) {
                player.worlds = worlds;
                accounts.attach(accounts.load(player.getUuid(), player.getUsername()).join());
                game.join(player);
                scheduler.processTick();
            }
            game.identity(b, reply(b, MEMBER));
            game.chatDelivery(a, worlds.lobby(), "notReady").run();
            assertEquals(WAIT, a.lines.getLast());
            inbound(game, a, "GlobalMute", "on");
            game.chatDelivery(b, worlds.lobby(), "peerLocal").run();
            assertTrue(a.lines.contains("[大厅] Peer » peerLocal"), "an untrusted carrier cannot change global mute");
            game.identity(a, reply(a, MUTED));
            game.channel(a, Channel.STAFF, new String[0]);
            game.channel(a, Channel.STAFF, new String[]{"mutedOnce"});
            assertEquals(DENIED, a.lines.getLast());
            a.lines.clear();
            game.chatDelivery(a, worlds.lobby(), "mutedSelected").run();
            assertEquals(List.of(DENIED), a.lines);
            inbound(game, b, "BroadcastRaw", b.getUuid().toString(), ChannelCodec.serialize(Component.text("staffNote")),
                    Channel.STAFF.permission, "true", "", "staffNote");
            assertTrue(a.lines.contains("staffNote"), "personal mute affects posting only");
            assertFalse(b.lines.contains("staffNote"));
            inbound(game, b, "GlobalMute", "on");
            inbound(game, b, "GlobalMute", "off");
            game.chatDelivery(a, worlds.lobby(), "stillMuted").run();
            assertEquals(DENIED, a.lines.getLast(), "clearing global mute must not remove a personal mute");
            inbound(game, b, "ForwardMessage", "GlobalMute", "on");
            refresh(game);
            game.identity(a, reply(a, STAFF));
            a.lines.clear();
            game.channel(a, Channel.STAFF, new String[]{"globalOnce"});
            game.chatDelivery(a, worlds.lobby(), "globalSelected").run();
            game.chatDelivery(b, worlds.lobby(), "globalLocal").run();
            assertEquals(DENIED, b.lines.getLast());
            assertTrue(a.sent.isEmpty());
            assertEquals(List.of(DENIED, DENIED), a.lines, "personal recovery must not clear global mute");
            inbound(game, b, "GlobalMute", "off");
            game.channel(a, Channel.ADMIN, new String[]{"wrongChannel"});
            assertEquals("该频道不可用或没有权限。", a.lines.getLast());
            game.chatDelivery(a, worlds.lobby(), "selected").run();
            game.channel(a, Channel.STAFF, new String[]{"once"});
            assertEquals(List.of("selected", "once"), a.sent.stream().map(List::getLast).toList());
            assertTrue(a.sent.stream().allMatch(fields -> fields.get(3).equals(Channel.STAFF.permission)));
            refresh(game);
            game.identity(a, reply(a, MEMBER));
            game.chatDelivery(a, worlds.lobby(), "revoked").run();
            assertEquals("频道权限已变化，请重新选择。", a.lines.getLast());
            assertEquals(2, a.sent.size());
            assertTrue(b.lines.stream().noneMatch(s -> s.contains("Speaker »")), "no local fallback");
            game.chatDelivery(a, worlds.lobby(), "localAgain").run();
            assertTrue(b.lines.contains("[大厅] Speaker » localAgain"));
        } finally {
            game.quit(a);
            game.quit(b);
            game.shutdown();
            scheduler.processTick();
        }
    }
}
