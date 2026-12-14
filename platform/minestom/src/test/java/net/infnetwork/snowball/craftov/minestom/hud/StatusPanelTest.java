package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.DisplayScoreboardPacket;
import net.minestom.server.network.packet.server.play.ResetScorePacket;
import net.minestom.server.network.packet.server.play.ScoreboardObjectivePacket;
import net.minestom.server.network.packet.server.play.UpdateScorePacket;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class StatusPanelTest {
    @Test void rendersVisibleRowsOnlyWhenChanged() {
        var panel = new StatusPanel();
        var sent = new ArrayList<ServerPacket>();
        var healthy = new RaidHud.Status(100, 100, 0, "掠步", 0);
        var party = List.of(new RaidHud.Mate("A", Pos.ZERO, 60, false), new RaidHud.Mate("B", null));
        panel.update(sent::add, healthy, party, false);
        assertEquals(8, sent.size());
        assertInstanceOf(ScoreboardObjectivePacket.class, sent.getFirst());
        assertInstanceOf(DisplayScoreboardPacket.class, sent.getLast());
        for (var row : sent.subList(1, 7)) {
            var line = assertInstanceOf(UpdateScorePacket.class, row);
            // The client hides these holders even though they arrive on the wire.
            assertFalse(line.entityName().startsWith("#"));
            assertEquals(StatusPanel.ID, line.objectiveName());
            assertNull(line.displayName().font());
        }
        sent.clear();
        panel.update(sent::add, healthy, List.of(new RaidHud.Mate("A", Pos.ZERO.add(3, 2, 1), 60, false), party.getLast()), false);
        assertTrue(sent.isEmpty());
        panel.update(sent::add, new RaidHud.Status(100, 100, 0, "掠步", 39), party, false);
        assertEquals(1, sent.size());
        assertTrue(sent.getFirst().toString().contains("39 秒"));
        sent.clear();
        panel.update(sent::add, healthy, List.of(new RaidHud.Mate("A", Pos.ZERO, 0, true)), true);
        assertTrue(sent.stream().anyMatch(p -> p instanceof ResetScorePacket));
        assertTrue(sent.toString().contains("倒地"));
        assertTrue(sent.toString().contains("craftov:text"));
        sent.clear();
        panel.update(sent::add, new RaidHud.Status(20, 0, HudFrame.HEAVY | HudFrame.TIRED, "", 0), List.of(), true);
        assertTrue(sent.toString().contains("超载"));
        assertTrue(sent.toString().contains("力竭"));
        panel.close(sent::add);
        var close = assertInstanceOf(ScoreboardObjectivePacket.class, sent.getLast());
        assertEquals(1, close.mode());
        assertEquals(StatusPanel.ID, close.objectiveName());
    }
}
