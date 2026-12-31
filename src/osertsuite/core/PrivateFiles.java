package osertsuite.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Restricts directories and files holding sensitive local state (CA keys,
 * engine API key files, saved scan logins) to the owning account before
 * anything sensitive is written.
 */
public final class PrivateFiles {
    private PrivateFiles() {}

    private static final Set<PosixFilePermission> OWNER_FILE = PosixFilePermissions.fromString("rw-------");
    private static final Set<PosixFilePermission> OWNER_DIR = PosixFilePermissions.fromString("rwx------");

    /** Ensure {@code dir} exists as a real directory accessible only to its owner where supported. */
    public static void ensureDirectory(Path dir) throws IOException {
        if (Files.isSymbolicLink(dir)) throw new IOException("refusing symlinked private directory: " + dir);
        Path parent = dir.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            if (isPosix(dir)) {
                try {
                    Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(OWNER_DIR));
                } catch (java.nio.file.FileAlreadyExistsException ignore) {
                    if (Files.isSymbolicLink(dir)) throw new IOException("refusing symlinked private directory: " + dir);
                    restrictDirectory(dir);
                }
            } else {
                Files.createDirectories(dir);
                restrictDirectory(dir);
            }
        } else {
            restrictDirectory(dir);
        }
    }

    /** Create an empty regular file readable and writable by its owner before content is written. */
    public static void createOwnerOnlyFile(Path file) throws IOException {
        Files.deleteIfExists(file);
        if (isPosix(file)) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_FILE));
        } else {
            Files.createFile(file);
            restrictFile(file);
        }
    }

    /**
     * Make {@code file} as an owner-only file if it does not exist yet, so a file that will hold captured traffic and credentials
     * (a project, a traffic log) is never readable by other accounts, however the umask is set. A file that exists is left as its
     * owner has it. Only where POSIX permissions exist: elsewhere a file in the user's own folders is already the user's. Returns
     * quietly when it cannot, the caller creates the file as it always did.
     */
    public static void createIfAbsent(Path file) {
        try {
            if (!isPosix(file) || Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_FILE));
        } catch (IOException | RuntimeException e) {
            Debug.log("could not create " + file + " as a private file: " + e);
        }
    }

    /** Write sensitive bytes to a file created with owner-only permissions. */
    public static void writeBytes(Path file, byte[] data) throws IOException {
        Files.deleteIfExists(file);
        if (isPosix(file)) {
            try (SeekableByteChannel ch = Files.newByteChannel(
                    file,
                    EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                    PosixFilePermissions.asFileAttribute(OWNER_FILE))) {
                ByteBuffer buf = ByteBuffer.wrap(data);
                while (buf.hasRemaining()) ch.write(buf);
            } catch (IOException | RuntimeException e) {
                try { Files.deleteIfExists(file); } catch (IOException ignore) {}
                throw e;
            }
            return;
        }
        Files.createFile(file);
        try {
            restrictFile(file);
            Files.write(file, data, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException | RuntimeException e) {
            try { Files.deleteIfExists(file); } catch (IOException ignore) {}
            throw e;
        }
    }

    /** Enforce owner-only permissions on an existing regular file. */
    public static void restrictFile(Path file) {
        restrict(file, OWNER_FILE);
    }

    /** Enforce owner-only permissions on an existing directory. */
    public static void restrictDirectory(Path dir) {
        restrict(dir, OWNER_DIR);
    }

    private static boolean isPosix(Path p) {
        return p.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static void restrict(Path path, Set<PosixFilePermission> posixPerms) {
        if (Files.isSymbolicLink(path)) {
            Debug.log("refusing to modify permissions on symlink " + path);
            return;
        }
        try {
            if (isPosix(path)) {
                Files.setPosixFilePermissions(path, posixPerms);
                return;
            }
            AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (acl != null) {
                // Windows: one entry for the owner alone drops inherited access.
                UserPrincipal me = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS);
                acl.setAcl(List.of(AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(me)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                        .build()));
            }
        } catch (IOException | RuntimeException e) {
            Debug.log("could not narrow permissions on " + path + ": " + e);
        }
    }
}
