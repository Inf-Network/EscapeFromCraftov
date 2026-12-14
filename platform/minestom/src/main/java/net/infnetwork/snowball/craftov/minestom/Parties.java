package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** A party is an ordered immutable roster, led by the first member. Invitations expire in a minute. */
final class Parties {
    private record Invitation(UUID leader, long expiry) {}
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

    String command(Player player, String[] args, long tick) {
        UUID self = player.getUuid();
        List<UUID> group = group(self);
        if (args.length == 1 && args[0].equalsIgnoreCase("leave")) {
            if (busy.test(self)) return "请先离开匹配或行动。";
            leave(self);
            return "你已离开小队。";
        }
        if (group.stream().anyMatch(busy)) return "排队或行动中不能改动小队。";
        if (args.length == 1 && args[0].equalsIgnoreCase("accept")) {
            Invitation invite = invites.remove(self);
            if (invite == null || tick >= invite.expiry()) return "没有有效邀请。";
            List<UUID> team = group(invite.leader());
            if (group.size() > 1 || team.size() >= 3 || !team.getFirst().equals(invite.leader())
                    || team.stream().anyMatch(id -> !online.containsKey(id) || busy.test(id))) return "现在无法加入该小队。";
            assign(Stream.concat(team.stream(), Stream.of(self)).toList());
            return "已加入小队。";
        }
        if (!self.equals(group.getFirst())) return "只有队长可以邀请或移除队员。";
        if (args.length == 2) {
            List<Player> matches = online.values().stream().filter(privateSession.negate())
                    .filter(p -> p.getUsername().equalsIgnoreCase(args[1])
                    || display.apply(p).equalsIgnoreCase(args[1])).toList();
            if (matches.size() != 1) return "请选择一名名称明确的在线玩家。";
            Player target = matches.getFirst();
            if (target == player) return "请选择其他在线玩家。";
            UUID id = target.getUuid();
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "invite" -> {
                    if (group.size() >= 3 || busy.test(id) || parties.containsKey(id)) return "现在无法邀请该玩家。";
                    invites.put(id, new Invitation(self, tick + 1200));
                    target.sendMessage(display.apply(player) + " 邀请你加入小队，输入 /party accept 接受。");
                    return "已发出邀请。";
                }
                case "kick" -> {
                    if (!group.contains(id)) return "该玩家不在小队中。";
                    leave(id);
                    target.sendMessage("你已被移出小队。");
                    return "已移出队员。";
                }
            }
        }
        return "/party invite <玩家> | accept | leave | kick <玩家>";
    }

    @Nullable String escort(UUID client, UUID guard) {
        var party = group(client);
        if (!online.containsKey(client)) return "委托人不在线。";
        if (party.stream().anyMatch(id -> !online.containsKey(id) || busy.test(id)) || group(guard).stream().anyMatch(busy)) {
            return "请等双方小队回到大厅并取消匹配后再接取。";
        }
        if (party.contains(guard)) return null;
        if (party.size() >= 3) return "委托人的小队已满。";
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
            if (member != null && !privateSession.test(member)) member.sendMessage("当前小队人数 " + roster.size() + "/3");
        }
    }
}
