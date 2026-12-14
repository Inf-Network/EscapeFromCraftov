package net.infnetwork.snowball.craftov.minestom.world;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class RaidBlocksTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @Test void everyKeyForTheLockWorksAndTrialPrioritySpansItemIds() {
        var keys = RaidBlocks.keys(Map.of(
                "key_dorm", Map.of("category", "KEY", "lock", "shared"),
                "key_wh", Map.of("category", "KEY", "lock", "shared"),
                "key_hq", Map.of("category", "KEY", "lock", "other"),
                "screws", Map.of("category", "VALUABLE", "lock", "shared"))).get("shared");
        assertEquals(2, keys.size());
        var catalog = new LootCatalog();
        for (String real : List.of("key_wh", "key_dorm")) {
            var owner = new Profile();
            owner.loadout.put(3, catalog.create(real, 1));
            var bag = new Cargo(catalog, owner, true);
            assertEquals(3, RaidBlocks.keySlot(bag, keys));
            var wrong = catalog.create("key_hq", 1);
            wrong.test = true;
            assertTrue(bag.accept(wrong, -1));
            var trial = catalog.create(real.equals("key_wh") ? "key_dorm" : "key_wh", 1);
            trial.test = true;
            assertTrue(bag.accept(trial, -1));
            assertEquals(5, RaidBlocks.keySlot(bag, keys));
            bag.at(5).dura = 0.0;
            assertEquals(3, RaidBlocks.keySlot(bag, keys));
            bag.at(3).dura = 0.0;
            assertEquals(-1, RaidBlocks.keySlot(bag, keys));
        }
    }

    @Test void originalDoorsAndPanesArePrivate() {
        var content = Path.of("../../build/world-content");
        assumeTrue(Files.exists(content.resolve("maps/proving.yml")));
        var worlds = new Worlds(content);
        var catalog = new LootCatalog();
        for (String map : worlds.maps()) {
            var world = worlds.open(map);
            var other = worlds.open(map);
            try {
                var doors = worlds.doors(map);
                assertEquals(map.equals("chiyuan") ? 4 : 3, doors.size());
                var blocks = new RaidBlocks(world, doors, worlds.exits(map).switches().keySet());
                for (var door : doors.keySet()) {
                    world.loadChunk(door).join();
                    assertTrue(world.getBlock(door).compare(Block.IRON_DOOR), map + door);
                    var bag = new Cargo(catalog, new Profile(), true);
                    assertTrue(blocks.door(door, bag, catalog).contains("门被锁住"));
                    assertFalse(blocks.canCover(door));
                }
                if (!map.equals("proving")) continue;
                var door = new BlockVec(8, 65, 48);
                var top = new BlockVec(8, 66, 48);
                var p = new Profile();
                p.loadout.put(3, catalog.create("key_dorm", 1));
                var bag = new Cargo(catalog, p, true);
                var trial = catalog.create("key_dorm", 1);
                trial.test = true;
                trial.dura = 1.0;
                assertTrue(bag.accept(trial, -1));
                assertTrue(blocks.door(top, bag, catalog).contains("已用尽"));
                assertEquals(3, bag.at(3).dura);
                assertNull(bag.at(4));
                assertEquals("true", blocks.getBlock(top).getProperty("open"));
                assertEquals("true", blocks.getBlock(door).getProperty("open"));
                assertEquals("false", other.getBlock(door).getProperty("open"));
                var eye = new Pos(8.5, 66.5, 50);
                assertTrue(blocks.reachable(eye, eye.sub(0, 0, 4)));
                assertFalse(blocks.reachable(eye, eye.sub(0, 0, 6)));
                blocks.door(door, bag, catalog);
                assertFalse(blocks.reachable(eye, eye.sub(0, 0, 4)));
                assertTrue(blocks.reachable(eye, new Pos(8.5, 66.5, 48.5)));
                assertEquals(top, blocks.first(new Pos(8.5, 66.5, 50), new Vec(0, 0, -4)));
                assertEquals(3, bag.at(3).dura);
                var glass = new BlockVec(45, 66, 38);
                world.loadChunk(glass).join();
                assertEquals(glass, blocks.first(new Pos(45.5, 66.5, 36), new Vec(0, 0, 5)));
                assertTrue(blocks.shatter(glass));
                assertFalse(blocks.shatter(glass));
                assertFalse(blocks.canCover(glass));
                assertTrue(other.getBlock(glass).compare(Block.GLASS_PANE));
                assertNull(blocks.first(new Pos(45.5, 66.5, 36), new Vec(0, 0, 5)));
                var cover = new BlockVec(45, 66, 37);
                blocks.cover(cover, true);
                assertFalse(blocks.shatter(cover));
                assertEquals(cover, blocks.first(new Pos(45.5, 66.5, 36), new Vec(0, 0, 5)));
                blocks.cover(cover, false);
                assertTrue(blocks.getBlock(glass).isAir());
                var lever = worlds.exits(map).switches().keySet().iterator().next();
                world.loadChunk(lever).join();
                blocks.power(lever, true);
                assertFalse(blocks.canCover(lever));
                assertEquals("true", blocks.getBlock(lever).getProperty("powered"));
                assertEquals("false", other.getBlock(lever).getProperty("powered"));
            } finally {
                worlds.close(world);
                worlds.close(other);
            }
        }
    }
}
