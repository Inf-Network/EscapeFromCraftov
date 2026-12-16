package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.hud.NoticeFrame;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.ClientLink.Phase.*;
import static net.infnetwork.snowball.craftov.minestom.ClientLink.PracticeBadge.*;
import static org.junit.jupiter.api.Assertions.*;

final class ClientLinkTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final List<byte[]> notices = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();
    private final Player player = new Player(new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof PluginMessagePacket payload && payload.channel().startsWith("craftov:")) {
                if (payload.channel().equals("craftov:notice")) {
                    notices.add(payload.data());
                    return;
                }
                assertEquals(1, payload.data().length);
                messages.add(payload.channel() + "=" + payload.data()[0]);
            }
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }, new GameProfile(UUID.randomUUID(), "InfHudTest"));

    @Test void releaseOfferNeverGrantsAnActionOutsideAConfirmedSession() {
        var link = new ClientLink();
        link.practice(player, RANGE);
        assertFalse(link.acceptsFocusEnd());
        link.accept(player);
        assertTrue(link.acceptsFocusEnd());
        link.update(player, LOBBY);
        assertFalse(link.acceptsFocusEnd());
        link.update(player, QUEUED);
        assertFalse(link.acceptsFocusEnd());
        link.update(player, ENTRY);
        assertFalse(link.acceptsFocusEnd());
        link.update(player, RAID);
        assertTrue(link.acceptsFocusEnd());
        link.update(player, EXTRACTING);
        assertTrue(link.acceptsFocusEnd());
        link.update(player, LOBBY);
        assertFalse(link.acceptsFocusEnd());
    }

    @Test void lateHelloReceivesTheCurrentBadgeAfterLobbyAndReturnClearsItOnce() {
        var link = new ClientLink();
        link.practice(player, RANGE);
        assertTrue(messages.isEmpty());
        link.accept(player);
        link.accept(player);
        link.practice(player, RANGE);
        assertEquals(List.of("craftov:state=0", "craftov:layout_offer=1", "craftov:focus_offer=1", "craftov:practice=1", "craftov:hud_offer=1"), messages);
        messages.clear();
        link.acknowledge(1, 1);
        link.update(player, LOBBY);
        link.update(player, LOBBY);
        link.practice(player, TRAINING);
        assertFalse(link.drawsHud(player, 100));
        link.update(player, QUEUED);
        link.practice(player, RANGE);
        link.update(player, RAID);
        link.practice(player, TRAINING);
        assertTrue(link.drawsHud(player, 200));
        assertEquals(List.of("craftov:practice=0", "craftov:practice=2", "craftov:practice=0",
                "craftov:state=1", "craftov:state=2"), messages);
    }

    @Test void practiceThatEndedBeforeHelloIsNeverReplayed() {
        var link = new ClientLink();
        link.practice(player, TRAINING);
        link.update(player, LOBBY);
        link.accept(player);
        assertEquals(List.of("craftov:state=0", "craftov:layout_offer=1", "craftov:focus_offer=1", "craftov:hud_offer=1"), messages);
    }

    @Test void compactMenusNeedAnOfferAndOnlyAffectUnspecifiedChoices() {
        var link = new ClientLink();
        link.layoutHint(player, 1);
        assertEquals(TerminalLayout.DIALOG, TerminalLayout.automatic(player));
        link.update(player, ENTRY);
        link.accept(player);
        link.layoutHint(player, 1);
        assertFalse(StashPage.compact(player));
        link.update(player, RAID);
        link.layoutHint(player, 1);
        assertEquals(TerminalLayout.COMPACT, TerminalLayout.automatic(player));
        assertTrue(StashPage.compact(player));
        link.layoutHint(player, 2);
        link.layoutHint(player, -1);
        assertTrue(StashPage.compact(player));
        StashPage.compact(player, false);
        link.layoutHint(player, 0);
        link.layoutHint(player, 1);
        assertEquals(TerminalLayout.COMPACT, TerminalLayout.automatic(player));
        assertFalse(StashPage.compact(player));
        StashPage.autoRows(player);
        assertTrue(StashPage.compact(player));
        link.layoutHint(player, 0);
        assertFalse(TerminalLayout.compact(player, null));
        assertFalse(link.drawsHud(player, 1));
    }

    @Test void requiresSeparateConfirmationAndRenewal() {
        var link = new ClientLink();
        link.acknowledge(1, 0);
        link.update(player, RAID);
        assertFalse(link.drawsHud(player, 1));
        link.accept(player);
        assertFalse(link.drawsHud(player, 2));
        link.acknowledge(2, 3);
        assertFalse(link.drawsHud(player, 4));
        link.acknowledge(1, 5);
        assertTrue(link.drawsHud(player, 64));
        link.update(player, EXTRACTING);
        assertFalse(link.drawsHud(player, 65));
        link.acknowledge(1, 66);
        assertFalse(link.drawsHud(player, 67));
        link.update(player, LOBBY);
        link.update(player, RAID);
        link.acknowledge(1, 67);
        assertTrue(link.drawsHud(player, 67));
        link.acknowledge(0, 68);
        assertFalse(link.drawsHud(player, 69));
    }

    @Test void richerFramesNeedAnExplicitCapabilityOnThisConnection() {
        var link = new ClientLink();
        link.capabilities(2);
        link.accept(player);
        link.capabilities(2);
        link.acknowledge(1, 50);
        assertFalse(link.detailed());
        link.capabilities(2);
        assertTrue(link.detailed());
        link.acknowledge(1, 60);
        assertTrue(link.detailed());
        link.acknowledge(0, 70);
        assertFalse(link.detailed());
        link.acknowledge(1, 80);
        assertFalse(link.detailed());
    }

    @Test void conditionRequiresOrderedConsentAndSurvivesLeaseRenewal() {
        var link = new ClientLink();
        link.acknowledge(1, 0);
        link.capabilities(2);
        link.conditionCapabilities(1);
        assertFalse(link.conditionEnabled());
        link.accept(player);
        link.conditionCapabilities(1);
        link.acknowledge(1, 1);
        link.conditionCapabilities(1);
        link.capabilities(2);
        assertFalse(link.conditionEnabled());
        link.conditionCapabilities(3);
        assertFalse(link.conditionEnabled());
        link.conditionCapabilities(1);
        assertTrue(link.conditionEnabled());
        assertFalse(link.drawsHud(player, 400));
        link.update(player, RAID);
        assertTrue(link.drawsHud(player, 401));
        link.acknowledge(1, 450);
        link.capabilities(2);
        link.update(player, EXTRACTING);
        assertTrue(link.drawsHud(player, 509));
        assertTrue(link.conditionEnabled());
        assertFalse(link.drawsHud(player, 510));
        assertFalse(link.conditionEnabled());
        assertEquals(List.of("craftov:state=0", "craftov:layout_offer=1", "craftov:focus_offer=1",
                "craftov:hud_offer=1", "craftov:state=2", "craftov:state=3", "craftov:hud_offer=0"), messages);
        link.update(player, LOBBY);
        link.update(player, RAID);
        link.acknowledge(1, 520);
        link.capabilities(2);
        assertFalse(link.conditionEnabled());
    }

    @Test void downgradeAndReconnectRequireFreshConditionConsent() {
        var link = new ClientLink();
        link.accept(player);
        link.acknowledge(1, 0);
        link.capabilities(2);
        link.conditionCapabilities(1);
        link.conditionCapabilities(0);
        assertTrue(link.detailed());
        assertFalse(link.conditionEnabled());
        link.conditionCapabilities(1);
        link.capabilities(1);
        assertFalse(link.detailed());
        link.capabilities(2);
        assertFalse(link.conditionEnabled());
        link.conditionCapabilities(1);
        link.acknowledge(0, 5);
        link.acknowledge(1, 6);
        link.capabilities(2);
        assertFalse(link.conditionEnabled());
        link.conditionCapabilities(1);
        assertTrue(link.conditionEnabled());
        var fresh = new ClientLink();
        fresh.accept(player);
        fresh.acknowledge(1, 7);
        fresh.capabilities(2);
        assertFalse(fresh.conditionEnabled());
    }

    @Test void noticeDeliveryRequiresCurrentCapabilityAndFreshStandingV3Frame() throws java.io.IOException {
        var link = new ClientLink();
        var frame = new NoticeFrame("小队", "已重连", 0x7FD1AE, 100);
        java.util.function.LongPredicate send = now -> link.notice(player, frame.sender(), frame.message(),
                frame.color(), frame.ticks(), now);
        link.accept(player);
        link.acknowledge(1, 0);
        link.capabilities(2);
        link.noticeCapabilities(1);
        link.conditionCapabilities(1);
        link.update(player, RAID);
        link.sentHud(false);
        assertFalse(send.test(0));
        link.noticeCapabilities(1);
        assertFalse(send.test(1));
        link.sentHud(false);
        assertTrue(send.test(2));
        assertEquals(frame, NoticeFrame.decode(notices.getFirst()));
        assertFalse(link.notice(player, "n".repeat(33), "消息", 1, 100, 3));
        link.update(player, EXTRACTING);
        assertFalse(send.test(4));
        link.sentHud(false);
        assertTrue(send.test(5));
        link.sentHud(true);
        assertFalse(send.test(6));
        link.sentHud(false);
        link.handCapabilities(1);
        link.noticeCapabilities(0);
        assertTrue(link.drawsHand());
        assertFalse(send.test(7));
        link.noticeCapabilities(1);
        link.sentHud(false);
        assertTrue(send.test(8));
        link.conditionCapabilities(0);
        link.conditionCapabilities(1);
        link.sentHud(false);
        assertFalse(send.test(9));
        link.noticeCapabilities(1);
        link.sentHud(false);
        link.acknowledge(1, 62);
        assertFalse(send.test(63));
        link.update(player, LOBBY);
        assertFalse(send.test(64));
        assertEquals(3, notices.size());
    }

    @Test void nativeHandNeedsTheCurrentV3LeaseAndSurvivesExtractionChanges() {
        var link = new ClientLink();
        link.handCapabilities(1);
        link.accept(player);
        link.acknowledge(1, 0);
        link.capabilities(2);
        link.handCapabilities(1);
        link.conditionCapabilities(1);
        link.update(player, RAID);
        assertFalse(link.drawsHand());
        link.handCapabilities(1);
        assertTrue(link.drawsHand());
        link.acknowledge(1, 40);
        link.update(player, EXTRACTING);
        assertTrue(link.drawsHand());
        link.update(player, RAID);
        assertTrue(link.drawsHand());
        link.acknowledge(1, 100);
        assertFalse(link.drawsHand());
        link.handCapabilities(1);
        assertTrue(link.drawsHand());
        link.conditionCapabilities(0);
        link.conditionCapabilities(1);
        assertFalse(link.drawsHand());
        link.handCapabilities(1);
        link.capabilities(1);
        link.capabilities(2);
        link.conditionCapabilities(1);
        assertFalse(link.drawsHand());
        link.handCapabilities(1);
        assertFalse(link.drawsHud(player, 160));
        assertFalse(link.drawsHand());
        link.update(player, LOBBY);
        link.practice(player, RANGE);
        assertFalse(link.drawsHand());
        link.update(player, RAID);
        link.acknowledge(1, 170);
        link.capabilities(2);
        link.conditionCapabilities(1);
        assertFalse(link.drawsHand());
    }

    @Test void lobbyAndQueueDoNotConsumeTheRaidLease() {
        var link = new ClientLink();
        link.accept(player);
        link.acknowledge(1, 1);
        link.update(player, QUEUED);
        assertFalse(link.drawsHud(player, 1000));
        link.update(player, RAID);
        assertTrue(link.drawsHud(player, 5000));
        link.update(player, LOBBY);
        assertFalse(link.drawsHud(player, 5010));
        link.update(player, RAID);
        assertTrue(link.drawsHud(player, 9000));
        assertFalse(new ClientLink().drawsHud(player, 9000));
    }

    @Test void aConnectionNegotiatingDuringOrAfterEntryCanStartTheHudAtLanding() {
        for (boolean helloDuringEntry : new boolean[]{true, false}) {
            var link = new ClientLink();
            link.update(player, ENTRY);
            if (helloDuringEntry) link.accept(player);
            assertFalse(link.drawsHud(player, 150));
            link.update(player, RAID);
            if (!helloDuringEntry) link.accept(player);
            link.acknowledge(1, 160);
            link.capabilities(2);
            assertTrue(link.drawsHud(player, 180));
            assertTrue(link.detailed());
        }
    }
}
