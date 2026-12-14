package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogBody;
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
