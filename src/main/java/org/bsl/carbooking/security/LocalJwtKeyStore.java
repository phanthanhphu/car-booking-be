package org.bsl.carbooking.security;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;

/** Local development only. Never stores a key in source control or logs. */
final class LocalJwtKeyStore {
    private LocalJwtKeyStore() {}

    static synchronized byte[] loadOrCreate(Path path) {
        Path key = path.toAbsolutePath().normalize();
        Path dir = key.getParent();
        try {
            if (dir == null || key.getFileName() == null) throw new IOException("Invalid key file path");
            try {
                Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rwx------")));
            } catch (UnsupportedOperationException e) {
                Files.createDirectories(dir); // Windows: user-profile ACLs apply.
            }
            Path lockPath = dir.resolve(key.getFileName().toString() + ".lock");
            try {
                createPrivateFile(lockPath);
            } catch (FileAlreadyExistsException ignored) { }
            requireRegularFile(lockPath);
            restrictPermissions(lockPath);
            try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 FileLock ignored = channel.lock()) {
                if (Files.notExists(key, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] generated = new byte[32];
                    new SecureRandom().nextBytes(generated);
                    Path temp = createPrivateTemp(dir);
                    try {
                        Files.write(temp, generated, StandardOpenOption.TRUNCATE_EXISTING);
                        try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE)) { out.force(true); }
                        try {
                            Files.move(temp, key, StandardCopyOption.ATOMIC_MOVE);
                        } catch (AtomicMoveNotSupportedException e) {
                            Files.move(temp, key);
                        }
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                }
                requireRegularFile(key);
                restrictPermissions(key);
                byte[] bytes = Files.readAllBytes(key);
                if (bytes.length != 32) throw new IOException("JWT signing key must contain exactly 32 bytes");
                return bytes;
            }
        } catch (IOException | RuntimeException e) {
            // Fail closed: silently generating a new key would invalidate all sessions.
            throw new IllegalStateException("Cannot load or persist local JWT key. Check file permissions or configure APP_JWT_SECRET.", e);
        }
    }

    private static void requireRegularFile(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("JWT key and lock must be regular files, not symbolic links");
        }
    }

    private static void createPrivateFile(Path path) throws IOException {
        try {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException e) {
            Files.createFile(path);
        }
    }

    private static Path createPrivateTemp(Path dir) throws IOException {
        try {
            return Files.createTempFile(dir, ".jwt-key-", ".tmp", PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException e) {
            return Files.createTempFile(dir, ".jwt-key-", ".tmp");
        }
    }

    private static void restrictPermissions(Path path) throws IOException {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) { /* Windows user-profile ACLs */ }
    }
}
