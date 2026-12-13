package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/** One test server owns this directory until its last pending replacement has finished. */
final class ProfileFiles implements AutoCloseable {
    private final Path players;
    private final FileChannel lock;

    ProfileFiles(Path root) throws IOException {
        Path data = root.resolve("minestom-data");
        players = data.resolve("players");
        requireLocal(data);
        requireLocal(players);
        Files.createDirectories(players);
        lock = FileChannel.open(data.resolve("profiles.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (lock.tryLock() == null) throw new IOException("Profiles in use: " + players);
        } catch (OverlappingFileLockException ex) {
            lock.close();
            throw new IOException("Profiles in use: " + players, ex);
        } catch (IOException ex) {
            lock.close();
            throw ex;
        }
    }

    static void requireLocal(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Refusing linked profile path: " + path);
    }

    Path file(UUID uuid) throws IOException {
        Path path = players.resolve(uuid + ".json");
        requireLocal(players.getParent());
        requireLocal(players);
        requireLocal(path);
        if (!Files.isDirectory(players) || !Files.notExists(players.resolve(uuid + ".json.unsaved"))) {
            throw new IOException("Missing directory or pending profile journal: " + path);
        }
        return path;
    }

    @Nullable Profile read(UUID uuid) throws IOException {
        Path path = file(uuid);
        if (Files.notExists(path)) return null;
        return ProfileJson.read(uuid, Files.readString(path));
    }

    void write(UUID uuid, String json) throws IOException {
        replace(file(uuid), json);
    }

    Path data() { return players.getParent(); }

    static void replace(Path path, String json) throws IOException {
        requireLocal(path);
        Path temp = Files.createTempFile(path.getParent(), path.getFileName() + ".", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer bytes = StandardCharsets.UTF_8.encode(json);
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            // Fail closed on filesystems without atomic replacement. The old save must stay usable.
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public void close() throws IOException {
        lock.close();
    }
}
