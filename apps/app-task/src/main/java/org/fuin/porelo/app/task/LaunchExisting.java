package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * A task that was already there, and what bringing it back came to.
 *
 * @param container Container name.
 * @param project Name of the project it belongs to.
 * @param code Exit code: 0 when it is up again, a refusal otherwise.
 * @param action What Start did or refused with, in the contract's words - {@code RESUME}, {@code
 *     RERUN}, {@code RUNNING}, {@code NEEDS_VAULT} or {@code PREDATES_RESTART} - or {@code null}
 *     for a refusal that has no word there.
 * @param reason Why bringing it back was refused, or {@code null} when it was not refused; its exit
 *     code is {@code code}, and a caller needs no text to know why.
 */
public record LaunchExisting(
        String container,
        String project,
        int code,
        @Nullable String action,
        @Nullable StartRefusal reason) {

    /**
     * Constructor for a task brought back, or answered with a word of the contract.
     *
     * @param container Container name.
     * @param project Project name.
     * @param code Exit code.
     * @param action What Start did, or {@code null}.
     */
    public LaunchExisting(String container, String project, int code, @Nullable String action) {
        this(container, project, code, action, null);
    }

    /**
     * Keeps the answer whole.
     *
     * @param container Container name.
     * @param project Project name.
     * @param code Exit code.
     * @param action What Start did, or {@code null}.
     * @param reason Why it was refused, or {@code null}.
     * @throws IllegalArgumentException If the reason's exit code is not {@code code}.
     */
    public LaunchExisting {
        if (reason != null && code != reason.exitCode()) {
            throw new IllegalArgumentException(
                    "an answer's code is its reason's exit code: "
                            + reason
                            + " answers "
                            + reason.exitCode()
                            + ", not "
                            + code);
        }
    }

    /**
     * A refusal with its reason, answering the reason's exit code.
     *
     * @param container Container name.
     * @param project Project name.
     * @param reason Why.
     * @param action What the contract calls it, or {@code null}.
     * @return The answer.
     */
    static LaunchExisting refused(
            String container, String project, StartRefusal reason, @Nullable String action) {
        return new LaunchExisting(container, project, reason.exitCode(), action, reason);
    }
}
