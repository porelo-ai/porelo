package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.List;

/**
 * The lines a person reads for a start's notices and its end: the one place their words are
 * written, so a command line and the daemon say the same.
 */
public final class StartLines {

    /** What every line about a refusal begins with. */
    static final String PREFIX = "porelo: ";

    /** The line that ends a refusal before anything of the task exists. */
    public static final String NOTHING_CREATED = PREFIX + "nothing was created";

    private StartLines() {}

    /**
     * The lines of a notice.
     *
     * @param notice The notice.
     * @return Its lines, each without its end; for printed text, which comes as it was written, the
     *     lines it holds, the last one even when it is not ended yet.
     */
    public static List<String> lines(final Notice notice) {
        return switch (notice.kind()) {
            case SAID, WARNING ->
                    notice.text().isEmpty() ? List.of("") : notice.text().lines().toList();
            case BLANK -> List.of("");
            case PRINTED -> notice.text().lines().toList();
        };
    }

    /**
     * The lines a start's end prints on the error stream.
     *
     * @param result How it ended.
     * @return Its lines, in order, each without its end; none for a start that ended without a word
     *     of its own.
     */
    public static List<String> lines(final StartResult result) {
        return switch (result) {
            case StartResult.Refused refused -> {
                final List<String> lines = prefixed(refused.detail());
                if (refused.nothingCreated()) {
                    lines.add(NOTHING_CREATED);
                }
                yield List.copyOf(lines);
            }
            case StartResult.Failed failed -> List.copyOf(prefixed(failed.detail()));
            case StartResult.Started started -> List.of();
            case StartResult.BroughtBack back -> List.of();
            case StartResult.Previewed previewed -> List.of();
            case StartResult.Ended ended -> List.of();
        };
    }

    private static List<String> prefixed(final List<String> detail) {
        final List<String> lines = new ArrayList<>(detail.size() + 1);
        for (final String each : detail) {
            // A detail of several lines prints as it always did: the prefix on its first line; a
            // line that begins with a space goes on with the line before it, as printed.
            lines.addAll((each.startsWith(" ") ? each : PREFIX + each).lines().toList());
        }
        return lines;
    }
}
