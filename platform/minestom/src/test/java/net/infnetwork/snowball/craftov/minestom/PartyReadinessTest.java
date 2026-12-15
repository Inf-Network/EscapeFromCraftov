package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.DeploymentPolicy.Quote;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class PartyReadinessTest {
    private static final UUID LEADER = UUID.randomUUID(), B = UUID.randomUUID(), C = UUID.randomUUID();
    private static final List<UUID> TEAM = List.of(LEADER, B, C);
    private static final int LEVEL = RankRules.INSTANCE.minLevel();
    private static final Quote READY = new Quote(60000, 60000, 32000, 5000, 32000, true);
    private static final Quote CASH = new Quote(73677, 60000, 32000, 2999, 31999, false);
    private static final Quote GEAR = new Quote(15819, 60000, 32000, 1300, 37921, true);

    @Test void soloRankPreviewUsesPrivateStatusAndTheActualAccountGate() {
        for (int level : List.of(LEVEL - 1, LEVEL, LEVEL + 1)) {
            boolean eligible = level >= LEVEL;
            var check = PartyReadiness.check(LEADER, List.of(LEADER), true, id -> true, id -> level, id -> READY);
            String hint = PartyReadiness.rankHint(level);
            assertTrue(hint.contains("排位赛需要账号等级 " + LEVEL));
            assertTrue(hint.contains("本人等级 " + level + " · " + (eligible ? "已达到" : "未达到")));
            assertTrue(hint.contains("排位不影响匹配池"));
            var lines = TerminalMenu.summary(1, READY, check);
            assertEquals(3, lines.size());
            var last = PlainTextComponentSerializer.plainText().serialize(lines.getLast());
            assertTrue(last.startsWith(eligible ? "本人就绪" : "本人未就绪"), last);
            assertEquals(eligible, check.personal() == null);
        }
        var gate = PartyReadiness.check(LEADER, List.of(LEADER), true, id -> true, id -> LEVEL, id -> CASH);
        assertEquals(CASH.rejection(), gate.personal());
        assertTrue(PartyReadiness.rankHint(LEVEL).contains("已达到"));
    }

    @Test void countsPeopleOnceAndNeverKeepsAnotherMembersReason() {
        var check = PartyReadiness.check(LEADER, TEAM, true, id -> true,
                id -> id.equals(B) ? LEVEL - 1 : LEVEL, id -> id.equals(LEADER) ? READY : GEAR);
        assertEquals("未就绪 2 人", check.status());
        assertNull(check.personal());
        assertEquals("本人就绪", check.details());
        var swapped = PartyReadiness.check(LEADER, TEAM, false, id -> true,
                id -> fail("unranked"), id -> id.equals(LEADER) ? READY : CASH);
        assertEquals(check, swapped);
    }

    @Test void exactEntryWithoutPremiumIsEnoughAndNoFillSeatIsRequired() {
        assertEquals(0, READY.charged());
        var check = PartyReadiness.check(LEADER, List.of(LEADER, B), true, id -> true, id -> LEVEL, id -> READY);
        assertEquals(0, check.missing());
        assertEquals("全员就绪", check.status());
    }

    @Test void unavailableMembersAreCountedWithoutReadingProfiles() {
        var check = PartyReadiness.check(LEADER, TEAM, true, LEADER::equals,
                id -> { assertEquals(LEADER, id); return LEVEL; },
                id -> { assertEquals(LEADER, id); return GEAR; });
        assertEquals(3, check.missing());
        assertEquals(GEAR.rejection(), check.personal());
    }

    @Test void memberChecksOnlySelfAndUsesTheSelectedRankAndTier() {
        var rank = PartyReadiness.check(B, TEAM, true, id -> { assertEquals(B, id); return true; },
                id -> LEVEL - 1, id -> fail("rank already blocks deployment"));
        assertTrue(rank.details().contains("排位赛需要账号等级 " + LEVEL));
        for (var quote : List.of(READY, GEAR, CASH)) {
            var result = PartyReadiness.check(B, TEAM, false, id -> true, id -> fail(),
                    id -> { assertEquals(B, id); return quote; });
            assertEquals(quote.rejection(), result.personal());
            assertEquals(quote == READY ? "本人就绪" : "本人未就绪", result.status());
        }
    }

    @Test void originalThreeRowsKeepStatusEvenAtMaximumBalanceAndMinimumViewport() {
        var rich = new Quote(60000, 60000, 32000, 5000, Long.MAX_VALUE, true);
        for (boolean painted : List.of(true, false)) {
            for (boolean leader : List.of(true, false)) {
                var check = new PartyReadiness(leader, 1, GEAR.rejection());
                var rows = TerminalMenu.summary(3, rich, check);
                assertEquals(3, rows.size());
                var page = new TerminalDialog(painted ? new PanelLayout("deploy") : null, "部署行动");
                page.info(rows, check.details(), () -> {});
                page.roster("小队 3 人 · 甲、乙、丙", false);
                var body = page.build("返回", () -> {}).metadata().body();
                assertEquals(painted ? 2 : 4, body.size());
                for (var block : body) assertTrue(((DialogBody.PlainMessage) block).width() <= 300);
                var info = (DialogBody.PlainMessage) body.get(painted ? 0 : 2);
                String text = PlainTextComponentSerializer.plainText().serialize(info.contents());
                assertTrue(text.contains(leader ? "未就绪 1 人" : "本人未就绪"), text);
            }
        }
    }
}
