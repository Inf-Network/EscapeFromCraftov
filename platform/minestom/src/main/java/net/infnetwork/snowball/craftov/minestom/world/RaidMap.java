package net.infnetwork.snowball.craftov.minestom.world;

import net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardLayout;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Lever;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Matchmaking data and ordered squad starts from Paper's published maps. */
record RaidMap(String name, boolean test, String template, List<SpawnGroup> groups, Set<String> tiers, int duration, long time,
               ExitLayout exits, Map<BlockVec, String> doors, List<Worlds.CratePoint> crates, @Nullable MapBounds bounds, GuardLayout guards, @Nullable Pos camera) {
    List<Pos> spawns() { return groups.stream().flatMap(group -> group.points().stream()).toList(); }
    Pos exit() { return exits.primary().center(); }
    double radius() { return exits.primary().radius(); }
    int holdSeconds() { return exits.primary().seconds(); }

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
        MapBounds bounds = MapBounds.read(data.get("bounds"));
        var groups = new LinkedHashMap<Integer, List<Pos>>();
        for (var spawn : entries(data, "spawns")) {
            double group = number(spawn.getOrDefault("group", 1));
            if (group != (int) group) throw new IllegalArgumentException("Invalid spawn group: " + group);
            Pos point = position(spawn);
            if (bounds != null && !bounds.contains(point)) throw new IllegalArgumentException("Spawn outside map bounds: " + point);
            if (point.y() < -63 || point.y() >= 319 || !Float.isFinite(point.yaw())) {
                throw new IllegalArgumentException("Invalid spawn height or yaw: " + point);
            }
            groups.computeIfAbsent((int) group, ignored -> new ArrayList<>()).add(point);
        }
        if (groups.isEmpty()) throw new IllegalArgumentException("No spawns");
        var starts = groups.entrySet().stream().map(e -> new SpawnGroup(e.getKey(), e.getValue())).toList();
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
        if (duration <= 0) throw new IllegalArgumentException("Invalid duration");
        var levers = new LinkedHashMap<BlockVec, Lever>();
        for (var row : entries(data, "switches")) {
            var block = position(row).asBlockVec();
            // Paper keys interactions by the block, with the last marker on that block winning.
            levers.put(block, new Lever(text(row, "id", "switch"), text(row, "name", "电闸"), block));
        }
        var doors = new LinkedHashMap<BlockVec, String>();
        for (var row : entries(data, "doors")) {
            var pos = position(row).asBlockVec();
            var lock = text(row, "lock", "");
            if (lock.isBlank() || doors.putIfAbsent(pos, lock) != null || levers.containsKey(pos)
                    || levers.containsKey(pos.add(0, 1, 0))) throw new IllegalArgumentException("Invalid door at " + pos);
        }
        var points = entries(data, "extracts").stream().map(row -> new Exit(
                text(row, "id", "extract"), label(row, "撤离点"), position(row),
                number(row.getOrDefault("radius", 3)), Type.valueOf(text(row, "type", "ALWAYS").toUpperCase(Locale.ROOT)),
                integer(row, "seconds", 8), Long.parseLong(text(row, "cost", "0")),
                integer(row, "opens", 0), integer(row, "closes", 0), text(row, "switch", ""),
                integer(row, "capacity", 0), number(row.getOrDefault("chance", 1)))).toList();
        return new RaidMap(label(data, id), (boolean) data.getOrDefault("test", id.equals("proving")),
                template, starts, Set.copyOf(tiers), duration, time,
                new ExitLayout(points, levers), Map.copyOf(doors), crates, bounds, GuardLayout.parse(data), camera(data.get("camera"), bounds));
    }

    private static @Nullable Pos camera(@Nullable Object data, @Nullable MapBounds bounds) {
        if (!(data instanceof Map<?, ?> position)) return null;
        try {
            var at = new Pos(number(position.get("x")), number(position.get("y")), number(position.get("z")));
            return (bounds == null || bounds.contains(at)) && at.y() >= -64 && at.y() < 320 ? at : null;
        } catch (IllegalArgumentException invalid) {
            return null; // A missing optional viewpoint must not take a playable map offline.
        }
    }

    private static String text(Map<String, Object> row, String key, String fallback) {
        return row.getOrDefault(key, fallback).toString();
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> entries(Map<String, Object> data, String key) {
        return (List<Map<String, Object>>) data.getOrDefault(key, List.of());
    }

    private static String label(Map<String, Object> data, String fallback) {
        return data.get("name") instanceof String name && !name.isBlank() ? name.strip() : fallback;
    }

    static Pos position(Map<String, Object> data) {
        return new Pos(number(data.get("x")), number(data.get("y")), number(data.get("z")),
                (float) number(data.getOrDefault("yaw", 0)), 0);
    }

    static double number(Object value) {
        double n = value instanceof Number num ? num.doubleValue() : Double.parseDouble(String.valueOf(value));
        if (!Double.isFinite(n)) throw new IllegalArgumentException("Non-finite map coordinate or value");
        return n;
    }

    private static int integer(Map<String, Object> data, String key, int fallback) {
        return (int) number(data.getOrDefault(key, fallback));
    }

    private static RaidMap practice() {
        Pos center = new Pos(8.5, 65, 8.5);
        return new RaidMap("试验场", true, "", List.of(
                new SpawnGroup(1, List.of(center.add(0, 0, 5).withYaw(180))),
                new SpawnGroup(2, List.of(center.add(0, 0, -5))),
                new SpawnGroup(3, List.of(center.add(-5, 0, 0).withYaw(-90))),
                new SpawnGroup(4, List.of(center.add(5, 0, 0).withYaw(90)))),
                Set.of(), 1800, 3000, new ExitLayout(List.of(new Exit("home", "常驻撤离点", center, 2, Type.ALWAYS,
                        3, 0, 0, 0, "", 0, 1)), Map.of()), Map.of(), List.of(new Worlds.CratePoint("crate", center.add(2, 0, 5), 0),
                        new Worlds.CratePoint("test_meds", center.add(-2, 0, 5), 0)), null, GuardLayout.EMPTY, null);
    }
}
