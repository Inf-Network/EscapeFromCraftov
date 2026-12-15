package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class CompactChestTest {
    @Test void modesAreDiscoverableAndOnlyExplicitLayoutArgumentsAreReserved() {
        assertEquals(List.of("auto", "chest", "compact", "dialog"), TerminalLayout.OPTIONS);
        assertEquals(TerminalLayout.AUTO, TerminalLayout.parse("Auto"));
        assertEquals(TerminalLayout.COMPACT, TerminalLayout.parse("CoMpAcT"));
        assertEquals(TerminalLayout.COMPACT, TerminalLayout.CHEST.toggleRows());
        assertEquals(TerminalLayout.CHEST, TerminalLayout.COMPACT.toggleRows());
        assertNull(TerminalLayout.parse("rustport"));
        assertNull(TerminalLayout.parse("compact NORMAL"));
    }

    @Test void allMainControlsFitInThreeRowsAndMapPagingHasDedicatedSlots() {
        var expected = Set.of("deploy", "stash", "trader", "market", "operator", "hideout", "escort", "party",
                "secure", "preset", "mail", "collection", "season", "bounty", "skins", "repair", "freekit",
                "report", "rank", "tasks", "mailbox", "range", "help", "briefing", "profile", "layout", "exit");
        assertEquals(27, CompactChest.MAIN.size());
        assertEquals(expected, Set.copyOf(CompactChest.MAIN));
        var slots = new HashSet<Integer>();
        for (String id : List.of("NORMAL", "CONFIDENTIAL", "SECRET", "solo", "trio", "ranked", "fill", "insure",
                "party", "info", "start", "exit", "layout")) {
            int slot = CompactChest.slot(false, id);
            assertTrue(slot >= 9 && slot < 27 && slots.add(slot), id);
        }
        assertEquals(CompactChest.slot(true, "layout"), CompactChest.slot(false, "layout"));
    }

    @Test void insuranceAndRosterWrappingPreservesContentAndSeparateQuoteColors() {
        var terms = "保费按装备价值 · 普通 8.5% · 金色 12.3% · 红色 19%";
        var roster = "小队已变化，请队长重新确认 · 非常长的昵称一号、队员二号、第三名队员";
        var quote = Component.text("小队尚缺 2 人", NamedTextColor.RED)
                .append(Component.text(" · 余额 ◈123,456", NamedTextColor.WHITE));
        var original = List.<Component>of(Component.text(terms), Component.text(roster), quote);
        var plain = PlainTextComponentSerializer.plainText();
        for (int slot : new int[]{17, 19, 20, 22}) {
            var lines = CompactChest.wrap(slot, original);
            assertTrue(lines.size() > original.size());
            assertEquals(plain.serialize(Component.empty().children(original)).replace(" ", ""),
                    plain.serialize(Component.empty().children(lines)).replace(" ", ""));
            assertEquals(NamedTextColor.WHITE, lines.getLast().color());
            assertTrue(lines.stream().anyMatch(line -> line.color() == NamedTextColor.RED));
            for (var line : lines) {
                String text = plain.serialize(line);
                assertFalse(text.isBlank());
                assertTrue(text.codePoints().map(c -> c < 128 ? 6 : 9).sum() <= 136 + Math.abs(slot % 9 - 4) * 16);
            }
        }
    }
}
