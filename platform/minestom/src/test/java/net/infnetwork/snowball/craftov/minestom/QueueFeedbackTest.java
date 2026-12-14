package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Squad;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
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

import static net.infnetwork.snowball.craftov.minestom.QueueFeedback.Stage.*;
import static org.junit.jupiter.api.Assertions.*;

/** Compare the private queue projection against actual launch rosters, including auto-fill. */
final class QueueFeedbackTest {
    private static final Pool NORMAL = new Pool("proving", "NORMAL");
    private final QueueFeedback feedback = new QueueFeedback();

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Viewer extends Player {
        private final List<String> lines = new ArrayList<>();
        Viewer(UUID id) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(id, "QueueTest"));
        }
        @Override public void sendActionBar(Component line) {
            lines.add(PlainTextComponentSerializer.plainText().serialize(line));
        }
        String last() { return lines.getLast(); }
    }

    @Test void provisionalCountsMatchTheRealQueueWithFixedAndFillableGroups() {
        for (int singles = 0; singles <= 8; singles++) for (int pairs = 0; pairs <= 4; pairs++) {
            var queue = new MatchQueue(32, 10);
            var counts = new QueueFeedback.Counts();
            var parties = new ArrayList<Squad>();
            parties.add(signup(1, false));
            parties.add(signup(2, false));
            parties.add(signup(3, true));
            for (int i = 0; i < singles; i++) parties.add(signup(1, true));
            for (int i = 0; i < pairs; i++) parties.add(signup(2, true));
            for (var party : parties) {
                assertTrue(queue.enqueue(NORMAL, party, 10));
                for (var ignored : party.members()) counts.add(party, 10);
            }
            assertEquals(1, counts.secondsLeft(209, 10, 32));
            assertEquals(0, counts.secondsLeft(210, 10, 32));
            assertEquals(0, counts.secondsLeft(10, 10, 1));
            assertEquals(queue.poll(210, map -> 32).getFirst().squads().size(), counts.teams());
        }
    }

    private static Squad signup(int size, boolean fill) {
        return new Squad(java.util.stream.Stream.generate(UUID::randomUUID).limit(size).toList(), false, fill);
    }

    @Test void elapsedIsPersonalButTheOldestSignupSetsThePoolDeadline() {
        var a = new Viewer(UUID.randomUUID());
        var b = new Viewer(UUID.randomUUID());
        var other = new Viewer(UUID.randomUUID());
        feedback.join(a, NORMAL, new Squad(List.of(a.getUuid()), true), "试验场", 6, 4, 0);
        feedback.join(b, NORMAL, new Squad(List.of(b.getUuid()), false), "试验场", 6, 4, 40);
        feedback.join(other, new Pool("proving", "SECRET"), new Squad(List.of(other.getUuid()), false), "试验场", 6, 4, 40);
        feedback.tick(40, 30, p -> MATCHING);
        assertTrue(a.last().contains("00:02  试验场 常规  2人 2/4队  28秒出发"));
        assertTrue(b.last().contains("00:00  试验场 常规  2人 2/4队  28秒出发"));
        assertTrue(other.last().contains("绝密  1人 1/4队  30秒出发"));
        assertTrue(b.last().contains("/cv cancel"));
        feedback.tick(45, 30, p -> MATCHING);
        assertEquals(1, a.lines.size());
        feedback.cancel(a.getUuid(), a);
        feedback.tick(50, 30, p -> MATCHING);
        assertEquals("已取消匹配", a.last());
        assertTrue(b.last().contains("1人 1/4队  30秒出发"));
        assertEquals(1, other.lines.size());
    }

    @Test void customNamesCannotPushTheCancelCommandOffTheActionBar() {
        var player = new Viewer(UUID.randomUUID());
        var party = new Squad(List.of(player.getUuid()), false);
        feedback.join(player, NORMAL, party, "一二三四五六七八九十", 4, 4, 0);
        feedback.tick(0, 30, p -> MATCHING);
        assertTrue(player.last().contains("一二三四… 常规"));
        assertTrue(player.last().endsWith("/cv cancel"));
    }

    @Test void deploymentRestartsTheClockAndNeverClearsAReplacementHud() {
        var player = new Viewer(UUID.randomUUID());
        var party = new Squad(List.of(player.getUuid()), false);
        feedback.join(player, NORMAL, party, "试验场", 4, 6, 45);
        feedback.tick(50, 30, p -> MATCHING);
        feedback.tick(645, 30, p -> DEPLOYING);
        assertEquals("正在部署 · 试验场 常规 · 地图准备中 00:00", player.last());
        feedback.tick(1905, 30, p -> DEPLOYING);
        assertTrue(player.last().endsWith("01:03"));
        player.sendActionBar(Component.text("正在撤离"));
        feedback.tick(1910, 30, p -> DONE);
        feedback.tick(1920, 30, p -> fail());
        assertEquals("正在撤离", player.last());
        feedback.join(player, NORMAL, party, "试验场", 4, 6, 1930);
        feedback.tick(1930, 30, p -> MATCHING);
        assertTrue(player.last().contains("匹配中 00:00"));
        var replacement = new Viewer(player.getUuid());
        feedback.cancel(player.getUuid(), replacement);
        assertTrue(replacement.lines.isEmpty());
        assertTrue(player.last().contains("匹配中"));
    }
}
