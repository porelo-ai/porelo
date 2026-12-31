package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.containers.ArchivedFile;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.jspecify.annotations.Nullable;

/**
 * The copies of files taken out of tasks, from which their parts are read: each under a name drawn
 * at random, for this account alone, and kept until it was taken whole or nobody asked for a part
 * for {@link #KEPT}.
 *
 * <p>A copy is used only under its own lock, which other processes see too, so none is removed
 * while somebody makes it or reads from it.
 */
final class TakenCopies {

    /** How long a copy nobody asks for is kept. */
    static final Duration KEPT = Duration.ofMinutes(10);

    private static final String DATA = ".data";

    private static final String ABOUT = ".json";

    private static final String LOCK = ".lock";

    private static final Pattern HANDLE = Pattern.compile("[0-9a-f]{32}");

    private static final Pattern FILE = Pattern.compile("([0-9a-f]{32})\\.(data|json|lock)");

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path folder;

    private final Clock clock;

    private final Supplier<LimitFactors> limits;

    /**
     * A copy.
     *
     * @param handle Its name.
     * @param run The task and the run of it that it was taken from.
     * @param path The path it was asked by.
     * @param bytes Its size.
     * @param sha256 Its content's hash.
     */
    record Copy(String handle, String run, String path, long bytes, String sha256) {}

    /**
     * Some of a copy.
     *
     * @param copy The copy.
     * @param content The bytes.
     */
    record Part(Copy copy, byte[] content) {}

    /** Writes the content of a copy that is being made. */
    @FunctionalInterface
    interface Filling {
        ArchivedFile into(Path file) throws IOException;
    }

    /**
     * Does something with a copy.
     *
     * @param <T> What it answers.
     */
    @FunctionalInterface
    interface Use<T> {
        T with(Copy copy) throws IOException;
    }

    /** There is no such copy, or it is another file's. */
    static final class Gone extends Exception {
        private static final long serialVersionUID = 1L;
    }

    /** The part begins outside the copy. */
    static final class Outside extends Exception {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Constructor.
     *
     * @param folder Where the copies are, in Porelo's own state.
     * @param clock Says when a copy was used last.
     * @param limits The factors the wait for a lock follows.
     */
    TakenCopies(final Path folder, final Clock clock, final Supplier<LimitFactors> limits) {
        this.folder = folder;
        this.clock = clock;
        this.limits = limits;
    }

    /**
     * Makes a copy; nothing is left of one that fails.
     *
     * @param run The container it is taken from.
     * @param path The path it is asked by.
     * @param filling Writes its content.
     * @return The copy.
     * @throws IOException When it cannot be made.
     */
    Copy make(final String run, final String path, final Filling filling) throws IOException {
        return using(run, path, filling, copy -> copy);
    }

    /**
     * Makes a copy and does something with it, all of it under the copy's lock: a process that
     * starts meanwhile and clears the copies passes over it.
     *
     * @param <T> What the use answers.
     * @param run The container it is taken from.
     * @param path The path it is asked by.
     * @param filling Writes its content.
     * @param use What is done with it; the copy stays unless this removes it.
     * @return The use's answer.
     * @throws IOException When it cannot be made, or the use failed.
     */
    <T> T using(final String run, final String path, final Filling filling, final Use<T> use)
            throws IOException {
        Directories.create(folder.getParent());
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(
                    folder,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        }
        OwnerOnlyPaths.close(folder);
        final byte[] drawn = new byte[16];
        RANDOM.nextBytes(drawn);
        final String handle = HexFormat.of().formatHex(drawn);
        OwnerOnlyPaths.create(file(handle, LOCK));
        return FileLocks.holding(
                file(handle, LOCK), () -> use.with(made(handle, run, path, filling)));
    }

    private Copy made(
            final String handle, final String run, final String path, final Filling filling)
            throws IOException {
        boolean whole = false;
        try {
            OwnerOnlyPaths.create(file(handle, DATA));
            final ArchivedFile read = filling.into(file(handle, DATA));
            final Copy copy = new Copy(handle, run, path, read.bytes(), read.sha256());
            OwnerOnlyPaths.create(file(handle, ABOUT));
            Files.writeString(file(handle, ABOUT), Json.write(about(copy)));
            used(handle);
            whole = true;
            return copy;
        } finally {
            if (!whole) {
                remove(handle);
            }
        }
    }

