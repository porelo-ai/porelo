package org.fuin.porelo.agent.support;

import java.util.Set;
import java.util.stream.Stream;

/**
 * A configuration of {@link PiFamilyJsonFormatter} the family's members use, so a suite runs over
 * each and no event one of them silences can hide what the suite expects.
 *
 * @param name What the run is called.
 * @param ownSilent The events of the agent's own the formatter drops.
 */
record FormatterConfiguration(String name, Set<String> ownSilent) {

    /** The cost event the second member writes and drops. */
    static final String ADVISOR_COST = "advisor_cost_changed";

    /**
     * Returns every configuration a member uses: the default, and the one with the advisor's cost
     * event silent.
     *
     * @return The configurations.
     */
    static Stream<FormatterConfiguration> all() {
        return Stream.of(
                new FormatterConfiguration("default", Set.of()),
                new FormatterConfiguration("advisor cost silent", Set.of(ADVISOR_COST)));
    }

    /**
     * Returns a formatter of this configuration.
     *
     * @return The formatter.
     */
    PiFamilyJsonFormatter formatter() {
        return new PiFamilyJsonFormatter(ownSilent);
    }

    /**
     * Tells whether this configuration drops an event type of the agent's own.
     *
     * @param type The event type.
     * @return Whether it is dropped.
     */
    boolean silences(final String type) {
        return ownSilent.contains(type);
    }

    @Override
    public String toString() {
        return name;
    }
}
