package org.fuin.porelo.app.task;

import java.util.Objects;

/**
 * What a start's step came to.
 *
 * @param <O> What the step finds when the start goes on.
 */
sealed interface StepOutcome<O> {

    /**
     * The start goes on with what the step found.
     *
     * @param value What the step found.
     * @param <O> Its type.
     */
    record GoOn<O>(O value) implements StepOutcome<O> {

        /** Refuses a missing value. */
        public GoOn {
            Objects.requireNonNull(value, "value");
        }
    }

    /**
     * The step refused the start.
     *
     * @param refusal The refusal: its reason, its detail and whether nothing was made.
     * @param <O> The type of what the step would have found.
     */
    record Refused<O>(StartResult.Refused refusal) implements StepOutcome<O> {

        /** Refuses a missing refusal. */
        public Refused {
            Objects.requireNonNull(refusal, "refusal");
        }
    }

    /**
     * The start ends here without a task and without a refusal.
     *
     * @param result How it ended.
     * @param <O> The type of what the step would have found.
     */
    record Ended<O>(StartResult result) implements StepOutcome<O> {

        /** Refuses a missing result. */
        public Ended {
            Objects.requireNonNull(result, "result");
        }
    }
}
