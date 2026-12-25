package org.fuin.porelo.app.task;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.fuin.porelo.app.cli.TerminalText;
import org.jspecify.annotations.Nullable;

/**
 * Shows what an agent printed as the agent itself words it, from a log that may still grow: whole
 * lines alone are handed to the agent, and what it answers reaches the terminal with its control
 * characters written out.
 */
final class AgentLogText {

    /** The most bytes of one line; a longer one is named, not shown. */
    static final int MOST_LINE = RunFollower.MOST_WHOLE;

    /** After how many looks without anything more a line without its end is shown. */
    static final int QUIET = 10;

    private static final int PIECE = 64 * 1024;

    /** How many bytes of lines are handed to the agent at once. */
    private static final int BATCH = 128 * 1024;

    private final Path log;

    private final Function<List<String>, List<@Nullable String>> agent;

    private final PrintWriter out;

    private final PrintWriter err;

    private final List<String> lines = new ArrayList<>();

    private ByteArrayOutputStream line = new ByteArrayOutputStream();

    private int waiting;

    /** How long the line being read is, however much of it is kept. */
    private long length;

    private long position;

    private boolean shown;

    private boolean failed;

    private boolean late;

    /** Which file the log was at the last look. */
    private @Nullable Object file;

    /** How many looks in a row found nothing more. */
    private int quiet;

    /**
     * Constructor.
     *
     * @param log The log.
     * @param agent Answers each line as the agent shows it, or {@code null} for one it hides.
     * @param out Where the lines go.
     * @param err Where it is said, once, that the agent did not answer.
     */
    AgentLogText(
            final Path log,
            final Function<List<String>, List<@Nullable String>> agent,
            final PrintWriter out,
            final PrintWriter err) {
        this.log = log;
        this.agent = agent;
        this.out = out;
        this.err = err;
    }

    /**
     * Shows what the log has gained since the last call.
     *
     * @param last Whether nothing more is waited for, so a last line without its end is shown at
     *     once, not after {@link #QUIET} looks.
     * @return Whether anything was shown so far.
     * @throws IOException When the log cannot be read.
     */
    boolean show(final boolean last) throws IOException {
        if (Files.isRegularFile(log)) {
            // A run begins with a new file under the same name.
            final Object now =
                    Files.readAttributes(log, java.nio.file.attribute.BasicFileAttributes.class)
                            .fileKey();
            if (!Objects.equals(now, file)) {
                file = now;
                again();
            }
            try (RandomAccessFile open = new RandomAccessFile(log.toFile(), "r")) {
                read(open);
            }
        }
        if (length > 0 && (last || ++quiet >= QUIET)) {
            // Nothing more comes of it: the run ended without ending its last line.
            endLine();
        }
        hand();
        out.flush();
        return shown;
    }

    private void read(final RandomAccessFile open) throws IOException {
        final long size = open.length();
        if (size < position) {
            again();
        }
        if (size > position) {
            quiet = 0;
        }
        final byte[] piece = new byte[PIECE];
        open.seek(position);
        while (position < size) {
            final int got = open.read(piece, 0, (int) Math.min(PIECE, size - position));
            if (got <= 0) {
                return;
            }
            position += got;
            int from = 0;
            for (int i = 0; i < got; i++) {
                if (piece[i] == '\n') {
                    keep(piece, from, i);
                    endLine();
                    from = i + 1;
                }
            }
            keep(piece, from, got);
        }
    }

    /** Reads from the log's beginning. */
    private void again() {
        position = 0;
        nextLine();
    }

    private void keep(final byte[] piece, final int from, final int to) {
        length += to - from;
        if (length <= MOST_LINE) {
            line.write(piece, from, to - from);
        }
    }

    private void endLine() {
        if (length > MOST_LINE) {
            hand();
            out.println("(a line of " + length + " bytes is left out here)");
            shown = true;
        } else {
            if (waiting + length > BATCH) {
                hand();
            }
            lines.add(line.toString(StandardCharsets.UTF_8));
            // Its end too, or empty lines would count for nothing.
            waiting += (int) length + 1;
        }
        nextLine();
    }

    private void nextLine() {
        // A new one: a long line's memory is given back.
        line = new ByteArrayOutputStream();
        length = 0;
    }

    private void hand() {
        if (lines.isEmpty()) {
            return;
        }
        for (final String each : worded(List.copyOf(lines))) {
            if (each != null) {
                out.println(TerminalText.lines(each));
                shown = true;
            }
        }
        lines.clear();
        waiting = 0;
    }

    private List<@Nullable String> worded(final List<String> raw) {
        if (late) {
            return new ArrayList<>(raw);
        }
        try {
            return agent.apply(raw);
        } catch (final RuntimeException ex) {
            // Not asked again: each batch would wait as long.
            late = ex.getCause() instanceof java.util.concurrent.TimeoutException;
            if (!failed) {
                failed = true;
                err.println(
                        "porelo: the agent did not put its output into words, so it is shown as it"
                                + " came: "
                                + ex.getMessage());
                err.flush();
            }
            return new ArrayList<>(raw);
        }
    }
}
