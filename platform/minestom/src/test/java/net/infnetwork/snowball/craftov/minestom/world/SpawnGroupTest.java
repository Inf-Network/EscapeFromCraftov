package net.infnetwork.snowball.craftov.minestom.world;

import net.infnetwork.snowball.craftov.core.match.MatchQueue;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class SpawnGroupTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static void map(Path root, String last) throws IOException {
        Files.createDirectories(root.resolve("templates"));
        Files.createDirectories(root.resolve("maps"));
        Files.writeString(root.resolve("maps/route.yml"), """
                id: route
                template: craftov_tpl_proving
                bounds: {min-x: 0, max-x: 119, min-z: 0, max-z: 103}
                spawns:
                - {group: 9, x: 13.5, y: 65, z: 95.5, yaw: 180}
                - {group: 31, x: 43.5, y: 65, z: 95.5}
                - %s
                extracts: [{type: ALWAYS, x: 13.5, y: 65, z: 95.5}]
                """.formatted(last));
    }

    @Test void interleavedPointsStayInOrderAndOnlyMembersCycle(@TempDir Path root) throws IOException {
        map(root, "{group: 9, x: 17.5, y: 65, z: 95.5, yaw: -75}");
        var groups = RaidMap.load(root).get("route").groups();
        assertEquals(List.of(9, 31), groups.stream().map(SpawnGroup::id).toList());
        assertEquals(new Pos(13.5, 65, 95.5, 180, 0), groups.getFirst().member(0));
        assertEquals(new Pos(17.5, 65, 95.5, -75, 0), groups.getFirst().member(1));
        assertEquals(groups.getFirst().member(0), groups.getFirst().member(2));
        assertEquals(groups.getLast().member(0), groups.getLast().member(2));
        assertThrows(UnsupportedOperationException.class, () -> groups.getFirst().points().clear());
        assertThrows(IllegalArgumentException.class, () -> SpawnGroup.deal(groups, 3, new Random(1)));
    }

    @Test void badSecondaryMarkersCannotHideBehindTheLeader(@TempDir Path root) throws IOException {
        for (String invalid : List.of("x: 120, y: 65", "x: 10, y: 319", "x: 1, y: -64", "x: .nan, y: 65",
                "x: 10, y: 65, yaw: 1.0e+80")) {
            map(root, "{group: 9, z: 95.5, " + invalid + "}");
            assertThrows(IllegalArgumentException.class, () -> RaidMap.load(root), invalid);
        }
        map(root, "{group: 9.5, x: 17.5, y: 65, z: 95.5}");
        assertThrows(IllegalArgumentException.class, () -> RaidMap.load(root));
    }

    @Test void shuffledOncePerLaunchWithoutConsumingAnotherTeamsPoint(@TempDir Path root) {
        var worlds = new Worlds(root);
        var original = worlds.spawns("proving");
        var seen = new HashSet<Integer>();
        var rng = new Random(101);
        for (int i = 0; i < 30; i++) {
            var round = worlds.assignSpawns("proving", 4, rng);
            assertEquals(4, round.stream().map(SpawnGroup::id).distinct().count());
            seen.add(round.getFirst().id());
            for (var group : round) assertEquals(group.member(0), group.member(2));
        }
        assertEquals(Set.of(1, 2, 3, 4), seen);
        assertEquals(original, worlds.spawns("proving"));
        assertEquals(original, worlds.assignSpawns("proving", 4, new Random(96488)).stream().map(g -> g.member(0)).toList());
    }

    @Test void allPointsAreWarmButOnlyGroupsCountForMatchmaking() {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root));
        var worlds = new Worlds(root);
        var queue = new MatchQueue(12, 1);
        var pool = new MatchQueue.Pool("proving", "NORMAL");
        for (int i = 0; i < 5; i++) {
            assertTrue(queue.enqueue(pool, new MatchQueue.Squad(List.of(new UUID(i, 1), new UUID(i, 2), new UUID(i, 3)), false), 0));
        }
        assertEquals(4, queue.poll(20, worlds::groups).getFirst().squads().size());
        assertEquals(1, queue.poll(21, worlds::groups).getFirst().squads().size());
        for (String map : worlds.maps()) {
            var raid = worlds.open(map);
            try {
                var round = worlds.assignSpawns(map, worlds.groups(map), new Random(96488));
                for (SpawnGroup group : round) {
                    assertEquals(3, group.points().stream().distinct().count());
                    for (Pos point : group.points()) {
                        assertTrue(raid.isChunkLoaded(point));
                        assertTrue(worlds.inside(map, point));
                        assertTrue(raid.getBlock(point.sub(0, 1, 0)).isSolid());
                        assertFalse(raid.getBlock(point).isSolid());
                        assertFalse(raid.getBlock(point.add(0, 1, 0)).isSolid());
                    }
                }
                if (map.equals("chiyuan")) assertTrue(round.get(3).member(2).samePoint(new Pos(174.5, 66, 140.5)));
            } finally { worlds.close(raid); }
        }
    }

    @Test void blockedOrFloatingSecondaryLandingRejectsTheTemplate(@TempDir Path root) throws IOException {
        Path region = Path.of("../../build/world-content/templates/craftov_tpl_proving/region/r.0.0.mca");
        assumeTrue(Files.isRegularFile(region));
        Path folder = Files.createDirectories(root.resolve("templates/craftov_tpl_proving/region"));
        Files.copy(region, folder.resolve(region.getFileName()));
        for (int height : List.of(64, 70)) {
            map(root, "{group: 9, x: 17.5, y: " + height + ", z: 95.5}");
            var error = assertThrows(IllegalArgumentException.class, () -> new Worlds(root));
            assertTrue(error.getMessage().contains("17.5"), error::getMessage);
        }
    }
}
