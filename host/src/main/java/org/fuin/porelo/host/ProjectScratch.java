package org.fuin.porelo.host;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * A folder of one run for what holds a repository's content: on disk, since {@code /tmp} lies in
 * memory on a host and counts against the bound of whoever runs porelo-host.
 *
 * <p>Its run holds it through a lock on the file beside it, which the kernel releases when the
 * process ends, however it ends. No program porelo-host starts inherits the lock. A run first
 * removes each folder whose lock nobody holds. Folders are made and looked at under a lock on their
 * parent, so no run sees one whose own lock is not taken yet.
 */
final class ProjectScratch implements AutoCloseable {
    /** Root's alone. */
    static final String PARENT = "/var/lib/porelo-host/scratch";

    static final String LANDING = "porelo-project-landing-";
    static final String READ = "porelo-project-read-";
    static final String FOLLOW = "porelo-project-follow-";
    static final String FETCH = "porelo-project-fetch-";
    static final String BUNDLE = "porelo-project-bundle-";
    static final String CHECK = "porelo-check-central-";

    private static final List<String> PREFIXES =
            List.of(LANDING, READ, FOLLOW, FETCH, BUNDLE, CHECK);

    private static final String LOCK = ".lock";

    /** Where git puts its own temporary files; no repository's name starts with a dot. */
    private static final String TEMPORARY = ".tmp";

    /** How often, and how far apart, a removal is tried while something still writes. */
    private static final int TRIES = 20;

    private static final Duration PAUSE = Duration.ofMillis(100);

    private final ProjectFiles files;
    private final Path folder;
    private final HostConfigurationLock lock;

    private ProjectScratch(ProjectFiles files, Path folder, HostConfigurationLock lock) {
        this.files = files;
        this.folder = folder;
        this.lock = lock;
    }

    /**
     * Makes a folder, after it removed those that killed runs left.
     *
     * @param errors Where one that cannot be removed is named; it does not stop the run.
     * @param prefix What the folder's name starts with.
     * @throws HostRefusal When the parent is a link or not root's alone.
     */
    static ProjectScratch make(ProjectFiles files, PrintWriter errors, String prefix)
            throws IOException {
        final Path parent = files.at(PARENT);
        directories(files, parent, 0700);
        files.directory(parent, true, false);
        removeLeft(files, errors, parent);
        try (var _ = HostConfigurationLock.acquire(parent, false)) {
            return made(files, parent, prefix);
        }
    }

    /** Removes what killed runs left. What keeps it from that is named and stops no run. */
    static void clear(ProjectFiles files, PrintWriter errors) {
        final Path parent = files.at(PARENT);
        if (!files.exists(parent)) {
            return;
        }
        try {
            files.directory(parent, true, false);
            removeLeft(files, errors, parent);
        } catch (IOException | HostRefusal ex) {
            errors.println(
                    "porelo-host: what earlier runs left is not looked at: " + ex.getMessage());
            errors.flush();
        }
    }

    /** What a git that runs in the folder gets beside its own environment. */
    Map<String, String> environment() {
        return environment(folder.resolve("any"));
    }

    /** The same, for a repository that lies directly in such a folder. */
    static Map<String, String> environment(Path repository) {
        return Map.of("TMPDIR", repository.resolveSibling(TEMPORARY).toString());
    }

    private static void removeLeft(ProjectFiles files, PrintWriter errors, Path parent)
            throws IOException {
        for (ProjectScratch each : left(files, errors, parent)) {
            try (each) {
                // Closing it removes it.
            } catch (IOException | HostRefusal ex) {
                stays(errors, each.folder, ex);
            }
        }
    }

