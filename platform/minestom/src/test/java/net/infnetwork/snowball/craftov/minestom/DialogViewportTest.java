package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.dialog.DialogAction;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Smallest vanilla viewport with both scrollbar gutters, including the pack-free path. */
final class DialogViewportTest {
    private static final int AVAILABLE = 320 - 2 * 10;

    @Test void paintedPagesFitWithoutWrappingTheBackdropOrPushingTheScrollBarOffScreen() {
        for (String id : List.of("terminal", "deploy", "operator", "raid", "tasks", "season", "collection")) {
            var panel = new PanelLayout(id);
            var page = new TerminalDialog(panel, id);
            page.roster("成员列表", false);
            var body = page.build("返回", () -> {}).metadata().body();
            var painted = assertInstanceOf(DialogBody.PlainMessage.class, body.getFirst());
            assertTrue(painted.width() >= panel.width() + 8, id);
            for (var part : body) assertTrue(((DialogBody.PlainMessage) part).width() <= AVAILABLE, id);
        }
    }

    @Test void lastColumnUsesTheSameActionOnItsLabelAndAllCoveredRows() {
        var page = new TerminalDialog(new PanelLayout("deploy"), "部署行动");
        Runnable choose = () -> {};
        page.tile("proving", "试验场", "normal", "", choose);
        var body = page.build("返回", () -> {}).metadata().body();
        var clicks = ((DialogBody.PlainMessage) body.getFirst()).contents().children().stream()
                .map(Component::clickEvent).filter(java.util.Objects::nonNull).toList();
        assertEquals(5, clicks.size());
        assertEquals(1, clicks.stream().distinct().count());
        var command = assertInstanceOf(ClickEvent.Payload.Text.class, clicks.getFirst().payload()).value();
        assertSame(choose, page.action(command.substring("/cv ui ".length())));
    }

    @Test void shortcutsReplaceOnlyTheBackdropLineAndShareTheBottomButtonTokens() {
        var panel = new PanelLayout("terminal");
        var page = new TerminalDialog(panel, "战术终端");
        var controls = List.of("邮件", "个人战报", "暂存箱", "三行模式");
        var hits = new java.util.ArrayList<String>();
        for (var label : controls) page.shortcut(label, label, "查看" + label, () -> hits.add(label));
        var menu = assertInstanceOf(Dialog.MultiAction.class, page.build("关闭", () -> {}));
        assertEquals(4, menu.columns());
        assertEquals(4, menu.actions().size());
        assertTrue(menu.actions().stream().allMatch(button -> button.width() == 66));
        assertEquals(1, menu.metadata().body().size());
        var widget = assertInstanceOf(DialogBody.PlainMessage.class, menu.metadata().body().getFirst());
        assertTrue(widget.width() <= AVAILABLE);
        var parts = widget.contents().children();
        var original = panel.render(java.util.Map.of(), java.util.Map.of()).children();
        assertNotEquals(original.getFirst(), parts.getFirst());
        assertEquals(original.subList(1, original.size()), parts.subList(1, parts.size()));
        var links = parts.getFirst().children().stream().filter(c -> c.clickEvent() != null).toList();
        assertEquals(4, links.size());
        for (int i = 0; i < controls.size(); i++) {
            var link = links.get(i);
            assertNotNull(link.hoverEvent());
            var command = assertInstanceOf(ClickEvent.Payload.Text.class, link.clickEvent().payload()).value();
            assertEquals(command, assertInstanceOf(DialogAction.RunCommand.class, menu.actions().get(i).action()).command());
            page.action(command.substring("/cv ui ".length())).run();
        }
        assertEquals(controls, hits);
    }

