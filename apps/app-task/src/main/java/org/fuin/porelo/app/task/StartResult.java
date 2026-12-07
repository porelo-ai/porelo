package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * How a start ended, as a value: a caller knows why from the type and its reason, never from the
 * text it printed. The lines a person reads for one are made by {@link StartLines}.
 */
public sealed interface StartResult
        permits StartResult.Started,
                StartResult.BroughtBack,
                StartResult.Previewed,
                StartResult.Refused,
                StartResult.Failed,
                StartResult.Ended {

    /**
     * The exit code the start answers.
     *
     * @return The code.
     */
    int exitCode();

    /**
     * A task was made and its agent ran.
     *
     * @param exitCode The agent's run's own exit code.
     */
    record Started(int exitCode) implements StartResult {}

    /**
     * A task that existed was brought back and its agent ran.
     *
     * @param exitCode The agent's run's own exit code.
     */
    record BroughtBack(int exitCode) implements StartResult {}

    /** A dry run said what it would start, and nothing was made. */
    record Previewed() implements StartResult {

        /** {@inheritDoc} */
        @Override
        public int exitCode() {
            return 0;
        }
    }

    /**
     * The start was refused.
     *
     * @param reason Why.
     * @param detail What a person is told about it, each a line of its own, without Porelo's
     *     prefix.
     * @param nothingCreated Whether a person is told that nothing of the task was made.
     * @param given The name of the given file a screened start was refused for, or {@code null};
     *     never anything the file holds.
     */
    record Refused(
            StartRefusal reason,
            List<String> detail,
            boolean nothingCreated,
            @Nullable String given)
            implements StartResult {

        /**
         * A refusal that names no given file.
         *
         * @param reason Why.
         * @param detail The lines about it.
         * @param nothingCreated Whether nothing was made.
         */
        public Refused(
                final StartRefusal reason,
                final List<String> detail,
                final boolean nothingCreated) {
            this(reason, detail, nothingCreated, null);
        }

        /**
         * Keeps the detail as given.
         *
         * @param reason Why.
         * @param detail The lines about it.
         * @param nothingCreated Whether nothing was made.
         */
        public Refused {
            Objects.requireNonNull(reason, "a refusal has a reason");
            detail = List.copyOf(detail);
        }

        /** {@inheritDoc} */
        @Override
        public int exitCode() {
            return reason.exitCode();
        }
    }

    /**
     * The start failed after it began to make the task.
     *
     * @param reason Why.
     * @param detail What a person is told about it, each a line of its own, without Porelo's
     *     prefix.
     */
    record Failed(StartRefusal reason, List<String> detail) implements StartResult {

        /**
         * Keeps the detail as given.
         *
         * @param reason Why.
         * @param detail The lines about it.
         */
        public Failed {
            Objects.requireNonNull(reason, "a failure has a reason");
            detail = List.copyOf(detail);
        }

        /** {@inheritDoc} */
        @Override
        public int exitCode() {
            return reason.exitCode();
        }
    }

    /**
     * A part of the start that still says its own end as printed text ended it with this code.
     *
     * @param exitCode The code it answered.
     */
    record Ended(int exitCode) implements StartResult {}
}
