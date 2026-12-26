package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Files and folders kept for the running account alone: by their mode, on macOS also by an access
 * list that lets nobody else in, and on Windows by one that names this account and nobody else.
 * {@link OwnerOnlyFolder} makes a new folder so; this closes one that is there, makes a file, and
 * tells whether one is still closed.
 */
public final class OwnerOnlyPaths {

    private static final Set<PosixFilePermission> NOT_OWNERS =
            EnumSet.complementOf(
                    EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE));

    /** What Windows makes for its system and for its administrators belongs to one of these. */
    private static final Set<String> TRUSTED = Set.of("S-1-5-18", "S-1-5-32-544");

    /** An entry that holds only for what is made in the folder, not for the folder. */
    private static final int NOT_ITSELF = 0x8;

    private static final int TRIES = 16;

    private OwnerOnlyPaths() {}

    /**
     * Closes a folder that is there to every other account; what is made in it is closed too.
     *
     * @param folder The folder.
     * @throws IOException If it cannot be closed.
     */
    public static void close(final Path folder) throws IOException {
        if (HostSystem.current() == HostSystem.WINDOWS) {
            WindowsCalls.brought().close(folder);
        } else {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
            if (HostSystem.current() == HostSystem.MACOS) {
                OwnerOnlyFolder.unlist(folder, MacAccess::asked);
            }
        }
    }

    /**
     * Makes a folder that is closed to every other account from its first moment.
     *
     * @param folder The folder, in one that is there.
     * @throws FileAlreadyExistsException If something of that name is there.
     * @throws IOException If it cannot be made or closed; nothing is left behind.
     */
    public static void createFolder(final Path folder) throws IOException {
        OwnerOnlyFolder.make(folder);
    }

    /**
     * Makes an empty file closed to every other account.
     *
     * @param file The file.
     * @throws FileAlreadyExistsException If something of that name is there.
     * @throws IOException If it cannot be made or closed; nothing is left behind.
     */
    public static void create(final Path file) throws IOException {
        switch (HostSystem.current()) {
            case WINDOWS -> create(file, WindowsCalls.brought());
            case MACOS -> create(file, MacAccess::asked);
            case LINUX -> moded(file);
        }
    }

    private static void moded(final Path file) throws IOException {
        Files.createFile(
                file,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }

    /** Takes the calls of Windows, for a test. */
    static void create(final Path file, final WindowsCalls windows) throws IOException {
        placed(
                file,
                folder -> OwnerOnlyFolder.closed(folder, windows),
                made -> {
                    Files.createFile(made);
                    windows.close(made);
                    if (!holds(windows.account(), windows.security(made))) {
                        throw new IOException(file + " is not closed to this account alone");
                    }
                },
                Files::move);
    }

    /** Takes who answers for macOS, for a test. */
    static void create(final Path file, final MacAccess.Ask ask) throws IOException {
        // Java moves a file over one that came meanwhile; a second name for it is never made so.
        placed(
                file,
                folder -> OwnerOnlyFolder.unlisted(folder, ask),
                OwnerOnlyPaths::moded,
                (made, place) -> Files.createLink(place, made));
    }

    /** Puts a finished file in its place, never over another. */
    @FunctionalInterface
    private interface Placing {
        void put(Path made, Path place) throws IOException;
    }

    /**
     * Makes a file in a closed folder of its own beside its place, then puts it there. One made at
     * its place would first take over the access list of the folder it lies in, and who opened it
     * in that moment would keep it open.
     */
    private static void placed(
            final Path file,
            final OwnerOnlyFolder.Maker folders,
            final OwnerOnlyFolder.Maker files,
            final Placing placing)
            throws IOException {
        final Path place = file.toAbsolutePath();
        final Path parent = place.getParent();
        if (parent == null) {
            throw new IOException(file + " is no file");
        }
        if (Files.exists(place, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(file.toString());
        }
        final Path folder = OwnerOnlyFolder.create(parent, ".new-", folders);
        final Path made = folder.resolve("file");
        try {
            files.make(made);
            placing.put(made, place);
        } finally {
            Files.deleteIfExists(made);
            Files.deleteIfExists(folder);
        }
    }

    /**
     * Makes an empty file of a new name closed to every other account.
     *
     * @param folder Where.
     * @param prefix What its name starts with.
     * @param suffix What its name ends with.
     * @return The file.
     * @throws IOException If it cannot be made or closed; nothing is left behind.
     */
    public static Path create(final Path folder, final String prefix, final String suffix)
            throws IOException {
        for (int tries = 1; ; tries++) {
            final Path file = folder.resolve(prefix + OwnerOnlyFolder.random() + suffix);
            try {
                create(file);
                return file;
            } catch (FileAlreadyExistsException ex) {
                if (tries == TRIES) {
                    throw ex;
                }
            }
        }
    }

    /**
     * Tells whether no other account may open a file or folder.
     *
     * @param path The file or folder; a link is not followed.
     * @return Whether it is this account's alone.
     * @throws IOException If that cannot be read.
     */
    public static boolean holds(final Path path) throws IOException {
        if (HostSystem.current() == HostSystem.WINDOWS) {
            final WindowsCalls windows = WindowsCalls.brought();
            return holds(windows.account(), windows.security(path));
        }
        return Collections.disjoint(
                        Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS), NOT_OWNERS)
                && (HostSystem.current() != HostSystem.MACOS
                        || MacAccess.letsNobodyIn(path, MacAccess::asked));
    }

    /** Tells whether a list names one account and gives it everything; no list lets all in. */
    static boolean holds(final String own, final WindowsCalls.Security read) {
        final List<WindowsCalls.Entry> entries = read.entries();
        if (!own.equals(read.owner()) || entries == null || entries.size() != 1) {
            return false;
        }
        final WindowsCalls.Entry only = entries.getFirst();
        return only.type() == 0
                && only.account().equals(own)
                && only.rights() == OwnerOnlyFolder.ALL
                && (only.flags() & NOT_ITSELF) == 0;
    }

    /**
     * Tells whether a file or folder belongs to the running account.
     *
     * @param path The file or folder; a link is not followed.
     * @return Whether it does; on Windows also when it belongs to the system or the administrators,
     *     as what an administrator's program makes does.
     * @throws IOException If the owner cannot be read.
     */
    public static boolean owned(final Path path) throws IOException {
        return switch (HostSystem.current()) {
            case LINUX -> sameOwner(path, Path.of("/proc/self"));
            case MACOS -> {
                final Path made = Files.createTempFile("porelo-owner-", "");
                try {
                    yield sameOwner(path, made);
                } finally {
                    Files.deleteIfExists(made);
                }
            }
            case WINDOWS -> {
                final WindowsCalls windows = WindowsCalls.brought();
                yield owned(windows.account(), windows.security(path).owner());
            }
        };
    }

    /** Judges an owner Windows names. */
    static boolean owned(final String own, final String owner) {
        return owner.equals(own) || TRUSTED.contains(owner);
    }

    private static boolean sameOwner(final Path path, final Path own) throws IOException {
        return Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(own));
    }
}
