package net.infnetwork.snowball.craftov.raid;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Who is on your tab list (owner, 12-08): in the lobby everyone on the server, raids included; in a
 * raid only your own squad, so the list does not tell you who the enemy is or how many are left.
 * A dead player watching a squadmate counts as in the raid. Only the tab entry is dropped (Paper's
 * unlistPlayer), the players still see each other in the world. Kept in step every half second and
 * right after a join or a world change; listPlayer / unlistPlayer send nothing when nothing changes.
 */
public final class RaidTabList implements Listener {

    private final CraftovPlugin plugin;

    public RaidTabList(CraftovPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, () -> refresh(), 20L, 10L);
    }

    static boolean inRaidWorld(Player player) {
        return player.getWorld().getName().startsWith("craftov_raid_");
    }

    /**
     * The squad {@code player} is in for their raid, themselves included: while in it, or while dead
     * and watching a squadmate. Null when they have no raid.
     */
    static @Nullable Set<UUID> squad(CraftovPlugin plugin, Player player) {
        Raid raid = plugin.raids().raidOf(player);
        RaidPlayer rp = raid == null ? null : raid.player(player.getUniqueId());
        if (rp == null) {
            Map.Entry<Raid, RaidPlayer> watching = plugin.raids().watching(player);
            if (watching == null) {
                return null;
            }
            raid = watching.getKey();
            rp = watching.getValue();
        }
        Set<UUID> out = new HashSet<>();
        for (RaidPlayer mate : raid.squadOf(rp)) {
            out.add(mate.uuid);
        }
        out.add(player.getUniqueId());
        return out;
    }

    private void refresh() {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            refresh(viewer);
        }
    }

    private void refresh(Player viewer) {
        boolean raid = inRaidWorld(viewer) || plugin.raids().isSpectating(viewer);
        Set<UUID> squad = raid ? squad(plugin, viewer) : null;
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other == viewer || !viewer.canSee(other)) {
                continue;
            }
            boolean listed = !raid || (squad != null && squad.contains(other.getUniqueId()));
            if (listed) {
                viewer.listPlayer(other);
            } else {
                viewer.unlistPlayer(other);
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refresh());
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refresh());
    }
}
