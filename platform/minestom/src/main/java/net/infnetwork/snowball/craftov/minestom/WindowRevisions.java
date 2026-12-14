package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;
import net.minestom.server.tag.Tag;

/** Inventory IDs cycle across all menus, but only the pages seen on this connection can have
 * delayed clicks. Allocate on the game thread and keep the counter off disk and off the wire. */
public final class WindowRevisions {
    private static final Tag<int[]> NEXT = Tag.Transient("craftov:window_revisions");

    private WindowRevisions() {}

    private static int[] counters(Player player) {
        var next = player.getTag(NEXT);
        if (next == null) {
            next = new int[128];
            player.setTag(NEXT, next);
        }
        return next;
    }

    // Other menus still send zero. Do not accept one of their clicks on a later cargo page.
    static void opened(Player player, int id) {
        var next = counters(player);
        if (next[id] == 0) next[id] = 1;
    }

    public static int issue(Player player, int id, boolean allowInitialZero) {
        var next = counters(player);
        int revision = allowInitialZero ? next[id] : Math.max(1, next[id]);
        next[id] = revision == 32767 ? 1 : revision + 1;
        return revision;
    }
}