    private static ProjectScratch made(ProjectFiles files, Path parent, String prefix)
            throws IOException {
        final byte[] random = new byte[8];
        new SecureRandom().nextBytes(random);
        final Path folder = parent.resolve(prefix + HexFormat.of().formatHex(random));
        final HostConfigurationLock lock = locked(folder);
        try {
            directory(folder, 0700);
            directory(folder.resolve(TEMPORARY), 0700);
            return new ProjectScratch(files, folder, lock);
        } catch (IOException | RuntimeException ex) {
            try (var unfinished = new ProjectScratch(files, folder, lock)) {
                // Closing it removes it.
            } catch (IOException left) {
                ex.addSuppressed(left);
            }
            throw ex;
        }
    }

    /** Takes each folder that no run holds any more. */
    private static List<ProjectScratch> left(ProjectFiles files, PrintWriter errors, Path parent)
            throws IOException {
        final List<ProjectScratch> left = new ArrayList<>();
        try (var _ = HostConfigurationLock.acquire(parent, false)) {
            final Set<Path> folders = new TreeSet<>();
            for (Path each : files.list(parent)) {
                final String name = each.getFileName().toString();
                if (PREFIXES.stream().anyMatch(name::startsWith)) {
                    folders.add(
                            name.endsWith(LOCK)
                                    ? parent.resolve(
                                            name.substring(0, name.length() - LOCK.length()))
                                    : each);
                }
            }
            for (Path folder : folders) {
                try {
                    final Path lock = beside(folder);
                    // Whoever takes one holds the parent's lock, so it stays free once seen so.
                    if (!files.exists(lock) || !HostFollowLock.live(lock)) {
                        left.add(new ProjectScratch(files, folder, locked(folder)));
                    }
                } catch (IOException | HostRefusal ex) {
                    // Its own run may have removed both just now.
                    if (files.exists(folder)) {
                        stays(errors, folder, ex);
                    }
                }
            }
        }
        return left;
    }

    /**
     * Makes a folder and those above it where they are missing, and refuses one that is a link or
     * not root's alone. Runs that make it at once all succeed.
     */
    static void directories(ProjectFiles files, Path path, int mode) throws IOException {
        if (!files.exists(path)) {
            final Path above = ProjectFiles.parent(path);
            if (!files.exists(above)) {
                directories(files, above, mode == 0700 ? 0700 : 0755);
            }
            files.directory(above, false, false);
            try {
                directory(path, mode);
            } catch (FileAlreadyExistsException ex) {
                // Another run made it first.
            }
        }
        files.directory(path, false, false);
    }

    private static void directory(Path path, int mode) throws IOException {
        Files.createDirectory(
                path,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        // The caller's umask may have taken a right the run needs.
        Files.setAttribute(path, "unix:mode", mode);
    }

    private static Path beside(Path folder) {
        return folder.resolveSibling(folder.getFileName() + LOCK);
    }

    /** Takes the lock beside a folder, whose file is made where it is missing. */
    private static HostConfigurationLock locked(Path folder) throws IOException {
        final Path file = beside(folder);
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            Files.createFile(
                    file,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")));
            Files.setAttribute(file, "unix:mode", 0600);
        }
        return HostConfigurationLock.acquire(file, false);
    }

    private static void stays(PrintWriter errors, Path folder, Exception failure) {
        errors.println(
                "porelo-host: "
                        + folder
                        + ", which an earlier run left, stays ("
                        + failure.getClass().getSimpleName()
                        + ")");
        errors.flush();
    }

    /** The folder, root's alone and empty at first. */
    Path folder() {
        return folder;
    }

    @Override
    public void close() throws IOException {
        try (lock) {
            remove();
            // Last: a folder that stays keeps its file, and the next run takes both.
            Files.deleteIfExists(beside(folder));
        }
    }

    /** Tries again while a git that outlived its porelo-host still writes into the folder. */
    private void remove() throws IOException {
        for (int left = TRIES; files.exists(folder); left--) {
            try {
                files.removeTree(folder);
            } catch (DirectoryNotEmptyException | NoSuchFileException ex) {
                if (left == 1) {
                    throw ex;
                }
                pause(ex);
            }
        }
    }

    private static void pause(IOException failure) throws IOException {
        try {
            Thread.sleep(PAUSE);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw failure;
        }
    }
}
