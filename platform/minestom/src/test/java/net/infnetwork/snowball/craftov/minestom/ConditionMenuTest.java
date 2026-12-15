package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ConditionMenuTest {
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();

    private static final LootCatalog CATALOG = new LootCatalog();

    private static TerminalDialog page(ConditionMenu.Status status, Runnable refresh) {
        return ConditionMenu.page(status, List.of(), 0, CATALOG, refresh, i -> fail(), choice -> fail());
    }

    private static List<String> rows(Dialog dialog) {
        var blocks = dialog.metadata().body();
        assertEquals(1, blocks.size());
        var block = assertInstanceOf(DialogBody.PlainMessage.class, blocks.getFirst());
        assertEquals(288, block.width());
        var lines = TEXT.serialize(block.contents()).lines().toList();
        assertEquals(6, lines.size());
        return lines;
    }

    @Test void populatedPageFitsAndOnlyBindsRefreshAndReturn() {
        var state = new Vitals.Condition(1, 2, 30, 4, 120, 20, List.of(
                new Vitals.Injury("胸部", false, true, false), new Vitals.Injury("左腿", true, false, true)));
        Runnable refresh = () -> {};
        Runnable back = () -> {};
        var page = page(new ConditionMenu.Status(state, 0, true, true), refresh);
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
        assertEquals(List.of("生命 1/100  ·  体力 0%  力竭  严重超重", "倒地 · 剩余 30 秒  ·  本局倒地 2 次  队友救援中 · 剩余 4 秒",
                "部位伤势  大出血 胸部  出血 左腿", "骨折  左腿", "当前效果  止痛 · 剩余 120 秒  肾上腺素 · 剩余 20 秒", "未携带恢复用品"), rows(dialog));
    }

    @Test void cleanPageHasNoLeftoverEffects() {
        var state = new Vitals.Condition(100, 0, 0, 0, 0, 0, List.of());
        var dialog = page(new ConditionMenu.Status(state, 100, false, false), () -> {}).build("返回", () -> {});
        assertEquals(List.of("生命 100/100  ·  体力 100%", "未倒地  ·  本局倒地 0 次", "部位伤势  无出血", "无骨折",
                "当前效果  无计时效果", "未携带恢复用品"), rows(dialog));
    }

    @Test void allPartsAndTimersFitWithoutWrapping() throws IOException {
        var state = new Vitals.Condition(100, 2, 30, 4, 120, 20, List.of(
                new Vitals.Injury("胸部", false, true, false), new Vitals.Injury("腹部", false, true, false),
                new Vitals.Injury("头部", false, true, false), new Vitals.Injury("左臂", true, false, true),
                new Vitals.Injury("右臂", true, false, true), new Vitals.Injury("左腿", true, false, true),
                new Vitals.Injury("右腿", true, false, true)));
        var dialog = page(new ConditionMenu.Status(state, 100, true, true), () -> {}).build("返回", () -> {});
        var lines = rows(dialog);
        assertEquals("部位伤势  大出血 胸部、腹部、头部  出血 左臂、右臂、左腿、右腿", lines.get(2));
        assertEquals("骨折  左臂、右臂、左腿、右腿", lines.get(3));
        try (var stream = getClass().getResourceAsStream("/content/ui/fontwidth.json")) {
            assertNotNull(stream);
            var font = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            var widths = font.getAsJsonObject("widths");
            for (String line : lines) {
                double width = line.codePoints().mapToObj(Character::toString)
                        .mapToDouble(c -> (widths.has(c) ? widths.get(c) : font.get("default")).getAsDouble()).sum();
                assertTrue(width <= 280, line + " " + width);
            }
        }
    }
}
