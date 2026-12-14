package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RankIndex;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class RankPanelTest {
    private final Profile p = new Profile(UUID.randomUUID(), "Ada");

    private static String body(TerminalDialog page) {
        var dialog = page.build("返回", () -> {});
        if (dialog instanceof Dialog.MultiAction menu) {
            int width = menu.actions().stream().mapToInt(b -> b.width()).max().orElseThrow();
            assertTrue(menu.columns() * width + 10 * (menu.columns() - 1) <= 320 - 20);
            assertTrue(menu.exitAction().width() <= 300);
        }
        assertTrue(dialog.metadata().body().size() <= 5, "one widget per section");
        var result = new StringBuilder();
        for (var part : dialog.metadata().body()) {
            var line = assertInstanceOf(DialogBody.PlainMessage.class, part);
            assertTrue(line.width() <= 300);
            var text = assertInstanceOf(TextComponent.class, line.contents());
            assertNull(text.clickEvent());
            result.append(text.content()).append('\n');
        }
        return result.toString();
    }

    private static void click(TerminalDialog page, String label) {
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回", () -> {}));
        var button = dialog.actions().stream().filter(a -> ((TextComponent) a.label()).content().equals(label))
                .findFirst().orElseThrow();
        var command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
        assertTrue(command.startsWith("/cv ui "));
        page.action(command.substring(7)).run();
    }

    private Profile.RaidReport add(int number) {
        var report = new Profile.RaidReport();
        report.map = "地图" + number;
        report.tier = "常规 · 排位";
        report.outcome = "撤离成功";
        report.seconds = 137;
        report.kills = 2;
        report.aiKills = 3;
        report.rankDelta = 12;
        report.xp = 205;
        p.reports.add(report);
        return report;
    }

    @Test void overviewShowsLifetimeCountersBothBoardsAndFiveRecentResults() {
        for (int i = 1; i <= 6; i++) add(i);
        p.stats.put("raids", 35L);
        p.stats.put("extracts", 12L);
        p.stats.put("deaths", 23L);
        p.stats.put("kills", 41L);
        p.stats.put("ai_kills", 123L);
        p.stats.put("extracted_value", 1234567L);
        var row = new RankIndex.Row(UUID.randomUUID(), "<离线>\n名", 1851, 153_400_000L);
        var text = body(RankPanel.overview(p, new RankIndex.Board(List.of(row), List.of(row), false, false), () -> {}, () -> {}));
        assertTrue(text.contains("出击 35 · 撤离 12 · 阵亡 23"));
        assertTrue(text.contains("击败干员 41 · 击败守卫 123"));
        assertTrue(text.contains("累计带出 ◈1,234,567"));
        assertTrue(text.contains("1. <离线> 名 · 传奇 · 1851"));
        assertTrue(text.contains("1. <离线> 名 · ◈1.53亿"));
        assertTrue(text.contains("地图5"));
        assertFalse(text.contains("地图6"));
    }

    @Test void pagesUseTheSameIndicesAsChatAndStopAfterTwenty() {
        for (int i = 1; i <= 21; i++) add(i);
        var selected = new AtomicInteger(-1);
        var page = RankPanel.list(p, 6, selected::set, selected::set, () -> {});
        String text = body(page);
        assertTrue(text.contains("地图7") && text.contains("地图9"));
        assertFalse(text.contains("地图6") || text.contains("地图10"));
        click(page, "战报 #9");
        assertEquals(8, selected.get());
        click(page, "下一页");
        assertEquals(9, selected.get());
        click(page, "上一页");
        assertEquals(3, selected.get());
        var last = body(RankPanel.list(p, 20, i -> {}, i -> {}, () -> {}));
        assertTrue(last.contains("地图20"));
        assertFalse(last.contains("地图21"));
    }

    @Test void longNamesLeaveTwoRowsForSelectionAndNavigation() {
        for (int i = 1; i <= 20; i++) {
            var r = add(i);
            r.map = "港区".repeat(18) + "夜班";
            r.tier = "常规 · 排位";
            r.outcome = "撤离成功 · " + "海岸车站".repeat(8);
            r.profit = 12_345_678L;
        }
        for (int offset = 0; offset < 20; offset += 3) {
            var page = RankPanel.list(p, offset, i -> {}, i -> {}, () -> {});
            var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回", () -> {}));
            assertTrue(dialog.actions().size() <= 6);
            assertEquals(2 * Math.min(3, 20 - offset), body(page).lines().count());
            var hint = assertInstanceOf(TextComponent.class, dialog.actions().getFirst().tooltip());
            assertTrue(hint.content().contains("干员 2 / 守卫 3"));
            assertTrue(body(page).contains("…"));
            assertFalse(body(page).contains("夜班"));
            assertTrue(body(RankPanel.single(p, offset, i -> {})).contains("夜班"));
        }
    }

    @Test void signedReportsAndLegacyFallbacksAreDistinct() {
        var recent = add(1);
        recent.profit = -500L;
        recent.levelReward = 20_000L;
        var loss = add(2);
        loss.lostValue = 2400;
        loss.rankDelta = -12;
        var old = add(3);
        old.extractedValue = 5000;
        old.outcome = null;
        var detail = body(RankPanel.single(p, 0, i -> {}));
        assertTrue(detail.contains("净收益 ◈-500"));
        assertTrue(detail.contains("升级奖励 ◈20,000"));
        assertTrue(detail.contains("经验 +205 · 排位分 +12"));
        assertTrue(detail.contains("2分17秒"));
        assertTrue(detail.contains("击败干员 2 · 击败守卫 3"));
        assertEquals(5, detail.lines().count());
        assertTrue(body(RankPanel.single(p, 1, i -> {})).contains("损失 ◈2,400"));
        assertTrue(body(RankPanel.single(p, 2, i -> {})).contains("带出 ◈5,000"));
        var empty = new Profile();
        assertTrue(body(RankPanel.list(empty, 0, i -> {}, i -> {}, () -> {})).contains("还没有行动记录"));
        assertTrue(body(RankPanel.overview(empty, new RankIndex.Board(List.of(), List.of(), true, false),
                () -> {}, () -> {})).contains("正在读取离线战绩"));
    }
}
