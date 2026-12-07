package net.infnetwork.snowball.craftov.raid;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Chat in a raid reaches the squad only (owner, 12-07): a plain message from anyone in a raid world
 * is taken away before the chat plugin (TrChat, which Craftov loads before) or vanilla can show it to
 * everyone, and goes to the sender's squad, marked 小队, so nobody calls out a position to the
 * enemy. The other way round, the lobby's chat does not reach anyone in a raid either: only the
 * squad, staff channels and the network's /shout and /msg do. Commands are not chat, so /ac, /sc,
 * /shout and /msg work as before. TrChat sends a channel's messages itself rather than to the
 * event's recipients, so its Normal channel needs the same filter as a Send event script (see README, 消息与音效).
 * Decided off the main thread by the world's name, sent on the main thread.
 */
public final class RaidChat implements Listener {

    private final CraftovPlugin plugin;

    public RaidChat(CraftovPlugin plugin) {
        this.plugin = plugin;
    }

    private static boolean inRaidWorld(Player player) {
        return player.getWorld().getName().startsWith("craftov_raid_");
    }

    @SuppressWarnings("deprecation") // the legacy event is the one chat plugins like TrChat take messages from
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLegacyChat(org.bukkit.event.player.AsyncPlayerChatEvent event) {
        if (!inRaidWorld(event.getPlayer())) {
            event.getRecipients().removeIf(RaidChat::inRaidWorld);
            return;
        }
        event.setCancelled(true);
        event.getRecipients().clear();
        send(event.getPlayer(), event.getMessage());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(io.papermc.paper.event.player.AsyncChatEvent event) {
        if (!inRaidWorld(event.getPlayer())) {
            event.viewers().removeIf(viewer -> viewer instanceof Player p && inRaidWorld(p));
            return;
        }
        // Already sent to the squad by the legacy event when that one fired (it fires first).
        if (!event.isCancelled()) {
            send(event.getPlayer(), net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(event.message()));
        }
        event.setCancelled(true);
        event.viewers().clear();
    }

    private void send(Player sender, String message) {
        String line = "<info>[小队] <white>" + Text.escape(sender.getName()) + "<muted>: <text>" + Text.escape(message);
        Bukkit.getScheduler().runTask(plugin, () -> {
            RaidPlayer rp = plugin.raids().session(sender);
            Raid raid = plugin.raids().raidOf(sender);
            if (rp == null || raid == null) {
                Text.send(sender, line);
                return;
            }
            for (RaidPlayer mate : raid.squadOf(rp)) {
                Player p = Bukkit.getPlayer(mate.uuid);
                if (p != null) {
                    Text.send(p, line);
                }
            }
            if (raid.squadOf(rp).stream().noneMatch(m -> m.uuid.equals(sender.getUniqueId()))) {
                Text.send(sender, line);
            }
            plugin.getLogger().info("[squad chat] " + sender.getName() + ": " + message);
        });
    }
}
