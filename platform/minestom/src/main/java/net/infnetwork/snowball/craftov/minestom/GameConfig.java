package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A startup-only overlay. The bundled table owns the key spelling, shape and Java number types. */
final class GameConfig {
    static final String ENV = "CRAFTOV_GAME_CONFIG";
    private static final int LIMIT = 1024 * 1024;
    private static final Pattern INTEGER = Pattern.compile("[+-]?(?:0|[1-9][0-9]*)");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");
    private static final Set<String> SECTIONS = Set.of("match", "tutorial", "training", "tasks", "season", "bounty",
            "escort", "insurance", "events", "replay", "market", "downed", "medical", "stamina", "footsteps",
            "hideout", "search");
    private static final Set<String> SHARES = Set.of("events.night-chance", "escort.failure-share", "market.listing-fee",
            "market.sale-tax", "market.virtual-max-value", "footsteps.wall-share", "footsteps.sneak-speed",
            "stamina.max-penalty", "slide.friction", "slide.friction-downhill", "slide.friction-uphill");
    // SlidePath.floor visits every block layer between these offsets, plus the support layer.
    private static final Map<String, BigDecimal> SLIDE_LIMITS = Map.of(
            "slide.step-up", BigDecimal.ONE, "slide.max-drop", BigDecimal.valueOf(3));
    private static final Set<String> POSITIVE = Set.of("bounty.step", "training.switch-countdown-seconds", "range.targets.hp",
            "range.targets.down-seconds", "downed.first-seconds", "downed.second-seconds", "downed.revive-seconds",
            "market.listing-hours", "market.reference-multiplier", "market.max-price-multiplier", "slide.max-ticks");

    private GameConfig() {}

