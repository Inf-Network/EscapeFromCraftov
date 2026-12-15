package net.infnetwork.snowball.craftov.minestom;

/** The same slot map drives rendering and clicks. Keep the absolute anchor when switching sizes. */
record TradePage(boolean compact, boolean mail, int count, int anchor) {
    TradePage {
        anchor = Math.clamp(anchor, 0, Math.max(0, count - 1));
    }

    int size() { return compact ? 12 : mail ? 44 : 42; }
    int bar() { return compact ? 18 : 45; }
    int toggleSlot() { return compact ? 8 : 26; }
    int previous() { return mail ? bar() : compact ? 15 : 17; }
    int next() { return mail ? bar() + 8 : compact ? 17 : 35; }
    int page() { return anchor / size(); }
    int first() { return page() * size(); }
    int pages() { return Math.max(1, Math.ceilDiv(count, size())); }

    int index(int slot) {
        if (slot < 0 || slot >= bar()) return -1;
        int offset;
        if (compact) {
            if (slot % 9 >= 6) return -1;
            offset = slot / 9 * 6 + slot % 9;
        } else {
            if (slot == toggleSlot() || slot == previous() || slot == next()) return -1;
            offset = slot - (slot > toggleSlot() ? 1 : 0) - (slot > previous() ? 1 : 0) - (slot > next() ? 1 : 0);
        }
        return offset < count - first() ? first() + offset : -1;
    }
}
