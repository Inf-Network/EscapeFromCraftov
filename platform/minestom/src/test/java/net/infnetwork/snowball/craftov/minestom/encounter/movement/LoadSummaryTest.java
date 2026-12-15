package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class LoadSummaryTest {
    private static final LootCatalog CATALOG = new LootCatalog();

    private static List<String> lines(Cargo cargo) {
        return LoadSummary.lore(cargo, CATALOG).stream().map(c -> ((TextComponent) c).content()).toList();
    }

    @Test void fixedAppearanceIsWeighedOnceAndStorageIsSeparate() {
        var p = new Profile();
        p.knife = "knife_karambit";
        p.knives.add(p.knife);
        p.stash.add(new ItemRecord("lion_statue", 1));
        p.mailbox.add(new ItemRecord("gold_bar", 2));
        var safe = new ItemRecord("rig_1", 1);
        safe.contents = List.of(new ItemRecord("circuit", 2));
        p.secure.add(safe);
        var cargo = new Cargo(CATALOG, p, false);
        assertEquals(p.knife, cargo.knife());
        assertEquals(List.of("负重 0.3 kg · 轻装", "舒适 32 kg · 超载 50 kg", "携带价值 ◈0 · 不含安全箱",
                "战备值 ◈0", "安全箱内 ◈5,600", "出发时可投保"), lines(cargo));
    }

    @Test void packedAndWornHaveTheSameTotalsWithoutChangingIdentity() {
        var p = new Profile();
        p.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        var rig = new ItemRecord("rig_1", 1);
        var key = new ItemRecord("key_dorm", 1);
        key.dura = 1.0;
        key.uid = "original";
        rig.contents = List.of(key, new ItemRecord("gold_bar", 2));
        p.loadout.put(18, rig);
        var cargo = new Cargo(CATALOG, p, true);
        var packed = cargo.at(18);
        var nested = packed.contents.getFirst();
        var owner = UUID.randomUUID();
        cargo.insure(owner, "round", item -> item == packed);
        var expected = List.of("负重 4.35 kg · 轻装", "舒适 32 kg · 超载 50 kg", "携带价值 ◈146,000 · 不含安全箱",
                "战备值 ◈146,000", "安全箱内 ◈0", "随身已投保 1 件");
        assertEquals(expected, lines(cargo));
        assertSame(packed, cargo.at(18));
        assertSame(nested, packed.contents.getFirst());
        assertEquals("original", nested.uid);
        assertEquals(1.0, nested.dura);
        assertEquals(owner + ":round", packed.insured);
        assertTrue(cargo.move(18, Cargo.RIG));
        assertEquals(expected, lines(cargo));
    }

    @Test void trialAddsMovementWeightButOnlyKitHasValue() {
        var cargo = new Cargo(CATALOG, new Profile(), true);
        var trial = new ItemRecord("lion_statue", 1);
        trial.test = true;
        var kit = new ItemRecord("bandage", 2);
        kit.kit = true;
        assertTrue(cargo.accept(trial, -1));
        assertTrue(cargo.accept(kit, -1));
        assertEquals(List.of("负重 10.8 kg · 轻装", "舒适 32 kg · 超载 50 kg", "携带价值 ◈1,600 · 不含安全箱",
                "战备值 ◈1,600", "安全箱内 ◈0", "随身已投保 0 件"), lines(cargo));
    }

    @Test void thresholdsAndSlowdownUseTheSameStrictBoundariesAsMovement() {
        var p = new Profile();
        p.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        p.loadout.put(18, new ItemRecord("bandage", 2));
        for (int i = 3; i <= 5; i++) p.loadout.put(i, new ItemRecord("lion_statue", 1));
        assertEquals("负重 32 kg · 轻装", lines(new Cargo(CATALOG, p, false)).getFirst());
        p.loadout.put(6, new ItemRecord("lion_statue", 1));
        p.loadout.put(7, new ItemRecord("eel_generator", 1));
        var limit = lines(new Cargo(CATALOG, p, false));
        assertEquals("负重 50 kg · 超重", limit.getFirst());
        assertTrue(limit.contains("行动中负重减速 14.4%"));
        p.loadout.put(7, new ItemRecord("lion_statue", 1));
        var overloaded = lines(new Cargo(CATALOG, p, true));
        assertEquals("负重 52 kg · 超载 · 无法冲刺", overloaded.getFirst());
        assertTrue(overloaded.contains("行动中负重减速 19.4%"));
    }
}
