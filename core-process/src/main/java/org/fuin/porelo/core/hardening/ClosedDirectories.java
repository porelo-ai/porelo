package org.fuin.porelo.core.hardening;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The directories of this host no task may see: one of them, one that holds one, and one inside one
 * are all closed, whatever name leads there.
 *
 * @param roots What is closed; one that does not exist yet is closed too.
 * @param mounts The kernel's list of what is mounted where.
 */
public record ClosedDirectories(List<Path> roots, Path mounts) {

    /** The mounts this process sees. */
    public static final Path MOUNTS = Path.of("/proc/self/mountinfo");

    /** Something closed cannot be read, so nothing can be told apart from it. */
    public static final class Unread extends IOException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message What cannot be read.
         */
        public Unread(final String message) {
            super(message);
        }
    }

    /**
     * Tells whether a directory is closed, by its path and by what it is, with everything mounted
     * below it.
     *
     * @param directory The directory, with every link resolved.
     * @return Whether it is.
     * @throws IOException When one of the closed ones, or what is mounted, cannot be read.
     */
    public boolean holds(final Path directory) throws IOException {
        final List<Path> closed = new ArrayList<>();
        for (final Path root : roots) {
            closed.addAll(standing(root));
        }
        final List<Mount> mounted = mounted();
        final Set<Path> proposed = withMounts(List.of(directory), mounted);
        for (final Path each : proposed) {
            for (final Path root : closed) {
                if (overlap(each, root)) {
                    return true;
                }
            }
        }
        final List<Place> closedPlaces = places(withMounts(closed, mounted), mounted);
        for (final Place each : places(proposed, mounted)) {
            if (closedPlaces.stream().anyMatch(each::overlaps)) {
                return true;
            }
        }
        return false;
    }

    /** Directories with everything that is mounted below them. */
    private static Set<Path> withMounts(final List<Path> directories, final List<Mount> mounted) {
        final Set<Path> found = new LinkedHashSet<>(directories);
        for (final Mount mount : mounted) {
            if (directories.stream().anyMatch(mount.at()::startsWith)) {
                found.add(mount.at());
            }
        }
        return found;
    }

    /**
     * Where directories lie in their file systems, which stays the same wherever a part of one is
     * mounted a second time. A place under several mounts is given by each: which one is seen is
     * not said by their order.
     */
    private static List<Place> places(final Set<Path> directories, final List<Mount> mounted) {
        final List<Place> found = new ArrayList<>();
        for (final Path directory : directories) {
            for (final Mount mount : mounted) {
                if (directory.startsWith(mount.at())) {
                    found.add(
                            new Place(
                                    mount.device(),
                                    mount.root()
                                            .resolve(mount.at().relativize(directory))
                                            .normalize()));
                }
            }
        }
        return found;
    }

    /** What the kernel says of one mount: its file system, which part of it, and where it is. */
    private record Mount(String device, Path root, Path at) {}

    /** A directory by its path in its file system. */
    private record Place(String device, Path path) {

        boolean overlaps(final Place other) {
            return device.equals(other.device)
                    && (path.startsWith(other.path) || other.path.startsWith(path));
        }
    }

    /** Where a closed directory really is, and where the links right below it lead. */
    private static List<Path> standing(final Path root) throws IOException {
        final Path real = real(root);
        final List<Path> found = new ArrayList<>(List.of(real));
        if (!Files.isDirectory(real)) {
            return found;
        }
        try (DirectoryStream<Path> below = Files.newDirectoryStream(real)) {
            for (final Path each : below) {
                if (Files.isSymbolicLink(each)) {
                    found.add(real(each));
                }
            }
        } catch (final IOException | java.nio.file.DirectoryIteratorException ex) {
            throw new Unread(real + " cannot be read, so nothing can be told apart from it");
        }
        return found;
    }

    /**
     * A path with its links resolved, as far as it exists. A step back is taken after the link
     * before it, as the system does.
     */
    private static Path real(final Path path) throws IOException {
        final Path whole = path.toAbsolutePath();
        try {
            return whole.toRealPath();
        } catch (final NoSuchFileException ex) {
            final Path above = whole.getParent();
            if (above == null) {
                throw ex;
            }
            // A link that leads to nothing yet still says where it will be.
            if (Files.isSymbolicLink(whole)) {
                final Path target = above.resolve(Files.readSymbolicLink(whole));
                return target.equals(whole) ? whole : real(target);
            }
            return real(above).resolve(whole.getFileName()).normalize();
        } catch (final IOException ex) {
            throw new Unread(whole + " cannot be read, so nothing can be told apart from it");
        }
    }

    private static boolean overlap(final Path one, final Path other) throws IOException {
        return one.startsWith(other)
                || other.startsWith(one)
                || within(one, other)
                || within(other, one);
    }

    /** Whether a path or a directory above it is the same object as another, mounted twice. */
    private static boolean within(final Path inner, final Path outer) throws IOException {
        final Optional<Identity> sought = Identity.standingAt(outer);
        if (sought.isEmpty()) {
            return false;
        }
        for (Path at = inner; at != null; at = at.getParent()) {
            if (Identity.standingAt(at).equals(sought)) {
                return true;
            }
        }
        return false;
    }

    private List<Mount> mounted() throws IOException {
        final List<Mount> found = new ArrayList<>();
        // A mount point may hold bytes that are no text; each still has to be found again.
        for (final String line : Files.readAllLines(mounts, StandardCharsets.UTF_8)) {
            final String[] fields = line.split(" ");
            if (fields.length < 5) {
                throw new Unread("what is mounted on this host does not read");
            }
            found.add(
                    new Mount(
                            fields[2],
                            Path.of(unescaped(fields[3])),
                            Path.of(unescaped(fields[4]))));
        }
        return found;
    }

    /** The kernel writes a blank, a tab, a line end and a backslash as three octal digits. */
    private static String unescaped(final String field) {
        return field.replace("\\040", " ")
                .replace("\\011", "\t")
                .replace("\\012", "\n")
                .replace("\\134", "\\");
    }

    /**
     * Which directory it is, whatever its path.
     *
     * @param device The number of its file system.
     * @param inode Its number there.
     */
    public record Identity(long device, long inode) {

        /**
         * Reads which one an open one is.
         *
         * @param path A path the system resolves to it.
         * @return It.
         * @throws IOException When it cannot be read.
         */
        public static Identity of(final Path path) throws IOException {
            final Map<String, Object> read = Files.readAttributes(path, "unix:dev,ino");
            return new Identity(
                    ((Number) java.util.Objects.requireNonNull(read.get("dev"), "dev")).longValue(),
                    ((Number) java.util.Objects.requireNonNull(read.get("ino"), "ino"))
                            .longValue());
        }

        private static Optional<Identity> standingAt(final Path path) throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                    && Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            try {
                return Optional.of(of(path));
            } catch (final IOException ex) {
                throw new Unread(path + " cannot be read, so nothing can be told apart from it");
            }
        }
    }
}
