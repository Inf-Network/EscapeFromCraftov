package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.TrainingSummary.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

final class TrainingSummaryTest {
    private final UUID id = UUID.randomUUID();

    private static String body(TrainingSummary result) {
        var dialog = assertInstanceOf(Dialog.MultiAction.class, result.page(() -> fail(), () -> fail(), () -> fail())
                .build("返回大厅", () -> fail()));
        int width = dialog.actions().stream().mapToInt(b -> b.width()).max().orElseThrow();
        assertTrue(dialog.columns() * width + 10 * (dialog.columns() - 1) <= 300);
        assertTrue(dialog.exitAction().width() <= 300);
        assertEquals(3, dialog.metadata().body().size());
        assertTrue(PlainTextComponentSerializer.plainText().serialize(dialog.metadata().title()).contains(result.outcome().label));
        var text = new StringBuilder();
        for (var part : dialog.metadata().body()) {
            var row = assertInstanceOf(DialogBody.PlainMessage.class, part);
            assertTrue(row.width() <= 288);
            assertNull(row.contents().clickEvent());
            text.append(PlainTextComponentSerializer.plainText().serialize(row.contents())).append('\n');
        }
        return text.toString();
    }

    @ParameterizedTest @CsvSource({
            "LEFT,    false, 0, false, false, false, false, 0, 搜索物资箱",
            "LEFT,    true,  1, true,  false, false, false, 1, 点亮虚拟目标",
            "TIMEOUT, true,  3, false, false, false, false, 2, 补充物资",
            "LEFT,    true,  3, true,  true,  false, false, 3, 处理模拟伤势",
            "TIMEOUT, true,  3, true,  false, true,  false, 3, 处理模拟伤势",
            "TIMEOUT, true,  3, true,  true,  true,  false, 4, 拉下电闸",
            "LEFT,    true,  3, true,  true,  true,  true,  5, 撤离"
    })
    void partialProgressFollowsTheFirstUnfinishedLesson(TrainingSummary.Outcome outcome, boolean looted,
            int hits, boolean refilled, boolean bandage, boolean splint, boolean powered, int done, String next) {
        var result = new TrainingSummary(id, outcome, 65, 5, hits, looted, refilled, bandage, splint, powered);
        assertEquals(done, result.completed());
        var text = body(result);
        assertEquals(done, text.lines().filter(s -> s.startsWith("已完成")).count());
        assertEquals(6 - done, text.lines().filter(s -> s.startsWith("未完成")).count());
        assertTrue(text.contains("完成 " + done + "/6 · 用时 1分5秒"));
        assertTrue(text.contains("下次训练重点 · " + next));
        assertTrue(text.contains("点亮虚拟目标 " + hits + "/3"));
        if (done == 3) assertTrue(text.contains("处理模拟伤势 1/2"));
    }

    @Test void completedCourseHasSixRowsAndNoRaidAwards() {
        var result = new TrainingSummary(id, COMPLETED, 101, 7, 3, true, true, true, true, true);
        var text = body(result);
        assertEquals(6, result.completed());
        assertEquals(6, text.lines().filter(s -> s.startsWith("已完成")).count());
        assertTrue(text.contains("目标尝试 7 次"));
        assertTrue(text.contains("下一步"));
        assertTrue(text.contains("试用物资已收回"));
        for (String key : List.of("经验", "净收益", "排位分", "◈", "个人战报")) assertFalse(text.contains(key));
    }

    @Test void navigationUsesOnlyTheCurrentDialogsTokens() {
        var result = new TrainingSummary(id, TIMEOUT, 60, 0, 0, false, false, false, false, false);
        var calls = new ArrayList<String>();
        var page = result.page(() -> calls.add("打开仓库"), () -> calls.add("新手指引"), () -> calls.add("开始行动"));
        var other = result.page(() -> fail(), () -> fail(), () -> fail());
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回大厅", () -> {}));
        assertTrue(calls.isEmpty());
        for (var action : dialog.actions()) {
            var command = assertInstanceOf(DialogAction.RunCommand.class, action.action()).command();
            assertTrue(command.startsWith("/cv ui "));
            var token = command.substring(7);
            assertNull(other.action(token));
            page.action(token).run();
            assertEquals(((TextComponent) action.label()).content(), calls.getLast());
        }
        assertEquals(3, calls.size());
    }
}
