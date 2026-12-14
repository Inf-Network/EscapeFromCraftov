package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

final class LooksTest {
    private final LootCatalog items = new LootCatalog();
    private final Trader trader = new Trader(items);
    private final Profile p = new Profile();
    private final Looks looks = Looks.STANDARD;

    @Test void originalCatalogAndPackContainFourFormsAndTwelveCosmeticModels() throws Exception {
        assertEquals(4, looks.forms().size());
        for (String form : looks.forms()) {
            assertFalse(items.shop().contains(form));
            assertEquals(3, looks.cards(form).size());
            for (var skin : looks.cards(form)) assertFalse(items.known(skin.id()));
        }
        var path = Path.of("../../build/minestom/pack/craftov.zip");
        if (Files.exists(path)) try (var pack = new ZipFile(path.toFile())) {
            for (String form : looks.forms()) for (var card : looks.cards(form)) {
                assertNotNull(pack.getEntry("assets/craftov/items/knife_skin/" + card.id() + ".json"));
            }
        }
    }

    @Test void allFormsAndAllTwelveSkinsAreFreeWithoutPersistingTemporaryGrants() {
        assertTrue(looks.ownAll());
        assertFalse(looks.open());
        p.points = 0;
        p.money = 0;
        for (String form : looks.forms()) {
            assertTrue(looks.owns(p, form));
            assertFalse(looks.unlock(p, form).changed());
            if (!form.equals(looks.selected(p))) assertTrue(looks.select(p, form).changed());
            for (var skin : looks.cards(form)) {
                assertTrue(looks.owns(p, skin));
                assertTrue(looks.wear(p, form, skin.id()).changed());
                assertEquals(skin.model(), new Cargo(items, p, true).look().model());
            }
        }
        assertTrue(p.skins.isEmpty() && p.knives.isEmpty());
        assertEquals(4, p.knifeSkins.size());
        assertEquals(0, p.points);
        assertEquals(0, p.money);
        var bag = new Cargo(items, p, false);
        assertNull(bag.at(Cargo.KNIFE));
        assertFalse(bag.unlocked(Cargo.KNIFE));
        bag.saveLobby(p);
        assertEquals(0, trader.assets(p));
        assertTrue(p.loadout.isEmpty() && p.mailbox.isEmpty() && p.stash.isEmpty() && p.secure.isEmpty());
    }

    @Test void restrictionsRespectExistingOwnershipAndKeepUnknownChoices() {
        var restricted = new Looks(ContentTables.CONFIG, false);
        p.knife = "knife_tactical";
        p.knifeSkins.put(Looks.STARTER, "future");
        assertEquals(Looks.STARTER, restricted.selected(p));
        assertNull(restricted.worn(p, Looks.STARTER));
        assertFalse(restricted.unlock(p, p.knife).changed());
        assertFalse(restricted.wear(p, p.knife, "tactical_gobi").changed());
        p.knives.add(p.knife);
        p.points = 5000;
        assertFalse(restricted.wear(p, p.knife, "tactical_gobi").changed());
        p.skins.add("tactical_gobi");
        assertTrue(restricted.wear(p, p.knife, "tactical_gobi").changed());
        assertEquals(5000, p.points);
        assertEquals("future", p.knifeSkins.get(Looks.STARTER));
    }

    @Test void restrictedShopIgnoresPaperCoinFlagsAndChargesOnlyTheOriginalPointsOnce() {
        var shop = new Looks(Map.of("knives", Map.of("coin-unlock", true, "prices", Map.of("knife_tactical", 1)),
                "skins", Map.of("shop-open", true, "coin-prices", Map.of("starter_rustport", 1))), false);
        p.money = 31_000_000;
        p.points = 599;
        assertEquals("暂未定价", shop.price("knife_tactical"));
        assertFalse(shop.unlock(p, "knife_tactical").changed());
        assertFalse(shop.wear(p, Looks.STARTER, "starter_rustport").changed());
        assertEquals(599, p.points);
        assertTrue(p.skins.isEmpty() && p.knives.isEmpty());
        p.points++;
        assertTrue(shop.wear(p, Looks.STARTER, "starter_rustport").changed());
        assertFalse(shop.wear(p, Looks.STARTER, "starter_rustport").changed());
        assertTrue(shop.wear(p, Looks.STARTER, null).changed());
        assertTrue(shop.wear(p, Looks.STARTER, "starter_rustport").changed());
        assertEquals(0, p.points);
        assertEquals(31_000_000, p.money);
        assertEquals("craftov:knife_skin/starter_rustport", shop.display(p, items).model());
    }

    @Test void malformedPricesNeverBecomeFreeUnlocks() {
        for (Number price : new Number[]{0, -1, 1.5}) {
            var shop = new Looks(Map.of("skins", Map.of("shop-open", true, "prices", Map.of("starter_hazard", price)),
                    "knives", Map.of("point-prices", Map.of("knife_machete", price))), false);
            p.points = Long.MAX_VALUE;
            assertFalse(shop.wear(p, Looks.STARTER, "starter_hazard").changed());
            assertFalse(shop.unlock(p, "knife_machete").changed());
            assertTrue(p.skins.isEmpty() && p.knives.isEmpty());
            assertEquals(Long.MAX_VALUE, p.points);
        }
    }
}
