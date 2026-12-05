package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.opened;
import static org.fuin.porelo.daemon.VarlinkParameters.text;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.ContainerName;
import org.jspecify.annotations.Nullable;

/**
 * Reads a task's log file in chunks from either end, as {@code Log}, {@code Tail} and the log pages
 * need it.
 */
final class LogFiles {

    private LogFiles() {}

    /** Most bytes one tail reply carries, so a huge log cannot become one huge message. */
    static final long MAX_CHUNK = 64 * 1024;

    /**
     * Returns the log file of one task, or {@code null} when there is no such thing.
     *
     * <p>The name is checked against the files that are actually there rather than resolved as a
     * path: a client is not this process, and {@code ../../etc/passwd} is a log name until
     * something refuses it.
     *
     * @param context Where the paths come from.
     * @param task Container name.
     * @param log File name within the task's state directory.
     * @return The file, or {@code null}.
     */
    static @Nullable Path logOf(PoreloContext context, String task, String log) {
        // The same rule the listing uses, so a client is never offered a file this refuses.
        if (!ContainerName.isTask(task)
                || log.isEmpty()
                || !org.fuin.porelo.app.model.TaskInventory.isLog(log)
                || log.contains("/")
                || log.contains("..")) {
            return null;
        }
        final Path file = context.paths().tasks().containerState(task).resolve(log);
        // Not through a link: one in the state directory would make a file elsewhere a log.
        return Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) ? file : null;
    }

    /**
     * What one read of a log returned, and where to carry on from.
     *
     * @param lines The lines read, without their line ends.
     * @param starts Where each of them starts.
     * @param start Where the read began: where it was asked, or 0 for a log that shrank.
     * @param position Where the next read goes on.
     */
    record Chunk(List<String> lines, List<Long> starts, long start, long position) {}

    /**
     * Reads what a log has gained since the last read.
     *
     * <p>By position rather than by watching the file: a log is appended to by another process
     * entirely - a helper Porelo started - and the cheapest correct answer to "what is new" is how
     * much longer it got. A file that shrank was rotated or replaced, and is read from the start.
     *
     * @param log The file.
     * @param from Where the previous read stopped.
     * @return The new lines and the new position.
     */
    /**
     * Returns where the last lines of a log start, read back from its end in blocks.
     *
     * <p>A client following a log asked for it from its first line, and a log of 53 MB crossed the
     * socket before anything was shown: the interface closed under it. A newline that ends the file
     * ends the last line and starts none.
     *
     * @param log The file.
     * @param lines How many lines from the end.
     * @return The byte position of the first of them; the file's size for none, its start when it
     *     holds fewer.
     */
    static long startOfLast(Path log, int lines) {
        try (java.nio.channels.FileChannel file = opened(log)) {
            return LogPages.startOfLast(LogPages.of(file), lines);
        } catch (java.io.IOException ex) {
            return 0;
        }
    }

    /**
     * Opens a log once for one read, never through a link: {@link #logOf} looked at the name
     * before, and a link put there since is refused rather than followed to a file elsewhere. The
     * size and the bytes are then those of what was opened.
     */
    private static java.nio.channels.FileChannel opened(final Path log) throws java.io.IOException {
        return java.nio.channels.FileChannel.open(
                log,
                java.nio.file.StandardOpenOption.READ,
                java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    static Chunk read(Path log, long from) {
        try (java.nio.channels.FileChannel file = opened(log)) {
            final LogPages.Bytes bytes = LogPages.of(file);
            final long size = bytes.end();
            final long start = size < from ? 0 : from;
            if (size == start) {
                return new Chunk(List.of(), List.of(), start, start);
            }
            final byte[] buffer = new byte[(int) Math.min(size - start, MAX_CHUNK)];
            bytes.read(start, buffer, buffer.length);
            // Counted in bytes, never by encoding decoded text again: a byte that is not UTF-8
            // decodes to a character that encodes longer, and the position then lay past the
            // end of the file.
            int end = buffer.length - 1;
            while (end >= 0 && buffer[end] != '\n') {
                end--;
            }
            if (end < 0) {
                // A partial last line is left for the next read - unless the whole read was
                // one, which no later read could pass either: then it goes as it is.
                if (buffer.length < MAX_CHUNK) {
                    return new Chunk(List.of(), List.of(), start, start);
                }
                // Cut at the start of a character, never inside one: its rest is the next read's.
                final int cut = characterStart(buffer);
                return new Chunk(
                        List.of(
                                new String(
                                        buffer, 0, cut, java.nio.charset.StandardCharsets.UTF_8)),
                        List.of(start),
                        start,
                        start + cut);
            }
            final List<Long> starts = new java.util.ArrayList<>();
            starts.add(start);
            for (int i = 0; i < end; i++) {
                if (buffer[i] == '\n') {
                    starts.add(start + i + 1);
                }
            }
            final String text = new String(buffer, 0, end, java.nio.charset.StandardCharsets.UTF_8);
            return new Chunk(
                    List.of(text.split("\n", -1)), List.copyOf(starts), start, start + end + 1);
        } catch (java.io.IOException ex) {
            return new Chunk(List.of(), List.of(), from, from);
        }
    }

    /**
     * Returns where a run of bytes may be cut so that no UTF-8 character is split: its length when
     * its last character is whole, else where that character starts. Bytes that are no UTF-8 are
     * cut where they end.
     */
    static int characterStart(final byte[] bytes) {
        int lead = bytes.length - 1;
        while (lead > 0 && bytes.length - lead < 4 && (bytes[lead] & 0xC0) == 0x80) {
            lead--;
        }
        if (lead < 0) {
            return bytes.length;
        }
        final int first = bytes[lead] & 0xFF;
        final int size = first >= 0xF0 ? 4 : first >= 0xE0 ? 3 : first >= 0xC0 ? 2 : 1;
        return lead > 0 && lead + size > bytes.length ? lead : bytes.length;
    }
}