    static Map<String, Object> load(Map<String, Object> defaults, @Nullable String file) {
        if (file == null) return defaults;
        if (file.isBlank()) throw new IllegalArgumentException(ENV + " 文件路径为空");
        Path path = Path.of(file).toAbsolutePath().normalize();
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("需要存在的普通文件");
            byte[] bytes;
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(LIMIT + 1);
            }
            if (bytes.length > LIMIT) throw new IOException("文件超过 1 MiB");
            String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(0);
            options.setNestingDepthLimit(24);
            // Compose only. Check raw scalar spellings and duplicate keys before YAML coercion.
            Node root = new Yaml(new SafeConstructor(options)).compose(new StringReader(source));
            var merged = merge(defaults, root, "");
            validate(merged);
            return merged;
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException(ENV + " " + path + " · 文件需要使用 UTF-8 编码");
        } catch (YAMLException ex) {
            // Parser diagnostics may quote arbitrary lines of a misdirected file.
            String line = ex instanceof MarkedYAMLException marked && marked.getProblemMark() != null
                    ? "，第 " + (marked.getProblemMark().getLine() + 1) + " 行" : "";
            throw new IllegalArgumentException(ENV + " " + path + " YAML 格式错误" + line);
        } catch (IOException | IllegalArgumentException ex) {
            throw new IllegalArgumentException(ENV + " " + path + " · " + ex.getMessage());
        }
    }

    /** Preserve the existing host overrides and restrict YAML to gameplay settings. */
    static Map<String, String> hostDefaults(Map<String, String> env, Map<String, Object> config) {
        var settings = new HashMap<>(env);
        var match = (Map<?, ?>) config.get("match");
        var raid = (Map<?, ?>) config.get("raid");
        settings.putIfAbsent("CRAFTOV_MAX_SQUADS", match.get("max-squads").toString());
        settings.putIfAbsent("CRAFTOV_WAIT_SECONDS", match.get("wait-seconds").toString());
        settings.putIfAbsent("CRAFTOV_RECONNECT_SECONDS", raid.get("reconnect-seconds").toString());
        settings.putIfAbsent("CRAFTOV_EXTRACT_RING_RANGE", raid.get("extract-ring-range").toString());
        settings.putIfAbsent("CRAFTOV_VOID_MONEY", ((Map<?, ?>) raid.get("void-compensation")).get("money").toString());
        return settings;
    }

    private static IllegalArgumentException invalid(String path, String reason) {
        return new IllegalArgumentException((path.isEmpty() ? "根节点" : path) + " · " + reason);
    }

    private static Map<String, Object> merge(Map<String, Object> defaults, @Nullable Node node, String path) {
        if (!(node instanceof MappingNode map) || !Tag.MAP.equals(map.getTag()) || map.getAnchor() != null
                || map.getValue().isEmpty()) throw invalid(path, "需要非空映射");
        var result = new LinkedHashMap<>(defaults);
        var seen = new HashSet<String>();
        for (var pair : map.getValue()) {
            if (!(pair.getKeyNode() instanceof ScalarNode key) || !Tag.STR.equals(key.getTag()) || key.getAnchor() != null) {
                throw invalid(path, "键必须为字符串，不允许锚点或合并键");
            }
            String name = key.getValue();
            if (name.isBlank() || name.length() > 128 || name.chars().anyMatch(Character::isISOControl)) {
                throw invalid(path, "配置键格式无效");
            }
            String field = path.isEmpty() ? name : path + "." + name;
            if (!seen.add(name)) throw invalid(field, "重复键");
            if (!defaults.containsKey(name)) throw invalid(field, "未知配置键");
            if (!allowed(field)) throw invalid(field, "此配置不支持外部覆盖");
            result.put(name, value(defaults.get(name), pair.getValueNode(), field));
        }
        return Collections.unmodifiableMap(result);
    }

    // Don't silently accept Paper-only settings, independent readers, item definitions or drop rules.
    private static boolean allowed(String path) {
        String section = path.split("\\.", 2)[0];
        if (SECTIONS.contains(section)) return true;
        if (path.equals(section)) return Set.of("raid", "starter", "range", "stash", "tiers", "slide", "rank").contains(section);
        return switch (section) {
            case "raid" -> Set.of("raid.reconnect-seconds", "raid.extract-ring-range", "raid.combat-logout-seconds",
                    "raid.void-compensation", "raid.void-compensation.money").contains(path);
            case "starter" -> path.equals("starter.money");
            case "rank" -> path.equals("rank.min-level");
            case "range" -> path.equals("range.moving-speeds") || path.equals("range.targets") || path.startsWith("range.targets.");
            case "stash" -> path.equals("stash.sell-confirm-seconds");
            case "tiers" -> path.matches("tiers\\.[^.]+(\\.(min-value|entry-fee))?");
            case "slide" -> !path.equals("slide.leg-hitbox");
            default -> false;
        };
    }

    @SuppressWarnings("unchecked")
    private static Object value(Object expected, Node node, String path) {
        if (node.getAnchor() != null) throw invalid(path, "不允许锚点或别名");
        if (expected instanceof Map<?, ?>) return merge((Map<String, Object>) expected, node, path);
        if (expected instanceof List<?> list) {
            if (!(node instanceof SequenceNode sequence) || !Tag.SEQ.equals(node.getTag())) throw invalid(path, "需要列表");
            if (!path.equals("events.day-only-maps") && sequence.getValue().size() != list.size()) {
                throw invalid(path, "需要 " + list.size() + " 项");
            }
            var values = new ArrayList<>();
            for (Node item : sequence.getValue()) values.add(value(list.getFirst(), item, path + "[" + values.size() + "]"));
            return List.copyOf(values);
        }
        if (!(node instanceof ScalarNode scalar)) throw invalid(path, "需要标量");
        String raw = scalar.getValue();
        if (expected instanceof Boolean && Tag.BOOL.equals(node.getTag()) && scalar.isPlain()
                && (raw.equalsIgnoreCase("true") || raw.equalsIgnoreCase("false"))) return Boolean.valueOf(raw);
        if (expected instanceof String && Tag.STR.equals(node.getTag()) && !raw.isBlank()
                && raw.chars().noneMatch(Character::isISOControl)) return raw;
        if (expected instanceof Number && scalar.isPlain()) {
            if (raw.length() > 64) throw invalid(path, "数值过长");
            boolean integer = Tag.INT.equals(node.getTag()) && INTEGER.matcher(raw).matches();
            try {
                if (expected instanceof Integer && integer) return checked(path, Integer.parseInt(raw));
                if (expected instanceof Double && (integer || Tag.FLOAT.equals(node.getTag()) && DECIMAL.matcher(raw).matches())) {
                    var decimal = new BigDecimal(raw);
                    var limit = SLIDE_LIMITS.get(path);
                    if (limit != null && decimal.compareTo(limit) > 0) {
                        throw invalid(path, "滑铲高度不能超过 " + limit + " 格");
                    }
                    if (isShare(path) && decimal.compareTo(BigDecimal.ONE) > 0) {
                        throw invalid(path, "比例应在 0 到 1 之间");
                    }
                    double number = decimal.doubleValue();
                    if (number == 0 && decimal.signum() != 0) throw invalid(path, "小数超出范围");
                    return checked(path, number);
                }
            } catch (NumberFormatException ex) { throw invalid(path, "数值超出范围"); }
        }
        throw invalid(path, "类型错误，期望 " + expected.getClass().getSimpleName());
    }

    private static boolean isShare(String path) {
        return SHARES.contains(path) || path.startsWith("insurance.") && !path.equals("insurance.return-minutes");
    }

    private static Number checked(String path, Number value) {
        double n = value.doubleValue();
        if (!Double.isFinite(n) || n < 0 || n == 0 && POSITIVE.contains(path)) throw invalid(path, "数值无效");
        switch (path) {
            case "match.max-squads" -> range(path, n, 1, 32);
            case "match.wait-seconds" -> range(path, n, 1, 600);
            case "rank.min-level" -> range(path, n, 1, RankRules.MAX_LEVEL);
            case "raid.reconnect-seconds" -> range(path, n, 0, 600);
            case "raid.extract-ring-range" -> range(path, n, 0, 256);
            case "stamina.recover-at", "slide.min-stamina" -> range(path, n, 0, 100);
            case "footsteps.stride" -> range(path, n, 0.5, Double.MAX_VALUE);
            case "season.xp-per-tier" -> range(path, n, 100, Integer.MAX_VALUE);
        }
        if (path.endsWith("-seconds") && n > Integer.MAX_VALUE / 20
                || path.startsWith("search.seconds.") && n > Integer.MAX_VALUE / 1000) {
            throw invalid(path, "时间超出范围");
        }
        return value;
    }

    private static void range(String path, double value, double min, double max) {
        if (value < min || value > max) throw invalid(path, "数值超出允许范围");
    }

    private static void validate(Map<String, Object> data) {
        var market = (Map<?, ?>) data.get("market");
        if (!Set.of("WHITE", "GREEN", "BLUE", "PURPLE", "GOLD", "RED").contains(market.get("virtual-max-rarity"))) {
            throw invalid("market.virtual-max-rarity", "未知品质");
        }
        ordered(data, "market", "trade-price-min", "trade-price-max");
        ordered(data, "market", "trade-outlier-min", "trade-outlier-max");
        ordered(data, "stamina", "comfort-kg", "overload-kg");
        ordered(data, "slide", "min-start-speed", "max-speed");
    }

    private static void ordered(Map<String, Object> data, String section, String low, String high) {
        var values = (Map<?, ?>) data.get(section);
        if (((Number) values.get(low)).doubleValue() > ((Number) values.get(high)).doubleValue()) {
            throw invalid(section + "." + low, "不能高于 " + high);
        }
    }
}
