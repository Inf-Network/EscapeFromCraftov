package net.infnetwork.snowball.craftov.minestom.loot;

import net.minestom.server.inventory.InventoryType;

/** A window keeps its own slot boundary, even if the client's height changes before a click arrives. */
record CrateLayout(boolean compact, int count, boolean loot, int anchor) {
    private static final InventoryType[] CHESTS = {
            InventoryType.CHEST_1_ROW, InventoryType.CHEST_2_ROW, InventoryType.CHEST_3_ROW,
            InventoryType.CHEST_4_ROW, InventoryType.CHEST_5_ROW, InventoryType.CHEST_6_ROW
    };

    CrateLayout {
        anchor = Math.clamp(anchor, 0, Math.max(0, count - 1));
    }

    private int cells() { return count + (loot ? 1 : 0); }
    boolean paged() { return cells() > (compact ? 27 : 54); }
    private int rows() { return Math.clamp(Math.ceilDiv(cells(), 9), 1, compact ? 3 : 6); }

    InventoryType type() {
        if (compact && rows() == 3) return InventoryType.SHULKER_BOX;
        return CHESTS[rows() - 1];
    }

    // An unpaged preview may use the last cell. Only searchable crates need a take-all button.
    int slots() { return rows() * 9 - (paged() ? 9 : loot ? 1 : 0); }
    int first() { return anchor / slots() * slots(); }
    int previous() { return slots(); }
    int next() { return slots() + 8; }
    int all() { return paged() ? slots() + 4 : slots(); }
    boolean hasPrevious() { return first() > 0; }
    boolean hasNext() { return first() + slots() < count; }
    boolean contains(int index) { return index >= first() && index < Math.min(count, first() + slots()); }

    String title(String name) {
        if (!compact || !paged()) return name;
        return name + " · " + (anchor / slots() + 1) + "/" + Math.ceilDiv(count, slots());
    }
}
