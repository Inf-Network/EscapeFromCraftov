package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

/** One private search view. A selection identifies the source but never removes or reserves it. */
final class CrateCursor {
    record Choice(boolean bottom, int index, int amount, String name, CrateKeys.Cell source) {}

    private final Crate crate;
    private final Crate.View view;
    private final Cargo bag;
    private final CrateKeys keys;
    private final SharedDeposit.@Nullable Snapshot handoff;
    private final LootPickups pickups;
    private final Consumer<List<LootPickups.Find>> observer;
    private final LootCatalog catalog;

    CrateCursor(Crate crate, Crate.View view, Cargo bag, CrateKeys keys, SharedDeposit.@Nullable Snapshot handoff,
                LootPickups pickups, Consumer<List<LootPickups.Find>> observer, LootCatalog catalog) {
        this.crate = crate;
        this.view = view;
        this.bag = bag;
        this.keys = keys;
        this.handoff = handoff;
        this.pickups = pickups;
        this.observer = observer;
        this.catalog = catalog;
    }

    private @Nullable ItemRecord item(boolean bottom, int index) {
        if (view.stale() || index < 0) return null;
        if (bottom) return keys.unchanged(index) && bag.unlocked(index) ? bag.at(index) : null;
        return index < view.items().size() ? view.items().get(index) : null;
    }

    @Nullable Choice select(boolean bottom, int index, boolean half) {
        var source = item(bottom, index);
        if (source == null || source.amount <= 0 || source.hasContents()) return null;
        int amount = half && Cargo.divisible(source) ? Math.ceilDiv(source.amount, 2) : source.amount;
        return new Choice(bottom, index, amount, catalog.name(source.id), new CrateKeys.Cell(source));
    }

    boolean valid(Choice choice) {
        return choice.source.matches(item(choice.bottom, choice.index));
    }

    boolean place(Choice choice, boolean bottom, int index, boolean one) {
        if (!valid(choice)) return false;
        int from = choice.index;
        int amount = one ? 1 : choice.amount;
        if (bottom) {
            if (!keys.unchanged(index)) return false;
            if (choice.bottom) return bag.placeCarry(from, index, amount);
            return keys.takeInto(crate, view, from, index, amount, pickups, observer) > 0;
        }
        if (!choice.bottom || handoff == null || !handoff.selectable(from) || !bag.shareable(from, bag.at(from))) return false;
        // Empty UI cells all append to the dense shared list. Hidden cells and private awards
        // have no such destination. A handoff must never increase a natural roll's quantity.
        if (index >= view.items().size() + view.hidden()) return crate.deposit(handoff, bag, from, amount);
        if (!view.shared(index)) return false;
        var target = view.items().get(index);
        var source = bag.at(from);
        if (Cargo.canMerge(source, target) && target.amount < catalog.stack(source.id)) {
            return view.topUp(index, bag, from, amount, catalog.stack(source.id));
        }
        if (amount != source.amount) return false;
        // The original carry cell must receive the entire displaced stack on this same tick.
        var move = bag.planCell(from, target, target.amount, true);
        if (move == null || move.returned() == null) return false;
        return pickups.collect(crate, view, index, false, item -> item == target ? bag.applyKey(from, move) : 0,
                observer, move.returned()) > 0;
    }
}
