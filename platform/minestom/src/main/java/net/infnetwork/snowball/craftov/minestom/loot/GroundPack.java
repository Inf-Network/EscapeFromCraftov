package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** One worn backpack and its sparse cells. Only the game thread can move their ownership. */
public final class GroundPack {
    private final Map<Integer, CrateKeys.Cell> cells = new HashMap<>();
    private boolean detached;
    private boolean collected;
    private final boolean shared;

    GroundPack(Cargo bag) {
        boolean publicStock = true;
        for (int i = 18; i <= Cargo.PACK; i++) {
            var item = bag.at(i);
            if (item == null) continue;
            cells.put(i, new CrateKeys.Cell(item));
            if (!bag.publicPackItem(item)) publicStock = false;
        }
        shared = publicStock;
    }

    public boolean shared() { return shared; }
    ItemRecord shell() { return cells.get(Cargo.PACK).record(); }
    int size() { return cells.size() - 1; }

    boolean matches(Cargo bag) {
        if (detached) return false;
        for (int i = 18; i <= Cargo.PACK; i++) {
            var cell = cells.get(i);
            if (cell == null ? bag.at(i) != null : !cell.matches(bag.at(i))) return false;
        }
        return true;
    }

    boolean detach(Cargo bag) {
        if (!bag.leavePack(this)) return false;
        detached = true;
        return true;
    }

    boolean equip(Cargo bag) {
        if (!detached || collected || !bag.receivePack(this, cells)) return false;
        collected = true;
        return true;
    }

    boolean containsUid(String uid) {
        for (var cell : cells.values()) if (Cargo.containsUid(cell.record(), uid)) return true;
        return false;
    }

    void forEach(Consumer<ItemRecord> visitor) {
        cells.values().forEach(cell -> visitor.accept(cell.record()));
    }
}
