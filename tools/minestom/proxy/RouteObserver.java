import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.timer.TaskSchedule;

import java.util.Locale;

/** Read-only telemetry for the disposable clients in the original-map fixture. */
public final class RouteObserver {
    public static void main(String[] args) throws Exception {
        Server.main(args);
        MinecraftServer.getSchedulerManager().scheduleTask(() -> {
            for (var player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
                String name = player.getUsername();
                if (!name.matches("(?:Alpha|Bravo|Play)[0-9a-f]{8}")) continue;
                var pos = player.getPosition();
                System.out.printf(Locale.ROOT, "ROUTE %s %.2f %.2f %.2f %.1f%n",
                        name, pos.x(), pos.y(), pos.z(), pos.yaw());
            }
        }, TaskSchedule.nextTick(), TaskSchedule.tick(2));
    }
}
