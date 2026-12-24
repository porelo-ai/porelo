package org.fuin.porelo.supervisor;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;

/** Writes the lines on what a task asked for, each whole whatever the task sent. */
final class TaskLog {

    private final Consumer<String> lines;

    private final Clock clock;

    TaskLog(Consumer<String> lines, Clock clock) {
        this.lines = lines;
        this.clock = clock;
    }

    /**
     * Writes {@code <UTC time> <what> <name> <outcome>}.
     *
     * @param what What was asked.
     * @param name The name, whose characters outside letters, digits, dot, hyphen and underscore
     *     are written {@code ?}.
     * @param outcome What became of it, whose characters outside printable ASCII are too.
     */
    void line(String what, String name, String outcome) {
        lines.accept(
                clock.instant().truncatedTo(ChronoUnit.SECONDS)
                        + " "
                        + what
                        + " "
                        + name.replaceAll("[^A-Za-z0-9._-]", "?")
                        + " "
                        + outcome.replaceAll("[^ -~]", "?"));
    }
}
