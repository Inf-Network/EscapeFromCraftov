package net.infnetwork.snowball.craftov.minestom.loot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Modifier;
import java.util.List;
import java.util.function.Consumer;

/** Bind numeric transfers to the two cells actually displayed, including empty targets. */
final class CrateKeys {
    private static final Gson SNAPSHOT = new GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC).create();
    private record Cell(@Nullable ItemRecord record, JsonElement data) {
        Cell(@Nullable ItemRecord item) { this(item, SNAPSHOT.toJsonTree(item)); }
        boolean matches(@Nullable ItemRecord current) {
            return record == current && data.equals(SNAPSHOT.toJsonTree(current));
        }
    }

    private final Cargo bag;
    private final Cell[] cells = new Cell[Cargo.PACK];
    private final SharedDeposit.@Nullable Snapshot handoff;

    CrateKeys(Cargo bag, SharedDeposit.@Nullable Snapshot handoff) {
        this.bag = bag;
        this.handoff = handoff;
        for (int i = 0; i < cells.length; i++) cells[i] = new Cell(bag.at(i));
    }

    boolean swap(Crate.View view, int from, int key) {
        return !view.stale() && key >= 0 && key < 9 && from >= 0 && from < cells.length
                && cells[from].matches(bag.at(from)) && cells[key].matches(bag.at(key)) && bag.swapKey(from, key);
    }

    int take(Crate crate, Crate.View view, int index, int key, LootPickups pickups,
             Consumer<List<LootPickups.Find>> observer) {
        if (view.stale() || index < 0 || index >= view.items().size() || key < 0 || key >= 9
                || !cells[key].matches(bag.at(key))) return 0;
        var source = view.items().get(index);
        var move = bag.planKey(key, source, handoff != null && handoff.selectable(key));
        if (move == null) return 0;
        // The view checks its shared revision or the current private offer before the callback.
        int moved = pickups.collect(crate, view, index, false,
                item -> item == source ? bag.applyKey(key, move) : 0, observer, move.returned());
        return moved == 0 ? 0 : move.count();
    }
}
