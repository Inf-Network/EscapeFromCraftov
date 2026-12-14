package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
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
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回大厅", () -> {}));
        assertEquals(3, dialog.actions().size());
        assertTrue(dialog.columns() * dialog.actions().getFirst().width() + 10 * (dialog.columns() - 1) <= 300);
        assertTrue(dialog.exitAction().width() <= 300);
        assertTrue(dialog.metadata().body().size() <= 3);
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
        return body(screen.page(() -> fail(), () -> fail(), () -> fail()));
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
            String text = body(screen);
            assertTrue(text.contains("带入价值 ◈68,600 · 带出价值 ◈143,600"), text);
            assertTrue(text.contains("净收益 +◈75,000"), text);
            assertTrue(text.contains("击败干员 1 · 击败守卫 1"));
            assertTrue(text.contains("1分13秒"));
            assertTrue(text.contains("新收藏品 · 古董怀表"), text);
            assertTrue(text.contains("升级奖励 ◈20,000"));
            assertTrue(text.contains("排位分 +" + p.reports.getFirst().rankDelta));
            assertFalse(text.contains("螺丝钉盒 ×5"));
            assertEquals(1, p.reports.size());
            assertArrayEquals(bytes, Files.readAllBytes(file));
        } finally { accounts.shutdown(); }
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
        assertTrue(text.indexOf("金条 ×1") < text.indexOf("螺丝钉盒"));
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
        var page = screen.page(() -> calls.add("打开仓库"), () -> calls.add("个人战报"), () -> calls.add("再来一局"));
        var another = screen.page(() -> fail(), () -> fail(), () -> fail());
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
