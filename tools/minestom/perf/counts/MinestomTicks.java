package bench;

import net.infnetwork.snowball.craftov.minestom.Server;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.GameMode;
import net.minestom.server.event.server.ServerTickMonitorEvent;
import net.minestom.server.instance.SharedInstance;

/** Launch the complete server before attaching the benchmark-only observer. */
public final class MinestomTicks {
    public static void main(String[] args) throws Exception {
        Server.main(args);
        var log = new TickLog();
        MinecraftServer.getSchedulerManager().buildShutdownTask(log::save);
        MinecraftServer.getGlobalEventHandler().addListener(ServerTickMonitorEvent.class, event -> {
            var players = MinecraftServer.getConnectionManager().getOnlinePlayers();
            log.begin(players.size());
            for (var player : players) {
                if (!player.isOnline() || player.isRemoved() || player.isDead() || player.getGameMode() != GameMode.ADVENTURE) continue;
                var world = player.getInstance();
                boolean raid = world instanceof SharedInstance;
                if (world == null || !raid && !world.getDimensionName().equals("craftov:lobby")) continue;
                var pos = player.getPosition();
                if (log.player(player.getUsername(), world, raid, pos.x(), pos.y(), pos.z())) {
                    log.entities(world.getEntities().size());
                }
            }
            log.end();
        });
    }
}
