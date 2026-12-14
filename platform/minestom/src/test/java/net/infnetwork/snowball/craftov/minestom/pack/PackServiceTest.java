package net.infnetwork.snowball.craftov.minestom.pack;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.resource.ResourcePackStatus;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.listener.common.ResourcePackListener;
import net.minestom.server.network.packet.client.common.ClientResourcePackStatusPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.common.ResourcePackPushPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static net.kyori.adventure.resource.ResourcePackStatus.*;
import static org.junit.jupiter.api.Assertions.*;

final class PackServiceTest {
    private static final String URL = "https://example.org/craftov.zip";
    private static final String HASH = "0123456789abcdef0123456789abcdef01234567";
    private static final Component LINE = Component.text("剩余 02:15", NamedTextColor.GOLD);

    @BeforeAll
    static void registries() {
        // Player needs the vanilla registries. No server start, socket or download is involved.
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final Connection connection = new Connection();
    private final Player player = new Player(connection, new GameProfile(UUID.randomUUID(), "PackTest"));
    private final PackService packs = new PackService(URL, HASH.toUpperCase(), "", HASH);

    @Test
    void noConfigurationSendsNothing() {
        PackService disabled = new PackService("", "", "");
        disabled.join(player);
        assertFalse(disabled.enabled());
        assertTrue(connection.packets.isEmpty());
        assertTrue(disabled.status(player).isEmpty());
        assertSame(LINE, disabled.hud(player, LINE));
        disabled.quit(player);
    }

    @Test
    void rejectsIncompleteOrInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new PackService("", HASH, ""));
        assertThrows(IllegalArgumentException.class, () -> new PackService(URL, "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PackService(URL, "x".repeat(40), ""));
        assertThrows(IllegalArgumentException.class, () -> new PackService("file:///pack.zip", HASH, ""));
        assertThrows(IllegalArgumentException.class, () -> new PackService("", "", "true"));
        assertThrows(IllegalArgumentException.class, () -> new PackService(URL, HASH, "typo"));
    }

    @Test
    void onlyTheConfirmedPackEnablesTheFont() {
        packs.join(player);
        packs.join(player);
        assertEquals(1, connection.packets.size());
        ResourcePackPushPacket push = connection.push();
        assertEquals(URL, push.url());
        assertEquals(HASH, push.hash());
        assertFalse(push.forced());
        connection.reply(UUID.randomUUID(), SUCCESSFULLY_LOADED);
        assertTrue(packs.status(player).isEmpty());
        for (var status : List.of(ACCEPTED, DOWNLOADED)) {
            connection.reply(push.id(), status);
            assertEquals(status, packs.status(player).orElseThrow());
            assertFalse(packs.loaded(player));
            assertFalse(packs.rewardPanels(player));
            assertSame(LINE, packs.hud(player, LINE));
        }
        connection.reply(push.id(), SUCCESSFULLY_LOADED);
        assertTrue(packs.loaded(player));
        assertTrue(packs.rewardPanels(player));
        assertEquals(LINE.font(Key.key("craftov:text")), packs.hud(player, LINE));
        packs.quit(player);
        assertTrue(packs.status(player).isEmpty());
        assertFalse(packs.rewardPanels(player));
        assertSame(LINE, packs.hud(player, LINE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "true", "0000000000000000000000000000000000000000"})
    void externalPackNeedsAnExplicitMatchingRewardHash(String declaration) {
        PackService external = new PackService(URL, HASH, "true", declaration);
        external.join(player);
        connection.reply(connection.push().id(), SUCCESSFULLY_LOADED);
        assertTrue(external.loaded(player));
        assertFalse(external.rewardPanels(player));
        assertEquals(LINE.font(Key.key("craftov:text")), external.hud(player, LINE));
    }

    @Test
    void oldRewardDeclarationCannotSelectCompactGlyphs() {
        var properties = java.util.List.of("url", "sha1", "reward_sha1", "compact_v1_sha1");
        var saved = new java.util.Properties();
        for (String name : properties) {
            String key = "craftov.pack." + name;
            if (System.getProperty(key) != null) saved.setProperty(key, System.getProperty(key));
        }
        try {
            System.setProperty("craftov.pack.url", URL);
            System.setProperty("craftov.pack.sha1", HASH);
            System.setProperty("craftov.pack.reward_sha1", HASH);
            System.setProperty("craftov.pack.compact_v1_sha1", "");
            var legacy = new PackService();
            legacy.join(player);
            connection.reply(connection.push().id(), SUCCESSFULLY_LOADED);
            assertTrue(legacy.loaded(player));
            assertFalse(legacy.rewardPanels(player));
        } finally {
            for (String name : properties) System.clearProperty("craftov.pack." + name);
            saved.forEach((key, value) -> System.setProperty((String) key, (String) value));
        }
    }

    @Test
    void aLegacyExportKeepsTheHudButUsesPlainRewardPages() {
        PackService old = new PackService(URL, HASH, "false");
        old.join(player);
        connection.reply(connection.push().id(), SUCCESSFULLY_LOADED);
        assertTrue(old.loaded(player));
        assertFalse(old.rewardPanels(player));
        assertEquals(LINE.font(Key.key("craftov:text")), old.hud(player, LINE));
    }

    @ParameterizedTest
    @EnumSource(value = ResourcePackStatus.class, names = {"DECLINED", "INVALID_URL", "FAILED_DOWNLOAD",
            "FAILED_RELOAD", "DISCARDED"})
    void optionalPackFailureKeepsVanillaHud(ResourcePackStatus failure) {
        packs.join(player);
        connection.reply(connection.push().id(), failure);
        assertEquals(failure, packs.status(player).orElseThrow());
        assertFalse(packs.rewardPanels(player));
        assertSame(LINE, packs.hud(player, LINE));
        assertTrue(player.isOnline());
    }

    @Test
    void lateReplyCannotEnableAnotherConnection() {
        packs.join(player);
        packs.quit(player);
        Connection next = new Connection();
        Player rejoined = new Player(next, new GameProfile(player.getUuid(), player.getUsername()));
        packs.join(rejoined);
        connection.reply(connection.push().id(), SUCCESSFULLY_LOADED);
        assertTrue(packs.status(player).isEmpty());
        assertTrue(packs.status(rejoined).isEmpty());
        next.reply(next.push().id(), SUCCESSFULLY_LOADED);
        assertTrue(packs.loaded(rejoined));
    }

    @Test
    void onlyExplicitOptInForcesThePack() {
        new PackService(URL, HASH, "true").join(player);
        assertTrue(connection.push().forced());
    }

    private static final class Connection extends PlayerConnection {
        private final List<SendablePacket> packets = new ArrayList<>();

        @Override public void sendPacket(SendablePacket packet) {
            packets.add(packet);
        }

        @Override public SocketAddress getRemoteAddress() {
            return new InetSocketAddress(0);
        }

        ResourcePackPushPacket push() {
            return assertInstanceOf(ResourcePackPushPacket.class, packets.getFirst());
        }

        void reply(UUID id, ResourcePackStatus status) {
            ResourcePackListener.listener(new ClientResourcePackStatusPacket(id, status), getPlayer());
        }
    }
}
