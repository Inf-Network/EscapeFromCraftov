package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.SharedInstance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ChunkDataPacket;
import net.minestom.server.world.biome.Biome;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class WorldsTest {
    @BeforeAll
    static void registries() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @Test
    void practiceHasFourClearWalksToTheExit(@TempDir Path root) throws IOException {
        Worlds worlds = new Worlds(root);
        assertEquals(Set.of("proving"), worlds.maps());
        assertEquals(4, worlds.groups("proving"));
        assertEquals("试验场", worlds.name("proving"));
        assertEquals("常驻撤离点", worlds.exits("proving").primary().name());
        assertTrue(worlds.allows("proving", "NORMAL"));
        assertFalse(worlds.allows("unknown", "NORMAL"));
        checkFloor(worlds.lobby(), worlds.home());
        Instance raid = worlds.open("proving");
        assertNotEquals(worlds.lobby().getDimensionName(), raid.getDimensionName());
        assertEquals(worlds.lobby().getDimensionType(), raid.getDimensionType());
        Pos exit = worlds.exit("proving");
        for (Pos start : worlds.spawns("proving")) {
            double distance = start.distance(exit);
            assertTrue(distance >= 3 && distance <= 6 && distance > worlds.radius("proving"));
            for (int i = 0; i <= distance; i++) {
                Pos pos = start.add((exit.x() - start.x()) * i / distance, 0, (exit.z() - start.z()) * i / distance);
                checkFloor(raid, pos);
            }
        }
        worlds.close(raid);
        try (var files = Files.list(root)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void onlyTerrainIsSharedAndFinishedRaidsAreDetached(@TempDir Path root) {
        Worlds worlds = new Worlds(root);
        var manager = MinecraftServer.getInstanceManager();
        int before = manager.getInstances().size();
        var first = (SharedInstance) worlds.open("proving");
        var second = (SharedInstance) worlds.open("proving");
        var base = first.getInstanceContainer();
        assertSame(base, second.getInstanceContainer());
        assertEquals(List.of(first, second), base.getSharedInstances());
        Pos exit = worlds.exit("proving");
        assertSame(first.getChunkAt(exit), second.getChunkAt(exit));
        assertTrue(first.getChunkAt(exit).isReadOnly());
        first.setBlock(exit, Block.STONE);
        var chunk = first.getChunkAt(exit);
        chunk.lockWriteLock();
        try {
            chunk.setBlock(exit, Block.STONE);
        } finally {
            chunk.unlockWriteLock();
        }
        var biome = first.getBiome(exit);
        first.setBiome(exit, biome.equals(Biome.PLAINS) ? Biome.DESERT : Biome.PLAINS);
        assertEquals(biome, second.getBiome(exit));
        assertTrue(first.getBlock(exit).isAir());
        assertTrue(second.getBlock(exit).isAir());
        Entity marker = new Entity(EntityType.ARMOR_STAND);
        marker.setInstance(first, exit).join();
        assertTrue(first.getEntities().contains(marker));
        assertTrue(second.getEntities().isEmpty());
        worlds.close(first);
        worlds.close(first);
        assertTrue(marker.isRemoved());
        assertFalse(first.isRegistered());
        assertEquals(List.of(second), base.getSharedInstances());
        checkFloor(second, exit);
        worlds.close(second);
        manager.unregisterInstance(worlds.open("proving"));
        assertTrue(base.getSharedInstances().isEmpty());
        for (int i = 0; i < 100; i++) worlds.close(worlds.open("proving"));
        assertFalse(base.hasSharedInstances());
        assertEquals(List.of(), base.getSharedInstances());
        assertEquals(before, manager.getInstances().size());
    }

    @Test
    void readsPublishedMapsAndOnlyGuaranteedExits(@TempDir Path root) throws IOException {
        Path maps = Files.createDirectory(root.resolve("maps"));
        Files.writeString(maps.resolve("draft.yml"), "id: draft\nenabled: false\n");
        Files.writeString(maps.resolve("training.yml"), "id: training\n");
        Files.writeString(maps.resolve("sample.yml"), """
                id: sample
                name: 样例地图
                tiers: [' secret ', CONFIDENTIAL]
                raid-minutes: 12
                spawns:
                  - {group: 9, x: -12.5, y: 66, z: 3, yaw: 90}
                  - {group: 9, x: 5, y: 66, z: 3}
                  - {group: 3, x: 9, y: 66, z: 1}
                extracts:
                  - {type: PAID, x: 2, y: 66, z: 2}
                  - {type: ALWAYS, chance: 0.5, x: 4, y: 66, z: 4}
                  - {type: ALWAYS, name: 东侧码头, x: 6.5, y: 66, z: 7.5, radius: 3.5, seconds: 9}
                """);
        assertEquals(Set.of("proving"), RaidMap.load(root).keySet());
        Files.createDirectories(root.resolve("templates/craftov_tpl_sample/region"));
        var all = RaidMap.load(root);
        assertEquals(Set.of("sample"), all.keySet());
        var map = all.get("sample");
        assertEquals(List.of(new Pos(-12.5, 66, 3, 90, 0), new Pos(5, 66, 3), new Pos(9, 66, 1)), map.spawns());
        assertEquals(Set.of("SECRET", "CONFIDENTIAL"), map.tiers());
        assertEquals(720, map.duration());
        assertEquals("样例地图", map.name());
        assertEquals("东侧码头", map.exits().primary().name());
        assertEquals(new Pos(6.5, 66, 7.5), map.exit());
        assertEquals(3.5, map.radius());
        assertEquals(9, map.holdSeconds());
        int before = MinecraftServer.getInstanceManager().getInstances().size();
        assertThrows(IllegalArgumentException.class, () -> new Worlds(root));
        assertEquals(before, MinecraftServer.getInstanceManager().getInstances().size());
    }

    @Test
    void paperExportHasSolidLandingPointsAndOriginalRules() {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root), "Run tools/minestom/export_maps.py build/world-content first");
        Worlds worlds = new Worlds(root);
        assertEquals(Set.of("chiyuan", "rustport", "proving"), worlds.maps());
        assertFalse(worlds.allows("chiyuan", "NORMAL"));
        assertTrue(worlds.allows("chiyuan", "CONFIDENTIAL"));
        assertTrue(worlds.allows("chiyuan", "SECRET"));
        assertEquals(new Pos(0.5, 65, 18.5, 180, 0), worlds.home());
        checkFloor(worlds.lobby(), worlds.home());
        for (String id : worlds.maps()) {
            boolean proving = id.equals("proving");
            assertEquals(proving ? 4 : 6, worlds.groups(id));
            assertEquals(worlds.groups(id) * 3, worlds.spawns(id).size());
            assertEquals(proving ? 1800 : 1500, worlds.duration(id));
            assertEquals(proving ? 2.5 : 4, worlds.radius(id));
            assertEquals(proving ? 6 : 8, worlds.holdSeconds(id));
            Instance raid = worlds.open(id);
            for (Pos spawn : worlds.spawns(id)) checkFloor(raid, spawn);
            checkFloor(raid, worlds.exit(id));
            raid.saveInstance().join();
            raid.saveChunksToStorage().join();
            worlds.close(raid);
        }
    }

    @Test
    void exportedRegionsEncodeAsClientChunks() throws IOException {
        Path templates = Path.of("../../build/world-content/templates");
        assumeTrue(Files.isDirectory(templates), "Run tools/minestom/export_maps.py build/world-content first");
        Instance scratch = MinecraftServer.getInstanceManager().createInstanceContainer();
        int chunks = 0, signs = 0;
        try (var files = Files.walk(templates)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".mca")).toList()) {
                String[] name = file.getFileName().toString().split("\\.");
                int rx = Integer.parseInt(name[1]), rz = Integer.parseInt(name[2]);
                var terrain = Terrain.regions(file.getParent());
                try (var index = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                    for (int i = 0; i < 1024; i++) {
                        if (index.readInt() == 0) continue;
                        var chunk = terrain.loadChunk(scratch, rx * 32 + i % 32, rz * 32 + i / 32);
                        var packet = assertInstanceOf(ChunkDataPacket.class,
                                SendablePacket.extractServerPacket(ConnectionState.PLAY, chunk.getFullDataPacket()));
                        chunks++;
                        for (Block block : packet.chunkData().blockEntities().values()) {
                            if (block.hasNbt() && block.nbt().get("front_text") != null) signs++;
                        }
                    }
                }
            }
        } finally {
            MinecraftServer.getInstanceManager().unregisterInstance(scratch);
        }
        System.out.printf("Encoded %d chunks, %d signs%n", chunks, signs);
        assertTrue(signs > 0);
    }

    private static void checkFloor(Instance instance, Pos pos) {
        assertTrue(instance.getBlock(pos.sub(0, 1, 0)).isSolid(), () -> "Missing floor at " + pos);
        assertFalse(instance.getBlock(pos).isSolid(), () -> "Blocked feet at " + pos);
        assertFalse(instance.getBlock(pos.add(0, 1, 0)).isSolid(), () -> "Blocked head at " + pos);
    }
}
