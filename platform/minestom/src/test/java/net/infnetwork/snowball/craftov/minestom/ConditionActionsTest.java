package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class ConditionActionsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();
    private final Profile profile = new Profile();

    private Cargo carried() {
        profile.loadout.put(Cargo.RIG, CATALOG.create("rig_1", 1));
        profile.loadout.put(Cargo.PACK, CATALOG.create("pack_1", 1));
        return new Cargo(CATALOG, profile, true);
    }

    @Test void onlyExposedCarriedSuppliesAreListedInSlotOrder() {
        profile.loadout.put(3, CATALOG.create("screws", 2));
        profile.loadout.put(4, CATALOG.create("bandage", 3));
        profile.loadout.put(9, CATALOG.create("medkit_s", 1));
        profile.loadout.put(18, CATALOG.create("splint", 1));
        profile.secure.add(CATALOG.create("adrenaline", 1));
        profile.stash.add(CATALOG.create("hemostat", 1));
        var bag = carried();
        var choices = ConditionMenu.supplies(bag, Cargo.TERMINAL);
        assertEquals(List.of(4, 9, 18), choices.stream().map(ConditionMenu.Supply::slot).toList());
        assertEquals(4, choices.getFirst().target());
        assertTrue(choices.getFirst().select(bag));
        assertEquals(3, bag.at(4).amount);
        assertEquals(5, choices.get(1).target());
        assertTrue(bag.move(9, 19));
        assertTrue(bag.move(Cargo.RIG, 20));
        assertFalse(bag.unlocked(9));
        assertFalse(choices.get(1).select(bag));
        assertEquals(List.of(4, 18, 19), ConditionMenu.supplies(bag, 0).stream().map(ConditionMenu.Supply::slot).toList());
        assertTrue(ConditionMenu.supplies(new Cargo(CATALOG, profile, false), 0).isEmpty());
    }

    @Test void heldEmptyPocketWinsAndAnOldSelectionCannotMoveAReplacement() {
        profile.loadout.put(9, CATALOG.create("medkit_s", 1));
        profile.loadout.put(10, CATALOG.create("medkit_s", 1));
        var bag = carried();
        var choice = ConditionMenu.supplies(bag, 7).getFirst();
        assertEquals(7, choice.target());
        assertTrue(bag.move(9, 10));
        assertFalse(choice.select(bag));
        var fresh = ConditionMenu.supplies(bag, 7).getFirst();
        bag.at(9).dura = 13.0;
        assertFalse(fresh.select(bag));
        assertNull(bag.at(7));
        var updated = ConditionMenu.supplies(bag, 7).getFirst();
        assertTrue(updated.select(bag));
        assertFalse(updated.select(bag));
        assertSame(updated.item(), bag.at(7));
        assertEquals(13, bag.at(7).dura);
        assertEquals(120, profile.loadout.get(9).dura);
    }

    @Test void changedSourceCountAndChangedDestinationInvalidateSelection() {
        profile.loadout.put(9, CATALOG.create("bandage", 3));
        profile.loadout.put(10, CATALOG.create("screws", 1));
        var bag = carried();
        var original = ConditionMenu.supplies(bag, 0).getFirst();
        assertTrue(bag.consume(9, bag.at(9), 1));
        assertFalse(original.select(bag));
        var fewer = ConditionMenu.supplies(bag, 0).getFirst();
        assertTrue(bag.move(10, 3));
        assertFalse(fewer.select(bag));
        assertEquals("screws", bag.at(3).id);
        assertEquals(2, bag.at(9).amount);
    }

    @Test void fullPocketsAllowOnlyAnIntactSwapWithoutMerging() {
        for (int i = 3; i <= 7; ++i) profile.loadout.put(i, CATALOG.create("bandage", 1));
        profile.loadout.put(6, CATALOG.create("screws", 2));
        profile.loadout.put(18, CATALOG.create("bandage", 2));
        var bag = carried();
        var spare = bag.at(6);
        var choice = ConditionMenu.supplies(bag, 4).getLast();
        assertEquals(6, choice.target());
        assertTrue(choice.hint(CATALOG).contains("交换"));
        assertTrue(choice.select(bag));
        assertSame(spare, bag.at(18));
        assertEquals(2, bag.at(6).amount);
        assertEquals(1, bag.at(4).amount);
        profile.loadout.put(6, CATALOG.create("bandage", 1));
        var same = carried();
        assertFalse(ConditionMenu.supplies(same, Cargo.KNIFE).getLast().select(same));
        assertEquals(2, same.at(18).amount);
    }

    private static ConditionMenu.Status status(int down) {
        var state = new Vitals.Condition(down > 0 ? 1 : 100, 1, down, 0, 0, 0, List.of());
        return new ConditionMenu.Status(state, 95, false, false);
    }

    @Test void everySupplyIsReachableWithoutScrollingEvenDuringRefresh() {
        for (int slot : List.of(3, 4, 5, 6, 7, 9, 10, 11, 12, 18, 19)) {
            profile.loadout.put(slot, CATALOG.create("bandage", 1));
        }
        var choices = ConditionMenu.supplies(carried(), 8);
        var next = new AtomicInteger();
        var selected = new AtomicInteger();
        for (int first : List.of(0, 3, 6, 9)) {
            var page = ConditionMenu.page(status(0), choices, first, CATALOG, () -> fail(), next::set,
                    choice -> selected.set(choice.slot()));
            var initial = assertInstanceOf(Dialog.MultiAction.class, page.build("返回", () -> {}));
            var timed = new Vitals.Condition(95, 1, 0, 0, 120, 20, List.of());
            var rendered = ConditionMenu.redraw(initial, new ConditionMenu.Status(timed, 90, false, false), first, choices.size());
            assertEquals(initial.actions(), rendered.actions());
            assertEquals(initial.exitAction(), rendered.exitAction());
            assertEquals(first == 0 ? 5 : first == 9 ? 4 : 6, rendered.actions().size());
            assertTrue(rendered.columns() * 92 + (rendered.columns() - 1) * 10 <= 300);
            for (var view : List.of(initial, rendered)) {
                assertEquals(1, view.metadata().body().size());
                var block = assertInstanceOf(DialogBody.PlainMessage.class, view.metadata().body().getFirst());
                String text = TEXT.serialize(block.contents());
                assertTrue(text.contains("恢复用品 " + (first / 3 + 1) + "/4"));
                long rows = Math.ceilDiv(view.actions().size(), view.columns());
                assertTrue(text.lines().count() * 9 + 8 + 10 + rows * 20 + (rows - 1) * 2 <= 180 - 66);
            }
            int index = first;
            for (var button : rendered.actions()) {
                assertTrue(button.width() <= 92);
                String label = TEXT.serialize(button.label());
                if (label.equals("刷新状态")) continue;
                var command = ((DialogAction.RunCommand) button.action()).command();
                page.action(command.substring("/cv ui ".length())).run();
                switch (label) {
                    case "上一页" -> assertEquals(first - 3, next.get());
                    case "下一页" -> assertEquals(first + 3, next.get());
                    default -> assertEquals(choices.get(index++).slot(), selected.get());
                }
            }
            assertEquals(Math.min(first + 3, choices.size()), index);
        }
    }

    @Test void countdownRedrawPreservesOnlyVisibleControlsAndDownedIsReadOnly() {
        profile.loadout.put(4, new ItemRecord("revive_kit", 1));
        var page = ConditionMenu.page(status(30), ConditionMenu.supplies(carried(), 0), 0, CATALOG,
                () -> {}, i -> fail(), item -> fail());
        var initial = (Dialog.MultiAction) page.build("返回", () -> {});
        assertEquals(1, initial.actions().size());
        var later = ConditionMenu.redraw(initial, status(29), 0, 1);
        assertEquals(initial.actions(), later.actions());
        assertEquals(initial.exitAction(), later.exitAction());
        var rows = later.metadata().body().stream().map(row -> {
            var line = assertInstanceOf(DialogBody.PlainMessage.class, row);
            assertTrue(line.width() <= 300);
            return TEXT.serialize(line.contents());
        }).toList();
        assertTrue(rows.stream().anyMatch(line -> line.contains("剩余 29 秒")));
        assertTrue(rows.getLast().contains("暂不可切换"));
    }
}
