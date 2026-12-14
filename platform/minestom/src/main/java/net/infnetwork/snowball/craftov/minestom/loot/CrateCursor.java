package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

/** One private search view. A selection identifies the source but never removes or reserves it. */
final class CrateCursor {
    record Choice(boolean bottom, int index, int amount, String name, CrateKeys.Cell source, boolean spreading) {}
    record Placement(boolean moved, @Nullable Choice remaining) {}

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
        return new Choice(bottom, index, amount, catalog.name(source.id), new CrateKeys.Cell(source), false);
    }

    boolean valid(Choice choice) {
        return choice.source.matches(item(choice.bottom, choice.index));
    }

    Placement commit(Choice choice, boolean bottom, int index, boolean one) {
        if (!bottom || !one || choice.amount <= 1) {
            return new Placement(place(choice, bottom, index, one), null);
        }
        var source = choice.source.record();
        if (source == null || !Cargo.divisible(source)) return new Placement(false, null);
        // A partial pickup replaces the crate record. A carry split mutates it in place.
        // Bind the next click to the exact remainder, never to a fresh occupant of this slot.
        var origin = choice.bottom ? source : crate.discovery(source);
        int expected = source.amount - 1;
        int revision = crate.revision() + (choice.bottom ? 0 : 1);
        if (!place(choice, true, index, true)) return new Placement(false, null);
        if (crate.revision() != revision) return new Placement(true, null);
        var rest = choice.bottom ? bag.at(choice.index) : crate.search().get(choice.index);
        if (rest == null || rest.amount != expected || (choice.bottom ? rest : crate.discovery(rest)) != origin) {
            return new Placement(true, null);
        }
        return new Placement(true, new Choice(choice.bottom, choice.index, choice.amount - 1, choice.name,
                new CrateKeys.Cell(rest), true));
    }

    boolean place(Choice choice, boolean bottom, int index, boolean one) {
        if (!valid(choice)) return false;
        int from = choice.index;
        int amount = one ? 1 : choice.amount;
        if (bottom) {
            if (!keys.unchanged(index)) return false;
            // The last unit must not turn a series of splits into an exchange or a deposit.
            var target = bag.at(index);
            if (choice.spreading && target != null && (!Cargo.canMerge(choice.source.record(), target)
                    || target.amount >= catalog.stack(target.id))) return false;
            if (choice.bottom) return bag.placeCarry(from, index, amount);
            return keys.takeInto(crate, view, from, index, amount, pickups, observer) > 0;
        }
        if (choice.spreading || !choice.bottom || handoff == null
                || !handoff.selectable(from) || !bag.shareable(from, bag.at(from))) return false;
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
