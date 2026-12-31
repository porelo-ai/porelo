package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests that a start brought back to an existing task, and the check of a new start's credentials,
 * answer why they refused as a value and say it as notices, so a caller needs no text to know. The
 * lines themselves are pinned by {@link StartExistingPinTest}.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class StartExistingReasonTest {

    private static final String CONTAINER = "porelo-p-work";

    private static final String STOPPED =
            CONTAINER + "\tExited (0)\t\t\tp\tguarded\tp\t\tc0ffeec0ffee\n";

    private static final String PROJECT =
            """
            project: {name: p, security_class: guarded}
            image: {from: 'ubuntu:24.04'}
            """;

    private final FakeCommandRunner runner =
            new FakeCommandRunner().answering("podman version", "5.8.1");

    private final List<Notice> notices = new ArrayList<>();

    private final List<StartResult> ended = new ArrayList<>();

    /**
     * What the next listings of the runtime's containers answer instead of the runner, one each in
     * order; the runner answers once they are used.
     */
    private final java.util.ArrayDeque<String> listings = new java.util.ArrayDeque<>();

    /**
     * Whether the runtime's names are asked next: the task listed as stopped has gone from the
     * runtime, and from the records of this machine, by then.
     */
    private boolean vanishing;

    private PoreloContext made;

    private final StartNotices recording =
            new StartNotices() {
                @Override
                public void notice(final Notice notice) {
                    notices.add(notice);
                }

                @Override
                public void ended(final StartResult result) {
                    ended.add(result);
                }
            };

    @Test
    void aRefusalOfAnExistingTaskIsAValueAndOneWarning(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).branch("feature/x").build())
                        .startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.TASK_KEPT_AS_MADE);
        assertThat(existing.code()).isEqualTo(StartRefusal.TASK_KEPT_AS_MADE.exitCode());
        assertThat(existing.container()).isEqualTo(CONTAINER);
        assertThat(existing.project()).isEqualTo("p");
        assertThat(notices)
                .containsExactly(
                        Notice.warning(
                                "porelo: "
                                        + CONTAINER
                                        + " was started with its branch, which stays as it was;"
                                        + " start a new task for another branch"));
        assertThat(ended).as("the end of the whole start is the launch's to say").isEmpty();
    }

    @Test
    void aStoppedUnattendedTaskWhoseCertificateEndedIsRefusedAtTheResume(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        runner.answering("container inspect", "c0ffeec0ffee");
        unattended(context);
        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                context.paths().tasks().taskRecord(CONTAINER),
                java.time.Instant.parse("2026-01-01T00:00:00Z"));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.CERTIFICATION_REFUSED);
        assertThat(said(dir)).contains("its certificate ended at 2026-01-01T00:00:00Z");
        assertThat(runner.lines())
                .as("nothing was started again")
                .noneMatch(line -> line.startsWith("podman start"));
    }

    @Test
    void aStoppedTaskWhoseCertificateHasNotEndedIsResumed(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        runner.answering("container inspect", "c0ffeec0ffee");
        unattended(context);
        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                context.paths().tasks().taskRecord(CONTAINER),
                java.time.Instant.now().plus(java.time.Duration.ofHours(1)));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isNotEqualTo(StartRefusal.CERTIFICATION_REFUSED);
    }

    @Test
    void aResumeClearsTheEndItsRecordKept(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
        runner.answering("container inspect", "c0ffeec0ffee");
        final Path record = context.paths().tasks().workRecord(CONTAINER);
        Files.createDirectories(record.getParent());
        Files.writeString(
                record,
                "{\"task\": \""
                        + CONTAINER
                        + "\", \"project\": \"p\", \"startedAt\": \"2026-01-01T00:00:00Z\","
                        + " \"endedAt\": \"2026-01-01T01:00:00Z\", \"end\": \"stopped\"}");

        LegacyTaskFixture.resolverAndProxy(context, CONTAINER);
        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.code()).as("it was resumed: %s", said(dir)).isZero();
        assertThat(new TaskRunRecords(context).current(CONTAINER))
                .as("a driven task brought back after a stop is open again")
                .containsEntry("endedAt", null)
                .containsEntry("end", null);
        assertThat(org.fuin.porelo.app.base.EventLog.of(context).entries(null))
                .as("its new run is told once")
                .extracting(line -> line.get("kind"))
                .containsOnlyOnce("run-started");
    }

    // Harm: a program that starts a stopped task cannot tell why its directory refused it, and asks
    // the person for something else.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aStoppedTaskWhoseDirectoryOfTheHostIsGoneOrReplacedSaysSo(
            final boolean replaced, @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        runner.answering("container inspect", "c0ffeec0ffee");
        runner.answering("GraphRoot", dir.resolve("storage/overlay").toString());
        runner.answering("RunRoot", dir.resolve("running").toString());
        LegacyTaskFixture.resolverAndProxy(context, CONTAINER);
        final Path shared = Files.createDirectory(dir.toRealPath().resolve("shared"));
        try (var pinned =
                org.fuin.porelo.app.taskstate.HostDirectories.of(context).open(shared.toString())) {
            pinned.take(231000, CONTAINER, java.time.Instant.EPOCH).made("c0ffeec0ffee");
        }
        Files.move(shared, shared.resolveSibling("moved"));
        if (replaced) {
            Files.createDirectory(shared);
        }

        final TaskLaunch launch = new TaskLaunch(context, request(dir).build());
        final LaunchExisting existing = launch.startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).as("%s", said(dir)).isEqualTo(StartRefusal.WRONG_USE);
        final var refused = java.util.Objects.requireNonNull(launch.hostDirectoryRefused());
        assertThat(refused.reason().name()).isEqualTo(replaced ? "REPLACED" : "NOT_THERE");
        assertThat(refused.getMessage()).contains(shared.toString());
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman start"));
    }

    /** The task's saved copy says its agent runs it with nobody attached. */
    private static void unattended(final PoreloContext context) throws IOException {
        Files.writeString(
                context.paths().tasks().taskRecord(CONTAINER).resolve(TaskProfile.FILE),
                "{\"version\": 1, \"mode\": \""
                        + TaskMode.UNATTENDED.wire()
                        + "\", \"startedAt\": \"2026-01-01T00:00:00Z\"}");
    }

    @Test
    void aRunningTaskIsRefusedAsRunningWithAContinuationLine(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED.replace("Exited (0)", "Up 4 minutes"));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.TASK_RUNNING);
        assertThat(existing.code()).isEqualTo(65);
        assertThat(existing.action()).isEqualTo("RUNNING");
        assertThat(notices)
                .containsExactly(
                        Notice.warning("porelo: " + CONTAINER + " is already running"),
                        Notice.warning(
                                "       go into it with 'porelo task attach " + CONTAINER + "'."));
    }

    @Test
    void aTaskGoneIntoAtATerminalIsNotRefused(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED.replace("Exited (0)", "Up 4 minutes"));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, true);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isNull();
        assertThat(existing.code()).isZero();
        assertThat(existing.action()).isEqualTo("RUNNING");
        assertThat(notices).isEmpty();
    }

    @Test
    void hooksThatAreNotRegisteredRefuseAsAMachineThatCannotRunTasks(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.MACHINE_UNSUPPORTED);
        assertThat(existing.code()).isEqualTo(69);
        assertThat(notices)
                .as("what it says and what it refuses with are notices of their own kinds")
                .containsExactly(
                        Notice.said("hooks     registered with podman, 6 files"),
                        Notice.warning(
                                "porelo: the hook descriptors name binaries that are not"
                                        + " installed, run 'porelo setup' again"));
    }

    @Test
    void aMissingRecordedProviderCredentialRefusesAsASignInNeeded(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        Files.writeString(
                Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER))
                        .resolve(TaskProfile.FILE),
                "{\"version\":5,\"agent\":\"example\",\"mode\":\"agent\","
                        + "\"provider\":\"anthropic\"}");

        final TaskLaunch launch =
                new TaskLaunch(context, request(dir).mode(TaskMode.AGENT).build());
        final LaunchExisting existing = launch.startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.SIGN_IN_NEEDED);
        assertThat(existing.code()).isEqualTo(69);
        assertThat(launch.credentialRefusal())
                .isEqualTo(new TaskLaunch.CredentialRefusal("example", false, null));
        assertThat(notices.getFirst())
                .isEqualTo(Notice.warning("porelo: the vault holds no credential for 'anthropic'"));
    }

    @Test
    void aStartTriedAgainAnswersItsOwnReasonNotTheCredentialRefusalOfTheAttemptBefore(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(
                context,
                "{\"version\":5,\"agent\":\"example\",\"mode\":\"agent\","
                        + "\"provider\":\"anthropic\"}");
        final TaskLaunch launch =
                new TaskLaunch(context, request(dir).mode(TaskMode.AGENT).build());
        assertThat(launch.startExisting(recording, false).reason())
                .isEqualTo(StartRefusal.SIGN_IN_NEEDED);
        assertThat(launch.credentialRefusal()).isNotNull();

        Files.writeString(dir.resolve("project.yml"), PROJECT + "credentials: {forge: nowhere}\n");
        final LaunchExisting again = launch.startExisting(recording, false);

        assertThat(again).isNotNull();
        assertThat(again.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(launch.credentialRefusal()).isNull();
    }

    @Test
    void theCredentialCheckTriedAgainAnswersItsOwnReasonNotTheOneOfTheAttemptBefore(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(
                context,
                "{\"version\":5,\"agent\":\"example\",\"mode\":\"agent\","
                        + "\"provider\":\"anthropic\"}");
        final TaskLaunch launch =
                new TaskLaunch(context, request(dir).mode(TaskMode.AGENT).build());
        assertThat(launch.startExisting(recording, false).reason())
                .isEqualTo(StartRefusal.SIGN_IN_NEEDED);

        Files.writeString(dir.resolve("project.yml"), PROJECT + "credentials: {forge: nowhere}\n");
        final var refused = launch.credentialsReady(recording);

        assertThat(refused).isPresent();
        assertThat(refused.orElseThrow().reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(launch.credentialRefusal()).isNull();
    }

    @Test
    void aStartWithNothingToCheckIsNotRefusedByItsCredentials(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);

        final TaskLaunch launch = new TaskLaunch(context, request(dir).dryRun(true).build());

        assertThat(launch.credentialsReady(recording)).isEmpty();
        assertThat(notices).isEmpty();
    }

    @Test
    void anUndeclaredDestinationRefusesTheCredentialsWithItsReason(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        Files.writeString(dir.resolve("project.yml"), PROJECT + "credentials: {forge: nowhere}\n");
        final TaskLaunch launch =
                new TaskLaunch(
                        context, request(dir).mode(TaskMode.UNATTENDED).prompt("work").build());

        final var refused = launch.credentialsReady(recording);

        assertThat(refused).isPresent();
        assertThat(refused.orElseThrow().reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(refused.orElseThrow().exitCode()).isEqualTo(launch.credentialCheckCode());
        assertThat(notices)
                .extracting(Notice::kind)
                .containsExactly(Notice.Kind.WARNING, Notice.Kind.WARNING);
        assertThat(notices.getFirst().text())
                .isEqualTo(
                        "porelo: the project names credential 'forge' for 'nowhere', and no"
                                + " destination or provider of that name is declared here");
        assertThat(notices.getLast().text())
                .startsWith("porelo: nothing was created; declare it in ");
    }

    @Test
    void aValueTheProjectDoesNotDeclareRefusesTheCredentialsAsWrongUse(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request(dir)
                                .parameters(
                                        Map.of("kind", new Parameters.Given("feature", "--set")))
                                .build());

        final var refused = launch.credentialsReady(recording);

        assertThat(refused).isPresent();
        assertThat(refused.orElseThrow().reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(launch.credentialCheckCode()).isEqualTo(64);
        assertThat(notices)
                .extracting(Notice::text)
                .containsExactly(
                        "porelo: no parameter 'kind' is declared; the project declares none",
                        "porelo: nothing was created");
    }

    @Test
    void aNameAnotherStartHoldsRefusesAsTheNameTaken(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        try (var claim =
                new TaskReservations(context).reserve("web", "x", "porelo-w_x", "first")) {}
        Files.writeString(
                dir.resolve("project.yml"),
                "project: {name: web-app, short: w, security_class: guarded}\n"
                        + "image: {from: 'ubuntu:24.04'}\n");

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).task("x").repository("web-app").build())
                        .startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.NAME_TAKEN);
        assertThat(existing.code()).isEqualTo(64);
        assertThat(existing.container()).isEqualTo("porelo-w_x");
        assertThat(notices).extracting(Notice::kind).containsOnly(Notice.Kind.WARNING);
    }

    @Test
    void partsThatBreakARuleRefuseAsBroken(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        RunPlace.recordParts(
                context.paths().tasks().taskRecord(CONTAINER),
                TaskParts.anothersWork(List.of(Right.PUSH)));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.PARTS_BROKEN);
        assertThat(existing.code()).isEqualTo(64);
        assertThat(notices.getFirst().text()).contains("StartRuleBroken: foreignWorkLeadsOut");
    }

    @Test
    void aTaskWithNoRecordOfItsPartsRefusesAsChangedRights(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        LegacyTaskFixture.record(context, CONTAINER, "p", "c0ffeec0ffee");
        runner.answering("ps", STOPPED);

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.RIGHTS_CHANGED);
        assertThat(existing.code()).isEqualTo(69);
        assertThat(notices.getFirst().text()).contains("it has no record of what it may do");
    }

    @Test
    void aRunWhoseEndCannotBeReadYetRefusesAsJustEnded(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(context, "{\"version\":5,\"agent\":\"example\",\"mode\":\"shell\"}");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        Files.writeString(state.resolve("task.log"), "ended\n");
        new TaskRunRecords(context)
                .started(CONTAINER, "p", null, java.util.Map.of(), "preview", null, "default");
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new RunLimit.Waiter(Integer.MAX_VALUE, 1L),
                new RunLimit.Run("aaaa", MachineBoot.current(), true));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.LAST_RUN_JUST_ENDED);
        assertThat(existing.code()).isEqualTo(75);
    }

    @Test
    void anEffortItsAgentNoLongerTakesRefusesAsTheEffortGone(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        stub(context);
        profile(
                context,
                "{\"version\":5,\"agent\":\""
                        + FixtureAgent.name()
                        + "\",\"mode\":\"shell\",\"effort\":\"high\"}");

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).as("said: %s", notices).isEqualTo(StartRefusal.EFFORT_GONE);
        assertThat(existing.code()).isEqualTo(64);
        assertThat(notices.getFirst().text()).contains("was started with effort 'high'");
    }

    @Test
    void aRepositoryTheProjectDoesNotNameRefusesAsWrongUse(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).repository("nowhere").build())
                        .startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(existing.code()).isEqualTo(64);
    }

    @Test
    void aDestinationNobodyDeclaredRefusesTheTaskComingBackAsACredentialRefusal(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        Files.writeString(dir.resolve("project.yml"), PROJECT + "credentials: {forge: nowhere}\n");

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).mode(TaskMode.UNATTENDED).build())
                        .startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(existing.code()).isEqualTo(69);
        assertThat(notices).extracting(Notice::kind).containsOnly(Notice.Kind.WARNING);
    }

    @Test
    void aSavedTaskWhoseTokensAreNotKeptRefusesAsPredatingTheRestart(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("porelo", "gate", "serve"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER)));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).isEqualTo(StartRefusal.TASK_PREDATES_RESTART);
        assertThat(existing.code()).isEqualTo(69);
        assertThat(existing.action()).isEqualTo("PREDATES_RESTART");
    }

    @Test
    void anAgentNobodyInstalledRefusesTheCredentialsAsACredentialRefusal(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final TaskLaunch launch =
                new TaskLaunch(context, request(dir).agentName("nowhere").build());

        final var refused = launch.credentialsReady(recording);

        assertThat(refused).isPresent();
        assertThat(refused.orElseThrow().reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
        assertThat(refused.orElseThrow().exitCode())
                .as("the agent cannot be had here, which answers 69, not the 2 of an agent refused")
                .isEqualTo(69)
                .isEqualTo(launch.credentialCheckCode());
    }

    @Test
    void aModelThatIsNotOneWordRefusesTheCredentialsAsAnAgentRefusal(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        stub(context);
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        request(dir).agentName(FixtureAgent.name()).model("two words").build());

        final var refused = launch.credentialsReady(recording);

        assertThat(refused).as("said: %s", notices).isPresent();
        assertThat(refused.orElseThrow().reason()).isEqualTo(StartRefusal.AGENT_REFUSED);
        assertThat(refused.orElseThrow().exitCode()).isEqualTo(2);
        assertThat(launch.credentialCheckCode()).isEqualTo(2);
    }

    @Test
    void aVaultThatStaysShutRefusesTheNameOfARetiredTaskAsNeedingTheVault(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        retiredAndVanishing(context);
        shutVault(context);

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).as("said: %s", notices).isEqualTo(StartRefusal.VAULT_NEEDED);
        assertThat(existing.code()).isEqualTo(77);
        assertThat(said(dir))
                .isEqualTo(
                        "porelo: the vault is locked; run 'porelo vault unlock' and start again\n"
                                + "porelo: nothing was created");
    }

    @Test
    void aVaultThatStaysShutRefusesAnAgentTaskWithoutConversationsAsLocked(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        retiredAndVanishing(context);
        shutVault(context);

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).mode(TaskMode.AGENT).build())
                        .startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason()).as("said: %s", notices).isEqualTo(StartRefusal.VAULT_LOCKED);
        assertThat(existing.code()).isEqualTo(69);
        assertThat(said(dir))
                .isEqualTo(
                        "porelo: the vault is locked; run 'porelo vault unlock' and start again\n"
                                + "porelo: nothing was created");
    }

    @Test
    void aLeftoverMailboxThatCannotBeDeletedRefusesTheNameOfARetiredTask(@TempDir final Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")),
                "root deletes from a directory without write permission");
        final PoreloContext context = context(dir);
        retiredAndVanishing(context);
        final org.fuin.porelo.app.mailbox.Mailbox mailbox =
                new org.fuin.porelo.app.mailbox.Mailbox(
                        context.paths().messaging().mailbox(CONTAINER));
        mailbox.create();
        Files.writeString(mailbox.accepted().resolve("marker"), "echo marker");
        Files.setPosixFilePermissions(
                mailbox.accepted(),
                java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
        final LaunchExisting existing;
        try {
            existing =
                    new TaskLaunch(context, request(dir).build()).startExisting(recording, false);
        } finally {
            Files.setPosixFilePermissions(
                    mailbox.accepted(),
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }

        assertThat(existing).isNotNull();
        assertThat(existing.reason())
                .as("said: %s", notices)
                .isEqualTo(StartRefusal.LEFTOVER_NOT_DELETED);
        assertThat(existing.code()).isEqualTo(70);
        assertThat(said(dir))
                .isEqualTo(
                        "porelo: could not delete the retired task's leftover mailbox; run 'porelo"
                                + " prune' and start again");
    }

    @Test
    void aTaskListedUnderAnotherProjectIsRefusedAsOfAnotherProject(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        // The listing that finds the task for the start says another project, the one the name is
        // read from before it and the one the reservation reads say this one's: the refusal is the
        // start's own, and no reservation's.
        listings.add(STOPPED);
        listings.add(STOPPED.replace("\tp\tguarded", "\tother\tguarded"));

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).as("said: %s", notices).isNotNull();
        assertThat(existing.reason())
                .as("said: %s", notices)
                .isEqualTo(StartRefusal.TASK_OF_ANOTHER_PROJECT);
        assertThat(existing.code()).isEqualTo(64);
        assertThat(said(dir))
                .isEqualTo(
                        "porelo: porelo-p-work is a task of project 'other', not of 'p': the two"
                                + " names meet. Give this task another name");
    }

    @Test
    void aLastRunWhoseEndCannotBeKeptRefusesTheStartAsNotKept(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        task(context, STOPPED);
        profile(context, "{\"version\":5,\"agent\":\"example\",\"mode\":\"shell\"}");
        final Path state =
                Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        new TaskRunRecords(context)
                .started(CONTAINER, "p", null, java.util.Map.of(), "preview", null, "default");
        RunLimit.started(
                state,
                30,
                java.time.Instant.now().minusSeconds(60),
                new RunLimit.Waiter(Integer.MAX_VALUE, 1L),
                new RunLimit.Run("aaaa", MachineBoot.current(), true));
        // Its client wrote the code it ended with; what keeps it then completes the task's work
        // record, which does not read.
        Files.writeString(RunLimit.exitFile(state, "aaaa"), "0");
        Files.writeString(context.paths().tasks().workRecord(CONTAINER), "echo marker");

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason())
                .as("said: %s", notices)
                .isEqualTo(StartRefusal.LAST_RUN_NOT_KEPT);
        assertThat(existing.code()).isEqualTo(70);
        assertThat(said(dir))
                .startsWith(
                        "porelo: what the last run of porelo-p-work left could not be kept, so it"
                                + " was not started: <dir>/state/porelo/work/porelo-p-work.json is no"
                                + " task record");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aWorkspaceThatCannotBeMovedToItsPinnedHeadRefusesTheStartAsNotReached(
            final boolean open, @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        LegacyTaskFixture.resolverAndProxy(context, CONTAINER);
        new RunPlace(TaskParts.anothersWork(List.of()), null, "work")
                .writeTo(context.paths().tasks().taskRecord(CONTAINER));
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
        runner.answering("container inspect", "c0ffeec0ffee");

        PlantedLog.store(context);
        if (open) {
            PlantedLog.open(context);
        }
        // The container's own output: one huge line, and one that acts on a terminal.
        final Path podman = dir.resolve("container-says");
        Files.writeString(
                podman,
                "#!/bin/sh\nhead -c 40000 /dev/zero | tr '\\0' x\n"
                        + "printf '\\nmarker-\\033[2Jhos\\007tile\\n'\n"
                        + PlantedLog.shell()
                        + "\nexit 1\n");
        podman.toFile().setExecutable(true);
        final String named = System.getProperty(org.fuin.porelo.runtime.Podman.NAMED);
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, podman.toString());
        final LaunchExisting existing;
        try {
            existing =
                    new TaskLaunch(context, request(dir).build()).startExisting(recording, false);
        } finally {
            if (named == null) {
                System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
            } else {
                System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, named);
            }
        }

        assertThat(existing).isNotNull();
        assertThat(existing.reason())
                .as("said: %s", notices)
                .isEqualTo(StartRefusal.RUN_PLACE_NOT_REACHED);
        assertThat(existing.code()).isEqualTo(69);
        final String said = said(dir);
        assertThat(said)
                .contains(
                        "porelo: the workspace /workspace of porelo-p-work could not be moved to"
                                + " the head its run was pinned to; ")
                .as("what acts on a terminal, or floods it, is gone")
                .doesNotContain("\u001b", "\u0007", "xxxxxxxx");
        if (open) {
            PlantedLog.assertSaidWithoutVaultValues(said);
            assertThat(said).contains("marker-hostile");
        } else {
            PlantedLog.assertNotShownWhileShut(said);
        }
    }

    @Test
    void aHelperThatDoesNotComeUpRefusesTheStartAsHelpersNotUp(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        installHooks(context);
        task(context, STOPPED);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "notes",
                                        List.of(dir.resolve("no-such-helper").toString()),
                                        Map.of(),
                                        TaskHelpers.BEFORE)))
                .writeTo(
                        Files.createDirectories(context.paths().tasks().containerState(CONTAINER)));
        runner.answering("container inspect", "c0ffeec0ffee");

        final LaunchExisting existing =
                new TaskLaunch(context, request(dir).build()).startExisting(recording, false);

        assertThat(existing).isNotNull();
        assertThat(existing.reason())
                .as("said: %s", notices)
                .isEqualTo(StartRefusal.HELPERS_NOT_UP);
        assertThat(existing.code()).isEqualTo(70);
        assertThat(said(dir))
                .contains(
                        "porelo: porelo-p-work was not resumed: 0 of 1 helpers came up, so it was"
                                + " stopped again with nothing of it left running");
    }

    @Test
    void everyResumeThatEndsWithACodeHasAReasonWithThatCode() {
        // The outcomes a resume of a task can end with; the others are a stop's or a removal's.
        for (final TaskControl.Outcome outcome :
                List.of(
                        TaskControl.Outcome.NOT_A_TASK,
                        TaskControl.Outcome.NO_CONTAINER,
                        TaskControl.Outcome.RUNTIME_UNREACHABLE,
                        TaskControl.Outcome.RESTART_UNSUPPORTED,
                        TaskControl.Outcome.GUARANTEE_MISSING,
                        TaskControl.Outcome.ALREADY_RUNNING,
                        TaskControl.Outcome.RESUMED,
                        TaskControl.Outcome.NO_HELPERS_RECORDED,
                        TaskControl.Outcome.HELPERS_INCOMPLETE,
                        TaskControl.Outcome.NOT_TAKEN_BACK,
                        TaskControl.Outcome.PREDATES_RESTART,
                        TaskControl.Outcome.NEEDS_VAULT,
                        TaskControl.Outcome.TOKENS_NOT_KEPT)) {
            final int code =
                    ResumeLines.render(
                            new TaskControl.Resumed(outcome, 0, 1, null, null, List.of()),
                            CONTAINER,
                            new PrintWriter(new StringWriter()),
                            new PrintWriter(new StringWriter()),
                            null);
            if (code != 0) {
                assertThat(TaskBringBack.resumeRefusal(outcome))
                        .as("the reason of %s, which answers %s", outcome, code)
                        .isNotNull()
                        .extracting(StartRefusal::exitCode)
                        .isEqualTo(code);
            }
        }
        assertThat(TaskBringBack.resumeRefusal(TaskControl.Outcome.NO_CONTAINER))
                .isEqualTo(StartRefusal.CONTAINER_GONE);
    }

    @Test
    void anAnswerWhoseCodeIsNotItsReasonsCodeIsRefused() {
        assertThatThrownBy(
                        () -> new LaunchExisting(CONTAINER, "p", 64, null, StartRefusal.NOT_SET_UP))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("NOT_SET_UP answers 69, not 64");
        assertThat(new LaunchExisting(CONTAINER, "p", 69, null, StartRefusal.NOT_SET_UP).code())
                .isEqualTo(69);
        assertThat(new LaunchExisting(CONTAINER, "p", 0, "RUNNING").reason()).isNull();
    }

    private static void profile(final PoreloContext context, final String json) throws IOException {
        Files.writeString(
                Files.createDirectories(context.paths().tasks().taskRecord(CONTAINER))
                        .resolve(TaskProfile.FILE),
                json);
    }

    private static void stub(final PoreloContext context) throws Exception {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final String name = FixtureAgent.name();
        final Path definition = agents.resolve(name + ".yaml");
        Files.copy(FixtureAgent.definition(), definition);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, name);
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + TaskRunCommandTest.PreviewAgent.class.getName()
                        + "' '"
                        + definition
                        + "' \"$@\"\n");
        executable.toFile().setExecutable(true);
    }

    private static LaunchRequest.Builder request(final Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        if (!Files.exists(file)) {
            Files.writeString(file, PROJECT);
        }
        return LaunchRequest.builder()
                .task("work")
                .projectFile(file)
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .mode(TaskMode.SHELL)
                .minutes(1)
                .repository("p");
    }

    /** Everything the start said, a line to a line, the test's folder named. */
    private String said(final Path dir) {
        return notices.stream()
                .map(Notice::text)
                .filter(text -> !text.equals("\n"))
                .collect(java.util.stream.Collectors.joining("\n"))
                .replace(dir.toString(), "<dir>");
    }

    private org.fuin.porelo.core.process.CommandResult run(
            final org.fuin.porelo.core.process.Command command) {
        if (!listings.isEmpty() && command.describe().contains("--no-trunc")) {
            return new org.fuin.porelo.core.process.CommandResult(command, 0, listings.poll(), "");
        }
        if (vanishing
                && command.describe().contains("{{.Names}}")
                && !command.describe().contains("--no-trunc")) {
            vanishing = false;
            try {
                deleteTree(made.paths().tasks().taskRecord(CONTAINER));
                deleteTree(made.paths().tasks().containerState(CONTAINER));
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
            return new org.fuin.porelo.core.process.CommandResult(command, 0, "", "");
        }
        return runner.run(command);
    }

    private static void deleteTree(final Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var all = Files.walk(root)) {
            for (final Path each : all.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(each);
            }
        }
    }

    /**
     * A task the runtime lists as stopped, whose name a retired claim holds, and which is gone when
     * the claim is read: it was listed, and the claim's holder removed it before the reservation
     * looked.
     */
    private void retiredAndVanishing(final PoreloContext context) throws IOException {
        task(context, STOPPED);
        final TaskReservations reservations = new TaskReservations(context);
        try (var original = reservations.reserve("p", "work", CONTAINER, "first")) {}
        reservations.retire(CONTAINER);
        vanishing = true;
    }

    /** A vault that is there and that nothing opens: written with a passphrase nobody gives. */
    private static void shutVault(final PoreloContext context) throws IOException {
        Files.createDirectories(context.vault().path().getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
    }

    private void task(final PoreloContext context, final String row) throws IOException {
        LegacyTaskFixture.record(context, CONTAINER, "p", "c0ffeec0ffee");
        RunPlace.recordParts(context.paths().tasks().taskRecord(CONTAINER), TaskParts.ownWork());
        runner.answering("ps", row);
    }

    private PoreloContext context(final Path dir) throws IOException {
        final XdgPaths paths =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final XdgPaths xdg =
                new XdgPaths(
                        paths.config(),
                        paths.data(),
                        paths.state(),
                        org.fuin.porelo.app.testsupport.SocketPaths.shortest(paths.runtime()),
                        paths.home());
        final PoreloContext context =
                new PoreloContext(
                                this::run,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> {
                                    throw new AssertionError(
                                            "a start brought back must never attach");
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("anthropic.yaml"),
                """
                name: anthropic
                upstream: https://provider.example.org
                dialects: {anthropic-messages: ""}
                token_env: {_default: ANTHROPIC_API_KEY}
                """);
        made = context;
        return context;
    }

    private static void installHooks(final PoreloContext context) throws IOException {
        final Path bin = Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = Files.writeString(bin.resolve(name), "#!/bin/sh\n");
            Files.setPosixFilePermissions(
                    binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
    }
}
