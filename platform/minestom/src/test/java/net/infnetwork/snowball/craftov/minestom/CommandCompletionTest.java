package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.CommandCompletion.Member;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CommandCompletionTest {
    private final Member leader = member("Owner", "队长", true, false);
    private final Member mate = member("Mate", "雪原", true, false);
    private final List<UUID> roster = List.of(leader.id(), mate.id());

    private static Member member(String user, String display, boolean available, boolean solo) {
        return new Member(UUID.randomUUID(), user, display, available, solo);
    }

    @Test void onlyVisibleUnambiguousDisplayNamesReachTheRightAction() {
        var people = List.of(leader, mate, member("Busy", "忙碌", false, true),
                member("Rival", "另一队", true, false), member("Solo", "夜雨", true, true),
                member("Alpha", "Alpha", true, true));
        assertEquals(List.of("Alpha", "夜雨"), CommandCompletion.targets(roster, people, false));
        assertEquals(List.of("雪原"), CommandCompletion.targets(roster, people, true));
    }

    @Test void duplicateNicknamesOrAnOverlappingAccountNameNeverResolveToAChoice() {
        var people = List.of(leader, mate, member("One", "Skye", true, true), member("Two", "SKYE", true, true),
                member("Three", "owner", true, true), member("Four", "雪原", false, false));
        assertTrue(CommandCompletion.targets(roster, people, false).isEmpty());
        assertTrue(CommandCompletion.targets(roster, people, true).isEmpty());
    }

    @Test void missingOrUnavailableTeammateLocksBothEdits() {
        var visitor = member("Solo", "访客", true, true);
        var away = new Member(mate.id(), mate.username(), mate.display(), false, false);
        for (var people : List.of(List.of(leader, visitor), List.of(leader, away, visitor))) {
            assertTrue(CommandCompletion.targets(roster, people, false).isEmpty());
            assertTrue(CommandCompletion.targets(roster, people, true).isEmpty());
        }
    }
}
