package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;
import net.minestom.server.tag.Tag;

/** Position in the filtered list, independent of the number of rows on the current screen. */
public record StashPage(boolean compact, int anchor, int pages) {
    private static final Tag<Boolean> COMPACT = Tag.Transient("craftov:compact_stash");
    static final int CATEGORIES = 17;

    public static boolean compact(Player player) { return TerminalLayout.compact(player, player.getTag(COMPACT)); }
    // A six-row shop clips the title and hotbar at the smallest vanilla GUI size.
    // The fallback does not write a preference into storage or other windows.
    static boolean compactTrade(Player player) { return TerminalLayout.compact(player, player.getTag(COMPACT), true); }
    static void autoRows(Player player) { player.removeTag(COMPACT); }
    public static void compact(Player player, boolean value) { player.setTag(COMPACT, value); }
    void toggle(Player player) { compact(player, !compact); }

    static StashPage of(boolean compact, int count, int requested) {
        int size = size(compact);
        int pages = Math.max(1, Math.ceilDiv(count, size));
        // Keep the second half of a standard page as the anchor when switching back and forth.
        int anchor = Math.clamp(requested, 0, Math.max(0, count - 1));
        return new StashPage(compact, anchor, pages);
    }

    private static int size(boolean compact) { return compact ? 12 : 24; }
    int size() { return size(compact); }
    int page() { return anchor / size(); }
    int first() { return page() * size(); }
    int cell(int index) { return (compact ? 0 : 9) + index / 6 * 9 + index % 6; }
    int gear(int index) { return compact ? 6 + index / 2 * 9 + index % 2 : 15 + index * 9; }
    int switchSlot() { return compact ? 8 : 25; }
}
