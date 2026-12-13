package net.infnetwork.snowball.craftov.client;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.WRITE;

/** Never write key bytes until the private directory and file are restricted to their owner. */
final class PrivateFiles {
    private PrivateFiles() {}

    static void create(Path file, byte[] contents) throws IOException {
        Path dir = file.getParent();
        if (Files.notExists(dir, NOFOLLOW_LINKS)) createEmpty(dir, true);
        check(dir, true);
        // CREATE_NEW deliberately refuses to overwrite a concurrent registration or a symlink.
        createEmpty(file, false);
        check(file, false);
        Files.write(file, contents, WRITE, NOFOLLOW_LINKS);
    }

    static byte @Nullable [] read(Path file) throws IOException {
        Path dir = file.getParent();
        if (Files.notExists(dir, NOFOLLOW_LINKS)) return null;
        check(dir, true);
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
        check(file, false);
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(4097);
            if (bytes.length > 4096) throw new IOException("Oversized registration");
            return bytes;
        }
    }

    private static void createEmpty(Path path, boolean directory) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            var mode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
            if (directory) Files.createDirectory(path, mode);
            else Files.createFile(path, mode);
        } else {
            if (directory) Files.createDirectory(path);
            else Files.createFile(path);
            var view = acl(path);
            view.setAcl(java.util.List.of(AclEntry.newBuilder().setPrincipal(view.getOwner())
                    .setType(AclEntryType.ALLOW).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        }
    }

    private static void check(Path path, boolean directory) throws IOException {
        if (directory ? !Files.isDirectory(path, NOFOLLOW_LINKS) : !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
            throw new IOException("Invalid registration path");
        }
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            var mode = Files.getPosixFilePermissions(path, NOFOLLOW_LINKS);
            if (mode.stream().anyMatch(p -> !p.name().startsWith("OWNER_"))) throw new IOException("Public permissions");
        } else {
            var view = acl(path);
            var owner = view.getOwner();
            for (var entry : view.getAcl()) {
                if (entry.type() == AclEntryType.ALLOW && !entry.principal().equals(owner)) throw new IOException("Public ACL");
            }
        }
    }

    private static AclFileAttributeView acl(Path path) throws IOException {
        var view = Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (view == null) throw new IOException("No private file permissions available");
        return view;
    }
}
