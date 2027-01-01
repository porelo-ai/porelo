package org.fuin.porelo.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.core.archive.ArchiveRefused;
import org.fuin.porelo.core.archive.TarEntry;
import org.fuin.porelo.core.archive.TarReader;
import org.jspecify.annotations.Nullable;

/**
 * What a task sends of one of its files or folders, unpacked on this machine: into a folder of its
 * own beside the target, and into the target only by {@link #place}, once all of it is known to be
 * in order. Nothing here trusts the archive, and no message holds anything of it.
 */
final class UnpackedCopy implements AutoCloseable {

    /** The most bytes all files of one copy hold together. */
    static final long MOST_BYTES = 64L * 1024 * 1024;

    /** The most files and folders of one copy. */
    static final int MOST_ENTRIES = 10_000;

    /** The most folders a file lies in, itself counted. */
    static final int MOST_LEVELS = 32;

    /** The most bytes of one path in the archive. */
    static final int LONGEST_PATH = 1024;

    /** The most bytes of one extension before an entry, such as a long name. */
    static final int LARGEST_EXTENSION = 16 * 1024;

    /** How long one copy may take in all, before the factor of the machines. */
    static final Duration LIMIT = Duration.ofSeconds(60);

    /** What the archive calls the folder that is copied. */
    private static final String ROOT = "";

    private final String what;

    /** The name of the file when it is one, or empty where only a folder's contents are asked. */
    private final String name;

    /** Where the copy goes. */
    private final Path into;

    /** Whether {@link #into} is a folder of the caller's, whose mode is its own. */
    private final boolean callersFolder;

    /** The private folder beside the target, and what is unpacked in it. */
    private final Path beside;

    private final Path unpacked;

    /** The modes of what is unpacked, set once nothing more is written. */
    private final Map<Path, Set<PosixFilePermission>> modes = new HashMap<>();

    /** Why what arrived is not the whole, or empty once it is. */
    private String lacking = "it did not arrive";

    private volatile boolean stopped;

    /**
     * Makes the private folder.
     *
     * @param source The path in the container; one that ends in {@code /.} names a folder's
     *     contents.
     * @param target As {@code podman cp} takes it: what is copied goes into a folder that is there,
     *     and else becomes the target.
     * @param what What is copied and from where, for a message.
     * @throws IOException When the folder cannot be made.
     */
    UnpackedCopy(final String source, final Path target, final String what) throws IOException {
        this.what = what;
        this.name = lastName(source);
        final boolean there = Files.isDirectory(target);
        final Path given = there ? target.toRealPath() : target.toAbsolutePath();
        this.callersFolder = there && name.isEmpty();
        this.into = there && !name.isEmpty() ? given.resolve(name) : given;
        this.beside =
                Files.createTempDirectory(
                        Objects.requireNonNullElse(given.getParent(), given), ".porelo-copy-");
        this.unpacked = beside.resolve("unpacked");
    }

    /**
     * Returns the last name of a path in a container.
     *
     * @param source The path.
     * @return Its name, or an empty text where the path names a folder's contents.
     */
    static String lastName(final String source) {
        final String plain = withoutSlash(source);
        final String last = plain.substring(plain.lastIndexOf('/') + 1);
        return last.equals(".") ? "" : last;
    }

    /**
     * Returns the folder a path of a container lies in.
     *
     * @param source The path.
     * @return The folder.
     */
    static String parent(final String source) {
        final String plain = withoutSlash(source);
        return plain.substring(0, plain.lastIndexOf('/') + 1);
    }

    private static String withoutSlash(final String source) {
        return source.length() > 1 && source.endsWith("/")
                ? source.substring(0, source.length() - 1)
                : source;
    }

