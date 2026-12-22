package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.fuin.porelo.contracts.adapter.admin.AdminErrors;
import org.fuin.porelo.contracts.adapter.build.BuildErrors;
import org.fuin.porelo.contracts.adapter.directory.DirectoryErrors;
import org.fuin.porelo.contracts.adapter.review.ReviewErrors;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.wire.adapter.ContractFunctions;
import org.junit.jupiter.api.Test;

/** Holds the contracts a forge adapter may serve, and the refusals Porelo reads, to each other. */
class ForgeContractsTest {

    // Harm: a refusal Porelo knows and the contract does not is answered and never understood.
    @Test
    void everyRefusalAnAdapterCanAnswerIsAnErrorItsContractHas() {
        assertKnown(
                names(ForgeReviewRefused.Reason.values(), ForgeReviewRefused.Reason::wire),
                ReviewErrors::typed);
        assertKnown(
                names(ForgeDirectoryRefused.Reason.values(), ForgeDirectoryRefused.Reason::wire),
                DirectoryErrors::typed);
        assertKnown(
                names(ForgeAdminRefused.Reason.values(), ForgeAdminRefused.Reason::wire),
                AdminErrors::typed);
        assertKnown(
                names(BuildRefused.Reason.values(), BuildRefused.Reason::wire), BuildErrors::typed);
    }

    private static <T> List<String> names(final T[] reasons, final Function<T, String> wire) {
        return Arrays.stream(reasons).map(wire).toList();
    }

    private static void assertKnown(
            final List<String> names, final UnaryOperator<ContractException> typed) {
        final Map<String, Object> every =
                Map.of(
                        "retryAfter",
                        0,
                        "field",
                        "f",
                        "head",
                        "h",
                        "function",
                        "x",
                        "detail",
                        "d",
                        "message",
                        "m");
        for (final String name : names) {
            assertThat(typed.apply(new ContractException(name, 500, every)))
                    .as(name)
                    .isNotExactlyInstanceOf(ContractException.class);
        }
    }

    @Test
    void theDirectoryAndAdminServicesAreKnownAndEveryFunctionOfThemIsOptional() {
        assertThat(ForgeContracts.KNOWN).contains(ForgeContracts.DIRECTORY, ForgeContracts.ADMIN);
        assertThat(ContractFunctions.mandatory(ForgeContracts.DIRECTORY)).isEmpty();
        assertThat(ContractFunctions.mandatory(ForgeContracts.ADMIN)).isEmpty();
        assertThat(ForgeContracts.ADMIN.functions())
                .extracting(org.fuin.porelo.contracts.base.Function::name)
                .as("the administration service writes with the forge token alone")
                .containsExactlyInAnyOrder("deploy-keys", "repository-create");
    }

    @Test
    void theReviewServiceListsClosesAndForksAsOptionalFunctions() {
        for (final String function : List.of("list", "close", "fork")) {
            assertThat(ForgeContracts.REVIEW.function(function)).as(function).isNotNull();
            assertThat(ContractFunctions.mandatory(ForgeContracts.REVIEW)).doesNotContain(function);
        }
    }
}
