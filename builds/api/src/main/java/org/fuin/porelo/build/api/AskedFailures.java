package org.fuin.porelo.build.api;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * What the caller of a question is told when it failed. No text it is told holds the lent token,
 * and no cause is passed on, since a cause carries the adapter's text as it came.
 *
 * @param executable The adapter's executable, for the messages.
 * @param implementation The adapter's name.
 * @param service The service asked.
 * @param refusal The service's own refusals.
 * @param outcomeUnknown What a write whose outcome nobody knows is thrown as.
 */
record AskedFailures(
        Path executable,
        String implementation,
        String service,
        Refusal refusal,
        Supplier<RuntimeException> outcomeUnknown) {

    /** Turns an error of the contract into the refusal its caller knows. */
    @FunctionalInterface
    interface Refusal {

        /**
         * Returns the refusal.
         *
         * @param error The error's name in the contract.
         * @param said Its parameters, without the token.
         * @param token The lent token, or {@code null}.
         * @return The refusal, or {@code null} when the error is none of the contract's.
         */
        @Nullable RuntimeException of(
                String error, Map<String, Object> said, @Nullable String token);
    }

    /**
     * Returns what a call without a whole answer is thrown as.
     *
     * @param failure Why there is none.
     * @param token The lent token, or {@code null}.
     * @param write Whether the call changes something outside.
     * @return The outcome unknown for a write of which anything was sent, else a {@link
     *     BuildReaderException}.
     */
    RuntimeException unanswered(
            final CallFailedException failure, final @Nullable String token, final boolean write) {
        if (write && failure.written()) {
            return outcomeUnknown.get();
        }
        final String what =
                switch (failure.why()) {
                    case ANSWER_DEADLINE, WHOLE_DEADLINE -> " did not answer in time: ";
                    case TOO_MANY_ANSWERS -> " answered more often than is taken: ";
                    default -> " failed: ";
                };
        return new BuildReaderException(
                executable + what + AdapterText.shown(failure.getMessage(), token),
                noAnswer(failure));
    }

    /**
     * Tells whether a call failed because no whole answer came, rather than one that is broken.
     *
     * @param failure What the call, or the start before it, failed with.
     * @return Whether none came.
     */
    static boolean noAnswer(final Throwable failure) {
        return switch (failure) {
            case BuildReaderException told -> told.unanswered();
            case CallFailedException failed ->
                    switch (failed.why()) {
                        case TOO_MANY_ANSWERS, TOO_LARGE, UNREADABLE -> false;
                        case NOT_CONNECTED,
                                WRONG_OWNER,
                                BROKEN_OFF,
                                ANSWER_DEADLINE,
                                WHOLE_DEADLINE,
                                CLOSED ->
                                true;
                    };
            default -> false;
        };
    }

    /**
     * Returns what an answer nobody could read, or a question that broke off, is thrown as.
     *
     * @param failure What the question threw.
     * @param token The lent token, or {@code null}.
     * @param write Whether the call changes something outside.
     * @return The outcome unknown for a write, else a {@link BuildReaderException}.
     */
    RuntimeException unreadable(
            final RuntimeException failure, final @Nullable String token, final boolean write) {
        return write
                ? outcomeUnknown.get()
                : new BuildReaderException(
                        executable
                                + " gave an answer that could not be read: "
                                + AdapterText.shown(failure.getMessage(), token));
    }

    /**
     * Returns what an error the adapter answered is thrown as.
     *
     * @param failure The error.
     * @param token The lent token, or {@code null}.
     * @param write Whether the call changes something outside.
     * @return {@link FunctionNotSupported} for {@code NotSupported} naming its function; the
     *     contract's own refusal; a {@link BuildReaderException} for its {@code Failed}, by which
     *     the adapter says itself that the call failed; for an error in none of the contract's
     *     forms the outcome unknown for a write, else a {@link BuildReaderException}.
     */
    RuntimeException refused(
            final ContractException failure, final @Nullable String token, final boolean write) {
        final Map<String, Object> said = scrubbed(failure.parameters(), token);
        if (FunctionNotSupported.ERROR.equals(failure.error())
                && said.get("function") instanceof String function) {
            return new FunctionNotSupported(
                    implementation, service, AdapterText.shown(function, token));
        }
        final String name = AdapterText.shown(failure.error(), token);
        final String fault;
        try {
            final RuntimeException refused = refusal.of(failure.error(), said, token);
            if (refused != null) {
                return refused;
            }
            fault = " failed: " + AdapterText.shown(name + " " + said, token);
        } catch (BuildReaderException malformed) {
            if (write) {
                return outcomeUnknown.get();
            }
            return new BuildReaderException(
                    executable
                            + " answered "
                            + name
                            + " out of its shape: "
                            + AdapterText.shown(malformed.getMessage(), token));
        }
        return write && !(failure instanceof Failed)
                ? outcomeUnknown.get()
                : new BuildReaderException(executable + fault);
    }

    /** Copies the parameters without the token, leaving out those that are {@code null}. */
    private static Map<String, Object> scrubbed(
            final Map<?, ?> given, final @Nullable String token) {
        final Map<String, Object> clean = new LinkedHashMap<>();
        given.forEach(
                (name, value) -> {
                    if (value != null) {
                        clean.put(
                                AdapterText.scrubbed(String.valueOf(name), token),
                                scrubbed(value, token));
                    }
                });
        return clean;
    }

    private static Object scrubbed(final Object given, final @Nullable String token) {
        return switch (given) {
            case String text -> AdapterText.scrubbed(text, token);
            case Map<?, ?> members -> scrubbed(members, token);
            case List<?> entries -> {
                final List<Object> clean = new ArrayList<>();
                for (final Object each : entries) {
                    if (each != null) {
                        clean.add(scrubbed(each, token));
                    }
                }
                yield clean;
            }
            default -> given;
        };
    }
}
