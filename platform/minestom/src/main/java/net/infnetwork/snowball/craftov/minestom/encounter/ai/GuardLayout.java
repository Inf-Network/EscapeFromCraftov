package net.infnetwork.snowball.craftov.minestom.encounter.ai;

import net.minestom.server.coordinate.Pos;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Immutable exported posts. Only the map data is shared, never a raid's rolls or entities. */
record GuardLayout(List<Post> posts, List<Boss> bosses, List<Pos> spawns, int gear,
                   double minX, double minZ, double maxX, double maxZ) {
    record Post(Pos pos, String kind, int count, double radius) {}
    record Boss(Pos pos, String name, int guards, double chance, long delay) {}
    record Rules(double density, int tierGear, double accuracy, boolean bosses, int grace, int reaction,
                 double damage, double wake, double sight, double lookoutSight, double operatorChance, long delay) {}

    private static final GuardLayout EMPTY = new GuardLayout(List.of(), List.of(), List.of(), 0, 0, 0, 0, 0);
    private static final Map<Path, Map<String, GuardLayout>> CACHE = new WeakHashMap<>();
    private static final Map<String, Object> CONFIG = config();

    static synchronized GuardLayout load(Path content, String id) {
        if (!Files.isDirectory(content.resolve("templates")) || !Files.isDirectory(content.resolve("maps"))) {
            return EMPTY; // Matches the built-in practice map, including partial exports.
        }
        return CACHE.computeIfAbsent(content, GuardLayout::read).getOrDefault(id, EMPTY);
    }

    private static Map<String, GuardLayout> read(Path content) {
        var maps = new HashMap<String, GuardLayout>();
        var yaml = yaml();
        try (var files = Files.list(content.resolve("maps"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".yml")).toList()) {
                try (var input = Files.newBufferedReader(file)) {
                    Map<String, Object> map = yaml.load(input);
                    String id = (String) map.get("id");
                    if (Boolean.FALSE.equals(map.get("enabled")) || "training".equals(id)) continue;
                    var posts = rows(map, "ai").stream().map(p -> new Post(position(p),
                            p.getOrDefault("kind", "patrol").toString(), (int) number(p, "count", 1),
                            Math.max(3, number(p, "radius", 8)))).toList();
                    var bosses = rows(map, "bosses").stream().map(b -> new Boss(position(b),
                            b.getOrDefault("name", "守卫队长").toString(), (int) number(b, "guards", 0),
                            number(b, "chance", 1), (long) number(b, "delay", 0) * 20)).toList();
                    var spawns = rows(map, "spawns").stream().map(GuardLayout::position).toList();
                    var bounds = section(map, "bounds");
                    maps.put(id, new GuardLayout(posts, bosses, spawns, (int) number(map, "ai-gear", 0),
                            number(bounds, "min-x", -10000), number(bounds, "min-z", -10000),
                            number(bounds, "max-x", 10000), number(bounds, "max-z", 10000)));
                }
            }
            return Map.copyOf(maps);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    static Rules rules(String tier) {
        var ai = section(CONFIG, "ai");
        var awareness = section(ai, "awareness");
        var difficulty = section(section(CONFIG, "tiers"), tier);
        int gear = (int) number(difficulty, "ai-gear", 0);
        var chances = (List<?>) ai.getOrDefault("operator-chance", List.of());
        double chance = chances.isEmpty() ? 0 : ((Number) chances.get(Math.clamp(gear, 0, chances.size() - 1))).doubleValue();
        return new Rules(number(ai, "count-multiplier", 1) * number(difficulty, "ai-count", 1),
                gear, number(difficulty, "ai-accuracy", 0.55), Boolean.TRUE.equals(difficulty.get("boss")),
                (int) number(ai, "insertion-grace-ticks", 240), (int) number(ai, "reaction-ticks", 28),
                number(ai, "damage-multiplier", 0.55), number(ai, "boss-wake-radius", 12),
                number(awareness, "sight", 40), number(awareness, "sniper-sight", 75), chance,
                (long) number(ai, "operator-delay-seconds", 60) * 20);
    }

    private static Map<String, Object> config() {
        try (var in = GuardLayout.class.getResourceAsStream("/content/config.yml")) {
            if (in == null) throw new IllegalStateException("Missing /content/config.yml");
            return yaml().load(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Yaml yaml() {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return new Yaml(new SafeConstructor(options));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> map, String key) {
        return (List<Map<String, Object>>) map.getOrDefault(key, List.of());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> map, String key) {
        return (Map<String, Object>) map.getOrDefault(key, Map.of());
    }

    private static Pos position(Map<String, Object> row) {
        return new Pos(number(row, "x", 0), number(row, "y", 65), number(row, "z", 0), (float) number(row, "yaw", 0), 0);
    }

    private static double number(Map<String, Object> map, String key, double fallback) {
        Object value = map.get(key);
        if (value == null) return fallback;
        double n = value instanceof Number num ? num.doubleValue() : Double.parseDouble(value.toString());
        if (!Double.isFinite(n)) throw new IllegalArgumentException("Non-finite AI value: " + key);
        return n;
    }
}