    /**
     * Reads a part of a copy.
     *
     * @param handle The copy, as somebody names it.
     * @param run The container its asker means.
     * @param path The path its asker means.
     * @param offset Where the part begins.
     * @param most The most bytes of it.
     * @return The part; empty at the copy's end.
     * @throws Gone When there is no such copy of that container and path.
     * @throws Outside When it begins outside the copy.
     * @throws IOException When it cannot be read.
     */
    Part part(
            final String handle,
            final String run,
            final String path,
            final long offset,
            final int most)
            throws Gone, Outside, IOException {
        // Looked at before the lock, which would else be made for any name somebody tries.
        if (!HANDLE.matcher(handle).matches() || !Files.exists(file(handle, ABOUT))) {
            throw new Gone();
        }
        final Object found =
                FileLocks.holding(
                        file(handle, LOCK),
                        () -> {
                            final Copy copy = read(handle);
                            if (copy == null) {
                                remove(handle);
                                return new Gone();
                            }
                            if (!copy.run().equals(run) || !copy.path().equals(path)) {
                                return new Gone();
                            }
                            if (offset < 0 || offset > copy.bytes()) {
                                return new Outside();
                            }
                            final byte[] content = content(copy, offset, most);
                            used(handle);
                            return new Part(copy, content);
                        });
        return switch (found) {
            case Part part -> part;
            case Outside outside -> throw outside;
            default -> throw new Gone();
        };
    }

    /**
     * Removes a copy that was taken whole.
     *
     * @param handle The copy.
     * @throws IOException When it cannot be removed.
     */
    void done(final String handle) throws IOException {
        if (HANDLE.matcher(handle).matches() && Files.exists(file(handle, ABOUT))) {
            FileLocks.holding(
                    file(handle, LOCK),
                    () -> {
                        remove(handle);
                        return true;
                    });
        }
    }

    /**
     * Removes the copies nobody asked for in {@link #KEPT}.
     *
     * @throws IOException When one cannot be removed.
     */
    void sweep() throws IOException {
        removeUnused(clock.instant().minus(KEPT));
    }

    /**
     * Removes every copy that nobody uses at this moment: what an earlier process left.
     *
     * @throws IOException When one cannot be removed.
     */
    void clear() throws IOException {
        removeUnused(Instant.MAX);
    }

    private void removeUnused(final Instant before) throws IOException {
        for (final String handle : handles()) {
            FileLocks.holdingIfFree(
                    file(handle, LOCK),
                    limits.get(),
                    () -> {
                        if (lastUsed(handle).isBefore(before)) {
                            remove(handle);
                        }
                        return true;
                    });
        }
    }

    private Set<String> handles() throws IOException {
        final Set<String> handles = new TreeSet<>();
        try (var files = Files.newDirectoryStream(folder)) {
            for (final Path each : files) {
                final Matcher name = FILE.matcher(String.valueOf(each.getFileName()));
                if (name.matches()) {
                    handles.add(name.group(1));
                }
            }
        } catch (final NoSuchFileException ex) {
            // Nothing was ever taken out.
        }
        return handles;
    }

    /** When a copy was used last; one that was never finished, when its making stopped. */
    private Instant lastUsed(final String handle) throws IOException {
        for (final String suffix : new String[] {ABOUT, DATA, LOCK}) {
            try {
                return Files.getLastModifiedTime(file(handle, suffix), LinkOption.NOFOLLOW_LINKS)
                        .toInstant();
            } catch (final NoSuchFileException ex) {
                // The next one tells.
            }
        }
        return Instant.MIN;
    }

    private void used(final String handle) throws IOException {
        Files.setLastModifiedTime(file(handle, ABOUT), FileTime.from(clock.instant()));
    }

    private byte[] content(final Copy copy, final long offset, final int most) throws IOException {
        final ByteBuffer part = ByteBuffer.allocate((int) Math.min(most, copy.bytes() - offset));
        try (FileChannel data =
                FileChannel.open(
                        file(copy.handle(), DATA),
                        StandardOpenOption.READ,
                        LinkOption.NOFOLLOW_LINKS)) {
            while (part.hasRemaining()) {
                if (data.read(part, offset + part.position()) < 0) {
                    throw new IOException("the copy is shorter than it was made");
                }
            }
        }
        return part.array();
    }

    /** The lock goes last, so that whoever waits for it finds nothing else. */
    private void remove(final String handle) throws IOException {
        Files.deleteIfExists(file(handle, ABOUT));
        Files.deleteIfExists(file(handle, DATA));
        Files.deleteIfExists(file(handle, LOCK));
    }

    private Path file(final String handle, final String suffix) {
        return folder.resolve(handle + suffix);
    }

    private static Map<String, Object> about(final Copy copy) {
        final Map<String, Object> about = new LinkedHashMap<>();
        about.put("run", copy.run());
        about.put("path", copy.path());
        about.put("bytes", copy.bytes());
        about.put("sha256", copy.sha256());
        return about;
    }

    private @Nullable Copy read(final String handle) throws IOException {
        final String text;
        try {
            text = Files.readString(file(handle, ABOUT), StandardCharsets.UTF_8);
        } catch (final NoSuchFileException ex) {
            return null;
        }
        final Object read;
        try {
            read = Json.parse(text);
        } catch (final RuntimeException ex) {
            // Cut short when its maker was ended.
            return null;
        }
        return read instanceof Map<?, ?> about
                        && about.get("run") instanceof String run
                        && about.get("path") instanceof String path
                        && about.get("bytes") instanceof Number bytes
                        && about.get("sha256") instanceof String sha256
                ? new Copy(handle, run, path, bytes.longValue(), sha256)
                : null;
    }
}
