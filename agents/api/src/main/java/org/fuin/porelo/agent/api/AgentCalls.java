package org.fuin.porelo.agent.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.wire.AdapterWords;
import org.jspecify.annotations.Nullable;

/** Makes a call to an agent and says in this library's words when it brought no result. */
final class AgentCalls {

    /**
     * One call.
     *
     * @param <T> What it answers.
     */
    @FunctionalInterface
    interface Asking<T extends @Nullable Object> {

        /**
         * Makes the call.
         *
         * @return The answer.
         * @throws CallFailedException If no whole answer came.
         */
        T ask() throws CallFailedException;
    }

    private AgentCalls() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Makes a call.
     *
     * @param <T> What it answers.
     * @param executable The agent, as a failure names it.
     * @param call The call's name, as a failure names it.
     * @param within How long it may take, as a failure names it; {@code null} for no limit.
     * @param asking The call.
     * @return The answer.
     * @throws AgentCallFailed If the agent answered an error, with its name, or if no whole answer
     *     came; the cause is a {@link TimeoutException} when it took too long.
     */
    static <T extends @Nullable Object> T asked(
            final Path executable,
            final String call,
            final @Nullable Duration within,
            final Asking<T> asking) {
        try {
            return asking.ask();
        } catch (ContractException ex) {
            throw new AgentCallFailed(
                    ex.error(),
                    ex.parameters().get("message") instanceof String said && !said.isBlank()
                            ? AdapterWords.shown(said)
                            : executable + " answered " + call + " with " + shown(ex.error()));
        } catch (CallFailedException ex) {
            throw failed(executable, call, within, ex);
        }
    }

    private static AgentCallFailed failed(
            final Path executable,
            final String call,
            final @Nullable Duration within,
            final CallFailedException ex) {
        return switch (ex.why()) {
            case ANSWER_DEADLINE, WHOLE_DEADLINE ->
                    new AgentCallFailed(
                            executable
                                    + " did not answer "
                                    + call
                                    + (within == null
                                            ? " in time"
                                            : " within " + InstalledAgent.seconds(within)),
                            new TimeoutException(call));
            case NOT_CONNECTED, WRONG_OWNER ->
                    new AgentCallFailed(executable + " could not be reached for " + call);
            case BROKEN_OFF, CLOSED ->
                    new AgentCallFailed(
                            executable + " ended the connection before it answered " + call);
            case TOO_LARGE, TOO_MANY_ANSWERS ->
                    new AgentCallFailed(
                            executable + " answered " + call + " with more than is taken");
            case UNREADABLE ->
                    new AgentCallFailed(executable + " answered " + call + " out of shape");
        };
    }

    private static String shown(final String text) {
        return AdapterWords.shown(text);
    }
}
