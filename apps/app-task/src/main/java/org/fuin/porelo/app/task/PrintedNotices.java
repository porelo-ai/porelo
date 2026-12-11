package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A start's notices printed as a command line prints them: progress to its output, warnings and
 * refusals to its error writer, in the words {@link StartLines} makes. Under {@code --json} a
 * refusal or failure is also answered as one object on standard output, by {@link StartAnswer}.
 */
final class PrintedNotices implements StartNotices {

    private final PrintWriter out;

    private final PrintWriter err;

    private final @Nullable StartAnswer answer;

    /** The most lines said on the error stream that a refusal's detail is taken from. */
    static final int KEPT = 50;

    /**
     * The lines said on the error stream since the last blank notice, at most {@link #KEPT}, kept
     * for a refusal said before its end.
     */
    private final List<String> said = new ArrayList<>();

    /** What a printed text on the error stream holds of a line not ended yet. */
    private final StringBuilder begun = new StringBuilder();

    /**
     * Prints to two writers.
     *
     * @param out Progress.
     * @param err Warnings and refusals.
     */
    PrintedNotices(final PrintWriter out, final PrintWriter err) {
        this(out, err, null);
    }

    /**
     * Prints to two writers and answers a refusal or failure as one JSON object.
     *
     * @param out Progress.
     * @param err Warnings and refusals.
     * @param answer The answer under {@code --json}, or {@code null} without it.
     */
    PrintedNotices(
            final PrintWriter out, final PrintWriter err, final @Nullable StartAnswer answer) {
        this.out = out;
        this.err = err;
        this.answer = answer;
    }

    /** {@inheritDoc} */
    @Override
    public void notice(final Notice notice) {
        final PrintWriter to = notice.stream() == Notice.Stream.OUT ? out : err;
        if (answer != null && notice.kind() == Notice.Kind.BLANK) {
            // A blank notice ends what was said before it: a refusal after it is not about that.
            said.clear();
        } else if (answer != null && notice.stream() == Notice.Stream.ERR) {
            kept(notice);
        }
        if (notice.kind() == Notice.Kind.PRINTED) {
            printed(to, notice.stream(), notice.text());
            return;
        }
        if (notice.kind() == Notice.Kind.BLANK) {
            to.println();
            return;
        }
        for (final String line : StartLines.lines(notice)) {
            to.println(line);
        }
    }

    /**
     * Prints text as the part of the start that printed it would have: a line it ended with {@code
     * println}, so a writer that flushes on each line still does, and on the error stream flushed
     * as each such line was, and the start of a line as it came.
     */
    private void printed(final PrintWriter to, final Notice.Stream stream, final String text) {
        int from = 0;
        int end;
        while ((end = text.indexOf('\n', from)) >= 0) {
            to.println(text.substring(from, end));
            if (stream == Notice.Stream.ERR) {
                to.flush();
            }
            from = end + 1;
        }
        if (from < text.length()) {
            to.print(text.substring(from));
        }
    }

    /**
     * Keeps the lines a notice on the error stream says, as they are printed: the last {@link
     * #KEPT} of them.
     */
    private void kept(final Notice notice) {
        if (notice.kind() != Notice.Kind.PRINTED) {
            StartLines.lines(notice).forEach(this::keep);
            return;
        }
        begun.append(notice.text());
        int end;
        while ((end = begun.indexOf("\n")) >= 0) {
            keep(begun.substring(0, end));
            begun.delete(0, end + 1);
        }
    }

    /** Keeps one line, dropping the oldest beyond {@link #KEPT}. */
    private void keep(final String line) {
        said.add(line);
        if (said.size() > KEPT) {
            said.removeFirst();
        }
    }

    /** {@inheritDoc} */
    @Override
    public void ended(final StartResult result) {
        final java.util.List<String> lines = StartLines.lines(result);
        for (final String line : lines) {
            err.println(line);
        }
        err.flush();
        if (result instanceof StartResult.Refused refused) {
            answered(refused.reason(), refused.exitCode(), lines);
        } else if (result instanceof StartResult.Failed failed) {
            answered(failed.reason(), failed.exitCode(), lines);
        }
    }

    /**
     * Answers a refusal whose lines were said before its end, under {@code --json}; without it,
     * nothing.
     *
     * @param reason Why.
     * @param exit The exit code the start answers.
     */
    void refused(final StartRefusal reason, final int exit) {
        answered(reason, exit, List.of());
    }

    /**
     * Answers a refusal under {@code --json}: by its own lines, or when it has none, by the last
     * refusal said before it, the lines from its last {@code porelo:} block on the error stream.
     */
    private void answered(final StartRefusal reason, final int exit, final List<String> lines) {
        if (answer == null) {
            return;
        }
        answer.refused(reason, exit, lines.isEmpty() ? lastSaid() : lines);
    }

    /**
     * The last refusal said as notices: the trailing lines on the error stream from the first of
     * the {@code porelo:} lines they end with, each line after it a {@code porelo:} line or one
     * that goes on the line before it, indented.
     */
    private List<String> lastSaid() {
        int from = said.size();
        for (int i = said.size() - 1; i >= 0; i--) {
            final String line = said.get(i);
            if (line.startsWith(StartLines.PREFIX)) {
                from = i;
            } else if (line.isEmpty() || !Character.isWhitespace(line.charAt(0))) {
                break;
            }
        }
        return List.copyOf(said.subList(from, said.size()));
    }

    /** {@inheritDoc} */
    @Override
    public void flush() {
        out.flush();
        err.flush();
    }
}
