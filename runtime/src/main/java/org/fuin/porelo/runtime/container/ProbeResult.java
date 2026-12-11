package org.fuin.porelo.runtime.container;

/**
 * What a probe from inside a task showed about its network block: that it holds, that something it
 * must not reach was reached, or that nothing could be read.
 *
 * <p>Only {@link Holds} lets an agent's session come up. An answer that cannot be read is never
 * taken as one that holds.
 */
public sealed interface ProbeResult {

    /** Every check of the probe showed the block holding. */
    record Holds() implements ProbeResult {}

    /**
     * Something the task must not reach was reached from inside it.
     *
     * @param reached What was reached, as a person reads it: a destination, or a name and who
     *     answered it.
     */
    record Open(String reached) implements ProbeResult {}

    /**
     * Nothing could be read that shows the block holding.
     *
     * @param why Why: a tool that is missing, a timeout, an answer that cannot be read, a listener
     *     that was not shown to be up, or a way to the host that is not shown.
     */
    record Unreadable(String why) implements ProbeResult {}
}
