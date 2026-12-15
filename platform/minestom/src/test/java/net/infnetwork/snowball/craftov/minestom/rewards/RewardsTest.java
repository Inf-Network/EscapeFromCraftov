package net.infnetwork.snowball.craftov.minestom.rewards;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.rewards.DailyTasks.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

final class RewardsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Profile p = new Profile(UUID.randomUUID(), "Tester");
    private final ArrayList<String> messages = new ArrayList<>();

    private DailyTasks day(String time) {
        var clock = Clock.fixed(Instant.parse("2026-12-14T" + time + "Z"), ZoneOffset.UTC);
        return new DailyTasks(Map.of("rustport", "锈港"), true, true, clock, new Random(17));
    }

    private static Profile.TaskState task(DailyTasks.Kind kind, int target) {
        var task = new Profile.TaskState();
        task.kind = kind.name();
        task.target = target;
        task.reward = 1000;
        task.xp = 400;
        return task;
    }

    @Test void resetsAtFourAndRejectsStaleOrDuplicateRerolls() {
        var early = day("03:59:59");
        var next = day("04:00:00");
        assertTrue(early.refresh(p));
        assertFalse(early.refresh(p));
        long old = p.taskDay;
        assertEquals(3, p.tasks.stream().map(t -> t.kind).distinct().count());
        p.money = DailyTasks.COST * 2;
        String kind = p.tasks.getFirst().kind;
        assertFalse(next.reroll(p, 0, old, kind).changed());
        assertTrue(next.refresh(p));
        assertEquals(old + 1, p.taskDay);
        kind = p.tasks.getFirst().kind;
        assertTrue(next.reroll(p, 0, p.taskDay, kind).changed());
        assertFalse(next.reroll(p, 0, p.taskDay, kind).changed());
        assertEquals(3000, p.money);
        assertEquals(3, p.tasks.stream().map(t -> t.kind).distinct().count());
        p.tasks.getFirst().done = true;
        assertFalse(next.reroll(p, 0, p.taskDay, p.tasks.getFirst().kind).changed());
        p.money = 0;
        assertFalse(next.reroll(p, 1, p.taskDay, p.tasks.get(1).kind).changed());
    }

    @Test void closedMapIsReplacedForFreeAndFinishedSlotsAreKept() {
        var tasks = day("12:00:00");
        p.taskDay = tasks.today();
        var closed = task(EXTRACT_MAP, 1);
        closed.map = "retired";
        p.tasks.addAll(List.of(closed, task(SEARCH, 3), task(EXTRACT, 1)));
        closed.done = true;
        assertFalse(tasks.refresh(p));
        closed.done = false;
        assertTrue(tasks.refresh(p));
        assertNotSame(closed, p.tasks.getFirst());
        assertEquals(0, p.money);
    }

    @Test void anUnavailableImportedTaskIsReplacedForFreeWithoutResettingOtherProgress() {
        var tasks = day("12:00:00");
        p.taskDay = tasks.today();
        p.money = 127;
        var paid = task(HEADSHOT, 3);
        paid.done = true;
        paid.progress = 3;
        var unavailable = task(MELEE_KILL, 2);
        unavailable.progress = 1;
        var valid = task(SEARCH, 9);
        valid.progress = 7;
        p.tasks.addAll(List.of(paid, unavailable, valid));
        var previous = p.tasks;
        assertTrue(tasks.refresh(p));
        assertSame(unavailable, previous.get(1));
        assertSame(paid, p.tasks.getFirst());
        assertSame(valid, p.tasks.getLast());
        assertEquals(7, valid.progress);
        var replacement = p.tasks.get(1);
        assertFalse(List.of(HEADSHOT.name(), MELEE_KILL.name(), SEARCH.name()).contains(replacement.kind));
        assertEquals(0, replacement.progress);
        assertFalse(replacement.done);
        assertEquals(0, p.stat("tasks_done"));
        assertEquals(127, p.money);
        assertFalse(tasks.refresh(p));
        assertSame(replacement, p.tasks.get(1));
        assertFalse(tasks.reroll(p, 1, p.taskDay, unavailable.kind).changed());
        assertEquals(127, p.money);
    }

    @Test void multipleRetiredTasksAndAClosedMapNeverProduceDuplicateAssignments() {
        var tasks = new DailyTasks(Map.of(), false, false,
                Clock.fixed(Instant.parse("2026-12-14T08:00:00Z"), ZoneOffset.UTC), new Random(42));
        p.taskDay = tasks.today();
        p.tasks.addAll(List.of(task(HEADSHOT, 2), task(MELEE_KILL, 1), task(EXTRACT_MAP, 1)));
        assertTrue(tasks.refresh(p));
        assertEquals(3, p.tasks.stream().map(t -> t.kind).distinct().count());
        assertTrue(p.tasks.stream().allMatch(t -> List.of(PLAYER_KILL, SEARCH, EXTRACT, EXTRACT_VALUE)
                .contains(DailyTasks.Kind.valueOf(t.kind))));
        assertFalse(tasks.refresh(p));
        p.money = DailyTasks.COST;
        String kind = p.tasks.getFirst().kind;
        assertTrue(tasks.reroll(p, 0, p.taskDay, kind).changed());
        assertNotEquals(kind, p.tasks.getFirst().kind);
        assertEquals(0, p.money);
    }

    @Test void completingTheReplacementPaysTheDailyBonusOnce() {
        var tasks = day("12:00:00");
        p.taskDay = tasks.today();
        p.tasks.addAll(List.of(task(HEADSHOT, 1), task(MELEE_KILL, 1), task(EXTRACT, 1)));
        p.tasks.getFirst().done = p.tasks.getLast().done = true;
        p.level = 8; // Keep the separate level-up payout out of this balance check.
        assertTrue(tasks.refresh(p));
        var replacement = p.tasks.get(1);
        assertNotEquals(MELEE_KILL.name(), replacement.kind);
        replacement.progress = replacement.target - 1;
        var kind = DailyTasks.Kind.valueOf(replacement.kind);
        for (int i = 0; i < 2; i++) {
            if (kind == EXTRACT_MAP || kind == EXTRACT_VALUE) tasks.extraction(p, "rustport", 150000, messages);
            else tasks.event(p, kind);
        }
        assertTrue(replacement.done);
        assertEquals(replacement.reward + DailyTasks.BONUS, p.money);
        assertEquals(1, p.stat("tasks_done"));
    }

    @Test void mapAndSingleRaidThresholdPayOnceIncludingAllDoneBonus() {
        var tasks = day("12:00:00");
        p.taskDay = tasks.today();
        var map = task(EXTRACT_MAP, 1);
        map.map = "rustport";
        p.tasks.addAll(List.of(map, task(EXTRACT_VALUE, 30000), task(EXTRACT, 2)));
        tasks.extraction(p, "proving", 29999, messages);
        assertEquals(0, map.progress);
        assertEquals(0, p.tasks.get(1).progress);
        tasks.extraction(p, "rustport", 30000, messages);
        tasks.extraction(p, "rustport", 99999, messages);
        assertEquals(3, p.stat("tasks_done"));
        assertEquals(33000, p.money);
        assertEquals(2, p.level);
        assertEquals(400, p.xp);
        assertEquals(1200, p.seasonXp);
        assertTrue(p.tasks.stream().allMatch(t -> t.done));
    }

    @Test void rollbackUndoesLevelMoneyBonusAndTaskProgress() {
        var tasks = day("12:00:00");
        p.taskDay = tasks.today();
        p.tasks.addAll(List.of(task(AI_KILL, 1), task(BOSS_KILL, 1), task(SEARCH, 1)));
        SeasonPass.sync(p);
        RaidRecovery.begin(p, "r", "rustport", "NORMAL", false, 0, 0);
        tasks.event(p, AI_KILL);
        tasks.event(p, BOSS_KILL);
        tasks.event(p, SEARCH);
        assertEquals(33000, p.deployment.earned);
        assertTrue(RaidRecovery.voidRaid(p, 5000));
        assertEquals(0, p.money);
        assertEquals(0, p.stat("tasks_done"));
        assertEquals(1, p.level);
        assertEquals(0, p.seasonXp);
        assertTrue(p.tasks.stream().noneMatch(t -> t.done));
        assertFalse(RaidRecovery.voidRaid(p, 5000));
    }

    @Test void remindersCountOnlyNewUnclaimedTiersAndStopAtForty() {
        SeasonPass.sync(p);
        p.seasonXp = 37 * SeasonPass.STEP;
        RaidRecovery.begin(p, "r", "proving", "NORMAL", false, 0, 0);
        var departure = p.deployment;
        p.seasonXp = 38 * SeasonPass.STEP - 1;
        assertNull(SeasonPass.reminder(p, departure, CATALOG));
        p.seasonXp = Long.MAX_VALUE;
        p.seasonClaimed.add(39);
        assertEquals("赛季通行证升至第 40 级！新增 2 档奖励，回大厅输入 /cv season 领取。",
                SeasonPass.reminder(p, departure, CATALOG));
        p.seasonClaimed.addAll(List.of(38, 40));
        assertNull(SeasonPass.reminder(p, departure, CATALOG));
        p.seasonClaimed.clear();
        departure.seasonXp = 40 * SeasonPass.STEP;
        assertNull(SeasonPass.reminder(p, departure, CATALOG));
        departure.seasonXp = 0;
        departure.seasonId = "previous";
        assertNull(SeasonPass.reminder(p, departure, CATALOG));
    }

    @Test void seasonResetsAndEveryRewardUsesItsOriginalTierAndStackLimit() {
        p.seasonXp = 100000;
        p.seasonClaimed.add(1);
        SeasonPass.sync(p);
        assertEquals(0, p.seasonXp);
        assertTrue(p.seasonClaimed.isEmpty());
        assertFalse(SeasonPass.claim(p, CATALOG, 1).changed());
        p.seasonXp = 41000;
        assertEquals(40, SeasonPass.tier(p));
        assertFalse(SeasonPass.claim(p, CATALOG, 41).changed());
        assertTrue(SeasonPass.claim(p, CATALOG, 3).changed());
        assertEquals(List.of("medkit_s", "medkit_s"), p.mailbox.stream().map(i -> i.id).toList());
        for (int i = 1; i <= 40; i++) {
            if (i != 3) assertTrue(SeasonPass.claim(p, CATALOG, i).changed());
            assertFalse(SeasonPass.claim(p, CATALOG, i).changed());
        }
        assertEquals(40, p.seasonClaimed.size());
        assertTrue(p.mailbox.stream().allMatch(i -> i.amount <= CATALOG.stack(i.id)));
        assertEquals("dm14", p.mailbox.getLast().id);
        assertEquals(3400, SeasonPass.reward(1).money());
    }

    @Test void collectionCountsKnownUniqueIdsIncludingSecurePackedAndNewOverflow() {
        var book = new CollectionBook(CATALOG);
        var ids = book.ids();
        assertTrue(ids.size() > 4);
        p.collected.add("removed");
        p.mailbox.add(new ItemRecord(ids.getFirst(), 1));
        var trial = new ItemRecord(ids.getFirst(), 1);
        trial.test = true;
        p.secure.add(trial);
        assertTrue(book.register(p, 1, messages).isEmpty());
        assertEquals(0, book.percent(p));
        ItemRecord pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(new ItemRecord(ids.getFirst(), 1));
        p.loadout.put(36, pack);
        p.secure.add(new ItemRecord(ids.get(1), 1));
        for (String id : ids.subList(2, ids.size())) p.mailbox.add(new ItemRecord(id, 1));
        assertEquals(ids.size(), book.register(p, 1, messages).size());
        assertTrue(book.register(p, 1, messages).isEmpty());
        assertEquals(100, book.percent(p));
        assertEquals(4, p.collectionRewards.size());
        assertEquals(3200000, p.money);
    }
}
