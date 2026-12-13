package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.profile.Profile;

import java.time.LocalDateTime;
import java.util.List;

/** Price and ranking fixtures must not draw a random contract reward during settlement. */
final class TestContracts {
    private TestContracts() {}

    static void prepare(Profile p) {
        p.taskDay = LocalDateTime.now().minusHours(4).toLocalDate().toEpochDay();
        p.tasks.clear();
        for (String kind : List.of("SEARCH", "AI_KILL", "PLAYER_KILL")) {
            var task = new Profile.TaskState();
            task.kind = kind;
            task.target = 10;
            p.tasks.add(task);
        }
    }
}
