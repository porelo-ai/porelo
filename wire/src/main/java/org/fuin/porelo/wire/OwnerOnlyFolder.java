package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A new folder closed to every account but the running one: by its mode, on macOS also by having no
 * access list, since one taken over from the folder above adds to the mode, and on Windows by an
 * access list with one entry, which what is made in the folder takes over. Windows does not say who
 * calls on a socket, so that list is the only lock there.
 */
public final class OwnerOnlyFolder {

    /** Every right a file has. */
    static final int ALL = 0x1F01FF;

    /** The files and the folders in it take the entry over, and it holds for the folder itself. */
    private static final int TAKEN_OVER = 0x3;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final int TRIES = 16;

    /** Makes one folder and closes it. */
    @FunctionalInterface
    interface Maker {
        void make(Path folder) throws IOException;
    }

    private OwnerOnlyFolder() {}

    /**
     * Makes a new folder among the temporary files.
     *
     * @param prefix What its name starts with; eight random characters follow, since a socket's
     *     whole path is bounded.
     * @return The folder.
     * @throws IOException If it cannot be made or is not closed; nothing is left behind.
     */
    public static Path create(final String prefix) throws IOException {
        return create(Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath(), prefix);
    }

    /**
     * Makes a new folder in another.
     *
     * @param parent Where.
     * @param prefix What its name starts with.
     * @return The folder.
     * @throws IOException If it cannot be made or is not closed; nothing is left behind.
     */
    public static Path create(final Path parent, final String prefix) throws IOException {
        return create(parent, prefix, OwnerOnlyFolder::make);
    }

    private static void moded(final Path folder) throws IOException {
        Files.createDirectory(
                folder,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }

    /** Makes a folder of macOS, takes its access list off and reads back that it has none. */
    static void unlisted(final Path folder, final MacAccess.Ask ask) throws IOException {
        moded(folder);
        try {
            unlist(folder, ask);
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(folder);
            throw ex;
        }
    }

    /** Takes the access list of macOS off a file or folder and reads back that it has none. */
    static void unlist(final Path path, final MacAccess.Ask ask) throws IOException {
        ask.answer(List.of("/bin/chmod", "-N", path.toString()));
        final List<String> lines =
                ask.answer(List.of("/bin/ls", "-lde", path.toString())).lines().toList();
        if (lines.size() != 1) {
            throw new IOException(
                    path + " is not closed to this account alone: its access list is " + lines);
        }
    }

    /** Makes one new folder of a given name by the way of the system. */
    static void make(final Path folder) throws IOException {
        switch (HostSystem.current()) {
            case WINDOWS -> closed(folder, WindowsCalls.brought());
            case MACOS -> unlisted(folder, MacAccess::asked);
            case LINUX -> moded(folder);
        }
    }

    /** Takes what makes one folder, for a test. */
    static Path create(final Path parent, final String prefix, final Maker maker)
            throws IOException {
        for (int tries = 1; ; tries++) {
            final Path folder = parent.resolve(prefix + random());
            try {
                maker.make(folder);
                return folder;
            } catch (FileAlreadyExistsException ex) {
                if (tries == TRIES) {
                    throw ex;
                }
            }
        }
    }

    /**
     * Returns eight random characters for a name.
     *
     * @return The characters, each a digit or a small letter.
     */
    public static String random() {
        return HexFormat.of().toHexDigits(RANDOM.nextInt());
    }

    /** Makes a folder of Windows and reads back that it is closed. */
    static void closed(final Path folder, final WindowsCalls windows) throws IOException {
        windows.createClosed(folder);
        try {
            final String open = open(windows.account(), windows.security(folder));
            if (open != null) {
                throw new IOException(folder + " is not closed to this account alone: " + open);
            }
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(folder);
            throw ex;
        }
    }

    /** Says why a folder is not closed to one account, or {@code null}. */
    private static @Nullable String open(final String own, final WindowsCalls.Security read) {
        if (!own.equals(read.owner())) {
            return "it belongs to " + read.owner();
        }
        final List<WindowsCalls.Entry> entries = read.entries();
        if (entries == null) {
            return "it has no access list";
        }
        return entries.equals(List.of(new WindowsCalls.Entry(0, TAKEN_OVER, ALL, own)))
                ? null
                : "its access list is " + entries;
    }
}
