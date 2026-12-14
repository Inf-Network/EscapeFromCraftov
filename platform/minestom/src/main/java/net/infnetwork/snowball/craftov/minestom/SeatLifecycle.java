package net.infnetwork.snowball.craftov.minestom;

import org.jspecify.annotations.Nullable;

/** Bound to one raid seat, never the account. A replacement connection inherits the first deadline. */
final class SeatLifecycle {
    private long expires = Long.MAX_VALUE;
    private boolean arrived;
    private int pending;
    private @Nullable Runnable terminal;

    // A successful transfer to the private scene ends a pre-landing absence. It is
    // still the first deployment, with the original common clock and no rejoin grace.
    boolean enteredView(long tick) {
        if (arrived || expired(tick) || waiting()) return false;
        expires = Long.MAX_VALUE;
        return true;
    }

    void arrived() {
        arrived = true;
        expires = Long.MAX_VALUE;
    }

    boolean reconnecting() { return arrived && expires != Long.MAX_VALUE; }
    boolean expired(long tick) { return tick >= expires; }

    void disconnect(long tick, int seconds) {
        expires = Math.min(expires, tick + seconds * 20L);
    }

    boolean waiting() { return terminal != null; }
    boolean pending() { return pending > 0; }
    void reserve() { pending++; }

    void defer(Runnable finish) {
        if (!pending() || waiting()) throw new IllegalStateException("No pending credit or outcome already queued");
        terminal = finish;
    }

    /** A failed victim write must still unblock the scorer, but cannot grant a point. */
    void confirm(boolean saved, Runnable credit) {
        if (!pending()) throw new IllegalStateException("No pending defeat");
        try {
            if (saved) credit.run();
        } finally {
            if (--pending == 0 && terminal != null) {
                Runnable finish = terminal;
                terminal = null;
                finish.run();
            }
        }
    }
}
