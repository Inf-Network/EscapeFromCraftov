package net.infnetwork.snowball.craftov.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;

/** Offline rehearsal. Never open a running store or replace any existing server root. */
public final class RestoreDrill {
    private RestoreDrill() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Usage: RestoreDrill <backup.zip> <new-server-root>");
        Path target = Path.of(args[1]);
        var summary = restore(Path.of(args[0]), target);
        System.out.printf("已校验并恢复 %d 份档案，市场版本 %d，挂单 %d，演练目录 %s%n",
                summary.players(), summary.revision(), summary.listings(), target);
    }

    static ProfileArchive.Summary restore(Path archive, Path target) throws IOException {
        // Claim a fresh root exclusively. Never clean up a path we did not create ourselves.
        Path absolute = target.toAbsolutePath();
        if (absolute.getParent() == null) throw new IOException("Expected a new server root");
        Path resolved = absolute.getParent().toRealPath().resolve(absolute.getFileName());
        for (Path part : resolved) {
            if (part.toString().equalsIgnoreCase("minestom-data")) throw new IOException("Drill must be outside server data");
        }
        Files.createDirectory(target);
        try {
            Path stage = Files.createTempDirectory(target, ".restore-");
            try {
                Files.createDirectory(stage.resolve("players"));
                var summary = ProfileArchive.check(archive, stage);
                Files.move(stage, target.resolve("minestom-data"), StandardCopyOption.ATOMIC_MOVE);
                return summary;
            } catch (IOException | RuntimeException | Error error) {
                try (var files = Files.walk(stage)) {
                    for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
                } catch (IOException cleanup) { error.addSuppressed(cleanup); }
                throw error;
            }
        } catch (IOException | RuntimeException | Error error) {
            try { Files.delete(target); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }
}
