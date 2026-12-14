package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.storage.BackupPolicy;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Use the packaged backup defaults with optional per-host overrides. */
record BackupConfig(Map<?, ?> config, Map<String, String> env) {

    static BackupPolicy read(Map<String, String> env) throws IOException {
        try (var input = BackupConfig.class.getResourceAsStream("/content/config.yml")) {
            Map<String, Object> config = new Yaml(new SafeConstructor(new LoaderOptions())).load(Objects.requireNonNull(input));
            return from((Map<?, ?>) config.getOrDefault("backup", Map.of()), env);
        }
    }

    static BackupPolicy from(Map<?, ?> config, Map<String, String> env) {
        var values = new BackupConfig(config, env);
        boolean enabled = switch (values.value("enabled", "true")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Expected true or false for backup.enabled");
        };
        return new BackupPolicy(enabled,
                Integer.parseInt(values.value("first-delay-minutes", "10")),
                Integer.parseInt(values.value("interval-hours", "24")),
                Integer.parseInt(values.value("keep-daily", Objects.toString(config.get("keep"), "7"))),
                Integer.parseInt(values.value("keep-shutdown", Objects.toString(config.get("keep"), "5"))));
    }

    private String value(String key, String fallback) {
        String override = "CRAFTOV_BACKUP_" + key.toUpperCase(Locale.ROOT).replace('-', '_');
        return env.getOrDefault(override, Objects.toString(config.get(key), fallback));
    }
}
