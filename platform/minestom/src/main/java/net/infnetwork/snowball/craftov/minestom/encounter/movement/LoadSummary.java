package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A read-only view of the carry cells at menu creation, independent of the stamina tick. */
public final class LoadSummary {
    private LoadSummary() {}

    public static List<Component> lore(Cargo cargo, LootCatalog catalog) {
        var rules = MovementRules.INSTANCE;
        double kg = rules.kilograms(cargo);
        boolean heavy = kg > rules.comfort, overloaded = kg > rules.overload;
        var number = new DecimalFormat("0.###", DecimalFormatSymbols.getInstance(Locale.ROOT));
        var lines = new ArrayList<Component>();
        String state = overloaded ? "超载 · 无法冲刺" : heavy ? "超重" : "轻装";
        lines.add(line("负重 " + number.format(kg) + " kg · " + state,
                overloaded ? NamedTextColor.RED : heavy ? NamedTextColor.GOLD : NamedTextColor.GREEN));
        lines.add(line("舒适 " + number.format(rules.comfort) + " kg · 超载 " + number.format(rules.overload) + " kg",
                NamedTextColor.GRAY));
        double penalty = rules.speedPenalty(kg);
        if (penalty > 0) lines.add(line("行动中负重减速 " + number.format(100 * penalty) + "%", NamedTextColor.RED));

        long carried = 0, gear = 0, secure = 0;
        int insured = 0;
        try {
            // Worn containers already expose their contents in numbered cells. Packed
            // records are valued recursively by the catalog, never via the displayed icons.
            for (int slot = 0; slot <= Cargo.HEAD; slot++) {
                if (slot == Cargo.KNIFE || slot == Cargo.TERMINAL) continue;
                var item = cargo.at(slot);
                if (item == null) continue;
                carried = Math.addExact(carried, catalog.carriedValue(item));
                gear = Math.addExact(gear, catalog.gearValue(item));
                if (item.insured != null) insured++;
            }
            for (var item : cargo.secure()) secure = Math.addExact(secure, catalog.carriedValue(item));
        } catch (ArithmeticException overflow) {
            // An oversized legacy record must not prevent opening the inventory.
            lines.add(line("估价超出显示范围", NamedTextColor.RED));
            return lines;
        }
        lines.add(line("携带价值 " + Trader.money(carried) + " · 不含安全箱", NamedTextColor.GOLD));
        lines.add(line("战备值 " + Trader.money(gear), NamedTextColor.WHITE));
        lines.add(line("安全箱内 " + Trader.money(secure), NamedTextColor.AQUA));
        lines.add(line(cargo.inRaid() ? "随身已投保 " + insured + " 件" : "出发时可投保", NamedTextColor.GRAY));
        return lines;
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }
}
