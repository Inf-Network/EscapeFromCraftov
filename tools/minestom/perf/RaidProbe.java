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
        var memory = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        if (!memory.isThreadAllocatedMemoryEnabled()) throw new IllegalStateException("Allocation tracking is disabled");
        var os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(InstanceRegisterEvent.class, e -> {
            if (e.getInstance() instanceof SharedInstance raid) mark("open", raid);
        });
        events.addListener(PlayerSpawnEvent.class, e -> {
            if (e.getInstance() instanceof SharedInstance raid) mark("spawn", raid);
        });
        events.addListener(InstanceUnregisterEvent.class, e -> {
            if (e.getInstance() instanceof SharedInstance raid) mark("close", raid);
        });
        events.addListener(ServerTickMonitorEvent.class, e -> {
            int raids = 0, players = 0, entities = 0, chunks = 0, attached = 0;
            for (var instance : MinecraftServer.getInstanceManager().getInstances()) {
                if (instance instanceof InstanceContainer base) {
                    chunks += base.getChunks().size();
                    attached += base.getSharedInstances().size();
                } else if (instance instanceof SharedInstance) {
                    raids++;
                    players += instance.getPlayers().size();
                    entities += instance.getEntities().size();
                }
            }
            System.out.println("tick " + System.currentTimeMillis() + " " + e.getTickMonitor().getTickTime()
                    + " " + MinecraftServer.getConnectionManager().getOnlinePlayerCount() + " " + raids
                    + " " + players + " " + entities + " " + chunks + " " + attached
                    + " " + memory.getTotalThreadAllocatedBytes() + " " + os.getProcessCpuTime());
        });
        System.out.println("probe ready");
    }

    private static void mark(String event, SharedInstance raid) {
        System.out.println(event + " " + raid.getUuid() + " " + System.nanoTime() / 1_000_000.0 + " " + raid.getTime());
    }
}
