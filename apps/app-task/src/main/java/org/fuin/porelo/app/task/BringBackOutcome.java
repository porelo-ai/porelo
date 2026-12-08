package org.fuin.porelo.app.task;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * How bringing back an existing task ended: one case for each way it ends. {@link TaskLaunch} maps
 * an answered case onto the {@link LaunchExisting} its callers read, so what a person sees and what
 * the daemon answers do not change.
 *
 * <p>Named {@code BringBackOutcome} and not {@code BroughtBack}, which {@link
 * StartResult.BroughtBack} is already, for a start whose agent ran.
 */
sealed interface BringBackOutcome {

    /** The word the contract calls a run begun again in a container still up. */
    String RERUN = "RERUN";

    /** The word the contract calls a task that is, or already was, running. */
    String RUNNING = "RUNNING";

    /** The word the contract calls a task brought back whole. */
    String RESUME = "RESUME";

    /** The word the contract calls a task whose tokens are in a locked vault. */
    String NEEDS_VAULT = "NEEDS_VAULT";

    /** The word the contract calls a task a restart of the host left behind. */
    String PREDATES_RESTART = "PREDATES_RESTART";

    /**
     * There is no task to bring back: the start has to create it, or is refused by the launch
     * itself.
     */
    record NotThere() implements BringBackOutcome {}

    /** A task that was there, and what bringing it back came to. */
    sealed interface Answered extends BringBackOutcome {

        /**
         * Returns the task's container.
         *
         * @return The name; empty for a refusal before any task was named.
         */
        String container();

        /**
         * Returns the project the task belongs to.
         *
         * @return The name; empty for a refusal before any task was named.
         */
        String project();

        /**
         * Returns the exit code the answer carries.
         *
         * @return 0 when the task is up again, a refusal's exit code otherwise.
         */
        int code();

        /**
         * Returns the word the contract calls what Start did.
         *
         * @return The word, or {@code null} where the contract names none.
         */
        @Nullable String action();

        /**
         * Returns why bringing it back was refused.
         *
         * @return The reason, or {@code null} when it was not refused.
         */
        @Nullable StartRefusal reason();
    }

    /**
     * The task was brought back whole, or refused after its resume began.
     *
     * @param container Container name.
     * @param project Project name.
     * @param code Exit code of the resume.
     * @param reason Why the resume was refused, or {@code null} when it was not.
     */
    record Resume(String container, String project, int code, @Nullable StartRefusal reason)
            implements Answered {

        /** {@inheritDoc} */
        @Override
        public String action() {
            return RESUME;
        }
    }

    /**
     * The agent's run ended in a container still up, and starts again in it.
     *
     * @param container Container name.
     * @param project Project name.
     */
    record Rerun(String container, String project) implements Answered {

        /** {@inheritDoc} */
        @Override
        public int code() {
            return 0;
        }

        /** {@inheritDoc} */
        @Override
        public String action() {
            return RERUN;
        }

        /** {@inheritDoc} */
        @Override
        public @Nullable StartRefusal reason() {
            return null;
        }
    }

    /**
     * The task was up already, and a person goes into it or there was nothing to resume.
     *
     * @param container Container name.
     * @param project Project name.
     * @param code Exit code.
     * @param reason Why it was refused, or {@code null} when it was not.
     */
    record Running(String container, String project, int code, @Nullable StartRefusal reason)
            implements Answered {

        /** {@inheritDoc} */
        @Override
        public String action() {
            return RUNNING;
        }
    }

    /**
     * The task's tokens are in a vault that is locked, so it was not brought back.
     *
     * @param container Container name.
     * @param project Project name.
     * @param code Exit code.
     * @param reason Why it was refused, or {@code null} when it was not.
     */
    record NeedsVault(String container, String project, int code, @Nullable StartRefusal reason)
            implements Answered {

        /** {@inheritDoc} */
        @Override
        public String action() {
            return NEEDS_VAULT;
        }
    }

    /**
     * The machine restarted since the task last ran and what it needs was not kept.
     *
     * @param container Container name.
     * @param project Project name.
     * @param code Exit code.
     * @param reason Why it was refused, or {@code null} when it was not.
     */
    record PredatesRestart(
            String container, String project, int code, @Nullable StartRefusal reason)
            implements Answered {

        /** {@inheritDoc} */
        @Override
        public String action() {
            return PREDATES_RESTART;
        }
    }

    /**
     * Bringing it back was refused, and said once in the words of {@link StartLines}.
     *
     * @param container Container name.
     * @param project Project name.
     * @param reason Why.
     * @param action The word the contract calls the refusal by, or {@code null} for one it names
     *     none for.
     */
    record Refused(String container, String project, StartRefusal reason, @Nullable String action)
            implements Answered {

        /** Refuses a missing reason. */
        public Refused {
            Objects.requireNonNull(reason, "reason");
        }

        /** {@inheritDoc} */
        @Override
        public int code() {
            return reason.exitCode();
        }
    }

    /**
     * The resume ended with an outcome that has neither a word of the contract nor a refusal; a
     * resume gives none today, and the answer keeps what it carries.
     *
     * @param container Container name.
     * @param project Project name.
     * @param code Exit code.
     */
    record NotResumed(String container, String project, int code) implements Answered {

        /** {@inheritDoc} */
        @Override
        public @Nullable String action() {
            return null;
        }

        /** {@inheritDoc} */
        @Override
        public @Nullable StartRefusal reason() {
            return null;
        }
    }
}
