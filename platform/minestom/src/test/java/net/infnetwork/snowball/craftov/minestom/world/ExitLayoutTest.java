package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ExitLayoutTest {
    @Test
    void paperDefinitionsRetainOrderGeometryAndExactPrices(@TempDir Path root) throws IOException {
        Files.createDirectories(root.resolve("templates"));
        Path map = Files.createDirectory(root.resolve("maps")).resolve("example.yml");
        String data = """
                id: example
                spawns: [{x: 0, y: 65, z: 1}]
                extracts:
                - {id: toll, type: paid, name: 出口, x: 0, y: 65, z: 0, radius: 2.5, seconds: 4, cost: 9007199254740993, capacity: 2, opens: 1, closes: 9, chance: 0.6}
                - {id: fallback, x: 3, y: 65, z: 5}
                switches:
                - {id: hidden, x: -1.5, y: 66, z: 7}
                - {id: live, x: -1.9, y: 66, z: 7, active: 360}
                """;
        Files.writeString(map, data);
        var layout = RaidMap.load(root).get("example").exits();
        assertEquals("fallback", layout.primary().id());
        var toll = layout.points().getFirst();
        assertEquals(9007199254740993L, toll.fee());
        assertEquals(0.6, toll.chance());
        assertEquals(2, toll.capacity());
        assertTrue(toll.contains(new Pos(2.5, 68.99, 0)));
        assertFalse(toll.contains(new Pos(2.51, 65, 0)));
        assertFalse(toll.contains(new Pos(0, 61, 0)));
        assertEquals("live", layout.switches().get(new BlockVec(-2, 66, 7)).id());
        for (String bad : new String[]{"-1", "1.5", "9223372036854775808"}) {
            Files.writeString(map, data.replace("9007199254740993", bad));
            assertThrows(IllegalArgumentException.class, () -> RaidMap.load(root));
        }
    }

    @Test
    void exportedMapsRetainAllPointsAndSwitchBindings() {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root));
        var maps = RaidMap.load(root);
        assertEquals(19, maps.values().stream().mapToInt(map -> map.exits().points().size()).sum());
        for (var map : maps.values()) {
            var layout = map.exits();
            var lever = layout.switches().values().iterator().next();
            assertTrue(layout.points().stream().anyMatch(exit -> lever.id().equals(exit.switchId())));
        }
        assertEquals(EnumSet.allOf(ExitLayout.Type.class), maps.get("proving").exits().points().stream()
                .map(ExitLayout.Exit::type).collect(Collectors.toSet()));
    }
}
