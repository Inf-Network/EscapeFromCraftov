package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.Auth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class SettingsTest {
    @Test void noImplicitOfflineFallback(@TempDir Path temp) throws IOException {
        assertThrows(IllegalArgumentException.class, () -> Settings.read(Map.of()));
        Path file = Files.writeString(temp.resolve("forwarding"), "\n");
        var env = Map.of("CRAFTOV_FORWARDING_FILE", file.toString());
        assertThrows(IllegalArgumentException.class, () -> Settings.read(env));
        Files.writeString(file, "local-test-value\n");
        assertInstanceOf(Auth.Velocity.class, Settings.read(env).auth());
    }

    @Test void localOnlyOnSeparatePort() throws IOException {
        assertInstanceOf(Auth.Offline.class, Settings.read(Map.of("CRAFTOV_AUTH", "local")).auth());
        for (String port : new String[]{"25565", "0", "-1", "65536"}) {
            assertThrows(IllegalArgumentException.class, () -> Settings.read(Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_PORT", port)));
        }
    }

    @Test void clientCapabilityUsesAnExactVersion() {
        assertFalse(ClientLink.supported(new byte[0]));
        assertFalse(ClientLink.supported(new byte[]{1, 2}));
        assertFalse(ClientLink.supported(new byte[]{2}));
        assertTrue(ClientLink.supported(new byte[]{1}));
    }
}
