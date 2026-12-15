package net.infnetwork.snowball.craftov.minestom;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** A lobby preference shared by the terminal and deployment screens. */
enum TerminalLayout {
    CHEST, COMPACT, DIALOG;

    static final List<String> OPTIONS = Arrays.stream(values()).map(v -> v.name().toLowerCase(Locale.ROOT)).toList();

    static @Nullable TerminalLayout parse(String argument) {
        for (var layout : values()) if (layout.name().equalsIgnoreCase(argument)) return layout;
        return null;
    }

    TerminalLayout toggleRows() { return this == COMPACT ? CHEST : COMPACT; }
}
