package net.infnetwork.snowball.craftov.minestom.encounter.items;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;

/** Only the action and display fields of the shared game tables are needed here. */
final class ItemRules {
    record Skill(String group, int capacity, int interval, int restoreTicks, int drawTicks, int focusTicks,
                 @Nullable String defaultView, double zoom, double points, double range) {}

    private final Map<String, Skill> skills = new HashMap<>();
    private final Map<String, String> resources = new HashMap<>();
    private final Map<String, Double> zooms = new HashMap<>();
    final int releaseTimeout;

    ItemRules() {
        var config = section(read("config.yml"), "weapons");
        var handling = section(config, "handling");
        var view = section(config, "ads");
        var baseZoom = section(view, "iron");
        releaseTimeout = Math.max(1, number(view, "timeout-ticks", 5).intValue());
        var items = section(read("items.yml"), "items");
        for (String id : items.keySet()) {
            var data = section(items, id);
            if (data.containsKey("ammo")) resources.put(id, group(section(data, "ammo")));
            if (data.containsKey("optic")) {
                zooms.put(id, number(section(data, "optic"), "magnification", 1).doubleValue());
            }
            if (!data.containsKey("gun")) continue;
            var action = section(data, "gun");
            double speed = Math.clamp(number(action, "handling", 50).doubleValue(), 0, 100) / 100;
            int rate = Math.max(1, number(action, "rpm", 600).intValue());
            String style = action.getOrDefault("ads-class", "default").toString();
            skills.put(id, new Skill(group(action), Math.max(1, number(action, "mag", 30).intValue()),
                    Math.max(1, Math.round(1200f / rate)), Math.max(5, number(action, "reload", 50).intValue()),
                    ticks(section(handling, "draw"), speed, 0.85, 0.25),
                    ticks(section(handling, "ads"), speed, 0.5, 0.1),
                    (String) action.get("scope"), number(baseZoom, style, number(baseZoom, "default", 1.25)).doubleValue(),
                    number(action, "damage", 30).doubleValue(), number(action, "max-range", 160).doubleValue()));
        }
        if (skills.isEmpty() || resources.isEmpty()) throw new IllegalStateException("Missing item action data");
    }

    @Nullable Skill skill(String id) { return skills.get(id); }

    boolean compatible(Skill skill, String id) { return skill.group.equals(resources.get(id)); }

    double zoom(Skill skill, ItemRecord item) {
        double fallback = zooms.getOrDefault(skill.defaultView, skill.zoom);
        return Math.max(1, zooms.getOrDefault(item.optic, fallback));
    }

    private static String group(Map<?, ?> data) {
        return data.get("caliber").toString();
    }

    private static int ticks(Map<?, ?> data, double speed, double slow, double quick) {
        double from = number(data, "slow", slow).doubleValue();
        double to = number(data, "quick", quick).doubleValue();
        return Math.max(1, (int) Math.round(20 * (from + (to - from) * speed)));
    }

    private static Number number(Map<?, ?> data, String key, Number fallback) {
        return data.get(key) instanceof Number n ? n : fallback;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> data, String key) {
        return (Map<String, Object>) data.getOrDefault(key, Map.of());
    }

    private static Map<String, Object> read(String file) {
        String path = "/content/" + file;
        try (var input = ItemRules.class.getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException("Missing resource " + path);
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            return new Yaml(new SafeConstructor(options)).load(input);
        } catch (IOException ex) {
            throw new UncheckedIOException(path, ex);
        }
    }
}
