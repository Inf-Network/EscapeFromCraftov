package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** A party is an ordered immutable roster, led by the first member. Invitations expire in a minute. */
final class Parties {
    static final int LIMIT = 3;
    private static final int INVITE_TICKS = 60 * 20;
    private static final String USAGE = "/party invite <玩家> | accept | leave | kick <玩家>";

    record Invitation(UUID leader, long expiry, UUID token) {
        String command() { return "/cv party accept " + token; }
    }
    private final Map<UUID, List<UUID>> parties = new HashMap<>();
    private final Map<UUID, Invitation> invites = new HashMap<>();
    private final Map<UUID, Player> online;
    private final Predicate<UUID> busy;
    private final Function<Player, String> display;
    private final Predicate<Player> privateSession;
    private final Consumer<UUID> departed;

    Parties(Map<UUID, Player> online, Predicate<UUID> busy, Predicate<Player> privateSession,
            Function<Player, String> display, Consumer<UUID> departed) {
        this.departed = departed;
        this.privateSession = privateSession;
        this.display = display;
        this.online = online;
        this.busy = busy;
    }

    List<UUID> group(UUID member) {
        return parties.getOrDefault(member, List.of(member));
    }

    @Nullable Player member(UUID id) {
        var player = online.get(id);
        return player == null || !player.isOnline() || privateSession.test(player) ? null : player;
    }

    String name(UUID id) {
        Player player = member(id);
        return player == null ? "离线队员" : display.apply(player);
    }

    boolean locked(List<UUID> roster) {
        return roster.stream().anyMatch(id -> member(id) == null || busy.test(id));
    }

    List<Player> candidates(Player viewer) {
        return online.values().stream().filter(other -> other != viewer && member(other.getUuid()) == other)
                .filter(other -> !busy.test(other.getUuid()) && !parties.containsKey(other.getUuid()))
                .sorted(Comparator.comparing(display, String.CASE_INSENSITIVE_ORDER).thenComparing(Player::getUuid))
                .toList();
    }

    @Nullable Invitation pending(UUID id, long tick) {
        var invite = invites.get(id);
        if (invite != null && (tick >= invite.expiry() || member(invite.leader()) == null)) {
            invites.remove(id);
            return null;
        }
        return invite;
    }

    String command(Player player, String[] args, long tick) {
        UUID self = player.getUuid();
        if (member(self) != player) return "当前无法操作小队。";
        List<UUID> group = group(self);
        if (args.length == 1 && args[0].equalsIgnoreCase("leave")) {
            if (locked(group)) return "请先离开匹配或行动。";
            leave(self);
            return "你已离开小队。";
        }
        if (locked(group)) return "排队或行动中不能改动小队。";
        if ((args.length == 1 || args.length == 2) && args[0].equalsIgnoreCase("accept")) {
            // An old message must never accept a replacement invitation, even from the same leader.
            var invite = pending(self, tick);
            if (invite == null || args.length == 2 && !invite.token().toString().equals(args[1])) return "没有有效邀请。";
            List<UUID> team = group(invite.leader());
            if (group.size() > 1 || team.size() >= LIMIT || !team.getFirst().equals(invite.leader())
                    || locked(team)) return "现在无法加入该小队。";
            clearInvitations(self);
            assign(Stream.concat(team.stream(), Stream.of(self)).toList());
            return "已加入小队。";
        }
        if (!self.equals(group.getFirst())) return "只有队长可以邀请或移除队员。";
        if (args.length == 2) {
            List<Player> matches = online.values().stream().filter(p -> member(p.getUuid()) == p)
                    .filter(p -> p.getUsername().equalsIgnoreCase(args[1])
                    || display.apply(p).equalsIgnoreCase(args[1])).toList();
            if (matches.size() != 1) return "请选择一名名称明确的在线玩家。";
            return manage(player, matches.getFirst(), args[0], tick);
        }
        return USAGE;
    }

    /** Menu clicks bind a connection. Resolving a label again could target a different player. */
    String manage(Player player, Player target, String action, long tick) {
        UUID self = player.getUuid();
        UUID id = target.getUuid();
        var roster = group(self);
        if (member(self) != player || member(id) != target || self.equals(id)) return "请选择其他在线玩家。";
        if (locked(roster)) return "排队或行动中不能改动小队。";
        if (!self.equals(roster.getFirst())) return "只有队长可以邀请或移除队员。";
        switch (action.toLowerCase(Locale.ROOT)) {
            case "invite" -> {
                if (roster.size() >= LIMIT || busy.test(id) || parties.containsKey(id)) return "现在无法邀请该玩家。";
                var invite = new Invitation(self, tick + INVITE_TICKS, UUID.randomUUID());
                invites.put(id, invite);
                target.sendMessage(Component.text(display.apply(player) + " 邀请你加入小队 ")
                        .append(Component.text("[接受]", NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand(invite.command())))
                        .append(Component.text(" · 60 秒内也可输入 /party accept", NamedTextColor.GRAY)));
                target.playSound(Sound.sound(Key.key("craftov:ui.invite"), Sound.Source.MASTER, 1f, 1f));
                return "已发出邀请。";
            }
            case "kick" -> {
                if (!roster.contains(id)) return "该玩家不在小队中。";
                leave(id);
                target.sendMessage("你已被移出小队。");
                return "已移出队员。";
            }
            default -> { return USAGE; }
        }
    }

    @Nullable String escort(UUID client, UUID guard) {
        var party = group(client);
        if (!online.containsKey(client)) return "委托人不在线。";
        if (party.stream().anyMatch(id -> !online.containsKey(id) || busy.test(id)) || group(guard).stream().anyMatch(busy)) {
            return "请等双方小队回到大厅并取消匹配后再接取。";
        }
        if (party.contains(guard)) return null;
        if (party.size() >= LIMIT) return "委托人的小队已满。";
        leave(guard);
        assign(Stream.concat(party.stream(), Stream.of(guard)).toList());
        return null;
    }

    void clearInvitations(UUID member) {
        invites.remove(member);
        invites.values().removeIf(invitation -> invitation.leader().equals(member));
    }

    void leave(UUID member) {
        clearInvitations(member);
        List<UUID> group = parties.remove(member);
        if (group != null) {
            departed.accept(member);
            assign(group.stream().filter(id -> !id.equals(member)).toList());
        }
    }

    private void assign(List<UUID> roster) {
        for (UUID id : roster) {
            if (roster.size() > 1) parties.put(id, roster);
            else parties.remove(id);
            Player member = online.get(id);
            if (member != null && !privateSession.test(member)) member.sendMessage("当前小队人数 " + roster.size() + "/" + LIMIT);
        }
    }
}
