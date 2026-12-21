package org.fuin.porelo.app.task;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.runtime.container.Guarantee;

/**
 * Compares what a container runtime keeps for every task with what Porelo counts on: every {@link
 * Guarantee}, for a new task and for one that comes back.
 *
 * <p>What is required does not depend on the project: one may set its memory or processor limit to
 * none, and the machine is checked before the project is read.
 */
final class RuntimeGuarantees {

    /** How the line that names the missing guarantees begins. */
    static final String MISSING =
            "this machine's container runtime does not give every task what Porelo counts on: ";

    private RuntimeGuarantees() {}

    /**
     * Says which required guarantees a runtime does not keep.
     *
     * @param kept What the runtime keeps.
     * @return One line naming each missing guarantee, or empty when it keeps every one.
     */
    static Optional<String> missing(final Set<Guarantee> kept) {
        final EnumSet<Guarantee> missing = EnumSet.allOf(Guarantee.class);
        missing.removeAll(kept);
        if (missing.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(
                MISSING
                        + missing.stream()
                                .map(RuntimeGuarantees::named)
                                .collect(Collectors.joining(", ")));
    }

    /**
     * Names a guarantee in the words of a refusal.
     *
     * @param guarantee The guarantee.
     * @return Its name.
     */
    static String named(final Guarantee guarantee) {
        return switch (guarantee) {
            case KEEPS_WORK_OVER_STOP -> "its work kept over a stop";
            case NO_NEW_PRIVILEGES -> "no new privileges";
            case CAPABILITIES_DROPPED -> "dropped capabilities";
            case PRIVATE_NETWORK -> "a private network";
            case REAPING_INIT -> "an init process that reaps";
            case MEMORY_LIMIT -> "a memory limit";
            case PROCESSOR_LIMIT -> "a processor limit";
            case PROCESS_LIMIT -> "a process limit";
        };
    }
}
