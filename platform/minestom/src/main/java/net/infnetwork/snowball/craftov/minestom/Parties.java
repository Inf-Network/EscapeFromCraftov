package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** A party is an ordered immutable roster, led by the first member. Invitations expire in a minute. */
final class Parties {
    static final int LIMIT = 3;
    private static final int INVITE_TICKS = 60 * 20;
    private static final String USAGE = "/party invite <玩家> | accept | leave | lead | kick <玩家或#离线编号>";

    // Returning to the same ordered UUIDs (even a solo roster) must not revive old actions.
    record Roster(List<UUID> members, long generation, long invitationGeneration) {
        Roster { members = List.copyOf(members); }
        Roster(List<UUID> members, long generation) { this(members, generation, generation); }
    }
    record Invitation(UUID leader, long generation, int senderEntity, int recipientEntity, long expiry, UUID token, long ticket) {
        boolean current(@Nullable Roster roster) {
            return roster != null && leader.equals(roster.members().getFirst()) && generation == roster.invitationGeneration();
        }
        String command() { return "/cv party accept " + token; }
    }
    private long generation;
    private final Map<UUID, Roster> parties = new HashMap<>();
    private final Map<UUID, Invitation> invites = new HashMap<>();
    private final Map<UUID, Map<Integer, OfflineAction>> displayedNumbers = new HashMap<>();
    private final Map<UUID, Player> online;
    private final Predicate<UUID> busy;
    private final MatchQueue queue;
    private final Predicate<Player> lobby;
    private final Consumer<Player> cancelled;
    private final Function<Player, String> display;
    private final Predicate<Player> privateSession;
    private final Consumer<UUID> departed;
    private final BiFunction<Player, UUID, @Nullable UUID> absence;

    Parties(Map<UUID, Player> online, Predicate<UUID> busy, Predicate<Player> privateSession,
            Function<Player, String> display, Consumer<UUID> departed,
            BiFunction<Player, UUID, @Nullable UUID> absence, MatchQueue queue,
            Predicate<Player> lobby, Consumer<Player> cancelled) {
        this.queue = queue;
        this.lobby = lobby;
        this.cancelled = cancelled;
        this.absence = absence;
        this.departed = departed;
        this.privateSession = privateSession;
        this.display = display;
        this.online = online;
        this.busy = busy;
    }

    List<UUID> group(UUID member) {
        Roster roster = parties.get(member);
        return roster == null ? List.of(member) : roster.members();
    }

