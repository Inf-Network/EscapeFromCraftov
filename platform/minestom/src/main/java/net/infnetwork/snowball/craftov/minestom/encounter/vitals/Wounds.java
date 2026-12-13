package net.infnetwork.snowball.craftov.minestom.encounter.vitals;

import net.infnetwork.snowball.craftov.minestom.encounter.vitals.VitalRules.Med;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.VitalRules.Wound;
import org.jspecify.annotations.Nullable;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;

import static net.infnetwork.snowball.craftov.minestom.encounter.vitals.VitalRules.Wound.*;

/** Per-part game status effects. Plan a use on a copy before committing its cargo cost. */
final class Wounds {
    enum Part { CHEST, STOMACH, HEAD, LEFT_LEG, RIGHT_LEG, LEFT_ARM, RIGHT_ARM }
    private static final List<Part> BLEEDS = List.of(Part.values());
    private static final List<Part> FRACTURES = List.of(Part.LEFT_LEG, Part.RIGHT_LEG, Part.RIGHT_ARM, Part.LEFT_ARM);
    private final Map<Part, EnumSet<Wound>> parts = new EnumMap<>(Part.class);
    private final Map<Part, UUID> sources = new EnumMap<>(Part.class);

    void add(Part part, Wound wound, @Nullable UUID source) {
        var wounds = parts.computeIfAbsent(part, ignored -> EnumSet.noneOf(Wound.class));
        if (wound == LIGHT_BLEED && wounds.contains(HEAVY_BLEED)) return;
        if (wound == HEAVY_BLEED) wounds.remove(LIGHT_BLEED);
        if (wounds.add(wound) && wound != FRACTURE) {
            if (source == null) sources.remove(part);
            else sources.put(part, source);
        }
    }

    void roll(@Nullable UUID source, double points, String cause, RandomGenerator random) {
        if (cause.equals("坠落")) {
            if (points >= 50) {
                add(Part.LEFT_LEG, FRACTURE, null);
                add(Part.RIGHT_LEG, FRACTURE, null);
            } else if (points >= 25) {
                add(random.nextBoolean() ? Part.LEFT_LEG : Part.RIGHT_LEG, FRACTURE, null);
            }
        } else if (source != null) {
            // RaidAccess currently provides no hit zone. Use Paper's default torso part.
            double scale = Math.min(2, points / 30);
            if (random.nextDouble() < .08 * scale) add(Part.CHEST, HEAVY_BLEED, source);
            else if (random.nextDouble() < .26 * scale) add(Part.CHEST, LIGHT_BLEED, source);
        }
    }

    int legs() {
        return (has(Part.LEFT_LEG, FRACTURE) ? 1 : 0) + (has(Part.RIGHT_LEG, FRACTURE) ? 1 : 0);
    }

    boolean has(Part part, Wound wound) {
        var active = parts.get(part);
        return active != null && active.contains(wound);
    }

    void clearBleeds() {
        for (var injuries : parts.values()) {
            injuries.remove(LIGHT_BLEED);
            injuries.remove(HEAVY_BLEED);
        }
        sources.clear();
    }

    double bleed() {
        double total = 0;
        for (var set : parts.values()) {
            if (set.contains(HEAVY_BLEED)) total += 2.6;
            else if (set.contains(LIGHT_BLEED)) total++;
        }
        return total;
    }

    @Nullable UUID source() {
        for (var injury : List.of(HEAVY_BLEED, LIGHT_BLEED)) {
            for (var part : BLEEDS) if (has(part, injury) && sources.containsKey(part)) return sources.get(part);
        }
        return null;
    }

    record Treatment(Wounds after, double remaining, double heal, int treated) {}

    @Nullable Treatment plan(Med med, double pool, double missing, Map<Wound, Double> prices) {
        return plan(med, pool, missing, prices, 1);
    }

    @Nullable Treatment plan(Med med, double pool, double missing, Map<Wound, Double> prices, double multiplier) {
        if (med.pool() > 0 && (!Double.isFinite(pool) || pool <= .5)) return null;
        Wounds after = new Wounds();
        parts.forEach((part, effects) -> after.parts.put(part, effects.clone()));
        after.sources.putAll(sources);
        Part only = med.onePart() ? worst(med, prices) : null;
        int treated = 0;
        double left = med.pool() > 0 ? Math.min(med.pool(), pool) : 0;
        for (var wound : Wound.values()) {
            if (!med.treats(wound)) continue;
            for (var part : wound == FRACTURE ? FRACTURES : BLEEDS) {
                if (treated >= med.count() || med.pool() > 0 && left <= .5) break;
                if (only != null && part != only || !has(part, wound)) continue;
                after.parts.get(part).remove(wound);
                if (wound != FRACTURE) after.sources.remove(part);
                left -= Math.min(left, prices.get(wound));
                treated++;
            }
        }
        double heal = Math.min(missing, multiplier * (med.perUse() > 0 ? Math.min(left, med.perUse()) : left));
        if (med.effect() == VitalRules.Effect.NONE && treated == 0 && (missing <= .5 || heal <= 0)) return null;
        return new Treatment(after, left - heal / multiplier, heal, treated);
    }

    private @Nullable Part worst(Med med, Map<Wound, Double> prices) {
        Part worst = null;
        double most = 0;
        for (Part part : BLEEDS) {
            var wounds = parts.get(part);
            if (wounds == null) continue;
            double score = 0;
            for (var wound : wounds) if (med.treats(wound)) score += prices.get(wound) + 1;
            if (score > most) {
                most = score;
                worst = part;
            }
        }
        return worst;
    }
}
