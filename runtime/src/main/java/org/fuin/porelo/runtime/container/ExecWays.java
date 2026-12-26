package org.fuin.porelo.runtime.container;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.fuin.porelo.core.project.TaskRuntime;

/**
 * Says how a command is run in a container, by the runtime the container was made for, and keeps
 * the answer for each container: it cannot change while the container's id is the same. One is made
 * with a program's context and lives as long as the program.
 */
public final class ExecWays {

    /** Only an id is a key: the container behind a name can be another one the next time. */
    private static final Pattern ID = Pattern.compile("[0-9a-f]{64}");

    private final Function<TaskRuntime, ExecWay> ways;

    private final Map<String, ExecWay> known = new ConcurrentHashMap<>();

    /** Constructor for the runtimes Porelo runs tasks with, whose exec names users. */
    public ExecWays() {
        this(
                runtime ->
                        switch (runtime) {
                            case STANDARD, GVISOR -> ExecWay.NAMES_USERS;
                        });
    }

    /**
     * Constructor with another answer, for a test.
     *
     * @param ways The way of each runtime.
     */
    public ExecWays(final Function<TaskRuntime, ExecWay> ways) {
        this.ways = ways;
    }

    /**
     * Returns the way of a container that is about to be made.
     *
     * @param runtime The runtime it is made for.
     * @return Its way.
     */
    public ExecWay madeFor(final TaskRuntime runtime) {
        return ways.apply(runtime);
    }

    /**
     * Returns the way of a container that was made.
     *
     * @param container The container's id; a name is asked about every time.
     * @param recorded Asks which runtime was recorded for it. What it throws reaches the caller,
     *     and nothing is kept.
     * @return Its way.
     */
    public ExecWay of(final String container, final Supplier<TaskRuntime> recorded) {
        if (!ID.matcher(container).matches()) {
            return ways.apply(recorded.get());
        }
        return known.computeIfAbsent(container, id -> ways.apply(recorded.get()));
    }
}
