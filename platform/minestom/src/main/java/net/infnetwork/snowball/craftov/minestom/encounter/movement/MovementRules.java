package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;

/** The bundled Paper stamina settings and item masses, shared across raid instances. */
final class MovementRules {
    static final MovementRules INSTANCE = new MovementRules();

    private final Map<String, Double> weights;
    final double sprintDrain, jumpCost, regen, sneakingRegen, recoverAt;
    final long regenDelay;
    final double comfort, overload;
    private final double penalty, overloadPenalty, maxPenalty;

    private MovementRules() {
        var stamina = section("config.yml", "stamina");
        sprintDrain = number(stamina, "sprint-drain", 0.2);
        jumpCost = number(stamina, "jump-cost", 3.5);
        regen = number(stamina, "regen", 0.6);
        sneakingRegen = number(stamina, "regen-sneaking", 0.75);
        regenDelay = (long) number(stamina, "regen-delay-ticks", 10);
        recoverAt = Math.min(100, number(stamina, "recover-at", 25));
        comfort = number(stamina, "comfort-kg", 32);
        overload = Math.max(comfort, number(stamina, "overload-kg", 50));
        penalty = number(stamina, "penalty-per-kg", 0.008);
        overloadPenalty = number(stamina, "overload-penalty-per-kg", 0.025);
        maxPenalty = Math.min(1, number(stamina, "max-penalty", 0.5));

        var table = new HashMap<String, Double>();
        section("items.yml", "items").forEach((id, raw) -> {
            if (raw instanceof Map<?, ?> item) table.put(id.toString(), number(item, "weight", defaultKg(item)));
        });
        weights = Map.copyOf(table);
    }

    private static Map<?, ?> section(String file, String key) {
        String path = "/content/" + file;
        try (var input = MovementRules.class.getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException("Missing resource " + path);
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            Map<?, ?> data = new Yaml(new SafeConstructor(options)).load(input);
            if (data.get(key) instanceof Map<?, ?> section) return section;
            throw new IllegalStateException("Missing " + key + " in " + path);
        } catch (IOException e) {
            throw new UncheckedIOException(path, e);
        }
    }

    private static double number(Map<?, ?> section, String key, double fallback) {
        if (section.get(key) instanceof Number number) {
            double value = number.doubleValue();
            if (Double.isFinite(value) && value >= 0) return value;
        }
        return fallback;
    }

    // Keep definitions without an explicit weight consistent with Paper's ItemRegistry.
    private static double defaultKg(Map<?, ?> item) {
        return switch (String.valueOf(item.get("category"))) {
            case "WEAPON" -> 3.5;
            case "AMMO" -> 0.012;
            case "HELMET" -> 0.8 + 0.35 * number(item, "class", 0);
            case "ARMOR" -> 2 + 1.5 * number(item, "class", 0);
            case "RIG" -> 0.8;
            case "BACKPACK" -> 1.2;
            case "MEDICAL" -> 0.25;
            case "THROWABLE", "ATTACHMENT" -> 0.5;
            case "KEY" -> 0.05;
            case "COLLECTIBLE" -> 1;
            case "MELEE" -> 0.3;
            default -> 0.6;
        };
    }

    double kilograms(Cargo cargo) {
        // Paper counts the equipped knife once. Cargo represents it outside the numbered slots.
        double total = weights.getOrDefault(cargo.knife(), 0.0);
        for (int slot = 0; slot <= Cargo.HEAD; slot++) {
            ItemRecord item = cargo.at(slot);
            if (item != null) total += kilograms(item);
        }
        return total;
    }

    private double kilograms(ItemRecord item) {
        double total = weights.getOrDefault(item.id, 0.0) * item.amount;
        // Worn containers already expose their contents as slots. Packed ones carry records.
        if (item.hasContents()) for (ItemRecord child : item.contents) total += kilograms(child);
        return total;
    }

    double speedPenalty(double kg) {
        return Math.min(maxPenalty, Math.max(0, Math.min(kg, overload) - comfort) * penalty
                + Math.max(0, kg - overload) * overloadPenalty);
    }

    double drainFactor(double kg) { return 1 + Math.max(0, kg - comfort) / 30; }
}
