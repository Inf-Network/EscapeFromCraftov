package net.infnetwork.snowball.craftov.minestom;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** One raid owns its terminal history. No players, seats or mutable accounts survive in a result. */
final class RaidTeamStatus {
    private record Result(int squad, String line) {}
    private final Map<UUID, Result> results = new HashMap<>();

    void committed(UUID id, int squad, String name, boolean extracted, boolean missing) {
        String state = extracted ? "已撤离" : missing ? "失踪" : "阵亡";
        results.putIfAbsent(id, new Result(squad, state + " " + name));
    }

    // Put the entire state before the nickname. The packed terminal clips each row at 124 px.
    static String active(String name, boolean downed, int health) {
        return (downed ? "倒地" : "存活 ❤" + health) + " " + name;
    }

    List<String> rows(int squad, List<UUID> members, Function<UUID, String> live) {
        var rows = new ArrayList<String>(members.size());
        for (UUID id : members) {
            // Never resolve a settled member through the online index again, even after requeueing.
            Result result = results.get(id);
            if (result == null) rows.add(live.apply(id));
            else if (result.squad == squad) rows.add(result.line);
        }
        return rows;
    }
}
