package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

final class RaidTeamStatusTest {
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID(), third = UUID.randomUUID();
    private final RaidTeamStatus raid = new RaidTeamStatus();
    private final List<UUID> squad = List.of(first, second, third);

    @Test void originalOrderAndNamesSurviveRequeueWithoutLookingUpOtherConnections() {
        raid.committed(third, 1, "原队员", true, false);
        raid.committed(first, 1, "小白", false, false);
        raid.committed(third, 1, "后来的名字", false, false);
        assertEquals(List.of("阵亡 小白", "存活 ❤42 阿明", "已撤离 原队员"), raid.rows(1, squad, id -> {
            assertEquals(second, id);
            return RaidTeamStatus.active("阿明", false, 42);
        }));
        assertTrue(raid.rows(2, List.of(third), id -> fail("foreign squad lookup")).isEmpty());
        var later = new RaidTeamStatus();
        assertEquals(List.of("倒地 后来的名字"), later.rows(1, List.of(third),
                id -> RaidTeamStatus.active("后来的名字", true, 0)));
    }

    @Test void pendingWritesAndFailureCannotPublishAResult() {
        var tasks = new ArrayDeque<Runnable>();
        var barrier = new Game.Settlements(tasks::add);
        for (UUID id : List.of(first, second)) {
            var saved = new CompletableFuture<Void>();
            assertTrue(barrier.startRaid(id, new SeatLifecycle(), null, () -> saved, error -> {
                if (error == null) raid.committed(id, 1, "小白", false, true);
            }));
            if (id.equals(first)) saved.completeExceptionally(new IllegalStateException("write failed"));
            else saved.complete(null);
            assertTrue(barrier.contains(id));
            assertEquals(List.of("结算中"), raid.rows(1, List.of(id), ignored -> "结算中"));
            tasks.remove().run();
            assertFalse(barrier.contains(id));
        }
        assertEquals(List.of("状态未确认", "失踪 小白"), raid.rows(1, List.of(first, second), ignored -> "状态未确认"));
    }

    @Test void packedRowsKeepTheStateAndHealthAheadOfLongChineseNames() {
        String name = "一二三四五六七八九十一二三四五六";
        raid.committed(third, 1, name, true, false);
        var lines = raid.rows(1, squad, id -> RaidTeamStatus.active(name, id.equals(second), 100));
        var panel = new PanelLayout("raid");
        List<Component> rows = lines.stream().<Component>map(Component::text).toList();
        var body = panel.render(Map.of("squad", new PanelLayout.Tile("normal", null, null)), Map.of("squad", rows));
        var text = PlainTextComponentSerializer.plainText().serialize(body);
        for (String state : List.of("存活 ❤100", "倒地", "已撤离")) assertTrue(text.contains(state + " 一二"), text);
        assertFalse(text.contains(name));
        assertEquals(3, text.lines().filter(line -> line.contains("…")).count());
    }
}
