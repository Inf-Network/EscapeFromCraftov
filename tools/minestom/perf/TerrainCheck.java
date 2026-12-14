package net.infnetwork.snowball.craftov.minestom.world;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.Chunk;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ChunkDataPacket;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

/** Compare the two loaders in one VM so packet map iteration order and registry IDs match. */
public final class TerrainCheck {
    private static final Path EVIDENCE = Path.of("docs/benchmarks/raid-321-evidence.json");
    private static final Path BUILT = Path.of("platform/minestom/build/libs/minestom.jar");

    private static String sha256(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private static void verifyCandidate(JsonObject evidence) throws Exception {
        // Check the actual code source. Another jar earlier on the class path must not shadow the build.
        var loaded = Path.of(Terrain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String baseline = evidence.getAsJsonObject("profiles").getAsJsonObject("before").get("jar").getAsString();
        String candidate = sha256(loaded);
        if (candidate.equals(baseline)) throw new AssertionError("Candidate is the baseline jar");
        if (!candidate.equals(sha256(BUILT))) throw new AssertionError("Stale candidate jar: " + loaded);
        // Repackaging the old loader alongside unrelated changes would also produce a different jar.
        try (var jar = new JarFile(loaded.toFile())) {
            var entry = jar.getJarEntry(Terrain.class.getName().replace('.', '/') + ".class");
            try (var in = jar.getInputStream(entry)) {
                String loader = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
                if (loader.equals(evidence.get("baselineTerrainClassSha256").getAsString())) {
                    throw new AssertionError("Candidate contains the baseline Terrain.class");
                }
                System.out.printf("Baseline jar %s%nCandidate jar %s%nCandidate Terrain.class %s%n", baseline, candidate, loader);
            }
        }
    }

    private static List<Path> verifyInput(Path root, JsonObject input, Map<String, Integer> expected) throws Exception {
        try (var dirs = Files.list(root.resolve("templates"))) {
            var names = dirs.filter(Files::isDirectory).map(p -> p.getFileName().toString()).collect(Collectors.toSet());
            if (!names.equals(expected.keySet())) throw new AssertionError("Template set mismatch: " + names);
        }
        List<Path> files;
        try (var paths = Files.walk(root)) {
            files = paths.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".mca") || p.toString().endsWith(".yml"))
                    .sorted().toList();
        }
        if (files.size() != input.get("files").getAsInt()) throw new AssertionError("Input file count mismatch: " + files.size());
        var digest = MessageDigest.getInstance("SHA-256");
        for (var file : files) {
            // Match the canonical paths in the benchmark, including for isolated test copies.
            String line = "build/world-content/" + root.relativize(file) + " " + sha256(file) + "\n";
            digest.update(line.getBytes(StandardCharsets.UTF_8));
        }
        String actual = HexFormat.of().formatHex(digest.digest());
        if (!actual.equals(input.get("sha256").getAsString())) throw new AssertionError("Input digest mismatch: " + actual);
        System.out.printf("Verified %d input files, SHA-256 %s%n", files.size(), actual);
        return files.stream().filter(p -> p.toString().endsWith(".mca")).toList();
    }

    private static byte[] packet(Chunk chunk) {
        var data = (ChunkDataPacket) SendablePacket.extractServerPacket(ConnectionState.PLAY, chunk.getFullDataPacket());
        return NetworkBuffer.makeArray(ChunkDataPacket.SERIALIZER, data);
    }

    public static void main(String[] args) throws Exception {
        var evidence = JsonParser.parseString(Files.readString(EVIDENCE)).getAsJsonObject();
        verifyCandidate(evidence);
        var input = evidence.getAsJsonObject("input");
        var counts = new TreeMap<String, Integer>();
        input.getAsJsonObject("templates").entrySet().forEach(e -> counts.put(e.getKey(), e.getValue().getAsInt()));
        var regions = verifyInput(Path.of(args[0]), input, counts);
        MinecraftServer.init();
        var manager = MinecraftServer.getInstanceManager();
        var instance = manager.createInstanceContainer();
        var compared = new TreeMap<String, Integer>();
        int total = 0;
        long bytes = 0;
        try {
            for (var file : regions) {
                String template = file.getParent().getParent().getFileName().toString();
                var parts = file.getFileName().toString().split("\\.");
                int rx = Integer.parseInt(parts[1]), rz = Integer.parseInt(parts[2]);
                var original = BaselineTerrain.regions(file.getParent());
                var candidate = Terrain.regions(file.getParent());
                try (var index = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                    for (int i = 0; i < 1024; i++) {
                        if (index.readInt() == 0) continue;
                        int x = rx * 32 + i % 32, z = rz * 32 + i / 32;
                        byte[] expected = packet(original.loadChunk(instance, x, z));
                        byte[] actual = packet(candidate.loadChunk(instance, x, z));
                        int diff = Arrays.mismatch(expected, actual);
                        if (diff != -1) throw new AssertionError(file + " " + x + "," + z + " byte " + diff);
                        compared.merge(template, 1, Integer::sum);
                        total++;
                        bytes += actual.length;
                    }
                }
            }
        } finally {
            manager.unregisterInstance(instance);
        }
        if (total == 0 || !compared.equals(counts)) throw new AssertionError("Template chunk counts mismatch: " + compared);
        System.out.println("Compared chunks by template: " + compared);
        System.out.printf("Identical chunk packets: %d (%d bytes)%n", total, bytes);
    }
}
