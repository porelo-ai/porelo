package org.fuin.porelo.agent.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.agent.api.AgentException;
import org.jspecify.annotations.Nullable;

/**
 * Reads a file only where it is itself a regular file of bounded size: a link, dangling or not, is
 * never followed, and nothing larger than the limit is read.
 */
public final class BoundedFiles {

    /** What a read found. */
    public enum Outcome {

        /** No file is there. */
        ABSENT,

        /** A symbolic link is there; it was not followed, so what it leads to is not known. */
        LINK,

        /** Something other than a regular file or a link is there, such as a directory. */
        NOT_REGULAR,

        /** A regular file larger than the limit is there; it was not read. */
        TOO_LARGE,

        /** The file could not be read. */
        UNREADABLE,

        /** The file was read whole. */
        READ
    }

    /**
     * What a read found, and for a file read whole, its bytes and its last change.
     *
     * @param outcome What was found.
     * @param bytes The file's bytes for {@link Outcome#READ}; empty otherwise. Owned by the caller.
     * @param changed When the file was last written, for {@link Outcome#READ} only.
     */
    public record Content(Outcome outcome, byte[] bytes, @Nullable Instant changed) {

        /**
         * Creates the content of a read that found no bytes.
         *
         * @param outcome What was found; never {@link Outcome#READ}.
         * @return The content.
         */
        public static Content without(final Outcome outcome) {
            if (outcome == Outcome.READ) {
                throw new IllegalArgumentException("A file read whole carries its bytes");
            }
            return new Content(outcome, new byte[0], null);
        }
    }

    /**
     * How long an open may take before it counts as waiting on a pipe; a regular file opens at
     * once.
     */
    private static final Duration OPEN_TIMEOUT = Duration.ofSeconds(2);

    private BoundedFiles() {}

    /**
     * Reads a regular file of at most {@code limit} bytes, without following a link.
     *
     * <p>A file is checked before it is opened and again after: a pipe or another file that takes
     * its name between the two is not read, and the read never waits on a pipe for longer than a
     * moment. At most {@code limit} bytes are read, and one more only to tell that there are more.
     *
     * @param file The file.
     * @param limit The most bytes it may hold; at least zero.
     * @return What was found.
     */
    public static Content readRegular(final Path file, final int limit) {
        return readRegular(file, limit, () -> {});
    }

    /**
     * Reads as {@link #readRegular(Path, int)} does, running something between the check and the
     * open, so a test can change what the name holds there.
     */
    static Content readRegular(final Path file, final int limit, final Runnable afterCheck) {
        if (limit < 0) {
            throw new IllegalArgumentException("A limit is never negative: " + limit);
        }
        final BasicFileAttributes attributes;
        try {
            attributes =
                    Files.readAttributes(
                            file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException ex) {
            return Content.without(Outcome.ABSENT);
        } catch (IOException | SecurityException ex) {
            return Content.without(Outcome.UNREADABLE);
        }
        if (attributes.isSymbolicLink()) {
            return Content.without(Outcome.LINK);
        }
        if (!attributes.isRegularFile()) {
            return Content.without(Outcome.NOT_REGULAR);
        }
        if (attributes.size() > limit) {
            return Content.without(Outcome.TOO_LARGE);
        }
        afterCheck.run();
        final FileChannel channel;
        try {
            channel = open(file);
        } catch (NoSuchFileException ex) {
            return Content.without(Outcome.ABSENT);
        } catch (IOException | SecurityException | TimeoutException ex) {
            return Content.without(Outcome.UNREADABLE);
        }
        try (channel) {
            try {
                // Only what can seek is a file: a pipe put in place after the check cannot.
                channel.position();
            } catch (IOException ex) {
                return Content.without(Outcome.NOT_REGULAR);
            }
            final BasicFileAttributes after =
                    Files.readAttributes(
                            file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!after.isRegularFile() || !Objects.equals(attributes.fileKey(), after.fileKey())) {
                // Another file took the name between the check and the open.
                return Content.without(Outcome.UNREADABLE);
            }
            final InputStream input = Channels.newInputStream(channel);
            final byte[] bytes = input.readNBytes(limit);
            if (input.read() != -1) {
                return Content.without(Outcome.TOO_LARGE);
            }
            return new Content(Outcome.READ, bytes, after.lastModifiedTime().toInstant());
        } catch (NoSuchFileException ex) {
            return Content.without(Outcome.ABSENT);
        } catch (IOException | SecurityException ex) {
            return Content.without(Outcome.UNREADABLE);
        }
    }

    /**
     * Opens a file for reading, never following a link, and gives up after {@link #OPEN_TIMEOUT}.
     *
     * <p>Plain NIO has no open that does not wait: opening a named pipe waits for a writer, and one
     * can take the name between the check and the open. So the open runs on a thread of its own;
     * when it takes too long, the caller goes on, and the channel, should a writer ever release the
     * open, is closed unread.
     */
    private static FileChannel open(final Path file) throws IOException, TimeoutException {
        final CompletableFuture<FileChannel> opened = new CompletableFuture<>();
        Thread.ofPlatform()
                .daemon()
                .name("bounded-file-open")
                .start(
                        () -> {
                            try {
                                opened.complete(
                                        FileChannel.open(
                                                file,
                                                StandardOpenOption.READ,
                                                LinkOption.NOFOLLOW_LINKS));
                            } catch (IOException | RuntimeException ex) {
                                opened.completeExceptionally(ex);
                            }
                        });
        try {
            return opened.get(OPEN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            opened.thenAccept(BoundedFiles::closeUnread);
            throw ex;
        } catch (InterruptedException ex) {
            opened.thenAccept(BoundedFiles::closeUnread);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while opening a file");
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof IOException io) {
                throw io;
            }
            if (ex.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IOException("The file could not be opened", ex);
        }
    }

    private static void closeUnread(final FileChannel channel) {
        try {
            channel.close();
        } catch (IOException ex) {
            // Nothing was read from it, and nothing waits for it.
        }
    }

    /**
     * Reads a regular file of at most {@code limit} bytes, without following a link, for a caller
     * that must refuse anything else: a missing file is empty, every other outcome but a read
     * throws.
     *
     * @param file The file.
     * @param limit The most bytes it may hold; at least zero.
     * @param label What the file is, as a message names it; never a value the file holds.
     * @return The file's bytes, or empty when no file is there.
     * @throws AgentException When a link or something other than a regular file is there, the file
     *     is larger than the limit or cannot be read.
     */
    public static Optional<byte[]> requireRegular(
            final Path file, final int limit, final String label) {
        final Content content = readRegular(file, limit);
        return switch (content.outcome()) {
            case ABSENT -> Optional.empty();
            case READ -> Optional.of(content.bytes());
            case LINK, NOT_REGULAR ->
                    throw new AgentException(label + " must be a regular file, not a link");
            case TOO_LARGE ->
                    throw new AgentException(label + " exceeds the collection size limit");
            case UNREADABLE -> throw new AgentException(label + " could not be read");
        };
    }
}
