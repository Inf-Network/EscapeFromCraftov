package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.ClientLink.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

final class ClientLinkTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final Player player = new Player(new PlayerConnection() {
        @Override public void sendPacket(SendablePacket packet) {}
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }, new GameProfile(UUID.randomUUID(), "InfHudTest"));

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