    @Test void allFourTaskTilesFitTheFirstUnicodeViewportIncludingTheirBottomHitRows() {
        var page = new TerminalDialog(new PanelLayout("terminal"), "战术终端");
        for (String label : List.of("邮件", "个人战报", "暂存箱", "三行模式")) page.shortcut(label, label, "", () -> {});
        var ids = List.of("tasks", "season", "rank", "collection");
        var clicks = new java.util.ArrayList<String>();
        for (String id : ids) page.tile(id, id, "normal", id, () -> clicks.add(id));
        var body = page.build("关闭", () -> {}).metadata().body();
        var parts = assertInstanceOf(DialogBody.PlainMessage.class, body.getFirst()).contents().children();
        // Vanilla starts the message at y=37 and clips at y=147 on a 320x180 screen.
        int y = 37;
        var targets = new java.util.ArrayList<ClickEvent>();
        for (var part : parts) {
            if (part.equals(Component.newline())) y += 9;
            if (part.clickEvent() == null) continue;
            int row = targets.size() / ids.size();
            assertEquals(118 + 9 * row, y);
            assertTrue(y + 9 <= 147);
            if (row > 0) assertEquals(targets.get(targets.size() % ids.size()), part.clickEvent());
            targets.add(part.clickEvent());
            var command = assertInstanceOf(ClickEvent.Payload.Text.class, part.clickEvent().payload()).value();
            page.action(command.substring("/cv ui ".length())).run();
        }
        assertEquals(12, targets.size());
        assertEquals(4, targets.stream().distinct().count());
        for (int i = 0; i < 3; i++) assertEquals(ids, clicks.subList(i * 4, i * 4 + 4));
    }

    @Test void deploymentShortcutsUseTheSameCommandsAsTheCardsOrVanillaButtons() {
        for (boolean packed : List.of(true, false)) {
            for (boolean queued : List.of(true, false)) {
                var page = new TerminalDialog(packed ? new PanelLayout("deploy") : null, "部署行动");
                Runnable quote = () -> {};
                Runnable start = () -> {};
                page.roster("小队已变化，请队长重新确认 · 甲、乙", true);
                page.deployment(List.of(Component.text("战备"), Component.text("入场"), Component.text("余额")),
                        "报价详情", queued ? null : quote, "匹配条件", start, true);
                var dialog = page.build("返回", () -> {});
                var body = dialog.metadata().body();
                assertEquals(packed ? 2 : 4, body.size());
                var parts = assertInstanceOf(DialogBody.PlainMessage.class, body.getFirst()).contents().children();
                // A painted header replaces one glyph. A plain header precedes the first line of the quote.
                var header = packed ? parts.getFirst().children() : parts;
                var links = header.stream().filter(c -> c.clickEvent() != null).toList();
                assertEquals(queued ? 1 : 2, links.size());
                if (!queued) assertNotNull(header.getFirst().hoverEvent());
                for (int i = 0; i < links.size(); i++) {
                    var link = links.get(i);
                    assertNotNull(link.hoverEvent());
                    var command = assertInstanceOf(ClickEvent.Payload.Text.class, link.clickEvent().payload()).value();
                    assertSame(!queued && i == 0 ? quote : start, page.action(command.substring("/cv ui ".length())));
                    if (packed) {
                        assertTrue(parts.stream().anyMatch(c -> link.clickEvent().equals(c.clickEvent())
                                && link.hoverEvent().equals(c.hoverEvent())));
                    } else {
                        var buttons = assertInstanceOf(Dialog.MultiAction.class, dialog).actions();
                        assertEquals(links.size(), buttons.size());
                        assertEquals(command, assertInstanceOf(DialogAction.RunCommand.class, buttons.get(i).action()).command());
                    }
                }
            }
        }
    }

    @Test void plainButtonsAndBodyStillFitAtMaximumScale() {
        var page = new TerminalDialog(null, "部署行动");
        page.rows("info", List.of("报价"));
        page.roster("成员列表", true);
        for (int i = 0; i < 7; i++) page.tile("item" + i, "选择" + i, "normal", "", () -> {});
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回", () -> {}));
        assertEquals(7, dialog.actions().size());
        int columns = dialog.columns();
        int width = dialog.actions().stream().mapToInt(button -> button.width()).max().orElseThrow();
        assertTrue(columns * width + (columns - 1) * 10 <= AVAILABLE);
        for (var part : dialog.metadata().body()) {
            assertTrue(assertInstanceOf(DialogBody.PlainMessage.class, part).width() <= AVAILABLE);
        }
    }
}
