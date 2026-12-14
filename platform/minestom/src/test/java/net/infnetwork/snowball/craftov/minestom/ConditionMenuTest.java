package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ConditionMenuTest {
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();

    @Test void populatedPageFitsAndOnlyBindsRefreshAndReturn() {
        var state = new Vitals.Condition(1, 2, 30, 4, 120, 20, List.of(
                new Vitals.Injury("胸部", false, true, false), new Vitals.Injury("左腿", true, false, true)));
        Runnable refresh = () -> {};
        Runnable back = () -> {};
        var page = ConditionMenu.page(state, 0, true, true, refresh);
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("‹ 返回行动终端", back));
        assertTrue(dialog.metadata().canCloseWithEscape());
        assertFalse(dialog.metadata().pause());
        assertEquals(1, dialog.actions().size());
        var button = dialog.actions().getFirst();
        assertEquals("刷新状态", TEXT.serialize(button.label()));
        assertTrue(button.width() <= 300 && dialog.exitAction().width() <= 300);
        var click = assertInstanceOf(DialogAction.RunCommand.class, button.action());
        var exit = assertInstanceOf(DialogAction.RunCommand.class, dialog.exitAction().action());
        assertSame(refresh, page.action(click.command().substring("/cv ui ".length())));
        assertSame(back, page.action(exit.command().substring("/cv ui ".length())));
        var rows = dialog.metadata().body().stream().map(part -> {
            var row = assertInstanceOf(DialogBody.PlainMessage.class, part);
            assertTrue(row.width() <= 320 - 2 * 10);
            return TEXT.serialize(row.contents());
        }).toList();
        assertTrue(rows.containsAll(List.of("生命 1/100  ·  体力 0%", "倒地 · 剩余 30 秒  ·  本局倒地 2 次",
                "队友救援中 · 剩余 4 秒", "胸部  大出血", "左腿  出血  骨折", "力竭", "严重超重",
                "止痛 · 剩余 120 秒", "肾上腺素 · 剩余 20 秒")), rows.toString());
        assertFalse(rows.contains("暂无效果"));
    }

    @Test void cleanPageHasNoLeftoverEffects() {
        var state = new Vitals.Condition(100, 0, 0, 0, 0, 0, List.of());
        var dialog = ConditionMenu.page(state, 100, false, false, () -> {}).build("返回", () -> {});
        var rows = dialog.metadata().body().stream().map(part ->
                TEXT.serialize(((DialogBody.PlainMessage) part).contents())).toList();
        assertEquals(List.of("生命 100/100  ·  体力 100%", "未倒地  ·  本局倒地 0 次", "部位伤势", "暂无伤势", "当前效果", "暂无效果"), rows);
    }
}
