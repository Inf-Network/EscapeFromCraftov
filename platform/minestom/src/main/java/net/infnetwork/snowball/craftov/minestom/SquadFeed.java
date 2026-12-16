package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.LootPickups;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One raid's public-to-squad notices. Identity, rewards and ownership remain with the game. */
final class SquadFeed {
    record Notice(Component chat, String summary, int color) {}

    private static final TextColor GOLD = TextColor.color(0xffc23d);
    private static final TextColor RED = TextColor.color(0xff4d4d);
    private final Map<Integer, Set<String>> seen = new HashMap<>();
    private final LootCatalog catalog;

    SquadFeed(LootCatalog catalog) { this.catalog = catalog; }

    private static Component mate(String name, String status) {
        return Component.text("队友 ", NamedTextColor.GRAY).append(Component.text(name, NamedTextColor.WHITE))
                .append(Component.text(" " + status));
    }

    @Nullable Notice found(int squad, String name, List<LootPickups.Find> picked) {
        // Several distinct stacks from one take-all click share a single line.
        var items = new LinkedHashMap<String, TextColor>();
        for (var find : picked) {
            String id = find.id();
            if (catalog.category(id) == LootCatalog.Category.AMMO) continue;
            TextColor color = switch (catalog.quality(id)) {
                case "GOLD" -> GOLD;
                case "RED" -> RED;
                default -> null;
            };
            if (color != null && seen.computeIfAbsent(squad, ignored -> new HashSet<>()).add(find.origin())) {
                items.put(id, color);
            }
        }
        if (items.isEmpty()) return null;
        var message = Component.text().append(mate(name, "找到了 "));
        boolean first = true;
        for (var entry : items.entrySet()) {
            if (!first) message.append(Component.text("、", NamedTextColor.GRAY));
            message.append(Component.text(catalog.name(entry.getKey()), entry.getValue()));
            first = false;
        }
        var best = items.entrySet().iterator().next();
        for (var entry : items.entrySet()) {
            if (RED.equals(entry.getValue())) {
                best = entry;
                break;
            }
        }
        String extra = items.size() > 1 ? "等" + items.size() + "种" : "";
        return new Notice(message.build(), "找到" + catalog.name(best.getKey()) + extra, best.getValue().value());
    }

    /** The same seat spans connection replacements, including failed attempts to return. */
    static final class Link {
        private boolean away;
        private boolean finished;

        @Nullable Notice disconnected(String name) {
            if (away || finished) return null;
            away = true;
            return new Notice(mate(name, "已断线，等待重连"), "已断线", 0xF2C94C);
        }

        @Nullable Notice returned(String name) {
            if (!away || finished) return null;
            away = false;
            return new Notice(mate(name, "已重连，返回行动"), "已重连", 0x7FD1AE);
        }

        @Nullable Notice lost(String name, boolean missing) {
            if (finished) return null;
            finished = true;
            String status = missing ? "失去联络" : "断线后阵亡";
            return new Notice(mate(name, status), status, 0xFF6565);
        }
    }
}
