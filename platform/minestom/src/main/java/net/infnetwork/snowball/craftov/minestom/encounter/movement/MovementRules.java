package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;

import java.util.HashMap;
import java.util.Map;

/** The bundled Paper stamina settings and item masses, shared across raid instances. */
final class MovementRules {
    static final MovementRules INSTANCE = new MovementRules();

    final Slide slide = new Slide(section(ContentTables.CONFIG, "slide"));
    final Steps steps = new Steps(section(ContentTables.CONFIG, "footsteps"));

    static final class Slide {
        final boolean enabled;
        final long window, hold, grace, cooldown, sprintTicks, duration;
        final double minimum, stamina, cost, drain, boost, pace, max, flat, down, up, stop, steer, step, drop;

        Slide(Map<?, ?> cfg) {
            enabled = !Boolean.FALSE.equals(cfg.get("enabled"));
            window = (long) (number(cfg, "double-tap-ms", 300) * 1_000_000);
            hold = (long) (number(cfg, "first-hold-ms", 200) * 1_000_000);
            grace = (long) (number(cfg, "sprint-grace-ms", 150) * 1_000_000);
            cooldown = (long) number(cfg, "cooldown-ticks", 30);
            sprintTicks = (long) number(cfg, "sprint-ticks", 10);
            duration = (long) number(cfg, "max-ticks", 20);
            minimum = number(cfg, "min-speed", .2);
            stamina = number(cfg, "min-stamina", 15);
            cost = number(cfg, "start-cost", 0);
            drain = number(cfg, "stamina-multiplier", 2);
            boost = number(cfg, "boost", 1.4);
            pace = number(cfg, "min-start-speed", .286);
            max = number(cfg, "max-speed", .45);
            flat = number(cfg, "friction", .93);
            down = number(cfg, "friction-downhill", .965);
            up = number(cfg, "friction-uphill", .85);
            stop = number(cfg, "stop-speed", .12);
            steer = number(cfg, "steer-degrees", 1.5);
            step = number(cfg, "step-up", .5);
            drop = number(cfg, "max-drop", 1);
        }
    }

    static final class Steps {
        final boolean enabled;
        final double stride, walk, sprint, sneak, slide, land, fall, wall, speed;

        Steps(Map<?, ?> cfg) {
            enabled = !Boolean.FALSE.equals(cfg.get("enabled"));
            stride = Math.max(.5, number(cfg, "stride", 1.6));
            walk = number(cfg, "walk-range", 16);
            sprint = number(cfg, "sprint-range", 32);
            sneak = number(cfg, "sneak-range", 0);
            slide = number(cfg, "slide-range", 24);
            land = number(cfg, "land-range", 24);
            fall = number(cfg, "land-min-fall", 1.5);
            wall = Math.min(1, number(cfg, "wall-share", .5));
            speed = Math.min(1, number(cfg, "sneak-speed", .45));
        }
    }

    private final Map<String, Double> weights;
    final double sprintDrain, jumpCost, regen, sneakingRegen, recoverAt;
    final long regenDelay;
    final double comfort, overload;
    private final double penalty, overloadPenalty, maxPenalty;

    private MovementRules() {
        var stamina = section(ContentTables.CONFIG, "stamina");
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
        section(ContentTables.ITEMS, "items").forEach((id, raw) -> {
            if (raw instanceof Map<?, ?> item) table.put(id.toString(), number(item, "weight", defaultKg(item)));
        });
        weights = Map.copyOf(table);
    }

    private static Map<?, ?> section(Map<String, Object> data, String key) {
        if (data.get(key) instanceof Map<?, ?> section) return section;
        throw new IllegalStateException("Missing content section " + key);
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
