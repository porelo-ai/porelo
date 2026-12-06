package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds {@link ForgeContracts#KNOWN} to the interface descriptions the jar carries: each service's
 * functions cover exactly the methods its description declares, and the description is one a server
 * serves under the service's interface.
 */
class ForgeContractsDescriptionTest {

    @TempDir Path directory;

    @Test
    void everyKnownServiceCoversExactlyTheMethodsItsDescriptionDeclares() {
        for (final ServiceContract contract : ForgeContracts.KNOWN) {
            final String idl = BuildServer.idl(contract.varlinkInterface());
            assertThat(
                            Pattern.compile("(?m)^method (\\w+)\\(")
                                    .matcher(idl)
                                    .results()
                                    .map(match -> match.group(1))
                                    .toList())
                    .as("the methods %s declares", contract.varlinkInterface())
                    .containsExactlyInAnyOrderElementsOf(
                            contract.functions().stream()
                                    .flatMap(function -> function.methods().stream())
                                    .distinct()
                                    .toList());
            assertThat(idl)
                    .as("%s has a typed refusal for an optional function", contract.name())
                    .contains("error NotSupported(function: string)")
                    .doesNotContain("DRAFT");
        }
    }

    @Test
    void everyRefusalAnAdapterCanAnswerIsAnErrorItsDescriptionDeclares() {

        // The wire does not check an error's name against the description, so a refusal the
        // Java side knows and the description leaves out would reach a caller undeclared.
        assertDeclared(
                ForgeContracts.REVIEW,
                java.util.Arrays.stream(ForgeReviewRefused.Reason.values())
                        .map(ForgeReviewRefused.Reason::wire)
                        .toList());
        assertDeclared(
                ForgeContracts.DIRECTORY,
                java.util.Arrays.stream(ForgeDirectoryRefused.Reason.values())
                        .map(ForgeDirectoryRefused.Reason::wire)
                        .toList());
        assertDeclared(
                ForgeContracts.ADMIN,
                java.util.Arrays.stream(ForgeAdminRefused.Reason.values())
                        .map(ForgeAdminRefused.Reason::wire)
                        .toList());
        assertDeclared(
                ForgeContracts.ISSUES,
                java.util.Arrays.stream(ForgeIssuesRefused.Reason.values())
                        .map(ForgeIssuesRefused.Reason::wire)
                        .toList());
    }

    private static void assertDeclared(final ServiceContract contract, final List<String> names) {
        final List<String> declared =
                Pattern.compile("(?m)^error (\\w+)\\(")
                        .matcher(BuildServer.idl(contract.varlinkInterface()))
                        .results()
                        .map(match -> match.group(1))
                        .toList();
        assertThat(declared).as("the errors %s declares", contract.name()).containsAll(names);
    }

    @Test
    void theDirectoryAndAdminServicesAreKnownAndEveryFunctionOfThemIsOptional() {
        assertThat(ForgeContracts.KNOWN).contains(ForgeContracts.DIRECTORY, ForgeContracts.ADMIN);
        assertThat(ForgeContracts.DIRECTORY.varlinkInterface())
                .isEqualTo("org.fuin.porelo.Directory1");
        assertThat(ForgeContracts.ADMIN.varlinkInterface()).isEqualTo("org.fuin.porelo.Admin1");
        assertThat(ForgeContracts.DIRECTORY.mandatory()).isEmpty();
        assertThat(ForgeContracts.ADMIN.mandatory()).isEmpty();
        assertThat(
                        ForgeContracts.ADMIN.functions().stream()
                                .map(ServiceContract.Function::name)
                                .toList())
                .as("the administration service writes with the forge token alone")
                .containsExactly("deploy-keys", "repository-create");
    }

    @Test
    void theReviewServiceListsClosesAndForksAsOptionalFunctions() {
        for (final String function : List.of("list", "close", "fork")) {
            assertThat(ForgeContracts.REVIEW.knows(function)).as(function).isTrue();
            assertThat(ForgeContracts.REVIEW.mandatory()).doesNotContain(function);
        }
    }

    @Test
    void everyDescriptionIsOneAServerServesUnderItsInterface() {
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("d.sock"), "org.fuin.porelo.Test")) {
            for (final ServiceContract contract : ForgeContracts.KNOWN) {
                assertThatCode(
                                () ->
                                        server.serving(
                                                contract.varlinkInterface(),
                                                BuildServer.idl(contract.varlinkInterface())))
                        .as("%s declares its own interface", contract.varlinkInterface())
                        .doesNotThrowAnyException();
            }
        }
    }
}
