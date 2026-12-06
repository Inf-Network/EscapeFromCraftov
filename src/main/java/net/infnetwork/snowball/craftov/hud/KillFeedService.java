package net.infnetwork.snowball.craftov.hud;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.combat.DamageService;
import net.infnetwork.snowball.craftov.gui.Style;
import net.infnetwork.snowball.craftov.raid.Raid;
import net.infnetwork.snowball.craftov.raid.RaidPlayer;
import net.infnetwork.snowball.craftov.util.Text;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The kill feed and kill streaks. A player's death goes into the feeds of the killer's squad and the
 * victim's squad only (dead squadmates watching included): nobody else learns who died where, as in
 * an extraction shooter (#6; hud.feed.raid-wide puts every death into everyone's feed instead). A
 * soldier a player takes down goes into that player's own feed, and squad news (a squadmate gone
 * quiet, a red item found, a bounty taken) comes in as plain lines ({@link #note}). The HUD shows the
 * last five lines in the top-right corner for a few seconds each (hud.feed.seconds) instead of the
 * chat. A player's kills within hud.feed.streak-seconds of each other build a streak: each one plays
 * the next of six rising kill chimes (craftov:kill.1 to kill.6) and shows a badge above the crosshair.
 * Without BetterHud the feed goes to the chat.
 */
public final class KillFeedService implements Listener {

    /** Lines kept per player: the HUD shows this many. */
    public static final int LINES = 5;
    /** Streak tiers there are chimes and badges for; kills past it keep the top one. */
    public static final int TIERS = 6;

    /**
     * One line of a feed. Names and squads are kept rather than the text so each viewer sees their own
     * name, their squad and enemies in their own colours; a note is its finished text instead.
     */
    private record Entry(long tick, @Nullable UUID killer, String killerName, int killerSquad, String weapon, boolean headshot,
                         @Nullable UUID victim, String victimName, int victimSquad, boolean soldier, @Nullable String note) {
    }

    private record Streak(int count, long tick) {
    }

    private final CraftovPlugin plugin;
    private final Map<UUID, Deque<Entry>> feeds = new HashMap<>();
    private final Map<UUID, Streak> streaks = new HashMap<>();

    public KillFeedService(CraftovPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------ kills

    /**
     * A player died in a raid, in person or (disconnected) through their stand-in. {@code credited}
     * is the player the kill counts for (an enemy still in the raid), or null: then the line names
     * whoever dealt the last hit, or just the dead player.
     */
    public void playerDied(Raid raid, DamageService.@Nullable LastHit hit, RaidPlayer victim, @Nullable Player credited) {
        Entry entry;
        Set<Integer> squads = new HashSet<>();
        squads.add(victim.squad);
        if (hit == null || hit.attacker() == null) {
            entry = new Entry(now(), null, "", -1, "", false, victim.uuid, victim.name, victim.squad, false, null);
        } else {
            RaidPlayer by = raid.player(hit.attacker());
            if (by != null) {
                squads.add(by.squad);
            }
            entry = new Entry(now(), hit.attacker(), hit.attackerName(), by == null ? -1 : by.squad, hit.weapon(), hit.headshot(),
                    victim.uuid, victim.name, victim.squad, false, null);
        }
        boolean everyone = plugin.getConfig().getBoolean("hud.feed.raid-wide", false);
        for (Player viewer : raid.online()) {
            RaidPlayer seat = raid.player(viewer.getUniqueId());
            if (everyone || seat != null && squads.contains(seat.squad)) {
                add(viewer, entry, raid);
            }
        }
        if (credited != null) {
            streak(credited);
        }
    }

    /** A player took down a soldier: the line goes to that player's own feed only. */
    public void soldierKilled(Raid raid, Player killer, String soldier, String weapon, boolean headshot) {
        RaidPlayer by = raid.player(killer.getUniqueId());
        add(killer, new Entry(now(), killer.getUniqueId(), killer.getName(), by == null ? -1 : by.squad, weapon, headshot,
                null, soldier, -1, true, null), raid);
        streak(killer);
    }

    /**
     * A plain line in one player's feed (MiniMessage, design tokens allowed): squad news such as a
     * squadmate gone quiet, a red item found or a bounty taken. It counts toward no streak.
     */
    public void note(Player viewer, String miniMessage) {
        add(viewer, new Entry(now(), null, "", -1, "", false, null, "", -1, false, miniMessage), plugin.raids().raidOf(viewer));
    }

    /**
     * Sample lines for a screenshot of the feed (/cv feed <player> sample): the player's own kill with a
     * long enemy name and a headshot, an enemy's kill of a squadmate with two long names, a soldier and a
     * note. They count toward no streak.
     */
    public void sample(Player viewer) {
        Raid raid = plugin.raids().raidOf(viewer);
        add(viewer, new Entry(now(), viewer.getUniqueId(), viewer.getName(), -1, "SV9 冲锋枪", true,
                null, "Xx_LongEnemyName_xX", 99, false, null), raid);
        add(viewer, new Entry(now(), null, "Another_Long_Name", 98, "K47 突击步枪", false,
                null, "Squadmate_Name_16", -2, false, null), raid);
        add(viewer, new Entry(now(), viewer.getUniqueId(), viewer.getName(), -1, "AWR 栓动狙击步枪", true,
                null, "巡逻兵", -1, true, null), raid);
        note(viewer, "<ok>队友 <text>Squadmate_Name_16 <muted>拿到了 <danger>机密主控芯片");
    }

    private void add(Player viewer, Entry entry, @Nullable Raid raid) {
        Deque<Entry> feed = feeds.computeIfAbsent(viewer.getUniqueId(), k -> new ArrayDeque<>());
        feed.addLast(entry);
        while (feed.size() > LINES) {
            feed.removeFirst();
        }
        if (!plugin.hud().betterHud()) {
            viewer.sendMessage(Text.mm(format(entry, viewer, raid)));
        }
    }

    /** One more kill for the player's streak: its chime, and the badge the HUD shows. */
    private void streak(Player killer) {
        long now = now();
        Streak last = streaks.get(killer.getUniqueId());
        int count = last != null && now - last.tick() <= streakTicks() ? last.count() + 1 : 1;
        streaks.put(killer.getUniqueId(), new Streak(count, now));
        killer.playSound(killer.getLocation(), "craftov:kill." + Math.min(TIERS, count), SoundCategory.PLAYERS, 1f, 1f);
    }

    /**
     * True if a kill was credited to this player on this tick: its streak chime has played, so the
     * hit that did it plays no kill sound of its own.
     */
    public boolean creditedNow(Player shooter) {
        Streak last = streaks.get(shooter.getUniqueId());
        return last != null && last.tick() == now();
    }

    // ------------------------------------------------------------------ reading

    /**
     * The feed lines the player's HUD shows now, oldest first, up to {@link #LINES}: MiniMessage with
     * plain hex colours, which BetterHud parses itself.
     */
    public List<String> lines(Player viewer) {
        Deque<Entry> feed = feeds.get(viewer.getUniqueId());
        List<String> out = new ArrayList<>();
        if (feed == null) {
            return out;
        }
        long since = now() - Math.round(plugin.getConfig().getDouble("hud.feed.seconds", 5.0) * 20);
        Raid raid = plugin.raids().raidOf(viewer);
        for (Entry entry : feed) {
            if (entry.tick() >= since) {
                out.add(Style.hex(format(entry, viewer, raid)));
            }
        }
        return out;
    }

    /** Every line the player's feed still holds, however old (for /cv feed and /cv hud), oldest first. */
    public List<String> allLines(Player viewer) {
        Deque<Entry> feed = feeds.get(viewer.getUniqueId());
        List<String> out = new ArrayList<>();
        if (feed != null) {
            Raid raid = plugin.raids().raidOf(viewer);
            for (Entry entry : feed) {
                out.add(format(entry, viewer, raid));
            }
        }
        return out;
    }

    /** The player's current streak, or 0 once it is over (no kill within the streak window). */
    public int streak(UUID player) {
        Streak last = streaks.get(player);
        return last == null || now() - last.tick() > streakTicks() ? 0 : last.count();
    }

    /**
     * The badge above the crosshair for a fresh kill, or "" once it has faded: MiniMessage with a plain
     * hex colour (BetterHud parses it), stepping from the accent to the danger colour as the streak grows.
     */
    public String badge(Player player) {
        Streak last = streaks.get(player.getUniqueId());
        if (last == null || now() - last.tick() > Math.round(plugin.getConfig().getDouble("hud.feed.badge-seconds", 2.5) * 20)) {
            return "";
        }
        int tier = Math.min(TIERS, last.count());
        String color = TextColor.lerp(Math.max(0, tier - 2) / (float) (TIERS - 2), Style.color(Style.ACCENT), Style.color(Style.DANGER))
                .asHexString();
        return Style.tag(color) + switch (tier) {
            case 1 -> "击败";
            case 2 -> "双杀";
            case 3 -> "三杀";
            case 4 -> "四杀";
            case 5 -> "五杀";
            default -> last.count() + " 连杀 · 无人能挡";
        };
    }

    /** One line in the viewer's colours, MiniMessage with the design tokens. */
    private String format(Entry entry, Player viewer, @Nullable Raid raid) {
        if (entry.note() != null) {
            return entry.note();
        }
        // The row has room for HudFont.budget px and used to be cut at its end, which took the victim's
        // name, the part that matters, whenever the killer's name was long (#217). The weapon is its
        // code alone (SV9, not "SV9 冲锋枪"), and long names are shortened before anything is cut,
        // the killer's first.
        int room = HudFont.budget("craftov_feed_1", 170);
        String victimName = entry.victimName();
        if (entry.killer() == null) {
            victimName = HudFont.fit(victimName, room - HudFont.width("☠ "));
            return "<muted>☠ " + name(entry.victim(), victimName, entry.victimSquad(), viewer, raid, entry.soldier());
        }
        String middle = " <muted>" + Text.escape(shortWeapon(entry.weapon())) + (entry.headshot() ? " <danger>◎" : "") + " <muted>→ ";
        String killerName = entry.killerName();
        int over = HudFont.width(killerName) + HudFont.width(middle) + HudFont.width(victimName) - room;
        if (over > 0) {
            int least = HudFont.width("MMMMM…");
            int cut = Math.min(over, Math.max(0, HudFont.width(killerName) - least));
            killerName = HudFont.fit(killerName, HudFont.width(killerName) - cut);
            over -= cut;
            if (over > 0) {
                victimName = HudFont.fit(victimName, Math.max(least, HudFont.width(victimName) - over));
            }
        }
        return name(entry.killer(), killerName, entry.killerSquad(), viewer, raid, false) + middle
                + name(entry.victim(), victimName, entry.victimSquad(), viewer, raid, entry.soldier());
    }

    /** A gun's code for the feed ("SV9 冲锋枪" -> "SV9"); a name without a code as it is. */
    static String shortWeapon(String weapon) {
        int space = weapon.indexOf(' ');
        String head = space > 0 ? weapon.substring(0, space) : weapon;
        return head.chars().anyMatch(c -> c < 128 && Character.isLetterOrDigit(c)) ? head : weapon;
    }

    /** A name in the viewer's colours: amber for themselves, green for their squad, red for enemies, white for soldiers. */
    private static String name(@Nullable UUID id, String name, int squad, Player viewer, @Nullable Raid raid, boolean soldier) {
        String color;
        if (soldier) {
            color = "text";
        } else if (viewer.getUniqueId().equals(id)) {
            color = "accent";
        } else {
            RaidPlayer self = raid == null ? null : raid.player(viewer.getUniqueId());
            color = self != null && squad >= 0 && self.squad == squad ? "ok" : "danger";
        }
        return "<" + color + ">" + Text.escape(name);
    }

    private long streakTicks() {
        return Math.round(plugin.getConfig().getDouble("hud.feed.streak-seconds", 6.0) * 20);
    }

    private static long now() {
        return Bukkit.getCurrentTick();
    }

    /** A new raid starts with an empty feed and no streak. */
    public void clear(Player player) {
        feeds.remove(player.getUniqueId());
        streaks.remove(player.getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clear(event.getPlayer());
    }
}
