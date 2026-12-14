package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.market.MarketRules;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class LegacyLooksTest {
    private final LootCatalog catalog = new LootCatalog();
    private final Profile p = new Profile();

    @Test void legacyOwnershipSurvivesTemporaryAccessAndRepeatedMigration() {
        assertTrue(Looks.STANDARD.ownAll());
        p.money = 123;
        p.points = 456;
        p.knives.add("future_permanent");
        p.stash.add(new ItemRecord(Looks.STARTER, 1));
        p.loadout.put(2, new ItemRecord("knife_tactical", 1));
        var letter = new Profile.Mail();
        var bag = new ItemRecord("pack_1", 1);
        var old = new ItemRecord("future_material", 2);
        old.extraJson = "{\"appearance\":4}";
        bag.contents = new ArrayList<>(List.of(new ItemRecord("knife_tactical", 1), old));
        letter.items.add(bag);
        p.mail.add(letter);
        p.secure.add(new ItemRecord("knife_machete", 1));
        p.stash.add(new ItemRecord("knife_machete", 1));
        var test = new ItemRecord("knife_karambit", 1);
        test.test = true;
        p.mailbox.add(test);
        var plan = new Profile.Preset("旧版");
        plan.slots.put(2, "knife_karambit");
        plan.amounts.put(2, 1);
        p.presets.add(plan);
        LegacyLooks.migrate(p);
        LegacyLooks.migrate(p);
        assertEquals(Set.of("knife_tactical", "knife_machete", "future_permanent"), p.knives);
        assertEquals("knife_tactical", p.knife);
        assertTrue(p.secure.isEmpty() && p.stash.isEmpty() && p.mailbox.isEmpty() && p.loadout.isEmpty());
        assertTrue(plan.slots.isEmpty() && plan.amounts.isEmpty());
        assertEquals(List.of(old), bag.contents);
        assertEquals(List.of(letter), p.mail);
        assertEquals(123, p.money);
        assertEquals(456, p.points);
        var restricted = new Looks(Map.of(), false);
        assertEquals("knife_tactical", restricted.selected(p));
        assertTrue(restricted.owns(p, "knife_machete"));
        assertFalse(restricted.owns(p, "knife_karambit"));
    }

    @Test void temporaryOwnershipDoesNotPersistAndFormsStayOutsideTheEconomy() {
        var all = Looks.STANDARD;
        var restricted = new Looks(Map.of(), false);
        assertTrue(all.select(p, "knife_karambit").changed());
        assertTrue(all.wear(p, p.knife, "karambit_redtide").changed());
        assertTrue(p.knives.isEmpty() && p.skins.isEmpty());
        assertEquals(Looks.STARTER, restricted.selected(p));
        assertNull(restricted.worn(p, p.knife));
        var form = new ItemRecord(p.knife, 1);
        assertEquals(0, catalog.gearValue(form));
        assertFalse(new MarketRules(catalog).allowed(form));
        assertEquals(0, new Trader(catalog).quote(form));
        assertFalse(new Cargo(catalog, p, false).deliver(form));
    }
}