    /**
     * Unpacks an archive to its end. One that is empty or ends early is not refused here but by
     * {@link #place}: a program that fails sends such a one too, and may be asked again.
     *
     * @param archive What the task sends.
     * @throws CopyRefused When it holds what is not taken, or more than is taken.
     * @throws ContainerException When it does not arrive or cannot be written.
     */
    void read(final InputStream archive) {
        try {
            unpack(new TarReader(archive, LARGEST_EXTENSION));
            for (final Map.Entry<Path, Set<PosixFilePermission>> mode : modes.entrySet()) {
                Files.setPosixFilePermissions(mode.getKey(), mode.getValue());
            }
            lacking = modes.isEmpty() ? "it is empty" : "";
        } catch (final ArchiveRefused ex) {
            if (ex.endedEarly()) {
                lacking = "it ends early, though tar ended well";
                return;
            }
            throw refused(ex.why());
        } catch (final IOException ex) {
            throw failed(ex);
        }
    }

    private void unpack(final TarReader from) throws IOException {
        final Map<String, Boolean> folders = new HashMap<>();
        long bytes = 0;
        for (TarEntry entry = from.next(); entry != null; entry = from.next()) {
            if (stopped) {
                throw new IOException("nobody waits for the copy any longer");
            }
            if (folders.size() == MOST_ENTRIES) {
                throw refused("it holds more than " + MOST_ENTRIES + " files and folders");
            }
            if (entry.size() > MOST_BYTES - bytes) {
                throw refused("its files hold more than " + MOST_BYTES + " bytes");
            }
            bytes += entry.size();
            final boolean folder = folder(entry);
            final String path = path(entry.name());
            requirePlace(path, folder, folders);
            folders.put(path, folder);
            final Path to = folders.size() == 1 ? unpacked : below(path);
            if (folder) {
                Files.createDirectory(to, mode("rwx------"));
            } else {
                write(from, to);
            }
            modes.put(to, permissions(entry.mode(), folder));
        }
    }

    private boolean folder(final TarEntry entry) {
        return switch (entry.kind()) {
            case FILE -> false;
            case FOLDER -> true;
            case LINK, HARD_LINK ->
                    throw refused("it holds a link, and only files and folders are taken");
            case OTHER ->
                    throw refused(
                            "it holds a device or a pipe, and only files and folders are taken");
        };
    }

