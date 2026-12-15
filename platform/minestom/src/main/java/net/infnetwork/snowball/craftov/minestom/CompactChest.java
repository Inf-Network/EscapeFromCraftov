package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.item.Material;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Three rows leave the whole 168 px vanilla container on screen at 320x180. */
final class CompactChest {
    private CompactChest() {}

    static final List<String> MAIN = List.of(
            "deploy", "stash", "secure", "preset", "operator", "party", "repair", "freekit", "range",
            "trader", "market", "hideout", "escort", "bounty", "mail", "report", "mailbox", "collection",
            "tasks", "season", "rank", "skins", "briefing", "help", "profile", "layout", "exit");
    // The first row keeps the seven map slots and two paging arrows together.
    static final Map<String, Integer> DEPLOY = Map.ofEntries(
            Map.entry("NORMAL", 9), Map.entry("CONFIDENTIAL", 10), Map.entry("SECRET", 11),
            Map.entry("solo", 12), Map.entry("trio", 13), Map.entry("ranked", 14),
            Map.entry("fill", 15), Map.entry("insure", 17), Map.entry("exit", 18),
            Map.entry("party", 19), Map.entry("info", 20), Map.entry("start", 22), Map.entry("layout", 25));

    static int slot(boolean main, String id) {
        if (!main) return Objects.requireNonNull(DEPLOY.get(id), "Unknown deployment control " + id);
        int slot = MAIN.indexOf(id);
        if (slot < 0) throw new IllegalArgumentException("Unknown terminal control " + id);
        return slot;
    }

    // Keep neighboring shortcuts distinguishable even without the art pack.
    static Material icon(String id, Material fallback) {
        return switch (id) {
            case "secure" -> Material.ENDER_CHEST;
            case "preset" -> Material.BUNDLE;
            case "operator" -> Material.ARMOR_STAND;
            case "freekit" -> Material.BARREL;
            case "range" -> Material.TARGET;
            case "trader" -> Material.GOLD_INGOT;
            case "hideout" -> Material.CRAFTING_TABLE;
            case "escort" -> Material.TOTEM_OF_UNDYING;
            case "bounty" -> Material.WRITABLE_BOOK;
            case "mail" -> Material.PAPER;
            case "report" -> Material.MAP;
            case "mailbox" -> Material.CHEST_MINECART;
            case "collection" -> Material.NETHER_STAR;
            case "tasks" -> Material.LECTERN;
            case "season" -> Material.EXPERIENCE_BOTTLE;
            case "skins" -> Material.LEATHER_CHESTPLATE;
            case "briefing" -> Material.KNOWLEDGE_BOOK;
            case "solo" -> Material.LIME_DYE;
            case "fill" -> Material.SLIME_BALL;
            default -> fallback;
        };
    }

    // Vanilla shows lore on the wider side of the pointer. The outer columns have
    // enough room for a full premium or a party name even at 320 GUI pixels.
    static List<Component> wrap(int slot, List<Component> lines) {
        int limit = 136 + Math.abs(slot % 9 - 4) * 16;
        var result = new ArrayList<Component>();
        for (var line : lines) {
            if (!(line instanceof TextComponent text)) {
                result.add(line);
                continue;
            }
            String value = text.content();
            int start = 0, width = 0, split = 0, space = 0;
            for (int i = 0; i < value.length();) {
                int c = value.codePointAt(i);
                int advance = c < 128 ? 6 : 9;
                if (width + advance > limit) {
                    // Break between clauses before separating a rate from its label.
                    int end = split > start ? split : space > start ? space : i;
                    result.add(Component.text(value.substring(start, end).strip(), line.style()));
                    i = start = end;
                    width = 0;
                    continue;
                }
                width += advance;
                i += Character.charCount(c);
                if (c == ' ') space = i;
                if (c == '，' || c == '。' || c == '、') split = i;
            }
            if (start < value.length()) result.add(Component.text(value.substring(start).strip(), line.style()));
            if (!line.children().isEmpty()) result.addAll(wrap(slot, line.children()));
        }
        return result.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList();
    }
}
