package org.fuin.porelo.shield;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Holds a helper that entered a task's network until its starter confirmed the run it entered.
 *
 * <p>{@code nsenter} resolves the process id it is given when it starts, after its starter asked
 * whether the run goes on: a process that ended in between and whose id another task's process took
 * would be entered instead. A process id is not reused while its process lives, so a run that still
 * goes on once the helper joined is the run it joined. The helper says it joined with {@link
 * #JOINED}, holding nothing yet, and waits on its standard input; its starter asks the run then and
 * sends {@link #RELEASE} only when the run goes on. Anything else, or the input's end, ends the
 * helper before it listens, binds or records anything.
 */
public final class JoinGate {

    /**
     * The line a held helper writes on its standard output once it joined; it holds no quote, so a
     * stand-in can write it from a shell.
     */
    public static final String JOINED =
            "porelo: joined the network of the task, held until the starter confirms its run";

    /** The line a starter releases a helper with. */
    public static final String RELEASE = "release";

    /** What a helper that was not released says, before it ends with {@link #REFUSED}. */
    public static final String NOT_RELEASED =
            "the starter did not confirm the task's run after this helper entered it, so nothing"
                    + " was opened";

    /** The exit of a helper that was not released. */
    public static final int REFUSED = 69;

    /**
     * Why a helper was not released, and whether it is gone: a helper that did not end keeps its
     * record, so whatever cleans up still finds it.
     *
     * @param why Why it was not released.
     * @param ended Whether it and everything it started ended.
     */
    public record Refused(String why, boolean ended) {

        @Override
        public String toString() {
            return ended ? why : why + "; the helper did not end";
        }
    }

    /** How often a starter looks whether its helper joined. */
    private static final Duration POLL = Duration.ofMillis(50);

    /** The longest line a held helper reads. */
    private static final int LONGEST = 64;

    private JoinGate() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says that a helper joined and waits for its starter, reading its input byte by byte, so what
     * comes after the release stays unread.
     *
     * @param in The helper's standard input.
     * @param out Where {@link #JOINED} is written.
     * @return Whether the starter released it.
     * @throws IOException If the input cannot be read.
     */
    public static boolean held(final InputStream in, final PrintWriter out) throws IOException {
        out.println(JOINED);
        out.flush();
        final StringBuilder line = new StringBuilder();
        int read = in.read();
        while (read >= 0 && read != '\n' && line.length() <= LONGEST) {
            line.append((char) read);
            read = in.read();
        }
        return read == '\n' && RELEASE.contentEquals(line);
    }

    /**
     * Tells whether a helper wrote {@link #JOINED} in its log after this call: what the log held
     * before is never read as its line.
     *
     * @param log The log the helper's output is appended to.
     * @return What a starter asks.
     */
    public static BooleanSupplier inLog(final Path log) {
        long size;
        try {
            size = Files.exists(log) ? Files.size(log) : 0;
        } catch (final IOException ex) {
            size = 0;
        }
        final long from = size;
        return () -> {
            try {
                if (!Files.exists(log)) {
                    return false;
                }
                final byte[] all = Files.readAllBytes(log);
                if (all.length <= from) {
                    return false;
                }
                return new String(all, (int) from, all.length - (int) from, StandardCharsets.UTF_8)
                        .lines()
                        .anyMatch(JOINED::equals);
            } catch (final IOException ex) {
                return false;
            }
        };
    }

    /**
     * Waits until a helper joined, asks whether the run goes on, and releases it only when it does.
     * A helper that is not released is ended by its own handle, with everything it started.
     *
     * @param entry The run the helper was started for.
     * @param helper The helper, its standard input a pipe.
     * @param joined Whether it said it joined.
     * @param patience How long it has to join.
     * @param limits The factors the look again and an end follow.
     * @return Empty when released, otherwise why not and whether it ended.
     */
    public static Optional<Refused> release(
            final TaskEntry entry,
            final Process helper,
            final BooleanSupplier joined,
            final Duration patience,
            final LimitFactors limits) {
        final long deadline = System.nanoTime() + patience.toNanos();
        final Duration poll = limits.polling(POLL);
        while (!joined.getAsBoolean()) {
            if (!helper.isAlive()) {
                return refused(helper, limits, "it ended before it entered the task");
            }
            if (System.nanoTime() - deadline >= 0) {
                return refused(helper, limits, "it did not enter the task in time");
            }
            try {
                Thread.sleep(poll);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return refused(helper, limits, "its start was interrupted");
            }
        }
        final RunAnswer answer = entry.ask();
        if (answer != RunAnswer.RUNS) {
            return refused(
                    helper,
                    limits,
                    answer == RunAnswer.ENDED
                            ? "the task's run ended or is another run once it entered"
                            : "whether the task's run goes on could not be asked once it entered");
        }
        try {
            final OutputStream input = helper.getOutputStream();
            input.write((RELEASE + "\n").getBytes(StandardCharsets.UTF_8));
            input.flush();
        } catch (final IOException ex) {
            return refused(helper, limits, "it could not be released: " + ex.getMessage());
        }
        return Optional.empty();
    }

    /**
     * Waits until a program that cannot hold itself, started through a command {@link
     * TaskEntry#inNetwork} built, runs: {@code nsenter} starts it only once it joined, so a run
     * confirmed after this is the run it joined.
     *
     * @param started What was started.
     * @param command Its command, the entering prefix included.
     * @param patience How long it has to come up.
     * @param limits The factors the look again follows.
     * @return Whether the program runs; {@code false} when the start ended first or did not reach
     *     it in time.
     */
    public static boolean reached(
            final Process started,
            final java.util.List<String> command,
            final Duration patience,
            final LimitFactors limits) {
        return reached(started, command, patience, limits, JoinGate::namesOf);
    }

    /**
     * As {@link #reached(Process, java.util.List, Duration, LimitFactors)}, with how the names a
     * process runs as are read; a process whose names cannot be read is never taken for it.
     */
    static boolean reached(
            final Process started,
            final java.util.List<String> command,
            final Duration patience,
            final LimitFactors limits,
            final java.util.function.Function<ProcessHandle, java.util.List<String>> names) {
        final int net = command.indexOf("--net");
        final String program =
                net >= 0 && net + 1 < command.size() ? command.get(net + 1) : command.getFirst();
        final Path name = Path.of(program).getFileName();
        final long deadline = System.nanoTime() + patience.toNanos();
        final Duration poll = limits.polling(POLL);
        while (started.isAlive()) {
            final boolean runs =
                    java.util.stream.Stream.concat(
                                    java.util.stream.Stream.of(started.toHandle()),
                                    started.descendants())
                            .anyMatch(
                                    each ->
                                            names.apply(each).stream()
                                                    .map(found -> Path.of(found).getFileName())
                                                    .anyMatch(name::equals));
            if (runs) {
                return true;
            }
            if (System.nanoTime() - deadline >= 0) {
                return false;
            }
            try {
                Thread.sleep(poll);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static Optional<Refused> refused(
            final Process helper, final LimitFactors limits, final String why) {
        try {
            helper.getOutputStream().close();
        } catch (final IOException ex) {
            // Ended below either way.
        }
        return Optional.of(
                new Refused(
                        why,
                        HelperPid.end(
                                helper.toHandle(), limits.machines(HelperPid.GRACE), limits)));
    }

    /**
     * Returns the names a process runs as: its first argument, as {@code nsenter} gave it, and the
     * file of its executable, each where it can be read.
     */
    private static java.util.List<String> namesOf(final ProcessHandle process) {
        final java.util.List<String> names = new java.util.ArrayList<>();
        try {
            final byte[] line =
                    Files.readAllBytes(Path.of("/proc", String.valueOf(process.pid()), "cmdline"));
            int end = 0;
            while (end < line.length && line[end] != 0) {
                end++;
            }
            if (end > 0) {
                names.add(new String(line, 0, end, StandardCharsets.UTF_8));
            }
        } catch (final IOException ex) {
            // Unreadable: the executable is looked at alone.
        }
        process.info().command().ifPresent(names::add);
        return names;
    }
}
