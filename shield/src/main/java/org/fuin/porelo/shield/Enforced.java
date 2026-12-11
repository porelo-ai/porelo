package org.fuin.porelo.shield;

import java.nio.file.Path;
import java.util.List;

/**
 * A running task's block, as {@link EgressEnforcement#enforced} rebuilt it: bound to the container
 * and the instant its process started, so it never acts on a process that took the old one's id.
 *
 * <p>Every method that reaches into the task first checks that its process is still the one the
 * handle was made for, and fails closed with an {@link EnforcementException} when it is not.
 */
public interface Enforced {

    /**
     * Returns the container this handle acts on.
     *
     * @return Its id, or its name where the runtime gave no id.
     */
    String container();

    /**
     * Lets the task reach one destination more, at once and without restarting anything.
     *
     * @param destination The destination.
     * @throws EnforcementException If the task's process is not the one this handle was made for.
     * @throws RuntimeException If the change did not take effect.
     */
    void allow(Destination destination);

    /**
     * Takes one destination back. A connection already open runs to its end; only new ones are
     * stopped.
     *
     * @param destination The destination.
     * @throws EnforcementException If the task's process is not the one this handle was made for.
     * @throws RuntimeException If the change did not take effect.
     */
    void withdraw(Destination destination);

    /**
     * Compares the rules loaded in the task with the rules its start decided, held in memory.
     * Destinations allowed while it runs are not differences.
     *
     * @param rules The rules the task's start decided.
     * @return Each difference, empty when the loaded rules are those.
     * @throws EnforcementException If the task's process is not the one this handle was made for.
     */
    List<String> verify(EgressRules rules);

    /**
     * Compares the rules loaded in the task with the rules its start recorded in a file, as a
     * resume does, which decides no rules of its own. Destinations allowed while it runs are not
     * differences. The record is read before anything enters the task.
     *
     * @param recordedRules The ruleset the task's start wrote and its hook loaded.
     * @return Each difference, empty when the loaded rules are those.
     * @throws EnforcementException If the record is missing, cannot be read, or holds no table of
     *     Porelo's, or if the task's process is not the one this handle was made for.
     */
    List<String> verify(Path recordedRules);
}
