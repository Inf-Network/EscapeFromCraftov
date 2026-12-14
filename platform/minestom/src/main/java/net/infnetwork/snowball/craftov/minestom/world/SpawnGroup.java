package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.coordinate.Pos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.random.RandomGenerator;

/** One authored squad location. Keep point order even when groups are interleaved in YAML. */
public record SpawnGroup(int id, List<Pos> points) {
    public SpawnGroup {
        points = List.copyOf(points);
        if (points.isEmpty()) throw new IllegalArgumentException("Empty spawn group " + id);
    }

    public Pos member(int index) {
        if (index < 0) throw new IllegalArgumentException("Negative spawn index");
        // Paper cycles only within the assigned group on maps with fewer points than members.
        return points.get(index % points.size());
    }

    static List<SpawnGroup> deal(List<SpawnGroup> groups, int squads, RandomGenerator random) {
        if (squads < 1 || squads > groups.size()) throw new IllegalArgumentException("Invalid squad count " + squads);
        var deck = new ArrayList<>(groups);
        Collections.shuffle(deck, random);
        return List.copyOf(deck.subList(0, squads));
    }
}
