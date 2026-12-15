package net.infnetwork.snowball.craftov.minestom.replay;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise target authorization, captions and handover without a network or a real profile. */
final class SpectatorLabelsTest implements RaidAccess {
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();
    private final Map<Player, String> names = new IdentityHashMap<>();
    private final List<Player> actors = new ArrayList<>();
    private Worlds worlds;
    private Instance raid;
    private ReplayService replay;
    private Actor viewer, first, second, rival;
    private int returns;

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Actor extends Player {
        final List<String> chat = new ArrayList<>(), cues = new ArrayList<>();
        Instance world;
        Actor(Instance world, UUID id, String account) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(id, account));
            this.world = world;
        }
        @Override public Instance getInstance() { return world; }
        @Override public Pos getPosition() { return new Pos(8.5, 65, 8.5); }
        @Override public CompletableFuture<Void> setInstance(Instance next, Pos spawn) {
            world = next;
            return CompletableFuture.completedFuture(null);
        }
        @Override public void sendMessage(Component text) { chat.add(TEXT.serialize(text)); }
        @Override public void sendActionBar(Component text) { cues.add(TEXT.serialize(text)); }
    }

    @BeforeEach void prepare(@TempDir Path root) {
        worlds = new Worlds(root);
        raid = worlds.open("proving");
        replay = new ReplayService(worlds, false);
        viewer = new Actor(raid, UUID.randomUUID(), "Viewer");
        first = new Actor(raid, UUID.randomUUID(), "PrivateOne");
        second = new Actor(raid, UUID.randomUUID(), "PrivateTwo");
        rival = new Actor(raid, UUID.randomUUID(), "Rival");
        names.put(first, "流云");
        names.put(second, "流云");
        actors.addAll(List.of(rival, first, second));
    }

    @AfterEach void cleanup() {
        replay.shutdown();
        worlds.close(raid);
    }

    @Override public Instance world() { return raid; }
    @Override public String map() { return "proving"; }
    @Override public String tier() { return "NORMAL"; }
    @Override public Collection<Player> players() { return actors; }
    @Override public boolean active(Player player) { return actors.contains(player); }
    @Override public String name(Player player) { return fail("Connection name lookup"); }
    @Override public boolean allies(UUID a, UUID b) { return fail("Viewer seat already released"); }
    @Override public boolean downed(UUID id) { return fail(); }
    @Override public LootCatalog catalog() { return fail(); }
    @Override public Cargo inventory(UUID id) { return fail(); }
    @Override public void sync(Player player) { fail(); }
    @Override public void hit(Player victim, UUID source, double points, String cause) { fail(); }
    @Override public void cast(Player user, double points, double range) { fail(); }
    @Override public void defeated(Player user, Entity npc) { fail(); }
    @Override public void eliminated(UUID id, UUID source, String cause) { fail(); }

    private void begin() {
        var roster = new ArrayList<>(List.of(viewer.getUuid(), first.getUuid(), second.getUuid()));
        replay.begin(viewer, this, roster, null, "事件", 10, p -> {
            assertNotSame(rival, p);
            return names.get(p);
        });
        roster.clear();
        replay.tick(11);
        assertTrue(viewer.chat.isEmpty());
    }

    private void enter() {
        begin();
        assertTrue(replay.saved(viewer, null, () -> returns++));
        replay.tick(12);
    }

    private String caption() {
        var bars = MinecraftServer.getBossBarManager().getPlayerBossBars(viewer);
        assertEquals(1, bars.size());
        return TEXT.serialize(bars.iterator().next().name());
    }

    @Test void delayedChatCannotCrossFromPlaybackToLiveFollowing() {
        begin();
        assertTrue(replay.saved(viewer, null, () -> returns++));
        long playback = replay.chatSequence();
        assertNull(replay.followedPlayer(viewer, playback));
        replay.tick(12);
        long live = replay.chatSequence();
        assertNull(replay.followedPlayer(viewer, playback));
        assertSame(first, replay.followedPlayer(viewer, live));
        assertNull(replay.followedPlayer(new Actor(raid, viewer.getUuid(), "Reconnect"), live));
        actors.remove(first);
        assertNull(replay.followedPlayer(viewer, live));
        replay.tick(13);
        assertSame(second, replay.followedPlayer(viewer, live));
        assertNull(replay.followedPlayer(viewer, playback));
        assertTrue(replay.command(viewer, "leave"));
        assertNull(replay.followedPlayer(viewer, live));
        replay.tick(14);
        assertNull(replay.followedPlayer(viewer, replay.chatSequence()));
    }

    @Test void onlyTheOriginalConnectionCanReviewItsFirstSavedReceiptWhileFollowing() {
        begin();
        assertFalse(replay.receipt(viewer));
        assertTrue(replay.saved(viewer, Component.text("本人结算"), () -> returns++));
        assertTrue(replay.saved(viewer, Component.text("重复回调"), () -> fail("second return")));
        assertFalse(replay.receipt(viewer));
        replay.tick(12);
        assertEquals(List.of("本人结算", caption()), viewer.chat);
        assertFalse(replay.receipt(new Actor(raid, viewer.getUuid(), "Reconnect")));
        assertFalse(replay.receipt(first));
        assertFalse(replay.receipt(rival));
        assertTrue(replay.receipt(viewer));
        names.put(first, "星河");
        replay.tick(13);
        assertEquals("本人结算", viewer.chat.getLast());
        actors.remove(first);
        assertFalse(replay.receipt(viewer));
        replay.tick(14);
        assertTrue(replay.receipt(viewer));
        assertEquals(List.of("本人结算", "正在观战队友 流云（2 号） · 按 Shift 返回大厅", "本人结算",
                "正在观战队友 流云（3 号） · 按 Shift 返回大厅", "本人结算"), viewer.chat);
        assertTrue(first.chat.isEmpty() && second.chat.isEmpty() && rival.chat.isEmpty());
        assertEquals(0, returns);
        assertTrue(replay.command(viewer, "leave"));
        assertFalse(replay.receipt(viewer));
        replay.tick(15);
        replay.tick(16);
        assertEquals(1, returns);
        assertFalse(replay.receipt(viewer));
    }

    @Test void noEligibleTeammateGoesStraightHomeWithoutASecondSummary() {
        begin();
        actors.removeAll(List.of(first, second));
        assertTrue(replay.saved(viewer, Component.text("本人结算"), () -> returns++));
        replay.tick(12);
        assertTrue(viewer.chat.isEmpty());
        assertFalse(replay.receipt(viewer));
        assertEquals(1, returns);
    }

    @Test void disconnectBeforeSaveCannotArmAnOldCamera() {
        begin();
        replay.quit(viewer);
        assertFalse(replay.saved(viewer, Component.text("本人结算"), () -> fail("old connection")));
        replay.tick(12);
        assertFalse(replay.receipt(viewer));
        assertTrue(viewer.chat.isEmpty());
    }

    @Test void switchBetweenIdenticalAliasesUpdatesOnlyTheViewerAndClearsOnLastExit() {
        enter();
        assertEquals("正在观战队友 流云（2 号） · 按 Shift 返回大厅", caption());
        assertEquals(List.of(caption()), viewer.chat);
        assertEquals("正在观战队友 流云（2 号）", viewer.cues.getLast());
        replay.tick(13);
        assertEquals(1, viewer.chat.size());
        int cues = viewer.cues.size();
        actors.remove(first);
        assertTrue(replay.command(viewer, "status"));
        assertEquals("正在切换队友视角", viewer.chat.getLast());
        replay.tick(14);
        assertEquals("正在观战队友 流云（3 号） · 按 Shift 返回大厅", caption());
        assertEquals(caption(), viewer.chat.getLast());
        assertEquals(cues + 1, viewer.cues.size());
        assertTrue(viewer.cues.getLast().contains("3 号"));
        assertTrue(first.chat.isEmpty() && second.chat.isEmpty() && rival.chat.isEmpty());
        assertTrue(first.cues.isEmpty() && second.cues.isEmpty() && rival.cues.isEmpty());
        actors.remove(second);
        replay.tick(15);
        replay.tick(16);
        assertEquals(1, returns);
        assertTrue(MinecraftServer.getBossBarManager().getPlayerBossBars(viewer).isEmpty());
        assertEquals("", viewer.cues.getLast());
    }

    @Test void renamedAndUnavailableLabelsNeverFallBackToAccountNames() {
        enter();
        names.put(first, "星河");
        replay.tick(13);
        assertTrue(caption().contains("星河（2 号）"));
        assertEquals(1, viewer.chat.size());
        for (String label : List.of("", "  ", "伪造\n换行", "§a标签", "伪造\u202e标签", "01234567890123456")) {
            names.put(first, label);
            replay.tick(14);
            assertEquals("正在观战队友 2 号 · 按 Shift 返回大厅", caption());
            assertTrue(replay.command(viewer, "menu"));
            assertEquals(caption(), viewer.chat.getLast());
        }
        assertFalse(viewer.chat.toString().contains("Private"));
        assertFalse(viewer.cues.toString().contains("Private"));
        names.remove(first);
        replay.tick(15);
        assertTrue(caption().contains("3 号"));
    }

    @Test void rejectForeignWorldInvisibleAndSupersededConnectionsBeforeReadingNames() {
        var other = worlds.open("proving");
        try {
            var labels = new SpectatorLabels(viewer.getUuid(), List.of(viewer.getUuid(), first.getUuid()),
                    player -> fail("Read another seat's label"));
            assertNull(labels.current(this, viewer));
            assertNull(labels.current(this, rival));
            first.world = other;
            assertNull(labels.current(this, first));
            first.world = raid;
            first.setInvisible(true);
            assertNull(labels.current(this, first));
            first.setInvisible(false);
            actors.remove(first);
            actors.add(new Actor(raid, first.getUuid(), "NewConnection"));
            assertNull(labels.current(this, first));
        } finally { worlds.close(other); }
    }
}
