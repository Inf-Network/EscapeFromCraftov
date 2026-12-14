package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.Auth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** The test host is loopback-only, including when deployed behind Velocity. */
record Settings(int port, Auth auth, Path content, int squads, int waitSeconds, int reconnectSeconds,
                int switchSeconds, int ringRange, boolean testMaps) {
    static Settings read(Map<String, String> env) throws IOException {
        Auth auth = switch (env.getOrDefault("CRAFTOV_AUTH", "velocity")) {
            case "local" -> new Auth.Offline();
            case "velocity" -> {
                String file = env.get("CRAFTOV_FORWARDING_FILE");
                if (file == null || file.isBlank()) throw new IllegalArgumentException("Missing CRAFTOV_FORWARDING_FILE");
                String secret = Files.readString(Path.of(file)).strip();
                if (secret.isBlank()) throw new IllegalArgumentException("Empty forwarding file");
                yield new Auth.Velocity(secret);
            }
            default -> throw new IllegalArgumentException("Expected CRAFTOV_AUTH=velocity or local");
        };
        int port = number(env, "CRAFTOV_PORT", 26142, 1024, 65535);
        if (port == 25565) throw new IllegalArgumentException("25565 is reserved for Paper");
        // Only the explicitly offline development host defaults to opening test maps.
        String access = env.get("CRAFTOV_TEST_MAPS");
        boolean testMaps = auth instanceof Auth.Offline;
        if (access != null) {
            if (!access.equalsIgnoreCase("true") && !access.equalsIgnoreCase("false")) {
                throw new IllegalArgumentException("Expected CRAFTOV_TEST_MAPS=true or false");
            }
            testMaps = Boolean.parseBoolean(access);
        }
        return new Settings(port, auth, Path.of(env.getOrDefault("CRAFTOV_CONTENT", "content")),
                number(env, "CRAFTOV_MAX_SQUADS", 4, 1, 32), number(env, "CRAFTOV_WAIT_SECONDS", 30, 1, 600),
                number(env, "CRAFTOV_RECONNECT_SECONDS", 120, 0, 600),
                number(env, "CRAFTOV_SWITCH_SECONDS", 60, 1, 3600), number(env, "CRAFTOV_EXTRACT_RING_RANGE", 48, 0, 256), testMaps);
    }

    private static int number(Map<String, String> env, String key, int fallback, int min, int max) {
        int n = Integer.parseInt(env.getOrDefault(key, Integer.toString(fallback)));
        if (n < min || n > max) throw new IllegalArgumentException(key + " outside " + min + ".." + max);
        return n;
    }
}