    Roster snapshot(UUID member) {
        return parties.computeIfAbsent(member, id -> new Roster(List.of(id), ++generation));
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

    // The lobby party can outlive a member's raid. The raid and any locked escort
    // have their own rosters, so only the departing player's state can block a voluntary exit.
    boolean canLeave(Player player) {
        UUID id = player.getUuid();
        return member(id) == player && !busy.test(id);
    }

    // An offline action is scoped to both a roster version and one absence. A new
    // disconnect in the very same raid must not revive a page from the previous one.
    record OfflineAction(Roster roster, UUID actor, int connection, UUID member, UUID ticket, boolean succession) {}

    @Nullable OfflineAction offlineAction(Player actor, UUID target) {
        if (!canLeave(actor) || online.containsKey(target)) return null;
        var roster = snapshot(actor.getUuid());
        var leader = roster.members().getFirst();
        if (!roster.members().contains(target) || (!target.equals(leader) && !actor.getUuid().equals(leader))) return null;
        UUID ticket = absence.apply(actor, target);
        return ticket == null ? null : new OfflineAction(roster, actor.getUuid(), actor.getEntityId(),
                target, ticket, target.equals(leader));
    }

    // A number is a reference to a specific displayed target, never an index into the
    // current party. A command consumes the entire display, including on rejection.
    void rememberNumbers(Player actor, Map<Integer, OfflineAction> actions) {
        if (member(actor.getUuid()) != actor) return;
        if (actions.isEmpty()) displayedNumbers.remove(actor.getUuid());
        else displayedNumbers.put(actor.getUuid(), Map.copyOf(actions));
    }

    String applyOffline(Player actor, OfflineAction action) {
        if (!action.equals(offlineAction(actor, action.member()))) return "小队或连接已变化，请重新确认。";
        if (!action.succession()) {
            leave(action.member());
            return "已移出离线队员，原行动不变。";
        }
        // Reordering changes no membership. In particular it must not call the
        // escort departure hook or mutate the launch's immutable member list.
        var members = new ArrayList<>(action.roster().members());
        members.remove(actor.getUuid());
        members.addFirst(actor.getUuid());
        clearInvitations(action.member());
        assign(members);
        for (UUID id : members) {
            Player mate = member(id);
            if (mate != null && mate != actor && canLeave(mate)) {
                mate.sendMessage("原队长已离线，" + display.apply(actor) + " 接任队长。");
            }
        }
        // The takeover message explicitly shows only the former leader's new number.
        var former = offlineAction(actor, action.member());
        if (former == null || !former.ticket().equals(action.ticket())) return "已接任队长，请重新查看小队。";
        rememberNumbers(actor, Map.of(1, former));
        return "已接任队长。移出原队长可用 /party kick #1。";
    }

    // Only an individual waiting in the lobby is exempt from the normal busy check.
    // The inviter, their entire roster and all escort joins still use locked().
    boolean waitingSolo(Player player) {
        UUID id = player.getUuid();
        return member(id) == player && group(id).size() == 1 && queue.soloTicket(id) >= 0 && lobby.test(player);
    }

    boolean canInvite(Player target) {
        UUID id = target.getUuid();
        return member(id) == target && group(id).size() == 1 && (!busy.test(id) || waitingSolo(target));
    }

    // A valid lobby invitation can accompany the first signup. Neither cancellation
    // nor a later requeue may silently retarget its chat link to another ticket.
    void queued(UUID id) {
        var invite = invites.get(id);
        if (invite == null) return;
        long ticket = queue.soloTicket(id);
        if (ticket < 0 || invite.ticket() >= 0) invites.remove(id);
        else invites.put(id, new Invitation(invite.leader(), invite.generation(), invite.senderEntity(),
                invite.recipientEntity(), invite.expiry(), invite.token(), ticket));
    }

    List<Player> candidates(Player viewer) {
        return online.values().stream().filter(other -> other != viewer && canInvite(other))
                .sorted(Comparator.comparing(display, String.CASE_INSENSITIVE_ORDER).thenComparing(Player::getUuid))
                .toList();
    }

    private @Nullable Invitation liveLink(UUID id, long tick) {
        var invite = invites.get(id);
        if (invite == null) return null;
        var sender = member(invite.leader());
        var recipient = member(id);
        // Do not retain Player objects or let a fresh connection inherit a link for the same UUID.
        if (tick >= invite.expiry() || sender == null || sender.getEntityId() != invite.senderEntity()
                || recipient == null || recipient.getEntityId() != invite.recipientEntity()
                || invite.ticket() != queue.soloTicket(id)) {
            invites.remove(id);
            return null;
        }
        return invite;
    }

    @Nullable Invitation pending(UUID id, long tick) {
        var invite = liveLink(id, tick);
        if (invite != null && !invite.current(parties.get(invite.leader()))) {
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
            if (!canLeave(player)) return "请先离开匹配或行动。";
            leave(self);
            return "你已离开小队。";
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("lead")) {
            var action = offlineAction(player, group.getFirst());
            return action == null ? "仅空闲大厅队员可在队长断线等待重连时接任。" : applyOffline(player, action);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("kick") && args[1].matches("#[12]")) {
            int slot = args[1].charAt(1) - '0';
            var shown = displayedNumbers.remove(self);
            if (!self.equals(group.getFirst())) return "仅大厅队长可按编号移出等待重连的离线队员。";
            var action = shown == null ? null : shown.get(slot);
            if (action == null || action.succession()) return "编号已失效，请用 /party 重新查看小队。";
            return applyOffline(player, action);
        }
        boolean accepting = (args.length == 1 || args.length == 2) && args[0].equalsIgnoreCase("accept");
        if (locked(group) && !(accepting && waitingSolo(player))) return "排队或行动中不能改动小队。";
        if (accepting) {
            // An old message must never accept a replacement invitation, even from the same leader.
            var invite = liveLink(self, tick);
            if (invite == null || args.length == 2 && !invite.token().toString().equals(args[1])) return "没有有效邀请。";
            List<UUID> team = group(invite.leader());
            if (!invite.current(parties.get(invite.leader()))) {
                invites.remove(self);
                return team.size() >= LIMIT ? "现在无法加入该小队。" : "小队已变化，请队长重新邀请。";
            }
            if (group.size() != 1 || team.size() >= LIMIT || locked(team)) return "现在无法加入该小队。";
            if (invite.ticket() >= 0) {
                for (UUID id : team) {
                    Player mate = member(id);
                    if (mate == null || !lobby.test(mate)) return "现在无法加入该小队。";
                }
            }
            var joined = Stream.concat(team.stream(), Stream.of(self)).toList();
            // Last fallible check before changing either membership or the queue. No
            // ordinary group cancellation, notifications or profile edits in between.
            if (invite.ticket() >= 0 && (!waitingSolo(player) || !queue.cancelSolo(self, invite.ticket()))) {
                return "匹配状态已变化，请重新查看。";
            }
            clearInvitations(self);
            assign(joined);
            if (invite.ticket() >= 0) cancelled.accept(player);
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
                if (roster.size() >= LIMIT || !canInvite(target)) return "现在无法邀请该玩家。";
                var invite = new Invitation(self, snapshot(self).invitationGeneration(), player.getEntityId(), target.getEntityId(),
                        tick + INVITE_TICKS, UUID.randomUUID(), queue.soloTicket(id));
                invites.put(id, invite);
                target.sendMessage(Component.text(display.apply(player) + " 邀请你加入小队 ")
                        .append(Component.text("[接受]", NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand(invite.command())))
                        .append(Component.text(" · 60 秒内可输入 /party accept，若独自排队，接受会取消匹配", NamedTextColor.GRAY)));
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
        // A closed connection stays in the online index until the next game tick.
        if (member(client) == null) return "委托人不在线。";
        if (locked(party) || locked(group(guard))) {
            return "请等双方小队回到大厅并取消匹配后再接取。";
        }
        if (party.contains(guard)) return null;
        if (!party.getFirst().equals(client)) return "委托人不是队长，无法加入其小队。";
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
        displayedNumbers.remove(member);
        clearInvitations(member);
        Roster previous = parties.remove(member);
        if (previous != null && previous.members().size() > 1) {
            departed.accept(member);
            assign(previous.members().stream().filter(id -> !id.equals(member)).toList());
        }
    }

    private void assign(List<UUID> members) {
        // Every menu requires the exact roster. Only an uninterrupted solo-to-duo expansion
        // preserves the leader's other invitations, with their original tokens and deadlines.
        var previous = parties.get(members.getFirst());
        long next = ++generation;
        boolean growing = previous != null && previous.members().size() == 1 && members.size() == 2;
        var roster = new Roster(members, next, growing ? previous.invitationGeneration() : next);
        for (UUID id : members) {
            parties.put(id, roster);
            displayedNumbers.remove(id);
            // A solo inviter may also have an incoming invitation from another leader.
            invites.remove(id);
        }
        String notice = "当前小队人数 " + members.size() + "/" + LIMIT;
        // An offline settlement can also change the party during an anonymous raid.
        if (!locked(members)) {
            notice += " · 队长 " + name(members.getFirst());
            if (members.size() > 1) notice += " · 队员 " + String.join("、", members.stream().skip(1).map(this::name).toList());
        }
        for (UUID id : members) {
            Player player = member(id);
            if (player != null) player.sendMessage(notice);
        }
    }
}
