package org.fuin.porelo.testing;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.core.process.StepLog;

/**
 * This process's step log kept in memory while a test runs, and put back when it is closed. A line
 * is kept from its task on, without what differs from run to run.
 */
public final class StepLines implements AutoCloseable {

    private final List<String> lines = new CopyOnWriteArrayList<>();

    private final StepLog.Installed installed =
            StepLog.install(StepLog.of("porelo", line -> lines.add(kept(line))));

    /** Keeps the lines from here on. */
    public StepLines() {}

    /**
     * Returns the lines so far.
     *
     * @return Each as {@code task=<name> <step> start} or {@code task=<name> <step> end
     *     result=<result>}, in order.
     */
    public List<String> lines() {
        return List.copyOf(lines);
    }

    /**
     * Returns the two lines of one wait.
     *
     * @param task The task's name, or {@code -}.
     * @param step The step's name.
     * @param result Its result.
     * @return The start and the end.
     */
    public static List<String> pair(final String task, final String step, final String result) {
        return List.of(
                "task=" + task + " " + step + " start",
                "task=" + task + " " + step + " end result=" + result);
    }

    private static String kept(final String line) {
        return line.replaceAll("^.* (task=)", "$1").replaceAll(" ms=\\d+$", "");
    }

    @Override
    public void close() {
        installed.close();
    }
}
