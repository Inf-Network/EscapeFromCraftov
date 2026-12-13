package net.infnetwork.snowball.craftov.minestom;

import org.jspecify.annotations.Nullable;

/** Match preferences are independent of the pool key. The compact command always keeps a fixed group. */
record QueueOptions(boolean trio, boolean ranked, boolean fill) {
    QueueOptions {
        if (!trio) fill = false;
    }

    static @Nullable QueueOptions parse(String[] args, int members) {
        if (args.length <= 3) return new QueueOptions(members > 1, false, false);
        if (args.length == 4 && "ranked".equalsIgnoreCase(args[3])) return new QueueOptions(members > 1, true, false);
        boolean trio = "trio".equalsIgnoreCase(args[3]);
        if (args.length > 6 || !trio && !"solo".equalsIgnoreCase(args[3])) return null;
        Boolean ranked = args.length > 4 ? flag(args[4], "ranked", "casual") : Boolean.FALSE;
        Boolean fill = args.length > 5 ? flag(args[5], "fill", "nofill") : Boolean.TRUE;
        if (ranked == null || fill == null) return null;
        return new QueueOptions(trio, ranked, fill);
    }

    private static @Nullable Boolean flag(String value, String yes, String no) {
        if (yes.equalsIgnoreCase(value) || "true".equalsIgnoreCase(value)) return true;
        if (no.equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) return false;
        return null;
    }
}
