package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class ContentTablesTest {
    @Test void sharedConfigurationCannotBeChangedByOneRaid() {
        var starter = (Map<?, ?>) ContentTables.CONFIG.get("starter");
        var supplies = (List<?>) starter.get("stash");
        var definitions = (Map<?, ?>) ContentTables.ITEMS.get("items");
        var processor = (Map<?, ?>) definitions.get("quantum_cpu");
        var catalog = new LootCatalog();
        assertEquals(catalog.value("quantum_cpu"), ((Number) processor.get("value")).longValue());
        assertThrows(UnsupportedOperationException.class, () -> ContentTables.CONFIG.remove("starter"));
        assertThrows(UnsupportedOperationException.class, () -> supplies.removeFirst());
        assertThrows(UnsupportedOperationException.class, () -> processor.remove("value"));
    }
}
