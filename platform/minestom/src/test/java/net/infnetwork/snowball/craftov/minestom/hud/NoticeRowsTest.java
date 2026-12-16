package net.infnetwork.snowball.craftov.minestom.hud;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class NoticeRowsTest {
    private final NoticeRows rows = new NoticeRows();

    @Test void newestThreeKeepSeparateDeadlinesAndUnchangedFramesShareTheSnapshot() {
        rows.add("甲", "已断线", 1, 0);
        rows.add("乙", "已断线", 2, 3);
        rows.add("甲", "已重连", 3, 5);
        var before = rows.snapshot(5);
        assertSame(before, rows.snapshot(6));
        rows.add("乙", "已重连", 4, 8);
        var current = rows.snapshot(9);
        assertEquals(List.of("乙 已重连", "甲 已重连", "乙 已断线"), current.stream().map(NoticeRows.Line::text).toList());
        assertEquals("甲 已断线", before.getLast().text());
        assertSame(current, rows.snapshot(102));
        assertEquals(2, rows.snapshot(103).size());
        assertEquals(1, rows.snapshot(105).size());
        assertTrue(rows.snapshot(108).isEmpty());
    }

    @Test void preserveHighestQualityNameAndCountOrDeclineBeforeDisplacingAnyVisibleEntry() {
        String message = "找到机密主控芯片等2种";
        for (var name : List.of("ABCDEF", "WWWWWW", "Snowball_233", "一二三四五六七八九")) {
            assertTrue(rows.add(name, message, 0xff4d4d, 0), name);
            var line = rows.snapshot(0).getFirst();
            assertTrue(line.text().endsWith(message));
            assertTrue(OverlayAtlas.smallWidth(line.text()) <= 138);
        }
        var before = rows.snapshot(0);
        assertFalse(rows.add("Bob", message.repeat(3), 0xff4d4d, 1));
        assertSame(before, rows.snapshot(1));
    }

    @Test void longNamesKeepTheActionAndLeaveBothOriginalRowsUntouched() {
        rows.add("一二三四五六七八九", "已断线", 0xF2C94C, 1);
        rows.add("Frog", "找到 金条", 0xF2B544, 2);
        rows.add("Foxtrot", "已重连", 0x7FD1AE, 3);
        var board = new OverlayBoard("试验场", 80, 123, "东门", "余额不足", true,
                "救援", "", "", "", "小队 1  106  65  8", 0, rows.snapshot(10));
        var layer = new OverlayAtlas();
        board.draw(layer);
        var title = layer.build();
        var plain = PlainTextComponentSerializer.plainText().serialize(title);
        for (var value : List.of("已断线", "找到 金条", "已重连", "余额不足", "小队 1  106  65  8")) {
            assertTrue(plain.contains(value), value);
        }
        var faces = title.children().stream().filter(c -> c.font() != null).map(c -> c.font().asString()).toList();
        for (int row = 26; row <= 30; row++) assertTrue(faces.contains("betterhud:hud_craftov_hud_text_1_" + row + "_1"));
    }
}
