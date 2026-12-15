package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class SettlementScreenTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private static final Exit EXIT = new Exit("boat", "快艇", Pos.ZERO, 3, Type.PAID, 6, 5000, 0, 0, "", 0, 1);
    private final UUID id = UUID.randomUUID();
    private final Accounts.Receipt receipt = new Accounts.Receipt();
    @TempDir Path root;

    private static String body(TerminalDialog page) {
        var dialog = page.build("返回大厅", () -> {});
        if (dialog instanceof Dialog.MultiAction menu) {
            assertTrue(menu.columns() * menu.actions().getFirst().width() + 10 * (menu.columns() - 1) <= 300);
            assertTrue(menu.exitAction().width() <= 300);
            assertTrue(menu.actions().size() <= 6);
        }
        assertEquals(1, dialog.metadata().body().size());
        var text = new StringBuilder();
        for (var part : dialog.metadata().body()) {
            var line = assertInstanceOf(DialogBody.PlainMessage.class, part);
            assertTrue(line.width() <= 300);
            assertNull(line.contents().clickEvent());
            text.append(PlainTextComponentSerializer.plainText().serialize(line.contents())).append('\n');
        }
        return text.toString();
    }

    private static String body(SettlementScreen screen) {
        var sections = new ArrayList<SettlementScreen.Section>();
        var summary = screen.page(() -> fail(), () -> fail(), () -> fail(), sections::add);
        var dialog = assertInstanceOf(Dialog.MultiAction.class, summary.build("返回大厅", () -> {}));
        var text = new StringBuilder(body(summary));
        assertTrue(text.toString().lines().count() <= 6);
        for (var button : dialog.actions().subList(3, dialog.actions().size())) {
            var command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
            summary.action(command.substring(7)).run();
        }
        for (var section : sections) {
            var offset = new AtomicInteger();
            do {
                var part = section.page(offset.get(), offset::set);
                text.append(body(part));
                if (!(part.build("返回结算", () -> {}) instanceof Dialog.MultiAction menu)) break;
                var next = menu.actions().stream().filter(b -> ((TextComponent) b.label()).content().equals("下一页"))
                        .findFirst();
                if (next.isEmpty()) break;
                int first = offset.get();
                var command = assertInstanceOf(DialogAction.RunCommand.class, next.get().action()).command();
                part.action(command.substring(7)).run();
                assertEquals(first + 5, offset.get());
            } while (offset.get() < section.rows().size());
        }
        return text.toString();
    }

    @Test void extractionUsesCommittedReportAndOnlyCurrentLootWithoutAnotherWrite() throws IOException {
        var accounts = new Accounts(root, 0, CATALOG);
        try {
            var p = accounts.load(id, "tester").join();
            accounts.attach(p);
            TestContracts.prepare(p);
            p.level = 3;
            p.xp = RankRules.nextLevel(3) - 1;
            p.loadout.clear();
            p.loadout.put(3, new ItemRecord("screws", 2));
            p.secure.add(new ItemRecord("gold_bar", 1));
            p.mailbox.add(new ItemRecord("screws", 5));
            var bag = accounts.cargo(id, true);
            accounts.begin(id, "r", POOL, bag, 1).join();
            assertTrue(bag.accept(new ItemRecord("pocket_watch", 1), -1));
            accounts.score(id, "kills");
            accounts.score(id, "ai_kills");
            var win = new RaidProgress("试验场", "撤离成功 · 快艇", true, false, 73);
            accounts.settle(id, "r", EXIT, false, false, bag, win, null, 0, 0, receipt).join();
            var file = root.resolve("minestom-data/players/" + id + ".json");
            var bytes = Files.readAllBytes(file);
            var screen = SettlementScreen.capture(p, true, 68600, bag, receipt, CATALOG, null);
            assertNotNull(screen);
            assertNull(screen.spectatorSummary(id));
            String text = body(screen);
            assertTrue(text.contains("带入价值 ◈68,600 · 带出价值 ◈143,600"), text);
            assertTrue(text.contains("净收益 +◈75,000"), text);
            assertTrue(text.contains("击败干员 1 · 击败守卫 1"));
            assertTrue(text.contains("1分13秒"));
            assertTrue(text.contains("新收藏品 · 共 1 件\n古董怀表"), text);
            assertTrue(text.contains("升级奖励 ◈20,000"));
            assertTrue(text.contains("排位分 +" + p.reports.getFirst().rankDelta));
            assertFalse(text.contains("螺丝钉盒 ×5"));
            assertEquals(1, p.reports.size());
            assertArrayEquals(bytes, Files.readAllBytes(file));
        } finally { accounts.shutdown(); }
    }

    @Test void spectatorSummaryOnlyIncludesTheOwnersFrozenFigures() {
        var p = new Profile(id, "tester");
        var r = new Profile.RaidReport();
        r.map = "试验场\n";
        r.tier = "\u202e常规";
        r.outcome = "行动中阵亡 · 对方的名字";
        r.lostValue = 71000;
        r.seconds = 73;
        r.rankDelta = -12;
        r.xp = 250;
        r.kills = 1;
        r.aiKills = 3;
        p.reports.add(r);
        receipt.remains = List.of(new ItemRecord("gold_bar", 1));
        var bag = new Cargo(CATALOG, p, true);
        p.activeRaid = "pending";
        assertNull(SettlementScreen.capture(p, false, 100, bag, receipt, CATALOG, "临时昵称"));
        p.activeRaid = null;
        var screen = SettlementScreen.capture(p, false, 100, bag, receipt, CATALOG, "临时昵称");
        assertNotNull(screen);
        assertNull(screen.spectatorSummary(UUID.randomUUID()));
        var summary = screen.spectatorSummary(id);
        assertNotNull(summary);
        r.lostValue = 0;
        p.reports.clear();
        assertEquals("本人结算 · 阵亡 · 试验场 · 常规 · 1分13秒 · 损失 ◈71,000 · 击败干员 1 · 守卫 3"
                + " · 经验 +250 · 排位分 -12 · /cv report 重看", PlainTextComponentSerializer.plainText().serialize(summary));
    }

    @Test void deathShowsSecureValueAndLostItemsSeparatelyAndFreezesTheResult() {
        var p = new Profile(id, "tester");
        var r = new Profile.RaidReport();
        r.map = "试验场";
        r.tier = "常规";
        r.outcome = "行动中阵亡 · 环境";
        r.lostValue = 71000;
        r.rankDelta = -12;
        p.reports.add(r);
        p.secure.add(new ItemRecord("pocket_watch", 1));
        var drops = new ArrayList<ItemRecord>();
        for (int i = 0; i < 10; i++) drops.add(new ItemRecord("screws", 1));
        drops.add(new ItemRecord("knife_starter", 1));
        var trial = new ItemRecord("gold_bar", 2);
        trial.test = true;
        drops.add(trial);
        drops.add(new ItemRecord("gold_bar", 1));
        receipt.remains = drops;
        var screen = SettlementScreen.capture(p, false, 100, new Cargo(CATALOG, p, true), receipt, CATALOG, "临时昵称");
        assertNotNull(screen);
        drops.clear();
        p.secure.clear();
        String text = body(screen);
        assertTrue(text.contains("损失 ◈71,000"));
        assertTrue(text.contains("击败者 · 临时昵称"));
        assertTrue(text.contains("安全箱带出 ◈75,000"));
        assertTrue(text.contains("排位分 -12"));
        assertTrue(text.contains("金条 ×1"));
        assertTrue(text.indexOf("金条 ×1") < text.indexOf("螺丝钉盒 ×1"));
        assertFalse(text.contains("金条 ×2"));
        assertFalse(text.contains("古董怀表"));
        assertEquals(10, text.lines().filter(line -> line.contains(" ×")).count());
        assertTrue(screen.matches(p));
        assertFalse(screen.matches(null));
        assertFalse(screen.matches(new Profile(id, "reconnect")));
        p.activeRaid = "next";
        assertFalse(screen.matches(p));
        p.activeRaid = null;
        p.reports.addFirst(new Profile.RaidReport());
        assertFalse(screen.matches(p));
    }

    @Test void fullReceiptKeepsAllThreeShortcutsAndFreezesEveryDetailPage() {
        var p = new Profile(id, "tester");
        var report = new Profile.RaidReport();
        report.map = "海港".repeat(30);
        report.tier = "常规 · 排位";
        report.outcome = "撤离成功 · " + "旅客码头".repeat(12);
        report.levelReward = 20_000L;
        report.profit = 1234L;
        p.reports.add(report);
        p.secure.add(new ItemRecord("gold_bar", 1));
        var found = new ArrayList<String>();
        var events = new ArrayList<InjuryRecap.Entry>();
        for (int i = 1; i <= 12; i++) {
            found.add("收藏编号" + i);
            events.add(new InjuryRecap.Entry(20L * i, "测试来源", 91, 90.0, InjuryRecap.Result.HURT, false));
        }
        receipt.found = found;
        var screen = SettlementScreen.capture(p, true, 0, new Cargo(CATALOG, p, true), receipt, CATALOG,
                null, 0, new InjuryRecap(13, events));
        assertNotNull(screen);
        found.clear();
        var page = screen.page(() -> fail(), () -> fail(), () -> fail(), section -> fail());
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回大厅", () -> {}));
        assertEquals(List.of("打开仓库", "个人战报", "再来一局", "物资明细", "新收藏品", "受伤记录"),
                dialog.actions().stream().map(b -> ((TextComponent) b.label()).content()).toList());
        assertEquals(3, dialog.columns());
        var text = body(screen);
        assertTrue(text.contains("收藏编号12"));
        assertEquals(12, text.lines().filter(line -> line.contains("测试来源")).count());
        assertTrue(text.contains("00:12  末次 · 测试来源"));
        assertEquals(1, text.lines().filter(line -> line.contains("末次")).count());
        assertEquals(1, p.reports.size());
    }

    @Test void longRecapEntriesGetSpaceToWrapAndKeepTheSamePageOnReturn() {
        var rows = new ArrayList<String>();
        for (int i = 1; i <= 12; i++) rows.add("00:" + i + "  离线 · 数据中心外围区域的临时巡逻队 · 生命 50.1 → 47.4");
        var section = new SettlementScreen.Section("受伤记录", "本局受伤记录", rows);
        var offset = new AtomicInteger();
        int[] sequence = {0, 3, 6, 9, 6, 3, 0};
        for (int i = 0; i < sequence.length; i++) {
            int first = sequence[i];
            assertEquals(first, offset.get());
            var page = section.page(first, offset::set);
            var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回结算", () -> {}));
            assertEquals(rows.subList(first, first + 3), body(page).lines().skip(1).toList());
            if (i + 1 == sequence.length) break;
            String label = first < sequence[i + 1] ? "下一页" : "上一页";
            var button = dialog.actions().stream().filter(b -> ((TextComponent) b.label()).content().equals(label))
                    .findFirst().orElseThrow();
            var command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
            page.action(command.substring(7)).run();
        }
    }

    @Test void negativeProfitAndNavigationAreReadOnlyAndTokensArePageLocal() {
        var p = new Profile(id, "tester");
        var bag = new Cargo(CATALOG, p, true);
        assertNull(SettlementScreen.capture(p, true, 500, bag, receipt, CATALOG, null));
        var r = new Profile.RaidReport();
        r.map = "测试";
        r.tier = "常规";
        r.outcome = "撤离成功";
        r.profit = -500L;
        p.reports.add(r);
        assertNull(SettlementScreen.capture(p, false, 500, bag, receipt, CATALOG, null));
        var screen = SettlementScreen.capture(p, true, 500, bag, receipt, CATALOG, null);
        var calls = new ArrayList<String>();
        var page = screen.page(() -> calls.add("打开仓库"), () -> calls.add("个人战报"), () -> calls.add("再来一局"), part -> fail());
        var another = screen.page(() -> fail(), () -> fail(), () -> fail(), part -> fail());
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回大厅", () -> {}));
        assertTrue(body(screen).contains("净收益 -◈500"));
        for (var button : dialog.actions()) {
            var command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
            assertTrue(command.startsWith("/cv ui "));
            String token = command.substring(7);
            assertNull(another.action(token));
            page.action(token).run();
            assertEquals(((TextComponent) button.label()).content(), calls.getLast());
        }
        assertEquals(3, calls.size());
        assertEquals(1, p.reports.size());
    }

    @Test void oneTickCallbackWaitsForCreditAndDurabilityAndOnlySuccessCanPresent() {
        for (boolean fail : List.of(false, true)) {
            var tick = new ArrayList<Runnable>();
            var barrier = new Game.Settlements(tick::add);
            var life = new SeatLifecycle();
            life.reserve();
            var write = new CompletableFuture<Void>();
            var writes = new AtomicInteger();
            var shows = new AtomicInteger();
            assertTrue(barrier.startRaid(id, life, null, () -> { writes.incrementAndGet(); return write; },
                    error -> { if (error == null) shows.incrementAndGet(); }));
            assertFalse(barrier.startRaid(id, life, null, () -> fail(), error -> fail()));
            assertEquals(0, writes.get());
            life.confirm(true, () -> {});
            assertTrue(tick.isEmpty());
            if (fail) write.completeExceptionally(new IOException("disk"));
            else write.complete(null);
            assertEquals(0, shows.get());
            assertTrue(barrier.contains(id));
            tick.removeFirst().run();
            assertEquals(1, writes.get());
            assertEquals(fail ? 0 : 1, shows.get());
            assertFalse(barrier.contains(id));
        }
    }
}
