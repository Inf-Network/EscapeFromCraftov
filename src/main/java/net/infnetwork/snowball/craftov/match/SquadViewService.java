package net.infnetwork.snowball.craftov.match;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.raid.Raid;
import net.infnetwork.snowball.craftov.raid.RaidPlayer;
import net.infnetwork.snowball.craftov.util.SquadPackets;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scoreboard.Team;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a raider sees of the other players in their raid (#216). Squadmates glow: their outline
 * shows through walls, in the squad's colour, while they are up or downed (and the stand-in of one
 * who dropped out). Only squadmates' name tags show; the other squads' never do, also to a dead
 * player watching a squadmate, who is still on the squad's team, and to one whose team the client
 * has not been told about yet.
 * <p>
 * Both are the viewer's alone: nothing is changed on the players themselves or on the teams the
 * server shares with everyone (MatchService keeps those, with the squad colours, as before). What
 * each player is sent is rewritten on its way to them ({@link SquadPackets}): the glowing bit of a
 * squadmate's flags, and the name-tag visibility of the raid's squad teams. So an enemy never sees
 * anyone glow, and nothing changes for anyone outside the raid. The lobby has no squads in this
 * sense: nobody glows there. On the private range everyone else is hidden anyway, and a kill replay
 * hides the real players behind its stand-ins, which never glow.
 * <p>
 * The decisions are made on the main thread every 5 ticks and read on Netty threads; a change is
 * pushed to the viewer at once (the entity's real flags, or the team's settings, sent again through
 * their handler). raid.squad-glow and raid.squad-name-tags turn either off.
 */
public final class SquadViewService implements Listener, SquadPackets.Rewriter {

    /** A viewer's place in a raid: the prefix of its squads' team names and their own squad. */
    private record Membership(String prefix, int squad) {
    }

    private final CraftovPlugin plugin;
    /** Read on Netty threads: whose team name tags each viewer sees how. */
    private final Map<UUID, Membership> memberships = new ConcurrentHashMap<>();
    /** Read on Netty threads: the entity ids each viewer sees glow. */
    private final Map<UUID, Set<Integer>> glowing = new ConcurrentHashMap<>();
    /** The entities each viewer was last told glow, so they can be told when one stops. */
    private final Map<UUID, Map<Integer, Entity>> shown = new HashMap<>();

    public SquadViewService(CraftovPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            SquadPackets.install(player, this);
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 5L, 5L);
    }

    // ------------------------------------------------------------------ Netty threads

    @Override
    public boolean glows(UUID viewer, int entityId) {
        Set<Integer> ids = glowing.get(viewer);
        return ids != null && ids.contains(entityId);
    }

    @Override
    public @Nullable Boolean nameTags(UUID viewer, String team) {
        Membership membership = memberships.get(viewer);
        if (membership == null || !team.startsWith(membership.prefix())) {
            return null;
        }
        try {
            return Integer.parseInt(team.substring(membership.prefix().length())) == membership.squad();
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ main thread

    private void refresh() {
        var config = plugin.getConfig();
        boolean glow = config.getBoolean("raid.squad-glow", true);
        boolean tags = config.getBoolean("raid.squad-name-tags", true);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            UUID id = viewer.getUniqueId();
            Raid raid = plugin.raids().raidOf(viewer);
            RaidPlayer rp = raid == null ? null : raid.player(id);
            if (raid == null) {
                var watching = plugin.raids().watching(viewer);
                raid = watching == null ? null : watching.getKey();
                rp = watching == null ? null : watching.getValue();
            }
            boolean inRaid = raid != null && rp != null && viewer.getWorld() == raid.world;

            Membership want = inRaid && tags ? new Membership(MatchService.teamPrefix(raid), rp.squad) : null;
            Membership had = want == null ? memberships.remove(id) : memberships.put(id, want);
            if (want != null && !want.equals(had)) {
                // The teams the client already has were sent before this viewer's place was known.
                for (Team team : Bukkit.getScoreboardManager().getMainScoreboard().getTeams()) {
                    if (team.getName().startsWith(want.prefix())) {
                        SquadPackets.sendTeam(viewer, team);
                    }
                }
            }

            Map<Integer, Entity> now = new HashMap<>();
            if (inRaid && glow) {
                for (RaidPlayer mate : raid.squadOf(rp)) {
                    Entity shownAs = mate == rp ? null : shownAs(raid, mate);
                    if (shownAs != null) {
                        now.put(shownAs.getEntityId(), shownAs);
                    }
                }
            }
            Map<Integer, Entity> before = shown.getOrDefault(id, Map.of());
            if (now.keySet().equals(before.keySet())) {
                continue;
            }
            // The set first, then the flags again: the handler reads the set as they go out.
            if (now.isEmpty()) {
                glowing.remove(id);
                shown.remove(id);
            } else {
                glowing.put(id, Set.copyOf(now.keySet()));
                shown.put(id, now);
            }
            for (Entity entity : now.values()) {
                if (!before.containsKey(entity.getEntityId())) {
                    resend(viewer, entity);
                }
            }
            for (Entity entity : before.values()) {
                if (!now.containsKey(entity.getEntityId())) {
                    resend(viewer, entity);
                }
            }
        }
    }

    /**
     * The entity a squadmate is in the raid right now: themselves while up or downed and playing
     * (not on the entry camera, not watching someone), the stand-in a disconnect left, else null.
     */
    private static @Nullable Entity shownAs(Raid raid, RaidPlayer mate) {
        if (mate.state == RaidPlayer.State.ALIVE || mate.state == RaidPlayer.State.DOWNED) {
            Player player = Bukkit.getPlayer(mate.uuid);
            return player != null && player.getWorld() == raid.world && player.getGameMode() != GameMode.SPECTATOR ? player : null;
        }
        Entity standIn = mate.standIn;
        return mate.state == RaidPlayer.State.DISCONNECTED && standIn != null && standIn.isValid() && standIn.getWorld() == raid.world
                ? standIn : null;
    }

    /** Sends the entity's flags to the viewer again, for their handler to add or leave off the glow. */
    private static void resend(Player viewer, Entity entity) {
        if (entity.isValid() && entity.getWorld() == viewer.getWorld()) {
            SquadPackets.sendFlags(viewer, entity);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        SquadPackets.install(event.getPlayer(), this);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        memberships.remove(id);
        glowing.remove(id);
        shown.remove(id);
    }
}
