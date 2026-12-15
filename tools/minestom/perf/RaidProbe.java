import java.lang.management.ManagementFactory;
import com.sun.management.ThreadMXBean;
import com.sun.management.OperatingSystemMXBean;
import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.event.instance.InstanceRegisterEvent;
import net.minestom.server.event.instance.InstanceUnregisterEvent;
import net.minestom.server.event.player.PlayerSpawnEvent;
import net.minestom.server.event.server.ServerTickMonitorEvent;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.SharedInstance;

/** Benchmark-only entry point. Observe the unmodified host through Minestom's public events. */
public final class RaidProbe {
    public static void main(String[] args) throws Exception {
        Server.main(args);
        if (Boolean.getBoolean("craftov.guardProbe")) {
            Class.forName("net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardProbe").getMethod("install").invoke(null);
        }
        if (Boolean.getBoolean("craftov.rotationProbe")) {
            Class.forName("RotationProbe").getMethod("install").invoke(null);
        }
        var memory = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        if (!memory.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("Allocation tracking is disabled");
        var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        boolean pacing = Boolean.getBoolean("craftov.pacingProbe");
        if (pacing && !memory.isThreadCpuTimeEnabled()) throw new IllegalStateException("Missing thread CPU counters");
        boolean soak = Boolean.getBoolean("craftov.soak");
        boolean memoryMap = Boolean.getBoolean("craftov.memoryMap");
        var buffers = memoryMap ? ManagementFactory.getPlatformMXBeans(java.lang.management.BufferPoolMXBean.class)
                .stream().filter(pool -> pool.getName().equals("direct")).findFirst().orElseThrow() : null;
        var collectors = ManagementFactory.getGarbageCollectorMXBeans();
        var runtime = Runtime.getRuntime();
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(InstanceRegisterEvent.class, e -> {
            if (e.getInstance() instanceof SharedInstance raid) mark("open", raid);
            else if (soak) System.out.println("base-open " + e.getInstance().getUuid());
        });
        events.addListener(PlayerSpawnEvent.class, e -> {
            if (e.getInstance() instanceof SharedInstance raid) mark("spawn", raid);
        });
        events.addListener(InstanceUnregisterEvent.class, e -> {
            if (e.getInstance() instanceof SharedInstance raid) mark("close", raid);
            else if (soak) System.out.println("base-close " + e.getInstance().getUuid());
        });
        events.addListener(ServerTickMonitorEvent.class, e -> {
            long observed = pacing ? System.nanoTime() : 0;
            int raids = 0, players = 0, entities = 0, chunks = 0, attached = 0, bases = 0;
            for (var instance : MinecraftServer.getInstanceManager().getInstances()) {
                if (instance instanceof InstanceContainer base) {
                    bases++;
                    chunks += base.getChunks().size();
                    attached += base.getSharedInstances().size();
                } else if (instance instanceof SharedInstance) {
                    raids++;
                    players += instance.getPlayers().size();
                    entities += instance.getEntities().size();
                }
            }
            String extra = pacing ? " " + observed + " " + memory.getCurrentThreadCpuTime() : "";
            if (memoryMap) {
                long committed = runtime.totalMemory();
                extra += " " + (committed - runtime.freeMemory()) + " " + committed + " " + bases
                        + " " + buffers.getMemoryUsed() + " " + buffers.getCount();
            }
            if (soak) {
                long gcCount = 0, gcMillis = 0;
                for (var gc : collectors) {
                    gcCount += gc.getCollectionCount();
                    gcMillis += gc.getCollectionTime();
                }
                long committed = runtime.totalMemory();
                extra = " " + System.nanoTime() / 1_000_000.0 + " " + bases + " " + (committed - runtime.freeMemory())
                        + " " + committed + " " + gcCount + " " + gcMillis;
            }
            System.out.println("tick " + System.currentTimeMillis() + " " + e.getTickMonitor().getTickTime()
                    + " " + MinecraftServer.getConnectionManager().getOnlinePlayerCount() + " " + raids
                    + " " + players + " " + entities + " " + chunks + " " + attached
                    + " " + memory.getTotalThreadAllocatedBytes() + " " + os.getProcessCpuTime() + extra);
        });
        System.out.println("probe ready");
    }

    private static void mark(String event, SharedInstance raid) {
        System.out.println(event + " " + raid.getUuid() + " " + System.nanoTime() / 1_000_000.0 + " " + raid.getTime());
    }
}
