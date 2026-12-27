package org.fuin.porelo.app.task;

import static java.nio.file.StandardOpenOption.APPEND;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.SignedInForge;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A start that asks for a person's sign-in. Harm: a task is made that cannot read, or its broker is
 * started without the limit it was lent under.
 */
class TaskLoansTest {

    private static final String TASK = "porelo-shop-example";

    @TempDir Path dir;

    private SignedInForge forge;

    private Path projectFile;

    private java.net.ServerSocket broker;

    private final List<Process> standIns = new ArrayList<>();

    private final StringWriter said = new StringWriter();

    @BeforeEach
    void project() throws Exception {
        forge = new SignedInForge(dir.resolve("home"));
        projectFile = dir.resolve("project.yml");
        Files.writeString(
                projectFile,
                """
                project: {name: shop, security_class: guarded}
                image: {from: 'ubuntu:24.04'}
                """);
        broker = new java.net.ServerSocket(0, 5, java.net.InetAddress.ofLiteral("127.0.0.1"));
    }

    @AfterEach
    void end() throws Exception {
        broker.close();
        standIns.forEach(Process::destroyForcibly);
    }

    private StartCredentialChecks.Verdict asked(final TaskMode mode) {
        final LaunchRequest request =
                LaunchRequest.builder()
                        .task("example")
                        .projectFile(projectFile)
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(mode)
                        .repository("shop")
                        .credentials(Map.of("reads", SignedInForge.INSTANCE))
                        .build();
        final StartCredentialChecks checks =
                new StartCredentialChecks(
                        forge.context(),
                        forge.lending(),
                        () -> request,
                        () -> {
                            throw new AssertionError("the agent's credential is not asked here");
                        },
                        () -> {
                            throw new AssertionError("the wiring is not asked here");
                        },
                        () -> Offer.NOBODY,
                        Optional::empty,
                        () -> false,
                        project -> TASK,
                        agent -> List.of(),
                        agent -> "");
        return checks.otherCredentialsRefusal(ProjectReader.plain().read(projectFile), mode);
    }

