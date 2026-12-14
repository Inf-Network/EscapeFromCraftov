package net.infnetwork.snowball.craftov.minestom;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Resolve gameplay settings once before startup. Item and skin tables always come from the jar. */
public final class ContentTables {
    private ContentTables() {}

    public static final Map<String, Object> CONFIG = GameConfig.load(read("config.yml"), System.getenv(GameConfig.ENV));
    public static final Map<String, Object> ITEMS = read("items.yml");
    public static final Map<String, Object> SKINS = read("skins.yml");

    private static Map<String, Object> read(String file) {
        String path = "/content/" + file;
        try (var input = ContentTables.class.getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException("Missing resource " + path);
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            Map<String, Object> data = new Yaml(new SafeConstructor(options)).load(input);
            data.replaceAll((key, value) -> freeze(value));
            return Collections.unmodifiableMap(data);
        } catch (IOException ex) {
            throw new UncheckedIOException(path, ex);
        }
    }

    // Preserve YAML order, numeric slot keys and nullable values. Consumers may only derive rules.
    private static Object freeze(Object value) {
        if (value instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked") var entries = (Map<Object, Object>) map;
            entries.replaceAll((key, child) -> freeze(child));
            return Collections.unmodifiableMap(entries);
        }
        if (value instanceof List<?> list) return list.stream().map(ContentTables::freeze).toList();
        return value;
    }
}
