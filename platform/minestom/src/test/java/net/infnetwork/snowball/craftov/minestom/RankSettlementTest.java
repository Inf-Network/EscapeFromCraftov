package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class RankSettlementTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private static final Exit EXIT = new Exit("boat", "快艇", Pos.ZERO, 3, Type.PAID, 6, 5000, 0, 0, "", 0, 1);
    private static final RaidProgress WIN = new RaidProgress("试验场", "撤离成功 · 快艇", true, false, 73);
    private final UUID id = UUID.randomUUID();
    @TempDir Path root;
    private Accounts accounts;
    private Profile p;

    @BeforeEach void open() throws IOException {
        accounts = new Accounts(root, 5000, CATALOG);
        p = accounts.load(id, "Tester").join();
        accounts.attach(p);
        TestContracts.prepare(p);
    }

    @AfterEach void close() { accounts.shutdown(); }

    @Test void oneCommitIncludesTheFeeLevelRewardReportAndOnlyThisRaidsCredits() throws IOException {
        p.level = 3;
        p.xp = RankRules.nextLevel(3) - 1;
        p.addStat("kills", 12);
        long money = p.money;
        accounts.begin(id, "r", POOL).join();
        var cargo = accounts.cargo(id, true);
        assertTrue(cargo.accept(new ItemRecord("gold_bar", 1), -1));
        accounts.score(id, "kills");
        accounts.score(id, "ai_kills");
        var save = accounts.settle(id, "r", EXIT, false, false, cargo, WIN);
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", EXIT, false, false, cargo, WIN).join());
        save.join();
        int guide = p.tutorialMask;
        assertEquals(24, guide);
        close();
        open();
        assertEquals(guide, p.tutorialMask);
        assertEquals(4, p.level);
        assertEquals(money - 5000 + 20000, p.money);
        assertEquals(314, p.xp);
        assertEquals(315, p.seasonXp);
        assertEquals(1018, p.rankPoints);
        assertEquals(1, p.reports.size());
        var r = p.reports.getFirst();
        assertEquals("常规 · 排位", r.tier);
        assertEquals(73, r.seconds);
        assertEquals(18, r.rankDelta);
        assertEquals(68000, r.profit);
        assertEquals(20000, r.levelReward);
        assertEquals(1, r.kills);
        assertEquals(1, r.aiKills);
        assertEquals(13, p.stat("kills"));
        assertEquals(1, p.stat("ai_kills"));
        assertNull(p.deployment);
    }

    @Test void practiceCompletionWaitsForLobbyAndSurvivesReconnectOnce() throws IOException {
        long before = p.money;
        p.tutorialMask = 39;
        accounts.guide(id, true, Guide.Step.DEPLOY, Guide.Step.EXTRACT).join();
        assertEquals(63, p.tutorialMask);
        assertFalse(p.tutorialDone);
        assertEquals(before, p.money);
        assertNull(p.deployment);
        assertTrue(p.tasks.stream().noneMatch(t -> t.done || t.progress != 0));
        close();
        open();
        assertEquals(63, p.tutorialMask);
        accounts.guide(id, false).join();
        accounts.guide(id, false, Guide.Step.TERMINAL).join();
        assertTrue(p.tutorialDone);
        assertEquals(before + Guide.RULES.reward, p.money);
        close();
        open();
        accounts.guide(id, false).join();
        assertEquals(before + Guide.RULES.reward, p.money);
        assertTrue(p.mail.isEmpty());
        assertTrue(p.reports.isEmpty());
    }

    @Test void failedExtractionAlsoRestoresTheGuideReward() throws IOException {
        p.tutorialMask = 47;
        long money = p.money;
        accounts.begin(id, "r", POOL).join();
        var cargo = accounts.cargo(id, true);
        var journal = Files.createFile(root.resolve("minestom-data/players/" + id + ".json.unsaved"));
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", EXIT, false, false, cargo, WIN).join());
        assertEquals(47, p.tutorialMask);
        assertFalse(p.tutorialDone);
        assertEquals(money, p.money);
        Files.delete(journal);
    }

    @Test void failedWriteRollsBackEverythingAndRestartVoidsOnce() throws IOException {
        p.level = 3;
        p.xp = RankRules.nextLevel(3) - 1;
        var reports = p.reports;
        long money = p.money;
        accounts.begin(id, "r", POOL).join();
        // Emulate a season rollover between deployment and the rejected settlement.
        p.seasonId = "previous";
        p.seasonXp = 100;
        p.seasonClaimed.add(1);
        accounts.score(id, "kills");
        var cargo = accounts.cargo(id, true);
        var journal = Files.createFile(root.resolve("minestom-data/players/" + id + ".json.unsaved"));
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", EXIT, false, false, cargo, WIN).join());
        assertSame(reports, p.reports);
        assertEquals(0, p.tutorialMask);
        assertEquals("r", p.activeRaid);
        assertEquals(1000, p.rankPoints);
        assertEquals(3, p.level);
        assertEquals(RankRules.nextLevel(3) - 1, p.xp);
        assertEquals(money, p.money);
        assertEquals("previous", p.seasonId);
        assertEquals(100, p.seasonXp);
        assertTrue(p.seasonClaimed.contains(1));
        accounts.release(id);
        close();
        Files.delete(journal);
        open();
        assertNull(p.activeRaid);
        assertEquals(1, p.mail.size());
        assertTrue(p.reports.isEmpty());
        assertEquals(1000, p.rankPoints);
        assertEquals(0, p.stat("kills"));
        assertEquals(3, p.level);
        assertEquals(money, p.money);
    }

    @Test void protectedItemsAndBorrowedGearAreNotLostAndMissingGivesNoXp() {
        p.level = 3;
        p.loadout.clear();
        p.secure.add(new ItemRecord("gold_bar", 2));
        accounts.begin(id, "r", POOL).join();
        var cargo = accounts.cargo(id, true);
        var trial = new ItemRecord("lion_statue", 1);
        trial.test = true;
        assertTrue(cargo.accept(trial, -1));
        assertTrue(cargo.accept(new ItemRecord("gold_bar", 1), -1));
        accounts.score(id, "kills");
        var missing = new RaidProgress("试验场", "失踪", true, true, 90);
        accounts.settle(id, "r", null, false, false, cargo, missing).join();
        assertEquals(68000, p.reports.getFirst().lostValue);
        assertEquals(-10, p.reports.getFirst().rankDelta);
        assertEquals(0, p.xp);
        assertEquals(0, p.stat("kills"));
        assertEquals(2, p.secure.getFirst().amount);
    }

    @Test void wearAndConsumptionChangeTheReportAndLifetimeTotalByTheSameAmount() throws IOException {
        p.loadout.clear();
        var kit = new ItemRecord("medkit_s", 1);
        kit.dura = 120.0;
        p.loadout.put(3, kit);
        p.addStat("extracted_value", 777);
        accounts.begin(id, "worn", POOL).join();
        var cargo = accounts.cargo(id, true);
        cargo.at(3).dura = 60.0;
        var armor = new ItemRecord("armor_2", 1);
        armor.dura = 30.0;
        assertTrue(cargo.accept(armor, -1));
        accounts.settle(id, "worn", EXIT, false, false, cargo, WIN).join();
        close();
        open();
        // Half-worn armor is worth 5,000. Half the original medkit was spent (1,750).
        var report = p.reports.getFirst();
        assertEquals(3250, report.profit);
        assertEquals(3250, report.extractedValue);
        assertEquals(777 + 3250, p.stat("extracted_value"));
        assertEquals(0, report.rankDelta);
    }

    @Test void signedProfitAndReportHistorySurviveOnlySettledRaids() {
        p.level = 3;
        p.loadout.put(3, new ItemRecord("gold_bar", 1));
        p.addStat("extracted_value", 1234);
        accounts.begin(id, "r", POOL).join();
        var cargo = accounts.cargo(id, true);
        assertTrue(cargo.consume(3, cargo.at(3), 1));
        accounts.settle(id, "r", EXIT, false, false, cargo, WIN).join();
        assertEquals(-68000, p.reports.getFirst().profit);
        assertEquals(0, p.reports.getFirst().extractedValue);
        assertEquals(1234, p.stat("extracted_value"));
        assertEquals(-5, p.reports.getFirst().rankDelta);
        for (int i = 1; i <= 21; i++) {
            String key = "r" + i;
            accounts.begin(id, key, POOL).join();
            accounts.settle(id, key, null, false, false, accounts.cargo(id, true),
                    new RaidProgress("试验场", key, false, false, i)).join();
        }
        assertEquals(20, p.reports.size());
        assertEquals("r21", p.reports.getFirst().outcome);
        assertEquals("r2", p.reports.getLast().outcome);
        assertEquals(995, p.rankPoints);
        accounts.begin(id, "cancel", POOL).join();
        accounts.settle(id, "cancel", null, false, true, accounts.cargo(id, true), WIN).join();
        assertEquals("r21", p.reports.getFirst().outcome);
        assertEquals(995, p.rankPoints);
    }

    @Test void appraisalIncludesWearAndNestedGearOnlyOnce() {
        var rig = new ItemRecord("rig_1", 1);
        var armor = new ItemRecord("armor_2", 1);
        armor.dura = 30.0;
        rig.contents = List.of(armor, new ItemRecord("knife_starter", 1));
        assertEquals(2000 + 5000, CATALOG.gearValue(rig));
        armor.test = true;
        assertEquals(2000, CATALOG.gearValue(rig));
    }
}
