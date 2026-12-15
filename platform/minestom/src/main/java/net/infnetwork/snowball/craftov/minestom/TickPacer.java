package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.MinecraftServer;
import net.minestom.server.ServerFlag;
import net.minestom.server.ServerProcess;
import net.minestom.server.thread.MinestomThread;
import org.jspecify.annotations.Nullable;

import java.net.InetSocketAddress;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/** Keep Minestom's absolute deadlines while parking through most of its busy wait. */
final class TickPacer {
    private static final long FINAL_WAIT = 100_000L;
    private final long period;
    private final long catchUp;
    private final LongSupplier clock;
    private final LongConsumer pause;
    private long deadline;

    TickPacer(int rate, int maxCatchUp, LongSupplier clock, LongConsumer pause) {
        this.period = 1_000_000_000L / rate;
        this.catchUp = period * maxCatchUp;
        this.clock = clock;
        this.pause = pause;
        deadline = clock.getAsLong();
    }

    void awaitNext() {
        deadline += period;
        while (true) {
            long now = clock.getAsLong();
            long left = deadline - now;
            if (left <= 0) {
                // As in Minestom, repay short delays but rebase after a sustained stall.
                if (-left > catchUp) deadline = now;
                return;
            }
            // Leave headroom for timer coalescing. Recheck the monotonic clock after every
            // wakeup, including early returns, and spin only through the last 100 microseconds.
            if (left > FINAL_WAIT) pause.accept(left - Math.max(FINAL_WAIT, left / 8));
            else Thread.onSpinWait();
        }
    }

    static boolean usePacing(String os, boolean stock, @Nullable String paced) {
        if (stock || !(os.equals("Mac OS X") || os.equals("Linux"))) return false;
        return paced == null ? os.equals("Mac OS X") : Boolean.parseBoolean(paced);
    }

    static void start(MinecraftServer server, int port) {
        boolean paced = usePacing(System.getProperty("os.name", ""), Boolean.getBoolean("craftov.stock-tick-scheduler"),
                System.getProperty("craftov.paced-tick-scheduler"));
        var address = new InetSocketAddress("127.0.0.1", port);
        if (paced) startPaced(address);
        else server.start(address);
        System.out.println("Craftov tick scheduler=" + (paced ? "paced" : "stock")
                + " tps=" + ServerFlag.SERVER_TICKS_PER_SECOND);
    }

    private static void startPaced(InetSocketAddress address) {
        // Mirror MinecraftServer.start on the pinned Minestom version. Exactly one scheduler
        // owns the existing process ticker, dispatcher and shutdown lifecycle.
        ServerProcess process = MinecraftServer.process();
        process.start(address);
        process.dispatcher().start();
        new MinestomThread("Ms-TickScheduler") {
            @Override public void run() {
                var pacer = new TickPacer(ServerFlag.SERVER_TICKS_PER_SECOND, ServerFlag.SERVER_MAX_TICK_CATCH_UP,
                        System::nanoTime, nanos -> {
                            LockSupport.parkNanos(nanos);
                            if (Thread.interrupted()) process.exception().handleException(new InterruptedException());
                        });
                while (process.isAlive()) {
                    try {
                        process.ticker().tick(System.nanoTime());
                    } catch (Throwable error) {
                        process.exception().handleException(error);
                    }
                    pacer.awaitNext();
                }
            }
        }.start();
    }
}
