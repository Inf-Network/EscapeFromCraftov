package net.infnetwork.snowball.craftov.minestom.encounter.vitals;

import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.List;
import java.util.regex.Pattern;

/** One seat's recent game health changes, in observation order even within a single tick. */
public record InjuryRecap(int total, List<Entry> entries) {
    public static final InjuryRecap EMPTY = new InjuryRecap(0, List.of());
    static final int LIMIT = 12;
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}§]");

    public InjuryRecap { entries = List.copyOf(entries); }

    public enum Result { HURT, DOWNED, DOWN_HIT, ELIMINATED, RECOVERED, REVIVED }

    /** An eliminated seat has no remaining health state. Never infer a numeric value from its removal. */
    public record Entry(long tick, String source, double before, @Nullable Double after, Result result, boolean offline) {
        public Entry {
            source = CONTROL.matcher(source).replaceAll(" ").strip();
            if (source.isEmpty()) source = "未知来源";
            if (source.codePointCount(0, source.length()) > 16) source = source.substring(0, source.offsetByCodePoints(0, 15)) + "…";
        }
    }

    // Keep only value data. Closing a connection or removing its State precedes the saved result.
    static final class History {
        private final ArrayDeque<Entry> recent = new ArrayDeque<>(LIMIT);
        private int total;

        void add(Entry entry) {
            if (recent.size() == LIMIT) recent.removeFirst();
            recent.addLast(entry);
            total++;
        }

        InjuryRecap snapshot() { return new InjuryRecap(total, List.copyOf(recent)); }
    }
}
