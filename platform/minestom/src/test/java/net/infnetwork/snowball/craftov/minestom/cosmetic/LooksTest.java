package net.infnetwork.snowball.craftov.minestom.cosmetic;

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

    @Test void defaultRulesAndUnknownChoicesNeverGrantAnUnlock() {
        p.knife = "knife_tactical";
        p.knifeSkins.put(Looks.STARTER, "future");
        assertEquals(Looks.STARTER, looks.selected(p));
        assertNull(looks.worn(p, Looks.STARTER));
        assertFalse(looks.unlock(p, p.knife, trader).changed());
        assertFalse(looks.wear(p, p.knife, "tactical_gobi").changed());
        p.knives.add(p.knife);
        p.points = 5000;
        assertFalse(looks.wear(p, p.knife, "tactical_gobi").changed());
        assertEquals(5000, p.points);
        assertEquals("future", p.knifeSkins.get(Looks.STARTER));
    }

    @Test void starterExceptionsAndFixedSlotNeverCreateTradeGoods() {
        p.points = 9000;
        p.money = 29_999_999;
        assertFalse(looks.wear(p, Looks.STARTER, "starter_snowline").changed());
        p.money++;
        assertTrue(looks.wear(p, Looks.STARTER, "starter_snowline").changed());
        assertEquals(0, p.money);
        assertEquals(9000, p.points);
        var bag = new Cargo(items, p, false);
        assertEquals("craftov:knife_skin/starter_snowline", bag.look().model());
        assertNull(bag.at(Cargo.KNIFE));
        assertFalse(bag.unlocked(Cargo.KNIFE));
        bag.saveLobby(p);
        assertEquals(0, trader.assets(p));
        assertTrue(p.loadout.isEmpty() && p.mailbox.isEmpty() && p.stash.isEmpty() && p.secure.isEmpty());
        assertTrue(looks.wear(p, Looks.STARTER, null).changed());
        assertTrue(looks.wear(p, Looks.STARTER, "starter_snowline").changed());
    }

    @Test void pointsAreIndependentAndSelectionIsRememberedPerForm() {
        String id = "knife_tactical";
        var shop = new Looks(Map.of("knives", Map.of("point-prices", Map.of(id, 100)),
                "skins", Map.of("shop-open", true, "prices", Map.of("tactical_gobi", 200))));
        p.money = 200000000;
        p.points = 299;
        assertTrue(shop.unlock(p, id, trader).changed());
        assertFalse(shop.unlock(p, id, trader).changed());
        assertFalse(shop.wear(p, id, "tactical_gobi").changed());
        assertEquals(199, p.points);
        p.points++;
        assertTrue(shop.wear(p, id, "tactical_gobi").changed());
        assertFalse(shop.wear(p, id, "tactical_gobi").changed());
        assertFalse(shop.wear(p, Looks.STARTER, "tactical_gobi").changed());
        assertTrue(shop.select(p, id).changed());
        assertTrue(shop.select(p, Looks.STARTER).changed());
        assertTrue(shop.select(p, id).changed());
        assertEquals("craftov:knife_skin/tactical_gobi", new Cargo(items, p, true).look().model());
        assertEquals(0, p.points);
        assertEquals(200000000, p.money);
    }
}
