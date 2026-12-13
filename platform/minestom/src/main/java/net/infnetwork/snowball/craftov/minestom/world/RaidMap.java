package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.coordinate.Pos;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Matchmaking data from Paper's published maps. Each squad gets the first position of its group. */
record RaidMap(String template, List<Pos> spawns, Set<String> tiers, int duration, long time,
               Pos exit, double radius, int holdSeconds, List<Worlds.CratePoint> crates, @Nullable MapBounds bounds) {
    static Map<String, RaidMap> load(Path root) {
        Path dir = root.resolve("maps");
        if (!Files.exists(dir) || !Files.exists(root.resolve("templates"))) return Map.of("proving", practice());
        var result = new LinkedHashMap<String, RaidMap>();
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        var yaml = new Yaml(new SafeConstructor(options));
        try (var paths = Files.list(dir)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".yml")).sorted().toList()) {
                try (var input = Files.newBufferedReader(file)) {
                    Map<String, Object> data = yaml.load(input);
                    if (Boolean.FALSE.equals(data.get("enabled")) || "training".equals(data.get("id"))) continue;
                    String id = (String) data.get("id");
                    if (id == null || id.isBlank() || result.containsKey(id)) {
                        throw new IllegalArgumentException("Missing or duplicate map id: " + id);
                    }
                    result.put(id, parse(id, data));
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("Invalid map " + file + ": " + e.getMessage(), e);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return result.isEmpty() ? Map.of("proving", practice()) : Collections.unmodifiableMap(result);
    }

    private static RaidMap parse(String id, Map<String, Object> data) {
        String template = (String) data.getOrDefault("template", "craftov_tpl_" + id);
        if (!template.matches("[a-zA-Z0-9_-]+")) throw new IllegalArgumentException("Invalid template name");
        var groups = new LinkedHashMap<Integer, Pos>();
        for (var spawn : entries(data, "spawns")) {
            groups.putIfAbsent(integer(spawn, "group", 1), position(spawn));
        }
        if (groups.isEmpty()) throw new IllegalArgumentException("No spawns");
        MapBounds bounds = MapBounds.read(data.get("bounds"));
        if (bounds != null && !groups.values().stream().allMatch(bounds::contains)) {
            throw new IllegalArgumentException("Spawn outside map bounds");
        }
        var tiers = new LinkedHashSet<String>();
        for (Object raw : (List<?>) data.getOrDefault("tiers", List.of())) {
            if (raw instanceof String tier && !tier.isBlank()) tiers.add(tier.strip().toUpperCase(Locale.ROOT));
        }
        int duration = Math.multiplyExact(integer(data, "raid-minutes", 25), 60);
        long time = switch ((String) data.getOrDefault("time", "day")) {
            case "night" -> 18000;
            case "dawn" -> 23500;
            case "day" -> 3000;
            default -> 12300;
        };
        var crates = entries(data, "containers").stream().map(row -> new Worlds.CratePoint(
                (String) row.get("type"), position(row), integer(row, "tier", 0))).toList();
        for (var point : entries(data, "extracts")) {
            if (!"ALWAYS".equalsIgnoreCase((String) point.getOrDefault("type", "ALWAYS"))
                    || number(point.getOrDefault("chance", 1)) < 1) continue;
            double radius = number(point.getOrDefault("radius", 3));
            int seconds = integer(point, "seconds", 8);
            if (duration <= 0 || radius <= 0 || seconds <= 0) throw new IllegalArgumentException("Invalid time or radius");
            return new RaidMap(template, List.copyOf(groups.values()), Set.copyOf(tiers), duration, time,
                    position(point), radius, seconds, crates, bounds);
        }
        throw new IllegalArgumentException("No guaranteed ALWAYS extract");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> entries(Map<String, Object> data, String key) {
        return (List<Map<String, Object>>) data.getOrDefault(key, List.of());
    }

    private static Pos position(Map<String, Object> data) {
        return new Pos(number(data.get("x")), number(data.get("y")), number(data.get("z")),
                (float) number(data.getOrDefault("yaw", 0)), 0);
    }

    private static double number(Object value) {
        double n = value instanceof Number num ? num.doubleValue() : Double.parseDouble(String.valueOf(value));
        if (!Double.isFinite(n)) throw new IllegalArgumentException("Non-finite map coordinate or value");
        return n;
    }

    private static int integer(Map<String, Object> data, String key, int fallback) {
        return (int) number(data.getOrDefault(key, fallback));
    }

    private static RaidMap practice() {
        Pos center = new Pos(8.5, 65, 8.5);
        return new RaidMap("", List.of(center.add(0, 0, 5).withYaw(180), center.add(0, 0, -5),
                center.add(-5, 0, 0).withYaw(-90), center.add(5, 0, 0).withYaw(90)),
                Set.of(), 1800, 3000, center, 2, 3, List.of(new Worlds.CratePoint("crate", center.add(2, 0, 5), 0),
                        new Worlds.CratePoint("test_meds", center.add(-2, 0, 5), 0)), null);
    }
}
