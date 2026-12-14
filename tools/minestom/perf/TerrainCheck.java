package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.Chunk;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ChunkDataPacket;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Compare the two loaders in one VM so packet map iteration order and registry IDs match. */
public final class TerrainCheck {
    private static byte[] packet(Chunk chunk) {
        var data = (ChunkDataPacket) SendablePacket.extractServerPacket(ConnectionState.PLAY, chunk.getFullDataPacket());
        return NetworkBuffer.makeArray(ChunkDataPacket.SERIALIZER, data);
    }

    public static void main(String[] args) throws Exception {
        MinecraftServer.init();
        var manager = MinecraftServer.getInstanceManager();
        var instance = manager.createInstanceContainer();
        int total = 0;
        long bytes = 0;
        try (var files = Files.walk(Path.of(args[0]))) {
            for (var file : files.filter(f -> f.getFileName().toString().endsWith(".mca")).sorted().toList()) {
                var parts = file.getFileName().toString().split("\\.");
                int rx = Integer.parseInt(parts[1]), rz = Integer.parseInt(parts[2]);
                var original = BaselineTerrain.regions(file.getParent());
                var candidate = Terrain.regions(file.getParent());
                try (var input = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                    for (int i = 0; i < 1024; i++) {
                        if (input.readInt() == 0) continue;
                        int x = rx * 32 + i % 32, z = rz * 32 + i / 32;
                        byte[] expected = packet(original.loadChunk(instance, x, z));
                        byte[] actual = packet(candidate.loadChunk(instance, x, z));
                        int diff = Arrays.mismatch(expected, actual);
                        if (diff != -1) throw new AssertionError(file + " " + x + "," + z + " byte " + diff);
                        total++;
                        bytes += actual.length;
                    }
                }
            }
        } finally {
            manager.unregisterInstance(instance);
        }
        if (total == 0) throw new AssertionError("No exported terrain");
        System.out.printf("Identical chunk packets: %d (%d bytes)%n", total, bytes);
    }
}
