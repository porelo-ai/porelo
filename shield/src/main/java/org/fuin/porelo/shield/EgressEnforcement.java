package org.fuin.porelo.shield;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.jspecify.annotations.Nullable;

/**
 * Enforces a task's network block: prepares its rules before its container is made, hands out a
 * handle to change them while it runs, says where what it refused is recorded, and probes the block
 * from inside.
 *
 * <p>Loading the prepared rules is not here. A hook of the runtime loads them as the container
 * starts, in a process of its own, so nothing that starts a task ever needs the container's
 * process.
 *
 * <p><strong>What a probe proves.</strong> That the block filters: from inside the task, the
 * probe's own connections and lookups are stopped while the way to this host's gate stays open. It
 * does not prove that every rule is right - a rule that allows too much for a destination the probe
 * does not try passes it. Comparing the loaded rules with the ones in memory is {@link
 * Enforced#verify}'s.
 */
public interface EgressEnforcement {

    /**
     * Returns what this machine must have for this enforcement to work, so a machine check can say
     * what is missing without knowing how the block is enforced.
     *
     * @return The requirements, in the order they are reported.
     */
    List<Requirement> requirements();

    /**
     * Writes what the runtime's hooks load into a task as it starts, before its container is made.
     *
     * @param state The task's state directory.
     * @param rules The task's rules.
     * @return Where the rules were written.
     * @throws IOException If they cannot be written.
     */
    Prepared prepare(Path state, EgressRules rules) throws IOException;

    /**
     * Rebuilds the handle of a running task, from the runtime's answer about its process: never
     * from a process id another process kept or a file holds.
     *
     * @param container The task's container.
     * @return The handle, or empty when the container is not running, which leaves nothing to
     *     change.
     * @throws EnforcementException If the container runs but its process cannot be found.
     */
    Optional<Enforced> enforced(String container);

    /**
     * Rebuilds the handle of one run of a task, by its mark: never of another run of the same name,
     * so what was decided for a run that ended applies to nothing.
     *
     * @param container The task's container, as what is said names it.
     * @param run The mark of the run.
     * @return The handle, or empty when that run has ended, which leaves nothing to change.
     * @throws EnforcementException If the runtime cannot say whether the run goes on.
     */
    Optional<Enforced> enforced(String container, RunMark run);

    /**
     * Returns where what the task's block refused is recorded, one event per line, as this
     * enforcement records it.
     *
     * @param container The task's container.
     * @return The record's file.
     */
    Path blocked(String container);

    /**
     * Probes a running task's block from inside.
     *
     * @param container The running task.
     * @param target Where the probe is pointed.
     * @param listening Told where the probe's listeners wait, before it runs.
     * @return Whether it held, reached something, or could not be read.
     */
    ProbeResult probe(String container, TaskNetwork.Target target, TaskNetwork.Listening listening);

    /**
     * Returns how long a probe may run at the most.
     *
     * @return The deadline.
     */
    Duration deadline();

    /**
     * Where a task's rules were written, and what they were written from, so the start that wrote
     * them compares the loaded rules with the same decision.
     *
     * @param rules The firewall's rules.
     * @param decided The rules the start decided.
     */
    record Prepared(Path rules, EgressRules decided) {}

    /** One thing an enforcement needs of the machine, with what fails without it. */
    sealed interface Requirement {

        /** When the thing is needed. */
        enum Need {
            /** For a task's block to load as its container starts. */
            BLOCK,
            /** To change a running task's block. */
            CHANGE
        }

        /**
         * Returns when it is needed.
         *
         * @return The need.
         */
        Need need();

        /**
         * A program the account runs by its name.
         *
         * @param need When it is needed.
         * @param name What a machine check calls it.
         * @param program How it is found: its name, run from the account's path.
         * @param consequence What fails without it, said after "not installed, so".
         * @param kernel The first kernel release that has what the program is to change, such as
         *     {@code 5.16}, or {@code null} where any will do.
         */
        record Program(
                Need need, String name, String program, String consequence, @Nullable String kernel)
                implements Requirement {

            /**
             * Constructor for a program any kernel will do for.
             *
             * @param need When it is needed.
             * @param name What a machine check calls it.
             * @param program How it is found: its name, run from the account's path.
             * @param consequence What fails without it, said after "not installed, so".
             */
            public Program(
                    final Need need,
                    final String name,
                    final String program,
                    final String consequence) {
                this(need, name, program, consequence, null);
            }
        }
    }
}