    /** Returns a path below the folder that is copied, empty for that folder itself. */
    private String path(final String given) {
        if (given.length() > LONGEST_PATH) {
            throw refused("a path in it is longer than " + LONGEST_PATH + " bytes");
        }
        if (given.startsWith("/")) {
            throw refused("a path in it is absolute");
        }
        if (given.equals(".")) {
            return ROOT;
        }
        final String path = given.startsWith("./") ? given.substring(2) : given;
        final String[] names = path.split("/", -1);
        if (names.length > MOST_LEVELS) {
            throw refused("a path in it is deeper than " + MOST_LEVELS + " folders");
        }
        for (final String each : names) {
            if (each.isEmpty() || each.equals(".") || each.equals("..")) {
                throw refused("a path in it has an empty name, '.' or '..'");
            }
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(path.getBytes(StandardCharsets.ISO_8859_1)))
                    .toString();
        } catch (final CharacterCodingException ex) {
            throw refused("a name in it is no UTF-8");
        }
    }

    /** Takes a whole folder, each entry after the folder it lies in, or the one file asked for. */
    private void requirePlace(
            final String path, final boolean folder, final Map<String, Boolean> before) {
        if (before.isEmpty()) {
            if (folder ? !path.equals(ROOT) : !path.equals(name)) {
                throw refused("it holds something else than was asked for");
            }
            return;
        }
        if (before.containsKey(path)) {
            throw refused("a name in it is given twice");
        }
        final int end = path.lastIndexOf('/');
        if (!Boolean.TRUE.equals(before.get(end < 0 ? ROOT : path.substring(0, end)))) {
            throw refused("something in it lies in no folder of it");
        }
    }

    private Path below(final String path) {
        try {
            return unpacked.resolve(path);
        } catch (final InvalidPathException ex) {
            throw refused("a name in it cannot be written with this machine's language setting");
        }
    }

    private void write(final TarReader from, final Path to) throws IOException {
        try (OutputStream out =
                Channels.newOutputStream(
                        Files.newByteChannel(
                                to,
                                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                                mode("rw-------")))) {
            final byte[] buffer = new byte[64 * 1024];
            for (int read = from.read(buffer); read >= 0 && !stopped; read = from.read(buffer)) {
                out.write(buffer, 0, read);
            }
        }
    }

    private static java.nio.file.attribute.FileAttribute<Set<PosixFilePermission>> mode(
            final String mode) {
        return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode));
    }

    /**
     * Returns the rights alone, without setuid, setgid and sticky. The owner can always read a
     * file, and a folder can always be emptied: a copy may hold a secret that has to go again.
     */
    private static Set<PosixFilePermission> permissions(final int mode, final boolean folder) {
        final int kept = mode | (folder ? 0700 : 0400);
        final Set<PosixFilePermission> permissions = EnumSet.noneOf(PosixFilePermission.class);
        final PosixFilePermission[] all = PosixFilePermission.values();
        for (int n = 0; n < all.length; n++) {
            if ((kept & 0400 >> n) != 0) {
                permissions.add(all[n]);
            }
        }
        return permissions;
    }

    /**
     * Puts what was unpacked in the target's place, once the program that sent it ended well. A
     * folder that is there keeps what the copy does not have; no link below the target is followed,
     * one in a file's place gives way to the file.
     *
     * @throws CopyRefused When what arrived is not the whole.
     * @throws ContainerException When a folder stands where a file goes, or the other way round:
     *     then the target is as it was. Also when it cannot be written.
     */
    void place() {
        if (!lacking.isEmpty()) {
            throw refused(lacking);
        }
        try {
            requireRoom(unpacked, into);
            move(unpacked, into);
        } catch (final IOException ex) {
            throw failed(ex);
        }
    }

    private void requireRoom(final Path from, final Path to) throws IOException {
        if (!Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        final boolean folder = Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS);
        if (folder != Files.isDirectory(to, LinkOption.NOFOLLOW_LINKS)) {
            throw new ContainerException(
                    what
                            + " was not copied out: where a file of it goes is a folder, or where a"
                            + " folder goes is none");
        }
        if (folder) {
            for (final Path each : in(from)) {
                requireRoom(each, to.resolve(each.getFileName()));
            }
        }
    }

    private void move(final Path from, final Path to) throws IOException {
        if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)
                || !Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
            // A rename, which puts a file in the place of a link and never goes through it.
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
            return;
        }
        for (final Path each : in(from)) {
            move(each, to.resolve(each.getFileName()));
        }
        final Set<PosixFilePermission> mode = modes.get(from);
        if (mode != null && !(callersFolder && to.equals(into))) {
            Files.setPosixFilePermissions(to, mode);
        }
    }

    private static List<Path> in(final Path folder) throws IOException {
        try (Stream<Path> all = Files.list(folder)) {
            return all.toList();
        }
    }

    /** Has nothing more written, once nobody waits for the copy any longer. */
    void stop() {
        stopped = true;
    }

    /** Removes the private folder with all that was not put in place. */
    @Override
    public void close() {
        try (Stream<Path> all = Files.walk(beside)) {
            for (final Path each : all.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(each);
            }
        } catch (final IOException | java.io.UncheckedIOException ex) {
            throw new ContainerException(
                    "what was unpacked of " + what + " could not be removed from " + beside);
        }
    }

    private CopyRefused refused(final String why) {
        return new CopyRefused(what + " was not copied out, as the archive is refused: " + why);
    }

    /** Says a failure of this machine in its own words, which name no file as Java's do. */
    private ContainerException failed(final IOException ex) {
        final @Nullable String reason =
                ex instanceof FileSystemException file ? file.getReason() : null;
        return new ContainerException(
                what
                        + " was not copied out: it could not be read or written on this machine"
                        + (reason == null ? "" : ": " + reason));
    }
}
