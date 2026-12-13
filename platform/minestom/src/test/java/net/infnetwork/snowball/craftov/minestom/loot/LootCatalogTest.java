package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

final class LootCatalogTest {
    private static final LootCatalog CATALOG = new LootCatalog();

    @Test
    void containerDisplayMatchesEveryBundledDefinition() throws IOException {
        try (var input = getClass().getResourceAsStream("/content/loot.yml")) {
            Map<String, Map<String, Map<String, Object>>> yaml = new Yaml(new SafeConstructor(new LoaderOptions())).load(input);
            yaml.get("containers").forEach((id, data) -> {
                var container = CATALOG.container(id);
                assertNotNull(container, id);
                assertEquals(data.get("name"), container.name(), id);
                assertEquals(data.getOrDefault("model", "craftov:container/" + id), container.model(), id);
                assertEquals(((Number) data.get("hitbox-width")).floatValue(), container.width(), id);
                assertEquals(((Number) data.get("hitbox-height")).floatValue(), container.height(), id);
                assertEquals(((Number) data.getOrDefault("scale", 1)).floatValue(), container.scale(), id);
            });
        }
        assertEquals(new LootCatalog.Container("杂物箱", "craftov:container/crate", 0.9f, 0.8f, 1f),
                CATALOG.container("crate"));
        assertEquals("craftov:container/locker", CATALOG.container("test_carry").model());
        assertNull(CATALOG.container("missing"));
        assertTrue(roll("missing", "NORMAL", 0).isEmpty());
    }

    @Test
    void itemDisplayUsesNamespaceOverridesAndSafeUnknownDefaults() {
        assertTrue(CATALOG.known("screws"));
        assertEquals("螺丝钉盒", CATALOG.name("screws"));
        assertEquals("craftov:screws", CATALOG.model("screws"));
        assertEquals("craftov:key_wh", CATALOG.model("key_cy_depot"));
        assertEquals(300, CATALOG.value("screws"));
        assertEquals(5, CATALOG.stack("screws"));
        assertFalse(CATALOG.known("missing"));
        assertEquals("missing", CATALOG.name("missing"));
        assertEquals("minecraft:paper", CATALOG.model("missing"));
        assertEquals(0, CATALOG.value("missing"));
        assertEquals(1, CATALOG.stack("missing"));
    }

    @Test
    void starterMatchesLobbySlotsAndIsGrantedOncePerProfile() {
        Profile profile = new Profile(UUID.randomUUID(), "starter");
        CATALOG.starter(profile);
        assertTrue(profile.receivedStarter);
        assertEquals(150_000, profile.money);
        assertEquals(10, profile.loadout.size());
        assertEquals("medkit_s", profile.loadout.get(2).id);
        assertEquals(120.0, profile.loadout.get(2).dura);
        assertEquals(2, profile.loadout.get(3).amount);
        assertEquals(60.0, profile.loadout.get(38).dura);
        assertEquals(30.0, profile.loadout.get(39).dura);
        assertEquals(30, profile.loadout.get(0).ammo);
        assertEquals(profile.loadout.get(9).id, profile.loadout.get(0).ammoType);
        assertEquals(34, profile.loadout.get(10).amount);
        assertEquals(9, profile.stash.size());
        assertEquals(0, profile.stash.getFirst().ammo);
        assertNotSame(profile.stash.get(1), profile.stash.get(2));
        Profile other = new Profile(UUID.randomUUID(), "other");
        CATALOG.starter(other);
        assertNotNull(profile.loadout.get(0).uid);
        assertNotEquals(profile.loadout.get(0).uid, other.loadout.get(0).uid);
        profile.money = 7;
        profile.stash.clear();
        profile.loadout.clear();
        CATALOG.starter(profile);
        assertEquals(7, profile.money);
        assertTrue(profile.stash.isEmpty());
        assertTrue(profile.loadout.isEmpty());
    }

    @Test
    void paperDrawOrderAndDownwardOnlyRarityFallback() {
        // The first category in Paper's EnumMap is KEY. A green key cannot fall up to blue.
        var drops = roll("safe", "NORMAL", 0, 1, 0.01, 0.01, 0.3, 0.99, 0, 1, 0.5, 0.5, 0.5);
        assertEquals(List.of("gold_bar"), ids(drops)); // red valuables fall back to gold
        assertEquals(2, drops.getFirst().amount);
        assertTrue(roll("body_bag", "NORMAL", 0, 0).isEmpty());
    }

