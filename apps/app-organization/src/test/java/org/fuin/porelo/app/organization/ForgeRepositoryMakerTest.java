package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A project's repository made through the forge's adapter, the stub adapter standing in for it.
 * Harm guarded: a repository made public, one already there taken for the one made, an address that
 * is not the repository asked for pushed to, and a refusal read as something else.
 */
class ForgeRepositoryMakerTest {

    private static final URI FORGE = URI.create("https://forge.example");

    @TempDir Path directory;

    private StubAdapter stub;

    private Map<String, Object> answers;

    @BeforeEach
    void answering() throws IOException {
        stub = new StubAdapter(directory);
        answers = new LinkedHashMap<>();
        answers.put("token", StubAdapter.TOKEN);
        stub.answers(answers);
    }

    private ForgeRepositoryMaker maker() {
        return new ForgeRepositoryMaker(StubReader.FORGE, stub.admin());
    }

    @Test
    void theRepositoryIsMadePrivateAtTheForgeThroughItsAdapter() throws IOException {
        maker().make(FORGE, StubAdapter.ACCESS, "acme", "demo");

        assertThat(stub.calls())
                .containsExactly(
                        Map.of(
                                "call",
                                "CreateRepository",
                                "repository",
                                "acme/demo",
                                "private",
                                Boolean.TRUE,
                                "created",
                                Boolean.TRUE));
        assertThat(stub.recorded()).as("never the token").doesNotContain(StubAdapter.TOKEN);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldLoanKeepsItsWordsAndExitCodeAndMakesNothing(final int code) throws IOException {
        final var withheld =
                new org.fuin.porelo.build.api.LendingRefused("the forge loan is withheld", code);
        final ForgeRepositoryMaker maker =
                new ForgeRepositoryMaker(
                        StubReader.FORGE,
                        stub.admin(
                                address -> {
                                    throw withheld;
                                }));

        assertThatThrownBy(() -> maker.make(FORGE, StubAdapter.ACCESS, "acme", "demo"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            final var command =
                                    new picocli.CommandLine(
                                            picocli.CommandLine.Model.CommandSpec.create()
                                                    .name("test"));
                            command.setOut(new java.io.PrintWriter(java.io.Writer.nullWriter()));
                            command.setErr(new java.io.PrintWriter(java.io.Writer.nullWriter()));
                            assertThat(OrgOutput.refuse(command.getCommandSpec(), false, refused))
                                    .as("the command's exit code")
                                    .isEqualTo(code);
                        })
                .hasMessage("the forge loan is withheld");
        assertThat(stub.calls()).as("nothing is made").isEmpty();
    }

    @Test
    void anAddressNoTokenIsLentToIsRefusedBeforeTheAdapterIsStarted() {
        final ForgeRepositoryMaker maker =
                new ForgeRepositoryMaker(
                        StubReader.FORGE,
                        () -> {
                            throw new AssertionError("no adapter is started");
                        });

        assertThatThrownBy(
                        () ->
                                maker.make(
                                        URI.create("http://localhost:3000"),
                                        new org.fuin.porelo.build.api.ForgeAccess(
                                                "http://localhost:3000", StubAdapter.TOKEN),
                                        "acme",
                                        "demo"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY))
                .hasMessageContaining("no token is lent");
    }

    @Test
    void aRepositoryAlreadyThereIsAnsweredAsOneThatExists() throws IOException {
        answers.put("repositories", List.of("acme/demo"));
        stub.answers(answers);

        assertThatThrownBy(() -> maker().make(FORGE, StubAdapter.ACCESS, "acme", "demo"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.EXISTS);
                            assertThat(refused.getMessage())
                                    .contains("already holds a repository acme/demo")
                                    .doesNotContain("someone")
                                    .doesNotContain("cannot read");
                        });
    }

    @Test
    void anAddressThatIsNotTheRepositoryAskedForIsRefusedBeforeAnythingIsPushed() {
        // The stub answers at the api's host; asked for another forge, that is not the one.
        assertThatThrownBy(
                        () ->
                                maker().make(
                                                URI.create("https://other.example"),
                                                StubAdapter.ACCESS,
                                                "acme",
                                                "demo"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .contains("answered another repository than acme/demo")
                                    .doesNotContain("https://");
                        });
    }

    @ParameterizedTest
    @CsvSource({
        "https://forge.example/acme/demo, true",
        "https://FORGE.example/Acme/Demo.git, true",
        "https://forge.example:443/acme/demo, true",
        "https://forge.example/acme/demo2, false",
        "https://forge.example/evil/demo, false",
        "https://forge.example:8443/acme/demo, false",
        "http://forge.example/acme/demo, false",
        "https://forge.example/acme/demo?x=1, false"
    })
    void theAnsweredAddressMustBeTheRepositoryAtTheForge(final String url, final boolean right) {
        assertThat(ForgeRepositoryMaker.at(url, FORGE, "acme", "demo")).isEqualTo(right);
        assertThat(
                        ForgeRepositoryMaker.at(
                                url, URI.create("https://forge.example:443"), "acme", "demo"))
                .as("a forge named with https's own port is the same forge")
                .isEqualTo(right);
    }

    @ParameterizedTest
    @CsvSource({
        "CREDENTIAL_REFUSED, not-allowed",
        "NO_SUCH_ORGANIZATION, not-allowed",
        "WRITE_OUTCOME_UNKNOWN, cannot-say",
        "UNREACHABLE, cannot-say",
        "RATE_LIMITED, cannot-say"
    })
    void whatTheForgeRefusesIsAnsweredByWhatItRefused(final String refusal, final String reason)
            throws IOException {
        answers.put("adminRefuse", Map.of("reason", refusal));
        stub.answers(answers);

        assertThatThrownBy(() -> maker().make(FORGE, StubAdapter.ACCESS, "acme", "demo"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(reason);
                            assertThat(refused.getMessage()).doesNotContain(StubAdapter.TOKEN);
                        });
    }

    @Test
    void aWriteWhoseOutcomeIsUnknownSaysToAskAgainWithTheSameId() throws IOException {
        answers.put("adminRefuse", Map.of("reason", "WRITE_OUTCOME_UNKNOWN"));
        stub.answers(answers);

        assertThatThrownBy(() -> maker().make(FORGE, StubAdapter.ACCESS, "acme", "demo"))
                .hasMessageContaining("may have made the repository")
                .hasMessageContaining("same --id");
    }

    @Test
    void anAdapterThatMakesNoRepositoriesIsNamedWithoutItsWords() throws IOException {
        answers.put("leaveOut", List.of("repository-create"));
        stub.answers(answers);

        assertThatThrownBy(() -> maker().make(FORGE, StubAdapter.ACCESS, "acme", "demo"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getMessage())
                                    .contains("the forge adapter " + StubReader.FORGE)
                                    .doesNotContain(directory.toString());
                        });
        assertThat(stub.calls()).isEmpty();
    }
}
