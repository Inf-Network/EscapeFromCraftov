package bench;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/** Loaded from the disposable benchmark copy only. Observe final state after movement checks. */
public final class PaperTicks extends JavaPlugin implements Listener {
    private final TickLog log = new TickLog();
    private final Location location = new Location(null, 0, 0, 0);

    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); }
    @Override public void onDisable() { log.save(); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void tick(ServerTickEndEvent event) {
        var players = Bukkit.getOnlinePlayers();
        log.begin(players.size());
        for (var player : players) {
            if (!player.isOnline() || !player.isValid() || player.isDead() || player.getGameMode() != GameMode.ADVENTURE) continue;
            var world = player.getWorld();
            boolean raid = world.getName().startsWith("craftov_raid_");
            if (!raid && !world.getName().equals("craftov_lobby")) continue;
            player.getLocation(location);
            if (log.player(player.getName(), world, raid, location.getX(), location.getY(), location.getZ())) {
                log.entities(world.getEntityCount());
            }
        }
        log.end();
    }
}