    @Test
    void difficultyAndZoneAddBeforeShiftingWeightsAndCount() {
        var base = roll("med_box", "NORMAL", 0, 0, 0.1, 0.3, 0, 0.99, 0.0, 0, 2);
        assertEquals(List.of("bandage", "screws"), ids(base));
        assertEquals(3, base.getLast().amount);
        Number[] draws = {0, 1, 0.1, 0.3, 0, 0.1, 0.3, 0, 0.1, 0.3, 0};
        var shifted = roll("med_box", "CONFIDENTIAL", 1, draws);
        assertEquals(List.of("hemostat", "hemostat", "hemostat"), ids(shifted));
        assertEquals(ids(shifted), ids(roll("med_box", "SECRET", 0, draws)));
        assertEquals(ids(shifted), ids(roll("med_box", "NORMAL", 2, draws)));
        assertNotSame(shifted.get(0), shifted.get(1));
    }

    @Test
    void jackpotEntriesAreSeparateOrderedDrawsOnlyForEligibleTables() {
        var drops = roll("safe", "NORMAL", 0, 0, 0.9, 0.99, 1, 0.00019, 0.00029, 0.00049);
        assertEquals(List.of("quantum_cpu", "master_chip", "gold_crown", "lion_statue"), ids(drops));
        assertTrue(roll("safe", "NORMAL", 0, 0, 0.01, 0.01, 0.0002, 0.0003, 0.0005).isEmpty());
        // No eligible red item in this table: no jackpot draws, even at the highest shift.
        assertEquals(2, roll("med_box", "SECRET", 1, 0, 0, 0.1, 0.0, 0, 0.1, 0.0, 0).size());
    }

    @Test
    void durabilityUsesThePaperThresholdAndOriginalPool() {
        var gear = roll("locker", "NORMAL", 0, 0, 0.1, 0.0, 0, 0.5, 0.5, 0.25, 0.43, 0, 0.6, 0.5, 0.5, 0.5);
        assertEquals(List.of("helmet_1", "armor_2"), ids(gear));
        assertEquals(13.0, gear.getFirst().dura, 1e-9);
        assertEquals(60.0, gear.getLast().dura);
    }

    @Test
    void fixedSamplesAreSortedWithinEachCategoryAndNeverShared() {
        var samples = roll("test_carry", "SECRET", 3);
        assertEquals(List.of("rig_1", "rig_2", "rig_3", "pack_1", "pack_2", "pack_3"), ids(samples));
        assertTrue(samples.stream().allMatch(ItemRecord::isTest));
        samples.getFirst().amount = 99;
        assertEquals(1, roll("test_carry", "NORMAL", 0).getFirst().amount);
        assertTrue(roll("test_ammo", "NORMAL", 0).stream().allMatch(item -> item.amount == CATALOG.stack(item.id)));
        assertTrue(ids(roll("test_collectibles", "NORMAL", 0)).contains("master_chip"));
    }

    @Test
    void seededRollsRespectItemAndStackBounds() {
        Random random = new Random(264);
        for (String id : List.of("crate", "weapon_case", "ammo_box", "computer", "vault", "airdrop", "locker")) {
            for (int i = 0; i < 100; i++) {
                for (ItemRecord item : CATALOG.roll(id, "NORMAL", i % 4, random)) {
                    assertTrue(CATALOG.known(item.id));
                    assertFalse(item.isTest());
                    assertTrue(item.amount >= 1 && item.amount <= CATALOG.stack(item.id));
                    assertFalse(item.id.startsWith("knife_"));
                }
            }
        }
    }

    private static List<String> ids(List<ItemRecord> items) {
        return items.stream().map(item -> item.id).toList();
    }

    /** Each integer and double matches one draw in Paper's roll, pick or stackFor. */
    private static List<ItemRecord> roll(String container, String tier, int zone, Number... draws) {
        var pending = new ArrayDeque<>(List.of(draws));
        var result = CATALOG.roll(container, tier, zone, new RandomGenerator() {
            @Override public long nextLong() { throw new AssertionError("Unexpected draw"); }
            @Override public double nextDouble() { return (Double) pending.removeFirst(); }
            @Override public int nextInt(int bound) {
                int next = (Integer) pending.removeFirst();
                assertTrue(next >= 0 && next < bound);
                return next;
            }
        });
        assertTrue(pending.isEmpty(), pending::toString);
        return result;
    }
}
