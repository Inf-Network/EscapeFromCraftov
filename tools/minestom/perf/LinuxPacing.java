package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.Auth;
import net.minestom.server.MinecraftServer;
import net.minestom.server.timer.TaskSchedule;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Compares the real scheduler paths in fresh loopback JVMs, without loading a world or player data. */
public final class LinuxPacing {
    private static final int WARM = 80;
    private static final int COUNT = 600;
    private static final int[] WORK = {0, 1, 0, 2, 1, 4, 0, 1, 0, 8};
    private final ThreadMXBean cpu = ManagementFactory.getThreadMXBean();
    private final CountDownLatch done = new CountDownLatch(1);
    private final long[] time = new long[COUNT + 1];
    private int index = -WARM;
    private long startCpu, elapsedCpu, workCpu;
    private Thread owner;
    private boolean changed;

    private void measure() {
        if (index > COUNT) return;
        long now = System.nanoTime();
        Thread thread = Thread.currentThread();
        if (owner == null) owner = thread;
        if (owner != thread) changed = true;
        int sample = index++;
        if (sample >= 0) time[sample] = now;
        if (sample == 0) startCpu = cpu.getCurrentThreadCpuTime();
        if (sample == COUNT) {
            elapsedCpu = cpu.getCurrentThreadCpuTime() - startCpu;
            done.countDown();
            return;
        }
        int millis = WORK[Math.floorMod(sample, WORK.length)];
        if (millis == 0) return;
        long start = cpu.getCurrentThreadCpuTime();
        long target = now + TimeUnit.MILLISECONDS.toNanos(millis);
        while (System.nanoTime() < target) Thread.onSpinWait();
        if (sample >= 0) workCpu += cpu.getCurrentThreadCpuTime() - start;
    }

    private void report() {
        if (changed || elapsedCpu <= 0 || workCpu <= 0 || workCpu > elapsedCpu) {
            throw new IllegalStateException("Invalid scheduler CPU counter");
        }
        long[] gaps = new long[COUNT];
        for (int i = 0; i < COUNT; i++) {
            gaps[i] = time[i + 1] - time[i];
            if (gaps[i] <= 0) throw new IllegalStateException("Missing sample");
        }
        Arrays.sort(gaps);
        System.out.printf(Locale.ROOT, "SAMPLE intervals=%d tps=%.4f threadMs=%.3f workMs=%.3f p50Ms=%.3f p99Ms=%.3f "
                        + "minMs=%.3f maxMs=%.3f over55=%d%n", COUNT, COUNT * 1e9 / (time[COUNT] - time[0]),
                elapsedCpu / 1e6, workCpu / 1e6, gaps[COUNT / 2 - 1] / 1e6, gaps[COUNT * 99 / 100 - 1] / 1e6,
                gaps[0] / 1e6, gaps[COUNT - 1] / 1e6, Arrays.stream(gaps).filter(t -> t > 55_000_000L).count());
    }

    public static void main(String[] args) throws Exception {
        var probe = new LinuxPacing();
        if (!probe.cpu.isCurrentThreadCpuTimeSupported() || !probe.cpu.isThreadCpuTimeEnabled()) {
            throw new IllegalStateException("Thread CPU time required");
        }
        var server = MinecraftServer.init(new Auth.Offline());
        MinecraftServer.getSchedulerManager().scheduleTask(probe::measure, TaskSchedule.nextTick(), TaskSchedule.nextTick());
        try {
            TickPacer.start(server, 0);
            if (!probe.done.await(60, TimeUnit.SECONDS)) throw new IllegalStateException("Scheduler stopped");
        } finally {
            MinecraftServer.stopCleanly();
        }
        probe.report();
    }
}
