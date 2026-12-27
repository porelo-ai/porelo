package org.fuin.porelo.daemon;

import java.util.Map;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.jspecify.annotations.Nullable;

/**
 * Refuses a start, and the question whether one can be made, that uses an input of a function this
 * daemon does not offer. It judges the request alone, so nothing is read or made before it.
 */
final class StartInputs {

    /**
     * What the inputs are judged by.
     *
     * @param functions The functions the daemon offers.
     * @param marks The function each input belongs to.
     */
    record Parts(OfferedFunctions functions, Marks marks) {

        /**
         * Takes the contract's own marks.
         *
         * @param functions The functions the daemon offers.
         * @return The parts.
         */
        static Parts of(final OfferedFunctions functions) {
            return new Parts(functions, DaemonDocument.startMarks());
        }
    }

    /**
     * The function of each marked input, in the contract's order; an input without a mark is the
     * core's and in neither.
     *
     * @param start The inputs of {@code Start}.
     * @param canStart The inputs of {@code CanStart}.
     */
    record Marks(Map<String, String> start, Map<String, String> canStart) {}

    private final Parts parts;

    /**
     * Constructor.
     *
     * @param parts What the inputs are judged by.
     * @throws IllegalArgumentException When a mark names no function of the daemon.
     */
    StartInputs(final Parts parts) {
        OfferedFunctions.requireKnown(parts.marks().start().values());
        OfferedFunctions.requireKnown(parts.marks().canStart().values());
        this.parts = parts;
    }

    /**
     * Judges a start.
     *
     * @param asked What it asks.
     * @throws InvalidParameter Naming the first input, in the contract's order, whose function is
     *     not offered, or {@code noGate} where no gate is offered and the start would have one.
     */
    void judge(final StartRequest asked) {
        judge(asked, parts.marks().start());
    }

    /**
     * Judges the question whether a start can be made, as the start would be.
     *
     * @param asked What it asks.
     * @throws InvalidParameter As for a start.
     */
    void judge(final CanStartRequest asked) {
        judge(asked, parts.marks().canStart());
    }

    private void judge(final WireRecord asked, final Map<String, String> marks) {
        final Map<String, Object> given = asked.toDocument();
        if (Boolean.TRUE.equals(given.get("online"))) {
            // No start is made online yet, and none is taken silently as guarded.
            throw new InvalidParameter("online");
        }
        marks.forEach(
                (input, function) -> {
                    if (asksForSomething(given.get(input)) && !parts.functions().offers(function)) {
                        throw new InvalidParameter(input);
                    }
                });
        // A start that only reads, or takes every repository, has no gate to do without.
        if (!parts.functions().offers(OfferedFunctions.GATE)
                && !asksForSomething(given.get("noGate"))
                && !asksForSomething(given.get("readOnly"))
                && !asksForSomething(given.get("allRepositories"))) {
            throw new InvalidParameter("noGate");
        }
    }

    /** An empty list, map or text is given; only what is left out, null or false is not. */
    private static boolean asksForSomething(final @Nullable Object value) {
        return value != null && !Boolean.FALSE.equals(value);
    }
}
