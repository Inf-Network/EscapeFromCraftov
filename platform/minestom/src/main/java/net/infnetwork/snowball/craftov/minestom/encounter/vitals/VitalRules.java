package net.infnetwork.snowball.craftov.minestom.encounter.vitals;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The immutable part of Paper's rules, shared by raids without sharing any player state. */
record VitalRules(int maxDowns, int firstTicks, int secondTicks, int reviveTicks, double range,
                  double maxHeight, double maxMove, int getUpTicks, Map<Wound, Double> costs, Map<String, Med> meds) {
    enum Wound { HEAVY_BLEED, LIGHT_BLEED, FRACTURE }
    enum Effect { NONE, PAINKILLER, ADRENALINE, SELF_REVIVE }

    record Med(int ticks, double pool, double perUse, Set<Wound> cures, int count,
               boolean onePart, Effect effect, int effectTicks) {
        boolean treats(Wound wound) {
            return cures.contains(wound) || wound == Wound.LIGHT_BLEED && cures.contains(Wound.HEAVY_BLEED);
        }
    }

    static final VitalRules DEFAULT = load();

    private static VitalRules load() {
        var config = yaml("config.yml");
        var down = section(config, "downed");
        var prices = section(section(config, "medical"), "wound-cost");
        var costs = new EnumMap<Wound, Double>(Wound.class);
        for (Wound wound : Wound.values()) {
            costs.put(wound, Math.max(0, number(prices, wound.name(), wound == Wound.LIGHT_BLEED ? 15 : 40)));
        }
        var meds = new HashMap<String, Med>();
        section(yaml("items.yml"), "items").forEach((id, raw) -> {
            if (!(raw instanceof Map<?, ?> item) || !(item.get("med") instanceof Map<?, ?> med)) return;
            var cures = EnumSet.noneOf(Wound.class);
            if (med.get("cures") instanceof List<?> values) {
                for (Object value : values) cures.add(Wound.valueOf(value.toString().toUpperCase(Locale.ROOT)));
            }
            var effect = med.get("effect") == null ? Effect.NONE
                    : Effect.valueOf(med.get("effect").toString().toUpperCase(Locale.ROOT));
            meds.put(id.toString(), new Med(ticks(med, "use", 2), number(med, "pool", 0),
                    number(med, "per-use", 0), Set.copyOf(cures), Math.max(1, (int) number(med, "count", 1)),
                    Boolean.TRUE.equals(med.get("one-part")), effect, (int) number(med, "effect-seconds", 0) * 20));
        });
        return new VitalRules((int) number(down, "max-downs", 2), ticks(down, "first-seconds", 60),
                ticks(down, "second-seconds", 30), ticks(down, "revive-seconds", 5),
                number(down, "revive-range", 2.2), number(down, "revive-max-height", 1),
                number(down, "revive-max-move", .5), (int) number(down, "get-up-ticks", 12),
                Map.copyOf(costs), Map.copyOf(meds));
    }

    private static double number(Map<?, ?> values, String key, double fallback) {
        return values.get(key) instanceof Number n ? n.doubleValue() : fallback;
    }

    private static int ticks(Map<?, ?> values, String key, int fallback) {
        return Math.max(1, (int) Math.round(number(values, key, fallback) * 20));
    }

    private static Map<?, ?> section(Map<?, ?> data, String key) {
        if (data.get(key) instanceof Map<?, ?> section) return section;
        throw new IllegalStateException("Missing content section " + key);
    }

    private static Map<?, ?> yaml(String name) {
        try (var in = VitalRules.class.getResourceAsStream("/content/" + name)) {
            if (in == null) throw new IllegalStateException("Missing content file " + name);
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            return new Yaml(new SafeConstructor(options)).load(in);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
