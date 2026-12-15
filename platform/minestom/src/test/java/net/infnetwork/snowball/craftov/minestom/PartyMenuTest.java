package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.minestom.server.MinecraftServer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class PartyMenuTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Visitor extends Player {
        final List<Component> messages = new ArrayList<>();

        Visitor(UUID id, String name) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(id, name));
        }

        @Override public void sendMessage(Component line) { messages.add(line); }
    }

    private final Map<UUID, Player> online = new HashMap<>();
    private final Map<Player, String> aliases = new HashMap<>();
    private final Set<UUID> busy = new HashSet<>();
    private final Set<Player> practicing = new HashSet<>();
    private final Set<Player> leavingLobby = new HashSet<>();
    private final Map<UUID, UUID> absences = new HashMap<>();
    private final List<UUID> departures = new ArrayList<>();
    private final MatchQueue queue = new MatchQueue(4, 5);
    private final List<Player> cancelled = new ArrayList<>();
    private final Parties parties = new Parties(online, id -> busy.contains(id) || queue.queued(id), practicing::contains,
            p -> aliases.getOrDefault(p, p.getUsername()), departures::add, (actor, member) -> absences.get(member),
            queue, p -> !busy.contains(p.getUuid()) && !leavingLobby.contains(p), cancelled::add);
    private final Visitor a = add("Alice"), b = add("Bob"), c = add("Carol");
    private long tick;
    private TerminalDialog page;

    private Visitor add(String name) {
        Visitor p = new Visitor(UUID.randomUUID(), name);
        online.put(p.getUuid(), p);
        return p;
    }

    private String command(Visitor actor, String args) {
        return parties.command(actor, args.split(" "), tick);
    }

    private String invite(Visitor leader, Visitor target) {
        assertEquals("已发出邀请。", command(leader, "invite " + target.getUsername()));
        var invitation = parties.pending(target.getUuid(), tick);
        assertNotNull(invitation);
        var link = target.messages.getLast().children().stream().map(Component::clickEvent)
                .filter(java.util.Objects::nonNull).findFirst().orElseThrow();
        assertEquals(ClickEvent.Action.RUN_COMMAND, link.action());
        assertEquals(invitation.command(), ((ClickEvent.Payload.Text) link.payload()).value());
        return invitation.command().substring("/cv party ".length());
    }

    private void open(Visitor viewer) {
        new PartyMenu(viewer, parties, () -> tick, dialog -> page = dialog).open(0);
    }

    private Dialog.MultiAction dialog() {
        return (Dialog.MultiAction) page.build("返回终端", () -> {});
    }

    private static String text(Component label) { return ((TextComponent) label).content(); }

    private List<String> labels() {
        return dialog().actions().stream().map(b -> text(b.label())).toList();
    }

    private Runnable action(String label) {
        var button = dialog().actions().stream().filter(b -> text(b.label()).equals(label)).findFirst().orElseThrow();
        var command = ((DialogAction.RunCommand) button.action()).command();
        return java.util.Objects.requireNonNull(page.action(command.substring("/cv ui ".length())));
    }

    private static final MatchQueue.Pool POOL = new MatchQueue.Pool("rustport", "SECRET");

    private long signup(Visitor player) {
        UUID member = player.getUuid();
        assertTrue(queue.enqueue(POOL, new MatchQueue.Squad(List.of(member), true, true), tick));
        parties.queued(member);
        return queue.soloTicket(member);
    }

    @Test void onlyTheWaitingRecipientCanJoinAndAnOldClickCannotConsumeAReplacement() {
        long ticket = signup(b);
        assertTrue(parties.candidates(a).contains(b));
        var first = invite(a, b);
        open(b);
        assertEquals(List.of("接受邀请", "刷新"), labels());
        var stale = action("接受邀请");
        String second = invite(c, b);
        stale.run();
        assertEquals("没有有效邀请。", command(b, first));
        assertEquals(ticket, queue.soloTicket(b.getUuid()));
        assertTrue(cancelled.isEmpty());
        var accept = action("接受邀请");
        accept.run();
        accept.run();
        assertEquals("没有有效邀请。", command(b, second));
        assertEquals(List.of(c.getUuid(), b.getUuid()), parties.group(b.getUuid()));
        assertEquals(List.of(b), cancelled);
        assertEquals(0, queue.queuedCount(POOL));
    }

    @Test void anEarlierInviteKeepsItsExpiryAndCannotFollowAnotherSignup() {
        var link = invite(a, b);
        tick = 1199;
        long ticket = signup(b);
        assertEquals(1200, parties.pending(b.getUuid(), tick).expiry());
        tick = 1200;
        assertEquals("没有有效邀请。", command(b, link));
        assertEquals(ticket, queue.soloTicket(b.getUuid()));
        link = invite(a, b);
        assertTrue(queue.cancel(b.getUuid()));
        long fresh = signup(b);
        assertNotEquals(ticket, fresh);
        assertEquals("没有有效邀请。", command(b, link));
        assertEquals(fresh, queue.soloTicket(b.getUuid()));
        assertTrue(cancelled.isEmpty());
        assertTrue(queue.poll(1299, ignored -> 4).isEmpty());
        assertEquals(List.of(b.getUuid()), queue.poll(1300, ignored -> 4).getFirst().squads().getFirst().members());
    }

    @Test void aQueuedSenderOrUnavailableSeatCannotWithdrawTheRecipient() {
        var link = invite(a, b);
        long recipient = signup(b);
        long sender = signup(a);
        assertTrue(command(b, link).contains("无法加入"));
        assertEquals(sender, queue.soloTicket(a.getUuid()));
        assertEquals(recipient, queue.soloTicket(b.getUuid()));
        assertTrue(queue.cancel(a.getUuid()));
        busy.add(b.getUuid());
        assertTrue(command(b, "accept").contains("不能改动"));
        assertEquals(recipient, queue.soloTicket(b.getUuid()));
        assertTrue(cancelled.isEmpty());
        busy.clear();
        assertEquals("已加入小队。", command(b, link));
        assertEquals(List.of(b), cancelled);
    }

    @Test void pendingSignupSurvivesTheLastSeatBecomingUnavailableDuringTransfer() {
        String link = invite(a, b);
        long ticket = signup(b);
        assertEquals("已加入小队。", command(c, invite(a, c)));
        leavingLobby.add(c);
        assertTrue(command(b, link).contains("无法加入"));
        assertEquals(ticket, queue.soloTicket(b.getUuid()));
        assertEquals(List.of(a.getUuid(), c.getUuid()), parties.group(a.getUuid()));
        assertTrue(cancelled.isEmpty());
        leavingLobby.clear();
        assertEquals("已加入小队。", command(b, link));
        assertEquals(List.of(a.getUuid(), c.getUuid(), b.getUuid()), parties.group(a.getUuid()));
        assertEquals(List.of(b), cancelled);
    }

    @Test void competingWaitingSolosLeaveTheLoserInTheOriginalPool() {
        var d = add("Dee");
        command(b, invite(a, b));
        signup(c);
        long last = signup(d);
        String left = invite(a, c), right = invite(a, d);
        assertEquals("已加入小队。", command(c, left));
        assertTrue(command(d, right).contains("无法加入"));
        assertEquals(last, queue.soloTicket(d.getUuid()));
        assertEquals(List.of(c), cancelled);
        assertEquals(List.of(d.getUuid()), parties.group(d.getUuid()));
        assertEquals(1, queue.queuedCount(POOL));
    }

    @Test void onlyAnIndividualWaitingSignupCanUseTheException() {
        var link = invite(a, b);
        var duo = new MatchQueue.Squad(List.of(b.getUuid(), c.getUuid()), false);
        assertTrue(queue.enqueue(POOL, duo, 0));
        assertFalse(parties.candidates(a).contains(b));
        assertTrue(command(b, link).contains("不能改动"));
        assertEquals(2, queue.queuedCount(POOL));
        assertTrue(queue.cancel(c.getUuid()));
        signup(b);
        open(b);
        var old = action("接受邀请");
        var launch = queue.poll(100, ignored -> 4).getFirst();
        old.run();
        assertEquals(List.of(b.getUuid()), launch.squads().getFirst().members());
        assertEquals(List.of(b.getUuid()), parties.group(b.getUuid()));
        assertTrue(cancelled.isEmpty());
    }

    @Test void escortCannotUseTheOrdinaryInvitationException() {
        long before = signup(b);
        assertNotNull(parties.escort(a.getUuid(), b.getUuid()));
        assertNotNull(parties.escort(b.getUuid(), a.getUuid()));
        assertEquals(before, queue.soloTicket(b.getUuid()));
        assertTrue(departures.isEmpty() && cancelled.isEmpty());
    }

    @Test void chatAndMenuExpireAtExactlyTheOriginalTickWithoutRefreshExtension() {
        String link = invite(a, b);
        tick = 1199;
        open(b);
        action("刷新").run();
        assertEquals(1200, parties.pending(b.getUuid(), tick).expiry());
        Runnable accept = action("接受邀请");
        tick++;
        accept.run();
        assertEquals(List.of(b.getUuid()), parties.group(b.getUuid()));
        assertFalse(labels().contains("接受邀请"));
        assertEquals("没有有效邀请。", command(b, link));
        invite(a, b);
        tick += 1199;
        assertEquals("已加入小队。", command(b, "accept"));
    }

    @Test void staleAndForeignAcceptsDoNotConsumeTheReplacement() {
        String first = invite(a, b);
        open(b);
        var oldButton = action("接受邀请");
        String second = invite(c, b);
        assertEquals("没有有效邀请。", command(a, second));
        assertEquals("没有有效邀请。", command(b, first));
        oldButton.run();
        assertEquals(List.of(b.getUuid()), parties.group(b.getUuid()));
        String latest = invite(c, b);
        assertNotEquals(second, latest);
        assertEquals("没有有效邀请。", command(b, second));
        assertEquals("已加入小队。", command(b, latest));
        assertEquals("没有有效邀请。", command(b, latest));
        assertEquals(List.of(c.getUuid(), b.getUuid()), parties.group(b.getUuid()));
    }

    @Test void leaderOnlyActionsAndRosterChangesAreCheckedAgain() {
        command(b, invite(a, b));
        open(b);
        assertEquals(List.of("离开小队", "刷新"), labels());
        assertTrue(command(b, "kick Alice").contains("只有队长"));
        open(a);
        var oldKick = action("移除队员 1");
        command(c, invite(a, c));
        oldKick.run();
        assertEquals(3, parties.group(a.getUuid()).size());
        assertTrue(departures.isEmpty());
        assertFalse(labels().stream().anyMatch(label -> label.startsWith("邀请")));
        action("离开小队").run();
        assertEquals(List.of(b.getUuid(), c.getUuid()), parties.group(c.getUuid()));
        open(b);
        action("移除队员 1").run();
        assertEquals(List.of(a.getUuid(), c.getUuid()), departures);
        assertEquals(List.of(b.getUuid()), parties.group(b.getUuid()));
        assertEquals(List.of(c.getUuid()), parties.group(c.getUuid()));
    }

    @Test void busyAndPrivatePlayersAreHiddenAndCannotChangeASignedRoster() {
        open(a);
        var stale = action("邀请 1");
        practicing.add(b);
        busy.add(c.getUuid());
        stale.run();
        assertNull(parties.pending(b.getUuid(), tick));
        assertEquals(List.of("刷新"), labels());
        practicing.clear();
        busy.clear();
        command(b, invite(a, b));
        var other = invite(a, c);
        open(a);
        var kick = action("移除队员 1");
        busy.add(b.getUuid());
        kick.run();
        assertEquals(List.of("离开小队", "刷新"), labels());
        var oldLeave = action("离开小队");
        busy.add(a.getUuid());
        oldLeave.run();
        assertEquals(List.of("刷新"), labels());
        assertTrue(command(a, "leave").contains("匹配"));
        assertTrue(command(c, other).contains("无法加入"));
        assertEquals(List.of(a.getUuid(), b.getUuid()), parties.group(a.getUuid()));
        assertTrue(departures.isEmpty());
    }

    @Test void aReturnedMemberCanLeaveWithoutEditingTheSignedRoster() {
        command(b, invite(a, b));
        command(c, invite(a, c));
        var signed = parties.snapshot(a.getUuid());
        busy.add(a.getUuid());
        busy.add(c.getUuid());
        open(b);
        assertEquals(List.of("离开小队", "刷新"), labels());
        var exit = action("离开小队");
        exit.run();
        exit.run();
        assertEquals(List.of(b.getUuid()), departures);
        assertEquals(List.of(b.getUuid()), parties.group(b.getUuid()));
        assertEquals(List.of(a.getUuid(), c.getUuid()), parties.group(c.getUuid()));
        assertEquals(List.of(a.getUuid(), b.getUuid(), c.getUuid()), signed.members());
        assertTrue(command(c, "leave").contains("匹配"));
    }

    @Test void aReturnedLeaderCanOnlyLeaveWhileATeammateIsDisconnected() {
        command(b, invite(a, b));
        command(c, invite(a, c));
        online.remove(c.getUuid());
        busy.add(c.getUuid());
        open(a);
        assertEquals(List.of("离开小队", "刷新"), labels());
        assertTrue(command(a, "kick Bob").contains("不能改动"));
        assertEquals("你已离开小队。", command(a, "leave"));
        assertEquals(List.of(b.getUuid(), c.getUuid()), parties.group(b.getUuid()));
        assertEquals(List.of(a.getUuid()), departures);
        assertFalse(parties.canLeave(c));
    }

    private void disconnect(Visitor actor) {
        online.remove(actor.getUuid());
        busy.add(actor.getUuid());
        absences.put(actor.getUuid(), UUID.randomUUID());
    }

    @Test void theFirstSuccessorRetainsTheLeaderUntilAnExplicitRemoval() {
        command(b, invite(a, b));
        command(c, invite(a, c));
        var signed = parties.snapshot(a.getUuid());
        disconnect(a);
        open(b);
        Runnable stale = action("接任队长");
        open(c);
        var lead = action("接任队长");
        lead.run();
        lead.run();
        stale.run();
        assertEquals(List.of(c.getUuid(), a.getUuid(), b.getUuid()), parties.group(b.getUuid()));
        assertTrue(departures.isEmpty());
        assertFalse(command(b, "lead").contains("已接任"));
        assertFalse(command(b, "kick #1").contains("已移出"));
        assertTrue(command(c, "kick Bob").contains("不能改动"));
        open(c);
        Runnable kick = action("移出离线 1");
        kick.run();
        kick.run();
        assertEquals(List.of(a.getUuid()), departures);
        assertEquals(List.of(c.getUuid(), b.getUuid()), parties.group(c.getUuid()));
        assertEquals(List.of(a.getUuid()), parties.group(a.getUuid()));
        assertEquals(List.of(a.getUuid(), b.getUuid(), c.getUuid()), signed.members());
    }

    @Test void anOldPageCannotActOnASecondAbsenceOrAReplacementConnection() {
        command(b, invite(a, b));
        disconnect(a);
        open(b);
        Runnable old = action("接任队长");
        online.put(a.getUuid(), a);
        old.run();
        assertEquals(a.getUuid(), parties.group(b.getUuid()).getFirst());
        disconnect(a);
        old.run();
        assertEquals(a.getUuid(), parties.group(b.getUuid()).getFirst());
        assertTrue(command(b, "lead").contains("已接任"));
        open(b);
        var remove = action("移出离线 1");
        absences.clear(); // Timeout, settlement, or a login in progress.
        remove.run();
        assertFalse(command(b, "kick #1").contains("已移出"));
        disconnect(a);
        remove.run();
        assertTrue(departures.isEmpty());
        assertFalse(command(b, "kick #1").contains("已移出"));
        open(b);
        assertTrue(command(b, "kick #1").contains("已移出"));
    }

    private void doubleAbsence() {
        command(b, invite(a, b));
        command(c, invite(a, c));
        disconnect(a);
        disconnect(c);
        assertTrue(command(b, "lead").contains("已接任"));
        assertEquals(List.of(b.getUuid(), a.getUuid(), c.getUuid()), parties.group(b.getUuid()));
    }

    @Test void repeatingTheNumberCannotRemoveTheNextOfflineMember() {
        doubleAbsence();
        assertTrue(command(b, "kick #1").contains("已移出"));
        assertFalse(command(b, "kick #1").contains("已移出"));
        assertEquals(List.of(b.getUuid(), c.getUuid()), parties.group(b.getUuid()));
        assertEquals(List.of(a.getUuid()), departures);
        open(b);
        assertTrue(command(b, "kick #1").contains("已移出"));
        assertEquals(List.of(a.getUuid(), c.getUuid()), departures);
    }

    @Test void withdrawalByButtonDoesNotArmTheSameNumberForTheNextMember() {
        doubleAbsence();
        open(b);
        action("移出离线 1").run();
        assertFalse(command(b, "kick #1").contains("已移出"));
        assertEquals(List.of(a.getUuid()), departures);
        action("刷新").run();
        assertTrue(command(b, "kick #1").contains("已移出"));
    }

    @Test void aNaturalSettlementCannotRetargetAPreviouslyDisplayedNumber() {
        doubleAbsence();
        open(b);
        parties.leave(a.getUuid()); // Game.settled releases an offline member.
        assertFalse(command(b, "kick #1").contains("已移出"));
        assertEquals(List.of(b.getUuid(), c.getUuid()), parties.group(b.getUuid()));
        action("刷新").run();
        assertTrue(command(b, "kick #1").contains("已移出"));
    }

    @Test void numbersRequireTheViewingConnectionAndTheCurrentAbsence() {
        doubleAbsence();
        open(b);
        var replacement = new Visitor(b.getUuid(), b.getUsername());
        online.put(b.getUuid(), replacement);
        assertFalse(command(replacement, "kick #2").contains("已移出"));
        open(replacement);
        online.put(c.getUuid(), c);
        disconnect(c);
        assertFalse(command(replacement, "kick #2").contains("已移出"));
        assertTrue(departures.isEmpty());
        open(replacement);
        assertTrue(command(replacement, "kick #2").contains("已移出"));
        assertEquals(List.of(c.getUuid()), departures);
        assertFalse(command(replacement, "kick #1").contains("已移出"));
    }

    @Test void takeoverIsLobbyOnlyAndNeverTransfersTheOldLeadersInvitation() {
        command(b, invite(a, b));
        String old = invite(a, c);
        assertFalse(command(b, "lead").contains("已接任"));
        practicing.add(a);
        assertFalse(command(b, "lead").contains("已接任"));
        practicing.clear();
        disconnect(a);
        open(b);
        var lead = action("接任队长");
        busy.add(b.getUuid());
        lead.run();
        assertFalse(command(b, "lead").contains("已接任"));
        busy.clear();
        assertTrue(command(b, "lead").contains("已接任"));
        assertNull(parties.pending(c.getUuid(), tick));
        assertTrue(command(b, "kick #1").contains("已移出"));
        var fresh = invite(b, c);
        assertTrue(command(c, old).contains("没有有效邀请"));
        assertEquals("已加入小队。", command(c, fresh));
    }

    @Test void inviteButtonDoesNotResolveTheNameAgainAfterReconnect() {
        open(a);
        var send = action("邀请 1");
        var replacement = new Visitor(b.getUuid(), b.getUsername());
        online.put(b.getUuid(), replacement);
        send.run();
        assertTrue(replacement.messages.isEmpty());
        assertNull(parties.pending(b.getUuid(), tick));
        action("邀请 1").run();
        assertNotNull(parties.pending(b.getUuid(), tick));
        parties.leave(a.getUuid());
        assertNull(parties.pending(b.getUuid(), tick));
    }

    @Test void lastSeatIsExclusiveEvenWithTwoValidInvites() {
        command(b, invite(a, b));
        var fourth = add("David");
        var carol = invite(a, c);
        var david = invite(a, fourth);
        assertEquals("已加入小队。", command(c, carol));
        assertEquals("现在无法加入该小队。", command(fourth, david));
        assertEquals(3, parties.group(a.getUuid()).size());
        assertEquals(List.of(fourth.getUuid()), parties.group(fourth.getUuid()));
    }

    @Test void invitationsDoNotSurvivePrivateSessionsOrAChangeOfLeader() {
        String outgoing = invite(a, b);
        String incoming = invite(c, a);
        parties.clearInvitations(a.getUuid());
        assertEquals("没有有效邀请。", command(b, outgoing));
        assertEquals("没有有效邀请。", command(a, incoming));
        String old = invite(a, b);
        assertEquals("已加入小队。", command(a, invite(c, a)));
        command(a, "leave");
        assertEquals("没有有效邀请。", command(b, old));
        assertEquals(List.of(b.getUuid()), parties.group(b.getUuid()));
    }

    @Test void staleInviteCannotJoinARebuiltDuoOrConsumeItsNewInvitation() {
        assertEquals("已加入小队。", command(b, invite(a, b)));
        String stale = invite(a, c);
        open(c);
        var oldAccept = action("接受邀请");
        command(b, "leave");
        assertEquals("已加入小队。", command(b, invite(a, b)));
        command(c, stale);
        assertEquals(List.of(c.getUuid()), parties.group(c.getUuid()));
        assertNull(parties.pending(c.getUuid(), tick));
        String current = invite(a, c);
        oldAccept.run();
        assertEquals(List.of(c.getUuid()), parties.group(c.getUuid()));
        assertEquals("已加入小队。", command(c, current));
    }

    @Test void theSecondInviteSurvivesGrowthWithoutExtendingItsDeadlineOrReusingTheMenuRoster() {
        String first = invite(a, b);
        String second = invite(a, c);
        var solo = parties.snapshot(a.getUuid());
        open(c);
        var accept = action("接受邀请");
        tick = 1199;
        assertEquals("已加入小队。", command(b, first));
        assertNotEquals(solo, parties.snapshot(a.getUuid()));
        var remaining = parties.pending(c.getUuid(), tick);
        assertNotNull(remaining);
        assertEquals(1200, remaining.expiry());
        assertEquals("/cv party " + second, remaining.command());
        accept.run();
        assertEquals(List.of(a.getUuid(), b.getUuid(), c.getUuid()), parties.group(a.getUuid()));
    }

    @Test void aSoloInviteCannotFollowALeaverIntoAnotherDuo() {
        String original = invite(a, b);
        command(c, invite(a, c));
        command(c, "leave");
        command(c, invite(a, c));
        command(b, original);
        assertEquals(List.of(b.getUuid()), parties.group(b.getUuid()));
        assertNull(parties.pending(b.getUuid(), tick));
    }

    @Test void anUnavailableContractPartyCannotDetachAGuardFromTheirTeam() {
        command(c, invite(b, c));
        var before = parties.snapshot(c.getUuid());
        for (var unavailable : List.of(a, b, c)) {
            practicing.add(unavailable);
            assertNotNull(parties.escort(a.getUuid(), c.getUuid()));
            assertSame(before, parties.snapshot(c.getUuid()));
            assertTrue(departures.isEmpty());
            practicing.clear();
        }
        a.getPlayerConnection().disconnect();
        assertSame(a, online.get(a.getUuid()));
        assertFalse(a.isOnline());
        assertEquals("委托人不在线。", parties.escort(a.getUuid(), c.getUuid()));
        assertSame(before, parties.snapshot(c.getUuid()));
        assertTrue(departures.isEmpty());
    }

    @Test void aClientMustLeadToAddAGuardButCanKeepAnExistingTeammate() {
        var d = add("David");
        command(a, invite(b, a));
        command(c, invite(d, c));
        assertTrue(parties.escort(a.getUuid(), c.getUuid()).contains("委托人不是队长"));
        assertEquals(List.of(b.getUuid(), a.getUuid()), parties.group(a.getUuid()));
        assertEquals(List.of(d.getUuid(), c.getUuid()), parties.group(c.getUuid()));
        assertTrue(departures.isEmpty());
        assertNull(parties.escort(a.getUuid(), b.getUuid()));
        assertNull(parties.escort(b.getUuid(), c.getUuid()));
        assertEquals(List.of(c.getUuid()), departures);
        assertEquals(List.of(b.getUuid(), a.getUuid(), c.getUuid()), parties.group(a.getUuid()));
    }

    @Test void aLostLastSeatNeverReopensForAnOldLinkOrBareAccept() {
        command(b, invite(a, b));
        var fourth = add("David");
        var fifth = add("Eve");
        String lost = invite(a, fourth);
        invite(a, fifth);
        assertEquals("已加入小队。", command(c, invite(a, c)));
        assertEquals("现在无法加入该小队。", command(fourth, lost));
        command(c, "leave");
        command(fourth, lost);
        command(fifth, "accept");
        assertEquals(List.of(a.getUuid(), b.getUuid()), parties.group(a.getUuid()));
        assertNull(parties.pending(fourth.getUuid(), tick));
        assertNull(parties.pending(fifth.getUuid(), tick));
    }

    @Test void receivingAJoinAlsoRetiresTheLeadersIncomingInvite() {
        String incoming = invite(c, a);
        assertEquals("已加入小队。", command(b, invite(a, b)));
        assertEquals("你已离开小队。", command(b, "leave"));
        assertEquals("没有有效邀请。", command(a, incoming));
        assertEquals(List.of(a.getUuid()), parties.group(a.getUuid()));
        assertEquals("已加入小队。", command(a, invite(c, a)));
    }

    @Test void membershipNoticesUseDisplayNamesAndSkipBusyRosters() {
        aliases.put(a, "甲");
        aliases.put(b, "乙");
        command(b, invite(a, b));
        assertEquals("当前小队人数 2/3 · 队长 甲 · 队员 乙", text(b.messages.getLast()));
        assertTrue(c.messages.isEmpty());
        busy.add(b.getUuid());
        parties.leave(a.getUuid());
        assertEquals("当前小队人数 1/3", text(b.messages.getLast()));
    }

    @Test void aSoloMenuCannotInviteAfterAnInterveningParty() {
        open(a);
        var send = action("邀请 1");
        command(c, invite(a, c));
        command(c, "leave");
        send.run();
        assertNull(parties.pending(b.getUuid(), tick));
        action("邀请 1").run();
        assertNotNull(parties.pending(b.getUuid(), tick));
    }

    @Test void aNewConnectionOnEitherEndNeedsANewInvitation() {
        String first = invite(a, b);
        var newB = new Visitor(b.getUuid(), b.getUsername());
        online.put(b.getUuid(), newB);
        assertEquals("没有有效邀请。", command(newB, first));
        String second = invite(a, newB);
        var newA = new Visitor(a.getUuid(), a.getUsername());
        online.put(a.getUuid(), newA);
        assertEquals("没有有效邀请。", command(newB, second));
        assertEquals("已加入小队。", command(newB, invite(newA, newB)));
    }

    @Test void fullNamesStayInWrappingRowsAndBothPagesFit320Pixels() {
        for (int i = 0; i < 7; i++) add("LongCandidate" + i);
        aliases.put(b, "本地显示名称特别长的玩家");
        aliases.put(c, aliases.get(b));
        assertTrue(command(a, "invite " + aliases.get(b)).contains("名称明确"));
        open(a);
        assertEquals(6, labels().stream().filter(name -> name.startsWith("邀请")).count());
        for (int i = 0; i < 2; i++) {
            if (i == 1) action("下一页").run();
            var dialog = dialog();
            assertTrue(dialog.columns() * 92 + (dialog.columns() - 1) * 10 <= 320 - 20);
            for (var button : dialog.actions()) {
                assertEquals(92, button.width());
                assertTrue(text(button.label()).length() * 10 <= button.width() - 8);
            }
            for (var row : dialog.metadata().body()) assertTrue(((DialogBody.PlainMessage) row).width() <= 300);
        }
        assertFalse(labels().contains("下一页"));
        action("邀请 2").run();
        var selected = b.getUuid().compareTo(c.getUuid()) < 0 ? b : c;
        assertNotNull(parties.pending(selected.getUuid(), tick));
        action("上一页").run();
        assertFalse(labels().contains("上一页"));
    }
}