    @ParameterizedTest
    @EnumSource(TaskMode.class)
    void anAskedLoanThatCannotBeUsedRefusesTheStartInEveryModeWithTheLineToRun(final TaskMode mode)
            throws Exception {
        final StartCredentialChecks.Verdict none = asked(mode);

        assertThat(none.refused()).as("%s without a record", mode).isNotNull();
        assertThat(none.refused().reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(none.refused().detail().getFirst())
                .contains(
                        "credential 'reads'",
                        "porelo credentials sign-in --instance " + SignedInForge.INSTANCE);
        assertThat(none.refused().detail()).contains("nothing was created");

        forge.signedIn(SignedInForge.record("robin-forge", "https://forge.example/"));
        assertThat(asked(mode).refuses()).as("%s signed in", mode).isFalse();

        forge.context().vaultSession().forgetAll();
        assertThat(asked(mode).refused().reason()).isEqualTo(StartRefusal.VAULT_LOCKED);
    }

    private Destination lent() throws Exception {
        forge.signedIn(SignedInForge.record("robin-forge", "https://forge.example/"));
        return Destination.lent(forge.lending().find(SignedInForge.INSTANCE));
    }

    private Process standIn(final Path state) throws java.io.IOException {
        HelperPid.record(state.resolve("vault.pid"));
        Files.writeString(state.resolve("vault.token"), "porelo_first");
        if (Files.isDirectory(state.resolve("routes"))) {
            Files.writeString(state.resolve("routes").resolve("reads.token"), "porelo_reads");
        }
        final Process begun = new ProcessBuilder("sleep", "60").start();
        standIns.add(begun);
        return begun;
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theBrokerIsToldWhatIsLentAndForWhatAndTheTaskGetsATokenOfItsOwn(final boolean alone)
            throws Exception {
        final PoreloContext context = forge.context();
        forge.entry("search", "search-marker");
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        final Map<String, Destination> extras = new LinkedHashMap<>();
        if (!alone) {
            extras.put(
                    "search",
                    new Destination("s", "S", "https://search.example", "X-Key", "", null));
        }
        extras.put("reads", lent());
        final List<List<String>> recorded = new ArrayList<>();
        final CredentialWiring wiring =
                new CredentialWiring(
                        context,
                        new CredentialChoice(context, null, null, null),
                        (name, command, environment, phase) -> recorded.add(command),
                        "example",
                        8,
                        null,
                        builder -> standIn(state));
        final PrintWriter sink = new PrintWriter(said, true);

        final CredentialWiring.CredentialPlumbing plumbing =
                wiring.startVault(
                        wiring.brokered(null, extras, null, sink, sink),
                        TASK,
                        broker.getLocalPort(),
                        sink,
                        sink);

        assertThat(plumbing).as("%s", said).isNotNull();
        assertThat(plumbing.environment())
                .containsEntry("PORELO_TOKEN_READS", alone ? "porelo_first" : "porelo_reads")
                .containsKey("PORELO_URL_READS");
        final String written =
                "robin-forge|"
                        + SignedInForge.record("robin-forge", "https://forge.example/").checksum()
                        + "|forge-a|https://forge.example/|"
                        + RecordLoan.SERVICE
                        + "|read|https://api.forge.example";
        assertThat(recorded.getFirst())
                .containsSequence("--credential", alone ? "reads" : "search")
                .containsSequence("--loan", "reads=" + written);
        assertThat(plumbing.environment().toString() + recorded + said)
                .doesNotContain(SignedInForge.TOKEN, SignedInForge.REFRESH, "search-marker");
        assertThat(
                        TaskLoans.recordedRefusal(
                                context,
                                new TaskHelpers(
                                        List.of(
                                                new TaskHelpers.Helper(
                                                        "vault",
                                                        recorded.getFirst(),
                                                        Map.of(),
                                                        TaskHelpers.BEFORE))),
                                state))
                .as("a resume finds the loan as it was made")
                .isNull();
    }

    /** Harm: a stopped task comes back and reads as a person who never lent it anything. */
    @Test
    void aStoppedTaskIsNotLentAnotherAccountsSignInUnderTheSameId() throws Exception {
        final RecordLoan loan = lent().loan();
        assertThat(resumed(loan)).as("as it was lent").isNull();

        forge.signedInAsAnother("robin-forge");

        final TaskLoans.Refused refused = resumed(loan);
        assertThat(refused).isNotNull();
        assertThat(refused.why()).contains("'reads'", "no longer the one", "start a new task");
    }

    private TaskLoans.Refused resumed(final RecordLoan loan) {
        return TaskLoans.recordedRefusal(
                forge.context(),
                new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "vault",
                                        List.of("porelo", "--loan", "reads=" + loan.written()),
                                        Map.of(),
                                        TaskHelpers.BEFORE))),
                dir);
    }

    private StartCheck.Result canStart(
            final StartCheck.Result rest, final Map<String, String> run) {
        return StartCheck.withCredentials(forge.context(), rest, projectFile, run, forge.lending());
    }

    /** Harm: an interface offers a start that Start refuses, or hides one that would go. */
    @Test
    void canStartAnswersALoanAsTheStartDoes() throws Exception {
        final Map<String, String> run = Map.of("reads", SignedInForge.INSTANCE);
        final StartCheck.Result ready =
                new StartCheck.Result(StartCheck.Outcome.READY, "asker", "p", "provider-a", "");
        final StartCheck.Result keyless =
                new StartCheck.Result(
                        StartCheck.Outcome.CREDENTIAL_MISSING, "asker", "p", "provider-a", "none");

        for (final StartCheck.Result rest : List.of(ready, keyless)) {
            final StartCheck.Result none = canStart(rest, run);
            assertThat(none.outcome()).isEqualTo(StartCheck.Outcome.CREDENTIAL_UNUSABLE);
            assertThat(none.credential()).isEqualTo("reads");
            assertThat(none.detail())
                    .as("the start's own words")
                    .isEqualTo(asked(TaskMode.SHELL).refused().detail().getFirst())
                    .contains("porelo credentials sign-in --instance " + SignedInForge.INSTANCE);
        }

        forge.signedIn(SignedInForge.record("robin-forge", "https://forge.example/"));
        assertThat(canStart(ready, run)).isEqualTo(ready);
        assertThat(canStart(keyless, run)).isEqualTo(keyless);
        assertThat(StartCheck.undeclared(forge.context(), projectFile, run))
                .as("the daemon's Start asks this before the launch")
                .isNull();

        forge.context().vaultSession().forgetAll();
        assertThat(canStart(ready, run).outcome()).isEqualTo(StartCheck.Outcome.VAULT_LOCKED);
    }

    /** Harm: a loan takes a name or a variable that belongs to another credential. */
    @Test
    void aLoansNameIsCheckedAsEveryOtherOne() throws Exception {
        forge.signedIn(SignedInForge.record("robin-forge", "https://forge.example/"));
        final StartCheck.Result ready =
                new StartCheck.Result(StartCheck.Outcome.READY, "asker", "p", "provider-a", "");

        assertThat(canStart(ready, Map.of("../x", SignedInForge.INSTANCE)).detail())
                .contains("is no credential name");
        assertThat(canStart(ready, Map.of("porelo_mcp", SignedInForge.INSTANCE)).detail())
                .contains("porelo-mcp");
        Files.writeString(projectFile, "credentials: {reads: elsewhere}\n", APPEND);
        assertThat(canStart(ready, Map.of("reads", SignedInForge.INSTANCE)).detail())
                .contains("cannot point one of the project's elsewhere");
        assertThat(asked(TaskMode.SHELL).refused().detail().getFirst())
                .as("the start says the same")
                .contains("cannot point one of the project's elsewhere");
    }

    /** Harm: a task saved before its limit was goes on without one. */
    @Test
    void aStoppedTaskWhoseLoanIsNotRecordedWithItsBrokerIsRefused() throws Exception {
        lent();
        final Path state =
                Files.createDirectories(forge.context().paths().tasks().containerState(TASK));
        Files.writeString(
                state.resolve(TaskInventory.CREDENTIALS_FILE),
                "{\"reads\":\"" + SignedInForge.INSTANCE + "\"}");

        final TaskLoans.Refused refused =
                TaskLoans.recordedRefusal(
                        forge.context(),
                        new TaskHelpers(
                                List.of(
                                        new TaskHelpers.Helper(
                                                "vault",
                                                List.of("porelo", "--credential", "reads"),
                                                Map.of(),
                                                TaskHelpers.BEFORE))),
                        state);

        assertThat(refused).isNotNull();
        assertThat(refused.why()).contains("'reads'", "start a new task");
    }
}
