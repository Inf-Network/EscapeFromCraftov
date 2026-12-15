package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;
import net.minestom.server.tag.Tag;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** A lobby preference shared by the terminal and deployment screens. */
enum TerminalLayout {
    AUTO, CHEST, COMPACT, DIALOG;

    // Hints live on the connection. A different client using the same account starts clean.
    private static final Tag<Boolean> SHORT = Tag.Transient("craftov:short_viewport");

    static void hint(Player p, boolean shortScreen) {
        if (shortScreen != compact(p, null)) p.setTag(SHORT, shortScreen);
    }

    static boolean compact(Player p, @Nullable Boolean choice) {
        return choice == null ? Boolean.TRUE.equals(p.getTag(SHORT)) : choice;
    }

    static TerminalLayout automatic(Player p) {
        return compact(p, null) ? COMPACT : DIALOG;
    }

    static final List<String> OPTIONS = Arrays.stream(values()).map(v -> v.name().toLowerCase(Locale.ROOT)).toList();

    static @Nullable TerminalLayout parse(String argument) {
        for (var layout : values()) if (layout.name().equalsIgnoreCase(argument)) return layout;
        return null;
    }

    TerminalLayout toggleRows() { return this == COMPACT ? CHEST : COMPACT; }
}
