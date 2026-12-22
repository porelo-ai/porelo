package org.fuin.porelo.agent.api;

import java.io.Serial;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * A call to an installed agent that brought no result: the agent answered an error, or no whole
 * answer came.
 */
public final class AgentCallFailed extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    private final @Nullable String errorName;

    /**
     * The agent answered an error.
     *
     * @param errorName The error's name in the contract.
     * @param message What the agent says of it.
     */
    public AgentCallFailed(final String errorName, final String message) {
        super(message);
        this.errorName = errorName;
    }

    /**
     * No whole answer came.
     *
     * @param message What went wrong.
     */
    public AgentCallFailed(final String message) {
        super(message);
        this.errorName = null;
    }

    /**
     * No whole answer came in time.
     *
     * @param message What went wrong.
     * @param late Says that it took too long.
     */
    public AgentCallFailed(final String message, final TimeoutException late) {
        super(message, late);
        this.errorName = null;
    }

    /**
     * Returns the error the agent answered.
     *
     * @return Its name, or {@code null} when no whole answer came.
     */
    public @Nullable String errorName() {
        return errorName;
    }
}
