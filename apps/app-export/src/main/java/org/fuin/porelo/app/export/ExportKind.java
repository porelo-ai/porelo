package org.fuin.porelo.app.export;

import java.util.Set;
import org.fuin.porelo.app.base.EventLog;
import org.jspecify.annotations.Nullable;

/** What a person chooses to send. A line of the event log of any other kind is never sent. */
enum ExportKind {
    /** When a task was made, stopped and removed, and when its runs began and ended. */
    LIFECYCLE(
            "lifecycle",
            Set.of(
                    EventLog.TASK_CREATED,
                    EventLog.RUN_STARTED,
                    EventLog.RUN_ENDED,
                    EventLog.TASK_STOPPED,
                    EventLog.TASK_REMOVED)),

    /** What an ended run used. */
    NUMBERS("numbers", Set.of(EventLog.RUN_NUMBERS));

    private final String word;

    private final Set<String> lines;

    ExportKind(final String word, final Set<String> lines) {
        this.word = word;
        this.lines = lines;
    }

    /** The word a person writes. */
    String word() {
        return word;
    }

    /** Whether it holds the lines of a kind of the event log. */
    boolean holds(final String line) {
        return lines.contains(line);
    }

    /** The kind a word names, or {@code null}. */
    static @Nullable ExportKind named(final String word) {
        for (final ExportKind kind : values()) {
            if (kind.word.equals(word)) {
                return kind;
            }
        }
        return null;
    }
}
