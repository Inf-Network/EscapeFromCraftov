package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap.Entry;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.dialog.DialogAction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap.Result.*;
import static org.junit.jupiter.api.Assertions.*;

/** Presentation uses the owner's committed report and a frozen raid-relative timeline. */
final class RaidRecapScreenTest {
    private static final LootCatalog CATALOG = new LootCatalog();

    @Test void aSurvivingPlayersRecapPreservesOrderAndShowsOnlySanitizedGameSources() {
        var p = new Profile(UUID.randomUUID(), "Survivor");
        var report = new Profile.RaidReport();
        report.map = "试验场";
        report.tier = "常规";
        report.outcome = "撤离成功";
        report.profit = 0L;
        p.reports.add(report);
        var input = new ArrayList<Entry>();
        input.add(new Entry(2001, "守卫\n§\u202e一", 100, 80.0, HURT, false));
        input.add(new Entry(2001, "区域事件", 80, 50.0, HURT, false));
        input.add(new Entry(3220, "失血", 50, 47.4, HURT, true));
        var recap = new InjuryRecap(13, input);
        input.clear();
        var screen = SettlementScreen.capture(p, true, 0, new Cargo(CATALOG, p, true), new Accounts.Receipt(),
                CATALOG, null, 2000, recap);
        assertNotNull(screen);
        assertTrue(screen.matches(p));
        assertFalse(screen.matches(new Profile(UUID.randomUUID(), "Other")));
        var sections = new ArrayList<SettlementScreen.Section>();
        var summary = screen.page(() -> fail(), () -> fail(), () -> fail(), sections::add);
        var dialog = assertInstanceOf(Dialog.MultiAction.class, summary.build("返回大厅", () -> fail()));
        assertEquals(1, dialog.metadata().body().size());
        assertEquals(4, dialog.actions().size());
        var button = dialog.actions().getLast();
        assertEquals("受伤记录", ((TextComponent) button.label()).content());
        var command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
        summary.action(command.substring(7)).run();
        var recapPage = sections.getFirst().page(0, i -> fail()).build("返回结算", () -> fail());
        var block = assertInstanceOf(DialogBody.PlainMessage.class, recapPage.metadata().body().getFirst());
        assertEquals(288, block.width());
        assertNull(block.contents().clickEvent());
        var text = PlainTextComponentSerializer.plainText().serialize(block.contents());
        assertTrue(text.contains("本局受伤记录 · 仅列最近 3 条"));
        assertFalse(text.contains("§") || text.contains("\u202e") || text.contains("守卫\n"));
        assertTrue(text.indexOf("00:00  守卫") >= 0);
        assertTrue(text.indexOf("00:00  守卫") < text.indexOf("00:00  区域事件"));
        assertTrue(text.endsWith("01:01  末次 · 离线 · 失血 · 生命 50 → 47.4"), text);
        assertEquals(1, text.lines().filter(line -> line.contains("末次")).count());
        assertSame(report, p.reports.getFirst());
        p.reports.addFirst(new Profile.RaidReport());
        assertFalse(screen.matches(p));
    }
}
