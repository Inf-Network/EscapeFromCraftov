package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Squad;
import net.infnetwork.snowball.craftov.core.match.PartyQueue;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Private lobby status for a successful signup, through the wait for its first transfer. */
final class QueueFeedback {
    enum Stage { MATCHING, DEPLOYING, DONE }

    /** Count provisional squads without polling the live queue or identifying other signups. */
    static final class Counts {
        private final Set<Squad> counted = new HashSet<>();
        private long oldest = Long.MAX_VALUE;
        private int players, fixed, solos, duos;

        void add(Squad signup, long since) {
            if (!counted.add(signup)) return;
            oldest = Math.min(oldest, since);
            int size = signup.members().size();
            players += size;
            if (!signup.fill() || size == 3) fixed++;
            else if (size == 2) duos++;
            else solos++;
        }

        int teams() {
            // PartyQueue pairs each willing duo with one solo before grouping leftover solos.
            return fixed + duos + Math.ceilDiv(Math.max(0, solos - duos), 3);
        }

        long secondsLeft(long now, int waitSeconds, int capacity) {
            return teams() >= capacity ? 0 : Math.ceilDiv(Math.max(0, waitSeconds * 20L - (now - oldest)), 20L);
        }
    }

    private static final class Ticket {
        final Player viewer;
        final Pool pool;
        final Squad signup;
        final String destination;
        final int capacity;
        long since;
        boolean deploying;
        @Nullable Component last;

        Ticket(Player viewer, Pool pool, Squad signup, String map, int capacity, long since) {
            this.viewer = viewer;
            this.pool = pool;
            this.signup = signup;
            // A client may have just 320 logical pixels for the entire action bar.
            String shortName = map.codePointCount(0, map.length()) > 5
                    ? map.substring(0, map.offsetByCodePoints(0, 4)) + "…" : map;
            this.destination = shortName + " " + TerminalMenu.Tier.valueOf(pool.tier()).label;
            this.capacity = capacity;
            this.since = since;
        }

        void show(Component line) {
            if (line.equals(last)) return;
            last = line;
            try {
                viewer.sendActionBar(line);
            } catch (RuntimeException error) {
                // A failed notification must not interrupt the rest of a party's cancellation.
                System.getLogger(QueueFeedback.class.getName()).log(System.Logger.Level.WARNING,
                        "Queue status failed for " + viewer.getUuid(), error);
            }
        }
    }

    private final Map<UUID, Ticket> tickets = new HashMap<>();

    void join(Player viewer, Pool pool, Squad signup, String map, int maxSquads, int groups, long now) {
        tickets.put(viewer.getUuid(), new Ticket(viewer, pool, signup, map, PartyQueue.capacity(maxSquads, groups), now));
    }

    void cancel(UUID member, @Nullable Player current) {
        Ticket ticket = tickets.remove(member);
        if (ticket != null && ticket.last != null && current == ticket.viewer && current.isOnline()) {
            ticket.show(Component.text("已取消匹配", NamedTextColor.GRAY));
        }
    }

    void tick(long now, int waitSeconds, Function<Player, Stage> state) {
        if (tickets.isEmpty()) return;
        Map<Pool, Counts> pools = new HashMap<>();
        var iterator = tickets.values().iterator();
        while (iterator.hasNext()) {
            Ticket ticket = iterator.next();
            Stage stage = state.apply(ticket.viewer);
            if (stage == Stage.DONE) {
                // The new screen owns the action bar now. Never send a delayed clear.
                iterator.remove();
            } else if (stage == Stage.DEPLOYING) {
                if (!ticket.deploying) {
                    ticket.deploying = true;
                    ticket.since = now;
                }
            } else {
                pools.computeIfAbsent(ticket.pool, ignored -> new Counts()).add(ticket.signup, ticket.since);
            }
        }
        for (Ticket ticket : tickets.values()) {
            String elapsed = duration((now - ticket.since) / 20);
            if (ticket.deploying) {
                ticket.show(Component.text("正在部署 · " + ticket.destination, NamedTextColor.GOLD)
                        .append(Component.text(" · 地图准备中 " + elapsed, NamedTextColor.WHITE)));
                continue;
            }
            var counts = pools.get(ticket.pool);
            long left = counts.secondsLeft(now, waitSeconds, ticket.capacity);
            ticket.show(Component.text("匹配中 " + elapsed, NamedTextColor.GOLD)
                    .append(Component.text("  " + ticket.destination + "  " + counts.players + "人 "
                            + counts.teams() + "/" + ticket.capacity + "队", NamedTextColor.WHITE))
                    .append(Component.text(left == 0 ? "  即将出发" : "  " + left + "秒出发", NamedTextColor.YELLOW))
                    .append(Component.text("  /cv cancel", NamedTextColor.AQUA)));
        }
    }

    private static String duration(long seconds) {
        long minutes = seconds / 60;
        return (minutes < 10 ? "0" : "") + minutes + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
    }
}
