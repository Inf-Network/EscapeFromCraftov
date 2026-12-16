package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class PublicStatusTest {
    @Test void defaultIsPrivateAndOnlyExplicitIdsCanBeSelected() {
        assertEquals(Set.of(), PublicStatus.selection("  "));
        assertEquals(Set.of("rustport", "my_map-2"), PublicStatus.selection("rustport, my_map-2, rustport"));
        for (String invalid : List.of("*", "rustport,", "rustport,../proving", "rustport, all maps", "x".repeat(65),
                IntStream.range(0, 65).mapToObj(i -> "test_" + i).collect(Collectors.joining(",")))) {
            assertThrows(IllegalArgumentException.class, () -> PublicStatus.selection(invalid));
        }
    }
}
