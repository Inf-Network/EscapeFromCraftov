package net.infnetwork.snowball.craftov.minestom.loot;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class GuardLootTest {
    private final LootCatalog catalog = new LootCatalog();

    @Test void guardDropsAreRealBoundedInventoryRecordsAndBossesKeepTheirGuaranteedSlot() {
        var rng = new Random(310);
        for (var kind : List.of("boss", "operator", "patrol", "guard", "sniper", "shield")) {
            for (int i = 0; i < 64; i++) {
                var drops = catalog.guardLoot(kind, i % 4, i % 3, "NORMAL", rng);
                assertFalse(drops.isEmpty());
                if (kind.equals("boss")) assertEquals(LootCatalog.Category.WEAPON, catalog.category(drops.getFirst().id));
                for (var item : drops) {
                    assertTrue(catalog.known(item.id));
                    assertFalse(item.isTest());
                    assertNull(item.insured);
                    assertTrue(item.amount >= 1 && item.amount <= catalog.stack(item.id));
                    if (item.dura != null) assertTrue(item.dura > 0 && item.dura <= catalog.durability(item.id));
                }
            }
        }
    }
}
