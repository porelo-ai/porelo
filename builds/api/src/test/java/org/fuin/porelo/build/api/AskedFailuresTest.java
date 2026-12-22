package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.adapter.issues.NotSupported;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.CallFailedException.Why;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What the caller of a question to an adapter is told when it failed. */
class AskedFailuresTest {

    /** A token as a caller lends it; a harmless marker. */
    private static final String TOKEN = "marker-token-value";

    private final RuntimeException unknown = new IllegalStateException("unknown");

    private final AskedFailures failures =
            new AskedFailures(
                    Path.of("/adapters/fake"),
                    "fake",
                    "ledger",
                    (error, said, token) ->
                            switch (error) {
                                case "Refused", "InvalidParameter", "NotSupported" ->
                                        new IllegalArgumentException(error + " " + said);
                                case "Misshapen" ->
                                        throw new BuildReaderException("no such " + TOKEN);
                                default -> null;
                            },
                    () -> unknown);

    // Harm: a write that may have been done reads as an ordinary failure and is made twice.
    @ParameterizedTest
    @EnumSource(Why.class)
    void aWriteThatWasSentAndHasNoWholeAnswerIsUnknownWhateverTheReason(final Why why) {
        assertThat(failures.unanswered(failed(why, true), TOKEN, true)).isSameAs(unknown);
    }

    // Harm: a write that never left is held for a person to look up what it did.
    @ParameterizedTest
    @EnumSource(Why.class)
    void aWriteOfWhichNothingWasSentIsAFailureOfTheAdapter(final Why why) {
        said(failures.unanswered(failed(why, false), TOKEN, true));
    }

    @ParameterizedTest
    @EnumSource(Why.class)
    void aReadWithoutAWholeAnswerIsAFailureOfTheAdapter(final Why why) {
        said(failures.unanswered(failed(why, true), TOKEN, false));
    }

    // Harm: a forge that is only slow is shown as one whose answers are broken.
    @ParameterizedTest
    @EnumSource(Why.class)
    void onlyAnAnswerThatCameIsOneThatCouldNotBeRead(final Why why) {
        assertThat(failures.unanswered(failed(why, true), TOKEN, false))
                .isInstanceOfSatisfying(
                        BuildReaderException.class,
                        failure ->
                                assertThat(failure.unanswered())
                                        .isEqualTo(
                                                !List.of(
                                                                Why.UNREADABLE,
                                                                Why.TOO_LARGE,
                                                                Why.TOO_MANY_ANSWERS)
                                                        .contains(why)));
    }

    // Harm: the adapter acted, answered something unreadable, and the write is made again.
    @Test
    void anAnswerNobodyCanReadIsUnknownForAWriteAndAFailureForARead() {
        final RuntimeException broke = new IllegalArgumentException("not " + TOKEN);

        assertThat(failures.unreadable(broke, TOKEN, true)).isSameAs(unknown);
        said(failures.unreadable(broke, TOKEN, false));
    }

    // Harm: a token the adapter puts in an error, however deep, reaches a message or a log.
    @Test
    void anErrorOfTheContractIsItsRefusalWithoutTheToken() {
        final Map<String, Object> parameters =
                Map.of("detail", List.of("said " + TOKEN, Map.of(TOKEN, TOKEN)));

        for (final boolean write : List.of(true, false)) {
            final RuntimeException refused =
                    failures.refused(
                            new ContractException("Refused", 403, parameters), TOKEN, write);

            assertThat(refused)
                    .as("the contract's own refusal, for a write too")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Refused {detail=[said [token], {[token]=[token]}]}")
                    .hasNoCause();
        }
    }

    @Test
    void anInvalidParameterIsHandedToTheContractLikeItsOwnErrors() {
        assertThat(failures.refused(new InvalidParameter("access.api"), TOKEN, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("InvalidParameter {parameter=access.api}");
    }

    // Harm: a missing capability reads as a missing function, and the caller stops using it all.
    @Test
    void notSupportedIsAMissingFunctionOnlyWhenItNamesOne() {
        assertThat(failures.refused(new NotSupported("execute", null, null), TOKEN, true))
                .isInstanceOfSatisfying(
                        FunctionNotSupported.class,
                        refused -> assertThat(refused.function()).isEqualTo("execute"));
        assertThat(failures.refused(new NotSupported(null, "color", null), TOKEN, true))
                .as("without a function it is the contract's own")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("NotSupported {capability=color}");
    }

    // Harm: an adapter that failed after it acted is asked to write again.
    @Test
    void anErrorInNoneOfTheContractsFormsIsUnknownForAWriteAndAFailureForARead() {
        for (final String error : List.of("Other", "Misshapen")) {
            final ContractException answered =
                    new ContractException(error, 500, Map.of("message", "said " + TOKEN));

            assertThat(failures.refused(answered, TOKEN, true)).as(error).isSameAs(unknown);
            said(failures.refused(answered, TOKEN, false));
        }
    }

    // Harm: an adapter that says why it failed is hidden behind an outcome nobody knows.
    @Test
    void theContractsOwnFailedIsAFailureOfTheAdapterForAWriteToo() {
        for (final boolean write : List.of(true, false)) {
            said(failures.refused(new Failed("broke at " + TOKEN), TOKEN, write));
        }
    }

    private static CallFailedException failed(final Why why, final boolean written) {
        return new CallFailedException(
                why, written, null, "broke at " + TOKEN, new IllegalStateException(TOKEN));
    }

    /** Holds a failure to naming the adapter, with neither the token nor a cause. */
    private static void said(final RuntimeException failure) {
        assertThat(failure)
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("/adapters/fake")
                .hasMessageContaining("[token]")
                .hasMessageNotContaining(TOKEN)
                .hasNoCause();
    }
}
